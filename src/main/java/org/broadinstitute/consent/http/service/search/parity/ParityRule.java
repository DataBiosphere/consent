package org.broadinstitute.consent.http.service.search.parity;

import java.util.Locale;

/**
 * The rule that explains a known difference between a typed search and the ES request it replaces.
 */
public enum ParityRule {
  NON_PUBLIC_GRANT,
  CUSTODIAN_OWNER,
  REFUSED_404,
  ES_HIT_CAP,
  ES_BUCKET_CAP,
  ES_CARDINALITY,
  FACET_VALUE_CAP,
  CASE_SORT,
  EMPTY_SORT_KEY,
  NAMELESS_STUDY,
  ES_IGNORES_SORT,
  LABEL_SORT,
  PAGE_SORT,
  WHOLE_VALUE_FILTER,
  PARTIAL_ASSET_FILTER,
  BIOSPECIMEN_RANGE;

  /** The kebab-case name of the rule, as the search pair catalog writes it. */
  public String ruleName() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /** The rule with a kebab-case name; throws {@link IllegalArgumentException} for any other. */
  public static ParityRule fromName(String name) {
    for (ParityRule rule : values()) {
      if (rule.ruleName().equals(name)) {
        return rule;
      }
    }
    throw new IllegalArgumentException("Unknown parity rule: " + name);
  }
}
