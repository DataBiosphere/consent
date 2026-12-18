package org.broadinstitute.consent.http.searchcorpus;

import com.google.gson.JsonArray;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.broadinstitute.consent.http.db.CounterDAO;
import org.broadinstitute.consent.http.db.DACAutomationRuleDAO;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.DarCollectionDAO;
import org.broadinstitute.consent.http.db.DataAccessRequestDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.LibraryCardDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.UserRoleDAO;
import org.broadinstitute.consent.http.enumeration.ElectionStatus;
import org.broadinstitute.consent.http.enumeration.ElectionType;
import org.broadinstitute.consent.http.enumeration.OrganizationType;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.enumeration.VoteType;
import org.broadinstitute.consent.http.models.CloseoutSupplement;
import org.broadinstitute.consent.http.models.DarDataset;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetKind;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.service.CounterService;
import org.broadinstitute.consent.http.service.dao.StudyAssetRecordSync;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;

/**
 * Writes a {@link SearchCorpus} to the PostgreSQL rows that the search reads. It writes no
 * Elasticsearch document and no {@code dataset_search_document} row; a caller compares with {@link
 * SearchCorpus#aliasesWithDocument()} instead.
 *
 * <p>This loader writes the users, their roles, one institution, the DACs, the studies with their
 * custodian emails, data types, data tags and asset lists, the datasets with their access
 * management and participant count properties, data use and publication dates, the DAC automation
 * rules, and the data access requests with their collections and datasets, and a library card for
 * each researcher. Each dataset date that the search reads is a fixed value, so two loads give
 * equal dataset rows apart from the ids. The DAR dates are relative to the load, as {@link
 * DarRow#submittedDaysAgo()} says.
 */
public final class SearchCorpusLoader {

  /** The {@code indexed_date} of each dataset that has one. */
  public static final Instant INDEXED_DATE = Instant.parse("2026-01-02T03:04:05Z");

  /** The {@code index_confirmed_date} of each dataset that has one: after {@link #INDEXED_DATE}. */
  public static final Instant INDEX_CONFIRMED_DATE = Instant.parse("2026-01-02T03:04:06Z");

  /** The create, update and approval dates of each dataset. */
  public static final Instant DATASET_DATE = Instant.parse("2026-01-01T00:00:00Z");

  public static final String INSTITUTION_NAME = "Corpus institution";

  /** The corpus has no data use, but registration always writes one. */
  public static final String DATA_USE = "{\"generalUse\":true}";

  /** The corpus has no PI, but {@code study.pi_name} is {@code NOT NULL}. */
  public static final String PI_NAME = "Corpus PI";

  /** The dictionary key under which registration stores the access management property. */
  static final String ACCESS_MANAGEMENT_KEY = "Access Management";

  /** The dictionary key and schema property under which registration stores participant counts. */
  static final String PARTICIPANT_COUNT_KEY = "# of participants";

  static final String PARTICIPANT_COUNT_SCHEMA_PROPERTY = "numberOfParticipants";

  /** The field of a study's {@code data} property that holds its tags. */
  static final String DATA_TAGS = "tags";

  /**
   * The reason of each closeout; the app needs one (DataAccessRequest.validateCloseoutSupplement).
   */
  static final String CLOSEOUT_REASON = "Completed";

