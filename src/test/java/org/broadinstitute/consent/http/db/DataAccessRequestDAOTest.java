package org.broadinstitute.consent.http.db;

import static org.broadinstitute.consent.http.service.DataAccessRequestService.EXPIRE_NOTICE_INTERVAL;
import static org.broadinstitute.consent.http.service.DataAccessRequestService.EXPIRE_WARN_INTERVAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.ElectionStatus;
import org.broadinstitute.consent.http.enumeration.ElectionType;
import org.broadinstitute.consent.http.enumeration.EmailType;
import org.broadinstitute.consent.http.enumeration.VoteType;
import org.broadinstitute.consent.http.models.CloseoutSupplement;
import org.broadinstitute.consent.http.models.DarCollection;
import org.broadinstitute.consent.http.models.DarMetricsSummary;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.Election;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.Vote;
import org.broadinstitute.consent.http.models.mail.MailMessageInsert;
import org.jdbi.v3.core.JdbiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DataAccessRequestDAOTest extends DAOTestHelper {

  /** Free text the read path used to destroy: once unescaped, the quote ended the string early. */
  private static final String QUOTED_FREE_TEXT =
      "PI said \"no resale\" applies; see C:\\temp\\notes.";

  private static DataAccessRequestData createDataAccessRequestData() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setProjectTitle("Project Title: " + randomAlphabetic(50));
    data.setHmb(true);
    data.setMethods(false);
    return data;
  }

  @Test
  void testFindAll() {
    List<DataAccessRequest> dars = dataAccessRequestDAO.findAllDataAccessRequests();
    assertTrue(dars.isEmpty());

    DataAccessRequest collectionDar = createDataAccessRequestV3();
    DarCollection collection =
        darCollectionDAO.findDARCollectionByCollectionId(collectionDar.getCollectionId());
    createDraftDataAccessRequest();
    List<DataAccessRequest> newDars = dataAccessRequestDAO.findAllDataAccessRequests();
    assertFalse(newDars.isEmpty());
    assertEquals(collection.getDars().size(), newDars.size());
  }

  @Test
  void testFindAllDrafts() {
    List<DataAccessRequest> dars = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertTrue(dars.isEmpty());

    createDataAccessRequestV3();
    DataAccessRequest draft = createDraftDataAccessRequest();
    Dataset d1 = createDARDAOTestDataset();
    Dataset d2 = createDARDAOTestDataset();
    dataAccessRequestDAO.insertDARDatasetRelation(draft.getReferenceId(), d1.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(draft.getReferenceId(), d2.getDatasetId());
    List<DataAccessRequest> newDars = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertFalse(newDars.isEmpty());
    assertEquals(1, newDars.size());
    assertTrue(newDars.getFirst().getDraft());
    assertNull(newDars.getFirst().getDarCode());
    assertFalse(newDars.getFirst().getProgressReport());
  }

  @Test
  void testFindAllDraftsByUserId() {
    DataAccessRequest dar = createDraftDataAccessRequest();
    Dataset d1 = createDARDAOTestDataset();
    Dataset d2 = createDARDAOTestDataset();
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), d1.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), d2.getDatasetId());

    List<DataAccessRequest> newDars = dataAccessRequestDAO.findAllDraftsByUserId(dar.getUserId());
    assertFalse(newDars.isEmpty());
    assertEquals(1, newDars.size());
    assertNull(newDars.getFirst().getDarCode());

    List<DataAccessRequest> missingDars = dataAccessRequestDAO.findAllDraftsByUserId(0);
    assertTrue(missingDars.isEmpty());
  }

  @Test
  void updateDraftToNonDraft() {
    DataAccessRequest dar = createDraftDataAccessRequest();

    List<DataAccessRequest> draftDars1 = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertFalse(draftDars1.isEmpty());
    assertEquals(1, draftDars1.size());
    DataAccessRequestData darData = draftDars1.getFirst().getData();
    Integer collectionId = createDarCollection().getDarCollectionId();
    dataAccessRequestDAO.updateDraftToSubmittedForCollection(collectionId, dar.getReferenceId());
    dataAccessRequestDAO.updateDataByReferenceId(
        dar.referenceId, dar.userId, darData, randomAlphabetic(10));
    List<DataAccessRequest> draftDars2 = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertTrue(draftDars2.isEmpty());
    DataAccessRequest submitted = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertFalse(submitted.getDraft());
    assertEquals(collectionId, submitted.getCollectionId());
  }

  @Test
  void updateNonDraftToDraft() {
    DataAccessRequest dar = createDataAccessRequestV3();

    List<DataAccessRequest> draftDars1 = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertTrue(draftDars1.isEmpty());

    dataAccessRequestDAO.updateDataToDraftByReferenceId(
        dar.getReferenceId(), dar.userId, dar.getData());
    List<DataAccessRequest> draftDars2 = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertFalse(draftDars2.isEmpty());
    assertEquals(1, draftDars2.size());
    assertEquals(dar.getDarCode(), draftDars2.getFirst().getDarCode());
  }

  @Test
  void updateDraftToNonDraftByCollectionId() {
    DarCollection darColl = createDarCollection();
    DataAccessRequest dar = new ArrayList<>(darColl.getDars().values()).getFirst();

    dataAccessRequestDAO.updateDataToDraftByReferenceId(dar.referenceId, dar.userId, dar.getData());
    dar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    DataAccessRequestData darData = dar.getData();
    dataAccessRequestDAO.updateDraftToSubmittedForCollection(
        dar.getCollectionId(), dar.getReferenceId());
    dataAccessRequestDAO.updateDataByReferenceId(
        dar.referenceId, dar.userId, darData, randomAlphabetic(10));
    dar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertFalse(dar.getDraft());
    Timestamp expectedTimestamp =
        new Timestamp(
            dar.getSubmissionDate().getTime() + DataAccessRequest.EXPIRATION_DURATION_MILLIS);
    assertEquals(expectedTimestamp, dar.getExpiresAt());
    assertNotNull(dar.getDarCode());
  }

  @Test
  void testDataAccessRequestSubmissionDateAbsent() {
    DarCollection darColl = createDarCollection();
    DataAccessRequest dar = new ArrayList<>(darColl.getDars().values()).getFirst();

    dataAccessRequestDAO.updateDataToDraftByReferenceId(dar.referenceId, dar.userId, dar.getData());
    dar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertNull(dar.getSubmissionDate());
    assertTrue(dar.getDraft());
    assertFalse(dar.getExpired());
    assertNull(dar.getExpiresAt());
  }

  @Test
  void testDataAccessRequestSubmissionDatePresent() {
    DarCollection darColl = createDarCollection();
    DataAccessRequest dar = new ArrayList<>(darColl.getDars().values()).getFirst();

    dataAccessRequestDAO.updateDataByReferenceId(
        dar.referenceId, dar.userId, dar.getData(), randomAlphabetic(10));
    dar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertFalse(dar.getDraft());
    assertFalse(dar.getExpired());
    Timestamp expectedTimestamp =
        new Timestamp(
            dar.getSubmissionDate().getTime() + DataAccessRequest.EXPIRATION_DURATION_MILLIS);
    assertEquals(expectedTimestamp, dar.getExpiresAt());
  }

  @Test
  void updateNonDraftToDraftByCollectionId() {
    DarCollection darColl = createDarCollection();
    DataAccessRequest dar = new ArrayList<>(darColl.getDars().values()).getFirst();

    dar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertFalse(dar.getDraft());
    dataAccessRequestDAO.updateDataToDraftByReferenceId(dar.referenceId, dar.userId, dar.getData());
    dar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertTrue(dar.getDraft());
    assertNull(dar.getSubmissionDate());
    assertFalse(dar.getExpired());
    assertNull(dar.getExpiresAt());
  }

  @Test
  void testCreate() {
    User user = createUserWithInstitution();
    String darCode = uniqueDarCode();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(darCode, user.getUserId(), new Date());
    DataAccessRequest dar = createDataAccessRequest(user.getUserId(), collectionId);
    Dataset d1 = createDARDAOTestDataset();
    Dataset d2 = createDARDAOTestDataset();
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), d1.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), d2.getDatasetId());
    DataAccessRequest foundDar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertNotNull(foundDar);
    assertNotNull(foundDar.getData());
    assertTrue(foundDar.getDatasetIds().contains(d1.getDatasetId()));
    assertTrue(foundDar.getDatasetIds().contains(d2.getDatasetId()));
  }

  @Test
  void testFindByReferenceIdIncludesAdminDarNotes() {
    DataAccessRequest dar = createDataAccessRequestV3();
    String adminDarNote = "Administrative note";
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    "UPDATE data_access_request SET admin_dar_notes = :note WHERE reference_id = :referenceId")
                .bind("note", adminDarNote)
                .bind("referenceId", dar.getReferenceId())
                .execute());

    DataAccessRequest foundDar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertNotNull(foundDar);
    assertEquals(adminDarNote, foundDar.getAdminDarNotes());
  }

  @Test
  void testFindByReferenceIds() {
    DataAccessRequest dar1 = createDataAccessRequestV3();
    DataAccessRequest dar2 = createDataAccessRequestV3();
    DataAccessRequest dar3 = createDataAccessRequestV3();
    List<String> referenceIds =
        Arrays.asList(dar1.getReferenceId(), dar2.getReferenceId(), dar3.getReferenceId());

    List<DataAccessRequest> dars = dataAccessRequestDAO.findByReferenceIds(referenceIds);
    assertNotNull(dars);
    assertFalse(dars.isEmpty());
    assertEquals(3, dars.size());
    dars.forEach(dar -> assertNotNull(dar.getDarCode()));
    dars.forEach(dar -> assertNull(dar.getParentId()));
  }

  @Test
  void testUpdateByReferenceId() {
    DataAccessRequest dar = createDataAccessRequestV3();
    User user = createUser();
    String rus = randomAlphabetic(10);
    dar.getData().setRus(rus);
    dar.getData().setValidRestriction(false);
    dataAccessRequestDAO.updateDataByReferenceId(
        dar.getReferenceId(), user.getUserId(), dar.getData(), randomAlphabetic(10));
    DataAccessRequest updatedDar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertEquals(rus, updatedDar.getData().getRus());
    assertFalse(updatedDar.getData().getValidRestriction());
  }

  @Test
  void testInsertDataAccessRequestWritesNowToEveryDate() {
    Integer collectionId = createDarCollection().getDarCollectionId();
    User user = createUser();
    String referenceId = UUID.randomUUID().toString();

    Instant transactionNow =
        writeInTransaction(
            () ->
                dataAccessRequestDAO.insertDataAccessRequest(
                    collectionId,
                    referenceId,
                    user.getUserId(),
                    new DataAccessRequestData(),
                    randomAlphabetic(10)));

    DataAccessRequest stored = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertEquals(transactionNow, stored.getCreateDate().toInstant());
    assertEquals(transactionNow, stored.getSubmissionDate().toInstant());
    assertEquals(transactionNow, stored.getUpdateDate().toInstant());
  }

  @Test
  void testInsertDraftDataAccessRequestWritesNowToCreateAndUpdateDates() {
    User user = createUser();
    String referenceId = UUID.randomUUID().toString();

    Instant transactionNow =
        writeInTransaction(
            () ->
                dataAccessRequestDAO.insertDraftDataAccessRequest(
                    referenceId, user.getUserId(), new DataAccessRequestData()));

    DataAccessRequest stored = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertEquals(transactionNow, stored.getCreateDate().toInstant());
    assertEquals(transactionNow, stored.getUpdateDate().toInstant());
    assertNull(stored.getSubmissionDate());
  }

  @Test
  void testUpdateDataByReferenceIdWritesNowToUpdateDateOnly() {
    DataAccessRequest dar = createDataAccessRequestV3();
    setDarDates(dar.getReferenceId(), FIXED_DATE, FIXED_DATE, FIXED_DATE);

    Instant transactionNow =
        writeInTransaction(
            () ->
                dataAccessRequestDAO.updateDataByReferenceId(
                    dar.getReferenceId(), dar.getUserId(), dar.getData(), randomAlphabetic(10)));

    DataAccessRequest stored = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertEquals(transactionNow, stored.getUpdateDate().toInstant());
    assertEquals(FIXED_INSTANT, stored.getSubmissionDate().toInstant());
    assertEquals(FIXED_INSTANT, stored.getCreateDate().toInstant());
  }

  @Test
  void testUpdateDataToDraftByReferenceId() {
    DataAccessRequest dar = createDataAccessRequestV3();
    setDarDates(dar.getReferenceId(), FIXED_DATE, FIXED_DATE, FIXED_DATE);
    String rus = randomAlphabetic(10);
    dar.getData().setRus(rus);

    Instant transactionNow =
        writeInTransaction(
            () ->
                dataAccessRequestDAO.updateDataToDraftByReferenceId(
                    dar.getReferenceId(), dar.getUserId(), dar.getData()));

    DataAccessRequest stored = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertTrue(stored.getDraft());
    assertNull(stored.getSubmissionDate());
    assertNull(stored.getEraCommonsId());
    assertEquals(rus, stored.getData().getRus());
    assertEquals(transactionNow, stored.getUpdateDate().toInstant());
    assertEquals(FIXED_INSTANT, stored.getCreateDate().toInstant());
  }

  @Test
  void testUpdateDraftToSubmittedForCollectionWritesNowToSubmissionDate() {
    DataAccessRequest draft = createDraftDataAccessRequest();
    Integer collectionId = createDarCollection().getDarCollectionId();

    Instant transactionNow =
        writeInTransaction(
            () ->
                dataAccessRequestDAO.updateDraftToSubmittedForCollection(
                    collectionId, draft.getReferenceId()));

    DataAccessRequest stored = dataAccessRequestDAO.findByReferenceId(draft.getReferenceId());
    assertEquals(transactionNow, stored.getSubmissionDate().toInstant());
  }

  /**
   * Runs the write in a transaction and returns that transaction's NOW(). An on-demand DAO joins
   * the open transaction, so NOW() here is the value that the write stores.
   */
  private static Instant writeInTransaction(Runnable write) {
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    jdbi.useTransaction(
        h -> {
          transactionNow.set(
              h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
          write.run();
        });
    return transactionNow.get();
  }

  @Test
  void testUnsupportedUnicodeDarInsert() {
    String unsupportedUnicode = "\u0000";
    DarCollection collection = createDarCollection();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setRus(String.format(" unsupported unicode characters: %s ", unsupportedUnicode));
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDataAccessRequest(
        collection.getDarCollectionId(),
        referenceId,
        collection.getCreateUserId(),
        data,
        randomAlphabetic(10));
    DataAccessRequest dar = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertNotNull(dar);
    assertFalse(dar.getData().getRus().contains(unsupportedUnicode));
  }

  @Test
  void testUnsupportedUnicodeDarUpdate() {
    String unsupportedUnicode = "\u0000";
    DarCollection collection = createDarCollection();
    DataAccessRequest dar = collection.getDars().values().stream().findFirst().orElse(null);
    assertNotNull(dar);

    String rus = randomAlphabetic(10);
    dar.getData().setRus(rus + String.format(" %s ", unsupportedUnicode));
    dataAccessRequestDAO.updateDataByReferenceId(
        dar.getReferenceId(), collection.getCreateUserId(), dar.getData(), randomAlphabetic(10));

    DataAccessRequest updatedDar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertNotNull(updatedDar);
    assertFalse(updatedDar.getData().getRus().contains(unsupportedUnicode));
  }

  @Test
  void testUnsupportedUnicodeDraftDar() {
    String unsupportedUnicode = "\u0000";
    User user = createUser();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setRus(String.format(" unsupported unicode characters: %s ", unsupportedUnicode));
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDraftDataAccessRequest(referenceId, user.getUserId(), data);
    DataAccessRequest dar = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertNotNull(dar);
    assertFalse(dar.getData().getRus().contains(unsupportedUnicode));
  }

  @Test
  void testInsertDraftDataAccessRequest() {
    DataAccessRequest dar = createDraftDataAccessRequest();
    assertNotNull(dar);
  }

  @Test
  void testInsertVersion3() {
    DataAccessRequest dar = createDataAccessRequestV3();
    assertNotNull(dar);
  }

  @Test
  void testDeleteByCollectionId() {
    // creates a dar with a collection ID (also creates a DarCollection)
    DataAccessRequest dar = createDataAccessRequestV3();
    DataAccessRequest returned = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertNotNull(returned);
    assertEquals(dar.getId(), returned.getId());
    dataAccessRequestDAO.deleteByCollectionId(dar.getCollectionId());
    DataAccessRequest returnedAfter = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());
    assertNull(returnedAfter);
  }

  @Test
  void testCancelDeleteByCollectionIds() {
    DataAccessRequest dar1 = createDataAccessRequestV3();
    DataAccessRequest dar2 = createDataAccessRequestV3();

    List<String> referenceIds = new ArrayList<>();
    referenceIds.add(dar1.getReferenceId());
    referenceIds.add(dar2.getReferenceId());

    dataAccessRequestDAO.cancelByReferenceIds(referenceIds);

    DataAccessRequest updatedDar1 = dataAccessRequestDAO.findByReferenceId(dar1.getReferenceId());
    DataAccessRequest updatedDar2 = dataAccessRequestDAO.findByReferenceId(dar2.getReferenceId());

    assertEquals(dar1.getReferenceId(), updatedDar1.getReferenceId());
    assertEquals(dar2.getReferenceId(), updatedDar2.getReferenceId());

    assertEquals("Canceled", updatedDar1.getData().getStatus());
    assertEquals("Canceled", updatedDar2.getData().getStatus());

    assertNotNull(updatedDar1.getData().getHmb());
    assertNotNull(updatedDar2.getData().getHmb());
    assertEquals(dar1.getData().getHmb(), updatedDar1.getData().getHmb());
    assertEquals(dar2.getData().getHmb(), updatedDar2.getData().getHmb());

    assertNotNull(updatedDar1.getData().getMethods());
    assertNotNull(updatedDar2.getData().getMethods());
    assertEquals(dar1.getData().getMethods(), updatedDar1.getData().getMethods());
    assertEquals(dar2.getData().getMethods(), updatedDar2.getData().getMethods());
  }

  @Test
  void testUpdateDraftToSubmittedForCollection() {
    DarCollection collection = createDarCollection();
    DataAccessRequest draft = createDraftDataAccessRequest();
    String referenceId = draft.getReferenceId();
    Integer collectionId = collection.getDarCollectionId();
    dataAccessRequestDAO.updateDraftToSubmittedForCollection(collectionId, referenceId);
    DataAccessRequest updatedDraft = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertFalse(updatedDraft.getDraft());
    assertEquals(collectionId, updatedDraft.getCollectionId());
  }

  @Test
  void testArchiveByReferenceIdsStatusChange() {
    DataAccessRequest dar = createDataAccessRequestV3();
    List<String> referenceIds = List.of(dar.getReferenceId());
    dataAccessRequestDAO.cancelByReferenceIds(referenceIds);
    DataAccessRequest canceledDar = dataAccessRequestDAO.findByReferenceId(dar.getReferenceId());

    assertEquals(dar.getReferenceId(), canceledDar.getReferenceId());
    assertEquals("Canceled", canceledDar.getData().getStatus());
    assertNotNull(canceledDar.getData().getHmb());
    assertEquals(dar.getData().getHmb(), canceledDar.getData().getHmb());
    assertNotNull(canceledDar.getData().getMethods());
    assertEquals(dar.getData().getMethods(), canceledDar.getData().getMethods());
  }

  protected DataAccessRequest createDAR(User user, Dataset dataset, String darCode) {
    return createDAR(user, dataset, darCode, new Timestamp(new Date().getTime()));
  }

  protected DataAccessRequest createExpiredDAR(User user, Dataset dataset, String darCode) {
    Instant now = Instant.now();
    Instant overAYearAgo = now.minus(370, ChronoUnit.DAYS);
    return createDAR(user, dataset, darCode, new Timestamp(overAYearAgo.toEpochMilli()));
  }

  // local method to create a DAR
  protected DataAccessRequest createDAR(
      User user, Dataset dataset, String darCode, Timestamp submissionDate) {
    var now = new Timestamp(new Date().getTime());
    Integer collectionId = darCollectionDAO.insertDarCollection(darCode, user.getUserId(), now);
    DataAccessRequest testDar = new DataAccessRequest();
    testDar.setCollectionId(collectionId);
    testDar.setReferenceId(UUID.randomUUID().toString());
    testDar.setUserId(user.getUserId());
    testDar.setCreateDate(now);
    testDar.setSubmissionDate(submissionDate);
    testDar.setUpdateDate(now);
    DataAccessRequestData contents = new DataAccessRequestData();
    testDar.setData(contents);
    dataAccessRequestDAO.insertDataAccessRequest(
        testDar.getCollectionId(),
        testDar.getReferenceId(),
        testDar.getUserId(),
        testDar.getData(),
        randomAlphabetic(10));
    setDarDates(
        testDar.getReferenceId(),
        testDar.getCreateDate(),
        testDar.getSubmissionDate(),
        testDar.getUpdateDate());
    dataAccessRequestDAO.insertDARDatasetRelation(testDar.getReferenceId(), dataset.getDatasetId());
    return dataAccessRequestDAO.findByReferenceId(testDar.getReferenceId());
  }

  // local method to create a Draft DAR
  protected DataAccessRequest createDraftDAR(User user) {
    DataAccessRequestData contents = new DataAccessRequestData();
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDraftDataAccessRequest(referenceId, user.getUserId(), contents);
    return dataAccessRequestDAO.findByReferenceId(referenceId);
  }

  // findAllDataAccessRequests should exclude archived DARs
  @Test
  void testFindAllArchived() {
    List<DataAccessRequest> dars = dataAccessRequestDAO.findAllDataAccessRequests();
    assertTrue(dars.isEmpty());

    String darCode = uniqueDarCode();
    Dataset dataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    DataAccessRequest testDar = createDAR(user, dataset, darCode);
    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar.getReferenceId()));
    List<DataAccessRequest> returnedDARs = dataAccessRequestDAO.findAllDataAccessRequests();
    assertTrue(returnedDARs.isEmpty());
  }

  // findAllDataAccessRequests should exclude archived DARs
  // test case with two DARs
  @Test
  void testFindAllFilterArchived() {
    User user = createUserWithInstitution();

    String darCode1 = uniqueDarCode();
    String darCode2 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    Dataset dataset2 = createDARDAOTestDataset();

    DataAccessRequest testDar1 = createDAR(user, dataset1, darCode1);
    createDAR(user, dataset2, darCode2);
    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar1.getReferenceId()));
    List<DataAccessRequest> returnedDARs = dataAccessRequestDAO.findAllDataAccessRequests();
    assertEquals(1, returnedDARs.size());
    assertNotNull(returnedDARs.getFirst().getDarCode());
  }

  // See: https://broadworkbench.atlassian.net/browse/DUOS-2182
  @Test
  void testEnsureOnlyDataAccessRequestsByDatasetIdReturnsJustForSpecificDatasetId() {
    String darCode1 = uniqueDarCode();
    String darCode2 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    Dataset dataset2 = createDARDAOTestDataset();
    User user1 = createUser();
    User user2 = createUser();
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1);
    DataAccessRequest testDar2 = createDAR(user2, dataset2, darCode2);

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), e1.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    Election e2 = createDataAccessElection(testDar2.getReferenceId(), dataset2.getDatasetId());
    Vote v2 = createVote(dataset2.getCreateUserId(), e2.getElectionId(), VoteType.RADAR_APPROVE);
    now = new Date();
    updateVote(true, "", now, v2.getVoteId(), false, e2.getElectionId(), now, false);

    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId());
    assertEquals(1, dars.size());
    assertTrue(dars.getFirst().getDatasetIds().contains(dataset1.getDatasetId()));
    assertEquals(darCode1, dars.getFirst().getDarCode());

    List<DataAccessRequest> returnedDARs =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset2.getDatasetId());
    assertEquals(1, returnedDARs.size());
    assertTrue(returnedDARs.getFirst().getDatasetIds().contains(dataset2.getDatasetId()));
    assertEquals(darCode2, returnedDARs.getFirst().getDarCode());
  }

  @Test
  void testFindAllApprovedDataAccessRequestsByDatasetId() {
    String darCode1 = uniqueDarCode();
    String darCode2 = uniqueDarCode();
    String darCode3 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    Dataset dataset2 = createDARDAOTestDataset();

    assertTrue(dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).isEmpty());
    assertTrue(dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset2.getDatasetId()).isEmpty());

    User user1 = createUserWithInstitution();
    User user2 = createUserWithInstitution();
    User user3 = createUserWithInstitution();
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1);
    DataAccessRequest testDar2 = createDAR(user2, dataset2, darCode2);
    DataAccessRequest testDar3 = createDAR(user3, dataset2, darCode3);
    assertTrue(dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).isEmpty());
    assertTrue(dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset2.getDatasetId()).isEmpty());

    assertEquals(
        0, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset2.getDatasetId()).size());

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), e1.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    Election e2 = createDataAccessElection(testDar2.getReferenceId(), dataset2.getDatasetId());
    Vote v2 = createFinalVote(dataset2.getCreateUserId(), e2.getElectionId());
    now = new Date();
    updateVote(true, "", now, v2.getVoteId(), false, e2.getElectionId(), now, false);

    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());
    assertEquals(
        testDar1.getUserId(),
        dataAccessRequestDAO
            .findApprovedDARsByDatasetId(dataset1.getDatasetId())
            .getFirst()
            .getUserId());
    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset2.getDatasetId()).size());
    assertEquals(
        testDar2.getUserId(),
        dataAccessRequestDAO
            .findApprovedDARsByDatasetId(dataset2.getDatasetId())
            .getFirst()
            .getUserId());

    Election e3 = createDataAccessElection(testDar3.getReferenceId(), dataset2.getDatasetId());
    Vote v3 = createFinalVote(dataset2.getCreateUserId(), e3.getElectionId());
    now = new Date();
    updateVote(true, "", now, v3.getVoteId(), false, e3.getElectionId(), now, false);

    List<DataAccessRequest> approvedDars =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset2.getDatasetId());
    List<Integer> approvedDarIds = approvedDars.stream().map(DataAccessRequest::getId).toList();
    assertEquals(2, approvedDarIds.size());
    assertTrue(approvedDarIds.contains(testDar3.getId()));
    assertTrue(approvedDarIds.contains(testDar2.getId()));
    assertFalse(approvedDarIds.contains(testDar1.getId()));
  }

  @Test
  void testFindAllDatasetApprovalsByDar() {
    String darCode1 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    Dataset dataset2 = createDARDAOTestDataset();
    Dataset dataset3 = createDARDAOTestDataset();

    User user1 = createUserWithInstitution();
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1);
    dataAccessRequestDAO.insertDARDatasetRelation(
        testDar1.getReferenceId(), dataset2.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        testDar1.getReferenceId(), dataset3.getDatasetId());

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createVote(dataset1.getCreateUserId(), e1.getElectionId(), VoteType.RADAR_APPROVE);

    Election e2 = createDataAccessElection(testDar1.getReferenceId(), dataset2.getDatasetId());
    Vote v2 = createFinalVote(dataset2.getCreateUserId(), e2.getElectionId());

    Election e3 = createDataAccessElection(testDar1.getReferenceId(), dataset3.getDatasetId());
    Vote v3 = createFinalVote(dataset3.getCreateUserId(), e3.getElectionId());

    Date now = new Date();

    assertTrue(dataAccessRequestDAO.findDatasetApprovalsByDar(testDar1.getReferenceId()).isEmpty());

    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    Set<Integer> approvedDatasetIds =
        dataAccessRequestDAO.findDatasetApprovalsByDar(testDar1.getReferenceId());
    assertEquals(1, approvedDatasetIds.size());
    assertTrue(approvedDatasetIds.contains(dataset1.getDatasetId()));

    updateVote(true, "", now, v2.getVoteId(), false, e2.getElectionId(), now, false);

    approvedDatasetIds = dataAccessRequestDAO.findDatasetApprovalsByDar(testDar1.getReferenceId());

    assertEquals(2, approvedDatasetIds.size());
    assertTrue(approvedDatasetIds.contains(dataset1.getDatasetId()));
    assertTrue(approvedDatasetIds.contains(dataset2.getDatasetId()));

    updateVote(false, "", now, v3.getVoteId(), false, e3.getElectionId(), now, false);

    approvedDatasetIds = dataAccessRequestDAO.findDatasetApprovalsByDar(testDar1.getReferenceId());

    assertEquals(2, approvedDatasetIds.size());
    assertTrue(approvedDatasetIds.contains(dataset1.getDatasetId()));
    assertTrue(approvedDatasetIds.contains(dataset2.getDatasetId()));
  }

  @Test
  void testFindAllDatasetApprovalsByDars_IncludesExpired() {
    String darCode1 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();

    User user1 = createUserWithInstitution();
    DataAccessRequest testDar1 = createExpiredDAR(user1, dataset1, darCode1);
    dataAccessRequestDAO.insertDARDatasetRelation(
        testDar1.getReferenceId(), dataset1.getDatasetId());

    Election election =
        createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), election.getElectionId());

    Date now = new Date();

    updateVote(true, "", now, v1.getVoteId(), false, election.getElectionId(), now, false);

    Set<Integer> approvedDatasetIds =
        dataAccessRequestDAO.findDatasetApprovalsByDar(testDar1.getReferenceId());
    assertEquals(1, approvedDatasetIds.size());
    assertTrue(approvedDatasetIds.contains(dataset1.getDatasetId()));
  }

  // A canceled DAR's approval doesn't count, even when elections were opened after the cancel.
  @Test
  void testFindDatasetApprovalsByDar_ExcludesCanceled() {
    Dataset dataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    DataAccessRequest dar = createDAR(user, dataset, uniqueDarCode());
    Election election = createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);
    assertEquals(
        Set.of(dataset.getDatasetId()),
        dataAccessRequestDAO.findDatasetApprovalsByDar(dar.getReferenceId()));

    assertFalse(dataAccessRequestDAO.isCanceled(dar.getReferenceId()));

    dataAccessRequestDAO.cancelByReferenceIds(List.of(dar.getReferenceId()));

    assertTrue(dataAccessRequestDAO.isCanceled(dar.getReferenceId()));
    assertTrue(dataAccessRequestDAO.findDatasetApprovalsByDar(dar.getReferenceId()).isEmpty());
  }

  @Test
  void testFindDatasetApprovalsByDAR_ExcludeCloseouts() {
    // Create a dar collection
    User user = createUserWithInstitution();
    String darCode = uniqueDarCode();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(darCode, user.getUserId(), new Date());

    // Create an approved DAR on a dataset
    Dataset dataset = createDataset();
    DataAccessRequest parentDAR = createDataAccessRequest(user.getUserId(), collectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(
        parentDAR.getReferenceId(), dataset.getDatasetId());
    Election election =
        createDataAccessElection(parentDAR.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);
    // Ensure we can find the approved dataset for the parent DAR
    Set<Integer> approvedDatasetIds =
        dataAccessRequestDAO.findDatasetApprovalsByDar(parentDAR.getReferenceId());
    assertTrue(approvedDatasetIds.contains(dataset.getDatasetId()));

    // Create a closeout DAR for the parent DAR
    DataAccessRequest closeoutDAR =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, parentDAR.getId());
    CloseoutSupplement closeout =
        new CloseoutSupplement(List.of("Reason"), "Other Reason", user.getUserId());
    closeoutDAR.getData().setCloseoutSupplement(closeout);
    dataAccessRequestDAO.updateDataByReferenceId(
        closeoutDAR.getReferenceId(),
        user.getUserId(),
        closeoutDAR.getData(),
        randomAlphabetic(10));

    // Ensure that we do NOT get the dataset from the parent DAR
    Set<Integer> noApprovedDatasetIds1 =
        dataAccessRequestDAO.findDatasetApprovalsByDar(parentDAR.getReferenceId());
    assertTrue(
        noApprovedDatasetIds1.isEmpty(), "Parent DAR should not be included in dataset approvals");

    // Ensure that we do NOT get the dataset from the closeout DAR
    Set<Integer> noApprovedDatasetIds2 =
        dataAccessRequestDAO.findDatasetApprovalsByDar(closeoutDAR.getReferenceId());
    assertTrue(
        noApprovedDatasetIds2.isEmpty(),
        "Closeout DAR should not be included in dataset approvals");
  }

  /**
   * The final-vote window is partitioned by reference id AND dataset id. Partitioning by dataset id
   * alone lets the most recent final vote anywhere in the system decide every DAR that touches that
   * dataset, so an unrelated denial silently revokes approvals that were granted correctly.
   */
  @Test
  void testFindDatasetApprovalsByDar_OtherDarDenialDoesNotRevokeApproval() {
    Dataset dataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    Date earlier = new Date(Instant.now().minus(2, ChronoUnit.DAYS).toEpochMilli());
    Date later = new Date();

    DataAccessRequest approvedDar = createDAR(user, dataset, uniqueDarCode());
    Election approvedElection =
        createDataAccessElection(approvedDar.getReferenceId(), dataset.getDatasetId());
    Vote approvedVote =
        createFinalVote(dataset.getCreateUserId(), approvedElection.getElectionId());
    updateVote(
        true,
        "",
        earlier,
        approvedVote.getVoteId(),
        false,
        approvedElection.getElectionId(),
        earlier,
        false);

    assertTrue(
        dataAccessRequestDAO
            .findDatasetApprovalsByDar(approvedDar.getReferenceId())
            .contains(dataset.getDatasetId()));

    // A separate DAR on the same dataset is denied more recently.
    DataAccessRequest deniedDar = createDAR(user, dataset, uniqueDarCode());
    Election deniedElection =
        createDataAccessElection(deniedDar.getReferenceId(), dataset.getDatasetId());
    Vote deniedVote = createFinalVote(dataset.getCreateUserId(), deniedElection.getElectionId());
    updateVote(
        false,
        "",
        later,
        deniedVote.getVoteId(),
        false,
        deniedElection.getElectionId(),
        later,
        false);

    assertTrue(
        dataAccessRequestDAO
            .findDatasetApprovalsByDar(approvedDar.getReferenceId())
            .contains(dataset.getDatasetId()),
        "A denial on a different DAR must not revoke this DAR's approval");
    assertTrue(
        dataAccessRequestDAO.findDatasetApprovalsByDar(deniedDar.getReferenceId()).isEmpty(),
        "The denied DAR must have no approved datasets");
  }

  /**
   * The inverse of {@link #testFindDatasetApprovalsByDar_OtherDarDenialDoesNotRevokeApproval()}: an
   * approval granted to someone else must not confer access on a DAR that was denied.
   */
  @Test
  void testFindDatasetApprovalsByDar_OtherDarApprovalDoesNotGrantApproval() {
    Dataset dataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    Date earlier = new Date(Instant.now().minus(2, ChronoUnit.DAYS).toEpochMilli());
    Date later = new Date();

    DataAccessRequest deniedDar = createDAR(user, dataset, uniqueDarCode());
    Election deniedElection =
        createDataAccessElection(deniedDar.getReferenceId(), dataset.getDatasetId());
    Vote deniedVote = createFinalVote(dataset.getCreateUserId(), deniedElection.getElectionId());
    updateVote(
        false,
        "",
        earlier,
        deniedVote.getVoteId(),
        false,
        deniedElection.getElectionId(),
        earlier,
        false);

    // A separate DAR on the same dataset is approved more recently.
    DataAccessRequest approvedDar = createDAR(user, dataset, uniqueDarCode());
    Election approvedElection =
        createDataAccessElection(approvedDar.getReferenceId(), dataset.getDatasetId());
    Vote approvedVote =
        createFinalVote(dataset.getCreateUserId(), approvedElection.getElectionId());
    updateVote(
        true,
        "",
        later,
        approvedVote.getVoteId(),
        false,
        approvedElection.getElectionId(),
        later,
        false);

    assertTrue(
        dataAccessRequestDAO.findDatasetApprovalsByDar(deniedDar.getReferenceId()).isEmpty(),
        "An approval on a different DAR must not grant this DAR access");
    assertTrue(
        dataAccessRequestDAO
            .findDatasetApprovalsByDar(approvedDar.getReferenceId())
            .contains(dataset.getDatasetId()));
  }

  /**
   * Reproduces the production shape: a DAR approved on two datasets loses only the dataset that
   * some other DAR later had denied, so the call returns one id instead of two.
   */
  @Test
  void testFindDatasetApprovalsByDar_MultipleDatasetsSurviveOtherDarDenial() {
    Dataset sharedDataset = createDARDAOTestDataset();
    Dataset otherDataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    Date earlier = new Date(Instant.now().minus(2, ChronoUnit.DAYS).toEpochMilli());
    Date later = new Date();

    DataAccessRequest dar = createDAR(user, sharedDataset, uniqueDarCode());
    dataAccessRequestDAO.insertDARDatasetRelation(
        dar.getReferenceId(), otherDataset.getDatasetId());

    for (Dataset dataset : List.of(sharedDataset, otherDataset)) {
      Election election = createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId());
      Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
      updateVote(
          true, "", earlier, vote.getVoteId(), false, election.getElectionId(), earlier, false);
    }

    assertEquals(2, dataAccessRequestDAO.findDatasetApprovalsByDar(dar.getReferenceId()).size());

    // An unrelated DAR is denied on just one of the two datasets, more recently.
    DataAccessRequest unrelatedDar = createDAR(user, sharedDataset, uniqueDarCode());
    Election unrelatedElection =
        createDataAccessElection(unrelatedDar.getReferenceId(), sharedDataset.getDatasetId());
    Vote unrelatedVote =
        createFinalVote(sharedDataset.getCreateUserId(), unrelatedElection.getElectionId());
    updateVote(
        false,
        "",
        later,
        unrelatedVote.getVoteId(),
        false,
        unrelatedElection.getElectionId(),
        later,
        false);

    Set<Integer> approvals = dataAccessRequestDAO.findDatasetApprovalsByDar(dar.getReferenceId());
    assertEquals(
        2, approvals.size(), "Both approved datasets must survive an unrelated DAR's denial");
    assertTrue(approvals.contains(sharedDataset.getDatasetId()));
    assertTrue(approvals.contains(otherDataset.getDatasetId()));
  }

  /**
   * Tests the case where a user has been approved for access, then denied access, and that the user
   * does not show up as an approved user for the dataset.
   */
  @Test
  void testFindAllApprovedDataAccessRequestsByDatasetId_ApprovedThenDeniedCase() {
    String darCode1 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    User user1 = createUserWithInstitution();
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1);

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), e1.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());

    Election e2 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v2 = createFinalVote(dataset1.getCreateUserId(), e2.getElectionId());
    now = new Date();
    updateVote(false, "", now, v2.getVoteId(), false, e2.getElectionId(), now, false);

    assertEquals(
        0, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());
  }

  /**
   * Tests the case where a user has been approved for access, then a new election is created, and
   * that the user still has access until a final no vote is recorded.
   */
  @Test
  void testFindAllApprovedDataAccessRequestsByDatasetId_ApprovedThenNewElectionCase() {
    String darCode1 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    User user1 = createUserWithInstitution();
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1);

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), e1.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());

    Election e2 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v2 = createVote(dataset1.getCreateUserId(), e2.getElectionId(), VoteType.FINAL);

    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());

    updateVote(false, "", now, v2.getVoteId(), false, e2.getElectionId(), now, false);
    assertEquals(
        0, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());
  }

  @ParameterizedTest
  @ValueSource(longs = {200, 370})
  void testFindAllApprovedDataAccessRequestsByDatasetId_ExpiredDARCase(long submissionDaysAgo) {
    String darCode1 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    User user1 = createUserWithInstitution();
    var submissionDate =
        new Timestamp(new Date().getTime() - TimeUnit.DAYS.toMillis(submissionDaysAgo));
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1, submissionDate);

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), e1.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    var expectedDARS = 1;
    // If submission date is more than a year ago, then the DAR should not be returned from
    // findApprovedDARsByDatasetId
    if (submissionDaysAgo >= 365) {
      expectedDARS = 0;
    }

    assertEquals(
        expectedDARS,
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());
  }

  @ParameterizedTest
  @CsvSource({"8759, 1", "8760, 0", "8761, 0"})
  void testFindApprovedDARsByDatasetIdLastsTheExpirationDuration(
      long submittedHoursAgo, int expected) {
    Dataset dataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    // The query compares the submission date with now() in the database. Read the time from the
    // database too: its clock can differ from the JVM clock, which made the 8760 case fail.
    Instant databaseNow = databaseNow();
    Timestamp submitted = Timestamp.from(databaseNow.minus(submittedHoursAgo, ChronoUnit.HOURS));
    DataAccessRequest dar = createDAR(user, dataset, uniqueDarCode(), submitted);
    Election election = createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);

    assertEquals(
        expected, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset.getDatasetId()).size());
  }

  @Test
  void testFindAllApprovedDataAccessRequestsByDatasetId_NullSubmissionDate() {
    String darCode1 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    User user1 = createUserWithInstitution();
    DataAccessRequest testDar1 = createDAR(user1, dataset1, darCode1, null);

    Election e1 = createDataAccessElection(testDar1.getReferenceId(), dataset1.getDatasetId());
    Vote v1 = createFinalVote(dataset1.getCreateUserId(), e1.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, v1.getVoteId(), false, e1.getElectionId(), now, false);

    // If submission date is null, then the DAR should not be returned from
    // findApprovedDARsByDatasetId
    assertEquals(
        0, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset1.getDatasetId()).size());
  }

  @Test
  void testFindApprovedDARsByDatasetId_ExcludeCloseouts() {
    // Create a dar collection
    User user = createUserWithInstitution();
    String darCode = uniqueDarCode();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(darCode, user.getUserId(), new Date());

    // Create an approved DAR on a dataset
    Dataset dataset = createDataset();
    DataAccessRequest parentDAR = createDataAccessRequest(user.getUserId(), collectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(
        parentDAR.getReferenceId(), dataset.getDatasetId());
    Election election =
        createDataAccessElection(parentDAR.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);
    // Ensure we can find the parent DAR for the approved dataset
    List<DataAccessRequest> approvedDARs =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset.getDatasetId());
    assertEquals(1, approvedDARs.size());
    assertEquals(parentDAR.getReferenceId(), approvedDARs.getFirst().getReferenceId());

    // Create a closeout DAR from the parent DAR
    DataAccessRequest closeoutDAR =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, parentDAR.getId());
    CloseoutSupplement closeout =
        new CloseoutSupplement(List.of("Reason"), "Other Reason", user.getUserId());
    closeoutDAR.getData().setCloseoutSupplement(closeout);
    dataAccessRequestDAO.updateDataByReferenceId(
        closeoutDAR.getReferenceId(),
        user.getUserId(),
        closeoutDAR.getData(),
        randomAlphabetic(10));

    // Ensure we CANNOT find any DARs for the approved dataset
    List<DataAccessRequest> noApprovedDARs =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset.getDatasetId());
    assertTrue(noApprovedDARs.isEmpty());
  }

  @Test
  void testFindSummaryMetricApprovedDARsByDatasetIdIncludesExpired() {
    // Create a dataset to request access to
    Dataset dataset = createDataset();

    // Create a dar collection
    User user = createUserWithInstitution();
    Date now = new Date();

    // Approved collection: an approved DAR, a progress report on it, and a closeout supplement
    Integer approvedCollectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());

    // Create an approved DAR on a dataset
    DataAccessRequest approvedDAR = createDataAccessRequest(user.getUserId(), approvedCollectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(
        approvedDAR.getReferenceId(), dataset.getDatasetId());
    Election election =
        createDataAccessElection(approvedDAR.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);

    // Create a Progress Report on the approved DAR
    DataAccessRequest prDAR = createDataAccessRequest(user.getUserId(), approvedCollectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(prDAR.getReferenceId(), dataset.getDatasetId());
    Election prElection = createDataAccessElection(prDAR.getReferenceId(), dataset.getDatasetId());
    Vote prVote = createFinalVote(dataset.getCreateUserId(), prElection.getElectionId());
    updateVote(true, "", now, prVote.getVoteId(), false, prElection.getElectionId(), now, false);

    // Create a closeout DAR from the PR DAR
    DataAccessRequest closeoutDAR =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), approvedCollectionId, prDAR.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        closeoutDAR.getReferenceId(), dataset.getDatasetId());
    CloseoutSupplement closeout =
        new CloseoutSupplement(List.of("Reason"), "Other Reason", user.getUserId());
    closeoutDAR.getData().setCloseoutSupplement(closeout);
    dataAccessRequestDAO.updateDataByReferenceId(
        closeoutDAR.getReferenceId(),
        user.getUserId(),
        closeoutDAR.getData(),
        randomAlphabetic(10));

    // Unsubmitted draft DAR linked to the dataset — should never source a summary
    DataAccessRequest unsubmittedDAR = createDraftDataAccessRequest();
    dataAccessRequestDAO.insertDARDatasetRelation(
        unsubmittedDAR.getReferenceId(), dataset.getDatasetId());

    // Expired collection: an approved DAR submitted two years ago, still included in metrics
    Integer expiredCollectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());
    String expiredReferenceId = UUID.randomUUID().toString();
    Timestamp expiredSubmissionDate = Timestamp.from(Instant.now().minus(730, ChronoUnit.DAYS));
    dataAccessRequestDAO.insertDataAccessRequest(
        expiredCollectionId,
        expiredReferenceId,
        user.getUserId(),
        createDataAccessRequestData(),
        randomAlphabetic(10));
    setDarDates(
        expiredReferenceId, expiredSubmissionDate, expiredSubmissionDate, expiredSubmissionDate);
    dataAccessRequestDAO.insertDARDatasetRelation(expiredReferenceId, dataset.getDatasetId());
    Integer expiredElectionId =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            expiredReferenceId,
            dataset.getDatasetId());
    setElectionCreateDate(expiredElectionId, expiredSubmissionDate.toInstant());
    Vote expiredVote = createFinalVote(dataset.getCreateUserId(), expiredElectionId);
    updateVote(
        true,
        "",
        now,
        expiredVote.getVoteId(),
        false,
        expiredElectionId,
        expiredSubmissionDate,
        false);

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            dataset.getDatasetId());

    // One summary per qualifying collection
    assertFalse(summaries.isEmpty());
    assertEquals(2, summaries.size());

    // The unsubmitted draft never sources a summary
    assertTrue(
        summaries.stream()
            .map(DarMetricsSummary::referenceId)
            .noneMatch(unsubmittedDAR.getReferenceId()::equals));

    // Expired collection summary is present, sourced from its only DAR, and marked expired
    DarMetricsSummary expiredSummary =
        summaries.stream()
            .filter(s -> expiredReferenceId.equals(s.referenceId()))
            .findFirst()
            .orElseThrow();
    assertTrue(expiredSummary.expired());

    // Approved collection summary is present, sourced from one of its approved DARs. The closeout
    // is not one of them, and having been filed it has already ended the grant's access.
    DarMetricsSummary approvedSummary =
        summaries.stream()
            .filter(s -> !expiredReferenceId.equals(s.referenceId()))
            .findFirst()
            .orElseThrow();
    assertTrue(
        List.of(approvedDAR.getReferenceId(), prDAR.getReferenceId())
            .contains(approvedSummary.referenceId()));
    assertNotEquals(closeoutDAR.getReferenceId(), approvedSummary.referenceId());
    assertTrue(approvedSummary.expired());
  }

  // A collection's most recently submitted DAR may target a different dataset than the one that
  // qualified the collection. The summary must still be returned for the queried dataset, sourced
  // from the latest DAR linked to THAT dataset, not the collection-wide latest.
  @Test
  void testFindSummaryMetricApprovedDARsByDatasetId_latestDarOnDifferentDataset() {
    Dataset queriedDataset = createDataset();
    Dataset otherDataset = createDataset();
    User user = createUserWithInstitution();
    Date now = new Date();

    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());

    // Earlier DAR linked to the queried dataset and approved — this qualifies the collection
    DataAccessRequest approvedDAR =
        createDataAccessRequest(
            collectionId, user.getUserId(), Date.from(Instant.now().minus(10, ChronoUnit.DAYS)));
    dataAccessRequestDAO.insertDARDatasetRelation(
        approvedDAR.getReferenceId(), queriedDataset.getDatasetId());
    Election election =
        createDataAccessElection(approvedDAR.getReferenceId(), queriedDataset.getDatasetId());
    Vote vote = createFinalVote(queriedDataset.getCreateUserId(), election.getElectionId());
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);

    // Later DAR in the same collection, linked only to a different dataset
    DataAccessRequest laterDar = createDataAccessRequest(collectionId, user.getUserId(), now);
    dataAccessRequestDAO.insertDARDatasetRelation(
        laterDar.getReferenceId(), otherDataset.getDatasetId());

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            queriedDataset.getDatasetId());

    // The collection is still returned, sourced from the dataset-linked DAR, not the later one
    assertEquals(1, summaries.size());
    assertEquals(approvedDAR.getReferenceId(), summaries.getFirst().referenceId());
    assertNotNull(summaries.getFirst().submissionDate());

    // The requester's institution, as on the study route
    assertNotNull(summaries.getFirst().institutionName());
  }

  // A canceled DAR's approval counts in none of the approval queries, metrics included.
  @Test
  void testApprovalQueriesExcludeACanceledDar() {
    User user = createUserWithInstitution();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    DataAccessRequest dar = createDAR(user, dataset, uniqueDarCode());
    Election election = createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    Date now = new Date();
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);
    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset.getDatasetId()).size());
    assertEquals(
        1,
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
            .size());
    assertEquals(
        1,
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId).size());

    dataAccessRequestDAO.cancelByReferenceIds(List.of(dar.getReferenceId()));

    assertTrue(dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset.getDatasetId()).isEmpty());
    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
            .isEmpty());
    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId)
            .isEmpty());
  }

  /** The submitter's institution comes through on the study route; their name does not. */
  @Test
  void testFindSummaryMetricApprovedDARsCarriesTheSubmittersInstitution() {
    Dataset dataset = createDataset();
    User user = createUserWithInstitution();
    Date now = new Date();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            List.of(randomAlphabetic(10)),
            true,
            user.getUserId(),
            UUID.randomUUID());
    datasetDAO.updateStudyId(dataset.getDatasetId(), studyId);
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());

    String referenceId = UUID.randomUUID().toString();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiName("Recorded PI Name");
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, user.getUserId(), data, randomAlphabetic(10));
    dataAccessRequestDAO.insertDARDatasetRelation(referenceId, dataset.getDatasetId());
    Election election = createDataAccessElection(referenceId, dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);

    assertEquals(1, summaries.size());
    assertEquals(
        institutionDAO.findInstitutionById(user.getInstitutionId()).getName(),
        summaries.getFirst().institutionName());
  }

  @Test
  void testFindSummaryMetricApprovedDARsReportsTheInstitutionRecordedAtSubmission() {
    User user = createUserWithInstitution();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    DataAccessRequest dar = createApprovedDar(user, createDarCollection(user.getUserId()), dataset);
    String recordedName = institutionDAO.findInstitutionById(user.getInstitutionId()).getName();
    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());

    // The researcher moves employer after submitting
    userDAO.updateInstitutionId(user.getUserId(), createUserWithInstitution().getInstitutionId());

    assertSummaryInstitutionName(recordedName, studyId, dataset);
  }

  @Test
  void testFindSummaryMetricApprovedDARsKeepsTheOriginalInstitutionAcrossAProgressReport() {
    User user = createUserWithInstitution();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    Integer collectionId = createDarCollection(user.getUserId());
    DataAccessRequest dar = createApprovedDar(user, collectionId, dataset);
    String originalName = institutionDAO.findInstitutionById(user.getInstitutionId()).getName();
    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());

    // Reassigned to another institution, the researcher files a progress report that is approved
    Integer newInstitutionId = createUserWithInstitution().getInstitutionId();
    userDAO.updateInstitutionId(user.getUserId(), newInstitutionId);
    DataAccessRequest renewal = fileFollowOn(user, collectionId, dar, List.of(dataset), 0, false);
    dataAccessRequestDAO.updateSubmissionInstitution(renewal.getReferenceId(), newInstitutionId);
    castFinalVote(renewal.getReferenceId(), dataset, new Date(), true);

    assertSummaryInstitutionName(originalName, studyId, dataset);
  }

  @Test
  void testFindSummaryMetricApprovedDARsFallsBackToAProgressReportsRecordedInstitution() {
    User user = createUserWithInstitution();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    Integer collectionId = createDarCollection(user.getUserId());
    // Submitted before institutions were recorded, then renewed after
    DataAccessRequest dar = createApprovedDar(user, collectionId, dataset);
    DataAccessRequest renewal = fileFollowOn(user, collectionId, dar, List.of(dataset), 0, false);
    dataAccessRequestDAO.updateSubmissionInstitution(
        renewal.getReferenceId(), user.getInstitutionId());
    castFinalVote(renewal.getReferenceId(), dataset, new Date(), true);
    String recordedName = institutionDAO.findInstitutionById(user.getInstitutionId()).getName();

    userDAO.updateInstitutionId(user.getUserId(), createUserWithInstitution().getInstitutionId());

    assertSummaryInstitutionName(recordedName, studyId, dataset);
  }

  @Test
  void testFindSummaryMetricApprovedDARsKeepsTheRecordedNameOfADeletedInstitution() {
    User user = createUserWithInstitution();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    DataAccessRequest dar = createApprovedDar(user, createDarCollection(user.getUserId()), dataset);
    String recordedName = institutionDAO.findInstitutionById(user.getInstitutionId()).getName();
    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());
    institutionDAO.deleteInstitutionById(user.getInstitutionId());

    assertSummaryInstitutionName(recordedName, studyId, dataset);
  }

  @Test
  void testFindSummaryMetricApprovedDARsKeepsNoInstitutionRecordedAtSubmission() {
    User user = createUser();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    DataAccessRequest dar = createApprovedDar(user, createDarCollection(user.getUserId()), dataset);
    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), null);

    // Joining an institution later doesn't rewrite where the grant went
    userDAO.updateInstitutionId(user.getUserId(), createUserWithInstitution().getInstitutionId());

    assertSummaryInstitutionName(null, studyId, dataset);
  }

  /** The time on the database clock, which can differ from the JVM clock. */
  private static Instant databaseNow() {
    return jdbi.withHandle(
        handle -> handle.createQuery("SELECT now()").mapTo(Timestamp.class).one().toInstant());
  }

  private DataAccessRequest createApprovedDar(User user, Integer collectionId, Dataset dataset) {
    DataAccessRequest dar = createDataAccessRequest(user.getUserId(), collectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), dataset.getDatasetId());
    castFinalVote(dar.getReferenceId(), dataset, new Date(), true);
    return dar;
  }

  private void assertSummaryInstitutionName(String expected, Integer studyId, Dataset dataset) {
    assertEquals(
        expected,
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
            .getFirst()
            .institutionName());
    assertEquals(
        expected,
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId)
            .getFirst()
            .institutionName());
  }

  // The study-scoped query covers every dataset in the study in one round trip, and must agree
  // with the per-dataset query it replaces.
  @Test
  void testFindSummaryMetricApprovedDARsByStudyId() {
    User user = createUserWithInstitution();
    Date now = new Date();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            null,
            List.of(randomAlphabetic(10)),
            true,
            user.getUserId(),
            UUID.randomUUID());
    Dataset datasetOne = createDataset();
    Dataset datasetTwo = createDataset();
    datasetDAO.updateStudyId(datasetOne.getDatasetId(), studyId);
    datasetDAO.updateStudyId(datasetTwo.getDatasetId(), studyId);
    // A dataset outside the study, whose approved DAR must not appear
    Dataset unrelatedDataset = createDataset();

    approveDarForDataset(user, datasetOne, now);
    approveDarForDataset(user, datasetTwo, now);
    approveDarForDataset(user, unrelatedDataset, now);
    // An unsubmitted draft on one of the study's datasets never sources a summary
    DataAccessRequest draft = createDraftDAR(user);
    dataAccessRequestDAO.insertDARDatasetRelation(
        draft.getReferenceId(), datasetOne.getDatasetId());

    List<DarMetricsSummary> byStudy =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);
    List<DarMetricsSummary> datasetOneSummaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            datasetOne.getDatasetId());
    List<DarMetricsSummary> datasetTwoSummaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            datasetTwo.getDatasetId());

    // One summary per qualifying collection across the whole study, and nothing from outside it
    assertEquals(2, byStudy.size());
    assertEquals(
        Stream.concat(datasetOneSummaries.stream(), datasetTwoSummaries.stream())
            .map(DarMetricsSummary::referenceId)
            .collect(Collectors.toSet()),
        byStudy.stream().map(DarMetricsSummary::referenceId).collect(Collectors.toSet()));
    assertTrue(
        byStudy.stream()
            .map(DarMetricsSummary::referenceId)
            .noneMatch(draft.getReferenceId()::equals));
  }

  /** Both routes report the same institution, and neither names the requester. */
  @Test
  void testFindSummaryMetricApprovedDARsByDatasetIdCarriesRequesterInstitution() {
    User user = createUserWithInstitution();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            List.of(randomAlphabetic(10)),
            true,
            user.getUserId(),
            UUID.randomUUID());
    Dataset dataset = createDataset();
    datasetDAO.updateStudyId(dataset.getDatasetId(), studyId);
    approveDarForDataset(user, dataset, new Date());

    List<DarMetricsSummary> byDataset =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            dataset.getDatasetId());
    List<DarMetricsSummary> byStudy =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);

    assertFalse(byDataset.isEmpty());
    assertTrue(byDataset.stream().allMatch(s -> s.institutionName() != null));
    // The same grant read through the study route reports the same institution
    assertFalse(byStudy.isEmpty());
    assertEquals(byStudy.getFirst().institutionName(), byDataset.getFirst().institutionName());
  }

  /**
   * The section presents every row as a granted request, and the current/expired chip comes from
   * the sourced DAR's submission date. A progress report is submitted and reviewed on its own
   * election, so until that election approves it the collection's newest submission is not a grant:
   * sourcing the display record from it would overwrite the grant's title and RUS and reset an
   * expired grant to current.
   */
  @Test
  void testFindSummaryMetricApprovedDARsByStudyIdIgnoresALaterUnapprovedProgressReport() {
    User user = createUserWithInstitution();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            null,
            List.of(randomAlphabetic(10)),
            true,
            user.getUserId(),
            UUID.randomUUID());
    Dataset dataset = createDataset();
    datasetDAO.updateStudyId(dataset.getDatasetId(), studyId);
    Integer collectionId = createDarCollection(user.getUserId());

    // A grant old enough that the chip should read "expired"
    // The summary tells whether access has lapsed on the database clock, so that clock dates
    // the grant
    Date grantedOn =
        Date.from(databaseNow().minusMillis(DataAccessRequest.EXPIRATION_DURATION_MILLIS + 1000));
    DataAccessRequest grantedDar =
        createDataAccessRequest(collectionId, user.getUserId(), grantedOn);
    dataAccessRequestDAO.insertDARDatasetRelation(
        grantedDar.getReferenceId(), dataset.getDatasetId());
    Election election =
        createDataAccessElection(grantedDar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(
        true, "", grantedOn, vote.getVoteId(), false, election.getElectionId(), grantedOn, false);

    // Submitted just now, in the same collection, and awaiting review
    DataAccessRequest pendingReport =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, grantedDar.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        pendingReport.getReferenceId(), dataset.getDatasetId());

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);

    assertEquals(1, summaries.size());
    assertEquals(grantedDar.getReferenceId(), summaries.getFirst().referenceId());
    assertNotEquals(pendingReport.getReferenceId(), summaries.getFirst().referenceId());
    assertTrue(summaries.getFirst().expired());
  }

  /**
   * The dataset route sourced its display record from anything submitted against the dataset, so a
   * pending progress report stood in for the grant - overwriting the title and RUS, resetting an
   * expired grant to current, and, once identity was added, naming the report's submitter as the
   * PI. The study route already refused to do that; this asserts the dataset route now matches.
   */
  @Test
  void testFindSummaryMetricApprovedDARsByDatasetIdIgnoresALaterUnapprovedProgressReport() {
    User user = createUserWithInstitution();
    Dataset dataset = createDataset();
    Integer collectionId = createDarCollection(user.getUserId());

    // The summary tells whether access has lapsed on the database clock, so that clock dates
    // the grant
    Date grantedOn =
        Date.from(databaseNow().minusMillis(DataAccessRequest.EXPIRATION_DURATION_MILLIS + 1000));
    DataAccessRequest grantedDar =
        createDataAccessRequest(collectionId, user.getUserId(), grantedOn);
    dataAccessRequestDAO.insertDARDatasetRelation(
        grantedDar.getReferenceId(), dataset.getDatasetId());
    Election election =
        createDataAccessElection(grantedDar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(
        true, "", grantedOn, vote.getVoteId(), false, election.getElectionId(), grantedOn, false);

    // Submitted just now, in the same collection, and awaiting review
    DataAccessRequest pendingReport =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, grantedDar.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        pendingReport.getReferenceId(), dataset.getDatasetId());

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            dataset.getDatasetId());

    assertEquals(1, summaries.size());
    assertEquals(grantedDar.getReferenceId(), summaries.getFirst().referenceId());
    assertNotEquals(pendingReport.getReferenceId(), summaries.getFirst().referenceId());
    assertTrue(summaries.getFirst().expired());
  }

  /**
   * A closeout carries no election of its own, so it is not a qualifying DAR and cannot source the
   * display record. Before, it could: sourcing by date alone let a closeout submitted after the
   * grant speak for it, showing the closeout's title, RUS and dates in place of the grant's.
   */
  @Test
  void testFindSummaryMetricApprovedDARsPrefersTheGrantOverALaterCloseout() {
    User grantee = createUserWithInstitution();
    Dataset dataset = createDataset();
    Integer collectionId = createDarCollection(grantee.getUserId());

    Date grantedOn = new Date(System.currentTimeMillis() - 60_000);
    DataAccessRequest grantedDar =
        createDataAccessRequest(collectionId, grantee.getUserId(), grantedOn);
    dataAccessRequestDAO.insertDARDatasetRelation(
        grantedDar.getReferenceId(), dataset.getDatasetId());
    Election election =
        createDataAccessElection(grantedDar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(
        true, "", grantedOn, vote.getVoteId(), false, election.getElectionId(), grantedOn, false);

    // Submitted later than the grant, and never reviewed. The submitter is the same researcher:
    // only the parent DAR's own user may file a progress report against it.
    DataAccessRequest closeoutDar =
        fileFollowOn(grantee, collectionId, grantedDar, List.of(dataset), 0, true);

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            dataset.getDatasetId());

    assertEquals(1, summaries.size());
    assertEquals(grantedDar.getReferenceId(), summaries.getFirst().referenceId());
    assertNotEquals(closeoutDar.getReferenceId(), summaries.getFirst().referenceId());
    // The closeout inherits the grant's title and RUS, so the dates are what gives it away: a row
    // sourced from the closeout would report when the grant ended, not when it was requested.
    assertEquals(grantedOn.getTime(), summaries.getFirst().submissionDate().getTime());
    assertNotEquals(
        closeoutDar.getSubmissionDate().getTime(), summaries.getFirst().submissionDate().getTime());
  }

  /**
   * A closeout may only name datasets the grant was approved on, but approval is the last final
   * vote, and a later election can take one back after the closeout is filed. The dataset is then
   * named by a closeout while having no approval to show, and its page must stay empty. The study
   * still sees the collection, because the study was granted access to another of its datasets.
   */
  @Test
  void testFindSummaryMetricApprovedDARsSkipsTheDatasetTheGrantWasDeniedOn() {
    User grantee = createUserWithInstitution();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            null,
            List.of(randomAlphabetic(10)),
            true,
            grantee.getUserId(),
            UUID.randomUUID());
    Dataset granted = createDataset();
    Dataset denied = createDataset();
    datasetDAO.updateStudyId(granted.getDatasetId(), studyId);
    datasetDAO.updateStudyId(denied.getDatasetId(), studyId);

    Date grantedOn = new Date(System.currentTimeMillis() - 60_000);
    Integer collectionId = createDarCollection(grantee.getUserId());
    DataAccessRequest dar = createDataAccessRequest(collectionId, grantee.getUserId(), grantedOn);
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), granted.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), denied.getDatasetId());

    Election approval = createDataAccessElection(dar.getReferenceId(), granted.getDatasetId());
    Vote approvingVote = createFinalVote(granted.getCreateUserId(), approval.getElectionId());
    updateVote(
        true,
        "",
        grantedOn,
        approvingVote.getVoteId(),
        false,
        approval.getElectionId(),
        grantedOn,
        false);

    Election firstReview = createDataAccessElection(dar.getReferenceId(), denied.getDatasetId());
    Vote firstVote = createFinalVote(denied.getCreateUserId(), firstReview.getElectionId());
    updateVote(
        true,
        "",
        grantedOn,
        firstVote.getVoteId(),
        false,
        firstReview.getElectionId(),
        grantedOn,
        false);

    // Both datasets are approved, so both may be closed out
    fileFollowOn(grantee, collectionId, dar, List.of(granted, denied), 30_000, true);

    // A later election takes the second dataset back. Nothing clears the closeout's claim on it:
    // dar_dataset still names it, and a chairperson can open an election on a collection whether or
    // not it has been closed out.
    Date revokedOn = new Date();
    Election secondReview = createDataAccessElection(dar.getReferenceId(), denied.getDatasetId());
    Vote revokingVote = createFinalVote(denied.getCreateUserId(), secondReview.getElectionId());
    updateVote(
        false,
        "",
        revokedOn,
        revokingVote.getVoteId(),
        false,
        secondReview.getElectionId(),
        revokedOn,
        false);

    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(denied.getDatasetId())
            .isEmpty(),
        "A closeout must not stand in for an approval that was taken back");

    List<DarMetricsSummary> onGranted =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            granted.getDatasetId());
    assertEquals(1, onGranted.size());
    assertEquals(dar.getReferenceId(), onGranted.getFirst().referenceId());

    List<DarMetricsSummary> byStudy =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);
    assertEquals(1, byStudy.size());
    assertEquals(dar.getReferenceId(), byStudy.getFirst().referenceId());
  }

  /**
   * One DAR spanning two studies, two datasets each. Approval is per dataset, so the same request
   * can be a grant on one of a study's datasets and nothing at all on the other. Nothing shows
   * anywhere until a final vote lands; afterwards each study shows the DAR because each granted one
   * of its datasets, while on the dataset pages only the two that were approved list it. The two
   * that were not are excluded for different reasons - one was voted down, the other is still under
   * review - and neither may borrow its sibling's approval.
   *
   * <p>A progress report and then a closeout are filed on the approved datasets. Both end or report
   * on access rather than undoing it, so these remain usage history and every expectation has to
   * hold unchanged after each one, still naming the grant rather than the follow-on.
   */
  @Test
  void testFindSummaryMetricApprovedDARsSpanningTwoStudiesFollowsPerDatasetApproval() {
    User requester = createUserWithInstitution();
    Integer firstStudyId = createStudy(requester);
    Integer secondStudyId = createStudy(requester);

    Dataset firstGranted = createStudyDataset(firstStudyId);
    Dataset firstDenied = createStudyDataset(firstStudyId);
    Dataset secondGranted = createStudyDataset(secondStudyId);
    Dataset secondPending = createStudyDataset(secondStudyId);
    List<Dataset> allDatasets = List.of(firstGranted, firstDenied, secondGranted, secondPending);

    Integer collectionId = createDarCollection(requester.getUserId());
    Date submittedOn = new Date(System.currentTimeMillis() - 60_000);
    DataAccessRequest dar =
        createDataAccessRequest(collectionId, requester.getUserId(), submittedOn);
    allDatasets.forEach(
        dataset ->
            dataAccessRequestDAO.insertDARDatasetRelation(
                dar.getReferenceId(), dataset.getDatasetId()));

    // Under review on every dataset it asks for, decided on none
    Election firstApproval =
        createDataAccessElection(dar.getReferenceId(), firstGranted.getDatasetId());
    Election firstRejection =
        createDataAccessElection(dar.getReferenceId(), firstDenied.getDatasetId());
    Election secondApproval =
        createDataAccessElection(dar.getReferenceId(), secondGranted.getDatasetId());
    createDataAccessElection(dar.getReferenceId(), secondPending.getDatasetId());

    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByStudyIdIncludesExpired(firstStudyId)
            .isEmpty(),
        "A study shows nothing for a DAR that has not been granted any of its datasets");
    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByStudyIdIncludesExpired(secondStudyId)
            .isEmpty(),
        "A study shows nothing for a DAR that has not been granted any of its datasets");
    allDatasets.forEach(
        dataset ->
            assertTrue(
                dataAccessRequestDAO
                    .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
                    .isEmpty(),
                "A dataset shows nothing for a DAR still awaiting its election"));

    approve(firstApproval, firstGranted, submittedOn);
    approve(secondApproval, secondGranted, submittedOn);
    reject(firstRejection, firstDenied, submittedOn);
    // secondPending keeps an open election and no final vote

    assertGrantVisibleWhereApproved(
        firstStudyId,
        secondStudyId,
        firstGranted,
        secondGranted,
        firstDenied,
        secondPending,
        dar,
        requester,
        "once the votes land");

    // Follow-on submissions arrive one at a time, each later than the grant. A progress report is
    // reviewed on its own election; a closeout ends access rather than undoing it. Neither erases
    // the fact that access was given, so every expectation above has to survive both, with the
    // summaries still naming the grant rather than the follow-on. Only the parent DAR's own
    // researcher may file one, and each hangs off the previous submission, since uk_parent_id
    // allows a DAR only one child.
    DataAccessRequest progressReport =
        fileFollowOn(
            requester, collectionId, dar, List.of(firstGranted, secondGranted), 30_000, false);
    assertGrantVisibleWhereApproved(
        firstStudyId,
        secondStudyId,
        firstGranted,
        secondGranted,
        firstDenied,
        secondPending,
        dar,
        requester,
        "after a progress report is submitted");

    // Only the approved datasets can be closed out, and only once: createProgressReport rejects a
    // dataset the parent was not granted, and findDatasetApprovalsByDar returns nothing for a
    // collection that already holds a closeout.
    fileFollowOn(
        requester,
        collectionId,
        progressReport,
        List.of(firstGranted, secondGranted),
        20_000,
        true);
    assertGrantVisibleWhereApproved(
        firstStudyId,
        secondStudyId,
        firstGranted,
        secondGranted,
        firstDenied,
        secondPending,
        dar,
        requester,
        "after the grant is closed out");
  }

  private void assertGrantVisibleWhereApproved(
      Integer firstStudyId,
      Integer secondStudyId,
      Dataset firstGranted,
      Dataset secondGranted,
      Dataset firstDenied,
      Dataset secondPending,
      DataAccessRequest dar,
      User requester,
      String when) {
    assertSourcesTheDar(
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(firstStudyId),
        dar,
        requester,
        "The study granted one of its datasets, so the DAR is part of its usage history " + when);
    assertSourcesTheDar(
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(secondStudyId),
        dar,
        requester,
        "The study granted one of its datasets, so the DAR is part of its usage history " + when);

    assertSourcesTheDar(
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            firstGranted.getDatasetId()),
        dar,
        requester,
        "The approved dataset lists the grant it gave " + when);
    assertSourcesTheDar(
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            secondGranted.getDatasetId()),
        dar,
        requester,
        "The approved dataset lists the grant it gave " + when);

    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(firstDenied.getDatasetId())
            .isEmpty(),
        "A dataset the DAR was voted down on must not borrow its sibling's approval " + when);
    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(secondPending.getDatasetId())
            .isEmpty(),
        "A dataset whose election is still open must not borrow its sibling's approval " + when);
  }

  /**
   * Files a progress report, closeout or not, on some of the parent DAR's datasets, submitted
   * {@code agoMillis} ago, and returns it so a further report can hang off it in turn.
   */
  private DataAccessRequest fileFollowOn(
      User researcher,
      Integer collectionId,
      DataAccessRequest parent,
      List<Dataset> covered,
      long agoMillis,
      boolean closeout) {
    DataAccessRequest closeoutDar =
        createProgressReport(
            researcher.getEraCommonsId(), researcher.getUserId(), collectionId, parent.getId());
    // populateProgressReportFromJsonString starts from a copy of the parent's data and overrides
    // only the fields the researcher fills in again, so the narrative carries over unchanged
    closeoutDar.getData().setProjectTitle(parent.getData().getProjectTitle());
    closeoutDar.getData().setNonTechRus(parent.getData().getNonTechRus());
    covered.forEach(
        dataset ->
            dataAccessRequestDAO.insertDARDatasetRelation(
                closeoutDar.getReferenceId(), dataset.getDatasetId()));
    if (closeout) {
      closeoutDar
          .getData()
          .setCloseoutSupplement(
              new CloseoutSupplement(List.of("Reason"), "Other Reason", researcher.getUserId()));
    }
    dataAccessRequestDAO.updateDataByReferenceId(
        closeoutDar.getReferenceId(),
        researcher.getUserId(),
        closeoutDar.getData(),
        randomAlphabetic(10));
    // The database clock dates the report, as it does when DataAccessRequestDAO files one
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    UPDATE data_access_request
                    SET submission_date = NOW() - :agoMillis * INTERVAL '1 millisecond',
                        update_date = NOW() - :agoMillis * INTERVAL '1 millisecond'
                    WHERE reference_id = :referenceId
                    """)
                .bind("agoMillis", agoMillis)
                .bind("referenceId", closeoutDar.getReferenceId())
                .execute());
    return dataAccessRequestDAO.findByReferenceId(closeoutDar.getReferenceId());
  }

  /**
   * The row spans the collection's whole history on a dataset: it is submitted on the day access
   * began, and it lapses on the day access ended. Those are different DARs. A renewal restarts the
   * term without changing when the work started, and a closeout ends the grant on the day it is
   * filed even though the renewal it cut short still had time to run. The row stays either way -
   * these queries report how a dataset has been used, they do not decide who may reach it.
   */
  @Test
  void testFindSummaryMetricApprovedDARsSpansFromFirstGrantToLastExpiry() {
    User requester = createUserWithInstitution();
    Integer studyId = createStudy(requester);
    Dataset dataset = createStudyDataset(studyId);

    long day = TimeUnit.DAYS.toMillis(1);
    Date firstGrantedOn = new Date(System.currentTimeMillis() - 400 * day);
    Integer collectionId = createDarCollection(requester.getUserId());
    DataAccessRequest grant =
        createDataAccessRequest(collectionId, requester.getUserId(), firstGrantedOn);
    dataAccessRequestDAO.insertDARDatasetRelation(grant.getReferenceId(), dataset.getDatasetId());
    approve(
        createDataAccessElection(grant.getReferenceId(), dataset.getDatasetId()),
        dataset,
        firstGrantedOn);

    // On its own the first grant's term has run out
    assertTrue(
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
            .getFirst()
            .expired());

    // A renewal is approved, restarting the term
    DataAccessRequest renewal =
        fileFollowOn(requester, collectionId, grant, List.of(dataset), 10 * day, false);
    approve(
        createDataAccessElection(renewal.getReferenceId(), dataset.getDatasetId()),
        dataset,
        renewal.getSubmissionDate());

    DarMetricsSummary renewed =
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
            .getFirst();
    assertEquals(
        firstGrantedOn.getTime(),
        renewed.submissionDate().getTime(),
        "The row is submitted on the day access began, not the day it was last renewed");
    assertFalse(renewed.expired(), "The renewal's term governs, and it has not run out");

    // The closeout ends the grant early, and the collection still belongs in the history
    fileFollowOn(requester, collectionId, renewal, List.of(dataset), 0, true);

    List<DarMetricsSummary> closedOut =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            dataset.getDatasetId());
    assertEquals(1, closedOut.size(), "A closed-out grant is still part of the dataset's history");
    assertEquals(
        firstGrantedOn.getTime(),
        closedOut.getFirst().submissionDate().getTime(),
        "Closing out does not change when access began");
    assertTrue(
        closedOut.getFirst().expired(),
        "The closeout ended access, though the renewal it cut short had time left");

    List<DarMetricsSummary> byStudy =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);
    assertEquals(1, byStudy.size(), "The study keeps the closed-out grant in its history too");
    assertEquals(firstGrantedOn.getTime(), byStudy.getFirst().submissionDate().getTime());
    assertTrue(byStudy.getFirst().expired());
  }

  @Test
  void testCollectionDatasetsAndGrantsIgnoreDraftDarWithCloseoutSupplement() {
    StudyDar grant = createStudyDar();
    castFinalVote(grant.dar().getReferenceId(), grant.dataset(), new Date(), true);
    Integer collectionId = grant.dar().getCollectionId();
    Dataset earlierDataset = createStudyDataset(grant.studyId());
    DataAccessRequest earlier = createDataAccessRequest(grant.dar().getUserId(), collectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(
        earlier.getReferenceId(), earlierDataset.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        earlier.getReferenceId(), grant.dataset().getDatasetId());

    Dataset draftOnlyDataset = createStudyDataset(grant.studyId());
    DataAccessRequestData draftData = new DataAccessRequestData();
    draftData.setCloseoutSupplement(
        new CloseoutSupplement(List.of("Completed"), "", grant.dar().getUserId()));
    String draftReferenceId = "synthetic-draft-closeout";
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, draftReferenceId, grant.dar().getUserId(), draftData, "synthetic-era");
    setDarSubmissionDate(draftReferenceId, null);
    dataAccessRequestDAO.insertDARDatasetRelation(
        draftReferenceId, draftOnlyDataset.getDatasetId());

    StudyDar otherCollection = createStudyDar();
    assertEquals(
        Set.of(grant.dataset().getDatasetId(), earlierDataset.getDatasetId()),
        Set.copyOf(dataAccessRequestDAO.findDatasetIdsByCollectionId(collectionId)));
    assertFalse(dataAccessRequestDAO.hasSubmittedCloseout(collectionId));
    assertFalse(
        dataAccessRequestDAO.hasSubmittedCloseoutForReferenceIds(
            List.of(grant.dar().getReferenceId(), otherCollection.dar().getReferenceId())));
    assertEquals(
        Set.of(grant.dataset().getDatasetId()),
        dataAccessRequestDAO.findDatasetApprovalsByDar(grant.dar().getReferenceId()));
    assertEquals(
        1, dataAccessRequestDAO.findApprovedDARsByDatasetId(grant.dataset().getDatasetId()).size());
  }

  @Test
  void testHasElectionsInCollection() {
    StudyDar withElection = createStudyDar();
    Integer collectionId = withElection.dar().getCollectionId();
    StudyDar other = createStudyDar();
    assertFalse(dataAccessRequestDAO.hasElectionsInCollection(collectionId));

    // A canceled RP election on a sibling DAR still counts.
    DataAccessRequest sibling =
        createDataAccessRequest(withElection.dar().getUserId(), collectionId);
    Integer electionId =
        electionDAO.insertElection(
            ElectionType.RP.getValue(),
            ElectionStatus.CANCELED.getValue(),
            sibling.getReferenceId(),
            withElection.dataset().getDatasetId());

    assertTrue(dataAccessRequestDAO.hasElectionsInCollection(collectionId));
    assertFalse(dataAccessRequestDAO.hasElectionsInCollection(other.dar().getCollectionId()));

    electionDAO.archiveElectionByIds(List.of(electionId));
    assertTrue(dataAccessRequestDAO.hasElectionsInCollection(collectionId));
  }

  @Test
  void testSubmittedOriginalDarWithCloseoutSupplementIsNotACloseout() {
    StudyDar grant = createStudyDar();
    castFinalVote(grant.dar().getReferenceId(), grant.dataset(), new Date(), true);
    Integer collectionId = grant.dar().getCollectionId();
    // Only a progress report (non-null parent_id) can close out a collection.
    DataAccessRequestData data = new DataAccessRequestData();
    data.setCloseoutSupplement(
        new CloseoutSupplement(List.of("Completed"), "", grant.dar().getUserId()));
    String referenceId = "synthetic-original-with-closeout";
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, grant.dar().getUserId(), data, "synthetic-era");
    dataAccessRequestDAO.insertDARDatasetRelation(referenceId, grant.dataset().getDatasetId());

    assertFalse(dataAccessRequestDAO.hasSubmittedCloseout(collectionId));
    assertFalse(
        dataAccessRequestDAO.hasSubmittedCloseoutForReferenceIds(
            List.of(grant.dar().getReferenceId())));
    assertEquals(
        Set.of(grant.dataset().getDatasetId()),
        dataAccessRequestDAO.findDatasetApprovalsByDar(grant.dar().getReferenceId()));
  }

  /**
   * A closeout ends the collection's grant outright, so every dataset it reached is closed even
   * when the closeout's own report names only some of them. That matches how
   * findApprovedDARsByDatasetId and its neighbours already treat a closeout - they drop the whole
   * collection the moment one exists.
   */
  @Test
  void testResetDarApprovalSO() {
    StudyDar s = createStudyDar();
    String referenceId = s.dar().getReferenceId();
    dataAccessRequestDAO.updateRequiresSOApproval(true, referenceId);
    dataAccessRequestDAO.updateDarApprovalSO(s.dar().getUserId(), referenceId);
    assertNotNull(
        dataAccessRequestDAO.findByReferenceId(referenceId).getApprovingSigningOfficialUserId());

    dataAccessRequestDAO.resetDarApprovalSO(referenceId);

    DataAccessRequest reset = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertNull(reset.getApprovingSigningOfficialUserId());
    assertNull(reset.getApprovingSigningOfficialApprovedDate());
    // The requirement stays until the next submit works it out again.
    assertTrue(reset.getRequiresSOApproval());
  }

  @Test
  void testUpdateDraftToSubmittedForCollectionRemovesSigningOfficialApproval() {
    StudyDar s = createStudyDar();
    String referenceId = s.dar().getReferenceId();
    // An approval left on a draft by data from before drafts could not be approved.
    dataAccessRequestDAO.updateRequiresSOApproval(true, referenceId);
    dataAccessRequestDAO.updateDarApprovalSO(s.dar().getUserId(), referenceId);

    dataAccessRequestDAO.updateDraftToSubmittedForCollection(
        s.dar().getCollectionId(), referenceId);

    DataAccessRequest submitted = dataAccessRequestDAO.findByReferenceId(referenceId);
    assertNotNull(submitted.getSubmissionDate());
    assertNull(submitted.getApprovingSigningOfficialUserId());
    assertNull(submitted.getApprovingSigningOfficialApprovedDate());
    // NULL (no requirement), not FALSE: the model maps both to false, so read the column.
    Boolean requirementIsNull =
        jdbi.withHandle(
            h ->
                h.createQuery(
                        "SELECT requires_so_approval IS NULL FROM data_access_request "
                            + "WHERE reference_id = :referenceId")
                    .bind("referenceId", referenceId)
                    .mapTo(Boolean.class)
                    .one());
    assertTrue(requirementIsNull);
  }

  @Test
  void testFindSummaryMetricApprovedDARsClosesOutEveryDatasetInTheCollection() {
    User requester = createUserWithInstitution();
    Integer studyId = createStudy(requester);
    Dataset namedByTheCloseout = createStudyDataset(studyId);
    Dataset leftOutOfTheCloseout = createStudyDataset(studyId);

    Date grantedOn = new Date(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30));
    Integer collectionId = createDarCollection(requester.getUserId());
    DataAccessRequest grant =
        createDataAccessRequest(collectionId, requester.getUserId(), grantedOn);
    dataAccessRequestDAO.insertDARDatasetRelation(
        grant.getReferenceId(), namedByTheCloseout.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        grant.getReferenceId(), leftOutOfTheCloseout.getDatasetId());
    approve(
        createDataAccessElection(grant.getReferenceId(), namedByTheCloseout.getDatasetId()),
        namedByTheCloseout,
        grantedOn);
    approve(
        createDataAccessElection(grant.getReferenceId(), leftOutOfTheCloseout.getDatasetId()),
        leftOutOfTheCloseout,
        grantedOn);

    assertEquals(
        Set.of(namedByTheCloseout.getDatasetId(), leftOutOfTheCloseout.getDatasetId()),
        Set.copyOf(dataAccessRequestDAO.findDatasetIdsByCollectionId(collectionId)));
    assertFalse(dataAccessRequestDAO.hasSubmittedCloseout(collectionId));
    assertFalse(
        dataAccessRequestDAO.hasSubmittedCloseoutForReferenceIds(List.of(grant.getReferenceId())));
    assertFalse(dataAccessRequestDAO.findDatasetApprovalsByDar(grant.getReferenceId()).isEmpty());

    // A legacy partial closeout must also end the entire collection, before SO approval.
    DataAccessRequest closeout =
        fileFollowOn(requester, collectionId, grant, List.of(namedByTheCloseout), 0, true);
    assertNull(closeout.getApprovingSigningOfficialUserId());
    assertTrue(dataAccessRequestDAO.hasSubmittedCloseout(collectionId));
    assertTrue(
        dataAccessRequestDAO.hasSubmittedCloseoutForReferenceIds(List.of(grant.getReferenceId())));
    assertTrue(dataAccessRequestDAO.findDatasetApprovalsByDar(grant.getReferenceId()).isEmpty());
    assertTrue(
        dataAccessRequestDAO
            .findApprovedDARsByDatasetId(namedByTheCloseout.getDatasetId())
            .isEmpty());
    assertTrue(
        dataAccessRequestDAO
            .findApprovedDARsByDatasetId(leftOutOfTheCloseout.getDatasetId())
            .isEmpty());

    List<DarMetricsSummary> onNamed =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            namedByTheCloseout.getDatasetId());
    assertEquals(1, onNamed.size(), "A closed-out grant stays in the dataset's history");
    assertTrue(onNamed.getFirst().expired(), "The closeout ended this dataset's grant");

    List<DarMetricsSummary> onLeftOut =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
            leftOutOfTheCloseout.getDatasetId());
    assertEquals(1, onLeftOut.size(), "A closed-out grant stays in this dataset's history too");
    assertTrue(
        onLeftOut.getFirst().expired(),
        "The closeout ends the whole collection, including datasets its report left out");

    List<DarMetricsSummary> byStudy =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);
    assertEquals(1, byStudy.size());
    assertTrue(byStudy.getFirst().expired(), "The study's grant is closed out along with it");
  }

  /**
   * The study list is newest first, and the date it sorts by has to be the date it shows. A
   * collection whose grant is old but recently renewed is older, for this purpose, than one granted
   * last month and never renewed - the cards carry the first submission, so that is what orders
   * them. StudyDarHistory renders the list as it arrives and never re-sorts.
   */
  @Test
  void testFindSummaryMetricApprovedDARsByStudyIdOrdersByTheDateItShows() {
    User requester = createUserWithInstitution();
    Integer studyId = createStudy(requester);
    Dataset dataset = createStudyDataset(studyId);
    long day = TimeUnit.DAYS.toMillis(1);

    // Granted long ago, renewed recently
    Date oldGrantOn = new Date(System.currentTimeMillis() - 400 * day);
    Integer renewedCollection = createDarCollection(requester.getUserId());
    DataAccessRequest oldGrant =
        createDataAccessRequest(renewedCollection, requester.getUserId(), oldGrantOn);
    dataAccessRequestDAO.insertDARDatasetRelation(
        oldGrant.getReferenceId(), dataset.getDatasetId());
    approve(
        createDataAccessElection(oldGrant.getReferenceId(), dataset.getDatasetId()),
        dataset,
        oldGrantOn);
    DataAccessRequest renewal =
        fileFollowOn(requester, renewedCollection, oldGrant, List.of(dataset), 5 * day, false);
    approve(
        createDataAccessElection(renewal.getReferenceId(), dataset.getDatasetId()),
        dataset,
        renewal.getSubmissionDate());

    // Granted more recently, never renewed
    Date recentGrantOn = new Date(System.currentTimeMillis() - 100 * day);
    Integer freshCollection = createDarCollection(requester.getUserId());
    DataAccessRequest recentGrant =
        createDataAccessRequest(freshCollection, requester.getUserId(), recentGrantOn);
    dataAccessRequestDAO.insertDARDatasetRelation(
        recentGrant.getReferenceId(), dataset.getDatasetId());
    approve(
        createDataAccessElection(recentGrant.getReferenceId(), dataset.getDatasetId()),
        dataset,
        recentGrantOn);

    List<DarMetricsSummary> byStudy =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);

    assertEquals(2, byStudy.size());
    assertEquals(
        recentGrantOn.getTime(),
        byStudy.getFirst().submissionDate().getTime(),
        "The collection granted most recently comes first");
    assertEquals(
        oldGrantOn.getTime(),
        byStudy.getLast().submissionDate().getTime(),
        "A renewal does not move an old grant to the top of the list");
  }

  private void assertSourcesTheDar(
      List<DarMetricsSummary> summaries, DataAccessRequest dar, User requester, String message) {
    assertEquals(1, summaries.size(), message);
    assertEquals(dar.getReferenceId(), summaries.getFirst().referenceId(), message);
    assertEquals(
        institutionDAO.findInstitutionById(requester.getInstitutionId()).getName(),
        summaries.getFirst().institutionName(),
        message);
  }

  /**
   * The research use statement and the non-technical summary are different texts, and each query
   * returns both. Distinct values, so a query that selected the same key twice or swapped the two
   * columns would fail here.
   */
  @Test
  void testFindSummaryMetricApprovedDARsReturnsTheRusAndTheNonTechnicalSummary() {
    User requester = createUserWithInstitution();
    Integer studyId = createStudy(requester);
    Dataset dataset = createStudyDataset(studyId);
    Date grantedOn = new Date(System.currentTimeMillis() - 60_000);
    Integer collectionId = createDarCollection(requester.getUserId());
    DataAccessRequest dar = createDataAccessRequest(collectionId, requester.getUserId(), grantedOn);
    DataAccessRequestData data = dar.getData();
    data.setRus("The technical account of how the data will be used");
    data.setNonTechRus("A lay description of the research");
    dataAccessRequestDAO.updateDataByReferenceId(
        dar.getReferenceId(), requester.getUserId(), data, null);
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), dataset.getDatasetId());
    approve(
        createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId()), dataset, grantedOn);

    for (DarMetricsSummary summary :
        List.of(
            dataAccessRequestDAO
                .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(dataset.getDatasetId())
                .getFirst(),
            dataAccessRequestDAO
                .findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId)
                .getFirst())) {
      assertEquals("The technical account of how the data will be used", summary.rus());
      assertEquals("A lay description of the research", summary.nonTechRus());
    }
  }

  private Integer createStudy(User creator) {
    return studyDAO.insertStudy(
        randomAlphabetic(20),
        randomAlphabetic(20),
        randomAlphabetic(20),
        null,
        List.of(randomAlphabetic(10)),
        true,
        creator.getUserId(),
        UUID.randomUUID());
  }

  private Dataset createStudyDataset(Integer studyId) {
    Dataset dataset = createDataset();
    datasetDAO.updateStudyId(dataset.getDatasetId(), studyId);
    return dataset;
  }

  private void approve(Election election, Dataset dataset, Date decidedOn) {
    castFinalVote(election, dataset, decidedOn, true);
  }

  private void reject(Election election, Dataset dataset, Date decidedOn) {
    castFinalVote(election, dataset, decidedOn, false);
  }

  private void castFinalVote(Election election, Dataset dataset, Date decidedOn, boolean approved) {
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(
        approved,
        "",
        decidedOn,
        vote.getVoteId(),
        false,
        election.getElectionId(),
        decidedOn,
        false);
  }

  private void approveDarForDataset(User user, Dataset dataset, Date now) {
    Integer collectionId =
        darCollectionDAO.insertDarCollection(
            "DAR-" + randomAlphabetic(10), user.getUserId(), new Date());
    DataAccessRequest dar = createDataAccessRequest(collectionId, user.getUserId(), now);
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), dataset.getDatasetId());
    Election election = createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(true, "", now, vote.getVoteId(), false, election.getElectionId(), now, false);
  }

  @Test
  void testFindProgressReportsByDatasetIdAndStudyId() {
    User user = createUserWithInstitution();
    Dataset dataset = createDataset();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            null,
            List.of(randomAlphabetic(10)),
            true,
            user.getUserId(),
            UUID.randomUUID());
    datasetDAO.updateStudyId(dataset.getDatasetId(), studyId);
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());

    // The originating DAR has no parent, so it is never a progress report
    DataAccessRequest parentDar = createDataAccessRequest(user.getUserId(), collectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(
        parentDar.getReferenceId(), dataset.getDatasetId());

    DataAccessRequest olderReport =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, parentDar.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        olderReport.getReferenceId(), dataset.getDatasetId());
    // Reports chain: each DAR may only parent a single progress report
    DataAccessRequest newerReport =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, olderReport.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        newerReport.getReferenceId(), dataset.getDatasetId());

    // Archived progress reports are excluded
    DataAccessRequest archivedReport =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, newerReport.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        archivedReport.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.archiveByReferenceIds(List.of(archivedReport.getReferenceId()));

    // Progress reports on an unrelated dataset/study are excluded
    Dataset otherDataset = createDataset();
    DataAccessRequest otherReport =
        createProgressReport(
            user.getEraCommonsId(), user.getUserId(), collectionId, archivedReport.getId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        otherReport.getReferenceId(), otherDataset.getDatasetId());

    List<DataAccessRequest> byDataset =
        dataAccessRequestDAO.findProgressReportsByDatasetId(dataset.getDatasetId());
    List<DataAccessRequest> byStudy = dataAccessRequestDAO.findProgressReportsByStudyId(studyId);

    // Both queries return only the two live reports, most recent first
    assertEquals(
        List.of(newerReport.getReferenceId(), olderReport.getReferenceId()),
        byDataset.stream().map(DataAccessRequest::getReferenceId).toList());
    assertEquals(
        List.of(newerReport.getReferenceId(), olderReport.getReferenceId()),
        byStudy.stream().map(DataAccessRequest::getReferenceId).toList());
    assertTrue(byStudy.stream().allMatch(dar -> dar.getParentId() != null));
  }

  // findAllDraftDataAccessRequests should exclude archived DARs
  @Test
  void testFindAllDraftsArchived() {
    List<DataAccessRequest> dars = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertTrue(dars.isEmpty());

    User user = createUserWithInstitution();
    DataAccessRequest testDar = createDraftDAR(user);
    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar.getReferenceId()));
    List<DataAccessRequest> returnedDARs = dataAccessRequestDAO.findAllDraftDataAccessRequests();
    assertTrue(returnedDARs.isEmpty());
  }

  // findAllDraftsByUserId should exclude archived DARs
  @Test
  void testFindAllDraftsByUserIdArchived() {
    User user = createUserWithInstitution();

    List<DataAccessRequest> dars = dataAccessRequestDAO.findAllDraftsByUserId(user.getUserId());
    assertTrue(dars.isEmpty());

    DataAccessRequest testDar = createDraftDAR(user);
    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar.getReferenceId()));
    List<DataAccessRequest> returnedDARs =
        dataAccessRequestDAO.findAllDraftsByUserId(user.getUserId());
    assertTrue(returnedDARs.isEmpty());
  }

  // findByReferenceId should exclude archived DARs
  @Test
  void testFindByReferenceIdArchived() {
    String darCode = uniqueDarCode();
    Dataset dataset = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    DataAccessRequest testDar = createDAR(user, dataset, darCode);
    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar.getReferenceId()));
    DataAccessRequest returnedDAR =
        dataAccessRequestDAO.findByReferenceId(testDar.getReferenceId());
    assertNull(returnedDAR);
  }

  // findByReferenceIds should exclude archived DARs
  @Test
  void testFindByReferenceIdsArchived() {
    String darCode1 = uniqueDarCode();
    String darCode2 = uniqueDarCode();
    Dataset dataset1 = createDARDAOTestDataset();
    Dataset dataset2 = createDARDAOTestDataset();
    User user = createUserWithInstitution();
    DataAccessRequest testDar1 = createDAR(user, dataset1, darCode1);
    DataAccessRequest testDar2 = createDAR(user, dataset2, darCode2);

    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar1.getReferenceId()));
    dataAccessRequestDAO.archiveByReferenceIds(List.of(testDar2.getReferenceId()));
    List<DataAccessRequest> returnedDAR =
        dataAccessRequestDAO.findByReferenceIds(
            List.of(testDar1.getReferenceId(), testDar2.getReferenceId()));
    assertTrue(returnedDAR.isEmpty());
  }

  @Test
  void createProgressReport() {
    DarCollection darCollection = createDarCollection();
    DataAccessRequest dar = new ArrayList<>(darCollection.getDars().values()).getFirst();
    DataAccessRequest progressReport =
        createProgressReport(
            createUser().getEraCommonsId(),
            dar.getUserId(),
            darCollection.getDarCollectionId(),
            dar.getId());

    assertNotNull(progressReport);
    assertEquals(dar.getId(), progressReport.getParentId());
    assertEquals(dar.getCollectionId(), progressReport.getCollectionId());
    assertEquals(dar.getUserId(), progressReport.getUserId());
    assertNotNull(progressReport.getData());
    assertNotNull(progressReport.getCreateDate());
    assertNotNull(progressReport.getSubmissionDate());
    assertNotNull(progressReport.getUpdateDate());
    assertNotEquals(dar.getReferenceId(), progressReport.getReferenceId());
    assertTrue(progressReport.getProgressReport());
  }

  @Test
  void insertProgressReport_WithExistingProgressReport() {
    DarCollection darCollection = createDarCollection();
    DataAccessRequest dar = darCollection.getDars().values().stream().findFirst().orElseThrow();
    String eraCommonsId = dar.getEraCommonsId();
    Integer userId = dar.getUserId();
    Integer darCollectionId = darCollection.getDarCollectionId();
    Integer id = dar.getId();
    DataAccessRequest progressReport =
        createProgressReport(dar.getEraCommonsId(), userId, darCollectionId, id);
    assertNotNull(progressReport);

    // Insert of second progress report should fail.
    assertThrows(
        JdbiException.class, () -> createProgressReport(eraCommonsId, userId, darCollectionId, id));

    // Check that the first progress report is not updated.
    DataAccessRequest firstProgressReport =
        dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId());
    assertEquals(progressReport.id, firstProgressReport.id);
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanInterval() {
    User userOne = createUserWithInstitution();
    Integer userOneId = userOne.getUserId();
    Integer collectionOneId = createDarCollection(userOneId);
    Integer collectionTwoId = createDarCollection(userOneId);
    createDataAccessRequest(
        collectionOneId,
        userOneId,
        new Date(Instant.now().minus(360, ChronoUnit.DAYS).toEpochMilli()));
    createDataAccessRequest(
        collectionTwoId,
        userOneId,
        new Date(Instant.now().minus(15, ChronoUnit.DAYS).toEpochMilli()));

    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(365, ChronoUnit.DAYS)));
    assertFalse(dars.isEmpty());
    assertEquals(1, dars.size());
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanIntervalSkipsEntriesBeforeNotBefore() {
    User userOne = createUserWithInstitution();
    Integer userOneId = userOne.getUserId();
    Integer collectionOneId = createDarCollection(userOneId);
    Integer collectionTwoId = createDarCollection(userOneId);
    createDataAccessRequest(
        collectionOneId, userOneId, Date.from(Instant.now().minus(360, ChronoUnit.DAYS)));
    createDataAccessRequest(
        collectionTwoId, userOneId, Date.from(Instant.now().minus(15, ChronoUnit.DAYS)));

    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(2, ChronoUnit.DAYS)));
    assertTrue(dars.isEmpty());
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanIntervalNoneInRange() {
    DarCollection darCollection = createDarCollection();
    darCollection
        .getDars()
        .keySet()
        .forEach(
            referenceId ->
                dataAccessRequestDAO.updateDraftToSubmittedForCollection(
                    darCollection.getDarCollectionId(), referenceId));
    // query far enough into the past so slight clock variations do not matter for this test
    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(365, ChronoUnit.DAYS)));
    assertTrue(dars.isEmpty());
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanIntervalWithExpiringEntries() {
    User userOne = createUserWithInstitution();
    Integer userOneId = userOne.getUserId();
    Integer userTwoId = createUserWithInstitution().getUserId();

    Dataset dataset = createDataset(userOneId);
    Dataset datasetTwo = createDataset(userTwoId);
    Integer collectionOneId = createDarCollection(userOneId);
    Integer collectionTwoId = createDarCollection(userTwoId);
    DataAccessRequest darOne =
        createDataAccessRequest(
            collectionOneId, userOneId, Date.from(Instant.now().minus(365, ChronoUnit.DAYS)));
    DataAccessRequest darTwo = createDataAccessRequest(collectionTwoId, userTwoId, new Date());

    dataAccessRequestDAO.insertDARDatasetRelation(darOne.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        darTwo.getReferenceId(), datasetTwo.getDatasetId());

    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(366, ChronoUnit.DAYS)));

    assertNotNull(dars);
    assertEquals(1, dars.size());
    dars.forEach(
        dar -> {
          assertEquals(userOne.getUserId(), dar.getUserId());
          assertEquals(darOne.getReferenceId(), dar.getReferenceId());
          assertNotNull(dar.getDarCode());
        });
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanIntervalWithExpiringEntriesFromMultipleUsers() {
    Integer userOneId = createUserWithInstitution().getUserId();
    Integer userTwoId = createUserWithInstitution().getUserId();

    Dataset dataset = createDataset(userOneId);
    Dataset datasetTwo = createDataset(userTwoId);
    Dataset datasetThree = createDataset(userTwoId);
    Integer collectionOneId = createDarCollection(userOneId);
    Integer collectionTwoId = createDarCollection(userTwoId);
    DataAccessRequest darOne =
        createDataAccessRequest(
            collectionOneId, userOneId, Date.from(Instant.now().minus(365, ChronoUnit.DAYS)));
    DataAccessRequest darTwo =
        createDataAccessRequest(
            collectionTwoId, userTwoId, Date.from(Instant.now().minus(350, ChronoUnit.DAYS)));

    dataAccessRequestDAO.insertDARDatasetRelation(darOne.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        darTwo.getReferenceId(), datasetTwo.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        darTwo.getReferenceId(), datasetThree.getDatasetId());

    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(366, ChronoUnit.DAYS)));

    assertNotNull(dars);
    assertEquals(2, dars.size());
    dars.forEach(
        dar -> {
          assertNotNull(dar.getUserId());
          assertNotNull(dar.getReferenceId());
          assertNotNull(dar.getExpiresAt());
          assertNotNull(dar.getDarCode());
        });
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanIntervalWithNoExpiringEntries() {
    User userOne = createUserWithInstitution();
    Integer userOneId = userOne.getUserId();
    Integer userTwoId = createUserWithInstitution().getUserId();

    Dataset dataset = createDataset(userOneId);
    Dataset datasetTwo = createDataset(userTwoId);
    Integer collectionOneId = createDarCollection(userOneId);
    Integer collectionTwoId = createDarCollection(userTwoId);
    DataAccessRequest darOne =
        createDataAccessRequest(
            collectionOneId, userOneId, Date.from(Instant.now().minus(30, ChronoUnit.DAYS)));
    DataAccessRequest darTwo =
        createDataAccessRequest(
            collectionTwoId, userTwoId, Date.from(Instant.now().minus(30, ChronoUnit.DAYS)));

    dataAccessRequestDAO.insertDARDatasetRelation(darOne.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        darTwo.getReferenceId(), datasetTwo.getDatasetId());

    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(366, ChronoUnit.DAYS)));

    assertNotNull(dars);
    assertEquals(0, dars.size());
  }

  @Test
  void testFindAgedDARsByEmailTypeOlderThanIntervalExpiringEntriesDoesNotRepeatIfEmailSent() {
    User userOne = createUserWithInstitution();
    User userTwo = createUserWithInstitution();
    Integer userOneId = userOne.getUserId();
    Integer userTwoId = userTwo.getUserId();

    Dataset dataset = createDataset(userOneId);
    Dataset datasetTwo = createDataset(userTwoId);
    Dataset datasetThree = createDataset(userTwoId);
    Integer collectionOneId = createDarCollection(userOneId);
    Integer collectionTwoId = createDarCollection(userTwoId);
    // The query compares the submission date with now() in the database. Read the time from the
    // database too: its clock can be behind the JVM clock, and then darOne is not yet expired.
    Instant databaseNow = databaseNow();
    DataAccessRequest darOne =
        createDataAccessRequest(
            collectionOneId, userOneId, Date.from(databaseNow.minus(365, ChronoUnit.DAYS)));
    DataAccessRequest darTwo =
        createDataAccessRequest(
            collectionTwoId, userTwoId, Date.from(Instant.now().minus(366, ChronoUnit.DAYS)));

    dataAccessRequestDAO.insertDARDatasetRelation(darOne.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        darTwo.getReferenceId(), datasetTwo.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        darTwo.getReferenceId(), datasetThree.getDatasetId());
    mailMessageDAO.insert(
        new MailMessageInsert(
            darOne.getReferenceId(),
            null,
            userOneId,
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            Date.from(Instant.now()),
            "hello world!",
            "success",
            200,
            null));
    List<DataAccessRequest> dars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRATION_REMINDER.getTypeInt(),
            EXPIRE_WARN_INTERVAL,
            Timestamp.from(Instant.now().minus(367, ChronoUnit.DAYS)));

    assertNotNull(dars);
    assertEquals(1, dars.size());
    dars.forEach(
        dar -> {
          assertEquals(userTwo.getUserId(), dar.getUserId());
          assertEquals(darTwo.getReferenceId(), dar.getReferenceId());
          assertNotNull(dar.getDarCode());
        });

    List<DataAccessRequest> expiredDars =
        dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(
            EmailType.DAR_EXPIRED.getTypeInt(),
            EXPIRE_NOTICE_INTERVAL,
            Timestamp.from(Instant.now().minus(367, ChronoUnit.DAYS)));
    assertNotNull(expiredDars);
    assertEquals(2, expiredDars.size());
  }

  @Test
  void testMarkSOApprovalOfCloseout() {
    User user = createUserWithInstitution();
    User signingOfficial = createUserWithInstitution();
    Dataset dataset = createDataset(user.getUserId());
    Integer collection = createDarCollection(user.getUserId());
    DataAccessRequest darToStore =
        createDataAccessRequest(collection, user.getUserId(), Date.from(Instant.now()));
    dataAccessRequestDAO.insertDARDatasetRelation(
        darToStore.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.updateDarApprovalSO(
        signingOfficial.getUserId(), darToStore.getReferenceId());

    DataAccessRequest dar = dataAccessRequestDAO.findByReferenceId(darToStore.getReferenceId());

    assertEquals(dar.getApprovingSigningOfficialUserId(), signingOfficial.getUserId());
    assertNotNull(dar.getApprovingSigningOfficialApprovedDate());
  }

  @Test
  void testMarkSOApprovalOfDAR() {
    User user = createUserWithInstitution();
    User signingOfficial = createUserWithInstitution();
    Dataset dataset = createDataset(user.getUserId());
    Integer collection = createDarCollection(user.getUserId());
    DataAccessRequest darToStore =
        createDataAccessRequest(collection, user.getUserId(), Date.from(Instant.now()));
    dataAccessRequestDAO.insertDARDatasetRelation(
        darToStore.getReferenceId(), dataset.getDatasetId());
    dataAccessRequestDAO.updateRequiresSOApproval(true, darToStore.getReferenceId());
    dataAccessRequestDAO.updateDarApprovalSO(
        signingOfficial.getUserId(), darToStore.getReferenceId());

    DataAccessRequest dar = dataAccessRequestDAO.findByReferenceId(darToStore.getReferenceId());

    assertEquals(signingOfficial.getUserId(), dar.getApprovingSigningOfficialUserId());
    assertNotNull(dar.getApprovingSigningOfficialApprovedDate());
  }

  @Test
  void testUpdateSubmissionInstitution() {
    User user = createUserWithInstitution();
    DataAccessRequest dar =
        createDataAccessRequest(user.getUserId(), createDarCollection(user.getUserId()));

    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());

    assertEquals(
        new SubmissionInstitution(
            user.getInstitutionId().longValue(), getUserInstitution(user).getName()),
        findSubmissionInstitution(dar.getReferenceId()));
  }

  @Test
  void testUpdateSubmissionInstitution_NoInstitution() {
    User user = createUserWithInstitution();
    DataAccessRequest dar =
        createDataAccessRequest(user.getUserId(), createDarCollection(user.getUserId()));
    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());

    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), null);

    assertEquals(
        new SubmissionInstitution(null, null), findSubmissionInstitution(dar.getReferenceId()));
  }

  @Test
  void testSubmissionInstitution_NoSnapshotBeforeSubmission() {
    User user = createUserWithInstitution();
    DataAccessRequest dar =
        createDataAccessRequest(user.getUserId(), createDarCollection(user.getUserId()));

    assertEquals(
        new SubmissionInstitution(null, null, false),
        findSubmissionInstitution(dar.getReferenceId()));
  }

  @Test
  void testUpdateSubmissionInstitution_KeptWhenUserChangesInstitution() {
    User user = createUserWithInstitution();
    Integer newInstitutionId = createUserWithInstitution().getInstitutionId();
    Integer collectionId = createDarCollection(user.getUserId());
    DataAccessRequest parent = createDataAccessRequest(user.getUserId(), collectionId);
    dataAccessRequestDAO.updateSubmissionInstitution(
        parent.getReferenceId(), user.getInstitutionId());
    SubmissionInstitution recorded = findSubmissionInstitution(parent.getReferenceId());

    userDAO.updateInstitutionId(user.getUserId(), newInstitutionId);
    DataAccessRequest progressReport =
        createProgressReport(randomAlphabetic(10), user.getUserId(), collectionId, parent.getId());
    dataAccessRequestDAO.updateSubmissionInstitution(
        progressReport.getReferenceId(), newInstitutionId);

    assertEquals(recorded, findSubmissionInstitution(parent.getReferenceId()));
    assertEquals(
        newInstitutionId.longValue(),
        findSubmissionInstitution(progressReport.getReferenceId()).id());
  }

  @Test
  void testUpdateSubmissionInstitution_NameKeptWhenInstitutionDeleted() {
    User user = createUserWithInstitution();
    String institutionName = getUserInstitution(user).getName();
    DataAccessRequest dar =
        createDataAccessRequest(user.getUserId(), createDarCollection(user.getUserId()));
    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());

    institutionDAO.deleteInstitutionById(user.getInstitutionId());

    assertEquals(
        new SubmissionInstitution(null, institutionName),
        findSubmissionInstitution(dar.getReferenceId()));
  }

  @Test
  void testUpdateSubmissionInstitution_InstitutionAlreadyDeleted() {
    User user = createUserWithInstitution();
    DataAccessRequest dar =
        createDataAccessRequest(user.getUserId(), createDarCollection(user.getUserId()));
    institutionDAO.deleteInstitutionById(user.getInstitutionId());

    dataAccessRequestDAO.updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());

    assertEquals(
        new SubmissionInstitution(null, null), findSubmissionInstitution(dar.getReferenceId()));
  }

  private record SubmissionInstitution(Long id, String name, boolean hasSnapshotDate) {
    SubmissionInstitution(Long id, String name) {
      this(id, name, true);
    }
  }

  private static SubmissionInstitution findSubmissionInstitution(String referenceId) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT institution_id, institution_name, institution_snapshot_date FROM data_access_request WHERE reference_id = :referenceId")
                .bind("referenceId", referenceId)
                .map(
                    (rs, ctx) ->
                        new SubmissionInstitution(
                            rs.getObject("institution_id", Long.class),
                            rs.getString("institution_name"),
                            rs.getTimestamp("institution_snapshot_date") != null))
                .one());
  }

  /**
   * Replace parent implementation of `createDataset()`
   *
   * @return Dataset
   */
  private Dataset createDARDAOTestDataset() {
    User user = createUser();
    String name = "Name_" + randomAlphanumeric(20);
    String objectId = "Object ID_" + randomAlphanumeric(20);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    Integer id =
        datasetDAO.insertDataset(name, user.getUserId(), objectId, dataUse.toString(), null);
    List<DatasetProperty> list = new ArrayList<>();
    DatasetProperty dsp = new DatasetProperty();
    dsp.setDatasetId(id);
    dsp.setPropertyKey(1);
    dsp.setPropertyValue("Test_PropertyValue");
    dsp.setCreateDate(new Date());
    list.add(dsp);
    datasetDAO.insertDatasetProperties(list);
    return datasetDAO.findDatasetById(id);
  }

  /**
   * Creates a new user, dataset, data access request, and dar collection
   *
   * @return Populated DataAccessRequest
   */
  private DataAccessRequest createDataAccessRequest(Integer userId, Integer collectionId) {
    DataAccessRequestData data = createDataAccessRequestData();
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, userId, data, randomAlphabetic(10));
    return dataAccessRequestDAO.findByReferenceId(referenceId);
  }

  private DataAccessRequest createProgressReport(
      String eraCommonsId, Integer userId, Integer collectionId, Integer parentId) {
    DataAccessRequestData data = createDataAccessRequestData();
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertProgressReport(
        parentId, collectionId, referenceId, userId, data, eraCommonsId);
    return dataAccessRequestDAO.findByReferenceId(referenceId);
  }

  private static DataAccessRequest createDataAccessRequest(
      Integer collectionId, Integer userId, Date submissionDate) {
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setProjectTitle("Project Title: " + randomAlphabetic(50));
    data.setStatus("test");
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, userId, data, randomAlphabetic(10));
    setDarSubmissionDate(referenceId, submissionDate);
    return dataAccessRequestDAO.findByReferenceId(referenceId);
  }

  /**
   * The study query prunes to the study's datasets inside the window over elections and votes, so
   * the partition it sorts is bounded by the study rather than by the whole table. The partition
   * was already per dataset, so this must not change what comes back: a vote cast on a dataset
   * outside the study still has no bearing on one inside it, in either direction.
   */
  @Test
  void testFindSummaryMetricApprovedDARsByStudyIdIsUnaffectedByVotesOnOtherStudiesDatasets() {
    User user = createUserWithInstitution();
    Date now = new Date();
    Integer studyId =
        studyDAO.insertStudy(
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            randomAlphabetic(20),
            List.of(randomAlphabetic(10)),
            true,
            user.getUserId(),
            UUID.randomUUID());
    Dataset inStudy = createDataset();
    Dataset outsideStudy = createDataset();
    datasetDAO.updateStudyId(inStudy.getDatasetId(), studyId);

    // Approved on the study's dataset, denied later on one outside it
    Integer grantedCollection = createDarCollection(user.getUserId());
    DataAccessRequest granted = createDataAccessRequest(user.getUserId(), grantedCollection);
    dataAccessRequestDAO.insertDARDatasetRelation(granted.getReferenceId(), inStudy.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        granted.getReferenceId(), outsideStudy.getDatasetId());
    castFinalVote(granted.getReferenceId(), inStudy, now, true);
    castFinalVote(granted.getReferenceId(), outsideStudy, new Date(), false);

    // Approved only outside the study, and denied on the study's dataset
    Integer deniedCollection = createDarCollection(user.getUserId());
    DataAccessRequest denied = createDataAccessRequest(user.getUserId(), deniedCollection);
    dataAccessRequestDAO.insertDARDatasetRelation(denied.getReferenceId(), inStudy.getDatasetId());
    dataAccessRequestDAO.insertDARDatasetRelation(
        denied.getReferenceId(), outsideStudy.getDatasetId());
    castFinalVote(denied.getReferenceId(), inStudy, now, false);
    castFinalVote(denied.getReferenceId(), outsideStudy, new Date(), true);

    List<DarMetricsSummary> summaries =
        dataAccessRequestDAO.findSummaryMetricApprovedDARsByStudyIdIncludesExpired(studyId);

    assertEquals(1, summaries.size(), "only the DAR approved on the study's own dataset");
    assertEquals(granted.getReferenceId(), summaries.getFirst().referenceId());
  }

  @Test
  void testFindSummaryMetricApprovedDARsKeepsAPairReopenedWithNoNewVote() {
    StudyDar s = createStudyDar();
    castFinalVote(s.dar().getReferenceId(), s.dataset(), new Date(), true);

    reopen(s);

    assertApprovedInBothScopes(s, true);
  }

  @ParameterizedTest
  @CsvSource({"true, true", "false, true", "true, false"})
  void testFindSummaryMetricApprovedDARsFollowsTheReopenedElectionsDecision(
      boolean earlierApproved, boolean latestApproved) {
    StudyDar s = createStudyDar();
    castFinalVote(s.dar().getReferenceId(), s.dataset(), new Date(), earlierApproved);

    castFinalVote(reopen(s), s.dataset(), new Date(), latestApproved);

    assertApprovedInBothScopes(s, latestApproved);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void testFindSummaryMetricApprovedDARsReadsTheLastCastFinalVote(boolean lastCast) {
    StudyDar s = createStudyDar();
    Election election =
        createDataAccessElection(s.dar().getReferenceId(), s.dataset().getDatasetId());
    Date opened = new Date();
    Date later = new Date(opened.getTime() + 60_000);
    // Every chair's FINAL vote is created when the election opens; the one cast last decides
    Vote castLast = createFinalVote(createUser().getUserId(), election.getElectionId());
    Vote castFirst = createFinalVote(createUser().getUserId(), election.getElectionId());
    createFinalVote(createUser().getUserId(), election.getElectionId());
    updateVote(
        lastCast, "", later, castLast.getVoteId(), false, election.getElectionId(), opened, false);
    updateVote(
        !lastCast,
        "",
        opened,
        castFirst.getVoteId(),
        false,
        election.getElectionId(),
        opened,
        false);

    assertApprovedInBothScopes(s, lastCast);
  }

  @Test
  void testLockDataAccessRequest() {
    StudyDar s = createStudyDar();
    String referenceId = s.dar().getReferenceId();

    assertEquals(
        referenceId,
        dataAccessRequestDAO.inTransaction(dao -> dao.lockDataAccessRequest(referenceId)));
    assertNull(dataAccessRequestDAO.lockDataAccessRequest("no-such-reference-id"));
  }

  private record StudyDar(Integer studyId, Dataset dataset, DataAccessRequest dar) {}

  private StudyDar createStudyDar() {
    User user = createUserWithInstitution();
    Integer studyId = createStudy(user);
    Dataset dataset = createStudyDataset(studyId);
    DataAccessRequest dar =
        createDataAccessRequest(user.getUserId(), createDarCollection(user.getUserId()));
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), dataset.getDatasetId());
    return new StudyDar(studyId, dataset, dar);
  }

  @Test
  void testIsSubmittedAt() {
    StudyDar submitted = createStudyDar();
    DataAccessRequest stored =
        dataAccessRequestDAO.findByReferenceId(submitted.dar().getReferenceId());
    String draftReferenceId = "synthetic-draft-is-submitted";
    dataAccessRequestDAO.insertDataAccessRequest(
        submitted.dar().getCollectionId(),
        draftReferenceId,
        submitted.dar().getUserId(),
        new DataAccessRequestData(),
        "synthetic-era");
    setDarSubmissionDate(draftReferenceId, null);

    assertTrue(
        dataAccessRequestDAO.isUnderReviewAt(stored.getReferenceId(), stored.getSubmissionDate()));
    // The chair's copy comes from the collection query.
    DataAccessRequest fromCollection =
        darCollectionDAO
            .findDARCollectionByCollectionId(stored.getCollectionId())
            .getDars()
            .get(stored.getReferenceId());
    assertTrue(
        dataAccessRequestDAO.isUnderReviewAt(
            fromCollection.getReferenceId(), fromCollection.getSubmissionDate()));
    // Submitted again since it was read: a different submission date.
    assertFalse(
        dataAccessRequestDAO.isUnderReviewAt(
            stored.getReferenceId(), new Date(stored.getSubmissionDate().getTime() + 60_000)));
    assertFalse(dataAccessRequestDAO.isUnderReviewAt(draftReferenceId, new Date()));

    // Progress reports store now(), with microseconds. A caller's copy keeps milliseconds.
    jdbi.useHandle(
        h ->
            h.execute(
                "UPDATE data_access_request SET submission_date = '2026-03-04 05:06:07.123456' "
                    + "WHERE reference_id = ?",
                stored.getReferenceId()));
    DataAccessRequest micro = dataAccessRequestDAO.findByReferenceId(stored.getReferenceId());
    assertEquals(123_456_000, micro.getSubmissionDate().getNanos());
    assertTrue(
        dataAccessRequestDAO.isUnderReviewAt(micro.getReferenceId(), micro.getSubmissionDate()));
    assertTrue(
        dataAccessRequestDAO.isUnderReviewAt(
            micro.getReferenceId(), new Date(micro.getSubmissionDate().getTime())));
    assertFalse(
        dataAccessRequestDAO.isUnderReviewAt(
            micro.getReferenceId(), new Date(micro.getSubmissionDate().getTime() + 1)));
    assertFalse(dataAccessRequestDAO.isUnderReviewAt("no-such-reference-id", new Date()));
    assertFalse(dataAccessRequestDAO.isUnderReviewAt(draftReferenceId, null));

    // Canceled by its researcher: no longer under review, whatever the date.
    List<String> referenceIds = List.of(micro.getReferenceId(), draftReferenceId);
    assertFalse(dataAccessRequestDAO.hasCanceledForReferenceIds(referenceIds));
    dataAccessRequestDAO.cancelByReferenceIds(List.of(micro.getReferenceId()));
    assertFalse(
        dataAccessRequestDAO.isUnderReviewAt(micro.getReferenceId(), micro.getSubmissionDate()));
    assertTrue(dataAccessRequestDAO.hasCanceledForReferenceIds(referenceIds));
  }

  /** Archives the pair's elections and opens a new one with no vote cast, as a reopen does. */
  private Election reopen(StudyDar s) {
    List<Integer> earlier =
        electionDAO
            .findElectionsByReferenceIdAndDatasetId(
                s.dar().getReferenceId(), s.dataset().getDatasetId())
            .stream()
            .map(Election::getElectionId)
            .toList();
    electionDAO.archiveElectionByIds(earlier);
    return createDataAccessElection(s.dar().getReferenceId(), s.dataset().getDatasetId());
  }

  private void assertApprovedInBothScopes(StudyDar s, boolean approved) {
    int expected = approved ? 1 : 0;
    assertEquals(
        expected,
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(s.dataset().getDatasetId())
            .size(),
        "dataset scope");
    assertEquals(
        expected,
        dataAccessRequestDAO
            .findSummaryMetricApprovedDARsByStudyIdIncludesExpired(s.studyId())
            .size(),
        "study scope");
  }

  private void castFinalVote(String referenceId, Dataset dataset, Date on, boolean approved) {
    Election election = createDataAccessElection(referenceId, dataset.getDatasetId());
    Vote vote = createFinalVote(dataset.getCreateUserId(), election.getElectionId());
    updateVote(approved, "", on, vote.getVoteId(), false, election.getElectionId(), on, false);
  }

  private Integer createDarCollection(Integer createUserId) {
    String darCode = randomAlphabetic(20);
    return darCollectionDAO.insertDarCollection(darCode, createUserId, new Date());
  }

  private DarCollection createDarCollection() {
    User user = createUserWithInstitution();
    String darCode = uniqueDarCode();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(darCode, user.getUserId(), new Date());
    Dataset dataset = createDataset();
    DataAccessRequest dar = createDataAccessRequest(user.getUserId(), collectionId);
    dataAccessRequestDAO.insertDARDatasetRelation(dar.getReferenceId(), dataset.getDatasetId());
    Election cancelled =
        createCancelledAccessElection(dar.getReferenceId(), dataset.getDatasetId());
    Election access = createDataAccessElection(dar.getReferenceId(), dataset.getDatasetId());
    createFinalVote(user.getUserId(), cancelled.getElectionId());
    createFinalVote(user.getUserId(), access.getElectionId());
    createDataAccessRequest(user.getUserId(), collectionId);
    createDataAccessRequest(user.getUserId(), collectionId);
    return darCollectionDAO.findDARCollectionByCollectionId(collectionId);
  }

  private Election createCancelledAccessElection(String referenceId, Integer datasetId) {
    Integer electionId =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.CANCELED.getValue(),
            referenceId,
            datasetId);
    return electionDAO.findElectionById(electionId);
  }

  private Dataset createDataset() {
    User user = createUser();
    String name = "Name_" + randomAlphanumeric(20);
    String objectId = "Object ID_" + randomAlphanumeric(20);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    Integer id =
        datasetDAO.insertDataset(name, user.getUserId(), objectId, dataUse.toString(), null);
    createDatasetProperties(id);
    return datasetDAO.findDatasetById(id);
  }

  private Dataset createDataset(Integer userId) {
    Integer datasetId =
        datasetDAO.insertDataset(
            randomAlphabetic(20),
            userId,
            null,
            new DataUseBuilder().setGeneralUse(true).build().toString(),
            null);
    return datasetDAO.findDatasetById(datasetId);
  }

  private void createDatasetProperties(Integer datasetId) {
    List<DatasetProperty> list = new ArrayList<>();
    DatasetProperty dsp = new DatasetProperty();
    dsp.setDatasetId(datasetId);
    dsp.setPropertyKey(1);
    dsp.setPropertyValue("Test_PropertyValue");
    dsp.setCreateDate(new Date());
    list.add(dsp);
    datasetDAO.insertDatasetProperties(list);
  }

  private DataAccessRequest createDraftDataAccessRequest() {
    User user = createUser();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setProjectTitle("Project Title: " + randomAlphabetic(50));
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDraftDataAccessRequest(referenceId, user.getUserId(), data);
    return dataAccessRequestDAO.findByReferenceId(referenceId);
  }

  private String insertDarWithQuotedFreeText(Integer collectionId, Integer userId) {
    DataAccessRequestData data = createDataAccessRequestData();
    data.setRus(QUOTED_FREE_TEXT);
    data.setNonTechRus(QUOTED_FREE_TEXT);
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, userId, data, randomAlphabetic(10));
    return referenceId;
  }

  @Test
  void testFindByReferenceIdKeepsQuotedFreeText() {
    User user = createUserWithInstitution();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());
    String referenceId = insertDarWithQuotedFreeText(collectionId, user.getUserId());

    DataAccessRequest found = dataAccessRequestDAO.findByReferenceId(referenceId);

    assertNotNull(found);
    assertEquals(QUOTED_FREE_TEXT, found.getData().getRus());
    assertEquals(QUOTED_FREE_TEXT, found.getData().getNonTechRus());
  }

  @Test
  void testFindByReferenceIdsKeepsQuotedFreeText() {
    User user = createUserWithInstitution();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());
    String referenceId = insertDarWithQuotedFreeText(collectionId, user.getUserId());

    List<DataAccessRequest> found = dataAccessRequestDAO.findByReferenceIds(List.of(referenceId));

    assertEquals(1, found.size());
    assertEquals(QUOTED_FREE_TEXT, found.getFirst().getData().getRus());
  }

  /** Covers the row reducer, which parses the same column on its own path. */
  @Test
  void testFindDARCollectionByCollectionIdKeepsQuotedFreeText() {
    User user = createUserWithInstitution();
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), user.getUserId(), new Date());
    String referenceId = insertDarWithQuotedFreeText(collectionId, user.getUserId());

    DarCollection collection = darCollectionDAO.findDARCollectionByCollectionId(collectionId);

    assertNotNull(collection);
    assertEquals(QUOTED_FREE_TEXT, collection.getDars().get(referenceId).getData().getRus());
  }

  private Vote createFinalVote(Integer userId, Integer electionId) {
    return createVote(userId, electionId, VoteType.FINAL);
  }

  private Vote createVote(Integer userId, Integer electionId, VoteType voteType) {
    Integer voteId = voteDAO.insertVote(userId, electionId, voteType.getValue());
    return voteDAO.findVoteById(voteId);
  }

  private Election createDataAccessElection(String referenceId, Integer datasetId) {
    Integer electionId =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            referenceId,
            datasetId);
    return electionDAO.findElectionById(electionId);
  }
}
