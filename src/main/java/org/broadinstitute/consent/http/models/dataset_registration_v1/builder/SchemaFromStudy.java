package org.broadinstitute.consent.http.models.dataset_registration_v1.builder;

import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.ALTERNATIVE_DATA_SHARING_PLAN;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanAccessManagement;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanDataReleased;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanDataSubmitted;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanExplanation;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanFileName;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanReasons;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanTargetDeliveryDate;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.alternativeDataSharingPlanTargetPublicReleaseDate;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.collaboratingSites;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.controlledAccessRequiredForGenomicSummaryResultsGSR;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.controlledAccessRequiredForGenomicSummaryResultsGSRRequiredExplanation;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.data;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.dataCustodianEmail;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.dbGaPPhsID;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.dbGaPStudyRegistrationName;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.embargoReleaseDate;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.externalIdentifier;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.externalIdentifierType;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.multiCenterStudy;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.nihAnvilUse;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.nihGenomicProgramAdministratorName;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.nihGrantContractNumber;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.nihICsSupportingStudy;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.nihInstitutionCenterSubmission;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.nihProgramOfficerName;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.phenotypeIndication;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.piInstitution;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.sequencingCenter;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.species;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.studyType;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.submittingToAnvil;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.throughBioId;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyAssetIdentifiers;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.dataset_registration_v1.AlternativeDataSharingPlanReason;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1.AlternativeDataSharingPlanAccessManagement;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1.AlternativeDataSharingPlanDataSubmitted;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1.NihAnvilUse;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1.NihInstitutionCenterSubmission;
import org.broadinstitute.consent.http.models.dataset_registration_v1.NihICsSupportingStudy;
import org.broadinstitute.consent.http.util.gson.GsonUtil;

public class SchemaFromStudy {

  private final StudyAssets studyAssets = new StudyAssets();
  private final AssetDataUse assetDataUse;

  public SchemaFromStudy(AssetDataUse assetDataUse) {
    this.assetDataUse = assetDataUse;
  }

