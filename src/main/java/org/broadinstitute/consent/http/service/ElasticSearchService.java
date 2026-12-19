package org.broadinstitute.consent.http.service;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.http.entity.ContentType;
import org.apache.http.nio.entity.NStringEntity;
import org.apache.http.util.EntityUtils;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.ElasticSearchHits;
import org.broadinstitute.consent.http.models.elastic_search.ElasticSearchInfo;
import org.broadinstitute.consent.http.models.elastic_search.ElasticSearchVersion;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.ResponseException;
import org.elasticsearch.client.RestClient;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;

public class ElasticSearchService implements ConsentLogger {

  private static final String BULK_ERROR = "error";
  private static final Pattern ERROR_TYPE = Pattern.compile("[a-z_]{1,100}");
  private static final Pattern FAILED_FIELD =
      Pattern.compile("(?:\\[\\d+:\\d+] )?failed to parse field \\[([A-Za-z0-9_.]{1,200})] ");

  private final RestClient esClient;
  private final ElasticSearchConfiguration esConfig;
  private final DatasetDocumentBuilder documentBuilder;
  private final DatasetDAO datasetDAO;
  private final DatasetServiceDAO datasetServiceDAO;
  private final StudyDAO studyDAO;

  /** With search row writes on, PostgreSQL owns {@code indexed_date}, not the index writes. */
  private final boolean searchRowWrites;

  private final boolean searchesDisabled;
  private final boolean indexingDisabled;

  private String indexKey;

  public ElasticSearchService(
      Jdbi jdbi,
      DatasetServiceDAO datasetServiceDAO,
      RestClient esClient,
      ElasticSearchConfiguration esConfig,
      OntologyService ontologyService,
      AssetDataUse assetDataUse) {
    this(jdbi, datasetServiceDAO, esClient, esConfig, ontologyService, assetDataUse, false);
  }

  public ElasticSearchService(
      Jdbi jdbi,
      DatasetServiceDAO datasetServiceDAO,
      RestClient esClient,
      ElasticSearchConfiguration esConfig,
      OntologyService ontologyService,
      AssetDataUse assetDataUse,
      boolean searchRowWrites) {
    this.searchRowWrites = searchRowWrites;
    this.searchesDisabled = esConfig.isSearchesDisabled();
    this.indexingDisabled = esConfig.isIndexingDisabled();
    this.esClient = esClient;
    this.esConfig = esConfig;
    this.datasetDAO = jdbi.onDemand(DatasetDAO.class);
    this.datasetServiceDAO = datasetServiceDAO;
    this.studyDAO = jdbi.onDemand(StudyDAO.class);
    this.documentBuilder = new DatasetDocumentBuilder(jdbi, ontologyService, assetDataUse);
  }

  private static final int MAX_RESULT_WINDOW = 10000;
  private static final int SCAN_PAGE_SIZE = 1000;
  private static final String SCAN_KEEP_ALIVE = "1m";
  private static final String TIMED_OUT = "timed_out";

  private static final String BULK_HEADER =
      """
      { "index": {"%s": "dataset", "_id": "%d"} }
      """;

  /** A bulk response for a send that had no published dataset to send. */
  private static final String NOTHING_SENT = "{\"errors\":false,\"items\":[]}";

  private static final String INDEXING_DISABLED = "Elasticsearch indexing is disabled";

  private static final String DELETE_QUERY =
      """
      { "query": { "bool": { "must": [ { "match": { "_index": "dataset" } }, { "match": { "_id": "%d" } } ] } } }
      """;

  /**
   * Sends a request to Elasticsearch. The client's exceptions carry the cluster host and, for a
   * refused request, the request URI and Elasticsearch's error body, so that detail goes only to
   * the log. When Elasticsearch rejects a caller's query with a 400, the caller gets a generic
   * IOException, which {@code Resource} returns as a 400. A failure to reach Elasticsearch becomes
   * an {@link ElasticSearchUnavailableException}, which no handler maps, so it is a generic 500.
   * Any other refusal, such as a 403 for an expired key or a 400 for a request Consent built, is
   * thrown unchanged and is also a generic 500.
   *
   * @param callersQuery whether the request carries a query the caller wrote
   */
  private org.elasticsearch.client.Response send(Request request, boolean callersQuery)
      throws IOException {
    try {
      return esClient.performRequest(request);
    } catch (ResponseException e) {
      if (callersQuery && e.getResponse().getStatusLine().getStatusCode() == 400) {
        logWarn("Elasticsearch rejected a query: " + e.getMessage());
        throw new IOException("Invalid Elasticsearch query");
      }
      throw e;
    } catch (IOException e) {
      logWarn("Elasticsearch could not be reached", e);
      throw new ElasticSearchUnavailableException(e);
    }
  }

