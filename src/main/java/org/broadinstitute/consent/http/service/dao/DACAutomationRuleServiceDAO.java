package org.broadinstitute.consent.http.service.dao;

import jakarta.ws.rs.NotFoundException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.broadinstitute.consent.http.db.DACAutomationRuleDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.rules.DACAutomationRule;
import org.jdbi.v3.core.Jdbi;

/**
 * The transaction of a DAC rule toggle (design section 4.1b, row 13): the rule setting and its
 * audit row.
 */
public class DACAutomationRuleServiceDAO {

  private final Jdbi jdbi;

  public DACAutomationRuleServiceDAO(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  /** The state of a rule after a toggle. A disabled rule has no activation date. */
  public record RuleToggle(boolean enabled, Instant activationDate) {}

  /**
   * Enables the rule if it is disabled, and disables it if it is enabled. The lock on the DAC row
   * comes first: toggles of one DAC then run one after the other, each on the rule that the one
   * before committed, and a write that builds a search row for the DAC (which share-locks it)
   * builds it wholly before or wholly after the toggle.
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
          DACAutomationRuleDAO ruleDAO = handle.attach(DACAutomationRuleDAO.class);
          DACAutomationRule rule =
              ruleDAO.findAllDACAutomationRulesByDACId(dacId).stream()
                  .filter(r -> Objects.equals(r.id(), ruleId))
                  .findFirst()
                  .orElseThrow(() -> new UnprocessableEntityException("Rule ID not found."));
          if (rule.enabledByUserId() != null) {
            ruleDAO.auditedDeleteDACRuleSetting(dacId, ruleId, userId);
            return new RuleToggle(false, null);
          }
          return new RuleToggle(
              true, ruleDAO.auditedInsertDACRuleSetting(dacId, ruleId, userId).activationDate());
        });
  }

  /** The datasets of the DAC to send to Elasticsearch after a toggle commits. */
  public List<Integer> findDatasetIdsToIndex(int dacId) {
    return jdbi.withHandle(
        handle -> handle.attach(DatasetSearchDocumentDAO.class).findDatasetIdsOfDac(dacId));
  }
}
