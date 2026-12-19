package org.broadinstitute.consent.http.searchcorpus;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetKind;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarState;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.Publication;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;

/**
 * The core of the search corpus: one row for each case that the parity tests need (design section
 * 9.4), written out by hand so that no case depends on chance. It is small enough for the tests of
 * a pull request. Nothing here is random, so two calls give equal corpora.
 */
public final class SearchCorpusCore {

  /** The roles whose combinations the core covers: the roles that the search rules name. */
  public static final List<UserRoles> ROLES =
      List.of(
          UserRoles.ADMIN,
          UserRoles.RESEARCHER,
          UserRoles.SIGNINGOFFICIAL,
          UserRoles.DATASUBMITTER,
          UserRoles.CHAIRPERSON,
          UserRoles.MEMBER);

  /** The first alias of the core. It is far above the aliases that a test database gives out. */
  public static final int FIRST_ALIAS = 900_001;

  public static final String DAC_A = "dac-a";
  public static final String DAC_B = "dac-b";
  public static final String DAC_WITHOUT_DATASETS = "dac-without-datasets";

  /**
   * The DAC of the "broad" library pairs of the search pair catalog: named "Broad DAC", with the
   * {@link DACAutomationRuleType#GRU_V1} rule, so its general research use dataset is eligible for
   * instant approval.
   */
  public static final String DAC_BROAD = "dac-broad";

  public static final String STUDY_PUBLIC = "study-public";
  public static final String STUDY_PRIVATE = "study-private";
  public static final String STUDY_WITHOUT_DATASETS = "study-without-datasets";

  /**
   * A public study in the "broad" library (its data tag), with the data type WGS, whose datasets
   * carry a participant count and a data use with a modifier.
   */
  public static final String STUDY_BROAD = "study-broad";

  /**
   * A study that is not public, created by the admin, whose data custodian is {@link
   * #STUDY_CREATOR}: a study that its custodian did not create and sees only as its custodian.
   */
  public static final String STUDY_IN_CUSTODY = "study-in-custody";

  /**
   * The studies of the text search cases (DT-3856, comment of 2026-12-16, design section 7), one
   * for each value that the PostgreSQL text match may treat differently from ES. Each holds its
   * value in the study description and has one open dataset, so a search text finds the dataset
   * through the description of its study.
   */
  public static final String STUDY_LONG_VALUE = "study-text-long-value";

  public static final String STUDY_REPEATED_WORD = "study-text-repeated-word";
  public static final String STUDY_LONG_WORD = "study-text-long-word";
  public static final String STUDY_SCIENTIFIC_NOTATION = "study-text-scientific-notation";
  public static final String STUDY_WITHOUT_ACCENT = "study-text-without-accent";
  public static final String STUDY_WITH_ACCENT = "study-text-with-accent";

  /** The number of words in the description of {@link #STUDY_LONG_VALUE}. */
  public static final int LONG_VALUE_WORDS = 16_400;

  /** The word that ends the description of {@link #STUDY_LONG_VALUE}, and nothing else holds. */
  public static final String LONG_VALUE_LAST_WORD = "endmarker";

  /** The number of times that the description of {@link #STUDY_REPEATED_WORD} holds the word. */
  public static final int REPEATED_WORD_TIMES = 300;

  /** The occurrence of the repeated word that the phrase "kidney cortex" starts. */
  public static final int REPEATED_WORD_PHRASE_AT = 256;

  /**
   * A word of 2,100 bytes. PostgreSQL skips a word of more than 2,047 bytes (2,046 on 18.6), so
   * only a word above both limits shows the skip on every version. It is ASCII, so its length in
   * bytes equals its length in characters.
   */
  public static final String LONG_WORD = "w".repeat(2100);

  /** The tag and institution name of the "broad" library (SearchLibraries). */
  public static final String BROAD_INSTITUTE = "The Broad Institute of MIT and Harvard";

  /** A user with no role who created {@link #STUDY_PRIVATE}. */
  public static final String STUDY_CREATOR = "study-creator";

