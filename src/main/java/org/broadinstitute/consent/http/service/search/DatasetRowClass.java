package org.broadinstitute.consent.http.service.search;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;

/**
 * How much of one row of the {@code datasets} view a caller can read ("Rows with limited fields",
 * docs/plans/typed-search-datasets-registry.md, section 3).
 *
 * <p>A query must give each row its class before it matches, counts, buckets, sorts, or pages the
 * rows. A row is then read only on the fields it returns, so a total, a facet count, and the order
 * of a page show nothing of a field that the row leaves out.
 */
public enum DatasetRowClass {
  /** The row returns each field of the projection. */
  FULL,
  /** A row of a DAC where the user is only a Member: it returns no personal field. */
  DAC_MEMBER_ONLY,
  /**
   * A row that is not public and that the user sees only as the researcher of a submitted DAR: it
   * returns the {@code dataUse} projection and nothing else.
   */
  SUBMITTED_DAR_ONLY,
  /**
   * A row of a study that is not public and that the user sees as the creator of the dataset, with
   * no rule that also shows the assets of the study: it returns each field of the projection, but
   * the assets of its study stay hidden (typed search contract, section 3). No asset filter and no
   * asset search field reads it.
   */
  DATASET_CREATOR_ONLY;

  private static final Set<SearchKey> DAR_GRANT_KEYS =
      Set.of(DatasetSearchKey.DATA_USE, DatasetSearchKey.DATA_USE_MODIFIERS, DatasetSearchKey.DAC);

  /**
   * The class of one row.
   *
   * @param rowDacId The DAC of the dataset now, from the live table, or null
   * @param darGrantOnly Whether the submitted DAR grant is the only rule that shows the row to the
   *     caller. A row that is public, or that a different grant shows, is not such a row.
   * @param assetsHidden Whether no rule that also shows the assets of the study shows the row to
   *     the caller. The dataset creator grant and the submitted DAR grant are the two rules that
   *     show no asset. So the flag is true for a row that only the creator grant shows, and also
   *     for a row that only these two grants show together.
   */
  public static DatasetRowClass classify(
      SearchCaller caller,
      DatasetProjection projection,
      Integer rowDacId,
      boolean darGrantOnly,
      boolean assetsHidden) {
    if (darGrantOnly) {
      return SUBMITTED_DAR_ONLY;
    }
    if (assetsHidden) {
      return DATASET_CREATOR_ONLY;
    }
    if (projection != DatasetProjection.DAC_TABLE
        || caller.roles().contains(UserRoles.ADMIN)
        || (rowDacId != null && caller.chairDacIds().contains(rowDacId))) {
      return FULL;
    }
    return DAC_MEMBER_ONLY;
  }

  /**
   * The fields that a row of this class returns. An empty list means that the projection cannot
   * read the row: the caller answers as for a dataset that does not exist.
   */
  public List<String> returnedFields(DatasetProjection projection) {
    return switch (this) {
      case FULL, DATASET_CREATOR_ONLY -> projection.fields();
      case DAC_MEMBER_ONLY ->
          projection.fields().stream()
              .filter(field -> !projection.personalFields().contains(field))
              .toList();
      case SUBMITTED_DAR_ONLY ->
          projection == DatasetProjection.DATA_USE ? projection.fields() : List.of();
    };
  }

  /**
   * Whether a filter, a facet, or a sort on the key reads a row of this class. For an operation
   * that does not, the row counts as a row without a value: a filter does not match it, it is in no
   * facet bucket, and a sort puts it last.
   *
   * @throws IllegalArgumentException for the return and search operations, which take no key.
   *     {@link #searchFields} gives the search fields of a row.
   */
  public boolean reads(SearchKey key, SearchOperation operation) {
    if (operation == SearchOperation.RETURN || operation == SearchOperation.SEARCH) {
      throw new IllegalArgumentException("No key reads a row for " + operation);
    }
    return key.operations().contains(operation)
        && (this != SUBMITTED_DAR_ONLY || DAR_GRANT_KEYS.contains(key))
        && (this != DATASET_CREATOR_ONLY || key instanceof DatasetSearchKey);
  }

  /**
   * The fields on which the {@code search} text matches a row of this class. A limited row is not
   * matched on a field that it leaves out, so a search for a name or an email does not find it.
   *
   * <p>The set is complete for the row: a field that is not in it must not match the row. A full
   * row also matches the search fields of the asset types. A row of each other class matches none
   * of them.
   */
  public Set<SearchTextField> searchFields() {
    Set<SearchTextField> fields = new HashSet<>(EnumSet.allOf(DatasetSearchField.class));
    switch (this) {
      case FULL -> fields.addAll(AssetSearchField.all());
      case DATASET_CREATOR_ONLY -> {}
      case DAC_MEMBER_ONLY -> fields.removeIf(SearchTextField::personal);
      case SUBMITTED_DAR_ONLY ->
          fields.removeIf(
              field ->
                  DatasetProjection.DATA_USE.fields().stream()
                      .noneMatch(
                          returned ->
                              field.path().equals(returned)
                                  || field.path().startsWith(returned + ".")));
    }
    return Set.copyOf(fields);
  }
}
