package com.ai.assistant.service.prompt;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The prompts of the assistant.
 *
 * <p>Every prompt is a file under {@code classpath:/prompts/}. The admin console can override the
 * system prompt and the user (retrieval) prompt; an override lives in {@code prompt_overrides} and
 * wins over the file. The classifier and clarification prompts are files only.
 *
 * <p>Every change keeps the previous value in {@code prompt_versions}, so it can be rolled back.
 * Rolling back is itself recorded, so it can be undone too.
 */
@Service
public class PromptService {

  static final int MAX_PROMPT_CHARS = 8_000;
  static final String CONTEXT_PLACEHOLDER = "{context}";
  static final String QUERY_PLACEHOLDER = "{query}";

  private static final String SYSTEM = "SYSTEM";
  private static final String USER = "USER";

  private final JdbcTemplate jdbcTemplate;
  private final AuditLog auditLog;

  private final String defaultSystemPrompt;
  private final String defaultUserPrompt;
  private final String classifierPrompt;
  private final String clarificationPrompt;

  public PromptService(
      JdbcTemplate jdbcTemplate,
      AuditLog auditLog,
      @Value("classpath:/prompts/system.st") Resource systemResource,
      @Value("classpath:/prompts/user-prompt.st") Resource userResource,
      @Value("classpath:/prompts/classifier.st") Resource classifierResource,
      @Value("classpath:/prompts/clarification.st") Resource clarificationResource) {
    this.jdbcTemplate = jdbcTemplate;
    this.auditLog = auditLog;
    this.defaultSystemPrompt = read(systemResource);
    this.defaultUserPrompt = read(userResource);
    this.classifierPrompt = read(classifierResource);
    this.clarificationPrompt = read(clarificationResource);
  }

  public record Prompts(String systemPrompt, String userPrompt, boolean userPromptIsDefault,
                        String defaultUserPrompt) {
  }

  public record Version(long id, String kind, String content, String changedBy,
                        Instant changedAt) {
  }

  // ---------------------------------------------------------------- reading

  /** The system prompt in effect: the admin's override, or the file. */
  public String systemPrompt() {
    return overrides().getOrDefault(SYSTEM, defaultSystemPrompt);
  }

  /** The retrieval prompt in effect, with {context} and {query}. */
  public String userPrompt() {
    return overrides().getOrDefault(USER, defaultUserPrompt);
  }

  public String defaultUserPrompt() {
    return defaultUserPrompt;
  }

  /** Classifies a question into a category (or CLARIFY / NONE). Not editable in the console. */
  public String classifierPrompt() {
    return classifierPrompt;
  }

  /** Asks the employee for the missing detail of an ambiguous question. */
  public String clarificationPrompt() {
    return clarificationPrompt;
  }

  /** The prompts in effect now, as the admin console shows them. */
  public Prompts current() {
    Map<String, String> overrides = overrides();
    return new Prompts(
        overrides.getOrDefault(SYSTEM, defaultSystemPrompt),
        overrides.getOrDefault(USER, defaultUserPrompt),
        !overrides.containsKey(USER),
        defaultUserPrompt);
  }

  // ---------------------------------------------------------------- changing

  /**
   * Saves new prompts. A user prompt that is null or blank means "use the default file". Each
   * prompt that changes keeps its previous value as a version.
   */
  @Transactional
  public void update(String systemPrompt, String userPrompt, String actor) {
    String system = systemPrompt == null ? "" : systemPrompt.strip();
    String user = blankToNull(userPrompt);

    validateSystem(system);
    if (user != null) {
      validateUser(user);
    }

    Map<String, String> overrides = overrides();
    String oldSystem = overrides.getOrDefault(SYSTEM, defaultSystemPrompt);
    String oldUser = overrides.get(USER);

    boolean systemChanged = !oldSystem.equals(system);
    boolean userChanged = !Objects.equals(oldUser, user);

    if (systemChanged) {
      saveVersion(SYSTEM, oldSystem, actor);
      saveOverride(SYSTEM, system, actor);
    }
    if (userChanged) {
      saveVersion(USER, oldUser == null ? "" : oldUser, actor);
      if (user == null) {
        jdbcTemplate.update("DELETE FROM prompt_overrides WHERE prompt_kind = ?", USER);
      } else {
        saveOverride(USER, user, actor);
      }
    }

    if (systemChanged || userChanged) {
      auditLog.record(actor, "PROMPTS_UPDATED",
          "system changed: " + systemChanged + ", user changed: " + userChanged);
    }
  }

  /** Removes the user prompt override, so the default file is used again. */
  @Transactional
  public void resetUserPrompt(String actor) {
    update(systemPrompt(), null, actor);
    auditLog.record(actor, "USER_PROMPT_RESET", null);
  }

  public List<Version> history(String kind) {
    requireKind(kind);
    return jdbcTemplate.query(
        """
        SELECT id, prompt_kind, content, changed_by, changed_at
        FROM prompt_versions
        WHERE prompt_kind = ?
        ORDER BY id DESC
        LIMIT 50
        """,
        (rs, rowNum) -> toVersion(rs), kind);
  }

  /** Restores an older version of a prompt. The value being replaced is kept as a new version. */
  @Transactional
  public void rollback(long versionId, String actor) {
    Optional<Version> version = jdbcTemplate.query(
        """
        SELECT id, prompt_kind, content, changed_by, changed_at
        FROM prompt_versions
        WHERE id = ?
        """,
        (rs, rowNum) -> toVersion(rs), versionId).stream().findFirst();

    if (version.isEmpty()) {
      throw new IllegalArgumentException("No such prompt version.");
    }

    Version old = version.get();
    if (SYSTEM.equals(old.kind())) {
      update(old.content(), overrides().get(USER), actor);
    } else {
      update(systemPrompt(), old.content(), actor);
    }
    auditLog.record(actor, "PROMPT_ROLLED_BACK", old.kind() + " to version " + versionId);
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

  private Map<String, String> overrides() {
    Map<String, String> overrides = new HashMap<>();
    jdbcTemplate.query("SELECT prompt_kind, content FROM prompt_overrides",
        rs -> {
          overrides.put(rs.getString("prompt_kind"), rs.getString("content"));
        });
    return overrides;
  }

  private void saveOverride(String kind, String content, String actor) {
    jdbcTemplate.update(
        """
        INSERT INTO prompt_overrides (prompt_kind, content, changed_by, changed_at)
        VALUES (?, ?, ?, CURRENT_TIMESTAMP)
        ON CONFLICT (prompt_kind)
        DO UPDATE SET content = EXCLUDED.content,
                      changed_by = EXCLUDED.changed_by,
                      changed_at = EXCLUDED.changed_at
        """,
        kind, content, actor);
  }

  private void saveVersion(String kind, String content, String actor) {
    jdbcTemplate.update(
        "INSERT INTO prompt_versions (prompt_kind, content, changed_by) VALUES (?, ?, ?)",
        kind, content, actor);
  }

  private static Version toVersion(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Version(
        rs.getLong("id"),
        rs.getString("prompt_kind"),
        rs.getString("content"),
        rs.getString("changed_by"),
        rs.getTimestamp("changed_at").toInstant());
  }

  private static void requireKind(String kind) {
    if (!SYSTEM.equals(kind) && !USER.equals(kind)) {
      throw new IllegalArgumentException("Prompt kind must be SYSTEM or USER.");
    }
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  private static String read(Resource resource) {
    try (InputStream inputStream = resource.getInputStream()) {
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8).strip();
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read prompt " + resource.getFilename(), exception);
    }
  }
}
