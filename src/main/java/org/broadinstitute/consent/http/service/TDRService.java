package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import jakarta.ws.rs.NotAuthorizedException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.LibraryCardDAO;
import org.broadinstitute.consent.http.db.SamDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.Collaborator;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.LibraryCard;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.tdr.ApprovedUser;
import org.broadinstitute.consent.http.models.tdr.ApprovedUserWithNihAccounts;
import org.broadinstitute.consent.http.models.tdr.ApprovedUsers;
import org.broadinstitute.consent.http.models.tdr.ApprovedUsersWithNihAccounts;
import org.broadinstitute.consent.http.models.tdr.DarNihAccount;
import org.broadinstitute.consent.http.models.tdr.UserNihLink;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.jdbi.v3.core.Jdbi;

public class TDRService implements ConsentLogger {

  private final DataAccessRequestService dataAccessRequestService;
  private final DatasetDAO datasetDAO;
  private final LibraryCardDAO libraryCardDAO;
  private final SamDAO samDAO;
  private final UserDAO userDAO;

  @Inject
  public TDRService(Jdbi jdbi, DataAccessRequestService dataAccessRequestService, SamDAO samDAO) {
    this.dataAccessRequestService = dataAccessRequestService;
    this.datasetDAO = jdbi.onDemand(DatasetDAO.class);
    this.libraryCardDAO = jdbi.onDemand(LibraryCardDAO.class);
    this.samDAO = samDAO;
    this.userDAO = jdbi.onDemand(UserDAO.class);
  }

  public ApprovedUsers getApprovedUsersForDataset(AuthUser authUser, Dataset dataset) {
    Collection<DataAccessRequest> dars =
        dataAccessRequestService.getApprovedDARsForDataset(dataset);
    List<String> labCollaborators =
        dars.stream()
            .map(DataAccessRequest::getData)
            .filter(Objects::nonNull)
            .map(DataAccessRequestData::getLabAndInternalCollaborators)
            .flatMap(List::stream)
            .filter(Objects::nonNull)
            .map(Collaborator::email)
            .filter(email -> !email.isBlank())
            // Sam has an endpoint for validating a single email at a time
            .filter(email -> existsInSam(authUser, email))
            .toList();
    List<Integer> userIds = dars.stream().map(DataAccessRequest::getUserId).toList();
    Collection<User> users = userIds.isEmpty() ? List.of() : userDAO.findUsers(userIds);
    List<String> userEmails =
        users.stream().map(User::getEmail).filter(email -> !email.isBlank()).toList();

    // Filter to users where that have a library card
    List<String> allEmails =
        Stream.of(labCollaborators, userEmails).flatMap(List::stream).distinct().toList();

    List<ApprovedUser> approvedUsers =
        libraryCardDAO.findByUserEmails(allEmails).stream()
            .map(LibraryCard::getUserEmail)
            .map(ApprovedUser::new)
            .sorted(Comparator.comparing(ApprovedUser::email))
            .toList();

    logInfo(
        String.format(
            "Approved users requested. Requesting user: %s, Dataset: %s, Approved users: %s",
            authUser.getEmail(),
            dataset.getDatasetIdentifier(),
            approvedUsers.stream().map(ApprovedUser::email).toList()));

    return new ApprovedUsers(approvedUsers);
  }

