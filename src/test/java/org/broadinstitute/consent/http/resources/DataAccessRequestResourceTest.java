package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.api.client.http.HttpStatusCodes;
import com.google.cloud.storage.BlobId;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.cloudstore.GCSService;
import org.broadinstitute.consent.http.cloudstore.UploadTooLargeException;
import org.broadinstitute.consent.http.enumeration.DarDocumentDeletionReason;
import org.broadinstitute.consent.http.enumeration.DarDocumentType;
import org.broadinstitute.consent.http.enumeration.DarStatus;
import org.broadinstitute.consent.http.enumeration.ElectionStatus;
import org.broadinstitute.consent.http.enumeration.ElectionType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.exceptions.SubmittedDARCannotBeEditedException;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.CloseoutSupplement;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetDaaSnapshot;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Election;
import org.broadinstitute.consent.http.models.LibraryCard;
import org.broadinstitute.consent.http.models.SubmissionApproval;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.service.DaaService;
import org.broadinstitute.consent.http.service.DacService;
import org.broadinstitute.consent.http.service.DarCollectionService;
import org.broadinstitute.consent.http.service.DataAccessRequestService;
import org.broadinstitute.consent.http.service.DatasetService;
import org.broadinstitute.consent.http.service.MatchService;
import org.broadinstitute.consent.http.service.UserService;
import org.broadinstitute.consent.http.service.dao.DataAccessRequestServiceDAO.DocumentSave;
import org.broadinstitute.consent.http.util.ComplianceLogger;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.glassfish.jersey.server.ContainerRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DataAccessRequestResourceTest extends AbstractTestHelper {

  private final AuthUser authUser = new AuthUser("test@test.com");
  private final AuthUser adminUser = new AuthUser("admin@test.com");
  private final AuthUser chairpersonUser = new AuthUser("chariperson@test.com");
  private final AuthUser memberUser = new AuthUser("member@test.com");
  private final AuthUser anotherUser = new AuthUser("bob@test.com");
  private final List<UserRole> roles = Collections.singletonList(UserRoles.Researcher());
  private final List<UserRole> adminRoles = Collections.singletonList(UserRoles.Admin());
  private final List<UserRole> chairpersonRoles =
      Collections.singletonList(UserRoles.Chairperson());
  private final List<UserRole> memberRoles = Collections.singletonList(UserRoles.Member());
  private final User user = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
  private final DuosUser duosUser = new DuosUser(authUser, user);
  private final User admin =
      new User(2, adminUser.getEmail(), "Admin user", new Date(), adminRoles);
  private final User chairperson =
      new User(3, chairpersonUser.getEmail(), "Chairperson user", new Date(), chairpersonRoles);
  private final User member =
      new User(4, memberUser.getEmail(), "Member user", new Date(), memberRoles);
  private final User bob = new User(5, anotherUser.getEmail(), "Bob", new Date(), roles);
  @Mock private DaaService daaService;
  @Mock private DacService dacService;
  @Mock private DataAccessRequestService dataAccessRequestService;
  @Mock private MatchService matchService;
  @Mock private GCSService gcsService;
  @Mock private UserService userService;
  @Mock private DatasetService datasetService;
  @Mock private DarCollectionService darCollectionService;
  @Mock private ContainerRequest request;
  @Mock private UriInfo info;
  @Mock private UriBuilder builder;
  @Mock private User mockUser;
  private DataAccessRequestResource resource;

  @BeforeEach
  void initResource() {
    user.setLibraryCard(new LibraryCard());
    try {
      resource =
          new DataAccessRequestResource(
              daaService,
              dacService,
              dataAccessRequestService,
              gcsService,
              userService,
              datasetService,
              matchService,
              darCollectionService);
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }
  }

  @Test
  void testCreateDataAccessRequest() {
    User userWithCards = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
    userWithCards.setLibraryCard(new LibraryCard());
    DuosUser duosUserWithCards = new DuosUser(authUser, userWithCards);
    try {
      DataAccessRequest dar = new DataAccessRequest();
      dar.setReferenceId(UUID.randomUUID().toString());
      dar.setCollectionId(1);
      DataAccessRequestData data = new DataAccessRequestData();
      data.setReferenceId(dar.getReferenceId());
      dar.setData(data);
      when(dataAccessRequestService.createDataAccessRequest(any(), any(), any())).thenReturn(dar);
      doNothing().when(matchService).reprocessMatchesForPurpose(any());
      doNothing().when(darCollectionService).createElectionsForNewDarCollection(any());
      doNothing().when(darCollectionService).sendNewDARCollectionMessage(any());
      when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
      when(info.getRequestUriBuilder()).thenReturn(builder);
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }

    try (var response = resource.createDataAccessRequest(duosUserWithCards, request, info, "")) {
      assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
    }
  }

  // The DAR is submitted once createDataAccessRequest returns: a failure in a later step must not
  // answer an error, or the researcher would submit it again.
  @Test
  void testCreateDataAccessRequestIsCreatedWhenMatchingFails() {
    DataAccessRequest dar = mockSubmittedDar();
    doThrow(new RuntimeException("matching failed"))
        .when(matchService)
        .reprocessMatchesForPurpose(dar.getReferenceId());
    when(datasetService.findDatasetsByIds(any(), any())).thenReturn(List.of());

    assertDarCreated(dar);
    verify(datasetService).findDatasetsByIds(any(), any());
  }

  @Test
  void testCreateDataAccessRequestIsCreatedWhenTheDatasetLookupFails() {
    DataAccessRequest dar = mockSubmittedDar();
    when(datasetService.findDatasetsByIds(any(), any()))
        .thenThrow(new RuntimeException("lookup failed"));

    assertDarCreated(dar);
  }

  @Test
  void testCreateDataAccessRequestIsCreatedWhenTheComplianceLogFails() {
    DataAccessRequest dar = mockSubmittedDar();
    when(datasetService.findDatasetsByIds(any(), any())).thenReturn(List.of());
    try (var complianceLogger = mockStatic(ComplianceLogger.class)) {
      complianceLogger
          .when(() -> ComplianceLogger.logDARSubmission(any(), any(), any(), anyInt()))
          .thenThrow(new RuntimeException("log failed"));

      assertDarCreated(dar);
      complianceLogger.verify(
          () -> ComplianceLogger.logDARSubmission(any(), any(), any(), anyInt()));
    }
  }

  private DataAccessRequest mockSubmittedDar() {
    DataAccessRequest dar = new DataAccessRequest();
    dar.setReferenceId(UUID.randomUUID().toString());
    dar.setCollectionId(1);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setReferenceId(dar.getReferenceId());
    dar.setData(data);
    when(dataAccessRequestService.createDataAccessRequest(any(), any(), any())).thenReturn(dar);
    when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
    when(info.getRequestUriBuilder()).thenReturn(builder);
    return dar;
  }

  private void assertDarCreated(DataAccessRequest dar) {
    User userWithCards = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
    userWithCards.setLibraryCard(new LibraryCard());
    try (var response =
        resource.createDataAccessRequest(
            new DuosUser(authUser, userWithCards), request, info, "")) {
      assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
      assertEquals(dar.getReferenceId(), ((Map<?, ?>) response.getEntity()).get("referenceId"));
    }
    verify(matchService).reprocessMatchesForPurpose(dar.getReferenceId());
  }

  @Test
  void testCreateDataAccessRequestConflict() {
    doThrow(new ConsentConflictException("Elections present"))
        .when(dataAccessRequestService)
        .createDataAccessRequest(any(), any(), any());

    try (var response = resource.createDataAccessRequest(duosUser, request, info, "")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CONFLICT, response.getStatus());
    }
    verify(darCollectionService, never()).createElectionsForNewDarCollection(any());
  }

  @Test
  void testCreateDataAccessRequestWithSubmittedDAR() {
    User userWithCards = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
    userWithCards.setLibraryCard(new LibraryCard());
    DuosUser duosUserWithCards = new DuosUser(authUser, userWithCards);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setReferenceId(UUID.randomUUID().toString());
    dar.setCollectionId(1);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setReferenceId(dar.getReferenceId());
    dar.setData(data);
    dar.setSubmissionDate(Timestamp.from(Instant.now()));
    doThrow(new SubmittedDARCannotBeEditedException())
        .when(dataAccessRequestService)
        .createDataAccessRequest(any(), any(), any());

    try (var response = resource.createDataAccessRequest(duosUserWithCards, request, info, "")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, response.getStatus());
      org.broadinstitute.consent.http.models.Error error =
          (org.broadinstitute.consent.http.models.Error) response.getEntity();
      assertEquals(SubmittedDARCannotBeEditedException.MESSAGE, error.message());
    }
  }

  @Test
  void testCreateDataAccessRequestWithoutValidERACommons() {
    User userWithCards = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
    userWithCards.setLibraryCard(new LibraryCard());
    DuosUser duosUserWithCards = new DuosUser(authUser, userWithCards);
    doThrow(new BadRequestException())
        .when(dataAccessRequestService)
        .createDataAccessRequest(eq(user), any(), any());

    try (var response = resource.createDataAccessRequest(duosUserWithCards, request, info, "")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(generateDataAccessRequest());

    Response response = resource.getByReferenceId(new DuosUser(authUser, user), "");
    assertEquals(200, response.getStatus());
  }

  @Test
  void testGetByReferenceIdForbidden() {
    DuosUser mockedDuosUser = new DuosUser(authUser, mockUser);
    when(mockUser.getUserId()).thenReturn(user.getUserId() + 1);
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId("id")).thenReturn(dar);

    try (Response response = resource.getByReferenceId(mockedDuosUser, "id")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"ADMIN", "CHAIRPERSON", "MEMBER", "SIGNINGOFFICIAL"})
  void testGetByReferenceIdAllowedRoles(UserRoles role) {
    UserRole userRole = new UserRole(role.getRoleId(), role.getRoleName());
    User roleUser = new User(1, authUser.getEmail(), "Display Name", new Date(), List.of(userRole));
    roleUser.setInstitutionId(7);
    // Set the DAR create user to be a different user from the roleUser
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(roleUser.getUserId() + 1);
    dar.setDatasetIds(List.of(10));
    when(dataAccessRequestService.findByReferenceId("id")).thenReturn(dar);

    // CHAIRPERSON / MEMBER: user must be in a DAC governing a DAR dataset
    Dac relevantDac = new Dac();
    relevantDac.setChairpersons(List.of(roleUser));
    relevantDac.setMembers(List.of(roleUser));
    lenient().when(dacService.findByDatasetId(any())).thenReturn(Set.of(relevantDac));

    // SIGNINGOFFICIAL: creator must share the same institution
    User creator = new User(dar.getUserId(), "creator@test.com", "Creator", new Date(), roles);
    creator.setInstitutionId(7);
    lenient().when(userService.findUserById(dar.getUserId())).thenReturn(creator);

    Response response = resource.getByReferenceId(new DuosUser(authUser, roleUser), "id");
    assertEquals(200, response.getStatus());
  }

  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"ALUMNI", "DATASUBMITTER", "ITDIRECTOR", "SERVICE_ACCOUNT", "RESEARCHER"})
  void testGetByReferenceIdDisallowedRoles(UserRoles role) {
    UserRole userRole = new UserRole(role.getRoleId(), role.getRoleName());
    User roleUser = new User(1, authUser.getEmail(), "Display Name", new Date(), List.of(userRole));
    DuosUser duosRoleUser = new DuosUser(authUser, roleUser);
    // Set the DAR create user to be a different user from the roleUser
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(roleUser.getUserId() + 1);
    when(dataAccessRequestService.findByReferenceId("id")).thenReturn(dar);

    try (Response response = resource.getByReferenceId(duosRoleUser, "id")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testUpdateByReferenceId() {
    DataAccessRequest dar = generateDataAccessRequest();
    user.setLibraryCard(new LibraryCard());
    try {
      when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
      when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList())).thenReturn(dar);
      doNothing().when(matchService).reprocessMatchesForPurpose(any());
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }

    try (var response = resource.updateByReferenceId(duosUser, "", "{}")) {
      assertEquals(200, response.getStatus());
    }
  }

  @Test
  void testUpdateByReferenceIdForbidden() {
    User invalidUser = new User(1000, authUser.getEmail(), "Display Name", new Date());
    DuosUser invalidDuosUser = new DuosUser(authUser, invalidUser);
    DataAccessRequest dar = generateDataAccessRequest();
    try {
      when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }

    try (var response = resource.updateByReferenceId(invalidDuosUser, "", "{}")) {
      assertEquals(403, response.getStatus());
    }
  }

  @Test
  void testCreateDraftDataAccessRequest() {
    DataAccessRequest dar = generateDataAccessRequest();
    try {
      when(dataAccessRequestService.insertDraftDataAccessRequest(any(), any())).thenReturn(dar);
      when(builder.path(anyString())).thenReturn(builder);
      when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
      when(info.getRequestUriBuilder()).thenReturn(builder);
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }

    try (var response = resource.createDraftDataAccessRequest(duosUser, info, "")) {
      assertEquals(201, response.getStatus());
    }
  }

  @Test
  void testUpdatePartialDataAccessRequest() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList())).thenReturn(dar);

    try (var response = resource.updatePartialDataAccessRequest(duosUser, "", "{}")) {
      assertEquals(200, response.getStatus());
    }
  }

  @Test
  void testCreateDataAccessRequestIgnoresClientStatus() {
    DataAccessRequest created = generateDataAccessRequest();
    created.setCollectionId(1);
    when(dataAccessRequestService.createDataAccessRequest(any(), any(), any())).thenReturn(created);
    when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
    when(info.getRequestUriBuilder()).thenReturn(builder);

    try (var response =
        resource.createDataAccessRequest(duosUser, request, info, "{\"status\":\"Archived\"}")) {
      assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).createDataAccessRequest(any(), captor.capture(), any());
    assertNull(captor.getValue().getData().getStatus());
  }

  @Test
  void testCreateDataAccessRequestFromDraftClearsStatus() {
    DataAccessRequest draft = generateDataAccessRequest();
    draft.getData().setStatus(DarStatus.ARCHIVED.getValue());
    when(dataAccessRequestService.findByReferenceId(draft.getReferenceId())).thenReturn(draft);
    DataAccessRequest created = generateDataAccessRequest();
    created.setCollectionId(1);
    when(dataAccessRequestService.createDataAccessRequest(any(), any(), any())).thenReturn(created);
    when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
    when(info.getRequestUriBuilder()).thenReturn(builder);
    String body =
        "{\"referenceId\":\"%s\",\"status\":\"ClientValue\"}".formatted(draft.getReferenceId());

    try (var response = resource.createDataAccessRequest(duosUser, request, info, body)) {
      assertEquals(Status.CREATED.getStatusCode(), response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).createDataAccessRequest(any(), captor.capture(), any());
    assertEquals(draft.getReferenceId(), captor.getValue().getReferenceId());
    assertNull(captor.getValue().getData().getStatus());
  }

  @Test
  void testCreateDraftDataAccessRequestIgnoresClientStatus() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.insertDraftDataAccessRequest(any(), any())).thenReturn(dar);
    when(builder.path(anyString())).thenReturn(builder);
    when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
    when(info.getRequestUriBuilder()).thenReturn(builder);

    try (var response =
        resource.createDraftDataAccessRequest(duosUser, info, "{\"status\":\"ClientValue\"}")) {
      assertEquals(201, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).insertDraftDataAccessRequest(any(), captor.capture());
    assertNull(captor.getValue().getData().getStatus());
  }

  @Test
  void testUpdateByReferenceIdKeepsStoredStatus() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setStatus(DarStatus.ARCHIVED.getValue());
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());

    try (var response =
        resource.updateByReferenceId(duosUser, "", "{\"status\":\"ClientValue\"}")) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).updateByReferenceId(any(), captor.capture(), anyList());
    assertEquals(DarStatus.ARCHIVED.getValue(), captor.getValue().getData().getStatus());
  }

  @Test
  void testUpdatePartialDataAccessRequestKeepsStoredStatus() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setStatus(DarStatus.ARCHIVED.getValue());
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());

    try (var response =
        resource.updatePartialDataAccessRequest(duosUser, "", "{\"status\":\"ClientValue\"}")) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).updateByReferenceId(any(), captor.capture(), anyList());
    assertEquals(DarStatus.ARCHIVED.getValue(), captor.getValue().getData().getStatus());
  }

  @Test
  void testUpdateByReferenceIdTakesNoClientStatusWhenNoneIsStored() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());

    try (var response =
        resource.updateByReferenceId(duosUser, "", "{\"status\":\"ClientValue\"}")) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).updateByReferenceId(any(), captor.capture(), anyList());
    assertNull(captor.getValue().getData().getStatus());
  }

  // Every document field a client could send, pointing at someone else's blobs.
  private static final String PLANTED_DOCUMENTS =
      """
      {"irbDocumentLocation":"other-irb","irbDocumentName":"other-irb.pdf",
       "collaborationLetterLocation":"other-letter","collaborationLetterName":"other-letter.pdf"}
      """;

  private static final List<String> ALL_KEPT_FROM_ROW =
      Stream.of(
              List.of("status"),
              DataAccessRequestData.IRB_DOCUMENT_KEYS,
              DataAccessRequestData.COLLABORATION_LETTER_KEYS)
          .flatMap(List::stream)
          .toList();

  private DataAccessRequest darWithDocuments() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setIrbDocumentLocation("own-irb");
    dar.getData().setIrbDocumentName("own-irb.pdf");
    dar.getData().setCollaborationLetterLocation("own-letter");
    dar.getData().setCollaborationLetterName("own-letter.pdf");
    return dar;
  }

  private static void assertDocuments(DataAccessRequestData data, String irb, String letter) {
    assertEquals(irb, data.getIrbDocumentLocation());
    assertEquals(Objects.isNull(irb) ? null : irb + ".pdf", data.getIrbDocumentName());
    assertEquals(letter, data.getCollaborationLetterLocation());
    assertEquals(
        Objects.isNull(letter) ? null : letter + ".pdf", data.getCollaborationLetterName());
  }

  @Test
  void testCreateDraftDataAccessRequestIgnoresClientDocuments() {
    when(dataAccessRequestService.insertDraftDataAccessRequest(any(), any()))
        .thenReturn(generateDataAccessRequest());
    when(builder.path(anyString())).thenReturn(builder);
    when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
    when(info.getRequestUriBuilder()).thenReturn(builder);

    try (var response = resource.createDraftDataAccessRequest(duosUser, info, PLANTED_DOCUMENTS)) {
      assertEquals(201, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).insertDraftDataAccessRequest(any(), captor.capture());
    assertDocuments(captor.getValue().getData(), null, null);
  }

  @Test
  void testUpdateByReferenceIdKeepsStoredDocuments() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(darWithDocuments());
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());

    try (var response = resource.updateByReferenceId(duosUser, "", PLANTED_DOCUMENTS)) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService)
        .updateByReferenceId(any(), captor.capture(), eq(ALL_KEPT_FROM_ROW));
    assertDocuments(captor.getValue().getData(), "own-irb", "own-letter");
  }

  @Test
  void testUpdatePartialDataAccessRequestKeepsStoredDocuments() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(darWithDocuments());
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());

    try (var response = resource.updatePartialDataAccessRequest(duosUser, "", PLANTED_DOCUMENTS)) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService)
        .updateByReferenceId(any(), captor.capture(), eq(ALL_KEPT_FROM_ROW));
    assertDocuments(captor.getValue().getData(), "own-irb", "own-letter");
  }

  // duos-ui sends an empty location when a researcher removes or replaces a document.
  @Test
  void testUpdatePartialDataAccessRequestEmptyLocationRemovesDocument() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(darWithDocuments());
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());
    String body =
        """
        {"irbDocumentLocation":"","irbDocumentName":"",
         "collaborationLetterLocation":"other-letter","collaborationLetterName":"other-letter.pdf"}
        """;

    try (var response = resource.updatePartialDataAccessRequest(duosUser, "", body)) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService)
        .updateByReferenceId(
            any(),
            captor.capture(),
            eq(List.of("status", "collaborationLetterLocation", "collaborationLetterName")));
    assertDocuments(captor.getValue().getData(), null, "own-letter");
  }

  // A location planted by an edit can't make the next upload delete another DAR's document.
  @Test
  void testUploadAfterPlantedLocationDeletesOnlyTheDraftsOwnDocument() throws Exception {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(darWithDocuments());
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());
    try (var response = resource.updatePartialDataAccessRequest(duosUser, "", PLANTED_DOCUMENTS)) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> saved = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).updateByReferenceId(any(), saved.capture(), anyList());
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(saved.getValue());
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave("own-irb", saved.getValue()));
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("new-irb.pdf");
    when(formData.getType()).thenReturn("pdf");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "new-irb"));
    when(gcsService.deleteDocument(any())).thenReturn(true);

    try (var response =
        resource.uploadIrbDocument(
            duosUser, "", IOUtils.toInputStream("test", Charset.defaultCharset()), formData)) {
      assertEquals(200, response.getStatus());
    }
    verify(gcsService).deleteDocument("own-irb");
    verify(gcsService, never()).deleteDocument("other-irb");
  }

  @Test
  void testUpdatePartialDataAccessRequestTakesNoClientStatusWhenNoneIsStored() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.updateByReferenceId(any(), any(), anyList()))
        .thenReturn(generateDataAccessRequest());

    try (var response =
        resource.updatePartialDataAccessRequest(duosUser, "", "{\"status\":\"ClientValue\"}")) {
      assertEquals(200, response.getStatus());
    }
    ArgumentCaptor<DataAccessRequest> captor = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService).updateByReferenceId(any(), captor.capture(), anyList());
    assertNull(captor.getValue().getData().getStatus());
  }

  @Test
  void testUpdatePartialDataAccessRequestForbidden() {
    User invalidUser = new User(1000, authUser.getEmail(), "Display Name", new Date());
    DuosUser invalidDuosUser = new DuosUser(authUser, invalidUser);
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);

    try (var response = resource.updatePartialDataAccessRequest(invalidDuosUser, "", "{}")) {
      assertEquals(403, response.getStatus());
    }
  }

  @Test
  void testGetIrbDocument() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setIrbDocumentLocation(randomAlphabetic(10));
    dar.getData().setIrbDocumentName(randomAlphabetic(10) + ".txt");
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);

    // For non-creator chair/member: stub DAC membership so validation passes
    Dac dacWithAll = new Dac();
    dacWithAll.setChairpersons(List.of(chairperson));
    dacWithAll.setMembers(List.of(member));
    when(dacService.findByDatasetId(any())).thenReturn(Set.of(dacWithAll));

    assertEquals(
        200, resource.getIrbDocument(new DuosUser(chairpersonUser, chairperson), "").getStatus());
    assertEquals(200, resource.getIrbDocument(new DuosUser(adminUser, admin), "").getStatus());
    assertEquals(200, resource.getIrbDocument(new DuosUser(memberUser, member), "").getStatus());
    assertEquals(200, resource.getIrbDocument(new DuosUser(authUser, user), "").getStatus());
    assertEquals(403, resource.getIrbDocument(new DuosUser(anotherUser, bob), "").getStatus());
  }

  @Test
  void testGetIrbDocumentNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(generateDataAccessRequest());

    Response response = resource.getIrbDocument(new DuosUser(authUser, user), "");
    assertEquals(404, response.getStatus());
  }

  @Test
  void testGetIrbDocumentDARNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(null);

    Response response = resource.getIrbDocument(new DuosUser(authUser, user), "");
    assertEquals(404, response.getStatus());
  }

  @Test
  void testGetIrbDocumentNullOrEmptyValues() {
    Response response = resource.getIrbDocument(new DuosUser(authUser, user), "");
    assertEquals(404, response.getStatus());
  }

  @Test
  void testUploadIrbDocument() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave(null, dar));
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "name"));

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(200, response.getStatus());
  }

  // An upload over the limit is the client's error.
  @Test
  void testUploadIrbDocumentOverTheLimitIs413() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenThrow(new UploadTooLargeException(25_000_000));

    try (Response response =
        resource.uploadIrbDocument(
            duosUser, "", IOUtils.toInputStream("test", Charset.defaultCharset()), formData)) {
      assertEquals(413, response.getStatus());
    }
  }

  @Test
  void testUploadIrbDocumentDARNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(null);
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(404, response.getStatus());
  }

  @Test
  void testUploadIrbDocumentWithPreviousIrbDocument() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    dar.getData().setIrbDocumentName(randomAlphabetic(10) + ".txt");
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave(previousLocation, dar));
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "name"));
    when(gcsService.deleteDocument(any())).thenReturn(true);

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(200, response.getStatus());
    var order = inOrder(dataAccessRequestService, gcsService);
    order.verify(dataAccessRequestService).saveDocument(any(), any(), any());
    order.verify(gcsService).deleteDocument(previousLocation);
    order
        .verify(dataAccessRequestService)
        .recordDocumentDeletion(
            dar.getReferenceId(),
            DarDocumentType.IRB,
            previousLocation,
            DarDocumentDeletionReason.REPLACED,
            dar.getUserId());
  }

  // A location planted before document fields were server-managed can name a file still in use.
  @Test
  void testUploadIrbDocumentKeepsAReplacedFileSomethingElseRefersTo() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave("shared-location", dar));
    when(dataAccessRequestService.isDocumentReferenced("shared-location")).thenReturn(true);
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "new"));

    Response response =
        resource.uploadIrbDocument(
            duosUser, "", IOUtils.toInputStream("test", Charset.defaultCharset()), formData);
    assertEquals(200, response.getStatus());
    verify(gcsService, never()).deleteDocument(any());
    verify(dataAccessRequestService, never())
        .recordDocumentDeletion(any(), any(), any(), any(), any());
  }

  // Another upload committed after this one read the DAR: the row's location is the one replaced.
  @Test
  void testUploadIrbDocumentDeletesTheLocationTheRowHeld() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setIrbDocumentLocation("read-location");
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave("row-location", dar));
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "new"));

    Response response =
        resource.uploadIrbDocument(
            duosUser, "", IOUtils.toInputStream("test", Charset.defaultCharset()), formData);
    assertEquals(200, response.getStatus());
    verify(gcsService).deleteDocument("row-location");
    verify(gcsService, never()).deleteDocument("read-location");
  }

  @Test
  void testUploadIrbDocumentKeepsPreviousDocumentWhenUpdateFails() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    dar.getData().setIrbDocumentName(randomAlphabetic(10) + ".txt");
    // The second read is the cleanup's: the stored DAR still points to the previous document.
    DataAccessRequest stored = generateDataAccessRequest();
    stored.getData().setIrbDocumentLocation(previousLocation);
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar).thenReturn(stored);
    // The save is rejected, so nothing is saved.
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenThrow(new SubmittedDARCannotBeEditedException());
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenReturn(BlobId.of("bucket", "new-upload"));

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, response.getStatus());
    verify(gcsService).deleteDocument("new-upload");
    verify(gcsService, never()).deleteDocument(previousLocation);
  }

  @Test
  void testUploadIrbDocumentDeletesNewDocumentWhenTheSaveConflicts() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    // The second read is the cleanup's: the stored DAR still points to the previous document.
    DataAccessRequest stored = generateDataAccessRequest();
    stored.getData().setIrbDocumentLocation(previousLocation);
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar).thenReturn(stored);
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenThrow(new ConsentConflictException("Elections present"));
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenReturn(BlobId.of("bucket", "new-upload"));

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(HttpStatusCodes.STATUS_CODE_CONFLICT, response.getStatus());
    verify(gcsService).deleteDocument("new-upload");
    verify(gcsService, never()).deleteDocument(previousLocation);
  }

  @Test
  void testUploadIrbDocumentKeepsNewDocumentWhenTheDarCannotBeReadBack() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    // The save fails, and so does the read that would show whether it was saved.
    when(dataAccessRequestService.findByReferenceId(any()))
        .thenReturn(dar)
        .thenThrow(new IllegalStateException("database unavailable"));
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenThrow(new IllegalStateException("database unavailable"));
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenReturn(BlobId.of("bucket", "new-upload"));

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(500, response.getStatus());
    // The DAR may point to the new upload, so it stays; the previous document stays too.
    verify(gcsService, never()).deleteDocument(any());
  }

  @Test
  void testUploadIrbDocumentDeletesNewDocumentWhenTheDarIsGone() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    // The DAR was deleted while the upload ran.
    when(dataAccessRequestService.findByReferenceId(any()))
        .thenReturn(dar)
        .thenThrow(new NotFoundException("gone"));
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenThrow(new NotFoundException("gone"));
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenReturn(BlobId.of("bucket", "new-upload"));
    when(gcsService.deleteDocument("new-upload")).thenReturn(true);

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(404, response.getStatus());
    verify(gcsService).deleteDocument("new-upload");
    verify(gcsService, never()).deleteDocument(previousLocation);
    verify(dataAccessRequestService)
        .recordDocumentDeletion(
            dar.getReferenceId(),
            DarDocumentType.IRB,
            "new-upload",
            DarDocumentDeletionReason.FAILED_SAVE_CLEANUP,
            dar.getUserId());
  }

  @Test
  void testUploadIrbDocumentDeletesPreviousDocumentWhenSavedDespiteFailure() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    // The update committed, then failed (for example while restoring autocommit).
    DataAccessRequest stored = generateDataAccessRequest();
    stored.getData().setIrbDocumentLocation("new-upload");
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar).thenReturn(stored);
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenThrow(new IllegalStateException("failed after commit"));
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenReturn(BlobId.of("bucket", "new-upload"));
    when(gcsService.deleteDocument(previousLocation)).thenReturn(true);

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(500, response.getStatus());
    // The saved DAR points to the new upload, so it stays and the previous document goes.
    verify(gcsService).deleteDocument(previousLocation);
    verify(gcsService, never()).deleteDocument("new-upload");
    verify(dataAccessRequestService)
        .recordDocumentDeletion(
            dar.getReferenceId(),
            DarDocumentType.IRB,
            previousLocation,
            DarDocumentDeletionReason.REPLACED,
            dar.getUserId());
  }

  @Test
  void testUploadIrbDocumentDeletesNewDocumentWhenUpdateFails() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setIrbDocumentLocation(previousLocation);
    // The second read is the cleanup's: the stored DAR still points to the previous document.
    DataAccessRequest stored = generateDataAccessRequest();
    stored.getData().setIrbDocumentLocation(previousLocation);
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar).thenReturn(stored);
    // A database error: the update saved nothing, so nothing refers to the new upload.
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenThrow(new IllegalStateException("database error"));
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any()))
        .thenReturn(BlobId.of("bucket", "new-upload"));
    when(gcsService.deleteDocument("new-upload")).thenReturn(true);

    Response response = resource.uploadIrbDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(500, response.getStatus());
    verify(gcsService).deleteDocument("new-upload");
    verify(gcsService, never()).deleteDocument(previousLocation);
    verify(dataAccessRequestService)
        .recordDocumentDeletion(
            dar.getReferenceId(),
            DarDocumentType.IRB,
            "new-upload",
            DarDocumentDeletionReason.FAILED_SAVE_CLEANUP,
            dar.getUserId());
  }

  private Pair<InputStream, FormDataContentDisposition> mockFormDataMultiPart(String fileName) {
    String name = FilenameUtils.removeExtension(fileName);
    InputStream inputStream = IOUtils.toInputStream(name, Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    return Pair.of(inputStream, formData);
  }

  private void mockProgressReportUserAndParentDar(DataAccessRequest parentDar) {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(parentDar);
  }

  private void mockNoOpenProgressReportElections(DataAccessRequest parentDar) {
    when(dataAccessRequestService.findOpenElectionsByReferenceId(parentDar.getReferenceId()))
        .thenReturn(List.of());
  }

  // A canceled parent is refused before any document is uploaded.
  @Test
  void testPostProgressReportOnCanceledParentIsConflict() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setStatus("Canceled");
    mockProgressReportUserAndParentDar(parentDar);
    Pair<InputStream, FormDataContentDisposition> collabFile = mockFormDataMultiPart("collab.txt");

    try (var response =
        resource.postProgressReport(
            duosUser, request, "", "", collabFile.getLeft(), collabFile.getRight(), null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CONFLICT, response.getStatus());
    }
    verify(gcsService, never()).storeDocument(any(), any(), any());
    verify(dataAccessRequestService, never()).createProgressReport(any(), any(), any(), any());
  }

  @Test
  void testPostProgressReportCollabAndEthicsFiles() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);
    DataAccessRequest childDar = generateDataAccessRequest();
    when(dataAccessRequestService.createProgressReport(eq(user), any(), eq(parentDar), eq(request)))
        .thenReturn(childDar);
    // datasets retrieved for the compliance logger
    when(datasetService.findDatasetsByIds(user, childDar.getDatasetIds())).thenReturn(List.of());
    Pair<InputStream, FormDataContentDisposition> collabFile = mockFormDataMultiPart("collab.txt");
    Pair<InputStream, FormDataContentDisposition> ethicsFile = mockFormDataMultiPart("ethics.txt");

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "",
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testPostCloseoutReturnsAllDatasetsWithoutCreatingElections() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    DataAccessRequest closeout = generateDataAccessRequest();
    closeout.setParentId(parentDar.getId());
    closeout.setDatasetIds(List.of(1, 2, 3));
    closeout.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("Completed"), "", 2));
    when(dataAccessRequestService.createProgressReport(eq(user), any(), eq(parentDar), eq(request)))
        .thenReturn(closeout);
    when(datasetService.findDatasetsByIds(user, List.of(1, 2, 3))).thenReturn(List.of());

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "synthetic-parent",
            "{\"datasetIds\":[1],\"closeoutSupplement\":{\"reasons\":[\"Completed\"],\"signingOfficialId\":2}}",
            null,
            null,
            null,
            null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(List.of(1.0, 2.0, 3.0), ((Map<?, ?>) response.getEntity()).get("datasetIds"));
    }
    verify(darCollectionService, never()).createElectionsForNewDarCollection(any());
    // A closeout cancels open elections rather than being rejected by them.
    verify(dataAccessRequestService, never()).findOpenElectionsByReferenceId(any());
  }

  @Test
  void testPostProgressReportDifferentUser() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setUserId(2);
    mockProgressReportUserAndParentDar(parentDar);
    Pair<InputStream, FormDataContentDisposition> collabFile = mockFormDataMultiPart("collab.txt");
    Pair<InputStream, FormDataContentDisposition> ethicsFile = mockFormDataMultiPart("ethics.txt");

    Response response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "",
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight());
    assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
  }

  @Test
  void testPostProgressReportMissingParentDar() {
    when(dataAccessRequestService.findByReferenceId(any())).thenThrow(NotFoundException.class);
    Pair<InputStream, FormDataContentDisposition> collabFile = mockFormDataMultiPart("collab.txt");
    Pair<InputStream, FormDataContentDisposition> ethicsFile = mockFormDataMultiPart("ethics.txt");

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "",
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testPostProgressReportInvalidJson() {
    String invalidDar = "{\"projectTitle\": \"test\", \"datasetIds\": \"invalid\"}";
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    var collabFile = mockFormDataMultiPart("collab.txt");
    var ethicsFile = mockFormDataMultiPart("ethics.txt");

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            invalidDar,
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
      assertTrue(response.getEntity().toString().contains("Unable to parse DAR from JSON string"));
    }
  }

  @Test
  void testPostProgressReportThrowsWhenNoERACommonsID() {
    doThrow(BadRequestException.class).when(userService).validateActiveERACredentials(user);

    try (var response =
        resource.postProgressReport(duosUser, request, "", "", null, null, null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testPostProgressReportWithOpenElections() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    Election election = new Election();
    election.setStatus(ElectionStatus.OPEN.getValue());
    election.setElectionType(ElectionType.DATA_ACCESS.getValue());
    election.setReferenceId(parentDar.getReferenceId());
    when(dataAccessRequestService.findOpenElectionsByReferenceId(parentDar.getReferenceId()))
        .thenReturn(List.of(election));
    var collabFile = mockFormDataMultiPart("collab.txt");
    var ethicsFile = mockFormDataMultiPart("ethics.txt");

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "",
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
      assertTrue(
          response
              .getEntity()
              .toString()
              .contains(
                  "Cannot create a progress report for a DAR with an open election: "
                      + parentDar.getReferenceId()));
    }
  }

  @Test
  void testPostProgressReportFailsWhenDAARestricted() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);
    doThrow(new ForbiddenException("DAA restriction violated"))
        .when(dataAccessRequestService)
        .createProgressReport(eq(user), any(), eq(parentDar), eq(request));

    var collabFile = mockFormDataMultiPart("collab.txt");
    var ethicsFile = mockFormDataMultiPart("ethics.txt");

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "",
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight())) {

      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }

    verify(dataAccessRequestService, times(1))
        .createProgressReport(eq(user), any(), eq(parentDar), eq(request));
  }

  @Test
  void testPostProgressReportDeletesUploadedDocumentsWhenCreationFails() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setUserId(user.getUserId());
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);

    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setCollaboratorRequired(true).build());
    when(datasetService.findDatasetById(user, 1)).thenReturn(dataset);

    InputStream collaborationInput =
        IOUtils.toInputStream("synthetic collaboration", Charset.defaultCharset());
    FormDataContentDisposition collaborationFile = mock(FormDataContentDisposition.class);
    when(collaborationFile.getFileName()).thenReturn("collaboration.txt");
    when(collaborationFile.getType()).thenReturn("text/plain");
    when(gcsService.storeDocument(any(), eq("text/plain"), any()))
        .thenReturn(BlobId.of("bucket", "uploaded-collaboration"));
    doThrow(new BadRequestException("persistence failed"))
        .when(dataAccessRequestService)
        .createProgressReport(eq(user), any(), eq(parentDar), eq(request));
    when(gcsService.deleteDocument("uploaded-collaboration")).thenReturn(true);

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "{\"datasetIds\":[1]}",
            collaborationInput,
            collaborationFile,
            null,
            null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }

    verify(gcsService).deleteDocument("uploaded-collaboration");
    ArgumentCaptor<DataAccessRequest> report = ArgumentCaptor.forClass(DataAccessRequest.class);
    verify(dataAccessRequestService)
        .createProgressReport(eq(user), report.capture(), eq(parentDar), eq(request));
    verify(dataAccessRequestService)
        .recordDocumentDeletion(
            eq(report.getValue().getReferenceId()),
            eq(DarDocumentType.COLLABORATION),
            eq("uploaded-collaboration"),
            eq(DarDocumentDeletionReason.FAILED_REPORT_CLEANUP),
            eq(user.getUserId()));
  }

  // The report committed, then a later step failed: the committed report refers to its uploads.
  @Test
  void testPostProgressReportKeepsUploadsTheCommittedReportRefersTo() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setUserId(user.getUserId());
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);
    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setCollaboratorRequired(true).build());
    when(datasetService.findDatasetById(user, 1)).thenReturn(dataset);
    FormDataContentDisposition collaborationFile = mock(FormDataContentDisposition.class);
    when(collaborationFile.getFileName()).thenReturn("collaboration.txt");
    when(collaborationFile.getType()).thenReturn("text/plain");
    when(gcsService.storeDocument(any(), eq("text/plain"), any()))
        .thenReturn(BlobId.of("bucket", "uploaded-collaboration"));
    doThrow(new IllegalStateException("read after commit failed"))
        .when(dataAccessRequestService)
        .createProgressReport(eq(user), any(), eq(parentDar), eq(request));
    when(dataAccessRequestService.isDocumentReferenced("uploaded-collaboration")).thenReturn(true);

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "{\"datasetIds\":[1]}",
            IOUtils.toInputStream("synthetic collaboration", Charset.defaultCharset()),
            collaborationFile,
            null,
            null)) {
      assertEquals(500, response.getStatus());
    }

    verify(gcsService, never()).deleteDocument(any());
  }

  // The collaboration letter uploads, then the ethics document fails: the uploaded letter goes.
  @Test
  void testPostProgressReportDeletesTheFirstUploadWhenTheSecondFails() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setUserId(user.getUserId());
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);
    Dataset dataset = new Dataset();
    dataset.setDataUse(
        new DataUseBuilder().setCollaboratorRequired(true).setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(user, 1)).thenReturn(dataset);
    FormDataContentDisposition collaborationFile = mock(FormDataContentDisposition.class);
    when(collaborationFile.getFileName()).thenReturn("collaboration.txt");
    when(collaborationFile.getType()).thenReturn("text/plain");
    FormDataContentDisposition ethicsFile = mock(FormDataContentDisposition.class);
    when(ethicsFile.getFileName()).thenReturn("ethics.pdf");
    when(ethicsFile.getType()).thenReturn("application/pdf");
    when(gcsService.storeDocument(any(), eq("text/plain"), any()))
        .thenReturn(BlobId.of("bucket", "uploaded-collaboration"));
    when(gcsService.storeDocument(any(), eq("application/pdf"), any()))
        .thenThrow(new IOException("storage unavailable"));

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "{\"datasetIds\":[1]}",
            IOUtils.toInputStream("letter", Charset.defaultCharset()),
            collaborationFile,
            IOUtils.toInputStream("ethics", Charset.defaultCharset()),
            ethicsFile)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }

    verify(gcsService).deleteDocument("uploaded-collaboration");
    verify(dataAccessRequestService, never()).createProgressReport(any(), any(), any(), any());
  }

  @Test
  void testPostProgressReportDeletesOnlyItsCopyOfTheParentDocumentWhenCreationFails()
      throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setUserId(user.getUserId());
    parentDar.getData().setIrbDocumentLocation("parent-irb");
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);
    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(user, 1)).thenReturn(dataset);
    when(gcsService.copyDocument(eq("parent-irb"), any()))
        .thenReturn(BlobId.of("bucket", "copied-irb"));
    doThrow(new BadRequestException("persistence failed"))
        .when(dataAccessRequestService)
        .createProgressReport(eq(user), any(), eq(parentDar), eq(request));

    try (var response =
        resource.postProgressReport(
            duosUser, request, "", "{\"datasetIds\":[1]}", null, null, null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }

    verify(gcsService).deleteDocument("copied-irb");
    verify(gcsService, never()).deleteDocument("parent-irb");
  }

  // The report exists once createProgressReport returns: a failure while logging it for compliance
  // must not answer an error, or the researcher would submit it again.
  @Test
  void testPostProgressReportIsCreatedWhenTheDatasetLookupFails() {
    DataAccessRequest childDar = mockCreatedProgressReport();
    when(datasetService.findDatasetsByIds(user, childDar.getDatasetIds()))
        .thenThrow(new RuntimeException("lookup failed"));

    assertProgressReportCreated(childDar);
  }

  @Test
  void testPostProgressReportIsCreatedWhenTheComplianceLogFails() {
    DataAccessRequest childDar = mockCreatedProgressReport();
    when(datasetService.findDatasetsByIds(user, childDar.getDatasetIds())).thenReturn(List.of());
    try (var complianceLogger = mockStatic(ComplianceLogger.class)) {
      complianceLogger
          .when(() -> ComplianceLogger.logDARSubmission(any(), any(), any(), anyInt()))
          .thenThrow(new RuntimeException("log failed"));

      assertProgressReportCreated(childDar);
    }
  }

  private DataAccessRequest mockCreatedProgressReport() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);
    DataAccessRequest childDar = generateDataAccessRequest();
    when(dataAccessRequestService.createProgressReport(eq(user), any(), eq(parentDar), eq(request)))
        .thenReturn(childDar);
    return childDar;
  }

  private void assertProgressReportCreated(DataAccessRequest childDar) {
    try (var response =
        resource.postProgressReport(duosUser, request, "", "", null, null, null, null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(
          childDar.getReferenceId(), ((Map<?, ?>) response.getEntity()).get("referenceId"));
    }
    verify(gcsService, never()).deleteDocument(any());
  }

  @Test
  void testPostProgressReportDelegatesToCreateProgressReport() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    mockProgressReportUserAndParentDar(parentDar);
    mockNoOpenProgressReportElections(parentDar);

    DataAccessRequest childDar = generateDataAccessRequest();
    when(dataAccessRequestService.createProgressReport(eq(user), any(), eq(parentDar), eq(request)))
        .thenReturn(childDar);

    when(datasetService.findDatasetsByIds(user, childDar.getDatasetIds())).thenReturn(List.of());

    var collabFile = mockFormDataMultiPart("collab.txt");
    var ethicsFile = mockFormDataMultiPart("ethics.txt");

    try (var response =
        resource.postProgressReport(
            duosUser,
            request,
            "",
            "",
            collabFile.getLeft(),
            collabFile.getRight(),
            ethicsFile.getLeft(),
            ethicsFile.getRight())) {

      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }

    verify(dataAccessRequestService)
        .createProgressReport(eq(user), any(), eq(parentDar), eq(request));
  }

  @Test
  void populateProgressReportWithDocuments() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setCollaborationLetterLocation("existing_collab_location");
    parentDar.getData().setIrbDocumentLocation("existing_irb_location");
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1, 2));

    Dataset dataset1 = new Dataset();
    DataUse dataUse1 =
        new DataUseBuilder().setCollaboratorRequired(true).setEthicsApprovalRequired(true).build();
    dataset1.setDataUse(dataUse1); // Both documents required
    Dataset dataset2 = new Dataset();
    DataUse dataUse2 =
        new DataUseBuilder()
            .setCollaboratorRequired(false)
            .setEthicsApprovalRequired(false)
            .build();
    dataset2.setDataUse(dataUse2); // No documents required

    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset1);
    when(datasetService.findDatasetById(mockUser, 2)).thenReturn(dataset2);

    String fileType = "text/plain";
    InputStream collabInputStream =
        IOUtils.toInputStream("collab content", Charset.defaultCharset());
    FormDataContentDisposition collabFileDetails = mock(FormDataContentDisposition.class);
    when(collabFileDetails.getFileName()).thenReturn("collab_document.txt");
    when(collabFileDetails.getType()).thenReturn(fileType);

    InputStream ethicsInputStream =
        IOUtils.toInputStream("ethics content", Charset.defaultCharset());
    FormDataContentDisposition ethicsFileDetails = mock(FormDataContentDisposition.class);
    when(ethicsFileDetails.getFileName()).thenReturn("ethics_document.txt");
    when(ethicsFileDetails.getType()).thenReturn(fileType);

    BlobId blobId = BlobId.of("bucket", "location");
    // The first byte is read to check the file isn't empty, so the stored stream wraps the upload
    // and must still hold all of its content.
    List<String> stored = new ArrayList<>();
    when(gcsService.storeDocument(any(), eq(fileType), any()))
        .thenAnswer(
            invocation -> {
              stored.add(
                  IOUtils.toString(
                      invocation.getArgument(0, InputStream.class), Charset.defaultCharset()));
              return blobId;
            });
    resource.populateProgressReportWithDocuments(
        mockUser,
        collabInputStream,
        collabFileDetails,
        ethicsInputStream,
        ethicsFileDetails,
        childDar,
        parentDar);
    assertEquals(List.of("collab content", "ethics content"), stored);
  }

  // Without a new file the report gets its own copy of the parent's document, so it can serve it
  // and a later renewal, with this report as its parent, finds it.
  @Test
  void populateProgressReportWithDocumentsCopiesTheParentDocumentsWhenNoneAreSent()
      throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setCollaborationLetterLocation("parent_collab_location");
    parentDar.getData().setCollaborationLetterName("letter.pdf");
    parentDar.getData().setIrbDocumentLocation("parent_irb_location");
    parentDar.getData().setIrbDocumentName("irb.pdf");
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));
    Dataset dataset = new Dataset();
    dataset.setDataUse(
        new DataUseBuilder().setCollaboratorRequired(true).setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);
    when(gcsService.copyDocument(eq("parent_collab_location"), any()))
        .thenReturn(BlobId.of("bucket", "copied-collab"));
    when(gcsService.copyDocument(eq("parent_irb_location"), any()))
        .thenReturn(BlobId.of("bucket", "copied-irb"));

    assertDoesNotThrow(
        () ->
            resource.populateProgressReportWithDocuments(
                mockUser, null, null, null, null, childDar, parentDar));

    verify(gcsService, never()).storeDocument(any(), any(), any());
    assertEquals("copied-collab", childDar.getData().getCollaborationLetterLocation());
    assertEquals("letter.pdf", childDar.getData().getCollaborationLetterName());
    assertEquals("copied-irb", childDar.getData().getIrbDocumentLocation());
    assertEquals("irb.pdf", childDar.getData().getIrbDocumentName());
  }

  // duos-ui sends an empty part for a document it has no file for: details without a file name.
  @Test
  void populateProgressReportWithDocumentsCopiesForAnEmptyPart() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setCollaborationLetterLocation("parent_collab_location");
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));
    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setCollaboratorRequired(true).build());
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);
    FormDataContentDisposition emptyPart = mock(FormDataContentDisposition.class);
    when(gcsService.copyDocument(eq("parent_collab_location"), any()))
        .thenReturn(BlobId.of("bucket", "copied-collab"));

    resource.populateProgressReportWithDocuments(
        mockUser,
        IOUtils.toInputStream("", Charset.defaultCharset()),
        emptyPart,
        null,
        null,
        childDar,
        parentDar);

    verify(gcsService, never()).storeDocument(any(), any(), any());
    assertEquals("copied-collab", childDar.getData().getCollaborationLetterLocation());
  }

  // Browsers don't send a size, so a real file arrives with size -1.
  @Test
  void populateProgressReportWithDocumentsAcceptsAFileWithoutASize() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));
    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);
    FormDataContentDisposition file = mock(FormDataContentDisposition.class);
    when(file.getFileName()).thenReturn("irb.pdf");
    when(file.getType()).thenReturn("application/pdf");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "new-irb"));

    resource.populateProgressReportWithDocuments(
        mockUser,
        null,
        null,
        IOUtils.toInputStream("irb", Charset.defaultCharset()),
        file,
        childDar,
        parentDar);

    assertEquals("new-irb", childDar.getData().getIrbDocumentLocation());
    verify(gcsService, never()).copyDocument(any(), any());
  }

  // A named but empty file doesn't satisfy the requirement, even with no size sent.
  @Test
  void populateProgressReportWithDocumentsRejectsAnEmptyFile() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));
    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);
    FormDataContentDisposition file = mock(FormDataContentDisposition.class);
    when(file.getFileName()).thenReturn("irb.pdf");

    assertThrows(
        BadRequestException.class,
        () ->
            resource.populateProgressReportWithDocuments(
                mockUser,
                null,
                null,
                IOUtils.toInputStream("", Charset.defaultCharset()),
                file,
                childDar,
                parentDar));
    verify(gcsService, never()).storeDocument(any(), any(), any());
  }

  @Test
  void populateProgressReportWithDocumentsRejectsAMissingParentDocument() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setIrbDocumentLocation("missing_irb_location");
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));
    Dataset dataset = new Dataset();
    dataset.setDataUse(new DataUseBuilder().setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);
    when(gcsService.copyDocument(eq("missing_irb_location"), any()))
        .thenThrow(new NotFoundException("Document not found"));

    assertThrows(
        BadRequestException.class,
        () ->
            resource.populateProgressReportWithDocuments(
                mockUser, null, null, null, null, childDar, parentDar));
    assertNull(childDar.getData().getIrbDocumentLocation());
  }

  @Test
  void populateProgressReportWithDocumentsUploadsEachDocumentOnce() throws Exception {
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1, 2));
    // Both datasets require both documents.
    Dataset dataset = new Dataset();
    dataset.setDataUse(
        new DataUseBuilder().setCollaboratorRequired(true).setEthicsApprovalRequired(true).build());
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);
    when(datasetService.findDatasetById(mockUser, 2)).thenReturn(dataset);
    InputStream collabInputStream =
        IOUtils.toInputStream("collab content", Charset.defaultCharset());
    FormDataContentDisposition collabFileDetails = mock(FormDataContentDisposition.class);
    when(collabFileDetails.getFileName()).thenReturn("collab_document.txt");
    when(collabFileDetails.getType()).thenReturn("text/plain");
    InputStream ethicsInputStream =
        IOUtils.toInputStream("ethics content", Charset.defaultCharset());
    FormDataContentDisposition ethicsFileDetails = mock(FormDataContentDisposition.class);
    when(ethicsFileDetails.getFileName()).thenReturn("ethics_document.txt");
    when(ethicsFileDetails.getType()).thenReturn("text/plain");
    // Record what each upload stores: a drained stream would store nothing.
    List<String> stored = new ArrayList<>();
    when(gcsService.storeDocument(any(), any(), any()))
        .thenAnswer(
            invocation -> {
              stored.add(
                  IOUtils.toString(
                      (InputStream) invocation.getArgument(0), Charset.defaultCharset()));
              return BlobId.of("bucket", "blob-" + stored.size());
            });

    resource.populateProgressReportWithDocuments(
        mockUser,
        collabInputStream,
        collabFileDetails,
        ethicsInputStream,
        ethicsFileDetails,
        childDar,
        parentDar);

    assertEquals(List.of("collab content", "ethics content"), stored);
    assertEquals("blob-1", childDar.getData().getCollaborationLetterLocation());
    assertEquals("blob-2", childDar.getData().getIrbDocumentLocation());
    verify(gcsService, never()).deleteDocument(any());
  }

  @Test
  void closeoutDocumentValidationIgnoresClientDatasetSelection() throws Exception {
    DataAccessRequest closeout = generateDataAccessRequest();
    closeout.setParentId(1);
    closeout.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("Completed"), "", 2));
    for (List<Integer> selection : List.of(List.<Integer>of(), List.of(999))) {
      closeout.setDatasetIds(selection);
      resource.populateProgressReportWithDocuments(
          user, null, null, null, null, closeout, generateDataAccessRequest());
    }
    verify(datasetService, never()).findDatasetById(any(), any());
  }

  @Test
  void populateProgressReportWithDocumentsMissingCollaboration() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setCollaborationLetterLocation(null);

    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));

    Dataset dataset = new Dataset();
    DataUse dataUse =
        new DataUseBuilder().setCollaboratorRequired(true).setEthicsApprovalRequired(false).build();
    dataset.setDataUse(dataUse); // Collaboration document required
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                resource.populateProgressReportWithDocuments(
                    mockUser, null, null, null, null, childDar, parentDar));

    assertEquals("Collaboration document is required", exception.getMessage());
  }

  @Test
  void populateProgressReportWithDocumentsMissingEthics() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.getData().setIrbDocumentLocation(null);

    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));

    // Mock dataset
    Dataset dataset = new Dataset();
    DataUse dataUse =
        new DataUseBuilder().setCollaboratorRequired(false).setEthicsApprovalRequired(true).build();
    dataset.setDataUse(dataUse); // Ethics approval document required
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                resource.populateProgressReportWithDocuments(
                    mockUser, null, null, null, null, childDar, parentDar));

    assertEquals("Ethics approval document is required", exception.getMessage());
  }

  @Test
  void populateProgressReportWithDocumentsMissingDataUse() {
    DataAccessRequest parentDar = generateDataAccessRequest();

    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));

    Dataset dataset = new Dataset();
    dataset.setDataUse(null); // Ethics approval document required
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () ->
                resource.populateProgressReportWithDocuments(
                    mockUser, null, null, null, null, childDar, parentDar));

    assertEquals("Dataset 1 is missing data use(s)", exception.getMessage());
  }

  @Test
  void populateProgressReportWithDocumentsDatasetNotFound() {
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(1));
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(null);

    NotFoundException exception =
        assertThrows(
            NotFoundException.class,
            () ->
                resource.populateProgressReportWithDocuments(
                    mockUser, null, null, null, null, childDar, parentDar));

    assertEquals("Dataset 1 not found", exception.getMessage());
  }

  /**
   * Provides a stream of DataUse objects for testing the `populateProgressReportWithDocuments`
   * method. Each DataUse object has a different property set to true. `ethicsApprovalRequired` and
   * `collaboratorRequired` require special handling by the method under test and are covered in
   * other tests, so they are not included here.
   */
  private static Stream<Arguments> dataUseProvider() {
    return Stream.of(
        Arguments.of(new DataUseBuilder().setGeneralUse(true).build()),
        Arguments.of(new DataUseBuilder().setHmbResearch(true).build()),
        Arguments.of(
            new DataUseBuilder().setDiseaseRestrictions(List.of("Cancer", "Diabetes")).build()),
        Arguments.of(new DataUseBuilder().setPopulationOriginsAncestry(true).build()),
        Arguments.of(new DataUseBuilder().setMethodsResearch(true).build()),
        Arguments.of(new DataUseBuilder().setNonProfitUse(true).build()),
        Arguments.of(new DataUseBuilder().setOther("Other").build()),
        Arguments.of(new DataUseBuilder().setSecondaryOther("Other").build()),
        Arguments.of(new DataUseBuilder().setGeographicalRestrictions("Geography").build()),
        Arguments.of(new DataUseBuilder().setGeneticStudiesOnly(true).build()),
        Arguments.of(new DataUseBuilder().setPublicationResults(true).build()),
        Arguments.of(new DataUseBuilder().setPublicationMoratorium("Publication").build()),
        Arguments.of(new DataUseBuilder().setControl(true).build()),
        Arguments.of(new DataUseBuilder().setGender("Gender").build()),
        Arguments.of(new DataUseBuilder().setPediatric(true).build()),
        Arguments.of(new DataUseBuilder().setPopulation(true).build()),
        Arguments.of(new DataUseBuilder().setIllegalBehavior(true).build()),
        Arguments.of(new DataUseBuilder().setSexualDiseases(true).build()),
        Arguments.of(new DataUseBuilder().setStigmatizeDiseases(true).build()),
        Arguments.of(new DataUseBuilder().setVulnerablePopulations(true).build()),
        Arguments.of(new DataUseBuilder().setPsychologicalTraits(true).build()),
        Arguments.of(new DataUseBuilder().setNotHealth(true).build()));
  }

  @ParameterizedTest
  @MethodSource("dataUseProvider")
  void testPopulateProgressReportWithDocumentsAndValidDataUse(DataUse dataUse) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDataUse(dataUse);
    when(datasetService.findDatasetById(mockUser, 1)).thenReturn(dataset);

    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setDatasetIds(List.of(dataset.getDatasetId()));
    DataAccessRequest childDar = generateDataAccessRequest();
    childDar.setDatasetIds(List.of(dataset.getDatasetId()));

    assertDoesNotThrow(
        () ->
            resource.populateProgressReportWithDocuments(
                mockUser, null, null, null, null, childDar, parentDar));
  }

  @ParameterizedTest
  @EnumSource(DarDocumentType.class)
  void uploadDocumentContents(DarDocumentType documentType) throws Exception {
    InputStream uploadInputStream = IOUtils.toInputStream("test content", Charset.defaultCharset());
    FormDataContentDisposition fileDetail = mock(FormDataContentDisposition.class);
    String fileName = "document.txt";
    when(fileDetail.getFileName()).thenReturn(fileName);
    String fileType = "text/plain";
    when(fileDetail.getType()).thenReturn(fileType);

    DataAccessRequest dar = generateDataAccessRequest();
    String existingLocation = "existing_location";
    if (DarDocumentType.COLLABORATION.equals(documentType)) {
      dar.getData().setCollaborationLetterLocation(existingLocation);
      dar.getData().setCollaborationLetterName("existing_name.txt");
    } else {
      dar.getData().setIrbDocumentLocation(existingLocation);
      dar.getData().setIrbDocumentName("existing_name.txt");
    }

    String newLocation = "new_location";
    BlobId mockBlobId = BlobId.of("bucket", newLocation);
    when(gcsService.storeDocument(eq(uploadInputStream), eq(fileType), any()))
        .thenReturn(mockBlobId);

    assertEquals(
        existingLocation,
        resource.uploadDocumentContents(documentType, dar, uploadInputStream, fileDetail));
    // The caller deletes the replaced document only after the DAR stops referring to it.
    verify(gcsService, never()).deleteDocument(any());

    if (DarDocumentType.COLLABORATION.equals(documentType)) {
      assertEquals(newLocation, dar.getData().getCollaborationLetterLocation());
      assertEquals(fileName, dar.getData().getCollaborationLetterName());
    } else {
      assertEquals(newLocation, dar.getData().getIrbDocumentLocation());
      assertEquals(fileName, dar.getData().getIrbDocumentName());
    }
  }

  @Test
  void testGetCollaborationDocument() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setCollaborationLetterLocation(randomAlphabetic(10));
    dar.getData().setCollaborationLetterName(randomAlphabetic(10) + ".txt");
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);

    // For non-creator chair/member: stub DAC membership so validation passes
    Dac dacWithAll = new Dac();
    dacWithAll.setChairpersons(List.of(chairperson));
    dacWithAll.setMembers(List.of(member));
    when(dacService.findByDatasetId(any())).thenReturn(Set.of(dacWithAll));

    assertEquals(
        200,
        resource
            .getCollaborationDocument(new DuosUser(chairpersonUser, chairperson), "")
            .getStatus());
    assertEquals(
        200, resource.getCollaborationDocument(new DuosUser(adminUser, admin), "").getStatus());
    assertEquals(
        200, resource.getCollaborationDocument(new DuosUser(memberUser, member), "").getStatus());
    assertEquals(
        200, resource.getCollaborationDocument(new DuosUser(authUser, user), "").getStatus());
    assertEquals(
        403, resource.getCollaborationDocument(new DuosUser(anotherUser, bob), "").getStatus());
  }

  @Test
  void testGetCollaborationDocumentNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(generateDataAccessRequest());

    Response response = resource.getCollaborationDocument(new DuosUser(authUser, user), "");
    assertEquals(404, response.getStatus());
  }

  @Test
  void testGetCollaborationDocumentDARNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(null);

    Response response = resource.getCollaborationDocument(new DuosUser(authUser, user), "");
    assertEquals(404, response.getStatus());
  }

  @Test
  void testGetCollaborationDocumentNullOrEmptyValues() {

    Response response = resource.getCollaborationDocument(new DuosUser(authUser, user), "");
    assertEquals(404, response.getStatus());
  }

  @Test
  void testUploadCollaborationDocument() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave(null, dar));
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("buket", "name"));

    Response response =
        resource.uploadCollaborationDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(200, response.getStatus());
  }

  @Test
  void testUploadCollaborationDocumentDARNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(null);
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);

    Response response =
        resource.uploadCollaborationDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(404, response.getStatus());
  }

  @Test
  void testUploadCollaborationDocumentWithPreviousDocument() throws Exception {
    DataAccessRequest dar = generateDataAccessRequest();
    String previousLocation = randomAlphabetic(10);
    dar.getData().setCollaborationLetterLocation(previousLocation);
    dar.getData().setCollaborationLetterName(randomAlphabetic(10) + ".txt");
    when(dataAccessRequestService.saveDocument(any(), any(), any()))
        .thenReturn(new DocumentSave(previousLocation, dar));
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    InputStream uploadInputStream = IOUtils.toInputStream("test", Charset.defaultCharset());
    FormDataContentDisposition formData = mock(FormDataContentDisposition.class);
    when(formData.getFileName()).thenReturn("temp.txt");
    when(formData.getType()).thenReturn("txt");
    when(gcsService.storeDocument(any(), any(), any())).thenReturn(BlobId.of("bucket", "name"));
    when(gcsService.deleteDocument(any())).thenReturn(true);

    Response response =
        resource.uploadCollaborationDocument(duosUser, "", uploadInputStream, formData);
    assertEquals(200, response.getStatus());
  }

  private DataAccessRequest generateDataAccessRequest() {
    Timestamp now = new Timestamp(new Date().getTime());
    DataAccessRequest dar = new DataAccessRequest();
    DataAccessRequestData data = new DataAccessRequestData();
    dar.setReferenceId(UUID.randomUUID().toString());
    data.setReferenceId(dar.getReferenceId());
    dar.setDarCode("DAR-" + randomInt(100, 500));
    dar.setId(new Random().nextInt());
    dar.setDatasetIds(Arrays.asList(1, 2));
    dar.setData(data);
    dar.setUserId(user.getUserId());
    dar.setCreateDate(now);
    dar.setUpdateDate(now);
    return dar;
  }

  @Test
  void getDataAccessRequests() {
    List<DataAccessRequest> list = Collections.emptyList();
    when(dataAccessRequestService.getDataAccessRequestsByUserRole(any())).thenReturn(list);
    Response res = resource.getDataAccessRequests(new DuosUser(authUser, new User()));
    assertEquals(HttpStatusCodes.STATUS_CODE_OK, res.getStatus());
    assertTrue(res.hasEntity());
  }

  @Test
  void getDraftDataAccessRequests() {
    List<DataAccessRequest> list = Collections.emptyList();
    User localUser = new User();
    localUser.setUserId(1);
    DuosUser localDuosUser = new DuosUser(authUser, localUser);
    when(dataAccessRequestService.findAllDraftDataAccessRequestsByUser(any())).thenReturn(list);
    Response res = resource.getDraftDataAccessRequests(localDuosUser);
    assertEquals(HttpStatusCodes.STATUS_CODE_OK, res.getStatus());
    assertTrue(res.hasEntity());
  }

  @Test
  void getDraftDar() {
    User localUser = new User();
    localUser.setUserId(10);
    DuosUser localDuosUser = new DuosUser(authUser, localUser);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setUserId(10);
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    Response res = resource.getDraftDar(localDuosUser, "id");
    assertEquals(HttpStatusCodes.STATUS_CODE_OK, res.getStatus());
    assertTrue(res.hasEntity());
  }

  @Test
  void getDraftDar_DarNotFound() {
    User localUser = new User();
    localUser.setUserId(10);
    DuosUser localDuosUser = new DuosUser(authUser, localUser);
    when(dataAccessRequestService.findByReferenceId(any())).thenThrow(new NotFoundException());
    Response res = resource.getDraftDar(localDuosUser, "id");
    assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, res.getStatus());
  }

  @Test
  void getDraftDar_UserNotAllowed() {
    User localUser = new User();
    localUser.setUserId(10);
    DuosUser localDuosUser = new DuosUser(authUser, localUser);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setUserId(11);
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    Response res = resource.getDraftDar(localDuosUser, "id");
    assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, res.getStatus());
  }

  @Test
  void testCreateDataAccessRequestWithDAARestrictions() {
    User userWithCards = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
    userWithCards.setLibraryCard(new LibraryCard());
    DuosUser duosUserWithCards = new DuosUser(authUser, userWithCards);
    try {
      DataAccessRequest dar = new DataAccessRequest();
      dar.setReferenceId(UUID.randomUUID().toString());
      dar.setCollectionId(1);
      DataAccessRequestData data = new DataAccessRequestData();
      data.setReferenceId(dar.getReferenceId());
      dar.setData(data);
      when(dataAccessRequestService.insertDraftDataAccessRequest(any(), any())).thenReturn(dar);
      when(builder.path(anyString())).thenReturn(builder);
      when(builder.build()).thenReturn(URI.create("https://test.domain.org/some/path"));
      when(info.getRequestUriBuilder()).thenReturn(builder);
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }

    try (Response response = resource.createDraftDataAccessRequest(duosUserWithCards, info, "")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
    }
  }

  @Test
  void testCreateDataAccessRequestWithDAARestrictionsFailure() {
    User userWithCards = new User(1, authUser.getEmail(), "Display Name", new Date(), roles);
    userWithCards.setLibraryCard(new LibraryCard());
    DuosUser duosUserWithCards = new DuosUser(authUser, userWithCards);
    try {
      DataAccessRequest dar = new DataAccessRequest();
      dar.setReferenceId(UUID.randomUUID().toString());
      dar.setCollectionId(1);
      DataAccessRequestData data = new DataAccessRequestData();
      data.setReferenceId(dar.getReferenceId());
      dar.setData(data);
      doThrow(BadRequestException.class)
          .when(dataAccessRequestService)
          .insertDraftDataAccessRequest(any(), any());
    } catch (Exception e) {
      fail("Initialization Exception: " + e.getMessage());
    }

    try (Response response = resource.createDraftDataAccessRequest(duosUserWithCards, info, "")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testGetDAAsByReferenceId() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(daaService.findByDarReferenceId(any())).thenReturn(List.of());

    try (Response response =
        resource.getDAAsByReferenceId(new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetDAAsByReferenceIdNotFound() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(null);

    try (Response response =
        resource.getDAAsByReferenceId(new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetDatasetDaaSnapshotsByReferenceId() {
    DataAccessRequest dar = generateDataAccessRequest();
    Timestamp capturedAt = Timestamp.from(Instant.now());
    Map<Integer, DatasetDaaSnapshot> snapshots =
        Map.of(
            1, new DatasetDaaSnapshot(10, capturedAt), 2, new DatasetDaaSnapshot(20, capturedAt));
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.findDatasetDaaSnapshotsByReferenceId(any()))
        .thenReturn(snapshots);

    try (Response response =
        resource.getDatasetDaaSnapshotsByReferenceId(
            new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(snapshots, response.getEntity());
    }
  }

  @Test
  void testGetDatasetDaaSnapshotsByReferenceIdDarNotFound() {
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(null);

    try (Response response =
        resource.getDatasetDaaSnapshotsByReferenceId(new DuosUser(authUser, user), "missing")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testGetDatasetDaaSnapshotsByReferenceIdSnapshotNotFound() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestService.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestService.findDatasetDaaSnapshotsByReferenceId(any()))
        .thenThrow(new NotFoundException("No snapshot"));

    try (Response response =
        resource.getDatasetDaaSnapshotsByReferenceId(
            new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  // ── validateAuthedRoleUser – DAC membership enforcement ─────────────────────────────────────

  /** Builds a DAR owned by a *different* user (userId = 99) with one dataset. */
  private DataAccessRequest buildDarOwnedByOther() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(99); // not the chairperson/member/SO under test
    dar.setDatasetIds(List.of(101));
    return dar;
  }

  /** Builds a Dac whose chairpersons list contains the given user. */
  private Dac dacWithChair(User chair) {
    Dac dac = new Dac();
    dac.setChairpersons(List.of(chair));
    dac.setMembers(List.of());
    return dac;
  }

  /** Builds a Dac whose members list contains the given user. */
  private Dac dacWithMember(User member) {
    Dac dac = new Dac();
    dac.setChairpersons(List.of());
    dac.setMembers(List.of(member));
    return dac;
  }

  @Test
  void testGetByReferenceId_Chairperson_InDac_Allowed() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(dacService.findByDatasetId(dar.getDatasetIds()))
        .thenReturn(Set.of(dacWithChair(chairperson)));

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(chairpersonUser, chairperson), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Chairperson_NotInDac_Forbidden() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    // The DAC for the dataset has no members/chairs that match the chairperson
    Dac emptyDac = new Dac();
    emptyDac.setChairpersons(List.of());
    emptyDac.setMembers(List.of());
    when(dacService.findByDatasetId(dar.getDatasetIds())).thenReturn(Set.of(emptyDac));

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(chairpersonUser, chairperson), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Chairperson_DarHasNoDatasets_Forbidden() {
    DataAccessRequest dar = buildDarOwnedByOther();
    dar.setDatasetIds(List.of());
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(chairpersonUser, chairperson), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Member_InDac_Allowed() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(dacService.findByDatasetId(dar.getDatasetIds())).thenReturn(Set.of(dacWithMember(member)));

    try (Response response =
        resource.getByReferenceId(new DuosUser(memberUser, member), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Member_NotInDac_Forbidden() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    Dac emptyDac = new Dac();
    emptyDac.setChairpersons(List.of());
    emptyDac.setMembers(List.of());
    when(dacService.findByDatasetId(dar.getDatasetIds())).thenReturn(Set.of(emptyDac));

    try (Response response =
        resource.getByReferenceId(new DuosUser(memberUser, member), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Member_InDac_WithNullChairList_Allowed() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    Dac dac = new Dac();
    dac.setChairpersons(null);
    dac.setMembers(List.of(member));
    when(dacService.findByDatasetId(dar.getDatasetIds())).thenReturn(Set.of(dac));

    try (Response response =
        resource.getByReferenceId(new DuosUser(memberUser, member), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Chairperson_InDac_WithNullMemberList_Allowed() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    Dac dac = new Dac();
    dac.setChairpersons(List.of(chairperson));
    dac.setMembers(null);
    when(dacService.findByDatasetId(dar.getDatasetIds())).thenReturn(Set.of(dac));

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(chairpersonUser, chairperson), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Chairperson_DarHasNullDatasets_Forbidden() {
    DataAccessRequest dar = buildDarOwnedByOther();
    dar.setDatasetIds(null);
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(chairpersonUser, chairperson), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Member_DacHasNullMembers_Forbidden() {
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    Dac dac = new Dac();
    dac.setChairpersons(List.of());
    dac.setMembers(null);
    when(dacService.findByDatasetId(dar.getDatasetIds())).thenReturn(Set.of(dac));

    try (Response response =
        resource.getByReferenceId(new DuosUser(memberUser, member), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Admin_BypassesDacCheck() {
    // Admin should never be subject to the DAC-membership check
    DataAccessRequest dar = buildDarOwnedByOther();
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);

    try (Response response =
        resource.getByReferenceId(new DuosUser(adminUser, admin), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_Creator_BypassesDacCheck() {
    // The DAR creator (userId == user.getUserId()) bypasses all additional checks
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(user.getUserId());
    dar.setDatasetIds(List.of(101));
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);

    try (Response response =
        resource.getByReferenceId(new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_InvalidDarUserId_AdminAllowed() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(null);
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);

    try (Response response =
        resource.getByReferenceId(new DuosUser(adminUser, admin), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_NonPositiveDarUserId_AdminAllowed() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(0);
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);

    try (Response response =
        resource.getByReferenceId(new DuosUser(adminUser, admin), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  // ── validateAuthedRoleUser – Signing Official institution enforcement ─────────────────────────

  private User buildSigningOfficial(int userId, Integer institutionId) {
    AuthUser soAuthUser = new AuthUser("so_" + userId + "@test.com");
    List<UserRole> soRoles = List.of(UserRoles.SigningOfficial());
    User so = new User(userId, soAuthUser.getEmail(), "SO User", new Date(), soRoles);
    so.setInstitutionId(institutionId);
    return so;
  }

  @Test
  void testGetByReferenceId_SigningOfficial_SameInstitution_Allowed() {
    User so = buildSigningOfficial(20, 5);
    User darCreator = new User(99, "creator@test.com", "Creator", new Date(), roles);
    darCreator.setInstitutionId(5); // same institution

    DataAccessRequest dar = buildDarOwnedByOther();
    dar.setUserId(darCreator.getUserId());
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(userService.findUserById(darCreator.getUserId())).thenReturn(darCreator);

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(new AuthUser(so.getEmail()), so), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_SigningOfficial_DifferentInstitution_Forbidden() {
    User so = buildSigningOfficial(20, 5);
    User darCreator = new User(99, "creator@test.com", "Creator", new Date(), roles);
    darCreator.setInstitutionId(99); // different institution

    DataAccessRequest dar = buildDarOwnedByOther();
    dar.setUserId(darCreator.getUserId());
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(userService.findUserById(darCreator.getUserId())).thenReturn(darCreator);

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(new AuthUser(so.getEmail()), so), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_SigningOfficial_NoInstitution_Forbidden() {
    // SO has no institution set
    User so = buildSigningOfficial(20, null);
    User darCreator = new User(99, "creator@test.com", "Creator", new Date(), roles);
    darCreator.setInstitutionId(5);

    DataAccessRequest dar = buildDarOwnedByOther();
    dar.setUserId(darCreator.getUserId());
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(userService.findUserById(darCreator.getUserId())).thenReturn(darCreator);

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(new AuthUser(so.getEmail()), so), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testGetByReferenceId_SigningOfficial_CreatorNotFound_Forbidden() {
    User so = buildSigningOfficial(20, 5);

    DataAccessRequest dar = buildDarOwnedByOther();
    dar.setUserId(99);
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(userService.findUserById(99)).thenReturn(null); // creator not resolvable

    try (Response response =
        resource.getByReferenceId(
            new DuosUser(new AuthUser(so.getEmail()), so), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_FORBIDDEN, response.getStatus());
    }
  }

  @Test
  void testApproveCloseout() {
    String referenceId = UUID.randomUUID().toString();
    doNothing()
        .when(dataAccessRequestService)
        .approveDataAccessRequestCloseout(
            user, referenceId, new SubmissionApproval(referenceId, 1L));
    when(dataAccessRequestService.findByReferenceId(referenceId))
        .thenReturn(new DataAccessRequest());
    when(datasetService.findDatasetsByIds(user, List.of())).thenReturn(List.of());
    try (Response response =
        resource.approveCloseout(duosUser, request, referenceId, "{\"submissionDate\": 1}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  // A closeout names its DAR in the path, so the body needs only the submission date.
  @Test
  void testApproveCloseoutPassesTheNamedSubmission() {
    String referenceId = UUID.randomUUID().toString();
    when(dataAccessRequestService.findByReferenceId(referenceId))
        .thenReturn(new DataAccessRequest());
    try (Response response =
        resource.approveCloseout(
            duosUser, request, referenceId, "{\"submissionDate\": 1700000000123}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(dataAccessRequestService)
        .approveDataAccessRequestCloseout(
            user, referenceId, new SubmissionApproval(referenceId, 1700000000123L));
  }

  // A body that names another DAR is passed on as named, and the service refuses it.
  @Test
  void testApproveCloseoutPassesTheBodysReferenceId() {
    String referenceId = UUID.randomUUID().toString();
    when(dataAccessRequestService.findByReferenceId(referenceId))
        .thenReturn(new DataAccessRequest());
    try (Response response =
        resource.approveCloseout(
            duosUser,
            request,
            referenceId,
            "{\"referenceId\": \"other\", \"submissionDate\": 1700000000123}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(dataAccessRequestService)
        .approveDataAccessRequestCloseout(
            user, referenceId, new SubmissionApproval("other", 1700000000123L));
  }

  @ParameterizedTest
  // A body of only a byte order mark reads as JSON null.
  @ValueSource(
      strings = {"{\"referenceId\": \"ref\"}", "{\"submissionDate\": null}", "null", "\uFEFF"})
  void testApproveCloseoutRejectsASubmissionWithoutADate(String body) {
    try (Response response =
        resource.approveCloseout(duosUser, request, UUID.randomUUID().toString(), body)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
    verify(dataAccessRequestService, never()).approveDataAccessRequestCloseout(any(), any(), any());
  }

  // An approval must name the submission: no body, a blank one, {} or null is refused.
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " ", " {} ", "null"})
  void testApproveCloseoutRequiresTheNamedSubmission(String body) {
    try (Response response =
        resource.approveCloseout(duosUser, request, UUID.randomUUID().toString(), body)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
    verify(dataAccessRequestService, never()).approveDataAccessRequestCloseout(any(), any(), any());
  }

  @Test
  void testApproveCloseoutThrows() {
    String referenceId = UUID.randomUUID().toString();
    doThrow(BadRequestException.class)
        .when(dataAccessRequestService)
        .approveDataAccessRequestCloseout(
            user, referenceId, new SubmissionApproval(referenceId, 1L));
    try (Response response =
        resource.approveCloseout(duosUser, request, referenceId, "{\"submissionDate\": 1}")) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testDeleteDraftDataAccessRequestForDraft() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(user.getUserId());
    dar.setReferenceId(UUID.randomUUID().toString());
    assertTrue(dar.getDraft());
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    doNothing().when(dataAccessRequestService).deleteDataAccessRequest(dar);
    try (Response response =
        resource.deleteDar(new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testDeleteDraftDataAccessRequestThrowsForSubmittedDar() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setUserId(user.getUserId());
    dar.setReferenceId(UUID.randomUUID().toString());
    dar.setSubmissionDate(Timestamp.from(Instant.now()));
    assertFalse(dar.getDraft());
    when(dataAccessRequestService.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    doThrow(BadRequestException.class).when(dataAccessRequestService).deleteDataAccessRequest(dar);
    try (Response response =
        resource.deleteDar(new DuosUser(authUser, user), dar.getReferenceId())) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }
}
