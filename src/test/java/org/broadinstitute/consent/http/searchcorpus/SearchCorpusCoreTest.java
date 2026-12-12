package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.PublicationCheck.Disagreement;
import org.broadinstitute.consent.http.models.PublicationCheck.DocumentScan;
import org.broadinstitute.consent.http.models.PublicationCheck.IndexState;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetKind;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarState;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.Publication;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusBulk.Preset;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.BeforeParameterizedClassInvocation;
import org.junit.jupiter.params.Parameter;
import org.junit.jupiter.params.ParameterizedClass;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;

/**
 * The core holds each case of design section 9.4 that slices 1 to 3 cover, and a data access
 * request in each state of its lifecycle (slice 6), and is the same each run. Each test runs on the
 * core alone (the null preset) and on the corpus of each preset, so the bulk keeps each rule and
 * takes no case away from the core.
 */
@ParameterizedClass(name = "{0}")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@NullSource
@EnumSource(Preset.class)
class SearchCorpusCoreTest {

  @Parameter Preset preset;

  /** The corpus under test: the core, and the bulk of the preset if there is one. */
  private SearchCorpus core;

  private Map<String, UserRow> users;
  private Map<String, StudyRow> studies;
  private Map<String, DacRow> dacs;
  private Map<Integer, DatasetRow> datasets;
  private Map<String, DarRow> dars;
  private Map<String, List<AssetRow>> assetsByStudy;

  @BeforeParameterizedClassInvocation(injectArguments = false)
  void setUpCorpus() {
    core = build(preset);
    users = byKey(core.users(), UserRow::key);
    studies = byKey(core.studies(), StudyRow::key);
    dacs = byKey(core.dacs(), DacRow::key);
    datasets = byKey(core.datasets(), DatasetRow::alias);
    dars = byKey(core.dars(), DarRow::key);
    assetsByStudy = core.assets().stream().collect(Collectors.groupingBy(AssetRow::studyKey));
  }

  private static SearchCorpus build(Preset preset) {
    return preset == null ? SearchCorpusCore.build() : SearchCorpusBulk.corpus(preset);
  }

  @Test
  void twoBuildsAreEqual() {
    assertEquals(core, build(preset));
  }

  @Test
  void keysAliasesNamesAndEmailsAreUnique() {
    assertEquals(core.users().size(), users.size());
    assertEquals(core.studies().size(), studies.size());
    assertEquals(core.dacs().size(), dacs.size());
    assertEquals(core.users().size(), distinct(core.users(), UserRow::email));
    assertEquals(core.datasets().size(), distinct(core.datasets(), DatasetRow::alias));
    assertEquals(core.datasets().size(), distinct(core.datasets(), DatasetRow::name));
    // The study table keeps names unique.
    assertEquals(core.studies().size(), distinct(core.studies(), StudyRow::name));
    assertEquals(core.assets().size(), distinct(core.assets(), AssetRow::key));
    assertEquals(core.dars().size(), dars.size());
  }

  @Test
  void eachReferenceNamesARow() {
    for (DatasetRow dataset : core.datasets()) {
      assertTrue(users.containsKey(dataset.creatorKey()), dataset.name());
      assertTrue(dataset.studyKey() == null || studies.containsKey(dataset.studyKey()));
      assertTrue(dataset.dacKey() == null || dacs.containsKey(dataset.dacKey()));
    }
    core.studies().forEach(s -> assertTrue(users.containsKey(s.creatorKey()), s.key()));
    core.assets().forEach(a -> assertTrue(studies.containsKey(a.studyKey()), a.key()));
    for (DacRow dac : core.dacs()) {
      assertTrue(users.keySet().containsAll(dac.chairKeys()), dac.key());
      assertTrue(users.keySet().containsAll(dac.memberKeys()), dac.key());
    }
    for (DarRow dar : core.dars()) {
      assertTrue(users.containsKey(dar.researcherKey()), dar.key());
      assertFalse(dar.datasetAliases().isEmpty(), dar.key());
      assertTrue(datasets.keySet().containsAll(dar.datasetAliases()), dar.key());
      assertTrue(dar.parentKey() == null || dars.containsKey(dar.parentKey()), dar.key());
      assertTrue(
          dar.signingOfficialKey() == null || users.containsKey(dar.signingOfficialKey()),
          dar.key());
    }
  }

