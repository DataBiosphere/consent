package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.junit.jupiter.api.Test;

/** The core holds the user and DAC cases of design section 9.4, and is the same in each run. */
class SearchCorpusCoreTest {

  private final SearchCorpus core = SearchCorpusCore.build();
  private final Map<String, UserRow> users = byKey(core.users(), UserRow::key);
  private final Map<String, DacRow> dacs = byKey(core.dacs(), DacRow::key);

  @Test
  void twoBuildsAreEqual() {
    assertEquals(core, SearchCorpusCore.build());
  }

  @Test
  void keysAndEmailsAreUnique() {
    assertEquals(core.users().size(), users.size());
    assertEquals(core.dacs().size(), dacs.size());
    assertEquals(core.users().size(), core.users().stream().map(UserRow::email).distinct().count());
  }

  @Test
  void eachEmailIsSynthetic() {
    core.users().forEach(u -> assertTrue(u.email().endsWith("@corpus.invalid"), u.email()));
  }

  @Test
  void eachCombinationOfRolesHasOneUser() {
    List<Set<UserRoles>> combinations =
        core.users().stream()
            .filter(u -> u.key().startsWith("roles-"))
            .map(UserRow::roles)
            .toList();

    assertEquals(1 << SearchCorpusCore.ROLES.size(), combinations.size());
    assertEquals(combinations.size(), Set.copyOf(combinations).size());
    for (Set<UserRoles> roles : combinations) {
      assertEquals(roles, users.get(SearchCorpusCore.roleUserKey(roles)).roles());
    }
  }

  /** The DAC roles of a user and the DACs that name the user agree. */
  @Test
  void dacRolesMatchTheDacs() {
    Set<String> chairs = dacKeys(DacRow::chairKeys);
    Set<String> members = dacKeys(DacRow::memberKeys);

    assertTrue(users.keySet().containsAll(chairs));
    assertTrue(users.keySet().containsAll(members));
    for (UserRow user : core.users()) {
      assertEquals(user.roles().contains(UserRoles.CHAIRPERSON), chairs.contains(user.key()));
      assertEquals(user.roles().contains(UserRoles.MEMBER), members.contains(user.key()));
    }
  }

  /** A user with both DAC roles has them in two DACs, and one Member has a DAC of their own. */
  @Test
  void dacMembershipCases() {
    assertTrue(dacs.get(SearchCorpusCore.DAC_A).memberKeys().isEmpty());
    assertTrue(dacs.get(SearchCorpusCore.DAC_B).chairKeys().isEmpty());
    assertEquals(
        Set.of(SearchCorpusCore.MEMBER_OF_DAC_WITHOUT_DATASETS),
        dacs.get(SearchCorpusCore.DAC_WITHOUT_DATASETS).memberKeys());
    assertFalse(
        dacs.get(SearchCorpusCore.DAC_B)
            .memberKeys()
            .contains(SearchCorpusCore.MEMBER_OF_DAC_WITHOUT_DATASETS));
  }

  @Test
  void oneResearcherHasNoInstitution() {
    List<UserRow> without = core.users().stream().filter(u -> !u.hasInstitution()).toList();

    assertEquals(List.of(users.get(SearchCorpusCore.NO_INSTITUTION)), without);
    assertEquals(Set.of(UserRoles.RESEARCHER), without.getFirst().roles());
  }

  private Set<String> dacKeys(Function<DacRow, Set<String>> keys) {
    return core.dacs().stream().flatMap(d -> keys.apply(d).stream()).collect(Collectors.toSet());
  }

  private static <T, K> Map<K, T> byKey(List<T> rows, Function<T, K> key) {
    return rows.stream().collect(Collectors.toMap(key, Function.identity(), (a, b) -> a));
  }
}