  /** Elasticsearch could not be reached. Its message names no host; the cause keeps the detail. */
  static class ElasticSearchUnavailableException extends IOException {
    ElasticSearchUnavailableException(IOException cause) {
      super("Elasticsearch could not be reached", cause);
    }
  }

  private Response performRequest(Request request) throws IOException {
    return performRequest(request, false);
  }

  private Response performRequest(Request request, boolean callersQuery) throws IOException {
    var response = send(request, callersQuery);
    var status = response.getStatusLine().getStatusCode();
    if (status != 200) {
      throw new IOException("Invalid Elasticsearch query");
    }
    var body = new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
    return Response.status(status).entity(body).build();
  }

  String getIndexKey() {
    if (this.indexKey != null) {
      return this.indexKey;
    }
    // nosemgrep
    String defaultKey = "_index";
    try {
      Request request = new Request(HttpMethod.GET, "/");
      Response response = performRequest(request);
      ElasticSearchInfo info =
          GsonUtil.getInstance().fromJson(response.getEntity().toString(), ElasticSearchInfo.class);
      if (info != null && info.version() != null && info.version().number() != null) {
        ElasticSearchVersion version = info.version();
        int majorVersion = Integer.parseInt(version.number().split("\\.")[0]);
        String distribution = version.distribution();
        if (distribution == null && majorVersion < 7) {
          defaultKey = "_type";
        }
      }
    } catch (Exception e) {
      logWarn(
          "Unable to get Elasticsearch index key, defaulting to "
              + defaultKey
              + ": "
              + e.getMessage());
    }
    return setIndexKey(defaultKey);
  }

  String setIndexKey(String indexKey) {
    this.indexKey = indexKey;
    return this.indexKey;
  }

  public Response indexDatasetTerms(List<DatasetTerm> datasets) throws IOException {
    if (indexingDisabled) {
      return Response.ok(NOTHING_SENT, MediaType.APPLICATION_JSON).build();
    }
    List<String> bulkApiCall = new ArrayList<>();

    datasets.forEach(
        dsTerm -> {
          bulkApiCall.add(BULK_HEADER.formatted(getIndexKey(), dsTerm.getDatasetId()));
          JsonElement document = GsonUtil.getInstance().toJsonTree(dsTerm);
          bulkApiCall.add(GsonUtil.getInstance().toJson(AssetDates.normalize(document)) + "\n");
        });

    Request bulkRequest =
        new Request(HttpMethod.PUT, "/" + esConfig.getDatasetIndexName() + "/_bulk");

    bulkRequest.setEntity(
        new NStringEntity(String.join("", bulkApiCall) + "\n", ContentType.APPLICATION_JSON));
    Set<Integer> sent =
        datasets.stream().map(DatasetTerm::getDatasetId).collect(Collectors.toSet());
    if (!searchRowWrites) {
      // Stamped even if the request fails, so later syncs keep retrying the dataset.
      updateDatasetIndexDateForDatasets(sent);
    }
    Response response = performRequest(bulkRequest);
    // A bulk request answers 200 even when Elasticsearch rejected some of its documents.
    JsonObject body = bulkBody(response);
    Optional<Set<Integer>> rejected = rejectedIds(body);
    // Without an items list the body does not show which documents Elasticsearch accepted.
    if (rejected.isPresent() && body.get("items") instanceof JsonArray) {
      confirmIndexed(
          sent.stream().filter(id -> !rejected.get().contains(id)).collect(Collectors.toSet()));
    }
    if (rejected.map(ids -> !ids.isEmpty()).orElse(true)) {
      logWarn(
          "Elasticsearch rejected datasets %s%s"
              .formatted(rejected.orElse(sent), rejectionCauses(body)));
      return Response.status(Status.INTERNAL_SERVER_ERROR).entity(response.getEntity()).build();
    }
    return response;
  }

  /**
   * The datasets a bulk response says Elasticsearch rejected, or empty when a rejected document
   * names no dataset id, or the body flags errors without naming a rejected document.
   */
  static Optional<Set<Integer>> rejectedIds(Response response) {
    return rejectedIds(bulkBody(response));
  }

