package com.ai.assistant.controller.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Payload of one SSE event. Wrapping the text in JSON keeps newlines inside the event intact.
 * {@code draftId} is only set on the {@code draft} event, which tells the widget that a ticket
 * draft is waiting for approval.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record StreamChunk(String text, String draftId) {

  public StreamChunk(String text) {
    this(text, null);
  }
}
