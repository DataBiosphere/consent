package org.broadinstitute.consent.http.searchcorpus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.Publication;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;

/**
 * The seeded bulk of the search corpus: many rows of a synthetic mix, so the parity tests also meet
 * the quantity of production (design section 9.4: about 10,000 datasets). The core ({@link
 * SearchCorpusCore}) holds each case; the bulk adds only volume. Its sizes are round parameters,
 * not counts from a production export.
 *
 * <p>A fixed seed drives each draw, in a fixed order, and no output follows the order of a hash
 * set, so a preset gives the same rows in each run and on each JVM. The rows hold no dates. Each
 * key starts with {@link #KEY_PREFIX}, and each alias is {@link #FIRST_ALIAS} or above, so no bulk
 * row collides with a core row. The bulk has no assets and no data access requests yet.
 */
public final class SearchCorpusBulk {

  /**
   * The sizes of a bulk.
   *
   * @param largestDac the datasets of the largest DAC: the widest scope of a DAC user's search. The
   *     bulk gives it exactly this many datasets, and each other DAC fewer.
   */
  public record Parameters(int studies, int datasets, int dacs, int largestDac) {
    public Parameters {
      if (studies < 1
          || datasets < studies
          || dacs < 2
          || largestDac < 1
          || largestDac > datasets) {
        throw new IllegalArgumentException(
            "need studies >= 1, datasets >= studies, dacs >= 2 and 1 <= largestDac <= datasets");
      }
      // The aliases count up from FIRST_ALIAS and must stay an int.
      if (datasets > Integer.MAX_VALUE - FIRST_ALIAS + 1) {
        throw new IllegalArgumentException("too many datasets for an int alias");
      }
      if ((long) (dacs - 1) * (largestDac - 1) < datasets - largestDac) {
        throw new IllegalArgumentException("the other DACs cannot stay below the largest");
      }
    }
  }

  /** The sizes that the tests use. */
  public enum Preset {
    /** Small enough to load into the database in each test run of a pull request. */
    SMALL(new Parameters(20, 200, 10, 80)),
    /** The quantity of production (design section 9.4). */
    LARGE(new Parameters(2_000, 10_000, 50, 2_000)),
    /**
     * Five times production: headroom for growth, so the parity tests can show that a query plan
     * still holds when the data outgrows today's.
     */
    EXTRA_LARGE(new Parameters(10_000, 50_000, 100, 10_000));

    private final Parameters parameters;

    Preset(Parameters parameters) {
      this.parameters = parameters;
    }

    public Parameters parameters() {
      return parameters;
    }
  }

  /** The start of each bulk key. No core key has it. */
  public static final String KEY_PREFIX = "bulk-";

  /**
   * The first alias of the bulk. The core starts at {@link SearchCorpusCore#FIRST_ALIAS}, so it has
   * the aliases up to here for its cases.
   */
  public static final int FIRST_ALIAS = 1_000_001;

  private static final long SEED = 4509;

  /** The words of a study description, so a text search matches some studies and not others. */
  private static final List<String> TOPICS =
      List.of("asthma", "autism", "cancer", "diabetes", "epilepsy", "obesity", "sepsis", "stroke");

  private SearchCorpusBulk() {}

  /** The core and the bulk of a preset: the corpus that a test loads. */
  public static SearchCorpus corpus(Preset preset) {
    return SearchCorpusCore.build().plus(generate(preset.parameters()));
  }

