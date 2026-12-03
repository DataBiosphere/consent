package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.enumeration.ElectionType.DATA_ACCESS;
import static org.broadinstitute.consent.http.enumeration.UserRoles.ADMIN;
import static org.broadinstitute.consent.http.resources.Resource.CHAIRPERSON;
import static org.broadinstitute.consent.http.resources.Resource.MEMBER;

import com.google.common.annotations.VisibleForTesting;
import com.google.gson.Gson;
import com.google.inject.Inject;
import freemarker.template.TemplateException;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotFoundException;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.db.DaaDAO;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.DarCollectionDAO;
import org.broadinstitute.consent.http.db.DarCollectionSummaryDAO;
import org.broadinstitute.consent.http.db.DataAccessRequestDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.ElectionDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.VoteDAO;
import org.broadinstitute.consent.http.enumeration.DarCollectionActions;
import org.broadinstitute.consent.http.enumeration.DarCollectionStatus;
import org.broadinstitute.consent.http.enumeration.DarStatus;
import org.broadinstitute.consent.http.enumeration.ElectionStatus;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.enumeration.VoteType;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.mail.message.NewCaseMessage;
import org.broadinstitute.consent.http.mail.message.NewDARRequestMessage;
import org.broadinstitute.consent.http.mail.message.NewDARSigningOfficialRequestMessage;
import org.broadinstitute.consent.http.mail.message.NewProgressReportCaseMessage;
import org.broadinstitute.consent.http.mail.message.NewProgressReportRequestMessage;
import org.broadinstitute.consent.http.mail.message.SoDARSubmitted;
import org.broadinstitute.consent.http.mail.message.SoPRSubmitted;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DarCollection;
import org.broadinstitute.consent.http.models.DarCollectionSummary;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.DataUseGroup;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.Election;
import org.broadinstitute.consent.http.models.SubmissionApproval;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.models.Vote;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.rules.DACAutomationRule;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.service.dao.DarCollectionServiceDAO;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.glassfish.jersey.server.ContainerRequest;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;

public class DarCollectionService implements ConsentLogger {

  public static final String CANCEL_ROLE_ERROR =
      "Only chairpersons and researchers can cancel a collection";
  public static final String DRAFT_COLLECTION_CANCEL_ERROR =
      "A draft collection cannot be canceled; delete the draft instead.";
  private static final String CREATE_ELECTION_ROLE_ERROR = "Only chairpersons can create elections";
  private static final String CREATE_ELECTION_DAC_ERROR =
      "User is not a chairperson for any dataset in this collection";
  private static final String DRAFT_ELECTION_ERROR =
      "Cannot open elections on a collection that has a draft.";
  private static final String CANCELED_ELECTION_ERROR =
      "Cannot open elections on a data access request its researcher canceled.";
  private static final String CHANGED_ELECTION_ERROR =
      "The collection changed since it was loaded. Reload it and try again.";

  private final SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");
  private final DacDAO dacDAO;
  private final DaaDAO daaDAO;
  private final DarCollectionDAO darCollectionDAO;
  private final DarCollectionSummaryDAO darCollectionSummaryDAO;
  private final DataAccessRequestDAO dataAccessRequestDAO;
  private final DatasetDAO datasetDAO;
  private final ElectionDAO electionDAO;
  private final UserDAO userDAO;
  private final VoteDAO voteDAO;
  private final DarCollectionServiceDAO collectionServiceDAO;
  private final EmailService emailService;
  private final DACAutomationRuleService dacAutomationRuleService;
  private final OntologyService ontologyService;
  private final DatasetService datasetService;

  @Inject
  public DarCollectionService(
      Jdbi jdbi,
      DarCollectionServiceDAO darCollectionServiceDAO,
      EmailService emailService,
      DACAutomationRuleService dacAutomationRuleService,
      OntologyService ontologyService,
      DatasetService datasetService) {
    this.dacDAO = jdbi.onDemand(DacDAO.class);
    this.daaDAO = jdbi.onDemand(DaaDAO.class);
    this.darCollectionDAO = jdbi.onDemand(DarCollectionDAO.class);
    this.darCollectionSummaryDAO = jdbi.onDemand(DarCollectionSummaryDAO.class);
    this.dataAccessRequestDAO = jdbi.onDemand(DataAccessRequestDAO.class);
    this.datasetDAO = jdbi.onDemand(DatasetDAO.class);
    this.electionDAO = jdbi.onDemand(ElectionDAO.class);
    this.userDAO = jdbi.onDemand(UserDAO.class);
    this.voteDAO = jdbi.onDemand(VoteDAO.class);
    this.collectionServiceDAO = darCollectionServiceDAO;
    this.emailService = emailService;
    this.ontologyService = ontologyService;
    this.dacAutomationRuleService = dacAutomationRuleService;
    this.datasetService = datasetService;
  }

  private void updateStatusCount(Map<String, Integer> statusCount, String status) {
    // If the status is null, track it as Undefined to ensure election is accounted for.
    statusCount.merge(Objects.requireNonNullElse(status, "Undefined"), 1, Integer::sum);
  }

