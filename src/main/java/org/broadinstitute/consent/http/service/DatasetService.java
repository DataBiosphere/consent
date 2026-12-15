package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.ALTERNATIVE_DATA_SHARING_PLAN;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanFileName;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.dataCustodianEmail;

import com.google.api.client.http.HttpStatusCodes;
import com.google.common.annotations.VisibleForTesting;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.google.inject.Inject;
import freemarker.template.TemplateException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DaaDAO;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.DatasetAuthorizationReaderDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.enumeration.DataUseTranslationType;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.mail.message.DatasetApprovedMessage;
import org.broadinstitute.consent.http.mail.message.DatasetDeniedMessage;
import org.broadinstitute.consent.http.models.ApprovedDataset;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetAuthorizationReader;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.DatasetStudySummary;
import org.broadinstitute.consent.http.models.Dictionary;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyAssetSync;
import org.broadinstitute.consent.http.models.StudyConversion;
import org.broadinstitute.consent.http.models.StudyPatch;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.datause.DataUsePrimaryValidator;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;

public class DatasetService implements ConsentLogger {

  private final DatasetAuthorizationReaderDAO datasetAuthorizationReaderDAO;
  private final DatasetDAO datasetDAO;
  private final DaaDAO daaDAO;
  private final DacDAO dacDAO;
  private final ElasticSearchService elasticSearchService;
  private final EmailService emailService;
  private final OntologyService ontologyService;
  private final StudyDAO studyDAO;
  private final DatasetServiceDAO datasetServiceDAO;
  private final UserDAO userDAO;

  @Inject
  public DatasetService(
      Jdbi jdbi,
      DatasetServiceDAO datasetServiceDAO,
      ElasticSearchService elasticSearchService,
      EmailService emailService,
      OntologyService ontologyService) {
    this.datasetAuthorizationReaderDAO = jdbi.onDemand(DatasetAuthorizationReaderDAO.class);
    this.datasetDAO = jdbi.onDemand(DatasetDAO.class);
    this.daaDAO = jdbi.onDemand(DaaDAO.class);
    this.dacDAO = jdbi.onDemand(DacDAO.class);
    this.elasticSearchService = elasticSearchService;
    this.emailService = emailService;
    this.ontologyService = ontologyService;
    this.studyDAO = jdbi.onDemand(StudyDAO.class);
    this.datasetServiceDAO = datasetServiceDAO;
    this.userDAO = jdbi.onDemand(UserDAO.class);
  }

  public List<Dataset> findDatasetListByDacIds(List<Integer> dacIds) {
    if (CollectionUtils.isEmpty(dacIds)) {
      throw new BadRequestException("No dataset IDs provided");
    }
    return datasetDAO.findDatasetListByDacIds(dacIds);
  }

  /**
   * TODO: Refactor this to throw a NotFoundException instead of returning null Finds a Dataset by a
   * formatted dataset identifier.
   *
   * @param datasetIdentifier The formatted identifier, e.g. DUOS-123456
   * @return the Dataset with the given identifier, if found.
   * @throws IllegalArgumentException if datasetIdentifier is invalid
   */
  public Dataset findDatasetByIdentifier(User user, String datasetIdentifier)
      throws IllegalArgumentException {
    Integer alias = Dataset.parseIdentifierToAlias(datasetIdentifier);
    Dataset d = datasetDAO.findDatasetByAlias(alias);
    if (d == null) {
      return null;
    }

    // technically, it is possible to have two dataset identifiers which
    // have the same alias but are not the same: e.g., DUOS-5 and DUOS-00005
    if (!Objects.equals(d.getDatasetIdentifier(), datasetIdentifier)) {
      return null;
    }
    return redactRestrictedFiles(verifyPublicVisibilityAccess(d, user), user);
  }

  /**
   * Finds a minimal version of a Dataset by a formatted dataset identifier.
   *
   * @param datasetIdentifier The formatted identifier, e.g. DUOS-123456
   * @param populateStudy Whether to populate the study object in the returned dataset
   * @return the Dataset with the given identifier, if found.
   * @throws IllegalArgumentException if datasetIdentifier is invalid
   */
  public Dataset findMinimalDatasetByIdentifier(
      User user, String datasetIdentifier, boolean populateStudy) throws IllegalArgumentException {
    Integer alias = Dataset.parseIdentifierToAlias(datasetIdentifier);
    Dataset d = datasetDAO.findMinimalDatasetByAlias(alias);
    if (d == null) {
      throw new NotFoundException("Dataset not found");
    }
    // technically, it is possible to have two dataset identifiers which
    // have the same alias but are not the same: e.g., DUOS-5 and DUOS-00005
    if (!Objects.equals(d.getDatasetIdentifier(), datasetIdentifier)) {
      return null;
    }
    // It is faster to populate the study separately than in a single query with the dataset
    if (d.getStudyId() != null && populateStudy) {
      d.setStudy(studyDAO.findStudyById(d.getStudyId()));
    }
    return redactRestrictedFiles(verifyPublicVisibilityAccess(d, user), user);
  }

  protected List<DatasetStudySummary> verifyPublicVisibilityAccess(
      List<DatasetStudySummary> summaries, User user) {
    if (user.hasUserRole(UserRoles.ADMIN)) {
      return summaries;
    }
    List<DatasetStudySummary> authorizedSummaries = new ArrayList<>();
    // Summaries frequently repeat study ids, and the custodian check only reads the study's
    // creator and properties, so look each study up once with the details-only query.
    Map<Integer, Study> studyCache = new HashMap<>();
    for (DatasetStudySummary summary : summaries) {
      if (Boolean.TRUE.equals(summary.public_visibility())) {
        authorizedSummaries.add(summary);
      } else if (user.getUserId().equals(summary.study_create_user_id())) {
        authorizedSummaries.add(summary);
      } else if (summary.dataset_create_user_id().equals(user.getUserId())) {
        authorizedSummaries.add(summary);
      } else if (summary.study_id() != null) {
        // fetch study and see if the user is a custodian
        Integer studyId = summary.study_id();
        if (!studyCache.containsKey(studyId)) {
          studyCache.put(studyId, studyDAO.findStudyDetailsById(studyId));
        }
        Study study = studyCache.get(studyId);
        if (study != null && isCreatorOrCustodian(user, study)) {
          authorizedSummaries.add(summary);
        }
      } else {
        authorizedSummaries.add(summary);
      }
    }
    return authorizedSummaries;
  }

  protected Dataset verifyPublicVisibilityAccess(Dataset dataset, User user) {
    return readBasis(dataset, user) == null ? null : dataset;
  }

