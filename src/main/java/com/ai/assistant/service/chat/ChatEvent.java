package com.ai.assistant.service.chat;

/** One step of a streamed answer: a piece of text, or the notice that a draft awaits approval. */
public sealed interface ChatEvent permits ChatEvent.Text, ChatEvent.DraftReady {

  record Text(String text) implements ChatEvent {
  }

  record DraftReady(String draftId) implements ChatEvent {
  }
}