  @Test
  void eachEmailIsSynthetic() {
    core.users().forEach(u -> assertTrue(u.email().endsWith("@corpus.invalid"), u.email()));
  }

  @Test
  void eachCombinationOfRolesHasOneUser() {
    Set<Set<UserRoles>> combinations =
        core.users().stream()
            .filter(u -> u.key().startsWith("roles-"))
            .map(UserRow::roles)
            .collect(Collectors.toSet());

    assertEquals(1 << SearchCorpusCore.ROLES.size(), combinations.size());
    for (Set<UserRoles> roles : combinations) {
      assertEquals(roles, users.get(SearchCorpusCore.roleUserKey(roles)).roles());
    }
  }

  /** The DAC roles of a user and the DACs that name the user agree. */
  @Test
  void dacRolesMatchTheDacs() {
    Set<String> chairs = dacKeys(DacRow::chairKeys);
    Set<String> members = dacKeys(DacRow::memberKeys);

    for (UserRow user : core.users()) {
      assertEquals(user.roles().contains(UserRoles.CHAIRPERSON), chairs.contains(user.key()));
      assertEquals(user.roles().contains(UserRoles.MEMBER), members.contains(user.key()));
    }
    // A user with both roles has them in two DACs.
    assertTrue(dacs.get(SearchCorpusCore.DAC_A).memberKeys().isEmpty());
    assertTrue(dacs.get(SearchCorpusCore.DAC_B).chairKeys().isEmpty());
  }

  @Test
  void creatorsAndTheCustodianHaveNoRole() {
    StudyRow study = studies.get(SearchCorpusCore.STUDY_PRIVATE);
    UserRow custodian = users.get(SearchCorpusCore.CUSTODIAN);

    assertEquals(SearchCorpusCore.STUDY_CREATOR, study.creatorKey());
    assertTrue(
        core.datasets().stream()
            .anyMatch(
                d ->
                    d.creatorKey().equals(SearchCorpusCore.DATASET_CREATOR)
                        && SearchCorpusCore.STUDY_PRIVATE.equals(d.studyKey())));
    UserRow otherCase = users.get(SearchCorpusCore.CUSTODIAN_IN_ANOTHER_CASE);
    for (String key :
        List.of(
            SearchCorpusCore.STUDY_CREATOR,
            SearchCorpusCore.DATASET_CREATOR,
            SearchCorpusCore.CUSTODIAN,
            SearchCorpusCore.CUSTODIAN_IN_ANOTHER_CASE)) {
      assertTrue(users.get(key).roles().isEmpty(), key);
    }
    // The rule of DatasetService.isCreatorOrCustodian: trim, then compare with regard to case.
    List<String> trimmed = study.custodianEmails().stream().map(String::trim).toList();
    assertFalse(study.custodianEmails().contains(custodian.email()), "needs the trim");
    assertTrue(trimmed.contains(custodian.email()));
    assertFalse(trimmed.contains(otherCase.email()));
    assertTrue(trimmed.stream().anyMatch(e -> e.equalsIgnoreCase(otherCase.email())));
  }

  @Test
  void oneResearcherHasNoInstitution() {
    List<UserRow> without = core.users().stream().filter(u -> !u.hasInstitution()).toList();

    assertEquals(List.of(users.get(SearchCorpusCore.NO_INSTITUTION)), without);
    assertEquals(Set.of(UserRoles.RESEARCHER), without.getFirst().roles());
  }

  @Test
  void studiesCoverEachVisibilityAndAStudyWithoutDatasets() {
    Set<Boolean> visibilities =
        core.studies().stream().map(StudyRow::publicVisibility).collect(Collectors.toSet());
    Set<String> studiesWithDatasets =
        core.datasets().stream().map(DatasetRow::studyKey).collect(Collectors.toSet());

    assertEquals(Set.of(true, false), visibilities);
    assertFalse(studiesWithDatasets.contains(SearchCorpusCore.STUDY_WITHOUT_DATASETS));
    assertTrue(studiesWithDatasets.contains(null), "a dataset without a study");
  }

