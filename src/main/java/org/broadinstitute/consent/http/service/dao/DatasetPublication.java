package org.broadinstitute.consent.http.service.dao;

import jakarta.ws.rs.NotFoundException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.db.DACAutomationRuleDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.LockedDacDataset;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.LockedDataset;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.db.StudyAssetRecordDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.db.mapper.DataUseParser;
import org.broadinstitute.consent.http.enumeration.AuditActions;
import org.broadinstitute.consent.http.enumeration.SoApprovalModel;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetAudit;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.rules.DACRuleAssignment;
import org.broadinstitute.consent.http.service.DatasetDocumentBuilder;
import org.broadinstitute.consent.http.service.DatasetDocumentBuilder.RuleFields;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchTextField;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Handle;

/**
 * The publish, refresh and remove operations of the search rows (design section 4.1b). Each runs on
 * the handle of the transaction that changes the data, so the dataset's {@code indexed_date}, its
 * search row and its audit row commit or roll back with that change. None of them reads or writes
 * {@code index_confirmed_date}, which stays the confirmation of Elasticsearch.
 *
 * <p>Lock order, before the data change: the DACs of the datasets ({@link #lockDacs}), the study,
 * then the datasets by id. The write of a search row then locks the search text of its study. If
 * PostgreSQL still ends a transaction for a deadlock, the whole change fails, and {@code Resource}
 * answers 409 for its SQL state so the user can retry.
 */
public final class DatasetPublication {

  /**
   * The fields that are indexed for each dataset. The study fields are left out: each dataset of a
   * study has the same ones, so a copy for each would multiply them.
   */
  private static final List<String> DATASET_TEXT_PATHS = searchPaths(false);

  /** The study fields, which are indexed once for each study. */
  private static final List<String> STUDY_TEXT_PATHS = searchPaths(true);

  private DatasetPublication() {}

  /**
   * The search fields of every row class that are, or are not, in the study of the document.
   *
   * <p>A write of a search row stores the text of these fields. A change that adds or removes one
   * of them, or that changes how {@code dataset_phrase_search_vector} builds the text, leaves the
   * old text in the rows written before it. After each instance runs the change, rebuild the rows
   * ({@code POST /api/dataset/index/search-rows}). The admin check cannot find old text.
   */
  private static List<String> searchPaths(boolean inStudy) {
    return Arrays.stream(DatasetRowClass.values())
        .flatMap(rowClass -> rowClass.searchFields().stream())
        .map(SearchTextField::path)
        .filter(path -> path.startsWith("study.") == inStudy)
        .distinct()
        .sorted()
        .toList();
  }

  /** Share-locks the DACs in id order. Call it first in the transaction. */
  public static void lockDacs(Handle handle, Collection<Integer> dacIds) {
    if (!dacIds.isEmpty()) {
      handle.attach(DatasetSearchDocumentDAO.class).lockDacs(sorted(dacIds));
    }
  }

  /**
   * Takes the locks of a write to the datasets, before its data change: the DACs of the datasets,
   * then the datasets. A DAC that changed between its read and the dataset lock fails the write
   * with a conflict, since its share lock was not taken.
   */
  public static void lockForWrite(Handle handle, Collection<Integer> datasetIds) {
    List<Integer> ids = sorted(datasetIds);
    if (ids.isEmpty()) {
      return;
    }
    DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
    List<Integer> dacIds = dao.findDacIds(ids);
    lockDacs(handle, dacIds);
    dao.lockDatasets(ids);
    if (!dacIds.equals(dao.findDacIds(ids))) {
      throw new ConsentConflictException("The DAC of a dataset changed during the update");
    }
  }

  /**
   * Takes the locks of a write to a study, before its data change: the DACs of its datasets and the
   * {@code writtenDacIds} the write gives its datasets, the study, then its datasets. A dataset
   * that joined or left the study, or a DAC that changed, before the locks fails the write with a
   * conflict.
   *
   * @return the ids of the study's datasets, in id order
   * @throws NotFoundException when the study is gone
   */
  public static List<Integer> lockForStudyWrite(
      Handle handle, Integer studyId, Collection<Integer> writtenDacIds) {
    return lockForStudyWrite(handle, studyId, List.of(), writtenDacIds);
  }

