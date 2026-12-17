package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AssetDatesTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "2014|2014",
        "2012 May|2012-05",
        "2012 Jun 28|2012-06-28",
        "2017 Dec 04|2017-12-04",
        "2008 Aug 6|2008-08-06",
        "2012 june 28|2012-06-28",
        "2012 September|2012-09",
        "2012 Sept 3|2012-09-03",
        "2012 Jan-Feb|2012-01",
        "2012 Jun 28-30|2012-06-28",
        "2012 Spring|2012",
        "2012-2013|2012",
        "2012 Feb 30|2012-02",
        "' 2012 May '|2012-05",
        "2012-06|2012-06",
        "2012-06-28|2012-06-28",
        "2012-06-28T10:15:30|2012-06-28",
        "2012-06-28T10:15:30.|2012-06-28",
        "2012-06-28T10:15:30Z|2012-06-28",
        "2012-06-28T10:15:30+0000|2012-06-28",
        "2012-06-28T10:15:30.123-0530|2012-06-28",
        "2012-06-28 10:15:30+0000|2012-06-28",
        "2012-13-01|2012",
        "May 2012|2012-05",
        "Jun 2012|2012-06",
        "June 28, 2012|2012-06-28",
        "Jun 28 2012|2012-06-28",
        "Feb 30, 2012|2012-02",
        "2012\u00a0May|2012-05",
        "June\u202f28,\u00a02012|2012-06-28",
        "2012-06-28T24:00|2012",
        "2012-00|2012",
        "2012-02-30|2012",
        "2012 Jun 0|2012-06",
        "2012 Ma|2012",
        "2012 Mayo|2012",
        "2012/06/28|2012-06-28",
        "2012-6-8|2012-06-08",
        "2012/6|2012-06",
        "2012-06-28 10:15:30|2012-06-28",
        "2012/6/28 10:15|2012-06-28",
        "2012-06-28 24:00|2012",
        "2012-06-28 approx|2012",
        "2012/13/01|2012",
        "2012/02/30|2012",
        "2012.06.28|2012-06-28",
        "20120628|2012-06-28",
        "28 June 2012|2012-06-28",
        "8 Jun. 2012|2012-06-08",
        "31 June 2012|2012-06",
      })
  void testIsoDate(String raw, String iso) {
    assertEquals(Optional.of(iso), AssetDates.isoDate(raw));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "  ",
        "\u00a0",
        "\u0662\u0660\u0661\u0662 May",
        "Spring 2012",
        "Published 2012",
        "20120",
        "n/a",
        "12/06/2012",
        "20121301",
        "28 Spring 2012"
      })
  void testIsoDateOfTextWithNoLeadingYear(String raw) {
    assertEquals(Optional.empty(), AssetDates.isoDate(raw));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        """
        {"study":{"assets":{"publications":[{"title":"a","publishedDate":"2012 May"},\
        {"publishedDate":"Spring 2012"},{"publishedDate":7},"x"]}}}\
        |\
        {"study":{"assets":{"publications":[{"title":"a","publishedDate":"2012-05"},\
        {},{},"x"]}}}""",
        """
        {"datasetId":1}|{"datasetId":1}""",
        """
        [1]|[1]""",
        """
        {"study":[]}|{"study":[]}""",
        """
        {"study":{"assets":[]}}|{"study":{"assets":[]}}""",
        """
        {"study":{"assets":{"publications":[{"publishedDate":{"y":2012}},\
        {"publishedDate":["2012"]},{"publishedDate":true},{"publishedDate":null},{"title":"b"}]}}}\
        |{"study":{"assets":{"publications":[{},{},{},{"publishedDate":null},{"title":"b"}]}}}""",
        """
        {"study":{"assets":{"publications":{}}}}|{"study":{"assets":{"publications":{}}}}""",
        """
        {"study":{"assets":{"publications":{"publishedDate":"2012 May"}}}}\
        |{"study":{"assets":{"publications":{"publishedDate":"2012-05"}}}}""",
        """
        {"study":{"assets":{"presentations":[{"date":"2012 May"}],\
        "biospecimens":[{"dateOfCollection":"2012/6/8"}],\
        "clinicalTrials":[{"startDate":"2012 Jan","endDate":"June 28, 2013"}],\
        "funding":[{"startDate":"2012","endDate":"Ongoing"}],\
        "intellectualProperties":[{"filingDate":"2012 Jun 28","date":7}],\
        "models":[{"date":"2012 May","dataUse":{"publicationMoratorium":"2014 May"}},{"dataUse":7}],\
        "workspaces":[{"dataUse":{"publicationMoratorium":"Ongoing","general":true}}]}}}\
        |{"study":{"assets":{"presentations":[{"date":"2012-05"}],\
        "biospecimens":[{"dateOfCollection":"2012-06-08"}],\
        "clinicalTrials":[{"startDate":"2012-01","endDate":"2013-06-28"}],\
        "funding":[{"startDate":"2012"}],\
        "intellectualProperties":[{"filingDate":"2012-06-28"}],\
        "models":[{"date":"2012 May","dataUse":{"publicationMoratorium":"2014-05"}},{"dataUse":7}],\
        "workspaces":[{"dataUse":{"general":true}}]}}}""",
      })
  void testNormalize(String document, String expected) {
    JsonElement normalized = AssetDates.normalize(JsonParser.parseString(document));
    assertEquals(JsonParser.parseString(expected), normalized);
  }
}
