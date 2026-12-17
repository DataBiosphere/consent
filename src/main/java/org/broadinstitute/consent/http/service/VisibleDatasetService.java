package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.broadinstitute.consent.http.db.VisibleDatasetDAO;
import org.broadinstitute.consent.http.db.VisibleDatasetDAO.DatasetGrants;
import org.broadinstitute.consent.http.db.VisibleDatasetQuery;
import org.broadinstitute.consent.http.enumeration.AssetType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.AssetIdentifier;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.jdbi.v3.core.Jdbi;

/** The published datasets that a search may return to a caller, under the rules of one result. */
public class VisibleDatasetService {

  private final VisibleDatasetDAO visibleDatasetDAO;

  @Inject
  public VisibleDatasetService(Jdbi jdbi) {
    this.visibleDatasetDAO = jdbi.onDemand(VisibleDatasetDAO.class);
  }

  public List<Integer> findVisibleDatasetIds(SearchCaller caller, VisibleDatasetRules rules) {
    return find(caller, rules, true);
  }

  /**
   * The class of each row of the {@code datasets} view, in id order: which fields the caller reads
   * on it, from the grants that show it.
   *
   * @param datasetIds Datasets that {@link #findVisibleDatasetIds(AuthorizedSearch, SearchView)}
   *     returned for the {@code datasets} view of the same search
   * @param withStudyOnly Whether to leave out each dataset without a study, for the scopes whose
   *     rows need a study
   */
  public Map<Integer, DatasetRowClass> findDatasetRowClasses(
      AuthorizedSearch search,
      DatasetProjection projection,
      Collection<Integer> datasetIds,
      boolean withStudyOnly) {
    VisibleDatasetRules rules = search.rulesFor(SearchView.DATASETS);
    Map<Integer, DatasetRowClass> rowClasses = new LinkedHashMap<>();
    for (DatasetGrants grants :
        visibleDatasetDAO.findDatasetGrants(
            query(search.caller(), rules, true), List.copyOf(datasetIds))) {
      if (withStudyOnly && grants.studyId() == null) {
        continue;
      }
      rowClasses.put(
          grants.datasetId(),
          DatasetRowClass.classify(
              search.caller(),
              projection,
              grants.dacId(),
              !grants.showsAssets() && !grants.creator(),
              !grants.showsAssets()));
    }
    return rowClasses;
  }

  /**
   * The datasets that a search may return rows for in one view. Readers use this method so that
   * they get the right finder: the dataset creator grant shows a dataset, but not its study or the
   * assets of the study. The result can have datasets without a study; a reader whose scope needs a
   * study removes them.
   *
   * @throws IllegalArgumentException for the {@code counts} view, which has no rows
   */
  public List<Integer> findVisibleDatasetIds(AuthorizedSearch search, SearchView rowView) {
    VisibleDatasetRules rules = search.rulesFor(rowView);
    return switch (rowView) {
      case DATASETS -> findVisibleDatasetIds(search.caller(), rules);
      case STUDIES, ASSETS -> findDatasetIdsWithVisibleStudy(search.caller(), rules);
      case COUNTS -> throw new IllegalArgumentException("The counts view has no rows");
    };
  }

  /**
   * The visible datasets whose study the caller may also see: the dataset creator grant shows a
   * dataset that is not public, but not its study or the study's assets.
   */
  public List<Integer> findDatasetIdsWithVisibleStudy(
      SearchCaller caller, VisibleDatasetRules rules) {
    return find(caller, rules, false);
  }

  /**
   * Whether the caller may see a study, by the study alone. A study without datasets can be
   * visible, and a missing study never is.
   */
  public boolean isStudyVisible(SearchCaller caller, int studyId, boolean datasetCreatorGrant) {
    boolean privileged = hasUnrestrictedVisibility(caller);
    return visibleDatasetDAO.isStudyVisible(
        studyId,
        caller.userId(),
        caller.email(),
        privileged,
        List.copyOf(caller.dacIds()),
        datasetCreatorGrant);
  }

  /**
   * The dataset ids of the identifiers, keyed as sent. An identifier that is not a canonical
   * dataset identifier, in any case, or that has no dataset is absent.
   */
  public Map<String, Integer> findDatasetIdsByIdentifier(Collection<String> identifiers) {
    Map<String, Integer> aliasByIdentifier = new HashMap<>();
    for (String identifier : identifiers) {
      try {
        AssetIdentifier parsed = AssetIdentifier.parse(identifier.toUpperCase(Locale.ROOT));
        if (parsed.type() == AssetType.DATASET) {
          aliasByIdentifier.put(identifier, parsed.number());
        }
      } catch (IllegalArgumentException e) {
        // Not an identifier, so there is no dataset for it.
      }
    }
    if (aliasByIdentifier.isEmpty()) {
      return Map.of();
    }
    Map<Integer, Integer> datasetIdByAlias =
        visibleDatasetDAO.findDatasetIdsByAlias(List.copyOf(aliasByIdentifier.values()));
    Map<String, Integer> result = new HashMap<>();
    aliasByIdentifier.forEach(
        (identifier, alias) -> {
          Integer datasetId = datasetIdByAlias.get(alias);
          if (datasetId != null) {
            result.put(identifier, datasetId);
          }
        });
    return result;
  }

  private static boolean hasUnrestrictedVisibility(SearchCaller caller) {
    return UserRoles.UNRESTRICTED_VISIBILITY_ROLES.stream().anyMatch(caller.roles()::contains);
  }

  private List<Integer> find(
      SearchCaller caller, VisibleDatasetRules rules, boolean datasetCreatorGrant) {
    return visibleDatasetDAO.findVisibleDatasetIds(query(caller, rules, datasetCreatorGrant));
  }

  private static VisibleDatasetQuery query(
      SearchCaller caller, VisibleDatasetRules rules, boolean datasetCreatorGrant) {
    DacLibrary dacLibrary = rules.scope() instanceof DacLibrary d ? d : null;
    boolean privileged = dacLibrary == null && hasUnrestrictedVisibility(caller);
    Library library = rules.scope() instanceof Library l ? l : null;
    return new VisibleDatasetQuery(
        caller.userId(),
        caller.email(),
        privileged,
        rules.publicRule(),
        datasetCreatorGrant,
        rules.memberGrant(),
        List.copyOf(caller.dacIds()),
        rules.submittedDarGrant(),
        rules.approvedRule(),
        rules.scope() instanceof OwnedByCaller,
        library != null,
        library == null ? null : library.institutionId(),
        library == null ? List.of() : List.copyOf(library.institutionNames()),
        library == null ? List.of() : List.copyOf(library.studyTags()),
        library == null ? List.of() : List.copyOf(library.datasetTags()),
        library != null && library.openAccess(),
        dacLibrary != null,
        dacLibrary == null ? List.of() : List.copyOf(dacLibrary.dacIds()),
        rules.scope() instanceof Study,
        rules.scope() instanceof Study study ? study.studyId() : null,
        rules.scope() instanceof Datasets,
        rules.scope() instanceof Datasets(var ids) ? List.copyOf(ids) : List.of(),
        rules.scope() instanceof Dacs,
        rules.scope() instanceof Dacs(var ids) ? List.copyOf(ids) : List.of());
  }
}