  public DatasetRegistrationSchemaV1 build(Study study) {
    DatasetRegistrationSchemaV1 schemaV1 = new DatasetRegistrationSchemaV1();

    // Guard first rather than wrapping the whole build: holding every assignment one level
    // deeper is what put this method over the cognitive-complexity limit, and the six enum
    // conversions below each cost double at that depth.
    if (Objects.isNull(study)) {
      return schemaV1;
    }

    schemaV1.setStudyId(study.getStudyId());
    schemaV1.setStudyName(study.getName());
    String studyTypeVal = findStringPropValue(study.getProperties(), studyType);
    if (Objects.nonNull(studyTypeVal)) {
      schemaV1.setStudyType(DatasetRegistrationSchemaV1.StudyType.fromValue(studyTypeVal));
    }
    schemaV1.setStudyDescription(study.getDescription());
    schemaV1.setDataTypes(study.getDataTypes());
    schemaV1.setPhenotypeIndication(
        findStringPropValue(study.getProperties(), phenotypeIndication));
    schemaV1.setSpecies(findStringPropValue(study.getProperties(), species));
    schemaV1.setPiName(study.getPiName());
    schemaV1.setPiEmail(study.getPiEmail());
    schemaV1.setDataSubmitterUserId(study.getCreateUserId());
    schemaV1.setDataCustodianEmail(
        findListStringPropValue(study.getProperties(), dataCustodianEmail));
    schemaV1.setPublicVisibility(study.getPublicVisibility());
    schemaV1.setThroughBioId(findStringPropValue(study.getProperties(), throughBioId));
    String nihAnvilUseVal = findStringPropValue(study.getProperties(), nihAnvilUse);
    if (Objects.nonNull(nihAnvilUseVal)) {
      schemaV1.setNihAnvilUse(NihAnvilUse.fromValue(nihAnvilUseVal));
    }
    schemaV1.setSubmittingToAnvil(findBooleanPropValue(study.getProperties(), submittingToAnvil));
    schemaV1.setDbGaPPhsID(findStringPropValue(study.getProperties(), dbGaPPhsID));
    schemaV1.setDbGaPStudyRegistrationName(
        findStringPropValue(study.getProperties(), dbGaPStudyRegistrationName));
    schemaV1.setEmbargoReleaseDate(findStringPropValue(study.getProperties(), embargoReleaseDate));
    schemaV1.setSequencingCenter(findStringPropValue(study.getProperties(), sequencingCenter));
    // The study.pi_institution_id column is authoritative: it is what PATCH writes and what the
    // study page reads. The legacy piInstitution study property is only consulted for a study
    // whose column is still null - the backfill leaves it null when the recorded id matched no
    // institution row - so that such a study keeps reporting what it reported before.
    schemaV1.setPiInstitution(
        study.getPiInstitution() != null && study.getPiInstitution().getId() != null
            ? study.getPiInstitution().getId()
            : findIntegerPropValue(study.getProperties(), piInstitution));
    schemaV1.setNihGrantContractNumber(
        findStringPropValue(study.getProperties(), nihGrantContractNumber));
    schemaV1.setNihICsSupportingStudy(findListNICSSPropValue(study.getProperties()));
    schemaV1.setNihProgramOfficerName(
        findStringPropValue(study.getProperties(), nihProgramOfficerName));
    String nihInstitutionCenterSubmissionVal =
        findStringPropValue(study.getProperties(), nihInstitutionCenterSubmission);
    if (Objects.nonNull(nihInstitutionCenterSubmissionVal)) {
      schemaV1.setNihInstitutionCenterSubmission(
          NihInstitutionCenterSubmission.fromValue(nihInstitutionCenterSubmissionVal));
    }
    schemaV1.setNihGenomicProgramAdministratorName(
        findStringPropValue(study.getProperties(), nihGenomicProgramAdministratorName));
    schemaV1.setMultiCenterStudy(findBooleanPropValue(study.getProperties(), multiCenterStudy));
    schemaV1.setCollaboratingSites(
        findListStringPropValue(study.getProperties(), collaboratingSites));
    schemaV1.setControlledAccessRequiredForGenomicSummaryResultsGSR(
        findBooleanPropValue(
            study.getProperties(), controlledAccessRequiredForGenomicSummaryResultsGSR));
    schemaV1.setControlledAccessRequiredForGenomicSummaryResultsGSRRequiredExplanation(
        findStringPropValue(
            study.getProperties(),
            controlledAccessRequiredForGenomicSummaryResultsGSRRequiredExplanation));
    // DatasetService removes the plan file for users who cannot retrieve it, so the study property
    // also counts. Those users can still see that the study has a plan.
    if (Objects.nonNull(study.getAlternativeDataSharingPlan())
        || Boolean.TRUE.equals(
            findBooleanPropValue(study.getProperties(), ALTERNATIVE_DATA_SHARING_PLAN))) {
      schemaV1.setAlternativeDataSharingPlan(Boolean.TRUE);
    }
    schemaV1.setAlternativeDataSharingPlanReasons(findListADSPRPropValue(study.getProperties()));
    schemaV1.setAlternativeDataSharingPlanExplanation(
        findStringPropValue(study.getProperties(), alternativeDataSharingPlanExplanation));
    schemaV1.setAlternativeDataSharingPlanFileName(
        findStringPropValue(study.getProperties(), alternativeDataSharingPlanFileName));
    String alternativeDataSharingPlanDataSubmittedVal =
        findStringPropValue(study.getProperties(), alternativeDataSharingPlanDataSubmitted);
    if (Objects.nonNull(alternativeDataSharingPlanDataSubmittedVal)) {
      schemaV1.setAlternativeDataSharingPlanDataSubmitted(
          AlternativeDataSharingPlanDataSubmitted.fromValue(
              alternativeDataSharingPlanDataSubmittedVal));
    }
    schemaV1.setAlternativeDataSharingPlanDataReleased(
        findBooleanPropValue(study.getProperties(), alternativeDataSharingPlanDataReleased));
    schemaV1.setAlternativeDataSharingPlanTargetDeliveryDate(
        findStringPropValue(study.getProperties(), alternativeDataSharingPlanTargetDeliveryDate));
    schemaV1.setAlternativeDataSharingPlanTargetPublicReleaseDate(
        findStringPropValue(
            study.getProperties(), alternativeDataSharingPlanTargetPublicReleaseDate));
    String alternativeDataSharingPlanAccessManagementVal =
        findStringPropValue(study.getProperties(), alternativeDataSharingPlanAccessManagement);
    if (Objects.nonNull(alternativeDataSharingPlanAccessManagementVal)) {
      schemaV1.setAlternativeDataSharingPlanAccessManagement(
          AlternativeDataSharingPlanAccessManagement.fromValue(
              alternativeDataSharingPlanAccessManagementVal));
    }
    // Each model and workspace that has a data use gets its summary, as in the index. A save of
    // this payload drops the summary again, so only the raw data use is stored. One call enriches
    // the assembled assets, so that each distinct data use is translated once for both the
    // top-level lists and the assets object.
    Map<String, Object> assets =
        assetDataUse.withSummaries(studyAssets.assemble(study.getProperties()));
    schemaV1.setModels(
        StudyAssetIdentifiers.strip(StudyAssets.MODELS, assetList(assets, StudyAssets.MODELS)));
    schemaV1.setWorkspaces(
        StudyAssetIdentifiers.strip(
            StudyAssets.WORKSPACES, assetList(assets, StudyAssets.WORKSPACES)));
    schemaV1.setPresentations(
        studyAssets.findAssetList(study.getProperties(), StudyAssets.PRESENTATIONS));
    schemaV1.setPublications(
        studyAssets.findAssetList(study.getProperties(), StudyAssets.PUBLICATIONS));
    schemaV1.setClinicalTrials(
        studyAssets.findAssetList(study.getProperties(), StudyAssets.CLINICAL_TRIALS));
    schemaV1.setIntellectualProperties(
        studyAssets.findAssetList(study.getProperties(), StudyAssets.INTELLECTUAL_PROPERTIES));
    schemaV1.setBiospecimens(
        StudyAssetIdentifiers.strip(
            StudyAssets.BIOSPECIMENS,
            studyAssets.findAssetList(study.getProperties(), StudyAssets.BIOSPECIMENS)));
    schemaV1.setFunding(studyAssets.findAssetList(study.getProperties(), StudyAssets.FUNDING));
    // The deprecated assets object still round-trips every promoted list alongside whatever
    // unpromoted keys remain, so a client editing this payload does not lose them.
    schemaV1.setAssets(StudyAssetIdentifiers.strip(assets));
    schemaV1.setData(findMapPropValue(study.getProperties(), data));
    schemaV1.setExternalIdentifier(findStringPropValue(study.getProperties(), externalIdentifier));
    schemaV1.setExternalIdentifierType(
        findStringPropValue(study.getProperties(), externalIdentifierType));

    return schemaV1;
  }

