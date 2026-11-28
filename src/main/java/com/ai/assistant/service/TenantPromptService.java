package com.ai.assistant.service;

import com.ai.assistant.persistence.Tenant;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and changes a tenant's system and user prompts. Every change keeps the previous value in
 * {@code tenant_prompt_versions}, so it can be rolled back. Rolling back is itself recorded, so
 * it can be undone too.
 */
@Service
public class TenantPromptService {

  static final int MAX_PROMPT_CHARS = 8_000;
  static final String CONTEXT_PLACEHOLDER = "{context}";
  static final String QUERY_PLACEHOLDER = "{query}";

  private final JdbcTemplate jdbcTemplate;
  private final TenantAuditLog auditLog;
  private final RagAdvisorFactory advisorFactory;

  public TenantPromptService(
      JdbcTemplate jdbcTemplate,
      TenantAuditLog auditLog,
      RagAdvisorFactory advisorFactory) {
    this.jdbcTemplate = jdbcTemplate;
    this.auditLog = auditLog;
    this.advisorFactory = advisorFactory;
  }

  public record Prompts(String systemPrompt, String userPrompt, boolean userPromptIsDefault,
                        String defaultUserPrompt) {
  }

  public record Version(long id, String kind, String content, String changedBy,
                        Instant changedAt) {
  }

  /** The prompts in effect now. A null user prompt is shown as the shared default. */
  public Prompts current(Tenant tenant) {
    String user = blankToNull(tenant.getUserPrompt());
    return new Prompts(
        tenant.getSystemPrompt(),
        advisorFactory.effectiveUserPrompt(tenant),
        user == null,
        advisorFactory.defaultUserPrompt());
  }

  /**
   * Saves new prompts. A user prompt that is null or blank means "use the shared default".
   * Each prompt that changes keeps its previous value as a version.
   */
  @Transactional
  public void update(Tenant tenant, String systemPrompt, String userPrompt, String actor) {
    String system = systemPrompt == null ? "" : systemPrompt.strip();
    String user = blankToNull(userPrompt);

    validateSystem(system);
    if (user != null) {
      validateUser(user);
    }

    String oldSystem = tenant.getSystemPrompt() == null ? "" : tenant.getSystemPrompt();
    String oldUser = blankToNull(tenant.getUserPrompt());

    if (!oldSystem.equals(system)) {
      saveVersion(tenant, "SYSTEM", oldSystem, actor);
    }
    if (!Objects.equals(oldUser, user)) {
      saveVersion(tenant, "USER", oldUser == null ? "" : oldUser, actor);
    }

    jdbcTemplate.update(
        "UPDATE tenants SET system_prompt = ?, user_prompt = ? WHERE id = ?",
        system, user, tenant.getId());

    tenant.setSystemPrompt(system);
    tenant.setUserPrompt(user);

    if (!oldSystem.equals(system) || !Objects.equals(oldUser, user)) {
      auditLog.record(tenant.getId(), actor, "PROMPTS_UPDATED",
          "system changed: " + !oldSystem.equals(system)
              + ", user changed: " + !Objects.equals(oldUser, user));
    }
  }

  /** Removes the tenant's own user prompt, so it falls back to the shared default. */
  @Transactional
  public void resetUserPrompt(Tenant tenant, String actor) {
    update(tenant, tenant.getSystemPrompt(), null, actor);
    auditLog.record(tenant.getId(), actor, "USER_PROMPT_RESET", null);
  }

  public List<Version> history(Tenant tenant, String kind) {
    requireKind(kind);
    return jdbcTemplate.query(
        """
        SELECT id, prompt_kind, content, changed_by, changed_at
        FROM tenant_prompt_versions
        WHERE tenant_id = ? AND prompt_kind = ?
        ORDER BY id DESC
        LIMIT 50
        """,
        (rs, rowNum) -> new Version(
            rs.getLong("id"),
            rs.getString("prompt_kind"),
            rs.getString("content"),
            rs.getString("changed_by"),
            rs.getTimestamp("changed_at").toInstant()),
        tenant.getId(), kind);
  }

  /** Restores an older version of a prompt. The value being replaced is kept as a new version. */
  @Transactional
  public void rollback(Tenant tenant, long versionId, String actor) {
    Optional<Version> version = jdbcTemplate.query(
        """
        SELECT id, prompt_kind, content, changed_by, changed_at
        FROM tenant_prompt_versions
        WHERE id = ? AND tenant_id = ?
        """,
        (rs, rowNum) -> new Version(
            rs.getLong("id"),
            rs.getString("prompt_kind"),
            rs.getString("content"),
            rs.getString("changed_by"),
            rs.getTimestamp("changed_at").toInstant()),
        versionId, tenant.getId()).stream().findFirst();

    if (version.isEmpty()) {
      throw new IllegalArgumentException("No such prompt version for this tenant.");
    }

    Version old = version.get();
    if ("SYSTEM".equals(old.kind())) {
      update(tenant, old.content(), tenant.getUserPrompt(), actor);
    } else {
      update(tenant, tenant.getSystemPrompt(), old.content(), actor);
    }
    auditLog.record(tenant.getId(), actor, "PROMPT_ROLLED_BACK",
        old.kind() + " to version " + versionId);
  }

  // ---------------------------------------------------------------- validation

  public static void validateSystem(String system) {
    if (system.isBlank()) {
      throw new IllegalArgumentException("The system prompt cannot be empty.");
    }
    if (system.length() > MAX_PROMPT_CHARS) {
      throw new IllegalArgumentException(
          "The system prompt is longer than " + MAX_PROMPT_CHARS + " characters.");
    }
  }

  /** The retrieval prompt must keep both placeholders, or the answer loses its context or query. */
  public static void validateUser(String user) {
    if (user.length() > MAX_PROMPT_CHARS) {
      throw new IllegalArgumentException(
          "The user prompt is longer than " + MAX_PROMPT_CHARS + " characters.");
    }
    if (!user.contains(CONTEXT_PLACEHOLDER) || !user.contains(QUERY_PLACEHOLDER)) {
      throw new IllegalArgumentException(
          "The user prompt must contain " + CONTEXT_PLACEHOLDER + " and " + QUERY_PLACEHOLDER + ".");
    }
  }

  // ---------------------------------------------------------------- helpers

  private void saveVersion(Tenant tenant, String kind, String content, String actor) {
    jdbcTemplate.update(
        "INSERT INTO tenant_prompt_versions (tenant_id, prompt_kind, content, changed_by) "
            + "VALUES (?, ?, ?, ?)",
        tenant.getId(), kind, content, actor);
  }

  private static void requireKind(String kind) {
    if (!"SYSTEM".equals(kind) && !"USER".equals(kind)) {
      throw new IllegalArgumentException("Prompt kind must be SYSTEM or USER.");
    }
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }
}
