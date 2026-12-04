package org.broadinstitute.consent.http.db;

import java.util.List;

/**
 * The parameters of {@link VisibleDatasetDAO#findVisibleDatasetIds}. Each flag switches one rule or
 * scope on. The caller's id and email are always read; the other values only when their flag is on.
 *
 * @param privileged Whether the caller's role sees every study that is not public; off in the DAC
 *     library scope
 * @param libraryInstitutionNames The library's institution names in lower case
 */
public record VisibleDatasetQuery(
    Integer userId,
    String email,
    boolean privileged,
    boolean publicRule,
    boolean memberGrant,
    List<Integer> callerDacIds,
    boolean submittedDarGrant,
    boolean approvedRule,
    boolean ownedByCaller,
    boolean library,
    Integer libraryInstitutionId,
    List<String> libraryInstitutionNames,
    List<String> libraryTags,
    boolean dacLibrary,
    List<Integer> dacLibraryIds,
    boolean studyScope,
    Integer studyId,
    boolean datasetScope,
    List<Integer> datasetIds,
    boolean dacScope,
    List<Integer> dacIds) {}
