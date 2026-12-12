package org.broadinstitute.consent.http.db;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import org.broadinstitute.consent.http.db.mapper.DACAutomationRuleAuditMapper;
import org.broadinstitute.consent.http.db.mapper.DACAutomationRuleMapper;
import org.broadinstitute.consent.http.db.mapper.DACRuleAssignmentMapper;
import org.broadinstitute.consent.http.rules.DACAutomationRule;
import org.broadinstitute.consent.http.rules.DACAutomationRuleAudit;
import org.broadinstitute.consent.http.rules.DACRuleAssignment;
import org.broadinstitute.consent.http.rules.RuleAuditAction;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.transaction.Transactional;

@RegisterRowMapper(DACAutomationRuleMapper.class)
public interface DACAutomationRuleDAO extends Transactional<DACAutomationRuleDAO> {

  @SqlQuery(
      """
      SELECT * FROM dac_automation_rules ORDER BY id ASC
      """)
  List<DACAutomationRule> findAll();

  /** The id and the stored activation date of a new rule setting. */
  record InsertedRuleSetting(Integer id, Instant activationDate) {}

  /**
   * Enables a rule for a DAC and audits it. The database writes the audit action_date and the
   * setting's activation_date with NOW() in one transaction, so the two are equal.
   */
  default InsertedRuleSetting auditedInsertDACRuleSetting(int dacId, int ruleId, int userId) {
    return inTransaction(
        d -> {
          Handle handle = getHandle();
          String auditSql =
              """
        INSERT INTO dac_rule_audit (action, dac_id, rule_id, user_id, action_date)
        VALUES (:auditType::rule_audit_action, :dacId, :ruleId, :auditUserId, NOW())
        """;
          String insertRuleSql =
              """
        INSERT INTO dac_rule_settings (dac_id, rule_id, user_id, activation_date)
        VALUES (:dacId, :ruleId, :userId, NOW())
        """;

          handle
              .createUpdate(auditSql)
              .bind("dacId", dacId)
              .bind("ruleId", ruleId)
              .bind("auditUserId", userId)
              .bind("auditType", RuleAuditAction.ADD)
              .execute();

          return handle
              .createUpdate(insertRuleSql)
              .bind("dacId", dacId)
              .bind("ruleId", ruleId)
              .bind("userId", userId)
              .executeAndReturnGeneratedKeys("id", "activation_date")
              .map(
                  (rs, ctx) ->
                      new InsertedRuleSetting(
                          rs.getInt("id"),
                          rs.getObject("activation_date", OffsetDateTime.class).toInstant()))
              .one();
        });
  }

  /**
   * Disables a rule for a DAC and audits it. It joins the transaction of a caller and does not
   * commit it, so the caller can write more before the commit.
   */
  default void auditedDeleteDACRuleSetting(int dacId, int ruleId, int auditUserId) {
    useTransaction(
        d -> {
          Handle handle = getHandle();
          String auditSql =
              """
          INSERT INTO dac_rule_audit (action, dac_id, rule_id, user_id, action_date)
          SELECT :auditType::rule_audit_action, s.dac_id, s.rule_id, :auditUserId, NOW()
          FROM dac_rule_settings s
          WHERE s.dac_id = :dacId AND s.rule_id = :ruleId
          """;
          String deleteRuleSql =
              """
          DELETE FROM dac_rule_settings WHERE dac_id = :dacId AND rule_id = :ruleId
          """;

          handle
              .createUpdate(auditSql)
              .bind("dacId", dacId)
              .bind("ruleId", ruleId)
              .bind("auditUserId", auditUserId)
              .bind("auditType", RuleAuditAction.REMOVE)
              .execute();
          handle.createUpdate(deleteRuleSql).bind("dacId", dacId).bind("ruleId", ruleId).execute();
        });
  }