  /**
   * Why this user may read this dataset, or null if they may not.
   *
   * <p>Same decision {@link #verifyPublicVisibilityAccess(Dataset, User)} has always made - the set
   * of callers it lets through is unchanged - but it says which rule let them through. A caller
   * that derives something more sensitive than the dataset itself needs that: a dataset belonging
   * to no study is returned to everyone because there is no visibility to test, which is a weaker
   * reason than being its creator or an admin, and the two should not be treated alike.
   */
  protected DatasetReadBasis readBasis(Dataset dataset, User user) {
    if (user.hasUserRole(UserRoles.ADMIN)) {
      return DatasetReadBasis.ADMIN;
    }
    // Checked before the study, so a creator is reported as one whether or not a study exists. This
    // grants nothing new: the study branch below already admitted them.
    if (Objects.equals(dataset.getCreateUserId(), user.getUserId())) {
      return DatasetReadBasis.DATASET_CREATOR;
    }
    if (dataset.getStudyId() == null) {
      return DatasetReadBasis.NO_STUDY;
    }
    // Reuse the study when the caller already populated it for the response. Otherwise read only
    // the details canReadStudy needs, and do not attach it - callers decide what the response
    // carries.
    Study study =
        dataset.getStudy() != null
            ? dataset.getStudy()
            : studyDAO.findStudyDetailsById(dataset.getStudyId());
    return canReadStudy(user, study) ? DatasetReadBasis.STUDY_READABLE : null;
  }

  /**
   * The ids of {@code datasetIds} that this user may not name in a data access request: each id
   * with no dataset, and each dataset the user cannot see in the Data Library. A user sees a
   * dataset there when they hold a role in {@link UserRoles#UNRESTRICTED_VISIBILITY_ROLES}, or when
   * {@link #readBasis(Dataset, User)} lets them read it (its study is public, it has no study, or
   * they created it or its study, or are a custodian of its study).
   *
   * <p>A submitted DAR lets its researcher see its datasets, so without this check a researcher
   * could see a hidden study by naming one of its datasets in a DAR. Callers report a missing
   * dataset and a hidden one the same way, so a hidden dataset cannot be told from one that does
   * not exist. A null id names no dataset, so it is not requestable.
   *
   * <p>Each study is read once, however many of its datasets the request names.
   */
  public Set<Integer> findDatasetIdsNotRequestable(User user, Collection<Integer> datasetIds) {
    if (CollectionUtils.isEmpty(datasetIds)) {
      return Set.of();
    }
    Set<Integer> notRequestable = new HashSet<>(datasetIds);
    Set<Integer> ids = new HashSet<>(datasetIds);
    ids.remove(null);
    if (ids.isEmpty()) {
      return notRequestable;
    }
    boolean seesEveryStudy = user.hasAnyUserRole(UserRoles.UNRESTRICTED_VISIBILITY_ROLES);
    Map<Integer, Study> studies = new HashMap<>();
    for (Dataset dataset : datasetDAO.findDatasetsByIdListWithoutFiles(ids)) {
      if (!seesEveryStudy
          && dataset.getStudy() == null
          && dataset.getStudyId() != null
          && !Objects.equals(dataset.getCreateUserId(), user.getUserId())) {
        // readBasis reuses a study already attached to the dataset.
        dataset.setStudy(
            studies.computeIfAbsent(dataset.getStudyId(), studyDAO::findStudyDetailsById));
      }
      if (seesEveryStudy || readBasis(dataset, user) != null) {
        notRequestable.remove(dataset.getDatasetId());
      }
    }
    return notRequestable;
  }

  /** The dataset, and the rule that let this caller read it. */
  public record DatasetRead(Dataset dataset, DatasetReadBasis basis) {}

  /** Why a caller was allowed to read a dataset. */
  public enum DatasetReadBasis {
    /** An admin, who may read anything. */
    ADMIN,
    /** The user who created the dataset. */
    DATASET_CREATOR,
    /** The dataset's study is published, or this caller is its creator or custodian. */
    STUDY_READABLE,
    /**
     * The dataset belongs to no study, so there was no visibility to test and every authenticated
     * caller is let through. Nothing about this caller was checked.
     */
    NO_STUDY
  }

  /**
   * Whether the user may read this study and anything derived from it: its creator, its custodians
   * and admins always may, anyone may when it is publicly visible.
   *
   * <p>public_visibility is nullable, and a null is not a grant - it is an unset flag on a study
   * nobody has published. This used to read as public here while the dataset study summaries
   * treated it as private, so the same study was readable through one route and hidden on another.
   * The single definition lives here; {@link #verifyStudyVisibilityAccess(Study, User)} is the
   * throwing form of it.
   */
  protected boolean canReadStudy(User user, Study study) {
    if (study == null) {
      return false;
    }
    // Visibility first: a published study is readable without reading its creator or properties.
    return Boolean.TRUE.equals(study.getPublicVisibility())
        || isCreatorCustodianOrAdmin(user, study);
  }

  /**
   * What the study page shows a user of a study: the whole study, or only the datasets a DAC of the
   * user reviews, to which the page reads add the datasets the user created.
   *
   * @param wholeStudy true when the user sees the study and each of its datasets
   * @param datasetIds when {@code wholeStudy} is false, the ids of the study's datasets that a DAC
   *     of the user reviews. The study's other datasets, and their ids, stay hidden, except those
   *     the user created.
   */
  public record StudyPageAccess(boolean wholeStudy, Set<Integer> datasetIds) {
    static final StudyPageAccess WHOLE_STUDY = new StudyPageAccess(true, Set.of());
  }

  /**
   * How much of this study its page shows the user, or null when the study is hidden from them or
   * does not exist. {@link #findStudyForPage(User, Integer)} and {@link
   * #findStudyPageDatasets(User, Integer)} read through it. A caller reports a hidden study as it
   * reports one that does not exist.
   *
   * <p>This is the rule of the typed search contract for a study that is not public
   * (docs/plans/typed-search-contract.md, section 3, Q6), for the study scope. Such a study is
   * shown to:
   *
   * <ul>
   *   <li>a Chairperson, Data Submitter, Admin or Signing Official, as in the Data Library;
   *   <li>its creator and its data custodians;
   *   <li>a Member of the DAC of one of its datasets, for the datasets of the user's DACs only.
   * </ul>
   *
   * <p>It is wider than {@link #canReadStudy(User, Study)}, which still decides every other read of
   * a study and of its datasets. Creating one of the study's datasets is a grant on that dataset
   * only, so it is not decided here: it gives no grant on the study, and it adds no id to {@code
   * datasetIds}. The two page reads add the datasets a Member created to those of their DACs.
   *
   * @param study The study, loaded with its dataset ids ({@code StudyDAO.findStudyById}). The
   *     Member grant reads them, so a study loaded without them gives a Member no grant.
   */
  protected StudyPageAccess studyPageAccess(User user, Study study) {
    if (study == null) {
      return null;
    }
    if (Boolean.TRUE.equals(study.getPublicVisibility())
        || user.hasAnyUserRole(UserRoles.UNRESTRICTED_VISIBILITY_ROLES)
        || isCreatorOrCustodian(user, study)) {
      return StudyPageAccess.WHOLE_STUDY;
    }
    if (!user.hasUserRole(UserRoles.MEMBER) || CollectionUtils.isEmpty(study.getDatasetIds())) {
      return null;
    }
    // A dataset converted to external has no DAC, so it gives no grant.
    Set<Integer> reviewed = new HashSet<>(datasetDAO.findDatasetIdsByDACUserId(user.getUserId()));
    reviewed.retainAll(study.getDatasetIds());
    return reviewed.isEmpty() ? null : new StudyPageAccess(false, Set.copyOf(reviewed));
  }

