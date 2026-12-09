package org.broadinstitute.consent.http.searchcorpus;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.PublicationCheck.Disagreement;
import org.broadinstitute.consent.http.models.StudyAssets;

/**
 * Synthetic data for the search parity tests (DT-4509; design section 9.4 of
 * docs/plans/elasticsearch-to-postgresql-plan.md). The corpus is plain data: it holds no database
 * ids, and its rows name each other by key, so the same corpus loads into any empty database.
 *
 * <p>A dataset keeps its alias, so its identifier ({@code DUOS-900001}) is the same in each run.
 */
public record SearchCorpus(
    List<UserRow> users,
    List<DacRow> dacs,
    List<StudyRow> studies,
    List<DatasetRow> datasets,
    List<AssetRow> assets) {

  /** A corpus without study assets, for tests that load no assets. */
  public SearchCorpus(
      List<UserRow> users, List<DacRow> dacs, List<StudyRow> studies, List<DatasetRow> datasets) {
    this(users, dacs, studies, datasets, List.of());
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

  public record DacRow(String key, String name, Set<String> chairKeys, Set<String> memberKeys) {}

  /**
   * @param publicVisibility never null: {@code study.public_visibility} is {@code NOT NULL}
   * @param custodianEmails the data custodian emails, as a submitter typed them
   */
  public record StudyRow(
      String key,
      String name,
      String description,
      boolean publicVisibility,
      String creatorKey,
      List<String> custodianEmails) {}

  /**
   * @param studyKey null for a dataset without a study
   * @param dacKey null for a dataset without a DAC
   * @param accessManagement {@code controlled}, {@code open}, {@code external}, or null for a
   *     dataset without the property
   * @param dacApproval true, false, or null for a dataset that no DAC has decided
   */
  public record DatasetRow(
      int alias,
      String name,
      String studyKey,
      String dacKey,
      String creatorKey,
      String accessManagement,
      Boolean dacApproval,
      Publication publication) {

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
    MODELS(StudyAssets.MODELS, "study_model", "format", "license", "cloud", "tags"),
    WORKSPACES(StudyAssets.WORKSPACES, "study_workspace", "tools", "platform", "cloud"),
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
     * dotted path. {@code startDate} and {@code endDate} are the two fields of one date key.
     */
    public List<String> filteredFields() {
      return filteredFields;
    }
  }

  /**
   * One entry of an asset list of a study. A loader stores the entries of one study and kind, in
   * the order of this list, as a JSON array in the {@code study_property} row whose key is {@link
   * AssetKind#propertyKey()} (type {@code json}). For a kind with a table, StudyAssetRecordSync
   * then makes a row of each entry: an entry field goes to the column of the same name in snake
   * case ({@code postMortemInterval.value} to {@code post_mortem_interval_value}), and the sync
   * writes the row id back into the entry. The order matters: the assets view keys an entry of a
   * kind without a table by its position ({@code pos:<n>}).
   *
   * @param entry the JSON object of the entry, with the field names of the asset schemas. A field
   *     without a value is absent. It holds no record id: the sync gives those out.
   */
  public record AssetRow(String key, String studyKey, AssetKind kind, String entry) {}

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
