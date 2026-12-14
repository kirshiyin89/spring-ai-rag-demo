package com.ai.assistant.service.rag;

import com.ai.assistant.service.prompt.PromptService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class QueryCategoryServiceTest {

  @Test
  void classifiesWithTheClassifierPromptAndTrimsTheAnswer() {
    ChatClient chatClient = mock(ChatClient.class);
    ChatClient.ChatClientRequestSpec spec = mock(ChatClient.ChatClientRequestSpec.class);
    ChatClient.CallResponseSpec call = mock(ChatClient.CallResponseSpec.class);
    when(chatClient.prompt()).thenReturn(spec);
    when(spec.system(anyString())).thenReturn(spec);
    when(spec.user(anyString())).thenReturn(spec);
    when(spec.call()).thenReturn(call);
    when(call.content()).thenReturn(" access ");

    PromptService promptService = mock(PromptService.class);
    when(promptService.classifierPrompt()).thenReturn("Classify into access or NONE.");

    String category = new QueryCategoryService(chatClient, promptService).classify("Q?");

    assertThat(category).isEqualTo("access");
    verify(spec).system(eq("Classify into access or NONE."));
  }
}
