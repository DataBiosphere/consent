package org.broadinstitute.consent.http.searchcorpus;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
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

  public static final String STUDY_PUBLIC = "study-public";
  public static final String STUDY_PRIVATE = "study-private";
  public static final String STUDY_VISIBILITY_UNSET = "study-visibility-unset";
  public static final String STUDY_WITHOUT_DATASETS = "study-without-datasets";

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

  /** A Member whose only DAC reviews no dataset, so no hidden study is theirs to see. */
  public static final String MEMBER_OF_DAC_WITHOUT_DATASETS = "member-of-dac-without-datasets";

  public static final String NO_INSTITUTION = "researcher-without-institution";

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
    users.add(user(MEMBER_OF_DAC_WITHOUT_DATASETS, Set.of(UserRoles.MEMBER), true));
    users.add(user(NO_INSTITUTION, Set.of(UserRoles.RESEARCHER), false));

    List<DacRow> dacs =
        List.of(
            new DacRow(DAC_A, "Corpus DAC A", chairsOfA, Set.of()),
            new DacRow(DAC_B, "Corpus DAC B", Set.of(), membersOfB),
            new DacRow(
                DAC_WITHOUT_DATASETS,
                "Corpus DAC without datasets",
                Set.of(),
                Set.of(MEMBER_OF_DAC_WITHOUT_DATASETS)));

    String admin = roleUserKey(Set.of(UserRoles.ADMIN));
    List<StudyRow> studies =
        List.of(
            // The description holds the text that a search box splits in its own way: an
            // identifier, an email address and a URL (design section 9.4).
            new StudyRow(
                STUDY_PUBLIC,
                "Corpus public study",
                "Follows DUOS-%06d. Contact help@%s or see https://corpus.invalid/study?id=1."
                    .formatted(FIRST_ALIAS, SearchCorpus.EMAIL_DOMAIN),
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
                STUDY_VISIBILITY_UNSET,
                "Corpus study without a visibility value",
                "A study that never set its visibility.",
                null,
                admin,
                List.of()),
            new StudyRow(
                STUDY_WITHOUT_DATASETS,
                "Corpus study without datasets",
                "A public study with no dataset.",
                true,
                admin,
                List.of()));

    List<DatasetRow> datasets = new ArrayList<>();
    // A published, approved, controlled dataset of each study in each DAC.
    for (String study : List.of(STUDY_PUBLIC, STUDY_PRIVATE, STUDY_VISIBILITY_UNSET)) {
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
            Publication.INDEXED_UNCONFIRMED)) {
      add(datasets, STUDY_PUBLIC, DAC_A, admin, CONTROLLED, true, difference);
    }
    return new SearchCorpus(List.copyOf(users), dacs, studies, List.copyOf(datasets));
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

  private static void add(
      List<DatasetRow> datasets,
      String studyKey,
      String dacKey,
      String creatorKey,
      String accessManagement,
      Boolean dacApproval,
      Publication publication) {
    int alias = FIRST_ALIAS + datasets.size();
    String name = "Corpus dataset " + alias;
    datasets.add(
        new DatasetRow(
            alias, name, studyKey, dacKey, creatorKey, accessManagement, dacApproval, publication));
  }
}
