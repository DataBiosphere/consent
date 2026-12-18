package org.broadinstitute.consent.http.searchcorpus;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.PublicationCheck.Disagreement;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;

/**
 * Synthetic data for the search parity tests (DT-4509; design section 9.4 of
 * docs/plans/elasticsearch-to-postgresql-plan.md). The corpus is plain data: it holds no database
 * ids, and its rows name each other by key, so the same corpus loads into any empty database.
 *
 * <p>A dataset keeps its alias, so its identifier ({@code DUOS-900001}) is the same in each run.
 *
 * @param institutionName the name of the one institution that each user with an institution shares,
 *     or null for the loader's default ({@link SearchCorpusLoader#INSTITUTION_NAME})
 */
public record SearchCorpus(
    List<UserRow> users,
    List<DacRow> dacs,
    List<StudyRow> studies,
    List<DatasetRow> datasets,
    List<AssetRow> assets,
    List<DarRow> dars,
    String institutionName) {

  /**
   * A corpus whose one institution has the loader's default name ({@link
   * SearchCorpusLoader#INSTITUTION_NAME}).
   */
  public SearchCorpus(
      List<UserRow> users,
      List<DacRow> dacs,
      List<StudyRow> studies,
      List<DatasetRow> datasets,
      List<AssetRow> assets,
      List<DarRow> dars) {
    this(users, dacs, studies, datasets, assets, dars, null);
  }

  /** A corpus without data access requests, for tests that load none. */
  public SearchCorpus(
      List<UserRow> users,
      List<DacRow> dacs,
      List<StudyRow> studies,
      List<DatasetRow> datasets,
      List<AssetRow> assets) {
    this(users, dacs, studies, datasets, assets, List.of());
  }

  /** A corpus without study assets, for tests that load no assets. */
  public SearchCorpus(
      List<UserRow> users, List<DacRow> dacs, List<StudyRow> studies, List<DatasetRow> datasets) {
    this(users, dacs, studies, datasets, List.of(), List.of());
  }

  /**
   * This corpus, then another: each list holds the rows of this one, then those of the other. The
   * institution name is this one's, or the other's when this one has none.
   */
  public SearchCorpus plus(SearchCorpus other) {
    return new SearchCorpus(
        concat(users, other.users),
        concat(dacs, other.dacs),
        concat(studies, other.studies),
        concat(datasets, other.datasets),
        concat(assets, other.assets),
        concat(dars, other.dars),
        institutionName != null ? institutionName : other.institutionName);
  }

  private static <T> List<T> concat(List<T> first, List<T> second) {
    return Stream.concat(first.stream(), second.stream()).toList();
  }

  /** The email domain of each corpus user. No message can reach a {@code .invalid} address. */
  public static final String EMAIL_DOMAIN = "corpus.invalid";

  /**
   * Where a dataset is published: whether it has a document in Elasticsearch, {@code indexed_date}
   * and {@code index_confirmed_date} (design section 9.4). {@link #disagreement()} is what the
   * publication check ({@link PublicationCheck}) reports for the dataset. Some names here and there
   * differ: each constant names its own three sets, and the check names fewer cases.
   *
   * <p>Only {@link #PUBLISHED} passes the check. The corpus records no removal from the index (a
   * {@code DEINDEXED} audit row), so the check reports {@link #UNPUBLISHED} as {@link
   * Disagreement#NEVER_PUBLISHED}: a dataset an admin may publish, not a broken one. The corpus has
   * no case of {@link Disagreement#DOCUMENT_WITHOUT_DATASET}, a document of no dataset.
   */
  public enum Publication {
    PUBLISHED(true, true, true, null),
    UNPUBLISHED(false, false, false, Disagreement.NEVER_PUBLISHED),
    /** Elasticsearch rejected the write: the date is set and no document exists. */
    INDEXED_WITHOUT_DOCUMENT(false, true, false, Disagreement.INDEXED_WITHOUT_DOCUMENT),
    /** An old document that no row claims. */
    DOCUMENT_WITHOUT_INDEXED_DATE(true, false, false, Disagreement.DOCUMENT_WITHOUT_INDEXED_DATE),
    /**
     * A delete from Elasticsearch failed: {@code deleteIndex} clears {@code indexed_date} first and
     * {@code index_confirmed_date} only after a clean delete. The check reports the document first.
     */
    CONFIRMED_WITHOUT_INDEXED_DATE(true, false, true, Disagreement.DOCUMENT_WITHOUT_INDEXED_DATE),
    /**
     * The write was before {@code index_confirmed_date} existed, or was not confirmed. The check
     * names it for the document that it has.
     */
    INDEXED_UNCONFIRMED(true, true, false, Disagreement.DOCUMENT_NOT_CONFIRMED),
    /**
     * A delete removed the document, but {@code deleteIndex} could not read the database time or
     * clear {@code index_confirmed_date}: it logs the error and goes on. The check names the date
     * it lacks, not the document.
     */
    CONFIRMED_WITHOUT_DOCUMENT(false, false, true, Disagreement.CONFIRMED_WITHOUT_INDEXED_DATE),
    /**
     * A delete removed the document and left both dates: a reindex set {@code indexed_date} and
     * confirmed after the delete cleared the date, or {@code deleteIndex} could clear neither date
     * (it logs each database error and goes on). The check calls it {@link
     * Disagreement#CONFIRMED_WITHOUT_DOCUMENT}, which is not the corpus constant of that name.
     */
    DATES_WITHOUT_DOCUMENT(false, true, true, Disagreement.CONFIRMED_WITHOUT_DOCUMENT);

    private final boolean document;
    private final boolean indexedDate;
    private final boolean indexConfirmedDate;
    private final Disagreement disagreement;

    Publication(
        boolean document,
        boolean indexedDate,
        boolean indexConfirmedDate,
        Disagreement disagreement) {
      this.document = document;
      this.indexedDate = indexedDate;
      this.indexConfirmedDate = indexConfirmedDate;
      this.disagreement = disagreement;
    }

    /** What the publication check reports for a dataset of this state, or null for nothing. */
    public Disagreement disagreement() {
      return disagreement;
    }
  }

  /**
   * @param roles the roles of the user. A user has {@code CHAIRPERSON} or {@code MEMBER} only
   *     through a {@link DacRow} that names the user.
   * @param hasInstitution false for a user without an institution
   */
  public record UserRow(
      String key, String email, String displayName, Set<UserRoles> roles, boolean hasInstitution) {}

  /**
   * @param automationRules the DAC automation rules that the DAC has turned on ({@code
   *     dac_rule_settings}); a rule such as {@link DACAutomationRuleType#GRU_V1} makes a dataset of
   *     the DAC eligible for instant approval when its data use qualifies
   */
  public record DacRow(
      String key,
      String name,
      Set<String> chairKeys,
      Set<String> memberKeys,
      Set<DACAutomationRuleType> automationRules) {
    /** Read-only copies that keep their order, so a cached corpus cannot change between tests. */
    public DacRow {
      chairKeys = Collections.unmodifiableSet(new LinkedHashSet<>(chairKeys));
      memberKeys = Collections.unmodifiableSet(new LinkedHashSet<>(memberKeys));
      automationRules =
          automationRules.isEmpty()
              ? Set.of()
              : Collections.unmodifiableSet(EnumSet.copyOf(automationRules));
    }

    /** A DAC with no automation rule. */
    public DacRow(String key, String name, Set<String> chairKeys, Set<String> memberKeys) {
      this(key, name, chairKeys, memberKeys, Set.of());
    }
  }

  /**
   * @param publicVisibility never null: {@code study.public_visibility} is {@code NOT NULL}
   * @param custodianEmails the data custodian emails, as a submitter typed them
   * @param dataTypes the data types of the study ({@code study.data_types})
   * @param dataTags the tags of the study's {@code data} property, which the branded libraries read
   *     (SearchLibraries); empty for a study without the property
   */
  public record StudyRow(
      String key,
      String name,
      String description,
      boolean publicVisibility,
      String creatorKey,
      List<String> custodianEmails,
      List<String> dataTypes,
      List<String> dataTags) {

    public StudyRow {
      dataTypes = List.copyOf(dataTypes);
      dataTags = List.copyOf(dataTags);
    }

    /** A study without data types and without data tags. */
    public StudyRow(
        String key,
        String name,
        String description,
        boolean publicVisibility,
        String creatorKey,
        List<String> custodianEmails) {
      this(
          key,
          name,
          description,
          publicVisibility,
          creatorKey,
          custodianEmails,
          List.of(),
          List.of());
    }
  }

  /**
   * @param studyKey null for a dataset without a study
   * @param dacKey null for a dataset without a DAC
   * @param accessManagement {@code controlled}, {@code open}, {@code external}, or null for a
   *     dataset without the property
   * @param dacApproval true, false, or null for a dataset that no DAC has decided
   * @param participantCount the {@code # of participants} property, or null for a dataset without
   *     it
   * @param dataUse the {@code data_use} JSON, or null for the loader's default ({@link
   *     SearchCorpusLoader#DATA_USE})
   */
  public record DatasetRow(
      int alias,
      String name,
      String studyKey,
      String dacKey,
      String creatorKey,
      String accessManagement,
      Boolean dacApproval,
      Publication publication,
      Integer participantCount,
      String dataUse) {

    /** A dataset without a participant count, with the default data use. */
    public DatasetRow(
        int alias,
        String name,
        String studyKey,
        String dacKey,
        String creatorKey,
        String accessManagement,
        Boolean dacApproval,
        Publication publication) {
      this(
          alias,
          name,
          studyKey,
          dacKey,
          creatorKey,
          accessManagement,
          dacApproval,
          publication,
          null,
          null);
    }

    public String identifier() {
      return Dataset.parseAliasToIdentifier(alias);
    }
  }

  /**
   * The eight asset lists of a study registration ({@link StudyAssets#PROMOTED_KEYS}), one for each
   * asset tab. The constant name in lower case is the {@code assetType} of the typed search
   * (docs/plans/typed-search-assets-registry.md section 1).
   */
  public enum AssetKind {
    MODELS(
        StudyAssets.MODELS,
        "study_model",
        "format",
        "license",
        "cloud",
        "tags",
        AssetDataUse.ACCESS_MANAGEMENT),
    WORKSPACES(
        StudyAssets.WORKSPACES,
        "study_workspace",
        "tools",
        "platform",
        "cloud",
        AssetDataUse.ACCESS_MANAGEMENT),
    BIOSPECIMENS(
        StudyAssets.BIOSPECIMENS,
        "study_biospecimen",
        "specimenType",
        "postMortemInterval.unit",
        "postMortemInterval.value",
        "dateOfCollection",
        "optionalDataUse"),
    CLINICAL_TRIALS(
        StudyAssets.CLINICAL_TRIALS,
        null,
        "status",
        "phase",
        "interventionType",
        "registry",
        "startDate",
        "endDate"),
    PUBLICATIONS(StudyAssets.PUBLICATIONS, null, "journal", "access", "publishedDate"),
    PRESENTATIONS(StudyAssets.PRESENTATIONS, null, "event", "format", "access", "date"),
    INTELLECTUAL_PROPERTIES(
        StudyAssets.INTELLECTUAL_PROPERTIES, null, "type", "status", "filingDate"),
    FUNDING_RESOURCES(StudyAssets.FUNDING, null, "funderName", "startDate", "endDate");

    private final String propertyKey;
    private final String table;
    private final List<String> filteredFields;

    AssetKind(String propertyKey, String table, String... filteredFields) {
      this.propertyKey = propertyKey;
      this.table = table;
      this.filteredFields = List.of(filteredFields);
    }

    /** The {@code study_property.key} of the list. */
    public String propertyKey() {
      return propertyKey;
    }

    /**
     * The table that StudyAssetRecordSync fills from the entries of the list, or null for a list
     * that lives only in its property.
     */
    public String table() {
      return table;
    }

    /**
     * The entry fields that a row filter key reads (registry section 4), a nested field by its
     * dotted path. {@code startDate} and {@code endDate} are the two fields of one date key. The
     * data use keys are not here: they read codes that the server derives from the entry's {@code
     * dataUse} (see {@link #hasDataUse()}).
     */
    public List<String> filteredFields() {
      return filteredFields;
    }

    /**
     * Whether an entry of the list has a {@code dataUse}, whose summary codes the keys {@code
     * <type>DataUse} ({@code dataUse.primary[].code}) and {@code <type>DataUseModifiers} ({@code
     * dataUse.secondary[].code}) read (registry section 4, DT-4689; {@link AssetDataUse}).
     */
    public boolean hasDataUse() {
      return this == MODELS || this == WORKSPACES;
    }
  }

  /**
   * One entry of an asset list of a study. A loader stores the entries of one study and kind, in
   * the order of this list, as a JSON array in the {@code study_property} row whose key is {@link
   * AssetKind#propertyKey()} (type {@code json}). For a kind with a table, StudyAssetRecordSync
   * then makes a row of each entry: an entry field goes to the column of the same name in snake
   * case ({@code postMortemInterval.value} to {@code post_mortem_interval_value}), and the sync
   * writes the row id back into the entry. The order matters: the planned assets view of the typed
   * search (docs/plans/typed-search-contract.md) keys an entry of a kind without a table by its
   * position ({@code pos:<n>}).
   *
   * @param entry the JSON object of the entry, with the field names of the asset schemas. A field
   *     without a value is absent. It holds no record id: the sync gives those out.
   */
  public record AssetRow(String key, String studyKey, AssetKind kind, String entry) {}

  /**
   * The days of access that an approval gives, from the submission of its own DAR
   * (DataAccessRequest.EXPIRATION_DURATION_MILLIS; 8760 hours in DataAccessRequestDAO and
   * DatasetDAO).
   */
  public static final int TERM_DAYS = 365;

  /**
   * Where the collection of an original DAR stands (docs/ai/dar-lifecycle.md). No column holds it:
   * {@link #darStates()} derives it from the fields of {@link DarRow}, as the app does.
   */
  public enum DarState {
    /**
     * {@code submission_date} is null, the one reliable draft marker
     * (DataAccessRequest.setSubmissionDate).
     */
    DRAFT,
    /** Submitted, with no election: DarCollectionService.determineCollectionStatus. */
    SUBMITTED,
    /**
     * The final vote of each DataAccess election is yes, and the term has not run out: the rule of
     * DataAccessRequestDAO.findApprovedDARsByDatasetId and DatasetDAO.getApprovedDatasets.
     */
    APPROVED,
    /**
     * The final vote of each DataAccess election is no (VoteServiceDAO.updateVotesWithValue), so
     * the approval rules, which need the last final vote to be yes, drop it.
     */
    DENIED,
    /** {@code data.status} is {@code Canceled}: DataAccessRequestDAO.cancelByReferenceIds. */
    CANCELED,
    /**
     * Approved, and a closeout names it as its parent before the term runs out. The approval rules
     * drop the whole collection, and DarMetricsDAO.EXPIRATIONS gives the reason CLOSED_OUT.
     */
    CLOSED_OUT,
    /**
     * Approved, and submitted {@link #TERM_DAYS} or more days ago. No column marks it: the approval
     * rules compare {@code submission_date} with {@code now()}, and
     * DataAccessRequest.setSubmissionDate with the clock.
     */
    EXPIRED
  }

  /**
   * One {@code data_access_request} row. A loader gives each submitted original DAR its own {@code
   * dar_collection}, and a closeout the collection of its parent; a draft has none. It writes a
   * {@code dar_dataset} row for each alias, for a draft too (DataAccessRequestService
   * .insertDraftDataAccessRequest). A closeout names each dataset of its parent, the one original
   * of the collection (DataAccessRequestService replaces the selection with
   * findDatasetIdsByCollectionId). The researcher needs a library card to file a DAR, and the
   * approval rules join {@code library_card}, so the loader gives each researcher one.
   *
   * @param parentKey null for an original DAR; the DAR that a closeout closes
   * @param submittedDaysAgo null for a draft. The approval rules compare {@code submission_date}
   *     with {@code now()}, so a fixed date would expire with time: the loader writes {@code now()}
   *     less this many days.
   * @param canceled true for {@code data.status} {@code Canceled}. A researcher cannot cancel a DAR
   *     with elections (DarCollectionService.cancelDarCollectionAsResearcher), so it has none.
   * @param approved null for a DAR without elections. Otherwise each dataset of the DAR has one
   *     DataAccess election with status {@code Closed} and the votes that the app opens
   *     (DarCollectionServiceDAO.createElectionsForDarByUser, DarCollectionService
   *     .createVotesForAllUsers): a DAC vote for each chair and member of the dataset's DAC, and a
   *     CHAIRPERSON, a FINAL and an AGREEMENT vote for each chair. As
   *     VoteServiceDAO.updateVotesWithValue leaves them, the FINAL vote of one chair carries this
   *     value, so the dataset's DAC needs a chair. The loader dates the election and its votes
   *     after the submission (DarCollectionService.hasCurrentElection) and before any closeout of
   *     the collection, since VoteService rejects a later vote.
   * @param signingOfficialKey for a closeout only: the signing official of {@code
   *     data.closeoutSupplement}, at the institution of the researcher
   *     (DataAccessRequestService.validateCloseoutSigningOfficial). The supplement also needs
   *     reasons (DataAccessRequest.getIsCloseoutProgressReport). A closeout has no election.
   */
  public record DarRow(
      String key,
      String researcherKey,
      String parentKey,
      List<Integer> datasetAliases,
      Integer submittedDaysAgo,
      boolean canceled,
      Boolean approved,
      String signingOfficialKey) {}

  /**
   * The state of each original DAR, by its key. A closeout has none of its own. As in
   * DarMetricsDAO.EXPIRATIONS, a closeout ends the access when it is filed before the term runs
   * out; otherwise the term does. A closeout is a day or more newer than its parent: the loader
   * rejects one that is not, since the election falls between the two.
   */
  public Map<String, DarState> darStates() {
    Map<String, DarRow> byKey =
        dars.stream().collect(Collectors.toUnmodifiableMap(DarRow::key, d -> d));
    Set<String> closedOut =
        dars.stream()
            .filter(c -> c.parentKey() != null && c.signingOfficialKey() != null)
            .filter(c -> c.submittedDaysAgo() != null)
            .filter(
                c -> {
                  Integer parentAge = byKey.get(c.parentKey()).submittedDaysAgo();
                  return parentAge != null && parentAge - c.submittedDaysAgo() < TERM_DAYS;
                })
            .map(DarRow::parentKey)
            .collect(Collectors.toUnmodifiableSet());
    return dars.stream()
        .filter(d -> d.parentKey() == null)
        .collect(
            Collectors.toUnmodifiableMap(DarRow::key, d -> state(d, closedOut.contains(d.key()))));
  }

  private static DarState state(DarRow dar, boolean closedOut) {
    if (dar.submittedDaysAgo() == null) {
      return DarState.DRAFT;
    }
    if (dar.canceled()) {
      return DarState.CANCELED;
    }
    if (dar.approved() == null) {
      return DarState.SUBMITTED;
    }
    if (!dar.approved()) {
      return DarState.DENIED;
    }
    if (closedOut) {
      return DarState.CLOSED_OUT;
    }
    return dar.submittedDaysAgo() >= TERM_DAYS ? DarState.EXPIRED : DarState.APPROVED;
  }

  /** The aliases of the datasets with a document in Elasticsearch. */
  public Set<Integer> aliasesWithDocument() {
    return aliases(p -> p.document);
  }

  /** The aliases of the datasets with {@code indexed_date}. */
  public Set<Integer> aliasesWithIndexedDate() {
    return aliases(p -> p.indexedDate);
  }

  /** The aliases of the datasets with {@code index_confirmed_date}. */
  public Set<Integer> aliasesWithIndexConfirmedDate() {
    return aliases(p -> p.indexConfirmedDate);
  }

  private Set<Integer> aliases(Predicate<Publication> state) {
    return datasets.stream()
        .filter(d -> state.test(d.publication()))
        .map(DatasetRow::alias)
        .collect(Collectors.toUnmodifiableSet());
  }
}
