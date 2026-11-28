package com.ai.assistant.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TenantPromptValidationTest {

  @Test
  void userPromptMustKeepBothPlaceholders() {
    assertThatCode(() -> TenantPromptService.validateUser(
        "Context: {context}\nQuestion: {query}")).doesNotThrowAnyException();

    assertThatThrownBy(() -> TenantPromptService.validateUser("Question: {query}"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("{context}");

    assertThatThrownBy(() -> TenantPromptService.validateUser("Context: {context}"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("{query}");
  }

  @Test
  void systemPromptCannotBeBlankOrTooLong() {
    assertThatThrownBy(() -> TenantPromptService.validateSystem("   "))
        .isInstanceOf(IllegalArgumentException.class);

    String tooLong = "x".repeat(TenantPromptService.MAX_PROMPT_CHARS + 1);
    assertThatThrownBy(() -> TenantPromptService.validateSystem(tooLong))
        .isInstanceOf(IllegalArgumentException.class);

    assertThatCode(() -> TenantPromptService.validateSystem("You help FinFlow staff."))
        .doesNotThrowAnyException();
  }
}
