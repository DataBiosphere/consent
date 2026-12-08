package org.broadinstitute.consent.http.searchcorpus;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.UserRoleDAO;
import org.broadinstitute.consent.http.enumeration.OrganizationType;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.PreparedBatch;

/**
 * Writes a {@link SearchCorpus} to the PostgreSQL rows that the search reads. It writes no
 * Elasticsearch document and no {@code dataset_search_document} row; a caller compares with {@link
 * SearchCorpus#aliasesWithDocument()} instead.
 *
 * <p>This loader writes the users, their roles, one institution, the DACs, the studies with their
 * custodian emails, and the datasets with their access management property and publication dates.
 * Each dataset date that the search reads is a fixed value, so two loads give equal dataset rows
 * apart from the ids.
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

  private static final Set<UserRoles> DAC_ROLES = Set.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER);

  /** The database ids of a loaded corpus, by corpus key and by dataset alias. */
  public record LoadedCorpus(
      Map<String, Integer> userIds,
      Map<String, Integer> dacIds,
      Map<String, Integer> studyIds,
      Map<Integer, Integer> datasetIds,
      Integer institutionId) {}

  private SearchCorpusLoader() {}

  /**
   * Loads the corpus in one transaction, so a corpus that fails a check leaves no row.
   *
   * @param handle a handle with no open transaction: Jdbi would join one, and a failed load could
   *     then not roll back its own rows
   * @throws IllegalArgumentException on an unknown or duplicate key or dataset alias, on a user
   *     whose Chairperson or Member role does not match the DACs that name the user, or without an
   *     admin user
   * @throws IllegalStateException if the handle has an open transaction
   */
  public static LoadedCorpus load(Handle handle, SearchCorpus corpus) {
    if (handle.isInTransaction()) {
      throw new IllegalStateException("Load the corpus on a handle with no open transaction");
    }
    return handle.inTransaction(h -> loadRows(h, corpus));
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
                INSTITUTION_NAME,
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
              List.of(),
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
    }

    Map<Integer, Integer> datasetIds = insertDatasets(handle, corpus, userIds, dacIds, studyIds);

    // insertDatasetProperties writes create_date as NOW(): the one date that differs per load.
    Integer accessManagementKey = accessManagementKey(handle);
    Date propertyDate = Date.from(DATASET_DATE);
    List<DatasetProperty> properties =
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
            .toList();
    if (!properties.isEmpty()) {
      handle.attach(DatasetDAO.class).insertDatasetProperties(properties);
    }
    return new LoadedCorpus(
        Map.copyOf(userIds),
        Map.copyOf(dacIds),
        Map.copyOf(studyIds),
        Map.copyOf(datasetIds),
        institutionId);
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
          .bind("dataUse", DATA_USE)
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

  /**
   * The dictionary key of the access management property, added as registration adds a missing key.
   * The dictionary survives the truncate between tests, so the insert runs only when absent.
   */
  private static Integer accessManagementKey(Handle handle) {
    handle
        .createUpdate(
            """
            INSERT INTO dictionary (key, required)
            SELECT :key, FALSE
            WHERE NOT EXISTS (SELECT 1 FROM dictionary WHERE LOWER(key) = LOWER(:key))
            """)
        .bind("key", ACCESS_MANAGEMENT_KEY)
        .execute();
    return handle
        .createQuery("SELECT MIN(key_id) FROM dictionary WHERE LOWER(key) = LOWER(:key)")
        .bind("key", ACCESS_MANAGEMENT_KEY)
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

  private static <K> Integer require(Map<K, Integer> ids, K key, String kind) {
    Integer id = ids.get(key);
    if (id == null) {
      throw new IllegalArgumentException("Unknown %s key: %s".formatted(kind, key));
    }
    return id;
  }

  private static Integer optional(Map<String, Integer> ids, String key, String kind) {
    return key == null ? null : require(ids, key, kind);
  }
}
