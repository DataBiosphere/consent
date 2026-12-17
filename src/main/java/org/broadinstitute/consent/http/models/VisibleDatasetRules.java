package org.broadinstitute.consent.http.models;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The rules one search result applies to the published datasets.
 *
 * @param publicRule Hide a study that is not public, unless the typed search contract lets the
 *     caller see it
 * @param memberGrant Under the public rule, show a Chair or Member the datasets of their DACs. Only
 *     in the study and dataset scopes.
 * @param submittedDarGrant Under the public rule, show a researcher the datasets of their submitted
 *     DARs that are not canceled. Only in the dataset scope; the contract further limits it to the
 *     {@code dataUse} projection.
 * @param approvedRule Hide a controlled dataset that its DAC has not approved. Only in the library
 *     scopes.
 * @param scope The datasets the request asks for. The DAC scope takes no public rule; the DAC
 *     library scope needs it.
 * @throws IllegalArgumentException for a grant or rule that the contract does not allow in the
 *     scope
 */
public record VisibleDatasetRules(
    boolean publicRule,
    boolean memberGrant,
    boolean submittedDarGrant,
    boolean approvedRule,
    Scope scope) {

  public VisibleDatasetRules {
    Objects.requireNonNull(scope, "scope");
    if (memberGrant && !(scope instanceof Study || scope instanceof Datasets)) {
      throw new IllegalArgumentException(
          "The Member grant applies to the study and dataset scopes");
    }
    if (submittedDarGrant && !(scope instanceof Datasets)) {
      throw new IllegalArgumentException("The submitted DAR grant applies to the dataset scope");
    }
    if (approvedRule
        && !(scope instanceof FullLibrary
            || scope instanceof Library
            || scope instanceof DacLibrary)) {
      throw new IllegalArgumentException("The approved rule applies to the library scopes");
    }
    if (publicRule && scope instanceof Dacs) {
      throw new IllegalArgumentException("The DAC scope takes no public rule");
    }
    if (!publicRule && scope instanceof DacLibrary) {
      throw new IllegalArgumentException("The DAC library scope needs the public rule");
    }
  }

  public sealed interface Scope
      permits FullLibrary, Library, DacLibrary, OwnedByCaller, Study, Datasets, Dacs {}

  public record FullLibrary() implements Scope {}

  /**
   * A dataset is in the library when its study has one of the study tags, it has one of the dataset
   * tags, its submitter's institution has the id or a name with the words of one of the names in a
   * row, without regard to case or punctuation, as an ES phrase match does, or, with {@code
   * openAccess}, its access management is open. A blank name is dropped, as it would match every
   * institution.
   */
  public record Library(
      Set<String> studyTags,
      Set<String> datasetTags,
      Set<String> institutionNames,
      Integer institutionId,
      boolean openAccess)
      implements Scope {

    public Library(Set<String> studyTags, Set<String> institutionNames, Integer institutionId) {
      this(studyTags, Set.of(), institutionNames, institutionId, false);
    }

    public Library {
      studyTags = Set.copyOf(studyTags);
      datasetTags = Set.copyOf(datasetTags);
      institutionNames =
          institutionNames.stream()
              .filter(name -> !name.isBlank())
              .map(name -> name.toLowerCase(Locale.ROOT))
              .collect(Collectors.toUnmodifiableSet());
    }
  }

  /**
   * The library of the DAC dashboard: under the public rule, the datasets of these DACs are visible
   * and no role sees every study. The caller must check that the user belongs to these DACs: the
   * scope does not.
   */
  public record DacLibrary(Set<Integer> dacIds) implements Scope {

    public DacLibrary {
      dacIds = Set.copyOf(dacIds);
    }
  }

  /** The datasets the caller created, or whose study they created or keep. */
  public record OwnedByCaller() implements Scope {}

  public record Study(int studyId) implements Scope {}

  public record Datasets(Set<Integer> datasetIds) implements Scope {

    public Datasets {
      datasetIds = Set.copyOf(datasetIds);
    }
  }

  /**
   * The datasets of the DACs, private studies included. The caller must check that the user may see
   * these DACs: the scope does not.
   */
  public record Dacs(Set<Integer> dacIds) implements Scope {

    public Dacs {
      dacIds = Set.copyOf(dacIds);
    }
  }
}
