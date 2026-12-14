package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.Response;
import java.util.Date;
import java.util.List;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.ElasticSearchRestore;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.ElasticSearchRestoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ElasticSearchRestoreResourceTest {

  @Mock private ElasticSearchRestoreService service;

  private final User user = new User(1, "admin@test.com", "Admin", new Date());
  private final DuosUser duosUser = new DuosUser(new AuthUser("admin@test.com"), user);
  private ElasticSearchRestoreResource resource;

  @BeforeEach
  void setUp() {
    resource = new ElasticSearchRestoreResource(service);
  }

  @Test
  void testSendDefaultsToTheFirstPage() {
    when(service.send(user, 0, ElasticSearchRestoreResource.DEFAULT_SEND_LIMIT))
        .thenReturn(new ElasticSearchRestore.Page(2, List.of(), List.of(), null));

    Response response = resource.send(duosUser, null, null);

    assertEquals(200, response.getStatus());
    assertTrue(String.valueOf(response.getEntity()).contains("\"nextAfterDatasetId\":null"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "501", "ten"})
  void testSendRejectsABadLimit(String limit) {
    assertEquals(400, resource.send(duosUser, "0", limit).getStatus());
    verifyNoInteractions(service);
  }

  @Test
  void testSendRejectsABadCursor() {
    assertEquals(400, resource.send(duosUser, "x", "10").getStatus());
    verifyNoInteractions(service);
  }

  @Test
  void testDeleteExtraDocumentsReturnsTheComparison() {
    ElasticSearchRestore.Prune prune =
        new ElasticSearchRestore.Prune(
            true, null, List.of("2"), List.of(), List.of(), List.of(), true);
    when(service.prune(user)).thenReturn(prune);

    Response response = resource.deleteExtraDocuments(duosUser);

    assertEquals(200, response.getStatus());
    assertTrue(String.valueOf(response.getEntity()).contains("\"problem\":null"));
    assertTrue(String.valueOf(response.getEntity()).contains("\"deleted\":[\"2\"]"));
  }

  @Test
  void testDeleteExtraDocumentsAnswers409WhileIndexingIsDisabled() {
    when(service.prune(user)).thenThrow(new ConsentConflictException("disabled"));

    assertEquals(409, resource.deleteExtraDocuments(duosUser).getStatus());
  }
}