  private boolean hasElectionForEachDataset(DarCollectionSummary summary) {
    Set<Integer> datasetIdsWithElections =
        summary.getElections().values().stream()
            .map(Election::getDatasetId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

    if (!datasetIdsWithElections.isEmpty()) {
      return datasetIdsWithElections.containsAll(summary.getDatasetIds());
    }
    return summary.getElections().size() >= summary.getDatasetCount();
  }

  private void determineCollectionStatus(
      DarCollectionSummary summary, Map<String, Integer> statusCount) {
    // If there are no elections, status is unreviewed.
    // If there are any open elections, status is in process.
    // If all datasets have elections and none are open, status is complete.
    if (summary.getElections().isEmpty()) {
      summary.setStatus(DarCollectionStatus.SUBMITTED.getValue());
    } else if (Objects.nonNull(statusCount.get(ElectionStatus.OPEN.getValue()))) {
      summary.setStatus(DarCollectionStatus.IN_PROCESS.getValue());
    } else if (hasElectionForEachDataset(summary)) {
      summary.setStatus(DarCollectionStatus.COMPLETE.getValue());
    } else {
      summary.setStatus(DarCollectionStatus.IN_PROCESS.getValue());
    }
  }

  private void processDarCollectionSummariesForAdmin(List<DarCollectionSummary> summaries) {
    summaries.forEach(
        s -> {
          // Admins are read-only.
          s.getActions().clear();
          Map<String, Integer> statusCount = new HashMap<>();
          Map<Integer, Election> elections = s.getElections();
          if (elections.isEmpty()) {
            s.setStatus(DarCollectionStatus.SUBMITTED.getValue());
          } else {
            elections.values().forEach(e -> updateStatusCount(statusCount, e.getStatus()));
            determineCollectionStatus(s, statusCount);
          }
          applyCloseoutStatus(s);
        });
  }

  /** A submitted closeout closes the collection immediately, whatever its elections show. */
  private void applyCloseoutStatus(DarCollectionSummary summary) {
    if (summary.getCloseoutSupplement() != null) {
      summary.setStatus(DarCollectionStatus.COMPLETE.getValue());
    }
  }

  private DarCollectionSummary processDraftAsSummary(DataAccessRequest d) {
    try {
      DarCollectionSummary summary = new DarCollectionSummary();
      String darCode = "DRAFT_DAR_" + sdf.format(d.getCreateDate());
      summary.setDarCode(darCode);
      summary.setStatus(DarCollectionStatus.DRAFT.getValue());
      summary.setName(d.getData().getProjectTitle());
      summary.addAction(DarCollectionActions.RESUME);
      summary.addAction(DarCollectionActions.DELETE);
      summary.addReferenceId(d.referenceId);
      return summary;
    } catch (Exception e) {
      logWarn("Error processing draft with id: %s".formatted(d.getId()), e);
    }
    return null;
  }

  private void processDarCollectionSummariesForResearcher(List<DarCollectionSummary> summaries) {
    // if an election exists, cancel does not appear
    // if there are no elections, review and cancel are present
    // if the collection is canceled, revise and review is present
    summaries.forEach(
        s -> {
          Map<String, Integer> statusCount = new HashMap<>();
          Map<Integer, Election> elections = s.getElections();
          int electionCount = elections.size();
          elections
              .values()
              .forEach(election -> updateStatusCount(statusCount, election.getStatus()));
          s.addAction(DarCollectionActions.REVIEW);
          // if the latest DAR in the collection has at least one approved dataset,
          // include the create progress report action
          Set<Integer> datasetIds =
              dataAccessRequestDAO.findDatasetApprovalsByDar(s.getLatestReferenceId());
          // Can only create a progress report if there are approved datasets, no closeout
          // supplement,
          // and no open elections.
          boolean hasOpenElections =
              statusCount.getOrDefault(ElectionStatus.OPEN.getValue(), 0) > 0;
          if (!hasOpenElections && !datasetIds.isEmpty() && s.getCloseoutSupplement() == null) {
            s.addAction(DarCollectionActions.CREATE_PROGRESS_REPORT);
          }

          // check dar statuses, if they're all canceled show revise (but only if there are no
          // elections)
          if (electionCount == 0) {
            Collection<String> darStatuses = s.getDarStatuses().values();
            boolean isCanceled =
                !darStatuses.isEmpty()
                    && darStatuses.stream()
                        .allMatch(st -> st.equalsIgnoreCase(DarStatus.CANCELED.getValue()));
            if (isCanceled) {
              s.addAction(DarCollectionActions.REVISE);
              s.setStatus(DarCollectionStatus.CANCELED.getValue());
            } else {
              if (!s.getProgressReport()) {
                s.addAction(DarCollectionActions.CANCEL);
              }
              s.setStatus(DarCollectionStatus.SUBMITTED.getValue());
            }
          } else {
            determineCollectionStatus(s, statusCount);
          }
          applyCloseoutStatus(s);
        });
  }

  private void processDarCollectionSummariesForMember(
      List<DarCollectionSummary> summaries, Integer userId) {
    summaries.forEach(
        s -> {
          if (s.getCloseoutSupplement() != null) {
            s.getActions().clear();
            applyCloseoutStatus(s);
            return;
          }
          Collection<Election> elections = s.getElections().values();
          int electionCount = elections.size();
          // if there are no elections present, unreviewed
          // if there are elections present. in process
          if (electionCount == 0) {
            s.setStatus(DarCollectionStatus.SUBMITTED.getValue());
          } else {
            boolean isVotable =
                elections.stream()
                    .anyMatch(
                        election ->
                            election.getStatus().equalsIgnoreCase(ElectionStatus.OPEN.getValue()));

            if (isVotable) {
              s.setStatus(DarCollectionStatus.IN_PROCESS.getValue());
              List<Vote> votes =
                  s.getVotes().stream()
                      .filter(
                          v ->
                              v.getUserId().equals(userId)
                                  && v.getType().equals(VoteType.DAC.getValue()))
                      .toList();
              if (!votes.isEmpty()) {
                boolean hasVoted = votes.stream().map(Vote::getVote).allMatch(Objects::nonNull);
                DarCollectionActions targetAction =
                    hasVoted ? DarCollectionActions.UPDATE : DarCollectionActions.VOTE;
                s.addAction(targetAction);
              }
            } else {
              // non-votable states
              // all canceled (complete)
              // some datasets do not have elections (in process)
              // all voted on (complete)
              // no elections
              if (hasElectionForEachDataset(s)) {
                s.setStatus(DarCollectionStatus.COMPLETE.getValue());
              } else {
                s.setStatus(DarCollectionStatus.IN_PROCESS.getValue());
              }
            }
          }
        });
  }

  /**
   * Process the DarCollectionSummaries for a chairperson. Note that this decorates the raw
   * summaries with status and actions based on the elections present in each summary.
   *
   * @param summaries The list of DarCollectionSummaries to process
   */
  private void processDarCollectionSummariesForChair(List<DarCollectionSummary> summaries) {
    summaries.forEach(
        s -> {
          Map<String, Integer> statusCount = new HashMap<>();
          Map<Integer, Election> elections = s.getElections();
          elections
              .values()
              .forEach(election -> updateStatusCount(statusCount, election.getStatus()));
          Integer closedCount = statusCount.get(ElectionStatus.CLOSED.getValue());
          Integer openCount = statusCount.get(ElectionStatus.OPEN.getValue());
          determineCollectionStatus(s, statusCount);
          applyCloseoutStatus(s);
          updateSummaryActionsForChair(s, closedCount, openCount);
        });
  }

  /**
   * Update the summary actions for a chairperson based on the summary and election counts.
   *
   * @param summary The DarCollectionSummary to update
   * @param closedCount The count of closed elections
   * @param openCount The count of open elections
   */
  private void updateSummaryActionsForChair(
      DarCollectionSummary summary, Integer closedCount, Integer openCount) {

    // By default, no actions can be taken on a closeout supplement
    if (summary.getCloseoutSupplement() != null) {
      summary.getActions().clear();
      // If the SO has approved the closeout supplement, allow review of the progress report.
      if (summary.getSoApproverId() != null) {
        summary.addAction(DarCollectionActions.REVIEW_PROGRESS_REPORT);
      }
      return;
    }

    boolean canOpen = !summary.requiresSOApproval() || summary.getSoApproverId() != null;
    boolean hasOpenElection = Objects.nonNull(openCount);
    boolean hasReopenableElection =
        summary.getElections().values().stream()
            .map(election -> ElectionStatus.getStatusFromString(election.getStatus()))
            .anyMatch(
                status -> status == ElectionStatus.CLOSED || status == ElectionStatus.CANCELED);

    // Only show open/re-open when there are no active elections to vote on.
    if (canOpen
        && !hasOpenElection
        && (summary.getElections().isEmpty()
            || summary.getElections().size() < summary.getDatasetCount()
            || hasReopenableElection)) {
      summary.addAction(DarCollectionActions.OPEN);
    }

    // If there are any open elections, show vote
    summary
        .getElections()
        .values()
        .forEach(
            election -> {
              ElectionStatus status = ElectionStatus.getStatusFromString(election.getStatus());
              if (Objects.requireNonNull(status) == ElectionStatus.OPEN) {
                summary.addAction(DarCollectionActions.VOTE);
              }
            });

    // Add cancel if there are no closed elections and at least one open election
    if (Objects.isNull(closedCount) && Objects.nonNull(openCount)) {
      summary.addAction(DarCollectionActions.CANCEL);
    }
  }

  private void processDarCollectionSummariesForSO(User user, List<DarCollectionSummary> summaries) {
    summaries.forEach(
        s -> {
          Map<String, Integer> statusCount = new HashMap<>();
          s.getElections()
              .values()
              .forEach(election -> updateStatusCount(statusCount, election.getStatus()));
          determineCollectionStatus(s, statusCount);
          applyCloseoutStatus(s);
          updateSummaryActionsForSO(user, s);
        });
  }

  private void updateSummaryActionsForSO(User user, DarCollectionSummary summary) {
    // If the SO has not yet approved the closeout supplement, allow review of the progress report.
    if (summary.getCloseoutSupplement() != null
        && summary.getSoApproverId() == null
        && user.getUserId().equals(summary.getCloseoutSupplement().signingOfficialId())) {
      summary.addAction(DarCollectionActions.REVIEW_PROGRESS_REPORT);
    }
    if (summary.requiresSOApproval()
        && summary.getSoApproverId() == null
        && user.getEmail().equalsIgnoreCase(summary.getSigningOfficialEmail())) {
      summary.addAction(DarCollectionActions.APPROVE);
    }
  }

  /**
   * Find all DarCollectionSummaries for a given role. Admins can see all summaries Chairs and
   * Members can see summaries for datasets they have access to Signing Officials can see summaries
   * for researchers in their institution Researchers can see only their own summaries
   *
   * @param user The user making the request
   * @param role The role the user is making the request as
   * @return List of DarCollectionSummary objects
   */
  public List<DarCollectionSummary> getSummariesForRole(User user, UserRoles role) {
    final List<DarCollectionSummary> summaries;
    Integer userId = user.getUserId();
    switch (role) {
      case ADMIN:
        summaries = darCollectionSummaryDAO.getDarCollectionSummariesForAdmin();
        processDarCollectionSummariesForAdmin(summaries);
        break;
      case SIGNINGOFFICIAL:
        summaries = darCollectionSummaryDAO.getDarCollectionSummariesForSO(user.getInstitutionId());
        processDarCollectionSummariesForSO(user, summaries);
        break;
      case CHAIRPERSON:
        summaries =
            darCollectionSummaryDAO.getDarCollectionSummariesForDACRole(
                userId, UserRoles.CHAIRPERSON.getRoleId());
        processDarCollectionSummariesForChair(summaries);
        break;
      case MEMBER:
        summaries =
            darCollectionSummaryDAO.getDarCollectionSummariesForDACRole(
                userId, UserRoles.MEMBER.getRoleId());
        processDarCollectionSummariesForMember(summaries, userId);
        break;
      case RESEARCHER:
        var darSummaries = darCollectionSummaryDAO.getDarCollectionSummariesForResearcher(userId);
        processDarCollectionSummariesForResearcher(darSummaries);
        List<DataAccessRequest> drafts = dataAccessRequestDAO.findAllDraftsByUserId(userId);
        summaries =
            Stream.concat(
                    darSummaries.stream(),
                    drafts.stream().map(this::processDraftAsSummary).filter(Objects::nonNull))
                .toList();
        break;
      default:
        summaries = List.of();
        break;
    }
    // Votes are only ever shown to the DAC that casts them.
    attachDataUseGroups(summaries, role == UserRoles.CHAIRPERSON || role == UserRoles.MEMBER);
    return summaries;
  }

  /**
   * Group each summary's datasets by the data use they share. Everything is fetched for the whole
   * page at once, and translation runs per distinct data use rather than per dataset: it reads the
   * ontology store, so per-dataset translation would trade one N+1 for another.
   */
  private void attachDataUseGroups(List<DarCollectionSummary> summaries, boolean includeVotes) {
    Set<Integer> allDatasetIds =
        summaries.stream()
            .map(DarCollectionSummary::getDatasetIds)
            .flatMap(Set::stream)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    if (allDatasetIds.isEmpty()) {
      return;
    }
    Map<Integer, Dataset> datasetsById =
        datasetDAO.findDatasetsByIdList(List.copyOf(allDatasetIds)).stream()
            .collect(Collectors.toMap(Dataset::getDatasetId, Function.identity(), (a, b) -> a));

    Map<Integer, List<Vote>> votesByElectionId =
        includeVotes ? findDacVotesByElectionId(summaries) : Map.of();

    Map<String, DataUseSummary> summariesByDataUse = new HashMap<>();
    summaries.forEach(
        summary ->
            summary.setDataUseGroups(
                buildDataUseGroups(summary, datasetsById, votesByElectionId, summariesByDataUse)));
  }

  private Map<Integer, List<Vote>> findDacVotesByElectionId(List<DarCollectionSummary> summaries) {
    List<Integer> electionIds =
        summaries.stream()
            .map(DarCollectionSummary::getElections)
            .map(Map::values)
            .flatMap(Collection::stream)
            .map(Election::getElectionId)
            .filter(Objects::nonNull)
            .distinct()
            .toList();
    if (electionIds.isEmpty()) {
      return Map.of();
    }
    return voteDAO.findDacVotesWithNamesByElectionIds(electionIds).stream()
        .filter(v -> Objects.nonNull(v.getElectionId()))
        .collect(Collectors.groupingBy(Vote::getElectionId));
  }

  private List<DataUseGroup> buildDataUseGroups(
      DarCollectionSummary summary,
      Map<Integer, Dataset> datasetsById,
      Map<Integer, List<Vote>> votesByElectionId,
      Map<String, DataUseSummary> summariesByDataUse) {
    Map<String, List<Dataset>> datasetsByDataUse = new LinkedHashMap<>();
    summary.getDatasetIds().stream()
        .map(datasetsById::get)
        .filter(Objects::nonNull)
        .sorted(Comparator.comparing(Dataset::getDatasetId))
        .forEach(
            dataset ->
                datasetsByDataUse
                    .computeIfAbsent(dataUseKey(dataset), k -> new ArrayList<>())
                    .add(dataset));

    return datasetsByDataUse.entrySet().stream()
        .map(
            entry -> {
              List<Dataset> datasets = entry.getValue();
              List<Integer> key = datasets.stream().map(Dataset::getDatasetId).toList();
              DataUseSummary dataUse =
                  summariesByDataUse.computeIfAbsent(
                      entry.getKey(),
                      k ->
                          ontologyService.translateDataUseSummary(
                              datasets.getFirst().getDataUse()));
              List<DataUseGroup.GroupDataset> groupDatasets =
                  datasets.stream()
                      .map(
                          d ->
                              new DataUseGroup.GroupDataset(
                                  d.getDatasetId(), d.getName(), d.getDatasetIdentifier()))
                      .toList();
              return new DataUseGroup(
                  key, dataUse, groupDatasets, collapseVotes(summary, datasets, votesByElectionId));
            })
        .toList();
  }

  private String dataUseKey(Dataset dataset) {
    return Objects.isNull(dataset.getDataUse())
        ? "none"
        : GsonUtil.getInstance().toJson(dataset.getDataUse());
  }

  /**
   * One entry per member per distinct vote value: a member who has voted on one of the group's
   * elections but not another counts as both an Approve and a Pending, as the tallies always have.
   */
  private List<DataUseGroup.GroupVote> collapseVotes(
      DarCollectionSummary summary,
      List<Dataset> datasets,
      Map<Integer, List<Vote>> votesByElectionId) {
    Set<Integer> datasetIds =
        datasets.stream().map(Dataset::getDatasetId).collect(Collectors.toSet());
    Map<String, DataUseGroup.GroupVote> byUserAndVote = new LinkedHashMap<>();
    summary.getElections().values().stream()
        .filter(e -> datasetIds.contains(e.getDatasetId()))
        .map(Election::getElectionId)
        .flatMap(id -> votesByElectionId.getOrDefault(id, List.of()).stream())
        .forEach(
            v ->
                byUserAndVote.putIfAbsent(
                    v.getUserId() + "|" + v.getVote(),
                    new DataUseGroup.GroupVote(v.getUserId(), v.getVote(), v.getDisplayName())));
    return List.copyOf(byUserAndVote.values());
  }

  private List<Integer> getDatasetIdsForUserAndRoleId(User user, Integer roleId) {
    List<Integer> roleDacIds =
        user.getRoles().stream()
            .filter(ur -> Objects.nonNull(ur.getRoleId()))
            .filter(ur -> ur.getRoleId().equals(roleId))
            .map(UserRole::getDacId)
            .filter(Objects::nonNull)
            .toList();
    return datasetDAO.findDatasetIdsByDacIds(roleDacIds);
  }

  /**
   * Finds the DarCollectionSummary for a given darCollectionId, processed by the given role.
   *
   * @param user The user making the request
   * @param role The role the user is making the request as
   * @param collectionId The darCollectionId of the requested DarCollectionSummary
   * @return A DarCollectionSummary object
   */
  public DarCollectionSummary getSummaryForRoleByCollectionId(
      User user, UserRoles role, Integer collectionId) {
    DarCollectionSummary summary = null;
    Integer userId = user.getUserId();
    List<Integer> datasetIds;
    try {
      switch (role) {
        case ADMIN:
          summary = darCollectionSummaryDAO.getDarCollectionSummaryByCollectionId(collectionId);
          processDarCollectionSummariesForAdmin(List.of(summary));
          break;
        case SIGNINGOFFICIAL:
          summary = darCollectionSummaryDAO.getDarCollectionSummaryByCollectionId(collectionId);
          processDarCollectionSummariesForSO(user, List.of(summary));
          break;
        case CHAIRPERSON:
          datasetIds = getDatasetIdsForUserAndRoleId(user, UserRoles.CHAIRPERSON.getRoleId());
          summary =
              darCollectionSummaryDAO.getDarCollectionSummaryForDACByCollectionId(
                  userId, datasetIds, collectionId);
          processDarCollectionSummariesForChair(List.of(summary));
          break;
        case MEMBER:
          datasetIds = getDatasetIdsForUserAndRoleId(user, UserRoles.MEMBER.getRoleId());
          summary =
              darCollectionSummaryDAO.getDarCollectionSummaryForDACByCollectionId(
                  userId, datasetIds, collectionId);
          processDarCollectionSummariesForMember(List.of(summary), userId);
          break;
        case RESEARCHER:
          summary = darCollectionSummaryDAO.getDarCollectionSummaryByCollectionId(collectionId);
          processDarCollectionSummariesForResearcher(List.of(summary));
          break;
        default:
          break;
      }
      return summary;
    } catch (NullPointerException e) {
      throw new NotFoundException(
          "Collection summary with the collection id of " + collectionId + " was not found");
    }
  }

  public DarCollectionSummary updateCollectionToDraftStatus(DarCollection sourceCollection) {
    Integer collectionId = sourceCollection.getDarCollectionId();
    try {
      dataAccessRequestDAO.inTransaction(
          dao -> {
            // Reverting to drafts nulls every submission_date, which would undo a closeout.
            CollectionLocks.lockOpenCollection(dao, collectionId);
            // A DAR with elections has been under DAC review, so it can't become a draft again.
            // Every election-opening path takes the same lock, so no election is added before
            // this commits.
            if (dao.hasElectionsInCollection(collectionId)) {
              throw new ConsentConflictException(
                  "Elections present on DARs; cannot resubmit collection");
            }
            // Re-read under the lock: another resubmit may have committed since the caller's read,
            // and its stale data would put back documents removed (and deleted) since.
            List<DataAccessRequest> current =
                sourceCollection.getDars().keySet().stream()
                    .map(dao::findByReferenceId)
                    .filter(Objects::nonNull)
                    .toList();
            if (current.stream().noneMatch(DataAccessRequest::isCanceled)) {
              throw new ConsentConflictException("The collection is no longer canceled");
            }
            current.forEach(
                (d) -> {
                  DataAccessRequestData newData =
                      new Gson().fromJson(d.getData().toString(), DataAccessRequestData.class);
                  newData.setStatus(null);
                  newData.setReferenceId(d.getReferenceId());
                  daaDAO.deleteDarDatasetDaaSnapshotsByReferenceId(d.getReferenceId());
                  // The content can change before it is submitted again, so a signing
                  // official has to approve it again.
                  dao.resetDarApprovalSO(d.getReferenceId());
                  dataAccessRequestDAO.updateDataToDraftByReferenceId(
                      d.getReferenceId(), d.getUserId(), newData);
                });
            return null;
          });
    } catch (JdbiException e) {
      // Waiting on the collection lock can end in a deadlock or lock timeout with another writer.
      // That is a retryable conflict.
      CollectionLocks.throwIfLockFailure(e);
      throw e;
    }

    // get updated collection
    DarCollection updatedCollection =
        this.darCollectionDAO.findDARCollectionByCollectionId(collectionId);

    return this.processDraftAsSummary(
        new ArrayList<>(updatedCollection.getDars().values()).getFirst());
  }

  /**
   * Find all dataset ids by the DAC User. Will return ids for Chairpersons or Members
   *
   * @param user The DAC User
   * @return List of Dataset IDs
   */
  public List<Integer> findDatasetIdsByDACUser(User user) {
    return datasetDAO.findDatasetIdsByDACUserId(user.getUserId());
  }

  public DarCollection getByReferenceId(User user, String referenceId) {
    DarCollection collection = darCollectionDAO.findDARCollectionByReferenceId(referenceId);
    if (Objects.isNull(collection)) {
      throw new NotFoundException(
          "Collection with the reference id of " + referenceId + " was not found");
    }
    return filterCollectionVotesForUser(user, addDatasetsToCollection(user, collection));
  }

  public DarCollection getByCollectionId(User user, Integer collectionId) {
    DarCollection collection = darCollectionDAO.findDARCollectionByCollectionId(collectionId);
    if (Objects.isNull(collection)) {
      throw new NotFoundException(
          "Collection with the collection id of " + collectionId + " was not found");
    }
    return filterCollectionVotesForUser(user, addDatasetsToCollection(user, collection));
  }

  /**
   * Given a DarCollection, remove all votes from elections for roles that should not see them. This
   * method mutates the given collection.
   *
   * @param user The User requesting the collection
   * @param collection DarCollection to filter votes from
   * @return DarCollection
   */
  private DarCollection filterCollectionVotesForUser(User user, DarCollection collection) {
    // Individual votes are only visible to CHAIRPERSON, MEMBER, and ADMIN roles
    List<UserRoles> voteViewRoles = List.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER, ADMIN);
    if (user.hasAnyUserRole(voteViewRoles)) {
      return collection;
    }
    // Remove votes from elections for all other users
    collection
        .getDars()
        .values()
        .forEach(
            dar ->
                dar.getElections()
                    .values()
                    .forEach(election -> election.setVotes(deIdentifyVotes(election.getVotes()))));
    return collection;
  }

