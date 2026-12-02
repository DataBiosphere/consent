package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.Gson;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.StreamingOutput;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyPatch;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.dataset_registration_v1.ConsentGroup;
import org.broadinstitute.consent.http.models.dataset_registration_v1.ConsentGroup.AccessManagement;
import org.broadinstitute.consent.http.models.dataset_registration_v1.ConsentGroup.DataLocation;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1;
import org.broadinstitute.consent.http.service.DatasetRegistrationService;
import org.broadinstitute.consent.http.service.DatasetService;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class StudyResourceTest extends AbstractTestHelper {

  @Mock private DatasetService datasetService;

  @Mock private DatasetRegistrationService datasetRegistrationService;

  @Mock private AuthUser authUser;

  @Mock private User user;

  @Mock private DuosUser duosUser;

  private StudyResource resource;

  /**
   * The stored datasets of the study {@link #createMockStudy()} builds. A study lists only its
   * dataset ids, so tests that need the datasets stub the service's separate read with these.
   */
  private List<Dataset> mockDatasets;

  @BeforeEach
  void setUp() {
    resource =
        new StudyResource(
            datasetService,
            datasetRegistrationService,
            new AssetDataUse(mock(TranslationUtil.class)));
  }

  @Test
  void testUpdateCustodiansSuccess() {
    when(duosUser.getUser()).thenReturn(user);
    try (var response =
        resource.updateCustodians(duosUser, 1, "[\"user_1@test.com\", \"user_2@test.com\"]")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testConvertToStudyRejectsInvalidJsonWithoutEchoingPayload() {
    String submittedConversion = "sensitive invalid json";
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.findDatasetByIdentifier(user, "DUOS-000001")).thenReturn(new Dataset());

    try (var response = resource.convertToStudy(duosUser, "DUOS-000001", submittedConversion)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
      assertFalse(((Error) response.getEntity()).message().contains(submittedConversion));
      verify(datasetService, never()).convertDatasetToStudy(any(), any(), any());
    }
  }

  @Test
  void testConvertToStudyRejectsJsonNull() {
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.findDatasetByIdentifier(user, "DUOS-000001")).thenReturn(new Dataset());

    try (var response = resource.convertToStudy(duosUser, "DUOS-000001", "null")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
      verify(datasetService, never()).convertDatasetToStudy(any(), any(), any());
    }
  }

  @Test
  void testUpdateCustodiansInvalidEmails() {
    when(duosUser.getUser()).thenReturn(user);
    try (var response = resource.updateCustodians(duosUser, 1, "[\"user_1\", \"@test.com\"]")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testUpdateCustodiansNotFound() {
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.updateStudyCustodians(any(), any(), any()))
        .thenThrow(new NotFoundException("Study not found"));

    try (var response =
        resource.updateCustodians(duosUser, 1, "[\"user_1@test.com\", \"user_2@test.com\"]")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetStudyByIdNoDatasets() {
    Study study = new Study();
    study.setStudyId(1);
    study.setPublicVisibility(true);
    study.setCreateUserId(1);
    study.setName("asdfasdfasdfasdfasdfasdf");
    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(user);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetStudyByIdWithDatasets() {
    Dataset ds1 = new Dataset();
    ds1.setDatasetId(1);
    Dataset ds2 = new Dataset();
    ds2.setDatasetId(2);
    Dataset ds3 = new Dataset();
    ds3.setDatasetId(3);
    List<Dataset> datasets = List.of(ds1, ds2, ds3);

    Study study = new Study();
    study.setName(randomAlphabetic(10));
    study.setStudyId(12345);
    study.addDatasetIds(Set.of(1, 2, 3));
    study.setPublicVisibility(true);
    study.setCreateUserId(9);

    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(user);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(study.getDatasetIds().size(), datasets.size());
    }
  }

  @Test
  void testGetStudyByIdNotFound() {
    when(datasetService.findStudyByIdForRead(duosUser.getUser(), 1))
        .thenThrow(new NotFoundException());

    try (var response = resource.getStudyById(duosUser, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetStudyByIdNotPublicGeneralUser() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User generalUser = new User();
    generalUser.setUserId(randomInt(1000, 1100));
    when(duosUser.getUser()).thenReturn(generalUser);
    when(datasetService.findStudyByIdForRead(generalUser, study.getStudyId()))
        .thenThrow(new NotFoundException("Study not found"));

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetStudyByIdNotPublicCreateUser() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User createUser = new User();
    createUser.setUserId(study.getCreateUserId());
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudyByIdForRead(createUser, study.getStudyId())).thenReturn(study);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetStudyDatasets() {
    Dataset ds1 = new Dataset();
    ds1.setDatasetId(1);
    Dataset ds2 = new Dataset();
    ds2.setDatasetId(2);
    Study study = new Study();
    study.setStudyId(12345);
    study.addDatasetIds(Set.of(1, 2));
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(datasetService.findStudyDatasets(user, study)).thenReturn(List.of(ds1, ds2));

    try (var response = resource.getStudyDatasets(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(List.of(ds1, ds2), response.getEntity());
    }
  }

  @Test
  void testGetStudyDatasetsNoDatasets() {
    Study study = new Study();
    study.setStudyId(12345);
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(datasetService.findStudyDatasets(user, study)).thenReturn(List.of());

    try (var response = resource.getStudyDatasets(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(List.of(), response.getEntity());
    }
  }

  /**
   * A study the caller may not read is absent, not an empty list: the datasets read must not
   * confirm that a hidden study exists when the study read itself would not.
   */
  @Test
  void testGetStudyDatasetsHiddenStudyIsNotFound() {
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.findStudyByIdForRead(user, 1))
        .thenThrow(new NotFoundException("Entity not found"));

    try (var response = resource.getStudyDatasets(duosUser, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
      verify(datasetService, never()).findStudyDatasets(any(), any());
    }
  }

  @Test
  void testGetRegistrationFromStudy() {
    Study study = createMockStudy();
    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(datasetService.findStudyDatasets(user, study)).thenReturn(mockDatasets);
    when(duosUser.getUser()).thenReturn(user);

    try (var response = resource.getRegistrationFromStudy(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetRegistrationFromStudyWritesEnumsAsTheirValues() throws Exception {
    Study study = createMockStudy();
    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(datasetService.findStudyDatasets(user, study)).thenReturn(mockDatasets);
    when(duosUser.getUser()).thenReturn(user);

    try (var response = resource.getRegistrationFromStudy(duosUser, study.getStudyId())) {
      String entity = response.getEntity().toString();
      assertTrue(entity.contains("\"accessManagement\":\"" + AccessManagement.OPEN.value() + "\""));
      assertTrue(
          entity.contains("\"dataLocation\":\"" + DataLocation.NOT_DETERMINED.value() + "\""));
      // The update endpoint reads the registration with Jackson, so a read document must parse
      // there.
      DatasetRegistrationSchemaV1 parsed =
          new ObjectMapper().readValue(entity, DatasetRegistrationSchemaV1.class);
      assertEquals(
          AccessManagement.OPEN, parsed.getConsentGroups().getFirst().getAccessManagement());
    }
  }

  @Test
  void testGetRegistrationFromStudyNoDatasets() {
    Study study = createMockStudy();
    // No stub for the datasets read, so it answers with an empty list.
    when(datasetService.findStudyByIdForRead(user, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(user);

    try (var response = resource.getRegistrationFromStudy(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetRegistrationFromStudyNotFound() {
    Study study = createMockStudy();
    when(datasetService.findStudyByIdForRead(duosUser.getUser(), study.getStudyId()))
        .thenThrow(new NotFoundException());

    try (var response = resource.getRegistrationFromStudy(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetRegistrationFromStudyNotPublicGeneralUser() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User generalUser = new User();
    generalUser.setUserId(randomInt(1000, 1100));
    when(duosUser.getUser()).thenReturn(generalUser);
    when(datasetService.findStudyByIdForRead(generalUser, study.getStudyId()))
        .thenThrow(new NotFoundException("Study not found"));

    try (var response = resource.getRegistrationFromStudy(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetRegistrationFromStudyNotPublicCreateUser() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User createUser = new User();
    createUser.setUserId(study.getCreateUserId());
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudyByIdForRead(createUser, study.getStudyId())).thenReturn(study);

    try (var response = resource.getRegistrationFromStudy(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        DataResourceTestData.registrationWithMalformedJson,
        DataResourceTestData.registrationWithStudyName,
        DataResourceTestData.registrationWithDataSubmitterUserId,
        DataResourceTestData.registrationWithExistingCGDataUse,
        DataResourceTestData.registrationWithExistingCG
      })
  void testUpdateStudyByRegistrationInvalidInput(String input) {
    Study study = createMockStudy();
    // for DataResourceTestData.registrationWithExistingCG, manipulate the dataset ids to simulate
    // a dataset deletion
    if (input.equals(DataResourceTestData.registrationWithExistingCG)) {
      Gson gson = GsonUtil.gsonBuilderWithAdapters().create();
      DatasetRegistrationSchemaV1 schemaV1 =
          gson.fromJson(input, DatasetRegistrationSchemaV1.class);
      List<Integer> datasetIds =
          schemaV1.getConsentGroups().stream().map(ConsentGroup::getDatasetId).toList();
      study.addDatasetIds(Set.of(datasetIds.getFirst() + 1));
    }
    User createUser = new User();
    createUser.setUserId(study.getCreateUserId());
    createUser.setEmail("creator@test.com");
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(createUser, study)).thenReturn(true);

    try (var response =
        resource.updateStudyByRegistration(duosUser, null, study.getStudyId(), input)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testUpdateStudyByRegistrationCreatorOrCustodian() {
    String input = DataResourceTestData.validRegistration;
    Study study = createMockStudy();
    Gson gson = GsonUtil.gsonBuilderWithAdapters().create();
    DatasetRegistrationSchemaV1 schemaV1 = gson.fromJson(input, DatasetRegistrationSchemaV1.class);
    Set<Integer> datasetIds =
        schemaV1.getConsentGroups().stream()
            .map(ConsentGroup::getDatasetId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    study.getDatasetIds().clear();
    study.addDatasetIds(datasetIds);
    User createUser = new User();
    createUser.setUserId(study.getCreateUserId());
    createUser.setEmail("creator@test.com");
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(createUser, study)).thenReturn(true);

    try (var response =
        resource.updateStudyByRegistration(duosUser, null, study.getStudyId(), input)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testUpdateStudyByRegistrationRejectsConsentGroupRename() {
    String input = DataResourceTestData.REGISTRATION_RENAME_EXISTING_CONSENT_GROUP;
    Study study = createMockStudy();

    // Give the study a real, hydrated existing dataset (as datasetService.findStudyDatasets would
    // return) whose stored name differs from the name submitted in the update payload for the
    // same datasetId.
    Dataset existingDataset = new Dataset();
    existingDataset.setDatasetId(1);
    existingDataset.setName("Original Consent Group Name");
    study.getDatasetIds().clear();
    study.addDatasetIds(Set.of(1));

    User createUser = new User();
    createUser.setUserId(study.getCreateUserId());
    createUser.setEmail("creator@test.com");
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(createUser, study)).thenReturn(true);
    when(datasetService.findStudyDatasets(createUser, study)).thenReturn(List.of(existingDataset));

    try (var response =
        resource.updateStudyByRegistration(duosUser, null, study.getStudyId(), input)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testUpdateStudyByRegistrationStudyNotFound() throws Exception {
    when(datasetService.findStudy(1)).thenReturn(null);

    try (var response =
        resource.updateStudyByRegistration(
            duosUser, null, 1, DataResourceTestData.validRegistration)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
      verify(datasetRegistrationService, never())
          .updateStudyFromRegistration(any(), any(), any(), any());
    }
  }

  @Test
  void testUpdateStudyByRegistrationAdmin() {
    String input = DataResourceTestData.validRegistration;
    Study study = createMockStudy();
    Gson gson = GsonUtil.gsonBuilderWithAdapters().create();
    DatasetRegistrationSchemaV1 schemaV1 = gson.fromJson(input, DatasetRegistrationSchemaV1.class);
    Set<Integer> datasetIds =
        schemaV1.getConsentGroups().stream()
            .map(ConsentGroup::getDatasetId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    study.getDatasetIds().clear();
    study.addDatasetIds(datasetIds);
    User createUser = new User();
    createUser.setUserId(study.getCreateUserId());
    createUser.setEmail("creator@test.com");
    createUser.addRole(UserRoles.Admin());
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(createUser, study)).thenReturn(true);

    try (var response =
        resource.updateStudyByRegistration(duosUser, null, study.getStudyId(), input)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testUpdateStudyByRegistrationNotCreatorOrAdmin() {
    String input = DataResourceTestData.validRegistration;
    Study study = createMockStudy();
    Gson gson = GsonUtil.gsonBuilderWithAdapters().create();
    DatasetRegistrationSchemaV1 schemaV1 = gson.fromJson(input, DatasetRegistrationSchemaV1.class);
    Set<Integer> datasetIds =
        schemaV1.getConsentGroups().stream()
            .map(ConsentGroup::getDatasetId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    study.getDatasetIds().clear();
    study.addDatasetIds(datasetIds);
    User createUser = new User();
    createUser.setUserId(study.getCreateUserId() + 100);
    createUser.setEmail("chair@test.com");
    createUser.addRole(UserRoles.Chairperson());
    when(duosUser.getUser()).thenReturn(createUser);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(createUser, study)).thenReturn(false);

    try (var response =
        resource.updateStudyByRegistration(duosUser, null, study.getStudyId(), input)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testDeleteStudyById() {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(admin);

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      verify(datasetService).deleteStudy(study, admin);
    }
  }

  @Test
  void testDeleteStudyByIdNotFound() throws Exception {
    Study study = createMockStudy();

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
      verify(datasetService, never()).deleteStudy(any(), any());
    }
  }

  @Test
  void testDeleteStudyByIdNonCreatorNonAdmin() throws Exception {
    Study study = createMockStudy();
    User chair = new User();
    chair.setChairpersonRole();
    chair.setUserId(study.getCreateUserId() + 1);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(chair);

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
      verify(datasetService, never()).deleteStudy(any(), any());
    }
  }

  @Test
  void testDeleteStudyByIdNotDeletable() throws Exception {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(admin);
    // The service decides deletability against every dataset in the study.
    doThrow(new BadRequestException("Study has datasets that are in use and cannot be deleted."))
        .when(datasetService)
        .deleteStudy(study, admin);

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testDeleteStudyByIdNullDatasets() throws Exception {
    Study study = new Study();
    study.setStudyId(1);
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(admin);

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      verify(datasetService).deleteStudy(study, admin);
    }
  }

  @Test
  void testDeleteStudyByIdNoDatasets() throws Exception {
    Study study = createMockStudy();
    study.getDatasetIds().clear();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(admin);

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      verify(datasetService).deleteStudy(study, admin);
    }
  }

  @Test
  void testDeleteStudyByIdDeleteFailure() throws Exception {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(admin);
    doThrow(new RuntimeException()).when(datasetService).deleteStudy(study, admin);

    try (var response = resource.deleteStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
  }

  /*
   * Study mock
   */
  private Study createMockStudy() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(100);
    dataset.setAlias(10);
    dataset.setDatasetIdentifier();
    dataset.setDacId(1);
    dataset.setDataUse(new DataUse());

    Study study = new Study();
    study.setName(randomAlphabetic(10));
    study.setDescription(randomAlphabetic(20));
    study.setStudyId(12345);
    study.setPiName(randomAlphabetic(10));
    study.setDataTypes(List.of(randomAlphabetic(10)));
    study.setCreateUserId(9);
    study.setCreateUserEmail(randomAlphabetic(10));
    study.setPublicVisibility(true);
    study.addDatasetIds(Set.of(dataset.getDatasetId()));

    StudyProperty phenotypeProperty = new StudyProperty();
    phenotypeProperty.setKey("phenotypeIndication");
    phenotypeProperty.setType(PropertyType.String);
    phenotypeProperty.setValue(randomAlphabetic(10));

    StudyProperty speciesProperty = new StudyProperty();
    speciesProperty.setKey("species");
    speciesProperty.setType(PropertyType.String);
    speciesProperty.setValue(randomAlphabetic(10));

    StudyProperty dataCustodianEmailProperty = new StudyProperty();
    dataCustodianEmailProperty.setKey("dataCustodianEmail");
    dataCustodianEmailProperty.setType(PropertyType.Json);
    dataCustodianEmailProperty.setValue(List.of(randomAlphabetic(10)));

    study.addProperties(phenotypeProperty, speciesProperty, dataCustodianEmailProperty);

    DatasetProperty accessManagementProp = new DatasetProperty();
    accessManagementProp.setSchemaProperty("accessManagement");
    accessManagementProp.setPropertyType(PropertyType.String);
    accessManagementProp.setPropertyValue(AccessManagement.OPEN.value());

    DatasetProperty dataLocationProp = new DatasetProperty();
    dataLocationProp.setSchemaProperty("dataLocation");
    dataLocationProp.setPropertyType(PropertyType.String);
    dataLocationProp.setPropertyValue(DataLocation.NOT_DETERMINED.value());

    DatasetProperty numParticipantsProp = new DatasetProperty();
    numParticipantsProp.setSchemaProperty("numberOfParticipants");
    numParticipantsProp.setPropertyType(PropertyType.Number);
    numParticipantsProp.setPropertyValue(20);

    dataset.setProperties(Set.of(accessManagementProp, dataLocationProp, numParticipantsProp));
    mockDatasets = new ArrayList<>(List.of(dataset));

    return study;
  }

  @Test
  void testCheckPublicVisibilityForUser_PublicStudy_ApprovedRole() {
    Study study = createMockStudy();
    study.setPublicVisibility(true);
    User approvedUser = new User();
    approvedUser.setUserId(study.getCreateUserId());
    when(datasetService.findStudyByIdForRead(approvedUser, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(approvedUser);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testCheckPublicVisibilityForUser_PublicStudy_NoApprovedRole() {
    Study study = createMockStudy();
    study.setPublicVisibility(true);
    User generalUser = new User();
    generalUser.setUserId(randomInt(1000, 1100));
    when(datasetService.findStudyByIdForRead(generalUser, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(generalUser);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testCheckPublicVisibilityForUser_PrivateStudy_Creator() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User creator = new User();
    creator.setUserId(study.getCreateUserId());
    when(datasetService.findStudyByIdForRead(creator, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(creator);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testCheckPublicVisibilityForUser_PrivateStudy_Custodian() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User custodian = new User();
    custodian.setUserId(randomInt(1000, 1100));
    when(datasetService.findStudyByIdForRead(custodian, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(custodian);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testCheckPublicVisibilityForUser_PrivateStudy_Admin() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User admin = new User();
    admin.setUserId(randomInt(1000, 1100));
    admin.setAdminRole();
    when(datasetService.findStudyByIdForRead(admin, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(admin);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testCheckPublicVisibilityForUser_PrivateStudy_NoApprovedRole() {
    Study study = createMockStudy();
    study.setPublicVisibility(false);
    User generalUser = new User();
    generalUser.setUserId(randomInt(1000, 1100));
    when(datasetService.findStudyByIdForRead(generalUser, study.getStudyId()))
        .thenThrow(new NotFoundException("Study not found"));
    when(duosUser.getUser()).thenReturn(generalUser);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  // A study whose public_visibility is NULL (the column is nullable) reads as "not public".
  // An approved user still sees it; anyone else gets a 404 rather than the 500 this used to
  // produce by unboxing the null before checking the role.
  @Test
  void testCheckPublicVisibilityForUser_PublicVisibilityNull() {
    Study study = createMockStudy();
    study.setPublicVisibility(null);
    User approvedUser = new User();
    approvedUser.setUserId(study.getCreateUserId());
    when(datasetService.findStudyByIdForRead(approvedUser, study.getStudyId())).thenReturn(study);
    when(duosUser.getUser()).thenReturn(approvedUser);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testCheckPublicVisibilityForUser_PublicVisibilityNull_NoApprovedRole() {
    Study study = createMockStudy();
    study.setPublicVisibility(null);
    User generalUser = new User();
    generalUser.setUserId(randomInt(1000, 1100));
    when(datasetService.findStudyByIdForRead(generalUser, study.getStudyId()))
        .thenThrow(new NotFoundException("Study not found"));
    when(duosUser.getUser()).thenReturn(generalUser);

    try (var response = resource.getStudyById(duosUser, study.getStudyId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testPatchStudyById() {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.verifyStudyVisibilityAccess(study, admin)).thenReturn(study);
    // The PATCH gate additionally requires ownership of this study, not merely a
    // study-editing role plus read visibility.
    when(datasetService.isCreatorCustodianOrAdmin(admin, study)).thenReturn(true);
    when(duosUser.getUser()).thenReturn(admin);
    String patchJson =
        """
            {
              "name": "Updated Study Name"
            }
            """;
    StudyPatch studyPatch = GsonUtil.getInstance().fromJson(patchJson, StudyPatch.class);
    when(datasetService.patchStudy(study.getStudyId(), duosUser.getUser(), studyPatch))
        .thenReturn(study);
    try (var response = resource.patchStudyById(duosUser, study.getStudyId(), patchJson)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  /**
   * The role gate on the endpoint only says the caller holds a study-editing role somewhere in
   * DUOS. A publicly visible study is readable by everyone, so read visibility cannot stand in for
   * write authorization: patching it still requires being its creator, a custodian, or an admin.
   */
  @Test
  void testPatchStudyByIdForbiddenForNonOwnerOfPublicStudy() {
    Study study = createMockStudy();
    User chairperson = new User();
    chairperson.setUserId(study.getCreateUserId() + 1);
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(chairperson, study)).thenReturn(false);
    when(duosUser.getUser()).thenReturn(chairperson);
    String patchJson =
        """
            {
              "piOrcid": "0000-0002-1825-0097"
            }
            """;
    try (var response = resource.patchStudyById(duosUser, study.getStudyId(), patchJson)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
    verify(datasetService, never()).patchStudy(any(), any(), any());
  }

  /**
   * Deleting an institution nulls study.pi_institution_id through the foreign key without any
   * patch, leaving the legacy piInstitution property behind - and SchemaFromStudy falls back to
   * that property whenever the column is null, so the deleted institution resurfaces in the next
   * registration payload. Clearing it is a patch of {"piInstitutionId": null}, which changes no
   * stored value. That must not be answered with 304, or the property can never be retired.
   */
  @Test
  void testPatchStudyByIdRetiresTheLegacyInstitutionPropertyWhenTheColumnIsAlreadyNull() {
    Study study = createMockStudy();
    study.setPiInstitution(null);
    StudyProperty legacy = new StudyProperty();
    legacy.setKey("piInstitution");
    legacy.setType(PropertyType.Number);
    legacy.setValue(7);
    study.addProperties(legacy);

    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.verifyStudyVisibilityAccess(study, admin)).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(admin, study)).thenReturn(true);
    when(duosUser.getUser()).thenReturn(admin);
    when(datasetService.patchStudy(eq(study.getStudyId()), eq(admin), any())).thenReturn(study);

    try (var response =
        resource.patchStudyById(duosUser, study.getStudyId(), "{\"piInstitutionId\": null}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(datasetService).patchStudy(eq(study.getStudyId()), eq(admin), any());
  }

  /** With no legacy property there is nothing to retire, so the same patch is still 304. */
  @Test
  void testPatchStudyByIdStillNotModifiedWithoutTheLegacyProperty() {
    Study study = createMockStudy();
    study.setPiInstitution(null);

    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.verifyStudyVisibilityAccess(study, admin)).thenReturn(study);
    when(datasetService.isCreatorCustodianOrAdmin(admin, study)).thenReturn(true);
    when(duosUser.getUser()).thenReturn(admin);

    try (var response =
        resource.patchStudyById(duosUser, study.getStudyId(), "{\"piInstitutionId\": null}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_MODIFIED, response.getStatus());
    }
  }

  @Test
  void testPatchStudyByIdNotFound() {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(null);
    try (var response = resource.patchStudyById(duosUser, study.getStudyId(), "{}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testPatchStudyByIdNotModified() {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.verifyStudyVisibilityAccess(study, admin)).thenReturn(study);
    // The PATCH gate additionally requires ownership of this study, not merely a
    // study-editing role plus read visibility.
    when(datasetService.isCreatorCustodianOrAdmin(admin, study)).thenReturn(true);
    when(duosUser.getUser()).thenReturn(admin);
    try (var response = resource.patchStudyById(duosUser, study.getStudyId(), "{}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_MODIFIED, response.getStatus());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{ invalid json }",
        "{ \"unknownField\": \"some value\" }",
        "{ \"name\": 12345 }",
        "{ \"studyType\": \"not a study type\" }",
        "{ \"publicVisibility\": \"not a boolean\" }",
        "{ \"publicVisibility\": \"true\" }",
        "{ \"publicVisibility\": \"false\" }"
      })
  void testPatchStudyByIdInvalidPatch(String json) {
    Study study = createMockStudy();
    User admin = new User();
    admin.setAdminRole();
    admin.setUserId(study.getCreateUserId());
    when(datasetService.findStudy(study.getStudyId())).thenReturn(study);
    when(datasetService.verifyStudyVisibilityAccess(study, admin)).thenReturn(study);
    // The PATCH gate additionally requires ownership of this study, not merely a
    // study-editing role plus read visibility.
    when(datasetService.isCreatorCustodianOrAdmin(admin, study)).thenReturn(true);
    when(duosUser.getUser()).thenReturn(admin);
    try (var response = resource.patchStudyById(duosUser, study.getStudyId(), json)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testSyncAllStudyAssetsIsAdminOnly() throws NoSuchMethodException {
    RolesAllowed roles =
        StudyResource.class
            .getMethod(
                "syncAllStudyAssets", DuosUser.class, String.class, String.class, String.class)
            .getAnnotation(RolesAllowed.class);
    assertEquals(List.of(Resource.ADMIN), List.of(roles.value()));
  }

  @Test
  void testSyncAllStudyAssetsPassesSince() {
    when(duosUser.getUser()).thenReturn(user);
    Instant since = Instant.parse("2026-10-30T18:00:00Z");
    StreamingOutput results = output -> {};
    when(datasetService.syncAllStudyAssets(user, since, 7, 20)).thenReturn(results);
    try (var response = resource.syncAllStudyAssets(duosUser, "2026-10-30T18:00:00Z", "7", "20")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(results, response.getEntity());
      assertEquals("application/x-ndjson", response.getMediaType().toString());
    }
  }

  @Test
  void testSyncAllStudyAssetsWithoutSinceSyncsEveryStudy() {
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.syncAllStudyAssets(user, null, 0, 20)).thenReturn(output -> {});
    try (var response = resource.syncAllStudyAssets(duosUser, null, null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testSyncAllStudyAssetsAnswers500WhenTheStudiesCannotBeListed() {
    when(duosUser.getUser()).thenReturn(user);
    when(datasetService.syncAllStudyAssets(user, null, 0, 20))
        .thenThrow(new IllegalStateException("db down"));
    try (var response = resource.syncAllStudyAssets(duosUser, null, null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
  }

  @Test
  void testSyncAllStudyAssetsRejectsAMalformedSince() {
    when(duosUser.getUser()).thenReturn(user);
    try (var response = resource.syncAllStudyAssets(duosUser, "yesterday", null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
    verify(datasetService, never()).syncAllStudyAssets(any(), any(), anyInt(), anyInt());
  }

  @Test
  void testSyncAllStudyAssetsRejectsALimitOutOfRange() {
    try (var tooSmall = resource.syncAllStudyAssets(duosUser, null, null, "0");
        var tooLarge = resource.syncAllStudyAssets(duosUser, null, null, "101")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, tooSmall.getStatus());
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, tooLarge.getStatus());
    }
    verify(datasetService, never()).syncAllStudyAssets(any(), any(), anyInt(), anyInt());
  }

  @Test
  void testSyncAllStudyAssetsRejectsANonIntegerPageParameter() {
    try (var badLimit = resource.syncAllStudyAssets(duosUser, null, null, "all");
        var badCursor = resource.syncAllStudyAssets(duosUser, null, "first", null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, badLimit.getStatus());
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, badCursor.getStatus());
    }
    verify(datasetService, never()).syncAllStudyAssets(any(), any(), anyInt(), anyInt());
  }
}