  private static Optional<Set<Integer>> rejectedIds(JsonObject body) {
    Set<Integer> ids = new HashSet<>();
    for (JsonObject item : bulkItems(body)) {
      if (item.has(BULK_ERROR)) {
        JsonElement id = item.get("_id");
        if (id == null || !id.isJsonPrimitive()) {
          return Optional.empty();
        }
        try {
          ids.add(Integer.valueOf(id.getAsString()));
        } catch (NumberFormatException e) {
          return Optional.empty();
        }
      }
    }
    return ids.isEmpty() && flagsErrors(body) ? Optional.empty() : Optional.of(ids);
  }

  /**
   * The error type and field of each rejection, with a count. The reason text is left out because
   * it can quote the document's values.
   */
  static String rejectionCauses(JsonObject body) {
    Map<String, Integer> causes = new TreeMap<>();
    for (JsonObject item : bulkItems(body)) {
      if (item.get(BULK_ERROR) instanceof JsonObject error) {
        causes.merge(rejectionCause(error), 1, Integer::sum);
      }
    }
    return causes.isEmpty()
        ? ""
        : causes.entrySet().stream()
            .map(cause -> "%s (%d)".formatted(cause.getKey(), cause.getValue()))
            .collect(Collectors.joining(", ", "; causes: ", ""));
  }

  private static String rejectionCause(JsonObject error) {
    String type = safeText(error.get("type"), ERROR_TYPE);
    if (!(error.get("reason") instanceof JsonPrimitive reason) || !reason.isString()) {
      return type;
    }
    Matcher field = FAILED_FIELD.matcher(reason.getAsString());
    return field.lookingAt() ? "%s at %s".formatted(type, field.group(1)) : type;
  }

  private static String safeText(JsonElement element, Pattern allowed) {
    return element instanceof JsonPrimitive primitive
            && primitive.isString()
            && allowed.matcher(primitive.getAsString()).matches()
        ? primitive.getAsString()
        : "unknown";
  }

  private static JsonObject bulkBody(Response response) {
    try {
      JsonElement body = JsonParser.parseString(String.valueOf(response.getEntity()));
      return body.isJsonObject() ? body.getAsJsonObject() : new JsonObject();
    } catch (RuntimeException e) {
      return new JsonObject();
    }
  }

  private static boolean flagsErrors(JsonObject body) {
    JsonElement errors = body.get("errors");
    return errors != null
        && errors.isJsonPrimitive()
        && errors.getAsJsonPrimitive().isBoolean()
        && errors.getAsBoolean();
  }

  private static List<JsonObject> bulkItems(JsonObject body) {
    JsonElement items = body.get("items");
    if (items == null || !items.isJsonArray()) {
      return List.of();
    }
    return items.getAsJsonArray().asList().stream()
        .filter(JsonElement::isJsonObject)
        .map(item -> item.getAsJsonObject().get("index"))
        .filter(index -> index != null && index.isJsonObject())
        .map(JsonElement::getAsJsonObject)
        .toList();
  }

  /**
   * With search row writes on, it clears no {@code indexed_date}: run the library removal first.
   */
  public Response deleteIndex(Integer datasetId, Integer userId) throws IOException {
    if (indexingDisabled) {
      // A rollback to the index reads the confirmation again, so it must not outlive the removal.
      databaseTime().ifPresent(at -> clearIndexConfirmed(datasetId, at));
      return Response.ok().build();
    }
    if (searchRowWrites) {
      return deleteDocument(datasetId);
    }
    Request deleteRequest =
        new Request(HttpMethod.POST, "/" + esConfig.getDatasetIndexName() + "/_delete_by_query");
    deleteRequest.addParameter("conflicts", "proceed");
    deleteRequest.setEntity(
        new NStringEntity(DELETE_QUERY.formatted(datasetId), ContentType.APPLICATION_JSON));
    updateDatasetIndexDate(datasetId, userId, false);
    // Taken after indexed_date is cleared: a later confirmation needed a newer index to set it
    // again.
    Optional<Instant> intentClearedAt = databaseTime();
    Response response = performRequest(deleteRequest);
    if (deletedCleanly(bulkBody(response))) {
      intentClearedAt.ifPresent(at -> clearIndexConfirmed(datasetId, at));
    } else {
      logWarn("Elasticsearch did not confirm deleting dataset %d".formatted(datasetId));
    }
    return response;
  }

  /** Unlike a delete by query, a delete by id also finds a document not yet refreshed. */
  private Response deleteDocument(Integer datasetId) throws IOException {
    Optional<Instant> intentClearedAt = databaseTime();
    String body = deleteById(String.valueOf(datasetId));
    Response response = Response.ok(body, MediaType.APPLICATION_JSON).build();
    if (documentGone(bulkBody(response))) {
      intentClearedAt.ifPresent(at -> clearIndexConfirmed(datasetId, at));
      return response;
    }
    logWarn("Elasticsearch did not confirm deleting dataset %d".formatted(datasetId));
    return Response.status(Status.INTERNAL_SERVER_ERROR).entity(body).build();
  }