  protected boolean isCreatorOrCustodian(User user, Dataset dataset) {
    if (dataset.getCreateUserId().equals(user.getUserId())) {
      return true;
    }
    return isCreatorOrCustodian(user, dataset.getStudy());
  }

  public boolean isCreatorOrCustodian(User user, Study study) {
    // User's cannot be a creator or custodian if the study is null
    if (study == null) {
      return false;
    }
    if (study.getCreateUserId().equals(user.getUserId())) {
      return true;
    }
    Optional<StudyProperty> custodianProp =
        study.getProperties().stream()
            .filter(p -> p.getKey().equals(dataCustodianEmail))
            .findFirst();
    if (custodianProp.isPresent()) {
      Gson gson = GsonUtil.getInstance();
      // prop is a JsonArray of Strings
      List<String> custodians =
          gson.fromJson(custodianProp.get().getValue().toString(), new TypeToken<>() {}.getType());
      for (String custodian : custodians) {
        if (user.getEmail().equals(custodian.trim())) {
          return true;
        }
      }
    }
    return false;
  }

  public boolean isCreatorCustodianOrAdmin(User user, Study study) {
    return user.hasUserRole(UserRoles.ADMIN) || isCreatorOrCustodian(user, study);
  }

  /**
   * Enforces read access to a study and everything derived from it. A study that is not publicly
   * visible is readable only by its creator, its custodians, and admins. Mirrors {@link
   * #verifyPublicVisibilityAccess(Dataset, User)} for datasets.
   *
   * @param study The study to check. Must be populated with creator and properties.
   * @param user The requesting user
   * @return The same study, when the user may read it
   * @throws NotFoundException if the study is not visible to the user
   */
  public Study verifyStudyVisibilityAccess(Study study, User user) {
    // A study the caller may not read is reported as absent rather than forbidden, as is a study
    // that does not exist. canReadStudy holds the rule; see it for the null-visibility case.
    if (!canReadStudy(user, study)) {
      throw new NotFoundException("Study not found");
    }
    return study;
  }

  /**
   * Loads a study for reading by an endpoint scoped to it, or reports it absent.
   *
   * <p>Reads only the study's own details. {@link #findStudy(Integer)} additionally opens a
   * REPEATABLE_READ transaction and fetches dataset ids and the alternative data sharing plan file,
   * none of which the visibility rule looks at; the study-scoped comment, metrics and asset
   * endpoints were each paying for that on every request.
   *
   * @throws NotFoundException if the study does not exist, or is not visible to the user
   */
  public Study requireReadableStudy(Integer studyId, User user) {
    Study study = studyDAO.findStudyDetailsById(studyId);
    if (study == null) {
      throw new NotFoundException("Study not found");
    }
    return verifyStudyVisibilityAccess(study, user);
  }

  public Dataset getDatasetByName(String name) {
    String lowercaseName = name.toLowerCase();
    return datasetDAO.getDatasetByName(lowercaseName);
  }

  public Set<String> findAllStudyNames() {
    return datasetDAO.findAllStudyNames();
  }

  public List<String> findAllDatasetNames() {
    return datasetDAO.findAllDatasetNames();
  }

  public Dataset findDatasetById(User user, Integer id) {
    Dataset dataset = datasetDAO.findDatasetById(id);
    return redactRestrictedFiles(verifyPublicVisibilityAccess(dataset, user), user);
  }

  /**
   * Finds a dataset by ID and enforces read access using a single dataset query.
   *
   * @throws NotFoundException if the dataset does not exist
   * @throws ForbiddenException if the user cannot view the dataset
   */
  public Dataset findDatasetByIdForRead(User user, Integer id) {
    return findDatasetByIdForReadWithBasis(user, id).dataset();
  }

  /**
   * {@link #findDatasetByIdForRead(User, Integer)} with the rule that allowed it, for callers that
   * return more than the dataset and need to know how much the check actually established.
   */
  public DatasetRead findDatasetByIdForReadWithBasis(User user, Integer id) {
    Dataset dataset = datasetDAO.findDatasetById(id);
    DatasetReadBasis basis = requireReadBasis(dataset, user);
    return new DatasetRead(redactRestrictedFiles(dataset, user), basis);
  }

  /**
   * {@link #findDatasetByIdForRead(User, Integer)} without the dataset's files, for callers that
   * use none of them.
   */
  public Dataset findDatasetWithoutFilesForRead(User user, Integer id) {
    Dataset dataset = datasetDAO.findDatasetWithoutFSOInformation(id);
    requireReadBasis(dataset, user);
    return dataset;
  }

  private DatasetReadBasis requireReadBasis(Dataset dataset, User user) {
    if (dataset == null) {
      throw new NotFoundException("Entity not found");
    }
    DatasetReadBasis basis = readBasis(dataset, user);
    if (basis == null) {
      throw new ForbiddenException("User does not have permission");
    }
    return basis;
  }

  /**
   * Find the dataset without files by its ID. This method is intended to return a minimal dataset
   * for performance reasons, avoiding the retrieval of full FSO information.
   *
   * @param id Dataset ID
   * @return The updated Dataset object
   */
  public Dataset findDatasetWithoutFSOInformation(Integer id) {
    return datasetDAO.findDatasetWithoutFSOInformation(id);
  }

  public Dataset updateDatasetDataUse(User user, Integer datasetId, DataUse dataUse) {
    Dataset d = datasetDAO.findDatasetById(datasetId);
    if (d == null) {
      throw new NotFoundException("Dataset not found: " + datasetId);
    }
    if (!user.hasUserRole(UserRoles.ADMIN)) {
      throw new IllegalArgumentException("Admin use only");
    }
    DataUsePrimaryValidator.validate(dataUse, d.getAccessManagement());
    String translation = ontologyService.translateDataUse(dataUse, DataUseTranslationType.DATASET);
    datasetServiceDAO.updateDatasetDataUse(user, d, dataUse, translation);
    elasticSearchService.synchronizeDatasetInESIndex(d, false);
    return datasetDAO.findDatasetById(datasetId);
  }

