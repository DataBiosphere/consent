package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.NotFoundException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.LibraryCardDAO;
import org.broadinstitute.consent.http.db.SamDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.Collaborator;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.LibraryCard;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.sam.EmailResponse;
import org.broadinstitute.consent.http.models.tdr.ApprovedUser;
import org.broadinstitute.consent.http.models.tdr.ApprovedUserWithNihAccounts;
import org.broadinstitute.consent.http.models.tdr.ApprovedUsers;
import org.broadinstitute.consent.http.models.tdr.ApprovedUsersWithNihAccounts;
import org.broadinstitute.consent.http.models.tdr.DarNihAccount;
import org.broadinstitute.consent.http.models.tdr.UserNihLink;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TDRServiceTest extends AbstractTestHelper {

  @Mock private Jdbi jdbi;

  @Mock private DataAccessRequestService darService;

  @Mock private DatasetDAO datasetDAO;

  @Mock private LibraryCardDAO libraryCardDAO;

  @Mock private UserDAO userDAO;

  @Mock SamDAO samDAO;

  @Mock AuthUser authUser;
  private TDRService service;

  @BeforeEach
  void setUp() {
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(LibraryCardDAO.class)).thenReturn(libraryCardDAO);
    when(jdbi.onDemand(UserDAO.class)).thenReturn(userDAO);
    service = new TDRService(jdbi, darService, samDAO);
  }

  private EmailResponse samUser(String email) {
    return new EmailResponse("subject", email, "subject");
  }

  @Test
  void testGetApprovedUsersForDataset() throws Exception {
    Dataset dataset = new Dataset();

    User user1 = new User();
    user1.setUserId(1);
    user1.setEmail("asdf1@gmail.com");
    LibraryCard libraryCard1 = new LibraryCard();
    libraryCard1.setUserEmail(user1.getEmail());
    user1.setLibraryCard(libraryCard1);
    DataAccessRequest dar1 = new DataAccessRequest();
    dar1.setUserId(user1.getUserId());
    DataAccessRequestData data = new DataAccessRequestData();
    Collaborator lab = new Collaborator(null, "lab@gmail.com", null, null, null, null, null);
    data.setLabCollaborators(List.of(lab));
    Collaborator internal =
        new Collaborator(null, "internal@gmail.com", null, null, null, null, null);
    LibraryCard libraryCard3 = new LibraryCard();
    libraryCard3.setUserEmail(internal.email());
    data.setInternalCollaborators(List.of(internal));
    dar1.setData(data);
    User user2 = new User();
    user2.setUserId(2);
    user2.setEmail("asdf2@gmail.com");
    LibraryCard libraryCard2 = new LibraryCard();
    libraryCard2.setUserEmail(user2.getEmail());
    user2.setLibraryCard(libraryCard2);
    DataAccessRequest dar2 = new DataAccessRequest();
    dar2.setUserId(user2.getUserId());

    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(any())).thenReturn(List.of(user1, user2));
    when(samDAO.getV1UserByEmail(any(), any()))
        .thenAnswer(invocation -> samUser(invocation.getArgument(1)));
    // Mock that the library cards exist for user 1, 2, and internal collaborator, but not the
    // internal lab staff.
    when(libraryCardDAO.findByUserEmails(anyList()))
        .thenReturn(List.of(libraryCard1, libraryCard2, libraryCard3));

    ApprovedUsers approvedUsers = service.getApprovedUsersForDataset(authUser, dataset);
    List<String> approvedUsersEmails =
        approvedUsers.approvedUsers().stream().map(ApprovedUser::email).toList();

    assertTrue(
        approvedUsersEmails.containsAll(
            List.of(user1.getEmail(), user2.getEmail(), internal.email())),
        "Approved users should include user1, user2, and internal collaborator");
    assertFalse(
        approvedUsersEmails.contains(lab.email()),
        "Lab collaborator should not be included as they do not have a library card");
  }

  @Test
  void testGetApprovedUsersForDataset_emptySamResponseIsNotAUser() throws Exception {
    Dataset dataset = new Dataset();
    User user1 = new User();
    user1.setUserId(1);
    user1.setEmail("user1@example.com");
    DataAccessRequest dar1 = new DataAccessRequest();
    dar1.setUserId(user1.getUserId());
    DataAccessRequestData data = new DataAccessRequestData();
    data.setLabCollaborators(
        List.of(
            new Collaborator(null, "lab@example.com", null, null, null, null, null),
            new Collaborator(null, "group@example.com", null, null, null, null, null)));
    dar1.setData(data);
    LibraryCard userCard = new LibraryCard();
    userCard.setUserEmail(user1.getEmail());
    LibraryCard labCard = new LibraryCard();
    labCard.setUserEmail("lab@example.com");

    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1));
    when(userDAO.findUsers(any())).thenReturn(List.of(user1));
    // Sam gives an empty response for an email that is not a user, such as a group.
    when(samDAO.getV1UserByEmail(any(), any()))
        .thenAnswer(
            invocation ->
                "group@example.com".equals(invocation.getArgument(1))
                    ? null
                    : samUser(invocation.getArgument(1)));
    when(libraryCardDAO.findByUserEmails(List.of("lab@example.com", "user1@example.com")))
        .thenReturn(List.of(userCard, labCard));

    ApprovedUsers approvedUsers = service.getApprovedUsersForDataset(authUser, dataset);

    assertEquals(
        List.of("lab@example.com", "user1@example.com"),
        approvedUsers.approvedUsers().stream().map(ApprovedUser::email).toList());
  }

  @Test
  void testGetApprovedUsersForDatasetEmptyEmails() {
    Dataset dataset = new Dataset();
    User user1 = new User();
    user1.setUserId(1);
    user1.setEmail(" ");
    DataAccessRequest dar1 = new DataAccessRequest();
    dar1.setUserId(user1.getUserId());
    DataAccessRequestData data = new DataAccessRequestData();
    Collaborator lab = new Collaborator(null, " ", null, null, null, null, null);
    data.setLabCollaborators(List.of(lab));
    dar1.setData(data);
    User user2 = new User();
    user2.setUserId(2);
    user2.setEmail(" ");
    DataAccessRequest dar2 = new DataAccessRequest();
    dar2.setUserId(user2.getUserId());

    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(any())).thenReturn(List.of(user1, user2));

    ApprovedUsers approvedUsers = service.getApprovedUsersForDataset(authUser, dataset);
    assertTrue(approvedUsers.approvedUsers().isEmpty());
  }

  @Test
  void testGetApprovedUsersForDatasetNoUsers() {
    Dataset dataset = new Dataset();
    when(darService.getApprovedDARsForDataset(any())).thenReturn(List.of());

    ApprovedUsers approvedUsers = service.getApprovedUsersForDataset(authUser, dataset);
    assertTrue(approvedUsers.approvedUsers().isEmpty());
    verify(userDAO, never()).findUsers(any());
  }

  @Test
  void testGetDatasetsByIdentifier() {
    String identifiers = "DUOS-00001, DUOS-00002";
    List<Integer> identifierList =
        Arrays.stream(identifiers.split(","))
            .map(String::trim)
            .filter(identifier -> !identifier.isBlank())
            .map(Dataset::parseIdentifierToAlias)
            .toList();

    Dataset dataset1 = new Dataset();
    dataset1.setDatasetId(1);
    dataset1.setAlias(00001);

    Dataset dataset2 = new Dataset();
    dataset2.setDatasetId(2);
    dataset2.setAlias(00002);

    when(datasetDAO.findDatasetsByAlias(identifierList)).thenReturn(List.of(dataset1, dataset2));

    List<Dataset> datasetIds = service.getDatasetsByIdentifier(identifierList);

    assertEquals(datasetIds.size(), identifierList.size());
    assertTrue(datasetIds.containsAll(List.of(dataset1, dataset2)));
  }

  @Test
  void testGetApprovedUsersForDataset_logsInfo() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setAlias(00001);
    User user1 = new User();
    user1.setUserId(1);
    user1.setEmail("user1@example.com");
    LibraryCard libraryCard1 = new LibraryCard();
    libraryCard1.setUserEmail(user1.getEmail());
    user1.setLibraryCard(libraryCard1);
    DataAccessRequest dar1 = new DataAccessRequest();
    dar1.setUserId(user1.getUserId());
    dar1.setData(new DataAccessRequestData());

    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1));
    when(userDAO.findUsers(any())).thenReturn(List.of(user1));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(libraryCard1));

    // Spy the service to intercept logInfo

    TDRService spyService = spy(service);
    doNothing().when(spyService).logInfo(any());

    spyService.getApprovedUsersForDataset(authUser, dataset);

    verify(spyService)
        .logInfo(
            org.mockito.ArgumentMatchers.contains("Approved users requested. Requesting user:"));
    verify(spyService).logInfo(org.mockito.ArgumentMatchers.contains("user1@example.com"));
    verify(spyService).logInfo(org.mockito.ArgumentMatchers.contains("DUOS-000001"));
  }

  private User user(int userId, String email, String eraCommonsId) {
    User user = new User();
    user.setUserId(userId);
    user.setEmail(email);
    user.setEraCommonsId(eraCommonsId);
    return user;
  }

  private DataAccessRequest dar(User submitter, String darCode, String eraCommonsId) {
    DataAccessRequest dar = new DataAccessRequest();
    dar.setUserId(submitter.getUserId());
    dar.setDarCode(darCode);
    dar.setEraCommonsId(eraCommonsId);
    dar.setData(new DataAccessRequestData());
    return dar;
  }

  private Collaborator collaborator(String email, String eraCommonsId) {
    return new Collaborator(null, email, eraCommonsId, null, null, null, null);
  }

  private LibraryCard card(String email) {
    LibraryCard libraryCard = new LibraryCard();
    libraryCard.setUserEmail(email);
    return libraryCard;
  }

  /** The NIH link row of a user, as the DAO reads it: the expiration is in epoch milliseconds. */
  private UserNihLink link(User user, Instant expiration) {
    return new UserNihLink(
        user.getUserId(),
        user.getEmail(),
        user.getEraCommonsId(),
        expiration == null ? null : String.valueOf(expiration.toEpochMilli()));
  }

  private ApprovedUserWithNihAccounts onlyUser(ApprovedUsersWithNihAccounts approvedUsers) {
    assertEquals(1, approvedUsers.approvedUsers().size());
    return approvedUsers.approvedUsers().get(0);
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_matchShowsExpiration() {
    Dataset dataset = new Dataset();
    User user = user(1, "user1@example.com", "NIHUSER");
    Instant expires = Instant.parse("2027-01-15T10:00:00Z");
    // The DAR copy differs in case and has outer spaces: it is still the same account.
    DataAccessRequest dar = dar(user, "DAR-1", " nihuser ");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(user));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card(user.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(List.of(link(user, expires)));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertEquals("user1@example.com", approved.email());
    assertEquals("NIHUSER", approved.nihUsername());
    assertEquals("2027-01-15T10:00:00Z", approved.nihLinkExpiration());
    assertEquals(List.of(new DarNihAccount("DAR-1", "nihuser")), approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_mismatchHidesExpiration() {
    Dataset dataset = new Dataset();
    User user = user(1, "user1@example.com", "NEWUSER");
    DataAccessRequest dar = dar(user, "DAR-1", "OLDUSER");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(user));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card(user.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(List.of(link(user, Instant.parse("2027-01-15T10:00:00Z"))));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertEquals("NEWUSER", approved.nihUsername());
    assertNull(approved.nihLinkExpiration());
    assertEquals(List.of(new DarNihAccount("DAR-1", "OLDUSER")), approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_accountComesFromTheLinkRow() {
    Dataset dataset = new Dataset();
    // The user changed the linked account after the submitter was read. The response must show
    // the account that the expiration belongs to, and that account is not the one on the DAR.
    User staleUser = user(1, "user1@example.com", "OLDUSER");
    DataAccessRequest dar = dar(staleUser, "DAR-1", "OLDUSER");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(staleUser));
    when(libraryCardDAO.findByUserEmails(anyList()))
        .thenReturn(List.of(card(staleUser.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(
            List.of(
                link(
                    user(1, "user1@example.com", "NEWUSER"),
                    Instant.parse("2027-01-15T10:00:00Z"))));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertEquals("NEWUSER", approved.nihUsername());
    assertNull(approved.nihLinkExpiration());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_nullAccountsDoNotMatch() {
    Dataset dataset = new Dataset();
    User user = user(1, "user1@example.com", null);
    DataAccessRequest dar = dar(user, "DAR-1", " ");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(user));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card(user.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(List.of(link(user, Instant.parse("2027-01-15T10:00:00Z"))));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertNull(approved.nihUsername());
    assertNull(approved.nihLinkExpiration());
    assertEquals(List.of(new DarNihAccount("DAR-1", null)), approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_twoDarsWithDifferentAccounts() {
    Dataset dataset = new Dataset();
    User user = user(1, "user1@example.com", "NIHUSER");
    Instant expires = Instant.parse("2020-01-01T00:00:00Z");
    DataAccessRequest dar1 = dar(user, "DAR-2", "OLDUSER");
    DataAccessRequest dar2 = dar(user, "DAR-1", "NIHUSER");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(user));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card(user.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(List.of(link(user, expires)));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    // One DAR account is the same as the user's, so the expiration shows, even though it is past.
    assertEquals("2020-01-01T00:00:00Z", approved.nihLinkExpiration());
    assertEquals(
        List.of(new DarNihAccount("DAR-1", "NIHUSER"), new DarNihAccount("DAR-2", "OLDUSER")),
        approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_progressReportRepeatsAccount() {
    Dataset dataset = new Dataset();
    User user = user(1, "user1@example.com", "NIHUSER");
    DataAccessRequest original = dar(user, "DAR-1", "NIHUSER");
    // The progress report has the same account in a different case: it is one entry.
    DataAccessRequest progressReport = dar(user, "DAR-1", "nihuser");
    when(darService.getApprovedDARsForDataset(dataset))
        .thenReturn(List.of(original, progressReport));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(user));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card(user.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(List.of(link(user, null)));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertEquals(List.of(new DarNihAccount("DAR-1", "NIHUSER")), approved.darNihAccounts());
    // The accounts are the same, but the user has no saved expiration.
    assertNull(approved.nihLinkExpiration());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_unreadableExpirationIsNull() {
    Dataset dataset = new Dataset();
    User user = user(1, "user1@example.com", "NIHUSER");
    DataAccessRequest dar = dar(user, "DAR-1", "NIHUSER");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(user));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card(user.getEmail())));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user1@example.com")))
        .thenReturn(List.of(new UserNihLink(1, user.getEmail(), "NIHUSER", "not-a-date")));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertEquals("NIHUSER", approved.nihUsername());
    assertNull(approved.nihLinkExpiration());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_collaborators() throws Exception {
    Dataset dataset = new Dataset();
    User submitter = user(1, "submitter@example.com", "SUBMITTER");
    User collaboratorUser = user(2, "lab_one@example.com", "LABONE");
    // A row that the service did not ask for must never become a person's account.
    User otherUser = user(3, "labXone@example.com", "WRONG");
    Instant expires = Instant.parse("2027-06-01T00:00:00Z");
    DataAccessRequest dar = dar(submitter, "DAR-1", "SUBMITTER");
    dar.getData()
        .setLabCollaborators(
            List.of(
                collaborator("Lab_One@example.com", "labone"),
                collaborator("nocard@example.com", "NOCARD"),
                collaborator("notinsam@example.com", "NOTINSAM")));
    dar.getData().setInternalCollaborators(List.of(collaborator("nouser@example.com", "TYPED")));
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(submitter));
    when(samDAO.getV1UserByEmail(any(), any()))
        .thenAnswer(
            invocation -> {
              if ("notinsam@example.com".equals(invocation.getArgument(1))) {
                throw new NotFoundException();
              }
              return samUser(invocation.getArgument(1));
            });
    when(libraryCardDAO.findByUserEmails(anyList()))
        .thenReturn(
            List.of(
                card("submitter@example.com"),
                card("lab_one@example.com"),
                card("nouser@example.com"),
                // Never reaches the response: Sam does not know this collaborator.
                card("notinsam@example.com")));
    when(userDAO.findNihLinksByUserIdsOrEmails(
            List.of(1),
            List.of("lab_one@example.com", "nouser@example.com", "submitter@example.com")))
        .thenReturn(
            List.of(link(submitter, null), link(collaboratorUser, expires), link(otherUser, null)));

    ApprovedUsersWithNihAccounts approvedUsers =
        service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset);

    assertEquals(
        List.of(
            new ApprovedUserWithNihAccounts(
                "lab_one@example.com",
                "LABONE",
                "2027-06-01T00:00:00Z",
                List.of(new DarNihAccount("DAR-1", "labone"))),
            new ApprovedUserWithNihAccounts(
                "nouser@example.com", null, null, List.of(new DarNihAccount("DAR-1", "TYPED"))),
            new ApprovedUserWithNihAccounts(
                "submitter@example.com",
                "SUBMITTER",
                null,
                List.of(new DarNihAccount("DAR-1", "SUBMITTER")))),
        approvedUsers.approvedUsers());
    // The service asks Sam only about the collaborators that have a library card.
    verify(samDAO, never()).getV1UserByEmail(any(), eq("nocard@example.com"));
    verify(samDAO, never()).getV1UserByEmail(any(), eq("submitter@example.com"));
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_collaboratorEmailOfTwoUsersShowsNoLink()
      throws Exception {
    Dataset dataset = new Dataset();
    User submitter = user(1, "submitter@example.com", null);
    DataAccessRequest dar = dar(submitter, "DAR-1", null);
    dar.getData().setLabCollaborators(List.of(collaborator("lab@example.com", "LAB")));
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(submitter));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card("lab@example.com")));
    when(samDAO.getV1UserByEmail(any(), any()))
        .thenAnswer(invocation -> samUser(invocation.getArgument(1)));
    // Two users have this email in a different case, so the email does not identify one user.
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(), List.of("lab@example.com")))
        .thenReturn(
            List.of(
                link(user(2, "lab@example.com", "LAB"), null),
                link(user(3, "LAB@example.com", "OTHER"), null)));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertEquals("lab@example.com", approved.email());
    assertNull(approved.nihUsername());
    assertEquals(List.of(new DarNihAccount("DAR-1", "LAB")), approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_submitterEmailOfTwoUsersShowsNoLink() {
    Dataset dataset = new Dataset();
    // Two users have emails that differ only in case, so the email does not identify one user.
    User user1 = user(1, "user@example.com", "USERONE");
    User user2 = user(2, "USER@example.com", "USERTWO");
    DataAccessRequest dar1 = dar(user1, "DAR-1", "USERONE");
    DataAccessRequest dar2 = dar(user2, "DAR-2", "USERTWO");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(List.of(1, 2))).thenReturn(List.of(user1, user2));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card("user@example.com")));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user@example.com")))
        .thenReturn(List.of(link(user1, null), link(user2, null)));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertNull(approved.nihUsername());
    assertNull(approved.nihLinkExpiration());
    assertEquals(
        List.of(new DarNihAccount("DAR-1", "USERONE"), new DarNihAccount("DAR-2", "USERTWO")),
        approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_submitterAndCollaboratorOfTwoUsersShowsNoLink() {
    Dataset dataset = new Dataset();
    // The collaborator on DAR-2 is a different user, whose email differs only in case from the
    // email of the submitter of DAR-1. The email does not identify one user.
    User submitter = user(1, "user@example.com", "USERONE");
    User otherSubmitter = user(2, "other@example.com", null);
    User collaboratorUser = user(3, "USER@example.com", "USERTHREE");
    DataAccessRequest dar1 = dar(submitter, "DAR-1", "USERONE");
    DataAccessRequest dar2 = dar(otherSubmitter, "DAR-2", null);
    dar2.getData().setLabCollaborators(List.of(collaborator("USER@example.com", "USERTHREE")));
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(List.of(1, 2))).thenReturn(List.of(submitter, otherSubmitter));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card("user@example.com")));
    when(userDAO.findNihLinksByUserIdsOrEmails(List.of(1), List.of("user@example.com")))
        .thenReturn(List.of(link(submitter, null), link(collaboratorUser, null)));

    ApprovedUserWithNihAccounts approved =
        onlyUser(service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset));

    assertNull(approved.nihUsername());
    assertEquals(
        List.of(new DarNihAccount("DAR-1", "USERONE"), new DarNihAccount("DAR-2", "USERTHREE")),
        approved.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_emptySamResponseIsNotAUser() throws Exception {
    Dataset dataset = new Dataset();
    User submitter = user(1, "submitter@example.com", null);
    DataAccessRequest dar = dar(submitter, "DAR-1", null);
    dar.getData().setLabCollaborators(List.of(collaborator("group@example.com", "TYPED")));
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));
    when(userDAO.findUsers(List.of(1))).thenReturn(List.of(submitter));
    when(libraryCardDAO.findByUserEmails(anyList())).thenReturn(List.of(card("group@example.com")));
    // Sam gives an empty response for an email that is not a user, such as a group.
    when(samDAO.getV1UserByEmail(any(), any())).thenReturn(null);

    ApprovedUsersWithNihAccounts approvedUsers =
        service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset);

    assertTrue(approvedUsers.approvedUsers().isEmpty());
    verify(userDAO, never()).findNihLinksByUserIdsOrEmails(any(), any());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_submitterAndCollaboratorIsOnePerson() {
    Dataset dataset = new Dataset();
    User user1 = user(1, "user1@example.com", "USERONE");
    User user2 = user(2, "user2@example.com", "USERTWO");
    DataAccessRequest dar1 = dar(user1, "DAR-1", "USERONE");
    DataAccessRequest dar2 = dar(user2, "DAR-2", "USERTWO");
    dar2.getData().setLabCollaborators(List.of(collaborator("USER1@example.com", "TYPED")));
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(List.of(1, 2))).thenReturn(List.of(user1, user2));
    when(libraryCardDAO.findByUserEmails(anyList()))
        .thenReturn(List.of(card("user1@example.com"), card("user2@example.com")));
    when(userDAO.findNihLinksByUserIdsOrEmails(
            List.of(1, 2), List.of("user1@example.com", "user2@example.com")))
        .thenReturn(List.of(link(user1, null), link(user2, null)));

    ApprovedUsersWithNihAccounts approvedUsers =
        service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset);

    assertEquals(2, approvedUsers.approvedUsers().size());
    ApprovedUserWithNihAccounts first = approvedUsers.approvedUsers().get(0);
    assertEquals("user1@example.com", first.email());
    assertEquals("USERONE", first.nihUsername());
    assertEquals(
        List.of(new DarNihAccount("DAR-1", "USERONE"), new DarNihAccount("DAR-2", "TYPED")),
        first.darNihAccounts());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_sameEmailsAsV1() throws Exception {
    Dataset dataset = new Dataset();
    User user1 = user(1, "user1@example.com", "USERONE");
    User user2 = user(2, "user2@example.com", null);
    DataAccessRequest dar1 = dar(user1, "DAR-1", "USERONE");
    dar1.getData()
        .setLabCollaborators(
            List.of(collaborator("lab@example.com", null), collaborator("nocard@example.com", "")));
    DataAccessRequest dar2 = dar(user2, "DAR-2", null);
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar1, dar2));
    when(userDAO.findUsers(any())).thenReturn(List.of(user1, user2));
    when(samDAO.getV1UserByEmail(any(), any()))
        .thenAnswer(invocation -> samUser(invocation.getArgument(1)));
    when(libraryCardDAO.findByUserEmails(anyList()))
        .thenReturn(
            List.of(card("user2@example.com"), card("lab@example.com"), card("user1@example.com")));
    when(userDAO.findNihLinksByUserIdsOrEmails(
            List.of(1, 2), List.of("lab@example.com", "user1@example.com", "user2@example.com")))
        .thenReturn(List.of(link(user1, null), link(user2, null)));

    List<String> v1Emails =
        service.getApprovedUsersForDataset(authUser, dataset).approvedUsers().stream()
            .map(ApprovedUser::email)
            .toList();
    List<String> v2Emails =
        service
            .getApprovedUsersWithNihAccountsForDataset(authUser, dataset)
            .approvedUsers()
            .stream()
            .map(ApprovedUserWithNihAccounts::email)
            .toList();

    assertEquals(List.of("lab@example.com", "user1@example.com", "user2@example.com"), v1Emails);
    assertEquals(v1Emails, v2Emails);
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_darWithoutUserId() {
    Dataset dataset = new Dataset();
    DataAccessRequest dar = new DataAccessRequest();
    dar.setDarCode("DAR-1");
    when(darService.getApprovedDARsForDataset(dataset)).thenReturn(List.of(dar));

    ApprovedUsersWithNihAccounts approvedUsers =
        service.getApprovedUsersWithNihAccountsForDataset(authUser, dataset);

    assertTrue(approvedUsers.approvedUsers().isEmpty());
    verify(userDAO, never()).findUsers(any());
  }

  @Test
  void testGetApprovedUsersWithNihAccounts_noDarsStillLogsTheRequest() {
    Dataset dataset = new Dataset();
    dataset.setAlias(1);
    when(darService.getApprovedDARsForDataset(any())).thenReturn(List.of());
    TDRService spyService = spy(service);
    doNothing().when(spyService).logInfo(any());

    ApprovedUsersWithNihAccounts approvedUsers =
        spyService.getApprovedUsersWithNihAccountsForDataset(authUser, dataset);

    assertTrue(approvedUsers.approvedUsers().isEmpty());
    verify(userDAO, never()).findUsers(any());
    verify(libraryCardDAO, never()).findByUserEmails(any());
    verify(userDAO, never()).findNihLinksByUserIdsOrEmails(any(), any());
    verify(spyService)
        .logInfo(
            org.mockito.ArgumentMatchers.contains("Approved users with NIH accounts requested."));
  }
}