  default Integer auditedDeleteDACRuleSettingByUser(int dacId, int userId, int auditUserId) {
    return inTransaction(
        d -> {
          Handle handle = getHandle();
          // Note that we're logging the audit user as the user for the audit record
          String auditSql =
              """
          INSERT INTO dac_rule_audit (action, dac_id, rule_id, user_id, action_date)
          SELECT :auditType::rule_audit_action, s.dac_id, s.rule_id, :auditUserId, NOW()
          FROM dac_rule_settings s
          WHERE s.dac_id = :dacId  AND s.user_id = :userId;
          """;
          String deleteRuleSql =
              """
          DELETE FROM dac_rule_settings WHERE dac_id = :dacId  AND user_id = :userId
          """;

          handle
              .createUpdate(auditSql)
              .bind("dacId", dacId)
              .bind("userId", userId)
              .bind("auditUserId", auditUserId)
              .bind("auditType", RuleAuditAction.REMOVE)
              .execute();
          return handle
              .createUpdate(deleteRuleSql)
              .bind("dacId", dacId)
              .bind("userId", userId)
              .execute();
        });
  }

  default Integer auditedDeleteAllDACRuleSettingForUser(int userId, int auditUserId) {
    return inTransaction(
        d -> {
          Handle handle = getHandle();
          String auditSql =
              """
          INSERT INTO dac_rule_audit (action, dac_id, rule_id, user_id, action_date)
          SELECT :auditType::rule_audit_action, s.dac_id, s.rule_id, :auditUserId, NOW()
          FROM dac_rule_settings s
          WHERE s.user_id = :userId;
          """;
          String deleteRulesSql =
              """
          DELETE FROM dac_rule_settings WHERE user_id = :userId
          """;
          Integer count;
          handle
              .createUpdate(auditSql)
              .bind("auditUserId", auditUserId)
              .bind("userId", userId)
              .bind("auditType", RuleAuditAction.REMOVE)
              .execute();
          return handle.createUpdate(deleteRulesSql).bind("userId", userId).execute();
        });
  }

  @SqlQuery(
      """
      SELECT rules.*, settings.user_id, settings.activation_date, u.*
      FROM dac_automation_rules rules
      LEFT JOIN dac_rule_settings settings ON rules.id = settings.rule_id AND settings.dac_id = :dacId
      LEFT JOIN users u on settings.user_id = u.user_id
      WHERE state = 'AVAILABLE'
      ORDER BY rules.id ASC
      """)
  List<DACAutomationRule> findAllDACAutomationRulesByDACId(@Bind("dacId") int dacId);

  /**
   * Every enabled DAC-to-rule pairing, in one pass. Keyed by DAC rather than by dataset — unlike
   * {@code DatasetDAO.filterDatasetIdsByAutomationRuleType} — so indexing the whole corpus does not
   * need an unbounded IN list.
   *
   * <p>Both columns are nullable, so both are checked: a settings row naming no user is what
   * findAllDACAutomationRulesByDACId reports as disabled, and a null dac_id has no pairing to key.
   */
  @RegisterRowMapper(DACRuleAssignmentMapper.class)
  @SqlQuery(
      """
      SELECT DISTINCT settings.dac_id, rules.rule
      FROM dac_rule_settings settings
      INNER JOIN dac_automation_rules rules ON rules.id = settings.rule_id
      WHERE rules.state = 'AVAILABLE'
        AND settings.dac_id IS NOT NULL
        AND settings.user_id IS NOT NULL
      """)
  List<DACRuleAssignment> findEnabledRuleAssignments();

  @RegisterRowMapper(DACAutomationRuleAuditMapper.class)
  @SqlQuery(
      """
      SELECT a.action, a.action_date, r.rule, u.email, u.display_name from dac_rule_audit as a
      LEFT JOIN dac_automation_rules as r on r.id = a.rule_id
      LEFT JOIN users u on a.user_id = u.user_id
      WHERE a.dac_id = :dacId
      ORDER BY a.action_date DESC
      LIMIT :limit
      OFFSET :offset
      """)
  List<DACAutomationRuleAudit> findAutomationAuditsForDac(
      @Bind("dacId") int dacId, @Bind("limit") int limit, @Bind("offset") int offset);

  @SqlQuery(
      """
      SELECT count(*) from dac_rule_audit WHERE dac_id = :dacId
      """)
  Integer findCountOfAutomationAuditsForDac(@Bind("dacId") int dacId);
}