  public void deleteDataset(Integer datasetId, Integer userId) {
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    if (dataset != null) {
      datasetServiceDAO.deleteDataset(dataset, userId);
      deleteFromIndex(datasetId, userId);
    }
  }

  /** Runs once the rows are gone, so a failure here leaves a stale document but no lost data. */
  private void deleteFromIndex(Integer datasetId, Integer userId) {
    try (var response = elasticSearchService.deleteIndex(datasetId, userId)) {
      if (!HttpStatusCodes.isSuccess(response.getStatus())) {
        logWarn("Response error, unable to delete dataset from index: %s".formatted(datasetId));
      }
    } catch (IOException | RuntimeException e) {
      logWarn("Unable to delete dataset from index: %s".formatted(datasetId), e);
    }
  }

  /**
   * An admin publish. The library changes first, so a failure there fails the request before the
   * index is sent anything.
   */
  public Response publishDataset(Integer datasetId, Integer userId) throws IOException {
    datasetServiceDAO.publishInLibrary(datasetId, userId);
    return elasticSearchService.indexDataset(datasetId);
  }

  /**
   * An admin removal. The library changes first, so a failure there fails the request before the
   * index document is deleted.
   */
  public Response removeDataset(Integer datasetId, Integer userId) throws IOException {
    datasetServiceDAO.removeFromLibrary(datasetId, userId);
    return elasticSearchService.deleteIndex(datasetId, userId);
  }

  /**
   * Deletes a study and all of its datasets, provided none of them is in use.
   *
   * <p>The datasets are read without the caller's visibility filter, so the deletable check covers
   * every dataset in the study. It runs before anything is removed, so a study with an in-use
   * dataset keeps both its rows and its search documents. The rows go in one transaction, and the
   * search documents only once it commits.
   *
   * @throws BadRequestException if any dataset in the study is in use
   */
  public void deleteStudy(Study study, User user) {
    List<Dataset> datasets =
        study.getDatasetIds().isEmpty()
            ? List.of()
            : datasetDAO.findDatasetsByIdList(study.getDatasetIds());
    if (!datasets.stream().allMatch(d -> Boolean.TRUE.equals(d.getDeletable()))) {
      throw new BadRequestException("Study has datasets that are in use and cannot be deleted.");
    }
    datasetServiceDAO.deleteStudy(study, datasets, user);
    study.getDatasetIds().forEach(datasetId -> deleteFromIndex(datasetId, user.getUserId()));
  }

  public StudyAssetSync syncStudyAssets(User admin, Integer studyId) {
    logInfo("User %d resyncs the asset records of study %d".formatted(admin.getUserId(), studyId));
    datasetServiceDAO.syncStudyAssets(studyId);
    return reindexSyncedStudies(List.of(studyId)).getFirst();
  }

  /**
   * Up to {@code limit} studies after {@code afterStudyId}, all of them or those created or updated
   * at or after {@code since}; one transaction each, then one reindex for the page.
   */
  public StreamingOutput syncAllStudyAssets(
      User admin, Instant since, int afterStudyId, int limit) {
    List<Integer> found = studyDAO.findStudyIdsToSync(since, afterStudyId, limit + 1);
    List<Integer> studyIds = found.subList(0, Math.min(limit, found.size()));
    Integer nextAfterStudyId = found.size() > limit ? studyIds.getLast() : null;
    logInfo(
        "User %d resyncs the asset records of %d studies after study %d, since %s"
            .formatted(admin.getUserId(), studyIds.size(), afterStudyId, since));
    Gson gson = GsonUtil.getInstance();
    return output -> {
      Map<Integer, StudyAssetSync> results = new LinkedHashMap<>();
      List<Integer> synced = new ArrayList<>();
      for (Integer studyId : studyIds) {
        Optional<StudyAssetSync> failure = syncRecordsReportingFailure(studyId);
        failure.ifPresentOrElse(f -> results.put(studyId, f), () -> synced.add(studyId));
      }
      reindexSyncedStudies(synced).forEach(result -> results.put(result.studyId(), result));
      StudyAssetSync.Summary summary = summarize(results.values(), nextAfterStudyId);
      logInfo("Asset record resync finished: %s".formatted(summary));
      // A dropped connection must not leave the rest of a recovery run undone.
      for (Integer studyId : studyIds) {
        if (!writeLine(output, gson.toJson(results.get(studyId)))) {
          return;
        }
      }
      writeLine(output, gson.toJson(summary));
    };
  }

  /** Empty when the study's records synced; otherwise the failure to report. */
  private Optional<StudyAssetSync> syncRecordsReportingFailure(Integer studyId) {
    try {
      datasetServiceDAO.syncStudyAssets(studyId);
      return Optional.empty();
    } catch (RuntimeException e) {
      logWarn("Asset record resync of study %d failed".formatted(studyId), e);
      return Optional.of(
          e instanceof WebApplicationException w
              ? StudyAssetSync.failed(studyId, w.getResponse().getStatus(), w.getMessage())
              : StudyAssetSync.failed(studyId, 500, "Unexpected error; see the server log"));
    }
  }

  private static StudyAssetSync.Summary summarize(
      Collection<StudyAssetSync> results, Integer nextAfterStudyId) {
    int synced = 0;
    int failed = 0;
    int deleted = 0;
    int indexFailed = 0;
    for (StudyAssetSync result : results) {
      if (result.studyDeleted()) {
        deleted++;
      } else if (!result.synced()) {
        failed++;
      } else {
        synced++;
        if (result.index() == StudyAssetSync.IndexOutcome.FAILED) {
          indexFailed++;
        }
      }
    }
    return new StudyAssetSync.Summary(synced, failed, deleted, indexFailed, nextAfterStudyId);
  }

  /** Reindexes the synced studies' datasets in one request; a failed reindex keeps the sync. */
  private List<StudyAssetSync> reindexSyncedStudies(List<Integer> studyIds) {
    if (elasticSearchService.isIndexingDisabled()) {
      return studyIds.stream()
          .map(id -> StudyAssetSync.synced(id, StudyAssetSync.IndexOutcome.NOT_SENT))
          .toList();
    }
    Map<Integer, List<Integer>> datasetIds = new LinkedHashMap<>();
    try {
      studyIds.forEach(id -> datasetIds.put(id, studyDAO.findDatasetIdsByStudyId(id)));
    } catch (RuntimeException e) {
      logWarn("Unable to load the datasets of studies %s to reindex".formatted(studyIds), e);
      return studyIds.stream()
          .map(id -> StudyAssetSync.synced(id, StudyAssetSync.IndexOutcome.FAILED))
          .toList();
    }
    ElasticSearchService.Reindex reindex =
        elasticSearchService.reindexIndexedDatasets(
            datasetIds.values().stream().flatMap(List::stream).collect(Collectors.toSet()));
    return studyIds.stream()
        .map(id -> StudyAssetSync.synced(id, indexOutcome(datasetIds.get(id), reindex)))
        .toList();
  }

