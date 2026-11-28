package com.ai.assistant.service;

import com.ai.assistant.persistence.Tenant;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.generation.augmentation.ContextualQueryAugmenter;
import org.springframework.ai.rag.preretrieval.query.expansion.QueryExpander;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/**
 * Builds the retrieval advisor for a tenant's user prompt.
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
  private final String defaultUserPrompt;
  private final Map<String, RetrievalAugmentationAdvisor> advisorsByPrompt =
      new ConcurrentHashMap<>();

  public RagAdvisorFactory(
      @Qualifier("loggingQueryExpander") QueryExpander queryExpander,
      VectorStoreDocumentRetriever retriever,
      KeywordOverlapDocumentPostProcessor postProcessor,
      @Value("classpath:/prompts/user-prompt.st") Resource defaultPromptResource) {
    this.queryExpander = queryExpander;
    this.retriever = retriever;
    this.postProcessor = postProcessor;
    this.defaultUserPrompt = read(defaultPromptResource);
  }

  /** The shared retrieval prompt that tenants without their own prompt use. */
  public String defaultUserPrompt() {
    return defaultUserPrompt;
  }

  /** The tenant's own user prompt, or the shared default when it has none. */
  public String effectiveUserPrompt(Tenant tenant) {
    String own = tenant.getUserPrompt();
    return own == null || own.isBlank() ? defaultUserPrompt : own.strip();
  }

  /** The retrieval advisor for a tenant, built with that tenant's prompt. */
  public RetrievalAugmentationAdvisor forTenant(Tenant tenant) {
    return forUserPrompt(effectiveUserPrompt(tenant));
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

  private static String read(Resource resource) {
    try (InputStream inputStream = resource.getInputStream()) {
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read the default user prompt", exception);
    }
  }
}
