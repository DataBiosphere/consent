package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader.LoadedCorpus;
import org.junit.jupiter.api.Test;

/** Reads the loaded rows back by natural key (email, DAC name) with SQL. */
class SearchCorpusLoaderTest extends DAOTestHelper {

  private static final SearchCorpus CORPUS = SearchCorpusCore.build();

  private static LoadedCorpus load(SearchCorpus corpus) {
    return jdbi.withHandle(h -> SearchCorpusLoader.load(h, corpus));
  }

  /** Each row as its columns joined with {@code |}; SQL null reads as {@code null}. */
  private static List<String> rows(String sql) {
    return jdbi.withHandle(
        h ->
            h.createQuery(sql)
                .map(
                    (rs, ctx) -> {
                      List<String> cells = new ArrayList<>();
                      for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        cells.add(rs.getString(i));
                      }
                      return String.join("|", cells);
                    })
                .list());
  }

  private static int count(String table) {
    return Integer.parseInt(rows("SELECT count(*) FROM " + table).getFirst());
  }

  @Test
  void writesOneRowPerCorpusRow() {
    load(CORPUS);

    long plainRoles =
        CORPUS.users().stream()
            .flatMap(u -> u.roles().stream())
            .filter(r -> r != UserRoles.CHAIRPERSON && r != UserRoles.MEMBER)
            .count();
    long dacRoles =
        CORPUS.dacs().stream().mapToLong(d -> d.chairKeys().size() + d.memberKeys().size()).sum();
    assertEquals(CORPUS.users().size(), count("users"));
    assertEquals(plainRoles + dacRoles, count("user_role"));
    assertEquals(1, count("institution"));
    assertEquals(CORPUS.dacs().size(), count("dac"));
    assertEquals(0, count("dataset_search_document"));
  }

  @Test
  void returnsTheIdOfEachKey() {
    LoadedCorpus loaded = load(CORPUS);

    assertEquals(
        rowsOf(keys(CORPUS.users(), UserRow::key, UserRow::email), loaded.userIds()),
        Set.copyOf(rows("SELECT email, user_id FROM users")));
    assertEquals(
        rowsOf(keys(CORPUS.dacs(), DacRow::key, DacRow::name), loaded.dacIds()),
        Set.copyOf(rows("SELECT name, dac_id FROM dac")));
  }

  @Test
  void givesEachUserTheirRoles() {
    load(CORPUS);

    // Each role as (email, role, DAC name), so a double insert or a wrong DAC both show.
    Map<String, String> emails = keys(CORPUS.users(), UserRow::key, UserRow::email);
    Set<String> expected = new HashSet<>();
    for (UserRow user : CORPUS.users()) {
      user.roles().stream()
          .filter(r -> r != UserRoles.CHAIRPERSON && r != UserRoles.MEMBER)
          .forEach(r -> expected.add(user.email() + "|" + r.getRoleName() + "|null"));
    }
    for (DacRow dac : CORPUS.dacs()) {
      String chair = "|" + UserRoles.CHAIRPERSON.getRoleName() + "|" + dac.name();
      String member = "|" + UserRoles.MEMBER.getRoleName() + "|" + dac.name();
      dac.chairKeys().forEach(k -> expected.add(emails.get(k) + chair));
      dac.memberKeys().forEach(k -> expected.add(emails.get(k) + member));
    }
    List<String> actual =
        rows(
            """
            SELECT u.email, r.name, d.name FROM user_role ur
            JOIN users u ON u.user_id = ur.user_id
            JOIN roles r ON r.role_id = ur.role_id
            LEFT JOIN dac d ON d.dac_id = ur.dac_id
            """);
    assertEquals(expected.size(), actual.size());
    assertEquals(expected, Set.copyOf(actual));

    // A user has Chairperson or Member in some DAC exactly when the user row declares the role.
    for (UserRow user : CORPUS.users()) {
      for (UserRoles dacRole : List.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER)) {
        String prefix = user.email() + "|" + dacRole.getRoleName() + "|";
        boolean inDac = actual.stream().anyMatch(r -> r.startsWith(prefix));
        assertEquals(user.roles().contains(dacRole), inDac, user.key() + " " + dacRole);
      }
    }
  }

  @Test
  void givesAnInstitutionToEachUserButOne() {
    LoadedCorpus loaded = load(CORPUS);

    String noInstitution =
        keys(CORPUS.users(), UserRow::key, UserRow::email).get(SearchCorpusCore.NO_INSTITUTION);
    assertEquals(
        List.of(noInstitution), rows("SELECT email FROM users WHERE institution_id IS NULL"));
    assertEquals(
        List.of(loaded.institutionId() + "|" + SearchCorpusLoader.INSTITUTION_NAME),
        rows(
            """
            SELECT DISTINCT i.institution_id, i.institution_name FROM users u
            JOIN institution i ON i.institution_id = u.institution_id
            """));
  }

  @Test
  void rejectsAnUnknownUserKeyAndLeavesNoRow() {
    for (DacRow broken :
        List.of(
            new DacRow("dac-x", "Corpus DAC X", Set.of("no-such-chair"), Set.of()),
            new DacRow("dac-x", "Corpus DAC X", Set.of(), Set.of("no-such-member")))) {
      List<DacRow> dacs = new ArrayList<>(CORPUS.dacs());
      dacs.add(broken);
      SearchCorpus corpus =
          new SearchCorpus(CORPUS.users(), dacs, CORPUS.studies(), CORPUS.datasets());
      IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
      assertTrue(e.getMessage().contains("Unknown user key: no-such-"), e.getMessage());
      assertEquals(0, count("users"));
      assertEquals(0, count("dac"));
    }
  }

  @Test
  void rejectsADuplicateKey() {
    List<DacRow> dacs = new ArrayList<>(CORPUS.dacs());
    dacs.add(new DacRow(SearchCorpusCore.DAC_A, "Another DAC A", Set.of(), Set.of()));
    SearchCorpus corpus =
        new SearchCorpus(CORPUS.users(), dacs, CORPUS.studies(), CORPUS.datasets());
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
    assertEquals("Duplicate DAC key: " + SearchCorpusCore.DAC_A, e.getMessage());
    assertEquals(0, count("users"));
  }

  /** A repeated user row has a repeated email too: the key check must come before the insert. */
  @Test
  void rejectsARepeatedUserRow() {
    List<UserRow> users = new ArrayList<>(CORPUS.users());
    UserRow first = users.getFirst();
    users.add(first);
    SearchCorpus corpus =
        new SearchCorpus(users, CORPUS.dacs(), CORPUS.studies(), CORPUS.datasets());
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
    assertEquals("Duplicate user key: " + first.key(), e.getMessage());
    assertEquals(0, count("users"));
  }

  @Test
  void rejectsADacRoleThatNoDacGivesOrADacThatNamesAUserWithoutTheRole() {
    String researcher = SearchCorpusCore.roleUserKey(Set.of(UserRoles.RESEARCHER));
    List<UserRow> users = new ArrayList<>(CORPUS.users());
    users.add(
        new UserRow(
            "member-of-no-dac",
            "corpus-member-of-no-dac@" + SearchCorpus.EMAIL_DOMAIN,
            "Corpus member of no DAC",
            Set.of(UserRoles.MEMBER),
            true));
    List<DacRow> dacs = new ArrayList<>(CORPUS.dacs());
    dacs.add(new DacRow("dac-x", "Corpus DAC X", Set.of(researcher), Set.of()));
    for (SearchCorpus corpus :
        List.of(
            new SearchCorpus(users, CORPUS.dacs(), CORPUS.studies(), CORPUS.datasets()),
            new SearchCorpus(CORPUS.users(), dacs, CORPUS.studies(), CORPUS.datasets()))) {
      IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
      assertTrue(e.getMessage().contains("do not match the DACs"), e.getMessage());
      assertEquals(0, count("users"));
    }
  }

  @Test
  void rejectsAHandleWithAnOpenTransaction() {
    assertThrows(
        IllegalStateException.class,
        () -> jdbi.useTransaction(h -> SearchCorpusLoader.load(h, CORPUS)));
    assertEquals(0, count("users"));
  }

  private static <T> Map<String, String> keys(
      List<T> rows, Function<T, String> key, Function<T, String> value) {
    return rows.stream().collect(Collectors.toMap(key, value));
  }

  /** Each key's natural name with its id, after checking that both maps hold the same keys. */
  private static Set<String> rowsOf(Map<String, String> names, Map<String, Integer> ids) {
    assertEquals(names.keySet(), ids.keySet());
    return names.keySet().stream()
        .map(k -> names.get(k) + "|" + Objects.requireNonNull(ids.get(k)))
        .collect(Collectors.toSet());
  }
}
