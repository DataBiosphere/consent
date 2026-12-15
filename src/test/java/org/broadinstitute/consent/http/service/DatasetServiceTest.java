package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.ALTERNATIVE_DATA_SHARING_PLAN;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanFileName;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.dataCustodianEmail;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.Gson;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.InternalServerErrorException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.AbstractTestHelper;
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
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetAuthorizationReader;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.DatasetStudySummary;
import org.broadinstitute.consent.http.models.Dictionary;
import org.broadinstitute.consent.http.models.FileStorageObject;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyAssetSync;
import org.broadinstitute.consent.http.models.StudyConversion;
import org.broadinstitute.consent.http.models.StudyPatch;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.models.dataset_registration_v1.ConsentGroup.AccessManagement;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1.StudyType;
import org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder;
import org.broadinstitute.consent.http.service.DatasetService.DatasetRead;
import org.broadinstitute.consent.http.service.DatasetService.DatasetReadBasis;
import org.broadinstitute.consent.http.service.DatasetService.StudyPageAccess;
import org.broadinstitute.consent.http.service.ElasticSearchService.Reindex;
import org.broadinstitute.consent.http.service.dao.DatasetDeletionException;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.ApprovalUpdate;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DatasetServiceTest extends AbstractTestHelper {

  private DatasetService datasetService;

  @Mock private Jdbi jdbi;
  @Mock private DatasetAuthorizationReaderDAO datasetAuthorizationReaderDAO;
  @Mock private DatasetDAO datasetDAO;
  @Mock private DaaDAO daaDAO;
  @Mock private DacDAO dacDAO;
  @Mock private ElasticSearchService elasticSearchService;
  @Mock private EmailService emailService;
  @Mock private OntologyService ontologyService;
  @Mock private StudyDAO studyDAO;
  @Mock private DatasetServiceDAO datasetServiceDAO;
  @Mock private UserDAO userDAO;
  @Mock private User mockUser;

  @BeforeEach
  void initService() {
    when(jdbi.onDemand(DatasetAuthorizationReaderDAO.class))
        .thenReturn(datasetAuthorizationReaderDAO);
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(DaaDAO.class)).thenReturn(daaDAO);
    when(jdbi.onDemand(DacDAO.class)).thenReturn(dacDAO);
    when(jdbi.onDemand(StudyDAO.class)).thenReturn(studyDAO);
    when(jdbi.onDemand(UserDAO.class)).thenReturn(userDAO);
    datasetService =
        new DatasetService(
            jdbi, datasetServiceDAO, elasticSearchService, emailService, ontologyService);
  }

  @Test
  void testFindDatasetListByDacIds() {
    when(datasetDAO.findDatasetListByDacIds(anyList())).thenReturn(List.of());

    assertDoesNotThrow(() -> datasetService.findDatasetListByDacIds(List.of(1, 2, 3)));
  }

  @Test
  void testFindDatasetListByDacIdsEmptyList() {
    List<Integer> emptyList = Collections.emptyList();
    assertThrows(
        BadRequestException.class, () -> datasetService.findDatasetListByDacIds(emptyList));
  }

  @Test
  void testFindDatasetListByDacIdsNullList() {
    assertThrows(BadRequestException.class, () -> datasetService.findDatasetListByDacIds(null));
  }

  @Test
  void testGetDatasetByName() {
    when(datasetDAO.getDatasetByName(getDatasets().getFirst().getName().toLowerCase()))
        .thenReturn(getDatasets().getFirst());

    Dataset dataset = datasetService.getDatasetByName("Test Dataset 1");

    assertNotNull(dataset);
    assertEquals(dataset.getDatasetId(), getDatasets().getFirst().getDatasetId());
  }

  @Test
  void testFindStudyNames() {
    when(datasetDAO.findAllStudyNames()).thenReturn(Set.of("Hi", "Hello"));

    Set<String> returned = datasetService.findAllStudyNames();

    assertNotNull(returned);
    assertEquals(Set.of("Hi", "Hello"), returned);
  }

  @Test
  void testFindDatasetById() {
    when(datasetDAO.findDatasetById(getDatasets().getFirst().getDatasetId()))
        .thenReturn(getDatasets().getFirst());

    Dataset dataset = datasetService.findDatasetById(mockUser, 1);

    assertNotNull(dataset);
    assertEquals(dataset.getName(), getDatasets().getFirst().getName());
  }

  @Test
  void testFindDatasetByIdForRead() {
    Dataset dataset = getDatasets().getFirst();
    dataset.setStudyId(null);
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    Dataset result = datasetService.findDatasetByIdForRead(mockUser, dataset.getDatasetId());

    assertNotNull(result);
    assertEquals(dataset.getDatasetId(), result.getDatasetId());
  }

  @Test
  void testFindDatasetByIdForReadNotFound() {
    when(datasetDAO.findDatasetById(99)).thenReturn(null);

    assertThrows(
        NotFoundException.class, () -> datasetService.findDatasetByIdForRead(mockUser, 99));
  }

  @Test
  void testFindDatasetByIdForReadForbidden() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(3);
    Study study = new Study();
    study.setStudyId(7);
    study.setCreateUserId(4);
    study.setPublicVisibility(false);
    StudyProperty property = new StudyProperty();
    property.setKey("other");
    property.setValue("[]");
    study.addProperties(property);
    dataset.setStudyId(study.getStudyId());
    dataset.setStudy(study);

    int datasetId = dataset.getDatasetId();
    when(datasetDAO.findDatasetById(datasetId)).thenReturn(dataset);

    assertThrows(
        ForbiddenException.class, () -> datasetService.findDatasetByIdForRead(user, datasetId));
  }

  @Test
  void testFindDatasetWithoutFilesForReadAppliesTheReadRuleWithoutLoadingFiles() {
    Dataset dataset = getDatasets().getFirst();
    dataset.setStudyId(null);
    when(datasetDAO.findDatasetWithoutFSOInformation(dataset.getDatasetId())).thenReturn(dataset);

    assertEquals(
        dataset, datasetService.findDatasetWithoutFilesForRead(mockUser, dataset.getDatasetId()));
    verify(datasetDAO, never()).findDatasetById(any());
  }

  @Test
  void testFindDatasetWithoutFilesForReadNotFound() {
    assertThrows(
        NotFoundException.class, () -> datasetService.findDatasetWithoutFilesForRead(mockUser, 99));
  }

  @Test
  void testFindDatasetWithoutFilesForReadForbidden() {
    User user = new User();
    user.setUserId(1);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(3);
    Study study = new Study();
    study.setStudyId(7);
    study.setCreateUserId(4);
    study.setPublicVisibility(false);
    StudyProperty property = new StudyProperty();
    property.setKey("other");
    property.setValue("[]");
    study.addProperties(property);
    dataset.setStudyId(study.getStudyId());
    dataset.setStudy(study);
    when(datasetDAO.findDatasetWithoutFSOInformation(5)).thenReturn(dataset);

    assertThrows(
        ForbiddenException.class, () -> datasetService.findDatasetWithoutFilesForRead(user, 5));
  }

  /**
   * A study's data custodian reads its datasets on the study's terms, so the basis reported is
   * STUDY_READABLE and the requester's institution survives. Custodianship is a property of the
   * study - isCreatorOrCustodian answers false for a null one - so there is no custodian to
   * distinguish on a dataset that has no study, and every caller there is NO_STUDY.
   */
  @Test
  void testFindDatasetByIdForReadWithBasisStudyCustodianReadsOnTheStudysTerms() {
    User custodian = new User();
    custodian.setUserId(1);
    custodian.setEmail("alice@custodiansRus.org");

    Study study = new Study();
    study.setStudyId(7);
    study.setCreateUserId(custodian.getUserId() + 1);
    study.setPublicVisibility(false);
    StudyProperty property = new StudyProperty();
    property.setKey(dataCustodianEmail);
    property.setType(PropertyType.Json);
    property.setValue(GsonUtil.getInstance().toJson(List.of(custodian.getEmail())));
    study.addProperties(property);

    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(study.getCreateUserId());
    dataset.setStudyId(study.getStudyId());
    dataset.setStudy(study);
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    DatasetRead read =
        datasetService.findDatasetByIdForReadWithBasis(custodian, dataset.getDatasetId());

    assertEquals(DatasetReadBasis.STUDY_READABLE, read.basis());
    assertEquals(dataset.getDatasetId(), read.dataset().getDatasetId());
  }

  /** The contrast: with no study there is nothing to be a custodian of, and nothing is checked. */
  @Test
  void testFindDatasetByIdForReadWithBasisReportsNoStudy() {
    User caller = new User();
    caller.setUserId(1);
    caller.setEmail("alice@custodiansRus.org");

    Dataset dataset = new Dataset();
    dataset.setDatasetId(6);
    dataset.setCreateUserId(caller.getUserId() + 1);
    dataset.setStudyId(null);
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    DatasetRead read =
        datasetService.findDatasetByIdForReadWithBasis(caller, dataset.getDatasetId());

    assertEquals(DatasetReadBasis.NO_STUDY, read.basis());
  }

  @Test
  void testFindStudyByIdForRead() {
    User user = new User();
    user.setUserId(1);
    Study study = new Study();
    study.setStudyId(7);
    study.setPublicVisibility(true);

    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    Study result = datasetService.findStudyByIdForRead(user, study.getStudyId());
    assertEquals(study.getStudyId(), result.getStudyId());
  }

  @Test
  void testFindStudyByIdForReadNotFound() {
    when(studyDAO.findStudyById(99)).thenReturn(null);

    assertThrows(NotFoundException.class, () -> datasetService.findStudyByIdForRead(mockUser, 99));
  }

  /**
   * A study the caller may not read is reported absent, not forbidden - the same answer
   * verifyStudyVisibilityAccess gives, so the study's files and its registration assets agree.
   */
  @Test
  void testFindStudyByIdForReadHiddenStudyIsNotFound() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");
    Study study = new Study();
    study.setStudyId(7);
    study.setCreateUserId(4);
    study.setPublicVisibility(false);
    StudyProperty property = new StudyProperty();
    property.setKey("other");
    property.setValue("[]");
    study.addProperties(property);

    int studyId = study.getStudyId();
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    assertThrows(NotFoundException.class, () -> datasetService.findStudyByIdForRead(user, studyId));
  }

  @Test
  void testFindDatasetByIdentifier() {
    Dataset d = new Dataset();
    d.setCreateUserId(1);
    d.setAlias(3);
    d.setDatasetIdentifier();
    Study study = new Study();
    study.setPublicVisibility(Boolean.TRUE);
    d.setStudy(study);
    when(datasetDAO.findDatasetByAlias(3)).thenReturn(d);

    assertEquals(d, datasetService.findDatasetByIdentifier(mockUser, "DUOS-000003"));
  }

  @Test
  void testFindDatasetByIdentifier_WrongIdentifier() {
    Dataset d = new Dataset();
    d.setAlias(3);
    d.setDatasetIdentifier();
    when(datasetDAO.findDatasetByAlias(3)).thenReturn(d);

    assertNull(datasetService.findDatasetByIdentifier(mockUser, "DUOS-0003"));
  }

  @Test
  void testFindDatasetByIdentifier_NoDataset() {
    when(datasetDAO.findDatasetByAlias(3)).thenReturn(null);

    assertNull(datasetService.findDatasetByIdentifier(mockUser, "DUOS-00003"));
  }

  @Test
  void testFindMinimalDatasetByIdentifierVisible() {
    Dataset dataset = new Dataset();
    dataset.setAlias(1);
    dataset.setDatasetIdentifier();
    Study study = new Study();
    study.setStudyId(1);
    study.setPublicVisibility(Boolean.TRUE);
    dataset.setStudy(study);
    when(datasetDAO.findMinimalDatasetByAlias(dataset.getAlias())).thenReturn(dataset);
    Dataset found =
        datasetService.findMinimalDatasetByIdentifier(
            mockUser, dataset.getDatasetIdentifier(), false);
    assertNotNull(found);
  }

  @Test
  void testFindMinimalDatasetByIdentifierVisible2() {
    Dataset dataset = new Dataset();
    dataset.setAlias(1);
    dataset.setDatasetIdentifier();
    Study study = new Study();
    study.setStudyId(1);
    study.setPublicVisibility(Boolean.TRUE);
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());
    when(datasetDAO.findMinimalDatasetByAlias(dataset.getAlias())).thenReturn(dataset);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    Dataset found =
        datasetService.findMinimalDatasetByIdentifier(
            mockUser, dataset.getDatasetIdentifier(), true);
    assertNotNull(found);
  }

  @Test
  @SuppressWarnings({"java:S5778"})
  void testFindMinimalDatasetByIdentifierNotFound() {
    Dataset dataset = new Dataset();
    dataset.setAlias(1);
    dataset.setDatasetIdentifier();
    when(datasetDAO.findMinimalDatasetByAlias(dataset.getAlias())).thenReturn(null);
    assertThrows(
        NotFoundException.class,
        () ->
            datasetService.findMinimalDatasetByIdentifier(
                mockUser, dataset.getDatasetIdentifier(), false));
  }

  @Test
  @SuppressWarnings({"java:S5778"})
  void testFindMinimalDatasetByIdentifierIncorrectIdentifier() {
    Dataset dataset = new Dataset();
    dataset.setAlias(1);
    dataset.setDatasetIdentifier();
    when(datasetDAO.findMinimalDatasetByAlias(2)).thenReturn(dataset);
    Dataset found = datasetService.findMinimalDatasetByIdentifier(mockUser, "DUOS-000002", false);
    assertNull(found);
  }

  @Test
  void testUpdateDatasetDataUseAdmin() {
    when(datasetDAO.findDatasetById(any())).thenReturn(new Dataset());
    User u = new User();
    u.setAdminRole();
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    try {
      datasetService.updateDatasetDataUse(u, 1, dataUse);
    } catch (Exception e) {
      fail(e.getMessage());
    }
  }

  @Test
  void testUpdateDatasetDataUseRejectsMissingPrimaryBeforeSideEffects() {
    Dataset dataset = new Dataset();
    dataset.setProperties(Collections.emptySet());
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();
    DataUse dataUse = new DataUse();

    assertThrows(
        BadRequestException.class, () -> datasetService.updateDatasetDataUse(admin, 1, dataUse));

    verifyNoInteractions(ontologyService, datasetServiceDAO, elasticSearchService);
  }

  @Test
  void testUpdateDatasetDataUseRejectsOpenWithPrimaryBeforeSideEffects() {
    Dataset dataset = new Dataset();
    setAccessManagement(dataset, AccessManagement.OPEN);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();

    assertThrows(
        BadRequestException.class, () -> datasetService.updateDatasetDataUse(admin, 1, dataUse));

    verifyNoInteractions(ontologyService, datasetServiceDAO, elasticSearchService);
  }

  @Test
  void testUpdateDatasetDataUseRejectsNullBeforeSideEffects() {
    Dataset dataset = new Dataset();
    setAccessManagement(dataset, AccessManagement.OPEN);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();

    assertThrows(
        BadRequestException.class, () -> datasetService.updateDatasetDataUse(admin, 1, null));

    verifyNoInteractions(ontologyService, datasetServiceDAO, elasticSearchService);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "accessManagement",
        "ACCESSMANAGEMENT",
        "consentGroup.accessManagement",
        "CONSENTGROUP.ACCESSMANAGEMENT"
      })
  void testUpdateDatasetDataUseAcceptsOpenWithNoPrimary(String schemaProperty) {
    Dataset dataset = new Dataset();
    setAccessManagement(dataset, AccessManagement.OPEN, schemaProperty);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();
    DataUse dataUse = new DataUseBuilder().setMethodsResearch(true).build();

    assertDoesNotThrow(() -> datasetService.updateDatasetDataUse(admin, 1, dataUse));

    verify(ontologyService).translateDataUse(dataUse, DataUseTranslationType.DATASET);
    verify(datasetServiceDAO).updateDatasetDataUse(eq(admin), eq(dataset), eq(dataUse), any());
    verify(elasticSearchService).synchronizeDatasetInESIndex(dataset, false);
  }

  @ParameterizedTest
  @ValueSource(strings = {"OPEN", " open "})
  void testUpdateDatasetDataUseNormalizesAccessManagementValue(String propertyValue) {
    Dataset dataset = new Dataset();
    setAccessManagement(
        dataset, propertyValue, DatasetRegistrationSchemaV1Builder.accessManagement);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();
    DataUse dataUse = new DataUseBuilder().setMethodsResearch(true).build();

    assertDoesNotThrow(() -> datasetService.updateDatasetDataUse(admin, 1, dataUse));

    verify(datasetServiceDAO).updateDatasetDataUse(eq(admin), eq(dataset), eq(dataUse), any());
  }

  @Test
  void testUpdateDatasetDataUseTreatsUnknownAccessManagementAsControlled() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    setAccessManagement(dataset, "unknown", DatasetRegistrationSchemaV1Builder.accessManagement);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();

    assertDoesNotThrow(() -> datasetService.updateDatasetDataUse(admin, 1, dataUse));

    verify(datasetServiceDAO).updateDatasetDataUse(eq(admin), eq(dataset), eq(dataUse), any());
  }

  @Test
  void testUpdateDatasetDataUsePrefersCanonicalAccessManagement() {
    Dataset dataset = new Dataset();
    dataset.setProperties(
        Set.of(
            accessManagementProperty("accessManagement", AccessManagement.OPEN),
            accessManagementProperty(
                "consentGroup.accessManagement", AccessManagement.CONTROLLED)));
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    User admin = getAdmin();
    DataUse dataUse = new DataUseBuilder().setMethodsResearch(true).build();

    assertDoesNotThrow(() -> datasetService.updateDatasetDataUse(admin, 1, dataUse));

    verify(datasetServiceDAO).updateDatasetDataUse(eq(admin), eq(dataset), eq(dataUse), any());
  }

  @Test
  void testUpdateDatasetDataUseNonAdmin() {
    when(datasetDAO.findDatasetById(any())).thenReturn(new Dataset());
    User u = new User();
    Stream.of(
            UserRoles.CHAIRPERSON,
            UserRoles.MEMBER,
            UserRoles.RESEARCHER,
            UserRoles.SIGNINGOFFICIAL,
            UserRoles.DATASUBMITTER,
            UserRoles.ITDIRECTOR,
            UserRoles.ALUMNI)
        .forEach(r -> u.addRole(new UserRole(r.getRoleId(), r.getRoleName())));
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    try {
      datasetService.updateDatasetDataUse(u, 1, dataUse);
      fail("Should have thrown an exception on datasetService.updateDatasetDataUse()");
    } catch (IllegalArgumentException _) {
      assertTrue(true);
    }
  }

  @Test
  @SuppressWarnings({"java:S5778"})
  void testUpdateDatasetDataUseNullDataset() {
    when(datasetDAO.findDatasetById(any())).thenReturn(null);
    assertThrows(
        NotFoundException.class,
        () -> datasetService.updateDatasetDataUse(mockUser, 1, new DataUse()));
  }

  @Test
  void testApproveDataset_AlreadyApproved_TrueSubmission() throws Exception {
    Dataset dataset = new Dataset();
    User user = new User();
    user.setEmail("asdf@gmail.com");
    user.setDisplayName("John Doe");
    dataset.setDacApproval(true);
    dataset.setDatasetId(1);
    dataset.setUpdateDate(new Date());
    dataset.setUpdateUserId(4);
    dataset.setAlias(1);
    dataset.setDacId(3);
    Dac dac = new Dac();
    dac.setName("DAC NAME");

    Dataset datasetResult = datasetService.approveDataset(dataset, user, true);
    assertNotNull(datasetResult);
    assertEquals(dataset.getDatasetId(), datasetResult.getDatasetId());
    assertEquals(dataset.getUpdateUserId(), datasetResult.getUpdateUserId());
    assertEquals(dataset.getDacApproval(), datasetResult.getDacApproval());
    assertEquals(dataset.getUpdateDate(), datasetResult.getUpdateDate());
    verify(emailService, times(0)).sendMessage(any(DatasetApprovedMessage.class), any());
  }

  @Test
  void testApprovedDataset_AlreadyApproved_FalseSubmission() {
    Dataset dataset = new Dataset();
    User user = new User();
    dataset.setDacApproval(true);

    assertThrows(
        IllegalArgumentException.class, () -> datasetService.approveDataset(dataset, user, false));
  }

  @Test
  void testApprovedDataset_AlreadyApproved_NullSubmission() {
    Dataset dataset = new Dataset();
    User user = new User();
    dataset.setDacApproval(true);

    assertThrows(
        IllegalArgumentException.class, () -> datasetService.approveDataset(dataset, user, null));
  }

  @Test
  void testApproveDataset() throws Exception {
    User creatorUser = new User();
    creatorUser.setUserId(2);
    creatorUser.setEmail("creator@gmail.com");
    creatorUser.setDisplayName("Jane Doe");
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setName("Test Dataset");
    dataset.setCreateUser(creatorUser);
    User user = new User();
    user.setUserId(1);
    user.setEmail("asdf@gmail.com");
    user.setDisplayName("John Doe");
    Boolean payloadBool = true;
    Dataset updatedDataset = new Dataset();
    updatedDataset.setDatasetId(1);
    updatedDataset.setDacApproval(payloadBool);

    when(datasetDAO.findDatasetWithoutFSOInformation(dataset.getDatasetId()))
        .thenReturn(updatedDataset);
    dataset.setAlias(1);
    dataset.setDacId(3);
    Dac dac = new Dac();
    dac.setName("DAC NAME");
    when(dacDAO.findById(3)).thenReturn(dac);
    when(datasetServiceDAO.updateDatasetApproval(1, 3, true, 1))
        .thenReturn(new ApprovalUpdate(null, List.of(1)));

    Dataset returnedDataset = datasetService.approveDataset(dataset, user, payloadBool);
    assertEquals(dataset.getDatasetId(), returnedDataset.getDatasetId());
    assertTrue(returnedDataset.getDacApproval());
    verify(elasticSearchService).indexDatasets(List.of(1));

    // send approved email
    verify(emailService, times(1)).sendMessage(any(DatasetApprovedMessage.class), any());
  }

  @Test
  void testApproveDatasetSendsNothingToElasticsearchForAnUnpublishedDataset() throws Exception {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(3);
    User user = new User();
    user.setUserId(1);
    when(datasetServiceDAO.updateDatasetApproval(1, 3, true, 1))
        .thenReturn(new ApprovalUpdate(null, List.of()));
    when(datasetDAO.findDatasetWithoutFSOInformation(1)).thenReturn(dataset);

    datasetService.approveDataset(dataset, user, true);

    verify(elasticSearchService, never()).indexDatasets(any());
  }

  @Test
  void testApproveDatasetStillSendsTheEmailWhenTheElasticsearchSendThrows() throws Exception {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(3);
    User user = new User();
    user.setUserId(1);
    dataset.setCreateUser(user);
    when(datasetServiceDAO.updateDatasetApproval(1, 3, true, 1))
        .thenReturn(new ApprovalUpdate(null, List.of(1)));
    when(elasticSearchService.indexDatasets(List.of(1))).thenThrow(new IllegalStateException());
    when(datasetDAO.findDatasetWithoutFSOInformation(1)).thenReturn(dataset);
    when(dacDAO.findById(3)).thenReturn(new Dac());

    datasetService.approveDataset(dataset, user, true);

    verify(emailService).sendMessage(any(DatasetApprovedMessage.class), any());
  }

  @Test
  void testApproveDatasetSendsNoEmailWhenAnotherChairApprovedFirst() throws Exception {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(3);
    User user = new User();
    user.setUserId(1);
    when(datasetServiceDAO.updateDatasetApproval(1, 3, true, 1))
        .thenReturn(new ApprovalUpdate(true, List.of()));
    when(datasetDAO.findDatasetWithoutFSOInformation(1)).thenReturn(dataset);

    datasetService.approveDataset(dataset, user, true);

    verify(elasticSearchService, never()).indexDatasets(any());
    verify(dacDAO, never()).findById(any());
    verify(emailService, never()).sendMessage(any(), any());
  }

  @Test
  void testApproveDataset_DenyDataset() throws Exception {
    User creatorUser = new User();
    creatorUser.setUserId(2);
    creatorUser.setEmail("creator@gmail.com");
    creatorUser.setDisplayName("Jane Doe");
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setName("Test Dataset");
    dataset.setCreateUser(creatorUser);
    User user = new User();
    user.setUserId(1);
    user.setEmail("asdf@gmail.com");
    user.setDisplayName("John Doe");
    Boolean payloadBool = false;
    Dataset updatedDataset = new Dataset();
    updatedDataset.setDatasetId(1);
    updatedDataset.setDacApproval(payloadBool);

    when(datasetDAO.findDatasetWithoutFSOInformation(dataset.getDatasetId()))
        .thenReturn(updatedDataset);
    dataset.setAlias(1);
    dataset.setDacId(3);
    Dac dac = new Dac();
    dac.setName("DAC NAME");
    dac.setEmail("dacEmail@gmail.com");
    when(dacDAO.findById(3)).thenReturn(dac);
    when(datasetServiceDAO.updateDatasetApproval(1, 3, false, 1))
        .thenReturn(new ApprovalUpdate(null, List.of(1)));

    Dataset returnedDataset = datasetService.approveDataset(dataset, user, payloadBool);
    assertEquals(dataset.getDatasetId(), returnedDataset.getDatasetId());
    assertFalse(returnedDataset.getDacApproval());

    // send denied email, naming the dataset in the body and referencing it by identifier.
    // Asserted against literals rather than dataset.getName()/getDatasetIdentifier() so the
    // expected values cannot be recomputed to match whatever the message was handed.
    ArgumentCaptor<DatasetDeniedMessage> messageCaptor =
        ArgumentCaptor.forClass(DatasetDeniedMessage.class);
    verify(emailService, times(1)).sendMessage(messageCaptor.capture(), any());
    DatasetDeniedMessage message = messageCaptor.getValue();
    assertEquals("Test Dataset", message.createModel().get("datasetName"));
    assertEquals("DUOS-000001", message.getEntityReferenceId());
  }

  @Test
  void testApproveDataset_DenyDataset_WithNoDACEmail() throws Exception {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    User user = new User();
    user.setUserId(1);
    user.setEmail("asdf@gmail.com");
    user.setDisplayName("John Doe");
    Boolean payloadBool = false;
    Dataset updatedDataset = new Dataset();
    updatedDataset.setDatasetId(1);
    updatedDataset.setDacApproval(payloadBool);

    when(datasetDAO.findDatasetWithoutFSOInformation(dataset.getDatasetId()))
        .thenReturn(updatedDataset);
    dataset.setAlias(1);
    dataset.setDacId(3);
    Dac dac = new Dac();
    dac.setName("DAC NAME");
    when(dacDAO.findById(3)).thenReturn(dac);
    when(datasetServiceDAO.updateDatasetApproval(1, 3, false, 1))
        .thenReturn(new ApprovalUpdate(null, List.of(1)));

    Dataset returnedDataset = datasetService.approveDataset(dataset, user, payloadBool);
    assertEquals(dataset.getDatasetId(), returnedDataset.getDatasetId());
    assertFalse(returnedDataset.getDacApproval());

    // do not send denied email
    verify(emailService, never()).sendMessage(any(DatasetDeniedMessage.class), any());
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 500})
  void testDeleteDataset(int status) throws Exception {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(status);
    when(elasticSearchService.deleteIndex(any(), any())).thenReturn(response);

    datasetService.deleteDataset(dataset.getDatasetId(), mockUser.getUserId());
    verify(datasetServiceDAO).deleteDataset(dataset, mockUser.getUserId());
  }

  @Test
  void testDeleteDatasetRemovesTheIndexDocumentAfterTheRows() throws Exception {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    when(datasetDAO.findDatasetById(1)).thenReturn(dataset);
    when(elasticSearchService.deleteIndex(any(), any())).thenThrow(new IOException("down"));

    assertDoesNotThrow(() -> datasetService.deleteDataset(1, mockUser.getUserId()));

    InOrder order = inOrder(datasetServiceDAO, elasticSearchService);
    order.verify(datasetServiceDAO).deleteDataset(dataset, mockUser.getUserId());
    order.verify(elasticSearchService).deleteIndex(1, mockUser.getUserId());
  }

  @Test
  void testPublishDatasetChangesTheLibraryBeforeTheIndex() throws Exception {
    Response response = mock(Response.class);
    when(elasticSearchService.indexDataset(1)).thenReturn(response);

    assertEquals(response, datasetService.publishDataset(1, mockUser.getUserId()));

    InOrder order = inOrder(datasetServiceDAO, elasticSearchService);
    order.verify(datasetServiceDAO).publishInLibrary(1, mockUser.getUserId());
    order.verify(elasticSearchService).indexDataset(1);
  }

  @Test
  void testPublishDatasetSendsNothingToTheIndexWhenTheLibraryFails() {
    Integer userId = mockUser.getUserId();
    doThrow(new ConsentConflictException("changed"))
        .when(datasetServiceDAO)
        .publishInLibrary(1, userId);

    assertThrows(ConsentConflictException.class, () -> datasetService.publishDataset(1, userId));

    verifyNoInteractions(elasticSearchService);
  }

  @Test
  void testRemoveDatasetChangesTheLibraryBeforeTheIndex() throws Exception {
    Response response = mock(Response.class);
    when(elasticSearchService.deleteIndex(1, mockUser.getUserId())).thenReturn(response);

    assertEquals(response, datasetService.removeDataset(1, mockUser.getUserId()));

    InOrder order = inOrder(datasetServiceDAO, elasticSearchService);
    order.verify(datasetServiceDAO).removeFromLibrary(1, mockUser.getUserId());
    order.verify(elasticSearchService).deleteIndex(1, mockUser.getUserId());
  }

  @Test
  void testRemoveDatasetKeepsTheIndexDocumentWhenTheLibraryFails() {
    Integer userId = mockUser.getUserId();
    doThrow(new ConsentConflictException("changed"))
        .when(datasetServiceDAO)
        .removeFromLibrary(1, userId);

    assertThrows(ConsentConflictException.class, () -> datasetService.removeDataset(1, userId));

    verifyNoInteractions(elasticSearchService);
  }

  private static Dataset deletableDataset(int datasetId, boolean deletable) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(datasetId);
    dataset.setDeletable(deletable);
    return dataset;
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 500})
  void testDeleteStudy(int status) throws Exception {
    Study study = new Study();
    study.setStudyId(1);
    study.addDatasetIds(Set.of(1));
    List<Dataset> datasets = List.of(deletableDataset(1, true));
    when(datasetDAO.findDatasetsByIdList(study.getDatasetIds())).thenReturn(datasets);
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(status);
    when(elasticSearchService.deleteIndex(any(), any())).thenReturn(response);

    // An unsuccessful index response is logged and the delete goes ahead.
    assertDoesNotThrow(() -> datasetService.deleteStudy(study, mockUser));
    verify(datasetServiceDAO).deleteStudy(study, datasets, mockUser);
  }

  @Test
  void testDeleteStudyIndexConnectionFailureStillDeletesTheRows() throws Exception {
    Study study = new Study();
    study.setStudyId(1);
    study.addDatasetIds(Set.of(1));
    List<Dataset> datasets = List.of(deletableDataset(1, true));
    when(datasetDAO.findDatasetsByIdList(study.getDatasetIds())).thenReturn(datasets);
    when(elasticSearchService.deleteIndex(any(), any())).thenThrow(new IOException("down"));

    assertDoesNotThrow(() -> datasetService.deleteStudy(study, mockUser));
    verify(datasetServiceDAO).deleteStudy(study, datasets, mockUser);
  }

  @Test
  void testDeleteStudyFailureKeepsTheIndexDocuments() {
    Study study = new Study();
    study.setStudyId(1);
    study.addDatasetIds(Set.of(1));
    List<Dataset> datasets = List.of(deletableDataset(1, true));
    when(datasetDAO.findDatasetsByIdList(study.getDatasetIds())).thenReturn(datasets);
    doThrow(new DatasetDeletionException(new IllegalStateException("db down")))
        .when(datasetServiceDAO)
        .deleteStudy(study, datasets, mockUser);

    assertThrows(DatasetDeletionException.class, () -> datasetService.deleteStudy(study, mockUser));
    verifyNoInteractions(elasticSearchService);
  }

  @Test
  void testDeleteStudyDeletesEachDatasetFromIndexAfterTheRows() throws Exception {
    Study study = new Study();
    study.setStudyId(1);
    study.addDatasetIds(Set.of(1, 2));
    User user = new User();
    user.setUserId(10);
    List<Dataset> datasets = List.of(deletableDataset(1, true), deletableDataset(2, true));
    when(datasetDAO.findDatasetsByIdList(study.getDatasetIds())).thenReturn(datasets);
    Response response = mock(Response.class);
    when(response.getStatus()).thenReturn(200);
    when(elasticSearchService.deleteIndex(any(), any())).thenReturn(response);

    datasetService.deleteStudy(study, user);

    // The ids come from a HashSet, so the two index deletes may happen in either order.
    verify(elasticSearchService).deleteIndex(1, user.getUserId());
    verify(elasticSearchService).deleteIndex(2, user.getUserId());
    InOrder order = inOrder(datasetServiceDAO, elasticSearchService);
    order.verify(datasetServiceDAO).deleteStudy(study, datasets, user);
    order.verify(elasticSearchService, times(2)).deleteIndex(any(), eq(user.getUserId()));
  }

  /**
   * A study with any dataset in use is rejected before anything is removed: neither its rows nor
   * its search documents are touched.
   */
  @Test
  void testDeleteStudyWithAnInUseDatasetTouchesNothing() {
    Study study = new Study();
    study.setStudyId(1);
    study.addDatasetIds(Set.of(1, 2));
    when(datasetDAO.findDatasetsByIdList(study.getDatasetIds()))
        .thenReturn(List.of(deletableDataset(1, true), deletableDataset(2, false)));

    assertThrows(BadRequestException.class, () -> datasetService.deleteStudy(study, mockUser));

    verify(datasetServiceDAO, never()).deleteStudy(any(), any(), any());
    verifyNoInteractions(elasticSearchService);
  }

  @Test
  void testDeleteStudyWithNoDatasets() throws Exception {
    Study study = new Study();
    study.setStudyId(1);

    datasetService.deleteStudy(study, mockUser);

    verify(datasetDAO, never()).findDatasetsByIdList(any());
    verify(datasetServiceDAO).deleteStudy(study, List.of(), mockUser);
    verifyNoInteractions(elasticSearchService);
  }

  @Test
  void testSyncStudyAssetsReindexesTheStudysDatasets() {
    when(studyDAO.findDatasetIdsByStudyId(7)).thenReturn(List.of(1, 2));
    when(elasticSearchService.reindexIndexedDatasets(Set.of(1, 2)))
        .thenReturn(new Reindex(Set.of(1, 2), Set.of()));

    StudyAssetSync result = datasetService.syncStudyAssets(mockUser, 7);

    assertEquals(StudyAssetSync.synced(7, StudyAssetSync.IndexOutcome.UPDATED), result);
    InOrder order = inOrder(datasetServiceDAO, elasticSearchService);
    order.verify(datasetServiceDAO).syncStudyAssets(7);
    order.verify(elasticSearchService).reindexIndexedDatasets(Set.of(1, 2));
  }

  @Test
  void testSyncStudyAssetsWithIndexingDisabledIsNotSent() {
    when(elasticSearchService.isIndexingDisabled()).thenReturn(true);

    StudyAssetSync result = datasetService.syncStudyAssets(mockUser, 7);

    assertEquals(StudyAssetSync.synced(7, StudyAssetSync.IndexOutcome.NOT_SENT), result);
    verify(elasticSearchService, never()).reindexIndexedDatasets(any());
  }

  @Test
  void testSyncStudyAssetsWithNoIndexedDatasetsIsNotIndexed() {
    when(studyDAO.findDatasetIdsByStudyId(7)).thenReturn(List.of(1));
    when(elasticSearchService.reindexIndexedDatasets(Set.of(1)))
        .thenReturn(new Reindex(Set.of(), Set.of()));

    StudyAssetSync result = datasetService.syncStudyAssets(mockUser, 7);

    assertEquals(StudyAssetSync.synced(7, StudyAssetSync.IndexOutcome.NOT_INDEXED), result);
  }

  @Test
  void testSyncStudyAssetsReportsADatasetTheIndexRejected() {
    when(studyDAO.findDatasetIdsByStudyId(7)).thenReturn(List.of(1, 2));
    when(elasticSearchService.reindexIndexedDatasets(Set.of(1, 2)))
        .thenReturn(new Reindex(Set.of(1, 2), Set.of(2)));

    StudyAssetSync result = datasetService.syncStudyAssets(mockUser, 7);

    assertEquals(StudyAssetSync.synced(7, StudyAssetSync.IndexOutcome.FAILED), result);
  }

  @Test
  void testSyncStudyAssetsKeepsTheSyncWhenTheDatasetLookupFails() {
    when(studyDAO.findDatasetIdsByStudyId(7)).thenThrow(new IllegalStateException("down"));

    StudyAssetSync result = datasetService.syncStudyAssets(mockUser, 7);

    assertEquals(StudyAssetSync.synced(7, StudyAssetSync.IndexOutcome.FAILED), result);
    verify(elasticSearchService, never()).reindexIndexedDatasets(any());
  }

  @Test
  void testSyncStudyAssetsFailureSkipsTheReindex() {
    doThrow(new NotFoundException("Study with ID 7 does not exist."))
        .when(datasetServiceDAO)
        .syncStudyAssets(7);

    assertThrows(NotFoundException.class, () -> datasetService.syncStudyAssets(mockUser, 7));
    verifyNoInteractions(elasticSearchService);
  }

  @Test
  void testSyncAllStudyAssetsReindexesThePageOnceAndReportsEachStudy() throws Exception {
    Instant since = Instant.parse("2026-10-30T18:00:00Z");
    when(studyDAO.findStudyIdsToSync(since, 0, 51)).thenReturn(List.of(1, 2, 3, 4, 5));
    doNothing().when(datasetServiceDAO).syncStudyAssets(1);
    doNothing().when(datasetServiceDAO).syncStudyAssets(4);
    doThrow(new BadRequestException("Biospecimen at index 0: send the sample id in sampleId"))
        .when(datasetServiceDAO)
        .syncStudyAssets(2);
    doThrow(new IllegalStateException("lost connection"))
        .when(datasetServiceDAO)
        .syncStudyAssets(3);
    doThrow(new NotFoundException("Study with ID 5 does not exist."))
        .when(datasetServiceDAO)
        .syncStudyAssets(5);
    when(studyDAO.findDatasetIdsByStudyId(1)).thenReturn(List.of(10));
    when(studyDAO.findDatasetIdsByStudyId(4)).thenReturn(List.of(40, 41));
    when(elasticSearchService.reindexIndexedDatasets(Set.of(10, 40, 41)))
        .thenReturn(new Reindex(Set.of(40, 41), Set.of(41)));

    ByteArrayOutputStream output = new ByteArrayOutputStream();
    datasetService.syncAllStudyAssets(mockUser, since, 0, 50).write(output);

    assertEquals(
        List.of(
            "{\"studyId\":1,\"index\":\"NOT_INDEXED\"}",
            "{\"studyId\":2,\"status\":400,"
                + "\"error\":\"Biospecimen at index 0: send the sample id in sampleId\"}",
            "{\"studyId\":3,\"status\":500,"
                + "\"error\":\"Unexpected error; see the server log\"}",
            "{\"studyId\":4,\"index\":\"FAILED\"}",
            "{\"studyId\":5,\"status\":404," + "\"error\":\"Study with ID 5 does not exist.\"}",
            "{\"synced\":2,\"failed\":2,\"deleted\":1,\"indexFailed\":1}"),
        output.toString(StandardCharsets.UTF_8).lines().toList());
    verify(elasticSearchService, times(1)).reindexIndexedDatasets(any());
    verify(studyDAO, never()).findDatasetIdsByStudyId(2);
  }

  @Test
  void testSyncAllStudyAssetsKeepsSyncingAfterTheClientDisconnects() throws Exception {
    when(studyDAO.findStudyIdsToSync(null, 0, 51)).thenReturn(List.of(1, 2));
    when(studyDAO.findDatasetIdsByStudyId(any())).thenReturn(List.of());
    when(elasticSearchService.reindexIndexedDatasets(Set.of()))
        .thenReturn(new Reindex(Set.of(), Set.of()));
    OutputStream disconnected = mock(OutputStream.class);
    doThrow(new IOException("broken pipe")).when(disconnected).write(any(byte[].class));

    datasetService.syncAllStudyAssets(mockUser, null, 0, 50).write(disconnected);

    verify(datasetServiceDAO).syncStudyAssets(1);
    verify(datasetServiceDAO).syncStudyAssets(2);
    verify(disconnected, times(1)).write(any(byte[].class));
  }

  @Test
  void testSyncAllStudyAssetsStopsAtTheLimitAndNamesWhereToContinue() throws Exception {
    when(studyDAO.findStudyIdsToSync(null, 10, 3)).thenReturn(List.of(11, 12, 13));
    when(studyDAO.findDatasetIdsByStudyId(any())).thenReturn(List.of());
    when(elasticSearchService.reindexIndexedDatasets(Set.of()))
        .thenReturn(new Reindex(Set.of(), Set.of()));

    ByteArrayOutputStream output = new ByteArrayOutputStream();
    datasetService.syncAllStudyAssets(mockUser, null, 10, 2).write(output);

    assertEquals(
        "{\"synced\":2,\"failed\":0,\"deleted\":0,\"indexFailed\":0,\"nextAfterStudyId\":12}",
        output.toString(StandardCharsets.UTF_8).lines().toList().getLast());
    verify(datasetServiceDAO, never()).syncStudyAssets(13);
  }

  @Test
  void testFindStudyDatasetsNoDatasetIdsSkipsTheLookup() {
    Study study = new Study();
    study.setStudyId(1);

    assertEquals(List.of(), datasetService.findStudyDatasets(mockUser, study));
    verify(datasetDAO, never()).findDatasetsByIdList(any());
  }

  private static Dataset datasetInStudy(int datasetId, Integer studyId, int createUserId) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(datasetId);
    dataset.setStudyId(studyId);
    dataset.setCreateUserId(createUserId);
    return dataset;
  }

  private static Study privateStudy(int studyId, int createUserId, Set<Integer> datasetIds) {
    Study study = new Study();
    study.setStudyId(studyId);
    study.setCreateUserId(createUserId);
    study.setPublicVisibility(false);
    study.addDatasetIds(datasetIds);
    return study;
  }

  /**
   * A custodian of a private study reads every dataset in it, including ones they did not create,
   * and the study already loaded decides it: none of the datasets reads the study again.
   */
  @Test
  void testFindStudyDatasetsCustodianReadsEveryDatasetWithoutRereadingTheStudy() {
    User custodian = new User();
    custodian.setUserId(7);
    custodian.setEmail("custodian@example.org");
    Study study = privateStudy(1, 99, Set.of(10, 11));
    StudyProperty custodians = new StudyProperty();
    custodians.setKey(dataCustodianEmail);
    custodians.setType(PropertyType.Json);
    custodians.setValue(GsonUtil.getInstance().toJson(List.of(custodian.getEmail())));
    study.addProperty(custodians);
    List<Dataset> datasets = List.of(datasetInStudy(10, 1, 99), datasetInStudy(11, 1, 98));
    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(datasets);

    assertEquals(datasets, datasetService.findStudyDatasets(custodian, study));
    verify(studyDAO, never()).findStudyDetailsById(any());
  }

  /** Anyone reads every dataset of a published study, whoever created them. */
  @Test
  void testFindStudyDatasetsPublicStudyIsReadableByAnyone() {
    User viewer = new User();
    viewer.setUserId(7);
    Study study = privateStudy(1, 99, Set.of(10, 11));
    study.setPublicVisibility(true);
    List<Dataset> datasets = List.of(datasetInStudy(10, 1, 99), datasetInStudy(11, 1, 98));
    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(datasets);

    assertEquals(datasets, datasetService.findStudyDatasets(viewer, study));
    verify(studyDAO, never()).findStudyDetailsById(any());
  }

  /**
   * When the caller may not read the study, each dataset is decided on its own, through the same
   * study lookup a single dataset read uses: the caller keeps the dataset they created and loses
   * the rest.
   */
  @Test
  void testFindStudyDatasetsUnreadableStudyKeepsOnlyTheCallersOwnDatasets() {
    User user = new User();
    user.setUserId(7);
    Study study = privateStudy(1, 99, Set.of(10, 11));
    Dataset own = datasetInStudy(10, 1, user.getUserId());
    Dataset others = datasetInStudy(11, 1, 98);
    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(List.of(own, others));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(privateStudy(1, 99, Set.of()));

    assertEquals(List.of(own), datasetService.findStudyDatasets(user, study));
    ArgumentCaptor<List<Integer>> ids = ArgumentCaptor.captor();
    verify(datasetDAO).findDatasetsByIdList(ids.capture());
    assertEquals(Set.of(10, 11), Set.copyOf(ids.getValue()));
  }

  /**
   * A dataset that moved to another study after the ids were read is no longer one of this study's
   * datasets. It is left out even when the caller could read it, here because they created it, and
   * without looking up the study it moved to.
   */
  @Test
  void testFindStudyDatasetsLeavesOutADatasetThatMovedEvenIfReadable() {
    User viewer = new User();
    viewer.setUserId(7);
    Study study = privateStudy(1, 99, Set.of(10, 11));
    study.setPublicVisibility(true);
    Dataset stays = datasetInStudy(10, 1, 99);
    Dataset moved = datasetInStudy(11, 2, viewer.getUserId());
    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(List.of(stays, moved));

    assertEquals(List.of(stays), datasetService.findStudyDatasets(viewer, study));
    verify(studyDAO, never()).findStudyDetailsById(any());
  }

  /** A Researcher may request a dataset of a public study, but not one of a hidden study. */
  @Test
  void testFindDatasetIdsNotRequestableHidesNonPublicStudiesFromAResearcher() {
    User researcher = new User();
    researcher.setUserId(7);
    researcher.setResearcherRole();
    Study hidden = privateStudy(1, 99, Set.of(10));
    Study shown = privateStudy(2, 99, Set.of(11));
    shown.setPublicVisibility(true);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10, 11)))
        .thenReturn(List.of(datasetInStudy(10, 1, 99), datasetInStudy(11, 2, 99)));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(hidden);
    when(studyDAO.findStudyDetailsById(2)).thenReturn(shown);

    assertEquals(
        Set.of(10), datasetService.findDatasetIdsNotRequestable(researcher, List.of(10, 11)));
  }

  /** A study visibility of null is unset, not public, as in the Data Library. */
  @Test
  void testFindDatasetIdsNotRequestableTreatsUnsetVisibilityAsHidden() {
    User researcher = new User();
    researcher.setUserId(7);
    Study unset = privateStudy(1, 99, Set.of(10));
    unset.setPublicVisibility(null);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10)))
        .thenReturn(List.of(datasetInStudy(10, 1, 99)));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(unset);

    assertEquals(Set.of(10), datasetService.findDatasetIdsNotRequestable(researcher, List.of(10)));
  }

  /** The creator of a dataset in a hidden study may request it, as they may read it. */
  @Test
  void testFindDatasetIdsNotRequestableLetsTheCreatorRequestTheirDataset() {
    User creator = new User();
    creator.setUserId(7);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10)))
        .thenReturn(List.of(datasetInStudy(10, 1, creator.getUserId())));

    assertEquals(Set.of(), datasetService.findDatasetIdsNotRequestable(creator, List.of(10)));
    verify(studyDAO, never()).findStudyDetailsById(any());
  }

  /** A data custodian of a hidden study may request its datasets. */
  @Test
  void testFindDatasetIdsNotRequestableLetsACustodianRequestTheStudysDatasets() {
    User custodian = new User();
    custodian.setUserId(7);
    custodian.setEmail("custodian@example.org");
    Study study = privateStudy(1, 99, Set.of(10));
    StudyProperty custodians = new StudyProperty();
    custodians.setKey(dataCustodianEmail);
    custodians.setType(PropertyType.Json);
    custodians.setValue(GsonUtil.getInstance().toJson(List.of(custodian.getEmail())));
    study.addProperty(custodians);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10)))
        .thenReturn(List.of(datasetInStudy(10, 1, 98)));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(study);

    assertEquals(Set.of(), datasetService.findDatasetIdsNotRequestable(custodian, List.of(10)));
  }

  /**
   * The roles that see each study in the Data Library may request a dataset of a hidden study. An
   * id with no dataset is still not requestable.
   */
  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"ADMIN", "CHAIRPERSON", "DATASUBMITTER", "SIGNINGOFFICIAL"})
  void testFindDatasetIdsNotRequestableLetsLibraryRolesRequestHiddenDatasets(UserRoles role) {
    User user = new User();
    user.setUserId(7);
    user.addRole(new UserRole(role.getRoleId(), role.getRoleName()));
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10, 404)))
        .thenReturn(List.of(datasetInStudy(10, 1, 99)));

    assertEquals(Set.of(404), datasetService.findDatasetIdsNotRequestable(user, List.of(10, 404)));
    verify(studyDAO, never()).findStudyDetailsById(any());
  }

  /** A DAC Member sees the library as a Researcher does, so the role alone grants nothing. */
  @Test
  void testFindDatasetIdsNotRequestableGivesADacMemberNoLibraryGrant() {
    User member = new User();
    member.setUserId(7);
    member.addRole(new UserRole(UserRoles.MEMBER.getRoleId(), UserRoles.MEMBER.getRoleName()));
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10)))
        .thenReturn(List.of(datasetInStudy(10, 1, 99)));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(privateStudy(1, 99, Set.of(10)));

    assertEquals(Set.of(10), datasetService.findDatasetIdsNotRequestable(member, List.of(10)));
  }

  @Test
  void testFindDatasetIdsNotRequestableReportsAMissingDataset() {
    User researcher = new User();
    researcher.setUserId(7);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(404))).thenReturn(List.of());

    assertEquals(
        Set.of(404), datasetService.findDatasetIdsNotRequestable(researcher, List.of(404)));
  }

  /** Two datasets of one hidden study read the study once. */
  @Test
  void testFindDatasetIdsNotRequestableReadsEachStudyOnce() {
    User researcher = new User();
    researcher.setUserId(7);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10, 11)))
        .thenReturn(List.of(datasetInStudy(10, 1, 99), datasetInStudy(11, 1, 98)));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(privateStudy(1, 99, Set.of(10, 11)));

    assertEquals(
        Set.of(10, 11), datasetService.findDatasetIdsNotRequestable(researcher, List.of(10, 11)));
    verify(studyDAO, times(1)).findStudyDetailsById(1);
  }

  /** A null id names no dataset: it is not requestable, and it does not reach the query. */
  @Test
  void testFindDatasetIdsNotRequestableReportsANullId() {
    User researcher = new User();
    researcher.setUserId(7);
    Study shown = privateStudy(1, 99, Set.of(10));
    shown.setPublicVisibility(true);
    when(datasetDAO.findDatasetsByIdListWithoutFiles(Set.of(10)))
        .thenReturn(List.of(datasetInStudy(10, 1, 99)));
    when(studyDAO.findStudyDetailsById(1)).thenReturn(shown);
    List<Integer> ids = new ArrayList<>();
    ids.add(null);
    ids.add(10);

    Set<Integer> expected = new HashSet<>();
    expected.add(null);
    assertEquals(expected, datasetService.findDatasetIdsNotRequestable(researcher, ids));
  }

  @Test
  void testFindDatasetIdsNotRequestableWithOnlyANullIdReadsNothing() {
    List<Integer> ids = new ArrayList<>();
    ids.add(null);

    assertEquals(1, datasetService.findDatasetIdsNotRequestable(new User(), ids).size());
    verifyNoInteractions(datasetDAO);
  }

  @Test
  void testFindDatasetIdsNotRequestableWithNoIdsReadsNothing() {
    assertEquals(Set.of(), datasetService.findDatasetIdsNotRequestable(new User(), List.of()));
    verifyNoInteractions(datasetDAO);
  }

  @Test
  void testGetApprovedDatasets() {
    User user =
        new User(1, "test@domain.com", "Test User", new Date(), List.of(UserRoles.Researcher()));
    ApprovedDataset example =
        new ApprovedDataset(
            1,
            "sampleDarId",
            "sampleName",
            "sampleDac",
            Timestamp.from(
                Instant.ofEpochMilli(
                    Instant.now().toEpochMilli() + DataAccessRequest.EXPIRATION_DURATION_MILLIS)));
    when(datasetDAO.getApprovedDatasets(anyInt())).thenReturn(List.of(example));
    assertEquals(1, datasetService.getApprovedDatasets(user).size());
    assertTrue(datasetService.getApprovedDatasets(user).getFirst().isApprovedDatasetEqual(example));
  }

  @Test
  void testEnforceDAARestrictions() {
    final User user =
        new User(1, "test@domain.com", "Test User", new Date(), List.of(UserRoles.Researcher()));
    when(daaDAO.findDaaDatasetIdsByUserId(any())).thenReturn(List.of(1, 2, 3));

    assertDoesNotThrow(() -> datasetService.enforceDAARestrictions(user, List.of(1)));
    assertDoesNotThrow(() -> datasetService.enforceDAARestrictions(user, List.of(1, 2)));
    assertDoesNotThrow(() -> datasetService.enforceDAARestrictions(user, List.of(1, 2, 3)));
    List<Integer> firstExpectedList = List.of(1, 2, 3, 4);
    assertThrows(
        BadRequestException.class,
        () -> datasetService.enforceDAARestrictions(user, firstExpectedList));
    List<Integer> secondExpectedList = List.of(2, 3, 4, 5);
    assertThrows(
        BadRequestException.class,
        () -> datasetService.enforceDAARestrictions(user, secondExpectedList));
  }

  @Test
  void testFindAllDatasetStudySummaries() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, user.getUserId() + 1, "Dataset Name", "DUOS-123", 1, "Study Name", 1000, true);
    when(datasetDAO.findAllDatasetStudySummaries()).thenReturn(List.of(summary));

    List<DatasetStudySummary> authorizedSummaries =
        datasetService.findAllDatasetStudySummaries(user);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_Admin_PV_False() {
    User admin = getAdmin();
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, admin.getUserId() + 1, "Dataset Name", "DUOS-123", 1, "Study Name", 1000, false);
    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), admin);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_Admin_PV_True() {
    User admin = getAdmin();
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, admin.getUserId() + 1, "Dataset Name", "DUOS-123", 1, "Study Name", 1000, true);
    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), admin);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_User_HiddenStudy() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, user.getUserId() + 1, "Dataset Name", "DUOS-123", 1, "Study Name", 1000, false);
    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), user);
    assertEquals(0, authorizedSummaries.size());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_User_PV_True() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, user.getUserId() + 1, "Dataset Name", "DUOS-123", 1, "Study Name", 1000, true);
    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), user);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_User_Created_Dataset_PV_False() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, user.getUserId(), "Dataset Name", "DUOS-123", 1, "Study Name", 1000, false);
    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), user);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_User_StudyCreator() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1,
            user.getUserId() + 1,
            "Dataset Name",
            "DUOS-123",
            1,
            "Study Name",
            user.getUserId(),
            false);
    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), user);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_User_IS_StudyCustodian() {
    Gson gson = GsonUtil.getInstance();
    User custodian = new User();
    custodian.setUserId(1);
    custodian.setEmail("alice@custodiansRus.org");
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(custodian.getUserId() + 1);
    study.setPublicVisibility(false);
    StudyProperty prop = new StudyProperty();
    prop.setKey(DatasetRegistrationSchemaV1Builder.dataCustodianEmail);
    prop.setType(PropertyType.Json);
    prop.setValue(gson.toJson(List.of(custodian.getEmail())));
    study.addProperties(prop);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1,
            custodian.getUserId() + 1,
            "Dataset Name",
            "DUOS-123",
            study.getStudyId(),
            "Study Name",
            study.getCreateUserId(),
            false);
    when(studyDAO.findStudyDetailsById(summary.study_id())).thenReturn(study);

    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), custodian);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_User_NOT_StudyCustodian() {
    Gson gson = GsonUtil.getInstance();
    User custodian = new User();
    custodian.setUserId(1);
    custodian.setEmail("alice@custodiansRus.org");
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(custodian.getUserId() + 1);
    study.setPublicVisibility(false);
    StudyProperty prop = new StudyProperty();
    prop.setKey(DatasetRegistrationSchemaV1Builder.dataCustodianEmail);
    prop.setType(PropertyType.Json);
    prop.setValue(gson.toJson(List.of("jane@custodiansRus.org")));
    study.addProperties(prop);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1,
            custodian.getUserId() + 1,
            "Dataset Name",
            "DUOS-123",
            study.getStudyId(),
            "Study Name",
            study.getCreateUserId(),
            false);
    when(studyDAO.findStudyDetailsById(summary.study_id())).thenReturn(study);

    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), custodian);
    assertEquals(0, authorizedSummaries.size());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_StudyFetchedOncePerStudyId() {
    User user = new User();
    user.setUserId(1);
    Study study = new Study();
    study.setStudyId(10);
    study.setCreateUserId(user.getUserId() + 1);
    study.setPublicVisibility(false);
    DatasetStudySummary summary1 =
        new DatasetStudySummary(
            1,
            user.getUserId() + 1,
            "Dataset 1",
            "DUOS-123",
            study.getStudyId(),
            "Study Name",
            study.getCreateUserId(),
            false);
    DatasetStudySummary summary2 =
        new DatasetStudySummary(
            2,
            user.getUserId() + 1,
            "Dataset 2",
            "DUOS-124",
            study.getStudyId(),
            "Study Name",
            study.getCreateUserId(),
            false);
    when(studyDAO.findStudyDetailsById(study.getStudyId())).thenReturn(study);

    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary1, summary2), user);

    assertEquals(0, authorizedSummaries.size());
    // Both summaries reference the same study, so it is only looked up once
    verify(studyDAO, times(1)).findStudyDetailsById(study.getStudyId());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_StudyLookupReturnsNull() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, user.getUserId() + 1, "Dataset Name", "DUOS-123", 10, "Study Name", 1000, false);
    when(studyDAO.findStudyDetailsById(summary.study_id())).thenReturn(null);

    List<DatasetStudySummary> authorizedSummaries =
        datasetService.verifyPublicVisibilityAccess(List.of(summary), user);

    assertEquals(0, authorizedSummaries.size());
  }

  @Test
  void testVerifyPublicVisibilitySummaries_Study_DoesntExist() {
    User user = new User();
    user.setUserId(1);
    DatasetStudySummary summary =
        new DatasetStudySummary(
            1, user.getUserId() + 1, "Dataset Name", "DUOS-123", null, null, null, null);
    when(datasetDAO.findAllDatasetStudySummaries()).thenReturn(List.of(summary));

    List<DatasetStudySummary> authorizedSummaries =
        datasetService.findAllDatasetStudySummaries(user);
    assertEquals(1, authorizedSummaries.size());
    assertEquals(summary, authorizedSummaries.getFirst());
  }

  @Test
  void testVerifyPublicVisibilityAccess_Admin() {
    User admin = getAdmin();
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(2);
    User studyCreator = new User();
    studyCreator.setUserId(3);
    studyCreator.setEmail("sCreator#email.com");
    Study study = new Study();
    study.setStudyId(studyCreator.getUserId());
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    study.setPublicVisibility(Boolean.FALSE);
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    Dataset verfiedDataset = datasetService.verifyPublicVisibilityAccess(dataset, admin);
    assertEquals(dataset.getDatasetId(), verfiedDataset.getDatasetId());
  }

  private static User getAdmin() {
    User admin = new User();
    admin.setUserId(1);
    admin.setEmail("admin@email.com");
    // Without the admin role this test condition would fail.
    admin.setAdminRole();
    return admin;
  }

  @Test
  void testVerifyPublicVisibilityAccess_NoStudy() {
    User datasetCreator = new User();
    datasetCreator.setUserId(1);
    datasetCreator.setEmail("dsCreator@email.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(datasetCreator.getUserId());

    Dataset verfiedDataset = datasetService.verifyPublicVisibilityAccess(dataset, datasetCreator);
    assertEquals(dataset.getDatasetId(), verfiedDataset.getDatasetId());
  }

  @Test
  void testVerifyPublicVisibilityAccess_VisibleTrue() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");

    User datasetCreator = new User();
    datasetCreator.setUserId(2);
    datasetCreator.setEmail("dsCreator@email.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(datasetCreator.getUserId());
    User studyCreator = new User();
    studyCreator.setUserId(3);
    studyCreator.setEmail("sCreator#email.com");
    Study study = new Study();
    study.setStudyId(studyCreator.getUserId());
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    study.setPublicVisibility(Boolean.TRUE);
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    Dataset verfiedDataset = datasetService.verifyPublicVisibilityAccess(dataset, user);
    assertEquals(dataset.getDatasetId(), verfiedDataset.getDatasetId());
  }

  @Test
  void testVerifyPublicVisibilityAccess_VisibleNull() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");

    User datasetCreator = new User();
    datasetCreator.setUserId(2);
    datasetCreator.setEmail("dsCreator@email.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(datasetCreator.getUserId());
    User studyCreator = new User();
    studyCreator.setUserId(3);
    studyCreator.setEmail("sCreator#email.com");
    Study study = new Study();
    study.setStudyId(studyCreator.getUserId());
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    // An unset public_visibility is no longer treated as published: the caller is neither the
    // dataset's creator nor the study's, so the dataset is withheld. It previously came back,
    // which is what let a null-visibility study stay readable here while the study endpoints
    // returned 404 for it.
    assertNull(datasetService.verifyPublicVisibilityAccess(dataset, user));
  }

  @Test
  void testVerifyPublicVisibilityAccess_VisibleFalse() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");

    User datasetCreator = new User();
    datasetCreator.setUserId(2);
    datasetCreator.setEmail("dsCreator@email.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(datasetCreator.getUserId());
    User studyCreator = new User();
    studyCreator.setUserId(3);
    studyCreator.setEmail("sCreator@email.com");
    Study study = new Study();
    study.setStudyId(studyCreator.getUserId());
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    study.setPublicVisibility(Boolean.FALSE);
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    Dataset verfiedDataset = datasetService.verifyPublicVisibilityAccess(dataset, user);
    assertNull(verfiedDataset);
  }

  @Test
  void testVerifyPublicVisibilityAccess_FetchesStudyDetailsWithoutAttaching() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(2);
    dataset.setStudyId(10);
    Study study = new Study();
    study.setStudyId(dataset.getStudyId());
    study.setCreateUserId(3);
    study.setPublicVisibility(Boolean.TRUE);
    when(studyDAO.findStudyDetailsById(dataset.getStudyId())).thenReturn(study);

    Dataset verifiedDataset = datasetService.verifyPublicVisibilityAccess(dataset, user);

    assertEquals(dataset.getDatasetId(), verifiedDataset.getDatasetId());
    // The study is fetched only for the visibility check, not attached to the response
    assertNull(verifiedDataset.getStudy());
  }

  @Test
  void testVerifyPublicVisibilityAccess_FetchedStudyNotVisible() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@email.com");
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(2);
    dataset.setStudyId(10);
    Study study = new Study();
    study.setStudyId(dataset.getStudyId());
    study.setCreateUserId(3);
    study.setPublicVisibility(Boolean.FALSE);
    when(studyDAO.findStudyDetailsById(dataset.getStudyId())).thenReturn(study);

    assertNull(datasetService.verifyPublicVisibilityAccess(dataset, user));
  }

  @Test
  void testVerifyPublicVisibilityAccess_DatasetCreatorWithHiddenStudy() {
    User datasetCreator = new User();
    datasetCreator.setUserId(1);
    datasetCreator.setEmail("dsCreator@email.com");
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(datasetCreator.getUserId());
    dataset.setStudyId(10);
    Study study = new Study();
    study.setStudyId(dataset.getStudyId());
    study.setCreateUserId(datasetCreator.getUserId() + 1);
    study.setPublicVisibility(Boolean.FALSE);

    Dataset verifiedDataset = datasetService.verifyPublicVisibilityAccess(dataset, datasetCreator);

    assertEquals(dataset.getDatasetId(), verifiedDataset.getDatasetId());
    // The creator is recognized before the study is consulted, so the hidden study is never read.
    // Same answer as before, one query fewer.
    verify(studyDAO, never()).findStudyDetailsById(dataset.getStudyId());
  }

  // verifyStudyVisibilityAccess is the single read-access gate shared by StudyResource and the
  // study asset, comment, and metrics endpoints.
  @Test
  void testVerifyStudyVisibilityAccess_PublicStudyIsReadableByAnyone() {
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(1);
    study.setPublicVisibility(true);
    User generalUser = new User();
    generalUser.setUserId(2);
    generalUser.setEmail("general@email.com");

    assertEquals(study, datasetService.verifyStudyVisibilityAccess(study, generalUser));
  }

  @Test
  void testVerifyStudyVisibilityAccess_PrivateStudyIsHiddenFromOtherUsers() {
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(1);
    study.setCreateUserEmail("creator@email.com");
    study.setPublicVisibility(false);
    User generalUser = new User();
    generalUser.setUserId(2);
    generalUser.setEmail("general@email.com");

    assertThrows(
        NotFoundException.class,
        () -> datasetService.verifyStudyVisibilityAccess(study, generalUser));
  }

  @Test
  void testVerifyStudyVisibilityAccess_PrivateStudyIsReadableByCreatorAndAdmin() {
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(1);
    study.setCreateUserEmail("creator@email.com");
    study.setPublicVisibility(false);
    User creator = new User();
    creator.setUserId(1);
    creator.setEmail("creator@email.com");
    User admin = new User();
    admin.setUserId(3);
    admin.setEmail("admin@email.com");
    admin.setAdminRole();

    assertEquals(study, datasetService.verifyStudyVisibilityAccess(study, creator));
    assertEquals(study, datasetService.verifyStudyVisibilityAccess(study, admin));
  }

  // The public_visibility column is nullable; a null reads as "not public".
  @Test
  void testVerifyStudyVisibilityAccess_NullVisibilityIsNotPublic() {
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(1);
    study.setCreateUserEmail("creator@email.com");
    study.setPublicVisibility(null);
    User generalUser = new User();
    generalUser.setUserId(2);
    generalUser.setEmail("general@email.com");
    User creator = new User();
    creator.setUserId(1);
    creator.setEmail("creator@email.com");

    assertThrows(
        NotFoundException.class,
        () -> datasetService.verifyStudyVisibilityAccess(study, generalUser));
    assertEquals(study, datasetService.verifyStudyVisibilityAccess(study, creator));
  }

  @Test
  void testVerifyStudyVisibilityAccess_NullStudyIsNotFound() {
    User generalUser = new User();
    generalUser.setUserId(2);

    assertThrows(
        NotFoundException.class,
        () -> datasetService.verifyStudyVisibilityAccess(null, generalUser));
  }

  @Test
  void testIsCreatorOrCustodian_DatasetCreator() {
    User datasetCreator = new User();
    datasetCreator.setUserId(1);
    datasetCreator.setEmail("dsCreator@email.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(datasetCreator.getUserId());
    User studyCreator = new User();
    studyCreator.setUserId(2);
    studyCreator.setEmail("sCreator#email.com");
    Study study = new Study();
    study.setStudyId(studyCreator.getUserId());
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    boolean isCreateUser = datasetService.isCreatorOrCustodian(datasetCreator, dataset);
    assertTrue(isCreateUser);
  }

  @Test
  void testIsCreatorOrCustodian_StudyCreator() {
    User datasetCreator = new User();
    datasetCreator.setUserId(1);
    datasetCreator.setEmail("test@email.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(datasetCreator.getUserId());
    User studyCreator = new User();
    studyCreator.setUserId(2);
    studyCreator.setEmail("sCreator#email.com");
    Study study = new Study();
    study.setStudyId(studyCreator.getUserId());
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    boolean isCreateUser = datasetService.isCreatorOrCustodian(studyCreator, dataset);
    assertTrue(isCreateUser);
  }

  @Test
  void testIsCreatorOrCustodian_Custodian() {
    Gson gson = GsonUtil.getInstance();
    User studyCreator = new User();
    studyCreator.setUserId(1);
    studyCreator.setEmail("test@email.com");
    User custodian = new User();
    custodian.setUserId(2);
    custodian.setEmail("custodian@test.com");
    Dataset dataset = new Dataset();
    dataset.setCreateUserId(studyCreator.getUserId());
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserEmail(studyCreator.getEmail());
    study.setCreateUserId(studyCreator.getUserId());
    StudyProperty prop = new StudyProperty();
    prop.setKey(DatasetRegistrationSchemaV1Builder.dataCustodianEmail);
    prop.setType(PropertyType.Json);
    prop.setValue(gson.toJson(List.of(custodian.getEmail())));
    study.addProperties(prop);
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());

    boolean isCustodian = datasetService.isCreatorOrCustodian(custodian, dataset);
    assertTrue(isCustodian);
  }

  @Test
  void testIsAuthorizedToListUsers() {
    when(datasetAuthorizationReaderDAO.findAuthorizedReadersByDatasetIdAndUserId(
            anyLong(), anyLong()))
        .thenReturn(new DatasetAuthorizationReader(1, 1, 1, 1, Timestamp.from(Instant.now())));
    assertTrue(datasetService.isAuthorizedToListUsers(1, 1));
  }

  @Test
  void testIsAuthorizedToListUsersNotFound() {
    when(datasetAuthorizationReaderDAO.findAuthorizedReadersByDatasetIdAndUserId(
            anyLong(), anyLong()))
        .thenReturn(null);
    assertFalse(datasetService.isAuthorizedToListUsers(1, 1));
  }

  @Test
  void testAddAuthorizedReader() {
    DatasetAuthorizationReader dauthr =
        new DatasetAuthorizationReader(1, 1, 1, 1, Timestamp.from(Instant.now()));
    when(datasetAuthorizationReaderDAO.addAuthorizedReaderToDataset(
            anyLong(), anyLong(), anyLong()))
        .thenReturn(dauthr.id());
    when(datasetAuthorizationReaderDAO.findAuthorizedReaderByRecordId(anyLong()))
        .thenReturn(dauthr);
    DatasetAuthorizationReader response = datasetService.addAuthorizedReader(1, 1, 1);
    assertNotNull(response);
    assertEquals(dauthr, response);
  }

  @Test
  void testRemoveAuthorizedAccessReader() {
    doNothing().when(datasetAuthorizationReaderDAO).deleteByDatasetAndUserId(anyLong(), anyLong());
    assertDoesNotThrow(() -> datasetAuthorizationReaderDAO.deleteByDatasetAndUserId(1, 1));
  }

  @Test
  void testPatchStudy() {
    Study study = new Study();
    study.setStudyId(1);
    study.setName("Study Name");
    User user = new User();
    user.setUserId(1);
    StudyPatch patch =
        new StudyPatch(
            "New Study Name",
            StudyType.OBSERVATIONAL,
            "New Description",
            null,
            "New Phenotype",
            "New Species",
            "New PI",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            true,
            null,
            null);
    when(datasetServiceDAO.patchStudy(study, user, patch)).thenReturn(study);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    assertDoesNotThrow(() -> datasetService.patchStudy(study.getStudyId(), user, patch));
  }

  @Test
  void testUpdateStudyCustodiansWritesInOneTransactionThenSyncsTheIndex() {
    Study study = new Study();
    study.setStudyId(1);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(2);
    User user = new User();
    user.setEmail("admin@example.com");
    when(studyDAO.findStudyById(1)).thenReturn(study);
    when(datasetServiceDAO.updateStudyCustodians(1, "[\"custodian@example.com\"]"))
        .thenReturn(Set.of(2));
    when(datasetDAO.findDatasetsByIdList(Set.of(2))).thenReturn(List.of(dataset));

    datasetService.updateStudyCustodians(user, 1, "[\"custodian@example.com\"]");

    InOrder order = inOrder(datasetServiceDAO, elasticSearchService);
    order.verify(datasetServiceDAO).updateStudyCustodians(1, "[\"custodian@example.com\"]");
    order.verify(elasticSearchService).synchronizeDatasetInESIndex(dataset, false);
    verify(studyDAO, never()).updateStudyProperty(any(), any(), any(), any());
    verify(studyDAO, never()).insertStudyProperty(any(), any(), any(), any());
  }

  @Test
  void testUpdateStudyCustodiansNotFound() {
    User user = new User();
    when(studyDAO.findStudyById(1)).thenReturn(null);

    assertThrows(
        NotFoundException.class, () -> datasetService.updateStudyCustodians(user, 1, "[]"));
    verifyNoInteractions(datasetServiceDAO);
  }

  // ==================== convertDatasetToStudy ====================

  private void runsConversionInATransaction(Dataset dataset) {
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);
    when(datasetServiceDAO.convertDatasetToStudy(any(), any(), any(), any()))
        .thenAnswer(invocation -> invocation.<Supplier<Integer>>getArgument(3).get());
  }

  @Test
  void testConvertDatasetToStudy_NonAdminThrows() {
    User nonAdmin = new User();
    nonAdmin.setUserId(2);
    Dataset dataset = new Dataset();
    StudyConversion conversion = new StudyConversion();
    assertThrows(
        NotAuthorizedException.class,
        () -> datasetService.convertDatasetToStudy(nonAdmin, dataset, conversion));
  }

  @Test
  void testConvertDatasetToStudy_AdminCreatesNewStudy() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("New Study");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("New Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    Study result = datasetService.convertDatasetToStudy(admin, dataset, conversion);

    assertNotNull(result);
    verify(studyDAO).insertStudy(any(), any(), any(), any(), any(), any(), any(), any());
    verify(datasetDAO).updateStudyId(10, newStudyId);
  }

  @Test
  void testConvertDatasetToStudy_DacIdUpdated() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDacId(99);

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetDacId(10, 99);
    // The transaction's share lock is the only lock on the new DAC
    verify(datasetServiceDAO).convertDatasetToStudy(eq(10), any(), eq(99), any());
  }

  @Test
  void testConvertDatasetToStudy_DataUseUpdated() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    DataUse dataUse = new DataUseBuilder().setGeneralUse(true).build();
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDataUse(dataUse);

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());
    when(ontologyService.translateDataUse(any(), any())).thenReturn("GRU");

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetServiceDAO).writeDatasetDataUse(eq(admin), eq(dataset), eq(dataUse), any());
    verify(datasetServiceDAO, never()).updateDatasetDataUse(any(), any(), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_DataUseIsCheckedAgainstTheLockedDataset() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    setAccessManagement(dataset, AccessManagement.OPEN);
    DataUse dataUse = new DataUseBuilder().setMethodsResearch(true).build();
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDataUse(dataUse);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(42);
    when(studyDAO.findStudyById(42)).thenReturn(new Study());
    runsConversionInATransaction(dataset);
    // Controlled by the time the conversion holds the lock
    when(datasetDAO.findDatasetById(10)).thenReturn(buildDataset(10, 5));
    assertThrows(
        BadRequestException.class,
        () -> datasetService.convertDatasetToStudy(admin, dataset, conversion));
    verify(datasetServiceDAO, never()).writeDatasetDataUse(any(), any(), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_TargetStudyRenamedIsAConflict() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Existing Study");
    Study existingStudy = new Study();
    existingStudy.setStudyId(77);
    existingStudy.setName("Existing Study");
    Study renamed = new Study();
    renamed.setStudyId(77);
    renamed.setName("Renamed Study");
    when(studyDAO.findStudyByName("Existing Study")).thenReturn(existingStudy);
    when(studyDAO.findStudyById(77)).thenReturn(renamed);

    runsConversionInATransaction(dataset);
    assertThrows(
        ConsentConflictException.class,
        () -> datasetService.convertDatasetToStudy(admin, dataset, conversion));
    verify(studyDAO, never())
        .updateStudy(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_InvalidDataUseHasNoSideEffects() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDacId(99);
    conversion.setDataUse(new DataUse());

    assertThrows(
        BadRequestException.class,
        () -> datasetService.convertDatasetToStudy(admin, dataset, conversion));

    verifyNoInteractions(
        studyDAO, datasetDAO, datasetServiceDAO, ontologyService, elasticSearchService, userDAO);
  }

  @Test
  void testConvertDatasetToStudy_NullConversionHasNoSideEffects() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);

    assertThrows(
        BadRequestException.class,
        () -> datasetService.convertDatasetToStudy(admin, dataset, null));

    verifyNoInteractions(
        studyDAO, datasetDAO, datasetServiceDAO, ontologyService, elasticSearchService, userDAO);
  }

  @Test
  void testConvertDatasetToStudy_DatasetNameUpdated() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDatasetName("New Dataset Name");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetName(10, "New Dataset Name");
  }

  @Test
  void testConvertDatasetToStudy_LegacyPropsInserted() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setPhenotype("Cancer");
    conversion.setSpecies("Human");
    conversion.setNumberOfParticipants(200);

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    Dictionary phenotypeDict = new Dictionary(1, "Phenotype/Indication", false, 1, 1);
    Dictionary speciesDict = new Dictionary(2, "Species", false, 2, 2);
    Dictionary participantsDict = new Dictionary(3, "# of participants", false, 3, 3);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms())
        .thenReturn(List.of(phenotypeDict, speciesDict, participantsDict));

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO, times(3)).insertDatasetProperties(any());
  }

  @Test
  void testConvertDatasetToStudy_LegacyPropUpdated() {
    User admin = getAdmin();
    DatasetProperty existingPhenotype = new DatasetProperty();
    existingPhenotype.setPropertyName("Phenotype/Indication");
    existingPhenotype.setPropertyKey(1);
    Dataset dataset = buildDataset(10, 5);
    dataset.setProperties(Set.of(existingPhenotype));

    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setPhenotype("UpdatedPhenotype");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);
    Dictionary phenotypeDict = new Dictionary(1, "Phenotype/Indication", false, 1, 1);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of(phenotypeDict));

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetProperty(10, 1, "UpdatedPhenotype");
    verify(datasetDAO, never()).insertDatasetProperties(any());
  }

  @Test
  void testConvertDatasetToStudy_LegacyPropWriteUsesTheLockedDataset() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    DatasetProperty addedBeforeTheLock = new DatasetProperty();
    addedBeforeTheLock.setPropertyName("Phenotype/Indication");
    addedBeforeTheLock.setPropertyKey(1);
    Dataset locked = buildDataset(10, 5);
    locked.setProperties(Set.of(addedBeforeTheLock));

    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setPhenotype("UpdatedPhenotype");

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(42);
    when(studyDAO.findStudyById(42)).thenReturn(new Study());
    when(datasetDAO.getDictionaryTerms())
        .thenReturn(List.of(new Dictionary(1, "Phenotype/Indication", false, 1, 1)));

    runsConversionInATransaction(dataset);
    when(datasetDAO.findDatasetById(10)).thenReturn(locked);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetProperty(10, 1, "UpdatedPhenotype");
    verify(datasetDAO, never()).insertDatasetProperties(any());
  }

  @Test
  void testConvertDatasetToStudy_NewPropsInserted() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDataLocation("gs://bucket/data");
    conversion.setUrl("https://example.com/study");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);
    Dictionary dataLocationDict = new Dictionary(4, "Data Location", false, 4, 4);
    Dictionary urlDict = new Dictionary(5, "URL", false, 5, 5);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of(dataLocationDict, urlDict));

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO, times(2)).insertDatasetProperties(any());
  }

  @Test
  void testConvertDatasetToStudy_NewPropUpdated() {
    User admin = getAdmin();
    DatasetProperty existingDataLocation = new DatasetProperty();
    existingDataLocation.setSchemaProperty("dataLocation");
    existingDataLocation.setPropertyKey(4);
    Dataset dataset = buildDataset(10, 5);
    dataset.setProperties(Set.of(existingDataLocation));

    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDataLocation("gs://new-bucket/data");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetProperty(10, 4, "gs://new-bucket/data");
    verify(datasetDAO, never()).insertDatasetProperties(any());
  }

  @Test
  void testConvertDatasetToStudy_DataSubmitterEmailFound() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDataSubmitterEmail("submitter@test.com");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);
    User submitter = new User();
    submitter.setUserId(99);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());
    when(userDAO.findUserByEmail("submitter@test.com")).thenReturn(submitter);

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetCreateUserId(10, 99);
    verify(studyDAO).insertStudy(any(), any(), any(), any(), any(), any(), eq(99), any());
  }

  @Test
  void testConvertDatasetToStudy_DataSubmitterEmailNotFound() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setDataSubmitterEmail("unknown@test.com");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());
    when(userDAO.findUserByEmail("unknown@test.com")).thenReturn(null);

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO, never()).updateDatasetCreateUserId(any(), any());
    verify(studyDAO).insertStudy(any(), any(), any(), any(), any(), any(), eq(5), any());
  }

  @Test
  void testConvertDatasetToStudy_DataSubmitterEmailFoundForAnExistingStudy() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Existing Study");
    conversion.setDataSubmitterEmail("submitter@test.com");
    Study existingStudy = new Study();
    existingStudy.setStudyId(77);
    existingStudy.setName("Existing Study");
    User submitter = new User();
    submitter.setUserId(99);

    when(studyDAO.findStudyByName("Existing Study")).thenReturn(existingStudy);
    when(studyDAO.findStudyById(77)).thenReturn(existingStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());
    when(userDAO.findUserByEmail("submitter@test.com")).thenReturn(submitter);

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(datasetDAO).updateDatasetCreateUserId(10, 99);
    verify(studyDAO)
        .updateStudy(
            eq(77), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), eq(5));
    verify(studyDAO, never()).insertStudy(any(), any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_TargetStudyGoneIsNotFound() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Existing Study");
    Study existingStudy = new Study();
    existingStudy.setStudyId(77);
    when(studyDAO.findStudyByName("Existing Study")).thenReturn(existingStudy);
    when(studyDAO.findStudyById(77)).thenReturn(null);

    runsConversionInATransaction(dataset);
    assertThrows(
        NotFoundException.class,
        () -> datasetService.convertDatasetToStudy(admin, dataset, conversion));
    verify(datasetDAO, never()).updateStudyId(any(), any());
  }

  @Test
  void testConvertDatasetToStudy_AdminUpdatesExistingStudy() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Existing Study");

    Study existingStudy = new Study();
    existingStudy.setStudyId(77);
    existingStudy.setName("Existing Study");
    // Stored PI details a conversion does not carry, so it must pass them straight through
    Institution institution = new Institution();
    institution.setId(9);
    existingStudy.setPiInstitution(institution);
    existingStudy.setPiOrcid("0000-0002-1825-0097");
    existingStudy.setPiLinkedinUrl("https://linkedin.com/in/example");
    existingStudy.setPiWebsiteUrl("https://example.org");
    conversion.setDescription("A converted study");
    conversion.setPiName("Dr Convert");
    conversion.setPiEmail("convert@example.org");
    conversion.setPublicVisibility(true);
    conversion.setDataTypes(List.of("Genomic"));

    when(studyDAO.findStudyByName("Existing Study")).thenReturn(existingStudy);
    when(studyDAO.findStudyById(77)).thenReturn(existingStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    Study result = datasetService.convertDatasetToStudy(admin, dataset, conversion);

    assertNotNull(result);
    // Named rather than any() for every argument: with several adjacent String parameters, an
    // any() assertion would pass just as happily if two of them were transposed.
    verify(studyDAO)
        .updateStudy(
            77,
            "Existing Study",
            "A converted study",
            "Dr Convert",
            "convert@example.org",
            9,
            "0000-0002-1825-0097",
            "https://linkedin.com/in/example",
            "https://example.org",
            List.of("Genomic"),
            true,
            // The dataset's creator, not the admin performing the conversion
            5);
    verify(studyDAO, never()).insertStudy(any(), any(), any(), any(), any(), any(), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_StudyPropsInsertedWhenKeyMissing() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setNihAnvilUse("Yes");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);
    // Existing prop has a different key — nihAnvilUse is absent
    createdStudy.addProperties(
        new StudyProperty("phenotypeIndication", "Cancer", PropertyType.String));

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(studyDAO).insertStudyProperty(eq(newStudyId), eq("nihAnvilUse"), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_StudyPropsUpdatedWhenMatching() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setNihAnvilUse("Yes");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);
    // Existing prop matches exactly — same key, value, and type as the conversion prop
    createdStudy.addProperties(new StudyProperty("nihAnvilUse", "Yes", PropertyType.String));

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(studyDAO).updateStudyProperty(eq(newStudyId), eq("nihAnvilUse"), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_StudyPropWithANewValueIsUpdated() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, 5);
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");
    conversion.setNihAnvilUse("Yes");

    int studyId = 42;
    Study study = new Study();
    study.setStudyId(studyId);
    StudyProperty stored = new StudyProperty("nihAnvilUse", "No", PropertyType.String);
    stored.setStudyPropertyId(7);
    study.addProperties(stored);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(any(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(studyId);
    when(studyDAO.findStudyById(studyId)).thenReturn(study);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    datasetService.convertDatasetToStudy(admin, dataset, conversion);

    verify(studyDAO).updateStudyProperty(studyId, "nihAnvilUse", "string", "Yes");
    verify(studyDAO, never()).insertStudyProperty(any(), any(), any(), any());
  }

  @Test
  void testConvertDatasetToStudy_NullDatasetCreateUserIdFallsBackToAdminId() {
    User admin = getAdmin();
    Dataset dataset = buildDataset(10, null); // null createUserId → use admin's userId
    StudyConversion conversion = new StudyConversion();
    conversion.setName("Study");

    int newStudyId = 42;
    Study createdStudy = new Study();
    createdStudy.setStudyId(newStudyId);

    when(studyDAO.findStudyByName("Study")).thenReturn(null);
    when(studyDAO.insertStudy(
            any(), any(), any(), any(), any(), any(), eq(admin.getUserId()), any()))
        .thenReturn(newStudyId);
    when(studyDAO.findStudyById(newStudyId)).thenReturn(createdStudy);
    when(datasetDAO.getDictionaryTerms()).thenReturn(List.of());

    runsConversionInATransaction(dataset);
    Study result = datasetService.convertDatasetToStudy(admin, dataset, conversion);

    assertNotNull(result);
    verify(studyDAO)
        .insertStudy(any(), any(), any(), any(), any(), any(), eq(admin.getUserId()), any());
  }

  // ==================== updateStudyCustodians ====================

  @Test
  void testUpdateStudyCustodians_StudyNotFound() {
    when(studyDAO.findStudyById(anyInt())).thenReturn(null);
    assertThrows(
        NotFoundException.class, () -> datasetService.updateStudyCustodians(mockUser, 99, "[]"));
  }

  // ==================== deleteDataset ====================

  @Test
  void testDeleteDataset_NullDataset() throws Exception {
    when(datasetDAO.findDatasetById(99)).thenReturn(null);
    assertDoesNotThrow(() -> datasetService.deleteDataset(99, 1));
    verify(datasetServiceDAO, never()).deleteDataset(any(), any());
  }

  // ==================== isCreatorCustodianOrAdmin ====================

  @Test
  void testIsCreatorCustodianOrAdmin_Admin() {
    User admin = getAdmin();
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(2);
    assertTrue(datasetService.isCreatorCustodianOrAdmin(admin, study));
  }

  @Test
  void testIsCreatorCustodianOrAdmin_Creator() {
    User creator = new User();
    creator.setUserId(5);
    creator.setEmail("creator@test.com");
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(creator.getUserId());
    assertTrue(datasetService.isCreatorCustodianOrAdmin(creator, study));
  }

  @Test
  void testIsCreatorCustodianOrAdmin_NeitherAdminNorCreatorNorCustodian() {
    User user = new User();
    user.setUserId(5);
    user.setEmail("user@test.com");
    Study study = new Study();
    study.setStudyId(1);
    study.setCreateUserId(99);
    assertFalse(datasetService.isCreatorCustodianOrAdmin(user, study));
  }

  // ==================== patchStudy – exception path ====================

  @Test
  void testPatchStudy_ExceptionThrowsInternalServerError() {
    Study study = new Study();
    study.setStudyId(1);
    User user = new User();
    user.setUserId(1);
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);

    when(studyDAO.findStudyById(1)).thenReturn(study);
    when(datasetServiceDAO.patchStudy(any(), any(), any()))
        .thenThrow(new RuntimeException("DB error"));

    assertThrows(
        InternalServerErrorException.class, () -> datasetService.patchStudy(1, user, patch));
  }

  @Test
  void testPatchStudy_DeadlockIsAConflict() {
    Study study = new Study();
    study.setStudyId(1);
    User user = new User();
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    when(studyDAO.findStudyById(1)).thenReturn(study);
    when(datasetServiceDAO.patchStudy(any(), any(), any()))
        .thenThrow(new RuntimeException(new SQLException("deadlock detected", "40P01")));

    assertThrows(ConsentConflictException.class, () -> datasetService.patchStudy(1, user, patch));
  }

  @Test
  void testPatchStudy_OtherDatabaseErrorIsAServerError() {
    Study study = new Study();
    study.setStudyId(1);
    User user = new User();
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    when(studyDAO.findStudyById(1)).thenReturn(study);
    when(datasetServiceDAO.patchStudy(any(), any(), any()))
        .thenThrow(new RuntimeException(new SQLException("disk full", "53100")));

    assertThrows(
        InternalServerErrorException.class, () -> datasetService.patchStudy(1, user, patch));
  }

  /**
   * A rejected patch has to keep its own status. The catch-all above it used to rewrap every
   * exception, so "PI institution 999999 does not exist" reached the caller as an opaque 500.
   */
  @Test
  void testPatchStudy_BadRequestKeepsItsStatus() {
    Study study = new Study();
    study.setStudyId(1);
    User user = new User();
    user.setUserId(1);
    StudyPatch patch =
        new StudyPatch(
            null, null, null, null, null, null, null, null, 999999, null, null, null, null, null,
            null, null, null, null);

    when(studyDAO.findStudyById(1)).thenReturn(study);
    when(datasetServiceDAO.patchStudy(any(), any(), any()))
        .thenThrow(new BadRequestException("PI institution 999999 does not exist"));

    BadRequestException thrown =
        assertThrows(BadRequestException.class, () -> datasetService.patchStudy(1, user, patch));
    assertEquals("PI institution 999999 does not exist", thrown.getMessage());
  }

  // ==================== findDatasetsByIds ====================

  @Test
  void testFindDatasetsByIds_AdminSeesAll() {
    User admin = getAdmin();
    Dataset d1 = new Dataset();
    d1.setDatasetId(1);
    d1.setCreateUserId(99);

    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(List.of(d1));

    List<Dataset> result = datasetService.findDatasetsByIds(admin, List.of(1));

    assertEquals(1, result.size());
  }

  @Test
  void testFindDatasetsByIds_FilteredByVisibility() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@test.com");

    Study privateStudy = new Study();
    privateStudy.setStudyId(10);
    privateStudy.setCreateUserId(99);
    privateStudy.setPublicVisibility(false);

    Dataset d1 = new Dataset();
    d1.setDatasetId(1);
    d1.setCreateUserId(99);
    d1.setStudyId(10);
    d1.setStudy(privateStudy);

    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(List.of(d1));

    List<Dataset> result = datasetService.findDatasetsByIds(user, List.of(1));

    assertEquals(0, result.size());
  }

  // ============= verifyPublicVisibilityAccess(Dataset, User) – null visibility =============

  /**
   * The dataset route reaches the same rule through canReadStudy, so a study whose
   * public_visibility is null is hidden here too. Before the rule was unified, such a study
   * returned 404 from the study endpoints while its datasets stayed readable.
   */
  @Test
  void testVerifyPublicVisibilityAccess_Dataset_PublicVisibilityNull_NotCreator() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@test.com");
    Study study = studyWithNullVisibility(99);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(3);
    dataset.setStudyId(study.getStudyId());
    dataset.setStudy(study);

    assertNull(datasetService.verifyPublicVisibilityAccess(dataset, user));
  }

  @Test
  void testVerifyPublicVisibilityAccess_Dataset_PublicVisibilityNull_Creator() {
    User creator = new User();
    creator.setUserId(1);
    creator.setEmail("creator@test.com");
    Study study = studyWithNullVisibility(creator.getUserId());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(5);
    dataset.setCreateUserId(creator.getUserId());
    dataset.setStudyId(study.getStudyId());
    dataset.setStudy(study);

    assertEquals(dataset, datasetService.verifyPublicVisibilityAccess(dataset, creator));
  }

  private Study studyWithNullVisibility(Integer createUserId) {
    Study study = new Study();
    study.setStudyId(7);
    study.setCreateUserId(createUserId);
    study.setPublicVisibility(null);
    StudyProperty property = new StudyProperty();
    property.setKey("other");
    property.setValue("[]");
    study.addProperties(property);
    return study;
  }

  // ==================== canReadStudy ====================

  @Test
  void testCanReadStudy_NullStudy() {
    User user = new User();
    user.setUserId(1);
    assertFalse(datasetService.canReadStudy(user, null));
  }

  @Test
  void testCanReadStudy_Admin() {
    User admin = getAdmin();
    Study study = new Study();
    study.setPublicVisibility(false);
    assertTrue(datasetService.canReadStudy(admin, study));
  }

  /**
   * public_visibility is nullable, and a null now reads as "not published" rather than as public.
   * It previously read as public here while the dataset study summaries treated it as private, so
   * the same study was readable through one route and hidden on another.
   */
  @Test
  void testCanReadStudy_PublicVisibilityNull() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@test.com");
    Study study = new Study();
    study.setCreateUserId(99);
    assertFalse(datasetService.canReadStudy(user, study));
  }

  @Test
  void testCanReadStudy_PublicVisibilityNullForCreator() {
    User creator = new User();
    creator.setUserId(1);
    Study study = new Study();
    study.setCreateUserId(creator.getUserId());
    assertTrue(datasetService.canReadStudy(creator, study));
  }

  @Test
  void testCanReadStudy_PrivateFalseNotCreatorNorCustodian() {
    User user = new User();
    user.setUserId(1);
    user.setEmail("user@test.com");
    Study study = new Study();
    study.setCreateUserId(99);
    study.setPublicVisibility(false);
    assertFalse(datasetService.canReadStudy(user, study));
  }

  // ==================== studyPageAccess ====================

  /** A study that is not public, created by another user, with datasets 10 and 11. */
  private static Study hiddenStudyWithDatasets() {
    Study study = new Study();
    study.setStudyId(40);
    study.setCreateUserId(99);
    study.setPublicVisibility(false);
    study.addDatasetIds(Set.of(10, 11));
    return study;
  }

  @Test
  void testStudyPageAccess_NullStudy() {
    assertNull(datasetService.studyPageAccess(userWithRoles(UserRoles.ADMIN), null));
  }

  @Test
  void testStudyPageAccess_PublicStudyIsWholeForAResearcher() {
    Study study = hiddenStudyWithDatasets();
    study.setPublicVisibility(true);

    StudyPageAccess access =
        datasetService.studyPageAccess(userWithRoles(UserRoles.RESEARCHER), study);

    assertTrue(access.wholeStudy());
    verifyNoInteractions(datasetDAO);
  }

  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"CHAIRPERSON", "DATASUBMITTER", "ADMIN", "SIGNINGOFFICIAL"})
  void testStudyPageAccess_HiddenStudyIsWholeForALibraryRole(UserRoles role) {
    StudyPageAccess access =
        datasetService.studyPageAccess(userWithRoles(role), hiddenStudyWithDatasets());

    assertTrue(access.wholeStudy());
    verifyNoInteractions(datasetDAO);
  }

  @Test
  void testStudyPageAccess_HiddenStudyIsWholeForItsCreator() {
    Study study = hiddenStudyWithDatasets();
    User creator = userWithRoles(UserRoles.RESEARCHER);
    study.setCreateUserId(creator.getUserId());

    assertTrue(datasetService.studyPageAccess(creator, study).wholeStudy());
  }

  @Test
  void testStudyPageAccess_HiddenStudyIsWholeForADataCustodian() {
    Study study = hiddenStudyWithDatasets();
    User custodian = userWithRoles(UserRoles.RESEARCHER);
    study.addProperty(
        new StudyProperty(
            dataCustodianEmail,
            GsonUtil.getInstance().toJson(List.of(" " + custodian.getEmail())),
            PropertyType.Json));

    assertTrue(datasetService.studyPageAccess(custodian, study).wholeStudy());
  }

  /** A null public_visibility is not a grant, as in canReadStudy. */
  @ParameterizedTest
  @NullSource
  @ValueSource(booleans = false)
  void testStudyPageAccess_HiddenStudyIsHiddenFromAResearcher(Boolean publicVisibility) {
    Study study = hiddenStudyWithDatasets();
    study.setPublicVisibility(publicVisibility);

    assertNull(datasetService.studyPageAccess(userWithRoles(UserRoles.RESEARCHER), study));
    // Only a Member has a DAC to look up.
    verifyNoInteractions(datasetDAO);
  }

  /** The Member reviews dataset 10 and a dataset of another study; dataset 11 is another DAC's. */
  @Test
  void testStudyPageAccess_MemberSeesOnlyTheDatasetsOfTheirDacs() {
    User member = userWithRoles(UserRoles.MEMBER);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(10, 77));

    StudyPageAccess access = datasetService.studyPageAccess(member, hiddenStudyWithDatasets());

    assertFalse(access.wholeStudy());
    assertEquals(Set.of(10), access.datasetIds());
  }

  @Test
  void testStudyPageAccess_MemberOfAnotherDacGetsNothing() {
    User member = userWithRoles(UserRoles.MEMBER);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(77));

    assertNull(datasetService.studyPageAccess(member, hiddenStudyWithDatasets()));
  }

  /** A study without datasets gives a Member no grant, and no DAC is looked up. */
  @Test
  void testStudyPageAccess_MemberWithoutStudyDatasetsGetsNothing() {
    Study study = hiddenStudyWithDatasets();
    study.getDatasetIds().clear();

    assertNull(datasetService.studyPageAccess(userWithRoles(UserRoles.MEMBER), study));
    verifyNoInteractions(datasetDAO);
  }

  // ==================== findStudyForPage / findStudyPageDatasets ====================

  /** canReadStudy hides the study from a Signing Official; the study page shows it whole. */
  @Test
  void testFindStudyForPage_SigningOfficialReadsAHiddenStudy() {
    Study study = hiddenStudyWithDatasets();
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    Study result =
        datasetService.findStudyForPage(
            userWithRoles(UserRoles.SIGNINGOFFICIAL), study.getStudyId());

    assertEquals(Set.of(10, 11), result.getDatasetIds());
  }

  /**
   * Dataset 11 is another DAC's, so its id is not in the study a Member of dataset 10's DAC gets.
   */
  @Test
  void testFindStudyForPage_MemberGetsOnlyTheDatasetIdsOfTheirDacs() {
    Study study = hiddenStudyWithDatasets();
    User member = userWithRoles(UserRoles.MEMBER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(10));

    Study result = datasetService.findStudyForPage(member, study.getStudyId());

    assertEquals(Set.of(10), result.getDatasetIds());
  }

  /**
   * A Data Submitter may retrieve the plan of a study canReadStudy admits them to. The study page
   * admits them to any hidden study, where the documents API gives them nothing, so the plan's
   * metadata is removed.
   */
  @Test
  void testFindStudyForPage_NewReaderGetsNoPlanFileMetadata() {
    Study study = publicStudyWithPlan();
    study.setPublicVisibility(false);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    Study result =
        datasetService.findStudyForPage(userWithRoles(UserRoles.DATASUBMITTER), study.getStudyId());

    assertNull(result.getAlternativeDataSharingPlan());
    assertTrue(
        result.getProperties().stream()
            .noneMatch(p -> alternativeDataSharingPlanFileName.equals(p.getKey())));
  }

  /** The same Data Submitter keeps the plan of a study canReadStudy admits them to. */
  @Test
  void testFindStudyForPage_DataSubmitterKeepsThePlanOfAPublicStudy() {
    Study study = publicStudyWithPlan();
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    Study result =
        datasetService.findStudyForPage(userWithRoles(UserRoles.DATASUBMITTER), study.getStudyId());

    assertNotNull(result.getAlternativeDataSharingPlan());
  }

  /** A hidden study and a missing one are the same 404, with the same message. */
  @Test
  void testFindStudyForPage_HiddenAndMissingStudiesAreTheSameNotFound() {
    Study study = hiddenStudyWithDatasets();
    User researcher = userWithRoles(UserRoles.RESEARCHER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(studyDAO.findStudyById(41)).thenReturn(null);
    Integer studyId = study.getStudyId();

    NotFoundException hidden =
        assertThrows(
            NotFoundException.class, () -> datasetService.findStudyForPage(researcher, studyId));
    NotFoundException missing =
        assertThrows(
            NotFoundException.class, () -> datasetService.findStudyForPage(researcher, 41));

    assertEquals(missing.getMessage(), hidden.getMessage());
  }

  /** A dataset that moved to another study after the ids were read is left out. */
  @Test
  void testFindStudyPageDatasets_SigningOfficialGetsEachDatasetStillInAHiddenStudy() {
    Study study = hiddenStudyWithDatasets();
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(datasetDAO.findDatasetsByIdList(anyList()))
        .thenReturn(List.of(datasetInStudy(10, 40, 99), datasetInStudy(11, 41, 99)));

    List<Dataset> result =
        datasetService.findStudyPageDatasets(
            userWithRoles(UserRoles.SIGNINGOFFICIAL), study.getStudyId());

    assertEquals(List.of(10), result.stream().map(Dataset::getDatasetId).toList());
  }

  @Test
  void testFindStudyPageDatasets_MemberGetsOnlyTheDatasetsOfTheirDacs() {
    Study study = hiddenStudyWithDatasets();
    User member = userWithRoles(UserRoles.MEMBER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(10));
    Dataset reviewed = datasetInStudy(10, 40, 99);
    reviewed.setNihInstitutionalCertificationFile(new FileStorageObject());
    when(datasetDAO.findDatasetsByIdList(anyList()))
        .thenReturn(List.of(reviewed, datasetInStudy(11, 40, 99)));

    List<Dataset> result = datasetService.findStudyPageDatasets(member, study.getStudyId());

    assertEquals(List.of(10), result.stream().map(Dataset::getDatasetId).toList());
    // A Member may retrieve the certification of a dataset they can read by id. This one they
    // cannot, so its file metadata is removed.
    assertNull(result.getFirst().getNihInstitutionalCertificationFile());
  }

  /**
   * The Member reviews dataset 10 and created dataset 11, which is another DAC's. Dataset 12 is
   * neither, so it stays hidden. The Member keeps the certification of the dataset they created.
   */
  @Test
  void testFindStudyPageDatasets_MemberAlsoGetsADatasetTheyCreated() {
    Study study = hiddenStudyWithDatasets();
    study.addDatasetIds(Set.of(12));
    User member = userWithRoles(UserRoles.MEMBER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(10));
    Dataset reviewed = datasetInStudy(10, 40, 99);
    reviewed.setNihInstitutionalCertificationFile(new FileStorageObject());
    Dataset created = datasetInStudy(11, 40, member.getUserId());
    created.setNihInstitutionalCertificationFile(new FileStorageObject());
    when(datasetDAO.findDatasetsByIdList(anyList()))
        .thenReturn(List.of(reviewed, created, datasetInStudy(12, 40, 99)));

    List<Dataset> result = datasetService.findStudyPageDatasets(member, study.getStudyId());

    assertEquals(List.of(10, 11), result.stream().map(Dataset::getDatasetId).toList());
    assertNull(result.get(0).getNihInstitutionalCertificationFile());
    assertNotNull(result.get(1).getNihInstitutionalCertificationFile());
  }

  /** As above for the study body: the ids of datasets 10 (reviewed) and 11 (created) stay. */
  @Test
  void testFindStudyForPage_MemberAlsoGetsTheIdOfADatasetTheyCreated() {
    Study study = hiddenStudyWithDatasets();
    study.addDatasetIds(Set.of(12));
    User member = userWithRoles(UserRoles.MEMBER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(10));
    // 78 is a dataset the Member created that the study no longer lists.
    when(datasetDAO.findDatasetIdsByStudyIdAndCreateUserId(40, member.getUserId()))
        .thenReturn(List.of(11, 78));

    Study result = datasetService.findStudyForPage(member, study.getStudyId());

    assertEquals(Set.of(10, 11), result.getDatasetIds());
  }

  /** A Member whose DACs review none of the study's datasets gets 404, whatever they created. */
  @Test
  void testFindStudyPage_MemberWhoOnlyCreatedADatasetIsNotFound() {
    Study study = hiddenStudyWithDatasets();
    User member = userWithRoles(UserRoles.MEMBER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    when(datasetDAO.findDatasetIdsByDACUserId(member.getUserId())).thenReturn(List.of(77));
    Integer studyId = study.getStudyId();

    assertThrows(NotFoundException.class, () -> datasetService.findStudyForPage(member, studyId));
    assertThrows(
        NotFoundException.class, () -> datasetService.findStudyPageDatasets(member, studyId));
    verify(datasetDAO, never()).findDatasetsByIdList(any());
    verify(datasetDAO, never()).findDatasetIdsByStudyIdAndCreateUserId(any(), any());
  }

  @Test
  void testFindStudyPageDatasets_MissingStudyIsNotFound() {
    when(studyDAO.findStudyById(404)).thenReturn(null);
    User admin = userWithRoles(UserRoles.ADMIN);

    NotFoundException missing =
        assertThrows(
            NotFoundException.class, () -> datasetService.findStudyPageDatasets(admin, 404));

    assertEquals("Study not found", missing.getMessage());
    verifyNoInteractions(datasetDAO);
  }

  /**
   * Creating one of a hidden study's datasets is no grant on the study, so its page stays a 404 for
   * that user and no dataset is read.
   */
  @Test
  void testFindStudyPageDatasets_HiddenStudyIsNotFoundForADatasetCreator() {
    Study study = hiddenStudyWithDatasets();
    User datasetCreator = userWithRoles(UserRoles.RESEARCHER);
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);
    Integer studyId = study.getStudyId();

    assertThrows(
        NotFoundException.class,
        () -> datasetService.findStudyPageDatasets(datasetCreator, studyId));
    verifyNoInteractions(datasetDAO);
  }

  // ==================== isCreatorOrCustodian(User, Study) – null study ====================

  @Test
  void testIsCreatorOrCustodian_NullStudy() {
    User user = new User();
    user.setUserId(1);
    assertFalse(datasetService.isCreatorOrCustodian(user, (Study) null));
  }

  // ==================== Helper ==================== //

  private Dataset buildDataset(int datasetId, Integer createUserId) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(datasetId);
    dataset.setCreateUserId(createUserId);
    dataset.setProperties(Collections.emptySet());
    return dataset;
  }

  private void setAccessManagement(Dataset dataset, AccessManagement value) {
    setAccessManagement(dataset, value, DatasetRegistrationSchemaV1Builder.accessManagement);
  }

  private void setAccessManagement(Dataset dataset, AccessManagement value, String schemaProperty) {
    setAccessManagement(dataset, value.value(), schemaProperty);
  }

  private void setAccessManagement(Dataset dataset, String value, String schemaProperty) {
    dataset.setProperties(Set.of(accessManagementProperty(schemaProperty, value)));
  }

  private DatasetProperty accessManagementProperty(String schemaProperty, AccessManagement value) {
    return accessManagementProperty(schemaProperty, value.value());
  }

  private DatasetProperty accessManagementProperty(String schemaProperty, String value) {
    DatasetProperty property = new DatasetProperty();
    property.setSchemaProperty(schemaProperty);
    property.setPropertyType(PropertyType.String);
    property.setPropertyValue(value);
    return property;
  }

  /* Helper functions */

  private List<Dataset> getDatasets() {
    return IntStream.range(1, 3)
        .mapToObj(
            i -> {
              Dataset dataset = new Dataset();
              dataset.setDatasetId(i);
              dataset.setName("Test Dataset " + i);
              dataset.setProperties(Collections.emptySet());
              return dataset;
            })
        .toList();
  }

  // ======= DT-2259: restricted file metadata on dataset and study reads =======

  private static User userWithRoles(UserRoles... roles) {
    User user = new User();
    user.setUserId(500);
    user.setEmail("reader@example.com");
    Stream.of(roles).forEach(r -> user.addRole(new UserRole(r.getRoleId(), r.getRoleName())));
    return user;
  }

  /** A public study with a plan file and the plan's file name as a study property. */
  private static Study publicStudyWithPlan() {
    Study study = new Study();
    study.setStudyId(30);
    study.setCreateUserId(99);
    study.setPublicVisibility(true);
    FileStorageObject plan = new FileStorageObject();
    plan.setFileName("plan.pdf");
    study.setAlternativeDataSharingPlan(plan);
    StudyProperty fileNameProperty = new StudyProperty();
    fileNameProperty.setKey(alternativeDataSharingPlanFileName);
    fileNameProperty.setType(PropertyType.String);
    fileNameProperty.setValue("plan.pdf");
    study.addProperties(fileNameProperty);
    study.addDatasetIds(Set.of(31));
    return study;
  }

  private static Dataset datasetWithCertification(Study study) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(31);
    dataset.setCreateUserId(99);
    dataset.setStudyId(study.getStudyId());
    dataset.setStudy(study);
    FileStorageObject certification = new FileStorageObject();
    certification.setFileName("certification.pdf");
    dataset.setNihInstitutionalCertificationFile(certification);
    return dataset;
  }

  private static boolean hasPlanFileNameProperty(Study study) {
    return study.getProperties().stream()
        .anyMatch(p -> alternativeDataSharingPlanFileName.equals(p.getKey()));
  }

  @Test
  void testFindDatasetByIdHidesRestrictedFilesFromResearcher() {
    Dataset dataset = datasetWithCertification(publicStudyWithPlan());
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    Dataset result =
        datasetService.findDatasetById(userWithRoles(UserRoles.RESEARCHER), dataset.getDatasetId());

    assertNull(result.getNihInstitutionalCertificationFile());
    assertNull(result.getStudy().getAlternativeDataSharingPlan());
    assertFalse(hasPlanFileNameProperty(result.getStudy()));
  }

  /** The study has the plan file but no plan property, as after an upload to /api/document. */
  @Test
  void testFindDatasetByIdKeepsPlanFlagForResearcherWhenStudyHasNoPlanProperty() {
    Dataset dataset = datasetWithCertification(publicStudyWithPlan());
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    Dataset result =
        datasetService.findDatasetById(userWithRoles(UserRoles.RESEARCHER), dataset.getDatasetId());

    assertNull(result.getStudy().getAlternativeDataSharingPlan());
    assertTrue(
        result.getStudy().getProperties().stream()
            .anyMatch(
                p ->
                    ALTERNATIVE_DATA_SHARING_PLAN.equals(p.getKey())
                        && Boolean.TRUE.equals(p.getValue())));
  }

  @Test
  void testFindDatasetByIdKeepsRestrictedFilesForDataSubmitter() {
    Dataset dataset = datasetWithCertification(publicStudyWithPlan());
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    Dataset result =
        datasetService.findDatasetById(
            userWithRoles(UserRoles.DATASUBMITTER), dataset.getDatasetId());

    assertEquals("certification.pdf", result.getNihInstitutionalCertificationFile().getFileName());
    assertEquals("plan.pdf", result.getStudy().getAlternativeDataSharingPlan().getFileName());
    assertTrue(hasPlanFileNameProperty(result.getStudy()));
  }

  /**
   * A DAC member can retrieve a dataset's certification but not a study's plan, so the member sees
   * only the certification.
   */
  @Test
  void testFindDatasetByIdForReadShowsMemberOnlyTheCertification() {
    Dataset dataset = datasetWithCertification(publicStudyWithPlan());
    when(datasetDAO.findDatasetById(dataset.getDatasetId())).thenReturn(dataset);

    Dataset result =
        datasetService.findDatasetByIdForRead(
            userWithRoles(UserRoles.MEMBER), dataset.getDatasetId());

    assertNotNull(result.getNihInstitutionalCertificationFile());
    assertNull(result.getStudy().getAlternativeDataSharingPlan());
    assertFalse(hasPlanFileNameProperty(result.getStudy()));
  }

  @Test
  void testFindDatasetByIdentifierHidesRestrictedFilesFromResearcher() {
    Dataset dataset = datasetWithCertification(publicStudyWithPlan());
    dataset.setAlias(31);
    dataset.setDatasetIdentifier();
    when(datasetDAO.findDatasetByAlias(31)).thenReturn(dataset);

    Dataset result =
        datasetService.findDatasetByIdentifier(
            userWithRoles(UserRoles.RESEARCHER), dataset.getDatasetIdentifier());

    assertNull(result.getNihInstitutionalCertificationFile());
    assertNull(result.getStudy().getAlternativeDataSharingPlan());
  }

  @Test
  void testFindDatasetsByIdsHidesRestrictedFilesFromResearcher() {
    Dataset dataset = datasetWithCertification(publicStudyWithPlan());
    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(List.of(dataset));

    List<Dataset> result =
        datasetService.findDatasetsByIds(userWithRoles(UserRoles.RESEARCHER), List.of(31));

    assertNull(result.getFirst().getNihInstitutionalCertificationFile());
  }

  @Test
  void testFindStudyByIdForReadHidesPlanFromResearcher() {
    Study study = publicStudyWithPlan();
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    Study result =
        datasetService.findStudyByIdForRead(
            userWithRoles(UserRoles.RESEARCHER), study.getStudyId());

    assertNull(result.getAlternativeDataSharingPlan());
    assertFalse(hasPlanFileNameProperty(result));
  }

  @Test
  void testFindStudyByIdForReadKeepsPlanForAdmin() {
    Study study = publicStudyWithPlan();
    when(studyDAO.findStudyById(study.getStudyId())).thenReturn(study);

    Study result =
        datasetService.findStudyByIdForRead(userWithRoles(UserRoles.ADMIN), study.getStudyId());

    assertEquals("plan.pdf", result.getAlternativeDataSharingPlan().getFileName());
    assertTrue(hasPlanFileNameProperty(result));
  }

  @Test
  void testFindStudyDatasetsHidesCertificationFromResearcher() {
    Study study = publicStudyWithPlan();
    Dataset dataset = datasetWithCertification(study);
    dataset.setStudy(null);
    when(datasetDAO.findDatasetsByIdList(anyList())).thenReturn(List.of(dataset));

    List<Dataset> result =
        datasetService.findStudyDatasets(userWithRoles(UserRoles.RESEARCHER), study);

    assertEquals(1, result.size());
    assertNull(result.getFirst().getNihInstitutionalCertificationFile());
  }
}
