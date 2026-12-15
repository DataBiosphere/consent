package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.models.StudyPatch.EXTERNAL_IDENTIFIER;
import static org.broadinstitute.consent.http.models.StudyPatch.EXTERNAL_IDENTIFIER_TYPE;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.DACAutomationRuleDAO;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.enumeration.SoApprovalModel;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyAssetIdentifiers;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.datause.DataUsePrimaryClassifier;
import org.broadinstitute.consent.http.models.elastic_search.DacTerm;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.InstitutionTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.models.elastic_search.UserTerm;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.rules.DACRuleAssignment;
import org.broadinstitute.consent.http.rules.Rules;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;

/** Builds the search document of a dataset from the database. */
public class DatasetDocumentBuilder implements ConsentLogger {

  private final DacDAO dacDAO;
  private final DACAutomationRuleDAO dacAutomationRuleDAO;
  private final UserDAO userDAO;
  private final InstitutionDAO institutionDAO;
  private final Function<DataUse, DataUseSummary> dataUseSummaries;
  private final StudyAssets studyAssets = new StudyAssets();
  private final AssetDataUse assetDataUse;

  public DatasetDocumentBuilder(
      Jdbi jdbi, OntologyService ontologyService, AssetDataUse assetDataUse) {
    this.dacDAO = jdbi.onDemand(DacDAO.class);
    this.dacAutomationRuleDAO = jdbi.onDemand(DACAutomationRuleDAO.class);
    this.userDAO = jdbi.onDemand(UserDAO.class);
    this.institutionDAO = jdbi.onDemand(InstitutionDAO.class);
    this.dataUseSummaries = ontologyService::translateDataUseSummary;
    this.assetDataUse = assetDataUse;
  }

  private DatasetDocumentBuilder(Handle handle, TranslationUtil strictTranslation) {
    this.dacDAO = handle.attach(DacDAO.class);
    this.dacAutomationRuleDAO = handle.attach(DACAutomationRuleDAO.class);
    this.userDAO = handle.attach(UserDAO.class);
    this.institutionDAO = handle.attach(InstitutionDAO.class);
    this.dataUseSummaries = strictTranslation::translateSummary;
    this.assetDataUse = new AssetDataUse(strictTranslation);
  }

  /**
   * The documents of the datasets, in dataset id order, read on the caller's handle so that they
   * include its uncommitted changes. An id with no dataset gets no document. A failed read throws,
   * so the caller's transaction rolls back.
   */
  public static List<DatasetTerm> buildDocuments(Handle handle, Collection<Integer> datasetIds) {
    if (datasetIds.isEmpty()) {
      return List.of();
    }
    DatasetDocumentBuilder onHandle =
        new DatasetDocumentBuilder(handle, TranslationUtil.strictOn(handle));
    List<Dataset> datasets = handle.attach(DatasetDAO.class).findDatasetsByIdList(datasetIds);
    StudyDAO studyDAO = handle.attach(StudyDAO.class);
    Map<Integer, Study> studies = new HashMap<>();
    for (Dataset dataset : datasets) {
      if (dataset.getStudyId() != null) {
        dataset.setStudy(studies.computeIfAbsent(dataset.getStudyId(), studyDAO::findStudyById));
      }
    }
    Map<Integer, StudyTerm> studyTerms = new HashMap<>();
    Function<Study, StudyTerm> studyTerm =
        study -> studyTerms.computeIfAbsent(study.getStudyId(), id -> onHandle.toStudyTerm(study));
    Map<Integer, Set<DACAutomationRuleType>> rules = onHandle.enabledRulesByDacId();
    return datasets.stream()
        .map(dataset -> onHandle.toDatasetTerm(dataset, rules, studyTerm))
        .toList();
  }