  /**
   * Deletes a document that a scan found and the published set does not hold. For a dataset id it
   * also clears the confirmation, as a removal does.
   *
   * @return whether Elasticsearch deleted the document; not_found is no delete, since the scan just
   *     saw it
   */
  boolean deleteExtraDocument(String documentId) throws IOException {
    // A path of "." or ".." could resolve to the index itself and delete it whole.
    if (documentId.isBlank() || documentId.equals(".") || documentId.equals("..")) {
      logWarn("Refused to delete an Elasticsearch document with id \"%s\"".formatted(documentId));
      return false;
    }
    Integer datasetId = PublicationCheck.datasetId(documentId);
    if (datasetId != null) {
      Response response = deleteDocument(datasetId);
      return HttpStatusCodes.isSuccess(response.getStatus()) && documentDeleted(bulkBody(response));
    }
    return documentDeleted(
        bulkBody(Response.ok(deleteById(documentId), MediaType.APPLICATION_JSON).build()));
  }

  /** Makes each write so far visible to a scan. */
  void refreshIndex() throws IOException {
    JsonObject body =
        json(
            performRequest(
                new Request(HttpMethod.POST, "/" + esConfig.getDatasetIndexName() + "/_refresh")));
    // A refresh answers 200 even when a shard failed to refresh.
    if (body.get("_shards") instanceof JsonObject shards
        && shards.get("failed") instanceof JsonPrimitive failed
        && failed.isNumber()
        && failed.getAsLong() > 0) {
      throw new IOException("An Elasticsearch shard failed to refresh");
    }
  }

  /** The body of Elasticsearch's answer to a refreshing delete by id; a 404 is an answer too. */
  private String deleteById(String documentId) throws IOException {
    String id = URLEncoder.encode(documentId, StandardCharsets.UTF_8).replace("+", "%20");
    // BULK_HEADER names "dataset" as the index, or as the type on an old cluster.
    String path =
        "_type".equals(getIndexKey())
            ? "/%s/dataset/%s".formatted(esConfig.getDatasetIndexName(), id)
            : "/dataset/_doc/%s".formatted(id);
    Request deleteRequest = new Request(HttpMethod.DELETE, path);
    deleteRequest.addParameter(RestClient.IGNORE_RESPONSE_CODES_PARAM, "404");
    deleteRequest.addParameter("refresh", "true");
    org.elasticsearch.client.Response esResponse;
    try {
      esResponse = esClient.performRequest(deleteRequest);
    } catch (ResponseException e) {
      esResponse = e.getResponse();
    }
    return esResponse.getEntity() == null
        ? ""
        : EntityUtils.toString(esResponse.getEntity(), StandardCharsets.UTF_8);
  }

  private static boolean documentDeleted(JsonObject body) {
    return body.get("result") instanceof JsonPrimitive result
        && result.isString()
        && result.getAsString().equals("deleted");
  }

  private static boolean documentGone(JsonObject body) {
    return body.get("result") instanceof JsonPrimitive result
        && result.isString()
        && (result.getAsString().equals("deleted") || result.getAsString().equals("not_found"));
  }

  /**
   * Only a delete that removed a document, with no conflict, failure or timeout, shows the document
   * is gone: with conflicts=proceed a conflict is only counted, and a document indexed within the
   * refresh interval is not yet visible to the query, so it answers deleted 0.
   */
  private static boolean deletedCleanly(JsonObject body) {
    return count(body, "deleted") > 0
        && count(body, "version_conflicts") == 0
        && !(body.get(TIMED_OUT) instanceof JsonPrimitive timedOut
            && timedOut.isBoolean()
            && timedOut.getAsBoolean())
        && (!body.has("failures")
            || body.get("failures") instanceof JsonArray failures && failures.isEmpty());
  }

  private static long count(JsonObject body, String field) {
    return body.get(field) instanceof JsonPrimitive value && value.isNumber()
        ? value.getAsLong()
        : 0;
  }

  /**
   * A database error here only under-reports the datasets as listed until they are indexed again.
   */
  private void confirmIndexed(Set<Integer> ids) {
    if (ids.isEmpty()) {
      return;
    }
    try {
      datasetDAO.confirmDatasetsIndexed(ids);
    } catch (JdbiException e) {
      logWarn("Error recording datasets %s as indexed".formatted(ids), e);
    }
  }

