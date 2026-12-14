package com.ai.assistant.service.prompt;

import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Records who changed the documents or prompts in the admin console, and when. */
@Service
public class AuditLog {

  private final JdbcTemplate jdbcTemplate;

  public AuditLog(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  public record Entry(Instant occurredAt, String actor, String action, String detail) {
  }

  public void record(String actor, String action, String detail) {
    jdbcTemplate.update(
        "INSERT INTO audit_log (actor, action, detail) VALUES (?, ?, ?)",
        actor, action, detail);
  }

  public List<Entry> recent(int limit) {
    return jdbcTemplate.query(
        """
        SELECT occurred_at, actor, action, detail
        FROM audit_log
        ORDER BY id DESC
        LIMIT ?
        """,
        (rs, rowNum) -> new Entry(
            rs.getTimestamp("occurred_at").toInstant(),
            rs.getString("actor"),
            rs.getString("action"),
            rs.getString("detail")),
        limit);
  }
}
