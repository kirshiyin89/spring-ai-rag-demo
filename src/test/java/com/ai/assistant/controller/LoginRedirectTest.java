package com.ai.assistant.controller;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import com.ai.assistant.config.SecurityAccountsProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class LoginRedirectTest {

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private SecurityAccountsProperties accounts;

  @Test
  void everyoneLandsOnTheFinFlowSiteAfterSigningIn() throws Exception {
    var itSupport = accounts.withRole("IT_SUPPORT").orElseThrow();

    mockMvc.perform(post("/login")
            .with(csrf())
            .param("username", itSupport.username())
            .param("password", itSupport.password()))
        .andExpect(redirectedUrl("/finflow/index.html"));
  }

  @Test
  void aWrongPasswordGoesBackToTheLoginForm() throws Exception {
    var itSupport = accounts.withRole("IT_SUPPORT").orElseThrow();

    mockMvc.perform(post("/login")
            .with(csrf())
            .param("username", itSupport.username())
            .param("password", "definitely-not-the-password"))
        .andExpect(redirectedUrl("/login?error"));
  }

  @Test
  void theBareAddressRedirectsASignedInUserToTheFinFlowSite() throws Exception {
    mockMvc.perform(get("/").with(user("alice")))
        .andExpect(redirectedUrl("/finflow/index.html"));
  }
}
