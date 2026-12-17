package org.broadinstitute.consent.http.service.dao;

import static org.broadinstitute.consent.http.models.StudyPatch.DATA_CUSTODIAN_EMAIL;
import static org.broadinstitute.consent.http.models.StudyPatch.STUDY_TYPE;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.apache.commons.lang3.StringUtils;
import org.broadinstitute.consent.http.db.AssetCatalogDAO;
import org.broadinstitute.consent.http.db.DatasetAuthorizationReaderDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.FileStorageObjectDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.StudyAssetRecordDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.enumeration.AuditActions;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.AssetCatalogEntry;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetAudit;
import org.broadinstitute.consent.http.models.DatasetPatch;
import org.broadinstitute.consent.http.models.DatasetProperty;
import org.broadinstitute.consent.http.models.Dictionary;
import org.broadinstitute.consent.http.models.FileStorageObject;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyPatch;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.dataset_registration_v1.builder.DatasetRegistrationSchemaV1Builder;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;
import org.jdbi.v3.core.statement.Update;

public class DatasetServiceDAO implements ConsentLogger {

  static final String SYNC_LOCK_TIMEOUT = "5s";
  private static final Set<String> LOCK_FAILURES = Set.of("55P03", "40P01");

  private final Jdbi jdbi;
  private final DatasetAuthorizationReaderDAO datasetAuthorizationReaderDAO;
  private final DatasetDAO datasetDAO;
  private final StudyDAO studyDAO;
  private final StudyAssetRecordSync assetRecordSync = new StudyAssetRecordSync();
  private final boolean searchRowWrites;

  public DatasetServiceDAO(Jdbi jdbi) {
    this(jdbi, false);
  }

  public DatasetServiceDAO(Jdbi jdbi, boolean searchRowWrites) {
    this.jdbi = jdbi;
    this.searchRowWrites = searchRowWrites;
    this.datasetAuthorizationReaderDAO = jdbi.onDemand(DatasetAuthorizationReaderDAO.class);
    this.datasetDAO = jdbi.onDemand(DatasetDAO.class);
    this.studyDAO = jdbi.onDemand(StudyDAO.class);
  }

  /**
   * A study locked by another write, or one whose datasets or their DACs another write changed,
   * fails with a 409 instead of stalling the caller.
   */
  public void syncStudyAssets(Integer studyId) {
    try {
      jdbi.useTransaction(
          handle -> {
            handle.execute("SET LOCAL lock_timeout = '%s'".formatted(SYNC_LOCK_TIMEOUT));
            List<Integer> datasetIds = lockStudyForWrite(handle, studyId);
            assetRecordSync.syncStudy(handle, studyId);
            refreshSearchRows(handle, datasetIds);
          });
    } catch (JdbiException e) {
      if (isLockFailure(e)) {
        throw new ConsentConflictException(
            "Study %d is held or changed by another write; retry it".formatted(studyId));
      }
      throw e;
    }
  }

  static boolean isLockFailure(Throwable e) {
    for (Throwable cause = e; cause != null; cause = cause.getCause()) {
      if (cause instanceof SQLException sql
          && sql.getSQLState() != null
          && LOCK_FAILURES.contains(sql.getSQLState())) {
        return true;
      }
    }
    return false;
  }

  public void deleteDataset(Dataset dataset, Integer userId) {
    jdbi.useTransaction(
        handle -> {
          removeCatalogEntries(handle, List.of(dataset.getDatasetId()));
          executeDeleteDataset(dataset, userId);
        });
    new StudySearchTextCleanup().run(jdbi, searchRowWrites);
  }

  private void executeDeleteDataset(Dataset dataset, Integer userId) {
    // Some legacy dataset names can be null
    String dsAuditName =
        Objects.nonNull(dataset.getName()) ? dataset.getName() : dataset.getDatasetIdentifier();
    addAuditRecord(dataset.getDatasetId(), dsAuditName, userId, AuditActions.DELETE);
    datasetAuthorizationReaderDAO.deleteByDatasetId(dataset.getDatasetId());
    datasetDAO.deleteDatasetPropertiesByDatasetId(dataset.getDatasetId());
    datasetDAO.deleteDatasetById(dataset.getDatasetId());
  }

  /**
   * Stamps the datasets' catalog entries before their deletes null the references, creating any
   * entry that an old pod left out. The caller deletes the datasets in the same transaction.
   */
  private void removeCatalogEntries(Handle handle, List<Integer> datasetIds) {
    AssetCatalogDAO catalogDAO = handle.attach(AssetCatalogDAO.class);
    logCatalogCollisions(handle, catalogDAO.ensureDatasetEntries(datasetIds));
    catalogDAO.markRemovedByDatasets(datasetIds);
    catalogDAO.advanceAliasSequencePast(datasetIds);
  }

  /** Logs once the transaction commits, so a write that rolls back raises no alert. */
  private void logCatalogCollisions(Handle handle, List<AssetCatalogEntry> collisions) {
    if (collisions.isEmpty()) {
      return;
    }
    Runnable log =
        () ->
            collisions.forEach(
                c ->
                    logException(
                        new IllegalStateException(
                            "The dataset with alias %d has no catalog entry: catalog entry %d holds the alias"
                                .formatted(c.assetNumber(), c.catalogId()))));
    if (handle.isInTransaction()) {
      handle.afterCommit(log);
    } else {
      log.run();
    }
  }

