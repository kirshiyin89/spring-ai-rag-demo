package com.ai.assistant.service.draft;

import com.ai.assistant.service.chat.ChatMode;
import com.ai.assistant.service.support.AssistantResponse;
import com.ai.assistant.service.support.ClasspathPrompts;
import com.ai.assistant.service.support.ConversationKeys;
import com.ai.assistant.service.support.CurrentUser;
import com.ai.assistant.service.youtrack.YouTrackMcpGateway;

import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/**
 * The ticket-drafting conversation: an employee asks for a support ticket, the model collects the
 * missing details (structured output), the employee approves, and only then does Java create the
 * issue in YouTrack.
 *
 * <p>The model never creates a ticket. It only fills in a draft; Java owns every state change
 * (COLLECTING, PENDING, CREATING) in {@link PendingIssueDraftStore}.
 */
@Slf4j
@Service
public class IssueDraftWorkflow {

  private static final String ISSUE_DRAFT_SYSTEM = ClasspathPrompts.load("issue-draft-system");
  private static final String ISSUE_DRAFT_USER = ClasspathPrompts.load("issue-draft-user");
  private static final String DRAFT_INTERPRETER_SYSTEM =
      ClasspathPrompts.load("draft-interpreter-system");
  private static final String DRAFT_INTERPRETER_USER =
      ClasspathPrompts.load("draft-interpreter-user");

  /** A model client without conversation memory, for the small one-shot calls of this workflow. */
  private final ChatClient utilityClient;
  private final ChatMemory chatMemory;
  private final PendingIssueDraftStore pendingDraftStore;
  private final YouTrackMcpGateway youTrackMcpGateway;
  private final ConversationalIntentClassifier conversationalIntentClassifier;

  public IssueDraftWorkflow(ChatClient.Builder chatClientBuilder, ChatMemory chatMemory,
      PendingIssueDraftStore pendingDraftStore, YouTrackMcpGateway youTrackMcpGateway,
      ConversationalIntentClassifier conversationalIntentClassifier) {
    this.utilityClient = chatClientBuilder.clone().build();
    this.chatMemory = chatMemory;
    this.pendingDraftStore = pendingDraftStore;
    this.youTrackMcpGateway = youTrackMcpGateway;
    this.conversationalIntentClassifier = conversationalIntentClassifier;
  }

  /**
   * A reply to a pending draft, a short conversational reply, or the start of a new ticket. Empty
   * when the message is an ordinary knowledge question for the RAG path.
   */
  public Optional<AssistantResponse> respond(String conversationId, String question) {
    return respond(conversationId, question, ChatMode.DOCS);
  }

  /**
   * As {@link #respond(String, String)}, but in {@link ChatMode#SUPPORT} every new question starts
   * the IT intake, without needing ticket wording. A pending draft is handled the same in both
   * modes.
   */
  public Optional<AssistantResponse> respond(String conversationId, String question,
      ChatMode mode) {
    return Optional.ofNullable(handle(conversationId, question, mode));
  }

  public AssistantResponse prepareIssueDraft(String conversationId, String question) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

