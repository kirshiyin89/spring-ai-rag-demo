package com.ai.assistant.service.chat;

import com.ai.assistant.service.prompt.PromptService;
import com.ai.assistant.service.rag.QueryCategoryService;
import com.ai.assistant.service.youtrack.TicketAuthorizationService;
import com.ai.assistant.service.youtrack.TicketContextService;
import com.ai.assistant.service.youtrack.TicketSourceRouter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ai.assistant.config.FinFlowProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The decisions the assistant makes before it calls the model: out-of-scope questions, vague
 * questions, and which conversation memory a question belongs to.
 */
class RagChatServiceTest {

  private static final String OUT_OF_SCOPE = "I can only help with FinFlow topics.";

  private ChatMemory chatMemory;
  private QueryCategoryService categoryService;
  private PromptService promptService;
  private ChatClient modelClient;
  private ChatClient.ChatClientRequestSpec spec;

  @BeforeEach
  void setUp() {
    signIn("alice");

    chatMemory = mock(ChatMemory.class);
    when(chatMemory.get(anyString())).thenReturn(List.of());

    categoryService = mock(QueryCategoryService.class);
    promptService = mock(PromptService.class);

    modelClient = mock(ChatClient.class);
    spec = mock(ChatClient.ChatClientRequestSpec.class);
    ChatClient.CallResponseSpec call = mock(ChatClient.CallResponseSpec.class);
    when(modelClient.prompt()).thenReturn(spec);
    when(spec.system(anyString())).thenReturn(spec);
    when(spec.user(anyString())).thenReturn(spec);
    when(spec.call()).thenReturn(call);
    when(call.content()).thenReturn("Which laptop do you mean?");
  }

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void answersWithTheConfiguredMessageWhenTheQuestionIsOutOfScope() {
    when(categoryService.classify(anyString())).thenReturn("NONE");

    String answer = service().ask("conv-1", "Who won the match?");

    assertThat(answer).isEqualTo(OUT_OF_SCOPE);
  }

  @Test
  void clarifiesWithTheClarificationPrompt() {
    when(categoryService.classify(anyString())).thenReturn("CLARIFY");
    when(promptService.clarificationPrompt()).thenReturn("Ask one question about the laptop.");

    String answer = service().ask("conv-1", "Tell me about it");

    assertThat(answer).isEqualTo("Which laptop do you mean?");
    verify(spec).system(eq("Ask one question about the laptop."));
  }

  @Test
  void keepsEachEmployeesConversationInTheirOwnMemory() {
    when(categoryService.classify(anyString())).thenReturn("NONE");
    RagChatService service = service();

    service.ask("conv-1", "Hello?");
    verify(chatMemory).get("alice:conv-1");

    // Another employee uses the same conversation ID and must not reach Alice's memory.
    signIn("bob");
    service.ask("conv-1", "Hello?");
    verify(chatMemory).get("bob:conv-1");
  }

  @Test
  void rememberedScreenshotsUseTheSameMemoryKeyAsChat() {
    service().rememberImageAnalysis("conv-1", "What is this error?", "Account is locked");

    verify(chatMemory).add(eq("alice:conv-1"), any(List.class));
  }

  @Test
  void rejectsAMissingConversationId() {
    assertThatThrownBy(() -> service().ask(" ", "Hello?"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static void signIn(String username) {
    TestingAuthenticationToken authentication =
        new TestingAuthenticationToken(username, "n/a", "ROLE_USER");
    authentication.setAuthenticated(true);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @Test
  void doesNotRefuseQuestionsThatOnlyLookLikeTicketIds() {
    when(categoryService.classify(anyString())).thenReturn("NONE");
    TicketAuthorizationService authorization = mock(TicketAuthorizationService.class);
    when(authorization.canReadTickets(any())).thenReturn(false);

    String answer = service(new TicketSourceRouter(), authorization)
        .ask("conv-1", "What is UTF-8 encoding?");

    assertThat(answer).isEqualTo(OUT_OF_SCOPE);
  }

  @Test
  void refusesAYouTrackTicketWhenTheEmployeeCannotReadTickets() {
    TicketAuthorizationService authorization = mock(TicketAuthorizationService.class);
    when(authorization.canReadTickets(any())).thenReturn(false);

    String answer = service(new TicketSourceRouter(), authorization)
        .ask("conv-1", "What is the status of DEMO-1?");

    assertThat(answer).isEqualTo("You are not authorized to access ticket information.");
  }

  private RagChatService service() {
    return service(mock(TicketSourceRouter.class), null);
  }

  private RagChatService service(TicketSourceRouter ticketSourceRouter,
      TicketAuthorizationService ticketAuthorizationService) {
    ChatClient.Builder builder = mock(ChatClient.Builder.class);
    ChatClient.Builder clone = mock(ChatClient.Builder.class);
    when(builder.clone()).thenReturn(clone);
    when(clone.build()).thenReturn(modelClient);
    when(builder.defaultAdvisors(any(Advisor[].class))).thenReturn(builder);
    when(builder.build()).thenReturn(modelClient);

    TicketContextService ticketContextService = mock(TicketContextService.class);
    when(ticketContextService.contextFor(anyString())).thenReturn("");

    return new RagChatService(
        builder,
        chatMemory,
        categoryService,
        null, // compressionQueryTransformer: only used when the conversation has history
        null, // ragAdvisorFactory: reached only when the model answers
        ticketSourceRouter,
        ticketContextService,
        ticketAuthorizationService,
        promptService,
        new FinFlowProperties("onboarding", "internal-documentation", OUT_OF_SCOPE, Map.of())
    );
  }
}
