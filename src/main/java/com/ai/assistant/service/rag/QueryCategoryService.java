package com.ai.assistant.service.rag;

import com.ai.assistant.service.prompt.PromptService;

import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class QueryCategoryService {

  private final ChatClient chatClient;
  private final PromptService promptService;

  /**
   * Classifies a question with the classifier prompt (prompts/classifier.st). The prompt lists
   * the categories, plus CLARIFY (too vague to answer) and NONE (not about FinFlow).
   */
  public String classify(String question) {
    return Objects.requireNonNull(
        chatClient.prompt()
            .system(promptService.classifierPrompt())
            .user(question)
            .call()
            .content()
    ).trim();
  }
}
