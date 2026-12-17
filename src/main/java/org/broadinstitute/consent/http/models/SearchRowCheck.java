package org.broadinstitute.consent.http.models;

import java.util.List;

/**
 * The search table against the published set ({@code indexed_date}); ids only, in id order.
 *
 * @param missing published datasets without a search row or without its indexed search text
 * @param extra search rows of datasets that are not published
 * @param studiesWithoutRows studies that were indexed but have no search row left, which a failed
 *     cleanup leaves; the cleanup of the next rebuild page deletes them and their text
 */
public record SearchRowCheck(
    List<Integer> missing, List<Integer> extra, List<Integer> studiesWithoutRows) {}
