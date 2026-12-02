package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.List;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyAssetIdentifiers;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.User;

public class StudyAssetService {

  private final DatasetService datasetService;
  private final AssetDataUse assetDataUse;
  private final StudyAssets studyAssets = new StudyAssets();

  @Inject
  public StudyAssetService(DatasetService datasetService, AssetDataUse assetDataUse) {
    this.datasetService = datasetService;
    this.assetDataUse = assetDataUse;
  }

  /**
   * Enforces the same read access StudyResource applies to the study itself: a study that is not
   * publicly visible is readable only by its creator, custodians, and admins. The shared gate reads
   * the study's own details, which carries the properties the asset lists live in.
   */
  private Study requireStudy(Integer studyId, User user) {
    return datasetService.requireReadableStudy(studyId, user);
  }

  /**
   * Returns the registration assets of one type recorded for the study, in the shape the index
   * holds: each model, workspace and biospecimen has its identifier, and each model and workspace
   * that has a data use has its data use summary.
   */
  public List<Object> getAssetsByType(Integer studyId, User user, String key) {
    return StudyAssetIdentifiers.decorate(
        key,
        assetDataUse.withSummaries(
            key, studyAssets.findAssetList(requireStudy(studyId, user).getProperties(), key)));
  }
}
