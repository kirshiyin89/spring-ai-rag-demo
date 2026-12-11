package com.ai.assistant.controller;

import com.ai.assistant.service.AssistantResponse;
import com.ai.assistant.service.AssistantService;
import com.ai.assistant.controller.dto.ChatLimits;
import com.ai.assistant.controller.dto.ChatRequest;
import com.ai.assistant.controller.dto.StreamChunk;
import com.ai.assistant.service.ChatRateLimiter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@Slf4j
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

  private final AssistantService assistantService;
  private final ChatRateLimiter rateLimiter;

  /**
   * Streams an employee's answer as server-sent events: {@code token} for each piece of text,
   * then {@code done}, or {@code error} if the model fails midway. Conversation memory is keyed
   * by the signed-in user as well as the conversation ID, so one employee cannot continue
   * another employee's conversation.
   */
  @PostMapping(path = "stream", consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public Flux<ServerSentEvent<StreamChunk>> stream(
      @Valid @RequestBody ChatRequest request,
      Authentication authentication) {

    String username = authentication.getName();

    if (!rateLimiter.tryAcquire("employee:" + username)) {
      throw new RateLimitExceededException();
    }

    // Drafts, approvals and ticket requests follow the same rules as the plain endpoint, and are
    // checked first.
    Object workflowResponse = assistantService.draftOrTicketResponse(
        request.conversationId(), request.question());

    if (workflowResponse != null) {
      String reply = workflowResponse instanceof AssistantResponse assistantResponse
          ? formatResponse(assistantResponse)
          : workflowResponse.toString();

      return Flux.just(
          ServerSentEvent.builder(new StreamChunk(reply)).event("token").build(),
          ServerSentEvent.builder(new StreamChunk("")).event("done").build());
    }

    return assistantService.streamAnswer(request.conversationId(), request.question())
        .map(text -> ServerSentEvent.builder(
            new StreamChunk(text)).event("token").build())
        .concatWith(Flux.just(ServerSentEvent.builder(
            new StreamChunk("")).event("done").build()))
        .onErrorResume(e -> {
          log.warn("Streaming answer failed for {}", username, e);
          return Flux.just(ServerSentEvent.builder(new StreamChunk(
                  "The answer could not be completed. Please try again."))
              .event("error")
              .build());
        });
  }

  // The stream endpoint answers as text/event-stream, so the error body sets its JSON type.
  @ExceptionHandler(RateLimitExceededException.class)
  public ResponseEntity<Map<String, String>> rateLimited() {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("error", "Too many questions in a short time. Please wait a moment."));
  }


  /** Plain (non-streaming) fallback that the chat widget uses when streaming is unavailable. */
  @GetMapping("/rag")
  public String rag(@RequestParam String conversationId,
      @RequestParam @Size(max = ChatLimits.MAX_QUESTION_LENGTH) String question,
      Authentication authentication) {
    Object response = assistantService.chat(conversationId, question);

    if (response instanceof AssistantResponse assistantResponse) {
      return formatResponse(assistantResponse);
    }

    return response.toString();
  }

  private String formatResponse(AssistantResponse response) {

    if (response.type() == AssistantResponse.ResponseType.CLARIFICATION) {
      return response.message();
    }

    if (response.type() == AssistantResponse.ResponseType.APPROVAL_REQUIRED
        && response.draft() != null) {

      return """
          %s
          
          **Summary:** %s
          
          **Description:**
          %s
          """.formatted(response.message(), response.draft().summary(),
          response.draft().description());
    }

    return response.message();
  }

  @GetMapping("/csrf")
  public Map<String, String> csrf(CsrfToken csrfToken) {
    return Map.of("token", csrfToken.getToken(), "headerName", csrfToken.getHeaderName());
  }
}