  /**
   * The bulk alone. The mix, in round shares that are synthetic, not measured:
   *
   * <ul>
   *   <li>Users: a data submitter for each ten studies, who creates studies and their datasets, and
   *       for each DAC a chair and two members with that role only.
   *   <li>Studies: four in five public; three in ten name a submitter as data custodian.
   *   <li>Datasets: each study has one, and the others go to studies at random, more to the first
   *       ones, so a few studies are large. One in fifty of those others has no study, so fewer
   *       than one in fifty of all.
   *   <li>DACs: each dataset has one. The first has {@link Parameters#largestDac()}; the others
   *       share the rest, more to the first ones, so DAC sizes are skewed.
   *   <li>Access: 80% controlled, 15% open, 5% external. Of the controlled, 85% approved, 10%
   *       undecided, 5% denied.
   *   <li>Publication: registration publishes a dataset before its DAC decides, so each dataset
   *       that is not approved is published. Of the approved, 90% are published, 9% unpublished
   *       (the publication check reports them as never published, for an admin to decide) and 1% in
   *       a state where the index and the two dates disagree.
   * </ul>
   */
  public static SearchCorpus generate(Parameters parameters) {
    Random random = new Random(SEED);
    List<UserRow> users = new ArrayList<>();
    List<String> submitters = new ArrayList<>();
    for (int i = 1; i <= Math.max(1, parameters.studies() / 10); i++) {
      submitters.add(key("submitter", i));
      users.add(user(key("submitter", i), UserRoles.DATASUBMITTER));
    }
    List<DacRow> dacs = new ArrayList<>();
    for (int i = 1; i <= parameters.dacs(); i++) {
      String dac = key("dac", i);
      Set<String> members = new LinkedHashSet<>(List.of(dac + "-member-1", dac + "-member-2"));
      users.add(user(dac + "-chair", UserRoles.CHAIRPERSON));
      members.forEach(m -> users.add(user(m, UserRoles.MEMBER)));
      dacs.add(new DacRow(dac, "Corpus bulk DAC " + i, Set.of(dac + "-chair"), members));
    }

    List<StudyRow> studies = new ArrayList<>();
    for (int i = 1; i <= parameters.studies(); i++) {
      String topic = TOPICS.get(random.nextInt(TOPICS.size()));
      List<String> custodians =
          random.nextInt(10) < 3
              ? List.of(email(submitters.get(random.nextInt(submitters.size()))))
              : List.of();
      studies.add(
          new StudyRow(
              key("study", i),
              // Concatenation, not %d: a format follows the default locale, which may not use 0-9.
              "Corpus bulk study " + i + " of " + topic,
              "A synthetic study of %s.".formatted(topic),
              random.nextInt(5) > 0,
              submitters.get(random.nextInt(submitters.size())),
              custodians));
    }

    int[] dacSizes = new int[parameters.dacs()];
    dacSizes[0] = parameters.largestDac();
    List<Integer> dacOfDataset = new ArrayList<>(Collections.nCopies(parameters.largestDac(), 0));
    while (dacOfDataset.size() < parameters.datasets()) {
      int dac = 1 + skewed(random, parameters.dacs() - 1);
      while (dacSizes[dac] == parameters.largestDac() - 1) {
        dac = 1 + dac % (parameters.dacs() - 1);
      }
      dacSizes[dac]++;
      dacOfDataset.add(dac);
    }
    // Else the first datasets, one of each study, would all be in the largest DAC.
    Collections.shuffle(dacOfDataset, random);

    List<DatasetRow> datasets = new ArrayList<>();
    for (int i = 0; i < parameters.datasets(); i++) {
      // One of each study, then a skewed draw.
      StudyRow study =
          i < studies.size()
              ? studies.get(i)
              : random.nextInt(50) == 0 ? null : studies.get(skewed(random, studies.size()));
      String creator =
          study != null ? study.creatorKey() : submitters.get(random.nextInt(submitters.size()));
      int access = random.nextInt(20);
      String accessManagement = access < 16 ? "controlled" : access < 19 ? "open" : "external";
      Boolean approval = null;
      if (access < 16) {
        int decision = random.nextInt(20);
        approval = decision < 17 ? Boolean.TRUE : decision < 19 ? null : Boolean.FALSE;
      }
      int alias = FIRST_ALIAS + i;
      datasets.add(
          new DatasetRow(
              alias,
              "Corpus dataset " + alias,
              study == null ? null : study.key(),
              dacs.get(dacOfDataset.get(i)).key(),
              creator,
              accessManagement,
              approval,
              Boolean.TRUE.equals(approval) ? publication(random) : Publication.PUBLISHED));
    }
    return new SearchCorpus(
        List.copyOf(users), List.copyOf(dacs), List.copyOf(studies), List.copyOf(datasets));
  }

  /**
   * The states where the Elasticsearch index and the two dates disagree: each value but {@code
   * PUBLISHED}, which the publication check accepts, and {@code UNPUBLISHED}, which it reports as
   * never published.
   */
  private static final List<Publication> DIFFERENCES =
      Arrays.stream(Publication.values())
          .filter(p -> p != Publication.PUBLISHED && p != Publication.UNPUBLISHED)
          .toList();

  private static Publication publication(Random random) {
    int draw = random.nextInt(100);
    return draw < 90
        ? Publication.PUBLISHED
        : draw < 99 ? Publication.UNPUBLISHED : DIFFERENCES.get(random.nextInt(DIFFERENCES.size()));
  }

  /** A number below n, more often a small one: the square of a uniform draw leans to zero. */
  private static int skewed(Random random, int n) {
    double draw = random.nextDouble();
    return (int) (n * draw * draw);
  }

  private static String key(String kind, int number) {
    return KEY_PREFIX + kind + "-" + number;
  }

  private static String email(String key) {
    return "corpus-%s@%s".formatted(key, SearchCorpus.EMAIL_DOMAIN);
  }

  private static UserRow user(String key, UserRoles role) {
    return new UserRow(key, email(key), "Corpus " + key, Set.of(role), true);
  }
}
