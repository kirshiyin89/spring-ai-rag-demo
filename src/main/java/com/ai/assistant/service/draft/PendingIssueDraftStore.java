package com.ai.assistant.service.draft;

import com.ai.assistant.service.support.AssistantResponse;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Keeps one YouTrack issue draft per employee conversation in the {@code pending_issue_drafts}
 * table, so a draft survives a restart.
 *
 * <p>Every state change is a single conditional SQL statement (for example "set CREATING where
 * the status is PENDING"). The database decides who wins, so two clicks on "approve" cannot both
 * create the issue.
 */
@Service
@RequiredArgsConstructor
public class PendingIssueDraftStore {

  private static final String COLUMNS =
      "draft_id, username, conversation_id, summary, description, user_id, status, created_at";

  private final JdbcClient jdbc;

  /**
   * Starts (or resumes) collecting the details for an issue. A collecting draft is persisted so
   * the next answer to a clarification question stays in the ticket-drafting flow. A draft that
   * is already past the collecting stage is returned unchanged.
   */
  public PendingDraft startCollecting(String username, String conversationId,
      String employeeMessage) {
    Timestamp now = Timestamp.from(Instant.now());

    jdbc.sql("""
            INSERT INTO pending_issue_drafts
              (draft_id, username, conversation_id, summary, description, status,
               created_at, updated_at)
            VALUES (:id, :username, :conversationId, :summary, :description, 'COLLECTING',
                    :now, :now)
            ON CONFLICT (username, conversation_id) DO UPDATE
              SET description = pending_issue_drafts.description || :followUp,
                  updated_at = :now
              WHERE pending_issue_drafts.status = 'COLLECTING'
            """)
        .param("id", UUID.randomUUID())
        .param("username", username)
        .param("conversationId", conversationId)
        .param("summary", "Issue details are still being collected")
        .param("description", "Employee-reported details:\n" + employeeMessage)
        .param("followUp", "\nEmployee follow-up:\n" + employeeMessage)
        .param("now", now)
        .update();

    return get(username, conversationId).orElseThrow();
  }

  /**
   * Stores the finished draft, ready for approval. It replaces a collecting or pending draft in
   * place. A draft that is being created in YouTrack is left as it is.
   */
  public PendingDraft save(String username, String conversationId,
      AssistantResponse.IssueDraft draft) {
    Timestamp now = Timestamp.from(Instant.now());

    jdbc.sql("""
            INSERT INTO pending_issue_drafts
              (draft_id, username, conversation_id, summary, description, user_id, status,
               created_at, updated_at)
            VALUES (:id, :username, :conversationId, :summary, :description, :userId, 'PENDING',
                    :now, :now)
            ON CONFLICT (username, conversation_id) DO UPDATE
              SET summary = EXCLUDED.summary,
                  description = EXCLUDED.description,
                  user_id = EXCLUDED.user_id,
                  status = 'PENDING',
                  updated_at = EXCLUDED.updated_at
              WHERE pending_issue_drafts.status <> 'CREATING'
            """)
        .param("id", UUID.randomUUID())
        .param("username", username)
        .param("conversationId", conversationId)
        .param("summary", draft.summary())
        .param("description", draft.description())
        .param("userId", draft.userId())
        .param("now", now)
        .update();

    return get(username, conversationId).orElseThrow();
  }

  public Optional<PendingDraft> get(String username, String conversationId) {
    return jdbc.sql("SELECT " + COLUMNS + """
             FROM pending_issue_drafts
             WHERE username = :username AND conversation_id = :conversationId
            """)
        .param("username", username)
        .param("conversationId", conversationId)
        .query((rs, rowNum) -> new PendingDraft(
            rs.getString("draft_id"),
            rs.getString("username"),
            rs.getString("conversation_id"),
            new AssistantResponse.IssueDraft(rs.getString("summary"), rs.getString("description"),
                rs.getString("user_id")),
            Status.valueOf(rs.getString("status")),
            rs.getTimestamp("created_at").toInstant()))
        .optional();
  }

  /** Moves a PENDING draft to CREATING. Empty when the draft is missing or already claimed. */
  public Optional<PendingDraft> claim(String username, String conversationId, String draftId) {
    return transition(username, conversationId, draftId, Status.PENDING, Status.CREATING)
        ? get(username, conversationId)
        : Optional.empty();
  }

  /** Changes the text of a PENDING draft. */
  public boolean update(String username, String conversationId, String draftId,
      AssistantResponse.IssueDraft updatedDraft) {
    UUID id = parse(draftId);

    return id != null && jdbc.sql("""
            UPDATE pending_issue_drafts
            SET summary = :summary, description = :description, user_id = :userId,
                updated_at = :now
            WHERE draft_id = :id AND username = :username
              AND conversation_id = :conversationId AND status = 'PENDING'
            """)
        .param("summary", updatedDraft.summary())
        .param("description", updatedDraft.description())
        .param("userId", updatedDraft.userId())
        .param("now", Timestamp.from(Instant.now()))
        .param("id", id)
        .param("username", username)
        .param("conversationId", conversationId)
        .update() == 1;
  }

  /** Deletes a PENDING draft. */
  public boolean cancel(String username, String conversationId, String draftId) {
    return deleteDraft(username, conversationId, draftId, Status.PENDING);
  }

  /** Deletes a draft that is still collecting details, so the conversation is free again. */
  public boolean discardCollecting(String username, String conversationId, String draftId) {
    return deleteDraft(username, conversationId, draftId, Status.COLLECTING);
  }

  /** Deletes a CREATING draft after its issue was created. */
  public boolean complete(String username, String conversationId, String draftId) {
    return deleteDraft(username, conversationId, draftId, Status.CREATING);
  }

  /**
   * Moves a claimed draft back to PENDING after a failed create, so the employee can retry.
   * Only a CREATING draft with the same ID is released.
   */
  public boolean release(String username, String conversationId, String draftId) {
    return transition(username, conversationId, draftId, Status.CREATING, Status.PENDING);
  }

  /**
   * Deletes every draft that has not changed for longer than the retention period.
   * Returns how many rows were removed.
   */
  public int deleteDraftsNotUpdatedFor(Duration retention) {
    return jdbc.sql("DELETE FROM pending_issue_drafts WHERE updated_at < :cutoff")
        .param("cutoff", Timestamp.from(Instant.now().minus(retention)))
        .update();
  }

  private boolean transition(String username, String conversationId, String draftId,
      Status from, Status to) {
    UUID id = parse(draftId);

    return id != null && jdbc.sql("""
            UPDATE pending_issue_drafts
            SET status = :to, updated_at = :now
            WHERE draft_id = :id AND username = :username
              AND conversation_id = :conversationId AND status = :from
            """)
        .param("to", to.name())
        .param("from", from.name())
        .param("now", Timestamp.from(Instant.now()))
        .param("id", id)
        .param("username", username)
        .param("conversationId", conversationId)
        .update() == 1;
  }

  private boolean deleteDraft(String username, String conversationId, String draftId,
      Status status) {
    UUID id = parse(draftId);

    return id != null && jdbc.sql("""
            DELETE FROM pending_issue_drafts
            WHERE draft_id = :id AND username = :username
              AND conversation_id = :conversationId AND status = :status
            """)
        .param("id", id)
        .param("username", username)
        .param("conversationId", conversationId)
        .param("status", status.name())
        .update() == 1;
  }

  /** The draft ID comes from the chat, so a malformed value is treated as "no such draft". */
  private static UUID parse(String draftId) {
    try {
      return UUID.fromString(draftId);
    } catch (IllegalArgumentException | NullPointerException ex) {
      return null;
    }
  }

  public enum Status {
    COLLECTING,
    PENDING,
    CREATING
  }

  public record PendingDraft(
      String draftId,
      String username,
      String conversationId,
      AssistantResponse.IssueDraft draft,
      Status status,
      Instant createdAt
  ) {
  }
}
