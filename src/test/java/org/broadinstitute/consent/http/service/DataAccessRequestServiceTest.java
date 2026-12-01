package org.broadinstitute.consent.http.service;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import freemarker.template.TemplateException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotAcceptableException;
import jakarta.ws.rs.NotFoundException;
import java.io.IOException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.cloudstore.GCSService;
import org.broadinstitute.consent.http.configurations.ConsentConfiguration;
import org.broadinstitute.consent.http.db.CounterDAO;
import org.broadinstitute.consent.http.db.DaaDAO;
import org.broadinstitute.consent.http.db.DarCollectionDAO;
import org.broadinstitute.consent.http.db.DataAccessRequestDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.ElectionDAO;
import org.broadinstitute.consent.http.db.MatchDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.VoteDAO;
import org.broadinstitute.consent.http.enumeration.DarDocumentDeletionReason;
import org.broadinstitute.consent.http.enumeration.DarDocumentType;
import org.broadinstitute.consent.http.enumeration.ElectionType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.exceptions.LibraryCardRequiredException;
import org.broadinstitute.consent.http.exceptions.NIHComplianceRuleException;
import org.broadinstitute.consent.http.exceptions.SubmittedDARCannotBeEditedException;
import org.broadinstitute.consent.http.mail.message.DarExpirationReminderMessage;
import org.broadinstitute.consent.http.mail.message.DarExpiredMessage;
import org.broadinstitute.consent.http.mail.message.ReminderMessage;
import org.broadinstitute.consent.http.mail.message.SubmittedCloseoutMessage;
import org.broadinstitute.consent.http.models.CloseoutSupplement;
import org.broadinstitute.consent.http.models.Collaborator;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DarCollection;
import org.broadinstitute.consent.http.models.DarDataset;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.DataManagementIncident;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetDaaMapping;
import org.broadinstitute.consent.http.models.DatasetDaaSnapshot;
import org.broadinstitute.consent.http.models.DatasetDaaSnapshotDetail;
import org.broadinstitute.consent.http.models.Election;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.IntellectualProperty;
import org.broadinstitute.consent.http.models.LibraryCard;
import org.broadinstitute.consent.http.models.SubmissionApproval;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.models.Vote;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.service.dao.DataAccessRequestServiceDAO;
import org.broadinstitute.consent.http.service.dao.DataAccessRequestServiceDAO.DraftSave;
import org.broadinstitute.consent.http.service.dao.DataAccessRequestServiceDAO.RemovedDocument;
import org.broadinstitute.consent.http.util.CountryValidator;
import org.glassfish.jersey.server.ContainerRequest;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.jdbi.v3.sqlobject.transaction.TransactionalCallback;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatcher;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

@ExtendWith(MockitoExtension.class)
class DataAccessRequestServiceTest extends AbstractTestHelper {

  private static final String PI_EMAIL = "pi@example.broadinstitute.org";
  private static final String SO_EMAIL = "so@example.broadinstitute.org";
  private static final String IT_EMAIL = "it@example.broadinstitute.org";
  private static final String USER_EMAIL = "email@test.org";
  private static final String USER_NAME = "Display Name";
  private final List<UserRole> roles = List.of(UserRoles.Researcher());
  @Mock private Jdbi jdbi;
  @Mock private GCSService gcsService;
  @Mock private CounterService counterService;
  @Mock private CounterDAO counterDAO;
  @Mock private DataAccessRequestDAO dataAccessRequestDAO;
  @Mock private DarCollectionDAO darCollectionDAO;
  @Mock private UserDAO userDAO;
  @Mock private DatasetDAO dataSetDAO;
  @Mock private DaaDAO daaDAO;
  @Mock private ElectionDAO electionDAO;
  @Mock private EmailService emailService;
  @Mock private DacService dacService;
  @Mock private DatasetService datasetService;
  @Mock private VoteDAO voteDAO;
  @Mock private MatchDAO matchDAO;
  @Mock private DataAccessRequestServiceDAO dataAccessRequestServiceDAO;
  @Mock private UserService userService;
  @Mock private InstitutionService institutionService;
  @Mock private DACAutomationRuleService ruleService;
  @Mock private ContainerRequest request;
  private DataAccessRequestService service;

  private static Collaborator createCollaborator() {
    return createCollaborator("collaborator@test.com");
  }

  private static Collaborator createCollaborator(String email) {
    return new Collaborator(null, email, null, null, null, null, "United States of America (the)");
  }

  private static DataAccessRequest createDataAccessRequest(
      List<Collaborator> internalCollaborators) {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setInternalCollaborators(internalCollaborators);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setData(data);
    return dar;
  }

  @NotNull
  private static DataAccessRequestData getDataAccessRequestData(String goodEmailAddress) {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(goodEmailAddress);
    data.setSigningOfficialEmail(goodEmailAddress);
    data.setItDirectorEmail(goodEmailAddress);
    Collaborator collaborator = createCollaborator(goodEmailAddress);
    data.setInternalCollaborators(List.of(collaborator));
    Collaborator labStaffMember = createCollaborator(goodEmailAddress);
    data.setLabCollaborators(List.of(labStaffMember));
    return data;
  }

  @NotNull
  private static DataAccessRequestData getDataAccessRequestData(
      String goodEmailAddress, String badEmailAddress) {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(goodEmailAddress);
    data.setSigningOfficialEmail(goodEmailAddress);
    data.setItDirectorEmail(goodEmailAddress);
    Collaborator collaborator1 = createCollaborator(goodEmailAddress);
    Collaborator collaborator2 = createCollaborator(goodEmailAddress);
    data.setLabCollaborators(List.of(collaborator1, collaborator2));
    Collaborator labStaffMember = createCollaborator(goodEmailAddress);
    Collaborator labStaffMember2 = createCollaborator(badEmailAddress);
    data.setLabCollaborators(List.of(labStaffMember, labStaffMember2));
    return data;
  }