  /**
   * As {@link #lockForStudyWrite(Handle, Integer, Collection)}, for a write that also moves the
   * {@code joiningDatasetIds} into the study. A null {@code studyId} stands for a study the write
   * creates: only the joining datasets and their DACs are locked.
   *
   * @return the ids of the study's datasets and of the joining datasets, in id order
   * @throws NotFoundException when the study or a joining dataset is gone
   */
  public static List<Integer> lockForStudyWrite(
      Handle handle,
      Integer studyId,
      Collection<Integer> joiningDatasetIds,
      Collection<Integer> writtenDacIds) {
    DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
    StudyDAO studyDAO = handle.attach(StudyDAO.class);
    List<Integer> members =
        studyId == null ? List.of() : sorted(studyDAO.findDatasetIdsByStudyId(studyId));
    List<Integer> ids =
        sorted(Stream.concat(members.stream(), joiningDatasetIds.stream()).toList());
    List<Integer> dacIds = ids.isEmpty() ? List.of() : dao.findDacIds(ids);
    lockDacs(handle, Stream.concat(dacIds.stream(), writtenDacIds.stream()).toList());
    if (studyId != null && handle.attach(StudyAssetRecordDAO.class).lockStudy(studyId).isEmpty()) {
      throw new NotFoundException("Study not found");
    }
    if (!ids.isEmpty()) {
      List<Integer> lockedIds = ids(dao.lockDatasets(ids));
      if (!lockedIds.containsAll(joiningDatasetIds)) {
        throw new NotFoundException("Dataset not found");
      }
    }
    // Checked once the datasets are locked: until then one can still leave the study.
    if (studyId != null && !members.equals(sorted(studyDAO.findDatasetIdsByStudyId(studyId)))) {
      throw new ConsentConflictException("The datasets of the study changed during the update");
    }
    if (!ids.isEmpty() && !dacIds.equals(dao.findDacIds(ids))) {
      throw new ConsentConflictException("The DAC of a dataset changed during the update");
    }
    return ids;
  }

  /**
   * Publishes the datasets: sets {@code indexed_date} and writes an {@code INDEXED} audit row for
   * each that was not published, and writes the search row of each. An id with no dataset is
   * skipped.
   *
   * @return the ids of the datasets whose rows it wrote, in id order
   */
  public static List<Integer> publish(
      Handle handle, Integer userId, Collection<Integer> datasetIds) {
    DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
    List<LockedDataset> locked = lock(dao, datasetIds);
    List<LockedDataset> unpublished = locked.stream().filter(d -> !d.published()).toList();
    if (!unpublished.isEmpty()) {
      dao.setIndexedDate(ids(unpublished));
      audit(handle, userId, unpublished, AuditActions.INDEXED);
    }
    return writeRows(handle, dao, ids(locked));
  }

  /**
   * Builds again the search row of each published dataset. It writes nothing for a dataset that is
   * not published, so it cannot publish one again after a removal.
   *
   * @return the ids of the datasets whose rows it wrote, in id order
   */
  public static List<Integer> refresh(Handle handle, Collection<Integer> datasetIds) {
    DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
    List<LockedDataset> published =
        lock(dao, datasetIds).stream().filter(LockedDataset::published).toList();
    return writeRows(handle, dao, ids(published));
  }

  /**
   * Sets the rule fields of the published datasets of a DAC after a change to its rules, in one
   * statement. It is not a refresh: it builds no document, so it creates no row for a published
   * dataset that has none (the fill does), and it corrects no other field. The fields come from the
   * code of the document builder, so a refresh after it changes nothing.
   *
   * <p>Call it with the DAC locked for update, and after the rule change, on the same handle.
   *
   * @return the ids of the datasets whose rows it changed, in id order
   */
  public static List<Integer> updateRuleFields(Handle handle, int dacId) {
    DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
    List<LockedDacDataset> published =
        dao.lockDatasetsOfDac(dacId).stream().filter(LockedDacDataset::published).toList();
    if (published.isEmpty()) {
      return List.of();
    }
    Set<DACAutomationRuleType> dacRules =
        handle.attach(DACAutomationRuleDAO.class).findEnabledRuleAssignments().stream()
            .filter(assignment -> assignment.dacId() == dacId)
            .map(DACRuleAssignment::ruleType)
            .collect(Collectors.toUnmodifiableSet());
    // A parser for this call only: it keeps each data use that it parses.
    DataUseParser dataUseParser = new DataUseParser();
    SoApprovalModel soApprovalModel = null;
    List<Integer> instantApprovalIds = new ArrayList<>();
    for (LockedDacDataset locked : published) {
      Dataset dataset = new Dataset();
      dataset.setDataUse(dataUseParser.parseDataUse(locked.dataUse()));
      RuleFields fields = DatasetDocumentBuilder.ruleFields(dataset, dacRules);
      soApprovalModel = fields.soApprovalModel();
      if (fields.instantApprovalEligible()) {
        instantApprovalIds.add(locked.datasetId());
      }
    }
    List<Integer> ids = published.stream().map(LockedDacDataset::datasetId).toList();
    // The document has the serialized name, as the full build writes it through Gson.
    String serialized = GsonUtil.getInstance().toJsonTree(soApprovalModel).getAsString();
    return dao
        .updateRuleFields(ids, instantApprovalIds, soApprovalModel.name(), serialized)
        .stream()
        .sorted()
        .toList();
  }

