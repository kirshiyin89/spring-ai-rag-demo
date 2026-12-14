package com.ai.assistant.service.rag;

import com.ai.assistant.service.prompt.PromptService;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.preretrieval.query.expansion.QueryExpander;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * Builds the retrieval advisor for the current user prompt.
 *
 * <p>Spring AI fixes the prompt template when the advisor is built, so each distinct prompt needs
 * its own advisor. Advisors are cached by prompt text. Prompts change rarely, so the cache stays
 * small; when it is full it is emptied, and the next request rebuilds what it needs.
 */
@Component
public class RagAdvisorFactory {

  private static final int MAX_CACHED_PROMPTS = 100;

  private final QueryExpander queryExpander;
  private final VectorStoreDocumentRetriever retriever;
  private final KeywordOverlapDocumentPostProcessor postProcessor;
  private final PromptService promptService;
  private final Map<String, RetrievalAugmentationAdvisor> advisorsByPrompt =
      new ConcurrentHashMap<>();

  public RagAdvisorFactory(
      @Qualifier("loggingQueryExpander") QueryExpander queryExpander,
      VectorStoreDocumentRetriever retriever,
      KeywordOverlapDocumentPostProcessor postProcessor,
      PromptService promptService) {
    this.queryExpander = queryExpander;
    this.retriever = retriever;
    this.postProcessor = postProcessor;
    this.promptService = promptService;
  }

  /** The retrieval advisor for the user prompt in effect now (the admin's, or the default). */
  public RetrievalAugmentationAdvisor forCurrentPrompt() {
    return forUserPrompt(promptService.userPrompt());
  }

  /** @param userPrompt the retrieval prompt with {context} and {query}; never null */
  public RetrievalAugmentationAdvisor forUserPrompt(String userPrompt) {
    if (advisorsByPrompt.size() >= MAX_CACHED_PROMPTS && !advisorsByPrompt.containsKey(userPrompt)) {
      advisorsByPrompt.clear();
    }
    return advisorsByPrompt.computeIfAbsent(userPrompt, this::build);
  }

  private RetrievalAugmentationAdvisor build(String userPrompt) {
    ContextualQueryAugmenter queryAugmenter = ContextualQueryAugmenter.builder()
        .allowEmptyContext(true)
        .promptTemplate(new PromptTemplate(userPrompt))
        .build();

    return RetrievalAugmentationAdvisor.builder()
        .queryExpander(queryExpander)
        .documentRetriever(retriever)
        .documentPostProcessors(postProcessor)
        .queryAugmenter(queryAugmenter)
        .build();
  }
}
