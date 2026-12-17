package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.AssetFilter.range;
import static org.broadinstitute.consent.http.service.search.AssetFilter.values;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AssetFilterConditionsTest {

  private static void assertConditions(String expected, AssetFilterConditions conditions) {
    assertEquals(JsonParser.parseString(expected), JsonParser.parseString(conditions.json()));
  }

  @Test
  void aKeyOfTheResultTypeIsARowConditionAndAnotherTypeAStudyCondition() {
    assertConditions(
        """
        [
          {"list": "models", "path": "$.\\"cloud\\"[*]", "match": "contains", "row": true,
           "values": ["GCP"]},
          {"list": "publications", "path": "strict $.\\"journal\\"", "match": "oneOf", "row": false,
           "values": ["Nature Genetics"]}
        ]
        """,
        AssetFilterConditions.rowFilters(
            List.of(
                values(AssetFilterKey.MODEL_CLOUD, "GCP"),
                values(AssetFilterKey.PUBLICATION_JOURNAL, "Nature Genetics")),
            SearchAssetType.MODELS));
  }

  @Test
  void aRangeOnTwoFieldsIsOneConditionForEachBound() {
    assertConditions(
        """
        [
          {"list": "clinicalTrials", "path": "strict $.\\"startDate\\"", "match": "date", "row": false,
           "gte": "2019-01-01"},
          {"list": "clinicalTrials", "path": "strict $.\\"endDate\\"", "match": "date", "row": false,
           "lte": "2025-12-31"},
          {"list": "funding", "path": "strict $.\\"endDate\\"", "match": "date", "row": false,
           "lte": "2025-12-31"}
        ]
        """,
        AssetFilterConditions.studyFilters(
            List.of(
                range(AssetFilterKey.TRIAL_DATES, "2019-01-01", "2025-12-31"),
                range(AssetFilterKey.FUNDING_DATE, null, "2025-12-31"))));
  }

  @Test
  void aRangeOnOneFieldIsOneConditionWithBothBounds() {
    assertConditions(
        """
        [
          {"list": "biospecimens", "path": "strict $.\\"postMortemInterval\\".\\"value\\"",
           "match": "number", "row": true, "gte": "0", "lte": "12.5"}
        ]
        """,
        AssetFilterConditions.rowFilters(
            List.of(range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "0", "12.5")),
            SearchAssetType.BIOSPECIMENS));
  }

  @Test
  void aDataUseKeyReadsTheCodesOfTheSummary() {
    assertConditions(
        """
        [
          {"list": "workspaces", "path": "$.\\"dataUseSummary\\".\\"secondary\\".\\"code\\"[*]",
           "match": "oneOf", "row": false, "values": ["NPU"]}
        ]
        """,
        AssetFilterConditions.studyFilters(
            List.of(values(AssetFilterKey.WORKSPACE_DATA_USE_MODIFIERS, "NPU"))));
  }

  @Test
  void anAccessValueThatIsNotOneOfTheThreeIsDropped() {
    assertConditions(
        """
        [
          {"list": "models", "path": "strict $.\\"accessManagement\\"", "match": "exact", "row": false,
           "values": ["open"]},
          {"list": "workspaces", "path": "strict $.\\"accessManagement\\"", "match": "exact",
           "row": false, "values": []}
        ]
        """,
        AssetFilterConditions.studyFilters(
            List.of(
                values(AssetFilterKey.MODEL_ACCESS, "open", "Open"),
                values(AssetFilterKey.WORKSPACE_ACCESS, "bogus"))));
  }

  @Test
  void aRepeatedConditionIsKeptOnceInTheOrderFirstGiven() {
    assertConditions(
        """
        [
          {"list": "publications", "path": "strict $.\\"journal\\"", "match": "oneOf", "row": false,
           "values": ["Cell"]},
          {"list": "clinicalTrials", "path": "strict $.\\"startDate\\"", "match": "date", "row": false,
           "gte": "2019-01-01"},
          {"list": "publications", "path": "strict $.\\"journal\\"", "match": "oneOf", "row": false,
           "values": ["Nature"]}
        ]
        """,
        AssetFilterConditions.studyFilters(
            List.of(
                values(AssetFilterKey.PUBLICATION_JOURNAL, "Cell"),
                range(AssetFilterKey.TRIAL_DATES, "2019-01-01", null),
                values(AssetFilterKey.PUBLICATION_JOURNAL, "Cell"),
                values(AssetFilterKey.PUBLICATION_JOURNAL, "Nature"),
                range(AssetFilterKey.TRIAL_DATES, "2019-01-01", null))));
  }

  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void eachKeyMapsToAConditionOnItsOwnList(AssetFilterKey key) {
    AssetFilter filter =
        key.filterMatch().orElseThrow() == SearchFilterMatch.RANGE
            ? range(key, key.type() == SearchValueType.DATE ? "2020-01-01" : "1", null)
            : values(key, "open");
    String json = AssetFilterConditions.studyFilters(List.of(filter)).json();
    assertEquals(
        key.assetType().sourceList(),
        JsonParser.parseString(json)
            .getAsJsonArray()
            .get(0)
            .getAsJsonObject()
            .get("list")
            .getAsString());
  }

  @Test
  void aFilterNeedsTheShapeOfItsKey() {
    assertThrows(
        IllegalArgumentException.class, () -> range(AssetFilterKey.MODEL_FORMAT, "a", null));
    assertThrows(IllegalArgumentException.class, () -> values(AssetFilterKey.MODEL_FORMAT));
    assertThrows(
        IllegalArgumentException.class, () -> values(AssetFilterKey.TRIAL_DATES, "2020-01-01"));
    assertThrows(
        IllegalArgumentException.class, () -> range(AssetFilterKey.TRIAL_DATES, null, null));
    assertThrows(
        IllegalArgumentException.class,
        () -> range(AssetFilterKey.PUBLICATION_DATE, "2021-5-1", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> range(AssetFilterKey.PUBLICATION_DATE, "2021-02-30", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "twelve", null));
  }
}