  @Test
  void datasetsCoverAccessManagementApprovalAndDacs() {
    Set<String> access =
        core.datasets().stream().map(DatasetRow::accessManagement).collect(Collectors.toSet());
    Set<Boolean> controlledApprovals =
        core.datasets().stream()
            .filter(d -> "controlled".equals(d.accessManagement()))
            .map(DatasetRow::dacApproval)
            .collect(Collectors.toSet());
    Set<String> dacsWithDatasets =
        core.datasets().stream().map(DatasetRow::dacKey).collect(Collectors.toSet());

    assertEquals(new HashSet<>(Arrays.asList("controlled", "open", "external", null)), access);
    assertEquals(new HashSet<>(Arrays.asList(true, false, null)), controlledApprovals);
    assertTrue(dacsWithDatasets.contains(null), "a dataset without a DAC");
    assertFalse(dacsWithDatasets.contains(SearchCorpusCore.DAC_WITHOUT_DATASETS));
    assertEquals(
        Set.of(SearchCorpusCore.MEMBER_OF_DAC_WITHOUT_DATASETS),
        dacs.get(SearchCorpusCore.DAC_WITHOUT_DATASETS).memberKeys());
    assertFalse(
        dacs.get(SearchCorpusCore.DAC_B)
            .memberKeys()
            .contains(SearchCorpusCore.MEMBER_OF_DAC_WITHOUT_DATASETS));
    // The approval rule needs published rows: a row in no index tests nothing.
    assertTrue(
        core.datasets().stream()
            .filter(d -> !Boolean.TRUE.equals(d.dacApproval()) && d.dacKey() != null)
            .allMatch(d -> d.publication() == Publication.PUBLISHED));
  }

  @Test
  void thePublicationSetsDisagree() {
    Set<Publication> used =
        core.datasets().stream().map(DatasetRow::publication).collect(Collectors.toSet());

    assertEquals(Set.of(Publication.values()), used);
    // deleteIndex logs a database error and goes on, so no set holds another: the core has each
    // of the eight combinations of a document, indexed_date and index_confirmed_date.
    Set<Integer> withDocument = core.aliasesWithDocument();
    Set<Integer> withIndexedDate = core.aliasesWithIndexedDate();
    Set<Integer> withConfirmedDate = core.aliasesWithIndexConfirmedDate();
    Set<List<Boolean>> combinations =
        core.datasets().stream()
            .map(DatasetRow::alias)
            .map(
                alias ->
                    List.of(
                        withDocument.contains(alias),
                        withIndexedDate.contains(alias),
                        withConfirmedDate.contains(alias)))
            .collect(Collectors.toSet());
    assertEquals(8, combinations.size());
  }

  /**
   * The publication check of production reports for each dataset what its {@link Publication} says,
   * so the corpus cannot drift from the check's cases.
   */
  @Test
  void theCheckReportsEachPublicationAsItSays() {
    List<String> documentIds = core.aliasesWithDocument().stream().map(String::valueOf).toList();
    Set<Integer> withIndexedDate = core.aliasesWithIndexedDate();
    Set<Integer> withConfirmedDate = core.aliasesWithIndexConfirmedDate();
    List<IndexState> states =
        core.datasets().stream()
            .map(
                d ->
                    new IndexState(
                        d.alias(),
                        withIndexedDate.contains(d.alias()),
                        withConfirmedDate.contains(d.alias()),
                        false))
            .toList();
    Map<Disagreement, List<Integer>> expected = new EnumMap<>(Disagreement.class);
    core.datasets().stream()
        .filter(d -> d.publication().disagreement() != null)
        .sorted(Comparator.comparingInt(DatasetRow::alias))
        .forEach(
            d ->
                expected
                    .computeIfAbsent(d.publication().disagreement(), k -> new ArrayList<>())
                    .add(d.alias()));

    PublicationCheck check = PublicationCheck.of(new DocumentScan(documentIds, null), states);

    assertTrue(check.complete());
    assertEquals(expected, check.disagreements());
    assertEquals(
        EnumSet.complementOf(EnumSet.of(Disagreement.DOCUMENT_WITHOUT_DATASET)),
        EnumSet.copyOf(check.disagreements().keySet()));
  }

