package org.broadinstitute.consent.http.db;

import java.math.BigDecimal;
import java.util.List;

/**
 * The parameters of {@link TypedDatasetFilterDAO}. Each flag switches the filter on one key on; a
 * list key takes a JSON array of filters, each an array of lower-case values, and an empty array is
 * no filter. So does {@code dac}, whose names keep their case for SQL to fold. A null range bound
 * is open.
 *
 * @param datasetIds The visible datasets that the filters narrow
 */
public record TypedDatasetFilterQuery(
    List<Integer> datasetIds,
    boolean accessManagementFilter,
    List<String> accessManagement,
    String dataUse,
    String dataUseModifiers,
    String dataTypes,
    String dac,
    BigDecimal participantCountGte,
    BigDecimal participantCountLte,
    boolean soApprovalModelFilter,
    List<String> soApprovalModel,
    boolean instantApprovalFilter,
    List<Boolean> instantApproval) {}