    if (authentication == null || !authentication.isAuthenticated()) {
      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "Please sign in before preparing a support issue.", null, null);
    }

    String username = authentication.getName();

    // Persist ticket intent before asking for clarification. A later reply
    // usually does not mention a ticket, so it must not be routed as general
    // chat.
    var collectingDraft = pendingDraftStore.startCollecting(username, conversationId, question);
    String systemPrompt = ISSUE_DRAFT_SYSTEM;

    String memoryConversationId = ConversationKeys.memoryId(conversationId);

    String conversationContext = chatMemory.get(memoryConversationId).stream()
        .map(message -> message.getMessageType() + ": " + message.getText())
        .collect(Collectors.joining("\n\n"));

    AssistantResponse generated;

    try {
      generated = utilityClient.prompt()
          .system(systemPrompt)
          .user(ISSUE_DRAFT_USER.formatted(
              conversationContext,
              question,
              collectingDraft.draft().description()
          ))
          .call()
          .entity(AssistantResponse.class);
    } catch (Exception ex) {
      log.error("Issue draft generation failed", ex);

      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "I couldn't investigate the issue right now. Please try again.", null, null);
    }

    if (generated == null || generated.type() == null) {
      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "I couldn't process the investigation response. Please try again.", null, null);
    }

    if (generated.type() == AssistantResponse.ResponseType.CLARIFICATION) {
      return new AssistantResponse(AssistantResponse.ResponseType.CLARIFICATION,
          generated.message(), null, null);
    }

    if (generated.type() != AssistantResponse.ResponseType.ISSUE_DRAFT || generated.draft() == null
        || generated.draft().summary() == null || generated.draft().summary().isBlank()
        || generated.draft().description() == null || generated.draft().description().isBlank()) {

      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          generated.message() == null ? "I need more information before preparing an issue."
              : generated.message(), null, null);
    }

    // The user ID is mandatory. Without it the draft is not saved as PENDING, so it cannot be
    // approved by a "yes" that was meant for something else.
    if (!generated.draft().hasUserId()) {
      return userIdRequired();
    }

    var pending = pendingDraftStore.save(username, conversationId, generated.draft());

    // The draft ID stays in the response field for the UI. It is not shown in the message text.
    return new AssistantResponse(AssistantResponse.ResponseType.APPROVAL_REQUIRED,
        "Review the proposed issue below. No ticket has been created.", pending.draftId(),
        pending.draft());
  }

  private static AssistantResponse userIdRequired() {
    return new AssistantResponse(AssistantResponse.ResponseType.CLARIFICATION,
        "Before I prepare this ticket, I need your user ID. Please reply with it.", null, null);
  }

  public AssistantResponse approveIssueDraft(String conversationId, String draftId) {
    String username = CurrentUser.requireUsername();

    var claimed = pendingDraftStore.claim(username, conversationId, draftId);

    if (claimed.isEmpty()) {
      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "This draft is missing, expired, or already being processed. "
              + "Please prepare a new draft if needed.", null, null);
    }

    var pending = claimed.get();

    if (!pending.draft().hasUserId()) {
      // Give the draft back to PENDING so the reply with the user ID updates it.
      pendingDraftStore.release(username, conversationId, draftId);

      return userIdRequired();
    }

    try {
      var createdIssue = youTrackMcpGateway.createIssue(pending.draft().summary(),
          descriptionWithUserId(pending.draft()));

      markCreated(username, conversationId, draftId);

      return new AssistantResponse(AssistantResponse.ResponseType.ISSUE_CREATED,
          "Your YouTrack issue was created successfully: " + "[" + createdIssue.idReadable() + "]("
              + createdIssue.url() + ")", null, null);

    } catch (Exception ex) {
      log.error("Issue creation failed for draft {}", draftId, ex);

      // Return the draft to PENDING. Otherwise it stays CREATING and every later message is
      // refused. The failure may have happened after YouTrack created the issue, so the
      // message asks the employee to check YouTrack before retrying.
      pendingDraftStore.release(username, conversationId, draftId);

      return new AssistantResponse(AssistantResponse.ResponseType.APPROVAL_REQUIRED,
          "Issue creation failed, or it may have been created before the error. "
              + "Check YouTrack first. If the issue is not there, reply \"yes, create it\" "
              + "to try again. The draft is still saved.", draftId,
          pending.draft());
    }
  }

  /** The user ID is added by Java, so the model cannot leave it out or word it differently. */
  private static String descriptionWithUserId(AssistantResponse.IssueDraft draft) {
    return draft.description() + "\n\nUser ID: " + draft.userId().trim();
  }

  /**
   * Removes the draft once its issue exists. A failure here must not reach the caller's catch
   * block, which releases the draft: a retry would then create a second YouTrack issue.
   */
  private void markCreated(String username, String conversationId, String draftId) {
    try {
      if (!pendingDraftStore.complete(username, conversationId, draftId)) {
        log.warn("Draft {} was created in YouTrack but its CREATING row was not removed", draftId);
      }
    } catch (RuntimeException ex) {
      log.error("Draft {} was created in YouTrack but could not be removed", draftId, ex);
    }
  }

  public AssistantResponse cancelIssueDraft(String conversationId, String draftId) {
    String username = CurrentUser.requireUsername();

    var pending = pendingDraftStore.get(username, conversationId);

    if (pending.isEmpty() || !pending.get().draftId().equals(draftId)
        || pending.get().status() != PendingIssueDraftStore.Status.PENDING) {

      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "The draft is missing or already being processed.", null, null);
    }

    boolean cancelled = pendingDraftStore.cancel(username, conversationId, draftId);

    if (!cancelled) {
      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "The draft could not be cancelled because its state changed.", draftId,
          pending.get().draft());
    }

    return new AssistantResponse(AssistantResponse.ResponseType.CANCELLED,
        "The ticket draft was cancelled. No issue was created.", null, null);
  }

  public AssistantResponse editIssueDraft(String conversationId, String draftId,
      AssistantResponse.IssueDraft updatedDraft) {
    String username = CurrentUser.requireUsername();

    if (updatedDraft == null || updatedDraft.summary() == null || updatedDraft.summary().isBlank()
        || updatedDraft.description() == null || updatedDraft.description().isBlank()) {

      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "The issue summary and description cannot be blank.", null, null);
    }

    var updated = pendingDraftStore.update(username, conversationId, draftId, updatedDraft);

    if (!updated) {
      return new AssistantResponse(AssistantResponse.ResponseType.ANSWER,
          "The draft is missing or already being processed.", null, null);
    }

    return new AssistantResponse(AssistantResponse.ResponseType.APPROVAL_REQUIRED,
        "Draft updated. Please review it before approving.", draftId, updatedDraft);
  }

  /**
   * Handles the draft workflow: replies to a pending draft, conversational messages, and new
   * ticket requests. Returns null for a normal knowledge question.
   */
  private AssistantResponse handle(String conversationId, String question, ChatMode mode) {

    String username = CurrentUser.requireUsername();

    log.info(
        "Checking pending draft: username={}, conversationId={}",
        username,
        conversationId
    );

    var pending = pendingDraftStore.get(username, conversationId);

    log.info("Chat request: conversationId={}, question={}", conversationId, question);

    log.info("Pending draft exists: {}", pending.isPresent());

    // Existing draft always takes priority.
    if (pending.isPresent()) {

      var draft = pending.get();

      // The employee is answering a ticket clarification. Continue the draft
      // workflow directly rather than checking for new-ticket wording again.
      if (draft.status() == PendingIssueDraftStore.Status.COLLECTING) {
        // An open draft used to capture every later message. "cancel" (or similar) discards it.
        if (isCancelRequest(question)) {
          pendingDraftStore.discardCollecting(username, conversationId, draft.draftId());

          return new AssistantResponse(AssistantResponse.ResponseType.CANCELLED,
              "The ticket draft was discarded. No issue was created.", null, null);
        }

        if (isDraftStatusQuestion(question)) {
          return new AssistantResponse(AssistantResponse.ResponseType.CLARIFICATION,
              "No YouTrack ticket has been created yet. This saved draft is still collecting "
                  + "the information needed to prepare it. Please answer the outstanding "
                  + "clarification, or provide the missing issue details.", null, null);
        }

        return prepareIssueDraft(conversationId, question);
      }
      if (draft.status() == PendingIssueDraftStore.Status.CREATING) {
        return new AssistantResponse(AssistantResponse.ResponseType.APPROVAL_REQUIRED,
            "The ticket is currently being created. " + "Please check YouTrack before retrying.",
            draft.draftId(), draft.draft());
      }

      // A pending draft without a user ID cannot be submitted. The reply is taken as the answer
      // to that question, so "yes, submit it" asks for the ID again instead of submitting.
      if (!draft.draft().hasUserId()) {
        if (isCancelRequest(question)) {
          return cancelIssueDraft(conversationId, draft.draftId());
        }

        return prepareIssueDraft(conversationId, question);
      }

      // A plain "cancel" is answered without a model call, so it still works when the model is
      // unavailable (for example when the daily quota is used up).
      if (isCancelRequest(question)) {
        return cancelIssueDraft(conversationId, draft.draftId());
      }

      // Handle unambiguous approvals without another LLM call.
      if (isExplicitApproval(question)) {
        return approveIssueDraft(conversationId, draft.draftId());
      }

      var action = interpretDraftResponse(
          question,
          draft.draft()
      );

      return switch (action.action()) {

        case APPROVE -> approveIssueDraft(conversationId, draft.draftId());

        case CANCEL -> cancelIssueDraft(conversationId, draft.draftId());

        case EDIT -> {

          var updatedDraft = action.updatedDraft();

          if (updatedDraft == null || updatedDraft.summary() == null || updatedDraft.summary()
              .isBlank() || updatedDraft.description() == null || updatedDraft.description()
              .isBlank()) {

            yield pendingDraftResponse(draft.draftId(), draft.draft(),
                "I couldn't update the draft. " + "Please describe the changes.");
          }

          yield editIssueDraft(conversationId, draft.draftId(),
              keepUserId(updatedDraft, draft.draft()));
        }

        case ASK_QUESTION, KEEP_PENDING -> {

          String message = action.message();

          if (message == null || message.isBlank()) {
            message = "The draft is still waiting for your approval.";
          }

          yield pendingDraftResponse(draft.draftId(), draft.draft(), message);
        }
      };
    }

    // No pending draft: handle simple conversational messages.
    var conversationalIntent = conversationalIntentClassifier.classify(question);

    if (conversationalIntent.isPresent()) {
      return handleConversationalIntent(conversationalIntent.get());
    }

    // Detect new ticket intent. The check may call the model, so it runs once.
    if (mode == ChatMode.SUPPORT || isTicketRequest(question)) {
      log.info("Support intake started: mode={}", mode);
      return prepareIssueDraft(conversationId, question);
    }

    // Not a draft, conversational or ticket message: the caller answers it from the knowledge base.
    return null;
  }

  private boolean isDraftStatusQuestion(String question) {
    String normalized = question.toLowerCase(Locale.ROOT);

    return normalized.contains("status")
        && (normalized.contains("ticket") || normalized.contains("issue")
        || normalized.contains("draft") || normalized.contains("create"));
  }

  static boolean isExplicitApproval(String question) {

    // Punctuation and extra spaces are removed first, so "Yes, create it." matches "yes create it".
    String normalized = question.toLowerCase(Locale.ROOT)
        .replaceAll("[.!?,;:]+", " ")
        .replaceAll("\\s+", " ")
        .trim();

    // Words users reach for when they mean "create the ticket". They are listed here, otherwise
    // the LLM interpreter decides and can answer "still pending" instead.
    return normalized.matches("^(yes|yes please|approve|approved|create it|create the ticket|"
        + "create the issue|go ahead|proceed|looks good|confirmed|confirm|do it|submit|"
        + "submit it|submit the ticket|submit the issue|please submit|send it|"
        + "yes create it|yes create the ticket|yes create the issue|yes submit|"
        + "yes submit it|please create it|ok create it|okay create it|ok submit it|"
        + "okay submit it|yes go ahead|yes do it|yes proceed)$");
  }

  /** An edit that leaves the user ID out keeps the ID the draft already has. */
  private static AssistantResponse.IssueDraft keepUserId(AssistantResponse.IssueDraft updated,
      AssistantResponse.IssueDraft current) {

    if (updated.hasUserId()) {
      return updated;
    }

    return new AssistantResponse.IssueDraft(updated.summary(), updated.description(),
        current.userId());
  }

  private AssistantResponse pendingDraftResponse(String draftId, AssistantResponse.IssueDraft draft,
      String message) {

    return new AssistantResponse(AssistantResponse.ResponseType.APPROVAL_REQUIRED, message, draftId,
        draft);
  }

  private AssistantResponse.DraftActionResponse interpretDraftResponse(String question,
      AssistantResponse.IssueDraft currentDraft) {

    try {

      return utilityClient.prompt()
          .system(DRAFT_INTERPRETER_SYSTEM)
          .user(DRAFT_INTERPRETER_USER.formatted(
              currentDraft.summary(), currentDraft.description(), question))
          .call()
          .entity(AssistantResponse.DraftActionResponse.class);

    } catch (Exception ex) {

      log.error("Could not interpret draft response", ex);

      return new AssistantResponse.DraftActionResponse(AssistantResponse.DraftAction.KEEP_PENDING,
          "I couldn't interpret your response. " + "The draft remains pending.", null);
    }
  }

  /**
   * Only explicit ticket wording starts a draft. The model used to be asked too, and it answered
   * TICKET for plain questions such as "How do I request a laptop?", which then stuck in drafting.
   */
  private boolean isTicketRequest(String question) {
    return hasTicketKeywords(question);
  }

  /** Words that leave a draft that is still collecting details. */
  static boolean isCancelRequest(String question) {
    if (question == null) {
      return false;
    }

    String normalized = question.toLowerCase(Locale.ROOT)
        .replaceAll("[.!?,;:]+", " ")
        .replaceAll("\\s+", " ")
        .trim();

    return normalized.matches("^(cancel|cancel it|cancel the ticket|cancel the draft|"
        + "never mind|nevermind|forget it|ignore that|stop|no thanks)$");
  }

  /** Matches explicit ticket wording such as "support request", "IT ticket" or "create a ticket". */
  static boolean hasTicketKeywords(String question) {
    if (question == null) {
      return false;
    }

    String normalized = question.toLowerCase(Locale.ROOT);

    return normalized.matches("(?s).*\\b(support request|service desk|helpdesk|help desk|"
        + "it (ticket|issue|request|case)|(open|create|raise|log|submit|file) (a |an |the |my )?"
        + "(new )?(ticket|issue|support request|request)|ticket for|youtrack ticket|youtrack issue)\\b.*");
  }

  private AssistantResponse handleConversationalIntent(
      ConversationalIntentClassifier.Intent intent) {

    String message = switch (intent) {
      case GREETING -> "Hello! How can I help you today?";

      case THANKS -> "You're welcome! Happy to help.";

      case FAREWELL -> "Goodbye! Have a great day.";

      case ACKNOWLEDGMENT -> "Got it! Let me know if you need anything else.";
    };

    return new AssistantResponse(
        AssistantResponse.ResponseType.ANSWER,
        message,
        null,
        null
    );
  }
}
