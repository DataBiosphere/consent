package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.models.SearchRowCheck;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SearchRowServiceTest extends DAOTestHelper {

  private User admin;
  private Integer dacId;

  @BeforeEach
  void setUp() {
    admin = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", admin.getUserId());
  }

  private Integer dataset() {
    return datasetDAO.insertDataset(
        "dataset " + UUID.randomUUID(), admin.getUserId(), null, "{\"generalUse\": true}", dacId);
  }

  private void publish(Integer datasetId) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, admin.getUserId(), List.of(datasetId)));
  }

  @Test
  void theCheckListsEachMissingAndExtraRow() {
    Integer published = dataset();
    publish(published);
    Integer missing = dataset();
    executeSql("UPDATE dataset SET indexed_date = now() WHERE dataset_id = " + missing);
    Integer extra = dataset();
    publish(extra);
    executeSql("UPDATE dataset SET indexed_date = NULL WHERE dataset_id = " + extra);
    dataset();

    assertEquals(
        new SearchRowCheck(List.of(missing), List.of(extra)), new SearchRowService(jdbi).check());
  }

  @Test
  void theCheckOfAnEmptyTableIsEmpty() {
    dataset();

    assertEquals(new SearchRowCheck(List.of(), List.of()), new SearchRowService(jdbi).check());
  }
}