  @Test
  void aStudyDescriptionHoldsAnIdentifierAnEmailAndAUrl() {
    String description = studies.get(SearchCorpusCore.STUDY_PUBLIC).description();

    assertTrue(description.contains(core.datasets().getFirst().identifier()), description);
    assertTrue(description.contains("help@corpus.invalid"), description);
    assertTrue(description.contains("https://corpus.invalid/"), description);
  }

  @Test
  void thePublicStudyHasEachAssetKind() {
    Set<AssetKind> kinds =
        assetsOf(SearchCorpusCore.STUDY_PUBLIC).map(AssetRow::kind).collect(Collectors.toSet());

    assertEquals(EnumSet.allOf(AssetKind.class), kinds);
    assertEquals(
        Set.copyOf(StudyAssets.PROMOTED_KEYS),
        Arrays.stream(AssetKind.values()).map(AssetKind::propertyKey).collect(Collectors.toSet()));
  }

  /**
   * Two assets of each kind on the public study hold different values of each filtered field, so a
   * filter keeps one asset and drops another, and one asset of the kind there lacks it, so a range
   * keeps no row without a value.
   */
  @Test
  void eachFilteredFieldHasTwoValuesAndAnAbsence() {
    for (AssetKind kind : AssetKind.values()) {
      List<JsonObject> entries =
          assetsOf(SearchCorpusCore.STUDY_PUBLIC)
              .filter(a -> a.kind() == kind)
              .map(a -> JsonParser.parseString(a.entry()).getAsJsonObject())
              .toList();
      for (String field : kind.filteredFields()) {
        // Without regard to case, so that two values differ for a "contains" key too. Each asset's
        // values stay one set: two values in one asset's list cannot tell two assets apart.
        List<Set<String>> values =
            entries.stream()
                .map(
                    e ->
                        values(e, field).stream()
                            .map(v -> v.toLowerCase(Locale.ROOT))
                            .collect(Collectors.toSet()))
                .toList();
        long distinct = values.stream().filter(v -> !v.isEmpty()).distinct().count();

        assertTrue(distinct >= 2, kind + " " + field);
        assertTrue(values.stream().anyMatch(Set::isEmpty), kind + " " + field);
      }
    }
  }

  /**
   * The data use keys read the codes of the summary that the server derives from {@code dataUse}
   * (registry section 4, DT-4689): two assets of each kind with a data use on the public study have
   * different primary codes and different secondary codes, and one asset there has none.
   */
  @Test
  void eachDataUseKeyHasTwoValuesAndAnAbsence() {
    // The mock leaves the ontology DAO null, so a DS code would be lost without an error: only
    // diseaseRestrictions reads the ontology, and no entry may have it.
    for (AssetRow asset : core.assets()) {
      JsonElement dataUse = JsonParser.parseString(asset.entry()).getAsJsonObject().get("dataUse");
      assertFalse(
          dataUse != null && dataUse.getAsJsonObject().has("diseaseRestrictions"), asset.key());
    }
    TranslationUtil translator = new TranslationUtil(mock(Jdbi.class));
    for (AssetKind kind : AssetKind.values()) {
      if (!kind.hasDataUse()) {
        continue;
      }
      List<DataUseSummary> summaries =
          assetsOf(SearchCorpusCore.STUDY_PUBLIC)
              .filter(a -> a.kind() == kind)
              .map(a -> JsonParser.parseString(a.entry()).getAsJsonObject().get("dataUse"))
              .map(d -> d == null ? null : GsonUtil.getInstance().fromJson(d, DataUse.class))
              .map(translator::translateSummary)
              .toList();
      for (Function<DataUseSummary, List<DataUseTerm>> terms :
          List.<Function<DataUseSummary, List<DataUseTerm>>>of(
              DataUseSummary::getPrimary, DataUseSummary::getSecondary)) {
        List<Set<String>> codes =
            summaries.stream()
                .map(s -> terms.apply(s) == null ? List.<DataUseTerm>of() : terms.apply(s))
                .map(t -> t.stream().map(DataUseTerm::getCode).collect(Collectors.toSet()))
                .toList();

        assertTrue(codes.stream().filter(c -> !c.isEmpty()).distinct().count() >= 2, kind.name());
        assertTrue(codes.stream().anyMatch(Set::isEmpty), kind.name());
      }
    }
  }

