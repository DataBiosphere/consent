package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.NotBound;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;

/**
 * The data of the environment that the ids, emails and identifiers of the catalog stand for. Each
 * map goes from a catalog value, as text, to the value in the environment.
 */
public record ParityBindings(
    Map<String, Integer> userIds,
    Map<String, String> emails,
    Map<String, Integer> dacIds,
    Map<String, Integer> institutionIds,
    Map<String, Integer> datasetIds,
    Map<String, String> datasetIdentifiers,
    Map<String, Integer> studyIds) {

  public ParityBindings {
    userIds = checked(userIds);
    emails = checked(emails);
    dacIds = checked(dacIds);
    institutionIds = checked(institutionIds);
    datasetIds = checked(datasetIds);
    datasetIdentifiers = checked(datasetIdentifiers);
    // An identifier binds without regard to case, so two names that differ only in case clash.
    if (datasetIdentifiers.keySet().stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .distinct()
            .count()
        != datasetIdentifiers.size()) {
      throw new IllegalArgumentException("Two dataset identifiers differ only in case");
    }
    studyIds = checked(studyIds);
  }

  private static <V> Map<String, V> checked(Map<String, V> map) {
    if (map == null) {
      return Map.of();
    }
    if (new HashSet<>(map.values()).size() != map.size()) {
      throw new IllegalArgumentException("Two catalog values bind to the same value");
    }
    return Map.copyOf(map);
  }

  /** Whether the bindings name users, which only the corpus test may do. */
  public boolean hasUserBindings() {
    return !userIds.isEmpty() || !emails.isEmpty();
  }

  /**
   * Replaces the catalog values of the pair with the bound values, in copies of the ES body, the
   * typed (or dashboard) node and the user node. A value with no binding gives {@link NotBound}.
   */
  public static BoundPair apply(Pair pair, ParityBindings b) {
    Binder binder = new Binder(b);
    JsonNode esBody = pair.request().get("body").deepCopy();
    JsonNode typedOrDashboard =
        pair.node().get("typed") != null ? pair.node().get("typed") : pair.node().get("dashboard");
    JsonNode typed = typedOrDashboard == null ? null : typedOrDashboard.deepCopy();
    JsonNode user = pair.node().get("user") == null ? null : pair.node().get("user").deepCopy();

    binder.bindEs(esBody);
    if (typed instanceof ObjectNode node) {
      binder.identifierText(node, "search");
      binder.field(node, "dacIds", Kind.DAC);
      if (node.get("scope") instanceof ObjectNode scope) {
        binder.field(scope, "dacIds", Kind.DAC);
        binder.field(scope, "datasetIds", Kind.DATASET);
        binder.field(scope, "datasetIdentifiers", Kind.IDENTIFIER);
        binder.field(scope, "studyId", Kind.STUDY);
      }
    }
    if (user instanceof ObjectNode node) {
      binder.field(node, "userId", Kind.USER);
      binder.field(node, "email", Kind.EMAIL);
      binder.field(node, "dacIds", Kind.DAC);
      binder.field(node, "chairDacIds", Kind.DAC);
      binder.field(node, "institutionId", Kind.INSTITUTION);
    }
    if (!binder.missing.isEmpty()) {
      return new NotBound(pair, binder.missing);
    }
    return new Bound(pair, esBody, typed, user);
  }

  private enum Kind {
    USER("userIds"),
    EMAIL("emails"),
    DAC("dacIds"),
    INSTITUTION("institutionIds"),
    DATASET("datasetIds"),
    IDENTIFIER("datasetIdentifiers"),
    STUDY("studyIds");

    private final String label;

    Kind(String label) {
      this.label = label;
    }
  }

  /** The ES fields that hold each kind of value. */
  private static final Map<String, Kind> ES_FIELDS =
      Map.of(
          "createUserId", Kind.USER,
          "study.dataSubmitterId", Kind.USER,
          "study.dataCustodianEmail", Kind.EMAIL,
          "dacId", Kind.DAC,
          "submitter.institution.id", Kind.INSTITUTION,
          "_id", Kind.DATASET,
          "datasetId", Kind.DATASET,
          "datasetIdentifier", Kind.IDENTIFIER,
          "study.studyId", Kind.STUDY);

  private static final String EXACT_SUBFIELD = ".keyword";

  /** The shape of a dataset identifier, such as DUOS-000101, in any case. */
  private static final Pattern IDENTIFIER_TEXT =
      Pattern.compile("duos-\\d{6,}", Pattern.CASE_INSENSITIVE);

  private static final class Binder {
    private final ParityBindings bindings;
    private final TreeSet<String> missing = new TreeSet<>();

    Binder(ParityBindings bindings) {
      this.bindings = bindings;
    }

    /**
     * Binds each ES clause on a field of {@link #ES_FIELDS}, with or without a {@code .keyword}
     * suffix, and the values of an {@code ids} query, which are dataset ids. A clause object on
     * such a field binds its {@code value} (the long form of {@code term}); any other object on it,
     * such as a range, cannot be bound, so the field goes to {@code missing}. A sort names a field,
     * so it stays.
     */
    void bindEs(JsonNode node) {
      if (node instanceof ObjectNode object) {
        for (Iterator<String> names = object.fieldNames(); names.hasNext(); ) {
          String name = names.next();
          JsonNode value = object.get(name);
          if ("sort".equals(name)) {
            continue;
          }
          if ("ids".equals(name) && value instanceof ObjectNode ids && ids.has("values")) {
            field(ids, "values", Kind.DATASET);
            continue;
          }
          if ("multi_match".equals(name) && value instanceof ObjectNode match) {
            identifierText(match, "query");
            continue;
          }
          Kind kind = ES_FIELDS.get(baseField(name));
          if (kind == null) {
            bindEs(value);
          } else if (value instanceof ObjectNode clause) {
            if (clause.path("value").isValueNode()) {
              field(clause, "value", kind);
            } else {
              missing.add(name);
            }
          } else {
            field(object, name, kind);
          }
        }
      } else if (node instanceof ArrayNode array) {
        array.forEach(this::bindEs);
      }
    }

    private static String baseField(String name) {
      return name.endsWith(EXACT_SUBFIELD)
          ? name.substring(0, name.length() - EXACT_SUBFIELD.length())
          : name;
    }

    /**
     * Binds a search text that is a whole dataset identifier, such as the search of a pair that
     * looks up one dataset. As for any other identifier, a missing binding makes the pair not
     * bound. Other search text has no catalog value, so it stays, whatever the bindings hold.
     */
    void identifierText(ObjectNode parent, String name) {
      JsonNode value = parent.get(name);
      if (value != null && value.isTextual() && IDENTIFIER_TEXT.matcher(value.asText()).matches()) {
        parent.set(name, replace(value, Kind.IDENTIFIER));
      }
    }

    /** Replaces the value, or each value of the array, of a field. */
    void field(ObjectNode parent, String name, Kind kind) {
      JsonNode value = parent.get(name);
      if (value == null || value.isNull()) {
        return;
      }
      if (value instanceof ArrayNode array) {
        for (int i = 0; i < array.size(); i++) {
          array.set(i, replace(array.get(i), kind));
        }
      } else {
        parent.set(name, replace(value, kind));
      }
    }

    private JsonNode replace(JsonNode original, Kind kind) {
      if (!original.isValueNode()) {
        return original;
      }
      String catalogValue = original.asText();
      Object bound = lookup(kind, catalogValue);
      if (bound == null) {
        missing.add(kind == Kind.EMAIL ? kind.label : kind.label + ":" + catalogValue);
        return original;
      }
      if (kind == Kind.IDENTIFIER) {
        String text = bound.toString();
        // The case of the catalog value stays: a lower case catalog value binds a lower case one.
        return TextNode.valueOf(
            catalogValue.equals(catalogValue.toLowerCase(Locale.ROOT))
                ? text.toLowerCase(Locale.ROOT)
                : text);
      }
      if (bound instanceof Integer number && !original.isTextual()) {
        return IntNode.valueOf(number);
      }
      return TextNode.valueOf(bound.toString());
    }

    private Object lookup(Kind kind, String catalogValue) {
      return switch (kind) {
        case USER -> bindings.userIds.get(catalogValue);
        case EMAIL -> bindings.emails.get(catalogValue);
        case DAC -> bindings.dacIds.get(catalogValue);
        case INSTITUTION -> bindings.institutionIds.get(catalogValue);
        case DATASET -> bindings.datasetIds.get(catalogValue);
        case STUDY -> bindings.studyIds.get(catalogValue);
        case IDENTIFIER ->
            bindings.datasetIdentifiers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(catalogValue))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
      };
    }
  }
}
