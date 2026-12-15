package org.broadinstitute.consent.http.service.dao;

import static org.broadinstitute.consent.http.models.StudyPatch.ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE;
import static org.broadinstitute.consent.http.models.StudyPatch.ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE;
import static org.broadinstitute.consent.http.models.StudyPatch.DATA_CUSTODIAN_EMAIL;
import static org.broadinstitute.consent.http.models.StudyPatch.EXTERNAL_IDENTIFIER;
import static org.broadinstitute.consent.http.models.StudyPatch.EXTERNAL_IDENTIFIER_TYPE;
import static org.broadinstitute.consent.http.models.StudyPatch.PHENOTYPE_INDICATION;
import static org.broadinstitute.consent.http.models.StudyPatch.SPECIES_KEY;
import static org.broadinstitute.consent.http.models.StudyPatch.STUDY_TYPE;
import static org.broadinstitute.consent.http.models.StudyPatchBuilder.patch;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.google.cloud.storage.BlobId;
import jakarta.ws.rs.BadRequestException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.AssetCatalogDAO;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.StudyAssetRecordDAO;
import org.broadinstitute.consent.http.enumeration.AssetType;
import org.broadinstitute.consent.http.enumeration.AuditActions;
import org.broadinstitute.consent.http.enumeration.DataUseTranslationType;
import org.broadinstitute.consent.http.enumeration.FileCategory;
import org.broadinstitute.consent.http.enumeration.MatchAlgorithm;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetCatalogEntry;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetAudit;
import org.broadinstitute.consent.http.models.DatasetPatch;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.Dictionary;
import org.broadinstitute.consent.http.models.FileStorageObject;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.Match;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyPatch;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1.StudyType;
import org.broadinstitute.consent.http.models.dataset_registration_v1.builder.SchemaFromStudy;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.DatasetInsert;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.DatasetUpdate;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.StudyInsert;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.StudyUpdate;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.StudyUpdateResult;
import org.broadinstitute.consent.http.util.TestAppender;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

@ExtendWith(MockitoExtension.class)
class DatasetServiceDAOTest extends DAOTestHelper {

  private DatasetServiceDAO serviceDAO;

  private AssetCatalogDAO catalogDAO;

  @BeforeEach
  void setUp() {
    serviceDAO = new DatasetServiceDAO(jdbi);
    catalogDAO = jdbi.onDemand(AssetCatalogDAO.class);
  }

  @Test
  void testDeleteDataset() throws Exception {
    Dataset dataset = createDataset();

    serviceDAO.deleteDataset(dataset, dataset.getCreateUserId());
    // Assert that the dataset is deleted:
    Dataset deleted = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNull(deleted);

    // Validate that an audit record was added:
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertEquals(1, audits.size());
    assertEquals(AuditActions.DELETE.name(), audits.getFirst().getAction());
  }

  @Test
  void testDeletingADatasetWithNoNameAuditsItsIdentifier() throws Exception {
    Dataset dataset = createDataset();
    dataset.setName(null);

    serviceDAO.deleteDataset(dataset, dataset.getCreateUserId());

    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertEquals(dataset.getDatasetIdentifier(), audits.getFirst().getName());
  }

  @Test
  void testAFailedDatasetDeleteRollsBack() {
    Dataset dataset = createDataset();
    Match match = new Match();
    match.setDatasetId(dataset.getDatasetId());
    match.setPurpose(UUID.randomUUID().toString());
    match.setMatch(true);
    match.setFailed(false);
    match.setAbstain(false);
    match.setAlgorithmVersion(MatchAlgorithm.V1.getVersion());
    matchDAO.insertMatch(match);

    Integer userId = dataset.getCreateUserId();

    assertThrows(Exception.class, () -> serviceDAO.deleteDataset(dataset, userId));

    assertNotNull(datasetDAO.findDatasetById(dataset.getDatasetId()));
    assertTrue(datasetDAO.findAuditsByDatasetId(dataset.getDatasetId()).isEmpty());
  }

  @Test
  void testInsertDatasets() throws Exception {

    Dac dac = createDac();
    User user = createUser();

    DatasetProperty prop1 = new DatasetProperty();
    prop1.setSchemaProperty(randomAlphabetic(10));
    prop1.setPropertyName(randomAlphabetic(10));
    prop1.setPropertyType(PropertyType.Number);
    prop1.setPropertyValue(new Random().nextInt());

    DatasetProperty prop2 = new DatasetProperty();
    prop2.setSchemaProperty(randomAlphabetic(10));
    prop2.setPropertyName(randomAlphabetic(10));
    prop2.setPropertyType(PropertyType.Date);
    prop2.setPropertyValueAsString("2000-10-20");

    FileStorageObject file1 = new FileStorageObject();
    file1.setMediaType(randomAlphabetic(20));
    file1.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    file1.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    file1.setFileName(randomAlphabetic(10));

    DatasetInsert insert =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setStigmatizeDiseases(true).setGeneralUse(true).build(),
            user.getUserId(),
            List.of(prop1, prop2),
            List.of(file1));

    List<Integer> createdIds = serviceDAO.insertDatasetRegistration(null, List.of(insert));

    assertEquals(1, createdIds.size());

    Dataset created = datasetDAO.findDatasetById(createdIds.getFirst());

    assertEquals(insert.name(), created.getName());
    assertEquals(insert.dacId(), created.getDacId());

    assertEquals(2, created.getProperties().size());

    DatasetProperty createdProp1 =
        created.getProperties().stream()
            .filter(p -> p.getPropertyName().equals(prop1.getPropertyName()))
            .findFirst()
            .orElse(null);
    DatasetProperty createdProp2 =
        created.getProperties().stream()
            .filter(p -> p.getPropertyName().equals(prop2.getPropertyName()))
            .findFirst()
            .orElse(null);

    assertNotNull(createdProp1);
    assertEquals(created.getDatasetId(), createdProp1.getDatasetId());
    assertEquals(prop1.getPropertyValue(), createdProp1.getPropertyValue());
    assertEquals(prop1.getPropertyType(), createdProp1.getPropertyType());

    assertNotNull(createdProp2);
    assertEquals(created.getDatasetId(), createdProp2.getDatasetId());
    assertEquals(prop2.getPropertyValue(), createdProp2.getPropertyValue());
    assertEquals(prop2.getPropertyType(), createdProp2.getPropertyType());

    assertNotNull(created.getNihInstitutionalCertificationFile());