  private static final Set<UserRoles> DAC_ROLES = Set.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER);

  /**
   * The hours past whole days of each DAR date: under a day, so no DAR crosses the term, with an
   * hour for the election after the submission and before any closeout, a day or more newer.
   */
  static final int DAR_HOURS = 2;

  /**
   * The entry field into which StudyAssetRecordSync writes the row id, for each kind with a table.
   */
  static final Map<AssetKind, String> ROW_ID_FIELDS =
      Map.of(
          AssetKind.MODELS, "modelId",
          AssetKind.WORKSPACES, "workspaceId",
          AssetKind.BIOSPECIMENS, "biospecimenId");

  /**
   * The database ids of a loaded corpus, by corpus key and by dataset alias.
   *
   * @param assetRowIds the row id of each asset of a kind with a table ({@link AssetKind#table()}),
   *     by asset key. An asset of another kind has no row: the planned assets view of the typed
   *     search (docs/plans/typed-search-contract.md) keys it by position.
   * @param darIds the {@code data_access_request} id of each DAR, by DAR key
   */
  public record LoadedCorpus(
      Map<String, Integer> userIds,
      Map<String, Integer> dacIds,
      Map<String, Integer> studyIds,
      Map<String, Integer> assetRowIds,
      Map<Integer, Integer> datasetIds,
      Map<String, Integer> darIds,
      Integer institutionId) {}

  private SearchCorpusLoader() {}

  /**
   * Loads the corpus in one transaction, so a corpus that fails a check leaves no row, then
   * analyzes the database, as autovacuum would in time.
   *
   * @param handle a handle with no open transaction: Jdbi would join one, and a failed load could
   *     then not roll back its own rows
   * @throws IllegalArgumentException on an unknown or duplicate key or dataset alias, on an asset
   *     entry that is not a JSON object, on a DAR that breaks a rule of {@link DarRow}, on a user
   *     whose Chairperson or Member role does not match the DACs that name the user, or without an
   *     admin user
   * @throws IllegalStateException if the handle has an open transaction
   */
  public static LoadedCorpus load(Handle handle, SearchCorpus corpus) {
    if (handle.isInTransaction()) {
      throw new IllegalStateException("Load the corpus on a handle with no open transaction");
    }
    LoadedCorpus loaded = handle.inTransaction(h -> loadRows(h, corpus));
    // Without fresh statistics the planner takes a large load for empty tables, and a query over
    // it can then nest loops over every row.
    handle.execute("ANALYZE");
    return loaded;
  }

  /**
   * A user has the Chairperson or Member role exactly when a DAC names the user as one. The loader
   * writes those roles from the DACs, so a role that no DAC gives would be lost without this check.
   */
  private static void requireDacRolesMatch(SearchCorpus corpus) {
    Set<String> chairs = new HashSet<>();
    Set<String> members = new HashSet<>();
    corpus
        .dacs()
        .forEach(
            dac -> {
              chairs.addAll(dac.chairKeys());
              members.addAll(dac.memberKeys());
            });
    for (UserRow user : corpus.users()) {
      if (user.roles().contains(UserRoles.CHAIRPERSON) != chairs.contains(user.key())
          || user.roles().contains(UserRoles.MEMBER) != members.contains(user.key())) {
        throw new IllegalArgumentException(
            "The DAC roles of user %s do not match the DACs that name them".formatted(user.key()));
      }
    }
  }

  private static LoadedCorpus loadRows(Handle handle, SearchCorpus corpus) {
    requireDacRolesMatch(corpus);
    UserDAO userDAO = handle.attach(UserDAO.class);
    UserRoleDAO userRoleDAO = handle.attach(UserRoleDAO.class);
    DacDAO dacDAO = handle.attach(DacDAO.class);
    DACAutomationRuleDAO ruleDAO = handle.attach(DACAutomationRuleDAO.class);
    StudyDAO studyDAO = handle.attach(StudyDAO.class);

    // No batch insert of users exists, so each user is one insert. The roles of a user are one
    // batch; Chairperson and Member rows come only from the DACs below, each with its dac_id.
    Map<String, Integer> userIds = new HashMap<>();
    for (UserRow user : corpus.users()) {
      // Check the key before the insert: a repeated row fails first on the unique users.email.
      requireNew(userIds, user.key(), "user");
      Integer id = userDAO.insertUser(user.email(), user.displayName(), null);
      put(userIds, user.key(), id, "user");
      List<UserRole> roles =
          user.roles().stream()
              .filter(r -> !DAC_ROLES.contains(r))
              .map(r -> new UserRole(r.getRoleId(), r.getRoleName()))
              .toList();
      userRoleDAO.insertUserRoles(roles, id);
    }
    // The corpus names no actor, but institution.create_user and the DAC audit rows need one.
    Integer actor =
        corpus.users().stream()
            .filter(u -> u.roles().contains(UserRoles.ADMIN))
            .map(u -> userIds.get(u.key()))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("The corpus has no admin user"));
    // The corpus has no institutions: each user with one shares a single institution.
    Integer institutionId =
        handle
            .attach(InstitutionDAO.class)
            .insertInstitution(
                corpus.institutionName() != null ? corpus.institutionName() : INSTITUTION_NAME,
                "Corpus IT director",
                "corpus-it-director@" + SearchCorpus.EMAIL_DOMAIN,
                null,
                null,
                null,
                null,
                null,
                OrganizationType.NON_PROFIT.getValue(),
                actor);
    corpus.users().stream()
        .filter(UserRow::hasInstitution)
        .forEach(u -> userDAO.updateInstitutionId(userIds.get(u.key()), institutionId));

    Map<String, Integer> dacIds = new HashMap<>();
    for (DacRow dac : corpus.dacs()) {
      Integer id = dacDAO.createDac(dac.name(), null, actor);
      put(dacIds, dac.key(), id, "DAC");
      for (String chair : dac.chairKeys()) {
        Integer userId = require(userIds, chair, "user");
        dacDAO.addDacMember(UserRoles.CHAIRPERSON.getRoleId(), userId, id, actor);
      }
      for (String member : dac.memberKeys()) {
        Integer userId = require(userIds, member, "user");
        dacDAO.addDacMember(UserRoles.MEMBER.getRoleId(), userId, id, actor);
      }
      for (DACAutomationRuleType rule : dac.automationRules()) {
        ruleDAO.auditedInsertDACRuleSetting(id, automationRuleId(handle, rule), actor);
      }
    }

    Map<String, Integer> studyIds = new HashMap<>();
    for (StudyRow study : corpus.studies()) {
      // As for users: a repeated row fails first on the unique study.name.
      requireNew(studyIds, study.key(), "study");
      Integer id =
          studyDAO.insertStudy(
              study.name(),
              study.description(),
              PI_NAME,
              null,
              study.dataTypes(),
              study.publicVisibility(),
              require(userIds, study.creatorKey(), "user"),
              UUID.nameUUIDFromBytes(study.key().getBytes(StandardCharsets.UTF_8)));
      put(studyIds, study.key(), id, "study");
      // Registration stores the list as typed, spaces included, as one JSON property.
      if (!study.custodianEmails().isEmpty()) {
        studyDAO.insertStudyProperty(
            id,
            DatasetRegistrationSchemaV1Builder.dataCustodianEmail,
            PropertyType.Json.toString(),
            GsonUtil.getInstance().toJson(study.custodianEmails()));
      }
      // The branded libraries read the tags of the study's data property (SearchLibraries).
      if (!study.dataTags().isEmpty()) {
        studyDAO.insertStudyProperty(
            id,
            DatasetRegistrationSchemaV1Builder.data,
            PropertyType.Json.toString(),
            GsonUtil.getInstance().toJson(Map.of(DATA_TAGS, study.dataTags())));
      }
    }

    Map<String, Integer> assetRowIds = insertAssets(handle, corpus, studyIds);
    Map<Integer, Integer> datasetIds = insertDatasets(handle, corpus, userIds, dacIds, studyIds);

    // insertDatasetProperties writes create_date as NOW(): the one date that differs per load.
    Integer accessManagementKey = dictionaryKey(handle, ACCESS_MANAGEMENT_KEY);
    Date propertyDate = Date.from(DATASET_DATE);
    List<DatasetProperty> properties = new ArrayList<>();
    corpus.datasets().stream()
        .filter(d -> d.accessManagement() != null)
        .map(
            d ->
                new DatasetProperty(
                    datasetIds.get(d.alias()),
                    accessManagementKey,
                    Dataset.ACCESS_MANAGEMENT_SCHEMA_PROPERTY,
                    d.accessManagement(),
                    PropertyType.String,
                    propertyDate))
        .forEach(properties::add);
    // Registration stores the participant count as a number property under this dictionary key.
    if (corpus.datasets().stream().anyMatch(d -> d.participantCount() != null)) {
      Integer participantKey = dictionaryKey(handle, PARTICIPANT_COUNT_KEY);
      corpus.datasets().stream()
          .filter(d -> d.participantCount() != null)
          .map(
              d ->
                  new DatasetProperty(
                      datasetIds.get(d.alias()),
                      participantKey,
                      PARTICIPANT_COUNT_SCHEMA_PROPERTY,
                      d.participantCount().toString(),
                      PropertyType.Number,
                      propertyDate))
          .forEach(properties::add);
    }
    if (!properties.isEmpty()) {
      handle.attach(DatasetDAO.class).insertDatasetProperties(properties);
    }
    return new LoadedCorpus(
        Map.copyOf(userIds),
        Map.copyOf(dacIds),
        Map.copyOf(studyIds),
        Map.copyOf(assetRowIds),
        Map.copyOf(datasetIds),
        Map.copyOf(insertDars(handle, corpus, userIds, datasetIds, institutionId, actor)),
        institutionId);
  }

  /**
   * Stores the asset lists as registration does: each list of a study as one JSON property, its
   * entries in corpus order, since the planned assets view of the typed search
   * (docs/plans/typed-search-contract.md) keys an entry of a kind without a table by its position.
   * Then StudyAssetRecordSync.syncStudy, the re-sync of stored lists, writes the rows of the kinds
   * with a table and the id of each row into its entry. Registration runs syncRegistration, which
   * also checks workspace access against live rows; a new study has none.
   */
  private static Map<String, Integer> insertAssets(
      Handle handle, SearchCorpus corpus, Map<String, Integer> studyIds) {
    Map<String, Map<AssetKind, List<AssetRow>>> lists = new LinkedHashMap<>();
    Set<String> keys = new HashSet<>();
    for (AssetRow asset : corpus.assets()) {
      if (!keys.add(asset.key())) {
        throw new IllegalArgumentException("Duplicate asset key: " + asset.key());
      }
      require(studyIds, asset.studyKey(), "study");
      if (!isJsonObject(asset.entry())) {
        throw new IllegalArgumentException("Asset %s is not a JSON object".formatted(asset.key()));
      }
      lists
          .computeIfAbsent(asset.studyKey(), k -> new EnumMap<>(AssetKind.class))
          .computeIfAbsent(asset.kind(), k -> new ArrayList<>())
          .add(asset);
    }
    StudyDAO studyDAO = handle.attach(StudyDAO.class);
    StudyAssetRecordSync sync = new StudyAssetRecordSync();
    Map<String, Integer> rowIds = new HashMap<>();
    lists.forEach(
        (studyKey, byKind) -> {
          Integer studyId = studyIds.get(studyKey);
          byKind.forEach(
              (kind, assets) -> {
                JsonArray entries = new JsonArray();
                assets.forEach(a -> entries.add(JsonParser.parseString(a.entry())));
                studyDAO.insertStudyProperty(
                    studyId, kind.propertyKey(), PropertyType.Json.toString(), entries.toString());
              });
          sync.syncStudy(handle, studyId);
          byKind.forEach(
              (kind, assets) -> {
                String field = ROW_ID_FIELDS.get(kind);
                if (field != null) {
                  JsonArray stored = storedList(handle, studyId, kind);
                  for (int i = 0; i < assets.size(); i++) {
                    rowIds.put(
                        assets.get(i).key(), stored.get(i).getAsJsonObject().get(field).getAsInt());
                  }
                }
              });
        });
    return rowIds;
  }

  private static boolean isJsonObject(String text) {
    try {
      return JsonParser.parseString(text).isJsonObject();
    } catch (JsonParseException e) {
      return false;
    }
  }

  /** The list of one kind that a study stores, with the row ids that the sync wrote into it. */
  static JsonArray storedList(Handle handle, Integer studyId, AssetKind kind) {
    return JsonParser.parseString(
            handle
                .createQuery(
                    "SELECT value FROM study_property WHERE study_id = :studyId AND key = :key")
                .bind("studyId", studyId)
                .bind("key", kind.propertyKey())
                .mapTo(String.class)
                .one())
        .getAsJsonArray();
  }

  /**
   * The DARs, after the checks of {@link #requireDarRules}, with the columns and data fields that
   * DataAccessRequestService sets on a draft, a submission and a closeout that the corpus models.
   * The DAO inserts write {@code NOW()}, so the rows are written here with dates {@code days * 24
   * +} {@link #DAR_HOURS} hours before the database's {@code now()}. Each decided original gets its
   * elections and votes from {@link #insertElection}.
   */
  private static Map<String, Integer> insertDars(
      Handle handle,
      SearchCorpus corpus,
      Map<String, Integer> userIds,
      Map<Integer, Integer> datasetIds,
      Integer institutionId,
      Integer actor) {
    Map<String, UserRow> users = new HashMap<>();
    corpus.users().forEach(u -> users.put(u.key(), u));
    Map<String, DacRow> dacs = new HashMap<>();
    corpus.dacs().forEach(d -> dacs.put(d.key(), d));
    Map<Integer, String> dacOfAlias = new HashMap<>();
    corpus.datasets().forEach(d -> dacOfAlias.put(d.alias(), d.dacKey()));
    Map<String, DarRow> byKey = requireDarRules(corpus, users, datasetIds, dacs, dacOfAlias);
    LibraryCardDAO libraryCardDAO = handle.attach(LibraryCardDAO.class);
    corpus.dars().stream()
        .map(DarRow::researcherKey)
        .distinct()
        .forEach(
            key ->
                libraryCardDAO.insertLibraryCard(
                    userIds.get(key), users.get(key).displayName(), users.get(key).email(), actor));
    // The app's DAR counter (CounterService), so a DAR the app submits later gets a new code.
    handle.execute(
        "INSERT INTO counter (name, count) SELECT ?, 0"
            + " WHERE NOT EXISTS (SELECT 1 FROM counter WHERE name = ?)",
        CounterService.DAR_COUNTER,
        CounterService.DAR_COUNTER);
    CounterDAO counterDAO = handle.attach(CounterDAO.class);
    DarCollectionDAO collectionDAO = handle.attach(DarCollectionDAO.class);
    DataAccessRequestDAO darDAO = handle.attach(DataAccessRequestDAO.class);
    Map<String, Integer> darIds = new HashMap<>();
    Map<String, Integer> collectionIds = new HashMap<>();
    // Originals first: a closeout needs the id and collection of its parent.
    List<DarRow> ordered = new ArrayList<>(corpus.dars());
    ordered.sort(Comparator.comparing(d -> d.parentKey() != null));
    for (DarRow dar : ordered) {
      Integer userId = userIds.get(dar.researcherKey());
      String referenceId = referenceId(dar.key());
      boolean closeout = dar.parentKey() != null;
      DarRow original = closeout ? byKey.get(dar.parentKey()) : dar;
      // A closeout copies the data of its parent (DataAccessRequest
      // .populateProgressReportFromJsonString).
      List<Integer> ids = original.datasetAliases().stream().map(datasetIds::get).toList();
      DataAccessRequestData data = new DataAccessRequestData();
      data.setProjectTitle("Corpus project " + original.key());
      Integer collectionId = null;
      if (closeout) {
        collectionId = collectionIds.get(original.key());
        data.setProgressReportSummary("Corpus closeout " + dar.key());
        data.setCloseoutSupplement(
            new CloseoutSupplement(
                List.of(CLOSEOUT_REASON), "", userIds.get(dar.signingOfficialKey())));
      } else if (dar.submittedDaysAgo() != null) {
        collectionId =
            collectionDAO.insertDarCollection(
                "DAR-" + counterDAO.incrementCountByName(CounterService.DAR_COUNTER), userId);
        collectionIds.put(dar.key(), collectionId);
      }
      if (dar.canceled()) {
        data.setStatus("Canceled");
      }
      // A submission records the researcher's institution then (updateSubmissionInstitution).
      Integer recordedInstitution =
          dar.submittedDaysAgo() != null && users.get(dar.researcherKey()).hasInstitution()
              ? institutionId
              : null;
      Integer id =
          handle
              .createUpdate(
                  """
                  INSERT INTO data_access_request
                    (reference_id, collection_id, parent_id, user_id, create_date, update_date,
                     submission_date, data, institution_id, institution_name,
                     institution_snapshot_date)
                  VALUES
                    (:referenceId, :collectionId, :parentId, :userId,
                     now() - make_interval(hours => :hours), now() - make_interval(hours => :hours),
                     CASE WHEN :submitted THEN now() - make_interval(hours => :hours) END,
                     :data::jsonb, :institutionId,
                     (SELECT institution_name FROM institution WHERE institution_id = :institutionId),
                     CASE WHEN :submitted THEN now() - make_interval(hours => :hours) END)
                  """)
              .bind("referenceId", referenceId)
              .bind("collectionId", collectionId)
              .bind("parentId", closeout ? darIds.get(original.key()) : null)
              .bind("userId", userId)
              .bind("hours", hoursAgo(dar.submittedDaysAgo(), DAR_HOURS))
              .bind("submitted", dar.submittedDaysAgo() != null)
              .bind("data", GsonUtil.getInstance().toJson(data))
              .bind("institutionId", recordedInstitution)
              .executeAndReturnGeneratedKeys("id")
              .mapTo(Integer.class)
              .one();
      darIds.put(dar.key(), id);
      darDAO.insertAllDarDatasets(ids.stream().map(i -> new DarDataset(referenceId, i)).toList());
      if (dar.approved() != null) {
        for (Integer alias : dar.datasetAliases()) {
          insertElection(
              handle,
              referenceId,
              datasetIds.get(alias),
              dacs.get(dacOfAlias.get(alias)),
              dar,
              userIds);
        }
      }
    }
    return darIds;
  }

  /**
   * One Closed DataAccess election on a dataset of a decided DAR, an hour after the DAR, with the
   * votes the app opens (DarCollectionServiceDAO.createElectionsForDarByUser, or
   * DarCollectionService.createVotesForAllUsers when a DAC rule opens it): a DAC vote for each
   * chair and member of the dataset's DAC, and a CHAIRPERSON, a FINAL and an AGREEMENT vote for
   * each of its chairs (no corpus DAR requires manual review). As after
   * VoteServiceDAO.updateVotesWithValue, the first chair's FINAL vote carries the decision; the
   * other votes were never cast.
   */
  private static void insertElection(
      Handle handle,
      String referenceId,
      Integer datasetId,
      DacRow dac,
      DarRow dar,
      Map<String, Integer> userIds) {
    int hours = hoursAgo(dar.submittedDaysAgo(), DAR_HOURS - 1);
    Integer electionId =
        handle
            .createUpdate(
                """
                INSERT INTO election (election_type, status, create_date, reference_id, dataset_id)
                VALUES (:type, :status, now() - make_interval(hours => :hours), :referenceId,
                  :datasetId)
                """)
            .bind("type", ElectionType.DATA_ACCESS.getValue())
            .bind("status", ElectionStatus.CLOSED.getValue())
            .bind("hours", hours)
            .bind("referenceId", referenceId)
            .bind("datasetId", datasetId)
            .executeAndReturnGeneratedKeys("election_id")
            .mapTo(Integer.class)
            .one();
    String decider = dac.chairKeys().iterator().next();
    PreparedBatch votes =
        handle.prepareBatch(
            """
            INSERT INTO vote (user_id, election_id, type, vote, create_date, update_date,
              reminder_sent)
            VALUES (:userId, :electionId, :type, :vote, now() - make_interval(hours => :hours),
              CASE WHEN CAST(:vote AS boolean) IS NOT NULL THEN now() - make_interval(hours => :hours) END, false)
            """);
    Set<String> voters = new LinkedHashSet<>(dac.chairKeys());
    voters.addAll(dac.memberKeys());
    for (String voter : voters) {
      List<VoteType> types =
          dac.chairKeys().contains(voter)
              ? List.of(VoteType.DAC, VoteType.CHAIRPERSON, VoteType.FINAL, VoteType.AGREEMENT)
              : List.of(VoteType.DAC);
      for (VoteType type : types) {
        votes
            .bind("userId", userIds.get(voter))
            .bind("electionId", electionId)
            .bind("type", type.getValue())
            .bindByType(
                "vote",
                type == VoteType.FINAL && voter.equals(decider) ? dar.approved() : null,
                Boolean.class)
            .bind("hours", hours)
            .add();
      }
    }
    votes.execute();
  }

  /**
   * The rules of {@link DarRow}, checked before any DAR is written. Each DAR is by a researcher and
   * submitted, if at all, in the past. An original names one dataset or more and no signing
   * official; a draft is neither canceled nor decided, a canceled DAR is not decided, and each
   * dataset of a decided DAR is in a DAC with a chair to cast the FINAL vote. A closeout names the
   * datasets of its parent, is by the researcher of a submitted, uncanceled original, the only
   * closeout of that collection, newer than its parent, uncanceled and without elections, and names
   * a signing official at the researcher's institution
   * (DataAccessRequestService.validateCloseoutSigningOfficial).
   */
  private static Map<String, DarRow> requireDarRules(
      SearchCorpus corpus,
      Map<String, UserRow> users,
      Map<Integer, Integer> datasetIds,
      Map<String, DacRow> dacs,
      Map<Integer, String> dacOfAlias) {
    Map<String, DarRow> byKey = new HashMap<>();
    for (DarRow dar : corpus.dars()) {
      if (byKey.put(dar.key(), dar) != null) {
        throw new IllegalArgumentException("Duplicate DAR key: " + dar.key());
      }
      require(users, dar.researcherKey(), "user");
      dar.datasetAliases().forEach(a -> require(datasetIds, a, "dataset alias"));
    }
    Set<String> closedOut = new HashSet<>();
    for (DarRow dar : corpus.dars()) {
      rule(
          users.get(dar.researcherKey()).roles().contains(UserRoles.RESEARCHER),
          dar,
          "is not by a researcher");
      rule(
          dar.submittedDaysAgo() == null || dar.submittedDaysAgo() >= 0,
          dar,
          "is submitted in the future");
      if (dar.parentKey() == null) {
        rule(!dar.datasetAliases().isEmpty(), dar, "names no dataset");
        rule(
            dar.submittedDaysAgo() != null || (!dar.canceled() && dar.approved() == null),
            dar,
            "is a draft but canceled or decided");
        rule(!dar.canceled() || dar.approved() == null, dar, "is canceled but decided");
        rule(
            dar.approved() == null
                || dar.datasetAliases().stream()
                    .map(a -> dacs.get(dacOfAlias.get(a)))
                    .allMatch(d -> d != null && !d.chairKeys().isEmpty()),
            dar,
            "is decided on a dataset whose DAC has no chair");
        rule(
            dar.signingOfficialKey() == null,
            dar,
            "is not a closeout but names a signing official");
        continue;
      }
      DarRow parent = require(byKey, dar.parentKey(), "DAR");
      UserRow official = require(users, dar.signingOfficialKey(), "user");
      rule(parent.parentKey() == null, dar, "closes out a closeout");
      rule(
          parent.submittedDaysAgo() != null && !parent.canceled(),
          dar,
          "closes out a draft or a canceled DAR");
      // DataAccessRequestService.expandCloseoutToCollectionDatasets: one original per collection.
      rule(
          Set.copyOf(dar.datasetAliases()).equals(Set.copyOf(parent.datasetAliases())),
          dar,
          "does not name each dataset of its collection");
      rule(closedOut.add(parent.key()), dar, "is a second closeout of its collection");
      rule(
          dar.researcherKey().equals(parent.researcherKey()),
          dar,
          "is not by the researcher of its parent");
      rule(
          dar.submittedDaysAgo() != null && dar.submittedDaysAgo() < parent.submittedDaysAgo(),
          dar,
          "is not newer than its parent");
      rule(!dar.canceled() && dar.approved() == null, dar, "is canceled or decided");
      rule(
          official.roles().contains(UserRoles.SIGNINGOFFICIAL)
              && official.hasInstitution()
              && users.get(dar.researcherKey()).hasInstitution(),
          dar,
          "names no signing official at the researcher's institution");
    }
    return byKey;
  }

  private static void rule(boolean holds, DarRow dar, String broken) {
    if (!holds) {
      throw new IllegalArgumentException("DAR %s %s".formatted(dar.key(), broken));
    }
  }

  /** {@code days * 24 + hours}, or {@code hours} for a draft. */
  private static int hoursAgo(Integer days, int hours) {
    return (days == null ? 0 : days * 24) + hours;
  }

  /** The reference id of a DAR, the same for each load. */
  static String referenceId(String darKey) {
    return UUID.nameUUIDFromBytes(darKey.getBytes(StandardCharsets.UTF_8)).toString();
  }

  /**
   * One batch insert. No DAO method fits: {@code insertDataset} takes no alias (the column default
   * draws from {@code dataset_alias_seq}), and the DAO updates for study, approval and the two
   * dates write {@code NOW()} and cost one round trip each per dataset.
   */
  private static Map<Integer, Integer> insertDatasets(
      Handle handle,
      SearchCorpus corpus,
      Map<String, Integer> userIds,
      Map<String, Integer> dacIds,
      Map<String, Integer> studyIds) {
    Set<Integer> indexed = corpus.aliasesWithIndexedDate();
    Set<Integer> confirmed = corpus.aliasesWithIndexConfirmedDate();
    PreparedBatch batch =
        handle.prepareBatch(
            """
            INSERT INTO dataset
              (alias, name, study_id, dac_id, create_user_id, update_user_id, create_date,
               update_date, data_use, dac_approval, dac_approval_date, indexed_date,
               index_confirmed_date)
            VALUES
              (:alias, :name, :studyId, :dacId, :creatorId, :creatorId, :date, :date, :dataUse,
               :dacApproval, :dacApprovalDate, :indexedDate, :indexConfirmedDate)
            """);
    Set<Integer> aliases = new HashSet<>();
    for (DatasetRow dataset : corpus.datasets()) {
      if (!aliases.add(dataset.alias())) {
        throw new IllegalArgumentException("Duplicate dataset alias: " + dataset.alias());
      }
      batch
          .bind("alias", dataset.alias())
          .bind("name", dataset.name())
          .bind("studyId", optional(studyIds, dataset.studyKey(), "study"))
          .bind("dacId", optional(dacIds, dataset.dacKey(), "DAC"))
          .bind("creatorId", require(userIds, dataset.creatorKey(), "user"))
          .bind("date", DATASET_DATE)
          .bind("dataUse", dataset.dataUse() != null ? dataset.dataUse() : DATA_USE)
          .bind("dacApproval", dataset.dacApproval())
          .bind("dacApprovalDate", dataset.dacApproval() == null ? null : DATASET_DATE)
          .bind("indexedDate", indexed.contains(dataset.alias()) ? INDEXED_DATE : null)
          .bind(
              "indexConfirmedDate",
              confirmed.contains(dataset.alias()) ? INDEX_CONFIRMED_DATE : null)
          .add();
    }
    Map<Integer, Integer> datasetIds = new HashMap<>();
    if (!aliases.isEmpty()) {
      batch
          .executePreparedBatch("alias", "dataset_id")
          .map((rs, ctx) -> Map.entry(rs.getInt("alias"), rs.getInt("dataset_id")))
          .forEach(e -> datasetIds.put(e.getKey(), e.getValue()));
    }
    return datasetIds;
  }

  /** The id of a DAC automation rule, which a migration writes ({@code dac_automation_rules}). */
  private static Integer automationRuleId(Handle handle, DACAutomationRuleType rule) {
    return handle
        .createQuery("SELECT id FROM dac_automation_rules WHERE rule::text = :rule")
        .bind("rule", rule.name())
        .mapTo(Integer.class)
        .one();
  }

  /**
   * The id of a dictionary key, added as registration adds a missing key. The dictionary survives
   * the truncate between tests, so the insert runs only when absent.
   */
  private static Integer dictionaryKey(Handle handle, String key) {
    handle
        .createUpdate(
            """
            INSERT INTO dictionary (key, required)
            SELECT :key, FALSE
            WHERE NOT EXISTS (SELECT 1 FROM dictionary WHERE LOWER(key) = LOWER(:key))
            """)
        .bind("key", key)
        .execute();
    return handle
        .createQuery("SELECT MIN(key_id) FROM dictionary WHERE LOWER(key) = LOWER(:key)")
        .bind("key", key)
        .mapTo(Integer.class)
        .one();
  }

  private static <K> void put(Map<K, Integer> ids, K key, Integer id, String kind) {
    requireNew(ids, key, kind);
    ids.put(key, id);
  }

  private static <K> void requireNew(Map<K, Integer> ids, K key, String kind) {
    if (ids.containsKey(key)) {
      throw new IllegalArgumentException("Duplicate %s key: %s".formatted(kind, key));
    }
  }

  private static <K, V> V require(Map<K, V> ids, K key, String kind) {
    V id = ids.get(key);
    if (id == null) {
      throw new IllegalArgumentException("Unknown %s key: %s".formatted(kind, key));
    }
    return id;
  }

  private static Integer optional(Map<String, Integer> ids, String key, String kind) {
    return key == null ? null : require(ids, key, kind);
  }
}
