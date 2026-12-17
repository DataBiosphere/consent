package org.broadinstitute.consent.http.models;

import java.util.List;

/**
 * The search table against the published set ({@code indexed_date}); ids only, in id order.
 *
 * @param missing published datasets without a search row or without its indexed search text
 * @param extra search rows of datasets that are not published
 * @param studiesWithoutRows studies that were indexed but have no search row left, which a failed
 *     cleanup leaves; the next cleanup that succeeds deletes them and their text. A dataset or
 *     study delete, the conversion of a dataset to a study, or a user redaction runs the cleanup
 *     whether the search row writes are on or off. A library removal or a rebuild page runs it only
 *     while the writes are on: with the writes off, a library removal leaves the search rows alone
 *     and the rebuild refuses to start.
 */
public record SearchRowCheck(
    List<Integer> missing, List<Integer> extra, List<Integer> studiesWithoutRows) {}