  /** The ids of datasets that only drafts of the collection name and the user cannot see. */
  private Set<Integer> draftOnlyDatasetIdsHiddenFrom(User user, DarCollection collection) {
    Set<Integer> draftOnly = new HashSet<>();
    Set<Integer> submitted = new HashSet<>();
    collection
        .getDars()
        .values()
        .forEach(dar -> (dar.getDraft() ? draftOnly : submitted).addAll(dar.getDatasetIds()));
    draftOnly.removeAll(submitted);
    return draftOnly.isEmpty()
        ? Set.of()
        : datasetService.findDatasetIdsNotRequestable(user, draftOnly);
  }

  /**
   * Given a map of votes, return a new map with the same keys but with de-identified votes (userId
   * and vote value removed).
   *
   * @param votes The original map of votes to de-identify
   * @return A new map of votes with all info removed except for the type of vote (DAC or RP) and
   *     Vote Result (True/False/null)
   */
  private Map<Integer, Vote> deIdentifyVotes(Map<Integer, Vote> votes) {
    return votes.entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                entry -> {
                  Vote v = entry.getValue();
                  Vote deidentified = new Vote();
                  deidentified.setVote(v.getVote());
                  deidentified.setType(v.getType());
                  return deidentified;
                }));
  }

  public DarCollection getCollectionWithAllElectionsByCollectionId(
      User user, Integer collectionId) {
    DarCollection collection =
        darCollectionDAO.findCollectionWithAllElectionsByCollectionId(collectionId);
    if (Objects.isNull(collection)) {
      throw new NotFoundException(
          "Collection with the collection id of " + collectionId + " was not found");
    }
    return filterCollectionVotesForUser(user, addDatasetsToCollection(user, collection));
  }

  public DarCollection getCollectionWithElectionsByCollectionIdAndDatasetIds(
      User user, List<Integer> datasetIds, Integer collectionId) {
    DarCollection collection =
        darCollectionDAO.findCollectionWithElectionsByCollectionIdAndDatasetIds(
            datasetIds, collectionId);
    if (Objects.isNull(collection)) {
      throw new NotFoundException(
          "Collection with the collection id of " + collectionId + " was not found");
    }
    return filterCollectionVotesForUser(user, addDatasetsToCollection(user, collection));
  }

  /**
   * Given a DarCollection, add its relevant datasets.
   *
   * <p>A dataset that only drafts name is returned only when the viewer can see it in the Data
   * Library ({@link DatasetService#findDatasetIdsNotRequestable}). A researcher chooses a draft's
   * datasets, and a resubmitted collection's draft could otherwise name a hidden dataset and read
   * it here. A dataset of a submitted DAR passed that check when it was submitted, and DAC
   * reviewers need it, so it is returned as before.
   *
   * @param user The user reading the collection
   * @param collection The list of DarCollections to iterate over.
   * @return collection with datasets added
   */
  @VisibleForTesting
  protected DarCollection addDatasetsToCollection(User user, DarCollection collection) {
    // get datasetIds from each DAR from each collection
    List<String> referenceIds = List.copyOf(collection.getDars().keySet());
    List<Integer> datasetIds =
        referenceIds.isEmpty()
            ? List.of()
            : dataAccessRequestDAO.findAllDARDatasetRelations(referenceIds);
    if (!datasetIds.isEmpty()) {
      // Researchers read these datasets, and most of them cannot retrieve the NIH Institutional
      // Certification, so the datasets are loaded without it (DT-2259).
      Map<Integer, Dataset> datasetMap =
          datasetDAO.findDatasetsByIdListWithoutFiles(datasetIds).stream()
              .distinct()
              .collect(Collectors.toMap(Dataset::getDatasetId, Function.identity()));

      Set<Integer> hidden = draftOnlyDatasetIdsHiddenFrom(user, collection);
      Set<Dataset> collectionDatasets =
          collection.getDars().values().stream()
              .map(DataAccessRequest::getDatasetIds)
              .flatMap(Collection::stream)
              .filter(id -> !hidden.contains(id))
              .map(datasetMap::get)
              .filter(Objects::nonNull) // filtering out nulls which were getting captured by map
              .collect(Collectors.toSet());
      collection.setDatasets(collectionDatasets);
      return collection.deepCopy();
    }
    // There were no datasets to add, so we return the original list
    return collection;
  }

  /**
   * Cancel Elections or a dar for a DarCollection, given a user and a role. If the user is a chair,
   * cancel elections. If the user is a researcher, cancel the dar.
   *
   * @param user The User initiating the cancel
   * @param collection The DarCollection
   * @param role The role of the user, must be CHAIRPERSON or RESEARCHER
   * @return The DarCollection that has been canceled
   */
  public DarCollection cancelDarCollectionByRole(
      User user, DarCollection collection, UserRoles role) {
    if (role != UserRoles.CHAIRPERSON && role != UserRoles.RESEARCHER) {
      throw new ForbiddenException(CANCEL_ROLE_ERROR);
    }
    if (role == UserRoles.RESEARCHER
        && !collection.getDars().isEmpty()
        && !user.getUserId().equals(collection.getCreateUserId())) {
      throw new NotFoundException();
    }
    try {
      return dataAccessRequestDAO.inTransaction(
          dao -> {
            CollectionLocks.lockOpenCollection(dao, collection.getDarCollectionId());
            return cancelDarCollectionByRoleInTransaction(user, collection, role);
          });
    } catch (JdbiException e) {
      // A draft edit in this collection updates its DAR row and then the collection, the reverse
      // of this path, so either can be the deadlock victim. That is a retryable conflict.
      CollectionLocks.throwIfLockFailure(e);
      throw e;
    }
  }

  private DarCollection cancelDarCollectionByRoleInTransaction(
      User user, DarCollection collection, UserRoles role) {
    Collection<DataAccessRequest> dars = collection.getDars().values();
    if (dars.isEmpty()) {
      logWarn(
          "DAR Collection ID: [%s] does not have any associated DAR ids"
              .formatted(collection.getDarCollectionId()));
      return collection;
    }

    DarCollection cancelledCollection =
        role == UserRoles.CHAIRPERSON
            ? cancelDarCollectionElectionsAsChair(collection, user)
            : cancelDarCollectionAsResearcher(collection, user);
    return getByCollectionId(user, cancelledCollection.getDarCollectionId());
  }

  /**
   * Cancel a DarCollection as a researcher.
   *
   * <p>If an election exists for a DAR within the collection, that DAR cannot be cancelled by the
   * researcher. Since it's now under DAC review, it's up to the DAC Chair to ultimately decline or
   * cancel the elections for the collection.
   *
   * @param collection The DarCollection
   * @param user the researcher requesting the cancel
   * @return The canceled DarCollection
   */
  private DarCollection cancelDarCollectionAsResearcher(DarCollection collection, User user) {
    if (!user.getUserId().equals(collection.getCreateUserId())) {
      throw new NotFoundException();
    }
    // Read the DARs again under the collection lock: the caller's copy was read before it, and a
    // resubmit that committed while this request waited has turned them back into drafts.
    DarCollection locked =
        darCollectionDAO.findDARCollectionByCollectionId(collection.getDarCollectionId());
    if (locked == null) {
      throw new NotFoundException();
    }
    Collection<DataAccessRequest> dars = locked.getDars().values();
    // A resubmitted collection holds only drafts, which the researcher deletes rather than cancels.
    if (dars.stream().allMatch(DataAccessRequest::getDraft)) {
      throw new BadRequestException(DRAFT_COLLECTION_CANCEL_ERROR);
    }
    DarCollectionSummary summary =
        darCollectionSummaryDAO.getDarCollectionSummaryByCollectionId(
            collection.getDarCollectionId());
    // The summary needs dar_dataset rows, which a DAC converted to external removes from submitted
    // DARs too. Without it, the DARs themselves say whether a progress report was submitted.
    boolean progressReport =
        summary != null
            ? summary.getProgressReport()
            : dars.stream().anyMatch(d -> !d.getDraft() && d.getParentId() != null);
    if (progressReport) {
      throw new BadRequestException("Cannot cancel a progress report");
    }

    List<String> referenceIds = dars.stream().map(DataAccessRequest::getReferenceId).toList();

    List<Election> elections = electionDAO.findLastElectionsByReferenceIds(referenceIds);
    if (!elections.isEmpty()) {
      throw new BadRequestException("Elections present on DARs; cannot cancel collection");
    }

    // Cancel active dars for the researcher
    List<String> activeDarIds =
        dars.stream()
            .filter(d -> !DataAccessRequest.isCanceled(d))
            .map(DataAccessRequest::getReferenceId)
            .toList();
    if (!activeDarIds.isEmpty()) {
      dataAccessRequestDAO.cancelByReferenceIds(activeDarIds);
    }

    return getByCollectionId(user, collection.getDarCollectionId());
  }

  /**
   * Cancel Elections for a DarCollection as a chairperson.
   *
   * <p>Chairs can only cancel Elections that reference a dataset the chair is a DAC member for.
   *
   * @param collection The DarCollection
   * @return The DarCollection whose elections have been canceled
   */
  private DarCollection cancelDarCollectionElectionsAsChair(DarCollection collection, User user) {
    // Find dataset ids the chairperson has access to:
    Set<Integer> datasetIds = Set.copyOf(datasetDAO.findDatasetIdsByDACUserId(user.getUserId()));

    // Filter the list of DARs we can operate on by the datasets accessible to this chairperson.
    // A DAR with no datasets (a DAC converted to external removes them) is no chair's to cancel:
    // containsAll is true for an empty list, whichever DACs the user chairs.
    List<String> referenceIds =
        collection.getDars().values().stream()
            .filter(d -> !d.getDatasetIds().isEmpty())
            .filter(d -> datasetIds.containsAll(d.getDatasetIds()))
            .map(DataAccessRequest::getReferenceId)
            .toList();

    if (referenceIds.isEmpty()) {
      logWarn(
          "DAR Collection ID: [%s] does not have any associated DARs that this chairperson can access"
              .formatted(collection.getDarCollectionId()));
      return collection;
    }

    // Cancel filtered DAR elections
    cancelElectionsForReferenceIds(referenceIds);

    return getByCollectionId(user, collection.getDarCollectionId());
  }

  /**
   * Approves the collection's most recent DAR for a signing official, when it is the submission the
   * official reviewed.
   *
   * @param user The User initiating new elections for a collection
   * @param collection The DarCollection
   * @param request The request context
   * @param approved The submission the official approves. The resource requires it; null or empty
   *     skips the check and is logged.
   * @return The updated DarCollection
   * @throws ConsentConflictException Can be thrown when the collection no longer requires approval,
   *     the underlying data access request does not support this operation, or its most recent
   *     submission isn't the named one.
   * @throws BadRequestException Can be thrown when a collection required approval but is already
   *     approved
   * @throws ForbiddenException The user is not the specified signing official required to approve
   *     the collection
   */
  public DarCollection approveDarCollection(
      User user, DarCollection collection, ContainerRequest request, SubmissionApproval approved)
      throws ConsentConflictException, BadRequestException, ForbiddenException {
    DataAccessRequest dar = collection.getMostRecentDar();
    if (dar == null) {
      throw new NotFoundException(
          "DAR Collection ID: [%s] has no data access request"
              .formatted(collection.getDarCollectionId()));
    }
    // Only the request's signing official learns anything more about the collection.
    requireSigningOfficialOf(user, dar);
    // A draft can still change, so a collection that holds one can't be approved.
    if (collection.getDars().values().stream()
        .anyMatch(d -> Objects.isNull(d.getSubmissionDate()))) {
      throw new ConsentConflictException("A collection that has a draft cannot be approved.");
    }
    if (approved == null || approved.isEmpty()) {
      approved = null;
      logInfo(
          "Approval of collection %s doesn't name a submission"
              .formatted(collection.getDarCollectionId()));
    }
    if (dar.getRequiresSOApproval()) {
      approveDataAccessRequestBySigningOfficial(user, dar, request, approved);
      return darCollectionDAO.findDARCollectionByCollectionId(dar.getCollectionId());
    }
    throw new ConsentConflictException("This collection does not require approval.");
  }

  /**
   * Validate that the user can create elections for the collection and return the DAR they will be
   * created for.
   *
   * @param user The User initiating new elections
   * @param collection The DarCollection
   * @return The most recent DAR in the collection
   */
  private DataAccessRequest validateElectionCreation(User user, DarCollection collection) {
    if (!user.hasUserRole(UserRoles.CHAIRPERSON)) {
      throw new ForbiddenException(CREATE_ELECTION_ROLE_ERROR);
    }
    DataAccessRequest dar = collection.getMostRecentDar();
    if (Objects.isNull(dar)) {
      throw new BadRequestException(
          "DAR Collection ID: [%s] does not have any associated DAR ids"
              .formatted(collection.getDarCollectionId()));
    }
    // No chair governs a DAR without datasets, so it gets the same 403 as another DAC's chair.
    List<Integer> darDatasetIds = dar.getDatasetIds();
    Set<Integer> governedDatasetIds =
        Set.copyOf(getDatasetIdsForUserAndRoleId(user, UserRoles.CHAIRPERSON.getRoleId()));
    if (darDatasetIds.stream().noneMatch(governedDatasetIds::contains)) {
      throw new ForbiddenException(CREATE_ELECTION_DAC_ERROR);
    }
    // Checked only after the chair is known to govern the collection, so no other chair learns
    // that it holds a draft. A draft isn't under review, so a collection that holds one gets no
    // elections. A DAR loaded as a draft but submitted since is rejected too: the copy here
    // would be stale.
    if (collection.getDars().values().stream()
        .anyMatch(d -> Objects.isNull(d.getSubmissionDate()))) {
      throw new ConsentConflictException(DRAFT_ELECTION_ERROR);
    }
    return dar;
  }

  /**
   * DarCollections with no elections, or with previously canceled elections, are valid for
   * initiating a new set of elections. Elections in open, closed, pending, or final states are not
   * valid.
   *
   * @param user The User initiating new elections for a collection
   * @param collection The DarCollection
   * @return The updated DarCollection
   */
  public DarCollection createElectionsForDarCollection(User user, DarCollection collection)
      throws BadRequestException, ForbiddenException, ConsentConflictException {
    DataAccessRequest dar = validateElectionCreation(user, collection);
    // After the role and DAC checks, so only a chair who governs the DAR learns it was canceled.
    // The check under the lock below catches a cancel that committed after the load.
    if (DataAccessRequest.isCanceled(dar)) {
      throw new ConsentConflictException(CANCELED_ELECTION_ERROR);
    }
    if ((!dar.getRequiresSOApproval() || dar.getApprovingSigningOfficialUserId() != null)) {
      try {
        List<String> createdElectionReferenceIds =
            dataAccessRequestDAO.inTransaction(
                dao -> {
                  CollectionLocks.lockOpenCollection(dao, collection.getDarCollectionId());
                  // Resubmit and cancel take the same lock, so this sees a resubmit (and any
                  // submit after it) or a cancel that committed after the collection was loaded.
                  if (!dao.isUnderReviewAt(dar.getReferenceId(), dar.getSubmissionDate())) {
                    throw new ConsentConflictException(CHANGED_ELECTION_ERROR);
                  }
                  return collectionServiceDAO.createElectionsForDarByUser(user, dar);
                });
        if (createdElectionReferenceIds.isEmpty()) {
          var e =
              new IllegalStateException(
                  "No elections were created for DAR Collection: %s %s"
                      .formatted(collection.getDarCode(), dar.getReferenceId()));
          logWarn(e.getMessage());
          throw e;
        }
        try {
          List<User> voteUsers =
              voteDAO.findVoteUsersByElectionReferenceIdList(createdElectionReferenceIds);
          sendNewCaseMessages(user, dar, collection.getDarCode(), voteUsers);

        } catch (Exception e) {
          logException(
              "Unable to send new case message to DAC members for DAR Collection: %s"
                  .formatted(collection.getDarCode()),
              e);
        }
        return getByCollectionId(user, collection.getDarCollectionId());
      } catch (ConsentConflictException e) {
        // A closed out collection is an expected rejection, not an error to alert on.
        throw e;
      } catch (Exception e) {
        logException(
            "Exception creating elections and votes for collection: %s"
                .formatted(collection.getDarCollectionId()),
            e);
        throw e;
      }
    } else {
      throw new ForbiddenException(
          "The user is either not authorized to make this request or the request is awaiting an additional approval processes.");
    }
  }

  // Private helper method to mark Elections as 'Canceled'
  private void cancelElectionsForReferenceIds(List<String> referenceIds) {
    List<Election> elections = electionDAO.findOpenElectionsByReferenceIds(referenceIds);
    elections.forEach(
        election -> {
          if (!election.getStatus().equals(ElectionStatus.CANCELED.getValue())) {
            electionDAO.updateElectionById(
                election.getElectionId(), ElectionStatus.CANCELED.getValue());
          }
        });
  }

  /** Creates elections for a new DAR collection. */
  public void createElectionsForNewDarCollection(Integer collectionId) {
    DarCollectionContext context = getDarCollectionContext(collectionId);
    if (context == null) {
      return;
    }

    dataAccessRequestDAO.inTransaction(
        dao -> {
          CollectionLocks.lockOpenCollection(dao, collectionId);
          // The DAR was read before the lock. If it is no longer submitted, or was canceled, it
          // gets no elections.
          DataAccessRequest latestDar = context.latestDar();
          if (!dao.isUnderReviewAt(latestDar.getReferenceId(), latestDar.getSubmissionDate())) {
            logWarn(
                "Skipping elections for DAR %s: no longer submitted, or canceled"
                    .formatted(latestDar.getReferenceId()));
            return null;
          }
          createElectionsAndVotesForAutoOpenDacs(context.classification(), latestDar);
          return null;
        });
  }

  /** Sends notification messages for a new DAR collection. */
  public void sendNewDARCollectionMessage(Integer collectionId)
      throws IOException, TemplateException {
    DarCollectionContext context = getDarCollectionContext(collectionId);
    if (context == null) {
      return;
    }

    DataAccessRequest latestDar = context.latestDar();
    DarCollection darCollection = context.darCollection();
    User researcher = context.researcher();

    if (!latestDar.getRequiresSOApproval()
        || latestDar.getApprovingSigningOfficialUserId() != null) {
      notifyDacsOfNewDar(context);
    } else {
      notifySpecificSigningOfficialOfApprovalNeeded(latestDar, researcher);
    }

    // Notify signing officials of DAR submission
    notifySigningOfficialsOfDARSubmission(latestDar, researcher, darCollection.getDarCode());
  }

  /** Notifies auto-open DAC users where there is an election to vote on, and manual DAC chairs. */
  private void notifyDacsOfNewDar(DarCollectionContext context)
      throws IOException, TemplateException {
    DacUserClassification classification = context.classification();
    DataAccessRequest latestDar = context.latestDar();
    notifyUsersForDacs(
        usersWithOpenElection(classification, latestDar),
        classification.autoOpenDacs,
        classification.autoOpenDatasets,
        latestDar,
        context.darCollection(),
        context.researcherName(),
        true);
    notifyUsersForDacs(
        classification.manualOpenUsers,
        classification.manualOpenDacs,
        classification.manualOpenDatasets,
        latestDar,
        context.darCollection(),
        context.researcherName(),
        false);
  }

  /** Helper method to retrieve the DAR collection context for processing. */
  private DarCollectionContext getDarCollectionContext(Integer collectionId) {
    // Retrieve the DAR collection by its ID
    DarCollection darCollection = darCollectionDAO.findDARCollectionByCollectionId(collectionId);
    if (darCollection == null) {
      logWarn("Could not find DAR collection for collection id: " + collectionId);
      return null;
    }
    // Callers run after the submission commits, so a closeout may have landed in between. It would
    // then be the most recent DAR, and nothing may be opened or announced on a closed collection.
    if (darCollection.getDars().values().stream()
        .anyMatch(DataAccessRequest::getIsCloseoutProgressReport)) {
      logWarn("Skipping new DAR processing for closed out collection id: " + collectionId);
      return null;
    }

    // A collection that holds a draft gets no elections and no new-request emails.
    if (darCollection.getDars().values().stream()
        .anyMatch(d -> Objects.isNull(d.getSubmissionDate()))) {
      logException(
          new IllegalStateException(
              "Skipping new DAR processing for collection id with a draft: " + collectionId));
      return null;
    }

    // Get the most recent DAR and its associated users
    DataAccessRequest latestDar = darCollection.getMostRecentDar();
    List<User> dacUsers = getDacUsersForDAR(latestDar);

    // Get researcher details
    User researcher = userDAO.findUserById(darCollection.getCreateUserId());
    String researcherName = researcher == null ? "Unknown" : researcher.getDisplayName();

    // Get DACs and datasets for the DAR
    List<Integer> datasetIds = latestDar.getDatasetIds();
    List<Dataset> datasetsForDar = datasetDAO.findDatasetsByIdList(datasetIds);
    Collection<Dac> dacsForDar = dacDAO.findDacsForDatasetIds(datasetIds);

    // Classify DACs and users by automation rules
    DacUserClassification classification =
        classifyDacsAndUsers(dacsForDar, datasetsForDar, dacUsers);

    return new DarCollectionContext(
        darCollection, latestDar, researcher, researcherName, classification);
  }

  /** Classifies DACs and users based on automation rules. */
  @VisibleForTesting
  protected DacUserClassification classifyDacsAndUsers(
      Collection<Dac> dacsForDar, List<Dataset> datasetsForDar, List<User> dacUsers) {

    Set<Integer> dacIds =
        datasetsForDar.stream().map(Dataset::getDacId).collect(Collectors.toSet());

    DacUserClassification result = new DacUserClassification();

    for (Integer dacId : dacIds) {
      Optional<DACAutomationRule> autoOpenRule =
          dacAutomationRuleService.findAllByDacId(dacId).stream()
              .filter(
                  r ->
                      r.ruleType() == DACAutomationRuleType.AUTO_OPEN_DAR_FOR_ALL_MEMBERS
                          && r.enabledByUserId() != null)
              .findFirst();

      Optional<Dac> dac = dacsForDar.stream().filter(d -> d.getDacId().equals(dacId)).findFirst();
      List<Dataset> datasetsForDac =
          datasetsForDar.stream().filter(ds -> ds.getDacId().equals(dacId)).toList();

      if (autoOpenRule.isPresent()) {
        dac.ifPresent(result.autoOpenDacs::add);
        result.autoOpenDatasets.addAll(datasetsForDac);
        result.autoOpenUserIds.put(dacId, autoOpenRule.get().enabledByUserId());
        addUsers(result.autoOpenUsers, dacId, dacUsers, true);
      } else {
        dac.ifPresent(result.manualOpenDacs::add);
        result.manualOpenDatasets.addAll(datasetsForDac);
        addUsers(result.manualOpenUsers, dacId, dacUsers, false);
      }
    }

    return result;
  }

  /** Adds users to the target set based on their DAC roles and the autoOpen flag. */
  @VisibleForTesting
  protected void addUsers(Set<User> targetSet, Integer dacId, List<User> users, boolean autoOpen) {

    for (User user : users) {
      boolean isChair = user.verifyDACRole(CHAIRPERSON, dacId);
      boolean isMember = user.verifyDACRole(MEMBER, dacId);
      if (autoOpen) {
        if (isChair || isMember) {
          targetSet.add(user);
        }
      } else { // manual
        if (isChair) {
          targetSet.add(user);
        }
      }
    }
  }

  /** Returns users from the set that hold a CHAIRPERSON or MEMBER role for the given DAC. */
  @VisibleForTesting
  protected Set<User> filterUsersForDac(Set<User> allUsers, Integer dacId) {
    return allUsers.stream()
        .filter(u -> u.verifyDACRole(CHAIRPERSON, dacId) || u.verifyDACRole(MEMBER, dacId))
        .collect(Collectors.toSet());
  }

  /** Creates elections and votes for DACs with auto-open rules. */
  @VisibleForTesting
  protected void createElectionsAndVotesForAutoOpenDacs(
      DacUserClassification classification, DataAccessRequest latestDar) {
    if (latestDar.requiresSOApproval && latestDar.getApprovingSigningOfficialUserId() == null) {
      return;
    }
    for (Dataset dataset : classification.autoOpenDatasets) {
      if (hasCurrentElection(latestDar, dataset)) {
        continue;
      }

      archiveOldElections(latestDar, dataset);

      // Wrap in transaction to ensure election and votes are created atomically
      electionDAO.inTransaction(
          _ -> {
            int dataAccessElectionId =
                dacAutomationRuleService.createOpenElectionForDAR(latestDar, dataset);

            Integer dacId = dataset.getDacId();
            Set<User> dacUsers = filterUsersForDac(classification.autoOpenUsers, dacId);
            createVotesForAllUsers(dacUsers, dataAccessElectionId, latestDar, dacId);

            return null;
          });

      logAutoOpenTrigger(classification, dataset, latestDar);
    }
  }

  /** Returns the auto-open users in DACs with an open election on one of the DAR's datasets. */
  private Set<User> usersWithOpenElection(
      DacUserClassification classification, DataAccessRequest latestDar) {
    return classification.autoOpenDatasets.stream()
        .filter(dataset -> isOpen(findLatestElection(latestDar, dataset)))
        .map(Dataset::getDacId)
        .distinct()
        .flatMap(dacId -> filterUsersForDac(classification.autoOpenUsers, dacId).stream())
        .collect(Collectors.toSet());
  }

  private Election findLatestElection(DataAccessRequest dar, Dataset dataset) {
    return electionDAO.findLastElectionByReferenceIdDatasetIdAndType(
        dar.getReferenceId(), dataset.getDatasetId(), DATA_ACCESS.getValue());
  }

  private static boolean isOpen(Election election) {
    return election != null
        && ElectionStatus.OPEN.getValue().equalsIgnoreCase(election.getStatus());
  }

  /**
   * Checks if the given DAR and dataset already have an open election, or one created since the DAR
   * was submitted, such as a RADAR approval. Older closed elections are left from a canceled
   * submission.
   */
  private boolean hasCurrentElection(DataAccessRequest dar, Dataset dataset) {
    Election existing = findLatestElection(dar, dataset);
    if (existing == null) {
      return false;
    }
    return isOpen(existing)
        || (dar.getSubmissionDate() != null
            && existing.getCreateDate() != null
            && !existing.getCreateDate().before(dar.getSubmissionDate()));
  }

  /** Archives old elections for the given DAR and dataset. */
  private void archiveOldElections(DataAccessRequest dar, Dataset dataset) {
    List<Integer> oldElectionIds =
        electionDAO
            .findElectionsByReferenceIdAndDatasetId(dar.getReferenceId(), dataset.getDatasetId())
            .stream()
            .map(Election::getElectionId)
            .toList();

    if (!oldElectionIds.isEmpty()) {
      electionDAO.archiveElectionByIds(oldElectionIds);
    }
  }

  /** Creates standard votes for all users for the data access election. */
  @VisibleForTesting
  protected void createVotesForAllUsers(
      Set<User> users, int dataAccessElectionId, DataAccessRequest dar, Integer dacId) {

    for (User user : users) {
      createStandardVotes(dataAccessElectionId, user);

      if (user.verifyDACRole(CHAIRPERSON, dacId)) {
        createChairpersonVotes(dataAccessElectionId, user, dar);
      }
    }
  }

  /** Creates standard votes for the given election. */
  private void createStandardVotes(int dataAccessElectionId, User user) {
    dacAutomationRuleService.createVoteForElection(
        dataAccessElectionId, user.getUserId(), VoteType.DAC);
  }

  /** Creates chairperson votes for the given election. */
  private void createChairpersonVotes(int dataAccessElectionId, User user, DataAccessRequest dar) {

    dacAutomationRuleService.createVoteForElection(
        dataAccessElectionId, user.getUserId(), VoteType.CHAIRPERSON);

    dacAutomationRuleService.createVoteForElection(
        dataAccessElectionId, user.getUserId(), VoteType.FINAL);

    if (!dar.requiresManualReview()) {
      dacAutomationRuleService.createVoteForElection(
          dataAccessElectionId, user.getUserId(), VoteType.AGREEMENT);
    }
  }

  /** Logs the auto-open trigger event. */
  private void logAutoOpenTrigger(
      DacUserClassification classification, Dataset dataset, DataAccessRequest dar) {

    Integer autoOpenUserId = classification.autoOpenUserIds.get(dataset.getDacId());
    if (autoOpenUserId == null) return;

    User enablingUser = userDAO.findUserById(autoOpenUserId);
    if (enablingUser == null) return;

    logInfo(
        "Auto-open rule triggered by userId=%s for DAC=%s, datasetId=%s, DAR referenceId=%s"
            .formatted(
                enablingUser.getUserId(),
                dataset.getDacId(),
                dataset.getDatasetId(),
                dar.getReferenceId()));
  }

  /**
   * Notifies users for the given DACs and datasets.
   *
   * <p>Each user's DACs are resolved from {@code dacs}, and their datasets from {@code datasets}:
   * recorded on the auto-open email when {@code isAutoOpen}, listed in the request email otherwise.
   */
  @VisibleForTesting
  protected void notifyUsersForDacs(
      Set<User> users,
      Set<Dac> dacs,
      Set<Dataset> datasets,
      DataAccessRequest latestDar,
      DarCollection darCollection,
      String researcherName,
      boolean isAutoOpen)
      throws IOException, TemplateException {
    for (User user : users) {
      if (isAutoOpen) {
        // Send election notification for auto-open DACs
        if (latestDar.getProgressReport()) {
          sendProgressReportNewCollectionElectionMessage(
              List.of(user),
              darCollection.getDarCode(),
              datasetIdsInUserDacs(user, dacs, datasets));
        } else {
          sendDarNewCollectionElectionMessage(
              List.of(user),
              darCollection.getDarCode(),
              datasetIdsInUserDacs(user, dacs, datasets));
        }
      } else {
        // Send manual notification for manual DACs
        Map<String, List<String>> dacToDatasetsMap = new HashMap<>();
        List<Dac> userDacs = getMatchingDacs(user, dacs);
        for (Dac dac : userDacs) {
          List<String> datasetIdentifiers = getMatchingDatasets(dac, new ArrayList<>(datasets));
          dacToDatasetsMap.put(dac.getName(), datasetIdentifiers);
        }
        if (latestDar.getProgressReport()) {
          sendNewProgressReportRequestEmail(
              user,
              dacToDatasetsMap,
              researcherName,
              darCollection.getDarCode(),
              latestDar.getReferenceId());
        } else {
          sendNewDARRequestEmail(
              user, dacToDatasetsMap, researcherName, darCollection.getDarCode());
        }
      }
    }
  }

  private void notifySpecificSigningOfficialOfApprovalNeeded(
      DataAccessRequest dataAccessRequest, User researcher) throws TemplateException, IOException {
    String soEmail = dataAccessRequest.getData().getSigningOfficialEmail();
    User soUser = userDAO.findUserByEmail(soEmail);
    sendNewDARSigningOfficialRequestEmail(
        soUser, researcher.getDisplayName(), dataAccessRequest.getDarCode());
  }

  @VisibleForTesting
  protected void sendDarNewCollectionElectionMessage(
      List<User> users, String darCode, List<Integer> datasetIds)
      throws IOException, TemplateException {
    for (User user : users) {
      emailService.sendMessage(new NewCaseMessage(user, darCode, datasetIds), user.getUserId());
    }
  }

  @VisibleForTesting
  protected void sendProgressReportNewCollectionElectionMessage(
      List<User> users, String darCode, List<Integer> datasetIds)
      throws IOException, TemplateException {
    for (User user : users) {
      emailService.sendMessage(
          new NewProgressReportCaseMessage(user, darCode, datasetIds), user.getUserId());
    }
  }

  @VisibleForTesting
  protected void sendNewDARRequestEmail(
      User user, Map<String, List<String>> dacDatasetMap, String researcherName, String darCode)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new NewDARRequestMessage(user, darCode, dacDatasetMap, researcherName), user.getUserId());
  }

  @VisibleForTesting
  protected void sendNewDARSigningOfficialRequestEmail(
      User signingOfficial, String researcherName, String darCode)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new NewDARSigningOfficialRequestMessage(signingOfficial, darCode, researcherName),
        signingOfficial.getUserId());
  }

  @VisibleForTesting
  protected void sendNewProgressReportRequestEmail(
      User user,
      Map<String, List<String>> dacDatasetMap,
      String researcherName,
      String darCode,
      String referenceId)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new NewProgressReportRequestMessage(
            user, darCode, referenceId, dacDatasetMap, researcherName),
        user.getUserId());
  }

  @VisibleForTesting
  protected void sendNewSoProgressReportSubmittedEmail(
      User user, String darCode, User researcher, String referenceId, List<Dataset> datasets)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new SoPRSubmitted(user, darCode, researcher, referenceId, datasets), user.getUserId());
  }

  @VisibleForTesting
  protected void sendNewSoDARSubmittedEmail(
      User user, String darCode, User researcher, String referenceId, List<Dataset> datasets)
      throws TemplateException, IOException {
    emailService.sendMessage(
        new SoDARSubmitted(user, darCode, researcher, referenceId, datasets), user.getUserId());
  }

  @VisibleForTesting
  protected void notifySigningOfficialsOfDARSubmission(
      DataAccessRequest dar, User researcher, String darCode)
      throws TemplateException, IOException {
    if (researcher == null) {
      logWarn(
          "Unable to send new DAR/PR message to Signing Officials: Researcher does not exist: %s"
              .formatted(dar.getUserId()));
      return;
    }
    if (researcher.getInstitutionId() == null) {
      logWarn(
          "Unable to send new DAR/PR message to Signing Officials: Researcher does not have an institution id: %s"
              .formatted(dar.getUserId()));
      return;
    }
    List<User> signingOfficials = userDAO.getSOsByInstitution(researcher.getInstitutionId());
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(dar.getDatasetIds());
    for (User so : signingOfficials) {
      if (dar.getProgressReport()) {
        sendNewSoProgressReportSubmittedEmail(
            so, darCode, researcher, dar.getReferenceId(), datasets);
      } else {
        sendNewSoDARSubmittedEmail(so, darCode, researcher, dar.getReferenceId(), datasets);
      }
    }
  }

  private void approveDataAccessRequestBySigningOfficial(
      User signingOfficial,
      DataAccessRequest dar,
      ContainerRequest request,
      SubmissionApproval approved) {
    // Reject a user who can't approve before taking the lock, so they get a 403, not a 409.
    validateSigningOfficialApproval(signingOfficial, dar);
    dataAccessRequestDAO.inTransaction(
        dao -> {
          // An approval lets DAC rules open elections, which a closed out collection rejects.
          // Validate the row again under the lock, so two approvals can't both pass.
          CollectionLocks.lockOpenCollection(dao, dar.getCollectionId());
          DataAccessRequest locked = dao.findByReferenceId(dar.getReferenceId());
          if (locked == null) {
            throw new NotFoundException(
                "Data access request %s not found".formatted(dar.getReferenceId()));
          }
          validateSigningOfficialApproval(signingOfficial, locked);
          // The approval is for the submission read at the start of this request. A different
          // submission date under the lock means different content (compared in milliseconds: the
          // first read's copy keeps no more).
          // The official approves the submission they reviewed, which the request names, so it
          // must still be the collection's latest under the lock.
          if (locked.getSubmissionDate().getTime() != dar.getSubmissionDate().getTime()
              || (approved != null
                  && (!isLatestSubmission(approved, dar.getCollectionId())
                      || !approved.matches(locked)))) {
            throw new ConsentConflictException(
                "The data access request changed since it was loaded. Reload it and try again.");
          }
          dao.updateDarApprovalSO(signingOfficial.getUserId(), dar.getReferenceId());
          return null;
        });
    User researcher = userDAO.findUserById(dar.getUserId());
    List<Integer> datasetIds = dar.getDatasetIds();
    if (!dar.getIsCloseoutProgressReport() && !dar.getHasDMI()) {
      dacAutomationRuleService.triggerDACRuleSettings(
          researcher, datasetIds, dar.getReferenceId(), request);
    }
    if (!dar.getIsCloseoutProgressReport()) {
      // Submission skipped auto-open elections and DAC notices while this approval was pending.
      processApprovedSubmission(dar.getCollectionId(), dar.getReferenceId());
    }
  }

  /**
   * Whether the named submission is the collection's latest. Call it under the collection lock: a
   * collection that holds a draft has no latest submission.
   */
  private boolean isLatestSubmission(SubmissionApproval approved, Integer collectionId) {
    DarCollection current = darCollectionDAO.findDARCollectionByCollectionId(collectionId);
    return current != null
        && current.getDars().values().stream().noneMatch(d -> d.getSubmissionDate() == null)
        && approved.matches(current.getMostRecentDar());
  }

  /**
   * Opens the auto-open elections and sends the DAC notices that submission deferred until the
   * signing official's approval. The approval has committed, so a failure here is logged, not
   * returned.
   */
  private void processApprovedSubmission(Integer collectionId, String referenceId) {
    try {
      DarCollectionContext context = getDarCollectionContext(collectionId);
      if (context == null) {
        return;
      }
      // Elections and notices go to the collection's most recent DAR, so it must be the approved
      // one. A cancel, resubmit or progress report can commit before the lock, so both are checked
      // again under it.
      DataAccessRequest latestDar = context.latestDar();
      boolean current =
          referenceId.equals(latestDar.getReferenceId())
              && dataAccessRequestDAO.inTransaction(
                  dao -> {
                    CollectionLocks.lockOpenCollection(dao, collectionId);
                    DarCollection locked =
                        darCollectionDAO.findDARCollectionByCollectionId(collectionId);
                    // A resubmit leaves drafts, which have no submission date to order by.
                    if (locked == null
                        || locked.getDars().values().stream()
                            .anyMatch(d -> d.getSubmissionDate() == null)
                        || !referenceId.equals(locked.getMostRecentDar().getReferenceId())
                        || !isStillApproved(dao.findByReferenceId(referenceId), latestDar)) {
                      return false;
                    }
                    createElectionsAndVotesForAutoOpenDacs(context.classification(), latestDar);
                    return true;
                  });
      if (!current) {
        logWarn("Skipping processing of approved DAR %s: it changed".formatted(referenceId));
        return;
      }
      notifyDacsOfNewDar(context);
    } catch (ConsentConflictException e) {
      // A closeout committed after the approval. Nothing may be opened on the collection.
      logWarn("Skipping processing of approved DAR %s: %s".formatted(referenceId, e.getMessage()));
    } catch (Exception e) {
      logException("Exception processing the approved DAR for collection id: " + collectionId, e);
    }
  }

  /** The DAR read under the lock is approved, not canceled, and the submission that was loaded. */
  private static boolean isStillApproved(DataAccessRequest locked, DataAccessRequest loaded) {
    return locked != null
        && locked.getApprovingSigningOfficialUserId() != null
        && !DataAccessRequest.isCanceled(locked)
        && locked.getSubmissionDate() != null
        && loaded.getSubmissionDate() != null
        && locked.getSubmissionDate().getTime() == loaded.getSubmissionDate().getTime();
  }

  /** Rejects a user who isn't the request's signing official, before any check on its state. */
  private void requireSigningOfficialOf(User signingOfficial, DataAccessRequest dar) {
    if (dar.getData() == null) {
      throw new ConsentConflictException(
          ("This data access request does not support this operation"));
    }
    String darSigningOfficialEmail = dar.data.getSigningOfficialEmail();
    if (signingOfficial.getEmail() == null
        || !signingOfficial.getEmail().equalsIgnoreCase(darSigningOfficialEmail)) {
      throw new ForbiddenException("You are not the Signing Official for this request.");
    }
  }

  private void validateSigningOfficialApproval(User signingOfficial, DataAccessRequest dar) {
    requireSigningOfficialOf(signingOfficial, dar);
    if (dar.getApprovingSigningOfficialUserId() != null) {
      throw new BadRequestException("This data access request has already been approved");
    }
    // A draft can still change, so an approval would not apply to what gets submitted.
    if (dar.getSubmissionDate() == null) {
      throw new ConsentConflictException("A draft cannot be approved.");
    }
    if (DataAccessRequest.isCanceled(dar)) {
      throw new ConsentConflictException("A canceled data access request cannot be approved.");
    }
  }

  private List<User> getDacUsersForDAR(DataAccessRequest dar) {
    return getDacUsersForDatasetIds(dar.getDatasetIds());
  }

  private List<User> getDacUsersForDatasetIds(List<Integer> datasetIds) {
    return new ArrayList<>(
        userDAO.findUsersForDatasetsByRole(
            datasetIds, List.of(UserRoles.CHAIRPERSON.getRoleId(), UserRoles.MEMBER.getRoleId())));
  }

  private void sendNewCaseMessages(
      User chair, DataAccessRequest dar, String darCode, List<User> voteUsers)
      throws IOException, TemplateException {
    List<Integer> chairDatasetIds = datasetDAO.findDatasetIdsByDACUserId(chair.getUserId());
    for (User voteUser : voteUsers) {
      List<Integer> memberDatasetIds = datasetDAO.findDatasetIdsByDACUserId(voteUser.getUserId());
      List<Integer> datasetIds =
          dar.getDatasetIds().stream()
              .filter(id -> chairDatasetIds.contains(id) && memberDatasetIds.contains(id))
              .toList();
      if (dar.getProgressReport()) {
        sendProgressReportNewCollectionElectionMessage(List.of(voteUser), darCode, datasetIds);
      } else {
        sendDarNewCollectionElectionMessage(List.of(voteUser), darCode, datasetIds);
      }
    }
  }

  private List<Integer> datasetIdsInUserDacs(User user, Set<Dac> dacs, Set<Dataset> datasets) {
    List<Integer> dacIds = getMatchingDacs(user, dacs).stream().map(Dac::getDacId).toList();
    return datasets.stream()
        .filter(dataset -> dacIds.contains(dataset.getDacId()))
        .map(Dataset::getDatasetId)
        .sorted()
        .toList();
  }

  private List<Dac> getMatchingDacs(User user, Collection<Dac> dacsInDAR) {
    List<Integer> dacIDs =
        user.getRoles().stream().map(UserRole::getDacId).filter(Objects::nonNull).toList();
    return dacsInDAR.stream().filter(dac -> dacIDs.contains(dac.getDacId())).toList();
  }

  private List<String> getMatchingDatasets(Dac dac, List<Dataset> datasetsInDAR) {
    return datasetsInDAR.stream()
        .filter(dataset -> dataset.getDacId().equals(dac.getDacId()))
        .map(Dataset::getDatasetIdentifier)
        .toList();
  }

  private record DarCollectionContext(
      DarCollection darCollection,
      DataAccessRequest latestDar,
      User researcher,
      String researcherName,
      DacUserClassification classification) {}

  /** Helper class to hold classification results for DACs, users, and datasets. */
  @VisibleForTesting
  static class DacUserClassification {
    Set<Dac> autoOpenDacs = new HashSet<>();
    Set<Dac> manualOpenDacs = new HashSet<>();
    Set<User> autoOpenUsers = new HashSet<>();
    Set<User> manualOpenUsers = new HashSet<>();
    Set<Dataset> autoOpenDatasets = new HashSet<>();
    Set<Dataset> manualOpenDatasets = new HashSet<>();
    Map<Integer, Integer> autoOpenUserIds = new HashMap<>();
  }
}
