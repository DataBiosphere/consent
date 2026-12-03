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
 * @param memberGrant Under the public rule, show a Chair or Member the datasets of their DACs. The
 *     contract applies it in the study and dataset scopes only.
 * @param submittedDarGrant Under the public rule, show a researcher the datasets of their submitted
 *     DARs that are not canceled. The contract applies it in the dataset scopes only, for the
 *     {@code dataUse} projection.
 * @param approvedRule Hide a controlled dataset that its DAC has not approved
 * @param scope The datasets the request asks for
 */
public record VisibleDatasetRules(
    boolean publicRule,
    boolean memberGrant,
    boolean submittedDarGrant,
    boolean approvedRule,
    Scope scope) {

  public VisibleDatasetRules {
    Objects.requireNonNull(scope, "scope");
  }

  public sealed interface Scope
      permits FullLibrary, Library, OwnedByCaller, Study, Datasets, Dacs {}

  public record FullLibrary() implements Scope {}

  /**
   * A dataset is in the library when it or its study has one of the tags, or its submitter's
   * institution has the id or a name that contains one of the names, without regard to case. A
   * blank name is dropped, as it would match every institution.
   */
  public record Library(Set<String> tags, Set<String> institutionNames, Integer institutionId)
      implements Scope {

    public Library {
      tags = Set.copyOf(tags);
      institutionNames =
          institutionNames.stream()
              .filter(name -> !name.isBlank())
              .map(name -> name.toLowerCase(Locale.ROOT))
              .collect(Collectors.toUnmodifiableSet());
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

  public record Dacs(Set<Integer> dacIds) implements Scope {

    public Dacs {
      dacIds = Set.copyOf(dacIds);
    }
  }
}
