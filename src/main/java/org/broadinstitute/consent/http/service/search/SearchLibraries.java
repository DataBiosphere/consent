package org.broadinstitute.consent.http.service.search;

import static java.util.Map.entry;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;

/**
 * The branded libraries that the {@code library} scope accepts (typed search contract, section 3),
 * each with the rules that replace its ES query in duos-ui {@code libraryVersions.ts}. A key that
 * is not here gets a 400.
 */
public final class SearchLibraries {

  /** The library of the institution of the signed-in user. */
  public static final String MY_INSTITUTION = "myinstitution";

  private static final String BROAD = "The Broad Institute of MIT and Harvard";
  private static final String MGH = "Massachusetts General Hospital";
  private static final String BWH = "Brigham and Women's Hospital";
  private static final String FAULKNER = "Faulkner Hospital";
  private static final String SPAULDING = "Spaulding Hospital";

  /**
   * A dataset is in the library when its study has one of the study tags, it has one of the dataset
   * tags, its submitter's institution name contains one of the names, or, with {@code openAccess},
   * its access management is open. {@code fullLibrary} is a library without a rule.
   */
  record Rules(
      Set<String> studyTags,
      Set<String> datasetTags,
      Set<String> institutionNames,
      boolean openAccess,
      boolean fullLibrary) {}

  private static final Map<String, Rules> BRANDS =
      Map.ofEntries(
          entry("broad", new Rules(Set.of(BROAD), Set.of(), Set.of(BROAD), false, false)),
          entry(
              "mgb",
              new Rules(
                  Set.of("mgb", MGH, BWH, FAULKNER, SPAULDING),
                  Set.of(),
                  Set.of(MGH, BWH, FAULKNER, SPAULDING),
                  false,
                  false)),
          tags("elwazi", "elwazi"),
          entry(
              "nhgri",
              new Rules(
                  Set.of("Platform: AnVIL", "NHGRI"),
                  Set.of("dbGaP_dac_name: NHGRI"),
                  Set.of(),
                  false,
                  false)),
          entry(
              "nhlbi",
              new Rules(Set.of("NHLBI"), Set.of("dbGaP_dac_name: NHLBI"), Set.of(), false, false)),
          tags("scp", "(Platform: Single Cell Portal)"),
          tags("nhlbi-blood-disorders-and-blood-safety", "NHLBI Blood Disorders and Blood Safety"),
          tags("nhlbi-health-disparities", "NHLBI Health Disparities"),
          tags("nhlbi-heart-and-vascular-diseases", "NHLBI Heart and Vascular Diseases"),
          tags("nhlbi-lung-diseases", "NHLBI Lung Diseases"),
          tags(
              "nhlbi-obesity-nutrition-and-physical-activity",
              "NHLBI Obesity, Nutrition, and Physical Activity"),
          tags(
              "nhlbi-population-and-epidemiology-studies",
              "NHLBI Population and Epidemiology Studies"),
          tags("nhlbi-precision-medicine-activities", "NHLBI Precision Medicine Activities"),
          tags("nhlbi-research-spectrum", "NHLBI Research Spectrum"),
          tags(
              "nhlbi-sleep-science-and-sleep-disorders", "NHLBI Sleep Science and Sleep Disorders"),
          tags("nhlbi-womens-health", "NHLBI Women's Health"),
          tags("anvil", "Platform: AnVIL"),
          tags("hca", "HCA_DCP"),
          tags("zoonomics", "zoonomics"),
          entry("terra", new Rules(Set.of(), Set.of(), Set.of(), false, true)),
          tags("cfde", "cfde"),
          tags("firecloud", "FireCloud"),
          tags("allofus", "All of Us"),
          entry("openaccess", new Rules(Set.of(), Set.of(), Set.of(), true, false)),
          tags("ifgc", "International Fetal Genomics Consortium", "IFGC"),
          tags("schare", "SCHARE"),
          tags("stanleycenter", "Stanley Center"),
          tags("getzlab", "Getz Lab"),
          tags("broadasd", "Broad: ASD"),
          tags("pbn", "PBN"),
          tags("pgc", "PGC"),
          tags("broadsczbd", "Broad: SCZ_BD"),
          tags("esp", "Broad: Epi25"),
          tags("broadibd", "Broad: IBD"),
          tags("helmsley", "Helmsley"),
          tags("ged", "Broad: GED"),
          tags("ccxdp", "CCXDP"),
          tags("ncpi-duo", "NCPI DUO"),
          tags("count-me-in", "Count Me In"),
          tags("nasa", "NASA"),
          tags("nasa2", "NASA"),
          tags("ga4gh", "ga4gh"),
          tags("crispi", "CRISPI"),
          tags("hartwig", "Hartwig"),
          tags("mhgc", "MHGC"),
          tags("cera", "CERA"));

  static final Set<String> KEYS = keys();

  private SearchLibraries() {}

  /**
   * The datasets of a library.
   *
   * @param library A key of {@link #KEYS}, or null for the full library
   * @param institutionId The institution of the caller, for {@link #MY_INSTITUTION}
   * @throws IllegalArgumentException for a library key that does not exist
   */
  public static VisibleDatasetRules.Scope scope(String library, Integer institutionId) {
    if (library == null) {
      return new VisibleDatasetRules.FullLibrary();
    }
    if (MY_INSTITUTION.equals(library)) {
      return new VisibleDatasetRules.Library(Set.of(), Set.of(), institutionId);
    }
    Rules rules = rules(library);
    if (rules == null) {
      throw new IllegalArgumentException("No library: " + library);
    }
    if (rules.fullLibrary()) {
      return new VisibleDatasetRules.FullLibrary();
    }
    return new VisibleDatasetRules.Library(
        rules.studyTags(), rules.datasetTags(), rules.institutionNames(), null, rules.openAccess());
  }

  /** The rules of a branded library, or null for a key that is not one. */
  static Rules rules(String key) {
    return BRANDS.get(key);
  }

  private static Map.Entry<String, Rules> tags(String key, String... tags) {
    return entry(key, new Rules(Set.of(tags), Set.of(), Set.of(), false, false));
  }

  private static Set<String> keys() {
    Set<String> keys = new HashSet<>(BRANDS.keySet());
    keys.add(MY_INSTITUTION);
    return Set.copyOf(keys);
  }
}
