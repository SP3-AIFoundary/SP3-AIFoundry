package com.sp3.foundry.platform.governance;

import com.sp3.foundry.platform.document.DocumentService;
import com.sp3.foundry.platform.identity.data.RlsContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The retention purge and the housekeeping (EPIC-11, decisions E-05, E-09, E-10, E-12). One run does, per tenant that has set a period,
 * delete conversations and usage records older than that period, and never while a legal hold is active. The database enforces the same
 * rules (policies of V31), so a bug here cannot delete more. Housekeeping removes invitations and refresh tokens 30 days after they
 * expired, and removes stored files of permanently deleted documents that could not be removed at the time.
 *
 * <p>The audit log is never purged by the application (E-05); archiving old audit partitions is a documented DBA procedure.
 * Audit entries of a run hold counts only.
 */
@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);
    static final int BATCH = 500;

    private final JdbcClient jdbc;
    private final RlsContext rls;
    private final AuditRecorder audit;
    private final DocumentService documents;
    private final TransactionTemplate tx;

    RetentionService(JdbcClient jdbc, RlsContext rls, AuditRecorder audit, DocumentService documents, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.rls = rls;
        this.audit = audit;
        this.documents = documents;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public record Run(int tenants, long conversations, long usageRecords, long invitations, long refreshTokens, long files) {}

    private record Policy(UUID tenant, Integer conversationDays, Integer usageRecordDays) {}

    public Run runOnce() {
        List<Policy> policies = tx.execute(s -> {
            rls.applyRetentionJob(null);
            return jdbc.sql("SELECT tenant_id, conversation_days, usage_record_days FROM governance.retention_policies "
                            + "WHERE conversation_days IS NOT NULL OR usage_record_days IS NOT NULL")
                    .query((rs, n) -> new Policy(rs.getObject(1, UUID.class), rs.getObject(2, Integer.class), rs.getObject(3, Integer.class))).list();
        });
        long conversations = 0;
        long usage = 0;
        for (Policy policy : policies) {
            try {
                long[] purged = purgeTenant(policy);
                conversations += purged[0];
                usage += purged[1];
            } catch (RuntimeException e) {
                log.error("Retention purge failed for tenant={} error={}", policy.tenant(), e.getClass().getSimpleName());
            }
        }
        long[] house = housekeeping();
        return new Run(policies.size(), conversations, usage, house[0], house[1], house[2]);
    }

    private long[] purgeTenant(Policy p) {
        Boolean hold = tx.execute(s -> {
            rls.applyRetentionJob(p.tenant());
            return jdbc.sql("SELECT governance.legal_hold_active(:t)").param("t", p.tenant()).query(Boolean.class).single();
        });
        if (Boolean.TRUE.equals(hold)) {
            log.info("Retention purge skipped (legal hold): tenant={}", p.tenant());
            return new long[] {0, 0};
        }
        long conversations = 0;
        long usage = 0;
        if (p.conversationDays() != null) {
            conversations = loop(p.tenant(), "DELETE FROM conversation.conversations WHERE tenant_id = :t AND conversation_id IN ("
                    + "SELECT conversation_id FROM conversation.conversations WHERE tenant_id = :t "
                    + "AND last_message_at < now() - make_interval(days => :days) LIMIT " + BATCH + ")", p.conversationDays());
        }
        if (p.usageRecordDays() != null) {
            usage = loop(p.tenant(), "DELETE FROM usage.usage_records WHERE tenant_id = :t AND usage_id IN ("
                    + "SELECT usage_id FROM usage.usage_records WHERE tenant_id = :t "
                    + "AND occurred_at < now() - make_interval(days => :days) LIMIT " + BATCH + ")", p.usageRecordDays());
        }
        if (conversations > 0 || usage > 0) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("conversationsDeleted", conversations);
            details.put("usageRecordsDeleted", usage);
            details.put("conversationDays", p.conversationDays());
            details.put("usageRecordDays", p.usageRecordDays());
            tx.executeWithoutResult(s -> audit.record(new AuditEvent(p.tenant(), null, AuditActions.RETENTION_PURGE_RUN, "TENANT",
                    p.tenant().toString(), AuditOutcome.SUCCESS, details)));
            log.info("RETENTION_PURGE_RUN tenant={} conversations={} usageRecords={}", p.tenant(), conversations, usage);
        }
        return new long[] {conversations, usage};
    }

    private long loop(UUID tenant, String sql, int days) {
        long total = 0;
        int deleted;
        do {
            Integer n = tx.execute(s -> {
                rls.applyRetentionJob(tenant);
                return jdbc.sql(sql).param("t", tenant).param("days", days).update();
            });
            deleted = n == null ? 0 : n;
            total += deleted;
        } while (deleted == BATCH);
        return total;
    }

    private long[] housekeeping() {
        long[] counts = tx.execute(s -> {
            long invitations = jdbc.sql("DELETE FROM identity.invitations WHERE expires_at < now() - interval '30 days'").update();
            long tokens = jdbc.sql("DELETE FROM identity.refresh_tokens WHERE absolute_expires_at < now() - interval '30 days'").update();
            return new long[] {invitations, tokens};
        });
        List<UUID> tenants = tx.execute(s -> jdbc.sql("SELECT tenant_id FROM platform.tenants").query(UUID.class).list());
        long files = 0;
        for (UUID tenant : tenants == null ? new ArrayList<UUID>() : tenants) {
            try {
                files += documents.sweepStoredFiles(tenant);
            } catch (RuntimeException e) {
                log.error("Stored file sweep failed for tenant={} error={}", tenant, e.getClass().getSimpleName());
            }
        }
        long invitations = counts == null ? 0 : counts[0];
        long tokens = counts == null ? 0 : counts[1];
        if (invitations > 0 || tokens > 0 || files > 0) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("invitationsDeleted", invitations);
            details.put("refreshTokensDeleted", tokens);
            details.put("storedFilesRemoved", files);
            tx.executeWithoutResult(s -> audit.record(new AuditEvent(null, null, AuditActions.HOUSEKEEPING_RUN, "PLATFORM", null,
                    AuditOutcome.SUCCESS, details)));
        }
        return new long[] {invitations, tokens, files};
    }
}