  @BeforeEach
  void initService() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getServicesConfiguration().setLocalURL("local_url/");
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(dataSetDAO);
    when(jdbi.onDemand(DataAccessRequestDAO.class)).thenReturn(dataAccessRequestDAO);
    when(jdbi.onDemand(DarCollectionDAO.class)).thenReturn(darCollectionDAO);
    when(jdbi.onDemand(ElectionDAO.class)).thenReturn(electionDAO);
    when(jdbi.onDemand(MatchDAO.class)).thenReturn(matchDAO);
    when(jdbi.onDemand(VoteDAO.class)).thenReturn(voteDAO);
    when(jdbi.onDemand(UserDAO.class)).thenReturn(userDAO);
    when(jdbi.onDemand(DaaDAO.class)).thenReturn(daaDAO);
    service =
        new DataAccessRequestService(
            jdbi,
            dataAccessRequestServiceDAO,
            counterService,
            dacService,
            datasetService,
            userService,
            institutionService,
            emailService,
            ruleService,
            new CountryValidator(),
            config,
            gcsService);
  }

  private void mockTransactionalDaos() {
    doAnswer(
            invocation -> {
              Function<DataAccessRequestServiceDAO.TransactionDAOs, ?> callback =
                  invocation.getArgument(0);
              return callback.apply(
                  new DataAccessRequestServiceDAO.TransactionDAOs(
                      dataAccessRequestDAO, daaDAO, darCollectionDAO, counterDAO, electionDAO));
            })
        .when(dataAccessRequestServiceDAO)
        .inTransaction(any());
  }

  @Test
  void testCreateDataAccessRequest_Update() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(null);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(counterService.getNextDarSequence(counterDAO)).thenReturn(1);
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);
    doNothing().when(dataAccessRequestDAO).updateDataByReferenceId(any(), any(), any(), any());
    DataAccessRequest newDar = service.createDataAccessRequest(user, dar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO)
        .updateSubmissionInstitution(dar.getReferenceId(), user.getInstitutionId());
  }

  @Test
  void testCreateDataAccessRequest_RejectsDraftWithElections() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(5);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);
    when(electionDAO.findElectionsByReferenceId(dar.getReferenceId()))
        .thenReturn(List.of(new Election()));

    assertThrows(
        ConsentConflictException.class, () -> service.createDataAccessRequest(user, dar, request));

    InOrder order = inOrder(dataAccessRequestDAO, electionDAO);
    order.verify(dataAccessRequestDAO).lockDataAccessRequest(dar.getReferenceId());
    order.verify(dataAccessRequestDAO).lockCollection(5);
    order.verify(electionDAO).findElectionsByReferenceId(dar.getReferenceId());
    verify(dataAccessRequestDAO, never())
        .insertDataAccessRequest(any(), any(), any(), any(), any());
    verify(dataAccessRequestDAO, never()).updateDraftToSubmittedForCollection(any(), any());
    verify(dataAccessRequestDAO, never()).updateDataByReferenceId(any(), any(), any(), any());
  }

  @Test
  void testCreateDataAccessRequest_DraftDeletedConcurrentlyIsNotFound() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(9);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    // The unlocked check sees a draft; the re-read under the lock finds nothing.
    when(dataAccessRequestDAO.findByReferenceId(dar.getReferenceId()))
        .thenReturn(dar)
        .thenReturn(null);

    assertThrows(
        NotFoundException.class, () -> service.createDataAccessRequest(user, dar, request));
    verify(dataAccessRequestDAO, never()).updateDraftToSubmittedForCollection(any(), any());
  }

  @Test
  void testCreateDataAccessRequest_RejectsDraftInAClosedOutCollection() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(10);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);
    when(dataAccessRequestDAO.hasSubmittedCloseout(10)).thenReturn(true);

    assertThrows(
        ConsentConflictException.class, () -> service.createDataAccessRequest(user, dar, request));
    verify(dataAccessRequestDAO, never()).updateDraftToSubmittedForCollection(any(), any());
  }

  @Test
  void testCreateDataAccessRequest_RejectsDraftSubmittedConcurrently() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(7);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    DataAccessRequest submitted = generateDataAccessRequest();
    submitted.setReferenceId(dar.getReferenceId());
    submitted.setSubmissionDate(new Timestamp(System.currentTimeMillis()));
    // The unlocked check sees a draft; the re-read under the lock sees the other submit's commit.
    when(dataAccessRequestDAO.findByReferenceId(dar.getReferenceId()))
        .thenReturn(dar)
        .thenReturn(submitted);

    assertThrows(
        SubmittedDARCannotBeEditedException.class,
        () -> service.createDataAccessRequest(user, dar, request));

    InOrder order = inOrder(dataAccessRequestDAO);
    order.verify(dataAccessRequestDAO).lockDataAccessRequest(dar.getReferenceId());
    order.verify(dataAccessRequestDAO).findByReferenceId(dar.getReferenceId());
    verify(dataAccessRequestDAO, times(2)).findByReferenceId(dar.getReferenceId());
    verify(dataAccessRequestDAO, never()).lockCollection(any());
    verify(dataAccessRequestDAO, never()).updateDraftToSubmittedForCollection(any(), any());
  }

  @Test
  void testCreateDataAccessRequest_DeadlockOnDraftIsConflict() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(8);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);
    // A collection-first writer (resubmit, cancel, SO approval) held the collection lock.
    doThrow(
            new UnableToExecuteStatementException(
                "lock", new SQLException("deadlock detected", "40P01"), null))
        .when(dataAccessRequestDAO)
        .lockCollection(8);

    assertThrows(
        ConsentConflictException.class, () -> service.createDataAccessRequest(user, dar, request));
    verify(dataAccessRequestDAO, never()).updateDraftToSubmittedForCollection(any(), any());
  }

  @Test
  void testCreateDataAccessRequest_SubmitsDraftInCollectionWithoutElections() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(6);
    dar.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);

    assertNotNull(service.createDataAccessRequest(user, dar, request));

    InOrder order = inOrder(dataAccessRequestDAO, electionDAO);
    order.verify(dataAccessRequestDAO).lockDataAccessRequest(dar.getReferenceId());
    order.verify(dataAccessRequestDAO).lockCollection(6);
    order.verify(electionDAO).findElectionsByReferenceId(dar.getReferenceId());
    order.verify(dataAccessRequestDAO).updateDraftToSubmittedForCollection(6, dar.getReferenceId());
  }

  private static final String OWN_IRB = UUID.randomUUID().toString();

  private static RemovedDocument irb(String location) {
    return new RemovedDocument(DarDocumentType.IRB, location);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void testCreateDataAccessRequest_DeletesADocumentTheSubmissionRemoved(
      boolean sharedWithAnotherDar) {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    DataAccessRequest draft = generateDataAccessRequest();
    draft.setReferenceId(dar.getReferenceId());
    draft.getData().setIrbDocumentLocation(OWN_IRB);
    String ownLetter = UUID.randomUUID().toString();
    draft.getData().setCollaborationLetterLocation(ownLetter);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(dar.getReferenceId())).thenReturn(draft);
    when(dataAccessRequestDAO.isDocumentReferenced(OWN_IRB)).thenReturn(sharedWithAnotherDar);
    when(gcsService.deleteDocument(any())).thenReturn(true);

    // The submission has neither document: the researcher removed both.
    assertNotNull(service.createDataAccessRequest(user, dar, request));

    verify(gcsService, times(sharedWithAnotherDar ? 0 : 1)).deleteDocument(OWN_IRB);
    // Each deleted file is recorded with its own document type.
    verify(dataAccessRequestDAO, times(sharedWithAnotherDar ? 0 : 1))
        .insertDocumentDeletion(dar.getReferenceId(), "IRB", OWN_IRB, "REMOVED", user.getUserId());
    verify(dataAccessRequestDAO)
        .insertDocumentDeletion(
            dar.getReferenceId(), "COLLABORATION", ownLetter, "REMOVED", user.getUserId());
    // The reference check runs after the submission's writes, not inside its transaction.
    InOrder order = inOrder(dataAccessRequestDAO);
    order.verify(dataAccessRequestDAO).updateSubmissionInstitution(any(), any());
    order.verify(dataAccessRequestDAO).isDocumentReferenced(OWN_IRB);
  }

  @Test
  void testUpdateByReferenceIdDeletesRemovedDocumentsAfterTheSave() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    // Uploads name files with a UUID; another name came from elsewhere and is kept.
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of(irb(OWN_IRB), irb("ontology/terms.json"))));

    service.updateByReferenceId(user, dar, List.of("status"));

    verify(gcsService).deleteDocument(OWN_IRB);
    verify(gcsService, never()).deleteDocument("ontology/terms.json");
  }

  // The save has committed, so a failed delete only leaves an unreferenced file.
  @Test
  void testUpdateByReferenceIdReturnsTheSavedDarWhenADeleteFails() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of(irb(OWN_IRB))));
    when(gcsService.deleteDocument(OWN_IRB)).thenThrow(new IllegalStateException("storage down"));

    assertEquals(dar, service.updateByReferenceId(user, dar, List.of("status")));
  }

  @Test
  void testIsDocumentReferenced() {
    when(dataAccessRequestDAO.isDocumentReferenced(OWN_IRB)).thenReturn(true);

    assertTrue(service.isDocumentReferenced(OWN_IRB));
  }

  // Another DAR, or a file storage object, may still use a legacy location the edit removed.
  @Test
  void testUpdateByReferenceIdKeepsARemovedFileSomethingElseRefersTo() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of(irb(OWN_IRB))));
    when(dataAccessRequestDAO.isDocumentReferenced(OWN_IRB)).thenReturn(true);

    service.updateByReferenceId(user, dar, List.of("status"));

    verify(gcsService, never()).deleteDocument(any());
  }

  // The save has committed, so a failed reference check skips that file, not the rest.
  @Test
  void testUpdateByReferenceIdContinuesWhenAReferenceCheckFails() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    String other = UUID.randomUUID().toString();
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of(irb(OWN_IRB), irb(other))));
    when(dataAccessRequestDAO.isDocumentReferenced(OWN_IRB))
        .thenThrow(new IllegalStateException("database unavailable"));

    assertEquals(dar, service.updateByReferenceId(user, dar, List.of("status")));
    verify(gcsService, never()).deleteDocument(OWN_IRB);
    verify(gcsService).deleteDocument(other);
  }

  @Test
  void testUpdateByReferenceIdRecordsEachDeletedFile() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    String notDeleted = UUID.randomUUID().toString();
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(
            new DraftSave(
                dar,
                List.of(
                    irb(OWN_IRB), new RemovedDocument(DarDocumentType.COLLABORATION, notDeleted))));
    when(gcsService.deleteDocument(OWN_IRB)).thenReturn(true);

    service.updateByReferenceId(user, dar, List.of("status"));

    // Only a file the bucket actually deleted is recorded.
    verify(dataAccessRequestDAO)
        .insertDocumentDeletion(dar.getReferenceId(), "IRB", OWN_IRB, "REMOVED", user.getUserId());
    verify(dataAccessRequestDAO, never())
        .insertDocumentDeletion(any(), any(), eq(notDeleted), any(), any());
  }

  // The file is already gone, so a failure to record it doesn't fail the request.
  @Test
  void testRecordDocumentDeletionLogsAFailure() {
    doThrow(new IllegalStateException("database unavailable"))
        .when(dataAccessRequestDAO)
        .insertDocumentDeletion(any(), any(), any(), any(), any());

    assertDoesNotThrow(
        () ->
            service.recordDocumentDeletion(
                "ref", DarDocumentType.IRB, OWN_IRB, DarDocumentDeletionReason.REPLACED, 1));
  }

  @Test
  void testUpdateByReferenceIdDeletesNothingWhenTheSaveFails() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenThrow(new ConsentConflictException("Elections present"));

    assertThrows(
        ConsentConflictException.class,
        () -> service.updateByReferenceId(user, dar, List.of("status")));
    verifyNoInteractions(gcsService);
  }

  @Test
  void testCreateDataAccessRequest_SubmitsTheDraftsOwnDocuments() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.getData().setIrbDocumentLocation("other-irb");
    dar.getData().setIrbDocumentName("other-irb.pdf");
    dar.getData().setCollaborationLetterLocation("other-letter");
    DataAccessRequest draft = generateDataAccessRequest();
    draft.setReferenceId(dar.getReferenceId());
    draft.getData().setIrbDocumentLocation("own-irb");
    draft.getData().setIrbDocumentName("own-irb.pdf");
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(dar.getReferenceId())).thenReturn(draft);

    assertNotNull(service.createDataAccessRequest(user, dar, request));

    // The documents come from the draft as read under its lock, not from the request.
    ArgumentCaptor<DataAccessRequestData> saved =
        ArgumentCaptor.forClass(DataAccessRequestData.class);
    verify(dataAccessRequestDAO)
        .updateDataByReferenceId(eq(dar.getReferenceId()), any(), saved.capture(), any());
    assertEquals("own-irb", saved.getValue().getIrbDocumentLocation());
    assertEquals("own-irb.pdf", saved.getValue().getIrbDocumentName());
    assertNull(saved.getValue().getCollaborationLetterLocation());
    assertNull(saved.getValue().getCollaborationLetterName());
  }

  // Nothing after the commit may fail the request: the submitted DAR is read inside the
  // transaction.
  @Test
  void testCreateDataAccessRequest_ReadsTheDarBeforeTheCommit() {
    DataAccessRequestDAO transactionDarDAO = mockTransactionalDaosWith();
    DataAccessRequest dar = newDarToSubmit();
    User user = createUserWithPrerequisites();
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    mockApprovedDatasets(dar.getDatasetIds());
    when(transactionDarDAO.findByReferenceId(anyString())).thenReturn(dar);

    assertSame(dar, service.createDataAccessRequest(user, dar, request));
    // Only the draft lookup before the transaction reads outside it.
    verify(dataAccessRequestDAO).findByReferenceId(anyString());
  }

  @Test
  void testCreateDataAccessRequest_ReadsASubmittedDraftBeforeTheCommit() {
    DataAccessRequestDAO transactionDarDAO = mockTransactionalDaosWith();
    DataAccessRequest draft = generateDataAccessRequest();
    draft.addDatasetIds(List.of(1, 2, 3));
    User user = createUserWithPrerequisites();
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    mockApprovedDatasets(draft.getDatasetIds());
    when(dataAccessRequestDAO.findByReferenceId(draft.getReferenceId())).thenReturn(draft);
    when(transactionDarDAO.findByReferenceId(draft.getReferenceId())).thenReturn(draft);

    assertSame(draft, service.createDataAccessRequest(user, draft, request));
    // Only the draft lookup before the transaction reads outside it.
    verify(dataAccessRequestDAO).findByReferenceId(draft.getReferenceId());
  }

  /**
   * Runs transactions with their own DAR DAO, so reads inside and outside them can be told apart.
   */
  private DataAccessRequestDAO mockTransactionalDaosWith() {
    DataAccessRequestDAO transactionDarDAO = mock(DataAccessRequestDAO.class);
    doAnswer(
            invocation -> {
              Function<DataAccessRequestServiceDAO.TransactionDAOs, ?> callback =
                  invocation.getArgument(0);
              return callback.apply(
                  new DataAccessRequestServiceDAO.TransactionDAOs(
                      transactionDarDAO, daaDAO, darCollectionDAO, counterDAO, electionDAO));
            })
        .when(dataAccessRequestServiceDAO)
        .inTransaction(any());
    return transactionDarDAO;
  }

  @Test
  void testCreateDataAccessRequest_RollsBackWhenTheDarCanNotBeRead() {
    mockTransactionalDaos();
    DataAccessRequest dar = newDarToSubmit();
    User user = createUserWithPrerequisites();
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    mockApprovedDatasets(dar.getDatasetIds());

    assertThrows(
        NotFoundException.class, () -> service.createDataAccessRequest(user, dar, request));
    verify(ruleService, never()).triggerDACRuleSettings(any(), any(), any(), any());
  }

  @Test
  void testCreateDataAccessRequest_IsReturnedWhenTheDACRulesFail() {
    mockTransactionalDaos();
    DataAccessRequest dar = newDarToSubmit();
    User user = createUserWithPrerequisites();
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    mockApprovedDatasets(dar.getDatasetIds());
    when(dataAccessRequestDAO.findByReferenceId("id")).thenReturn(null);
    when(dataAccessRequestDAO.findByReferenceId(argThat(new LongerThanTwo()))).thenReturn(dar);
    doThrow(new RuntimeException("rules failed"))
        .when(ruleService)
        .triggerDACRuleSettings(any(), any(), any(), any());

    assertSame(dar, service.createDataAccessRequest(user, dar, request));
    verify(ruleService).triggerDACRuleSettings(any(), any(), any(), any());
  }

  /** A DAR submitted without a draft, with no SO approval required. */
  private DataAccessRequest newDarToSubmit() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setReferenceId("id");
    when(counterService.getNextDarSequence(counterDAO)).thenReturn(1);
    when(darCollectionDAO.insertDarCollection(anyString(), anyInt(), any(Date.class)))
        .thenReturn(1);
    when(dataSetDAO.filterDatasetIdsByAutomationRuleType(
            dar.getDatasetIds(), DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL.name()))
        .thenReturn(List.of());
    return dar;
  }

  @Test
  void testCreateDataAccessRequest_Create() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setCreateDate(new Timestamp(1000));
    dar.setReferenceId("id");
    // A new DAR has no uploads, so document fields sent with it are dropped.
    dar.getData().setIrbDocumentLocation("other-irb");
    dar.getData().setCollaborationLetterLocation("other-letter");
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(counterService.getNextDarSequence(counterDAO)).thenReturn(1);
    when(dataAccessRequestDAO.findByReferenceId("id")).thenReturn(null);
    when(dataAccessRequestDAO.findByReferenceId(argThat(new LongerThanTwo()))).thenReturn(dar);
    when(darCollectionDAO.insertDarCollection(anyString(), anyInt(), any(Date.class)))
        .thenReturn(randomInt(1, 100));
    when(dataAccessRequestDAO.insertDataAccessRequest(
            anyInt(), anyString(), anyInt(), any(DataAccessRequestData.class), anyString()))
        .thenReturn(1);
    when(dataSetDAO.filterDatasetIdsByAutomationRuleType(
            dar.getDatasetIds(), DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL.name()))
        .thenReturn(List.of());
    when(daaDAO.findDaaIdsByDatasetIds(anyList())).thenReturn(Set.of());
    DataAccessRequest newDar = service.createDataAccessRequest(user, dar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO, never()).updateRequiresSOApproval(eq(true), anyString());
    ArgumentCaptor<String> insertedReferenceId = ArgumentCaptor.forClass(String.class);
    ArgumentCaptor<DataAccessRequestData> insertedData =
        ArgumentCaptor.forClass(DataAccessRequestData.class);
    verify(dataAccessRequestDAO)
        .insertDataAccessRequest(
            anyInt(), insertedReferenceId.capture(), anyInt(), insertedData.capture(), anyString());
    assertNull(insertedData.getValue().getIrbDocumentLocation());
    assertNull(insertedData.getValue().getCollaborationLetterLocation());
    verify(dataAccessRequestDAO)
        .updateSubmissionInstitution(insertedReferenceId.getValue(), user.getInstitutionId());
  }

  @Test
  void testCreateDataAccessRequest_CapturesDatasetDaaSnapshots() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setReferenceId("id");
    dar.setDatasetIds(List.of(1, 2));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(counterService.getNextDarSequence(counterDAO)).thenReturn(1);
    when(dataAccessRequestDAO.findByReferenceId("id")).thenReturn(null);
    when(dataAccessRequestDAO.findByReferenceId(argThat(new LongerThanTwo()))).thenReturn(dar);
    when(darCollectionDAO.insertDarCollection(anyString(), anyInt(), any(Date.class)))
        .thenReturn(99);
    when(dataAccessRequestDAO.insertDataAccessRequest(
            anyInt(), anyString(), anyInt(), any(DataAccessRequestData.class), anyString()))
        .thenReturn(12);
    when(dataSetDAO.filterDatasetIdsByAutomationRuleType(
            dar.getDatasetIds(), DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL.name()))
        .thenReturn(List.of());
    when(daaDAO.findDaaIdsByDatasetIds(anyList())).thenReturn(Set.of());
    when(daaDAO.findCurrentDaaMappingsByDatasetIds(dar.getDatasetIds()))
        .thenReturn(List.of(new DatasetDaaMapping(1, 10), new DatasetDaaMapping(2, 20)));

    DataAccessRequest newDar = service.createDataAccessRequest(user, dar, request);

    assertNotNull(newDar);
    verify(daaDAO)
        .insertDarDatasetDaaSnapshots(
            argThat(
                snapshots ->
                    snapshots.size() == 2
                        && snapshots.stream().allMatch(snapshot -> snapshot.darId().equals(12))
                        && snapshots.stream()
                            .anyMatch(
                                snapshot ->
                                    snapshot.datasetId().equals(1)
                                        && snapshot.daaId().equals(10)
                                        && snapshot.capturedAt() != null)
                        && snapshots.stream()
                            .anyMatch(
                                snapshot ->
                                    snapshot.datasetId().equals(2)
                                        && snapshot.daaId().equals(20)
                                        && snapshot.capturedAt() != null)));
  }

  @Test
  void testCreateDataAccessRequest_Create_Missing_DAAs() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setCreateDate(new Timestamp(1000));
    dar.setReferenceId("id");
    User user = createUserWithPrerequisites();
    user.getLibraryCard().setDaaIds(List.of(2));
    dar.getData().setDaaIds(Set.of(1));
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(counterService.getNextDarSequence(counterDAO)).thenReturn(1);
    when(dataAccessRequestDAO.findByReferenceId("id")).thenReturn(null);
    when(dataAccessRequestDAO.findByReferenceId(argThat(new LongerThanTwo()))).thenReturn(dar);
    when(darCollectionDAO.insertDarCollection(anyString(), anyInt(), any(Date.class)))
        .thenReturn(randomInt(1, 100));
    when(dataAccessRequestDAO.insertDataAccessRequest(
            anyInt(), anyString(), anyInt(), any(DataAccessRequestData.class), anyString()))
        .thenReturn(1);
    when(dataSetDAO.filterDatasetIdsByAutomationRuleType(
            dar.getDatasetIds(), DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL.name()))
        .thenReturn(List.of());
    when(daaDAO.findDaaIdsByDatasetIds(anyList())).thenReturn(Set.of(1));
    DataAccessRequest newDar = service.createDataAccessRequest(user, dar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO).updateRequiresSOApproval(eq(true), anyString());
  }

  static Stream<Arguments> mismatchedDaaIds() {
    return Stream.of(
        Arguments.of("none supplied", Set.of(), Set.of(1)),
        Arguments.of("one required DAA omitted", Set.of(1), Set.of(1, 2)),
        Arguments.of("one DAA that is not required", Set.of(1, 2), Set.of(1)),
        Arguments.of("a different DAA", Set.of(2), Set.of(1)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("mismatchedDaaIds")
  void testCreateDataAccessRequest_RejectsMismatchedDaaIds(
      String description, Set<Integer> suppliedDaaIds, Set<Integer> requiredDaaIds) {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setReferenceId("id");
    dar.getData().setDaaIds(suppliedDaaIds);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(daaDAO.findDaaIdsByDatasetIds(dar.getDatasetIds())).thenReturn(requiredDaaIds);

    BadRequestException e =
        assertThrows(
            BadRequestException.class, () -> service.createDataAccessRequest(user, dar, request));

    assertEquals("All of the DAAs required were not acknowledged.", e.getMessage());
    // Submission stops at validation: no draft lookup and no transaction.
    verify(dataAccessRequestDAO, never()).findByReferenceId(any());
    verify(dataAccessRequestServiceDAO, never()).inTransaction(any());
  }

  @Test
  void testCreateDataAccessRequest_Create_SO_Approval_Required_By_Rule() {
    mockTransactionalDaos();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setCreateDate(new Timestamp(1000));
    dar.setReferenceId("id");
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(counterService.getNextDarSequence(counterDAO)).thenReturn(1);
    when(dataAccessRequestDAO.findByReferenceId("id")).thenReturn(null);
    when(dataAccessRequestDAO.findByReferenceId(argThat(new LongerThanTwo()))).thenReturn(dar);
    when(darCollectionDAO.insertDarCollection(anyString(), anyInt(), any(Date.class)))
        .thenReturn(randomInt(1, 100));
    when(dataAccessRequestDAO.insertDataAccessRequest(
            anyInt(), anyString(), anyInt(), any(DataAccessRequestData.class), anyString()))
        .thenReturn(1);
    when(dataSetDAO.filterDatasetIdsByAutomationRuleType(
            dar.getDatasetIds(), DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL.name()))
        .thenReturn(List.of(1, 2, 3));
    DataAccessRequest newDar = service.createDataAccessRequest(user, dar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO).updateRequiresSOApproval(eq(true), anyString());
  }

  @Test
  void testCreateDataAccessRequest_CreateWithSubmittedDar() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setCreateDate(new Timestamp(1000));
    dar.setReferenceId("id");
    dar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);
    assertThrows(
        SubmittedDARCannotBeEditedException.class,
        () -> service.createDataAccessRequest(user, dar, request));
  }

  @Test
  void testCreateDataAccessRequestCreateWithoutERACommons() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    doThrow(BadRequestException.class).when(userService).validateActiveERACredentials(user);
    assertThrows(
        BadRequestException.class, () -> service.createDataAccessRequest(user, dar, request));
  }

  @Test
  void testUpdateByReferenceIdThrowsOnDraft() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(randomInt(0, 100));
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setSubmissionDate(FIXED_TIMESTAMP);
    assertThrows(
        SubmittedDARCannotBeEditedException.class, () -> service.updateByReferenceId(user, dar));
  }

  @Test
  void testCreateDataAccessRequest_FailsIfNoLibraryCard() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.addDatasetIds(List.of(1, 2, 3));
    dar.setCreateDate(new Timestamp(1000));
    dar.setReferenceId("id");
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    assertThrows(
        NIHComplianceRuleException.class,
        () -> service.createDataAccessRequest(user, dar, request));
  }

  @Test
  void createProgressReport() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    DataAccessRequest newDar =
        service.createProgressReport(user, progressReport, parentDar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO)
        .insertProgressReport(
            parentDar.getId(),
            progressReport.getCollectionId(),
            progressReport.getReferenceId(),
            user.getUserId(),
            progressReport.getData(),
            user.getEraCommonsId());
    verify(ruleService)
        .triggerDACRuleSettings(
            user, progressReport.getDatasetIds(), progressReport.getReferenceId(), request);
    verify(dataAccessRequestDAO)
        .insertAllDarDatasets(argThat(new DarDatasetMatcher(progressReport)));
    verify(dataAccessRequestDAO)
        .updateSubmissionInstitution(progressReport.getReferenceId(), user.getInstitutionId());
  }

  // Nothing after the commit may fail the request: the report is read inside the transaction.
  @Test
  void createProgressReportReadsTheReportBeforeTheCommit() {
    DataAccessRequestDAO transactionDarDAO = mock(DataAccessRequestDAO.class);
    doAnswer(
            invocation -> {
              Function<DataAccessRequestServiceDAO.TransactionDAOs, ?> callback =
                  invocation.getArgument(0);
              return callback.apply(
                  new DataAccessRequestServiceDAO.TransactionDAOs(
                      transactionDarDAO, daaDAO, darCollectionDAO, counterDAO, electionDAO));
            })
        .when(dataAccessRequestServiceDAO)
        .inTransaction(any());
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = progressReportOf(parentDar);
    User user = createUserWithPrerequisites();
    parentDar.setUserId(user.getUserId());
    mockApprovedDatasets(progressReport.getDatasetIds());
    when(transactionDarDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    when(transactionDarDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);

    assertSame(
        progressReport, service.createProgressReport(user, progressReport, parentDar, request));
    verify(dataAccessRequestDAO, never()).findByReferenceId(any());
  }

  @Test
  void createProgressReportIsReturnedWhenTheDACRulesFail() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = progressReportOf(parentDar);
    User user = createUserWithPrerequisites();
    parentDar.setUserId(user.getUserId());
    mockApprovedDatasets(progressReport.getDatasetIds());
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    doThrow(new RuntimeException("rules failed"))
        .when(ruleService)
        .triggerDACRuleSettings(any(), any(), any(), any());

    assertSame(
        progressReport, service.createProgressReport(user, progressReport, parentDar, request));
    verify(ruleService)
        .triggerDACRuleSettings(
            user, progressReport.getDatasetIds(), progressReport.getReferenceId(), request);
  }

  @Test
  void createProgressReportFailsInsideTheTransactionWhenTheReportCanNotBeRead() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = progressReportOf(parentDar);
    User user = createUserWithPrerequisites();
    parentDar.setUserId(user.getUserId());
    mockApprovedDatasets(progressReport.getDatasetIds());
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));

    assertThrows(
        NotFoundException.class,
        () -> service.createProgressReport(user, progressReport, parentDar, request));
    verify(ruleService, never()).triggerDACRuleSettings(any(), any(), any(), any());
  }

  private DataAccessRequest progressReportOf(DataAccessRequest parentDar) {
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    return progressReport;
  }

  @Test
  void createProgressReportCapturesDatasetDaaSnapshots() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    progressReport.setDatasetIds(List.of(1, 2));
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(1);
    parentDar.setDatasetIds(List.of(1, 2));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    when(daaDAO.findCurrentDaaMappingsByDatasetIds(progressReport.getDatasetIds()))
        .thenReturn(List.of(new DatasetDaaMapping(1, 10), new DatasetDaaMapping(2, 20)));

    DataAccessRequest newDar =
        service.createProgressReport(user, progressReport, parentDar, request);

    assertNotNull(newDar);
    verify(daaDAO)
        .insertDarDatasetDaaSnapshots(
            argThat(
                snapshots ->
                    snapshots.size() == 2
                        && snapshots.stream().allMatch(snapshot -> snapshot.darId() != null)
                        && snapshots.stream()
                            .anyMatch(
                                snapshot ->
                                    snapshot.datasetId().equals(1)
                                        && snapshot.daaId().equals(10)
                                        && snapshot.capturedAt() != null)
                        && snapshots.stream()
                            .anyMatch(
                                snapshot ->
                                    snapshot.datasetId().equals(2)
                                        && snapshot.daaId().equals(20)
                                        && snapshot.capturedAt() != null)));
  }

  @Test
  void createProgressReportDmi() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    progressReport.getData().setDmi(new DataManagementIncident(List.of("incident 1"), "A bad day"));
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    when(daaDAO.findDaaIdsByDatasetIds(progressReport.getDatasetIds())).thenReturn(Set.of(1));
    DataAccessRequest newDar =
        service.createProgressReport(user, progressReport, parentDar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO)
        .insertProgressReport(
            parentDar.getId(),
            progressReport.getCollectionId(),
            progressReport.getReferenceId(),
            user.getUserId(),
            progressReport.getData(),
            user.getEraCommonsId());
    verify(ruleService, never())
        .triggerDACRuleSettings(
            user, progressReport.getDatasetIds(), progressReport.getReferenceId(), request);
    verify(dataAccessRequestDAO)
        .insertAllDarDatasets(argThat(new DarDatasetMatcher(progressReport)));
  }

  @Test
  void createProgressReportNotPreAuthed() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    progressReport.getData().setDaaIds(Set.of(1));
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    user.getLibraryCard().setDaaIds(List.of(2));
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    when(daaDAO.findDaaIdsByDatasetIds(progressReport.getDatasetIds())).thenReturn(Set.of(1));
    DataAccessRequest newDar =
        service.createProgressReport(user, progressReport, parentDar, request);
    assertNotNull(newDar);
    verify(dataAccessRequestDAO)
        .insertProgressReport(
            parentDar.getId(),
            progressReport.getCollectionId(),
            progressReport.getReferenceId(),
            user.getUserId(),
            progressReport.getData(),
            user.getEraCommonsId());
    verify(ruleService, never())
        .triggerDACRuleSettings(
            user, progressReport.getDatasetIds(), progressReport.getReferenceId(), request);
    verify(dataAccessRequestDAO)
        .insertAllDarDatasets(argThat(new DarDatasetMatcher(progressReport)));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 1, 2, 3})
  void createCloseoutProgressReport(int selection) throws TemplateException, IOException {
    mockTransactionalDaos();
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    signingOfficial.setSigningOfficialRole();
    DataAccessRequest progressReport = generateProgressReport();
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    progressReport.setDatasetIds(List.of(3, 4, 5));
    parentDar.setDatasetIds(List.of(3, 4, 5));
    progressReport.setSubmissionDate(FIXED_TIMESTAMP);
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    progressReport.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("test"), "", 2));

    when(userService.findUserById(2)).thenReturn(signingOfficial);
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    when(dataAccessRequestDAO.findDatasetIdsByCollectionId(parentDar.getCollectionId()))
        .thenReturn(List.of(3, 4), List.of(3, 4, 5));

    // The client omitted datasets, and the parent is a later report that omitted an earlier one.
    progressReport.setDatasetIds(
        switch (selection) {
          case 0 -> List.of(3);
          case 1 -> List.of();
          case 2 -> List.of(3, 999);
          default -> null;
        });
    parentDar.setDatasetIds(List.of(3, 4));
    DataAccessRequest newDar =
        service.createProgressReport(user, progressReport, parentDar, request);

    // Datasets are read once for validation, then the closeout check and the authoritative
    // dataset list are read under the lock.
    InOrder order = inOrder(dataAccessRequestDAO);
    order.verify(dataAccessRequestDAO).findDatasetIdsByCollectionId(parentDar.getCollectionId());
    order.verify(dataAccessRequestDAO).lockCollection(parentDar.getCollectionId());
    order.verify(dataAccessRequestDAO).hasSubmittedCloseout(parentDar.getCollectionId());
    order.verify(dataAccessRequestDAO).findDatasetIdsByCollectionId(parentDar.getCollectionId());
    verify(dataAccessRequestDAO).hasSubmittedCloseout(parentDar.getCollectionId());
    assertNotNull(newDar);
    assertEquals(List.of(3, 4, 5), newDar.getDatasetIds());
    verify(dataSetDAO, never()).findDatasetsByIdList(any());
    verify(dataAccessRequestDAO, never()).findDatasetApprovalsByDar(any());
    verify(emailService).sendMessage(any(SubmittedCloseoutMessage.class), any());
    verify(dataAccessRequestDAO)
        .insertProgressReport(
            parentDar.getId(),
            progressReport.getCollectionId(),
            progressReport.getReferenceId(),
            user.getUserId(),
            progressReport.getData(),
            user.getEraCommonsId());
    verify(ruleService, never()).triggerDACRuleSettings(any(), any(), any(), any());
    verify(dataAccessRequestDAO)
        .insertAllDarDatasets(argThat(new DarDatasetMatcher(progressReport)));
    verify(dataAccessRequestDAO, never()).updateRequiresSOApproval(eq(true), anyString());
    verify(daaDAO, never()).insertDarDatasetDaaSnapshots(any());
    verify(dataAccessRequestDAO)
        .updateSubmissionInstitution(progressReport.getReferenceId(), user.getInstitutionId());
  }

  @Test
  void createCloseoutProgressReportIgnoresUncheckedNotificationFailure() throws Exception {
    mockTransactionalDaos();
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    signingOfficial.setSigningOfficialRole();
    DataAccessRequest progressReport = generateProgressReport();
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    progressReport.setDatasetIds(List.of(3, 4, 5));
    parentDar.setDatasetIds(List.of(3, 4, 5));
    progressReport.setSubmissionDate(FIXED_TIMESTAMP);
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    progressReport.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("test"), "", 2));

    when(userService.findUserById(2)).thenReturn(signingOfficial);
    when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
        .thenReturn(progressReport);
    when(dataAccessRequestDAO.findDatasetIdsByCollectionId(parentDar.getCollectionId()))
        .thenReturn(List.of(3, 4, 5));
    doThrow(new RuntimeException("notification failed"))
        .when(emailService)
        .sendMessage(any(SubmittedCloseoutMessage.class), any());

    progressReport.setDatasetIds(List.of());

    DataAccessRequest createdProgressReport =
        assertDoesNotThrow(
            () -> service.createProgressReport(user, progressReport, parentDar, request));

    assertNotNull(createdProgressReport);
  }

  @Test
  void findDatasetDaaSnapshotsByReferenceId() {
    DataAccessRequest dar = generateDataAccessRequest();
    Timestamp capturedAt = FIXED_TIMESTAMP;
    when(dataAccessRequestDAO.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(daaDAO.findDatasetDaaSnapshotsByReferenceId(dar.getReferenceId()))
        .thenReturn(
            List.of(
                new DatasetDaaSnapshotDetail(1, 10, capturedAt),
                new DatasetDaaSnapshotDetail(2, 20, capturedAt)));

    Map<Integer, DatasetDaaSnapshot> snapshots =
        service.findDatasetDaaSnapshotsByReferenceId(dar.getReferenceId());

    assertEquals(2, snapshots.size());
    assertEquals(new DatasetDaaSnapshot(10, capturedAt), snapshots.get(1));
    assertEquals(new DatasetDaaSnapshot(20, capturedAt), snapshots.get(2));
  }

  @Test
  void findDatasetDaaSnapshotsByReferenceIdNotFound() {
    DataAccessRequest dar = generateDataAccessRequest();
    when(dataAccessRequestDAO.findByReferenceId(dar.getReferenceId())).thenReturn(dar);
    when(daaDAO.findDatasetDaaSnapshotsByReferenceId(dar.getReferenceId())).thenReturn(List.of());

    assertThrows(
        NotFoundException.class,
        () -> service.findDatasetDaaSnapshotsByReferenceId(dar.getReferenceId()));
  }

  // A cancel that committed after the resource loaded the parent is caught under the lock, for a
  // closeout as for a renewal.
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void createProgressReportRejectsParentCanceledBeforeTheLock(boolean closeoutReport) {
    mockTransactionalDaos();
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    signingOfficial.setSigningOfficialRole();
    DataAccessRequest parent = generateDataAccessRequest();
    parent.setSubmissionDate(FIXED_TIMESTAMP);
    parent.setUserId(user.getUserId());
    parent.setDatasetIds(List.of(3));
    DataAccessRequest report = generateProgressReport();
    report.setParentId(parent.getId());
    report.setCollectionId(parent.getCollectionId());
    if (closeoutReport) {
      report.setDatasetIds(List.of(3));
      report.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("Completed"), "", 2));
    } else {
      parent.setDatasetIds(report.getDatasetIds());
      mockApprovedDatasets(report.getDatasetIds());
    }
    lenient().when(userService.findUserById(2)).thenReturn(signingOfficial);
    lenient()
        .when(dataAccessRequestDAO.findDatasetIdsByCollectionId(parent.getCollectionId()))
        .thenReturn(List.of(3));
    when(dataAccessRequestDAO.isCanceled(parent.getReferenceId())).thenReturn(true);

    assertThrows(
        ConsentConflictException.class,
        () -> service.createProgressReport(user, report, parent, request));
    InOrder order = inOrder(dataAccessRequestDAO);
    order.verify(dataAccessRequestDAO).lockCollection(parent.getCollectionId());
    order.verify(dataAccessRequestDAO).isCanceled(parent.getReferenceId());
    verify(dataAccessRequestDAO, never())
        .insertProgressReport(any(), any(), any(), any(), any(), any());
  }

  @Test
  void createProgressReportRejectsCloseoutCommittedBeforeTheLock() {
    mockTransactionalDaos();
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    signingOfficial.setSigningOfficialRole();
    DataAccessRequest parent = generateDataAccessRequest();
    parent.setSubmissionDate(FIXED_TIMESTAMP);
    parent.setUserId(user.getUserId());
    DataAccessRequest closeout = generateProgressReport();
    closeout.setParentId(parent.getId());
    closeout.setCollectionId(parent.getCollectionId());
    closeout.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("Completed"), "", 2));
    when(userService.findUserById(2)).thenReturn(signingOfficial);
    when(dataAccessRequestDAO.findDatasetIdsByCollectionId(parent.getCollectionId()))
        .thenReturn(List.of(3));
    when(dataAccessRequestDAO.hasSubmittedCloseout(parent.getCollectionId())).thenReturn(true);
    assertThrows(
        ConsentConflictException.class,
        () -> service.createProgressReport(user, closeout, parent, request));
    // The closeout check runs once, under the lock.
    InOrder order = inOrder(dataAccessRequestDAO);
    order.verify(dataAccessRequestDAO).lockCollection(parent.getCollectionId());
    order.verify(dataAccessRequestDAO).hasSubmittedCloseout(parent.getCollectionId());
    verify(dataAccessRequestDAO).hasSubmittedCloseout(parent.getCollectionId());
    verify(dataAccessRequestDAO, never())
        .insertProgressReport(any(), any(), any(), any(), any(), any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void createProgressReportRechecksOpenDataAccessElectionsUnderLock(boolean dataAccess) {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    lenient()
        .when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    // An election opened after the resource's preflight check. Only DataAccess elections block.
    Election election = new Election();
    election.setReferenceId(parentDar.getReferenceId());
    election.setElectionType(
        // The alternative is a legacy RP election
        dataAccess ? ElectionType.DATA_ACCESS.getValue() : "RP");
    when(electionDAO.findOpenElectionsByReferenceIds(List.of(parentDar.getReferenceId())))
        .thenReturn(List.of(election));

    if (dataAccess) {
      assertThrows(
          BadRequestException.class,
          () -> service.createProgressReport(user, progressReport, parentDar, request));
      verify(dataAccessRequestDAO, never())
          .insertProgressReport(any(), any(), any(), any(), any(), any());
    } else {
      when(dataAccessRequestDAO.findByReferenceId(progressReport.getReferenceId()))
          .thenReturn(progressReport);
      assertNotNull(service.createProgressReport(user, progressReport, parentDar, request));
      verify(dataAccessRequestDAO).insertProgressReport(any(), any(), any(), any(), any(), any());
    }
    InOrder order = inOrder(dataAccessRequestDAO, electionDAO);
    order.verify(dataAccessRequestDAO).lockCollection(parentDar.getCollectionId());
    order.verify(electionDAO).findOpenElectionsByReferenceIds(List.of(parentDar.getReferenceId()));
    verify(electionDAO, never()).cancelOpenElectionsByCollectionId(any());
  }

  @Test
  void createCloseoutCancelsOpenElectionsInTheCollectionUnderLock() {
    mockTransactionalDaos();
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    signingOfficial.setSigningOfficialRole();
    DataAccessRequest parent = generateDataAccessRequest();
    parent.setSubmissionDate(FIXED_TIMESTAMP);
    parent.setUserId(user.getUserId());
    DataAccessRequest closeout = generateProgressReport();
    closeout.setParentId(parent.getId());
    closeout.setCollectionId(parent.getCollectionId());
    closeout.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("Completed"), "", 2));
    when(userService.findUserById(2)).thenReturn(signingOfficial);
    when(dataAccessRequestDAO.findDatasetIdsByCollectionId(parent.getCollectionId()))
        .thenReturn(List.of(3));
    when(dataAccessRequestDAO.findByReferenceId(closeout.getReferenceId())).thenReturn(closeout);

    assertNotNull(service.createProgressReport(user, closeout, parent, request));

    // A closeout ends the collection's open elections instead of being blocked by them.
    verify(electionDAO, never()).findOpenElectionsByReferenceIds(any());
    InOrder order = inOrder(dataAccessRequestDAO, electionDAO);
    order.verify(dataAccessRequestDAO).lockCollection(parent.getCollectionId());
    order
        .verify(dataAccessRequestDAO)
        .insertProgressReport(any(), any(), any(), any(), any(), any());
    order.verify(electionDAO).cancelOpenElectionsByCollectionId(parent.getCollectionId());
  }

  @Test
  void createProgressReportRejectsClosedOutCollection() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    // Like the real query, which finds no approvals once the collection is closed out.
    lenient()
        .when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.of());
    when(dataAccessRequestDAO.hasSubmittedCloseout(parentDar.getCollectionId())).thenReturn(true);

    assertThrows(
        ConsentConflictException.class,
        () -> service.createProgressReport(user, progressReport, parentDar, request));
    verify(dataAccessRequestDAO, never()).findDatasetApprovalsByDar(any());
    verify(dataAccessRequestDAO, never())
        .insertProgressReport(any(), any(), any(), any(), any(), any());
    verify(electionDAO, never()).findOpenElectionsByReferenceIds(any());
  }

  @Test
  void createProgressReportFailsIfNonApprovedDatasets() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.of());
    assertThrows(
        BadRequestException.class,
        () -> service.createProgressReport(user, progressReport, parentDar, request));
    verify(dataAccessRequestDAO, never())
        .insertProgressReport(any(), any(), any(), any(), any(), any());
  }

  @Test
  void createProgressReportFailsIfDAOOperationFails() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    when(dataAccessRequestDAO.findDatasetApprovalsByDar(parentDar.getReferenceId()))
        .thenReturn(Set.copyOf(progressReport.getDatasetIds()));
    doThrow(new UnableToExecuteStatementException("Test exception"))
        .when(dataAccessRequestDAO)
        .insertProgressReport(
            parentDar.getId(),
            parentDar.getCollectionId(),
            progressReport.referenceId,
            user.getUserId(),
            progressReport.data,
            user.getEraCommonsId());
    assertThrows(
        BadRequestException.class,
        () -> service.createProgressReport(user, progressReport, parentDar, request));
  }

  @Test
  void createProgressReportReturnsConflictWhenTheLockCannotBeTaken() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    // lock_timeout expired while another request held the collection lock.
    doThrow(
            new UnableToExecuteStatementException(
                "lock", new SQLException("canceling statement due to lock timeout", "55P03"), null))
        .when(dataAccessRequestDAO)
        .lockCollection(parentDar.getCollectionId());

    assertThrows(
        ConsentConflictException.class,
        () -> service.createProgressReport(user, progressReport, parentDar, request));
    verify(dataAccessRequestDAO, never())
        .insertProgressReport(any(), any(), any(), any(), any(), any());
  }

  @Test
  void createProgressReportReturnsBadRequestForStatementFailureWithoutSqlState() {
    mockTransactionalDaos();
    DataAccessRequest parentDar = generateDataAccessRequest();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setParentId(parentDar.getId());
    progressReport.setCollectionId(parentDar.getCollectionId());
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(progressReport.getDatasetIds());
    parentDar.setUserId(user.getUserId());
    doThrow(
            new UnableToExecuteStatementException(
                "insert", new SQLException("synthetic failure without SQLState"), null))
        .when(dataAccessRequestDAO)
        .lockCollection(parentDar.getCollectionId());

    assertThrows(
        BadRequestException.class,
        () -> service.createProgressReport(user, progressReport, parentDar, request));
  }

  private User createRequestingUser() {
    User requestingUser = new User(1, "requestor@test.com", "Requestor", FIXED_DATE, roles);
    requestingUser.setInstitutionId(1);
    Institution institution = new Institution();
    institution.setName("Test Institution");
    requestingUser.setInstitution(institution);
    return requestingUser;
  }

  @Test
  void validateProgressReportParentDarIsDraft() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequest parentDar = generateDataAccessRequest();
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(
        exception.getMessage(),
        containsString("Cannot create a progress report for a draft Data Access Request"));
  }

  @Test
  void validateProgressReportNoDatasetIds() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setDatasetIds(Collections.emptyList());
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(exception.getMessage(), containsString("At least one dataset is required"));
  }

  @Test
  void validateProgressReportNoSummary() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.getData().setProgressReportSummary(null);
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(exception.getMessage(), containsString("Progress report summary is required"));
  }

  @Test
  void validateProgressReportInvalidDatasetIds() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setDatasetIds(List.of(3, 4, 5)); // IDs not all in parent DAR
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setDatasetIds(List.of(1, 2, 3));
    parentDar.setUserId(user.getUserId());
    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(
        exception.getMessage(),
        containsString("Progress report can only be created for datasets in the parent DAR"));
  }

  @Test
  void validateProgressReportCloseoutNotFoundSO() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    progressReport.setDatasetIds(List.of(3, 4, 5));
    parentDar.setDatasetIds(List.of(3, 4, 5));
    progressReport.setSubmissionDate(FIXED_TIMESTAMP);
    progressReport.setParentId(parentDar.getId());
    progressReport.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("test"), "", 2));

    doThrow(NotFoundException.class).when(userService).findUserById(2);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(
        exception.getMessage(),
        containsString("The selected signing official in the closeout was not found."));
  }

  @Test
  void validateProgressReportCloseoutNotSameInstitutionSO() {
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId() + 1);
    DataAccessRequest progressReport = generateProgressReport();
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    progressReport.setDatasetIds(List.of(3, 4, 5));
    parentDar.setDatasetIds(List.of(3, 4, 5));
    progressReport.setSubmissionDate(FIXED_TIMESTAMP);
    progressReport.setParentId(parentDar.getId());
    progressReport.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("test"), "", 2));

    when(userService.findUserById(2)).thenReturn(signingOfficial);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(
        exception.getMessage(),
        containsString(
            "The signing official selected in the closeout is not in the same institution as the submitter."));
  }

  @Test
  void validateProgressReportCloseoutSameInstitutionNotAnSO() {
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    DataAccessRequest progressReport = generateProgressReport();
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    progressReport.setDatasetIds(List.of(3, 4, 5));
    parentDar.setDatasetIds(List.of(3, 4, 5));
    progressReport.setSubmissionDate(FIXED_TIMESTAMP);
    progressReport.setParentId(parentDar.getId());
    progressReport.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("test"), "", 2));

    when(userService.findUserById(2)).thenReturn(signingOfficial);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(
        exception.getMessage(),
        containsString("The selected signing official is not a signing official"));
  }

  @Test
  void validateProgressReportCloseout() {
    User user = createUserWithPrerequisites();
    User signingOfficial = createUserWithPrerequisites();
    signingOfficial.setInstitutionId(user.getInstitutionId());
    signingOfficial.setSigningOfficialRole();
    DataAccessRequest progressReport = generateProgressReport();
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setUserId(user.getUserId());
    progressReport.setDatasetIds(List.of(3, 4, 5));
    parentDar.setDatasetIds(List.of(3, 4, 5));
    progressReport.setSubmissionDate(FIXED_TIMESTAMP);
    progressReport.setParentId(parentDar.getId());
    progressReport.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("test"), "", 2));

    when(userService.findUserById(2)).thenReturn(signingOfficial);

    assertDoesNotThrow(() -> service.validateProgressReport(user, progressReport, parentDar));
    // A progress report names only datasets of its parent, so it skips the visibility check.
    verifyNoInteractions(datasetService);
  }

  @Test
  void validateProgressReport() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setDatasetIds(List.of(1, 2));
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setDatasetIds(List.of(1, 2, 3));
    parentDar.setUserId(user.getUserId());
    assertDoesNotThrow(() -> service.validateProgressReport(user, progressReport, parentDar));
  }

  @Test
  void validateProgressReportWithCollaboratorsAndStaffInSameInstitution() {
    User user = createUserWithPrerequisites();
    user.setLibraryCard(new LibraryCard());
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setDatasetIds(List.of(1, 2));
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequestData progressReportData = progressReport.getData();
    Collaborator collaborator1 = createCollaborator("1" + user.getEmail());
    progressReportData.setInternalCollaborators(Collections.singletonList(collaborator1));
    Collaborator collaborator2 = createCollaborator("2" + user.getEmail());
    progressReportData.setLabCollaborators(Collections.singletonList(collaborator2));
    User collaborator1User = createUserWithPrerequisites();
    collaborator1User.setEmail(collaborator1.email());
    collaborator1User.setInstitutionId(user.getInstitutionId());
    collaborator1User.setLibraryCard(new LibraryCard());
    User collaborator2User = createUserWithPrerequisites();
    collaborator2User.setEmail(collaborator2.email());
    collaborator2User.setInstitutionId(user.getInstitutionId());
    collaborator2User.setLibraryCard(new LibraryCard());
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setDatasetIds(List.of(1, 2, 3));
    parentDar.setUserId(user.getUserId());
    when(userDAO.findUserByEmail(collaborator1.email())).thenReturn(collaborator1User);
    when(userDAO.findUserByEmail(collaborator2.email())).thenReturn(collaborator2User);
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    assertDoesNotThrow(() -> service.validateProgressReport(user, progressReport, parentDar));
  }

  @Test
  void validateProgressReportWithCollaboratorsAndStaffInInvalidInstitution() {
    User user = createUserWithPrerequisites();
    DataAccessRequest progressReport = generateProgressReport();
    progressReport.setDatasetIds(List.of(1, 2));
    mockApprovedDatasets(progressReport.getDatasetIds());
    DataAccessRequestData progressReportData = progressReport.getData();
    Collaborator collaborator1 = createCollaborator("alice@1otherdomain.org");
    progressReportData.setInternalCollaborators(Collections.singletonList(collaborator1));
    Collaborator collaborator2 = createCollaborator("eve@yetanotherdomain.org");
    progressReportData.setLabCollaborators(Collections.singletonList(collaborator2));
    DataAccessRequest parentDar = generateDataAccessRequest();
    parentDar.setSubmissionDate(FIXED_TIMESTAMP);
    parentDar.setDatasetIds(List.of(1, 2, 3));
    parentDar.setUserId(user.getUserId());
    when(userDAO.findUserByEmail(collaborator1.email())).thenReturn(user);
    when(institutionService.findInstitutionForEmail(any())).thenReturn(null);
    BadRequestException badRequestException =
        assertThrows(
            BadRequestException.class,
            () -> service.validateProgressReport(user, progressReport, parentDar));
    assertThat(
        badRequestException.getMessage(),
        containsString(
"""
All listed personnel must share the same institutional affiliation and have a library card.  The \
following list of roles and members must have email addresses associated with your institution or \
library cards issued: Internal Collaborator member:  (missing institution) alice@1otherdomain.org, \
Lab staff member:  (missing institution) eve@yetanotherdomain.org, Lab staff member:  (missing \
library card) eve@yetanotherdomain.org\
"""));
  }

  @Test
  void validateCommonNullUserThrows() {
    DataAccessRequest dar = generateDataAccessRequest();
    assertThrows(
        IllegalArgumentException.class,
        () -> service.validateCommonDarAndProgressReportElements(null, dar));
  }

  @Test
  void validateCommonNullDarThrows() {
    User user = createUserWithPrerequisites();
    assertThrows(
        IllegalArgumentException.class,
        () -> service.validateCommonDarAndProgressReportElements(user, null));
  }

  @Test
  void validateCommonNullDarDataThrows() {
    User user = createUserWithPrerequisites();
    DataAccessRequest dar = new DataAccessRequest();
    dar.setReferenceId(UUID.randomUUID().toString());
    dar.setData(null);
    assertThrows(
        IllegalArgumentException.class,
        () -> service.validateCommonDarAndProgressReportElements(user, dar));
  }

  @Test
  void validateCommonNullReferenceIdThrows() {
    User user = createUserWithPrerequisites();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setReferenceId(null);
    assertThrows(
        IllegalArgumentException.class,
        () -> service.validateCommonDarAndProgressReportElements(user, dar));
  }

  @Test
  void validateCommonDoesNotThrow() {
    User validUser = createUserWithPrerequisites();
    DataAccessRequest validDar = generateDataAccessRequest();
    when(dataSetDAO.findDatasetsByIdList(validDar.getDatasetIds()))
        .thenReturn(List.of(approvedDataset(validDar.getDatasetIds().getFirst())));
    assertDoesNotThrow(
        () -> service.validateCommonDarAndProgressReportElements(validUser, validDar));
  }

  @Test
  void validateCommonNoLibraryCard() {
    User validUser = createRequestingUser();
    DataAccessRequest validDar = generateDataAccessRequest();
    validDar.getData().setPiName(validUser.getDisplayName());
    validDar.getData().setPiEmail(validUser.getEmail());
    assertThrows(
        NIHComplianceRuleException.class,
        () -> service.validateCommonDarAndProgressReportElements(validUser, validDar));
  }

  @Test
  void validateCommonDatasetsNotApprovedThrows() {
    User validUser = createUserWithPrerequisites();
    DataAccessRequest validDar = generateDataAccessRequest();
    when(dataSetDAO.findDatasetsByIdList(validDar.getDatasetIds()))
        .thenReturn(List.of(unapprovedDataset(validDar.getDatasetIds().getFirst())));

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateCommonDarAndProgressReportElements(validUser, validDar));
    assertThat(
        exception.getMessage(),
        containsString(
            "All datasets in the DAR must be approved by their respective DAC to create a data access request or progress report."));
  }

  @Test
  void validateRequestDatasetsAreApprovedDoesNotThrowWhenAllApproved() {
    DataAccessRequest dar = generateDataAccessRequest();
    Integer datasetId = dar.getDatasetIds().getFirst();
    when(dataSetDAO.findDatasetsByIdList(dar.getDatasetIds()))
        .thenReturn(List.of(approvedDataset(datasetId)));

    assertDoesNotThrow(() -> service.validateRequestDatasetsAreApproved(dar));
  }

  @Test
  void validateRequestDatasetsAreApprovedThrowsWhenAnyDatasetUnapproved() {
    DataAccessRequest dar = generateDataAccessRequest();
    Integer datasetId = dar.getDatasetIds().getFirst();
    when(dataSetDAO.findDatasetsByIdList(dar.getDatasetIds()))
        .thenReturn(List.of(unapprovedDataset(datasetId)));

    BadRequestException exception =
        assertThrows(
            BadRequestException.class, () -> service.validateRequestDatasetsAreApproved(dar));
    assertThat(
        exception.getMessage(),
        containsString(
            "All datasets in the DAR must be approved by their respective DAC to create a data access request or progress report."));
  }

  @Test
  void validateDarNullUser() {
    DataAccessRequest dar = generateDataAccessRequest();
    assertThrows(IllegalArgumentException.class, () -> service.validateDar(null, dar));
  }

  @Test
  void validateDarNullDar() {
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    assertThrows(IllegalArgumentException.class, () -> service.validateDar(user, null));
  }

  @Test
  void validateDarNullReferenceId() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setReferenceId(null);
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    assertThrows(IllegalArgumentException.class, () -> service.validateDar(user, dar));
  }

  @Test
  void validateDarNullData() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setData(null);
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    assertThrows(IllegalArgumentException.class, () -> service.validateDar(user, dar));
  }

  @Test
  void validateDarNoLibraryCards() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    assertThrows(NIHComplianceRuleException.class, () -> service.validateDar(user, dar));
  }

  @Test
  void validateDarDifferentPiEmail() {
    User validUser = createUserWithPrerequisites();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setPiEmail("otheremail@example.com");
    assertThrows(BadRequestException.class, () -> service.validateDar(validUser, dar));
  }

  @Test
  void validateDarDifferentPiName() {
    User validUser = createUserWithPrerequisites();
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setPiName("Other Name");
    assertThrows(BadRequestException.class, () -> service.validateDar(validUser, dar));
  }

  @Test
  void validateDar() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());
    assertDoesNotThrow(() -> service.validateDar(user, dar));
  }

  @Test
  void validateDarChecksThatTheResearcherCanSeeEachDataset() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    when(institutionService.findInstitutionForEmail(any())).thenReturn(user.getInstitution());

    assertDoesNotThrow(() -> service.validateDar(user, dar));
    verify(datasetService).findDatasetIdsNotRequestable(user, dar.getDatasetIds());
  }

  /**
   * A dataset the researcher cannot see gets the 404 of a missing dataset, before the approval
   * check could answer 400 for it.
   */
  @Test
  void validateDarRejectsADatasetTheResearcherCannotSee() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = createUserWithPrerequisites();
    when(datasetService.findDatasetIdsNotRequestable(user, dar.getDatasetIds()))
        .thenReturn(Set.of(dar.getDatasetIds().getFirst()));

    NotFoundException exception =
        assertThrows(NotFoundException.class, () -> service.validateDar(user, dar));
    assertEquals("One or more datasets in the request were not found.", exception.getMessage());
    verify(dataSetDAO, never()).findDatasetsByIdList(any());
  }

  /** A user without a library card is refused before any dataset is read. */
  @Test
  void validateDarChecksTheLibraryCardBeforeTheDatasets() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);

    assertThrows(NIHComplianceRuleException.class, () -> service.validateDar(user, dar));
    verifyNoInteractions(datasetService);
  }

  @Test
  void validateDarRejectsCloseoutSupplementOnOriginalDar() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.getData().setCloseoutSupplement(new CloseoutSupplement(List.of("Completed"), "", 2));
    User user = createUserWithPrerequisites();
    mockApprovedDatasets(dar.getDatasetIds());
    assertThrows(BadRequestException.class, () -> service.validateDar(user, dar));
  }

  @Test
  void testValidateInternalCollaboratorsNone() {
    User user = createRequestingUser();
    DataAccessRequest dar = createDataAccessRequest(List.of());
    assertDoesNotThrow(() -> service.validateInternalCollaborators(user, dar));
  }

  @Test
  void testValidateInternalCollaboratorsValid() {
    User requestingUser = createRequestingUser();
    Collaborator validCollaborator = createCollaborator();
    User collaboratorUser =
        new User(2, validCollaborator.email(), "Collaborator", FIXED_DATE, roles);
    collaboratorUser.setInstitutionId(requestingUser.getInstitutionId());
    LibraryCard libraryCard = new LibraryCard();
    collaboratorUser.setLibraryCard(libraryCard);
    DataAccessRequest dar = createDataAccessRequest(List.of(validCollaborator));
    when(institutionService.findInstitutionForEmail(collaboratorUser.getEmail()))
        .thenReturn(requestingUser.getInstitution());
    when(userDAO.findUserByEmail(validCollaborator.email())).thenReturn(collaboratorUser);

    assertDoesNotThrow(() -> service.validateInternalCollaborators(requestingUser, dar));
  }

  @Test
  void testValidateInternalCollaboratorsLibraryCard_NoInstitution() {
    User requestingUser = createRequestingUser();
    Collaborator validCollaborator = createCollaborator();
    User collaboratorUser =
        new User(2, validCollaborator.email(), "Collaborator", FIXED_DATE, roles);
    collaboratorUser.setInstitutionId(requestingUser.getInstitutionId());
    LibraryCard libraryCard = new LibraryCard();
    collaboratorUser.setLibraryCard(libraryCard);
    DataAccessRequest dar = createDataAccessRequest(List.of(validCollaborator));
    when(userDAO.findUserByEmail(validCollaborator.email())).thenReturn(collaboratorUser);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateInternalCollaborators(requestingUser, dar));
    assertEquals(
        """
 All listed personnel must share the same institutional affiliation and have a library card.  \
 The following list of roles and members must have email addresses associated with your \
 institution or library cards issued: Internal Collaborator member:  (missing institution) %s\
 """
            .formatted(collaboratorUser.getEmail()),
        exception.getMessage());
  }

  @Test
  void testValidateInternalCollaboratorsDoesNotExist() {
    User requestingUser = createRequestingUser();
    Collaborator invalidCollaborator = createCollaborator();
    DataAccessRequest dar = createDataAccessRequest(List.of(invalidCollaborator));
    when(userDAO.findUserByEmail(invalidCollaborator.email())).thenReturn(null);

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateInternalCollaborators(requestingUser, dar));
    assertEquals(
        """
    All listed personnel must share the same institutional affiliation and have a \
    library card.  The following list of roles and members must have email addresses associated with your \
    institution or library cards issued: Internal Collaborator member:  (missing institution) \
    %s, Internal Collaborator member:  (missing library card) %s\
    """
            .formatted(invalidCollaborator.email(), invalidCollaborator.email()),
        exception.getMessage());
  }

  @Test
  void testValidateInternalCollaboratorsNoLibraryCard() {
    User requestingUser = createRequestingUser();
    Collaborator invalidCollaborator = createCollaborator();
    User collaboratorUser =
        new User(2, invalidCollaborator.email(), "Collaborator", FIXED_DATE, roles);
    collaboratorUser.setInstitutionId(requestingUser.getInstitutionId());
    DataAccessRequest dar = createDataAccessRequest(List.of(invalidCollaborator));
    when(userDAO.findUserByEmail(invalidCollaborator.email())).thenReturn(collaboratorUser);
    when(institutionService.findInstitutionForEmail(invalidCollaborator.email()))
        .thenReturn(requestingUser.getInstitution());

    BadRequestException exception =
        assertThrows(
            BadRequestException.class,
            () -> service.validateInternalCollaborators(requestingUser, dar));
    assertEquals(
"""
All listed personnel must share the same institutional affiliation and have a library card.  \
The following list of roles and members must have email addresses associated with your \
institution or library cards issued: Internal Collaborator member:  \
(missing library card) %s\
"""
            .formatted(collaboratorUser.getEmail()),
        exception.getMessage());
  }

  @Test
  void testSaveDocumentRejectsASubmittedDar() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setSubmissionDate(new Timestamp(1000));
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);

    assertThrows(
        SubmittedDARCannotBeEditedException.class,
        () -> service.saveDocument(user, dar, DarDocumentType.IRB));
    verify(dataAccessRequestServiceDAO, never()).saveDocument(any(), any(), any());
  }

  @Test
  void testUpdateByReferenceIdVersion2() {
    DataAccessRequest dar = generateDataAccessRequest();
    dar.setCollectionId(randomInt(0, 100));
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    dar.addDatasetIds(List.of(1, 2, 3));
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of()));
    DataAccessRequest newDar = service.updateByReferenceId(user, dar);
    assertNotNull(newDar);
  }

  @Test
  void testUpdateByReferenceIdDeadlockIsConflict() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    // A collection-first writer (resubmit, cancel, SO approval) held the collection lock.
    doThrow(
            new UnableToExecuteStatementException(
                "lock", new SQLException("deadlock detected", "40P01"), null))
        .when(dataAccessRequestServiceDAO)
        .updateByReferenceId(user, dar, List.of("status"));

    assertThrows(ConsentConflictException.class, () -> service.updateByReferenceId(user, dar));
  }

  @Test
  void testUpdateByReferenceIdVersion2_WithCollection() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    dar.addDatasetIds(List.of(1, 2, 3));
    when(dataAccessRequestServiceDAO.updateByReferenceId(user, dar, List.of("status")))
        .thenReturn(new DraftSave(dar, List.of()));
    DataAccessRequest newDar = service.updateByReferenceId(user, dar);
    assertNotNull(newDar);
  }

  @Test
  void testGetUsersApprovedForDataset() {
    Dataset d = new Dataset();
    d.setDatasetId(10);

    User user1 = new User();
    user1.setUserId(10);
    User user2 = new User();
    user2.setUserId(20);

    DataAccessRequest dar1 = new DataAccessRequest();
    dar1.setUserId(user1.getUserId());
    DataAccessRequest dar2 = new DataAccessRequest();
    dar2.setUserId(user2.getUserId());
    when(dataAccessRequestDAO.findApprovedDARsByDatasetId(d.getDatasetId()))
        .thenReturn(List.of(dar1, dar2));

    assertEquals(List.of(dar1, dar2), service.getApprovedDARsForDataset(d));
  }

  @Test
  void testHasAcknowledgedRequiredDaas() {
    Dataset d = new Dataset();
    d.setDatasetId(10);
    Integer daaId = 1;
    DataAccessRequest dar = new DataAccessRequest();
    dar.setDatasetIds(List.of(d.getDatasetId()));
    DataAccessRequestData darData = new DataAccessRequestData();
    darData.setDaaIds(Set.of(daaId));
    dar.setData(darData);
    when(daaDAO.findDaaIdsByDatasetIds(List.of(d.getDatasetId()))).thenReturn(Set.of(daaId));

    assertDoesNotThrow(() -> service.hasAcknowledgedRequiredDaas(dar));
  }

  @Test
  void testHasAcknowledgedRequiredDaas_No_DAA_Submitted() {
    Dataset d = new Dataset();
    d.setDatasetId(10);
    Integer daaId = 1;
    DataAccessRequest dar = new DataAccessRequest();
    dar.setDatasetIds(List.of(d.getDatasetId()));
    DataAccessRequestData darData = new DataAccessRequestData();
    darData.setDaaIds(Set.of());
    dar.setData(darData);
    when(daaDAO.findDaaIdsByDatasetIds(List.of(d.getDatasetId()))).thenReturn(Set.of(daaId));

    assertThrows(BadRequestException.class, () -> service.hasAcknowledgedRequiredDaas(dar));
  }

  @Test
  void testHasRequiredDaas_No_DAA_Acknowledged_Required() {
    Dataset d = new Dataset();
    d.setDatasetId(10);
    Integer daaId = 1;
    DataAccessRequest dar = new DataAccessRequest();
    dar.setDatasetIds(List.of(d.getDatasetId()));
    DataAccessRequestData darData = new DataAccessRequestData();
    darData.setDaaIds(Set.of(daaId));
    dar.setData(darData);
    when(daaDAO.findDaaIdsByDatasetIds(List.of(d.getDatasetId()))).thenReturn(Set.of());

    assertThrows(BadRequestException.class, () -> service.hasAcknowledgedRequiredDaas(dar));
  }

  @Test
  void testHasAcknowledgedRequiredDaas_No_Datasets() {
    DataAccessRequest dar = new DataAccessRequest();
    assertThrows(BadRequestException.class, () -> service.hasAcknowledgedRequiredDaas(dar));
  }

  @Test
  void testHasRequiredDaas_No_DAA_Submitted_OR_Acknowledged_Required_Allowed() {
    Dataset d = new Dataset();
    d.setDatasetId(10);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setDatasetIds(List.of(d.getDatasetId()));
    DataAccessRequestData darData = new DataAccessRequestData();
    darData.setDaaIds(Set.of());
    dar.setData(darData);
    when(daaDAO.findDaaIdsByDatasetIds(List.of(d.getDatasetId()))).thenReturn(Set.of());

    assertDoesNotThrow(() -> service.hasAcknowledgedRequiredDaas(dar));
  }

  /** A draft's collection read returns its datasets, so a draft cannot hold a hidden one. */
  @Test
  void testInsertDraftDataAccessRequestRejectsADatasetTheResearcherCannotSee() {
    User user = new User();
    user.setUserId(1);
    user.setLibraryCard(new LibraryCard());
    DataAccessRequest draft = generateDataAccessRequest();
    when(datasetService.findDatasetIdsNotRequestable(user, draft.getDatasetIds()))
        .thenReturn(Set.of(draft.getDatasetIds().getFirst()));

    assertThrows(NotFoundException.class, () -> service.insertDraftDataAccessRequest(user, draft));
    verify(dataAccessRequestDAO, never()).insertDraftDataAccessRequest(any(), any(), any());
    verify(dataAccessRequestDAO, never()).insertAllDarDatasets(any());
  }

  /** A draft save checks only the datasets it adds, and refuses a hidden one before saving. */
  @Test
  void testUpdateByReferenceIdRejectsAnAddedDatasetTheResearcherCannotSee() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    Integer held = dar.getDatasetIds().getFirst();
    dar.setDatasetIds(List.of(held, 999));
    when(dataAccessRequestDAO.findAllDARDatasetRelations(List.of(dar.getReferenceId())))
        .thenReturn(List.of(held));
    when(datasetService.findDatasetIdsNotRequestable(user, Set.of(999))).thenReturn(Set.of(999));

    assertThrows(
        NotFoundException.class, () -> service.updateByReferenceId(user, dar, List.of("status")));
    verify(dataAccessRequestServiceDAO, never()).updateByReferenceId(any(), any(), any());
  }

  @Test
  void testUpdateByReferenceIdSavesAnAddedDatasetTheResearcherCanSee() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    Integer held = dar.getDatasetIds().getFirst();
    dar.setDatasetIds(List.of(held, 999));
    when(dataAccessRequestDAO.findAllDARDatasetRelations(List.of(dar.getReferenceId())))
        .thenReturn(List.of(held));
    when(datasetService.findDatasetIdsNotRequestable(user, Set.of(999))).thenReturn(Set.of());
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of()));

    assertEquals(dar, service.updateByReferenceId(user, dar, List.of("status")));
  }

  @Test
  void testInsertDraftDataAccessRequestChecksTheLibraryCardFirst() {
    User user = new User();
    user.setUserId(1);
    DataAccessRequest draft = generateDataAccessRequest();

    assertThrows(
        LibraryCardRequiredException.class,
        () -> service.insertDraftDataAccessRequest(user, draft));
    verifyNoInteractions(datasetService);
  }

  /**
   * A dataset the draft already holds is not checked again, so a draft whose dataset was hidden
   * after it was added can still be saved.
   */
  @Test
  void testUpdateByReferenceIdDoesNotRecheckDatasetsTheDraftHolds() {
    DataAccessRequest dar = generateDataAccessRequest();
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    when(dataAccessRequestDAO.findAllDARDatasetRelations(List.of(dar.getReferenceId())))
        .thenReturn(List.copyOf(dar.getDatasetIds()));
    when(dataAccessRequestServiceDAO.updateByReferenceId(any(), any(), any()))
        .thenReturn(new DraftSave(dar, List.of()));

    assertEquals(dar, service.updateByReferenceId(user, dar, List.of("status")));
    verifyNoInteractions(datasetService);
  }

  @Test
  void testInsertDraftDataAccessRequest() {
    User user = new User();
    user.setUserId(1);
    user.setLibraryCard(new LibraryCard());
    DataAccessRequest draft = generateDataAccessRequest();
    doNothing().when(dataAccessRequestDAO).insertDraftDataAccessRequest(any(), any(), any());
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(draft);
    DataAccessRequest dar = service.insertDraftDataAccessRequest(user, draft);
    assertNotNull(dar);
  }

  @Test
  void testInsertDraftDataAccessRequestFailure() {
    assertThrows(
        IllegalArgumentException.class, () -> service.insertDraftDataAccessRequest(null, null));
  }

  private DataAccessRequest generateProgressReport() {
    DataAccessRequest progressReport = generateDataAccessRequest();
    progressReport.getData().setProgressReportSummary("Progress Report Summary");
    progressReport
        .getData()
        .setIntellectualProperties(
            List.of(
                new IntellectualProperty(
                    "Patent",
                    "Description of patent",
                    "Test Assignee",
                    "US12345678",
                    "2024-01-01",
                    "Active",
                    "https://example.com",
                    "contact@example.com",
                    "ip-123",
                    "study-456",
                    List.of("tag1", "tag2"))));
    return progressReport;
  }

  private DataAccessRequest generateDataAccessRequest() {
    DataAccessRequest dar = new DataAccessRequest();
    DataAccessRequestData data = new DataAccessRequestData();
    dar.setId(new Random().nextInt());
    dar.setCollectionId(new Random().nextInt());
    dar.setReferenceId(UUID.randomUUID().toString());
    data.setReferenceId(dar.getReferenceId());
    dar.addDatasetId(1);
    data.setPiCountryOfOperation("United States of America (the)");
    data.setPiName(USER_NAME);
    data.setPiEmail(USER_EMAIL);
    data.setItDirectorEmail(IT_EMAIL);
    data.setSigningOfficialEmail(SO_EMAIL);
    data.setForProfit(false);
    data.setAddiction(false);
    data.setAnvilUse(true);
    data.setCloudUse(true);
    data.setCloudProvider("Google Cloud");
    data.setCloudProviderDescription("Google");
    data.setControls(false);
    data.setOneGender(false);
    data.setPediatric(false);
    data.setHmb(false);
    data.setDiseases(false);
    data.setSexualDiseases(false);
    data.setPoa(false);
    data.setIllegalBehavior(false);
    data.setProjectTitle("Title");
    data.setStigmatizedDiseases(false);
    data.setVulnerablePopulation(false);
    data.setPopulation(false);
    data.setPopulationMigration(true);
    data.setPsychiatricTraits(false);
    data.setNotHealth(true);
    data.setOntologies(Collections.emptyList());
    data.setMethods(false);
    data.setOther(false);
    dar.setData(data);
    dar.setSubmissionDate(null);
    return dar;
  }

  @Test
  void testFindAllDraftDataAccessRequests() {
    when(dataAccessRequestDAO.findAllDraftDataAccessRequests())
        .thenReturn(List.of(new DataAccessRequest()));
    List<DataAccessRequest> drafts = service.findAllDraftDataAccessRequests();
    assertEquals(1, drafts.size());
  }

  @Test
  void testFindAllDraftDataAccessRequestsByUser() {
    when(dataAccessRequestDAO.findAllDraftsByUserId(any()))
        .thenReturn(List.of(new DataAccessRequest()));
    List<DataAccessRequest> drafts = service.findAllDraftDataAccessRequestsByUser(1);
    assertEquals(1, drafts.size());
  }

  @Test
  void getDataAccessRequestsForUser() {
    List<DataAccessRequest> dars = List.of(new DataAccessRequest());
    when(dataAccessRequestDAO.findAllDataAccessRequests()).thenReturn(dars);
    when(dacService.filterDataAccessRequestsByDac(eq(dars), any())).thenReturn(dars);
    List<DataAccessRequest> foundDars = service.getDataAccessRequestsByUserRole(new User());
    assertEquals(1, foundDars.size());
  }

  @Test
  void testFindByReferenceId() {
    DataAccessRequest dar = new DataAccessRequest();
    when(dataAccessRequestDAO.findByReferenceId(any())).thenReturn(dar);
    DataAccessRequest foundDar = service.findByReferenceId("refId");
    assertEquals(dar, foundDar);
  }

  @Test
  void testFindByReferenceId_NotFound() {
    when(dataAccessRequestDAO.findByReferenceId(any())).thenThrow(new NotFoundException());
    assertThrows(NotFoundException.class, () -> service.findByReferenceId("referenceId"));
  }

  @Test
  void testDeleteDataAccessRequestAdmin() {
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequest dataAccessRequest = new DataAccessRequest();
    dataAccessRequest.setReferenceId(referenceId);
    User adminUser = new User();
    adminUser.setAdminRole();
    Election election = new Election();
    election.setElectionId(1);
    election.setReferenceId(referenceId);
    when(electionDAO.findElectionsByReferenceId(any())).thenReturn(List.of(election));

    assertThrows(
        NotAcceptableException.class, () -> service.deleteDataAccessRequest(dataAccessRequest));
  }

  @Test
  void testDeleteDataAccessRequestResearcherSuccess() {
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequest dataAccessRequest = new DataAccessRequest();
    dataAccessRequest.setReferenceId(referenceId);
    User user = new User();
    user.setResearcherRole();
    when(electionDAO.findElectionsByReferenceId(any())).thenReturn(List.of());
    doNothing().when(matchDAO).deleteMatchesByPurposeId(any());
    doNothing().when(dataAccessRequestDAO).deleteByReferenceId(any());
    doNothing().when(dataAccessRequestDAO).deleteDARDatasetRelationByReferenceId(any());

    assertDoesNotThrow(() -> service.deleteDataAccessRequest(dataAccessRequest));
  }

  @Test
  void testDeleteDataAccessRequestResearcherFailure() {
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequest dataAccessRequest = new DataAccessRequest();
    dataAccessRequest.setReferenceId(referenceId);
    User user = new User();
    user.setResearcherRole();
    Election election = new Election();
    election.setElectionId(1);
    election.setReferenceId(referenceId);
    when(electionDAO.findElectionsByReferenceId(any())).thenReturn(List.of(election));

    assertThrows(
        NotAcceptableException.class, () -> service.deleteDataAccessRequest(dataAccessRequest));
  }

  @Test
  void testDeleteDataAccessRequestSubmittedDarFailure() {
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequest dataAccessRequest = new DataAccessRequest();
    dataAccessRequest.setReferenceId(referenceId);
    dataAccessRequest.setSubmissionDate(FIXED_TIMESTAMP);

    assertThrows(
        BadRequestException.class, () -> service.deleteDataAccessRequest(dataAccessRequest));
  }

  @Test
  void testValidateNoKeyPersonnelDuplicates() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(PI_EMAIL);
    data.setItDirectorEmail(IT_EMAIL);
    data.setSigningOfficialEmail(SO_EMAIL);
    assertDoesNotThrow(() -> service.validateNoKeyPersonnelDuplicates(data));
  }

  @Test
  void testValidateNoKeyPersonnelDuplicatesBadPIEmail() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail("invalid");
    data.setItDirectorEmail(IT_EMAIL);
    data.setSigningOfficialEmail(SO_EMAIL);
    assertThrows(
        IllegalArgumentException.class, () -> service.validateNoKeyPersonnelDuplicates(data));
  }

  @Test
  void testValidateNoKeyPersonnelDuplicatesBadITDirectorEmail() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(PI_EMAIL);
    data.setItDirectorEmail("invalid");
    data.setSigningOfficialEmail(SO_EMAIL);
    assertThrows(
        IllegalArgumentException.class, () -> service.validateNoKeyPersonnelDuplicates(data));
  }

  @Test
  void testValidateNoKeyPersonnelDuplicatesBadSO() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(PI_EMAIL);
    data.setItDirectorEmail(IT_EMAIL);
    data.setSigningOfficialEmail("invalid");
    assertThrows(
        IllegalArgumentException.class, () -> service.validateNoKeyPersonnelDuplicates(data));
  }

  @Test
  void testValidateNoKeyPersonnelDuplicatesItDirector() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(PI_EMAIL);
    data.setItDirectorEmail(PI_EMAIL);
    data.setSigningOfficialEmail(SO_EMAIL);
    assertThrows(
        IllegalArgumentException.class, () -> service.validateNoKeyPersonnelDuplicates(data));
  }

  @Test
  void testValidateNoKeyPersonnelDuplicatesSO() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(PI_EMAIL);
    data.setItDirectorEmail(IT_EMAIL);
    data.setSigningOfficialEmail(PI_EMAIL);
    assertThrows(
        IllegalArgumentException.class, () -> service.validateNoKeyPersonnelDuplicates(data));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsThrowsException() {
    String badEmailAddress = "j@example.com";
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    Institution usersInstitution = new Institution();
    usersInstitution.setId(1);
    user.setInstitution(usersInstitution);
    DataAccessRequestData data = getDataAccessRequestData(badEmailAddress);

    Institution badInstitution = new Institution();
    badInstitution.setId(2);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(badInstitution);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(
        exception,
        badEmailAddress,
        List.of(
            "Principal Investigator",
            "Signing Official",
            "IT Director",
            "Internal Collaborator",
            "Lab staff"));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsDoesNotThrowException() {
    String goodEmailAddress = "j@example.com";
    User user = new User(1, "j@example.com", "Display Name", FIXED_DATE);
    Institution goodInstitution = new Institution();
    goodInstitution.setId(1);
    user.setInstitution(goodInstitution);
    user.setLibraryCard(new LibraryCard());
    DataAccessRequestData data = getDataAccessRequestData(goodEmailAddress);

    when(institutionService.findInstitutionForEmail(goodEmailAddress)).thenReturn(goodInstitution);
    when(userDAO.findUserByEmail(goodEmailAddress)).thenReturn(user);
    initService();
    assertDoesNotThrow(
        () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsThrowsForBadPI() {
    String badEmailAddress = "bad@evil.com";
    User user = new User(1, "j@example.com", "Display Name", FIXED_DATE);
    Institution goodInstitution = new Institution();
    goodInstitution.setId(1);
    user.setInstitution(goodInstitution);
    DataAccessRequestData data = getDataAccessRequestData(badEmailAddress);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(null);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(exception, badEmailAddress, List.of("Principal Investigator"));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsThrowsForBadSO() {
    String goodEmailAddress = "j@example.com";
    String badEmailAddress = "bad@evil.com";
    User user = new User(1, "j@example.com", "Display Name", FIXED_DATE);
    Institution goodInstitution = new Institution();
    goodInstitution.setId(1);
    user.setInstitution(goodInstitution);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(goodEmailAddress);
    data.setSigningOfficialEmail(badEmailAddress);
    data.setItDirectorEmail(goodEmailAddress);
    when(institutionService.findInstitutionForEmail(goodEmailAddress)).thenReturn(goodInstitution);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(null);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(exception, badEmailAddress, List.of("Signing Official"));
  }

  private void validateException(
      IllegalArgumentException exception, String email, List<String> errorTypes) {
    assertTrue(exception.getMessage().toLowerCase().contains(email.toLowerCase()));
    errorTypes.forEach(
        errorType ->
            assertTrue(exception.getMessage().toLowerCase().contains(errorType.toLowerCase())));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsThrowsForBadIT() {
    String goodEmailAddress = "j@example.com";
    String badEmailAddress = "bad@evil.com";
    User user = new User(1, "j@example.com", "Display Name", FIXED_DATE);
    Institution goodInstitution = new Institution();
    goodInstitution.setId(1);
    user.setInstitution(goodInstitution);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(goodEmailAddress);
    data.setSigningOfficialEmail(goodEmailAddress);
    data.setItDirectorEmail(badEmailAddress);
    when(institutionService.findInstitutionForEmail(goodEmailAddress)).thenReturn(goodInstitution);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(null);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(exception, badEmailAddress, List.of("IT Director"));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsThrowsForBadCollaborator() {
    String goodEmailAddress = "j@example.com";
    String badEmailAddress = "bad@evil.com";
    User user = new User(1, "j@example.com", "Display Name", FIXED_DATE);
    Institution goodInstitution = new Institution();
    goodInstitution.setId(1);
    user.setInstitution(goodInstitution);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(goodEmailAddress);
    data.setSigningOfficialEmail(goodEmailAddress);
    data.setItDirectorEmail(goodEmailAddress);
    Collaborator collaborator1 = createCollaborator(goodEmailAddress);
    Collaborator collaborator2 = createCollaborator(badEmailAddress);
    data.setInternalCollaborators(List.of(collaborator1, collaborator2));
    when(institutionService.findInstitutionForEmail(goodEmailAddress)).thenReturn(goodInstitution);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(null);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(exception, badEmailAddress, List.of("Internal Collaborator"));
  }

  @Test
  void testValidateGoodCountryOfOperationDoesNotThrow() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail("j@example.com");
    data.setPiCountryOfOperation("Canada");

    Collaborator collaborator1 = createCollaborator("l@example.com");
    data.setInternalCollaborators(List.of(collaborator1));

    Collaborator collaborator2 =
        new Collaborator(null, "m@example.com", null, null, null, null, "Curaçao");
    data.setLabCollaborators(List.of(collaborator2));

    initService();
    assertDoesNotThrow(() -> service.validateCountryOfOperation(data, false));
  }

  @Test
  void testValidatePIAndCollaboratorCountryOfOperationThrowsForBadCountry() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail("j@example.com");
    data.setPiCountryOfOperation("Atlantis");

    Collaborator collaborator1 =
        new Collaborator(null, "l@example.com", null, null, null, null, "Genovia");
    data.setInternalCollaborators(List.of(collaborator1));

    Collaborator collaborator2 =
        new Collaborator(null, "m@example.com", null, null, null, null, "Narnia");
    data.setLabCollaborators(List.of(collaborator2));

    initService();

    BadRequestException exception =
        assertThrows(
            BadRequestException.class, () -> service.validateCountryOfOperation(data, false));

    assertThat(exception.getMessage(), containsString("Principal Investigator"));
    assertThat(exception.getMessage(), containsString("Atlantis"));
    assertThat(exception.getMessage(), containsString(data.getPiEmail()));

    assertThat(exception.getMessage(), containsString("Collaborator"));
    assertThat(exception.getMessage(), containsString("Genovia"));
    assertThat(exception.getMessage(), containsString(collaborator1.email()));

    assertThat(exception.getMessage(), containsString("Lab Staff"));
    assertThat(exception.getMessage(), containsString("Narnia"));
    assertThat(exception.getMessage(), containsString(collaborator2.email()));
  }

  @Test
  void testValidatePIAndCollaboratorCountryOfOperationSkipPI() {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail("j@example.com");
    initService();

    assertDoesNotThrow(() -> service.validateCountryOfOperation(data, true));
  }

  @Test
  void testValidatePersonnelInstitutionAndLibraryCardRequirementsThrowsForBadLabStaffMember() {
    String goodEmailAddress = "j@example.com";
    String badEmailAddress = "bad@evil.com";
    User user = new User(1, "j@example.com", "Display Name", FIXED_DATE);
    Institution goodInstitution = new Institution();
    goodInstitution.setId(1);
    user.setInstitution(goodInstitution);
    DataAccessRequestData data = getDataAccessRequestData(goodEmailAddress, badEmailAddress);
    when(institutionService.findInstitutionForEmail(goodEmailAddress)).thenReturn(goodInstitution);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(null);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(exception, badEmailAddress, List.of("Lab staff member"));
  }

  @Test
  void testValidatePersonnelInstitution_AndLibraryCardRequirements_NoCollaborators() {
    String badEmailAddress = "j@example.com";
    User user = new User(1, "email@test.org", "Display Name", FIXED_DATE);
    Institution usersInstitution = new Institution();
    usersInstitution.setId(1);
    user.setInstitution(usersInstitution);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setPiEmail(badEmailAddress);
    data.setSigningOfficialEmail(badEmailAddress);
    data.setItDirectorEmail(badEmailAddress);

    Institution badInstitution = new Institution();
    badInstitution.setId(2);
    when(institutionService.findInstitutionForEmail(badEmailAddress)).thenReturn(badInstitution);
    initService();
    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> service.validatePersonnelInstitutionAndLibraryCardRequirements(user, data));
    validateException(
        exception,
        badEmailAddress,
        List.of("Principal Investigator", "Signing Official", "IT Director"));
  }

  private User createUserWithPrerequisites() {
    User user = new User(1, USER_EMAIL, USER_NAME, FIXED_DATE);
    user.setInstitutionId(1);
    Institution institution = new Institution();
    institution.setId(1);
    user.setInstitution(institution);
    user.setLibraryCard(new LibraryCard());
    user.setEraCommonsId("eraCommonsId");
    return user;
  }

  private Dataset approvedDataset(Integer datasetId) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(datasetId);
    dataset.setDacApproval(true);
    return dataset;
  }

  private Dataset unapprovedDataset(Integer datasetId) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(datasetId);
    dataset.setDacApproval(false);
    return dataset;
  }

  private void mockApprovedDatasets(List<Integer> datasetIds) {
    when(dataSetDAO.findDatasetsByIdList(datasetIds))
        .thenReturn(datasetIds.stream().map(this::approvedDataset).toList());
  }

  @Test
  void testSendReminderMessage() throws TemplateException, IOException {
    Election election = new Election();
    election.setElectionId(randomInt(0, 100));
    election.setReferenceId(UUID.randomUUID().toString());
    election.setElectionType(ElectionType.DATA_ACCESS.getValue());
    when(electionDAO.findElectionWithFinalVoteById(any())).thenReturn(election);

    Vote vote = new Vote();
    vote.setVoteId(randomInt(0, 100));
    vote.setElectionId(election.getElectionId());
    when(voteDAO.findVoteById(any())).thenReturn(vote);

    DarCollection collection = new DarCollection();
    collection.setDarCollectionId(randomInt(0, 100));
    collection.setDarCode("DAR-12345");
    when(darCollectionDAO.findDARCollectionByReferenceId(any())).thenReturn(collection);

    User user = new User();
    user.setDisplayName(randomAlphanumeric(10));
    user.setEmail(randomAlphanumeric(10));
    when(userDAO.findUserById(any())).thenReturn(user);

    initService();
    service.sendReminderMessage(vote.getVoteId());
    verify(emailService).sendMessage(any(ReminderMessage.class), any());
    verify(voteDAO).updateVoteReminderFlag(vote.getVoteId(), true);
  }

  @Test
  void testSendReminderMessageDirectly() throws TemplateException, IOException {
    User user = new User();
    user.setUserId(123);
    user.setDisplayName("John Doe");
    user.setEmail("jd@somewhere");

    Vote vote = new Vote();
    vote.setVoteId(randomInt(0, 100));

    String darCode = "DAR-12345";
    String url = "http://localhost/dar_collection/1";

    initService();
    service.sendReminderMessage(user, vote, darCode, url);
    verify(emailService).sendMessage(any(ReminderMessage.class), eq(user.getUserId()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"RP", "TranslateDUL", "DataSet", "Unknown"})
  void testSendReminderMessage_NonDataAccessElectionType(String electionType)
      throws TemplateException, IOException {
    Election election = new Election();
    election.setElectionId(randomInt(0, 100));
    election.setReferenceId(UUID.randomUUID().toString());
    election.setElectionType(electionType);
    when(electionDAO.findElectionWithFinalVoteById(any())).thenReturn(election);

    Vote vote = new Vote();
    vote.setVoteId(randomInt(0, 100));
    vote.setElectionId(election.getElectionId());
    when(voteDAO.findVoteById(any())).thenReturn(vote);

    initService();
    assertThrows(
        IllegalArgumentException.class, () -> service.sendReminderMessage(vote.getVoteId()));
    verify(emailService, never()).sendMessage(any(ReminderMessage.class), any());
    verify(voteDAO, never()).updateVoteReminderFlag(any(), anyBoolean());
  }

  @Test
  void testSendDarExpirationReminderMessage() throws TemplateException, IOException {
    User user = new User();
    user.setUserId(123);
    user.setDisplayName("John Doe");
    user.setEmail("jd@somewhere");
    String darCode = "DAR-12345";
    Integer otherUserId = 456;
    String referenceId = UUID.randomUUID().toString();

    initService();
    service.sendDarExpirationReminderMessage(user, darCode, otherUserId, referenceId);
    verify(emailService).sendMessage(any(DarExpirationReminderMessage.class), eq(otherUserId));
  }

  @Test
  void testSendDarExpiredMessage() throws TemplateException, IOException {
    User user = new User();
    user.setUserId(123);
    user.setDisplayName("John Doe");
    user.setEmail("jd@somewhere");
    String darCode = "DAR-12345";
    Integer otherUserId = 456;
    String referenceId = UUID.randomUUID().toString();

    initService();
    service.sendDarExpiredMessage(user, darCode, otherUserId, referenceId);
    verify(emailService).sendMessage(any(DarExpiredMessage.class), eq(otherUserId));
  }

  @Test
  void sendExpirationNoticesTest() {
    User user1 = new User();
    user1.setUserId(123);
    user1.setDisplayName("John Doe");
    user1.setEmail("jd@somewhere");

    User user2 = new User();
    user2.setUserId(124);
    user2.setDisplayName("Jane Doe");
    user2.setEmail("jd@somewhereelse");

    DataAccessRequest dar1 = getMockedDar("DAR-12345", UUID.randomUUID().toString(), user1);
    DataAccessRequest dar2 = getMockedDar("DAR-12346", UUID.randomUUID().toString(), user2);

    when(userDAO.findUserById(user1.getUserId())).thenReturn(user1);
    when(userDAO.findUserById(user2.getUserId())).thenReturn(user2);
    List<DataAccessRequest> dars = List.of(dar1, dar2);
    when(dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(any(), any(), any()))
        .thenReturn(dars);
    initService();
    assertDoesNotThrow(() -> service.sendExpirationNotices());
  }

  @Test
  void sendExpirationNoticesTestMissingEmailForOneUser() {
    ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
    ch.qos.logback.classic.Logger log =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(DataAccessRequestService.class);
    listAppender.start();
    log.addAppender(listAppender);
    User user1 = new User();
    user1.setUserId(123);
    user1.setDisplayName("John Doe");
    user1.setEmail("jd@somewhere");

    User user2 = new User();
    user2.setUserId(124);
    user2.setDisplayName("Jane Doe");

    DataAccessRequest dar1 = getMockedDar("DAR-12345", UUID.randomUUID().toString(), user1);
    DataAccessRequest dar2 = getMockedDar("DAR-12346", UUID.randomUUID().toString(), user2);

    when(userDAO.findUserById(user1.getUserId())).thenReturn(user1);
    when(userDAO.findUserById(user2.getUserId())).thenReturn(user2);

    List<DataAccessRequest> dars = List.of(dar2, dar1);

    when(dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(any(), any(), any()))
        .thenReturn(dars);
    initService();

    assertDoesNotThrow(() -> service.sendExpirationNotices());

    assertEquals(2, listAppender.list.size());
  }

  @Test
  void sendExpirationNoticesTestUnderlyingExceptionThrownSendingOneTypeOfMessage() {
    ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
    ch.qos.logback.classic.Logger log =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(DataAccessRequestService.class);
    listAppender.start();
    log.addAppender(listAppender);
    User user1 = new User();
    user1.setUserId(123);
    user1.setDisplayName("John Doe");
    user1.setEmail("jd@somewhere");

    User user2 = new User();
    user2.setUserId(124);
    user2.setDisplayName("Jane Doe");
    user2.setEmail(null);

    DataAccessRequest dar1 = getMockedDar("DAR-12345", UUID.randomUUID().toString(), user1);
    DataAccessRequest dar2 = getMockedDar("DAR-12346", UUID.randomUUID().toString(), user2);

    when(userDAO.findUserById(user1.getUserId())).thenReturn(user1);
    when(userDAO.findUserById(user2.getUserId())).thenReturn(user2);

    List<DataAccessRequest> dars = List.of(dar2, dar1);

    when(dataAccessRequestDAO.findAgedDARsByEmailTypeOlderThanInterval(any(), any(), any()))
        .thenReturn(dars);
    initService();
    assertDoesNotThrow(() -> service.sendExpirationNotices());

    assertEquals(2, listAppender.list.size());
  }

  @Test
  void testValidateCloseoutApproval_NonCloseout() {
    User user = new User();
    user.setUserId(123);
    DataAccessRequest dar = new DataAccessRequest();
    BadRequestException exception =
        assertThrows(BadRequestException.class, () -> service.validateCloseoutApproval(user, dar));
    assertThat(
        exception.getMessage(),
        containsString("Signing officials can only approve closeout progress reports."));
  }

  @Test
  void testValidateCloseoutApproval_AlreadyApproved() {
    User user = new User();
    user.setUserId(123);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setSubmissionDate(FIXED_TIMESTAMP);
    dar.setParentId(1);
    dar.setApprovingSigningOfficialApprovedDate(FIXED_TIMESTAMP);
    dar.setApprovingSigningOfficialUserId(1);
    DataAccessRequestData data = new DataAccessRequestData();
    data.setCloseoutSupplement(new CloseoutSupplement(List.of(""), "", 1));
    dar.setData(data);

    BadRequestException exception =
        assertThrows(BadRequestException.class, () -> service.validateCloseoutApproval(user, dar));
    assertThat(
        exception.getMessage(),
        containsString(
            "This progress report closeout has already been approved by a signing official."));
  }

  @Test
  void testValidateCloseoutApproval_NotTheSelectedSigningOfficial() {
    User user = new User();
    user.setUserId(123);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setSubmissionDate(FIXED_TIMESTAMP);
    dar.setParentId(1);

    DataAccessRequestData data = new DataAccessRequestData();
    data.setCloseoutSupplement(new CloseoutSupplement(List.of(""), "", 1));
    dar.setData(data);

    BadRequestException exception =
        assertThrows(BadRequestException.class, () -> service.validateCloseoutApproval(user, dar));
    assertThat(
        exception.getMessage(),
        containsString(
            "This request can only be approved by the signing official selected in the closeout request."));
  }

  @Test
  void testValidateCloseoutApproval_NotInSameInstitution() {
    User actor = new User();
    actor.setUserId(123);
    actor.setInstitutionId(1);
    User darSubmitter = new User();
    darSubmitter.setUserId(124);
    darSubmitter.setInstitutionId(2);
    DataAccessRequest dar = new DataAccessRequest();
    dar.setUserId(darSubmitter.getUserId());
    dar.setSubmissionDate(FIXED_TIMESTAMP);
    dar.setParentId(1);

    DataAccessRequestData data = new DataAccessRequestData();
    data.setCloseoutSupplement(new CloseoutSupplement(List.of(""), "", actor.getUserId()));
    dar.setData(data);

    when(userService.findUserById(darSubmitter.getUserId())).thenReturn(darSubmitter);
    BadRequestException exception =
        assertThrows(BadRequestException.class, () -> service.validateCloseoutApproval(actor, dar));
    assertThat(
        exception.getMessage(),
        containsString(
            "Signing Officials must be in the same institution as the creator of the closeout request."));
  }

  @Test
  void testValidateCloseoutApproval() {
    CloseoutWithUserAndSigningOfficialApproval closeout =
        new CloseoutWithUserAndSigningOfficialApproval();

    when(userService.findUserById(closeout.submitter.getUserId())).thenReturn(closeout.submitter);
    assertDoesNotThrow(() -> service.validateCloseoutApproval(closeout.actor, closeout.dar));
  }

  @Test
  void approveDataAccessRequest() throws TemplateException, IOException {
    CloseoutWithUserAndSigningOfficialApproval closeout =
        new CloseoutWithUserAndSigningOfficialApproval();
    Dac dac = new Dac();
    User chair = new User(1, "chair@duos.org", "A Chair", FIXED_DATE);
    dac.setChairpersons(List.of(chair));
    when(userService.findUserById(closeout.submitter.getUserId())).thenReturn(closeout.submitter);
    when(dataAccessRequestDAO.findByReferenceId(closeout.dar.referenceId)).thenReturn(closeout.dar);
    when(dacService.findByDatasetId(closeout.dar().getDatasetIds())).thenReturn(Set.of(dac));
    mockDarTransaction();
    assertDoesNotThrow(
        () ->
            service.approveDataAccessRequestCloseout(
                closeout.actor, closeout.dar.getReferenceId(), null));
    InOrder order = inOrder(dataAccessRequestDAO);
    order.verify(dataAccessRequestDAO).lockDataAccessRequest(closeout.dar.getReferenceId());
    order.verify(dataAccessRequestDAO).findByReferenceId(closeout.dar.getReferenceId());
    order
        .verify(dataAccessRequestDAO)
        .updateDarApprovalSO(closeout.actor.getUserId(), closeout.dar.getReferenceId());
    verify(dacService).findByDatasetId(closeout.dar().getDatasetIds());
    verify(emailService).sendMessage(any(SubmittedCloseoutMessage.class), any());
  }

  // The official approves the submission they reviewed, named by its submission date.
  @Test
  void approveCloseoutForTheNamedSubmission() {
    CloseoutWithUserAndSigningOfficialApproval closeout =
        new CloseoutWithUserAndSigningOfficialApproval();
    when(userService.findUserById(closeout.submitter.getUserId())).thenReturn(closeout.submitter);
    when(dataAccessRequestDAO.findByReferenceId(closeout.dar.referenceId)).thenReturn(closeout.dar);
    mockDarTransaction();

    service.approveDataAccessRequestCloseout(
        closeout.actor,
        closeout.dar.getReferenceId(),
        new SubmissionApproval(
            closeout.dar.getReferenceId(), closeout.dar.getSubmissionDate().getTime()));

    verify(dataAccessRequestDAO)
        .updateDarApprovalSO(closeout.actor.getUserId(), closeout.dar.getReferenceId());
  }

  @Test
  void approveCloseoutRejectsADifferentSubmission() {
    CloseoutWithUserAndSigningOfficialApproval closeout =
        new CloseoutWithUserAndSigningOfficialApproval();
    when(userService.findUserById(closeout.submitter.getUserId())).thenReturn(closeout.submitter);
    when(dataAccessRequestDAO.findByReferenceId(closeout.dar.referenceId)).thenReturn(closeout.dar);
    mockDarTransaction();
    SubmissionApproval reviewed =
        new SubmissionApproval(
            closeout.dar.getReferenceId(), closeout.dar.getSubmissionDate().getTime() - 1);

    String referenceId = closeout.dar.getReferenceId();
    assertThrows(
        ConsentConflictException.class,
        () -> service.approveDataAccessRequestCloseout(closeout.actor, referenceId, reviewed));
    verify(dataAccessRequestDAO, never()).updateDarApprovalSO(any(), any());
    verifyNoInteractions(emailService);
  }

  // Clients that predate the named submission send {}, which approves as before.
  @Test
  void approveCloseoutWithAnEmptySubmission() {
    CloseoutWithUserAndSigningOfficialApproval closeout =
        new CloseoutWithUserAndSigningOfficialApproval();
    when(userService.findUserById(closeout.submitter.getUserId())).thenReturn(closeout.submitter);
    when(dataAccessRequestDAO.findByReferenceId(closeout.dar.referenceId)).thenReturn(closeout.dar);
    mockDarTransaction();

    service.approveDataAccessRequestCloseout(
        closeout.actor, closeout.dar.getReferenceId(), new SubmissionApproval(null, null));

    verify(dataAccessRequestDAO)
        .updateDarApprovalSO(closeout.actor.getUserId(), closeout.dar.getReferenceId());
  }

  @Test
  void approveCloseoutRejectsAnotherDar() {
    CloseoutWithUserAndSigningOfficialApproval closeout =
        new CloseoutWithUserAndSigningOfficialApproval();
    when(userService.findUserById(closeout.submitter.getUserId())).thenReturn(closeout.submitter);
    when(dataAccessRequestDAO.findByReferenceId(closeout.dar.referenceId)).thenReturn(closeout.dar);
    mockDarTransaction();
    SubmissionApproval reviewed =
        new SubmissionApproval("another", closeout.dar.getSubmissionDate().getTime());

    String referenceId = closeout.dar.getReferenceId();
    assertThrows(
        ConsentConflictException.class,
        () -> service.approveDataAccessRequestCloseout(closeout.actor, referenceId, reviewed));
    verify(dataAccessRequestDAO, never()).updateDarApprovalSO(any(), any());
  }

  @Test
  void approveCloseoutOfAMissingRequestIsNotFound() {
    String referenceId = UUID.randomUUID().toString();
    mockDarTransaction();

    User user = new User();
    assertThrows(
        NotFoundException.class,
        () -> service.approveDataAccessRequestCloseout(user, referenceId, null));
    verify(dataAccessRequestDAO, never()).updateDarApprovalSO(any(), any());
  }

  @Test
  void approveCloseoutWhileTheRowIsLockedIsConflict() {
    String referenceId = UUID.randomUUID().toString();
    mockDarTransaction();
    doThrow(
            new UnableToExecuteStatementException(
                "lock", new SQLException("deadlock detected", "40P01"), null))
        .when(dataAccessRequestDAO)
        .lockDataAccessRequest(referenceId);

    User user = new User();
    assertThrows(
        ConsentConflictException.class,
        () -> service.approveDataAccessRequestCloseout(user, referenceId, null));
  }

  @Test
  void approveCloseoutRethrowsOtherDatabaseErrors() {
    String referenceId = UUID.randomUUID().toString();
    mockDarTransaction();
    UnableToExecuteStatementException failure =
        new UnableToExecuteStatementException("lock", new SQLException("broken", "08006"), null);
    doThrow(failure).when(dataAccessRequestDAO).lockDataAccessRequest(referenceId);

    User user = new User();
    assertSame(
        failure,
        assertThrows(
            UnableToExecuteStatementException.class,
            () -> service.approveDataAccessRequestCloseout(user, referenceId, null)));
  }

  /** Runs the DAR DAO's transaction callback on the mock itself. */
  private void mockDarTransaction() {
    doAnswer(
            invocation -> {
              TransactionalCallback<?, DataAccessRequestDAO, Exception> callback =
                  invocation.getArgument(0);
              return callback.inTransaction(dataAccessRequestDAO);
            })
        .when(dataAccessRequestDAO)
        .inTransaction(any());
  }

  private DataAccessRequest getMockedDar(String darCode, String referenceId, User user) {
    DataAccessRequest dar = mock(DataAccessRequest.class);
    when(dar.getReferenceId()).thenReturn(referenceId);
    when(dar.getDarCode()).thenReturn(darCode);
    when(dar.getUserId()).thenReturn(user.getUserId());
    return dar;
  }

  record CloseoutWithUserAndSigningOfficialApproval(
      User actor, User submitter, DataAccessRequest dar) {
    public CloseoutWithUserAndSigningOfficialApproval() {
      this(new User(), new User(), new DataAccessRequest());
      actor.setUserId(123);
      actor.setInstitutionId(1);
      submitter.setUserId(124);
      submitter.setInstitutionId(1);
      dar.setUserId(submitter.getUserId());
      dar.setSubmissionDate(FIXED_TIMESTAMP);
      dar.setParentId(1);
      dar.setDatasetIds(List.of(1));
      dar.setDarCode("DAR-0001");
      dar.setCollectionId(4);
      dar.setReferenceId(UUID.randomUUID().toString());
      DataAccessRequestData data = new DataAccessRequestData();
      data.setCloseoutSupplement(new CloseoutSupplement(List.of(""), "", actor.getUserId()));
      dar.setData(data);
    }
  }

  static class DarDatasetMatcher implements ArgumentMatcher<List<DarDataset>> {

    private final DataAccessRequest progressReport;

    public DarDatasetMatcher(DataAccessRequest progressReport) {
      this.progressReport = progressReport;
    }

    @Override
    public boolean matches(List<DarDataset> darDatasets) {
      for (int i = 0; i < darDatasets.size(); i++) {
        if (!darDatasets.get(i).getReferenceId().equals(progressReport.getReferenceId())
            || !darDatasets.get(i).getDatasetId().equals(progressReport.getDatasetIds().get(i))) {
          return false;
        }
      }
      return true;
    }
  }

  private static class LongerThanTwo implements ArgumentMatcher<String> {

    @Override
    public boolean matches(String argument) {
      return argument.length() > 2;
    }
  }
}
