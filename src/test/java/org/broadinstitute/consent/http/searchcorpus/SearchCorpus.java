package org.broadinstitute.consent.http.searchcorpus;

import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;

/**
 * Synthetic data for the search parity tests (DT-4509; design section 9.4 of
 * docs/plans/elasticsearch-to-postgresql-plan.md). The corpus is plain data: it holds no database
 * ids, and its rows name each other by key, so the same corpus loads into any empty database.
 */
public record SearchCorpus(List<UserRow> users, List<DacRow> dacs) {

  /** The email domain of each corpus user. No message can reach a {@code .invalid} address. */
  public static final String EMAIL_DOMAIN = "corpus.invalid";

  /**
   * @param roles the roles of the user. A user has {@code CHAIRPERSON} or {@code MEMBER} only
   *     through a {@link DacRow} that names the user.
   * @param hasInstitution false for a user without an institution
   */
  public record UserRow(
      String key, String email, String displayName, Set<UserRoles> roles, boolean hasInstitution) {}

  public record DacRow(String key, String name, Set<String> chairKeys, Set<String> memberKeys) {}
}