  private Optional<Instant> databaseTime() {
    try {
      return Optional.ofNullable(datasetDAO.currentDatabaseTime());
    } catch (JdbiException e) {
      logWarn("Error reading the database time", e);
      return Optional.empty();
    }
  }

  private void clearIndexConfirmed(Integer datasetId, Instant intentClearedAt) {
    try {
      datasetDAO.clearDatasetIndexConfirmed(datasetId, intentClearedAt);
    } catch (JdbiException e) {
      logWarn("Error recording dataset %d as removed from the index".formatted(datasetId), e);
    }
  }

  /** Read-only: it changes neither Elasticsearch nor the database. */
  public PublicationCheck checkPublication() {
    if (indexingDisabled) {
      return PublicationCheck.of(
          new PublicationCheck.DocumentScan(List.of(), INDEXING_DISABLED), List.of());
    }
    PublicationCheck.DocumentScan scan = scanDocumentIds();
    return PublicationCheck.of(
        scan, scan.problem() == null ? datasetDAO.findIndexStates() : List.of());
  }

  /** Incomplete when a request or shard fails, a page times out, or it reads short of the total. */
  PublicationCheck.DocumentScan scanDocumentIds() {
    List<String> ids = new ArrayList<>();
    String scrollId = null;
    try {
      Request first =
          new Request(
              HttpMethod.POST,
              "/" + esConfig.getDatasetIndexName() + "/_search?scroll=" + SCAN_KEEP_ALIVE);
      first.setJsonEntity(
          """
          {"size": %d, "_source": false, "track_total_hits": true, "sort": ["_doc"]}
          """
              .formatted(SCAN_PAGE_SIZE));
      JsonObject page = json(performRequest(first));
      scrollId = scrollId(page, null);
      String firstProblem = pageProblem(page);
      if (firstProblem != null) {
        return new PublicationCheck.DocumentScan(ids, firstProblem);
      }
      long total = page.getAsJsonObject("hits").getAsJsonObject("total").get("value").getAsLong();
      while (true) {
        scrollId = scrollId(page, scrollId);
        String pageProblem = pageProblem(page);
        if (pageProblem != null) {
          return new PublicationCheck.DocumentScan(ids, pageProblem);
        }
        JsonArray hits = page.getAsJsonObject("hits").getAsJsonArray("hits");
        if (hits.isEmpty()) {
          break;
        }
        hits.forEach(hit -> ids.add(hit.getAsJsonObject().get("_id").getAsString()));
        Request next = new Request(HttpMethod.POST, "/_search/scroll");
        next.setJsonEntity(
            GsonUtil.getInstance()
                .toJson(Map.of("scroll", SCAN_KEEP_ALIVE, "scroll_id", scrollId)));
        page = json(performRequest(next));
      }
      if (ids.size() != total) {
        return new PublicationCheck.DocumentScan(
            ids, "Read %d of %d documents".formatted(ids.size(), total));
      }
      return new PublicationCheck.DocumentScan(ids, null);
    } catch (IOException | RuntimeException e) {
      logWarn("Unable to scan the dataset index", e);
      return new PublicationCheck.DocumentScan(ids, "The Elasticsearch scan failed");
    } finally {
      clearScroll(scrollId);
    }
  }

  private static String scrollId(JsonObject page, String previous) {
    return page.has("_scroll_id") ? page.get("_scroll_id").getAsString() : previous;
  }

  /** Why a search body holds only part of the result, or null for a complete body. */
  static String pageProblem(JsonObject page) {
    if (page.has(TIMED_OUT) && page.get(TIMED_OUT).getAsBoolean()) {
      return "An Elasticsearch request timed out";
    }
    JsonObject shards = page.getAsJsonObject("_shards");
    if (shards != null && shards.has("failed") && shards.get("failed").getAsLong() > 0) {
      return "An Elasticsearch shard failed";
    }
    return null;
  }

  private void clearScroll(String scrollId) {
    if (scrollId == null) {
      return;
    }
    try {
      Request clear = new Request(HttpMethod.DELETE, "/_search/scroll");
      clear.setJsonEntity(GsonUtil.getInstance().toJson(Map.of("scroll_id", List.of(scrollId))));
      EntityUtils.consume(send(clear, false).getEntity());
    } catch (IOException | RuntimeException e) {
      logWarn("Unable to clear the scroll of the dataset index scan", e);
    }
  }

