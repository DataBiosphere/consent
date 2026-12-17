package org.broadinstitute.consent.http.db;

import java.util.List;

/**
 * The parameters of {@link VisibleDatasetDAO#findVisibleDatasetIds}. Each flag switches one rule or
 * scope on. The caller's id and email are always read; the other values only when their flag is on.
 *
 * @param privileged Whether the caller's role sees every study that is not public; off in the DAC
 *     library scope
 * @param datasetCreatorGrant Under the public rule, show a caller the datasets they created
 * @param libraryInstitutionNames The library's institution names in lower case
 * @param libraryOpenAccess Whether the library has each dataset whose access management is open
 */
public record VisibleDatasetQuery(
    Integer userId,
    String email,
    boolean privileged,
    boolean publicRule,
    boolean datasetCreatorGrant,
    boolean memberGrant,
    List<Integer> callerDacIds,
    boolean submittedDarGrant,
    boolean approvedRule,
    boolean ownedByCaller,
    boolean library,
    Integer libraryInstitutionId,
    List<String> libraryInstitutionNames,
    List<String> libraryStudyTags,
    List<String> libraryDatasetTags,
    boolean libraryOpenAccess,
    boolean dacLibrary,
    List<Integer> dacLibraryIds,
    boolean studyScope,
    Integer studyId,
    boolean datasetScope,
    List<Integer> datasetIds,
    boolean dacScope,
    List<Integer> dacIds) {}