  /**
   * Deletes a study and the given datasets, which the caller loads and checks for deletability. A
   * study does not carry its datasets, so they are passed alongside it.
   */
  public void deleteStudy(Study study, List<Dataset> datasets, User user) {
    jdbi.useTransaction(
        handle -> {
          // A registration update locks the study row first, so it commits before this reads the
          // study's asset rows, and the models it adds are stamped too.
          handle.attach(StudyAssetRecordDAO.class).lockStudy(study.getStudyId());
          if (!datasets.isEmpty()) {
            removeCatalogEntries(handle, datasets.stream().map(Dataset::getDatasetId).toList());
          }
          datasets.forEach(
              d -> {
                try {
                  executeDeleteDataset(d, user.getUserId());
                } catch (Exception e) {
                  throw new DatasetDeletionException(e);
                }
              });
          AssetCatalogDAO catalogDAO = handle.attach(AssetCatalogDAO.class);
          catalogDAO.ensureStudyEntries(study.getStudyId());
          catalogDAO.markRemovedByStudy(study.getStudyId());
          studyDAO.deleteStudyByStudyId(study.getStudyId());
        });
    new StudySearchTextCleanup().run(jdbi, searchRowWrites);
  }

  /**
   * Inserts a set of datasets, optionally under a study.
   *
   * @param study If provided, creates a study and links all datasets to it; if null, no study is
   *     created.
   * @param datasets The datasets to create.
   * @return The IDs of the datasets created.
   * @throws SQLException if DB transaction fails.
   */
  public List<Integer> insertDatasetRegistration(StudyInsert study, List<DatasetInsert> datasets)
      throws SQLException {
    final List<Integer> createdDatasets = new ArrayList<>();

    jdbi.useTransaction(
        handle -> {
          if (searchRowWrites) {
            DatasetPublication.lockDacs(
                handle, datasets.stream().map(DatasetInsert::dacId).toList());
          }
          Integer studyId = null;
          if (Objects.nonNull(study)) {
            studyId = executeInsertStudy(handle, study);
            assetRecordSync.syncRegistration(handle, studyId, study.props());
          }

          for (DatasetInsert insert : datasets) {
            Integer datasetId =
                executeInsertDatasetWithFiles(
                    handle,
                    insert.name(),
                    insert.dacId(),
                    studyId,
                    insert.dataUse(),
                    insert.userId(),
                    insert.props(),
                    insert.files());

            createdDatasets.add(datasetId);
          }
          if (searchRowWrites && !datasets.isEmpty()) {
            DatasetPublication.publish(handle, datasets.getFirst().userId(), createdDatasets);
          }
        });
    return createdDatasets;
  }

  public Integer executeInsertDatasetWithFiles(
      Handle handle,
      String name,
      Integer dacId,
      Integer studyId,
      DataUse dataUse,
      Integer userId,
      List<DatasetProperty> properties,
      List<FileStorageObject> uploadedFiles) {
    // insert dataset
    Integer datasetId = datasetDAO.insertDataset(name, userId, null, dataUse.toString(), dacId);

    addAuditRecord(datasetId, name, userId, AuditActions.CREATE);

    if (Objects.nonNull(studyId)) {
      datasetDAO.updateStudyId(datasetId, studyId);
    }

    // An alias that another entry holds is logged as a collision, never failing the registration.
    logCatalogCollisions(
        handle, handle.attach(AssetCatalogDAO.class).ensureDatasetEntries(List.of(datasetId)));

    // insert properties
    executeSynchronizeDatasetProperties(handle, datasetId, properties, false);

    // files
    executeInsertFiles(handle, uploadedFiles, userId, datasetId.toString());

    return datasetId;
  }

  /**
   * Updates the dataset index date and adds an audit record. With the search row writes on, it
   * writes nothing, since the admin removal already ran {@link #removeFromLibrary}.
   *
   * @param datasetId The ID of the dataset to update.
   * @param userId The ID of the user performing the update.
   * @param indexed True to set the index date to now, or false to un-index the dataset.
   */
  public void updateDatasetIndex(Integer datasetId, Integer userId, boolean indexed) {
    if (searchRowWrites) {
      return;
    }
    jdbi.useTransaction(
        _ -> {
          Dataset dataset = datasetDAO.findDatasetById(datasetId);
          AuditActions action = indexed ? AuditActions.INDEXED : AuditActions.DEINDEXED;
          String dsAuditName =
              dataset.getName() == null ? dataset.getDatasetIdentifier() : dataset.getName();
          datasetDAO.updateDatasetIndexedDate(dataset.getDatasetId(), indexed);
          addAuditRecord(dataset.getDatasetId(), dsAuditName, userId, action);
        });
  }

  /**
   * With the search row writes on, publishes the dataset and builds its search row again, in one
   * transaction. It does nothing while the writes are off.
   *
   * @throws NotFoundException for a dataset that does not exist, with the writes on
   */
  public void publishInLibrary(Integer datasetId, Integer userId) {
    if (searchRowWrites) {
      List<Integer> published =
          jdbi.inTransaction(
              handle -> {
                List<Integer> datasetIds = List.of(datasetId);
                DatasetPublication.lockForWrite(handle, datasetIds);
                return DatasetPublication.publish(handle, userId, datasetIds);
              });
      if (published.isEmpty()) {
        throw new NotFoundException("Dataset not found: " + datasetId);
      }
    }
  }

