package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.service.search.AssetFilter.values;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_LICENSE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.CountsTotal;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest.Facet;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TypedCountsServiceTest extends DAOTestHelper {

  private static final VisibleDatasetRules LIBRARY =
      new VisibleDatasetRules(true, false, false, false, new FullLibrary());
  private static final VisibleDatasetRules APPROVED_LIBRARY =
      new VisibleDatasetRules(true, false, false, true, new FullLibrary());
  private static final VisibleDatasetRules OWNED =
      new VisibleDatasetRules(false, false, false, false, new OwnedByCaller());

  private static final String STUDY_A_ASSETS =
      """
      {"models": [{"modelId": 1, "license": "MIT"}, {"modelId": 2, "license": "Apache-2.0"},
                  {"license": "MIT"}],
       "workspaces": [{"workspaceId": 3}],
       "publications": [{"journal": "Cell"}, {"journal": "Nature"}]}
      """;
  private static final String STUDY_B_ASSETS =
      """
      {"models": [{"modelId": 4, "license": "Apache-2.0"}], "workspaces": [{"workspaceId": 5}]}
      """;
  private static final String HIDDEN_ASSETS =
      """
      {"models": [{"modelId": 6, "license": "MIT"}], "funding": [{}]}
      """;

  private TypedCountsService service;
  private VisibleDatasetService visibleDatasetService;
  private User submitterB;
  private User researcher;
  private Integer openA;
  private Integer creatorOnly;

  /**
   * A public study A with an open and an approved controlled dataset, a public study B whose only
   * dataset is controlled and not approved, and a study C that is not public, of which the
   * researcher created one dataset.
   */
  @BeforeEach
  void setUp() {
    visibleDatasetService = new VisibleDatasetService(jdbi);
    service = new TypedCountsService(jdbi, new TypedDatasetFilterService(jdbi));
    User submitterA = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());
    submitterB = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());
    researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());

    Integer studyA = study(true, submitterA);
    openA = published(studyA, submitterA, "open", STUDY_A_ASSETS);
    Integer controlledA = published(studyA, submitterA, "controlled", STUDY_A_ASSETS);
    executeSql("UPDATE dataset SET dac_approval = true WHERE dataset_id = " + controlledA);
    published(study(true, submitterB), submitterB, "controlled", STUDY_B_ASSETS);
    Integer studyC = study(false, submitterA);
    creatorOnly = published(studyC, researcher, "open", HIDDEN_ASSETS);
    published(studyC, submitterA, "open", HIDDEN_ASSETS);
  }

  private Integer study(boolean publicVisibility, User creator) {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        "pi",
        null,
        List.of(),
        publicVisibility,
        creator.getUserId(),
        UUID.randomUUID());
  }

  private Integer published(Integer studyId, User creator, String access, String assets) {
    Integer datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), creator.getUserId(), null, null, null);
    datasetDAO.updateStudyId(datasetId, studyId);
    executeSql(
        """
        INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value,
            property_type, create_date)
        VALUES (%d, 1, 'accessManagement', '%s', 'String', NOW())
        """
            .formatted(datasetId, access));
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    """
                    INSERT INTO dataset_search_document (dataset_id, document)
                    VALUES (:id, jsonb_build_object('study', jsonb_build_object(
                        'studyId', :studyId, 'assets', CAST(:assets AS jsonb))))
                    """)
                .bind("id", datasetId)
                .bind("studyId", studyId)
                .bind("assets", assets)
                .execute());
    return datasetId;
  }

  /** The totals of a library request, with the visible datasets and classes of the user. */
  private Map<String, Long> library(
      User user, DatasetFilters datasetFilters, AssetFilter... assetFilters) {
    return totals(user, LIBRARY, APPROVED_LIBRARY, datasetFilters, assetFilters);
  }

  private record Visible(List<Integer> datasetIds, Map<Integer, DatasetRowClass> rowClasses) {}

  /**
   * The visible datasets of the user, and the class of each, as the library and owned scopes give.
   */
  private Visible visible(User user, VisibleDatasetRules rules) {
    SearchCaller caller = caller(user);
    List<Integer> datasetIds = visibleDatasetService.findVisibleDatasetIds(caller, rules);
    Set<Integer> withStudy =
        Set.copyOf(visibleDatasetService.findDatasetIdsWithVisibleStudy(caller, rules));
    return new Visible(
        datasetIds,
        datasetIds.stream()
            .collect(
                Collectors.toMap(
                    Function.identity(),
                    id ->
                        withStudy.contains(id)
                            ? DatasetRowClass.FULL
                            : DatasetRowClass.DATASET_CREATOR_ONLY)));
  }

  private SearchCaller caller(User user) {
    return SearchCaller.of(userDAO.findUserById(user.getUserId()));
  }

  private Map<String, Long> totals(
      User user,
      VisibleDatasetRules rules,
      VisibleDatasetRules datasetViewRules,
      DatasetFilters datasetFilters,
      AssetFilter... assetFilters) {
    SearchCaller caller = caller(user);
    // As the search gives them: the studies view drops datasets whose study the caller cannot see.
    List<Integer> studyViewIds =
        visibleDatasetService.findDatasetIdsWithVisibleStudy(caller, rules);
    List<Integer> datasetViewIds =
        visibleDatasetService.findVisibleDatasetIds(caller, datasetViewRules);
    Set<Integer> withStudy = new HashSet<>(studyViewIds);
    withStudy.addAll(
        visibleDatasetService.findDatasetIdsWithVisibleStudy(caller, datasetViewRules));
    Map<Integer, DatasetRowClass> rowClasses = new HashMap<>();
    Stream.concat(studyViewIds.stream(), datasetViewIds.stream())
        .forEach(
            id ->
                rowClasses.put(
                    id,
                    withStudy.contains(id)
                        ? DatasetRowClass.FULL
                        : DatasetRowClass.DATASET_CREATOR_ONLY));
    return byName(
        service.countTotals(
            studyViewIds, datasetViewIds, rowClasses, datasetFilters, List.of(assetFilters)));
  }

  private static Map<String, Long> byName(Map<CountsTotal, Long> totals) {
    return totals.entrySet().stream()
        .collect(Collectors.toMap(e -> e.getKey().totalName(), Map.Entry::getValue));
  }

  private List<FacetBucket> licenses(User user, DatasetFilters datasetFilters) {
    Visible visible = visible(user, LIBRARY);
    return service
        .countAssetFacets(
            visible.datasetIds(),
            visible.rowClasses(),
            datasetFilters,
            SearchAssetType.MODELS,
            List.of(),
            List.of(new Facet(MODEL_LICENSE, 10_000)))
        .get("modelLicense");
  }

  private static Map<String, Long> expected(
      long studies, long datasets, long models, long workspaces, long publications) {
    return Map.of(
        "studies",
        studies,
        "datasets",
        datasets,
        "models",
        models,
        "workspaces",
        workspaces,
        "clinical_trials",
        0L,
        "biospecimens",
        0L,
        "publications",
        publications,
        "presentations",
        0L,
        "intellectual_properties",
        0L,
        "funding_resources",
        0L);
  }

  @Test
  void aStudyWithOnlyUnapprovedControlledDatasetsCountsOnStudiesAndNotOnDatasets() {
    assertEquals(expected(2, 2, 3, 2, 2), library(createUser(), DatasetFilters.NONE));
  }

  @Test
  void aDatasetThatOnlyItsCreatorSeesCountsOnDatasetsAndShowsNoAsset() {
    assertEquals(expected(2, 3, 3, 2, 2), library(researcher, DatasetFilters.NONE));
  }

  @Test
  void aStudyViewDatasetThatOnlyItsCreatorSeesGivesNoStudyAndNoAsset() {
    assertEquals(
        expected(0, 0, 0, 0, 0),
        byName(
            service.countTotals(
                List.of(creatorOnly),
                List.of(),
                Map.of(creatorOnly, DatasetRowClass.DATASET_CREATOR_ONLY),
                DatasetFilters.NONE,
                List.of())));
  }

  @Test
  void anAssetFilterIsARowFilterOfItsTabAndAStudyFilterOfTheOthers() {
    assertEquals(
        expected(1, 2, 1, 1, 2),
        library(researcher, DatasetFilters.NONE, values(MODEL_LICENSE, "mit")));
  }

  @Test
  void aDatasetFilterNarrowsTheDatasetsAndTheStudiesOfEveryTotal() {
    executeSql(
        "UPDATE dataset_search_document SET data_types = ARRAY['wgs'] WHERE dataset_id = " + openA);
    DatasetFilters wgs =
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build();

    assertEquals(expected(1, 1, 2, 1, 2), library(researcher, wgs));
  }

  @Test
  void theOwnedScopeCountsUnapprovedDatasetsAndTheirAssets() {
    assertEquals(expected(1, 1, 1, 1, 0), totals(submitterB, OWNED, OWNED, DatasetFilters.NONE));
  }

  @Test
  void refusesAVisibleDatasetWithoutARowClass() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.countTotals(
                List.of(openA), List.of(openA), Map.of(), DatasetFilters.NONE, List.of()));
  }

  @Test
  void returnsTheTenTotalsInTheOrderOfTheResponse() {
    assertEquals(
        List.of(CountsTotal.values()),
        List.copyOf(
            service
                .countTotals(List.of(), List.of(), Map.of(), DatasetFilters.NONE, List.of())
                .keySet()));
  }

  @Test
  void theOptionsOfATabComeFromTheStudiesThatShowTheirAssets() {
    assertEquals(
        List.of(new FacetBucket("Apache-2.0", 2), new FacetBucket("MIT", 1)),
        licenses(researcher, DatasetFilters.NONE));
    assertEquals(
        List.of(new FacetBucket("Apache-2.0", 2), new FacetBucket("MIT", 2)),
        licenses(createUserWithRole(UserRoles.ADMIN.getRoleId()), DatasetFilters.NONE));
  }

  @Test
  void aDatasetFilterNarrowsTheStudiesOfTheOptions() {
    executeSql(
        "UPDATE dataset_search_document SET data_types = ARRAY['wgs'] WHERE dataset_id = " + openA);
    DatasetFilters wgs =
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build();

    assertEquals(
        List.of(new FacetBucket("Apache-2.0", 1), new FacetBucket("MIT", 1)),
        licenses(researcher, wgs));
  }
}
