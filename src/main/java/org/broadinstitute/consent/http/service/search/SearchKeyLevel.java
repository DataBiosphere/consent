package org.broadinstitute.consent.http.service.search;

/**
 * What one operation on a key reads in a result. Two filters at the level of one dataset or one
 * asset row must match the same dataset or the same asset. This decides what a match, a bucket, or
 * an order can show, so the registry states it and a query does not select it.
 */
public enum SearchKeyLevel {
  /** One dataset. In a result of studies or assets, a dataset of the study. */
  DATASET,
  /** The study of the row. */
  STUDY,
  /** The asset row of the result. */
  ASSET_ROW,
  /**
   * One asset of the study, of the asset type of the key. It is not the row of the result, and two
   * such filters can match two different assets, and so can the two bounds of one range on two
   * fields (assets document, section 4).
   */
  STUDY_ASSET,
  /** A value that the server computes from the datasets of the study that match. */
  AGGREGATE
}