  /**
   * With the search row writes on, removes the dataset from the library and deletes its search row,
   * in one transaction. It does nothing while the writes are off, or for a dataset that does not
   * exist.
   */
  public void removeFromLibrary(Integer datasetId, Integer userId) {
    if (searchRowWrites) {
      jdbi.useTransaction(
          handle -> {
            List<Integer> datasetIds = List.of(datasetId);
            DatasetPublication.lockForWrite(handle, datasetIds);
            DatasetPublication.remove(handle, userId, datasetIds);
          });
      new StudySearchTextCleanup().run(jdbi, searchRowWrites);
    }
  }

  /**
   * Rejects a PI institution id that names no institution.
   *
   * <p>Both write paths reach the column through here, so the rule has one definition. Without it
   * the id fell through to fk_study_pi_institution: a registration then failed its whole
   * transaction, where before the column existed the same id was accepted as a text property, and a
   * PATCH surfaced the constraint violation as a 500 rather than telling the caller the id was
   * wrong.
   */
  private void requireExistingInstitution(Handle handle, Integer piInstitutionId) {
    if (piInstitutionId == null) {
      return;
    }
    if (handle.attach(InstitutionDAO.class).findInstitutionById(piInstitutionId) == null) {
      throw new BadRequestException("PI institution %d does not exist".formatted(piInstitutionId));
    }
  }

  private Integer executeInsertStudy(Handle handle, StudyInsert insert) {
    StudyDAO studyDAOLocal = handle.attach(StudyDAO.class);
    requireExistingInstitution(handle, insert.piInstitutionId);
    UUID uuid = insert.uuid;
    Integer studyId =
        studyDAOLocal.insertStudy(
            insert.name,
            insert.description,
            insert.piName,
            insert.piEmail,
            insert.dataTypes,
            insert.publicVisibility,
            insert.userId,
            uuid);
    if (insert.piInstitutionId != null) {
      studyDAOLocal.updateStudyPiInstitutionId(studyId, insert.piInstitutionId);
    }

    for (StudyProperty prop : insert.props) {
      studyDAOLocal.insertStudyProperty(
          studyId, prop.getKey(), prop.getType().toString(), prop.getValue().toString());
    }

    executeInsertFiles(handle, insert.files, insert.userId, uuid.toString());

    return studyId;
  }

  /**
   * Updates a study, updates its existing datasets, and inserts its new ones in one transaction.
   *
   * @return The updated study, and the ids of the datasets the update inserted. A study lists only
   *     its dataset ids, so the inserted ids are the only way to tell new datasets from old ones
   *     without a second read racing concurrent writes.
   */
  public StudyUpdateResult updateStudy(
      StudyUpdate studyUpdate,
      List<DatasetUpdate> datasetUpdates,
      List<DatasetServiceDAO.DatasetInsert> datasetInserts) {
    List<Integer> insertedDatasetIds = new ArrayList<>();
    return jdbi.inTransaction(
        handle -> {
          List<Integer> existingDatasetIds =
              searchRowWrites
                  ? DatasetPublication.lockForStudyWrite(
                      handle,
                      studyUpdate.studyId(),
                      Stream.concat(
                              datasetUpdates.stream().map(DatasetUpdate::dacId),
                              datasetInserts.stream().map(DatasetInsert::dacId))
                          .toList())
                  : List.of();
          executeUpdateStudyReplaceProps(handle, studyUpdate);
          // After the study row update, whose lock serializes concurrent edits of one study.
          assetRecordSync.syncRegistration(handle, studyUpdate.studyId(), studyUpdate.props());
          for (DatasetUpdate datasetUpdate : datasetUpdates) {
            if (searchRowWrites && !existingDatasetIds.contains(datasetUpdate.datasetId)) {
              throw new ConsentConflictException("A dataset left the study during the update");
            }
            if (!Objects.equals(
                datasetDAO.lockDatasetDacId(datasetUpdate.datasetId), datasetUpdate.dacId)) {
              throw new ConsentConflictException("Dataset DAC changed during the update");
            }
            executeUpdateDatasetWithFiles(
                handle,
                datasetUpdate.datasetId,
                datasetUpdate.name,
                studyUpdate.userId,
                datasetUpdate.dacId,
                datasetUpdate.props,
                datasetUpdate.files,
                false);
          }
          for (DatasetServiceDAO.DatasetInsert insert : datasetInserts) {
            Integer insertedId =
                executeInsertDatasetWithFiles(
                    handle,
                    insert.name,
                    insert.dacId,
                    studyUpdate.studyId,
                    insert.dataUse,
                    studyUpdate.userId,
                    insert.props,
                    insert.files);
            insertedDatasetIds.add(insertedId);
          }
          if (searchRowWrites) {
            DatasetPublication.refresh(handle, existingDatasetIds);
            DatasetPublication.publish(handle, studyUpdate.userId(), insertedDatasetIds);
          }
          // Read before commit, so a failed read cannot look like a failed write to the caller.
          return new StudyUpdateResult(
              handle.attach(StudyDAO.class).findStudyById(studyUpdate.studyId),
              List.copyOf(insertedDatasetIds));
        });
  }

  private void executeUpdateStudyReplaceProps(Handle handle, StudyUpdate update) {
    executeUpdateStudy(handle, update, true);
  }

