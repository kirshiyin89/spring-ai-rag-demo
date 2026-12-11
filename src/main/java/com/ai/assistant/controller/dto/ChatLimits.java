package com.ai.assistant.controller.dto;

/** Input limits shared by every endpoint that accepts a question (chat, image, voice, admin). */
public final class ChatLimits {

  public static final int MAX_QUESTION_LENGTH = 500;

  private ChatLimits() {
  }
}
