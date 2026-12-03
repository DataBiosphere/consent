package org.broadinstitute.consent.http.models;

import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The rules one search result applies to the published datasets.
 *
 * @param publicRule Hide a study that is not public, unless the typed search contract lets the
 *     caller see it
 * @param approvedRule Hide a controlled dataset that its DAC has not approved
 * @param ownedByCaller Keep only datasets the caller created, or whose study they created or keep
 * @param library The branded library, or null for the full library
 */
public record VisibleDatasetRules(
    boolean publicRule, boolean approvedRule, boolean ownedByCaller, Library library) {

  /**
   * A dataset is in the library when it or its study has one of the tags, or its submitter's
   * institution has the id or a name that contains one of the names, without regard to case. A
   * blank name is dropped, as it would match every institution.
   */
  public record Library(Set<String> tags, Set<String> institutionNames, Integer institutionId) {

    public Library {
      tags = Set.copyOf(tags);
      institutionNames =
          institutionNames.stream()
              .filter(name -> !name.isBlank())
              .map(name -> name.toLowerCase(Locale.ROOT))
              .collect(Collectors.toUnmodifiableSet());
    }
  }
}
