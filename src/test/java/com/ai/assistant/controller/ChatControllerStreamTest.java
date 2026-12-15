package com.ai.assistant.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ai.assistant.controller.dto.ChatRequest;
import com.ai.assistant.controller.dto.StreamChunk;
import com.ai.assistant.service.chat.AssistantService;
import com.ai.assistant.service.chat.ChatEvent;
import com.ai.assistant.service.chat.ChatMode;
import com.ai.assistant.service.chat.ChatRateLimiter;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import reactor.core.publisher.Flux;

/**
 * The streaming contract of {@code POST /api/chat/stream}: which events the browser receives.
 * MockMvc cannot reliably read async streams, so the event mapping is tested on the returned
 * Flux directly, and the error responses through a standalone MockMvc.
 */
class ChatControllerStreamTest {

  private static final String CONVERSATION_ID = "3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f";

  private final AssistantService assistantService = mock(AssistantService.class);
  private final ChatRateLimiter rateLimiter = mock(ChatRateLimiter.class);
  private final ChatController controller = new ChatController(assistantService, rateLimiter);

  private final Authentication alice = new TestingAuthenticationToken("alice", "n/a", "ROLE_USER");
  private final ChatRequest request = new ChatRequest(CONVERSATION_ID, "How do I get VPN access?");

  ChatControllerStreamTest() {
    when(rateLimiter.tryAcquire(anyString())).thenReturn(true);
  }

  @Test
  void emitsEachChunkAsATokenThenDone() {
    when(assistantService.stream(CONVERSATION_ID, request.question(), ChatMode.DOCS))
        .thenReturn(Flux.just(new ChatEvent.Text("Open the "), new ChatEvent.Text("VPN client.")));

    List<ServerSentEvent<StreamChunk>> events = controller.stream(request, alice)
        .collectList().block();

    assertThat(events).extracting(ServerSentEvent::event).containsExactly("token", "token", "done");
    assertThat(events.get(0).data().text()).isEqualTo("Open the ");
    assertThat(events.get(1).data().text()).isEqualTo("VPN client.");
    assertThat(events.get(2).data().text()).isEmpty();
  }

  @Test
  void announcesAPendingDraftWithADraftEventAfterItsText() {
    when(assistantService.stream(CONVERSATION_ID, "My VPN keeps dropping", ChatMode.SUPPORT))
        .thenReturn(Flux.just(new ChatEvent.Text("Review the draft."),
            new ChatEvent.DraftReady("draft-42")));

    var supportRequest = new ChatRequest(CONVERSATION_ID, "My VPN keeps dropping", ChatMode.SUPPORT);
    List<ServerSentEvent<StreamChunk>> events = controller.stream(supportRequest, alice)
        .collectList().block();

    assertThat(events).extracting(ServerSentEvent::event)
        .containsExactly("token", "draft", "done");
    assertThat(events.get(1).data().draftId()).isEqualTo("draft-42");
    assertThat(events.get(1).data().text()).isEmpty();
  }

  @Test
  void aRequestWithoutAModeIsAKnowledgeQuestion() {
    assertThat(new ChatRequest(CONVERSATION_ID, "How do I get VPN access?").mode())
        .isEqualTo(ChatMode.DOCS);
  }

  @Test
  void endsWithAnErrorEventInsteadOfDoneWhenTheModelFails() {
    when(assistantService.stream(CONVERSATION_ID, request.question(), ChatMode.DOCS))
        .thenReturn(Flux.concat(Flux.just(new ChatEvent.Text("Partial ")),
            Flux.error(new IllegalStateException("internal detail"))));

    List<ServerSentEvent<StreamChunk>> events = controller.stream(request, alice)
        .collectList().block();

    assertThat(events).extracting(ServerSentEvent::event).containsExactly("token", "error");
    // The browser gets a safe message, never the internal exception text.
    assertThat(events.get(1).data().text())
        .isEqualTo("The answer could not be completed. Please try again.")
        .doesNotContain("internal detail");
  }

  @Test
  void limitsEachEmployeeSeparately() {
    when(rateLimiter.tryAcquire("employee:alice")).thenReturn(false);

    assertThatThrownBy(() -> controller.stream(request, alice))
        .isInstanceOf(RateLimitExceededException.class);
  }

  @Test
  void answersTooManyQuestionsWithJsonEvenThoughTheEndpointStreams() throws Exception {
    when(rateLimiter.tryAcquire(anyString())).thenReturn(false);
    MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

    mockMvc.perform(post("/api/chat/stream")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .principal(alice)
            .content("{\"conversationId\": \"%s\", \"question\": \"Hello?\"}"
                .formatted(CONVERSATION_ID)))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/json"))
        .andExpect(jsonPath("$.error").exists());
  }

  @Test
  void theFallbackAnswersWithTheModelTextFromTheRequestBody() {
    when(assistantService.chat(CONVERSATION_ID, request.question(), ChatMode.DOCS))
        .thenReturn("Use the VPN.");

    assertThat(controller.rag(request, alice)).isEqualTo("Use the VPN.");
  }

  @Test
  void theFallbackSharesTheStreamRateLimit() {
    when(rateLimiter.tryAcquire("employee:alice")).thenReturn(false);

    assertThatThrownBy(() -> controller.rag(request, alice))
        .isInstanceOf(RateLimitExceededException.class);
  }
}
