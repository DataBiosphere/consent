package org.broadinstitute.consent.http.searchcorpus;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;

/**
 * The core of the search corpus: one row for each case that the parity tests need (design section
 * 9.4), written out by hand so that no case depends on chance. This part holds the users and the
 * DACs. It is small enough for the tests of a pull request. Nothing here is random, so two calls
 * give equal corpora.
 */
public final class SearchCorpusCore {

  /** The roles whose combinations the core covers: the roles that the search rules name. */
  public static final List<UserRoles> ROLES =
      List.of(
          UserRoles.ADMIN,
          UserRoles.RESEARCHER,
          UserRoles.SIGNINGOFFICIAL,
          UserRoles.DATASUBMITTER,
          UserRoles.CHAIRPERSON,
          UserRoles.MEMBER);

  public static final String DAC_A = "dac-a";
  public static final String DAC_B = "dac-b";
  public static final String DAC_WITHOUT_DATASETS = "dac-without-datasets";

  /** A Member whose only DAC reviews no dataset. */
  public static final String MEMBER_OF_DAC_WITHOUT_DATASETS = "member-of-dac-without-datasets";

  public static final String NO_INSTITUTION = "researcher-without-institution";

  private SearchCorpusCore() {}

  public static SearchCorpus build() {
    List<UserRow> users = new ArrayList<>();
    Set<String> chairsOfA = new LinkedHashSet<>();
    Set<String> membersOfB = new LinkedHashSet<>();
    // One user for each subset of ROLES, the empty subset included. A Chairperson chairs DAC A and
    // a Member is a member of DAC B, so a user with both roles has them in two DACs.
    for (int mask = 0; mask < 1 << ROLES.size(); mask++) {
      Set<UserRoles> roles = EnumSet.noneOf(UserRoles.class);
      for (int bit = 0; bit < ROLES.size(); bit++) {
        if ((mask & 1 << bit) != 0) {
          roles.add(ROLES.get(bit));
        }
      }
      String key = roleUserKey(roles);
      users.add(user(key, roles, true));
      if (roles.contains(UserRoles.CHAIRPERSON)) {
        chairsOfA.add(key);
      }
      if (roles.contains(UserRoles.MEMBER)) {
        membersOfB.add(key);
      }
    }
    users.add(user(MEMBER_OF_DAC_WITHOUT_DATASETS, Set.of(UserRoles.MEMBER), true));
    users.add(user(NO_INSTITUTION, Set.of(UserRoles.RESEARCHER), false));

    List<DacRow> dacs =
        List.of(
            new DacRow(DAC_A, "Corpus DAC A", chairsOfA, Set.of()),
            new DacRow(DAC_B, "Corpus DAC B", Set.of(), membersOfB),
            new DacRow(
                DAC_WITHOUT_DATASETS,
                "Corpus DAC without datasets",
                Set.of(),
                Set.of(MEMBER_OF_DAC_WITHOUT_DATASETS)));

    return new SearchCorpus(List.copyOf(users), dacs);
  }

  /** The key of the core user with exactly these roles of {@link #ROLES}. */
  public static String roleUserKey(Set<UserRoles> roles) {
    if (roles.isEmpty()) {
      return "roles-none";
    }
    StringBuilder key = new StringBuilder("roles");
    ROLES.stream().filter(roles::contains).forEach(r -> key.append('-').append(r.name()));
    return key.toString().toLowerCase(Locale.ROOT);
  }

  private static UserRow user(String key, Set<UserRoles> roles, boolean hasInstitution) {
    String email = "corpus-%s@%s".formatted(key, SearchCorpus.EMAIL_DOMAIN);
    return new UserRow(key, email, "Corpus " + key, Set.copyOf(roles), hasInstitution);
  }
}
