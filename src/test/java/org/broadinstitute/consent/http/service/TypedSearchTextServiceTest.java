package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DAC_MEMBER_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DATASET_CREATOR_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.FULL;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.SUBMITTED_DAR_ONLY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.service.TypedSearchQueries.QueryBudget;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TypedSearchTextServiceTest extends VisibleDatasetTestHelper {

  private TypedSearchTextService service;
  private TypedSearchQueries queries;

  @BeforeEach
  void setUpService() {
    service = new TypedSearchTextService(jdbi, new TypedSearchConfiguration());
    queries = new TypedSearchQueries(jdbi, Duration.ofSeconds(30));
  }

  private Integer indexed(Integer studyId, String name) {
    Integer datasetId = published(studyId);
    executeSql(
        """
        UPDATE dataset_search_document SET document = '{
          "datasetName": "%s", "dataUse": {"primary": [{"code": "GRU"}]},
          "dac": {"dacName": "Kidney Committee"},
          "study": {"studyName": "Cohort", "piName": "Example Investigator"}}'
        WHERE dataset_id = %d
        """
            .formatted(name, datasetId));
    indexText(datasetId);
    return datasetId;
  }

  private List<Integer> match(Map<Integer, DatasetRowClass> rowClasses, String text) {
    return queries.run(budget -> service.findMatchingDatasetIds(rowClasses, text, budget));
  }

  @Test
  void noTextMatchesEachVisibleDatasetInIdOrder() {
    Map<Integer, DatasetRowClass> rowClasses = Map.of(9, FULL, 2, SUBMITTED_DAR_ONLY);

    assertEquals(List.of(2, 9), match(rowClasses, null));
    assertEquals(List.of(2, 9), match(rowClasses, ""));
  }

  @Test
  void eachRowClassMatchesOnlyItsOwnSearchFields() {
    Integer full = indexed(study(true), "renal carcinoma");
    Integer dacMember = indexed(study(true), "renal carcinoma");
    Integer submittedDar = indexed(study(true), "renal carcinoma");
    Integer creator = indexed(study(true), "renal carcinoma");
    Map<Integer, DatasetRowClass> rowClasses =
        Map.of(
            full, FULL,
            dacMember, DAC_MEMBER_ONLY,
            submittedDar, SUBMITTED_DAR_ONLY,
            creator, DATASET_CREATOR_ONLY);

    assertEquals(List.of(full, creator), match(rowClasses, "example investigator"));
    assertEquals(List.of(full, dacMember, creator), match(rowClasses, "renal car"));
    assertEquals(
        List.of(full, dacMember, submittedDar, creator), match(rowClasses, "kidney committee"));
    assertEquals(List.of(), match(Map.of(dacMember, DAC_MEMBER_ONLY), "investigator"));
    assertEquals(List.of(), match(Map.of(dacMember, DAC_MEMBER_ONLY), "nothing"));
  }

  @Test
  void aDatasetThatIsNotVisibleDoesNotMatch() {
    Integer studyId = study(true);
    Integer visible = indexed(studyId, "renal");
    indexed(studyId, "renal");
    indexed(study(true), "renal");

    assertEquals(List.of(visible), match(Map.of(visible, FULL), "renal"));
    assertEquals(List.of(visible), match(Map.of(visible, FULL), "cohort"));
  }

  @Test
  void aShortLastWordMatchesOnlyAWholeWord() {
    Integer datasetId = indexed(study(true), "renal xylophone");
    Map<Integer, DatasetRowClass> rowClasses = Map.of(datasetId, FULL);

    assertEquals(List.of(), match(rowClasses, "renal xy"));
    assertEquals(List.of(datasetId), match(rowClasses, "renal xyl"));
  }

  @Test
  void textWithNoSearchableWordMatchesNothing() {
    Integer datasetId = indexed(study(true), "renal");

    assertEquals(List.of(), match(Map.of(datasetId, FULL), "& (!"));
  }

  @Test
  void eachTextMatchHasItsOwnTimeLimit() {
    Integer full = indexed(study(true), "renal");
    Integer dacMember = indexed(study(true), "renal");
    QueryBudget budget = mock(QueryBudget.class);

    service.findMatchingDatasetIds(Map.of(full, FULL, dacMember, DAC_MEMBER_ONLY), "renal", budget);

    verify(budget, times(2)).next(Duration.ofSeconds(5));
  }
}