  /**
   * Removes the datasets from search: deletes each search row, and clears {@code indexed_date} and
   * writes a {@code DEINDEXED} audit row for each that was published. A second removal writes no
   * audit row.
   *
   * @return the ids of the datasets it found, in id order
   */
  public static List<Integer> remove(
      Handle handle, Integer userId, Collection<Integer> datasetIds) {
    DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
    List<LockedDataset> locked = lock(dao, datasetIds);
    if (locked.isEmpty()) {
      return List.of();
    }
    List<LockedDataset> published = locked.stream().filter(LockedDataset::published).toList();
    dao.deleteRows(ids(locked));
    if (!published.isEmpty()) {
      dao.clearIndexedDate(ids(published));
      audit(handle, userId, published, AuditActions.DEINDEXED);
    }
    return ids(locked);
  }

  private static List<LockedDataset> lock(
      DatasetSearchDocumentDAO dao, Collection<Integer> datasetIds) {
    return datasetIds.isEmpty() ? List.of() : dao.lockDatasets(sorted(datasetIds));
  }

  private static List<Integer> writeRows(
      Handle handle, DatasetSearchDocumentDAO dao, List<Integer> datasetIds) {
    List<DatasetTerm> documents = DatasetDocumentBuilder.buildDocuments(handle, datasetIds);
    List<Integer> writtenIds = documents.stream().map(DatasetTerm::getDatasetId).toList();
    if (!documents.isEmpty()) {
      dao.writeRows(documents.stream().map(DatasetPublication::toRow).toList());
      dao.writeSearchText(writtenIds, DATASET_TEXT_PATHS);
      dao.writeStudySearchText(writtenIds, STUDY_TEXT_PATHS);
    }
    return writtenIds;
  }

  private static void audit(
      Handle handle, Integer userId, List<LockedDataset> datasets, AuditActions action) {
    DatasetDAO datasetDAO = handle.attach(DatasetDAO.class);
    String change = action.getValue().toUpperCase(Locale.ROOT);
    for (LockedDataset dataset : datasets) {
      datasetDAO.insertDatasetAudit(
          new DatasetAudit(dataset.datasetId(), null, dataset.name(), userId, change));
    }
  }

  static SearchRow toRow(DatasetTerm term) {
    DataUseSummary dataUse = term.getDataUse();
    return new SearchRow(
        term.getDatasetId(),
        GsonUtil.getInstance().toJson(term),
        term.getAccessManagement(),
        codes(dataUse == null ? null : dataUse.getPrimary()),
        codes(dataUse == null ? null : dataUse.getSecondary()),
        term.getStudy() == null ? null : term.getStudy().getDataTypes(),
        term.getDacId(),
        term.getParticipantCount(),
        term.getSoApprovalModel() == null ? null : term.getSoApprovalModel().name(),
        term.getInstantApprovalEligible());
  }

  private static List<String> codes(List<DataUseTerm> terms) {
    return terms == null ? null : terms.stream().map(DataUseTerm::getCode).toList();
  }

  private static List<Integer> sorted(Collection<Integer> ids) {
    return ids.stream().filter(Objects::nonNull).distinct().sorted().toList();
  }

  private static List<Integer> ids(List<LockedDataset> datasets) {
    return datasets.stream().map(LockedDataset::datasetId).toList();
  }
}
