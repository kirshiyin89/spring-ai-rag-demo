package com.ai.assistant.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import com.ai.assistant.service.chat.ChatMode;
import jakarta.validation.constraints.Size;

/**
 * Body of a chat request. The browser generates the conversation ID. {@code mode} is optional:
 * a request without it is a knowledge question ({@link ChatMode#DOCS}), so older widgets keep
 * working. An unknown mode value is rejected by Jackson with HTTP 400.
 */
public record ChatRequest(
    @NotBlank
    @Pattern(regexp = ChatRequest.UUID_PATTERN, message = "conversationId must be a UUID")
    String conversationId,

    @NotBlank
    @Size(max = ChatLimits.MAX_QUESTION_LENGTH)
    String question,

    ChatMode mode) {

  public ChatRequest {
    if (mode == null) {
      mode = ChatMode.DOCS;
    }
  }

  public ChatRequest(String conversationId, String question) {
    this(conversationId, question, ChatMode.DOCS);
  }

  static final String UUID_PATTERN =
      "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
}