  private void executeUpdateStudyKeepProps(Handle handle, StudyUpdate update) {
    executeUpdateStudy(handle, update, false);
  }

  private void executeUpdateStudy(Handle handle, StudyUpdate update, boolean replaceProps) {
    StudyDAO studyDAOLocal = handle.attach(StudyDAO.class);
    Study study = studyDAOLocal.findStudyById(update.studyId);
    if (study == null) {
      throw new NotFoundException("Study with ID " + update.studyId + " does not exist.");
    }
    // A null piDetails means the caller carries no PI detail values, so keep the stored ones.
    StudyPiDetails piDetails =
        update.piDetails != null
            ? update.piDetails.resolveAgainst(study)
            : StudyPiDetails.of(study);
    requireExistingInstitution(handle, piDetails.piInstitutionId());
    studyDAOLocal.updateStudy(
        update.studyId,
        update.name,
        update.description,
        update.piName,
        update.piEmail,
        piDetails.piInstitutionId(),
        piDetails.piOrcid(),
        piDetails.piLinkedinUrl(),
        piDetails.piWebsiteUrl(),
        update.dataTypes,
        update.publicVisibility,
        update.userId);

    if (replaceProps) {
      studyDAOLocal.deleteStudyPropertiesByStudyId(update.studyId);
      update.props.forEach(
          p ->
              studyDAOLocal.insertStudyProperty(
                  update.studyId, p.getKey(), p.getType().toString(), p.getValue().toString()));
    } else {
      update.props.forEach(
          p ->
              studyDAOLocal.replaceStudyProperty(
                  update.studyId, p.getKey(), p.getType().toString(), p.getValue().toString()));
    }
    executeInsertFiles(handle, update.files, update.userId, study.getUuid().toString());
  }

  private void executeInsertFiles(
      Handle handle, List<FileStorageObject> files, Integer userId, String entityId) {
    FileStorageObjectDAO fileStorageObjectDAO = handle.attach(FileStorageObjectDAO.class);
    for (FileStorageObject file : files) {
      fileStorageObjectDAO.insertNewFile(
          file.getFileName(),
          file.getCategory().getValue(),
          file.getBlobId().toGsUtilUri(),
          file.getMediaType(),
          entityId,
          userId);
    }
  }

  public void updateDataset(DatasetUpdate updates) {
    jdbi.useTransaction(
        handle -> {
          List<Integer> datasetIds = List.of(updates.datasetId());
          lockForSearchRows(handle, datasetIds);
          Integer currentDacId = datasetDAO.lockDatasetDacId(updates.datasetId());
          if (!Objects.equals(currentDacId, updates.dacId())) {
            throw new ConsentConflictException("Dataset DAC changed during the update");
          }
          executeUpdateDatasetWithFiles(
              handle,
              updates.datasetId(),
              updates.name(),
              updates.userId(),
              updates.dacId(),
              updates.props(),
              updates.files(),
              true);
          refreshSearchRows(handle, datasetIds);
        });
  }

  public void executeUpdateDatasetWithFiles(
      Handle handle,
      Integer datasetId,
      String datasetName,
      Integer userId,
      Integer dacId,
      List<DatasetProperty> properties,
      List<FileStorageObject> uploadedFiles,
      boolean executeDeletes) {

    // Don't update the name if it isn't provided
    Dataset dataset = datasetDAO.findDatasetsByIdList(List.of(datasetId)).getFirst();
    String updateName = StringUtils.isBlank(datasetName) ? dataset.getName() : datasetName;
    addAuditRecord(datasetId, updateName, userId, AuditActions.UPDATE);
    // update dataset
    datasetDAO.updateDatasetByDatasetId(datasetId, updateName, userId, dacId);

    // insert properties
    executeSynchronizeDatasetProperties(handle, datasetId, properties, executeDeletes);

    // files
    executeInsertFiles(handle, uploadedFiles, userId, datasetId.toString());
  }

  public void patchDataset(Integer datasetId, User user, DatasetPatch patch) {
    jdbi.useTransaction(
        handle -> {
          List<Integer> datasetIds = List.of(datasetId);
          lockForSearchRows(handle, datasetIds);
          executePatchDataset(
              handle, datasetId, patch.name(), user.getUserId(), patch.properties());
          refreshSearchRows(handle, datasetIds);
        });
  }

  public void executePatchDataset(
      Handle handle,
      Integer datasetId,
      String datasetName,
      Integer userId,
      List<DatasetProperty> properties) {
    // update dataset
    if (datasetName == null || datasetName.isBlank()) {
      logWarn(
          "Attempt to update dataset name with null or blank value: dataset id: %s; user id: %s"
              .formatted(datasetId, userId));
      Dataset dataset = datasetDAO.findDatasetsByIdList(List.of(datasetId)).getFirst();
      addAuditRecord(datasetId, dataset.getDatasetName(), userId, AuditActions.UPDATE);
      datasetDAO.updateDatasetUpdateUser(datasetId, userId);
    } else {
      addAuditRecord(datasetId, datasetName, userId, AuditActions.UPDATE);
      datasetDAO.updateDatasetNameWithUpdateUser(datasetId, datasetName, userId);
    }
    // insert properties
    executeSynchronizeDatasetProperties(handle, datasetId, properties, false);
  }

