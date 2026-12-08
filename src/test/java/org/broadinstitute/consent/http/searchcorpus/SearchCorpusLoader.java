package org.broadinstitute.consent.http.searchcorpus;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.UserRoleDAO;
import org.broadinstitute.consent.http.enumeration.OrganizationType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.jdbi.v3.core.Handle;

/**
 * Writes a {@link SearchCorpus} to the PostgreSQL rows that the search reads. It writes no
 * Elasticsearch document and no {@code dataset_search_document} row; a caller compares with {@link
 * SearchCorpus#aliasesWithDocument()} instead.
 *
 * <p>This loader writes the users, their roles, one institution and the DACs. It does not yet write
 * the studies and datasets of the corpus.
 */
public final class SearchCorpusLoader {

  public static final String INSTITUTION_NAME = "Corpus institution";

  private static final Set<UserRoles> DAC_ROLES = Set.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER);

  /** The database ids of a loaded corpus, by corpus key. */
  public record LoadedCorpus(
      Map<String, Integer> userIds, Map<String, Integer> dacIds, Integer institutionId) {}

  private SearchCorpusLoader() {}

  /**
   * Loads the users, roles, institution and DACs of the corpus in one transaction, so a corpus that
   * fails a check leaves no row. It does not yet write the studies and datasets.
   *
   * @param handle a handle with no open transaction: Jdbi would join one, and a failed load could
   *     then not roll back its own rows
   * @throws IllegalArgumentException on an unknown or duplicate key, on a user whose Chairperson or
   *     Member role does not match the DACs that name the user, or without an admin user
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
    return new LoadedCorpus(Map.copyOf(userIds), Map.copyOf(dacIds), institutionId);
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
}
