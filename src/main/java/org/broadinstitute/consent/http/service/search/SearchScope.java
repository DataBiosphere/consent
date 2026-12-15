package org.broadinstitute.consent.http.service.search;

import java.util.List;

/**
 * The one scope of a typed search request (typed search contract, section 3). The lists keep the
 * order and the repeats that the caller sent, so a rule on the number of ids reads what was sent.
 */
public sealed interface SearchScope {

  /** The key of the scope in the request. */
  String scopeName();

  /**
   * @param libraryKey A key of {@link SearchLibraries}, or null for the full library
   */
  record Library(String libraryKey) implements SearchScope {
    @Override
    public String scopeName() {
      return "library";
    }
  }

  record OwnedByMe() implements SearchScope {
    @Override
    public String scopeName() {
      return "ownedByMe";
    }
  }

  record Dacs(List<Integer> dacIds) implements SearchScope {
    public Dacs {
      dacIds = List.copyOf(dacIds);
    }

    @Override
    public String scopeName() {
      return "dacIds";
    }
  }

  record Study(int studyId) implements SearchScope {
    @Override
    public String scopeName() {
      return "studyId";
    }
  }

  record Datasets(List<Integer> datasetIds) implements SearchScope {
    public Datasets {
      datasetIds = List.copyOf(datasetIds);
    }

    @Override
    public String scopeName() {
      return "datasetIds";
    }
  }

  record DatasetIdentifiers(List<String> identifiers) implements SearchScope {
    public DatasetIdentifiers {
      identifiers = List.copyOf(identifiers);
    }

    @Override
    public String scopeName() {
      return "datasetIdentifiers";
    }
  }
}
