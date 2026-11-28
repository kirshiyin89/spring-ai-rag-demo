package com.ai.assistant.service;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Records who changed a tenant's documents or prompts, and when. */
@Service
public class TenantAuditLog {

  private final JdbcTemplate jdbcTemplate;

  public TenantAuditLog(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public record Entry(Instant occurredAt, String actor, String action, String detail) {
  }

  public void record(long tenantId, String actor, String action, String detail) {
    jdbcTemplate.update(
        "INSERT INTO tenant_audit_log (tenant_id, actor, action, detail) VALUES (?, ?, ?, ?)",
        tenantId, actor, action, detail);
  }

  public List<Entry> recent(long tenantId, int limit) {
    return jdbcTemplate.query(
        """
        SELECT occurred_at, actor, action, detail
        FROM tenant_audit_log
        WHERE tenant_id = ?
        ORDER BY id DESC
        LIMIT ?
        """,
        (rs, rowNum) -> new Entry(
            rs.getTimestamp("occurred_at").toInstant(),
            rs.getString("actor"),
            rs.getString("action"),
            rs.getString("detail")),
        tenantId, limit);
  }
}