  /** A user with no role who created one dataset of {@link #STUDY_PRIVATE}. */
  public static final String DATASET_CREATOR = "dataset-creator";

  /** A user with no role whose email is a data custodian email of {@link #STUDY_PRIVATE}. */
  public static final String CUSTODIAN = "custodian";

  /**
   * A user with no role whose email differs from a custodian email of {@link #STUDY_PRIVATE} in
   * case only. The custodian rule compares with regard to case, so this user is no custodian.
   */
  public static final String CUSTODIAN_IN_ANOTHER_CASE = "custodian-in-another-case";

  /**
   * A Chairperson of DAC A who created a dataset of the public study, so a chair has data of their
   * own (the submissions pairs of the search pair catalog).
   */
  public static final String CHAIR_DATASET_CREATOR = "chair-dataset-creator";

  /** A Member whose only DAC reviews no dataset, so no hidden study is theirs to see. */
  public static final String MEMBER_OF_DAC_WITHOUT_DATASETS = "member-of-dac-without-datasets";

  public static final String NO_INSTITUTION = "researcher-without-institution";

  /**
   * The signing official of the closeout. Each user with an institution shares one, so this user is
   * at the institution of each researcher of a DAR.
   */
  public static final String SIGNING_OFFICIAL = roleUserKey(Set.of(UserRoles.SIGNINGOFFICIAL));

  /** The closeout of the {@link DarState#CLOSED_OUT} DAR. */
  public static final String CLOSEOUT = "dar-closeout";

  /** The submission age of the DARs whose age decides nothing. */
  private static final int RECENT_DAYS = 30;

  private static final String CONTROLLED = "controlled";

  private SearchCorpusCore() {}