  public StudyTerm toStudyTerm(Study study) {
    if (Objects.isNull(study)) {
      return null;
    }

    StudyTerm term = new StudyTerm();

    term.setDescription(study.getDescription());
    term.setStudyName(study.getName());
    term.setStudyId(study.getStudyId());
    term.setDataTypes(study.getDataTypes());
    term.setPiName(study.getPiName());
    term.setPublicVisibility(study.getPublicVisibility());

    findStudyProperty(study.getProperties(), "throughBioId")
        .ifPresent(prop -> term.setThroughBioId(prop.getValue().toString()));

    findStudyProperty(study.getProperties(), "dbGaPPhsID")
        .ifPresent(prop -> term.setPhsId(prop.getValue().toString()));

    findStudyProperty(study.getProperties(), "phenotypeIndication")
        .ifPresent(prop -> term.setPhenotype(prop.getValue().toString()));

    findStudyProperty(study.getProperties(), "species")
        .ifPresent(prop -> term.setSpecies(prop.getValue().toString()));

    findStudyProperty(study.getProperties(), "dataCustodianEmail")
        .ifPresent(prop -> term.setDataCustodianEmail(dataCustodianEmails(prop.getValue())));

    if (Objects.nonNull(study.getCreateUserId())) {
      term.setDataSubmitterId(study.getCreateUserId());
      User user = userDAO.findUserById(study.getCreateUserId());
      if (Objects.nonNull(user)) {
        study.setCreateUserEmail(user.getEmail());
      }
    }

    if (Objects.nonNull(study.getCreateUserEmail())) {
      term.setDataSubmitterEmail(study.getCreateUserEmail());
    }

    // Every promoted list plus the unpromoted legacy keys, as before the promotion, with each
    // model, workspace and biospecimen's identifier added, and each model and workspace's data use
    // summary. The raw dataUse stays, so that a client can send an entry back unchanged.
    Map<String, Object> studyAssetsMap =
        StudyAssetIdentifiers.decorate(
            assetDataUse.withSummaries(studyAssets.assemble(study.getProperties())));
    if (!studyAssetsMap.isEmpty()) {
      term.setAssets(studyAssetsMap);
    }
    findStudyProperty(study.getProperties(), data)
        .ifPresent(prop -> term.setData(buildMapFromPropertyValue(prop.getValue())));
    findStudyProperty(study.getProperties(), EXTERNAL_IDENTIFIER)
        .ifPresent(prop -> term.setExternalIdentifier(prop.getValue().toString()));
    findStudyProperty(study.getProperties(), EXTERNAL_IDENTIFIER_TYPE)
        .ifPresent(prop -> term.setExternalIdentifierType(prop.getValue().toString()));
    return term;
  }

  public UserTerm toUserTerm(User user) {
    if (Objects.isNull(user)) {
      return null;
    }
    InstitutionTerm institution =
        (Objects.nonNull(user.getInstitutionId()))
            ? toInstitutionTerm(institutionDAO.findInstitutionById(user.getInstitutionId()))
            : null;
    return new UserTerm(user.getUserId(), user.getDisplayName(), institution);
  }

  public DacTerm toDacTerm(Dac dac) {
    if (Objects.isNull(dac)) {
      return null;
    }
    return new DacTerm(dac.getDacId(), dac.getName(), dac.getEmail());
  }

  public InstitutionTerm toInstitutionTerm(Institution institution) {
    if (Objects.isNull(institution)) {
      return null;
    }
    return new InstitutionTerm(institution.getId(), institution.getName());
  }

  private Optional<StudyProperty> findStudyProperty(Collection<StudyProperty> props, String key) {
    return (props == null)
        ? Optional.empty()
        : props.stream().filter(p -> p.getKey().equals(key)).findFirst();
  }

  /** A JSON array of emails, skipping nulls, or a plain string read as one email. */
  private static List<String> dataCustodianEmails(Object value) {
    if (value instanceof JsonArray jsonArray) {
      List<String> emails = new ArrayList<>();
      jsonArray.forEach(
          email -> {
            if (!email.isJsonNull()) {
              emails.add(email.getAsString());
            }
          });
      return emails;
    }
    if (value instanceof JsonElement element) {
      return element.isJsonPrimitive() ? List.of(element.getAsString()) : List.of();
    }
    return List.of(value.toString());
  }

  /**
   * The automation rules each DAC currently has enabled, keyed by DAC id. {@code Optional.empty()}
   * means they could not be resolved at all, unlike an empty map, which means no DAC has any rule
   * enabled. Indexing continues either way, but unresolved rules are not reported as dataset state.
   */
  Optional<Map<Integer, Set<DACAutomationRuleType>>> resolveEnabledRulesByDacId() {
    try {
      return Optional.of(enabledRulesByDacId());
    } catch (Exception e) {
      logWarn("Unable to resolve enabled DAC automation rules", e);
      return Optional.empty();
    }
  }

