package org.broadinstitute.consent.http.searchcorpus;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetKind;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarRow;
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
 * set, so a preset gives the same rows in each run and on each JVM. No row holds a date relative to
 * today (a DAR holds its age in days; an asset's dates are fixed). Each key starts with {@link
 * #KEY_PREFIX}, and each alias is {@link #FIRST_ALIAS} or above, so no bulk row collides with a
 * core row.
 */
public final class SearchCorpusBulk {

  /**
   * The sizes of a bulk.
   *
   * @param largestDac the datasets of the largest DAC: the widest scope of a DAC user's search. The
   *     bulk gives it exactly this many datasets, and each other DAC fewer.
   * @param dars the original data access requests. A closeout is a row more, so the bulk has more
   *     DAR rows than this.
   */
  public record Parameters(int studies, int datasets, int dacs, int largestDac, int dars) {
    public Parameters {
      if (dars < 0) {
        throw new IllegalArgumentException("the DAR count cannot be negative");
      }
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

    /** Sizes without data access requests: the bulk of slice 7. */
    public Parameters(int studies, int datasets, int dacs, int largestDac) {
      this(studies, datasets, dacs, largestDac, 0);
    }
  }

  /** The sizes that the tests use. */
  public enum Preset {
    /** Small enough to load into the database in each test run of a pull request. */
    SMALL(new Parameters(20, 200, 10, 80, 40)),
    /** The quantity of production (design section 9.4). */
    LARGE(new Parameters(2_000, 10_000, 50, 2_000, 4_000)),
    /**
     * Five times production: headroom for growth, so the parity tests can show that a query plan
     * still holds when the data outgrows today's.
     */
    EXTRA_LARGE(new Parameters(10_000, 50_000, 100, 10_000, 20_000));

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

  /** The data access requests of a researcher, on average. */
  private static final int DARS_PER_RESEARCHER = 4;

  /** The signing official of each bulk closeout, at the institution of each bulk researcher. */
  public static final String SIGNING_OFFICIAL = KEY_PREFIX + "signing-official";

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
   *   <li>Researchers: one for each {@value #DARS_PER_RESEARCHER} DARs, with the Researcher role
   *       only and an institution, and a signing official there, if the bulk has DARs. Each DAR
   *       draws its researcher at random, so a researcher may have no DAR.
   *   <li>DARs, drawn after the rows above, so they change none: a researcher at random, and one
   *       dataset in seven of ten, two in two, three in one, drawn from the requestable datasets
   *       (controlled, approved, published, of a public study or of none), more often the first
   *       ones, so some datasets are popular. Each bulk DAC has a chair to cast the final vote, so
   *       any of them may be decided. A researcher may name a dataset in two DARs: no rule of
   *       DataAccessRequestService.validateDar reads their other DARs. The states: 10% draft, 15%
   *       submitted, 40% approved, 10% denied, 5% canceled, 10% closed out (a closeout row more, by
   *       the bulk signing official) and 10% expired. A closeout is newer than its parent and
   *       inside the parent's term; half the closed-out parents are {@link SearchCorpus#TERM_DAYS}
   *       days old or older, as each expired DAR is, and each other DAR is younger. One non-draft
   *       DAR in ten names datasets of private studies instead: the study was hidden after the
   *       submission, which the app allows (DataAccessRequestService checks visibility when a
   *       researcher creates a draft, adds datasets to one, or submits, and never after), and which
   *       the DAR grant of docs/plans/typed-search-contract.md section 3 is for.
   *   <li>Assets, drawn last, so they change no other row: a study has a list of a kind one time in
   *       four, of one or two entries, and a filtered field is often absent (see {@link #assets}).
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
    List<DarRow> dars = dars(random, parameters.dars(), users, studies, datasets);
    List<AssetRow> assets = assets(random, studies);
    return new SearchCorpus(
        List.copyOf(users),
        List.copyOf(dacs),
        List.copyOf(studies),
        List.copyOf(datasets),
        List.copyOf(assets),
        dars);
  }

  /** Adds the researchers and signing official to users, and draws the DARs. */
  private static List<DarRow> dars(
      Random random,
      int count,
      List<UserRow> users,
      List<StudyRow> studies,
      List<DatasetRow> datasets) {
    if (count == 0) {
      return List.of();
    }
    Set<String> publicStudies = new LinkedHashSet<>();
    studies.stream().filter(StudyRow::publicVisibility).forEach(s -> publicStudies.add(s.key()));
    List<Integer> requestable = new ArrayList<>();
    List<Integer> hidden = new ArrayList<>();
    for (DatasetRow d : datasets) {
      if ("controlled".equals(d.accessManagement())
          && Boolean.TRUE.equals(d.dacApproval())
          && d.publication() == Publication.PUBLISHED) {
        boolean visible = d.studyKey() == null || publicStudies.contains(d.studyKey());
        (visible ? requestable : hidden).add(d.alias());
      }
    }
    if (requestable.isEmpty()) {
      throw new IllegalArgumentException("no dataset is requestable, so no DAR can name one");
    }
    List<String> researchers = new ArrayList<>();
    for (int i = 1; i <= Math.max(1, count / DARS_PER_RESEARCHER); i++) {
      researchers.add(key("researcher", i));
      users.add(user(key("researcher", i), UserRoles.RESEARCHER));
    }
    users.add(user(SIGNING_OFFICIAL, UserRoles.SIGNINGOFFICIAL));

    int term = SearchCorpus.TERM_DAYS;
    List<DarRow> dars = new ArrayList<>();
    for (int i = 1; i <= count; i++) {
      String key = key("dar", i);
      int state = random.nextInt(20);
      String researcher = researchers.get(random.nextInt(researchers.size()));
      int draw = random.nextInt(10);
      // A submitted DAR whose study was hidden after the submission: no check reads it again.
      List<Integer> pool =
          random.nextInt(10) == 0 && state >= 2 && !hidden.isEmpty() ? hidden : requestable;
      int size = Math.min(pool.size(), draw < 7 ? 1 : draw < 9 ? 2 : 3);
      List<Integer> aliases = new ArrayList<>();
      while (aliases.size() < size) {
        int alias = pool.get(skewed(random, pool.size()));
        if (!aliases.contains(alias)) {
          aliases.add(alias);
        }
      }
      aliases = List.copyOf(aliases);
      // Each age is below the term but those of an expired DAR (365 to 729 days) and of half the
      // closed-out parents (365 to 728, below): 1 to 364 days.
      int recent = 1 + random.nextInt(term - 1);
      int expired = term + random.nextInt(term);
      if (state < 2) {
        dars.add(new DarRow(key, researcher, null, aliases, null, false, null, null));
      } else if (state < 5) {
        dars.add(new DarRow(key, researcher, null, aliases, recent, false, null, null));
      } else if (state < 13) {
        dars.add(new DarRow(key, researcher, null, aliases, recent, false, true, null));
      } else if (state < 15) {
        dars.add(new DarRow(key, researcher, null, aliases, recent, false, false, null));
      } else if (state < 16) {
        dars.add(new DarRow(key, researcher, null, aliases, recent, true, null, null));
      } else if (state < 18) {
        // The closeout is newer than its parent, inside the parent's term, and younger than the
        // term. Half the parents are 365 to 728 days old: the closeout, not the term, ended their
        // access.
        int parentAge = state == 16 ? recent : recent + term - 1;
        int oldest = Math.max(0, parentAge - term + 1);
        dars.add(new DarRow(key, researcher, null, aliases, parentAge, false, true, null));
        dars.add(
            new DarRow(
                key + "-closeout",
                researcher,
                key,
                aliases,
                oldest + random.nextInt(Math.min(parentAge, term) - oldest),
                false,
                null,
                SIGNING_OFFICIAL));
      } else {
        dars.add(new DarRow(key, researcher, null, aliases, expired, false, true, null));
      }
    }
    return List.copyOf(dars);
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

  /**
   * Draws the asset lists last, so they change no other row. A study has a list of a kind one time
   * in four, of one or two entries. A filtered field (AssetKind#filteredFields) is absent one time
   * in five, and otherwise takes a value from a short list or a small range, so a filter keeps some
   * entries and drops others. Some fields come and go together: the two ends of a date range, the
   * value and unit of a post-mortem interval, and the access management of a model or workspace
   * with its data use, absent one time in four. The pairs of access management and data use are the
   * core models', which consent accepts (AssetDataUse).
   */
  private static List<AssetRow> assets(Random random, List<StudyRow> studies) {
    List<AssetRow> assets = new ArrayList<>();
    for (StudyRow study : studies) {
      for (AssetKind kind : AssetKind.values()) {
        if (random.nextInt(4) != 0) {
          continue;
        }
        int count = 1 + random.nextInt(2);
        for (int position = 0; position < count; position++) {
          String key = study.key() + "-" + kind.name().toLowerCase(Locale.ROOT) + "-" + position;
          assets.add(new AssetRow(key, study.key(), kind, entry(random, kind).toString()));
        }
      }
    }
    return assets;
  }

  private static JsonObject entry(Random random, AssetKind kind) {
    JsonObject entry = new JsonObject();
    switch (kind) {
      case MODELS -> {
        entry.addProperty("name", "Corpus bulk model");
        put(random, entry, "format", pick(random, "ONNX", "PyTorch", "TensorFlow"));
        put(random, entry, "license", pick(random, "MIT", "Apache-2.0", "CC-BY-4.0"));
        put(random, entry, "cloud", array(pick(random, "GCP", "AWS", "Azure")));
        put(random, entry, "tags", array(pick(random, TOPICS.toArray(String[]::new))));
        putAccess(random, entry);
      }
      case WORKSPACES -> {
        entry.addProperty("name", "Corpus bulk workspace");
        put(random, entry, "tools", array(pick(random, "Jupyter", "RStudio", "Galaxy")));
        put(random, entry, "platform", pick(random, "Terra", "AnVIL"));
        put(random, entry, "cloud", array(pick(random, "GCP", "AWS", "Azure")));
        putAccess(random, entry);
      }
      case BIOSPECIMENS -> {
        put(random, entry, "specimenType", pick(random, "BLOOD", "TISSUE", "SALIVA"));
        if (random.nextInt(5) > 0) {
          JsonObject interval = new JsonObject();
          interval.addProperty("value", 1 + random.nextInt(48));
          interval.addProperty("unit", pick(random, "HOURS", "DAYS"));
          entry.add("postMortemInterval", interval);
        }
        put(random, entry, "dateOfCollection", date(random));
        put(
            random,
            entry,
            "optionalDataUse",
            pick(random, "General research use", "Disease-specific research"));
      }
      case CLINICAL_TRIALS -> {
        entry.addProperty("title", "Corpus bulk trial");
        put(random, entry, "status", pick(random, "Recruiting", "Completed", "Terminated"));
        put(random, entry, "phase", pick(random, "Phase 1", "Phase 2", "Phase 3"));
        put(random, entry, "interventionType", pick(random, "Drug", "Device", "Behavioral"));
        put(random, entry, "registry", pick(random, "ClinicalTrials.gov", "ISRCTN"));
        putTerm(random, entry, "startDate", "endDate");
      }
      case PUBLICATIONS -> {
        entry.addProperty("title", "Corpus bulk publication");
        put(random, entry, "journal", pick(random, "Corpus Journal of Genomics", "Corpus Reviews"));
        put(random, entry, "access", pick(random, "Open", "Restricted"));
        put(random, entry, "publishedDate", date(random));
      }
      case PRESENTATIONS -> {
        entry.addProperty("title", "Corpus bulk presentation");
        put(random, entry, "event", pick(random, "Corpus Annual Meeting", "Corpus Workshop"));
        put(random, entry, "format", pick(random, "Poster", "Talk"));
        put(random, entry, "access", pick(random, "Open", "Restricted"));
        put(random, entry, "date", date(random));
      }
      case INTELLECTUAL_PROPERTIES -> {
        entry.addProperty("title", "Corpus bulk property");
        put(random, entry, "type", pick(random, "Patent", "Copyright"));
        put(random, entry, "status", pick(random, "Granted", "Pending"));
        put(random, entry, "filingDate", date(random));
      }
      case FUNDING_RESOURCES -> {
        put(random, entry, "funderName", pick(random, "Corpus Foundation", "Corpus Institute"));
        putTerm(random, entry, "startDate", "endDate");
      }
    }
    return entry;
  }

  /** Puts the value four times in five; the draw is made either way, so the next ones stay. */
  private static void put(Random random, JsonObject entry, String field, Object value) {
    boolean present = random.nextInt(5) > 0;
    if (!present) {
      return;
    }
    if (value instanceof JsonArray array) {
      entry.add(field, array);
    } else {
      entry.addProperty(field, (String) value);
    }
  }

  /** A start and an end two years later, both absent one time in five. */
  private static void putTerm(Random random, JsonObject entry, String start, String end) {
    if (random.nextInt(5) > 0) {
      int year = 2015 + random.nextInt(10);
      entry.addProperty(start, year + "-01-01");
      entry.addProperty(end, (year + 2) + "-12-31");
    }
  }

  /** An access management with a data use consent accepts with it, or neither. */
  private static void putAccess(Random random, JsonObject entry) {
    JsonObject dataUse = new JsonObject();
    switch (random.nextInt(4)) {
      case 0 -> {
        entry.addProperty(AssetDataUse.ACCESS_MANAGEMENT, "controlled");
        dataUse.addProperty("generalUse", true);
        dataUse.addProperty("nonProfitUse", true);
      }
      case 1 -> {
        entry.addProperty(AssetDataUse.ACCESS_MANAGEMENT, "open");
        dataUse.addProperty("ethicsApprovalRequired", true);
      }
      case 2 -> {
        entry.addProperty(AssetDataUse.ACCESS_MANAGEMENT, "external");
        dataUse.addProperty("hmbResearch", true);
        dataUse.addProperty("collaboratorRequired", true);
      }
      default -> {
        return;
      }
    }
    entry.add(AssetDataUse.DATA_USE, dataUse);
  }

  private static String pick(Random random, String... values) {
    return values[random.nextInt(values.length)];
  }

  private static JsonArray array(String value) {
    JsonArray array = new JsonArray();
    array.add(value);
    return array;
  }

  /**
   * A date in 2015 to 2024. Concatenation, not a format, so the default locale cannot change it.
   */
  private static String date(Random random) {
    return (2015 + random.nextInt(10)) + "-0" + (1 + random.nextInt(9)) + "-15";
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