  /**
   * Consent would accept each entry with a data use, so a loaded corpus holds valid assets. The
   * validator must check each such kind: it returns nothing for a list it does not check.
   */
  @Test
  void eachAccessManagementAndDataUseIsValid() {
    for (AssetKind kind : AssetKind.values()) {
      if (!kind.hasDataUse()) {
        continue;
      }
      List<Object> openWithAPrimary =
          List.of(Map.of("accessManagement", "open", "dataUse", Map.of("generalUse", true)));
      assertFalse(
          AssetDataUse.violations(kind.propertyKey(), openWithAPrimary, List.of()).isEmpty(),
          kind.name());
      for (StudyRow study : core.studies()) {
        List<Object> entries =
            assetsOf(study.key())
                .filter(a -> a.kind() == kind)
                .<Object>map(a -> GsonUtil.getInstance().fromJson(a.entry(), Map.class))
                .toList();

        assertEquals(
            List.of(),
            AssetDataUse.violations(kind.propertyKey(), entries, List.of()),
            study.key());
      }
    }
  }

  @Test
  void theOtherStudiesHaveAssets() {
    Set<AssetKind> privateKinds =
        assetsOf(SearchCorpusCore.STUDY_PRIVATE).map(AssetRow::kind).collect(Collectors.toSet());

    assertEquals(Set.of(AssetKind.MODELS, AssetKind.PUBLICATIONS), privateKinds);
    assertTrue(privateKinds.stream().anyMatch(k -> k.table() != null), "a kind with a table");
    assertTrue(privateKinds.stream().anyMatch(k -> k.table() == null), "a kind without");
    assertEquals(1, assetsOf(SearchCorpusCore.STUDY_WITHOUT_DATASETS).count());
  }

  /** The sync gives out the record ids, so an entry with one would claim a row of no study. */
  @Test
  void noEntryHasARecordId() {
    for (AssetRow asset : core.assets()) {
      JsonObject entry = JsonParser.parseString(asset.entry()).getAsJsonObject();
      for (String id : List.of("modelId", "workspaceId", "biospecimenId")) {
        assertFalse(entry.has(id), asset.key());
      }
    }
  }

  @Test
  void anAssetDescriptionHoldsAnIdentifierAnEmailAndAUrl() {
    String description =
        JsonParser.parseString(core.assets().getFirst().entry())
            .getAsJsonObject()
            .get("description")
            .getAsString();

    assertTrue(description.contains(core.datasets().getFirst().identifier()), description);
    assertTrue(description.contains("models@corpus.invalid"), description);
    assertTrue(description.contains("https://corpus.invalid/"), description);
  }

  /** The core has one original DAR in each state; the bulk adds its own (SearchCorpusBulkTest). */
  @Test
  void eachDarStateHasOneOriginalDar() {
    Map<String, DarState> states = core.darStates();

    assertEquals(DarState.values().length, states.keySet().stream().filter(k -> isCore(k)).count());
    for (DarState state : DarState.values()) {
      assertEquals(state, states.get(SearchCorpusCore.darKey(state)), state.name());
    }
  }

  /**
   * Each researcher of a DAR has only the Researcher role, so no role lets them see each study and
   * the visibility check of a DAR applies to them. Each has an institution, which a library card
   * needs. Each core DAR has a researcher of its own; a bulk researcher may have several DARs.
   */
  @Test
  void eachDarHasItsOwnResearcher() {
    Set<String> coreResearchers =
        core.dars().stream()
            .filter(d -> d.parentKey() == null && isCore(d.key()))
            .map(DarRow::researcherKey)
            .collect(Collectors.toSet());

    assertEquals(DarState.values().length, coreResearchers.size());
    assertTrue(coreResearchers.stream().allMatch(k -> isCore(k)));
    for (String key : core.dars().stream().map(DarRow::researcherKey).toList()) {
      assertEquals(Set.of(UserRoles.RESEARCHER), users.get(key).roles(), key);
      assertTrue(users.get(key).hasInstitution(), key);
    }
  }

