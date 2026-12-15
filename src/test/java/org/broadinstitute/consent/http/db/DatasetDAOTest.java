package org.broadinstitute.consent.http.db;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.broadinstitute.consent.http.enumeration.ElectionStatus;
import org.broadinstitute.consent.http.enumeration.ElectionType;
import org.broadinstitute.consent.http.enumeration.FileCategory;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.enumeration.VoteType;
import org.broadinstitute.consent.http.models.ApprovedDataset;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DarCollection;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetAudit;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.DatasetStudySummary;
import org.broadinstitute.consent.http.models.Dictionary;
import org.broadinstitute.consent.http.models.FileStorageObject;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.rules.DACAutomationRule;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.jdbi.v3.core.statement.Update;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DatasetDAOTest extends DAOTestHelper {

  @Test
  void testInsertDatasetAllocatesUniqueAliasesConcurrently() throws Exception {
    int insertCount = 16;
    User user = createUser();
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    CountDownLatch ready = new CountDownLatch(insertCount);
    CountDownLatch start = new CountDownLatch(1);

    try (ExecutorService executor = Executors.newFixedThreadPool(insertCount)) {
      List<Future<Integer>> inserts =
          IntStream.range(0, insertCount)
              .mapToObj(
                  index ->
                      executor.submit(
                          () -> {
                            ready.countDown();
                            if (!start.await(10, TimeUnit.SECONDS)) {
                              throw new IllegalStateException("Timed out waiting to start insert");
                            }
                            return datasetDAO.insertDataset(
                                "Concurrent dataset " + index,
                                user.getUserId(),
                                "concurrent-object-" + index,
                                dataUse.toString(),
                                null);
                          }))
              .toList();

      try {
        assertTrue(ready.await(10, TimeUnit.SECONDS));
      } finally {
        start.countDown();
      }
      Set<Integer> aliases = new HashSet<>();
      for (Future<Integer> insert : inserts) {
        Dataset dataset = datasetDAO.findDatasetById(insert.get(10, TimeUnit.SECONDS));
        assertNotNull(dataset.getAlias());
        aliases.add(dataset.getAlias());
      }

      assertEquals(insertCount, aliases.size());
    }
  }

  @Test
  void testFindDatasetWithoutFSOInformation() {
    // The query under test specifically excludes FSO information
    // and INCLUDES User, Study, and Properties information
    Dataset dataset = insertDataset();
    Dataset siblingDataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    datasetDAO.updateStudyId(siblingDataset.getDatasetId(), study.getStudyId());
    createFileStorageObject(study.getUuid().toString(), FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    createFileStorageObject(
        dataset.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    Dataset foundDataset = datasetDAO.findDatasetWithoutFSOInformation(dataset.getDatasetId());
    // Explicitly check queried entities
    assertNotNull(foundDataset.getProperties());
    assertNotNull(foundDataset.getStudy().getProperties());
    assertEquals(study.getStudyId(), foundDataset.getStudy().getStudyId());
    assertEquals(
        Set.of(dataset.getDatasetId(), siblingDataset.getDatasetId()),
        foundDataset.getStudy().getDatasetIds());
    assertEquals(dataset.getCreateUserId(), foundDataset.getCreateUser().getUserId());
    // Explicitly check un-queried entities
    assertNull(foundDataset.getNihInstitutionalCertificationFile());
    assertNull(foundDataset.getStudy().getAlternativeDataSharingPlan());
  }

  @Test
  void testFindDatasetWithoutFSOInformationReportsRealDeletableValue() {
    User user = createUser();
    Dataset deletableDataset = insertDataset();
    Dataset inUseDataset = insertDataset();
    Dac dac = insertDac();
    createDarCollectionWithDatasets(dac.getDacId(), user, List.of(inUseDataset));

    assertTrue(
        datasetDAO
            .findDatasetWithoutFSOInformation(deletableDataset.getDatasetId())
            .getDeletable());
    assertFalse(
        datasetDAO.findDatasetWithoutFSOInformation(inUseDataset.getDatasetId()).getDeletable());
  }

  @Test
  void testFindMinimalDatasetByAlias() {
    // The query under test specifically excludes FSO and study information
    // and INCLUDES User and Dataset Properties information
    Dataset dataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    createFileStorageObject(study.getUuid().toString(), FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    createFileStorageObject(
        dataset.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    Dataset foundDataset = datasetDAO.findMinimalDatasetByAlias(dataset.getAlias());
    // Explicitly check queried entities
    assertNotNull(foundDataset.getProperties());
    assertEquals(study.getStudyId(), foundDataset.getStudyId());
    assertEquals(dataset.getCreateUserId(), foundDataset.getCreateUser().getUserId());
    // Explicitly check un-queried entities
    assertNull(foundDataset.getNihInstitutionalCertificationFile());
    assertNull(foundDataset.getStudy());
    assertNull(foundDataset.getStudy());
  }

  @Test
  void testFindAllDatasetStudySummariesDatasetAndStudy() {
    Dataset dataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());

    List<DatasetStudySummary> summaries = datasetDAO.findAllDatasetStudySummaries();
    assertThat(summaries, hasSize(1));
    assertEquals(dataset.getDatasetId(), summaries.getFirst().dataset_id());
    assertEquals(dataset.getCreateUserId(), summaries.getFirst().dataset_create_user_id());
    assertEquals(study.getStudyId(), summaries.getFirst().study_id());
    assertEquals(study.getCreateUserId(), summaries.getFirst().study_create_user_id());
    assertEquals(study.getPublicVisibility(), summaries.getFirst().public_visibility());
  }

  @Test
  void testFindAllDatasetStudySummariesDatasetOnly() {
    Dataset dataset = insertDataset();

    List<DatasetStudySummary> summaries = datasetDAO.findAllDatasetStudySummaries();
    assertThat(summaries, hasSize(1));
    assertEquals(dataset.getDatasetId(), summaries.getFirst().dataset_id());
    assertNull(summaries.getFirst().study_id());
  }

  @Test
  void testFindDatasetByIdWithDacAndConsent() {
    Dataset dataset = insertDataset();
    Dac dac = insertDac();
    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dac.getDacId());

    Dataset foundDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(foundDataset);
    assertEquals(dac.getDacId(), foundDataset.getDacId());
    assertFalse(foundDataset.getProperties().isEmpty());
    assertTrue(foundDataset.getDeletable());
    assertNotNull(foundDataset.getCreateUser());
  }

  @Test
  void testFindDatasetByIdWithDacAndConsentNotDeletable() {
    User user = createUser();
    Dataset d1 = insertDataset();
    Dataset d2 = insertDataset();
    Dac dac = insertDac();
    // Create a collection that references the created datasets
    createDarCollectionWithDatasets(dac.getDacId(), user, List.of(d1, d2));

    Dataset foundDataset = datasetDAO.findDatasetById(d1.getDatasetId());
    assertNotNull(foundDataset);
    assertEquals(dac.getDacId(), foundDataset.getDacId());
    assertFalse(foundDataset.getProperties().isEmpty());
    assertFalse(foundDataset.getDeletable());

    Dataset foundDataset2 = datasetDAO.findDatasetById(d2.getDatasetId());
    assertNotNull(foundDataset2);
    assertEquals(dac.getDacId(), foundDataset2.getDacId());
    assertFalse(foundDataset2.getProperties().isEmpty());
    assertFalse(foundDataset2.getDeletable());
  }

  @Test
  void testUpdateDatasetName() {
    Dataset dataset = insertDataset();
    String newName = randomAlphabetic(25);
    datasetDAO.updateDatasetName(dataset.getDatasetId(), newName);
    Dataset foundDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(foundDataset);
    assertEquals(newName, foundDataset.getName());
  }

  @Test
  void testFindDatasetByAlias() {
    Dataset dataset = insertDataset();

    Dataset foundDataset = datasetDAO.findDatasetByAlias(dataset.getAlias());

    assertNotNull(foundDataset);
    assertEquals(dataset.getDatasetId(), foundDataset.getDatasetId());
  }

  @Test
  void testFindDatasetByAliasAndIdPopulateAllChildCollections() {
    Dataset dataset = insertDataset();
    Dataset siblingDataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    datasetDAO.updateStudyId(siblingDataset.getDatasetId(), study.getStudyId());
    FileStorageObject alternativeDataSharingPlan =
        createFileStorageObject(
            study.getUuid().toString(), FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    FileStorageObject nihInstitutionalCertification =
        createFileStorageObject(
            dataset.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);

    List<Dataset> foundDatasets =
        List.of(
            datasetDAO.findDatasetByAlias(dataset.getAlias()),
            datasetDAO.findDatasetById(dataset.getDatasetId()));

    for (Dataset foundDataset : foundDatasets) {
      assertNotNull(foundDataset);
      assertEquals(dataset.getDatasetId(), foundDataset.getDatasetId());
      assertFalse(foundDataset.getProperties().isEmpty());
      assertEquals(dataset.getCreateUserId(), foundDataset.getCreateUser().getUserId());
      assertTrue(foundDataset.getDeletable());
      assertNotNull(foundDataset.getStudy());
      assertEquals(study.getStudyId(), foundDataset.getStudy().getStudyId());
      assertEquals(study.getUuid(), foundDataset.getStudy().getUuid());
      assertEquals(study.getProperties(), foundDataset.getStudy().getProperties());
      assertEquals(
          Set.of(dataset.getDatasetId(), siblingDataset.getDatasetId()),
          foundDataset.getStudy().getDatasetIds());
      assertEquals(
          alternativeDataSharingPlan, foundDataset.getStudy().getAlternativeDataSharingPlan());
      assertEquals(
          nihInstitutionalCertification, foundDataset.getNihInstitutionalCertificationFile());
    }
  }

  @Test
  void testFindDatasetByIdPopulatesStudyUpdateUser() {
    Dataset dataset = insertDataset();
    Study study = insertStudyWithProperties();
    User updateUser = createUser();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    studyDAO.updateStudy(
        study.getStudyId(),
        study.getName(),
        study.getDescription(),
        study.getPiName(),
        study.getPiEmail(),
        null,
        null,
        null,
        null,
        study.getDataTypes(),
        study.getPublicVisibility(),
        updateUser.getUserId());

    Dataset foundDataset = datasetDAO.findDatasetById(dataset.getDatasetId());

    assertNotNull(foundDataset.getStudy());
    assertEquals(updateUser.getUserId(), foundDataset.getStudy().getUpdateUserId());
  }

  @Test
  void testFindDatasetLookupsReturnNullForUnknownDataset() {
    assertNull(datasetDAO.findDatasetById(999999999));
    assertNull(datasetDAO.findDatasetByAlias(999999999));
    assertNull(datasetDAO.findDatasetWithoutFSOInformation(999999999));
    assertNull(datasetDAO.findDatasetIdById(999999999));
    assertNull(datasetDAO.findDatasetIdByAlias(999999999));
  }

  @Test
  void testFindDatasetIdByIdAndAlias() {
    Dataset dataset = insertDataset();
    assertEquals(dataset.getDatasetId(), datasetDAO.findDatasetIdById(dataset.getDatasetId()));
    assertEquals(dataset.getDatasetId(), datasetDAO.findDatasetIdByAlias(dataset.getAlias()));
  }

  @Test
  void testFindDatasetJoinsCallerTransaction() {
    // The assembling queries open their own REPEATABLE READ transaction, unless the caller already
    // established one, in which case they must join it rather than fail on a nested transaction
    // with a different isolation level.
    Dataset dataset = insertDataset();
    datasetDAO.useTransaction(
        TransactionIsolationLevel.READ_COMMITTED,
        dao -> {
          assertNotNull(dao.findDatasetById(dataset.getDatasetId()));
          assertNotNull(dao.findDatasetByAlias(dataset.getAlias()));
          assertNotNull(dao.findDatasetWithoutFSOInformation(dataset.getDatasetId()));
        });
  }

  @Test
  void testFindLatestFileByDatasetIdAndCategory() {
    Dataset dataset = insertDataset();
    String entityId = dataset.getDatasetId().toString();
    Instant now = Instant.now();
    // The newer file is inserted first so that a correct result cannot come from the
    // file_storage_object_id tiebreaker alone.
    FileStorageObject newerNihFile =
        createFileStorageObject(entityId, FileCategory.NIH_INSTITUTIONAL_CERTIFICATION, now);
    createFileStorageObject(
        entityId, FileCategory.NIH_INSTITUTIONAL_CERTIFICATION, now.minus(1, ChronoUnit.DAYS));
    createFileStorageObject(
        entityId, FileCategory.ALTERNATIVE_DATA_SHARING_PLAN, now.plus(1, ChronoUnit.DAYS));

    FileStorageObject foundFile =
        datasetDAO.findLatestFileByDatasetIdAndCategory(
            dataset.getDatasetId(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION.getValue());

    assertEquals(newerNihFile, foundFile);
    assertNull(
        datasetDAO.findLatestFileByDatasetIdAndCategory(
            dataset.getDatasetId(), FileCategory.DATA_USE_LETTER.getValue()));
  }

  @Test
  void testFindDatasetByIdWithoutStudyReturnsLatestNihFile() {
    Dataset dataset = insertDataset();
    String entityId = dataset.getDatasetId().toString();
    Instant now = Instant.now();
    FileStorageObject newerNihFile =
        createFileStorageObject(entityId, FileCategory.NIH_INSTITUTIONAL_CERTIFICATION, now);
    createFileStorageObject(
        entityId, FileCategory.NIH_INSTITUTIONAL_CERTIFICATION, now.minus(1, ChronoUnit.DAYS));

    Dataset foundDataset = datasetDAO.findDatasetById(dataset.getDatasetId());

    assertNull(foundDataset.getStudy());
    assertEquals(newerNihFile, foundDataset.getNihInstitutionalCertificationFile());
  }

  @Test
  void testFindDatasetsByIdListReturnsLatestNihFile() {
    Dataset dataset = insertDataset();
    String entityId = dataset.getDatasetId().toString();
    Instant now = Instant.now();
    FileStorageObject newerNihFile =
        createFileStorageObject(entityId, FileCategory.NIH_INSTITUTIONAL_CERTIFICATION, now);
    createFileStorageObject(
        entityId, FileCategory.NIH_INSTITUTIONAL_CERTIFICATION, now.minus(1, ChronoUnit.DAYS));
    createFileStorageObject(
        entityId, FileCategory.ALTERNATIVE_DATA_SHARING_PLAN, now.plus(1, ChronoUnit.DAYS));

    List<Dataset> foundDatasets = datasetDAO.findDatasetsByIdList(List.of(dataset.getDatasetId()));

    assertEquals(1, foundDatasets.size());
    assertEquals(newerNihFile, foundDatasets.getFirst().getNihInstitutionalCertificationFile());
  }

  @Test
  void testFindDatasetsByIdListWithoutFilesLeavesOutTheNihFile() {
    Dataset dataset = insertDataset();
    createFileStorageObject(
        dataset.getDatasetId().toString(),
        FileCategory.NIH_INSTITUTIONAL_CERTIFICATION,
        Instant.now());

    List<Dataset> foundDatasets =
        datasetDAO.findDatasetsByIdListWithoutFiles(List.of(dataset.getDatasetId()));

    assertEquals(1, foundDatasets.size());
    assertEquals(dataset.getDatasetId(), foundDatasets.getFirst().getDatasetId());
    assertEquals(dataset.getName(), foundDatasets.getFirst().getName());
    assertNull(foundDatasets.getFirst().getNihInstitutionalCertificationFile());
  }

  @Test
  void testFindDatasetsByAlias() {
    Dataset dataset1 = insertDataset();
    Dataset dataset2 = insertDataset();
    FileStorageObject dataset1NihFile =
        createFileStorageObject(
            dataset1.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    FileStorageObject dataset2NihFile =
        createFileStorageObject(
            dataset2.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);

    List<Dataset> foundDatasets =
        datasetDAO.findDatasetsByAlias(List.of(dataset1.getAlias(), dataset2.getAlias()));
    Map<Integer, Dataset> foundById =
        foundDatasets.stream().collect(Collectors.toMap(Dataset::getDatasetId, d -> d));

    assertEquals(Set.of(dataset1.getDatasetId(), dataset2.getDatasetId()), foundById.keySet());
    assertEquals(
        dataset1NihFile,
        foundById.get(dataset1.getDatasetId()).getNihInstitutionalCertificationFile());
    assertEquals(
        dataset2NihFile,
        foundById.get(dataset2.getDatasetId()).getNihInstitutionalCertificationFile());
    assertNull(foundById.get(dataset1.getDatasetId()).getStudy());
    assertNull(foundById.get(dataset2.getDatasetId()).getStudy());
  }

  @Test
  void testGetNIHInstitutionalFile() {
    Dataset dataset = insertDataset();

    // create unrelated file with the same id as dataset id but different category, timestamp before
    createFileStorageObject(
        dataset.getDatasetId().toString(), FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);

    FileStorageObject nihFile =
        createFileStorageObject(
            dataset.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);

    // create unrelated files with timestamp later than the NIH file: one attached to dataset, one
    // completely separate from the dataset. ensures that the Mapper is selecting only the NIH file.
    createFileStorageObject();
    createFileStorageObject(dataset.getDatasetId().toString(), FileCategory.DATA_USE_LETTER);

    Dataset found = datasetDAO.findDatasetById(dataset.getDatasetId());

    assertEquals(nihFile, found.getNihInstitutionalCertificationFile());
    assertEquals(nihFile.getBlobId(), found.getNihInstitutionalCertificationFile().getBlobId());
  }

  @Test
  void testGetNIHInstitutionalFile_AlwaysLatestUpdated() {
    Dataset dataset = insertDataset();

    String fileName = randomAlphabetic(10);
    String bucketName = randomAlphabetic(10);
    String gcsFileUri = randomAlphabetic(10);
    User createUser = createUser();

    Integer nihFileIdCreatedFirstUpdatedSecond =
        fileStorageObjectDAO.insertNewFile(
            fileName,
            FileCategory.NIH_INSTITUTIONAL_CERTIFICATION.getValue(),
            bucketName,
            gcsFileUri,
            dataset.getDatasetId().toString(),
            createUser.getUserId());
    setFileCreateDate(nihFileIdCreatedFirstUpdatedSecond, Instant.ofEpochMilli(100));

    Integer nihFileIdCreatedSecondUpdatedFirst =
        fileStorageObjectDAO.insertNewFile(
            fileName,
            FileCategory.NIH_INSTITUTIONAL_CERTIFICATION.getValue(),
            bucketName,
            gcsFileUri,
            dataset.getDatasetId().toString(),
            createUser.getUserId());
    setFileCreateDate(nihFileIdCreatedSecondUpdatedFirst, Instant.ofEpochMilli(110));

    User updateUser = createUser();

    fileStorageObjectDAO.updateFileById(
        nihFileIdCreatedSecondUpdatedFirst,
        randomAlphabetic(20),
        randomAlphabetic(20),
        updateUser.getUserId());

    setFileUpdateDate(nihFileIdCreatedSecondUpdatedFirst, Instant.ofEpochMilli(120));

    fileStorageObjectDAO.updateFileById(
        nihFileIdCreatedFirstUpdatedSecond,
        randomAlphabetic(20),
        randomAlphabetic(20),
        updateUser.getUserId());

    setFileUpdateDate(nihFileIdCreatedFirstUpdatedSecond, Instant.ofEpochMilli(130));

    Dataset found = datasetDAO.findDatasetById(dataset.getDatasetId());

    // returns last updated file
    assertEquals(
        nihFileIdCreatedFirstUpdatedSecond,
        found.getNihInstitutionalCertificationFile().getFileStorageObjectId());
  }

  @Test
  void testGetNIHInstitutionalFile_AlwaysLatestCreated() {
    Dataset dataset = insertDataset();

    String fileName = randomAlphabetic(10);
    String bucketName = randomAlphabetic(10);
    String gcsFileUri = randomAlphabetic(10);
    User createUser = createUser();

    Integer nihFileIdCreatedFirst =
        fileStorageObjectDAO.insertNewFile(
            fileName,
            FileCategory.NIH_INSTITUTIONAL_CERTIFICATION.getValue(),
            bucketName,
            gcsFileUri,
            dataset.getDatasetId().toString(),
            createUser.getUserId());
    setFileCreateDate(nihFileIdCreatedFirst, Instant.ofEpochMilli(100));

    User updateUser = createUser();

    fileStorageObjectDAO.updateFileById(
        nihFileIdCreatedFirst, randomAlphabetic(20), randomAlphabetic(20), updateUser.getUserId());

    setFileUpdateDate(nihFileIdCreatedFirst, Instant.ofEpochMilli(120));

    Integer nihFileIdCreatedSecond =
        fileStorageObjectDAO.insertNewFile(
            fileName,
            FileCategory.NIH_INSTITUTIONAL_CERTIFICATION.getValue(),
            bucketName,
            gcsFileUri,
            dataset.getDatasetId().toString(),
            createUser.getUserId());
    setFileCreateDate(nihFileIdCreatedSecond, Instant.ofEpochMilli(130));

    Dataset found = datasetDAO.findDatasetById(dataset.getDatasetId());

    // returns last updated file
    assertEquals(
        nihFileIdCreatedSecond,
        found.getNihInstitutionalCertificationFile().getFileStorageObjectId());
  }

  @Test
  void testGetNIHInstitutionalFile_NotDeleted() {
    Dataset dataset = insertDataset();

    FileStorageObject nihFile =
        createFileStorageObject(
            dataset.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);

    User deleteUser = createUser();

    fileStorageObjectDAO.deleteFileById(nihFile.getFileStorageObjectId(), deleteUser.getUserId());

    Dataset found = datasetDAO.findDatasetById(dataset.getDatasetId());

    assertNull(found.getNihInstitutionalCertificationFile());
  }

  @Test
  void testGetDictionaryTerms() {
    List<Dictionary> terms = datasetDAO.getDictionaryTerms();
    assertFalse(terms.isEmpty());
    terms.forEach(
        t -> {
          assertNotNull(t.getKeyId());
          assertNotNull(t.getKey());
        });
  }

  @Test
  void testFindDatasetsByIdList() {
    Dataset dataset = insertDataset();
    Dac dac = insertDac();
    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dac.getDacId());
    FileStorageObject nihFile =
        createFileStorageObject(
            dataset.getDatasetId().toString(), FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);

    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(List.of(dataset.getDatasetId()));
    assertFalse(datasets.isEmpty());
    assertEquals(1, datasets.size());
    assertEquals(dac.getDacId(), datasets.getFirst().getDacId());
    assertFalse(datasets.getFirst().getProperties().isEmpty());
    assertNotNull(datasets.getFirst().getCreateUser());
    assertEquals(nihFile, datasets.getFirst().getNihInstitutionalCertificationFile());
    assertNull(datasets.getFirst().getStudy());
  }

  @Test
  void testFindDatasetsByEmptyIdList() {
    insertDataset();
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(List.of());
    assertTrue(datasets.isEmpty());
  }

  @Test
  void testFindDatasetsByNullIdList() {
    insertDataset();
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(null);
    assertTrue(datasets.isEmpty());
  }

  @Test
  void testFindDatasetIdsByStudyIdAndCreateUserId() {
    Study study = insertStudyWithProperties();
    Dataset created = insertDataset();
    Dataset othersInStudy = insertDataset();
    Dataset createdElsewhere = insertDataset();
    Integer userId = created.getCreateUserId();
    datasetDAO.updateDatasetCreateUserId(createdElsewhere.getDatasetId(), userId);
    datasetDAO.updateStudyId(created.getDatasetId(), study.getStudyId());
    datasetDAO.updateStudyId(othersInStudy.getDatasetId(), study.getStudyId());

    assertEquals(
        List.of(created.getDatasetId()),
        datasetDAO.findDatasetIdsByStudyIdAndCreateUserId(study.getStudyId(), userId));
  }

  // User -> UserRoles -> DACs -> Consents -> Consent Associations -> DataSets
  @Test
  void testFindDataSetsByAuthUserEmail() {
    Dataset dataset = insertDataset();
    Dac dac = insertDac();
    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dac.getDacId());
    User user = createUser();
    createUserRole(UserRoles.CHAIRPERSON.getRoleId(), user.getUserId(), dac.getDacId());

    List<Integer> datasetIds = datasetDAO.findDatasetIdsByDACUserId(user.getUserId());
    assertFalse(datasetIds.isEmpty());
    assertTrue(datasetIds.contains(dataset.getDatasetId()));
  }

  @ParameterizedTest
  @EnumSource(DACAutomationRuleType.class)
  void testFilterDatasetIdsByAutomationRuleType(DACAutomationRuleType ruleType) {
    // Set up a Dataset in a DAC
    Dataset dataset = insertDataset();
    Dac dac = insertDac();
    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dac.getDacId());
    // Set up the required DAC Rule
    User user = createUser();
    createUserRole(UserRoles.CHAIRPERSON.getRoleId(), user.getUserId(), dac.getDacId());
    List<DACAutomationRule> rules =
        dacAutomationRuleDAO.findAll().stream().filter(r -> r.ruleType().equals(ruleType)).toList();
    assertFalse(rules.isEmpty());

    dacAutomationRuleDAO.auditedInsertDACRuleSetting(
        dac.getDacId(), rules.getFirst().id(), user.getUserId());

    List<Integer> filteredDatasetIds =
        datasetDAO.filterDatasetIdsByAutomationRuleType(
            List.of(dataset.getDatasetId()), ruleType.name());
    assertFalse(filteredDatasetIds.isEmpty());
    assertTrue(filteredDatasetIds.contains(dataset.getDatasetId()));

    // Negative test
    Dataset dataset2 = insertDataset();
    Dac dac2 = insertDac();
    datasetDAO.updateDatasetDacId(dataset2.getDatasetId(), dac2.getDacId());

    List<Integer> filteredDatasetIds2 =
        datasetDAO.filterDatasetIdsByAutomationRuleType(
            List.of(dataset2.getDatasetId()), ruleType.name());
    assertTrue(filteredDatasetIds2.isEmpty());
  }

  @Test
  void testFindDatasetPropertiesByDatasetId() {
    Dataset d = insertDataset();
    Set<DatasetProperty> properties = datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    assertEquals(1, properties.size());
  }

  @Test
  void testInsertDatasetWritesNowToCreateAndUpdateDate() {
    User user = createUser();
    String dataUse = new DataUseBuilder().setGeneralUse(true).build().toString();

    // The insert joins this transaction, so NOW() here is the value that it writes.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    Integer datasetId =
        jdbi.inTransaction(
            h -> {
              transactionNow.set(
                  h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
              return datasetDAO.insertDataset(
                  randomAlphanumeric(20), user.getUserId(), null, dataUse, null);
            });
    Dataset inserted = datasetDAO.findDatasetById(datasetId);

    assertEquals(transactionNow.get(), inserted.getCreateDate().toInstant());
    assertEquals(transactionNow.get(), inserted.getUpdateDate().toInstant());
  }

  @Test
  void testUpdateDatasetByDatasetIdUpdatesNameAuditFieldsAndDac() {
    Dataset d = insertDataset();
    Dac dac = insertDac();
    String name = randomAlphanumeric(20);
    User user = createUser();

    // The update joins this transaction, so NOW() here is the value that it writes.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    jdbi.useTransaction(
        h -> {
          transactionNow.set(
              h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
          datasetDAO.updateDatasetByDatasetId(
              d.getDatasetId(), name, user.getUserId(), dac.getDacId());
        });
    Dataset updated = datasetDAO.findDatasetById(d.getDatasetId());

    assertEquals(name, updated.getName());
    assertEquals(transactionNow.get(), updated.getUpdateDate().toInstant());
    assertEquals(user.getUserId(), updated.getUpdateUserId());
    assertEquals(dac.getDacId(), updated.getDacId());
  }

  @Test
  void testUpdateDatasetProperty() {
    Dataset d = insertDataset();
    Set<DatasetProperty> properties = datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty originalProperty = properties.stream().toList().getFirst();
    DatasetProperty newProperty =
        new DatasetProperty(
            d.getDatasetId(),
            1,
            "dataAccessCommitteeId",
            "Updated Value",
            PropertyType.String,
            new Date());
    List<DatasetProperty> updatedProperties = new ArrayList<>();
    updatedProperties.add(newProperty);
    datasetDAO.updateDatasetProperty(
        d.getDatasetId(),
        updatedProperties.getFirst().getPropertyKey(),
        updatedProperties.getFirst().getPropertyValue().toString());
    Set<DatasetProperty> returnedProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty returnedProperty = returnedProperties.stream().toList().getFirst();
    assertEquals(originalProperty.getPropertyKey(), returnedProperty.getPropertyKey());
    assertEquals(originalProperty.getPropertyId(), returnedProperty.getPropertyId());
    assertNotEquals(originalProperty.getPropertyValue(), returnedProperty.getPropertyValue());
  }

  @Test
  void testCreateNumberTypedDatasetProperty() {
    Dataset d = insertDataset();

    Set<DatasetProperty> oldProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = new ArrayList<>(oldProperties).getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());

    List<DatasetProperty> newProps =
        List.of(
            new DatasetProperty(
                d.getDatasetId(),
                1,
                "dataAccessCommitteeId",
                "10",
                PropertyType.Number,
                new Date()));
    datasetDAO.insertDatasetProperties(newProps);

    Dataset dWithProps = datasetDAO.findDatasetById(d.getDatasetId());

    assertEquals(1, dWithProps.getProperties().size());
    DatasetProperty prop = new ArrayList<>(dWithProps.getProperties()).getFirst();
    assertEquals(PropertyType.Number, prop.getPropertyType());
    assertEquals("10", prop.getPropertyValueAsString());
    assertEquals(10, prop.getPropertyValue());
  }

  @Test
  void testCreateDateTypedDatasetProperty() {
    Dataset d = insertDataset();
    Instant date = Instant.now();

    Set<DatasetProperty> oldProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = new ArrayList<>(oldProperties).getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());

    DatasetProperty propToAdd =
        new DatasetProperty(
            d.getDatasetId(),
            1,
            "dataAccessCommitteeId",
            date.toString(),
            PropertyType.Date,
            new Date());

    propToAdd.setSchemaProperty("date");
    List<DatasetProperty> newProps = List.of(propToAdd);
    datasetDAO.insertDatasetProperties(newProps);

    Set<DatasetProperty> props = datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    assertEquals(1, props.size());
    Optional<DatasetProperty> prop = props.stream().findFirst();
    assertTrue(prop.isPresent());
    assertEquals(PropertyType.Date, prop.get().getPropertyType());
    assertEquals(date.toString(), prop.get().getPropertyValueAsString());
  }

  @Test
  void testCreateBooleanTypedDatasetProperty() {
    Dataset d = insertDataset();
    Boolean bool = Boolean.FALSE;

    Set<DatasetProperty> oldProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = new ArrayList<>(oldProperties).getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());

    List<DatasetProperty> newProps =
        List.of(
            new DatasetProperty(
                d.getDatasetId(),
                1,
                "dataAccessCommitteeId",
                bool.toString(),
                PropertyType.Boolean,
                new Date()));
    datasetDAO.insertDatasetProperties(newProps);

    Dataset dWithProps = datasetDAO.findDatasetById(d.getDatasetId());

    assertEquals(1, dWithProps.getProperties().size());
    DatasetProperty prop = new ArrayList<>(dWithProps.getProperties()).getFirst();
    assertEquals(PropertyType.Boolean, prop.getPropertyType());
    assertEquals(bool.toString(), prop.getPropertyValueAsString());
    assertEquals(Boolean.FALSE, prop.getPropertyValue());
  }

  @Test
  void testCreateJsonTypedDatasetProperty() {
    Dataset d = insertDataset();
    JsonObject jsonObject = new JsonObject();
    jsonObject.add("test", new JsonObject());

    Set<DatasetProperty> oldProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = new ArrayList<>(oldProperties).getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());

    List<DatasetProperty> newProps =
        List.of(
            new DatasetProperty(
                d.getDatasetId(),
                1,
                "dataAccessCommitteeId",
                jsonObject.toString(),
                PropertyType.Json,
                new Date()));
    datasetDAO.insertDatasetProperties(newProps);

    Dataset dWithProps = datasetDAO.findDatasetById(d.getDatasetId());

    assertEquals(1, dWithProps.getProperties().size());
    DatasetProperty prop = new ArrayList<>(dWithProps.getProperties()).getFirst();
    assertEquals(PropertyType.Json, prop.getPropertyType());
    assertEquals(jsonObject.toString(), prop.getPropertyValueAsString());
    assertEquals(jsonObject, prop.getPropertyValue());
  }

  @Test
  void testCreateStringTypedDatasetProperty() {
    Dataset d = insertDataset();
    String value = "hi";

    Set<DatasetProperty> oldProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = new ArrayList<>(oldProperties).getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());

    List<DatasetProperty> newProps =
        List.of(
            new DatasetProperty(
                d.getDatasetId(),
                1,
                "dataAccessCommitteeId",
                value,
                PropertyType.String,
                new Date()));
    datasetDAO.insertDatasetProperties(newProps);

    Dataset dWithProps = datasetDAO.findDatasetById(d.getDatasetId());

    assertEquals(1, dWithProps.getProperties().size());
    DatasetProperty prop = new ArrayList<>(dWithProps.getProperties()).getFirst();
    assertEquals(PropertyType.String, prop.getPropertyType());
    assertEquals(value, prop.getPropertyValueAsString());
    assertEquals(value, prop.getPropertyValue());
  }

  @Test
  void testCreateTypedDatasetPropertyWithSchema() {
    Dataset d = insertDataset();
    String schemaValue = "test test test test";

    Set<DatasetProperty> oldProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = new ArrayList<>(oldProperties).getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());

    List<DatasetProperty> newProps =
        List.of(
            new DatasetProperty(
                d.getDatasetId(), 1, schemaValue, "asdf", PropertyType.String, new Date()));
    datasetDAO.insertDatasetProperties(newProps);

    Dataset dWithProps = datasetDAO.findDatasetById(d.getDatasetId());

    assertEquals(1, dWithProps.getProperties().size());
    DatasetProperty prop = new ArrayList<>(dWithProps.getProperties()).getFirst();
    assertEquals(PropertyType.String, prop.getPropertyType());
    assertEquals(schemaValue, prop.getSchemaProperty());
  }

  @Test
  void testDeleteDatasetPropertyByKey() {
    Dataset d = insertDataset();
    Set<DatasetProperty> properties = datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    DatasetProperty propertyToDelete = properties.stream().toList().getFirst();
    datasetDAO.deleteDatasetPropertyByKey(d.getDatasetId(), propertyToDelete.getPropertyKey());
    Set<DatasetProperty> returnedProperties =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId());
    assertNotEquals(properties.size(), returnedProperties.size());
  }

  @Test
  void testFindAllDatasetIds() {
    List<Integer> insertedDatasetIds =
        IntStream.range(1, 5)
            .mapToObj(
                _ -> {
                  Dataset dataset = insertDataset();
                  return dataset.getDatasetId();
                })
            .toList();
    List<Integer> datasetIds = datasetDAO.findAllDatasetIds();
    assertThat(datasetIds, contains(insertedDatasetIds.toArray()));
  }

  @Test
  void testZeroAliasValuesValid() {
    Dataset dataset = insertDataset();
    jdbi.useHandle(
        handle -> {
          Update update =
              handle.createUpdate(" UPDATE dataset SET alias = 0 WHERE dataset_id = :dataset_id ");
          update.bind("dataset_id", dataset.getDatasetId());
          update.execute();
          handle.commit();
        });
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(0, updatedDataset.getAlias());
    updatedDataset.setDatasetIdentifier();
    assertNotNull(updatedDataset.getDatasetIdentifier());
  }

  @Test
  void testFindAllStudyNames() {
    Dataset ds1 = insertDataset();
    String ds1Name = randomAlphabetic(20);
    createStringDatasetProperty(ds1.getDatasetId(), ds1Name);

    Dataset ds2 = insertDataset();
    String ds2Name = randomAlphabetic(25);
    createStringDatasetProperty(ds2.getDatasetId(), ds2Name);

    Dataset ds3 = insertDataset();
    String ds3Name = randomAlphabetic(15);
    createStringDatasetProperty(ds3.getDatasetId(), ds3Name);

    Study study = insertStudyWithProperties();

    Set<String> returned = datasetDAO.findAllStudyNames();

    Set<String> names = Set.of(ds1Name, ds2Name, ds3Name, study.getName());
    assertEquals(names.size(), returned.size());
    assertTrue(returned.containsAll(names));
  }

  @Test
  void testFindAllDatasetNames() {
    Dataset ds1 = insertDataset();
    Dataset ds2 = insertDataset();

    List<String> dsNames = datasetDAO.findAllDatasetNames();
    assertTrue(dsNames.contains(ds1.getDatasetName()));
    assertTrue(dsNames.contains(ds2.getDatasetName()));
  }

  @Test
  void testFindDatasetListByDacIds() {
    Dataset dataset = insertDataset();
    Dac dac = insertDac();

    Dataset datasetTwo = insertDataset();
    Dac dacTwo = insertDac();

    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dac.getDacId());
    datasetDAO.updateDatasetDacId(datasetTwo.getDatasetId(), dacTwo.getDacId());

    List<Integer> datasetIds = List.of(dataset.getDatasetId(), datasetTwo.getDatasetId());
    List<Dataset> datasets =
        datasetDAO.findDatasetListByDacIds(List.of(dac.getDacId(), dacTwo.getDacId()));
    datasets.forEach(d -> assertTrue(datasetIds.contains(d.getDatasetId())));
  }

  @Test
  void testFindDatasetIdsByDacIds() {
    Dataset dataset = insertDataset();
    Dac dac = insertDac();

    Dataset datasetTwo = insertDataset();
    Dac dacTwo = insertDac();

    Dataset datasetThree = insertDataset();

    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dac.getDacId());
    datasetDAO.updateDatasetDacId(datasetTwo.getDatasetId(), dacTwo.getDacId());

    List<Integer> datasetIds = List.of(dataset.getDatasetId(), datasetTwo.getDatasetId());
    List<Integer> foundDatasetIds =
        datasetDAO.findDatasetIdsByDacIds(List.of(dac.getDacId(), dacTwo.getDacId()));
    assertTrue(datasetIds.containsAll(foundDatasetIds));
    assertFalse(foundDatasetIds.contains(datasetThree.getDatasetId()));
  }

  @Test
  void testUpdateDatasetDataUse() {
    Dataset dataset = insertDataset();
    DataUse oldDataUse = dataset.getDataUse();
    DataUse newDataUse =
        new DataUseBuilder()
            .setGeneralUse(false)
            .setNonProfitUse(true)
            .setHmbResearch(true)
            .setDiseaseRestrictions(List.of("DOID_1"))
            .build();

    datasetDAO.updateDatasetDataUse(
        dataset.getDatasetId(), newDataUse.toString(), "translation", dataset.getCreateUserId());
    Dataset updated = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(newDataUse, updated.getDataUse());
    assertNotEquals(oldDataUse, updated.getDataUse());
    assertEquals("translation", updated.getTranslatedDataUse());
  }

  @Test
  void testUpdateDatasetCreateUserId() {
    Dataset dataset = insertDataset();
    User user = createUser();
    datasetDAO.updateDatasetCreateUserId(dataset.getDatasetId(), user.getUserId());
    Dataset updated = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(user.getUserId(), updated.getCreateUserId());
  }

  @Test
  void testUpdateDatasetNameWithUpdateUser() {
    Dataset dataset = insertDataset();
    String newName = randomAlphabetic(dataset.getName().length() + 5);
    datasetDAO.updateDatasetNameWithUpdateUser(
        dataset.getDatasetId(), newName, dataset.getCreateUserId());
    Dataset foundDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(foundDataset);
    assertEquals(newName, foundDataset.getName());
  }

  @Test
  void testUpdateDatasetUpdateUser() {
    Dataset dataset = insertDataset();
    User user = createUser();
    datasetDAO.updateDatasetUpdateUser(dataset.getDatasetId(), user.getUserId());
    Dataset foundDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(foundDataset);
    assertEquals(user.getUserId(), foundDataset.getUpdateUserId());
    assertTrue(foundDataset.getUpdateDate().after(dataset.getUpdateDate()));
  }

  @Test
  void testUpdateDatasetApproval() {
    User updateUser = createUser();
    Dataset dataset = insertDataset();
    // A fixed past date makes sure that the update writes a new value.
    setDatasetDates(dataset.getDatasetId(), Instant.parse("2020-01-01T00:00:00Z"));

    // The update joins this transaction, so NOW() here is the value that it writes.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    jdbi.useTransaction(
        h -> {
          transactionNow.set(
              h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
          datasetDAO.updateDatasetApproval(true, updateUser.getUserId(), dataset.getDatasetId());
        });
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(updatedDataset);
    assertTrue(updatedDataset.getDacApproval());
    assertEquals(updateUser.getUserId(), updatedDataset.getUpdateUserId());
    assertEquals(transactionNow.get(), updatedDataset.getUpdateDate().toInstant());
    datasetDAO.updateDatasetApproval(false, updateUser.getUserId(), dataset.getDatasetId());
    Dataset updatedDatasetAfterApprovalFalse = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(updatedDatasetAfterApprovalFalse);
    assertEquals(dataset.getDatasetId(), updatedDatasetAfterApprovalFalse.getDatasetId());
    assertFalse(updatedDatasetAfterApprovalFalse.getDacApproval());
  }

  @Test
  void testInsertDatasetAudit() {
    Dataset d = insertDataset();
    DatasetAudit audit =
        new DatasetAudit(d.getDatasetId(), "objectid", "name", d.getCreateUserId(), "action");
    // The insert joins this transaction, so NOW() here is the value that it writes.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    Integer auditId =
        jdbi.inTransaction(
            h -> {
              transactionNow.set(
                  h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
              return datasetDAO.insertDatasetAudit(audit);
            });
    Optional<DatasetAudit> auditResponse =
        Optional.ofNullable(datasetDAO.findAuditsByDatasetId(d.getDatasetId()).getFirst());
    assertTrue(auditResponse.isPresent());
    assertEquals(auditId, auditResponse.get().getDataSetAuditId());
    assertEquals(transactionNow.get(), auditResponse.get().getDate().toInstant());
  }

  @Test
  void testInsertDatasetPropertiesWritesNowToCreateDate() {
    Dataset d = insertDataset();
    String schemaProperty = randomAlphanumeric(20);
    DatasetProperty property = new DatasetProperty();
    property.setDatasetId(d.getDatasetId());
    property.setPropertyKey(1);
    property.setSchemaProperty(schemaProperty);
    property.setPropertyValue(randomAlphanumeric(10));
    property.setPropertyType(PropertyType.String);

    // The insert joins this transaction, so NOW() here is the value that it writes.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    jdbi.useTransaction(
        h -> {
          transactionNow.set(
              h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
          datasetDAO.insertDatasetProperties(List.of(property));
        });

    DatasetProperty stored =
        datasetDAO.findDatasetPropertiesByDatasetId(d.getDatasetId()).stream()
            .filter(p -> schemaProperty.equals(p.getSchemaProperty()))
            .findFirst()
            .orElseThrow();
    assertEquals(transactionNow.get(), stored.getCreateDate().toInstant());
  }

  @Test
  void testUniqueDatasetName() {
    createStaticDataset();
    try {
      createStaticDataset();
      Assertions.fail();
    } catch (Exception e) {
      assertTrue(e.getMessage().contains("duplicate key value violates unique constraint"));
    }
  }

  @Test
  void testDatasetWithStudy() {
    Study study = insertStudyWithProperties();

    Dataset ds = insertDataset();
    insertDataset(); // create unrelated datasets (for testing study's dataset ids)
    Dataset otherDsOnStudy = insertDataset();

    datasetDAO.updateStudyId(ds.getDatasetId(), study.getStudyId());
    datasetDAO.updateStudyId(otherDsOnStudy.getDatasetId(), study.getStudyId());

    insertDataset(); // create unrelated datasets (for testing study's dataset ids)

    FileStorageObject fso =
        createFileStorageObject(
            study.getUuid().toString(), FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);

    ds = datasetDAO.findDatasetById(ds.getDatasetId());

    assertNotNull(ds.getStudy());

    // mapper ran properly
    assertEquals(study.getName(), ds.getStudy().getName());
    // reducer caught properties
    assertEquals(study.getProperties().size(), ds.getStudy().getProperties().size());
    // reducer caught FSO
    assertNotNull(fso);
    assertEquals(
        fso.getFileStorageObjectId(),
        ds.getStudy().getAlternativeDataSharingPlan().getFileStorageObjectId());
    assertEquals(2, ds.getStudy().getDatasetIds().size());
    assertTrue(ds.getStudy().getDatasetIds().contains(ds.getDatasetId()));
    assertTrue(ds.getStudy().getDatasetIds().contains(otherDsOnStudy.getDatasetId()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"RADAR_APPROVE", "FINAL"})
  void testGetApprovedDatasets_user_without_library_card(String voteType) {
    User user = createUser();

    Dataset dataset1 = createDataset(false);
    Dataset dataset2 = createDataset(true);
    Dataset dataset3 = createDataset(false);
    Dataset dataset4 = createDataset(true);

    Dac dac1 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset1.getDatasetId(), dataset1.getDatasetName(), user.getUserId(), dac1.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset2.getDatasetId(), dataset2.getDatasetName(), user.getUserId(), dac1.getDacId());

    Dac dac2 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset3.getDatasetId(), dataset3.getDatasetName(), user.getUserId(), dac2.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset4.getDatasetId(), dataset4.getDatasetName(), user.getUserId(), dac2.getDacId());

    DarCollection dar1 = createDarCollectionWithDatasets(dac1.getDacId(), user, List.of(dataset1));
    DarCollection dar2 =
        createDarCollectionWithDatasets(dac2.getDacId(), user, List.of(dataset2, dataset3));
    DarCollection dar3 = createDarCollectionWithDatasets(dac2.getDacId(), user, List.of(dataset4));
    List<DarCollection> allDarCollections = List.of(dar1, dar2, dar3);

    Map<Integer, Boolean> expectedFinalVotesForDatasets =
        Map.of(
            dataset1.getDatasetId(),
            false,
            dataset2.getDatasetId(),
            false,
            dataset3.getDatasetId(),
            true,
            dataset4.getDatasetId(),
            true);

    for (DarCollection dar : allDarCollections) {
      for (Map.Entry<String, DataAccessRequest> e : dar.getDars().entrySet()) {
        for (Integer id : e.getValue().getDatasetIds()) {
          createDataAccessElectionWithVotes(
              e.getKey(),
              id,
              user.getUserId(),
              expectedFinalVotesForDatasets.get(id),
              VoteType.valueOf(voteType));
        }
      }
    }

    List<ApprovedDataset> approvedDatasets = datasetDAO.getApprovedDatasets(user.getUserId());
    assertNotNull(approvedDatasets);
    assertEquals(0, approvedDatasets.size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"RADAR_APPROVE", "FINAL"})
  void testGetApprovedDatasets(String voteType) {

    // user with a mix of approved and unapproved datasets
    User user = createUser();
    libraryCardDAO.insertLibraryCard(
        user.getUserId(), user.getDisplayName(), user.getEmail(), user.getUserId());

    Dataset dataset1 = createDataset(false);
    Dataset dataset2 = createDataset(true);
    Dataset dataset3 = createDataset(false);
    Dataset dataset4 = createDataset(true);

    Dac dac1 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset1.getDatasetId(), dataset1.getDatasetName(), user.getUserId(), dac1.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset2.getDatasetId(), dataset2.getDatasetName(), user.getUserId(), dac1.getDacId());

    Dac dac2 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset3.getDatasetId(), dataset3.getDatasetName(), user.getUserId(), dac2.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset4.getDatasetId(), dataset4.getDatasetName(), user.getUserId(), dac2.getDacId());

    DarCollection dar1 = createDarCollectionWithDatasets(dac1.getDacId(), user, List.of(dataset1));
    DarCollection dar2 =
        createDarCollectionWithDatasets(dac2.getDacId(), user, List.of(dataset2, dataset3));
    DarCollection dar3 = createDarCollectionWithDatasets(dac2.getDacId(), user, List.of(dataset4));
    List<DarCollection> allDarCollections = List.of(dar1, dar2, dar3);

    Map<Integer, Boolean> expectedFinalVotesForDatasets =
        Map.of(
            dataset1.getDatasetId(),
            false,
            dataset2.getDatasetId(),
            false,
            dataset3.getDatasetId(),
            true,
            dataset4.getDatasetId(),
            true);

    for (DarCollection dar : allDarCollections) {
      for (Map.Entry<String, DataAccessRequest> e : dar.getDars().entrySet()) {
        for (Integer id : e.getValue().getDatasetIds()) {
          createDataAccessElectionWithVotes(
              e.getKey(),
              id,
              user.getUserId(),
              expectedFinalVotesForDatasets.get(id),
              VoteType.valueOf(voteType));
        }
      }
    }

    List<ApprovedDataset> approvedDatasets = datasetDAO.getApprovedDatasets(user.getUserId());
    assertNotNull(approvedDatasets);

    // checks that all datasets in the result are approved
    approvedDatasets.forEach(
        approvedDataset ->
            assertTrue(datasetDAO.findDatasetByAlias(approvedDataset.getAlias()).getDacApproval()));

    ApprovedDataset expectedApprovedDataset1 =
        new ApprovedDataset(
            dataset3.getAlias(),
            dar2.getDarCode(),
            dataset3.getDatasetName(),
            dac2.getName(),
            dar2.getMostRecentDar().getExpiresAt());
    ApprovedDataset expectedApprovedDataset2 =
        new ApprovedDataset(
            dataset4.getAlias(),
            dar3.getDarCode(),
            dataset4.getDatasetName(),
            dac2.getName(),
            dar3.getMostRecentDar().getExpiresAt());
    Map<Integer, ApprovedDataset> expectedDatasets =
        Map.of(
            dataset3.getAlias(),
            expectedApprovedDataset1,
            dataset4.getAlias(),
            expectedApprovedDataset2);

    // checks that the expected result list size and contents match the observed result
    assertEquals(expectedDatasets.size(), approvedDatasets.size());
    IntStream.range(0, approvedDatasets.size())
        .forEach(
            index -> {
              ApprovedDataset dataset = approvedDatasets.get(index);
              ApprovedDataset expectedDataset = expectedDatasets.get(dataset.getAlias());
              assertTrue(dataset.isApprovedDatasetEqual(expectedDataset));
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"RADAR_APPROVE", "FINAL"})
  void testGetApprovedDatasetsWhenNone(String voteType) {

    // user with only unapproved datasets
    User user = createUser();

    Dataset dataset1 = createDataset(false);
    Dataset dataset2 = createDataset(true);

    Dac dac1 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset1.getDatasetId(), dataset1.getDatasetName(), user.getUserId(), dac1.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset2.getDatasetId(), dataset2.getDatasetName(), user.getUserId(), dac1.getDacId());

    DarCollection dar1 =
        createDarCollectionWithDatasets(dac1.getDacId(), user, List.of(dataset1, dataset2));

    for (Map.Entry<String, DataAccessRequest> e : dar1.getDars().entrySet()) {
      for (Integer id : e.getValue().getDatasetIds()) {
        createDataAccessElectionWithVotes(
            e.getKey(), id, user.getUserId(), false, VoteType.valueOf(voteType));
      }
    }

    List<ApprovedDataset> approvedDatasets = datasetDAO.getApprovedDatasets(user.getUserId());
    assertEquals(0, approvedDatasets.size());
  }

  // A canceled DAR grants nothing, even when elections were opened and approved after the cancel.
  @Test
  void testGetApprovedDatasetsExcludesACanceledDar() {
    User user = createUser();
    libraryCardDAO.insertLibraryCard(
        user.getUserId(), user.getDisplayName(), user.getEmail(), user.getUserId());
    Dataset dataset = createDataset(true);
    Dac dac = insertDac();
    DarCollection collection =
        createDarCollectionWithDatasets(dac.getDacId(), user, List.of(dataset));
    String referenceId = collection.getDars().keySet().iterator().next();
    createDataAccessElectionWithVotes(
        referenceId, dataset.getDatasetId(), user.getUserId(), true, VoteType.FINAL);
    assertEquals(1, datasetDAO.getApprovedDatasets(user.getUserId()).size());

    dataAccessRequestDAO.cancelByReferenceIds(List.of(referenceId));

    assertTrue(datasetDAO.getApprovedDatasets(user.getUserId()).isEmpty());
  }

  @ParameterizedTest
  @CsvSource({"8759, 1", "8760, 0", "8761, 0"})
  void testGetApprovedDatasetsLastTheExpirationDuration(long submittedHoursAgo, int expected) {
    User user = createUser();
    libraryCardDAO.insertLibraryCard(
        user.getUserId(), user.getDisplayName(), user.getEmail(), user.getUserId());
    Dataset dataset = createDataset(true);
    Dac dac = insertDac();
    DarCollection collection =
        createDarCollectionWithDatasets(dac.getDacId(), user, List.of(dataset));
    String referenceId = collection.getDars().keySet().iterator().next();
    createDataAccessElectionWithVotes(
        referenceId, dataset.getDatasetId(), user.getUserId(), true, VoteType.FINAL);
    // getApprovedDatasets compares the submission date with now() in the database, so the
    // database clock sets the date too. That clock can differ from the JVM clock.
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    UPDATE data_access_request
                    SET submission_date = NOW() - :hours * INTERVAL '1 hour'
                    WHERE reference_id = :ref
                    """)
                .bind("hours", submittedHoursAgo)
                .bind("ref", referenceId)
                .execute());

    assertEquals(expected, datasetDAO.getApprovedDatasets(user.getUserId()).size());
  }

  @Test
  void testGetApprovedDatasetsWhenEmpty() {

    // user with no datasets
    User user = createUser();
    List<ApprovedDataset> approvedDatasets = datasetDAO.getApprovedDatasets(user.getUserId());
    assertEquals(0, approvedDatasets.size());
  }

  @Test
  void testGetApprovedDatasetsForMultiDACElections() {
    // user with a mix of approved and unapproved datasets
    User user = createUser();
    User chairperson1 = createUser();
    User chairperson2 = createUser();
    libraryCardDAO.insertLibraryCard(
        user.getUserId(), user.getDisplayName(), user.getEmail(), user.getUserId());

    Dataset dataset1 = createDataset(true);
    Dataset dataset2 = createDataset(true);
    Dataset dataset3 = createDataset(true);
    Dataset dataset4 = createDataset(true);

    Dac dac1 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset1.getDatasetId(),
        dataset1.getDatasetName(),
        chairperson1.getUserId(),
        dac1.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset2.getDatasetId(),
        dataset2.getDatasetName(),
        chairperson1.getUserId(),
        dac1.getDacId());
    datasetDAO.updateDatasetApproval(true, chairperson1.getUserId(), dataset1.getDatasetId());
    datasetDAO.updateDatasetApproval(true, chairperson1.getUserId(), dataset2.getDatasetId());

    Dac dac2 = insertDac();
    datasetDAO.updateDatasetByDatasetId(
        dataset3.getDatasetId(),
        dataset3.getDatasetName(),
        chairperson2.getUserId(),
        dac2.getDacId());
    datasetDAO.updateDatasetByDatasetId(
        dataset4.getDatasetId(),
        dataset4.getDatasetName(),
        chairperson2.getUserId(),
        dac2.getDacId());
    datasetDAO.updateDatasetApproval(true, chairperson2.getUserId(), dataset3.getDatasetId());
    datasetDAO.updateDatasetApproval(true, chairperson2.getUserId(), dataset4.getDatasetId());

    DarCollection darCollection =
        createDarCollectionWithDatasetsNewModel(
            user, List.of(dataset1, dataset2, dataset3, dataset4));
    assertEquals(0, datasetDAO.getApprovedDatasets(user.getUserId()).size());

    // Simulate 2 DAC 1 elections for yesterday
    Date yesterday = Date.from(Instant.now().minus(1, ChronoUnit.DAYS));
    Integer electionId1 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            darCollection.getMostRecentDar().getReferenceId(),
            dataset1.getDatasetId());
    Integer voteId1 =
        voteDAO.insertVote(chairperson1.getUserId(), electionId1, VoteType.FINAL.getValue());
    updateVote(true, "rationale", yesterday, voteId1, false, electionId1, yesterday, false);
    electionDAO.updateElectionById(electionId1, ElectionStatus.CLOSED.getValue());
    setElectionCreateDate(electionId1, yesterday.toInstant());
    setElectionLastUpdate(electionId1, yesterday.toInstant());
    List<ApprovedDataset> approvedDatasets = datasetDAO.getApprovedDatasets(user.getUserId());
    assertEquals(1, approvedDatasets.size());
    assertEquals(
        darCollection.getMostRecentDar().getExpiresAt(),
        approvedDatasets.getFirst().getExpirationDate());

    Integer electionId2 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            darCollection.getMostRecentDar().getReferenceId(),
            dataset2.getDatasetId());
    Integer voteId2 =
        voteDAO.insertVote(chairperson1.getUserId(), electionId2, VoteType.FINAL.getValue());
    updateVote(true, "rationale", yesterday, voteId2, false, electionId1, yesterday, false);
    electionDAO.updateElectionById(electionId2, ElectionStatus.CLOSED.getValue());
    setElectionCreateDate(electionId2, yesterday.toInstant());
    setElectionLastUpdate(electionId2, yesterday.toInstant());
    assertEquals(2, datasetDAO.getApprovedDatasets(user.getUserId()).size());

    // Simulate 2 DAC 2 elections for today
    Date today = new Date();
    Integer electionId3 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            darCollection.getMostRecentDar().getReferenceId(),
            dataset3.getDatasetId());
    Integer voteId3 =
        voteDAO.insertVote(chairperson2.getUserId(), electionId3, VoteType.FINAL.getValue());
    updateVote(true, "rationale", today, voteId3, false, electionId3, today, false);
    electionDAO.updateElectionById(electionId3, ElectionStatus.CLOSED.getValue());
    assertEquals(3, datasetDAO.getApprovedDatasets(user.getUserId()).size());

    Integer electionId4 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            darCollection.getMostRecentDar().getReferenceId(),
            dataset4.getDatasetId());
    Integer voteId4 =
        voteDAO.insertVote(chairperson2.getUserId(), electionId4, VoteType.FINAL.getValue());
    updateVote(true, "rationale", today, voteId4, false, electionId4, today, false);
    electionDAO.updateElectionById(electionId4, ElectionStatus.CLOSED.getValue());

    List<ApprovedDataset> approvedDatasets2 = datasetDAO.getApprovedDatasets(user.getUserId());
    assertNotNull(approvedDatasets2);
    assertEquals(4, approvedDatasets2.size());

    // manually age the dar off
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    "UPDATE data_access_request SET submission_date=CURRENT_DATE - INTERVAL '365 days' WHERE data_access_request.reference_id = ?")
                .bind(0, darCollection.getMostRecentDar().getReferenceId())
                .execute());

    // confirm the expiration part of the query works.
    List<ApprovedDataset> approvedDatasets3 = datasetDAO.getApprovedDatasets(user.getUserId());
    assertEquals(0, approvedDatasets3.size());

    DataAccessRequest recentDar = darCollection.getMostRecentDar();

    // submit a progress report.
    DataAccessRequest progressReport =
        createProgressReport(
            recentDar.getData(),
            recentDar.getEraCommonsId(),
            recentDar.getUserId(),
            recentDar.getCollectionId(),
            recentDar.getId(),
            recentDar.getDatasetIds());

    // ensure we still have no approved datasets.
    List<ApprovedDataset> approvedDatasets4 = datasetDAO.getApprovedDatasets(user.getUserId());
    assertEquals(0, approvedDatasets4.size());

    // Simulate 2 DAC 2 elections for today
    // vote yes on dataset 3
    Integer electionId5 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            progressReport.getReferenceId(),
            dataset3.getDatasetId());
    Integer voteId5 =
        voteDAO.insertVote(chairperson2.getUserId(), electionId5, VoteType.FINAL.getValue());
    updateVote(true, "rationale", today, voteId5, false, electionId5, today, false);
    electionDAO.updateElectionById(electionId5, ElectionStatus.CLOSED.getValue());
    List<ApprovedDataset> approvedDatasets5 = datasetDAO.getApprovedDatasets(user.getUserId());
    assertEquals(1, approvedDatasets5.size());
    assertEquals(progressReport.getExpiresAt(), approvedDatasets5.getFirst().getExpirationDate());

    Integer electionId6 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            progressReport.getReferenceId(),
            dataset4.getDatasetId());
    Integer voteId6 =
        voteDAO.insertVote(chairperson2.getUserId(), electionId6, VoteType.FINAL.getValue());
    // vote no on dataset 4
    updateVote(false, "rationale", today, voteId6, false, electionId6, today, false);
    electionDAO.updateElectionById(electionId6, ElectionStatus.CLOSED.getValue());

    List<ApprovedDataset> approvedDatasets6 = datasetDAO.getApprovedDatasets(user.getUserId());
    assertNotNull(approvedDatasets6);
    assertEquals(1, approvedDatasets6.size());

    List<DataAccessRequest> dataset3Dars =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset3.getDatasetId());
    assertEquals(1, dataset3Dars.size());

    List<DataAccessRequest> dataset4Dars =
        dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset4.getDatasetId());
    assertEquals(0, dataset4Dars.size());

    today = new Date(); // adjust the date into the future or the LAST_VALUE won't work correctly.
    // make a new election for dataset 3 and now vote no
    Integer electionId7 =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            progressReport.getReferenceId(),
            dataset3.getDatasetId());
    Integer voteId7 =
        voteDAO.insertVote(chairperson2.getUserId(), electionId7, VoteType.FINAL.getValue());
    updateVote(false, "rationale", today, voteId7, false, electionId7, today, false);
    electionDAO.updateElectionById(electionId7, ElectionStatus.CLOSED.getValue());
    assertEquals(0, datasetDAO.getApprovedDatasets(user.getUserId()).size());

    dataset3Dars = dataAccessRequestDAO.findApprovedDARsByDatasetId(dataset3.getDatasetId());
    assertEquals(0, dataset3Dars.size());
  }

  @Test
  void testUpdateDatasetIndexedDate() {
    Dataset dataset = insertDataset();

    // The update joins this transaction, so NOW() here is the value that it writes.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    jdbi.useTransaction(
        h -> {
          transactionNow.set(
              h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
          datasetDAO.updateDatasetIndexedDate(dataset.getDatasetId(), true);
        });
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(transactionNow.get(), updatedDataset.getIndexedDate().toInstant());
    datasetDAO.updateDatasetIndexedDate(dataset.getDatasetId(), false);
    Dataset updatedDataset2 = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNull(updatedDataset2.getIndexedDate());
  }

  @Test
  void testUpdateDatasetIdListIndexedDate() {
    Dataset dataset = insertDataset();
    Set<Integer> datasetIds = new HashSet<>();
    datasetIds.add(dataset.getDatasetId());
    datasetDAO.updateDatasetsIndexedDate(datasetIds);
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(updatedDataset.getIndexedDate());
    datasetDAO.updateDatasetIndexedDate(dataset.getDatasetId(), false);
    Dataset updatedDataset2 = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNull(updatedDataset2.getIndexedDate());
  }

  @Test
  void testConfirmDatasetsIndexedSkipsADatasetADeleteHasTakenOut() {
    Dataset indexed = insertDataset();
    Dataset deleted = insertDataset();
    datasetDAO.updateDatasetsIndexedDate(Set.of(indexed.getDatasetId()));

    datasetDAO.confirmDatasetsIndexed(Set.of(indexed.getDatasetId(), deleted.getDatasetId()));

    assertTrue(isIndexConfirmed(indexed.getDatasetId()));
    assertFalse(isIndexConfirmed(deleted.getDatasetId()));
  }

  @Test
  void testClearDatasetIndexConfirmedKeepsAConfirmationNewerThanTheDelete() {
    Dataset older = insertDataset();
    Dataset newer = insertDataset();
    datasetDAO.updateDatasetsIndexedDate(Set.of(older.getDatasetId(), newer.getDatasetId()));
    datasetDAO.confirmDatasetsIndexed(Set.of(older.getDatasetId()));
    Instant deleteStartedAt = datasetDAO.currentDatabaseTime();
    datasetDAO.confirmDatasetsIndexed(Set.of(newer.getDatasetId()));

    datasetDAO.clearDatasetIndexConfirmed(older.getDatasetId(), deleteStartedAt);
    datasetDAO.clearDatasetIndexConfirmed(newer.getDatasetId(), deleteStartedAt);

    assertFalse(isIndexConfirmed(older.getDatasetId()));
    assertTrue(isIndexConfirmed(newer.getDatasetId()));
  }

  @Test
  void testFindIndexStatesReportsBothDatesOfEachDataset() {
    Dataset neither = insertDataset();
    Dataset indexed = insertDataset();
    Dataset confirmed = insertDataset();
    Dataset removed = insertDataset();
    datasetDAO.updateDatasetsIndexedDate(Set.of(indexed.getDatasetId(), confirmed.getDatasetId()));
    datasetDAO.confirmDatasetsIndexed(Set.of(confirmed.getDatasetId()));
    datasetDAO.insertDatasetAudit(
        new DatasetAudit(
            removed.getDatasetId(), null, "removed", removed.getCreateUserId(), "DEINDEXED"));

    assertThat(
        datasetDAO.findIndexStates(),
        hasItems(
            new PublicationCheck.IndexState(neither.getDatasetId(), false, false, false),
            new PublicationCheck.IndexState(indexed.getDatasetId(), true, false, false),
            new PublicationCheck.IndexState(confirmed.getDatasetId(), true, true, false),
            new PublicationCheck.IndexState(removed.getDatasetId(), false, false, true)));
  }

  private boolean isIndexConfirmed(int datasetId) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT index_confirmed_date IS NOT NULL FROM dataset WHERE dataset_id = :id")
                .bind("id", datasetId)
                .mapTo(Boolean.class)
                .one());
  }

  /** The datasets of a study that the given DACs are in charge of, and no one else's. */
  @Test
  void testFindDatasetIdsByStudyIdAndDacIds() {
    User user = createUser();
    Study study = insertStudyWithProperties();
    Study otherStudy = insertStudyWithProperties();
    Integer dacA = dacDAO.createDac("DAC A " + randomAlphabetic(8), "A", user.getUserId());
    Integer dacB = dacDAO.createDac("DAC B " + randomAlphabetic(8), "B", user.getUserId());
    Dataset underA = insertDataset();
    Dataset underB = insertDataset();
    Dataset underNoDac = insertDataset();
    Dataset elsewhere = insertDataset();
    for (Dataset dataset : List.of(underA, underB, underNoDac)) {
      datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    }
    datasetDAO.updateStudyId(elsewhere.getDatasetId(), otherStudy.getStudyId());
    datasetDAO.updateDatasetDacId(underA.getDatasetId(), dacA);
    datasetDAO.updateDatasetDacId(underB.getDatasetId(), dacB);
    datasetDAO.updateDatasetDacId(elsewhere.getDatasetId(), dacA);
    Integer studyId = study.getStudyId();

    assertEquals(
        List.of(underA.getDatasetId()),
        datasetDAO.findDatasetIdsByStudyIdAndDacIds(studyId, List.of(dacA)));
    assertEquals(
        List.of(underA.getDatasetId(), underB.getDatasetId()),
        datasetDAO.findDatasetIdsByStudyIdAndDacIds(studyId, List.of(dacB, dacA)));
    assertTrue(datasetDAO.findDatasetIdsByStudyIdAndDacIds(studyId, List.of()).isEmpty());
    assertTrue(datasetDAO.findDatasetIdsByStudyIdAndDacIds(studyId, List.of(-1)).isEmpty());
  }

  @Test
  void testGetRecentDacApprovedDatasetStudyIds() {
    User user = createUser();
    Dataset dataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    List<Integer> studyIds = datasetDAO.getRecentDacApprovedDatasetStudyIds();

    assertEquals(0, studyIds.size());
    datasetDAO.updateDatasetApproval(true, user.getUserId(), dataset.getDatasetId());

    studyIds = datasetDAO.getRecentDacApprovedDatasetStudyIds();
    assertEquals(1, studyIds.size());
    assertEquals(study.getStudyId(), studyIds.getFirst());
  }

  @ParameterizedTest
  @ValueSource(strings = {"open", "external"})
  void testGetRecentlyCreatedOpenOrExternalDatasetStudyIds(String accessManagementType) {
    Dataset dataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    PropertyType type = PropertyType.String;
    DatasetProperty dsp = new DatasetProperty();
    dsp.setDatasetId(dataset.getDatasetId());
    dsp.setPropertyKey(1);
    dsp.setSchemaProperty("accessManagement");
    dsp.setPropertyValue(accessManagementType);
    dsp.setPropertyType(type);
    dsp.setCreateDate(new Date());
    List<DatasetProperty> datasetProperties = List.of(dsp);
    datasetDAO.insertDatasetProperties(datasetProperties);

    List<Integer> studyIds = datasetDAO.getRecentlyCreatedOpenOrExternalDatasetStudyIds();
    assertEquals(1, studyIds.size());
    assertEquals(study.getStudyId(), studyIds.getFirst());
  }

  @ParameterizedTest
  @ValueSource(strings = {"controlled", "somethingNew"})
  void testGetRecentlyCreatedOpenOrExternalDatasetStudyIds_BadAMTypes(String accessManagementType) {
    Dataset dataset = insertDataset();
    Study study = insertStudyWithProperties();
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());
    PropertyType type = PropertyType.String;
    DatasetProperty dsp = new DatasetProperty();
    dsp.setDatasetId(dataset.getDatasetId());
    dsp.setPropertyKey(1);
    dsp.setSchemaProperty("accessManagement");
    dsp.setPropertyValue(accessManagementType);
    dsp.setPropertyType(type);
    dsp.setCreateDate(new Date());
    List<DatasetProperty> datasetProperties = List.of(dsp);
    datasetDAO.insertDatasetProperties(datasetProperties);

    List<Integer> studyIds = datasetDAO.getRecentlyCreatedOpenOrExternalDatasetStudyIds();
    assertEquals(0, studyIds.size());
  }

  private DarCollection createDarCollectionWithDatasets(
      int dacId, User user, List<Dataset> datasets) {
    String darCode = uniqueDarCode();
    Integer collectionId = darCollectionDAO.insertDarCollection(darCode, user.getUserId());
    IntStream.range(0, datasets.size())
        .forEach(
            index -> {
              Dataset dataset = datasets.get(index);
              datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dacId);
              createDataAccessRequestWithDatasetAndCollectionInfo(
                  collectionId, dataset.getDatasetId(), user.getUserId());
            });
    return darCollectionDAO.findDARCollectionByCollectionId(collectionId);
  }

  private DarCollection createDarCollectionWithDatasetsNewModel(User user, List<Dataset> datasets) {
    String darCode = uniqueDarCode();
    Integer collectionId = darCollectionDAO.insertDarCollection(darCode, user.getUserId());
    List<Integer> datasetIds = datasets.stream().map(Dataset::getDatasetId).toList();
    createDataAccessRequestNewModel(collectionId, datasetIds, user.getUserId());
    return darCollectionDAO.findDARCollectionByCollectionId(collectionId);
  }

  private void createUserRole(Integer roleId, Integer userId, Integer dacId) {
    dacDAO.addDacMember(roleId, userId, dacId, userId);
  }

  private void createFileStorageObject() {
    FileCategory category =
        List.of(FileCategory.values()).get(new Random().nextInt(FileCategory.values().length));
    String entityId = randomAlphabetic(10);
    createFileStorageObject(entityId, category);
  }

  private FileStorageObject createFileStorageObject(String entityId, FileCategory category) {
    return createFileStorageObject(entityId, category, Instant.now());
  }

  private FileStorageObject createFileStorageObject(
      String entityId, FileCategory category, Instant createDate) {
    String fileName = randomAlphabetic(10);
    String bucketName = randomAlphabetic(10);
    String gcsFileUri = randomAlphabetic(10);
    User createUser = createUser();

    Integer newFileStorageObjectId =
        fileStorageObjectDAO.insertNewFile(
            fileName,
            category.getValue(),
            bucketName,
            gcsFileUri,
            entityId,
            createUser.getUserId());
    setFileCreateDate(newFileStorageObjectId, createDate);
    return fileStorageObjectDAO.findFileById(newFileStorageObjectId);
  }

  protected void createStringDatasetProperty(Integer datasetId, String value) {
    List<DatasetProperty> list = new ArrayList<>();
    PropertyType type = PropertyType.String;
    DatasetProperty dsp = new DatasetProperty();
    dsp.setDatasetId(datasetId);
    dsp.setPropertyKey(1);
    dsp.setSchemaProperty("studyName");
    dsp.setPropertyValue(type.coerce(value));
    dsp.setPropertyType(type);
    dsp.setCreateDate(new Date());
    list.add(dsp);
    datasetDAO.insertDatasetProperties(list);
  }

  private Dac insertDac() {
    Integer id =
        dacDAO.createDac(
            "Test_" + randomAlphanumeric(20),
            "Test_" + randomAlphanumeric(20),
            createUser().getUserId());
    return dacDAO.findById(id);
  }

  private Study insertStudyWithProperties() {
    User u = createUser();

    return insertStudyWithProperties(u);
  }

  /**
   * The dataset lookup path carries the PI's profile links and institution.
   *
   * <p>Dataset.yaml reuses Study.yaml and documents these fields, but findDatasetStudyById selects
   * the study's columns explicitly rather than with s.*, so a column it omits reads as null on this
   * route even when stored. The links use the s_ prefix the Study bean mapper is registered with;
   * the institution columns are read unprefixed by StudyReducer.
   */
  @Test
  void testFindDatasetByIdCarriesThePiDetailsFromTheStudy() {
    User user = createUserWithInstitution();
    Institution institution = institutionDAO.findInstitutionById(user.getInstitutionId());
    Study study = insertStudyWithProperties(user);
    studyDAO.updateStudy(
        study.getStudyId(),
        study.getName(),
        study.getDescription(),
        study.getPiName(),
        study.getPiEmail(),
        institution.getId(),
        "0000-0002-1825-0097",
        "https://linkedin.com/in/example",
        "https://example.org",
        study.getDataTypes(),
        study.getPublicVisibility(),
        user.getUserId());
    Dataset dataset = createDataset(true);
    datasetDAO.updateStudyId(dataset.getDatasetId(), study.getStudyId());

    Study found = datasetDAO.findDatasetById(dataset.getDatasetId()).getStudy();

    assertNotNull(found);
    assertEquals("0000-0002-1825-0097", found.getPiOrcid());
    assertEquals("https://linkedin.com/in/example", found.getPiLinkedinUrl());
    assertEquals("https://example.org", found.getPiWebsiteUrl());
    assertNotNull(found.getPiInstitution());
    assertEquals(institution.getId(), found.getPiInstitution().getId());
    assertEquals(institution.getName(), found.getPiInstitution().getName());
  }

  private Study insertStudyWithProperties(User user) {

    String name = randomAlphabetic(20);
    String description = randomAlphabetic(20);
    List<String> dataTypes = List.of(randomAlphabetic(20), randomAlphabetic(20));
    String piName = randomAlphabetic(20);
    Boolean publicVisibility = true;

    Integer id =
        studyDAO.insertStudy(
            name,
            description,
            piName,
            null,
            dataTypes,
            publicVisibility,
            user.getUserId(),
            UUID.randomUUID());

    studyDAO.insertStudyProperty(id, "prop1", PropertyType.String.toString(), "asdf");

    studyDAO.insertStudyProperty(id, "prop2", PropertyType.Number.toString(), "1");

    return studyDAO.findStudyById(id);
  }

  private void createDataAccessRequestWithDatasetAndCollectionInfo(
      int collectionId, int datasetId, int userId) {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setProjectTitle(randomAlphabetic(10));
    String referenceId = randomAlphanumeric(20);
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, userId, data, randomAlphabetic(10));
    dataAccessRequestDAO.insertDARDatasetRelation(referenceId, datasetId);
  }

  private void createDataAccessRequestNewModel(
      int collectionId, List<Integer> datasetIds, int userId) {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setProjectTitle(randomAlphabetic(10));
    String referenceId = randomAlphabetic(20);
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, userId, data, randomAlphabetic(10));
    datasetIds.forEach(
        datasetId -> dataAccessRequestDAO.insertDARDatasetRelation(referenceId, datasetId));
  }

  private DataAccessRequest createProgressReport(
      DataAccessRequestData data,
      String eraCommonsId,
      Integer userId,
      Integer collectionId,
      Integer parentId,
      List<Integer> datasetIds) {
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertProgressReport(
        parentId, collectionId, referenceId, userId, data, eraCommonsId);
    datasetIds.forEach(
        datasetId -> dataAccessRequestDAO.insertDARDatasetRelation(referenceId, datasetId));
    return dataAccessRequestDAO.findByReferenceId(referenceId);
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

  private Dataset insertDataset() {
    User user = createUser();
    String name = "Name_" + randomAlphanumeric(20);
    String objectId = "Object ID_" + randomAlphanumeric(20);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    Integer id =
        datasetDAO.insertDataset(name, user.getUserId(), objectId, dataUse.toString(), null);
    createDatasetProperties(id);
    return datasetDAO.findDatasetById(id);
  }

  private Dataset createDataset(boolean dacApproval) {
    User user = createUser();
    String name = "Name_" + randomAlphanumeric(20);
    String objectId = "Object ID_" + randomAlphanumeric(20);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    Integer id =
        datasetDAO.insertDataset(name, user.getUserId(), objectId, dataUse.toString(), null);
    datasetDAO.updateDatasetApproval(dacApproval, user.getUserId(), id);
    createDatasetProperties(id);
    return datasetDAO.findDatasetById(id);
  }

  private void createStaticDataset() {
    User user = createUser();
    String name = "test_unique_constraint_dataset_name";
    String objectId = "Object ID_" + randomAlphanumeric(20);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    Integer id =
        datasetDAO.insertDataset(name, user.getUserId(), objectId, dataUse.toString(), null);
    createDatasetProperties(id);
  }

  private void createDataAccessElectionWithVotes(
      String referenceId,
      Integer datasetId,
      Integer userId,
      boolean finalVoteApproval,
      VoteType voteType) {
    Integer electionId =
        electionDAO.insertElection(
            ElectionType.DATA_ACCESS.getValue(),
            ElectionStatus.OPEN.getValue(),
            referenceId,
            datasetId);
    Integer voteId = voteDAO.insertVote(userId, electionId, voteType.getValue());
    updateVote(
        finalVoteApproval, "rationale", new Date(), voteId, false, electionId, new Date(), false);
    electionDAO.updateElectionById(electionId, ElectionStatus.CLOSED.getValue());
    datasetDAO.updateDatasetApproval(finalVoteApproval, userId, datasetId);
  }
}