  /**
   * The approved users of {@link #getApprovedUsersForDataset(AuthUser, Dataset)}, each with the NIH
   * account linked to their DUOS user now and the NIH accounts their approved DARs hold for them.
   *
   * <p>The DAR account of a submitter is the linked account saved on the DAR at submission. The
   * link expiration is only shown when the user account is the same as one or more of the DAR
   * accounts.
   *
   * <p>This method does not yet include the lab and internal collaborators of a DAR, so it must not
   * replace {@link #getApprovedUsersForDataset(AuthUser, Dataset)}.
   */
  public ApprovedUsersWithNihAccounts getApprovedUsersWithNihAccountsForDataset(
      AuthUser authUser, Dataset dataset) {
    Collection<DataAccessRequest> dars =
        dataAccessRequestService.getApprovedDARsForDataset(dataset);
    DarPeople people = collectDarPeople(dars);
    Map<String, String> approvedEmailsByKey = findEmailsWithLibraryCard(people);
    Map<String, UserNihLink> linksByKey = findNihLinks(people, approvedEmailsByKey.keySet());

    List<ApprovedUserWithNihAccounts> approvedUsers =
        approvedEmailsByKey.entrySet().stream()
            .map(
                entry ->
                    toApprovedUser(
                        entry.getValue(),
                        linksByKey.get(entry.getKey()),
                        people.darAccountsOf(entry.getKey())))
            .sorted(Comparator.comparing(ApprovedUserWithNihAccounts::email))
            .toList();

    // NIH accounts are left out of the log on purpose.
    logInfo(
        String.format(
            "Approved users with NIH accounts requested. Requesting user: %s, Dataset: %s, "
                + "Approved users: %s",
            authUser.getEmail(),
            dataset.getDatasetIdentifier(),
            approvedUsers.stream().map(ApprovedUserWithNihAccounts::email).toList()));

    return new ApprovedUsersWithNihAccounts(approvedUsers);
  }

  /** The submitters of a set of DARs, keyed on the lower-case email. */
  private static final class DarPeople {
    /** The email as first seen on a DAR. */
    private final Map<String, String> emailsByKey = new LinkedHashMap<>();

    private final Map<String, Integer> submitterIdsByKey = new HashMap<>();

    private final Map<String, Map<List<String>, DarNihAccount>> darAccountsByKey = new HashMap<>();

    private void add(String email, DataAccessRequest dar, String nihUsername) {
      String key = emailKey(email);
      emailsByKey.putIfAbsent(key, email);
      DarNihAccount account =
          new DarNihAccount(dar.getDarCode(), normalizeNihUsername(nihUsername));
      // A progress report has the DAR code of its original DAR, and can repeat its account in a
      // different case. Keep the first entry of each DAR code and account.
      List<String> accountKey =
          Arrays.asList(
              account.darCode(),
              account.nihUsername() == null
                  ? null
                  : account.nihUsername().toLowerCase(Locale.ROOT));
      darAccountsByKey
          .computeIfAbsent(key, k -> new LinkedHashMap<>())
          .putIfAbsent(accountKey, account);
    }

    private Collection<DarNihAccount> darAccountsOf(String key) {
      return darAccountsByKey.getOrDefault(key, Map.of()).values();
    }
  }