  /**
   * A researcher may name only a dataset that they can see and that its DAC approved: a controlled,
   * approved dataset of a public study or of none. It is published, so a search finds it. A bulk
   * DAR submitted before its study was hidden may name a dataset of a private study: the app checks
   * visibility when a researcher creates a draft, adds datasets to one, or submits, and never
   * after.
   */
  @Test
  void eachDarNamesRequestableDatasets() {
    for (DarRow dar : core.dars()) {
      for (int alias : dar.datasetAliases()) {
        DatasetRow dataset = datasets.get(alias);
        assertEquals("controlled", dataset.accessManagement(), dar.key());
        assertEquals(Boolean.TRUE, dataset.dacApproval(), dar.key());
        assertEquals(Publication.PUBLISHED, dataset.publication(), dar.key());
        boolean hiddenLater = !isCore(dar.key()) && dar.submittedDaysAgo() != null;
        assertTrue(
            dataset.studyKey() == null
                || studies.get(dataset.studyKey()).publicVisibility()
                || hiddenLater,
            dar.key());
      }
    }
  }

  @Test
  void aDarSpansTwoDacs() {
    assertTrue(
        core.dars().stream()
            .anyMatch(
                d ->
                    d.datasetAliases().stream()
                            .map(a -> datasets.get(a).dacKey())
                            .collect(Collectors.toSet())
                            .size()
                        > 1));
  }

  /**
   * A draft and a canceled DAR have no elections, and only a chair casts the final vote of an
   * election, so each dataset of a decided DAR has a DAC with a chair. An expired DAR is an
   * approval past its term, and an approval past its term is expired unless a closeout filed inside
   * the term closed it first.
   */
  @Test
  void theDarFieldsAgreeWithTheirState() {
    Map<String, DarState> states = core.darStates();
    for (DarRow dar : core.dars()) {
      DarState state = states.get(dar.key());
      if (dar.submittedDaysAgo() == null || dar.canceled()) {
        assertNull(dar.approved(), dar.key());
      }
      assertFalse(dar.submittedDaysAgo() == null && dar.canceled(), dar.key());
      if (dar.approved() != null) {
        for (int alias : dar.datasetAliases()) {
          assertFalse(dacs.get(datasets.get(alias).dacKey()).chairKeys().isEmpty(), dar.key());
        }
      }
      boolean pastTerm =
          dar.submittedDaysAgo() != null && dar.submittedDaysAgo() >= SearchCorpus.TERM_DAYS;
      boolean approved = Boolean.TRUE.equals(dar.approved());
      if (state == DarState.EXPIRED) {
        assertTrue(approved && pastTerm, dar.key());
      }
      if (dar.parentKey() == null && approved && pastTerm) {
        assertTrue(state == DarState.EXPIRED || state == DarState.CLOSED_OUT, dar.key());
      }
      assertEquals(dar.parentKey() != null, dar.signingOfficialKey() != null, dar.key());
    }
  }

  /**
   * A closeout is a submitted progress report on the approved DAR of its researcher, with no
   * election, newer than its parent and inside the parent's term, so it ends the access before the
   * term does (DarMetricsDAO.EXPIRATIONS). It names each dataset of the collection
   * (DataAccessRequestService replaces the selection with findDatasetIdsByCollectionId). Its
   * signing official shares the researcher's institution. A collection has one closeout at most
   * (DataAccessRequestService rejects a second), and the core has one.
   */
  @Test
  void theCloseoutClosesAnApprovedDarInsideItsTerm() {
    List<DarRow> closeouts = core.dars().stream().filter(d -> d.parentKey() != null).toList();

    assertEquals(
        List.of(dars.get(SearchCorpusCore.CLOSEOUT)),
        closeouts.stream().filter(c -> isCore(c.key())).toList());
    assertEquals(
        SearchCorpusCore.darKey(DarState.CLOSED_OUT),
        dars.get(SearchCorpusCore.CLOSEOUT).parentKey());
    assertEquals(closeouts.size(), closeouts.stream().map(DarRow::parentKey).distinct().count());
    for (DarRow closeout : closeouts) {
      DarRow parent = dars.get(closeout.parentKey());
      assertNull(parent.parentKey(), closeout.key());
      assertEquals(parent.researcherKey(), closeout.researcherKey());
      assertEquals(parent.datasetAliases(), closeout.datasetAliases());
      assertEquals(Boolean.TRUE, parent.approved());
      assertNotNull(closeout.submittedDaysAgo());
      assertTrue(closeout.submittedDaysAgo() < parent.submittedDaysAgo(), closeout.key());
      assertTrue(parent.submittedDaysAgo() - closeout.submittedDaysAgo() < SearchCorpus.TERM_DAYS);
      assertFalse(closeout.canceled());
      assertNull(closeout.approved());
      UserRow official = users.get(closeout.signingOfficialKey());
      assertTrue(official.roles().contains(UserRoles.SIGNINGOFFICIAL), closeout.key());
      assertTrue(official.hasInstitution());
    }
  }