  private static JsonObject json(Response response) {
    return GsonUtil.getInstance().fromJson(response.getEntity().toString(), JsonObject.class);
  }

  public boolean invalidResultWindow(String query) {
    try {
      var queryJson = GsonUtil.getInstance().fromJson(query, Map.class);

      long size = (long) queryJson.getOrDefault("size", 10L);
      long from = (long) queryJson.getOrDefault("from", 0L);

      return from + size > MAX_RESULT_WINDOW;
    } catch (Exception e) {
      logWarn("Unable to parse query for result window validation: " + e.getMessage());
      return true;
    }
  }

  boolean validateQuery(String query) throws IOException {
    if (invalidResultWindow(query)) {
      return false;
    }

    // Remove `sort`, `size` and `from` parameters from query, otherwise validation will fail
    var modifiedQuery =
        query
            .replaceAll("\"sort\": ?\\[(.*?)\\],?", "")
            .replaceAll("\"size\": ?\\d+,?", "")
            .replaceAll("\"from\": ?\\d+,?", "");

    Request validateRequest =
        new Request(HttpMethod.GET, "/" + esConfig.getDatasetIndexName() + "/_validate/query");
    validateRequest.setEntity(new NStringEntity(modifiedQuery, ContentType.APPLICATION_JSON));
    Response response = performRequest(validateRequest, true);

    var entity = response.getEntity().toString();
    var json = GsonUtil.getInstance().fromJson(entity, Map.class);

    return (boolean) json.get("valid");
  }

  public Response searchDatasets(String query) throws IOException {
    requireSearches();
    if (!validateQuery(query)) {
      throw new IOException("Invalid Elasticsearch query");
    }

    Request searchRequest =
        new Request(HttpMethod.GET, "/" + esConfig.getDatasetIndexName() + "/_search");
    searchRequest.setEntity(new NStringEntity(query, ContentType.APPLICATION_JSON));

    Response response = performRequest(searchRequest, true);

    var entity = response.getEntity().toString();
    var json = GsonUtil.getInstance().fromJson(entity, ElasticSearchHits.class);
    var hits = json.getHits();

    return Response.ok().entity(hits).build();
  }

  public InputStream searchDatasetsStream(String query) throws IOException {
    requireSearches();
    if (invalidResultWindow(query)) {
      throw new IOException("Invalid Elasticsearch query");
    }
    Request searchRequest =
        new Request(HttpMethod.GET, "/" + esConfig.getDatasetIndexName() + "/_search");
    searchRequest.setEntity(new NStringEntity(query, ContentType.APPLICATION_JSON));
    var response = send(searchRequest, true);
    var status = response.getStatusLine().getStatusCode();
    if (status != 200) {
      throw new IOException("Invalid Elasticsearch query");
    }
    return response.getEntity().getContent();
  }

