package org.broadinstitute.consent.http.service.search;

import java.util.Set;

/**
 * The keys of the branded libraries that the {@code library} scope accepts (typed search contract,
 * section 3): the keys of duos-ui {@code libraryVersions.ts}. A key that is not here gets a 400.
 */
public final class SearchLibraries {

  /** The library of the institution of the signed-in user. */
  public static final String MY_INSTITUTION = "myinstitution";

  public static final Set<String> KEYS =
      Set.of(
          "broad",
          "mgb",
          "elwazi",
          MY_INSTITUTION,
          "nhgri",
          "nhlbi",
          "scp",
          "nhlbi-blood-disorders-and-blood-safety",
          "nhlbi-health-disparities",
          "nhlbi-heart-and-vascular-diseases",
          "nhlbi-lung-diseases",
          "nhlbi-obesity-nutrition-and-physical-activity",
          "nhlbi-population-and-epidemiology-studies",
          "nhlbi-precision-medicine-activities",
          "nhlbi-research-spectrum",
          "nhlbi-sleep-science-and-sleep-disorders",
          "nhlbi-womens-health",
          "anvil",
          "hca",
          "zoonomics",
          "terra",
          "cfde",
          "firecloud",
          "allofus",
          "openaccess",
          "ifgc",
          "schare",
          "stanleycenter",
          "getzlab",
          "broadasd",
          "pbn",
          "pgc",
          "broadsczbd",
          "esp",
          "broadibd",
          "helmsley",
          "ged",
          "ccxdp",
          "ncpi-duo",
          "count-me-in",
          "nasa",
          "nasa2",
          "ga4gh",
          "crispi",
          "hartwig",
          "mhgc",
          "cera");

  private SearchLibraries() {}
}
