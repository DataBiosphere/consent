package org.broadinstitute.consent.http.service.dao;

import jakarta.ws.rs.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.broadinstitute.consent.http.db.DACAutomationRuleDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.rules.DACAutomationRule;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.jdbi.v3.core.Jdbi;

/**
 * The transaction of a DAC rule toggle (design section 4.1b, row 13): the rule setting, its audit
 * row and, while the search row writes are on, the rule fields of the search rows of the DAC's
 * datasets.
 */
public class DACAutomationRuleServiceDAO implements ConsentLogger {

  private final Jdbi jdbi;
  private final boolean searchRowWrites;

  public DACAutomationRuleServiceDAO(Jdbi jdbi) {
    this(jdbi, false);
  }

  public DACAutomationRuleServiceDAO(Jdbi jdbi, boolean searchRowWrites) {
    this.jdbi = jdbi;
    this.searchRowWrites = searchRowWrites;
  }

  /** The state of a rule after a toggle. A disabled rule has no activation date. */
  public record RuleToggle(boolean enabled, Instant activationDate) {}

  /**
   * Enables the rule if it is disabled, and disables it if it is enabled. The lock on the DAC row
   * comes first: toggles of one DAC then run one after the other, each on the rule that the one
   * before committed, and a write that builds a search row for the DAC (which share-locks it)
   * builds it wholly before or wholly after the toggle.
   *
   * <p>Lock order, as {@link DatasetPublication}: the DAC, then its datasets by id. The toggle
   * changes no study, so it locks none.
   *
   * <p>The toggle changes only the rule fields of the rows that exist ({@link
   * DatasetPublication#updateRuleFields}). A full build of each document took 12 to 16 seconds for
   * 2000 datasets, with the DAC locked. It publishes nothing and creates no row. A failed row write
   * rolls back the rule change and its audit row.
   *
   * @throws NotFoundException when the DAC does not exist or is deleted
   * @throws UnprocessableEntityException when the DAC has no such rule
   */
  public RuleToggle toggleRule(int dacId, int ruleId, int userId) {
    return jdbi.inTransaction(
        handle -> {
          DatasetSearchDocumentDAO searchDAO = handle.attach(DatasetSearchDocumentDAO.class);
          if (searchDAO.lockDacForUpdate(dacId).isEmpty()) {
            throw new NotFoundException("DAC %d not found".formatted(dacId));
          }
          Instant locked = Instant.now();
          DACAutomationRuleDAO ruleDAO = handle.attach(DACAutomationRuleDAO.class);
          DACAutomationRule rule =
              ruleDAO.findAllDACAutomationRulesByDACId(dacId).stream()
                  .filter(r -> Objects.equals(r.id(), ruleId))
                  .findFirst()
                  .orElseThrow(() -> new UnprocessableEntityException("Rule ID not found."));
          RuleToggle result;
          if (rule.enabledByUserId() != null) {
            ruleDAO.auditedDeleteDACRuleSetting(dacId, ruleId, userId);
            result = new RuleToggle(false, null);
          } else {
            result =
                new RuleToggle(
                    true,
                    ruleDAO.auditedInsertDACRuleSetting(dacId, ruleId, userId).activationDate());
          }
          if (searchRowWrites) {
            List<Integer> refreshed = DatasetPublication.updateRuleFields(handle, dacId);
            // The time with the DAC lock, before the commit: other writers of the DAC wait for it.
            logInfo(
                "DAC %d rule toggle updated the rule fields of %d search rows in %d ms"
                    .formatted(
                        dacId,
                        refreshed.size(),
                        Duration.between(locked, Instant.now()).toMillis()));
          }
          return result;
        });
  }

  /**
   * The datasets of the DAC to send to Elasticsearch after a toggle commits. While the search row
   * writes are on, only the published ones: the Elasticsearch writer sets {@code indexed_date} for
   * each dataset that it sends, which would publish a removed dataset again.
   */
  public List<Integer> findDatasetIdsToIndex(int dacId) {
    return jdbi.withHandle(
        handle -> {
          DatasetSearchDocumentDAO searchDAO = handle.attach(DatasetSearchDocumentDAO.class);
          return searchRowWrites
              ? searchDAO.findPublishedDatasetIdsOfDac(dacId)
              : searchDAO.findDatasetIdsOfDac(dacId);
        });
  }
}
