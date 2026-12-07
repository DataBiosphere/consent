package org.broadinstitute.consent.http.searchcorpus;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Dataset;

/**
 * Synthetic data for the search parity tests (DT-4509; design section 9.4 of
 * docs/plans/elasticsearch-to-postgresql-plan.md). The corpus is plain data: it holds no database
 * ids, and its rows name each other by key, so the same corpus loads into any empty database.
 *
 * <p>A dataset keeps its alias, so its identifier ({@code DUOS-900001}) is the same in each run.
 */
public record SearchCorpus(
    List<UserRow> users, List<DacRow> dacs, List<StudyRow> studies, List<DatasetRow> datasets) {

  /** The email domain of each corpus user. No message can reach a {@code .invalid} address. */
  public static final String EMAIL_DOMAIN = "corpus.invalid";

  /**
   * Where a dataset is published. Only {@link #PUBLISHED} and {@link #UNPUBLISHED} are consistent;
   * the others are the differences of the publication check (design section 9.4).
   */
  public enum Publication {
    PUBLISHED(true, true, true),
    UNPUBLISHED(false, false, false),
    /** Elasticsearch rejected the write: the date is set and no document exists. */
    INDEXED_WITHOUT_DOCUMENT(false, true, false),
    /** An old document that no row claims. */
    DOCUMENT_WITHOUT_INDEXED_DATE(true, false, false),
    /**
     * A delete from Elasticsearch failed: {@code deleteIndex} clears {@code indexed_date} first and
     * {@code index_confirmed_date} only after a clean delete.
     */
    CONFIRMED_WITHOUT_INDEXED_DATE(true, false, true),
    /** The write was before {@code index_confirmed_date} existed, or was not confirmed. */
    INDEXED_UNCONFIRMED(true, true, false),
    /**
     * A delete removed the document, but {@code deleteIndex} could not read the database time or
     * clear {@code index_confirmed_date}: it logs the error and goes on.
     */
    CONFIRMED_WITHOUT_DOCUMENT(false, false, true),
    /**
     * A delete removed the document and left both dates: a reindex set {@code indexed_date} and
     * confirmed after the delete cleared the date, or {@code deleteIndex} could clear neither date
     * (it logs each database error and goes on).
     */
    DATES_WITHOUT_DOCUMENT(false, true, true);

    private final boolean document;
    private final boolean indexedDate;
    private final boolean indexConfirmedDate;

    Publication(boolean document, boolean indexedDate, boolean indexConfirmedDate) {
      this.document = document;
      this.indexedDate = indexedDate;
      this.indexConfirmedDate = indexConfirmedDate;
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
