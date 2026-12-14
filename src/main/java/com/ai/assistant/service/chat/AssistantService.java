package com.ai.assistant.service.chat;

import com.ai.assistant.service.draft.IssueDraftWorkflow;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * The entry point of a chat message. A message first goes to the ticket-drafting workflow, which
 * answers when the employee is in the middle of a ticket, says hello, or asks for a new ticket.
 * Everything else is a knowledge question and goes to the RAG path.
 */
@Service
@RequiredArgsConstructor
public class AssistantService {

  private final IssueDraftWorkflow issueDraftWorkflow;
  private final RagChatService ragChatService;
  private final AssistantResponseFormatter formatter;

  /** Answers a message as one piece of text. */
  public String chat(String conversationId, String question) {
    return issueDraftWorkflow.respond(conversationId, question)
        .map(formatter::format)
        .orElseGet(() -> ragChatService.ask(conversationId, question));
  }

  /**
   * Answers a message as a stream of text chunks. The workflow answer is a single chunk; a
   * knowledge answer arrives as the model writes it.
   */
  public Flux<String> stream(String conversationId, String question) {
    return issueDraftWorkflow.respond(conversationId, question)
        .map(formatter::format)
        .map(Flux::just)
        .orElseGet(() -> ragChatService.stream(conversationId, question));
  }
}