  private Map<Integer, Set<DACAutomationRuleType>> enabledRulesByDacId() {
    List<DACRuleAssignment> assignments =
        Objects.requireNonNullElse(dacAutomationRuleDAO.findEnabledRuleAssignments(), List.of());
    return assignments.stream()
        .collect(
            Collectors.groupingBy(
                DACRuleAssignment::dacId,
                Collectors.mapping(DACRuleAssignment::ruleType, Collectors.toUnmodifiableSet())));
  }

  /**
   * Whether the dataset's DAC has an enabled rule that would automatically approve a matching
   * request for it. Only the dataset half of each rule applies; the request half is unknowable at
   * indexing time. Mirrors {@code DACAutomationRuleService.applyRule}, shape gate first.
   */
  private static boolean isInstantApprovalEligible(
      Dataset dataset, Set<DACAutomationRuleType> dacRules) {
    if (!DataUsePrimaryClassifier.hasCanonicalSinglePrimary(dataset.getDataUse())) {
      return false;
    }
    return Rules.implementationList.stream()
        .filter(rule -> dacRules.contains(rule.getRuleType()))
        .anyMatch(rule -> rule.datasetQualifies(dataset));
  }

  /** The fields of a document that come from the enabled rules of the dataset's DAC. */
  public record RuleFields(SoApprovalModel soApprovalModel, boolean instantApprovalEligible) {}

  /**
   * The rule fields of a dataset that has a DAC. Reads only the data use of the dataset, so a DAC
   * rule toggle can compute them without the rest of the document.
   *
   * @param dacRules the enabled rules of the dataset's DAC
   */
  public static RuleFields ruleFields(Dataset dataset, Set<DACAutomationRuleType> dacRules) {
    return new RuleFields(
        dacRules.contains(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL)
            ? SoApprovalModel.PER_REQUEST
            : SoApprovalModel.PRE_AUTHORIZED,
        isInstantApprovalEligible(dataset, dacRules));
  }

  /**
   * @param enabledRulesByDacId resolved DAC rules, or {@code null} when they could not be resolved
   *     — the rule-derived fields are then left unset so clients render nothing rather than being
   *     told the wrong approval process
   */
  DatasetTerm toDatasetTerm(
      Dataset dataset, Map<Integer, Set<DACAutomationRuleType>> enabledRulesByDacId) {
    return toDatasetTerm(dataset, enabledRulesByDacId, this::toStudyTerm);
  }