  private static StudyAssetSync.IndexOutcome indexOutcome(
      List<Integer> datasetIds, ElasticSearchService.Reindex reindex) {
    if (datasetIds.stream().noneMatch(reindex.sent()::contains)) {
      return StudyAssetSync.IndexOutcome.NOT_INDEXED;
    }
    return datasetIds.stream().anyMatch(reindex.failed()::contains)
        ? StudyAssetSync.IndexOutcome.FAILED
        : StudyAssetSync.IndexOutcome.UPDATED;
  }

  private boolean writeLine(OutputStream output, String json) {
    try {
      output.write((json + "\n").getBytes(StandardCharsets.UTF_8));
      output.flush();
      return true;
    } catch (IOException e) {
      logWarn("The asset record resync client disconnected", e);
      return false;
    }
  }

  public Study findStudy(Integer studyId) {
    return studyDAO.findStudyById(studyId);
  }

  /**
   * Loads a study for reading, or reports it absent.
   *
   * <p>Delegates to {@link #verifyStudyVisibilityAccess(Study, User)} rather than re-deciding: a
   * second gate over the same predicate used to answer 403 here and 404 there, so two routes over
   * the same study - its registration assets and its files - disagreed about whether a study the
   * caller may not read is forbidden or absent. A 403 also confirms the study exists, which is what
   * the visibility flag is meant to withhold.
   */
  public Study findStudyByIdForRead(User user, Integer studyId) {
    Study study = studyDAO.findStudyById(studyId);
    if (study == null) {
      throw new NotFoundException("Entity not found");
    }
    return redactRestrictedFiles(verifyStudyVisibilityAccess(study, user), user);
  }

  /**
   * The study as its page reads it, or reports it absent.
   *
   * <p>{@link #studyPageAccess(User, Study)} decides who reads it, which is wider than {@link
   * #findStudyByIdForRead(User, Integer)}: the study's registration, documents, comments, metrics
   * and assets still follow that one. A user whose only grant is a DAC of some of the study's
   * datasets gets the study with the ids of those datasets, and of the study's datasets that the
   * user created, only.
   *
   * @throws NotFoundException if the study does not exist or is hidden from the user, with the same
   *     message for both
   */
  public Study findStudyForPage(User user, Integer studyId) {
    Study study = studyDAO.findStudyById(studyId);
    StudyPageAccess access = requireStudyPageAccess(user, study);
    if (!access.wholeStudy()) {
      // Creating a dataset is a grant on that dataset, so a Member also keeps the ids of their own.
      Set<Integer> shown = new HashSet<>(access.datasetIds());
      shown.addAll(
          datasetDAO.findDatasetIdsByStudyIdAndCreateUserId(study.getStudyId(), user.getUserId()));
      study.getDatasetIds().retainAll(shown);
    }
    // The documents API gives a study's files only to a user canReadStudy admits, so a user this
    // wider rule admits gets no file metadata, whatever their role.
    return redactRestrictedFiles(study, canReadStudy(user, study) && mayRetrieveStudyFiles(user));
  }

  /**
   * The datasets of a study as its page reads them: each dataset still in the study for a user who
   * sees the whole study, and the datasets of the user's own DACs, with the datasets the user
   * created, for a user whose only grant is one of those DACs. See {@link #findStudyForPage(User,
   * Integer)}.
   *
   * <p>A user who created one of the study's datasets and has no other grant on the study gets the
   * same 404 as before, not that dataset.
   *
   * @throws NotFoundException if the study does not exist or is hidden from the user, with the same
   *     message for both
   */
  public List<Dataset> findStudyPageDatasets(User user, Integer studyId) {
    Study study = studyDAO.findStudyById(studyId);
    StudyPageAccess access = requireStudyPageAccess(user, study);
    if (study.getDatasetIds().isEmpty()) {
      return List.of();
    }
    // The documents API gives a dataset's files only to a user readBasis admits: here, one who
    // canReadStudy admits or who created the dataset. The others get no file metadata.
    boolean studyReadable = canReadStudy(user, study);
    // Only datasets still in this study are its datasets, as in findStudyDatasets.
    return datasetDAO.findDatasetsByIdList(new ArrayList<>(study.getDatasetIds())).stream()
        .filter(d -> Objects.equals(d.getStudyId(), study.getStudyId()))
        .filter(
            d ->
                access.wholeStudy()
                    || access.datasetIds().contains(d.getDatasetId())
                    || Objects.equals(d.getCreateUserId(), user.getUserId()))
        .map(
            d -> {
              if (studyReadable || Objects.equals(d.getCreateUserId(), user.getUserId())) {
                return redactRestrictedFiles(d, user);
              }
              d.setNihInstitutionalCertificationFile(null);
              return d;
            })
        .toList();
  }

  private StudyPageAccess requireStudyPageAccess(User user, Study study) {
    StudyPageAccess access = studyPageAccess(user, study);
    if (access == null) {
      throw new NotFoundException("Study not found");
    }
    return access;
  }

  public List<DatasetStudySummary> findAllDatasetStudySummaries(User user) {
    List<DatasetStudySummary> summaries = datasetDAO.findAllDatasetStudySummaries();
    return verifyPublicVisibilityAccess(summaries, user);
  }

  public Dataset approveDataset(Dataset dataset, User user, Boolean approval) {
    Boolean currentApprovalState = dataset.getDacApproval();
    Integer datasetId = dataset.getDatasetId();
    Dataset datasetReturn = dataset;
    // Only update and fetch the dataset if it hasn't already been approved
    // If it has, simply returned the dataset in the argument (which was already queried for in the
    // resource)
    if (currentApprovalState == null || !currentApprovalState) {
      DatasetServiceDAO.ApprovalUpdate update =
          datasetServiceDAO.updateDatasetApproval(
              datasetId, dataset.getDacId(), approval, user.getUserId());
      currentApprovalState = update.previous();
      try {
        if (!update.indexIds().isEmpty()) {
          elasticSearchService.indexDatasets(update.indexIds());
        }
      } catch (IOException | RuntimeException e) {
        logWarn("Error updating entry in ElasticSearch for dataset Id: %d".formatted(datasetId), e);
      }
      datasetReturn = datasetDAO.findDatasetWithoutFSOInformation(datasetId);
    } else {
      if (approval == null || !approval) {
        throw new IllegalArgumentException("Dataset is already approved");
      }
    }

    try {
      // if approval state changed
      if (!Objects.equals(currentApprovalState, approval)) {
        User creatorUser = dataset.getCreateUser();
        sendDatasetApprovalNotificationEmail(dataset, creatorUser, approval);
      }
    } catch (Exception e) {
      logException(
          "Unable to notifier Data Submitter of dataset approval status: %s"
              .formatted(dataset.getDatasetIdentifier()),
          e);
    }
    return datasetReturn;
  }

