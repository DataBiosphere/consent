package org.broadinstitute.consent.http.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchTextField;
import org.junit.jupiter.api.BeforeEach;

/**
 * The studies, datasets, DACs and requests that the visibility tests insert. Each test starts with
 * an empty database and one user, {@code owner}, who creates what a helper inserts.
 */
abstract class VisibleDatasetTestHelper extends DAOTestHelper {

  protected User owner;

  @BeforeEach
  void createOwner() {
    owner = createUser();
  }

  protected Integer study(boolean publicVisibility) {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        "pi",
        null,
        List.of(),
        publicVisibility,
        owner.getUserId(),
        UUID.randomUUID());
  }

  protected Integer dataset(Integer studyId, User creator) {
    Integer datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), creator.getUserId(), null, null, null);
    if (studyId != null) {
      datasetDAO.updateStudyId(datasetId, studyId);
    }
    return datasetId;
  }

  protected Integer published(Integer studyId) {
    Integer datasetId = dataset(studyId, owner);
    publish(datasetId);
    return datasetId;
  }

  protected void publish(Integer datasetId) {
    executeSql(
        "INSERT INTO dataset_search_document (dataset_id, document) VALUES (%d, '{}')"
            .formatted(datasetId));
  }

  /** Stores the search text of the dataset's document and of its study, as a publish does. */
  protected void indexText(Integer datasetId) {
    Map<Boolean, List<String>> paths =
        DatasetRowClass.FULL.searchFields().stream()
            .map(SearchTextField::path)
            .collect(Collectors.partitioningBy(path -> path.startsWith("study.")));
    DatasetSearchDocumentDAO dao = jdbi.onDemand(DatasetSearchDocumentDAO.class);
    dao.writeSearchText(List.of(datasetId), paths.get(false));
    dao.writeStudySearchText(List.of(datasetId), paths.get(true));
  }

  protected void studyProperty(Integer studyId, String key, String json) {
    studyDAO.insertStudyProperty(studyId, key, "Json", json);
  }

  protected Integer dac() {
    return dacDAO.createDac("dac " + UUID.randomUUID(), "description", owner.getUserId());
  }

  protected Integer publishedInDac(Integer studyId, Integer dacId) {
    Integer datasetId = published(studyId);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
    return datasetId;
  }

  protected void dar(User researcher, Integer datasetId, boolean submitted, String status) {
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), researcher.getUserId());
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setStatus(status);
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, researcher.getUserId(), data, null);
    dataAccessRequestDAO.insertDARDatasetRelation(referenceId, datasetId);
    if (!submitted) {
      executeSql(
          "UPDATE data_access_request SET submission_date = NULL WHERE reference_id = '%s'"
              .formatted(referenceId));
    }
  }
}
