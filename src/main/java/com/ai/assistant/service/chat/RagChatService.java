package com.ai.assistant.service.chat;

import com.ai.assistant.service.prompt.PromptService;
import com.ai.assistant.service.rag.QueryCategoryService;
import com.ai.assistant.service.rag.RagAdvisorFactory;
import com.ai.assistant.service.support.ConversationKeys;
import com.ai.assistant.service.youtrack.TicketAuthorizationService;
import com.ai.assistant.service.youtrack.TicketContextService;
import com.ai.assistant.service.youtrack.TicketSourceRouter;

import com.ai.assistant.config.FinFlowProperties;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.preretrieval.query.transformation.CompressionQueryTransformer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Answers a knowledge question from the FinFlow documents (RAG).
 *
 * <p>The steps before the model call are plain Java: read the conversation memory, check ticket
 * access, look up any ticket IDs, turn a follow-up into a standalone question, and classify it.
 * Only then does the model answer, with the retrieved documents added by Spring AI's retrieval
 * advisor and the conversation added by the memory advisor.
 */
@Slf4j
@Service
public class RagChatService {

  /** Answers with conversation memory. */
  private final ChatClient chatClient;
  /** Answers without memory: clarifying questions and the admin "try it" console. */
  private final ChatClient utilityClient;
  private final ChatMemory chatMemory;
  private final QueryCategoryService queryCategoryService;
  private final CompressionQueryTransformer compressionQueryTransformer;
  private final RagAdvisorFactory ragAdvisorFactory;
  private final TicketSourceRouter ticketSourceRouter;
  private final TicketContextService ticketContextService;
  private final TicketAuthorizationService ticketAuthorizationService;
  private final PromptService promptService;
  private final FinFlowProperties properties;

  public RagChatService(ChatClient.Builder chatClientBuilder, ChatMemory chatMemory,
      QueryCategoryService queryCategoryService,
      CompressionQueryTransformer compressionQueryTransformer,
      RagAdvisorFactory ragAdvisorFactory,
      TicketSourceRouter ticketSourceRouter, TicketContextService ticketContextService,
      TicketAuthorizationService ticketAuthorizationService, PromptService promptService,
      FinFlowProperties properties) {

    this.chatMemory = chatMemory;
    this.queryCategoryService = queryCategoryService;
    this.compressionQueryTransformer = compressionQueryTransformer;
    this.ragAdvisorFactory = ragAdvisorFactory;
    this.ticketSourceRouter = ticketSourceRouter;
    this.ticketContextService = ticketContextService;
    this.ticketAuthorizationService = ticketAuthorizationService;
    this.promptService = promptService;
    this.properties = properties;

    this.utilityClient = chatClientBuilder.clone().build();
    this.chatClient = chatClientBuilder.defaultAdvisors(
        MessageChatMemoryAdvisor.builder(chatMemory).build()).build();
  }

  public String ask(String conversationId, String question) {
    PreparedAnswer prepared = prepare(conversationId, question);

    if (prepared.directAnswer() != null) {
      return prepared.directAnswer();
    }

    return prepared.promptSpec().call().content();
  }

  /**
   * Answers a question as a stream. The checks and the setup run immediately, so a refusal or
   * a missing setting still fails before any bytes are sent. Only the final model answer arrives
   * as a stream of text chunks.
   *
   * <p>The memory advisor saves the full reply when the stream completes, so a dropped
   * connection cannot leave a half-written answer in the conversation history.
   */
  public Flux<String> stream(String conversationId, String question) {
    PreparedAnswer prepared = prepare(conversationId, question);

    if (prepared.directAnswer() != null) {
      return Flux.just(prepared.directAnswer());
    }

    return prepared.promptSpec().stream().content();
  }

  /**
   * Admin "try it": answers one question with draft prompts, without saving them. The retrieval
   * matches the live chat, but there is no memory, no ticket routing and no classification, so
   * the trial leaves no trace in a conversation.
   */
  public String trial(String question, String systemPrompt, String userPrompt) {
    return utilityClient.prompt()
        .system(systemPrompt)
        .user(question)
        .advisors(ragAdvisorFactory.forUserPrompt(userPrompt))
        .call()
        .content();
  }