  public Study patchStudy(Study study, User user, StudyPatch patch) {
    jdbi.useTransaction(
        handle -> {
          List<Integer> datasetIds = lockStudyForWrite(handle, study.getStudyId());
          // Fields the patch leaves out are written back, so take them as stored, not as read
          // before the transaction.
          Study current = handle.attach(StudyDAO.class).findStudyById(study.getStudyId());
          if (current == null) {
            throw new NotFoundException("Study not found");
          }
          // Convert the patch to a StudyUpdate for reuse of existing methods
          StudyUpdate studyUpdate = convertToStudyUpdate(current, user, patch);
          executeUpdateStudyKeepProps(handle, studyUpdate);
          // Blank string signals intent to remove the property
          deleteBlankPatchedStudyProps(handle, study.getStudyId(), patch);
          retireLegacyPiInstitutionProp(handle, study.getStudyId(), patch);
          refreshSearchRows(handle, datasetIds);
        });
    return studyDAO.findStudyById(study.getStudyId());
  }

  /**
   * Writes the data custodian emails of a study in one transaction, with the refresh of its
   * datasets' search rows while those writes are on.
   *
   * @return the ids of the study's datasets, read under the study lock
   */
  public Set<Integer> updateStudyCustodians(Integer studyId, String custodians) {
    return jdbi.inTransaction(
        handle -> {
          List<Integer> datasetIds = lockStudyForWrite(handle, studyId);
          StudyDAO studyDAOLocal = handle.attach(StudyDAO.class);
          Study study = studyDAOLocal.findStudyById(studyId);
          if (study == null) {
            throw new NotFoundException("Study not found");
          }
          studyDAOLocal.replaceStudyProperty(
              studyId, DATA_CUSTODIAN_EMAIL, PropertyType.Json.toString(), custodians);
          refreshSearchRows(handle, datasetIds);
          return study.getDatasetIds();
        });
  }

  /**
   * Drops the legacy numeric `piInstitution` study property once a patch has set the column.
   *
   * <p>study.pi_institution_id is authoritative, but registration also recorded the institution as
   * a study property, and the backfill copied that into the column rather than removing it. Left in
   * place after a patch, the property is a second, stale answer: raw study reads report it beside
   * the new value, and SchemaFromStudy falls back to it whenever the column is null - so a patch
   * that deliberately cleared the institution would see the old one resurface in the next
   * registration payload.
   */
  private void retireLegacyPiInstitutionProp(Handle handle, Integer studyId, StudyPatch patch) {
    if (patch.patchesPiInstitutionId()) {
      handle
          .attach(StudyDAO.class)
          .deleteStudyPropertyByKey(studyId, DatasetRegistrationSchemaV1Builder.piInstitution);
    }
  }

  private void deleteBlankPatchedStudyProps(Handle handle, Integer studyId, StudyPatch patch) {
    StudyDAO studyDAOLocal = handle.attach(StudyDAO.class);
    patch
        .stringPatchProps()
        .forEach(
            (key, value) -> {
              if (value != null && value.isBlank()) {
                studyDAOLocal.deleteStudyPropertyByKey(studyId, key);
              }
            });
  }

  /**
   * Applies the patch's absent=no-op / explicit-null=clear / value=set convention to the PI detail
   * columns. See {@link StudyPatch#resolvePiInstitutionId(Integer)}.
   */
  private StudyPiDetails resolvePiDetails(Study study, StudyPatch patch) {
    StudyPiDetails existing = StudyPiDetails.of(study);
    return new StudyPiDetails(
        patch.resolvePiInstitutionId(existing.piInstitutionId()),
        patch.resolvePiOrcid(existing.piOrcid()),
        patch.resolvePiLinkedinUrl(existing.piLinkedinUrl()),
        patch.resolvePiWebsiteUrl(existing.piWebsiteUrl()));
  }

  // Helper method to convert StudyPatch to StudyUpdate
  private static StudyProperty patchProperty(String key, String value) {
    if (!StudyPatch.DATE_KEYS.contains(key)) {
      return new StudyProperty(key, value, PropertyType.String);
    }
    try {
      return new StudyProperty(key, StudyPatch.normalizeDate(value), PropertyType.Date);
    } catch (IllegalArgumentException _) {
      throw new BadRequestException("Could not parse %s as a date".formatted(key));
    }
  }

  private StudyUpdate convertToStudyUpdate(Study study, User user, StudyPatch patch) {
    StudyUpdate studyUpdate =
        new StudyUpdate(
            patch.name() != null ? patch.name() : study.getName(),
            study.getStudyId(),
            patch.description() != null ? patch.description() : study.getDescription(),
            patch.dataTypes() != null ? patch.dataTypes() : study.getDataTypes(),
            patch.piName() != null ? patch.piName() : study.getPiName(),
            patch.piEmail() != null ? patch.piEmail() : study.getPiEmail(),
            resolvePiDetails(study, patch),
            patch.publicVisibility() != null
                ? patch.publicVisibility()
                : study.getPublicVisibility(),
            user.getUserId(),
            new ArrayList<>(),
            new ArrayList<>());
    if (patch.studyType() != null) {
      studyUpdate.props.add(new StudyProperty(STUDY_TYPE, patch.studyType(), PropertyType.String));
    }
    if (patch.dataCustodianEmail() != null) {
      studyUpdate.props.add(
          new StudyProperty(
              DATA_CUSTODIAN_EMAIL,
              GsonUtil.getInstance().toJson(patch.dataCustodianEmail()),
              PropertyType.Json));
    }
    patch
        .stringPatchProps()
        .forEach(
            (key, value) -> {
              if (value != null && !value.isBlank()) {
                studyUpdate.props.add(patchProperty(key, value));
              }
            });
    return studyUpdate;
  }

