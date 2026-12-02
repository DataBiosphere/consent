package org.broadinstitute.consent.http.typedsearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Checks the body of each typed search fixture with status 200 against the contract. */
class TypedSearchResponseTest {

  private static final String REQUEST =
      "{'view':'datasets','scope':{'library':null},'facets':[{'key':'dac'}],"
          + "'page':{'offset':0,'limit':2}}";

  private static final String NO_FACETS =
      "{'view':'datasets','scope':{'library':null},'page':{'offset':0,'limit':2}}";

  private static final String COUNTS = "{'view':'counts','scope':{'library':null}}";

  /** A counts body whose datasets total is the given value; the other totals are 0. */
  private static String counts(String datasets) {
    return "{'view':'counts','totals':{'studies':0,'datasets':"
        + datasets
        + ",'models':0,'workspaces':0,'clinical_trials':0,'biospecimens':0,'publications':0,"
        + "'presentations':0,'intellectual_properties':0,'funding_resources':0}}";
  }

  /** A row of the library projection that follows the contract. */
  private static final String ROW = "{'datasetId':1,'dataUse':{'primary':[],'secondary':[]}}";

  static Stream<String> successes() throws Exception {
    return TypedSearchFixtures.fixtures()
        .filter(
            name -> {
              try {
                return TypedSearchFixtures.read(name).path("response").path("status").asInt()
                    == 200;
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("successes")
  void bodyFollowsTheContract(String name) throws Exception {
    JsonNode fixture = TypedSearchFixtures.read(name);
    List<String> errors = new ArrayList<>();
    TypedSearchResponseCheck.checkBody(
        fixture.get("request"),
        TypedSearchFixtures.roles(fixture),
        TypedSearchFixtures.chairDacIds(fixture),
        fixture.path("response").get("body"),
        errors);
    assertEquals(List.of(), errors, name);
  }

  /** The library page of {@link #REQUEST} with the given total, results and facets. */
  private static String page(String total, String results, String facets) {
    return "{'view':'datasets','total':"
        + total
        + ",'page':{'offset':0,'limit':2},'results':"
        + results
        + (facets == null ? "" : ",'facets':" + facets)
        + "}";
  }

  /** {@link #ROW} with one more field. */
  private static String row(String field) {
    return "{" + field + "," + ROW.substring(1);
  }

  private static String rows(String... rows) {
    return "[" + String.join(",", rows) + "]";
  }

  /**
   * Each case breaks exactly one rule: the request, a body, and the start of the one error the
   * check must report. A body that broke a second rule would fail with two errors, so each case
   * tests the rule it names.
   */
  static Stream<Arguments> bodiesThatBreakOneRule() {
    String noFacets = "{'dac':[]}";
    return Stream.of(
        Arguments.of(
            REQUEST,
            "{'view':'studies','total':0,'page':{'offset':0,'limit':2},'results':[],"
                + "'facets':{'dac':[]}}",
            "body.view must be"),
        Arguments.of(
            REQUEST,
            "{'view':'datasets','total':0,'page':{'offset':0,'limit':25},'results':[],"
                + "'facets':{'dac':[]}}",
            "body.page must be"),
        Arguments.of(
            REQUEST,
            "{'view':'datasets','total':0,'page':{'offset':'0','limit':2},'results':[],"
                + "'facets':{'dac':[]}}",
            "body.page must be"),
        Arguments.of(
            REQUEST,
            "{'view':'datasets','total':0,'page':{'offset':0,'limit':2.0},'results':[],"
                + "'facets':{'dac':[]}}",
            "body.page must be"),
        Arguments.of(
            REQUEST,
            "{'view':'datasets','total':0,'page':{'offset':0,'limit':2,'next':2},'results':[],"
                + "'facets':{'dac':[]}}",
            "body.page must be"),
        Arguments.of(REQUEST, page("'3'", "[]", noFacets), "body.total must be"),
        Arguments.of(REQUEST, page("3.0", "[]", noFacets), "body.total must be"),
        Arguments.of(REQUEST, page("-18446744073709551616", "[]", noFacets), "body.total must be"),
        Arguments.of(
            REQUEST,
            "{'view':'datasets','total':0,'page':{'offset':0,'limit':18446744073709551618},"
                + "'results':[],'facets':{'dac':[]}}",
            "body.page must be"),
        Arguments.of(REQUEST, page("1", "{}", noFacets), "results must be a list"),
        Arguments.of(REQUEST, page("1", rows(ROW, ROW), noFacets), "results must hold"),
        Arguments.of(REQUEST, page("3", rows(ROW, ROW, ROW), noFacets), "results must hold"),
        Arguments.of(REQUEST, page("1", "[1]", noFacets), "each row must be an object"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'deletable':true")), noFacets),
            "row fields outside the projection"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'study.studyName':'Example study'")), noFacets),
            "row fields outside the projection"),
        Arguments.of(
            REQUEST,
            page(
                "1",
                rows(row("'study':{'studyId':1,'study.studyName':'Example study'}")),
                noFacets),
            "row fields outside the projection"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'datasetName':null")), noFacets),
            "a field without a value"),
        Arguments.of(
            REQUEST, page("1", rows(row("'datasetName':''")), noFacets), "a field without a value"),
        Arguments.of(
            REQUEST, page("1", rows(row("'url':[]")), noFacets), "a field without a value"),
        Arguments.of(
            REQUEST, page("1", rows(row("'study':{}")), noFacets), "a field without a value"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'study':{'studyName':''}")), noFacets),
            "a field without a value"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'url':['https://a.org','']")), noFacets),
            "a field without a value"),
        Arguments.of(
            REQUEST, page("1", rows(row("'url':[null]")), noFacets), "a field without a value"),
        Arguments.of(
            REQUEST,
            page("1", rows(ROW.replace("'primary':[]", "'primary':[{'code':''}]")), noFacets),
            "a field without a value"),
        Arguments.of(
            REQUEST,
            page("1", rows(ROW.replace("'primary':[]", "'primary':['GRU']")), noFacets),
            "dataUse is always"),
        Arguments.of(
            REQUEST,
            page(
                "1",
                rows(ROW.replace("'primary':[]", "'primary':[{'code':'GRU','description':42}]")),
                noFacets),
            "dataUse is always"),
        Arguments.of(COUNTS, counts("-1"), "a total must be a whole number"),
        Arguments.of(COUNTS, counts("1.5"), "a total must be a whole number"),
        Arguments.of(COUNTS, counts("9223372036854775808"), "a total must be a whole number"),
        Arguments.of(
            REQUEST,
            page("1", rows(ROW.replace("'secondary':[]", "'secondary':[{'code':1}]")), noFacets),
            "dataUse is always"),
        Arguments.of(REQUEST, page("1", rows("{'datasetId':1}"), noFacets), "dataUse is always"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'accessManagement':'unknown'")), noFacets),
            "accessManagement must be one of"),
        Arguments.of(
            REQUEST,
            page("1", rows(row("'accessManagement':true")), noFacets),
            "accessManagement must be one of"),
        Arguments.of(
            REQUEST,
            page("1", rows(ROW.replace("'secondary':[]", "'secondary':[],'extra':1")), noFacets),
            "dataUse is always"),
        Arguments.of(REQUEST, page("0", "[]", null), "body.facets must have one entry"),
        Arguments.of(REQUEST, page("0", "[]", "[]"), "body.facets must be an object"),
        Arguments.of(NO_FACETS, page("0", "[]", "[]"), "body.facets must be an object"),
        Arguments.of(NO_FACETS, page("0", "[]", "null"), "body.facets must be an object"),
        Arguments.of(REQUEST, page("0", "[]", "{'dac':{}}"), "facet dac must be a list"),
        Arguments.of(
            REQUEST.replace("{'key':'dac'}", "{'key':'dac','size':1}"),
            page("0", "[]", "{'dac':[{'value':'B','count':2},{'value':'A','count':1}]}"),
            "facet dac has more buckets than its size"),
        Arguments.of(
            REQUEST,
            page("0", "[]", "{'dac':[{'value':'A','count':1},{'value':'B','count':2}]}"),
            "buckets must be by count descending"),
        Arguments.of(
            REQUEST,
            page("0", "[]", "{'dac':[{'value':'A','count':1.5}]}"),
            "a bucket has a value"),
        Arguments.of(
            REQUEST,
            page("0", "[]", "{'dac':[{'value':{'name':'A'},'count':1}]}"),
            "a bucket has a value"),
        Arguments.of(
            REQUEST, page("0", "[]", "{'dac':[{'value':5,'count':1}]}"), "a bucket has a value"),
        Arguments.of(
            REQUEST, page("0", "[]", "{'dac':[{'value':'','count':1}]}"), "a bucket has a value"),
        Arguments.of(
            REQUEST,
            page("0", "[]", "{'dac':[{'value':'A','count':1},{'value':'A','count':1}]}"),
            "facet dac has a bucket value more than once"),
        Arguments.of(
            REQUEST,
            page(
                "0",
                "[]",
                "{'dac':[{'value':'A','count':2147483648},{'value':'B','count':4294967296}]}"),
            "buckets must be by count descending"),
        Arguments.of(
            REQUEST,
            page("0", "[]", "{'dac':[{'value':'A','count':9223372036854775808}]}"),
            "a bucket has a value"));
  }

  @ParameterizedTest(name = "{2}: {1}")
  @MethodSource("bodiesThatBreakOneRule")
  void checkReportsTheOneRuleABodyBreaks(String request, String body, String error)
      throws Exception {
    List<String> errors = new ArrayList<>();
    TypedSearchResponseCheck.checkBody(
        TypedSearchFixtures.MAPPER.readTree(request.replace('\'', '"')),
        Set.of("RESEARCHER"),
        TypedSearchFixtures.MAPPER.readTree(body.replace('\'', '"')),
        errors);
    assertEquals(1, errors.size(), body + " -> " + errors);
    assertTrue(errors.get(0).startsWith(error), body + " -> " + errors);
  }

  /** The contract allows empty dataUse lists, so a row with no data use codes passes. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("validBodies")
  void checkAcceptsAValidBody(String request, String body) throws Exception {
    List<String> errors = new ArrayList<>();
    TypedSearchResponseCheck.checkBody(
        TypedSearchFixtures.MAPPER.readTree(request.replace('\'', '"')),
        Set.of("RESEARCHER"),
        TypedSearchFixtures.MAPPER.readTree(body.replace('\'', '"')),
        errors);
    assertEquals(List.of(), errors, body);
  }

  private static final String DAC_TABLE =
      "{'view':'datasets','scope':{'dacIds':[3,8]},'projection':'dacTable',"
          + "'page':{'offset':0,'limit':2}}";

  /** A dacTable row of a DAC that the Chairperson chairs, with the names and email addresses. */
  private static final String CHAIRED_ROW =
      "{'datasetId':1,'dacId':3,'dac':{'dacName':'A','dacEmail':'dac@example.org'},"
          + "'createUserDisplayName':'Dana','dataUse':{'primary':[],'secondary':[]}}";

  /**
   * A row of a DAC where the Chairperson is only a Member: the dacTable fields without the personal
   * fields (registry dacTableMemberOmits), so the dataset name and study name stay.
   */
  private static final String MEMBER_ROW =
      "{'datasetId':2,'datasetName':'Other','dacId':8,'dac':{'dacName':'B'},"
          + "'study':{'studyId':9,'studyName':'Other study'},"
          + "'dataUse':{'primary':[],'secondary':[]}}";

  /**
   * Roles are per DAC: with dacTable, a row of a DAC that the user chairs may have all the dacTable
   * fields, and a row of a DAC where the user is a Member the dacTable fields without the personal
   * ones. An Admin gets all the dacTable fields in each row.
   */
  static Stream<Arguments> dacTableRows() {
    String chaired = CHAIRED_ROW;
    String memberWithEmail = CHAIRED_ROW.replace("'dacId':3", "'dacId':8");
    String outside = "row fields outside the projection";
    return Stream.of(
        Arguments.of(Set.of("CHAIRPERSON"), Set.of("3"), rows(chaired, MEMBER_ROW), List.of()),
        Arguments.of(Set.of("ADMIN"), Set.of(), rows(chaired, memberWithEmail), List.of()),
        Arguments.of(
            Set.of("CHAIRPERSON"), Set.of("3"), rows(chaired, memberWithEmail), List.of(outside)),
        Arguments.of(
            Set.of("CHAIRPERSON"),
            Set.of("3"),
            rows(chaired, member("'submitter':{'displayName':'Sam'}")),
            List.of(outside)),
        Arguments.of(
            Set.of("CHAIRPERSON"),
            Set.of("3"),
            rows(
                chaired,
                MEMBER_ROW.replace(
                    "'dac':{'dacName':'B'}", "'dac':{'dacName':'B','dacEmail':'b@example.org'}")),
            List.of(outside)),
        Arguments.of(
            Set.of("CHAIRPERSON"),
            Set.of("3"),
            rows(chaired, member("'study':{'studyId':9,'piName':'Pat'}")),
            List.of(outside)),
        Arguments.of(
            Set.of("CHAIRPERSON"),
            Set.of("3"),
            rows(chaired, member("'study':{'studyId':9,'dataCustodianEmail':['c@example.org']}")),
            List.of(outside)),
        Arguments.of(
            Set.of("CHAIRPERSON"),
            Set.of("3"),
            rows(chaired, member("'study':{'studyId':9,'dataSubmitterEmail':'s@example.org'}")),
            List.of(outside)));
  }

  /** {@link #MEMBER_ROW} with one more field, or with its study replaced. */
  private static String member(String field) {
    String row = MEMBER_ROW;
    if (field.startsWith("'study'")) {
      row = row.replace("'study':{'studyId':9,'studyName':'Other study'},", "");
    }
    return "{" + field + "," + row.substring(1);
  }

  /**
   * A Chairperson who names no projection gets dacTable by default, and the per-DAC rule still
   * holds: a row of a Member DAC with the DAC email or the creator's name is outside the
   * projection.
   */
  @Test
  void dacTableByDefaultAppliesPerDac() throws Exception {
    List<String> errors = new ArrayList<>();
    TypedSearchResponseCheck.checkBody(
        TypedSearchFixtures.MAPPER.readTree(
            DAC_TABLE.replace(",'projection':'dacTable'", "").replace('\'', '"')),
        Set.of("CHAIRPERSON"),
        Set.of("3"),
        TypedSearchFixtures.MAPPER.readTree(
            ("{'view':'datasets','total':2,'page':{'offset':0,'limit':2},'results':"
                    + rows(CHAIRED_ROW, CHAIRED_ROW.replace("'dacId':3", "'dacId':8"))
                    + "}")
                .replace('\'', '"')),
        errors);
    assertEquals(1, errors.size(), errors.toString());
    assertTrue(errors.get(0).startsWith("row fields outside the projection"), errors.toString());
  }

  /** An offset past the largest long is a valid page (contract section 6). */
  @Test
  void checkAcceptsAnOffsetPastTheLargestLong() throws Exception {
    List<String> errors = new ArrayList<>();
    String big = "9223372036854775808";
    TypedSearchResponseCheck.checkBody(
        TypedSearchFixtures.MAPPER.readTree(
            REQUEST.replace("'offset':0", "'offset':" + big).replace('\'', '"')),
        Set.of("RESEARCHER"),
        TypedSearchFixtures.MAPPER.readTree(
            page("5", "[]", "{'dac':[]}")
                .replace("'offset':0", "'offset':" + big)
                .replace('\'', '"')),
        errors);
    assertEquals(List.of(), errors);
  }

  @ParameterizedTest(name = "{0} chairs {1}: {2}")
  @MethodSource("dacTableRows")
  void dacTableAppliesToTheRowsOfTheChairedDacs(
      Set<String> roles, Set<String> chairDacIds, String results, List<String> errorStarts)
      throws Exception {
    List<String> errors = new ArrayList<>();
    TypedSearchResponseCheck.checkBody(
        TypedSearchFixtures.MAPPER.readTree(DAC_TABLE.replace('\'', '"')),
        roles,
        chairDacIds,
        TypedSearchFixtures.MAPPER.readTree(
            "{'view':'datasets','total':2,'page':{'offset':0,'limit':2},'results':"
                    .replace('\'', '"')
                + results.replace('\'', '"')
                + "}"),
        errors);
    assertEquals(errorStarts.size(), errors.size(), errors.toString());
    for (int i = 0; i < errors.size(); i++) {
      assertTrue(errors.get(i).startsWith(errorStarts.get(i)), errors.toString());
    }
  }

  static Stream<Arguments> validBodies() {
    return Stream.of(
        Arguments.of(REQUEST, page("2", rows(ROW, ROW), "{'dac':[]}")),
        Arguments.of(
            REQUEST,
            page("3", rows(ROW, ROW), "{'dac':[{'value':'B','count':2},{'value':'A','count':1}]}")),
        Arguments.of(NO_FACETS, page("0", "[]", null)),
        Arguments.of(COUNTS, counts("2147483648")),
        Arguments.of(
            REQUEST,
            page(
                "2147483649",
                rows(ROW, ROW),
                "{'dac':[{'value':'B','count':4294967296},{'value':'A','count':2147483648}]}")),
        Arguments.of(
            REQUEST,
            page(
                "1",
                rows(
                    ROW.replace(
                        "'primary':[]", "'primary':[{'code':'GRU','description':'General use'}]")),
                "{'dac':[]}")));
  }
}
