package com.ai.assistant.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Body of a streaming chat request. The browser generates the conversation ID. */
public record ChatRequest(
    @NotBlank
    @Pattern(regexp = ChatRequest.UUID_PATTERN, message = "conversationId must be a UUID")
    String conversationId,

    @NotBlank
    @Size(max = ChatLimits.MAX_QUESTION_LENGTH)
    String question) {

  static final String UUID_PATTERN =
      "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
}
