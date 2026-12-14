package com.ai.assistant.service.prompt;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PromptServiceValidationTest {

  @Test
  void userPromptMustKeepBothPlaceholders() {
    assertThatCode(() -> PromptService.validateUser(
        "Context: {context}\nQuestion: {query}")).doesNotThrowAnyException();

    assertThatThrownBy(() -> PromptService.validateUser("Question: {query}"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("{context}");

    assertThatThrownBy(() -> PromptService.validateUser("Context: {context}"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("{query}");
  }

  @Test
  void systemPromptCannotBeBlankOrTooLong() {
    assertThatThrownBy(() -> PromptService.validateSystem("   "))
        .isInstanceOf(IllegalArgumentException.class);

    String tooLong = "x".repeat(PromptService.MAX_PROMPT_CHARS + 1);
    assertThatThrownBy(() -> PromptService.validateSystem(tooLong))
        .isInstanceOf(IllegalArgumentException.class);

    assertThatCode(() -> PromptService.validateSystem("You help FinFlow staff."))
        .doesNotThrowAnyException();
  }
}