  /**
   * Runs the search body as written and returns Elasticsearch's whole response (hits, total and
   * aggregations). It does not validate the query first. The parity replay reads it. A refusal is
   * thrown unchanged and not logged: its message holds Elasticsearch's error body, which can quote
   * the query, and the replay reports only the exception class.
   */
  public String searchDatasetsRaw(String body) throws IOException {
    requireSearches();
    Request searchRequest =
        new Request(HttpMethod.GET, "/" + esConfig.getDatasetIndexName() + "/_search");
    searchRequest.setEntity(new NStringEntity(body, ContentType.APPLICATION_JSON));
    var response = send(searchRequest, false);
    var status = response.getStatusLine().getStatusCode();
    if (status != 200) {
      throw new IOException("Elasticsearch search failed: " + status);
    }
    String raw =
        new String(response.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
    // A 200 can still hold only part of the result: the search timed out, or a shard failed.
    String problem = pageProblem(GsonUtil.getInstance().fromJson(raw, JsonObject.class));
    if (problem != null) {
      throw new IOException(problem);
    }
    return raw;
  }

  private void requireSearches() {
    if (searchesDisabled) {
      throw new ServiceUnavailableException("Elasticsearch searches are disabled");
    }
  }

  public Reindex indexStudy(Integer studyId) {
    return indexStudy(studyId, Set.of());
  }

  /**
   * Reindexes the study's indexed datasets; adds {@code newDatasetIds} while row writes are off.
   */
  public Reindex indexStudy(Integer studyId, Collection<Integer> newDatasetIds) {
    return reindex(studyDAO.findDatasetIdsByStudyId(studyId), Set.copyOf(newDatasetIds));
  }

  /**
   * Synchronize the dataset in the ES index. This will only index the dataset if it has been
   * previously indexed, UNLESS the force argument is true which means it will index the dataset and
   * update the dataset's last indexed date value. With search row writes on, force has no effect:
   * only a published dataset is sent, and its indexed date is left alone.
   *
   * @param dataset The Dataset
   * @param force Boolean to force the index update regardless of dataset's indexed date status.
   */
  public void synchronizeDatasetInESIndex(Dataset dataset, boolean force) {
    if (force || isIndexed(dataset)) {
      try (var response = indexDataset(dataset.getDatasetId())) {
        if (!HttpStatusCodes.isSuccess(response.getStatus())) {
          logWarn("Response error, unable to index dataset: %s".formatted(dataset.getDatasetId()));
        }
      } catch (IOException e) {
        logWarn("Exception, unable to index dataset: %s".formatted(dataset.getDatasetId()), e);
      }
    }
  }

  protected void synchronizeDatasetListInESIndex(List<Dataset> datasets) {
    try (var response = indexDatasetList(datasets)) {
      if (!HttpStatusCodes.isSuccess(response.getStatus())) {
        logWarn("Response error, unable to index datasets");
      }
    } catch (IOException e) {
      logWarn("Exception, unable to index datasets", e);
    }
  }

  public Response indexDataset(Integer datasetId) throws IOException {
    return indexDatasets(List.of(datasetId));
  }

  /** Sent to the index at least once and not removed by an admin, even if that request failed. */
  public static boolean isIndexed(Dataset dataset) {
    return dataset.getIndexedDate() != null;
  }

  /** Which datasets a reindex sent, and which of those Elasticsearch did not index. */
  /**
   * @param requestFailed whether the bulk request got no answer, so a retry of each dataset would
   *     fail the same way
   */
  public record Reindex(Set<Integer> sent, Set<Integer> failed, boolean requestFailed) {
    public Reindex(Set<Integer> sent, Set<Integer> failed) {
      this(sent, failed, false);
    }
  }

  public boolean isIndexingDisabled() {
    return indexingDisabled;
  }

  /** Reindexes, in one bulk request, only those of the datasets already in the index. */
  public Reindex reindexIndexedDatasets(Collection<Integer> datasetIds) {
    return reindex(datasetIds, Set.of());
  }

  private Reindex reindex(Collection<Integer> datasetIds, Set<Integer> newDatasetIds) {
    if (datasetIds.isEmpty() || indexingDisabled) {
      return new Reindex(Set.of(), Set.of());
    }
    // Until the lookup says which are indexed, a failure counts against every dataset.
    Set<Integer> sent = Set.copyOf(datasetIds);
    try {
      List<Dataset> datasets =
          datasetDAO.findDatasetsByIdList(List.copyOf(datasetIds)).stream()
              .filter(
                  d ->
                      isIndexed(d)
                          || (!searchRowWrites && newDatasetIds.contains(d.getDatasetId())))
              .toList();
      sent = datasets.stream().map(Dataset::getDatasetId).collect(Collectors.toUnmodifiableSet());
      if (sent.isEmpty()) {
        return new Reindex(sent, Set.of());
      }
      attachStudies(datasets);
      return sendToIndex(datasets, sent);
    } catch (IOException e) {
      logWarn("Unable to reindex datasets %s".formatted(sent), e);
      return new Reindex(sent, sent, true);
    } catch (RuntimeException e) {
      logWarn("Unable to reindex datasets %s".formatted(sent), e);
      return new Reindex(sent, sent);
    }
  }

  private Reindex sendToIndex(List<Dataset> datasets, Set<Integer> sent) throws IOException {
    try (Response response = indexDatasetList(datasets)) {
      return new Reindex(
          sent,
          HttpStatusCodes.isSuccess(response.getStatus())
              ? unacknowledged(response, sent)
              : failed(response, sent));
    }
  }

  private static Set<Integer> unacknowledged(Response response, Set<Integer> sent) {
    Set<Integer> acknowledged = acknowledgedIds(bulkBody(response));
    return sent.stream()
        .filter(id -> !acknowledged.contains(id))
        .collect(Collectors.toUnmodifiableSet());
  }

  /** The datasets a bulk response names with no error; a body with no items names none. */
  static Set<Integer> acknowledgedIds(JsonObject body) {
    Set<Integer> ids = new HashSet<>();
    for (JsonObject item : bulkItems(body)) {
      if (!item.has(BULK_ERROR) && item.get("_id") instanceof JsonPrimitive id) {
        try {
          ids.add(Integer.valueOf(id.getAsString()));
        } catch (NumberFormatException e) {
          // Not a dataset id, so it acknowledges no dataset.
        }
      }
    }
    return ids;
  }

  /** The datasets the bulk response names as rejected, or all of them when it names none. */
  private static Set<Integer> failed(Response response, Set<Integer> sent) {
    return rejectedIds(response).filter(ids -> !ids.isEmpty()).orElse(sent);
  }

  public Response indexDatasets(List<Integer> datasetIds) throws IOException {
    if (indexingDisabled) {
      return Response.ok(NOTHING_SENT, MediaType.APPLICATION_JSON).build();
    }
    logInfo("Fetching %d datasets from database".formatted(datasetIds.size()));
    List<Dataset> datasets = datasetDAO.findDatasetsByIdList(datasetIds);
    logInfo("Fetched %d datasets from database".formatted(datasets.size()));
    attachStudies(datasets);
    return indexDatasetList(datasets);
  }

  /** Datasets in list context may not have their study populated, which indexing needs. */
  private void attachStudies(List<Dataset> datasets) {
    Map<Integer, Study> studyCache = new HashMap<>();
    datasets.forEach(
        dataset -> {
          if (dataset.getStudyId() != null) {
            dataset.setStudy(
                studyCache.computeIfAbsent(
                    dataset.getStudyId(),
                    k -> {
                      logInfo("Fetching study id %d from database".formatted(k));
                      Study study = studyDAO.findStudyById(k);
                      logInfo("Study id %d fetched.".formatted(k));
                      return study;
                    }));
          }
        });
  }

  public Response indexDatasetList(List<Dataset> datasets) throws IOException {
    if (indexingDisabled) {
      return Response.ok(NOTHING_SENT, MediaType.APPLICATION_JSON).build();
    }
    if (searchRowWrites) {
      List<Dataset> found = datasets.stream().filter(Objects::nonNull).toList();
      datasets = found.stream().filter(ElasticSearchService::isIndexed).toList();
      // A dataset that is not published is not an error: a refresh has nothing to send for it.
      if (datasets.isEmpty() && !found.isEmpty()) {
        return Response.ok(NOTHING_SENT, MediaType.APPLICATION_JSON).build();
      }
    }
    // Resolved once for the whole batch rather than per dataset
    Map<Integer, Set<DACAutomationRuleType>> enabledRulesByDacId =
        documentBuilder.resolveEnabledRulesByDacId().orElse(null);
    List<DatasetTerm> datasetTerms =
        datasets.parallelStream()
            .filter(Objects::nonNull)
            .map(dataset -> documentBuilder.toDatasetTerm(dataset, enabledRulesByDacId))
            .toList();
    if (datasetTerms.isEmpty()) {
      return Response.status(Status.NOT_FOUND).build();
    }
    return indexDatasetTerms(datasetTerms);
  }

  /**
   * Sequentially index datasets to ElasticSearch by ID list. Note that this is intended for large
   * lists of dataset ids. For small sets of datasets (i.e. <~25), it is efficient to index them in
   * bulk using the {@link #indexDatasets(List)} method.
   *
   * @param datasetIds List of Dataset IDs to index
   * @return StreamingOutput of ElasticSearch responses from indexing datasets
   */
  public StreamingOutput indexDatasetIds(List<Integer> datasetIds) {
    if (indexingDisabled) {
      throw new ConsentConflictException(INDEXING_DISABLED);
    }
    return output -> {
      try (Response response = indexDatasets(datasetIds)) {
        output.write(response.getEntity().toString().getBytes());
        output.write("\n".getBytes());
      } catch (IOException e) {
        logWarn("Error indexing datasets", e);
        output.write("Error indexing datasets".getBytes());
        output.write("\n".getBytes());
      }
    };
  }

  protected void updateDatasetIndexDate(Integer datasetId, Integer userId, boolean indexed) {
    // It is possible that a dataset has been deleted. If so, we don't want to try and update it.
    // Only the dataset's existence matters here, so avoid assembling the full dataset.
    if (datasetDAO.findDatasetIdById(datasetId) != null) {
      try {
        datasetServiceDAO.updateDatasetIndex(datasetId, userId, indexed);
      } catch (JdbiException e) {
        // We don't want to send these to Sentry, but we do want to log them for follow up off cycle
        logWarn("Error updating dataset indexed date for dataset id: %d ".formatted(datasetId), e);
      }
    }
  }

  protected void updateDatasetIndexDateForDatasets(Set<Integer> ids) {
    if (ids != null && !ids.isEmpty()) {
      datasetDAO.updateDatasetsIndexedDate(ids);
    }
  }
}
