package com.ai.assistant.service.chat;

import com.ai.assistant.service.draft.IssueDraftWorkflow;
import com.ai.assistant.service.support.AssistantResponse;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * The entry point of a chat message. A message first goes to the ticket-drafting workflow, which
 * answers when the employee is in the middle of a ticket, says hello, or asks for a new ticket.
 * Everything else is a knowledge question and goes to the RAG path.
 *
 * <p>In {@link ChatMode#SUPPORT} the workflow also takes every new question, so the support
 * intake starts at once.
 */
@Service
@RequiredArgsConstructor
public class AssistantService {

  private final IssueDraftWorkflow issueDraftWorkflow;
  private final RagChatService ragChatService;
  private final AssistantResponseFormatter formatter;

  /** Answers a knowledge-mode message as one piece of text. */
  public String chat(String conversationId, String question) {
    return chat(conversationId, question, ChatMode.DOCS);
  }

  /** Answers a message as one piece of text, routed by the given mode. */
  public String chat(String conversationId, String question, ChatMode mode) {
    return issueDraftWorkflow.respond(conversationId, question, mode)
        .map(formatter::format)
        .orElseGet(() -> ragChatService.ask(conversationId, question));
  }

  /** Answers a knowledge-mode message as a stream of events. */
  public Flux<ChatEvent> stream(String conversationId, String question) {
    return stream(conversationId, question, ChatMode.DOCS);
  }

  /**
   * Answers a message as a stream of events. A workflow answer arrives as one text event, followed
   * by a {@link ChatEvent.DraftReady} event when a draft now needs approval. A knowledge answer
   * arrives as the model writes it.
   */
  public Flux<ChatEvent> stream(String conversationId, String question, ChatMode mode) {
    return issueDraftWorkflow.respond(conversationId, question, mode)
        .map(this::workflowEvents)
        .orElseGet(() -> ragChatService.stream(conversationId, question)
            .map(ChatEvent.Text::new));
  }

  private Flux<ChatEvent> workflowEvents(AssistantResponse response) {
    Flux<ChatEvent> text = Flux.just(new ChatEvent.Text(formatter.format(response)));

    if (response.type() == AssistantResponse.ResponseType.APPROVAL_REQUIRED
        && response.draftId() != null) {
      return text.concatWith(Flux.just(new ChatEvent.DraftReady(response.draftId())));
    }

    return text;
  }
}