  /**
   * Adds a screenshot analysis to the conversation, so the next question can refer to it ("what
   * does that error mean?").
   */
  public void rememberImageAnalysis(String conversationId, String question, String analysis) {
    String userMessage = (question == null || question.isBlank())
        ? "The employee uploaded a screenshot for analysis."
        : "The employee uploaded a screenshot and asked: " + question;

    String assistantMessage = """
        Screenshot analysis (AI-generated, not independently verified):

        %s
        """.formatted(analysis);

    chatMemory.add(
        ConversationKeys.memoryId(conversationId),
        List.of(new UserMessage(userMessage), new AssistantMessage(assistantMessage)));

    log.info("Image analysis added to conversation memory: {}", conversationId);
  }

  /**
   * Runs every step before the final model call. Returns either a finished answer (for example a
   * clarification or out-of-scope reply) or a prompt ready to send to the model. The plain and
   * streaming paths both use this, so their rules cannot drift apart.
   */
  private PreparedAnswer prepare(String conversationId, String question) {
    String memoryId = ConversationKeys.memoryId(conversationId);

    List<Message> history = chatMemory.get(memoryId);
    log.info("History messages: {}", history.size());
    log.info("Original question: {}", question);

    // Only a ticket from a known source needs authorization. Strings such as "UTF-8" also match
    // the ticket pattern, but they are routed as UNKNOWN and must not be refused.
    boolean mentionsTicket = ticketSourceRouter.routeAll(question).stream()
        .anyMatch(route -> route.source() == TicketSourceRouter.TicketSource.YOUTRACK);

    // Check authorization before retrieving ticket information.
    if (mentionsTicket) {
      Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

      if (!ticketAuthorizationService.canReadTickets(authentication)) {
        return PreparedAnswer.direct("You are not authorized to access ticket information.");
      }
    }

    String ticketContext = ticketContextService.contextFor(question);

    String standaloneQuestion = question;

    if (!history.isEmpty()) {
      Query queryWithHistory = Query.builder().text(question).history(history).build();

      standaloneQuestion = compressionQueryTransformer.transform(queryWithHistory).text();
    }

    String category = queryCategoryService.classify(standaloneQuestion);
    log.info("Classified category: {}", category);

    if ("CLARIFY".equalsIgnoreCase(category) && ticketContext.isBlank()) {
      return PreparedAnswer.direct(clarify(question));
    }

    if ("NONE".equalsIgnoreCase(category)) {
      return PreparedAnswer.direct(properties.outOfScopeMessage());
    }

    String userMessage = standaloneQuestion;

    if (!ticketContext.isBlank()) {
      userMessage += """

          Retrieved ticket information:
          Use the following results as factual context.
          If a ticket lookup failed, report that clearly.
          Do not invent ticket details.

          """ + ticketContext;
    }

    // The persona: prompts/system.st, or the version an admin saved in the console.
    // No Spring AI tools: ticket IDs are looked up in YouTrack by Java routing above.
    var promptSpec = chatClient.prompt().system(promptService.systemPrompt()).user(userMessage);

    return PreparedAnswer.model(promptSpec
        .advisors(ragAdvisorFactory.forCurrentPrompt())
        .advisors(advisorSpec -> advisorSpec.param(ChatMemory.CONVERSATION_ID, memoryId)));
  }

  private String clarify(String question) {
    return Objects.requireNonNull(
        utilityClient.prompt().system(promptService.clarificationPrompt())
            .user(question).call().content()
    ).trim();
  }

  /**
   * Either a finished answer, or a prompt that still needs the model. Exactly one of the two
   * fields is set.
   */
  private record PreparedAnswer(String directAnswer, ChatClient.ChatClientRequestSpec promptSpec) {

    static PreparedAnswer direct(String answer) {
      return new PreparedAnswer(answer, null);
    }

    static PreparedAnswer model(ChatClient.ChatClientRequestSpec promptSpec) {
      return new PreparedAnswer(null, promptSpec);
    }
  }
}
