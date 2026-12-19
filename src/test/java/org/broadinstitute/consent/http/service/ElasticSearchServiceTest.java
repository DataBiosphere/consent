package org.broadinstitute.consent.http.service;

import static jakarta.ws.rs.core.Response.Status.fromStatusCode;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.assets;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.data;
import static org.broadinstitute.consent.http.rules.DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.io.IOUtils;
import org.apache.http.HttpEntity;
import org.apache.http.HttpHost;
import org.apache.http.HttpVersion;
import org.apache.http.StatusLine;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.message.BasicRequestLine;
import org.apache.http.message.BasicStatusLine;
import org.apache.http.nio.entity.NStringEntity;
import org.apache.http.util.EntityUtils;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DACAutomationRuleDAO;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.enumeration.SoApprovalModel;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.FileStorageObject;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.LibraryCard;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.PublicationCheck.Disagreement;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.rules.DACRuleAssignment;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.broadinstitute.consent.http.util.gson.JerseyGsonProvider;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.ResponseException;
import org.elasticsearch.client.RestClient;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ElasticSearchServiceTest extends AbstractTestHelper {

  private ElasticSearchService service;

  @Mock private RestClient esClient;

  @Mock private OntologyService ontologyService;

  @Mock private ElasticSearchConfiguration esConfig;

  @Mock private DacDAO dacDAO;

  @Mock private DACAutomationRuleDAO dacAutomationRuleDAO;

  @Mock private UserDAO userDao;

  @Mock private InstitutionDAO institutionDAO;

  @Mock private DatasetDAO datasetDAO;

  @Mock private DatasetServiceDAO datasetServiceDAO;

  @Mock private StudyDAO studyDAO;

  @Mock private Jdbi jdbi;

  @Mock private TranslationUtil translationUtil;

  private DatasetDocumentBuilder documentBuilder;

  @BeforeEach
  void initService() {
    when(jdbi.onDemand(DacDAO.class)).thenReturn(dacDAO);
    when(jdbi.onDemand(DACAutomationRuleDAO.class)).thenReturn(dacAutomationRuleDAO);
    when(jdbi.onDemand(UserDAO.class)).thenReturn(userDao);
    when(jdbi.onDemand(InstitutionDAO.class)).thenReturn(institutionDAO);
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(StudyDAO.class)).thenReturn(studyDAO);
    service =
        new ElasticSearchService(
            jdbi,
            datasetServiceDAO,
            esClient,
            esConfig,
            ontologyService,
            new AssetDataUse(translationUtil));
    service.setIndexKey("_index");
    documentBuilder =
        new DatasetDocumentBuilder(jdbi, ontologyService, new AssetDataUse(translationUtil));
  }

  /** An indexed dataset with its study and creator stubbed, ready to send to the index. */
  private Dataset indexedDataset() {
    Dataset dataset = indexedDatasetFoundWith();
    when(datasetDAO.findDatasetsByIdList(List.of(1))).thenReturn(List.of(dataset));
    return dataset;
  }

  /** Dataset 1, indexed, found by one lookup together with {@code others}. */
  private Dataset indexedDatasetFoundWith(Dataset... others) {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset dataset = datasetRecord.dataset;
    dataset.setDatasetId(1);
    dataset.setIndexedDate(new Date());
    if (others.length > 0) {
      List<Dataset> found = new ArrayList<>(List.of(dataset));
      found.addAll(List.of(others));
      when(datasetDAO.findDatasetsByIdList(any())).thenReturn(found);
    }
    when(studyDAO.findStudyById(dataset.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(any())).thenReturn(datasetRecord.createUser);
    return dataset;
  }

  private static DatasetTerm term(int datasetId) {
    DatasetTerm term = new DatasetTerm();
    term.setDatasetId(datasetId);
    return term;
  }

  private void mockElasticSearchResponse(String body) throws IOException {
    Response response = mock(Response.class);
    String reasonPhrase = fromStatusCode(200).getReasonPhrase();
    BasicStatusLine status = new BasicStatusLine(HttpVersion.HTTP_1_1, 200, reasonPhrase);
    HttpEntity entity = new NStringEntity(body, ContentType.APPLICATION_JSON);

    when(esClient.performRequest(any())).thenReturn(response);
    when(response.getStatusLine()).thenReturn(status);
    when(response.getEntity()).thenReturn(entity);
  }

  private Institution createInstitution() {
    Institution institution = new Institution();
    institution.setId(randomInt(1, 1000));
    return institution;
  }

  private User createUser(int start, int max) {
    User user = new User();
    user.setUserId(randomInt(start, max));
    user.setDisplayName(randomAlphabetic(10));
    user.setEmail(randomAlphabetic(10));
    Institution i = createInstitution();
    user.setInstitution(i);
    user.setInstitutionId(i.getId());
    return user;
  }

  private Dataset createDataset(User user, User updateUser, DataUse dataUse, Dac dac) {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(randomInt(1, 100));
    dataset.setAlias(dataset.getDatasetId());
    dataset.setDatasetIdentifier();
    dataset.setDeletable(true);
    dataset.setName(randomAlphabetic(10));
    dataset.setDatasetName(dataset.getName());
    dataset.setDacId(dac.getDacId());
    dataset.setDacApproval(true);
    dataset.setDataUse(dataUse);
    dataset.setCreateUser(user);
    dataset.setUpdateUserId(updateUser.getUserId());
    dataset.setCreateUserId(user.getUserId());
    dataset.setNihInstitutionalCertificationFile(new FileStorageObject());
    return dataset;
  }

  private Dac createDac() {
    Dac dac = new Dac();
    dac.setDacId(randomInt(1, 100));
    dac.setName(randomAlphabetic(10));
    return dac;
  }

  private Study createStudy(User user) {
    Study study = new Study();
    study.setName(randomAlphabetic(10));
    study.setDescription(randomAlphabetic(20));
    study.setStudyId(randomInt(1, 100));
    study.setPiName(randomAlphabetic(10));
    study.setDataTypes(List.of(randomAlphabetic(10)));
    study.setPublicVisibility(true);
    study.setCreateUserEmail(user.getEmail());
    study.setCreateUserId(user.getUserId());
    study.setCreateUserEmail(user.getEmail());
    return study;
  }

  private StudyProperty createStudyProperty(String key, PropertyType type) {
    StudyProperty prop = new StudyProperty();
    prop.setKey(key);
    prop.setType(type);
    switch (type) {
      case Boolean -> prop.setValue(true);
      case Json -> {
        var val = new JsonArray();
        val.add(randomAlphabetic(10));
        prop.setValue(val);
      }
      case Number -> prop.setValue(randomInt(1, 100));
      default -> prop.setValue(randomAlphabetic(10));
    }
    return prop;
  }

  private DatasetProperty createDatasetProperty(
      String schemaProp, PropertyType type, String propertyName) {
    DatasetProperty prop = new DatasetProperty();
    prop.setSchemaProperty(schemaProp);
    prop.setPropertyType(type);
    prop.setPropertyName(propertyName);
    switch (type) {
      case Boolean -> prop.setPropertyValue(true);
      case Number -> prop.setPropertyValue(randomInt(1, 100));
      default -> prop.setPropertyValue(randomAlphabetic(10));
    }
    return prop;
  }

  private DataUseSummary createDataUseSummary() {
    DataUseSummary dataUseSummary = new DataUseSummary();
    dataUseSummary.setPrimary(List.of(new DataUseTerm("DS", "Description")));
    dataUseSummary.setPrimary(List.of(new DataUseTerm("NMDS", "Description")));
    return dataUseSummary;
  }

  /** Mirrors indexDatasetList: rules resolved once, then applied to the dataset. */
  private DatasetTerm toDatasetTerm(Dataset dataset) {
    return documentBuilder.toDatasetTerm(
        dataset, documentBuilder.resolveEnabledRulesByDacId().orElse(null));
  }

  /** Private container record to consolidate dataset and associated object creation */
  private record DatasetRecord(
      User createUser, User updateUser, Dac dac, Dataset dataset, Study study) {}

  private DatasetRecord createDatasetRecord() {
    User user = createUser(1, 100);
    User updateUser = createUser(101, 200);
    Dac dac = createDac();
    Study study = createStudy(user);
    study.addProperties(
        createStudyProperty("dbGaPPhsID", PropertyType.String),
        createStudyProperty("phenotypeIndication", PropertyType.String),
        createStudyProperty("species", PropertyType.String),
        createStudyProperty("dataCustodianEmail", PropertyType.Json),
        createStudyProperty("throughBioId", PropertyType.String),
        createStudyProperty("externalIdentifier", PropertyType.String),
        createStudyProperty("externalIdentifierType", PropertyType.String));
    Dataset dataset = createDataset(user, updateUser, new DataUse(), dac);
    DatasetProperty accessManagement =
        createDatasetProperty("accessManagement", PropertyType.String, "accessManagement");
    accessManagement.setPropertyValue("open");
    dataset.setProperties(
        Set.of(
            accessManagement,
            createDatasetProperty("numberOfParticipants", PropertyType.Number, "# of participants"),
            createDatasetProperty("url", PropertyType.String, "url"),
            createDatasetProperty("dataLocation", PropertyType.String, "dataLocation")));
    dataset.setStudy(study);
    dataset.setStudyId(study.getStudyId());
    study.addDatasetId(dataset.getDatasetId());
    return new DatasetRecord(user, updateUser, dac, dataset, study);
  }

  @Test
  void testToDatasetTerm_UserInfo() {
    DatasetRecord datasetRecord = createDatasetRecord();
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    when(userDao.findUserById(datasetRecord.updateUser.getUserId()))
        .thenReturn(datasetRecord.updateUser);
    when(institutionDAO.findInstitutionById(datasetRecord.createUser.getInstitutionId()))
        .thenReturn(datasetRecord.createUser.getInstitution());
    when(institutionDAO.findInstitutionById(datasetRecord.updateUser.getInstitutionId()))
        .thenReturn(datasetRecord.updateUser.getInstitution());
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);

    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);
    assertEquals(datasetRecord.createUser.getUserId(), term.getCreateUserId());
    assertEquals(datasetRecord.createUser.getDisplayName(), term.getCreateUserDisplayName());
    assertEquals(datasetRecord.createUser.getUserId(), term.getSubmitter().userId());
    assertEquals(datasetRecord.createUser.getDisplayName(), term.getSubmitter().displayName());
    assertEquals(
        datasetRecord.createUser.getInstitutionId(), term.getSubmitter().institution().id());
    assertEquals(
        datasetRecord.createUser.getInstitution().getName(),
        term.getSubmitter().institution().name());
    assertEquals(datasetRecord.updateUser.getUserId(), term.getUpdateUser().userId());
    assertEquals(datasetRecord.updateUser.getDisplayName(), term.getUpdateUser().displayName());
    assertEquals(
        datasetRecord.updateUser.getInstitutionId(), term.getUpdateUser().institution().id());
    assertEquals(
        datasetRecord.updateUser.getInstitution().getName(),
        term.getUpdateUser().institution().name());
  }

  @Test
  void testToDatasetTerm_StudyInfo() {
    DatasetRecord datasetRecord = createDatasetRecord();
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    when(userDao.findUserById(datasetRecord.updateUser.getUserId()))
        .thenReturn(datasetRecord.updateUser);
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);

    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);
    assertEquals(datasetRecord.study.getDescription(), term.getStudy().getDescription());
    assertEquals(datasetRecord.study.getName(), term.getStudy().getStudyName());
    assertEquals(datasetRecord.study.getStudyId(), term.getStudy().getStudyId());
    Optional<StudyProperty> phsIdProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("dbGaPPhsID"))
            .findFirst();
    assertTrue(phsIdProp.isPresent());
    assertEquals(phsIdProp.get().getValue().toString(), term.getStudy().getPhsId());
    Optional<StudyProperty> phenoProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("phenotypeIndication"))
            .findFirst();
    assertTrue(phenoProp.isPresent());
    assertEquals(phenoProp.get().getValue().toString(), term.getStudy().getPhenotype());
    Optional<StudyProperty> speciesProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("species"))
            .findFirst();
    assertTrue(speciesProp.isPresent());
    assertEquals(speciesProp.get().getValue().toString(), term.getStudy().getSpecies());
    assertEquals(datasetRecord.study.getPiName(), term.getStudy().getPiName());
    assertEquals(datasetRecord.study.getCreateUserEmail(), term.getStudy().getDataSubmitterEmail());
    assertEquals(datasetRecord.study.getCreateUserId(), term.getStudy().getDataSubmitterId());
    Optional<StudyProperty> custodianProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("dataCustodianEmail"))
            .findFirst();
    assertTrue(custodianProp.isPresent());
    String termCustodians =
        GsonUtil.getInstance().toJson(term.getStudy().getDataCustodianEmail(), ArrayList.class);
    assertEquals(custodianProp.get().getValue().toString(), termCustodians);
    assertEquals(datasetRecord.study.getPublicVisibility(), term.getStudy().getPublicVisibility());
    assertEquals(datasetRecord.study.getDataTypes(), term.getStudy().getDataTypes());
    Optional<StudyProperty> throughBioIdProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("throughBioId"))
            .findFirst();
    assertTrue(throughBioIdProp.isPresent());
    Optional<StudyProperty> externalIdentifierProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("externalIdentifier"))
            .findFirst();
    assertTrue(externalIdentifierProp.isPresent());
    assertEquals(
        externalIdentifierProp.get().getValue().toString(),
        term.getStudy().getExternalIdentifier());
    Optional<StudyProperty> externalIdentifierTypeProp =
        datasetRecord.study.getProperties().stream()
            .filter(p -> p.getKey().equals("externalIdentifierType"))
            .findFirst();
    assertTrue(externalIdentifierTypeProp.isPresent());
    assertEquals(
        externalIdentifierTypeProp.get().getValue().toString(),
        term.getStudy().getExternalIdentifierType());
  }

  @Test
  void testToStudyTermIndexesEachAssetsIdentifierAndNotAStoredOne() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "workspaces",
            GsonUtil.getInstance()
                .toJsonTree(
                    List.of(
                        Map.of("workspaceId", 12, "duosIdentifier", "DUOS-W-999999"),
                        Map.of("workspaceId", "client-id", "duosIdentifier", "DUOS-W-000001"))),
            PropertyType.Json));

    StudyTerm term = documentBuilder.toStudyTerm(study);

    List<?> workspaces = (List<?>) term.getAssets().get("workspaces");
    assertEquals("DUOS-W-000012", ((Map<?, ?>) workspaces.get(0)).get("duosIdentifier"));
    assertFalse(((Map<?, ?>) workspaces.get(1)).containsKey("duosIdentifier"));
  }

  @Test
  void testToStudyTermIndexesEachModelsDataUseSummaryAndKeepsTheRawDataUse() {
    DataUseSummary summary =
        new DataUseSummary(List.of(new DataUseTerm("HMB", "description")), List.of());
    when(translationUtil.translateSummary(any())).thenReturn(summary);
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "models",
            GsonUtil.getInstance()
                .toJsonTree(
                    List.of(
                        Map.of("modelId", 3, "dataUse", Map.of("hmbResearch", true)),
                        Map.of("modelId", 4))),
            PropertyType.Json));

    StudyTerm term = documentBuilder.toStudyTerm(study);

    List<?> models = (List<?>) term.getAssets().get("models");
    Map<?, ?> withDataUse = (Map<?, ?>) models.get(0);
    assertEquals(Map.of("hmbResearch", true), withDataUse.get("dataUse"));
    assertSame(summary, withDataUse.get("dataUseSummary"));
    assertEquals("DUOS-M-000003", withDataUse.get("duosIdentifier"));
    assertFalse(((Map<?, ?>) models.get(1)).containsKey("dataUseSummary"));
    JsonObject indexedModel =
        GsonUtil.getInstance()
            .toJsonTree(term)
            .getAsJsonObject()
            .getAsJsonObject("assets")
            .getAsJsonArray("models")
            .get(0)
            .getAsJsonObject();
    assertEquals(
        "HMB",
        indexedModel
            .getAsJsonObject("dataUseSummary")
            .getAsJsonArray("primary")
            .get(0)
            .getAsJsonObject()
            .get("code")
            .getAsString());
  }

  @ParameterizedTest
  @ValueSource(strings = {assets, data})
  void testToDatasetTerm_JsonBlobs(String propKey) {
    DatasetRecord datasetRecord = createDatasetRecord();
    Map<String, Object> refMap = Map.of("key", List.of("value1", "value2"));
    String refJson = GsonUtil.getInstance().toJson(refMap);
    StudyProperty jsonBlob = new StudyProperty();
    jsonBlob.setStudyId(datasetRecord.study.getStudyId());
    jsonBlob.setKey(propKey);
    jsonBlob.setType(PropertyType.Json);
    jsonBlob.setValue(GsonUtil.getInstance().fromJson(refJson, Object.class));
    datasetRecord.study.addProperty(jsonBlob);

    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    when(userDao.findUserById(datasetRecord.updateUser.getUserId()))
        .thenReturn(datasetRecord.updateUser);
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);

    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);
    switch (propKey) {
      case assets:
        assertEquals(refMap, term.getStudy().getAssets());
        return;
      case data:
        assertEquals(refMap, term.getStudy().getData());
        return;
      default:
    }
  }

  @Test
  void testToDatasetTerm_DatasetInfo() {
    DataAccessRequest dar1 = new DataAccessRequest();
    dar1.setUserId(1);
    DataAccessRequest dar2 = new DataAccessRequest();
    dar2.setUserId(2);
    DataUseSummary dataUseSummary = createDataUseSummary();
    DatasetRecord datasetRecord = createDatasetRecord();
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    when(userDao.findUserById(datasetRecord.updateUser.getUserId()))
        .thenReturn(datasetRecord.updateUser);
    LibraryCard card1 = new LibraryCard();
    card1.setUserId(dar1.getUserId());
    LibraryCard card2 = new LibraryCard();
    card2.setUserId(dar2.getUserId());
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);
    when(ontologyService.translateDataUseSummary(any())).thenReturn(dataUseSummary);
    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);

    assertEquals(datasetRecord.dataset.getDatasetId(), term.getDatasetId());
    assertEquals(datasetRecord.dataset.getDatasetIdentifier(), term.getDatasetIdentifier());
    assertEquals(datasetRecord.dataset.getDeletable(), term.getDeletable());
    assertEquals(datasetRecord.dataset.getName(), term.getDatasetName());
    assertEquals(datasetRecord.dataset.getDatasetName(), term.getDatasetName());

    Optional<DatasetProperty> countProp =
        datasetRecord.dataset.getProperties().stream()
            .filter(p -> p.getSchemaProperty().equals("numberOfParticipants"))
            .findFirst();
    assertTrue(countProp.isPresent());
    assertEquals(
        Integer.valueOf(countProp.get().getPropertyValue().toString()), term.getParticipantCount());
    assertEquals(dataUseSummary, term.getDataUse());
    Optional<DatasetProperty> locationProp =
        datasetRecord.dataset.getProperties().stream()
            .filter(p -> p.getSchemaProperty().equals("dataLocation"))
            .findFirst();
    assertTrue(locationProp.isPresent());
    assertEquals(locationProp.get().getPropertyValue().toString(), term.getDataLocation());
    Optional<DatasetProperty> urlProp =
        datasetRecord.dataset.getProperties().stream()
            .filter(p -> p.getSchemaProperty().equals("url"))
            .findFirst();
    assertTrue(urlProp.isPresent());
    assertEquals(urlProp.get().getPropertyValue().toString(), term.getUrl());
    assertEquals(datasetRecord.dataset.getDacApproval(), term.getDacApproval());
    Optional<DatasetProperty> accessManagementProp =
        datasetRecord.dataset.getProperties().stream()
            .filter(p -> p.getSchemaProperty().equals("accessManagement"))
            .findFirst();
    assertTrue(accessManagementProp.isPresent());
    assertEquals(
        accessManagementProp.get().getPropertyValue().toString(), term.getAccessManagement());
  }

  @Test
  void testToDatasetTerm_Data() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    Set<DatasetProperty> datasetProperties = new HashSet<>();
    Map<String, Object> refMap = Map.of("key", List.of("value1", "value2"));
    DatasetProperty newProperty =
        new DatasetProperty(
            99,
            dataset.getDatasetId(),
            99,
            data,
            GsonUtil.getInstance().toJson(refMap),
            PropertyType.Json,
            new Date());
    newProperty.setPropertyName(data);
    newProperty.setSchemaProperty(data);
    datasetProperties.add(newProperty);
    dataset.setProperties(datasetProperties);

    DatasetTerm term = toDatasetTerm(dataset);
    Optional<DatasetProperty> dataProp =
        dataset.getProperties().stream()
            .filter(p -> p.getSchemaProperty().equals(data))
            .findFirst();
    assertTrue(dataProp.isPresent());
    assertEquals(refMap, term.getData());
  }

  /** A data use that clears hasNoModifiers, so only the primary code decides which rules match. */
  private DataUse unmodifiedDataUse() {
    DataUse dataUse = new DataUse();
    dataUse.setDiseaseRestrictions(List.of());
    return dataUse;
  }

  @Test
  void testToDatasetTermSoApprovalModelPerRequest() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, REQUIRE_SO_DAR_APPROVAL)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);

    DatasetTerm term = toDatasetTerm(dataset);

    assertEquals(SoApprovalModel.PER_REQUEST, term.getSoApprovalModel());
  }

  @Test
  void testToDatasetTermSoApprovalModelPreAuthorized() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(99, REQUIRE_SO_DAR_APPROVAL)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);

    DatasetTerm term = toDatasetTerm(dataset);

    assertEquals(SoApprovalModel.PRE_AUTHORIZED, term.getSoApprovalModel());
  }

  @Test
  void testToDatasetTermSoApprovalModelWithNoDac() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);

    DatasetTerm term = toDatasetTerm(dataset);

    assertEquals(SoApprovalModel.PRE_AUTHORIZED, term.getSoApprovalModel());
    assertFalse(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermRuleDerivedFieldsUnsetWhenRuleLookupFails() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenThrow(new RuntimeException("db down"));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);

    // Indexing continues, but unresolved rules must not be reported as dataset state
    DatasetTerm term = toDatasetTerm(dataset);

    assertNull(term.getSoApprovalModel());
    assertNull(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermTreatsNullRuleLookupAsNoRulesEnabled() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments()).thenReturn(null);
    when(dacDAO.findById(7)).thenReturn(new Dac());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);

    DatasetTerm term = toDatasetTerm(dataset);

    assertEquals(SoApprovalModel.PRE_AUTHORIZED, term.getSoApprovalModel());
    assertFalse(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermInstantApprovalEligibleForMatchingRule() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, DACAutomationRuleType.GRU_V1)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    DataUse dataUse = unmodifiedDataUse();
    dataUse.setGeneralUse(true);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);
    dataset.setDataUse(dataUse);

    DatasetTerm term = toDatasetTerm(dataset);

    assertTrue(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermInstantApprovalIneligibleWhenRuleCoversOtherCode() {
    // The DAC auto-approves GRU, but this dataset is HMB
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, DACAutomationRuleType.GRU_V1)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    DataUse dataUse = unmodifiedDataUse();
    dataUse.setHmbResearch(true);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);
    dataset.setDataUse(dataUse);

    DatasetTerm term = toDatasetTerm(dataset);

    assertFalse(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermInstantApprovalIneligibleWhenDataUseCarriesModifier() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, DACAutomationRuleType.GRU_V1)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    DataUse dataUse = unmodifiedDataUse();
    dataUse.setGeneralUse(true);
    dataUse.setEthicsApprovalRequired(true);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);
    dataset.setDataUse(dataUse);

    DatasetTerm term = toDatasetTerm(dataset);

    assertFalse(term.getInstantApprovalEligible());
  }

  /**
   * The indexed document is duos-ui's only source for these two fields, and it reads them by the
   * exact names and values asserted here (DT-3799). Serialized through the same GsonUtil the bulk
   * indexer uses, so a rename on either side fails this rather than silently blanking the Data
   * Library's SO Approval column and instant-approval badge.
   */
  @Test
  void testIndexedDocumentCarriesTheRuleDerivedFieldsClientsRead() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(
            List.of(
                new DACRuleAssignment(7, REQUIRE_SO_DAR_APPROVAL),
                new DACRuleAssignment(7, DACAutomationRuleType.GRU_V1)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    DataUse dataUse = unmodifiedDataUse();
    dataUse.setGeneralUse(true);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);
    dataset.setDataUse(dataUse);

    String json = GsonUtil.getInstance().toJson(toDatasetTerm(dataset));

    assertTrue(json.contains("\"soApprovalModel\":\"PER_REQUEST\""), json);
    assertTrue(json.contains("\"instantApprovalEligible\":true"), json);
  }

  @Test
  void testIndexedDocumentOmitsRuleDerivedFieldsWhenUnresolved() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenThrow(new RuntimeException("db down"));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);

    String json = GsonUtil.getInstance().toJson(toDatasetTerm(dataset));

    // Absent rather than false/null, so clients can tell "not eligible" from "not yet known"
    assertFalse(json.contains("soApprovalModel"), json);
    assertFalse(json.contains("instantApprovalEligible"), json);
  }

  @Test
  void testToDatasetTermInstantApprovalIneligibleForMultiplePrimaryDataUse() {
    // Two primary categories is not a shape automation acts on, so the engine abstains before
    // consulting any rule — the indexed flag has to abstain with it
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, DACAutomationRuleType.GRU_V1)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    DataUse dataUse = unmodifiedDataUse();
    dataUse.setGeneralUse(true);
    dataUse.setHmbResearch(true);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);
    dataset.setDataUse(dataUse);

    DatasetTerm term = toDatasetTerm(dataset);

    assertFalse(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermInstantApprovalIneligibleForNonApprovingRule() {
    // REQUIRE_SO_DAR_APPROVAL never auto-approves, so it cannot make a dataset eligible
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, REQUIRE_SO_DAR_APPROVAL)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    DataUse dataUse = unmodifiedDataUse();
    dataUse.setGeneralUse(true);
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);
    dataset.setDataUse(dataUse);

    DatasetTerm term = toDatasetTerm(dataset);

    assertFalse(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermInstantApprovalIneligibleWithoutDataUse() {
    when(dacAutomationRuleDAO.findEnabledRuleAssignments())
        .thenReturn(List.of(new DACRuleAssignment(7, DACAutomationRuleType.GRU_V1)));
    when(dacDAO.findById(7)).thenReturn(new Dac());
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setDacId(7);

    DatasetTerm term = toDatasetTerm(dataset);

    assertFalse(term.getInstantApprovalEligible());
  }

  @Test
  void testToDatasetTermUsesLegacyAccessManagementProperty() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    DatasetProperty property = new DatasetProperty();
    property.setSchemaProperty(Dataset.LEGACY_ACCESS_MANAGEMENT_SCHEMA_PROPERTY);
    property.setPropertyName("Access Management");
    property.setPropertyValue("open");
    dataset.setProperties(Set.of(property));

    DatasetTerm term = toDatasetTerm(dataset);

    assertEquals("open", term.getAccessManagement());
  }

  @Test
  void testToDatasetTerm_DacInfo() {
    DatasetRecord datasetRecord = createDatasetRecord();
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);

    assertEquals(datasetRecord.dataset.getDacApproval(), term.getDacApproval());
    assertEquals(datasetRecord.dac.getDacId(), term.getDacId());
    assertEquals(datasetRecord.dac.getDacId(), term.getDac().dacId());
    assertEquals(datasetRecord.dac.getName(), term.getDac().dacName());
  }

  @Test
  void testToDatasetTerm_NIHInstitutionalCertification() {
    DatasetRecord datasetRecord = createDatasetRecord();
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);
    assertEquals(
        datasetRecord.dataset.getNihInstitutionalCertificationFile() != null,
        term.getHasInstitutionCertification());
  }

  @Test
  void testToDatasetTerm_Missing_NIHInstitutionalCertification() {
    DatasetRecord datasetRecord = createDatasetRecord();
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    datasetRecord.dataset.setNihInstitutionalCertificationFile(null);
    DatasetTerm term = toDatasetTerm(datasetRecord.dataset);
    assertNull(term.getHasInstitutionCertification());
  }

  @Test
  void testToDatasetTerm_StringNumberOfParticipants() {
    User user = createUser(1, 100);
    User updateUser = createUser(101, 200);
    Dac dac = createDac();
    Study study = createStudy(user);
    study.addProperties(
        createStudyProperty("phenotypeIndication", PropertyType.String),
        createStudyProperty("species", PropertyType.String),
        createStudyProperty("dataCustodianEmail", PropertyType.Json));
    Dataset dataset = createDataset(user, updateUser, new DataUse(), dac);
    dataset.setProperties(
        Set.of(
            createDatasetProperty("numberOfParticipants", PropertyType.String, "# of participants"),
            createDatasetProperty("url", PropertyType.String, "url")));
    dataset.setStudy(study);
    DatasetRecord datasetRecord = new DatasetRecord(user, updateUser, dac, dataset, study);
    when(dacDAO.findById(any())).thenReturn(dac);
    when(userDao.findUserById(user.getUserId())).thenReturn(user);
    when(dacDAO.findById(any())).thenReturn(datasetRecord.dac);
    when(userDao.findUserById(datasetRecord.createUser.getUserId()))
        .thenReturn(datasetRecord.createUser);
    assertDoesNotThrow(() -> toDatasetTerm(dataset));
  }

  @Test
  void testToDatasetTermIncomplete() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(100);
    dataset.setAlias(10);
    dataset.setDatasetIdentifier();
    dataset.setProperties(Set.of());

    DatasetTerm term = toDatasetTerm(dataset);

    assertEquals(dataset.getDatasetId(), term.getDatasetId());
    assertEquals(dataset.getDatasetIdentifier(), term.getDatasetIdentifier());
  }

  @Test
  void testToDatasetTerm_RequestLocation() {
    User user = createUser(1, 100);
    User updateUser = createUser(101, 200);
    Dac dac = createDac();
    Study study = createStudy(user);
    Dataset dataset = createDataset(user, updateUser, new DataUse(), dac);
    dataset.setProperties(
        Set.of(createDatasetProperty("requestLocation", PropertyType.String, "Request Location")));
    dataset.setStudy(study);
    when(userDao.findUserById(user.getUserId())).thenReturn(user);

    DatasetTerm term = toDatasetTerm(dataset);

    Optional<DatasetProperty> requestLocationProp =
        dataset.getProperties().stream()
            .filter(p -> p.getSchemaProperty().equals("requestLocation"))
            .findFirst();
    assertTrue(requestLocationProp.isPresent());
    assertEquals(
        requestLocationProp.get().getPropertyValue().toString(), term.getRequestLocation());
  }

  @Test
  void testToDatasetTerm_RequestLocation_Missing() {
    User user = createUser(1, 100);
    User updateUser = createUser(101, 200);
    Dac dac = createDac();
    Dataset dataset = createDataset(user, updateUser, new DataUse(), dac);
    // No requestLocation property
    dataset.setProperties(Set.of(createDatasetProperty("url", PropertyType.String, "url")));
    when(userDao.findUserById(user.getUserId())).thenReturn(user);

    DatasetTerm term = toDatasetTerm(dataset);

    assertNull(term.getRequestLocation());
  }

  @Test
  void testToDatasetTermNullDatasetProps() {
    Dataset dataset = new Dataset();
    assertDoesNotThrow(() -> toDatasetTerm(dataset));
  }

  @Test
  void testToDatasetTermNullStudyProps() {
    Dataset dataset = new Dataset();
    Study study = new Study();
    study.setName(randomAlphabetic(10));
    study.setDescription(randomAlphabetic(20));
    study.setStudyId(randomInt(1, 100));
    dataset.setStudy(study);
    assertDoesNotThrow(() -> toDatasetTerm(dataset));
  }

  @Captor ArgumentCaptor<Request> request;

  @Test
  void testIndexDatasetTerms() throws IOException {
    DatasetTerm term1 = new DatasetTerm();
    term1.setDatasetId(1);
    DatasetTerm term2 = new DatasetTerm();
    term2.setDatasetId(2);
    String datasetIndexName = randomAlphabetic(10);

    when(esConfig.getDatasetIndexName()).thenReturn(datasetIndexName);
    mockElasticSearchResponse("");

    try (var _ = service.indexDatasetTerms(List.of(term1, term2))) {
      verify(esClient).performRequest(request.capture());
      Request capturedRequest = request.getValue();
      assertEquals("PUT", capturedRequest.getMethod());
      assertEquals(
          """
              { "index": {"_index": "dataset", "_id": "1"} }
              {"datasetId":1}
              { "index": {"_index": "dataset", "_id": "2"} }
              {"datasetId":2}

              """,
          new String(
              capturedRequest.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  @Test
  void testIndexDatasetTermsReportsARejectedDatasetAndStampsEveryDataset() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    String body =
        """
        {"errors":true,"items":[{"index":{"_id":"1","status":201}},
         {"index":{"_id":"2000000000","status":400,"error":{}}}]}""";
    mockElasticSearchResponse(body);

    try (var response = service.indexDatasetTerms(List.of(term(1), term(2000000000)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
      assertEquals(body, response.getEntity());
    }
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1, 2000000000));
    verify(datasetDAO).confirmDatasetsIndexed(Set.of(1));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"errors\":true}", "{\"errors\":true,\"items\":[]}"})
  void testIndexDatasetTermsReportsFlaggedErrorsWithNoRejectedDocument(String body)
      throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(body);

    try (var response = service.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
    verify(datasetDAO, never()).confirmDatasetsIndexed(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\"_id\":{},", "\"_id\":\"one\","})
  void testIndexDatasetTermsReportsARejectionThatNamesNoDataset(String id) throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        "{\"items\":[{\"index\":{%s\"status\":400,\"error\":{}}}]}".formatted(id));

    try (var response = service.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1));
    verify(datasetDAO, never()).confirmDatasetsIndexed(any());
  }

  @Test
  void testIndexDatasetTermsStampsTheDatasetsWhenTheRequestFails() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    when(esClient.performRequest(any())).thenThrow(new IOException("down"));

    assertThrows(IOException.class, () -> service.indexDatasetTerms(List.of(term(1))));
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1));
    verify(datasetDAO, never()).confirmDatasetsIndexed(any());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"errors\":\"true\",\"items\":[1,{},{\"index\":\"x\"}]}",
        "{\"items\":[{\"index\":{\"_id\":\"1\"}}]}"
      })
  void testIndexDatasetTermsTreatsABodyWithNoRejectedDocumentAsSuccess(String body)
      throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(body);

    try (var response = service.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1));
    verify(datasetDAO).confirmDatasetsIndexed(Set.of(1));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "[]", "not json", "{\"errors\":false,\"items\":{}}"})
  void testIndexDatasetTermsConfirmsNothingFromABodyWithNoItems(String body) throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(body);

    try (var response = service.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1));
    verify(datasetDAO, never()).confirmDatasetsIndexed(any());
  }

  @Test
  void testIndexDatasetTermsConfirmsNothingWhenEveryDatasetIsRejected() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        "{\"errors\":true,\"items\":[{\"index\":{\"_id\":\"1\",\"status\":400,\"error\":{}}}]}");

    try (var response = service.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
    verify(datasetDAO, never()).confirmDatasetsIndexed(any());
  }

  @Test
  void testIndexDatasetTermsSendsAssetDatesAsIsoDates() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("");
    StudyTerm study = new StudyTerm();
    study.setAssets(
        Map.of(
            "publications",
            List.of(Map.of("publishedDate", "2012 Jun 28"), Map.of("publishedDate", "n/a")),
            "presentations",
            List.of(Map.of("date", "2012/6/8"))));
    DatasetTerm term = term(1);
    term.setStudy(study);

    try (var _ = service.indexDatasetTerms(List.of(term))) {
      verify(esClient).performRequest(request.capture());
      String sent =
          new String(
              request.getValue().getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(
          JsonParser.parseString(
              "{\"datasetId\":1,\"study\":{\"assets\":{\"publications\":"
                  + "[{\"publishedDate\":\"2012-06-28\"},{}],"
                  + "\"presentations\":[{\"date\":\"2012-06-08\"}]}}}"),
          JsonParser.parseString(sent.lines().toList().get(1)));
    }
  }

  @Test
  void testIndexDatasetTermsLogsTheCauseOfEachRejectionWithoutItsValue() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        """
        {"errors":true,"items":[{"index":{"_id":"1","status":400,"error":{\
        "type":"document_parsing_exception","reason":"[1:9] failed to parse field \
        [study.assets.publications.publishedDate] of type [date] in document with id '1'. \
        Preview of field's value: '2020 Jul'"}}}]}""");
    ElasticSearchService logged = spy(service);

    try (var response = logged.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
    verify(logged)
        .logWarn(
            "Elasticsearch rejected datasets [1]; causes: document_parsing_exception at "
                + "study.assets.publications.publishedDate (1)");
  }

  private static Stream<Arguments> rejectionCauses() {
    String parseError =
        """
        {"type":"document_parsing_exception","reason":"failed to parse field %s of type [date]"}""";
    return Stream.of(
        Arguments.of("{\"errors\":true}", ""),
        Arguments.of("{\"items\":[{\"index\":{\"_id\":\"1\"}}]}", ""),
        Arguments.of("{\"items\":[{\"index\":{\"error\":{}}}]}", "; causes: unknown (1)"),
        Arguments.of(
            "{\"items\":[{\"index\":{\"error\":{\"type\":5,\"reason\":7}}}]}",
            "; causes: unknown (1)"),
        Arguments.of(
            "{\"items\":[{\"index\":{\"error\":{\"type\":\"Bad '2020 Jul'\"}}}]}",
            "; causes: unknown (1)"),
        Arguments.of(
            """
            {"items":[{"index":{"error":{"type":"version_conflict_engine_exception",\
            "reason":"[1]: version conflict"}}},\
            {"index":{"error":{"type":"version_conflict_engine_exception"}}}]}""",
            "; causes: version_conflict_engine_exception (2)"),
        Arguments.of(
            "{\"items\":[{\"index\":{\"error\":%s}}]}"
                .formatted(parseError.formatted("[a b'2020 Jul']")),
            "; causes: document_parsing_exception (1)"),
        Arguments.of(
            "{\"items\":[{\"index\":{\"error\":%s}}]}"
                .formatted(parseError.formatted("[study.data.x]")),
            "; causes: document_parsing_exception at study.data.x (1)"),
        Arguments.of(
            "{\"items\":[{\"index\":{\"error\":%s}}]}"
                .formatted(
                    parseError.formatted(
                        "[study.data.bad-key] with value [failed to parse field [SYNTHETIC] x]")),
            "; causes: document_parsing_exception (1)"));
  }

  @ParameterizedTest
  @MethodSource("rejectionCauses")
  void testRejectionCausesNameOnlyTheTypeAndField(String body, String causes) {
    assertEquals(
        causes,
        ElasticSearchService.rejectionCauses(JsonParser.parseString(body).getAsJsonObject()));
  }

  @Test
  void testIndexDatasetTermsStillAnswersWhenRecordingTheConfirmationFails() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\"}}]}");
    doThrow(new TransactionException("db down")).when(datasetDAO).confirmDatasetsIndexed(any());

    try (var response = service.indexDatasetTerms(List.of(term(1)))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testSynchronizeDatasetInESIndexSkipsADatasetNotInTheIndex() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);

    service.synchronizeDatasetInESIndex(dataset, false);

    verifyNoInteractions(datasetDAO);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void testSynchronizeDatasetInESIndexReindexesAForcedOrIndexedDataset(boolean force)
      throws IOException {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset dataset = datasetRecord.dataset;
    dataset.setDatasetId(1);
    dataset.setIndexedDate(force ? null : new Date());
    when(datasetDAO.findDatasetsByIdList(List.of(1))).thenReturn(List.of(dataset));
    when(studyDAO.findStudyById(dataset.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(any())).thenReturn(datasetRecord.createUser);
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"errors\":false,\"items\":[]}");

    service.synchronizeDatasetInESIndex(dataset, force);

    verify(esClient).performRequest(any());
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1));
  }

  @Test
  void testIndexStudyReindexesOnlyItsDatasetsInTheIndex() throws IOException {
    Dataset removed = new Dataset();
    removed.setDatasetId(2);
    Dataset indexed = indexedDatasetFoundWith(removed);
    when(studyDAO.findDatasetIdsByStudyId(indexed.getStudyId())).thenReturn(List.of(1, 2));
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\"}}]}");

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1), Set.of()),
        service.indexStudy(indexed.getStudyId()));
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1));
  }

  @Test
  void testIndexStudyAddsItsNewDatasets() throws IOException {
    Dataset added = new Dataset();
    added.setDatasetId(2);
    Dataset indexed = indexedDatasetFoundWith(added);
    added.setStudyId(indexed.getStudyId());
    added.setCreateUserId(indexed.getCreateUserId());
    when(studyDAO.findDatasetIdsByStudyId(indexed.getStudyId())).thenReturn(List.of(1, 2));
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\"}},{\"index\":{\"_id\":\"2\"}}]}");

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1, 2), Set.of()),
        service.indexStudy(indexed.getStudyId(), List.of(2)));
    verify(datasetDAO).updateDatasetsIndexedDate(Set.of(1, 2));
  }

  @Test
  void testIndexStudyWithNoDatasetsSendsNothing() throws IOException {
    when(studyDAO.findDatasetIdsByStudyId(1)).thenReturn(List.of());

    assertEquals(new ElasticSearchService.Reindex(Set.of(), Set.of()), service.indexStudy(1));
    verify(esClient, never()).performRequest(any());
  }

  @Test
  void testReindexIndexedDatasetsWithNoDatasetsSendsNothing() throws IOException {
    assertEquals(
        new ElasticSearchService.Reindex(Set.of(), Set.of()),
        service.reindexIndexedDatasets(Set.of()));
    verifyNoInteractions(datasetDAO);
    verify(esClient, never()).performRequest(any());
  }

  @Test
  void testReindexIndexedDatasetsLeavesOutDatasetsNotInTheIndex() throws IOException {
    Dataset notIndexed = createDatasetRecord().dataset;
    when(datasetDAO.findDatasetsByIdList(List.of(notIndexed.getDatasetId())))
        .thenReturn(List.of(notIndexed));

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(), Set.of()),
        service.reindexIndexedDatasets(Set.of(notIndexed.getDatasetId())));
    verify(esClient, never()).performRequest(any());
  }

  @Test
  void testReindexIndexedDatasetsReportsTheDatasetsTheIndexRejected() throws IOException {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset accepted = datasetRecord.dataset;
    Dataset rejected =
        createDataset(
            datasetRecord.createUser,
            datasetRecord.updateUser,
            new DataUseBuilder().setGeneralUse(true).build(),
            datasetRecord.dac);
    rejected.setStudyId(accepted.getStudyId());
    accepted.setDatasetId(1);
    rejected.setDatasetId(2);
    accepted.setIndexedDate(new Date());
    rejected.setIndexedDate(new Date());
    when(datasetDAO.findDatasetsByIdList(any())).thenReturn(List.of(accepted, rejected));
    when(studyDAO.findStudyById(accepted.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(any())).thenReturn(datasetRecord.createUser);
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        """
        {"errors":true,"items":[{"index":{"_id":"%d","status":201}},
         {"index":{"_id":"%d","status":400,"error":{}}}]}"""
            .formatted(accepted.getDatasetId(), rejected.getDatasetId()));

    assertEquals(
        new ElasticSearchService.Reindex(
            Set.of(accepted.getDatasetId(), rejected.getDatasetId()),
            Set.of(rejected.getDatasetId())),
        service.reindexIndexedDatasets(Set.of(accepted.getDatasetId(), rejected.getDatasetId())));
  }

  @Test
  void testReindexIndexedDatasetsReportsEveryDatasetWhenTheLookupFails() throws IOException {
    when(datasetDAO.findDatasetsByIdList(any())).thenThrow(new IllegalStateException("down"));

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1, 2), Set.of(1, 2)),
        service.reindexIndexedDatasets(Set.of(1, 2)));
    verify(esClient, never()).performRequest(any());
  }

  @Test
  void testReindexIndexedDatasetsReportsNoFailureWhenTheIndexAcceptsEveryDataset()
      throws IOException {
    indexedDataset();
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\"}}]}");

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1), Set.of()),
        service.reindexIndexedDatasets(Set.of(1)));
  }

  @Test
  void testAcknowledgedIdsAreOnlyDatasetIdsWithNoError() {
    JsonObject body =
        JsonParser.parseString(
                """
                {"items":[{"index":{"_id":"1"}},{"index":{"_id":"2","error":{}}},
                 {"index":{"_id":"stray"}},{"index":{"_id":{}}},{"index":{}}]}""")
            .getAsJsonObject();

    assertEquals(Set.of(1), ElasticSearchService.acknowledgedIds(body));
  }

  @Test
  void testReindexIndexedDatasetsReportsOnlyTheDatasetNoItemAcknowledges() throws IOException {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset acknowledged = datasetRecord.dataset;
    Dataset unacknowledged =
        createDataset(
            datasetRecord.createUser,
            datasetRecord.updateUser,
            new DataUseBuilder().setGeneralUse(true).build(),
            datasetRecord.dac);
    unacknowledged.setStudyId(acknowledged.getStudyId());
    acknowledged.setDatasetId(1);
    unacknowledged.setDatasetId(2);
    acknowledged.setIndexedDate(new Date());
    unacknowledged.setIndexedDate(new Date());
    when(datasetDAO.findDatasetsByIdList(any())).thenReturn(List.of(acknowledged, unacknowledged));
    when(studyDAO.findStudyById(acknowledged.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(any())).thenReturn(datasetRecord.createUser);
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\"}}]}");

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1, 2), Set.of(2)),
        service.reindexIndexedDatasets(Set.of(1, 2)));
  }

  @Test
  void testReindexIndexedDatasetsReportsADatasetNoItemAcknowledges() throws IOException {
    indexedDataset();
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"errors\":false}");

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1), Set.of(1)),
        service.reindexIndexedDatasets(Set.of(1)));
  }

  @Test
  void testReindexIndexedDatasetsReportsEveryDatasetWhenNoRejectionNamesOne() throws IOException {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    dataset.setIndexedDate(new Date());
    when(datasetDAO.findDatasetsByIdList(List.of(1))).thenReturn(List.of(dataset));
    ElasticSearchService notFound = spy(service);
    doReturn(jakarta.ws.rs.core.Response.status(404).build())
        .when(notFound)
        .indexDatasetList(any());

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1), Set.of(1)),
        notFound.reindexIndexedDatasets(Set.of(1)));
  }

  @Test
  void testReindexIndexedDatasetsReportsEveryDatasetWhenTheResponseIsUnreadable()
      throws IOException {
    indexedDataset();
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"items\":[{\"index\":{\"_id\":\"one\",\"error\":{}}}]}");

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(1), Set.of(1)),
        service.reindexIndexedDatasets(Set.of(1)));
  }

  @Test
  void testReindexIndexedDatasetsReportsEveryDatasetWhenTheRequestFails() throws IOException {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset dataset = datasetRecord.dataset;
    dataset.setIndexedDate(new Date());
    when(datasetDAO.findDatasetsByIdList(List.of(dataset.getDatasetId())))
        .thenReturn(List.of(dataset));
    when(studyDAO.findStudyById(dataset.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(any())).thenReturn(datasetRecord.createUser);
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    when(esClient.performRequest(any())).thenThrow(new IOException("down"));

    assertEquals(
        new ElasticSearchService.Reindex(
            Set.of(dataset.getDatasetId()), Set.of(dataset.getDatasetId()), true),
        service.reindexIndexedDatasets(Set.of(dataset.getDatasetId())));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"deleted\":1,\"failures\":[]}",
        "{\"deleted\":1,\"version_conflicts\":0,\"timed_out\":false,\"failures\":[]}"
      })
  void testDeleteIndexClearsTheConfirmationOnceElasticsearchDeletes(String body)
      throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    when(datasetDAO.currentDatabaseTime()).thenReturn(Instant.now());
    mockElasticSearchResponse(body);

    try (var _ = service.deleteIndex(7, 1)) {
      verify(datasetDAO).clearDatasetIndexConfirmed(eq(7), any());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"deleted\":1,\"failures\":[{\"id\":\"7\"}]}",
        "{\"deleted\":1,\"failures\":{}}",
        "{\"deleted\":0,\"version_conflicts\":1,\"failures\":[]}",
        "{\"deleted\":1,\"version_conflicts\":1,\"failures\":[]}",
        "{\"deleted\":1,\"timed_out\":true,\"failures\":[]}",
        "{\"deleted\":0,\"failures\":[]}",
        "{\"deleted\":\"1\",\"failures\":[]}",
        "not json",
        "[]"
      })
  void testDeleteIndexKeepsTheConfirmationUnlessElasticsearchDeletedCleanly(String body)
      throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(body);

    try (var _ = service.deleteIndex(7, 1)) {
      verify(datasetDAO, never()).clearDatasetIndexConfirmed(any(), any());
    }
  }

  @Test
  void testDeleteIndexTakesItsBoundaryFromTheDatabaseAfterClearingTheIndexedDate()
      throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"deleted\":1,\"failures\":[]}");
    when(datasetDAO.findDatasetIdById(7)).thenReturn(7);
    Instant boundary = Instant.parse("2026-11-06T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);

    try (var _ = service.deleteIndex(7, 1)) {
      InOrder order = inOrder(datasetServiceDAO, datasetDAO);
      order.verify(datasetServiceDAO).updateDatasetIndex(eq(7), any(), eq(false));
      order.verify(datasetDAO).currentDatabaseTime();
      order.verify(datasetDAO).clearDatasetIndexConfirmed(7, boundary);
    }
  }

  @Test
  void testDeleteIndexKeepsTheConfirmationWhenTheDatabaseTimeIsUnavailable() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"deleted\":1,\"failures\":[]}");
    when(datasetDAO.currentDatabaseTime()).thenThrow(new TransactionException("db down"));

    try (var response = service.deleteIndex(7, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(datasetDAO, never()).clearDatasetIndexConfirmed(any(), any());
  }

  @Test
  void testDeleteIndexKeepsTheConfirmationWhenTheRequestFails() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    when(esClient.performRequest(any())).thenThrow(new IOException("down"));

    assertThrows(IOException.class, () -> service.deleteIndex(7, 1));
    verify(datasetDAO, never()).clearDatasetIndexConfirmed(any(), any());
  }

  @Test
  void testDeleteIndexStillAnswersWhenClearingTheConfirmationFails() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    when(datasetDAO.currentDatabaseTime()).thenReturn(Instant.now());
    mockElasticSearchResponse("{\"deleted\":1}");
    doThrow(new TransactionException("db down"))
        .when(datasetDAO)
        .clearDatasetIndexConfirmed(any(), any());

    try (var response = service.deleteIndex(7, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testDeleteIndexProceedsOnVersionConflicts() throws IOException {
    String datasetIndexName = randomAlphabetic(10);
    int datasetId = randomInt(1, 100);
    int userId = randomInt(1, 100);

    when(esConfig.getDatasetIndexName()).thenReturn(datasetIndexName);
    mockElasticSearchResponse("{\"deleted\":1}");

    try (var _ = service.deleteIndex(datasetId, userId)) {
      verify(esClient).performRequest(request.capture());
      Request capturedRequest = request.getValue();
      assertEquals("POST", capturedRequest.getMethod());
      assertEquals("/" + datasetIndexName + "/_delete_by_query", capturedRequest.getEndpoint());
      assertEquals("proceed", capturedRequest.getParameters().get("conflicts"));
      assertEquals(
          """
              { "query": { "bool": { "must": [ { "match": { "_index": "dataset" } }, { "match": { "_id": "%d" } } ] } } }
              """
              .formatted(datasetId),
          new String(
              capturedRequest.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  private ElasticSearchService serviceWithEsAccessDisabled() {
    when(esConfig.isSearchesDisabled()).thenReturn(true);
    when(esConfig.isIndexingDisabled()).thenReturn(true);
    return new ElasticSearchService(
        jdbi,
        datasetServiceDAO,
        esClient,
        esConfig,
        ontologyService,
        new AssetDataUse(translationUtil),
        true);
  }

  @Test
  void testDisabledIndexingSendsAndDeletesNothing() throws IOException {
    ElasticSearchService disabled = serviceWithEsAccessDisabled();
    Instant removedAt = Instant.parse("2026-12-15T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(removedAt);

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(), Set.of()),
        disabled.reindexIndexedDatasets(List.of(1)));
    try (var indexed = disabled.indexDataset(1);
        var sent = disabled.indexDatasetTerms(List.of(new DatasetTerm()));
        var deleted = disabled.deleteIndex(1, 2)) {
      assertEquals(200, indexed.getStatus());
      assertEquals(Set.of(), ElasticSearchService.rejectedIds(indexed).orElseThrow());
      assertEquals(Set.of(), ElasticSearchService.rejectedIds(sent).orElseThrow());
      assertEquals(200, deleted.getStatus());
    }
    verifyNoInteractions(esClient);
    verify(datasetDAO).clearDatasetIndexConfirmed(1, removedAt);
  }

  @Test
  void testDisabledIndexingSendsNoListAndSaysSo() throws IOException {
    ElasticSearchService disabled = serviceWithEsAccessDisabled();

    try (var response = disabled.indexDatasetList(List.of(new Dataset()))) {
      assertEquals(200, response.getStatus());
      assertEquals(Set.of(), ElasticSearchService.rejectedIds(response).orElseThrow());
    }
    assertTrue(disabled.isIndexingDisabled());
    assertFalse(service.isIndexingDisabled());
    verifyNoInteractions(esClient);
  }

  @Test
  void testDisabledIndexingRefusesTheBulkIndex() {
    ElasticSearchService disabled = serviceWithEsAccessDisabled();
    List<Integer> datasetIds = List.of(1);

    assertThrows(ConsentConflictException.class, () -> disabled.indexDatasetIds(datasetIds));
    verifyNoInteractions(esClient);
  }

  @Test
  void testDisabledIndexingLeavesThePublicationCheckIncomplete() {
    PublicationCheck check = serviceWithEsAccessDisabled().checkPublication();

    assertFalse(check.complete());
    assertEquals("Elasticsearch indexing is disabled", check.problem());
    verifyNoInteractions(esClient);
    verify(datasetDAO, never()).findIndexStates();
  }

  @Test
  void testDisabledSearchesAnswerUnavailable() {
    ElasticSearchService disabled = serviceWithEsAccessDisabled();
    String query = "{\"query\": {\"match_all\": {}}}";

    assertThrows(ServiceUnavailableException.class, () -> disabled.searchDatasets(query));
    assertThrows(ServiceUnavailableException.class, () -> disabled.searchDatasetsStream(query));
    verifyNoInteractions(esClient);
  }

  private ElasticSearchService serviceWithRowWrites() {
    ElasticSearchService writesOn =
        new ElasticSearchService(
            jdbi,
            datasetServiceDAO,
            esClient,
            esConfig,
            ontologyService,
            new AssetDataUse(translationUtil),
            true);
    writesOn.setIndexKey("_index");
    return writesOn;
  }

  /** A delete answer; with {@code ignore=404} the client returns it whatever its status. */
  private void mockDeleteResponse(String body) throws IOException {
    Response response = mock(Response.class);
    when(esClient.performRequest(any())).thenReturn(response);
    when(response.getEntity()).thenReturn(new NStringEntity(body, ContentType.APPLICATION_JSON));
  }

  @Test
  void testDeleteExtraDocumentEncodesAnIdThatNamesNoDataset() throws IOException {
    mockDeleteResponse("{\"_id\":\"a b/c\",\"result\":\"deleted\"}");

    assertTrue(serviceWithRowWrites().deleteExtraDocument("a b/c"));

    verify(esClient).performRequest(request.capture());
    assertEquals("/dataset/_doc/a%20b%2Fc", request.getValue().getEndpoint());
    verify(datasetDAO, never()).clearDatasetIndexConfirmed(any(), any());
  }

  @Test
  void testDeleteExtraDocumentClearsTheConfirmationOfADataset() throws IOException {
    Instant boundary = Instant.parse("2026-12-14T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);
    mockDeleteResponse("{\"_id\":\"7\",\"result\":\"deleted\"}");

    assertTrue(serviceWithRowWrites().deleteExtraDocument("7"));

    verify(datasetDAO).clearDatasetIndexConfirmed(7, boundary);
  }

  @Test
  void testDeleteExtraDocumentReportsADeleteThatFoundNoDocument() throws IOException {
    Instant boundary = Instant.parse("2026-12-14T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);
    mockDeleteResponse("{\"_id\":\"7\",\"result\":\"not_found\"}");

    assertFalse(serviceWithRowWrites().deleteExtraDocument("7"));

    verify(datasetDAO).clearDatasetIndexConfirmed(7, boundary);
  }

  @Test
  void testRefreshIndexFailsWhenAShardFailedToRefresh() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"_shards\":{\"total\":2,\"successful\":1,\"failed\":1}}");

    assertThrows(IOException.class, () -> service.refreshIndex());
  }

  @Test
  void testDeleteExtraDocumentReportsAnUnconfirmedDeleteOfADataset() throws IOException {
    mockDeleteResponse("{\"error\":\"index_closed_exception\"}");

    assertFalse(serviceWithRowWrites().deleteExtraDocument("7"));
  }

  @Test
  void testDeleteExtraDocumentReadsTheAnswerOfARefusedDelete() throws IOException {
    ResponseException refused = esError(409);
    when(esClient.performRequest(any())).thenThrow(refused);

    assertFalse(serviceWithRowWrites().deleteExtraDocument("stray"));
  }

  @Test
  void testDeleteExtraDocumentReportsADeleteWithNoAnswer() throws IOException {
    Response response = mock(Response.class);
    when(esClient.performRequest(any())).thenReturn(response);

    assertFalse(serviceWithRowWrites().deleteExtraDocument("stray"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{}",
        "{\"_shards\":{}}",
        "{\"_shards\":{\"failed\":\"none\"}}",
        "{\"_shards\":[]}"
      })
  void testRefreshIndexAcceptsAnAnswerThatNamesNoFailedShard(String body) throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(body);

    assertDoesNotThrow(() -> service.refreshIndex());
  }

  @Test
  void testRefreshIndexRefreshesTheConfiguredIndex() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse("{\"_shards\":{\"failed\":0}}");

    service.refreshIndex();

    verify(esClient).performRequest(request.capture());
    assertEquals("/dataset/_refresh", request.getValue().getEndpoint());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", ".", ".."})
  void testDeleteExtraDocumentRefusesAnIdThatCouldNameTheIndex(String id) throws IOException {
    assertFalse(serviceWithRowWrites().deleteExtraDocument(id));

    verifyNoInteractions(esClient);
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"error\":\"index_closed_exception\"}", "{\"result\":5}"})
  void testDeleteExtraDocumentReportsAnUnconfirmedDelete(String body) throws IOException {
    mockDeleteResponse(body);

    assertFalse(serviceWithRowWrites().deleteExtraDocument("stray"));
  }

  /** Dataset 1, found by the lookup and not published. */
  private void unpublishedDataset() {
    Dataset dataset = new Dataset();
    dataset.setDatasetId(1);
    when(datasetDAO.findDatasetsByIdList(List.of(1))).thenReturn(List.of(dataset));
  }

  @Test
  void aSendWithRowWritesLeavesTheIndexedDateAlone() throws IOException {
    indexedDataset();
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\",\"status\":200}}]}");

    try (var response = serviceWithRowWrites().indexDataset(1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(datasetDAO, never()).updateDatasetsIndexedDate(any());
    verify(datasetDAO).confirmDatasetsIndexed(Set.of(1));
  }

  @Test
  void aSendWithRowWritesSkipsADatasetThatIsNotPublished() throws IOException {
    unpublishedDataset();

    try (var response = serviceWithRowWrites().indexDataset(1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
      assertEquals(Optional.of(Set.of()), ElasticSearchService.rejectedIds(response));
    }
    verifyNoInteractions(esClient);
    verify(datasetDAO, never()).updateDatasetsIndexedDate(any());
  }

  @Test
  void aSendWithRowWritesSendsOnlyThePublishedDatasets() throws IOException {
    Dataset unpublished = createDatasetRecord().dataset;
    unpublished.setDatasetId(2);
    unpublished.setIndexedDate(null);
    indexedDatasetFoundWith(unpublished);
    when(esConfig.getDatasetIndexName()).thenReturn("dataset");
    mockElasticSearchResponse(
        "{\"errors\":false,\"items\":[{\"index\":{\"_id\":\"1\",\"status\":200}}]}");

    try (var _ = serviceWithRowWrites().indexDatasets(List.of(1, 2))) {
      verify(esClient).performRequest(request.capture());
    }
    String bulk =
        new String(
            request.getValue().getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
    assertTrue(bulk.contains("\"_id\": \"1\""));
    assertFalse(bulk.contains("\"_id\": \"2\""));
  }

  @Test
  void aStudyReindexWithRowWritesSkipsANewDatasetThatIsNotPublished() {
    unpublishedDataset();
    when(studyDAO.findDatasetIdsByStudyId(5)).thenReturn(List.of(1));

    assertEquals(
        new ElasticSearchService.Reindex(Set.of(), Set.of()),
        serviceWithRowWrites().indexStudy(5, Set.of(1)));
    verifyNoInteractions(esClient);
  }

  @ParameterizedTest
  @ValueSource(strings = {"deleted", "not_found"})
  void aRemovalWithRowWritesDeletesTheDocumentById(String result) throws IOException {
    Instant boundary = Instant.parse("2026-12-11T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);
    mockDeleteResponse("{\"_id\":\"7\",\"result\":\"%s\"}".formatted(result));

    try (var response = serviceWithRowWrites().deleteIndex(7, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
    verify(esClient).performRequest(request.capture());
    assertEquals("DELETE", request.getValue().getMethod());
    assertEquals("/dataset/_doc/7", request.getValue().getEndpoint());
    assertEquals("404", request.getValue().getParameters().get("ignore"));
    assertEquals("true", request.getValue().getParameters().get("refresh"));
    verify(datasetDAO).clearDatasetIndexConfirmed(7, boundary);
    verifyNoInteractions(datasetServiceDAO);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"result\":\"noop\"}",
        "{\"error\":{\"type\":\"index_not_found_exception\"}}",
        "not json"
      })
  void aRemovalWithRowWritesReportsAnUnconfirmedDelete(String body) throws IOException {
    mockDeleteResponse(body);

    try (var response = serviceWithRowWrites().deleteIndex(7, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, response.getStatus());
    }
    verify(datasetDAO, never()).clearDatasetIndexConfirmed(any(), any());
  }

  @Test
  void aRemovalWithRowWritesAnswersAnErrorStatusWithItsBody() throws IOException {
    String body = "{\"error\":{\"type\":\"index_closed_exception\"},\"status\":400}";
    Response response = mock(Response.class);
    when(response.getEntity()).thenReturn(new NStringEntity(body, ContentType.APPLICATION_JSON));
    ResponseException rejected = mock(ResponseException.class);
    when(rejected.getResponse()).thenReturn(response);
    when(esClient.performRequest(any())).thenThrow(rejected);

    try (var answer = serviceWithRowWrites().deleteIndex(7, 1)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_SERVER_ERROR, answer.getStatus());
      assertEquals(body, answer.getEntity());
    }
    verify(datasetDAO, never()).clearDatasetIndexConfirmed(any(), any());
  }

  @Test
  void aRemovalWithRowWritesThrowsWhenElasticsearchDoesNotAnswer() throws IOException {
    when(esClient.performRequest(any())).thenThrow(new IOException("timed out"));
    ElasticSearchService writesOn = serviceWithRowWrites();

    assertThrows(IOException.class, () -> writesOn.deleteIndex(7, 1));
  }

  @Test
  void aRemovalWithRowWritesUsesTheDocumentTypeOfAnOldCluster() throws IOException {
    when(esConfig.getDatasetIndexName()).thenReturn("dataset-v6");
    mockDeleteResponse("{\"result\":\"deleted\"}");
    ElasticSearchService writesOn = serviceWithRowWrites();
    writesOn.setIndexKey("_type");

    try (var _ = writesOn.deleteIndex(7, 1)) {
      verify(esClient).performRequest(request.capture());
    }
    assertEquals("/dataset-v6/dataset/7", request.getValue().getEndpoint());
  }

  @Test
  void testIndexDataset() throws Exception {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset dataset1 = datasetRecord.dataset;
    when(datasetDAO.findDatasetsByIdList(List.of(dataset1.getDatasetId())))
        .thenReturn(List.of(dataset1));
    when(studyDAO.findStudyById(datasetRecord.study.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(dataset1.getCreateUserId())).thenReturn(datasetRecord.createUser);
    org.elasticsearch.client.Response mockResponse = mock();
    when(esClient.performRequest(any())).thenReturn(mockResponse);
    when(mockResponse.getEntity()).thenReturn(new StringEntity("response body"));
    StatusLine statusLine = mock();
    when(mockResponse.getStatusLine()).thenReturn(statusLine);
    when(statusLine.getStatusCode()).thenReturn(200);
    try (var _ = service.indexDataset(dataset1.getDatasetId())) {
      verify(datasetDAO, times(1)).findDatasetsByIdList(List.of(dataset1.getDatasetId()));
      verify(studyDAO, times(1)).findStudyById(dataset1.getStudyId());
    }
  }

  @Test
  void testIndexDatasets() throws Exception {
    DatasetRecord datasetRecord = createDatasetRecord();
    Dataset dataset1 = datasetRecord.dataset;
    Dataset dataset2 =
        createDataset(
            datasetRecord.createUser,
            datasetRecord.updateUser,
            new DataUseBuilder().setGeneralUse(true).build(),
            datasetRecord.dac);
    dataset2.setStudy(datasetRecord.study);
    dataset2.setStudyId(dataset1.getStudyId());
    when(datasetDAO.findDatasetsByIdList(List.of(dataset1.getDatasetId(), dataset2.getDatasetId())))
        .thenReturn(List.of(dataset1, dataset2));
    when(studyDAO.findStudyById(datasetRecord.study.getStudyId())).thenReturn(datasetRecord.study);
    when(userDao.findUserById(dataset1.getCreateUserId())).thenReturn(datasetRecord.createUser);
    when(userDao.findUserById(dataset2.getCreateUserId())).thenReturn(datasetRecord.createUser);
    org.elasticsearch.client.Response mockResponse = mock();
    when(esClient.performRequest(any())).thenReturn(mockResponse);
    when(mockResponse.getEntity()).thenReturn(new StringEntity("response body"));
    StatusLine statusLine = mock();
    when(mockResponse.getStatusLine()).thenReturn(statusLine);
    when(statusLine.getStatusCode()).thenReturn(200);

    try (var _ = service.indexDatasets(List.of(dataset1.getDatasetId(), dataset2.getDatasetId()))) {
      verify(datasetDAO, times(1))
          .findDatasetsByIdList(List.of(dataset1.getDatasetId(), dataset2.getDatasetId()));
      assertEquals(dataset1.getStudyId(), dataset2.getStudyId());
      verify(studyDAO, times(1)).findStudyById(dataset1.getStudyId());
    }
  }

  @Test
  void testIndexDatasetsHandleSingleNullDataset() throws Exception {
    when(datasetDAO.findDatasetsByIdList(List.of(1))).thenReturn(List.of());
    try (var response = service.indexDatasets(List.of(1))) {
      verify(datasetDAO).findDatasetsByIdList(List.of(1));
      verify(esClient, never()).performRequest(any());
      assertEquals(HttpStatusCodes.STATUS_CODE_NOT_FOUND, response.getStatus());
    }
  }

  @Test
  void testIndexDatasetsHandleNullDatasetInBatch() throws Exception {
    User user = createUser(1, 100);
    Dataset d1 = createDataset(user, user, new DataUse(), createDac());
    Dataset d2 = createDataset(user, user, new DataUse(), createDac());
    // List of IDs includes two valid datasets and a third ID that does not correspond to an
    // existing dataset
    List<Integer> datasetIds =
        List.of(d1.getDatasetId(), d2.getDatasetId(), d1.getDatasetId() + d2.getDatasetId());
    when(datasetDAO.findDatasetsByIdList(
            List.of(d1.getDatasetId(), d2.getDatasetId(), d1.getDatasetId() + d2.getDatasetId())))
        .thenReturn(List.of(d1, d2));
    when(userDao.findUserById(user.getUserId())).thenReturn(user);
    org.elasticsearch.client.Response mockResponse = mock();
    when(esClient.performRequest(any())).thenReturn(mockResponse);
    when(mockResponse.getEntity()).thenReturn(new StringEntity("response body"));
    StatusLine statusLine = mock();
    when(mockResponse.getStatusLine()).thenReturn(statusLine);
    when(statusLine.getStatusCode()).thenReturn(200);
    try (var response = service.indexDatasets(datasetIds)) {
      verify(datasetDAO, atLeastOnce())
          .findDatasetsByIdList(
              List.of(d1.getDatasetId(), d2.getDatasetId(), d1.getDatasetId() + d2.getDatasetId()));
      assertEquals(HttpStatusCodes.STATUS_CODE_OK, response.getStatus());
    }
  }

  @Test
  void testSearchDatasets() throws IOException {
    String query = "{ \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }";

    /*
     * FIXME: this approach is kind of hacky, we stick both the validation response and the search
     *  response in the same body, and then rely on Gson to parse these into separate objects.
     *  Ideally each request and response should be mocked separately, but this would involve many
     *  more classes and methods. Alternately, it is possible to just mock the Gson parsing, but
     *  this seems to affect the results of the other tests.
     */
    mockElasticSearchResponse("{\"valid\":true,\"hits\":{\"hits\":[]}}");

    try (var response = service.searchDatasets(query)) {
      assertEquals(200, response.getStatus());
    }
  }

  /**
   * The JSON that clients such as duos-ui receive: an array of the hits' {@code _source} objects,
   * written by {@link JerseyGsonProvider} as the endpoint writes it (DT-4367).
   */
  @Test
  void testSearchDatasetsResponseJson() throws IOException {
    String query = "{ \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }";
    // As in testSearchDatasets, one body serves both the validation and the search response.
    mockElasticSearchResponse(
        """
        {"valid":true,"hits":{"hits":[
          {"_id":"1","_source":{"datasetId":7,"study":{"name":"Study One","dataTypes":["WGS","RNA"]},
            "participantCount":12.5,"description":null}},
          {"_id":"2","_source":{"datasetId":8}}]}}""");

    try (var response = service.searchDatasets(query)) {
      Object entity = response.getEntity();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      new JerseyGsonProvider()
          .writeTo(
              entity,
              entity.getClass(),
              entity.getClass(),
              new Annotation[0],
              MediaType.APPLICATION_JSON_TYPE,
              null,
              out);

      assertEquals(
          """
          [{"datasetId":7,"study":{"name":"Study One","dataTypes":["WGS","RNA"]},\
          "participantCount":12.5},{"datasetId":8}]""",
          out.toString(StandardCharsets.UTF_8));
    }
  }

  /** Each hit's {@code _source} is returned as a map, whatever map class Gson builds (DT-4367). */
  @Test
  @SuppressWarnings("unchecked")
  void testSearchDatasetsReturnsHitSources() throws IOException {
    String query = "{ \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }";
    // As in testSearchDatasets, one body serves both the validation and the search response.
    mockElasticSearchResponse(
        """
        {"valid":true,"hits":{"hits":[
          {"_id":"1","_source":{"datasetId":7,"study":{"name":"Study One"}}},
          {"_id":"2","_source":{"datasetId":8}}]}}""");

    try (var response = service.searchDatasets(query)) {
      assertEquals(200, response.getStatus());
      List<Map<String, Object>> sources = (List<Map<String, Object>>) response.getEntity();
      assertEquals(2, sources.size());
      assertEquals(7L, sources.get(0).get("datasetId"));
      assertEquals("Study One", ((Map<String, Object>) sources.get(0).get("study")).get("name"));
      assertEquals(8L, sources.get(1).get("datasetId"));
    }
  }

  @Test
  void testSearchDatasetsStream() throws IOException {
    String query = "{ \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }";
    String mockResponse = "{\"valid\":true,\"hits\":{\"hits\":[]}}";
    mockElasticSearchResponse(mockResponse);
    try (var inputStream = service.searchDatasetsStream(query)) {
      String received = IOUtils.toString(inputStream, Charset.defaultCharset());
      assertEquals(mockResponse, received);
    }
  }

  @Test
  void searchDatasetsRawReturnsTheWholeResponse() throws IOException {
    String mockResponse =
        "{\"hits\":{\"total\":{\"value\":3},\"hits\":[]},\"aggregations\":{\"dac\":{\"buckets\":[]}}}";
    mockElasticSearchResponse(mockResponse);

    assertEquals(mockResponse, service.searchDatasetsRaw(QUERY));
  }

  @Test
  void searchDatasetsRawThrowsOnATimedOutSearch() throws IOException {
    mockElasticSearchResponse(
        "{\"timed_out\":true,\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"7\"}]}}");

    IOException thrown = assertThrows(IOException.class, () -> service.searchDatasetsRaw(QUERY));
    assertEquals("An Elasticsearch request timed out", thrown.getMessage());
  }

  @Test
  void searchDatasetsRawThrowsOnAFailedShard() throws IOException {
    mockElasticSearchResponse(
        "{\"timed_out\":false,\"_shards\":{\"total\":2,\"failed\":1},"
            + "\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"7\"}]}}");

    IOException thrown = assertThrows(IOException.class, () -> service.searchDatasetsRaw(QUERY));
    assertEquals("An Elasticsearch shard failed", thrown.getMessage());
  }

  @Test
  void searchDatasetsRawThrowsOnAnErrorStatus() throws IOException {
    Response response = mock(Response.class);
    when(response.getStatusLine())
        .thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, 400, "Bad Request"));
    when(esClient.performRequest(any())).thenReturn(response);

    IOException thrown = assertThrows(IOException.class, () -> service.searchDatasetsRaw(QUERY));
    assertEquals("Elasticsearch search failed: 400", thrown.getMessage());
  }

  /**
   * The parity replay's search: a 400 holds Elasticsearch's error body, which can quote the query,
   * so nothing is logged and Elasticsearch's exception reaches the replay, which reports its class.
   */
  @Test
  void aRejectedRawSearchLogsNothingAndThrowsElasticsearchsError() throws IOException {
    ResponseException rejected = esError(400);
    when(esClient.performRequest(any())).thenThrow(rejected);
    ElasticSearchService logged = spy(service);

    assertSame(
        rejected, assertThrows(ResponseException.class, () -> logged.searchDatasetsRaw(QUERY)));
    verify(logged, never()).logWarn(any());
    verify(logged, never()).logWarn(any(), any());
  }

  /**
   * Elasticsearch's client throws a ResponseException for a 400 whose message names the cluster
   * host and holds Elasticsearch's error body. Both searches answer it with a generic IOException,
   * which Resource returns as a 400, so neither reaches the caller.
   */
  @Test
  void aRejectedStreamSearchThrowsAGenericError() throws IOException {
    ResponseException rejected = esError(400);
    assertTrue(rejected.getMessage().contains(ES_HOST));
    when(esClient.performRequest(any())).thenThrow(rejected);

    assertGenericQueryError(
        assertThrows(IOException.class, () -> service.searchDatasetsStream(QUERY)));
  }

  /** The query passes validation, and Elasticsearch rejects the search itself. */
  @Test
  void aRejectedSearchThrowsAGenericError() throws IOException {
    ResponseException rejected = esError(400);
    Response valid = mock(Response.class);
    when(valid.getStatusLine()).thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, 200, "OK"));
    when(valid.getEntity())
        .thenReturn(new NStringEntity("{\"valid\":true}", ContentType.APPLICATION_JSON));
    when(esClient.performRequest(any()))
        .thenAnswer(
            invocation -> {
              Request request = invocation.getArgument(0);
              if (request.getEndpoint().endsWith("/_search")) {
                throw rejected;
              }
              return valid;
            });

    assertGenericQueryError(assertThrows(IOException.class, () -> service.searchDatasets(QUERY)));
  }

  private static void assertGenericQueryError(IOException thrown) {
    assertEquals(IOException.class, thrown.getClass());
    assertEquals("Invalid Elasticsearch query", thrown.getMessage());
  }

  /**
   * Any other refusal, such as a 403 for an expired key or a 503, is not the caller's query, so it
   * is thrown unchanged and Resource returns a generic 500.
   */
  @ParameterizedTest
  @ValueSource(ints = {403, 404, 429, 503})
  void anotherRefusalThrowsElasticsearchsError(int status) throws IOException {
    ResponseException refused = esError(status);
    when(esClient.performRequest(any())).thenThrow(refused);

    assertSame(
        refused, assertThrows(ResponseException.class, () -> service.searchDatasetsStream(QUERY)));
  }

  /**
   * The client rewraps a transport failure, such as an unknown host, as a plain IOException with
   * the host in its message, which Resource would return in a 400. It becomes an exception no
   * handler maps, with a generic message.
   */
  @Test
  void anUnreachableClusterThrowsAGenericError() throws IOException {
    IOException transport = new IOException(ES_HOST + ": Name or service not known");
    when(esClient.performRequest(any())).thenThrow(transport);

    IOException thrown = assertThrows(IOException.class, () -> service.searchDatasetsStream(QUERY));
    assertEquals(ElasticSearchService.ElasticSearchUnavailableException.class, thrown.getClass());
    assertFalse(thrown.getMessage().contains(ES_HOST));
    assertSame(transport, thrown.getCause());
  }

  /**
   * A 400 for a request Consent built, such as the bulk index body, is Consent's own fault, not a
   * query the caller wrote, so it is thrown unchanged and Resource returns a generic 500.
   */
  @Test
  void aRejectedIndexRequestThrowsElasticsearchsError() throws IOException {
    ResponseException rejected = esError(400);
    when(esClient.performRequest(any())).thenThrow(rejected);

    assertSame(
        rejected,
        assertThrows(ResponseException.class, () -> service.indexDatasetTerms(List.of(term(1)))));
  }

  private static final String QUERY = "{ \"query\": { \"query_string\": { \"query\": \"GRU\" } } }";

  private static final String ES_HOST = "cluster.example.es.io";

  private static ResponseException esError(int status) throws IOException {
    Response response = mock(Response.class);
    when(response.getRequestLine())
        .thenReturn(new BasicRequestLine("GET", "/dataset/_search", HttpVersion.HTTP_1_1));
    when(response.getHost()).thenReturn(new HttpHost(ES_HOST, 443, "https"));
    when(response.getStatusLine())
        .thenReturn(new BasicStatusLine(HttpVersion.HTTP_1_1, status, "reason"));
    when(response.getEntity())
        .thenReturn(
            new StringEntity("{\"error\":\"index dataset\"}", ContentType.APPLICATION_JSON));
    return new ResponseException(response);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{ \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }",
        "{ \"from\": 0, \"size\": 100, \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }",
        "{ \"sort\": [\"datasetIdentifier\"], \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }",
        "{ \"from\": 0, \"size\": 100, \"sort\": [\"datasetIdentifier\"], \"query\": { \"query_string\": { \"query\": \"(GRU) AND (HMB)\" } } }",
      })
  void testValidateQuerySuccess(String query) throws IOException {
    mockElasticSearchResponse("{\"valid\":true}");
    assertTrue(service.validateQuery(query));
  }

  @Test
  void testValidateQueryEmpty() throws IOException {
    String query = "{}";

    Response response = mock(Response.class);
    String reasonPhrase = fromStatusCode(400).getReasonPhrase();
    BasicStatusLine status = new BasicStatusLine(HttpVersion.HTTP_1_1, 400, reasonPhrase);
    when(esClient.performRequest(any())).thenReturn(response);
    when(response.getStatusLine()).thenReturn(status);

    assertThrows(IOException.class, () -> service.validateQuery(query));
  }

  @Test
  void testValidateQueryInvalid() throws IOException {
    String query = "{ \"bad\": [\"and\", \"invalid\"] }";

    mockElasticSearchResponse("{\"valid\":false}");

    assertFalse(service.validateQuery(query));
  }

  @Test
  void testIndexDatasetIdsErrors() throws Exception {
    String mockErrorMessage = "error condition";
    Dataset dataset = new Dataset();
    dataset.setDatasetId(randomInt(10, 100));
    when(datasetDAO.findDatasetsByIdList(List.of(dataset.getDatasetId())))
        .thenReturn(List.of(dataset));
    mockESClientResponse(200, mockErrorMessage);

    StreamingOutput output = service.indexDatasetIds(List.of(dataset.getDatasetId()));
    var baos = new ByteArrayOutputStream();
    output.write(baos);
    assertTrue(baos.toString().contains(mockErrorMessage));
  }

  @Test
  void testIndexDatasetIdsErrors_Not_200_response() throws Exception {
    String mockErrorMessage = "error condition";
    Dataset dataset = new Dataset();
    dataset.setDatasetId(randomInt(10, 100));
    when(datasetDAO.findDatasetsByIdList(List.of(dataset.getDatasetId())))
        .thenReturn(List.of(dataset));
    mockESClientResponse(500, mockErrorMessage);

    StreamingOutput output = service.indexDatasetIds(List.of(dataset.getDatasetId()));
    var baos = new ByteArrayOutputStream();
    output.write(baos);
    assertTrue(baos.toString().contains("Error indexing datasets"));
  }

  // Helper method to mock an ElasticSearch Client response
  private void mockESClientResponse(int status, String body) throws Exception {
    var esClientResponse = mock(org.elasticsearch.client.Response.class);
    var statusLine = mock(StatusLine.class);
    when(esClientResponse.getStatusLine()).thenReturn(statusLine);
    when(statusLine.getStatusCode()).thenReturn(status);
    var httpEntity = mock(HttpEntity.class);
    if (status == 200) {
      when(httpEntity.getContent())
          .thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
      when(esClientResponse.getEntity()).thenReturn(httpEntity);
    }
    when(esClient.performRequest(any())).thenReturn(esClientResponse);
  }

  @Test
  void testUpdateDatasetIndexDateWithValue() {
    assertDoesNotThrow(() -> service.updateDatasetIndexDate(1, 1, true));
  }

  @Test
  void testDeleteDatasetIndexWhenDatasetExists() throws Exception {
    when(datasetDAO.findDatasetIdById(any())).thenReturn(1);
    assertDoesNotThrow(() -> service.updateDatasetIndexDate(1, 1, false));
    verify(datasetServiceDAO).updateDatasetIndex(any(), any(), eq(false));
  }

  @Test
  void testUpdateDatasetIndexDateLogsADatabaseError() {
    when(datasetDAO.findDatasetIdById(any())).thenReturn(1);
    doThrow(new TransactionException("db down"))
        .when(datasetServiceDAO)
        .updateDatasetIndex(any(), any(), eq(false));

    assertDoesNotThrow(() -> service.updateDatasetIndexDate(1, 1, false));
  }

  @Test
  void testDeleteDatasetIndexWhenDatasetIsNull() throws Exception {
    when(datasetDAO.findDatasetIdById(any())).thenReturn(null);
    assertDoesNotThrow(() -> service.updateDatasetIndexDate(1, 1, false));
    verify(datasetServiceDAO, never()).updateDatasetIndex(any(), any(), anyBoolean());
  }

  @Test
  void testInvalidResultWindow_ValidQueryWithinLimits() {
    String query = "{\"size\": 100, \"from\": 0}";
    assertFalse(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_DoubleValuesThrowClassCastException() {
    String query = "{\"size\": 100.0, \"from\": 0.0}";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_StringValuesThrowClassCastException() {
    String query = "{\"size\": \"100\", \"from\": \"0\"}";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_ValidQueryAtLimit() {
    String query = "{\"size\": 5000, \"from\": 5000}";
    assertFalse(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_ExceedsMaxResultWindow() {
    String query = "{\"size\": 5000, \"from\": 5001}";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_ExceedsMaxResultWindowLargeValues() {
    String query = "{\"size\": 10000, \"from\": 1}";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_DefaultValues() {
    String query = "{}";
    assertFalse(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_OnlySizeProvided() {
    String query = "{\"size\": 50}";
    assertFalse(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_OnlyFromProvided() {
    String query = "{\"from\": 100}";
    assertFalse(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_InvalidJsonFormat() {
    String query = "{invalid json}";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_NullQuery() {
    assertTrue(service.invalidResultWindow(null));
  }

  @Test
  void testInvalidResultWindow_EmptyString() {
    String query = "";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_NonJsonString() {
    String query = "not a json string";
    assertTrue(service.invalidResultWindow(query));
  }

  @Test
  void testInvalidResultWindow_ExtraFieldsInQuery() {
    String query = "{\"size\": 100, \"from\": 50, \"query\": {\"match_all\": {}}}";
    assertFalse(service.invalidResultWindow(query));
  }

  @Test
  void testGetIndexKey_SetKey() {
    service.setIndexKey("custom-key");
    assertEquals("custom-key", service.getIndexKey());
  }

  @Test
  void testGetIndexKey_DefaultIndex() throws IOException {
    service.setIndexKey(null);
    String body = "{ \"version\": { \"number\": \"7.10.2\" } }";
    mockElasticSearchResponse(body);
    assertEquals("_index", service.getIndexKey());
  }

  @Test
  void testGetIndexKey_LegacyType() throws IOException {
    service.setIndexKey(null);
    String body = "{ \"version\": { \"number\": \"6.8.0\" } }";
    mockElasticSearchResponse(body);
    assertEquals("_type", service.getIndexKey());
  }

  @Test
  void testGetIndexKey_OpenSearch() throws IOException {
    service.setIndexKey(null);
    String body = "{ \"version\": { \"number\": \"3.3.0\", \"distribution\": \"opensearch\" } }";
    mockElasticSearchResponse(body);
    assertEquals("_index", service.getIndexKey());
  }

  @Test
  void testGetIndexKey_ExceptionDefaultsToIndex() throws IOException {
    service.setIndexKey(null);
    when(esClient.performRequest(any())).thenThrow(new IOException("Connection failed"));
    assertEquals("_index", service.getIndexKey());
  }

  @Test
  void testGetIndexKey_NullInfoDefaultsToIndex() throws IOException {
    service.setIndexKey(null);
    mockElasticSearchResponse("{}");
    assertEquals("_index", service.getIndexKey());
  }

  private Response esResponse(String body) {
    Response response = mock(Response.class);
    BasicStatusLine status =
        new BasicStatusLine(HttpVersion.HTTP_1_1, 200, fromStatusCode(200).getReasonPhrase());
    when(response.getStatusLine()).thenReturn(status);
    when(response.getEntity()).thenReturn(new NStringEntity(body, ContentType.APPLICATION_JSON));
    return response;
  }

  private static String scanPage(long total, String... ids) {
    return scanPage("scroll", total, ids);
  }

  private static String scanPage(String scrollId, long total, String... ids) {
    String hits =
        Arrays.stream(ids).map("{\"_id\": \"%s\"}"::formatted).collect(Collectors.joining(","));
    return """
        {"_scroll_id": "%s", "timed_out": false, "_shards": {"failed": 0},
         "hits": {"total": {"value": %d}, "hits": [%s]}}
        """
        .formatted(scrollId, total, hits);
  }

  private void stubScan(String... pages) throws IOException {
    List<Response> responses = new ArrayList<>();
    for (String page : pages) {
      responses.add(esResponse(page));
    }
    responses.add(mock(Response.class));
    when(esClient.performRequest(any()))
        .thenReturn(
            responses.getFirst(), responses.subList(1, responses.size()).toArray(Response[]::new));
  }

  @Test
  void testScanDocumentIdsReadsEachPageAndClearsTheScroll() throws IOException {
    stubScan(scanPage("a", 3, "1", "2"), scanPage("b", 3, "3"), scanPage("c", 3));

    PublicationCheck.DocumentScan scan = service.scanDocumentIds();

    assertEquals(List.of("1", "2", "3"), scan.ids());
    assertNull(scan.problem());
    ArgumentCaptor<Request> requests = ArgumentCaptor.forClass(Request.class);
    verify(esClient, times(4)).performRequest(requests.capture());
    List<String> bodies = new ArrayList<>();
    for (Request sent : requests.getAllValues()) {
      bodies.add(EntityUtils.toString(sent.getEntity()));
    }
    assertTrue(bodies.get(0).contains("\"_source\": false"));
    assertTrue(bodies.get(1).contains("\"a\""));
    assertTrue(bodies.get(2).contains("\"b\""));
    assertEquals("DELETE", requests.getAllValues().get(3).getMethod());
    assertTrue(bodies.get(3).contains("\"c\""));
  }

  @Test
  void testScanDocumentIdsIsIncompleteWhenItReadsFewerIdsThanTheTotal() throws IOException {
    stubScan(scanPage(3, "1"), scanPage(3));

    assertEquals("Read 1 of 3 documents", service.scanDocumentIds().problem());
  }

  @Test
  void testScanDocumentIdsIsIncompleteWhenAShardFails() throws IOException {
    stubScan(
        scanPage(1, "1")
            .replace("\"failed\": 0", "\"failed\": 1")
            .replace("\"total\": {\"value\": 1}, ", ""));

    assertEquals("An Elasticsearch shard failed", service.scanDocumentIds().problem());
  }

  @Test
  void testScanDocumentIdsIsIncompleteWhenARequestTimesOut() throws IOException {
    stubScan(scanPage(1, "1").replace("\"timed_out\": false", "\"timed_out\": true"));

    assertEquals("An Elasticsearch request timed out", service.scanDocumentIds().problem());
  }

  @Test
  void testScanDocumentIdsIsIncompleteWhenALaterPageFails() throws IOException {
    stubScan(
        scanPage("a", 3, "1", "2"), scanPage("b", 3).replace("\"failed\": 0", "\"failed\": 2"));

    PublicationCheck.DocumentScan scan = service.scanDocumentIds();

    assertEquals("An Elasticsearch shard failed", scan.problem());
    assertEquals(List.of("1", "2"), scan.ids());
  }

  @Test
  void testScanDocumentIdsKeepsTheScrollIdWhenAPageOmitsIt() throws IOException {
    stubScan(
        scanPage("a", 3, "1", "2"),
        "{\"hits\": {\"hits\": [{\"_id\": \"3\"}]}}",
        "{\"_shards\": {}, \"hits\": {\"hits\": []}}");

    PublicationCheck.DocumentScan scan = service.scanDocumentIds();

    assertNull(scan.problem());
    assertEquals(List.of("1", "2", "3"), scan.ids());
    ArgumentCaptor<Request> requests = ArgumentCaptor.forClass(Request.class);
    verify(esClient, times(4)).performRequest(requests.capture());
    assertTrue(EntityUtils.toString(requests.getAllValues().get(2).getEntity()).contains("\"a\""));
  }

  @Test
  void testScanDocumentIdsIsCompleteWhenClearingTheScrollFails() throws IOException {
    Response first = esResponse(scanPage(1, "1"));
    Response last = esResponse(scanPage(1));
    when(esClient.performRequest(any()))
        .thenReturn(first, last)
        .thenThrow(new IOException("clear failed"));

    PublicationCheck.DocumentScan scan = service.scanDocumentIds();

    assertNull(scan.problem());
    assertEquals(List.of("1"), scan.ids());
  }

  @Test
  void testScanDocumentIdsIsIncompleteWhenARequestFails() throws IOException {
    when(esClient.performRequest(any())).thenThrow(new IOException("down"));

    PublicationCheck.DocumentScan scan = service.scanDocumentIds();

    assertEquals("The Elasticsearch scan failed", scan.problem());
    assertEquals(List.of(), scan.ids());
  }

  @Test
  void testCheckPublicationSkipsTheDatabaseWhenTheScanIsIncomplete() throws IOException {
    when(esClient.performRequest(any())).thenThrow(new IOException("down"));

    PublicationCheck check = service.checkPublication();

    assertFalse(check.complete());
    verify(datasetDAO, never()).findIndexStates();
  }

  @Test
  void testCheckPublicationComparesTheScanWithTheIndexDates() throws IOException {
    stubScan(scanPage(1, "2"), scanPage(1));
    when(datasetDAO.findIndexStates())
        .thenReturn(List.of(new PublicationCheck.IndexState(1, true, false, false)));

    PublicationCheck check = service.checkPublication();

    assertTrue(check.complete());
    assertEquals(List.of(1), check.disagreements().get(Disagreement.INDEXED_WITHOUT_DOCUMENT));
    assertEquals(List.of(2), check.disagreements().get(Disagreement.DOCUMENT_WITHOUT_DATASET));
  }
}