  private void sendDatasetApprovalNotificationEmail(Dataset dataset, User user, boolean approval)
      throws Exception {
    Dac dac = dacDAO.findById(dataset.getDacId());
    if (approval) {
      sendDatasetApprovedMessage(
          user, dac.getName(), dataset.getDatasetIdentifier(), dataset.getName());
    } else {
      if (dac.getEmail() != null) {
        String dacEmail = dac.getEmail();
        sendDatasetDeniedMessage(
            user, dac.getName(), dataset.getDatasetIdentifier(), dataset.getName(), dacEmail);
      } else {
        logWarn("Unable to send dataset denied email to DAC: " + dac.getDacId());
      }
    }
  }

  @VisibleForTesting
  protected void sendDatasetDeniedMessage(
      User user, String dacName, String datasetIdentifier, String datasetName, String dacEmail)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new DatasetDeniedMessage(user, dacName, datasetIdentifier, datasetName, dacEmail),
        user.getUserId());
  }

  @VisibleForTesting
  protected void sendDatasetApprovedMessage(
      User user, String dacName, String datasetIdentifier, String datasetName)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new DatasetApprovedMessage(user, dacName, datasetIdentifier, datasetName),
        user.getUserId());
  }

  public List<Dataset> findDatasetsByIds(User user, List<Integer> datasetIds) {
    return datasetDAO.findDatasetsByIdList(datasetIds).stream()
        .filter(d -> verifyPublicVisibilityAccess(d, user) != null)
        .map(d -> redactRestrictedFiles(d, user))
        .toList();
  }

  public List<Integer> findAllDatasetIds() {
    return datasetDAO.findAllDatasetIds();
  }

  /**
   * The datasets of a study that the caller may read, looked up from the study's dataset ids.
   *
   * <p>A study does not carry its datasets, only their ids, so callers that need the datasets ask
   * for them here. A caller who may read the study sees every dataset still in it. Otherwise each
   * dataset is filtered by {@link #verifyPublicVisibilityAccess(Dataset, User)}, so the caller sees
   * only the datasets they may read on their own.
   *
   * <p>The study must carry its dataset ids, so load it with {@link #findStudyByIdForRead} or
   * {@link #findStudy}, which read through {@code StudyDAO.findStudyById}. {@link
   * #requireReadableStudy} loads study details only, without dataset ids, and passing its result
   * here returns an empty list.
   */
  public List<Dataset> findStudyDatasets(User user, Study study) {
    if (study.getDatasetIds() == null || study.getDatasetIds().isEmpty()) {
      return List.of();
    }
    List<Dataset> datasets =
        datasetDAO.findDatasetsByIdList(new ArrayList<>(study.getDatasetIds()));
    // Only datasets still in this study are its datasets. One that moved to another study after the
    // ids were read is left out, however readable its new study is.
    //
    // The datasets come back without their study attached, so filtering each one on its own reads
    // the same study again per dataset. The study is already loaded: when the caller may read it,
    // every dataset still in it is readable for the same reason. Otherwise each is decided on its
    // own, which still lets a caller see a dataset they created.
    boolean studyReadable = canReadStudy(user, study);
    return datasets.stream()
        .filter(d -> Objects.equals(d.getStudyId(), study.getStudyId()))
        .filter(d -> studyReadable || verifyPublicVisibilityAccess(d, user) != null)
        .map(d -> redactRestrictedFiles(d, user))
        .toList();
  }

  /**
   * Removes the NIH Institutional Certification and the Alternative Data Sharing Plan from a
   * dataset that a user reads, unless that user can retrieve those documents.
   *
   * <p>A user who can read a dataset or study cannot always retrieve its documents. The documents
   * API in {@link FileStorageObjectService} gives them only to the roles in its read role sets, so
   * a user outside those roles must not see the file metadata either, the file name in particular.
   * The study also stores the plan's file name as a property, so that property goes too.
   *
   * <p>The rule must not be stricter than the role check on the NIH certification download, which
   * reads the file from {@link #findDatasetById(User, Integer)}.
   */
  private Dataset redactRestrictedFiles(Dataset dataset, User user) {
    if (dataset == null) {
      return null;
    }
    if (!hasAnyRole(user, FileStorageObjectService.DATASET_READ_ROLES)) {
      dataset.setNihInstitutionalCertificationFile(null);
    }
    redactRestrictedFiles(dataset.getStudy(), user);
    return dataset;
  }

  /**
   * See {@link #redactRestrictedFiles(Dataset, User)}. Older studies and plan uploads through
   * /api/document/study have the file but not the boolean property, so the property is set here
   * before the file is removed. All users then see the same plan flag in the registration schema.
   */
  private Study redactRestrictedFiles(Study study, User user) {
    return redactRestrictedFiles(study, mayRetrieveStudyFiles(user));
  }

  private static boolean mayRetrieveStudyFiles(User user) {
    return hasAnyRole(user, FileStorageObjectService.STUDY_READ_ROLES);
  }

  private Study redactRestrictedFiles(Study study, boolean mayRetrieveFiles) {
    if (study != null && !mayRetrieveFiles) {
      if (study.getAlternativeDataSharingPlan() != null) {
        study.getProperties().removeIf(p -> ALTERNATIVE_DATA_SHARING_PLAN.equals(p.getKey()));
        study.addProperty(
            new StudyProperty(ALTERNATIVE_DATA_SHARING_PLAN, Boolean.TRUE, PropertyType.Boolean));
      }
      study.setAlternativeDataSharingPlan(null);
      study.getProperties().removeIf(p -> alternativeDataSharingPlanFileName.equals(p.getKey()));
    }
    return study;
  }

  private static boolean hasAnyRole(User user, UserRoles... roles) {
    return Arrays.stream(roles).anyMatch(user::hasUserRole);
  }

  public List<ApprovedDataset> getApprovedDatasets(User user) {
    try {
      return datasetDAO.getApprovedDatasets(user.getUserId());
    } catch (Exception e) {
      logException(e);
      throw e;
    }
  }

  /**
   * This method is used to convert a dataset into a study if none exist, or if one does, to update
   * the dataset, study, and associated properties with new values. This is an admin function only.
   *
   * @param dataset The dataset
   * @param studyConversion Study Conversion object
   * @return Updated/created study
   */
  public Study convertDatasetToStudy(User user, Dataset dataset, StudyConversion studyConversion) {
    if (!user.hasUserRole(UserRoles.ADMIN)) {
      throw new NotAuthorizedException("Admin use only");
    }
    if (studyConversion == null) {
      throw new BadRequestException("Study conversion is required");
    }
    // StudyConversion has patch semantics: an omitted Data Use preserves the persisted value.
    if (studyConversion.getDataUse() != null) {
      DataUsePrimaryValidator.validate(studyConversion.getDataUse(), dataset.getAccessManagement());
    }
    // Translated before the transaction: the streaming ontology read closes the handle it uses.
    String translation =
        studyConversion.getDataUse() == null
            ? null
            : ontologyService.translateDataUse(
                studyConversion.getDataUse(), DataUseTranslationType.DATASET);
    Study target = studyDAO.findStudyByName(studyConversion.getName());
    Integer studyId =
        datasetServiceDAO.convertDatasetToStudy(
            dataset.getDatasetId(),
            target == null ? null : target.getStudyId(),
            studyConversion.getDacId(),
            () -> writeConversion(user, dataset, studyConversion, translation, target));
    // The conversion can change the study, so each of its indexed datasets is sent again.
    elasticSearchService.indexStudy(studyId);
    return studyDAO.findStudyById(studyId);
  }

  private Integer writeConversion(
      User user,
      Dataset requested,
      StudyConversion studyConversion,
      String translation,
      Study target) {
    // Read again under the lock, so the property and data use writes see the committed dataset.
    Dataset dataset = datasetDAO.findDatasetById(requested.getDatasetId());
    User submitter =
        studyConversion.getDataSubmitterEmail() == null
            ? null
            : userDAO.findUserByEmail(studyConversion.getDataSubmitterEmail());
    // Study updates:
    Integer studyId = updateStudyFromConversion(user, dataset, studyConversion, target, submitter);

    // Dataset updates
    if (studyConversion.getDacId() != null) {
      datasetDAO.updateDatasetDacId(dataset.getDatasetId(), studyConversion.getDacId());
    }
    if (studyConversion.getDataUse() != null) {
      DataUsePrimaryValidator.validate(studyConversion.getDataUse(), dataset.getAccessManagement());
      datasetServiceDAO.writeDatasetDataUse(
          user, dataset, studyConversion.getDataUse(), translation);
    }
    if (studyConversion.getDatasetName() != null) {
      datasetDAO.updateDatasetName(dataset.getDatasetId(), studyConversion.getDatasetName());
    }
    List<Dictionary> dictionaries = datasetDAO.getDictionaryTerms();
    // Handle "Phenotype/Indication"
    if (studyConversion.getPhenotype() != null) {
      legacyPropConversion(
          dictionaries,
          dataset,
          "Phenotype/Indication",
          null,
          PropertyType.String,
          studyConversion.getPhenotype());
    }

    // Handle "Species"
    if (studyConversion.getSpecies() != null) {
      legacyPropConversion(
          dictionaries,
          dataset,
          "Species",
          null,
          PropertyType.String,
          studyConversion.getSpecies());
    }

    if (studyConversion.getNumberOfParticipants() != null) {
      // Handle "# of participants"
      legacyPropConversion(
          dictionaries,
          dataset,
          "# of participants",
          "numberOfParticipants",
          PropertyType.Number,
          studyConversion.getNumberOfParticipants().toString());
    }

    // Handle "Data Location"
    if (studyConversion.getDataLocation() != null) {
      newPropConversion(
          dictionaries,
          dataset,
          "Data Location",
          "dataLocation",
          PropertyType.String,
          studyConversion.getDataLocation());
    }

    if (studyConversion.getUrl() != null) {
      // Handle "URL"
      newPropConversion(
          dictionaries, dataset, "URL", "url", PropertyType.String, studyConversion.getUrl());
    }

    if (submitter != null) {
      datasetDAO.updateDatasetCreateUserId(dataset.getDatasetId(), submitter.getUserId());
    }
    return studyId;
  }

  public Study updateStudyCustodians(User user, Integer studyId, String custodians) {
    logInfo(
        String.format(
            "User %s is updating custodians for study id: %s; custodians: %s",
            user.getEmail(), studyId, custodians));
    Study study = studyDAO.findStudyById(studyId);
    if (study == null) {
      throw new NotFoundException("Study not found");
    }
    Set<Integer> datasetIds = datasetServiceDAO.updateStudyCustodians(studyId, custodians);
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(datasetIds);
    datasets.forEach(dataset -> elasticSearchService.synchronizeDatasetInESIndex(dataset, false));
    return studyDAO.findStudyById(studyId);
  }

  /**
   * Ensure that all requested datasetIds exist in the user's list of accepted DAAs
   *
   * @param user The requesting User
   * @param datasetIds The list of dataset ids the user is requesting access to
   */
  public void enforceDAARestrictions(User user, List<Integer> datasetIds) {
    List<Integer> userDaaDatasetIds = daaDAO.findDaaDatasetIdsByUserId(user.getUserId());
    boolean containsAll = new HashSet<>(userDaaDatasetIds).containsAll(datasetIds);
    if (!containsAll) {
      throw new BadRequestException(
          "User does not have appropriate Data Access Agreements for provided datasets");
    }
  }

  public List<DatasetAuthorizationReader> getAuthorizationReaders(long datasetId) {
    return datasetAuthorizationReaderDAO.findAuthorizedReadersByDatasetId(datasetId);
  }

  /**
   * This method is used to synchronize a new dataset property with values from the study conversion
   *
   * @param dictionaries List<Dictionary>
   * @param dataset Dataset
   * @param dictionaryName Name to look for in dictionaries
   * @param schemaProperty Schema Property to look for in properties
   * @param propertyType Property Type of new value
   * @param propValue New property value
   */
  private void newPropConversion(
      List<Dictionary> dictionaries,
      Dataset dataset,
      String dictionaryName,
      String schemaProperty,
      PropertyType propertyType,
      String propValue) {
    Optional<DatasetProperty> maybeProp =
        dataset.getProperties().stream()
            .filter(p -> Objects.nonNull(p.getSchemaProperty()))
            .filter(p -> p.getSchemaProperty().equals(schemaProperty))
            .findFirst();
    if (maybeProp.isPresent()) {
      datasetDAO.updateDatasetProperty(
          dataset.getDatasetId(), maybeProp.get().getPropertyKey(), propValue);
    } else {
      dictionaries.stream()
          .filter(d -> d.getKey().equals(dictionaryName))
          .findFirst()
          .ifPresent(
              dictionary -> {
                DatasetProperty prop = new DatasetProperty();
                prop.setDatasetId(dataset.getDatasetId());
                prop.setPropertyKey(dictionary.getKeyId());
                prop.setSchemaProperty(schemaProperty);
                prop.setPropertyValue(propValue);
                prop.setPropertyType(propertyType);
                datasetDAO.insertDatasetProperties(List.of(prop));
              });
    }
  }

  /**
   * This method is used to synchronize a legacy dataset property with values from the study
   * conversion
   *
   * @param dictionaries List<Dictionary>
   * @param dataset Dataset
   * @param dictionaryName Name to look for in dictionaries
   * @param schemaProperty Schema Property to update if necessary
   * @param propertyType Property Type of new value
   * @param propValue New property value
   */
  private void legacyPropConversion(
      List<Dictionary> dictionaries,
      Dataset dataset,
      String dictionaryName,
      String schemaProperty,
      PropertyType propertyType,
      String propValue) {
    Optional<DatasetProperty> maybeProp =
        dataset.getProperties().stream()
            .filter(p -> p.getPropertyName().equals(dictionaryName))
            .findFirst();
    Optional<Dictionary> dictionary =
        dictionaries.stream().filter(d -> d.getKey().equals(dictionaryName)).findFirst();
    // Legacy property exists, update it.
    if (dictionary.isPresent() && maybeProp.isPresent()) {
      datasetDAO.updateDatasetProperty(
          dataset.getDatasetId(), dictionary.get().getKeyId(), propValue);
    }
    // Legacy property does not exist, but we have a valid dictionary term, so create it.
    else if (dictionary.isPresent()) {
      DatasetProperty prop = new DatasetProperty();
      prop.setDatasetId(dataset.getDatasetId());
      prop.setPropertyKey(dictionary.get().getKeyId());
      prop.setSchemaProperty(schemaProperty);
      prop.setPropertyValue(propValue);
      prop.setPropertyType(propertyType);
      datasetDAO.insertDatasetProperties(List.of(prop));
    }
    // Neither legacy property nor dictionary term does not exist, log a warning.
    else {
      logWarn("Unable to find dictionary term: " + dictionaryName);
    }
  }

  /**
   * Writes into the {@code target} study, the one with the conversion's name before the transaction
   * and the one it locked, read again here; a null target creates a new study.
   */
  private Integer updateStudyFromConversion(
      User user, Dataset dataset, StudyConversion studyConversion, Study target, User submitter) {
    Study study = null;
    if (target != null) {
      study = studyDAO.findStudyById(target.getStudyId());
      if (study == null) {
        throw new NotFoundException("Study not found");
      }
      if (!studyConversion.getName().equals(study.getName())) {
        throw new ConsentConflictException("The study was renamed during the conversion; retry");
      }
    }
    Integer studyId;
    Integer userId =
        (dataset.getCreateUserId() != null) ? dataset.getCreateUserId() : user.getUserId();
    Integer creatorId = submitter != null ? submitter.getUserId() : userId;
    // Create or update the study:
    if (study == null) {
      study = studyConversion.createNewStudyStub();
      studyId =
          studyDAO.insertStudy(
              study.getName(),
              study.getDescription(),
              study.getPiName(),
              study.getPiEmail(),
              study.getDataTypes(),
              study.getPublicVisibility(),
              creatorId,
              UUID.randomUUID());
      study.setStudyId(studyId);
    } else {
      studyId = study.getStudyId();
      // A study conversion carries no PI detail columns, so keep the stored ones.
      studyDAO.updateStudy(
          study.getStudyId(),
          studyConversion.getName(),
          studyConversion.getDescription(),
          studyConversion.getPiName(),
          studyConversion.getPiEmail(),
          study.getPiInstitution() == null ? null : study.getPiInstitution().getId(),
          study.getPiOrcid(),
          study.getPiLinkedinUrl(),
          study.getPiWebsiteUrl(),
          studyConversion.getDataTypes(),
          studyConversion.getPublicVisibility(),
          userId);
    }
    datasetDAO.updateStudyId(dataset.getDatasetId(), studyId);

    // Create or update study properties:
    Set<StudyProperty> existingProps = studyDAO.findStudyById(studyId).getProperties();
    // If we don't have any props, we need to add all of the new ones
    if (existingProps == null || existingProps.isEmpty()) {
      studyConversion.getStudyProperties().stream()
          .filter(Objects::nonNull)
          .forEach(
              p ->
                  studyDAO.insertStudyProperty(
                      studyId, p.getKey(), p.getType().toString(), p.getValue().toString()));
    } else {
      // Study props to add:
      studyConversion.getStudyProperties().stream()
          .filter(Objects::nonNull)
          .filter(p -> existingProps.stream().noneMatch(ep -> ep.getKey().equals(p.getKey())))
          .forEach(
              p ->
                  studyDAO.insertStudyProperty(
                      studyId, p.getKey(), p.getType().toString(), p.getValue().toString()));
      // Study props to update:
      studyConversion.getStudyProperties().stream()
          .filter(Objects::nonNull)
          .filter(p -> existingProps.stream().anyMatch(ep -> ep.getKey().equals(p.getKey())))
          .forEach(
              p ->
                  studyDAO.updateStudyProperty(
                      studyId, p.getKey(), p.getType().toString(), p.getValue().toString()));
    }
    return studyId;
  }

  public DatasetAuthorizationReader addAuthorizedReader(long id, long userId, long operatorId) {
    long recordId =
        datasetAuthorizationReaderDAO.addAuthorizedReaderToDataset(id, userId, operatorId);
    return datasetAuthorizationReaderDAO.findAuthorizedReaderByRecordId(recordId);
  }

  public boolean isAuthorizedToListUsers(Integer datasetId, Integer userId) {
    return !Objects.isNull(
        datasetAuthorizationReaderDAO.findAuthorizedReadersByDatasetIdAndUserId(datasetId, userId));
  }

  public void removeAuthorizedAccessReader(long datasetId, long userId) {
    datasetAuthorizationReaderDAO.deleteByDatasetAndUserId(datasetId, userId);
  }

  public Study patchStudy(Integer studyId, User user, StudyPatch patch) {
    try {
      Study study = studyDAO.findStudyById(studyId);
      datasetServiceDAO.patchStudy(study, user, patch);
      elasticSearchService.indexStudy(studyId);
      return studyDAO.findStudyById(studyId);
    } catch (WebApplicationException ex) {
      // A rejected patch is the caller's problem, not a server fault: re-wrapping it here turned
      // "PI institution 999999 does not exist" into an opaque 500.
      throw ex;
    } catch (Exception ex) {
      if (ExceptionUtils.getThrowableList(ex).stream()
          .anyMatch(t -> t instanceof SQLException e && "40P01".equals(e.getSQLState()))) {
        throw new ConsentConflictException("Another change held the same data. Try again.");
      }
      logException(ex);
      throw new InternalServerErrorException(
          "An error occurred patching study %s".formatted(studyId));
    }
  }
}
