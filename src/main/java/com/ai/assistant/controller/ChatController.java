package com.ai.assistant.controller;

import com.ai.assistant.persistence.Tenant;
import com.ai.assistant.service.AssistantResponse;
import com.ai.assistant.service.AssistantService;
import com.ai.assistant.service.CrawlAlreadyRunningException;
import com.ai.assistant.service.CrawlIngestionService;
import com.ai.assistant.service.CrawlIngestionService.CrawlSummary;
import com.ai.assistant.service.CrawlSiteUnavailableException;
import com.ai.assistant.service.PublicChatRateLimiter;
import com.ai.assistant.service.TenantService;
import com.ai.assistant.service.VectorStoreService;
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
  private final VectorStoreService vectorStoreService;
  private final TenantService tenantService;
  private final CrawlIngestionService crawlIngestionService;
  private final PublicChatRateLimiter rateLimiter;

  /**
   * Streams an employee's answer as server-sent events (token, done, error), the authenticated
   * counterpart of the public Brewly stream. The conversation is keyed by the user as well as the
   * tenant, so one employee cannot continue another employee's conversation.
   */
  @PostMapping(path = "stream", consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  public Flux<ServerSentEvent<PublicChatController.StreamChunk>> stream(
      @Valid @RequestBody PublicChatController.PublicChatRequest request,
      Authentication authentication) {

    String username = authentication.getName();

    if (!rateLimiter.tryAcquire("employee:" + username)) {
      throw new PublicChatController.RateLimitExceededException();
    }

    Tenant tenant = tenantService.resolveForUsername(username);
    String conversationKey = username + ":" + request.conversationId();

    // Drafts, approvals and ticket requests follow the same rules as the JSON endpoint. They are
    // checked first with the raw conversation ID, because drafts are stored per user and conversation.
    Object workflowResponse = assistantService.draftOrTicketResponse(
        request.conversationId(), request.question(), tenant);

    if (workflowResponse != null) {
      String reply = workflowResponse instanceof AssistantResponse assistantResponse
          ? formatResponse(assistantResponse)
          : workflowResponse.toString();

      return Flux.just(
          ServerSentEvent.builder(new PublicChatController.StreamChunk(reply)).event("token").build(),
          ServerSentEvent.builder(new PublicChatController.StreamChunk("")).event("done").build());
    }

    return assistantService.streamPublic(conversationKey, request.question(), tenant)
        .map(text -> ServerSentEvent.builder(
            new PublicChatController.StreamChunk(text)).event("token").build())
        .concatWith(Flux.just(ServerSentEvent.builder(
            new PublicChatController.StreamChunk("")).event("done").build()))
        .onErrorResume(e -> {
          log.warn("Streaming answer failed for {}", username, e);
          return Flux.just(ServerSentEvent.builder(new PublicChatController.StreamChunk(
                  "The answer could not be completed. Please try again."))
              .event("error")
              .build());
        });
  }

  // The stream endpoint answers as text/event-stream, so the error body sets its JSON type.
  @ExceptionHandler(PublicChatController.RateLimitExceededException.class)
  public ResponseEntity<Map<String, String>> rateLimited() {
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("error", "Too many questions in a short time. Please wait a moment."));
  }


  // Crawls one tenant's website, named by slug (for example ?tenant=brewly). The start URL
  // comes from that tenant's configuration, never from the request. Admin only.
  @PostMapping(path = "crawl")
  public CrawlSummary crawlWebsite(@RequestParam("tenant") String tenantSlug) {

    Tenant tenant = tenantService.resolveBySlug(tenantSlug);

    return crawlIngestionService.crawlWebsite(tenant);
  }

  @ExceptionHandler(CrawlSiteUnavailableException.class)
  public ResponseEntity<String> siteUnavailable(CrawlSiteUnavailableException exception) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(exception.getMessage());
  }

  @ExceptionHandler(CrawlAlreadyRunningException.class)
  public ResponseEntity<String> crawlAlreadyRunning(CrawlAlreadyRunningException exception) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(exception.getMessage());
  }

  @PostMapping(path = "load-vectors")
  public String loadVectors(Authentication authentication) {

    Tenant tenant = tenantService.resolveForUsername(authentication.getName());

    VectorStoreService.LoadResult result = vectorStoreService.loadDocuments(tenant);

    return "Documents loaded for tenant: " + tenant.getSlug()
        + " (indexed " + result.indexed() + ", updated " + result.updated()
        + ", skipped " + result.skipped() + ")";
  }

  @GetMapping("/rag")
  public String rag(@RequestParam String conversationId,
      @RequestParam @Size(max = PublicChatController.MAX_QUESTION_LENGTH) String question,
      Authentication authentication) {
    Tenant tenant = tenantService.resolveForUsername(authentication.getName());

    Object response = assistantService.chat(conversationId, question, tenant);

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