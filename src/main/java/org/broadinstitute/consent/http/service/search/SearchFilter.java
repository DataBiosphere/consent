package org.broadinstitute.consent.http.service.search;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One filter of a typed search request (typed search contract, section 4). The key permits the
 * filter, and the values have the type of the key. A range has one end or both, never neither.
 */
public sealed interface SearchFilter {

  SearchKey key();

  /** Text values: a row matches one of them, by the match of the key. */
  record Text(SearchKey key, List<String> values) implements SearchFilter {
    public Text {
      values = List.copyOf(values);
    }
  }

  record Flags(SearchKey key, List<Boolean> values) implements SearchFilter {
    public Flags {
      values = List.copyOf(values);
    }
  }

  /** A range of numbers. A null end is open. */
  record NumberRange(SearchKey key, BigDecimal gte, BigDecimal lte) implements SearchFilter {}

  /** A range of dates. A null end is open. */
  record DateRange(SearchKey key, LocalDate gte, LocalDate lte) implements SearchFilter {}
}