  public static SearchCorpus build() {
    List<UserRow> users = new ArrayList<>();
    Set<String> chairsOfA = new LinkedHashSet<>();
    Set<String> membersOfB = new LinkedHashSet<>();
    // One user for each subset of ROLES, the empty subset included. A Chairperson chairs DAC A and
    // a Member is a member of DAC B, so a user with both roles has them in two DACs.
    for (int mask = 0; mask < 1 << ROLES.size(); mask++) {
      Set<UserRoles> roles = EnumSet.noneOf(UserRoles.class);
      for (int bit = 0; bit < ROLES.size(); bit++) {
        if ((mask & 1 << bit) != 0) {
          roles.add(ROLES.get(bit));
        }
      }
      String key = roleUserKey(roles);
      users.add(user(key, roles, true));
      if (roles.contains(UserRoles.CHAIRPERSON)) {
        chairsOfA.add(key);
      }
      if (roles.contains(UserRoles.MEMBER)) {
        membersOfB.add(key);
      }
    }
    for (String key :
        List.of(STUDY_CREATOR, DATASET_CREATOR, CUSTODIAN, CUSTODIAN_IN_ANOTHER_CASE)) {
      users.add(user(key, Set.of(), true));
    }
    users.add(user(CHAIR_DATASET_CREATOR, Set.of(UserRoles.CHAIRPERSON), true));
    chairsOfA.add(CHAIR_DATASET_CREATOR);
    users.add(user(MEMBER_OF_DAC_WITHOUT_DATASETS, Set.of(UserRoles.MEMBER), true));
    users.add(user(NO_INSTITUTION, Set.of(UserRoles.RESEARCHER), false));
    for (DarState state : DarState.values()) {
      users.add(user(researcherKey(state), Set.of(UserRoles.RESEARCHER), true));
    }

    List<DacRow> dacs =
        List.of(
            new DacRow(DAC_A, "Corpus DAC A", chairsOfA, Set.of()),
            new DacRow(DAC_B, "Corpus DAC B", Set.of(), membersOfB),
            new DacRow(
                DAC_WITHOUT_DATASETS,
                "Corpus DAC without datasets",
                Set.of(),
                Set.of(MEMBER_OF_DAC_WITHOUT_DATASETS)),
            new DacRow(
                DAC_BROAD, "Broad DAC", Set.of(), Set.of(), Set.of(DACAutomationRuleType.GRU_V1)));

    String admin = roleUserKey(Set.of(UserRoles.ADMIN));
    List<StudyRow> studies =
        List.of(
            // The description holds the text that a search box splits in its own way: an
            // identifier, an email address and a URL (design section 9.4).
            new StudyRow(
                STUDY_PUBLIC,
                "Corpus public study",
                "Follows %s. Contact help@%s or see https://corpus.invalid/study?id=1."
                    .formatted(
                        Dataset.parseAliasToIdentifier(FIRST_ALIAS), SearchCorpus.EMAIL_DOMAIN),
                true,
                admin,
                List.of()),
            // The custodian rule trims the stored email and compares with regard to case
            // (DatasetService.isCreatorOrCustodian). The first email has spaces around it and
            // matches its user; the second differs from its user's in case and does not.
            new StudyRow(
                STUDY_PRIVATE,
                "Corpus private study",
                "A study that is not public.",
                false,
                STUDY_CREATOR,
                List.of(
                    "  corpus-%s@%s ".formatted(CUSTODIAN, SearchCorpus.EMAIL_DOMAIN),
                    "Corpus-%s@Corpus.INVALID".formatted(CUSTODIAN_IN_ANOTHER_CASE))),
            new StudyRow(
                STUDY_WITHOUT_DATASETS,
                "Corpus study without datasets",
                "A public study with no dataset.",
                true,
                admin,
                List.of()),
            new StudyRow(
                STUDY_IN_CUSTODY,
                "Corpus study in custody",
                "A study that is not public, kept by a custodian who did not create it.",
                false,
                admin,
                List.of("corpus-%s@%s".formatted(STUDY_CREATOR, SearchCorpus.EMAIL_DOMAIN))),
            new StudyRow(
                STUDY_BROAD,
                "Corpus branded study",
                "A public study of a branded library.",
                true,
                admin,
                List.of(),
                List.of("WGS"),
                List.of(BROAD_INSTITUTE)),
            textStudy(STUDY_LONG_VALUE, longValue()),
            textStudy(STUDY_REPEATED_WORD, repeatedWord()),
            textStudy(STUDY_LONG_WORD, "before " + LONG_WORD + " after"),
            textStudy(STUDY_SCIENTIFIC_NOTATION, "1e3cell count"),
            textStudy(STUDY_WITHOUT_ACCENT, "Jose"),
            textStudy(STUDY_WITH_ACCENT, "Jos\u00e9"));

    List<DatasetRow> datasets = new ArrayList<>();
    // A published, approved, controlled dataset of each study in each DAC.
    for (String study : List.of(STUDY_PUBLIC, STUDY_PRIVATE)) {
      for (String dac : List.of(DAC_A, DAC_B)) {
        add(datasets, study, dac, admin, CONTROLLED, true, Publication.PUBLISHED);
      }
    }
    add(datasets, STUDY_PRIVATE, DAC_B, DATASET_CREATOR, CONTROLLED, true, Publication.PUBLISHED);
    add(datasets, null, DAC_A, admin, CONTROLLED, true, Publication.PUBLISHED);
    // Controlled datasets without approval: not decided, and denied. Registration publishes a
    // dataset before its DAC decides, so both are published.
    add(datasets, STUDY_PUBLIC, DAC_A, admin, CONTROLLED, null, Publication.PUBLISHED);
    add(datasets, STUDY_PUBLIC, DAC_A, admin, CONTROLLED, false, Publication.PUBLISHED);
    add(datasets, STUDY_PUBLIC, DAC_A, admin, CONTROLLED, true, Publication.UNPUBLISHED);
    // Datasets without a DAC, and one without the access management property.
    add(datasets, STUDY_PUBLIC, null, admin, "open", null, Publication.PUBLISHED);
    add(datasets, STUDY_PUBLIC, null, admin, "external", null, Publication.PUBLISHED);
    add(datasets, STUDY_PUBLIC, DAC_A, admin, null, true, Publication.PUBLISHED);
    // The differences of the publication check.
    for (Publication difference :
        List.of(
            Publication.INDEXED_WITHOUT_DOCUMENT,
            Publication.DOCUMENT_WITHOUT_INDEXED_DATE,
            Publication.CONFIRMED_WITHOUT_INDEXED_DATE,
            Publication.INDEXED_UNCONFIRMED,
            Publication.CONFIRMED_WITHOUT_DOCUMENT,
            Publication.DATES_WITHOUT_DOCUMENT)) {
      add(datasets, STUDY_PUBLIC, DAC_A, admin, CONTROLLED, true, difference);
    }
    add(
        datasets,
        STUDY_PUBLIC,
        DAC_A,
        CHAIR_DATASET_CREATOR,
        CONTROLLED,
        true,
        Publication.PUBLISHED);
    // The branded study: a general research use dataset with a participant count inside the
    // range of the catalog's participant count filter, which the DAC's rule makes eligible for
    // instant approval, and one whose data use has the NPU modifier and whose count is outside it.
    add(
        datasets,
        STUDY_BROAD,
        DAC_BROAD,
        admin,
        CONTROLLED,
        true,
        Publication.PUBLISHED,
        1000,
        null);
    add(
        datasets,
        STUDY_BROAD,
        DAC_BROAD,
        admin,
        CONTROLLED,
        true,
        Publication.PUBLISHED,
        50,
        "{\"generalUse\":true,\"nonProfitUse\":true}");
    // The study in custody: its custodian sees this dataset only as the custodian.
    add(datasets, STUDY_IN_CUSTODY, DAC_A, admin, CONTROLLED, true, Publication.PUBLISHED);
    // The text search cases: an open dataset for each, without a DAC.
    for (String study :
        List.of(
            STUDY_LONG_VALUE,
            STUDY_REPEATED_WORD,
            STUDY_LONG_WORD,
            STUDY_SCIENTIFIC_NOTATION,
            STUDY_WITHOUT_ACCENT,
            STUDY_WITH_ACCENT)) {
      add(datasets, study, null, admin, "open", null, Publication.PUBLISHED);
    }
    return new SearchCorpus(
        List.copyOf(users),
        dacs,
        studies,
        List.copyOf(datasets),
        List.copyOf(assets()),
        dars(datasets));
  }