  private DarPeople collectDarPeople(Collection<DataAccessRequest> dars) {
    List<Integer> submitterIds =
        dars.stream()
            .map(DataAccessRequest::getUserId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    Map<Integer, User> submittersById = new HashMap<>();
    if (!submitterIds.isEmpty()) {
      userDAO.findUsers(submitterIds).forEach(u -> submittersById.putIfAbsent(u.getUserId(), u));
    }
    DarPeople people = new DarPeople();
    for (DataAccessRequest dar : dars) {
      User submitter = submittersById.get(dar.getUserId());
      if (submitter != null && isNotBlank(submitter.getEmail())) {
        people.add(submitter.getEmail(), dar, dar.getEraCommonsId());
        people.submitterIdsByKey.putIfAbsent(emailKey(submitter.getEmail()), submitter.getUserId());
      }
    }
    return people;
  }

  /** Filter to people that have a library card. As in v1, the email shown is the library card's. */
  private Map<String, String> findEmailsWithLibraryCard(DarPeople people) {
    Map<String, String> approvedEmailsByKey = new TreeMap<>();
    if (people.emailsByKey.isEmpty()) {
      return approvedEmailsByKey;
    }
    libraryCardDAO.findByUserEmails(List.copyOf(people.emailsByKey.values())).stream()
        .map(LibraryCard::getUserEmail)
        .filter(TDRService::isNotBlank)
        .filter(email -> people.emailsByKey.containsKey(emailKey(email)))
        .sorted()
        .forEach(email -> approvedEmailsByKey.putIfAbsent(emailKey(email), email));
    return approvedEmailsByKey;
  }

  /** The NIH link of each approved person. A submitter is found by the user id on the DAR. */
  private Map<String, UserNihLink> findNihLinks(DarPeople people, Collection<String> approvedKeys) {
    if (approvedKeys.isEmpty()) {
      return Map.of();
    }
    List<Integer> submitterIds =
        approvedKeys.stream().map(people.submitterIdsByKey::get).filter(Objects::nonNull).toList();
    Map<Integer, UserNihLink> linksByUserId = new HashMap<>();
    for (UserNihLink link : userDAO.findNihLinksByUserIdsOrEmails(submitterIds, List.of())) {
      linksByUserId.putIfAbsent(link.userId(), link);
    }
    Map<String, UserNihLink> linksByKey = new HashMap<>();
    for (String key : approvedKeys) {
      UserNihLink link = linksByUserId.get(people.submitterIdsByKey.get(key));
      if (link != null) {
        linksByKey.put(key, link);
      }
    }
    return linksByKey;
  }

  private ApprovedUserWithNihAccounts toApprovedUser(
      String email, UserNihLink link, Collection<DarNihAccount> darAccounts) {
    String nihUsername = link == null ? null : normalizeNihUsername(link.nihUsername());
    // No account never counts as the same account.
    boolean sameAccount =
        nihUsername != null
            && darAccounts.stream()
                .map(DarNihAccount::nihUsername)
                .anyMatch(nihUsername::equalsIgnoreCase);
    return new ApprovedUserWithNihAccounts(
        email,
        nihUsername,
        sameAccount ? toIsoExpiration(link) : null,
        darAccounts.stream()
            .sorted(
                Comparator.comparing(
                        DarNihAccount::darCode, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(
                        DarNihAccount::nihUsername,
                        Comparator.nullsLast(Comparator.naturalOrder())))
            .toList());
  }

  /**
   * Sam answers with a user record only if the email is that of a user. An empty answer, which Sam
   * can give for an email that is not a user, such as a group, does not count.
   */
  private boolean existsInSam(AuthUser authUser, String email) {
    try {
      if (samDAO.getV1UserByEmail(new DuosUser(authUser, null), email) == null) {
        logWarn("Collaborator: " + email + " is not a user in Sam");
        return false;
      }
      return true;
    } catch (NotAuthorizedException e) {
      logWarn("User " + authUser.getEmail() + " is not authorized to look for users in Sam");
      return false;
    } catch (Exception e) {
      logWarn("Collaborator: " + email + " does not exist in Sam");
      return false;
    }
  }

  /** The link expiration as an ISO-8601 instant. It is saved as epoch milliseconds. */
  private String toIsoExpiration(UserNihLink link) {
    if (!isNotBlank(link.linkExpiration())) {
      return null;
    }
    try {
      return Instant.ofEpochMilli(Long.parseLong(link.linkExpiration().trim())).toString();
    } catch (RuntimeException e) {
      logWarn("Unreadable NIH link expiration for user id %s".formatted(link.userId()));
      return null;
    }
  }

  private static String normalizeNihUsername(String nihUsername) {
    return isNotBlank(nihUsername) ? nihUsername.trim() : null;
  }

  private static boolean isNotBlank(String value) {
    return value != null && !value.isBlank();
  }

  private static String emailKey(String email) {
    return email.toLowerCase(Locale.ROOT);
  }

  public List<Dataset> getDatasetsByIdentifier(List<Integer> aliases) {
    return datasetDAO.findDatasetsByAlias(aliases).stream()
        // technically, it is possible to have two dataset identifiers which
        // have the same alias but are not the same: e.g., DUOS-5 and DUOS-00005
        .filter(d -> aliases.contains(d.getAlias()))
        .toList();
  }
}