  private void addAuditRecord(Integer datasetId, String name, Integer userId, AuditActions action) {
    DatasetAudit audit =
        new DatasetAudit(datasetId, null, name, userId, action.getValue().toUpperCase());
    datasetDAO.insertDatasetAudit(audit);
  }

  // Helper methods to generate Dictionary inserts
  private void executeSynchronizeDatasetProperties(
      Handle handle, Integer datasetId, List<DatasetProperty> properties, boolean executeDeletes) {
    List<Update> updates = new ArrayList<>(generateDictionaryInserts(handle, properties));
    // We need to know existing properties for all property operations
    Set<DatasetProperty> existingProps = datasetDAO.findDatasetPropertiesByDatasetId(datasetId);

    // 1. Generate inserts for missing dictionary terms
    // 2. Generate inserts for new dataset properties
    updates.addAll(generatePropertyInserts(handle, datasetId, properties, existingProps));

    // 3. Generate updates for existing dataset properties
    updates.addAll(generatePropertyUpdates(handle, datasetId, properties, existingProps));

    // 4. Generate deletes for outdated dataset properties
    if (executeDeletes) {
      updates.addAll(generatePropertyDeletes(handle, properties, existingProps));
    }

    updates.forEach(Update::execute);
  }

  private List<Update> generateDictionaryInserts(Handle handle, List<DatasetProperty> properties) {
    List<Dictionary> dictionaryTerms = datasetDAO.getDictionaryTerms();
    HashSet<String> keyValues =
        new HashSet<>(dictionaryTerms.stream().map(Dictionary::getKey).toList());
    List<Update> updates = new ArrayList<>();
    properties.forEach(
        prop -> {
          if (!keyValues.contains(prop.getPropertyName())) {
            updates.add(createDictionaryInsert(handle, prop.getPropertyName()));
          }
        });
    return updates;
  }

  private Update createDictionaryInsert(Handle handle, String key) {
    final String sql =
        """
            INSERT INTO dictionary (key, required)
            VALUES (:key, FALSE)
            ON CONFLICT DO NOTHING
        """;
    Update insert = handle.createUpdate(sql);
    insert.bind("key", key);
    return insert;
  }

  private List<Update> generatePropertyInserts(
      Handle handle,
      Integer datasetId,
      List<DatasetProperty> properties,
      Set<DatasetProperty> existingProps) {
    List<Update> updates = new ArrayList<>();
    HashSet<String> existingPropNames =
        new HashSet<>(existingProps.stream().map(DatasetProperty::getPropertyName).toList());
    // Generate new inserts for props we don't know about yet
    properties.forEach(
        prop -> {
          if (!existingPropNames.contains(prop.getPropertyName())) {
            prop.setDatasetId(datasetId);
            updates.add(createPropertyInsert(handle, prop));
          }
        });
    return updates;
  }

  private Update createPropertyInsert(Handle handle, DatasetProperty property) {
    final String sql =
        """
            INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value, property_type, create_date )
            SELECT :datasetId,
                    (SELECT DISTINCT key_id FROM dictionary WHERE LOWER(key) = LOWER(:propertyName) ORDER BY key_id LIMIT 1),
                    :schemaProperty, :propertyStringValue, :propertyTypeValue, NOW()
        """;
    Update insert = handle.createUpdate(sql);
    insert.bind("datasetId", property.getDatasetId());
    insert.bind("propertyKey", property.getPropertyKey());
    insert.bind("propertyName", property.getPropertyName());
    insert.bind("schemaProperty", property.getSchemaProperty());
    insert.bind("propertyStringValue", property.getPropertyValueAsString());
    insert.bind("propertyTypeValue", property.getPropertyTypeAsString());
    return insert;
  }

  private List<Update> generatePropertyUpdates(
      Handle handle,
      Integer datasetId,
      List<DatasetProperty> properties,
      Set<DatasetProperty> existingProps) {
    List<Update> updates = new ArrayList<>();
    // Generate value updates for props that exist
    properties.forEach(
        prop -> {
          List<DatasetProperty> matchingProps =
              existingProps.stream()
                  .filter(ep -> ep.getPropertyName().equals(prop.getPropertyName()))
                  .toList();
          if (matchingProps.size() > 1) {
            logWarn(
                String.format(
                    "Multiple properties exist for the same name [%s] for dataset id [%s]",
                    prop.getPropertyName(), datasetId));
          }
          matchingProps.forEach(
              existingProp ->
                  updates.add(
                      createPropertyUpdate(
                          handle,
                          datasetId,
                          prop.getPropertyValueAsString(),
                          existingProp.getPropertyKey(),
                          existingProp.getPropertyId())));
        });
    return updates;
  }