  /**
   * The DARs: one original in each state, each by a researcher of its own, so a scope that reads
   * the DARs of a researcher meets one state at a time. A researcher may name only a dataset that
   * they can see and that its DAC approved (DatasetService.findDatasetIdsNotRequestable,
   * DataAccessRequestService.validateRequestDatasetsAreApproved), so each DAR names a controlled,
   * approved, published dataset of the public study. A decided DAR names one of DAC A only: DAC B
   * has no chair to cast the final vote. The submitted DAR names one in each DAC, so the DAC scope
   * of either finds it.
   */
  private static List<DarRow> dars(List<DatasetRow> datasets) {
    int inA = requestable(datasets, DAC_A);
    int inB = requestable(datasets, DAC_B);
    List<Integer> onlyA = List.of(inA);
    // The closeout is newer than its parent and filed inside the parent's term, so it, and not the
    // term, ends the access (DarMetricsDAO.EXPIRATIONS).
    return List.of(
        dar(DarState.DRAFT, onlyA, null, false, null),
        dar(DarState.SUBMITTED, List.of(inA, inB), RECENT_DAYS, false, null),
        dar(DarState.APPROVED, onlyA, RECENT_DAYS, false, true),
        dar(DarState.DENIED, onlyA, RECENT_DAYS, false, false),
        dar(DarState.CANCELED, onlyA, RECENT_DAYS, true, null),
        dar(DarState.CLOSED_OUT, onlyA, 2 * RECENT_DAYS, false, true),
        new DarRow(
            CLOSEOUT,
            researcherKey(DarState.CLOSED_OUT),
            darKey(DarState.CLOSED_OUT),
            onlyA,
            RECENT_DAYS,
            false,
            null,
            SIGNING_OFFICIAL),
        dar(DarState.EXPIRED, onlyA, SearchCorpus.TERM_DAYS + RECENT_DAYS, false, true));
  }

