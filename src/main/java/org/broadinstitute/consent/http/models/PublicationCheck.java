package org.broadinstitute.consent.http.models;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Elasticsearch document ids against the two index dates; ids only, never document content. */
public record PublicationCheck(
    boolean complete,
    String problem,
    long documents,
    Map<Disagreement, List<Integer>> disagreements,
    List<String> otherDocumentIds) {

  public enum Disagreement {
    /** {@code indexed_date} set, no document, not confirmed: Elasticsearch rejected the write. */
    INDEXED_WITHOUT_DOCUMENT,
    /** {@code indexed_date} set and confirmed, but no document: the document went later. */
    CONFIRMED_WITHOUT_DOCUMENT,
    /** {@code indexed_date} set and a document, not confirmed: older than the column, or lost. */
    DOCUMENT_NOT_CONFIRMED,
    /** A document, no {@code indexed_date}: a delete did not finish, or an old document. */
    DOCUMENT_WITHOUT_INDEXED_DATE,
    /** Confirmed, but no {@code indexed_date} and no document: a confirmation the delete left. */
    CONFIRMED_WITHOUT_INDEXED_DATE,
    /** A document whose id is a number that names no dataset. */
    DOCUMENT_WITHOUT_DATASET
  }

  /** The two index dates of one dataset. */
  public record IndexState(int datasetId, boolean indexed, boolean confirmed) {}

  /** The document ids that an Elasticsearch scan read, and why it stopped early, if it did. */
  public record DocumentScan(Collection<String> ids, String problem) {}

  public static PublicationCheck of(DocumentScan scan, Collection<IndexState> states) {
    if (scan.problem() != null) {
      return new PublicationCheck(false, scan.problem(), distinct(scan), Map.of(), List.of());
    }
    Set<Integer> documents = new TreeSet<>();
    Set<String> otherIds = new TreeSet<>();
    for (String id : scan.ids()) {
      Integer datasetId = datasetId(id);
      if (datasetId == null) {
        otherIds.add(id);
      } else {
        documents.add(datasetId);
      }
    }
    Set<Integer> datasetIds = new HashSet<>();
    states.forEach(state -> datasetIds.add(state.datasetId()));
    Map<Disagreement, List<Integer>> disagreements = new EnumMap<>(Disagreement.class);
    states.stream()
        .sorted(Comparator.comparingInt(IndexState::datasetId))
        .forEach(
            state -> {
              Disagreement disagreement = classify(state, documents.contains(state.datasetId()));
              if (disagreement != null) {
                disagreements
                    .computeIfAbsent(disagreement, d -> new ArrayList<>())
                    .add(state.datasetId());
              }
            });
    documents.stream()
        .filter(id -> !datasetIds.contains(id))
        .forEach(
            id ->
                disagreements
                    .computeIfAbsent(Disagreement.DOCUMENT_WITHOUT_DATASET, d -> new ArrayList<>())
                    .add(id));
    return new PublicationCheck(true, null, distinct(scan), disagreements, List.copyOf(otherIds));
  }

  private static long distinct(DocumentScan scan) {
    return new HashSet<>(scan.ids()).size();
  }

  private static Disagreement classify(IndexState state, boolean document) {
    if (state.indexed()) {
      if (document) {
        return state.confirmed() ? null : Disagreement.DOCUMENT_NOT_CONFIRMED;
      }
      return state.confirmed()
          ? Disagreement.CONFIRMED_WITHOUT_DOCUMENT
          : Disagreement.INDEXED_WITHOUT_DOCUMENT;
    }
    if (document) {
      return Disagreement.DOCUMENT_WITHOUT_INDEXED_DATE;
    }
    return state.confirmed() ? Disagreement.CONFIRMED_WITHOUT_INDEXED_DATE : null;
  }

  /** The dataset id that the bulk writer would give this document id, or null. */
  private static Integer datasetId(String id) {
    if (id == null || id.isEmpty() || !id.chars().allMatch(Character::isDigit)) {
      return null;
    }
    try {
      Integer datasetId = Integer.valueOf(id);
      return datasetId.toString().equals(id) ? datasetId : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
