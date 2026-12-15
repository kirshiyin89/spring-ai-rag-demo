package com.ai.assistant.controller;

import com.ai.assistant.service.chat.AssistantService;
import com.ai.assistant.controller.dto.ChatRequest;
import com.ai.assistant.controller.dto.StreamChunk;
import com.ai.assistant.service.chat.ChatEvent;
import com.ai.assistant.service.chat.ChatRateLimiter;
import jakarta.validation.Valid;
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
   * {@code draft} when a ticket draft is waiting for approval, then {@code done}, or {@code error}
   * if the model fails midway. Conversation memory is keyed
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

    return assistantService.stream(request.conversationId(), request.question(), request.mode())
        .map(ChatController::toSse)
        .concatWith(Flux.just(event("done", new StreamChunk(""))))
        .onErrorResume(e -> {
          log.warn("Streaming answer failed for {}", username, e);
          return Flux.just(event("error", new StreamChunk(
              "The answer could not be completed. Please try again.")));
        });
  }

  private static ServerSentEvent<StreamChunk> toSse(ChatEvent chatEvent) {
    return switch (chatEvent) {
      case ChatEvent.Text text -> event("token", new StreamChunk(text.text()));
      case ChatEvent.DraftReady draft -> event("draft", new StreamChunk("", draft.draftId()));
    };
  }

  private static ServerSentEvent<StreamChunk> event(String name, StreamChunk chunk) {
    return ServerSentEvent.builder(chunk).event(name).build();
  }

  // The stream endpoint answers as text/event-stream, so the error body sets its JSON type.
  @ExceptionHandler(RateLimitExceededException.class)
  public ResponseEntity<Map<String, String>> rateLimited() {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("error", "Too many questions in a short time. Please wait a moment."));
  }

  /**
   * Plain (non-streaming) fallback that the chat widget uses when streaming is unavailable. The
   * question travels in the request body, not the URL, so it stays out of access logs. It shares
   * the stream endpoint's rate limit.
   */
  @PostMapping(path = "rag", consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.TEXT_PLAIN_VALUE)
  public String rag(@Valid @RequestBody ChatRequest request, Authentication authentication) {
    String username = authentication.getName();

    if (!rateLimiter.tryAcquire("employee:" + username)) {
      throw new RateLimitExceededException();
    }

    return assistantService.chat(request.conversationId(), request.question(), request.mode());
  }

  @GetMapping("/csrf")
  public Map<String, String> csrf(CsrfToken csrfToken) {
    return Map.of("token", csrfToken.getToken(), "headerName", csrfToken.getHeaderName());
  }
}