  /** The key of the original DAR in this state. */
  public static String darKey(DarState state) {
    return "dar-" + slug(state);
  }

  /** The key of the researcher of the original DAR in this state. */
  public static String researcherKey(DarState state) {
    return "researcher-" + slug(state);
  }

  private static String slug(DarState state) {
    return state.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  private static DarRow dar(
      DarState state,
      List<Integer> aliases,
      Integer submittedDaysAgo,
      boolean canceled,
      Boolean approved) {
    return new DarRow(
        darKey(state),
        researcherKey(state),
        null,
        aliases,
        submittedDaysAgo,
        canceled,
        approved,
        null);
  }

  /**
   * The alias of the first controlled, approved, published dataset of the public study in a DAC.
   */
  private static int requestable(List<DatasetRow> datasets, String dacKey) {
    return datasets.stream()
        .filter(
            d ->
                STUDY_PUBLIC.equals(d.studyKey())
                    && dacKey.equals(d.dacKey())
                    && CONTROLLED.equals(d.accessManagement())
                    && Boolean.TRUE.equals(d.dacApproval())
                    && d.publication() == Publication.PUBLISHED)
        .findFirst()
        .orElseThrow()
        .alias();
  }

  /**
   * The assets. The public study has three or more entries of each kind: two that give each
   * filtered field (AssetKind#filteredFields) a different value, so a filter keeps one and drops
   * the other, and a third without any filtered field. The asset rules read the study and its
   * datasets, so the public study, with datasets in each scope, carries the cases.
   */
  private static List<AssetRow> assets() {
    List<AssetRow> assets = new ArrayList<>();
    // The description holds the text that a search box splits: an identifier, an email address and
    // a URL. "MIT" is the license that modelLicense "MI" finds only on the server (registry section
    // 4). The second model stores cloud as a lone string, as older registrations do. An open entry
    // can have no primary data use (AssetDataUse), so the fourth model holds the second one.
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.MODELS,
        """
        [{"name": "Corpus model A", "format": "ONNX", "license": "MIT", "cloud": ["GCP", "AWS"],
          "tags": ["genomics", "imaging"], "url": "https://corpus.invalid/models/a",
          "description": "Uses %s. Ask models@corpus.invalid, https://corpus.invalid/m?id=1",
          "maintainer": {"name": "Corpus Maintainer", "email": "maintainer@corpus.invalid"},
          "accessManagement": "controlled",
          "dataUse": {"generalUse": true, "nonProfitUse": true}},
         {"name": "Corpus model B", "format": "PyTorch", "license": "Apache-2.0",
          "cloud": "Azure", "tags": ["Imaging"], "accessManagement": "open",
          "dataUse": {"ethicsApprovalRequired": true}},
         {"name": "Corpus model without filtered fields"},
         {"name": "Corpus model C", "accessManagement": "external",
          "dataUse": {"hmbResearch": true, "collaboratorRequired": true}}]
        """
            .formatted(Dataset.parseAliasToIdentifier(FIRST_ALIAS)));
    // The second workspace stores tools as a lone string, as older registrations do.
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.WORKSPACES,
        """
        [{"name": "Corpus workspace A", "platform": "Terra", "tools": ["Jupyter", "RStudio"],
          "cloud": ["GCP"], "url": "https://corpus.invalid/workspaces/a",
          "accessManagement": "controlled",
          "dataUse": {"generalUse": true, "nonProfitUse": true}},
         {"name": "Corpus workspace B", "platform": "AnVIL", "tools": "Galaxy",
          "cloud": ["AWS", "Azure"], "accessManagement": "external",
          "dataUse": {"hmbResearch": true, "collaboratorRequired": true}},
         {"name": "Corpus workspace without filtered fields"}]
        """);
    // The third has no postMortemInterval and no dateOfCollection. The browser fills both today, so
    // it passes some interval and date filters there and none on the server (registry section 4).
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.BIOSPECIMENS,
        """
        [{"sampleId": "CORPUS-S-1", "donorId": "CORPUS-D-1", "specimenType": "BLOOD",
          "postMortemInterval": {"value": 6, "unit": "HOURS"}, "dateOfCollection": "2021-03-15",
          "optionalDataUse": "General research use"},
         {"sampleId": "CORPUS-S-2", "donorId": "CORPUS-D-2", "specimenType": "TISSUE",
          "postMortemInterval": {"value": 2, "unit": "DAYS"}, "dateOfCollection": "2023-11-02",
          "optionalDataUse": "Disease-specific research"},
         {"sampleId": "CORPUS-S-3"}]
        """);
    // The fourth trial's "suspended" is outside the schema enum and in lower case, and no other
    // trial of the study is suspended: only a filter that ignores case keeps the study for
    // clinicalTrialStatus "Suspended" (registry section 4).
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.CLINICAL_TRIALS,
        """
        [{"title": "Corpus trial A", "registry": "ClinicalTrials.gov", "identifier": "NCT90000001",
          "status": "Recruiting", "phase": "Phase 2", "interventionType": "Drug",
          "startDate": "2020-01-01", "endDate": "2022-12-31", "sponsor": "Corpus Sponsor"},
         {"title": "Corpus trial B", "registry": "ISRCTN", "identifier": "ISRCTN90000002",
          "status": "Completed", "phase": "Phase 3", "interventionType": "Behavioral",
          "startDate": "2023-06-01", "endDate": "2025-06-30"},
         {"title": "Corpus trial without filtered fields"},
         {"title": "Corpus trial in lower case", "status": "suspended"}]
        """);
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.PUBLICATIONS,
        """
        [{"title": "Corpus publication A", "journal": "Corpus Journal of Genomics",
          "access": "Open", "publishedDate": "2021-05-10", "doi": "10.5555/corpus.1",
          "pubmedId": "90000001", "authors": [{"name": "Corpus Author", "orcId": "0000-0000"}]},
         {"title": "Corpus publication B", "journal": "Corpus Reviews", "access": "Restricted",
          "publishedDate": "2024-02-29"},
         {"title": "Corpus publication without filtered fields"},
         {"title": "Corpus publication C", "journal": "Nature Genetics", "access": "Open",
          "publishedDate": "2023-08-21"}]
        """);
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.PRESENTATIONS,
        """
        [{"title": "Corpus presentation A", "event": "Corpus Annual Meeting", "format": "Poster",
          "access": "Open", "date": "2022-09-12",
          "presenter": {"name": "Corpus Presenter", "email": "presenter@corpus.invalid"}},
         {"title": "Corpus presentation B", "event": "Corpus Workshop", "format": "Talk",
          "access": "Restricted", "date": "2024-04-01"},
         {"title": "Corpus presentation without filtered fields"}]
        """);
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.INTELLECTUAL_PROPERTIES,
        """
        [{"title": "Corpus patent", "type": "Patent", "status": "Granted",
          "filingDate": "2019-07-01", "patentNumber": "CORPUS-P-1"},
         {"title": "Corpus copyright", "type": "Copyright", "status": "Pending",
          "filingDate": "2024-01-15"},
         {"title": "Corpus property without filtered fields"}]
        """);
    add(
        assets,
        STUDY_PUBLIC,
        AssetKind.FUNDING_RESOURCES,
        """
        [{"funderName": "Corpus Foundation", "grantNumber": "CORPUS-G-1",
          "startDate": "2020-01-01", "endDate": "2023-12-31"},
         {"funderName": "Corpus Institute", "startDate": "2024-01-01", "endDate": "2026-12-31"},
         {"projectTitle": "Corpus project without filtered fields"}]
        """);
    // The study rules hide the assets of the private study too: one kind with a table and one
    // without. Their values equal some of the public study, so a filter that matches them must
    // still leave them out for a user who cannot see the study.
    add(
        assets,
        STUDY_PRIVATE,
        AssetKind.MODELS,
        """
        [{"name": "Corpus private model", "format": "ONNX", "license": "MIT", "cloud": ["GCP"]}]
        """);
    add(
        assets,
        STUDY_PRIVATE,
        AssetKind.PUBLICATIONS,
        """
        [{"title": "Corpus private publication", "journal": "Corpus Reviews", "access": "Open"}]
        """);
    // An asset row needs a dataset of its study in the scope, so no request returns this one.
    add(
        assets,
        STUDY_WITHOUT_DATASETS,
        AssetKind.FUNDING_RESOURCES,
        """
        [{"funderName": "Corpus Foundation", "startDate": "2021-01-01"}]
        """);
    return assets;
  }

  /** A public study of a text search case, whose description is the value. */
  private static StudyRow textStudy(String key, String description) {
    return new StudyRow(
        key,
        "Corpus " + key.replace('-', ' '),
        description,
        true,
        roleUserKey(Set.of(UserRoles.ADMIN)),
        List.of());
  }

  /** {@link #LONG_VALUE_WORDS} words, the last of them {@link #LONG_VALUE_LAST_WORD}. */
  private static String longValue() {
    return String.join(" ", Collections.nCopies(LONG_VALUE_WORDS - 1, "filler"))
        + " "
        + LONG_VALUE_LAST_WORD;
  }

  /**
   * "kidney" {@link #REPEATED_WORD_TIMES} times, with the word "cortex" after the {@link
   * #REPEATED_WORD_PHRASE_AT}th, so only that one starts the phrase "kidney cortex".
   */
  private static String repeatedWord() {
    List<String> words = new ArrayList<>();
    for (int i = 1; i <= REPEATED_WORD_TIMES; i++) {
      words.add("kidney");
      if (i == REPEATED_WORD_PHRASE_AT) {
        words.add("cortex");
      }
    }
    return String.join(" ", words);
  }

  /** The key of the core user with exactly these roles of {@link #ROLES}. */
  public static String roleUserKey(Set<UserRoles> roles) {
    if (roles.isEmpty()) {
      return "roles-none";
    }
    StringBuilder key = new StringBuilder("roles");
    ROLES.stream().filter(roles::contains).forEach(r -> key.append('-').append(r.name()));
    return key.toString().toLowerCase(Locale.ROOT);
  }

  private static UserRow user(String key, Set<UserRoles> roles, boolean hasInstitution) {
    String email = "corpus-%s@%s".formatted(key, SearchCorpus.EMAIL_DOMAIN);
    return new UserRow(key, email, "Corpus " + key, Set.copyOf(roles), hasInstitution);
  }

  /** Adds each entry of a JSON array, in its order, with the key study-kind-position. */
  private static void add(List<AssetRow> assets, String studyKey, AssetKind kind, String json) {
    List<JsonElement> entries = JsonParser.parseString(json).getAsJsonArray().asList();
    for (int position = 0; position < entries.size(); position++) {
      String key = studyKey + "-" + kind.name().toLowerCase(Locale.ROOT) + "-" + position;
      assets.add(new AssetRow(key, studyKey, kind, entries.get(position).toString()));
    }
  }

  private static void add(
      List<DatasetRow> datasets,
      String studyKey,
      String dacKey,
      String creatorKey,
      String accessManagement,
      Boolean dacApproval,
      Publication publication) {
    add(
        datasets,
        studyKey,
        dacKey,
        creatorKey,
        accessManagement,
        dacApproval,
        publication,
        null,
        null);
  }

  private static void add(
      List<DatasetRow> datasets,
      String studyKey,
      String dacKey,
      String creatorKey,
      String accessManagement,
      Boolean dacApproval,
      Publication publication,
      Integer participantCount,
      String dataUse) {
    int alias = FIRST_ALIAS + datasets.size();
    String name = "Corpus dataset " + alias;
    datasets.add(
        new DatasetRow(
            alias,
            name,
            studyKey,
            dacKey,
            creatorKey,
            accessManagement,
            dacApproval,
            publication,
            participantCount,
            dataUse));
  }
}