  @Nullable
  /**
   * One promoted list out of an assets object that {@link StudyAssets#assemble} built. It equals
   * {@link StudyAssets#findAssetList}: assemble puts every non-empty promoted list under its exact
   * name, and a missing or non-list value reads as no entries.
   */
  @SuppressWarnings("unchecked")
  private static List<Object> assetList(Map<String, Object> assets, String key) {
    return assets.get(key) instanceof List<?> entries ? (List<Object>) entries : List.of();
  }

  private List<String> findListStringPropValue(Set<StudyProperty> props, String key) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(key))
          .map(StudyProperty::getValue)
          .map(p -> GsonUtil.getInstance().fromJson(p.toString(), JsonElement.class))
          .map(JsonElement::getAsJsonArray)
          .map(JsonArray::asList)
          .flatMap(List::stream)
          .map(JsonElement::getAsString)
          .toList();
    }
    return null;
  }

  @Nullable
  private List<AlternativeDataSharingPlanReason> findListADSPRPropValue(Set<StudyProperty> props) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(alternativeDataSharingPlanReasons))
          .map(StudyProperty::getValue)
          .map(p -> GsonUtil.getInstance().fromJson(p.toString(), JsonElement.class))
          .map(JsonElement::getAsJsonArray)
          .map(JsonArray::asList)
          .flatMap(List::stream)
          .map(JsonElement::getAsString)
          .map(AlternativeDataSharingPlanReason::fromValue)
          .toList();
    }
    return null;
  }

  @Nullable
  private List<NihICsSupportingStudy> findListNICSSPropValue(Set<StudyProperty> props) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(nihICsSupportingStudy))
          .map(StudyProperty::getValue)
          .map(p -> GsonUtil.getInstance().fromJson(p.toString(), JsonElement.class))
          .map(JsonElement::getAsJsonArray)
          .map(JsonArray::asList)
          .flatMap(List::stream)
          .map(JsonElement::getAsString)
          .map(NihICsSupportingStudy::fromValue)
          .toList();
    }
    return null;
  }

  @Nullable
  private String findStringPropValue(Set<StudyProperty> props, String propName) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(propName))
          .map(StudyProperty::getValue)
          .map(Object::toString)
          .findFirst()
          .orElse(null);
    }
    return null;
  }

  @Nullable
  private Boolean findBooleanPropValue(Set<StudyProperty> props, String propName) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(propName))
          .map(StudyProperty::getValue)
          .map(Object::toString)
          .map(Boolean::valueOf)
          .findFirst()
          .orElse(null);
    }
    return null;
  }

  private Integer findIntegerPropValue(Set<StudyProperty> props, String propName) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(propName))
          .map(StudyProperty::getValue)
          .map(Object::toString)
          .map(Integer::valueOf)
          .findFirst()
          .orElse(null);
    }
    return null;
  }

  @Nullable
  private java.util.Map<String, Object> findMapPropValue(
      Set<StudyProperty> props, String propName) {
    if (Objects.nonNull(props) && !props.isEmpty()) {
      return props.stream()
          .filter(p -> p.getKey().equalsIgnoreCase(propName))
          .map(StudyProperty::getValue)
          .map(
              p ->
                  (java.util.Map<String, Object>)
                      GsonUtil.getInstance()
                          .fromJson(
                              p.toString(),
                              new com.google.gson.reflect.TypeToken<
                                  java.util.Map<String, Object>>() {}.getType()))
          .findFirst()
          .orElse(null);
    }
    return null;
  }
}