  private Update createPropertyUpdate(
      Handle handle, Integer datasetId, String propValue, Integer propKey, Integer propId) {
    final String sql =
        """
            UPDATE dataset_property
            SET property_value = :propertyStringValue
            WHERE dataset_id = :datasetId
            AND property_key = :propertyKey
            AND property_id = :propertyId
        """;
    Update insert = handle.createUpdate(sql);
    insert.bind("datasetId", datasetId);
    insert.bind("propertyStringValue", propValue);
    insert.bind("propertyKey", propKey);
    insert.bind("propertyId", propId);
    return insert;
  }

  // Helper methods to generate DatasetProperty inserts

  private List<Update> generatePropertyDeletes(
      Handle handle, List<DatasetProperty> properties, Set<DatasetProperty> existingProps) {
    List<Update> updates = new ArrayList<>();
    HashSet<String> newPropNames =
        new HashSet<>(properties.stream().map(DatasetProperty::getPropertyName).toList());
    // Generate deletes for existing props that do not exist in the new props
    existingProps.forEach(
        existingProp -> {
          if (!newPropNames.contains(existingProp.getPropertyName())) {
            updates.add(createPropertyDelete(handle, existingProp));
          }
        });
    return updates;
  }

  private Update createPropertyDelete(Handle handle, DatasetProperty property) {
    final String sql =
        """
            DELETE FROM dataset_property
            WHERE dataset_id = :datasetId
            AND property_key = :propertyKey
            AND property_id = :propertyId
        """;
    Update insert = handle.createUpdate(sql);
    insert.bind("datasetId", property.getDatasetId());
    insert.bind("propertyKey", property.getPropertyKey());
    insert.bind("propertyId", property.getPropertyId());
    return insert;
  }

  /**
   * Runs the writes of a dataset's conversion to a study in one transaction. The on-demand DAOs
   * that {@code conversion} calls on this thread run on its handle, so a failed step rolls back all
   * of them. While the search row writes are on, it locks before the writes and refreshes the rows
   * of each dataset of the study after them.
   *
   * @param targetStudyId the study the conversion writes into, or null for a new one
   * @param newDacId the DAC the conversion gives the dataset, or null to keep its own
   * @param conversion the writes; returns the id of the study
   * @throws ConsentConflictException when the conversion wrote into a study it did not lock
   */
  public Integer convertDatasetToStudy(
      Integer datasetId, Integer targetStudyId, Integer newDacId, Supplier<Integer> conversion) {
    Integer studyId = convertInTransaction(datasetId, targetStudyId, newDacId, conversion);
    new StudySearchTextCleanup().run(jdbi, searchRowWrites);
    return studyId;
  }

  private Integer convertInTransaction(
      Integer datasetId, Integer targetStudyId, Integer newDacId, Supplier<Integer> conversion) {
    return jdbi.inTransaction(
        handle -> {
          List<Integer> lockedIds = List.of();
          if (searchRowWrites) {
            lockedIds =
                DatasetPublication.lockForStudyWrite(
                    handle,
                    targetStudyId,
                    List.of(datasetId),
                    Stream.ofNullable(newDacId).toList());
          } else {
            if (targetStudyId != null) {
              // The conversion rewrites the study's columns, so they are read under this lock.
              handle.attach(StudyAssetRecordDAO.class).lockStudy(targetStudyId);
            }
            if (handle
                .attach(DatasetSearchDocumentDAO.class)
                .lockDatasets(List.of(datasetId))
                .isEmpty()) {
              throw new NotFoundException("Dataset not found");
            }
          }
          Integer studyId = conversion.get();
          if (searchRowWrites) {
            List<Integer> studyDatasetIds =
                handle.attach(StudyDAO.class).findDatasetIdsByStudyId(studyId);
            // The target check guards the supplier's contract; the member check guards the race.
            if ((targetStudyId != null && !targetStudyId.equals(studyId))
                || !Set.copyOf(lockedIds).containsAll(studyDatasetIds)) {
              throw new ConsentConflictException("The study changed during the conversion");
            }
            DatasetPublication.refresh(handle, studyDatasetIds);
          }
          return studyId;
        });
  }

  public void updateDatasetDataUse(
      User user, Dataset dataset, DataUse dataUse, String translation) {
    jdbi.useTransaction(
        handle -> {
          List<Integer> datasetIds = List.of(dataset.getDatasetId());
          lockForSearchRows(handle, datasetIds);
          writeDatasetDataUse(user, dataset, dataUse, translation);
          refreshSearchRows(handle, datasetIds);
        });
  }

  /**
   * The approval of a dataset before an approval update, and the ids to send to Elasticsearch:
   * while the search row writes are on, only a dataset published at the commit. The send comes
   * after the commit, so a removal in between can still reach Elasticsearch, and that send stamps
   * {@code indexed_date} again, which publishes the PostgreSQL row again.
   */
  public record ApprovalUpdate(Boolean previous, List<Integer> indexIds) {}

