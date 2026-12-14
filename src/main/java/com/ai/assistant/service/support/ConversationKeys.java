package com.ai.assistant.service.support;

/**
 * The key under which a conversation is stored in chat memory: the signed-in user plus the
 * conversation ID from the browser. Every feature (chat, streaming, screenshots, ticket drafts)
 * uses this one key, so one employee can never read or continue another employee's conversation.
 */
public final class ConversationKeys {

  private ConversationKeys() {
  }

  public static String memoryId(String conversationId) {
    if (conversationId == null || conversationId.isBlank()) {
      throw new IllegalArgumentException("Conversation ID cannot be empty");
    }

    return CurrentUser.requireUsername() + ":" + conversationId;
  }
}
