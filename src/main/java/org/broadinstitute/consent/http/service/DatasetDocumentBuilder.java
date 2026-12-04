package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.models.StudyPatch.EXTERNAL_IDENTIFIER;
import static org.broadinstitute.consent.http.models.StudyPatch.EXTERNAL_IDENTIFIER_TYPE;
import static org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder.data;

import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyAssetIdentifiers;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.elastic_search.DacTerm;
import org.broadinstitute.consent.http.models.elastic_search.InstitutionTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.models.elastic_search.UserTerm;
import org.jdbi.v3.core.Jdbi;

/** Builds the search document of a dataset from the database. */
public class DatasetDocumentBuilder {

  private final UserDAO userDAO;
  private final InstitutionDAO institutionDAO;
  private final StudyAssets studyAssets = new StudyAssets();
  private final AssetDataUse assetDataUse;

  public DatasetDocumentBuilder(Jdbi jdbi, AssetDataUse assetDataUse) {
    this.userDAO = jdbi.onDemand(UserDAO.class);
    this.institutionDAO = jdbi.onDemand(InstitutionDAO.class);
    this.assetDataUse = assetDataUse;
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
        .ifPresent(
            prop -> {
              JsonArray jsonArray = (JsonArray) prop.getValue();
              List<String> dataCustodianEmail = new ArrayList<>();
              jsonArray.forEach(email -> dataCustodianEmail.add(email.getAsString()));
              term.setDataCustodianEmail(dataCustodianEmail);
            });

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
        .ifPresent(
            prop -> term.setData(ElasticSearchService.buildMapFromPropertyValue(prop.getValue())));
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
}