  /**
   * Sets the DAC approval and refreshes the search row in one transaction. The prior approval is
   * read under the dataset lock, so two concurrent decisions apply one after the other.
   *
   * @throws NotFoundException when the dataset is gone or no longer belongs to {@code dacId}
   * @throws IllegalArgumentException when the dataset is already approved and this is no approval
   */
  public ApprovalUpdate updateDatasetApproval(
      Integer datasetId, Integer dacId, Boolean approval, Integer userId) {
    return jdbi.inTransaction(
        handle -> {
          List<Integer> datasetIds = List.of(datasetId);
          lockForSearchRows(handle, datasetIds);
          if (!Objects.equals(datasetDAO.lockDatasetDacId(datasetId), dacId)) {
            throw new NotFoundException("Dataset not found");
          }
          Boolean previous = datasetDAO.lockDatasetDacApproval(datasetId);
          if (Boolean.TRUE.equals(previous)) {
            if (!Boolean.TRUE.equals(approval)) {
              throw new IllegalArgumentException("Dataset is already approved");
            }
            return new ApprovalUpdate(previous, List.of());
          }
          datasetDAO.updateDatasetApproval(approval, userId, datasetId);
          List<Integer> indexIds =
              searchRowWrites ? DatasetPublication.refresh(handle, datasetIds) : datasetIds;
          return new ApprovalUpdate(previous, indexIds);
        });
  }

  /** The data use write alone, for a caller whose transaction holds the locks and writes rows. */
  public void writeDatasetDataUse(User user, Dataset dataset, DataUse dataUse, String translation) {
    datasetDAO.updateDatasetDataUse(
        dataset.getDatasetId(), dataUse.toString(), translation, user.getUserId());
    addAuditRecord(
        dataset.getDatasetId(), dataset.getDatasetName(), user.getUserId(), AuditActions.UPDATE);
  }

  private void lockForSearchRows(Handle handle, List<Integer> datasetIds) {
    if (searchRowWrites) {
      DatasetPublication.lockForWrite(handle, datasetIds);
    }
  }

  /**
   * Locks the study for a write to it, and while the search row writes are on, its DACs and
   * datasets as well.
   *
   * @return the ids of the datasets whose search rows the write refreshes
   */
  private List<Integer> lockStudyForWrite(Handle handle, Integer studyId) {
    if (searchRowWrites) {
      return DatasetPublication.lockForStudyWrite(handle, studyId, List.of());
    }
    handle.attach(StudyAssetRecordDAO.class).lockStudy(studyId);
    return List.of();
  }

  private void refreshSearchRows(Handle handle, List<Integer> datasetIds) {
    if (searchRowWrites) {
      DatasetPublication.refresh(handle, datasetIds);
    }
  }

  // Helper methods to generate DatasetProperty updates

  public record StudyInsert(
      String name,
      String description,
      List<String> dataTypes,
      String piName,
      String piEmail,
      Integer piInstitutionId,
      Boolean publicVisibility,
      Integer userId,
      List<StudyProperty> props,
      List<FileStorageObject> files,
      UUID uuid) {}

  /**
   * The PI detail columns, resolved against the stored study. A null {@code piDetails} on a {@link
   * StudyUpdate} means "leave the PI details as they are", for a caller that carries no PI detail
   * values at all.
   */
  public record StudyPiDetails(
      Integer piInstitutionId,
      String piOrcid,
      String piLinkedinUrl,
      String piWebsiteUrl,
      /**
       * Whether the profile links above are placeholders to be filled from the stored study. A
       * patch has already resolved its values against storage, so its links are written verbatim; a
       * registration edit carries no links at all, because they are PATCH-only.
       */
      boolean keepStoredLinks) {

    public StudyPiDetails(
        Integer piInstitutionId, String piOrcid, String piLinkedinUrl, String piWebsiteUrl) {
      this(piInstitutionId, piOrcid, piLinkedinUrl, piWebsiteUrl, false);
    }

    public static StudyPiDetails of(Study study) {
      return new StudyPiDetails(
          study.getPiInstitution() == null ? null : study.getPiInstitution().getId(),
          study.getPiOrcid(),
          study.getPiLinkedinUrl(),
          study.getPiWebsiteUrl());
    }

    /**
     * A registration edit: the institution comes from the payload, the profile links from the
     * stored study.
     *
     * <p>Registration used to read those links through a separate findStudyById before building the
     * update, which assembled the whole study - properties, dataset ids and files - to copy three
     * strings, and left a gap between that read and the write. They are now filled in from the
     * study the write transaction has already loaded.
     */
    public static StudyPiDetails institutionWithStoredLinks(Integer piInstitutionId) {
      return new StudyPiDetails(piInstitutionId, null, null, null, true);
    }

    /** This, with any placeholder profile links filled in from the study being updated. */
    StudyPiDetails resolveAgainst(Study study) {
      return keepStoredLinks
          ? new StudyPiDetails(
              piInstitutionId,
              study.getPiOrcid(),
              study.getPiLinkedinUrl(),
              study.getPiWebsiteUrl())
          : this;
    }
  }

  public record StudyUpdate(
      String name,
      Integer studyId,
      String description,
      List<String> dataTypes,
      String piName,
      String piEmail,
      StudyPiDetails piDetails,
      Boolean publicVisibility,
      Integer userId,
      List<StudyProperty> props,
      List<FileStorageObject> files) {}

  /** The outcome of {@link #updateStudy}: the updated study and the ids of inserted datasets. */
  public record StudyUpdateResult(Study study, List<Integer> insertedDatasetIds) {}

  // Helper methods to generate DatasetProperty deletes

  public record DatasetInsert(
      String name,
      Integer dacId,
      DataUse dataUse,
      Integer userId,
      List<DatasetProperty> props,
      List<FileStorageObject> files) {}

  public record DatasetUpdate(
      Integer datasetId,
      String name,
      Integer userId,
      Integer dacId,
      List<DatasetProperty> props,
      List<FileStorageObject> files) {}
}
