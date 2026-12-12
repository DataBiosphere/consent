package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import jakarta.ws.rs.NotAuthorizedException;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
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
import org.broadinstitute.consent.http.models.tdr.ApprovedUsers;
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

  public List<Dataset> getDatasetsByIdentifier(List<Integer> aliases) {
    return datasetDAO.findDatasetsByAlias(aliases).stream()
        // technically, it is possible to have two dataset identifiers which
        // have the same alias but are not the same: e.g., DUOS-5 and DUOS-00005
        .filter(d -> aliases.contains(d.getAlias()))
        .toList();
  }
}