  /**
   * The state of a DAR with a closeout: closed out when the closeout comes inside the term, on the
   * parent's own day too (the app does not require a closeout to be newer than its DAR), even on an
   * approval now past its term. A closeout filed when the term ends or later leaves the DAR expired
   * (DarMetricsDAO.EXPIRATIONS: closeout_date < term_end). The approval queries drop a collection
   * on any submitted closeout either way.
   */
  @ParameterizedTest
  @CsvSource({"60, 60, CLOSED_OUT", "400, 100, CLOSED_OUT", "500, 100, EXPIRED", "365, 0, EXPIRED"})
  void aCloseoutInsideTheTermClosesTheDar(int parentDaysAgo, int closeoutDaysAgo, DarState state) {
    DarRow closedOut = dars.get(SearchCorpusCore.darKey(DarState.CLOSED_OUT));
    DarRow parent =
        new DarRow(
            closedOut.key(),
            closedOut.researcherKey(),
            null,
            closedOut.datasetAliases(),
            parentDaysAgo,
            false,
            true,
            null);
    DarRow closeout = dars.get(SearchCorpusCore.CLOSEOUT);
    DarRow inTerm =
        new DarRow(
            closeout.key(),
            closeout.researcherKey(),
            parent.key(),
            closeout.datasetAliases(),
            closeoutDaysAgo,
            false,
            null,
            closeout.signingOfficialKey());
    SearchCorpus corpus =
        new SearchCorpus(
            core.users(),
            core.dacs(),
            core.studies(),
            core.datasets(),
            core.assets(),
            List.of(parent, inTerm));

    assertEquals(Map.of(parent.key(), state), corpus.darStates());
  }

  /** A core row: no bulk key starts like it. */
  private static boolean isCore(String key) {
    return !key.startsWith(SearchCorpusBulk.KEY_PREFIX);
  }

  private Stream<AssetRow> assetsOf(String studyKey) {
    return assetsByStudy.getOrDefault(studyKey, List.of()).stream();
  }

  /** The text values of a field, by its dotted path: a list gives each element. */
  private static Set<String> values(JsonObject entry, String path) {
    JsonElement value = entry;
    for (String name : path.split("\\.")) {
      value = value != null && value.isJsonObject() ? value.getAsJsonObject().get(name) : null;
    }
    if (value == null || value.isJsonNull()) {
      return Set.of();
    }
    List<JsonElement> elements =
        value.isJsonArray() ? value.getAsJsonArray().asList() : List.of(value);
    return elements.stream().map(JsonElement::getAsString).collect(Collectors.toSet());
  }

  private Set<String> dacKeys(Function<DacRow, Set<String>> keys) {
    return core.dacs().stream().flatMap(d -> keys.apply(d).stream()).collect(Collectors.toSet());
  }

  private static <T, K> Map<K, T> byKey(List<T> rows, Function<T, K> key) {
    return rows.stream().collect(Collectors.toMap(key, Function.identity(), (a, b) -> a));
  }

  private static <T> long distinct(List<T> rows, Function<T, Object> value) {
    return rows.stream().map(value).filter(Objects::nonNull).distinct().count();
  }
}
