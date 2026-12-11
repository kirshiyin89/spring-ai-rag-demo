package com.ai.assistant.controller.dto;

/** Payload of one SSE event. Wrapping the text in JSON keeps newlines inside the event intact. */
public record StreamChunk(String text) {
}
