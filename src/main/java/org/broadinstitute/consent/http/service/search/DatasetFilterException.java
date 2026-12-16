package org.broadinstitute.consent.http.service.search;

/**
 * A filter on a dataset key that breaks a rule of the typed search contract, section 4. The message
 * goes back to the caller as the body of a 400, so it names the key and the rule, never a value.
 */
public class DatasetFilterException extends RuntimeException {

  private DatasetFilterException(String message) {
    super(message);
  }

  static DatasetFilterException emptyValues(SearchKey key) {
    return new DatasetFilterException("Empty filter values: " + key.key());
  }

  static DatasetFilterException invalidText(SearchKey key) {
    return new DatasetFilterException("Invalid filter value: " + key.key());
  }

  static DatasetFilterException wrongValueType(SearchKey key) {
    return new DatasetFilterException("Wrong filter value type: " + key.key());
  }

  static DatasetFilterException rangeOnly(SearchKey key) {
    return new DatasetFilterException("Filter key takes a range: " + key.key());
  }

  static DatasetFilterException noRange(SearchKey key) {
    return new DatasetFilterException("Filter key takes no range: " + key.key());
  }

  static DatasetFilterException invalidBound(SearchKey key) {
    return new DatasetFilterException("Filter range bound not valid: " + key.key());
  }

  static DatasetFilterException emptyRange(SearchKey key) {
    return new DatasetFilterException("Range has no bound: " + key.key());
  }

  static DatasetFilterException invertedRange(SearchKey key) {
    return new DatasetFilterException("Range gte is greater than lte: " + key.key());
  }
}