  private DatasetTerm toDatasetTerm(
      Dataset dataset,
      Map<Integer, Set<DACAutomationRuleType>> enabledRulesByDacId,
      Function<Study, StudyTerm> studyTerm) {
    if (Objects.isNull(dataset)) {
      return null;
    }

    DatasetTerm term = new DatasetTerm();

    term.setDatasetId(dataset.getDatasetId());
    Optional.ofNullable(dataset.getCreateUserId())
        .ifPresent(
            userId -> {
              User user = userDAO.findUserById(dataset.getCreateUserId());
              term.setCreateUserId(dataset.getCreateUserId());
              term.setCreateUserDisplayName(user.getDisplayName());
              term.setSubmitter(toUserTerm(user));
            });
    Optional.ofNullable(dataset.getUpdateUserId())
        .map(userDAO::findUserById)
        .map(this::toUserTerm)
        .ifPresent(term::setUpdateUser);
    term.setDatasetIdentifier(dataset.getDatasetIdentifier());
    term.setDeletable(dataset.getDeletable());
    term.setDatasetName(dataset.getName());

    if (Objects.nonNull(dataset.getStudy())) {
      term.setStudy(studyTerm.apply(dataset.getStudy()));
    }

    Optional.ofNullable(dataset.getDacId())
        .ifPresent(
            dacId -> {
              Dac dac = dacDAO.findById(dataset.getDacId());
              term.setDacId(dataset.getDacId());
              if (Objects.nonNull(dataset.getDacApproval())) {
                term.setDacApproval(dataset.getDacApproval());
              }
              term.setDac(toDacTerm(dac));
            });

    // A dataset with no DAC has no per-request approval step to satisfy and no DAC rule that could
    // auto-approve it, which holds whether or not the rules resolved; only datasets whose state
    // depends on the unresolved rules are left unset
    if (Objects.isNull(dataset.getDacId())) {
      term.setSoApprovalModel(SoApprovalModel.PRE_AUTHORIZED);
      term.setInstantApprovalEligible(false);
    } else if (Objects.nonNull(enabledRulesByDacId)) {
      RuleFields fields =
          ruleFields(dataset, enabledRulesByDacId.getOrDefault(dataset.getDacId(), Set.of()));
      term.setSoApprovalModel(fields.soApprovalModel());
      term.setInstantApprovalEligible(fields.instantApprovalEligible());
    }

    if (Objects.nonNull(dataset.getDataUse())) {
      DataUseSummary summary = dataUseSummaries.apply(dataset.getDataUse());
      if (summary != null) {
        term.setDataUse(summary);
      } else {
        logWarn("No data use summary for dataset id: %d".formatted(dataset.getDatasetId()));
      }
    }

    Optional.ofNullable(dataset.getNihInstitutionalCertificationFile())
        .ifPresent(obj -> term.setHasInstitutionCertification(true));

    Optional.ofNullable(dataset.getAccessManagement())
        .ifPresent(accessManagement -> term.setAccessManagement(accessManagement.value()));

    findFirstDatasetPropertyByName(dataset.getProperties(), "# of participants")
        .ifPresent(
            datasetProperty -> {
              String value = datasetProperty.getPropertyValueAsString();
              try {
                term.setParticipantCount(Integer.valueOf(value));
              } catch (NumberFormatException e) {
                logWarn(
                    String.format(
                        "Unable to coerce participant count to integer: %s for dataset: %s",
                        value, dataset.getDatasetIdentifier()),
                    e);
              }
            });

    findDatasetProperty(dataset.getProperties(), "url")
        .ifPresent(datasetProperty -> term.setUrl(datasetProperty.getPropertyValueAsString()));

    findDatasetProperty(dataset.getProperties(), "requestLocation")
        .ifPresent(
            datasetProperty -> term.setRequestLocation(datasetProperty.getPropertyValueAsString()));

    findDatasetProperty(dataset.getProperties(), "dataLocation")
        .ifPresent(
            datasetProperty -> term.setDataLocation(datasetProperty.getPropertyValueAsString()));
    findDatasetProperty(dataset.getProperties(), "data")
        .ifPresent(
            datasetProperty ->
                term.setData(buildMapFromPropertyValue(datasetProperty.getPropertyValue())));
    return term;
  }

  private Optional<DatasetProperty> findDatasetProperty(
      Collection<DatasetProperty> props, String schemaProp) {
    return (props == null)
        ? Optional.empty()
        : props.stream()
            .filter(p -> Objects.nonNull(p.getSchemaProperty()))
            .filter(p -> p.getSchemaProperty().equals(schemaProp))
            .findFirst();
  }

  private Optional<DatasetProperty> findFirstDatasetPropertyByName(
      Collection<DatasetProperty> props, String propertyName) {
    return (props == null)
        ? Optional.empty()
        : props.stream()
            .filter(p -> p.getPropertyName().equalsIgnoreCase(propertyName))
            .findFirst();
  }

  public static Map<String, Object> buildMapFromPropertyValue(Object value) {
    Map<String, Object> objectMap;
    // When property is loaded from db it is deserialized as JsonObject
    if (value instanceof com.google.gson.JsonElement element) {
      objectMap =
          GsonUtil.getInstance()
              .fromJson(
                  element,
                  new com.google.gson.reflect.TypeToken<Map<String, Object>>() {}.getType());
      // Otherwise the value is a Map that Gson built from JSON
    } else if (value instanceof Map) {
      objectMap = (Map<String, Object>) value;
      // Fallback: try to parse as JSON string
    } else {
      objectMap =
          GsonUtil.getInstance()
              .fromJson(
                  value.toString(),
                  new com.google.gson.reflect.TypeToken<Map<String, Object>>() {}.getType());
    }
    return objectMap;
  }
}
