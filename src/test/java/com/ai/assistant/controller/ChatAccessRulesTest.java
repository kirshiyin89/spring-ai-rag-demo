package com.ai.assistant.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ai.assistant.config.SecurityAccountsProperties;
import com.ai.assistant.config.SecurityConfig;
import com.ai.assistant.service.chat.AssistantService;
import com.ai.assistant.service.chat.ChatRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Who may call the chat endpoints, checked against the real security rules. The chat services
 * are mocked, so these tests need no database, model or YouTrack.
 *
 * <p>The accounts configuration is bound at startup and needs values, so dummy ones are set here.
 */
@WebMvcTest(controllers = ChatController.class)
@Import({SecurityConfig.class, ChatAccessRulesTest.WebSecurityTestConfig.class})
@TestPropertySource(properties = {
    "ADMIN_USERNAME=admin-test",
    "ADMIN_PASSWORD=admin-test-password",
    "IT_SUPPORT_USERNAME=support-test",
    "IT_SUPPORT_PASSWORD=support-test-password",
    "IT_ADMIN_USERNAME=itadmin-test",
    "IT_ADMIN_PASSWORD=itadmin-test-password",
    "GROQ_API_KEY=test-key",
    "MCP_SHARED_SECRET=test-secret"
})
class ChatAccessRulesTest {

  private static final String CONVERSATION_ID = "3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f";
  private static final String QUESTION_JSON =
      "{\"conversationId\": \"" + CONVERSATION_ID + "\", \"question\": \"How do I get VPN?\"}";

  @Autowired
  private MockMvc mockMvc;

  @MockitoBean
  private AssistantService assistantService;

  @MockitoBean
  private ChatRateLimiter rateLimiter;

  @BeforeEach
  void allowRequestsThroughTheRateLimit() {
    when(rateLimiter.tryAcquire(anyString())).thenReturn(true);
  }

  /**
   * The web slice does not switch on web security, and it does not bind the accounts properties
   * that the user store is built from, so the test enables both.
   */
  @TestConfiguration
  @EnableWebSecurity
  @EnableConfigurationProperties(SecurityAccountsProperties.class)
  static class WebSecurityTestConfig {
  }

  @Test
  void anonymousClientsCannotAskTheFallbackQuestion() throws Exception {
    mockMvc.perform(post("/api/chat/rag")
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(QUESTION_JSON))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void anonymousClientsCannotStream() throws Exception {
    mockMvc.perform(post("/api/chat/stream")
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(QUESTION_JSON))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void anonymousClientsCannotFetchACsrfToken() throws Exception {
    mockMvc.perform(get("/api/chat/csrf"))
        .andExpect(status().isUnauthorized());
  }

  @ParameterizedTest
  @ValueSource(strings = {"USER", "IT_SUPPORT", "IT_ADMIN", "ADMIN"})
  void everySignedInRoleCanAskTheFallbackQuestion(String role) throws Exception {
    when(assistantService.chat(anyString(), anyString(), any())).thenReturn("Use the VPN client.");

    mockMvc.perform(post("/api/chat/rag")
            .with(user("employee").roles(role))
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(QUESTION_JSON))
        .andExpect(status().isOk())
        .andExpect(content().string("Use the VPN client."));
  }

  @Test
  void aPostWithoutTheCsrfTokenIsRejectedEvenForASignedInUser() throws Exception {
    mockMvc.perform(post("/api/chat/rag")
            .with(user("employee").roles("USER"))
            .contentType(MediaType.APPLICATION_JSON)
            .content(QUESTION_JSON))
        .andExpect(status().isForbidden());
  }

  @Test
  void theQuestionCanNoLongerBeSentInTheUrl() throws Exception {
    // The fallback is POST-only, so a question in the query string does not reach the model.
    mockMvc.perform(get("/api/chat/rag")
            .with(user("employee").roles("USER"))
            .param("conversationId", CONVERSATION_ID)
            .param("question", "How do I get VPN?"))
        .andExpect(status().isMethodNotAllowed());
  }
}
