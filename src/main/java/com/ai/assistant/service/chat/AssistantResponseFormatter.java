package com.ai.assistant.service.chat;

import com.ai.assistant.service.support.AssistantResponse;

import org.springframework.stereotype.Component;

/** Turns a structured {@link AssistantResponse} into the Markdown text shown in the chat. */
@Component
public class AssistantResponseFormatter {

  public String format(AssistantResponse response) {
    if (response.type() == AssistantResponse.ResponseType.APPROVAL_REQUIRED
        && response.draft() != null) {

      return """
          %s

          **Summary:** %s

          **Description:**
          %s
          """.formatted(response.message(), response.draft().summary(),
          response.draft().description());
    }

    return response.message();
  }
}