    assertEquals(file1.getFileName(), created.getNihInstitutionalCertificationFile().getFileName());
    assertEquals(file1.getBlobId(), created.getNihInstitutionalCertificationFile().getBlobId());
  }

  @Test
  void testInsertMultipleDatasets() throws Exception {

    Dac dac = createDac();
    User user = createUser();

    DatasetProperty prop1 = new DatasetProperty();
    prop1.setSchemaProperty(randomAlphabetic(10));
    prop1.setPropertyName(randomAlphabetic(10));
    prop1.setPropertyValue(new Random().nextInt());
    prop1.setPropertyType(PropertyType.Number);

    DatasetInsert insert1 =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(),
            List.of());

    DatasetInsert insert2 =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setIllegalBehavior(true).build(),
            user.getUserId(),
            List.of(prop1),
            List.of());

    List<Integer> createdIds =
        serviceDAO.insertDatasetRegistration(null, List.of(insert1, insert2));

    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(createdIds);

    assertEquals(2, datasets.size());

    Optional<Dataset> ds1Optional =
        datasets.stream().filter(d -> d.getName().equals(insert1.name())).findFirst();
    assertTrue(ds1Optional.isPresent());
    Dataset dataset1 = ds1Optional.get();

    assertEquals(insert1.name(), dataset1.getName());
    assertEquals(insert1.dacId(), dataset1.getDacId());
    assertEquals(true, dataset1.getDataUse().getGeneralUse());
    assertNull(dataset1.getProperties());
    assertNull(dataset1.getNihInstitutionalCertificationFile());

    Optional<Dataset> ds2Optional =
        datasets.stream().filter(d -> d.getName().equals(insert2.name())).findFirst();
    assertTrue(ds2Optional.isPresent());
    Dataset dataset2 = ds2Optional.get();

    assertEquals(insert2.name(), dataset2.getName());
    assertEquals(insert2.dacId(), dataset2.getDacId());
    assertEquals(true, dataset2.getDataUse().getIllegalBehavior());
    assertEquals(1, dataset2.getProperties().size());
    assertNull(dataset2.getNihInstitutionalCertificationFile());
  }

  @Test
  void testInsertStudyWithDatasets() throws Exception {
    Dac dac = createDac();
    User user = createUser();

    StudyInsert studyInsert =
        new StudyInsert(
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphabetic(10)),
            randomAlphabetic(10),
            randomAlphabetic(10),
            null,
            true,
            user.getUserId(),
            List.of(),
            List.of(),
            UUID.randomUUID());

    DatasetInsert datasetInsert =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(),
            List.of());

    List<Integer> createdIds =
        serviceDAO.insertDatasetRegistration(studyInsert, List.of(datasetInsert));

    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(createdIds);

    assertEquals(1, datasets.size());

    Dataset dataset1 = datasetDAO.findDatasetById(createdIds.getFirst());

    assertNotNull(dataset1.getStudy());
    Study s = dataset1.getStudy();
    assertEquals(studyInsert.name(), s.getName());
    assertEquals(studyInsert.description(), s.getDescription());
    assertEquals(studyInsert.dataTypes(), s.getDataTypes());
    assertEquals(studyInsert.piName(), s.getPiName());
    assertEquals(studyInsert.piEmail(), s.getPiEmail());
    assertEquals(studyInsert.publicVisibility(), s.getPublicVisibility());
    assertEquals(studyInsert.userId(), s.getCreateUserId());
    assertNotNull(s.getCreateDate());

    assertTrue(Objects.isNull(s.getProperties()) || s.getProperties().isEmpty());
    assertNull(s.getAlternativeDataSharingPlan());

    // The study is persisted with the uuid supplied on the insert, rather than one generated
    // during the insert. The uuid is not selected as part of a dataset's study, so the study
    // needs to be loaded directly to see it.
    assertEquals(studyInsert.uuid(), studyDAO.findStudyById(s.getStudyId()).getUuid());
  }

  /**
   * Registration collects the PI institution, but the study page reads study.pi_institution_id, so
   * the create path has to record the column and not only the `piInstitution` study property.
   */
  @Test
  void testInsertStudyRecordsThePiInstitution() throws Exception {
    Dac dac = createDac();
    User user = createUserWithInstitution();
    Institution institution = getUserInstitution(user);

    StudyInsert studyInsert =
        new StudyInsert(
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphabetic(10)),
            randomAlphabetic(10),
            randomAlphabetic(10),
            institution.getId(),
            true,
            user.getUserId(),
            List.of(),
            List.of(),
            UUID.randomUUID());

    DatasetInsert datasetInsert =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(),
            List.of());

    List<Integer> createdIds =
        serviceDAO.insertDatasetRegistration(studyInsert, List.of(datasetInsert));
    Study study = datasetDAO.findDatasetById(createdIds.getFirst()).getStudy();

    assertEquals(
        institution.getId(), studyDAO.findStudyById(study.getStudyId()).getPiInstitution().getId());
  }

  /**
   * An id that names no institution used to fall through to fk_study_pi_institution, which failed
   * the whole registration transaction. Both write paths now reject it as a bad request instead.
   */
  @Test
  void testInsertStudyRejectsAnInstitutionThatDoesNotExist() {
    Dac dac = createDac();
    User user = createUserWithInstitution();

    StudyInsert studyInsert =
        new StudyInsert(
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphabetic(10)),
            randomAlphabetic(10),
            randomAlphabetic(10),
            2000000000,
            true,
            user.getUserId(),
            List.of(),
            List.of(),
            UUID.randomUUID());
    DatasetInsert datasetInsert =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(),
            List.of());

    // Built outside the lambda so the only call inside it is the one expected to throw
    List<DatasetInsert> inserts = List.of(datasetInsert);

    assertThrows(
        BadRequestException.class,
        () -> serviceDAO.insertDatasetRegistration(studyInsert, inserts));
  }

  @Test
  void testPatchStudyRejectsAnInstitutionThatDoesNotExist() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch = patch().piInstitutionId(2000000000).build();

    assertThrows(BadRequestException.class, () -> serviceDAO.patchStudy(study, user, patch));
    // Nothing was written before the rejection.
    assertNull(studyDAO.findStudyById(study.getStudyId()).getPiInstitution());
  }

  @Test
  void testInsertStudyWithProps() throws Exception {
    Dac dac = createDac();
    User user = createUser();

    StudyProperty prop1 = new StudyProperty();
    prop1.setKey(randomAlphabetic(10));
    prop1.setType(PropertyType.String);
    prop1.setValue(randomAlphabetic(10));

    StudyProperty prop2 = new StudyProperty();
    prop2.setKey(randomAlphabetic(10));
    prop2.setType(PropertyType.Number);
    prop2.setValue(new Random().nextInt());

    StudyInsert studyInsert =
        new StudyInsert(
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphabetic(10)),
            randomAlphabetic(10),
            randomAlphabetic(10),
            null,
            true,
            user.getUserId(),
            List.of(prop1, prop2),
            List.of(),
            UUID.randomUUID());

    DatasetInsert datasetInsert =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(),
            List.of());

    List<Integer> createdIds =
        serviceDAO.insertDatasetRegistration(studyInsert, List.of(datasetInsert));

    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(createdIds);

    assertEquals(1, datasets.size());

    Dataset dataset1 = datasetDAO.findDatasetById(createdIds.getFirst());

    assertNotNull(dataset1.getStudy());
    Study s = dataset1.getStudy();
    assertEquals(studyInsert.name(), s.getName());
    assertEquals(studyInsert.description(), s.getDescription());
    assertEquals(studyInsert.dataTypes(), s.getDataTypes());
    assertEquals(studyInsert.piName(), s.getPiName());
    assertEquals(studyInsert.piEmail(), s.getPiEmail());
    assertEquals(studyInsert.publicVisibility(), s.getPublicVisibility());
    assertEquals(studyInsert.userId(), s.getCreateUserId());
    assertNotNull(s.getCreateDate());

    StudyProperty createdProp1 =
        dataset1.getStudy().getProperties().stream()
            .filter(p -> p.getKey().equals(prop1.getKey()))
            .findFirst()
            .orElse(null);
    StudyProperty createdProp2 =
        dataset1.getStudy().getProperties().stream()
            .filter(p -> p.getKey().equals(prop2.getKey()))
            .findFirst()
            .orElse(null);

    assertNotNull(createdProp1);
    assertEquals(prop1.getType(), createdProp1.getType());
    assertEquals(prop1.getValue(), createdProp1.getValue());
    assertNotNull(createdProp2);
    assertEquals(prop2.getType(), createdProp2.getType());
    assertEquals(prop2.getValue(), createdProp2.getValue());

    assertNull(s.getAlternativeDataSharingPlan());
  }

  @Test
  void testInsertStudyWithAlternativeDataSharingFile() throws Exception {
    Dac dac = createDac();
    User user = createUser();

    StudyProperty prop1 = new StudyProperty();
    prop1.setKey(randomAlphabetic(10));
    prop1.setType(PropertyType.String);
    prop1.setValue(randomAlphabetic(10));

    StudyProperty prop2 = new StudyProperty();
    prop2.setKey(randomAlphabetic(10));
    prop2.setType(PropertyType.Number);
    prop2.setValue(new Random().nextInt());

    FileStorageObject file = new FileStorageObject();
    file.setMediaType(randomAlphabetic(20));
    file.setCategory(FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    file.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    file.setFileName(randomAlphabetic(10));

    StudyInsert studyInsert =
        new StudyInsert(
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphabetic(10)),
            randomAlphabetic(10),
            randomAlphabetic(10),
            null,
            true,
            user.getUserId(),
            List.of(prop1, prop2),
            List.of(file),
            UUID.randomUUID());

    DatasetInsert datasetInsert =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(),
            List.of());

    List<Integer> createdIds =
        serviceDAO.insertDatasetRegistration(studyInsert, List.of(datasetInsert));

    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(createdIds);

    assertEquals(1, datasets.size());

    Dataset dataset1 = datasetDAO.findDatasetById(createdIds.getFirst());

    assertNotNull(dataset1.getStudy());
    Study s = dataset1.getStudy();
    assertEquals(studyInsert.name(), s.getName());
    assertEquals(studyInsert.description(), s.getDescription());
    assertEquals(studyInsert.dataTypes(), s.getDataTypes());
    assertEquals(studyInsert.piName(), s.getPiName());
    assertEquals(studyInsert.piEmail(), s.getPiEmail());
    assertEquals(studyInsert.publicVisibility(), s.getPublicVisibility());
    assertEquals(studyInsert.userId(), s.getCreateUserId());
    assertNotNull(s.getCreateDate());

    StudyProperty createdProp1 =
        dataset1.getStudy().getProperties().stream()
            .filter(p -> p.getKey().equals(prop1.getKey()))
            .findFirst()
            .orElse(null);
    StudyProperty createdProp2 =
        dataset1.getStudy().getProperties().stream()
            .filter(p -> p.getKey().equals(prop2.getKey()))
            .findFirst()
            .orElse(null);

    assertNotNull(createdProp1);
    assertEquals(prop1.getType(), createdProp1.getType());
    assertEquals(prop1.getValue(), createdProp1.getValue());
    assertNotNull(createdProp2);
    assertEquals(prop2.getType(), createdProp2.getType());
    assertEquals(prop2.getValue(), createdProp2.getValue());

    assertNotNull(s.getAlternativeDataSharingPlan());

    assertEquals(file.getBlobId(), s.getAlternativeDataSharingPlan().getBlobId());
    assertEquals(file.getFileName(), s.getAlternativeDataSharingPlan().getFileName());
    assertEquals(file.getCategory(), s.getAlternativeDataSharingPlan().getCategory());

    // Validate that an audit record was added for each dataset
    datasets.forEach(
        d -> {
          List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(d.getDatasetId());
          assertEquals(1, audits.size());
          assertEquals(AuditActions.CREATE.name(), audits.getFirst().getAction());
        });
  }

  @Test
  void testUpdateDatasetWithProps() {
    Dataset dataset = createDataset();

    // Set up two existing props for updating
    DatasetProperty prop1 = new DatasetProperty();
    prop1.setSchemaProperty(randomAlphabetic(10));
    prop1.setPropertyName(randomAlphabetic(10));
    prop1.setPropertyType(PropertyType.Number);
    prop1.setPropertyKey(1);
    prop1.setPropertyValue(new Random().nextInt());
    prop1.setDatasetId(dataset.getDatasetId());
    prop1.setCreateDate(new Date());

    DatasetProperty prop2 = new DatasetProperty();
    prop2.setSchemaProperty(randomAlphabetic(10));
    prop2.setPropertyName(randomAlphabetic(10));
    prop2.setPropertyType(PropertyType.Date);
    prop2.setPropertyKey(2);
    prop2.setPropertyValue("2000-10-20");
    prop2.setDatasetId(dataset.getDatasetId());
    prop2.setCreateDate(new Date());

    // Prop for deletion
    DatasetProperty prop3 = new DatasetProperty();
    prop3.setSchemaProperty(randomAlphabetic(10));
    prop3.setPropertyName(randomAlphabetic(10));
    prop3.setPropertyType(PropertyType.String);
    prop3.setPropertyKey(3);
    prop3.setPropertyValue(randomAlphabetic(10));
    prop3.setDatasetId(dataset.getDatasetId());
    prop3.setCreateDate(new Date());

    datasetDAO.insertDatasetProperties(List.of(prop1, prop2, prop3));

    // Updates to existing props
    DatasetProperty updateProp1 = new DatasetProperty();
    updateProp1.setPropertyValue("new prop1 value");
    updateProp1.setPropertyName(prop1.getPropertyName());

    DatasetProperty updateProp2 = new DatasetProperty();
    updateProp2.setPropertyValue("new prop2 value");
    updateProp2.setPropertyName(prop2.getPropertyName());

    // New prop to add as part of the update
    DatasetProperty prop4 = new DatasetProperty();
    prop4.setSchemaProperty(randomAlphabetic(10));
    prop4.setPropertyName(randomAlphabetic(10));
    prop4.setPropertyType(PropertyType.String);
    prop4.setPropertyKey(4);
    prop4.setPropertyValue("new prop4 value");
    prop4.setDatasetId(dataset.getDatasetId());
    prop4.setCreateDate(new Date());

    String newName = "New Name";
    DatasetUpdate updates =
        new DatasetUpdate(
            dataset.getDatasetId(),
            newName,
            dataset.getCreateUserId(),
            dataset.getDacId(),
            List.of(updateProp1, updateProp2, prop4),
            List.of());
    serviceDAO.updateDataset(updates);

    // Validate that the dataset props have been updated, deleted, or added:
    Set<DatasetProperty> updatedProps =
        datasetDAO.findDatasetPropertiesByDatasetId(dataset.getDatasetId());
    Optional<DatasetProperty> updated1 =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop1.getPropertyName()))
            .findFirst();
    Optional<DatasetProperty> updated2 =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop2.getPropertyName()))
            .findFirst();
    Optional<DatasetProperty> deleted3 =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop3.getPropertyName()))
            .findFirst();
    Optional<DatasetProperty> added4 =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop4.getPropertyName()))
            .findFirst();
    assertTrue(updated1.isPresent());
    assertEquals(updateProp1.getPropertyValueAsString(), updated1.get().getPropertyValueAsString());
    assertTrue(updated2.isPresent());
    assertEquals(updateProp2.getPropertyValueAsString(), updated2.get().getPropertyValueAsString());
    assertFalse(deleted3.isPresent());
    assertTrue(added4.isPresent());
    assertEquals(prop4.getPropertyValueAsString(), added4.get().getPropertyValueAsString());

    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(newName, updatedDataset.getDatasetName());

    // Validate that an audit record was added:
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertEquals(1, audits.size());
    assertEquals(AuditActions.UPDATE.name(), audits.getFirst().getAction());
  }

  @Test
  void testUpdateDatasetWithMatchingDac() {
    Dataset dataset = createDataset();
    Integer dacId = createDac().getDacId();
    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dacId);
    DatasetUpdate update =
        new DatasetUpdate(
            dataset.getDatasetId(),
            "renamed",
            dataset.getCreateUserId(),
            dacId,
            List.of(),
            List.of());

    serviceDAO.updateDataset(update);

    Dataset stored = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals("renamed", stored.getName());
    assertEquals(dacId, stored.getDacId());
  }

  @Test
  void testDatasetDacLockBlocksADacChange() throws Exception {
    Dataset dataset = createDataset();
    Integer dacId = createDac().getDacId();
    try (var executor = Executors.newSingleThreadExecutor();
        var handle = jdbi.open()) {
      handle.begin();
      handle.attach(DatasetDAO.class).lockDatasetDacId(dataset.getDatasetId());
      CountDownLatch started = new CountDownLatch(1);
      Future<?> move =
          executor.submit(
              () -> {
                started.countDown();
                datasetDAO.updateDatasetDacId(dataset.getDatasetId(), dacId);
              });
      try {
        assertTrue(started.await(5, TimeUnit.SECONDS));
        awaitLockWait(move, "SET dac_id");
      } finally {
        handle.commit();
      }
      move.get(5, TimeUnit.SECONDS);

      assertEquals(dacId, datasetDAO.findDatasetById(dataset.getDatasetId()).getDacId());
    }
  }

  @Test
  void testUpdateDatasetRejectsChangedDac() {
    Dataset dataset = createDataset();
    Integer authorizedDacId = createDac().getDacId();
    Integer movedToDacId = createDac().getDacId();
    datasetDAO.updateDatasetDacId(dataset.getDatasetId(), movedToDacId);
    int audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId()).size();
    DatasetUpdate update =
        new DatasetUpdate(
            dataset.getDatasetId(),
            "renamed",
            dataset.getCreateUserId(),
            authorizedDacId,
            List.of(),
            List.of());

    assertThrows(ConsentConflictException.class, () -> serviceDAO.updateDataset(update));

    Dataset stored = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(dataset.getName(), stored.getName());
    assertEquals(movedToDacId, stored.getDacId());
    assertEquals(audits, datasetDAO.findAuditsByDatasetId(dataset.getDatasetId()).size());
  }

  /** A file with no blob fails after the dataset row and its audit are written. */
  @Test
  void testAFailedDatasetUpdateRollsBack() {
    Dataset dataset = createDataset();
    int audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId()).size();
    DatasetUpdate update =
        new DatasetUpdate(
            dataset.getDatasetId(),
            "renamed",
            dataset.getCreateUserId(),
            dataset.getDacId(),
            List.of(),
            List.of(new FileStorageObject()));

    assertThrows(NullPointerException.class, () -> serviceDAO.updateDataset(update));

    assertEquals(dataset.getName(), datasetDAO.findDatasetById(dataset.getDatasetId()).getName());
    assertEquals(audits, datasetDAO.findAuditsByDatasetId(dataset.getDatasetId()).size());
  }

  @Test
  void testUpdateStudyDetails() throws Exception {
    Study study = createStudy(null, null, null);

    String newStudyName = "New Study Name";
    String newStudyDescription = "New Study Description";
    String newPIName = "New PI Name";
    List<String> newDataTypes = List.of("DT 1", "DT 2", "DT 3");
    StudyUpdate studyUpdate =
        new StudyUpdate(
            newStudyName,
            study.getStudyId(),
            newStudyDescription,
            newDataTypes,
            newPIName,
            null,
            null,
            !study.getPublicVisibility(),
            study.getCreateUserId(),
            List.copyOf(study.getProperties()),
            List.of());

    Study updatedStudy = serviceDAO.updateStudy(studyUpdate, List.of(), List.of()).study();
    assertEquals(newStudyName, updatedStudy.getName());
    assertEquals(newStudyDescription, updatedStudy.getDescription());
    assertEquals(newPIName, updatedStudy.getPiName());
    assertEquals(newDataTypes, updatedStudy.getDataTypes());

    // Validate that NO update records were added for each dataset
    updatedStudy
        .getDatasetIds()
        .forEach(
            id -> {
              List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(id);
              assertFalse(audits.isEmpty());
              assertFalse(
                  audits.stream()
                      .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));
            });
  }

  @Test
  void testUpdateStudyWithPropUpdates() throws Exception {
    Study study = createStudy(null, null, null);
    List<StudyProperty> props = List.copyOf(study.getProperties());

    StudyProperty newProp = new StudyProperty();
    newProp.setKey(randomAlphabetic(10));
    newProp.setType(PropertyType.String);
    newProp.setValue(randomAlphabetic(10));

    String newPropValue = "New Study Prop Value";
    StudyProperty prop1 = props.getFirst();
    prop1.setValue(newPropValue);

    // Create a study update with a changed prop, a new prop, and a to-be-deleted prop
    StudyUpdate studyUpdate =
        new StudyUpdate(
            study.getName(),
            study.getStudyId(),
            study.getDescription(),
            study.getDataTypes(),
            study.getPiName(),
            study.getPiEmail(),
            null,
            !study.getPublicVisibility(),
            study.getCreateUserId(),
            List.of(newProp, prop1),
            List.of());

    Study updatedStudy = serviceDAO.updateStudy(studyUpdate, List.of(), List.of()).study();
    // Updated prop
    Optional<StudyProperty> updatedProp1 =
        updatedStudy.getProperties().stream()
            .filter(p -> p.getKey().equals(prop1.getKey()))
            .findFirst();
    assertTrue(updatedProp1.isPresent());
    assertEquals(newPropValue, updatedProp1.get().getValue());
    // Added prop
    Optional<StudyProperty> addedNewProp =
        updatedStudy.getProperties().stream()
            .filter(p -> newProp.getValue().equals(p.getValue()))
            .findFirst();
    assertTrue(addedNewProp.isPresent());

    // Validate that NO update records were added for each dataset
    updatedStudy
        .getDatasetIds()
        .forEach(
            id -> {
              List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(id);
              assertFalse(audits.isEmpty());
              assertFalse(
                  audits.stream()
                      .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));
            });
  }

  @Test
  void testUpdateStudyWithDatasetUpdates() throws Exception {
    Study study = createStudy(null, null, null);
    Dataset dataset =
        datasetDAO.findDatasetsByIdList(List.copyOf(study.getDatasetIds())).getFirst();

    StudyUpdate studyUpdate =
        new StudyUpdate(
            study.getName(),
            study.getStudyId(),
            study.getDescription(),
            study.getDataTypes(),
            study.getPiName(),
            study.getPiEmail(),
            null,
            !study.getPublicVisibility(),
            study.getCreateUserId(),
            List.copyOf(study.getProperties()),
            List.of());

    String newDatasetName = "New Dataset Name";
    DatasetUpdate datasetUpdate =
        new DatasetUpdate(
            dataset.getDatasetId(),
            newDatasetName,
            study.getCreateUserId(),
            dataset.getDacId(),
            List.copyOf(dataset.getProperties()),
            List.of());

    String newInsertName = "New Dataset Insert Name";
    DatasetInsert datasetInsert =
        new DatasetInsert(
            newInsertName,
            dataset.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            study.getCreateUserId(),
            List.of(),
            List.of());

    StudyUpdateResult result =
        serviceDAO.updateStudy(studyUpdate, List.of(datasetUpdate), List.of(datasetInsert));
    Study updatedStudy = result.study();
    // Exactly the inserted consent group is reported as new; the updated one is not.
    assertEquals(1, result.insertedDatasetIds().size());
    Integer insertedId = result.insertedDatasetIds().getFirst();
    assertTrue(updatedStudy.getDatasetIds().contains(insertedId));
    assertNotEquals(dataset.getDatasetId(), insertedId);
    assertEquals(newInsertName, datasetDAO.findDatasetById(insertedId).getDatasetName());
    List<Dataset> updatedDatasets =
        datasetDAO.findDatasetsByIdList(new ArrayList<>(updatedStudy.getDatasetIds()));
    assertTrue(updatedDatasets.contains(dataset));
    assertEquals(updatedStudy.getDatasetIds().size(), updatedDatasets.size());
    assertTrue(updatedDatasets.stream().anyMatch(d -> d.getDatasetName().equals(newDatasetName)));
    assertTrue(updatedDatasets.stream().anyMatch(d -> d.getDatasetName().equals(newInsertName)));

    // Validate that update records were added for each dataset
    updatedStudy
        .getDatasetIds()
        .forEach(
            id -> {
              List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(id);
              assertFalse(audits.isEmpty());
              assertTrue(
                  audits.stream()
                      .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.CREATE.name())));
            });
  }

  @Test
  void testUpdateStudyWithFileUpdates() throws Exception {
    FileStorageObject fso1 = new FileStorageObject();
    fso1.setMediaType(randomAlphabetic(20));
    fso1.setCategory(FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    fso1.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso1.setFileName(randomAlphabetic(10));

    FileStorageObject fso2 = new FileStorageObject();
    fso2.setMediaType(randomAlphabetic(20));
    fso2.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    fso2.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso2.setFileName(randomAlphabetic(10));

    FileStorageObject fso3 = new FileStorageObject();
    fso3.setMediaType(randomAlphabetic(20));
    fso3.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    fso3.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso3.setFileName(randomAlphabetic(10));

    Study study = createStudy(fso1, fso2, fso3);
    Dataset datasetForUpdate =
        datasetDAO.findDatasetById((Integer) study.getDatasetIds().toArray()[0]);

    FileStorageObject updatedFso1 = new FileStorageObject();
    updatedFso1.setMediaType(randomAlphabetic(20));
    updatedFso1.setCategory(FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    updatedFso1.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    updatedFso1.setFileName(randomAlphabetic(10));

    FileStorageObject updatedFso2 = new FileStorageObject();
    updatedFso2.setMediaType(randomAlphabetic(20));
    updatedFso2.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    updatedFso2.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    updatedFso2.setFileName(randomAlphabetic(10));

    StudyUpdate studyUpdate =
        new StudyUpdate(
            study.getName(),
            study.getStudyId(),
            study.getDescription(),
            study.getDataTypes(),
            study.getPiName(),
            study.getPiEmail(),
            null,
            !study.getPublicVisibility(),
            study.getCreateUserId(),
            List.copyOf(study.getProperties()),
            List.of(updatedFso1)); // A StudyUpdate should only include study level files.

    DatasetUpdate datasetUpdate =
        new DatasetUpdate(
            datasetForUpdate.getDatasetId(),
            datasetForUpdate.getDatasetName(),
            study.getCreateUserId(),
            datasetForUpdate.getDacId(),
            List.copyOf(datasetForUpdate.getProperties()),
            List.of(updatedFso2));

    Study updatedStudy =
        serviceDAO.updateStudy(studyUpdate, List.of(datasetUpdate), List.of()).study();
    assertNotNull(updatedStudy.getAlternativeDataSharingPlan());
    assertEquals(
        updatedFso1.getFileName(), updatedStudy.getAlternativeDataSharingPlan().getFileName());
    assertTrue(updatedStudy.getDatasetIds().stream().findFirst().isPresent());
    Dataset dataset =
        datasetDAO.findDatasetById(updatedStudy.getDatasetIds().stream().findFirst().get());
    assertNotNull(dataset.getNihInstitutionalCertificationFile());
    assertEquals(
        updatedFso2.getFileName(), dataset.getNihInstitutionalCertificationFile().getFileName());

    // If the update works correctly, we should have an update audit record for dataset 1 because
    // the dataset has to be modified
    // to point to the new file storage object reference.  If it's not changing, something else is
    // incorrect.

    // Expect an update audit on the first dataset
    Object[] updatedStudyDatasetIds = updatedStudy.getDatasetIds().toArray();
    assertEquals(2, updatedStudyDatasetIds.length);
    List<DatasetAudit> firstDatasetAudits =
        datasetDAO.findAuditsByDatasetId((Integer) updatedStudyDatasetIds[0]);
    assertFalse(firstDatasetAudits.isEmpty());
    assertTrue(
        firstDatasetAudits.stream()
            .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));

    // we should have no audit record because we're not modifying the second dataset's file
    List<DatasetAudit> secondDatasetAudits =
        datasetDAO.findAuditsByDatasetId((Integer) updatedStudyDatasetIds[1]);
    assertFalse(secondDatasetAudits.isEmpty());
    assertFalse(
        secondDatasetAudits.stream()
            .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));
  }

  @Test
  void testUpdateStudyWithFileUpdatesOnSecondDataset() throws Exception {
    FileStorageObject fso1 = new FileStorageObject();
    fso1.setMediaType(randomAlphabetic(20));
    fso1.setCategory(FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    fso1.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso1.setFileName(randomAlphabetic(10));

    FileStorageObject fso2 = new FileStorageObject();
    fso2.setMediaType(randomAlphabetic(20));
    fso2.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    fso2.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso2.setFileName(randomAlphabetic(10));

    Study study = createStudy(fso1, fso2, null);

    FileStorageObject updatedFso1 = new FileStorageObject();
    updatedFso1.setMediaType(randomAlphabetic(20));
    updatedFso1.setCategory(FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    updatedFso1.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    updatedFso1.setFileName(randomAlphabetic(10));

    FileStorageObject updatedFso2 = new FileStorageObject();
    updatedFso2.setMediaType(randomAlphabetic(20));
    updatedFso2.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    updatedFso2.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    updatedFso2.setFileName(randomAlphabetic(10));

    assertTrue(study.getDatasetIds().size() > 1);
    Iterator<Integer> dsIterator = study.getDatasetIds().iterator();
    dsIterator.next(); // skip the first entry because the code was set to update the first entry.
    Dataset datasetForUpdate = datasetDAO.findDatasetById(dsIterator.next());
    DatasetUpdate datasetUpdate =
        new DatasetUpdate(
            datasetForUpdate.getDatasetId(),
            datasetForUpdate.getDatasetName(),
            study.getCreateUserId(),
            datasetForUpdate.getDacId(),
            List.copyOf(datasetForUpdate.getProperties()),
            List.of(updatedFso2));

    StudyUpdate studyUpdate =
        new StudyUpdate(
            study.getName(),
            study.getStudyId(),
            study.getDescription(),
            study.getDataTypes(),
            study.getPiName(),
            study.getPiEmail(),
            null,
            !study.getPublicVisibility(),
            study.getCreateUserId(),
            List.copyOf(study.getProperties()),
            List.of(updatedFso1, updatedFso2));

    Study updatedStudy =
        serviceDAO.updateStudy(studyUpdate, List.of(datasetUpdate), List.of()).study();
    assertNotNull(updatedStudy.getAlternativeDataSharingPlan());
    assertEquals(
        updatedFso1.getFileName(), updatedStudy.getAlternativeDataSharingPlan().getFileName());
    assertTrue(updatedStudy.getDatasetIds().stream().findFirst().isPresent());
    Dataset dataset = datasetDAO.findDatasetById(datasetForUpdate.getDatasetId());
    assertNotNull(dataset.getNihInstitutionalCertificationFile());
    assertEquals(
        updatedFso2.getFileName(), dataset.getNihInstitutionalCertificationFile().getFileName());

    // Expect no update audit on the first dataset
    Object[] updatedStudyDatasetIds = updatedStudy.getDatasetIds().toArray();
    assertEquals(2, updatedStudyDatasetIds.length);
    List<DatasetAudit> firstDatasetAudits =
        datasetDAO.findAuditsByDatasetId((Integer) updatedStudyDatasetIds[0]);
    assertFalse(firstDatasetAudits.isEmpty());
    assertFalse(
        firstDatasetAudits.stream()
            .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));

    // we should have an audit record because we're modifying the dataset through the study API.
    List<DatasetAudit> secondDatasetAudits =
        datasetDAO.findAuditsByDatasetId((Integer) updatedStudyDatasetIds[1]);
    assertFalse(secondDatasetAudits.isEmpty());
    assertTrue(
        secondDatasetAudits.stream()
            .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));
  }

  @Test
  void testDeleteStudy() throws Exception {
    FileStorageObject fso1 = new FileStorageObject();
    fso1.setMediaType(randomAlphabetic(20));
    fso1.setCategory(FileCategory.ALTERNATIVE_DATA_SHARING_PLAN);
    fso1.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso1.setFileName(randomAlphabetic(10));

    FileStorageObject fso2 = new FileStorageObject();
    fso2.setMediaType(randomAlphabetic(20));
    fso2.setCategory(FileCategory.NIH_INSTITUTIONAL_CERTIFICATION);
    fso2.setBlobId(BlobId.of(randomAlphabetic(10), randomAlphabetic(10)));
    fso2.setFileName(randomAlphabetic(10));
    Study study = createStudy(fso1, fso2, null);

    List<Dataset> datasets =
        datasetDAO.findDatasetsByIdList(new ArrayList<>(study.getDatasetIds()));

    serviceDAO.deleteStudy(study, datasets, createUser());
    Study deletedStudy = studyDAO.findStudyById(study.getStudyId());
    assertNull(deletedStudy);

    // Validate that audit records are added for each dataset:
    study
        .getDatasetIds()
        .forEach(
            id -> {
              List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(id);
              assertFalse(audits.isEmpty());
              assertTrue(
                  audits.stream()
                      .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.CREATE.name())));
              assertTrue(
                  audits.stream()
                      .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.DELETE.name())));
            });
  }

  /** A study delete is all or nothing: a failure partway keeps every dataset and the study. */
  @Test
  void testDeleteStudyFailingPartwayDeletesNothing() throws Exception {
    Study study = createStudy(null, null, null);
    List<Dataset> datasets =
        datasetDAO.findDatasetsByIdList(new ArrayList<>(study.getDatasetIds())).stream()
            .sorted(Comparator.comparing(Dataset::getDatasetId))
            .toList();
    assertEquals(2, datasets.size());
    Dataset first = datasets.getFirst();
    Dataset second = datasets.getLast();
    // A match row references the second dataset. Its foreign key blocks the delete, and the
    // deletable flag, which looks only at DAR membership, does not see it.
    Match match = new Match();
    match.setDatasetId(second.getDatasetId());
    match.setPurpose(UUID.randomUUID().toString());
    match.setMatch(true);
    match.setFailed(false);
    match.setAbstain(false);
    match.setAlgorithmVersion(MatchAlgorithm.V1.getVersion());
    matchDAO.insertMatch(match);
    User user = createUser();

    assertThrows(
        DatasetDeletionException.class, () -> serviceDAO.deleteStudy(study, datasets, user));

    assertNotNull(datasetDAO.findDatasetById(first.getDatasetId()));
    assertNotNull(datasetDAO.findDatasetById(second.getDatasetId()));
    assertNotNull(studyDAO.findStudyById(study.getStudyId()));
  }

  @Test
  void testDeleteStudyWithNoDatasets() throws Exception {
    // Registration process creates a study and dataset with properties
    Study study = createStudy(null, null, null);
    // Delete any created datasets
    study
        .getDatasetIds()
        .forEach(
            id -> {
              datasetDAO.deleteDatasetPropertiesByDatasetId(id);
              datasetDAO.deleteDatasetById(id);
            });
    // Ensure that study deletion succeeds
    serviceDAO.deleteStudy(study, List.of(), createUser());
    Study deletedStudy = studyDAO.findStudyById(study.getStudyId());
    assertNull(deletedStudy);
  }

  @Test
  void testRegisteringADatasetAddsItsCatalogEntry() throws Exception {
    Study study = createStudy(null, null, null);

    for (Integer datasetId : study.getDatasetIds()) {
      AssetCatalogEntry entry =
          catalogDAO.findByTypeAndNumber(
              AssetType.DATASET, datasetDAO.findDatasetById(datasetId).getAlias());
      assertEquals(datasetId, entry.datasetId());
      assertEquals(datasetId, entry.sourceDatasetId());
      assertNull(entry.assetRemovedDate());
      assertNull(entry.backfillRun());
    }
    assertEquals(study.getDatasetIds().size(), countAssetCatalogEntries());
  }

  @Test
  void testDeleteDatasetStampsItsEntry() throws Exception {
    Study study = createStudy(null, null, null);
    Dataset dataset = datasetDAO.findDatasetById(study.getDatasetIds().iterator().next());

    serviceDAO.deleteDataset(dataset, dataset.getCreateUserId());

    AssetCatalogEntry entry = catalogDAO.findByTypeAndNumber(AssetType.DATASET, dataset.getAlias());
    assertRemoved(entry);
    assertEquals(dataset.getDatasetId(), entry.sourceDatasetId());
  }

  @Test
  void testDeleteDatasetWithNoEntryCreatesAndStampsOne() {
    // DatasetDAO inserts the row directly, as an old pod during the rollout does: no entry.
    Dataset dataset = createDataset();
    assertNull(catalogDAO.findByTypeAndNumber(AssetType.DATASET, dataset.getAlias()));

    serviceDAO.deleteDataset(dataset, dataset.getCreateUserId());

    AssetCatalogEntry entry = catalogDAO.findByTypeAndNumber(AssetType.DATASET, dataset.getAlias());
    assertRemoved(entry);
    assertEquals(dataset.getDatasetId(), entry.sourceDatasetId());
  }

  @Test
  void testDeleteStudyStampsTheEntriesOfItsDatasetsAndAssetRows() throws Exception {
    Study study = createStudy(null, null, null);
    Integer studyId = study.getStudyId();
    Integer modelId = insertStudyAssetRow("study_model", studyId, false);
    Integer retiredWorkspaceId = insertStudyAssetRow("study_workspace", studyId, true);
    Integer biospecimenId = insertStudyAssetRow("study_biospecimen", studyId, false);
    // Only the model has an entry; the delete creates the others.
    catalogDAO.insertAssetEntry(AssetType.MODEL, modelId);
    Integer otherStudyModelId =
        insertStudyAssetRow("study_model", createStudy(null, null, null).getStudyId(), false);
    catalogDAO.insertAssetEntry(AssetType.MODEL, otherStudyModelId);
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(study.getDatasetIds());

    serviceDAO.deleteStudy(study, datasets, createUser());

    datasets.forEach(
        d -> assertRemoved(catalogDAO.findByTypeAndNumber(AssetType.DATASET, d.getAlias())));
    assertRemoved(catalogDAO.findByTypeAndNumber(AssetType.MODEL, modelId));
    assertRemoved(catalogDAO.findByTypeAndNumber(AssetType.WORKSPACE, retiredWorkspaceId));
    assertRemoved(catalogDAO.findByTypeAndNumber(AssetType.BIOSPECIMEN, biospecimenId));
    AssetCatalogEntry otherStudyModel =
        catalogDAO.findByTypeAndNumber(AssetType.MODEL, otherStudyModelId);
    assertEquals(otherStudyModelId, otherStudyModel.modelId());
    assertNull(otherStudyModel.assetRemovedDate());
  }

  @Test
  void testDeleteStudyFailingInTheDatasetLoopLeavesItsEntriesUnstamped() throws Exception {
    Study study = createStudy(null, null, null);
    Integer modelId = insertStudyAssetRow("study_model", study.getStudyId(), false);
    catalogDAO.insertAssetEntry(AssetType.MODEL, modelId);
    List<Dataset> datasets =
        datasetDAO.findDatasetsByIdList(study.getDatasetIds()).stream()
            .sorted(Comparator.comparing(Dataset::getDatasetId))
            .toList();
    // A match row blocks the delete of the second dataset, after both entries are stamped.
    insertMatch(datasets.getLast().getDatasetId());
    User user = createUser();

    assertThrows(
        DatasetDeletionException.class, () -> serviceDAO.deleteStudy(study, datasets, user));

    AssetCatalogEntry model = catalogDAO.findByTypeAndNumber(AssetType.MODEL, modelId);
    assertEquals(modelId, model.modelId());
    assertNull(model.assetRemovedDate());
    for (Dataset dataset : datasets) {
      AssetCatalogEntry entry =
          catalogDAO.findByTypeAndNumber(AssetType.DATASET, dataset.getAlias());
      assertEquals(dataset.getDatasetId(), entry.datasetId());
      assertNull(entry.assetRemovedDate());
    }
  }

  /**
   * A registration update locks the study row and then adds a model. A study delete that starts
   * meanwhile waits for it, then stamps the new model's entry instead of leaving an orphan.
   */
  @Test
  void testDeleteStudyWaitsForAConcurrentUpdateAndStampsItsNewModel() throws Exception {
    Study study = createStudy(null, null, null);
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(study.getDatasetIds());
    User user = createUser();
    try (var executor = Executors.newSingleThreadExecutor();
        var handle = jdbi.open()) {
      handle.begin();
      handle.attach(StudyAssetRecordDAO.class).lockStudy(study.getStudyId());
      Integer modelId =
          handle
              .createQuery(
                  "INSERT INTO study_model (study_id) VALUES (:studyId) RETURNING model_id")
              .bind("studyId", study.getStudyId())
              .mapTo(Integer.class)
              .one();
      CountDownLatch started = new CountDownLatch(1);
      Future<?> delete =
          executor.submit(
              () -> {
                started.countDown();
                serviceDAO.deleteStudy(study, datasets, user);
              });
      try {
        assertTrue(started.await(5, TimeUnit.SECONDS));
        // It waits on the study row lock, before it deletes anything.
        awaitLockWait(delete, "FOR UPDATE");
      } finally {
        // Always release the database lock before joining the worker, including on failure.
        handle.commit();
      }
      delete.get(5, TimeUnit.SECONDS);

      assertRemoved(catalogDAO.findByTypeAndNumber(AssetType.MODEL, modelId));
    }
  }

  @Test
  void testARegistrationWhoseAliasAnEntryHoldsSucceedsAndLogsTheCollision() throws Throwable {
    int alias = nextDatasetAlias();
    // An entry with no dataset holds the next alias, as an ad hoc alias reuse can leave.
    executeSql(
        "INSERT INTO asset_catalog (asset_type, asset_number) VALUES ('DATASET', %d)"
            .formatted(alias));
    DatasetInsert insert = datasetInsert(randomAlphabetic(20));
    AtomicInteger datasetId = new AtomicInteger();

    List<String> messages =
        captureLogs(
            () ->
                datasetId.set(
                    serviceDAO.insertDatasetRegistration(null, List.of(insert)).getFirst()));

    assertEquals(alias, datasetDAO.findDatasetById(datasetId.get()).getAlias());
    assertNull(catalogDAO.findByTypeAndNumber(AssetType.DATASET, alias).datasetId());
    assertEquals(1, countAssetCatalogEntries());
    assertTrue(
        messages.stream()
            .anyMatch(m -> m.contains("alias %d has no catalog entry".formatted(alias))),
        messages.toString());
  }

  @Test
  void testACollisionInADeleteThatRollsBackLogsNothing() throws Throwable {
    // DatasetDAO inserts the row directly, so the dataset has no entry, and another entry holds
    // its alias.
    Dataset dataset = createDataset();
    executeSql(
        "INSERT INTO asset_catalog (asset_type, asset_number) VALUES ('DATASET', %d)"
            .formatted(dataset.getAlias()));
    insertMatch(dataset.getDatasetId());
    Integer userId = dataset.getCreateUserId();

    List<String> messages =
        captureLogs(
            () -> assertThrows(Exception.class, () -> serviceDAO.deleteDataset(dataset, userId)));

    assertNotNull(datasetDAO.findDatasetById(dataset.getDatasetId()));
    assertTrue(
        messages.stream().noneMatch(m -> m.contains("has no catalog entry")), messages.toString());
  }

  @Test
  void testAFailedCatalogInsertRollsBackTheRegistration() {
    String name = randomAlphabetic(20);
    DatasetInsert insert = datasetInsert(name);
    // NOT VALID skips the existing rows and rejects every new one.
    executeSql(
        "ALTER TABLE asset_catalog ADD CONSTRAINT test_reject_inserts CHECK (false) NOT VALID");
    try {
      Exception e =
          assertThrows(
              Exception.class, () -> serviceDAO.insertDatasetRegistration(null, List.of(insert)));
      String trace = ExceptionUtils.getStackTrace(e);
      assertTrue(trace.contains("test_reject_inserts"), trace);
    } finally {
      executeSql("ALTER TABLE asset_catalog DROP CONSTRAINT test_reject_inserts");
    }

    assertNull(datasetDAO.getDatasetByName(name));
  }

  /** The sequence moves under a table lock, so a delete waits for a dataset insert in flight. */
  @Test
  void testMovingTheSequenceWaitsForADatasetInsertInFlight() throws Exception {
    Dataset dataset = createDataset();
    int aheadAlias = nextDatasetAlias() + 10;
    executeSql(
        "UPDATE dataset SET alias = %d WHERE dataset_id = %d"
            .formatted(aheadAlias, dataset.getDatasetId()));
    Dataset ahead = datasetDAO.findDatasetById(dataset.getDatasetId());
    Integer userId = dataset.getCreateUserId();
    try (var executor = Executors.newSingleThreadExecutor();
        var handle = jdbi.open()) {
      handle.begin();
      // A registration in flight: its insert took an alias and holds ROW EXCLUSIVE on dataset.
      handle
          .attach(DatasetDAO.class)
          .insertDataset(
              randomAlphabetic(20),
              userId,
              UUID.randomUUID().toString(),
              new DataUseBuilder().setGeneralUse(true).build().toString(),
              null);
      Future<?> delete = executor.submit(() -> serviceDAO.deleteDataset(ahead, userId));
      try {
        awaitLockWait(delete, "LOCK TABLE dataset");
      } finally {
        handle.commit();
      }
      delete.get(5, TimeUnit.SECONDS);
    }

    assertTrue(createDataset().getAlias() > aheadAlias);
  }

  @Test
  void testDeletingADatasetWhoseAliasIsAheadOfTheSequenceAdvancesIt() {
    Dataset dataset = createDataset();
    int aheadAlias = nextDatasetAlias() + 10;
    // An alias inserted by hand ahead of the sequence.
    executeSql(
        "UPDATE dataset SET alias = %d WHERE dataset_id = %d"
            .formatted(aheadAlias, dataset.getDatasetId()));

    serviceDAO.deleteDataset(
        datasetDAO.findDatasetById(dataset.getDatasetId()), dataset.getCreateUserId());

    assertTrue(createDataset().getAlias() > aheadAlias);
  }

  @Test
  void testDeletingADatasetAheadOfTheSequenceWorksWhenAliasIsNumeric() throws Throwable {
    Dataset dataset = createDataset();
    int aheadAlias = nextDatasetAlias() + 10;
    executeSql(
        "UPDATE dataset SET alias = %d WHERE dataset_id = %d"
            .formatted(aheadAlias, dataset.getDatasetId()));
    Dataset ahead = datasetDAO.findDatasetById(dataset.getDatasetId());

    withNumericDatasetAlias(() -> serviceDAO.deleteDataset(ahead, ahead.getCreateUserId()));

    assertTrue(nextDatasetAlias() > aheadAlias);
  }

  @Test
  void testDeletingADatasetBehindTheSequenceLeavesItAlone() {
    Dataset dataset = createDataset();
    int next = nextDatasetAlias();

    serviceDAO.deleteDataset(dataset, dataset.getCreateUserId());

    assertEquals(next, nextDatasetAlias());
  }

  @Test
  void testExecuteUpdateDatasetWithNullName() throws Exception {
    // This creates a study with a single dataset:
    Study study = createStudy(null, null, null);
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(study.getDatasetIds());
    Dataset dataset = datasets.getFirst();
    jdbi.useHandle(
        handle ->
            serviceDAO.executeUpdateDatasetWithFiles(
                handle,
                dataset.getDatasetId(),
                null,
                study.getCreateUserId(),
                dataset.getDacId(),
                List.of(),
                List.of(),
                false));
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(updatedDataset.getName());
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertFalse(audits.isEmpty());
  }

  @Test
  void testExecuteUpdateDatasetWithEmptyName() throws Exception {
    // This creates a study with a single dataset:
    Study study = createStudy(null, null, null);
    List<Dataset> datasets =
        datasetDAO.findDatasetsByIdList(study.getDatasetIds().stream().toList());
    Dataset dataset = datasets.getFirst();
    jdbi.useHandle(
        handle ->
            serviceDAO.executeUpdateDatasetWithFiles(
                handle,
                dataset.getDatasetId(),
                "",
                study.getCreateUserId(),
                dataset.getDacId(),
                List.of(),
                List.of(),
                false));
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertNotNull(updatedDataset.getName());
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertFalse(audits.isEmpty());
  }

  @Test
  void testExecuteUpdateDatasetWithNewName() throws Exception {
    // This creates a study with a single dataset:
    Study study = createStudy(null, null, null);
    List<Dataset> datasets =
        datasetDAO.findDatasetsByIdList(study.getDatasetIds().stream().toList());
    Dataset dataset = datasets.getFirst();
    String newName = randomAlphabetic(dataset.getName().length() + 10);
    jdbi.useHandle(
        handle ->
            serviceDAO.executeUpdateDatasetWithFiles(
                handle,
                dataset.getDatasetId(),
                newName,
                study.getCreateUserId(),
                dataset.getDacId(),
                List.of(),
                List.of(),
                false));
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(newName, updatedDataset.getName());
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertFalse(audits.isEmpty());
  }

  @Test
  void testPatchDataset() {
    List<Dictionary> dictionaries = datasetDAO.getDictionaryTerms();
    Dictionary one =
        dictionaries.stream().filter(d -> d.getKeyId().equals(1)).findFirst().orElse(null);
    Dictionary two =
        dictionaries.stream().filter(d -> d.getKeyId().equals(2)).findFirst().orElse(null);
    Dictionary three =
        dictionaries.stream().filter(d -> d.getKeyId().equals(3)).findFirst().orElse(null);
    assertNotNull(one);
    assertNotNull(two);
    assertNotNull(three);

    // Dataset with user and an existing props
    Dataset dataset = createDataset();
    User user = userDAO.findUserById(dataset.getCreateUserId());

    // This prop will NOT change
    DatasetProperty prop1 = new DatasetProperty();
    prop1.setSchemaProperty(one.getKey());
    prop1.setPropertyName(one.getKey());
    prop1.setPropertyType(PropertyType.String);
    prop1.setPropertyKey(one.getKeyId());
    prop1.setPropertyValue(randomAlphabetic(10));
    prop1.setDatasetId(dataset.getDatasetId());
    prop1.setCreateDate(new Date());

    // This prop WILL change
    DatasetProperty prop2 = new DatasetProperty();
    prop2.setSchemaProperty(two.getKey());
    prop2.setPropertyName(two.getKey());
    prop2.setPropertyType(PropertyType.String);
    prop2.setPropertyKey(two.getKeyId());
    prop2.setPropertyValue(randomAlphabetic(10));
    prop2.setDatasetId(dataset.getDatasetId());
    prop2.setCreateDate(new Date());

    datasetDAO.insertDatasetProperties(List.of(prop1, prop2));

    // Patch to prop2
    DatasetProperty patchProp = new DatasetProperty();
    patchProp.setSchemaProperty(prop2.getSchemaProperty());
    patchProp.setPropertyName(prop2.getPropertyName());
    patchProp.setPropertyType(prop2.getPropertyType());
    patchProp.setPropertyKey(prop2.getPropertyKey());
    patchProp.setPropertyValue(randomAlphabetic(10));

    // New, added prop
    DatasetProperty prop3 = new DatasetProperty();
    prop3.setSchemaProperty(three.getKey());
    prop3.setPropertyName(three.getKey());
    prop3.setPropertyType(PropertyType.String);
    prop3.setPropertyKey(three.getKeyId());
    prop3.setPropertyValue(randomAlphabetic(10));
    prop3.setCreateDate(new Date());

    String newName = randomAlphabetic(10);
    DatasetPatch patch = new DatasetPatch(newName, List.of(patchProp, prop3));

    // patchDataset joins this transaction, so NOW() here is the value that its inserts write.
    AtomicReference<Instant> transactionNow = new AtomicReference<>();
    jdbi.useTransaction(
        h -> {
          transactionNow.set(
              h.createQuery("SELECT NOW()").mapTo(OffsetDateTime.class).one().toInstant());
          serviceDAO.patchDataset(dataset.getDatasetId(), user, patch);
        });
    Dataset patched = datasetDAO.findDatasetById(dataset.getDatasetId());

    // Validate that the name is updated
    assertEquals(newName, patched.getDatasetName());

    Set<DatasetProperty> updatedProps =
        datasetDAO.findDatasetPropertiesByDatasetId(dataset.getDatasetId());

    // Validate that the first prop was not changed
    Optional<DatasetProperty> original =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop1.getPropertyName()))
            .findFirst();
    assertTrue(original.isPresent());
    assertEquals(prop1.getPropertyValue(), original.get().getPropertyValue());

    // Validate that the new value was updated
    Optional<DatasetProperty> updated =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop2.getPropertyName()))
            .findFirst();
    assertTrue(updated.isPresent());
    assertEquals(patchProp.getPropertyValue(), updated.get().getPropertyValue());

    // Validate that the new prop was added
    Optional<DatasetProperty> added =
        updatedProps.stream()
            .filter(p -> p.getPropertyName().equals(prop3.getPropertyName()))
            .findFirst();
    assertTrue(added.isPresent());
    assertEquals(prop3.getPropertyValue(), added.get().getPropertyValue());
    assertEquals(transactionNow.get(), added.get().getCreateDate().toInstant());

    // Validate that no props were deleted
    assertEquals(3, patched.getProperties().size());

    // Validate that an audit record was added:
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertFalse(audits.isEmpty());
    DatasetAudit updateAudit =
        audits.stream()
            .filter(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name()))
            .findFirst()
            .orElseThrow();
    assertEquals(transactionNow.get(), updateAudit.getDate().toInstant());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"   "})
  void testPatchDatasetWithNullAndEmptyNames(String input) {
    Dataset dataset = createDataset();
    User user = userDAO.findUserById(dataset.getCreateUserId());
    DatasetPatch patch = new DatasetPatch(input, List.of());
    serviceDAO.patchDataset(dataset.getDatasetId(), user, patch);
    Dataset patched = datasetDAO.findDatasetById(dataset.getDatasetId());

    // Validate that the name is NOT updated to a null value
    assertEquals(dataset.getName(), patched.getDatasetName());

    // Validate that an update audit record was added:
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertFalse(audits.isEmpty());
    assertTrue(
        audits.stream().anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.name())));
  }

  @Test
  void testUpdateDatasetIndexMarksIndexed() throws Exception {
    Dataset dataset = createDataset();
    serviceDAO.updateDatasetIndex(dataset.getDatasetId(), dataset.getCreateUserId(), true);
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());

    // Validate that the indexed date is updated
    assertNotNull(updatedDataset.getIndexedDate());

    // Validate that an INDEXED audit record was added:
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(updatedDataset.getDatasetId());
    assertFalse(audits.isEmpty());
    assertTrue(
        audits.stream().anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.INDEXED.name())));
  }

  @Test
  void testUpdateDatasetIndexMarksDeindexed() throws Exception {
    Dataset dataset = createDataset();
    serviceDAO.updateDatasetIndex(dataset.getDatasetId(), dataset.getCreateUserId(), false);
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());

    // Validate that the indexed date is null
    assertNull(updatedDataset.getIndexedDate());

    // Validate that a DEINDEXED audit record was added:
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(updatedDataset.getDatasetId());
    assertFalse(audits.isEmpty());
    assertTrue(
        audits.stream()
            .anyMatch(a -> a.getAction().equalsIgnoreCase(AuditActions.DEINDEXED.name())));
  }

  @Test
  void testPatchStudyAllProperties() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            randomAlphabetic(10),
            StudyType.OBSERVATIONAL,
            randomAlphabetic(10),
            List.of("tag1", "tag2"),
            randomAlphabetic(10),
            randomAlphabetic(10),
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            List.of("email1", "email2"),
            "2025-06-01",
            "2025-12-01",
            true,
            randomAlphabetic(10),
            randomAlphabetic(10));
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(patch.name(), patched.getName());
    assertEquals(patch.description(), patched.getDescription());
    assertEquals(patch.dataTypes(), patched.getDataTypes());
    assertEquals(patch.piName(), patched.getPiName());
    assertEquals(patch.publicVisibility(), patched.getPublicVisibility());
    assertEquals(
        patch.studyType().value(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(STUDY_TYPE))
            .findFirst()
            .orElseThrow()
            .getValue());
    assertEquals(
        patch.phenotypeIndication(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(PHENOTYPE_INDICATION))
            .findFirst()
            .orElseThrow()
            .getValue());
    assertEquals(
        patch.species(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(SPECIES_KEY))
            .findFirst()
            .orElseThrow()
            .getValue());
    assertEquals(
        GsonUtil.getInstance().toJson(patch.dataCustodianEmail()),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL))
            .findFirst()
            .orElseThrow()
            .getValue()
            .toString());
    assertEquals(
        "2025-06-01T00:00:00Z",
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE))
            .findFirst()
            .orElseThrow()
            .getValue()
            .toString());
    assertEquals(
        "2025-12-01T00:00:00Z",
        patched.getProperties().stream()
            .filter(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE))
            .findFirst()
            .orElseThrow()
            .getValue()
            .toString());
  }

  @Test
  void aPatchedTargetDateReplacesTheRegisteredDateRow() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    studyDAO.insertStudyProperty(
        study.getStudyId(),
        ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE,
        PropertyType.Date.toString(),
        "2025-01-01T00:00:00Z");

    Study patched =
        serviceDAO.patchStudy(
            studyDAO.findStudyById(study.getStudyId()),
            user,
            patch().targetDeliveryDate("2025-06-01").build());

    List<StudyProperty> rows =
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE))
            .toList();
    assertEquals(1, rows.size());
    assertEquals(PropertyType.Date, rows.getFirst().getType());
    assertEquals("2025-06-01T00:00:00Z", rows.getFirst().getValue().toString());
    assertFalse(
        patch()
            .targetDeliveryDate("2025-06-01")
            .build()
            .isPatchable(studyDAO.findStudyById(study.getStudyId())));
  }

  @Test
  void aTargetDateThatIsNotADateIsRejected() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch = patch().targetPublicReleaseDate("soon").build();

    assertThrows(BadRequestException.class, () -> serviceDAO.patchStudy(study, user, patch));
  }

  @Test
  void testPatchStudyNoChanges() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyPiDetails() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    User institutionUser = createUserWithInstitution();
    Integer institutionId = institutionUser.getInstitutionId();
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            institutionId,
            "0000-0001-2345-6789",
            "https://linkedin.com/in/pi",
            "https://pi.example.com",
            null,
            null,
            null,
            null,
            null,
            null);

    Study patched = serviceDAO.patchStudy(study, user, patch);

    assertEquals(institutionId, patched.getPiInstitution().getId());
    assertEquals("0000-0001-2345-6789", patched.getPiOrcid());
    assertEquals("https://linkedin.com/in/pi", patched.getPiLinkedinUrl());
    assertEquals("https://pi.example.com", patched.getPiWebsiteUrl());
    // Unpatched fields are untouched
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getPiName(), patched.getPiName());
  }

  /**
   * Item 3: a PATCH retires the legacy property rather than leaving a second, stale answer beside
   * the column. Left in place it would be reported on raw study reads alongside the new value.
   */
  @Test
  void testPatchRemovesTheLegacyPiInstitutionProperty() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    Integer originalInstitutionId = createUserWithInstitution().getInstitutionId();
    Integer patchedInstitutionId = createUserWithInstitution().getInstitutionId();
    studyDAO.updateStudyPiInstitutionId(study.getStudyId(), originalInstitutionId);
    studyDAO.insertStudyProperty(
        study.getStudyId(),
        "piInstitution",
        PropertyType.Number.toString(),
        originalInstitutionId.toString());

    serviceDAO.patchStudy(
        studyDAO.findStudyById(study.getStudyId()), user, piInstitutionPatch(patchedInstitutionId));

    Study reloaded = studyDAO.findStudyById(study.getStudyId());
    assertEquals(patchedInstitutionId, reloaded.getPiInstitution().getId());
    assertTrue(
        reloaded.getProperties().stream().noneMatch(p -> "piInstitution".equals(p.getKey())),
        "the stale legacy property should be gone, leaving one answer");
  }

  /**
   * And a PATCH that clears the institution retires it too. Otherwise SchemaFromStudy's fallback
   * would read the property whenever the column is null and resurrect what was just cleared.
   */
  @Test
  void testPatchClearingThePiInstitutionAlsoRemovesTheLegacyProperty() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    Integer institutionId = createUserWithInstitution().getInstitutionId();
    studyDAO.updateStudyPiInstitutionId(study.getStudyId(), institutionId);
    studyDAO.insertStudyProperty(
        study.getStudyId(),
        "piInstitution",
        PropertyType.Number.toString(),
        institutionId.toString());

    // An explicit JSON null on piInstitutionId, which is how a client clears it.
    StudyPatch clearing = patch().explicitNulls(StudyPatch.PI_INSTITUTION_ID).build();
    serviceDAO.patchStudy(studyDAO.findStudyById(study.getStudyId()), user, clearing);

    Study reloaded = studyDAO.findStudyById(study.getStudyId());
    assertNull(reloaded.getPiInstitution());
    assertNull(
        new SchemaFromStudy(new AssetDataUse(new TranslationUtil(jdbi)))
            .build(reloaded)
            .getPiInstitution());

    // Third leg: pushing that registration payload back through an update must not restore the
    // institution. This is the leg that made the old behaviour a P1 - the clear looked applied
    // until the next registration PUT put the legacy value back into the column.
    StudyUpdate update =
        new StudyUpdate(
            reloaded.getName(),
            reloaded.getStudyId(),
            reloaded.getDescription(),
            reloaded.getDataTypes(),
            reloaded.getPiName(),
            reloaded.getPiEmail(),
            new DatasetServiceDAO.StudyPiDetails(
                new SchemaFromStudy(new AssetDataUse(new TranslationUtil(jdbi)))
                    .build(reloaded)
                    .getPiInstitution(),
                reloaded.getPiOrcid(),
                reloaded.getPiLinkedinUrl(),
                reloaded.getPiWebsiteUrl()),
            reloaded.getPublicVisibility(),
            user.getUserId(),
            List.copyOf(reloaded.getProperties()),
            List.of());
    serviceDAO.updateStudy(update, List.of(), List.of());

    assertNull(studyDAO.findStudyById(study.getStudyId()).getPiInstitution());
  }

  /**
   * Item 7c, end to end: a patch body of {"piName": null, "piOrcid": null} keeps the stored PI name
   * and clears the orcid. The two fields look alike on the wire and behave differently, so the
   * difference is worth pinning where it is actually applied.
   */
  @Test
  void testExplicitNullKeepsPiNameAndClearsPiOrcid() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch seed = patch().piName("Dr Existing").piOrcid("0000-0001-2345-6789").build();
    serviceDAO.patchStudy(studyDAO.findStudyById(study.getStudyId()), user, seed);

    StudyPatch nulls = StudyPatch.fromJson("{\"piName\": null, \"piOrcid\": null}");
    serviceDAO.patchStudy(studyDAO.findStudyById(study.getStudyId()), user, nulls);

    Study reloaded = studyDAO.findStudyById(study.getStudyId());
    assertEquals("Dr Existing", reloaded.getPiName());
    assertNull(reloaded.getPiOrcid());
  }

  /**
   * Item 6: a registration edit keeps the PI's profile links, which are PATCH-only, while taking
   * the institution from the payload. The links used to be read by the service through a separate
   * whole-study fetch; they are now filled in from the study this write transaction already has, so
   * this is where the behaviour needs pinning.
   */
  @Test
  void testRegistrationUpdateKeepsStoredPiLinksAndTakesTheInstitutionFromThePayload()
      throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    Integer institutionId = createUserWithInstitution().getInstitutionId();
    StudyPatch seed =
        patch()
            .piOrcid("0000-0002-1825-0097")
            .piLinkedinUrl("https://linkedin.com/in/example")
            .piWebsiteUrl("https://example.org")
            .build();
    serviceDAO.patchStudy(studyDAO.findStudyById(study.getStudyId()), user, seed);

    Study stored = studyDAO.findStudyById(study.getStudyId());
    StudyUpdate update =
        new StudyUpdate(
            stored.getName(),
            stored.getStudyId(),
            stored.getDescription(),
            stored.getDataTypes(),
            stored.getPiName(),
            stored.getPiEmail(),
            DatasetServiceDAO.StudyPiDetails.institutionWithStoredLinks(institutionId),
            stored.getPublicVisibility(),
            user.getUserId(),
            List.copyOf(stored.getProperties()),
            List.of());
    serviceDAO.updateStudy(update, List.of(), List.of());

    Study reloaded = studyDAO.findStudyById(study.getStudyId());
    assertEquals(institutionId, reloaded.getPiInstitution().getId());
    assertEquals("0000-0002-1825-0097", reloaded.getPiOrcid());
    assertEquals("https://linkedin.com/in/example", reloaded.getPiLinkedinUrl());
    assertEquals("https://example.org", reloaded.getPiWebsiteUrl());
  }

  private StudyPatch piInstitutionPatch(Integer piInstitutionId) {
    return patch().piInstitutionId(piInstitutionId).build();
  }

  /**
   * A study registered before the pi_institution_id column existed carries the institution as the
   * legacy numeric `piInstitution` study property as well, and the backfill copies it into the
   * column. PATCH then writes only the column, so if the registration payload were still built from
   * the property, a registration GET would report the pre-PATCH institution and the next
   * registration PUT would write it straight back - silently reverting the PATCH. The column is
   * authoritative, so the payload must follow it.
   */
  @Test
  void testPatchedPiInstitutionSurvivesARegistrationRoundTrip() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    Integer originalInstitutionId = createUserWithInstitution().getInstitutionId();
    Integer patchedInstitutionId = createUserWithInstitution().getInstitutionId();

    // Registration recorded the institution in both places, as it does today.
    studyDAO.updateStudyPiInstitutionId(study.getStudyId(), originalInstitutionId);
    studyDAO.insertStudyProperty(
        study.getStudyId(),
        "piInstitution",
        PropertyType.Number.toString(),
        originalInstitutionId.toString());

    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            patchedInstitutionId,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    serviceDAO.patchStudy(studyDAO.findStudyById(study.getStudyId()), user, patch);

    // The registration GET reports the patched institution, not the stale property.
    Study reloaded = studyDAO.findStudyById(study.getStudyId());
    assertEquals(patchedInstitutionId, reloaded.getPiInstitution().getId());
    assertEquals(
        patchedInstitutionId,
        new SchemaFromStudy(new AssetDataUse(new TranslationUtil(jdbi)))
            .build(reloaded)
            .getPiInstitution());

    // ...so pushing that payload back through an update leaves the column where PATCH put it.
    StudyUpdate update =
        new StudyUpdate(
            reloaded.getName(),
            reloaded.getStudyId(),
            reloaded.getDescription(),
            reloaded.getDataTypes(),
            reloaded.getPiName(),
            reloaded.getPiEmail(),
            new DatasetServiceDAO.StudyPiDetails(
                new SchemaFromStudy(new AssetDataUse(new TranslationUtil(jdbi)))
                    .build(reloaded)
                    .getPiInstitution(),
                reloaded.getPiOrcid(),
                reloaded.getPiLinkedinUrl(),
                reloaded.getPiWebsiteUrl()),
            reloaded.getPublicVisibility(),
            user.getUserId(),
            List.copyOf(reloaded.getProperties()),
            List.of());
    serviceDAO.updateStudy(update, List.of(), List.of());

    assertEquals(
        patchedInstitutionId,
        studyDAO.findStudyById(study.getStudyId()).getPiInstitution().getId());
  }

  @Test
  void testPatchStudyPreservesExistingPiDetails() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    User institutionUser = createUserWithInstitution();
    studyDAO.updateStudy(
        study.getStudyId(),
        study.getName(),
        study.getDescription(),
        study.getPiName(),
        study.getPiEmail(),
        institutionUser.getInstitutionId(),
        "0000-0001-2345-6789",
        "https://linkedin.com/in/pi",
        "https://pi.example.com",
        study.getDataTypes(),
        study.getPublicVisibility(),
        user.getUserId());
    Study studyWithPiDetails = studyDAO.findStudyById(study.getStudyId());

    // A patch that does not touch PI details must keep them intact
    StudyPatch patch =
        new StudyPatch(
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(studyWithPiDetails, user, patch);

    assertEquals(patch.name(), patched.getName());
    assertEquals(institutionUser.getInstitutionId(), patched.getPiInstitution().getId());
    assertEquals("0000-0001-2345-6789", patched.getPiOrcid());
    assertEquals("https://linkedin.com/in/pi", patched.getPiLinkedinUrl());
    assertEquals("https://pi.example.com", patched.getPiWebsiteUrl());
  }

  /**
   * The PI columns follow the repo's blank-clears convention, and a patch that names none of them
   * must leave them untouched.
   */
  @Test
  void testPatchStudyClearsPiDetails() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    User institutionUser = createUserWithInstitution();
    studyDAO.updateStudy(
        study.getStudyId(),
        study.getName(),
        study.getDescription(),
        study.getPiName(),
        study.getPiEmail(),
        institutionUser.getInstitutionId(),
        "0000-0001-2345-6789",
        "https://linkedin.com/in/pi",
        "https://pi.example.com",
        study.getDataTypes(),
        study.getPublicVisibility(),
        user.getUserId());
    Study studyWithPiDetails = studyDAO.findStudyById(study.getStudyId());

    // Go through the wire path, since explicit JSON nulls are what signal a clear
    Study patched =
        serviceDAO.patchStudy(
            studyWithPiDetails,
            user,
            StudyPatch.fromJson(
                """
                {"piInstitutionId": null, "piOrcid": null,
                 "piLinkedinUrl": null, "piWebsiteUrl": ""}
                """));

    // Explicit nulls, and a blank, persist as NULL rather than as empty strings
    assertNull(patched.getPiInstitution());
    assertNull(patched.getPiOrcid());
    assertNull(patched.getPiLinkedinUrl());
    assertNull(patched.getPiWebsiteUrl());
  }

  // A patch that names none of the PI fields must leave every one of them untouched.
  @Test
  void testPatchStudyPreservesPiDetailsWhenAbsentFromPatch() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    User institutionUser = createUserWithInstitution();
    studyDAO.updateStudy(
        study.getStudyId(),
        study.getName(),
        study.getDescription(),
        study.getPiName(),
        study.getPiEmail(),
        institutionUser.getInstitutionId(),
        "0000-0001-2345-6789",
        "https://linkedin.com/in/pi",
        "https://pi.example.com",
        study.getDataTypes(),
        study.getPublicVisibility(),
        user.getUserId());
    Study studyWithPiDetails = studyDAO.findStudyById(study.getStudyId());

    Study patched =
        serviceDAO.patchStudy(
            studyWithPiDetails, user, StudyPatch.fromJson("{\"name\": \"A new name\"}"));

    assertEquals("A new name", patched.getName());
    assertEquals(institutionUser.getInstitutionId(), patched.getPiInstitution().getId());
    assertEquals("0000-0001-2345-6789", patched.getPiOrcid());
    assertEquals("https://linkedin.com/in/pi", patched.getPiLinkedinUrl());
    assertEquals("https://pi.example.com", patched.getPiWebsiteUrl());
  }

  @Test
  void testPatchStudyName() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(patch.name(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyDescription() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(patch.description(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyDataTypes() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            List.of("tag1", "tag2"),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(patch.dataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyPIName() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(patch.piName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyPublicVisibility() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, false, null, null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(patch.publicVisibility(), patched.getPublicVisibility());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyStudyType() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            StudyType.COHORT_STUDY,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertEquals(
        patch.studyType().value(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(STUDY_TYPE))
            .findFirst()
            .orElseThrow()
            .getValue());
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyPhenotypeIndication() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(patched.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertEquals(
        patch.phenotypeIndication(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(PHENOTYPE_INDICATION))
            .findFirst()
            .orElseThrow()
            .getValue());
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudySpecies() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(patched.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertEquals(
        patch.species(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(SPECIES_KEY))
            .findFirst()
            .orElseThrow()
            .getValue());
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyDataCustodianEmail() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            List.of("email1", "email2"),
            null,
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(patched.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertEquals(
        GsonUtil.getInstance().toJson(patch.dataCustodianEmail()),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL))
            .findFirst()
            .orElseThrow()
            .getValue()
            .toString());
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyAlternativeDataSharingPlanTargetDeliveryDate() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "2025-06-01",
            null,
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(patched.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertEquals(
        "2025-06-01T00:00:00Z",
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE))
            .findFirst()
            .orElseThrow()
            .getValue()
            .toString());
    assertTrue(
        study.getProperties().stream()
            .noneMatch(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE)));
  }

  @Test
  void testPatchStudyAlternativeDataSharingPlanTargetPublicReleaseDate() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "2025-12-01",
            null,
            null,
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(study.getDescription(), patched.getDescription());
    assertEquals(study.getDataTypes(), patched.getDataTypes());
    assertEquals(study.getPiName(), patched.getPiName());
    assertEquals(study.getPublicVisibility(), patched.getPublicVisibility());
    assertTrue(patched.getProperties().stream().noneMatch(p -> p.getKey().equals(STUDY_TYPE)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
    assertTrue(study.getProperties().stream().noneMatch(p -> p.getKey().equals(SPECIES_KEY)));
    assertTrue(
        study.getProperties().stream().noneMatch(p -> p.getKey().equals(DATA_CUSTODIAN_EMAIL)));
    assertTrue(
        study.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_DELIVERY_DATE)));
    assertEquals(
        "2025-12-01T00:00:00Z",
        patched.getProperties().stream()
            .filter(
                p -> p.getKey().equals(ALTERNATIVE_DATA_SHARING_PLAN_TARGET_PUBLIC_RELEASE_DATE))
            .findFirst()
            .orElseThrow()
            .getValue()
            .toString());
  }

  @Test
  void testPatchStudyExternalIdentifier() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            randomAlphabetic(10),
            null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(
        patch.externalIdentifier(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(EXTERNAL_IDENTIFIER))
            .findFirst()
            .orElseThrow()
            .getValue());
  }

  @Test
  void testPatchStudyExternalIdentifierType() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            randomAlphabetic(10));
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertEquals(study.getName(), patched.getName());
    assertEquals(
        patch.externalIdentifierType(),
        patched.getProperties().stream()
            .filter(p -> p.getKey().equals(EXTERNAL_IDENTIFIER_TYPE))
            .findFirst()
            .orElseThrow()
            .getValue());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "   "})
  void testPatchStudyExternalIdentifierBlankIsIgnored(String blank) throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, blank, null);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertTrue(
        patched.getProperties().stream().noneMatch(p -> p.getKey().equals(EXTERNAL_IDENTIFIER)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "   "})
  void testPatchStudyExternalIdentifierTypeBlankIsIgnored(String blank) throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, blank);
    Study patched = serviceDAO.patchStudy(study, user, patch);
    assertTrue(
        patched.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(EXTERNAL_IDENTIFIER_TYPE)));
  }

  @Test
  void testPatchStudyExternalIdentifierRemoval() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    // First set a value
    StudyPatch setPatch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            randomAlphabetic(10),
            null);
    serviceDAO.patchStudy(study, user, setPatch);
    // Then remove it with a blank string
    StudyPatch removePatch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, "", null);
    Study patched = serviceDAO.patchStudy(study, user, removePatch);
    assertTrue(
        patched.getProperties().stream().noneMatch(p -> p.getKey().equals(EXTERNAL_IDENTIFIER)));
  }

  @Test
  void testPatchStudyExternalIdentifierTypeRemoval() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    // First set a value
    StudyPatch setPatch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            randomAlphabetic(10));
    serviceDAO.patchStudy(study, user, setPatch);
    // Then remove it with a blank string
    StudyPatch removePatch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, "");
    Study patched = serviceDAO.patchStudy(study, user, removePatch);
    assertTrue(
        patched.getProperties().stream()
            .noneMatch(p -> p.getKey().equals(EXTERNAL_IDENTIFIER_TYPE)));
  }

  @Test
  void testPatchStudyPhenotypeIndicationRemoval() throws Exception {
    Study study = createStudy(null, null, null);
    User user = userDAO.findUserById(study.getCreateUserId());
    StudyPatch setPatch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            randomAlphabetic(10),
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);
    serviceDAO.patchStudy(study, user, setPatch);
    StudyPatch removePatch =
        new StudyPatch(
            null, null, null, null, "", null, null, null, null, null, null, null, null, null, null,
            null, null, null);
    Study patched = serviceDAO.patchStudy(study, user, removePatch);
    assertTrue(
        patched.getProperties().stream().noneMatch(p -> p.getKey().equals(PHENOTYPE_INDICATION)));
  }

  @Test
  void testUpdateDatasetDataUse() {
    Dataset dataset = createDataset();
    User user = userDAO.findUserById(dataset.getCreateUserId());
    DataUse newDataUse = new DataUseBuilder().setGeneralUse(true).setHmbResearch(true).build();
    String translatedDataUse =
        new TranslationUtil(jdbi).translate(newDataUse, DataUseTranslationType.DATASET);
    serviceDAO.updateDatasetDataUse(user, dataset, newDataUse, translatedDataUse);
    Dataset updatedDataset = datasetDAO.findDatasetById(dataset.getDatasetId());
    assertEquals(translatedDataUse, updatedDataset.getTranslatedDataUse());
    assertEquals(newDataUse, updatedDataset.getDataUse());
    assertNotNull(updatedDataset.getUpdateDate());
    assertEquals(user.getUserId(), updatedDataset.getUpdateUserId());
    List<DatasetAudit> audits = datasetDAO.findAuditsByDatasetId(dataset.getDatasetId());
    assertFalse(audits.isEmpty());
    Optional<DatasetAudit> updateAudit =
        audits.stream()
            .filter(a -> a.getAction().equalsIgnoreCase(AuditActions.UPDATE.getValue()))
            .findFirst();
    assertTrue(updateAudit.isPresent());
    assertEquals(user.getUserId(), updateAudit.get().getUser());
  }

  /**
   * Helper method to create a study with two props and one dataset
   *
   * @param alternateSharingPlanFSO Optional FSO to use as part of the study insert
   * @param dataset1InstitutionalCertification Optional FSO to use as part of the first dataset
   *     insert
   * @param dataset2InstitutionalCertification Optional FSO to use as part of the second dataset
   *     insert
   * @return Study
   * @throws Exception The exception
   */
  private Study createStudy(
      FileStorageObject alternateSharingPlanFSO,
      FileStorageObject dataset1InstitutionalCertification,
      FileStorageObject dataset2InstitutionalCertification)
      throws Exception {
    Dac dac = createDac();
    User user = createUser();

    StudyProperty prop1 = new StudyProperty();
    prop1.setKey(randomAlphabetic(10));
    prop1.setType(PropertyType.String);
    prop1.setValue(randomAlphabetic(10));

    StudyProperty prop2 = new StudyProperty();
    prop2.setKey(randomAlphabetic(10));
    prop2.setType(PropertyType.String);
    prop2.setValue(randomAlphabetic(10));

    StudyInsert studyInsert =
        new StudyInsert(
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphabetic(10)),
            randomAlphabetic(10),
            null,
            null,
            true,
            user.getUserId(),
            List.of(prop1, prop2),
            Objects.isNull(alternateSharingPlanFSO) ? List.of() : List.of(alternateSharingPlanFSO),
            UUID.randomUUID());

    DatasetProperty datasetProperty = new DatasetProperty();
    datasetProperty.setSchemaProperty(randomAlphabetic(10));
    datasetProperty.setPropertyName(randomAlphabetic(10));
    datasetProperty.setPropertyType(PropertyType.Number);
    datasetProperty.setPropertyKey(1);
    datasetProperty.setPropertyValue(new Random().nextInt());
    datasetProperty.setCreateDate(new Date());

    DatasetInsert datasetInsert1 =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(datasetProperty),
            Objects.isNull(dataset1InstitutionalCertification)
                ? List.of()
                : List.of(dataset1InstitutionalCertification));

    DatasetInsert datasetInsert2 =
        new DatasetInsert(
            randomAlphabetic(20),
            dac.getDacId(),
            new DataUseBuilder().setGeneralUse(true).build(),
            user.getUserId(),
            List.of(datasetProperty),
            Objects.isNull(dataset2InstitutionalCertification)
                ? List.of()
                : List.of(dataset2InstitutionalCertification));

    List<Integer> createdIds =
        serviceDAO.insertDatasetRegistration(studyInsert, List.of(datasetInsert1, datasetInsert2));

    Dataset createdDataset = datasetDAO.findDatasetById(createdIds.getFirst());
    Study studyFromFirstDatasetCreated = createdDataset.getStudy();
    return studyDAO.findStudyById(studyFromFirstDatasetCreated.getStudyId());
  }

  private Dataset createDataset() {
    User user = createUser();
    String name = "Name_" + randomAlphanumeric(20);
    String objectId = "Object ID_" + randomAlphanumeric(20);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    Integer id =
        datasetDAO.insertDataset(name, user.getUserId(), objectId, dataUse.toString(), null);
    return datasetDAO.findDatasetById(id);
  }

  private DatasetInsert datasetInsert(String name) {
    return new DatasetInsert(
        name,
        createDac().getDacId(),
        new DataUseBuilder().setGeneralUse(true).build(),
        createUser().getUserId(),
        List.of(),
        List.of());
  }

  /** Runs the action and returns what DatasetServiceDAO logged while it ran. */
  private List<String> captureLogs(Executable action) throws Throwable {
    Logger logger = (Logger) LoggerFactory.getLogger(DatasetServiceDAO.class);
    TestAppender appender = new TestAppender();
    appender.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
    logger.addAppender(appender);
    appender.start();
    try {
      action.execute();
      return appender.getLoggedEvents().stream().map(ILoggingEvent::getFormattedMessage).toList();
    } finally {
      appender.stop();
      logger.detachAppender(appender);
    }
  }

  /**
   * Waits until another session waits on a lock in a statement that contains the given text. Each
   * pause waits on the worker, so a worker that ends without waiting fails the test at once.
   */
  private void awaitLockWait(Future<?> worker, String statementText) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      int waiting =
          jdbi.withHandle(
              h ->
                  h.createQuery(
                          """
                          SELECT count(*) FROM pg_stat_activity
                          WHERE wait_event_type = 'Lock' AND query LIKE :pattern
                          """)
                      .bind("pattern", "%" + statementText + "%")
                      .mapTo(Integer.class)
                      .one());
      if (waiting > 0) {
        return;
      }
      assertThrows(
          TimeoutException.class,
          () -> worker.get(20, TimeUnit.MILLISECONDS),
          "The worker ended without waiting on a lock in: " + statementText);
    }
    fail("No session waited on a lock in a statement containing: " + statementText);
  }

  /** A match row, whose foreign key blocks the dataset's delete. */
  private void insertMatch(Integer datasetId) {
    Match match = new Match();
    match.setDatasetId(datasetId);
    match.setPurpose(UUID.randomUUID().toString());
    match.setMatch(true);
    match.setFailed(false);
    match.setAbstain(false);
    match.setAlgorithmVersion(MatchAlgorithm.V1.getVersion());
    matchDAO.insertMatch(match);
  }

  /** A removed asset's entry: stamped, and its reference nulled by the delete. */
  private static void assertRemoved(AssetCatalogEntry entry) {
    assertNotNull(entry);
    assertNotNull(entry.assetRemovedDate());
    assertNull(entry.datasetId());
    assertNull(entry.modelId());
    assertNull(entry.workspaceId());
    assertNull(entry.biospecimenId());
  }

  private Dac createDac() {
    Integer id =
        dacDAO.createDac(
            "Test_" + randomAlphanumeric(20),
            "Test_" + randomAlphanumeric(20),
            createUser().getUserId());
    return dacDAO.findById(id);
  }
}
