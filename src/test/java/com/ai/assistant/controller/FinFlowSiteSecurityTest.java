package com.ai.assistant.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ai.assistant.config.SecurityAccountsProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Every FinFlow page needs a sign-in, and the admin console needs an IT admin. The employee test
 * account is only exercised when FINFLOW_TEST_USERNAME and FINFLOW_TEST_PASSWORD are set.
 */
@SpringBootTest
@AutoConfigureMockMvc
class FinFlowSiteSecurityTest {

  private static final String HOME_PAGE = "/finflow/index.html";
  private static final String ADMIN_PAGE = "/finflow/admin/index.html";
  private static final String DOCUMENTS_API = "/api/admin/documents";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private SecurityAccountsProperties accounts;

  @Value("${FINFLOW_TEST_USERNAME:}")
  private String employeeUsername;

  @Value("${FINFLOW_TEST_PASSWORD:}")
  private String employeePassword;

  @Test
  void aBrowserAskingForAFinFlowPageIsSentToTheLoginForm() throws Exception {
    mockMvc.perform(get(HOME_PAGE).accept(MediaType.TEXT_HTML))
        .andExpect(status().is3xxRedirection())
        .andExpect(header().string("Location", "/login"));
  }

  @Test
  void anApiClientWithoutCredentialsGetsUnauthorizedNotARedirect() throws Exception {
    mockMvc.perform(get("/api/me"))
        .andExpect(status().isUnauthorized());
    mockMvc.perform(get(DOCUMENTS_API))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void anEmployeeCanOpenTheSiteButNotTheAdminConsole() throws Exception {
    Assumptions.assumeTrue(!employeeUsername.isBlank() && !employeePassword.isBlank(),
        "FinFlow employee test account is not configured");

    mockMvc.perform(get(HOME_PAGE)
            .with(SecurityMockMvcRequestPostProcessors.httpBasic(employeeUsername, employeePassword)))
        .andExpect(status().isOk());

    mockMvc.perform(get(ADMIN_PAGE)
            .with(SecurityMockMvcRequestPostProcessors.httpBasic(employeeUsername, employeePassword)))
        .andExpect(status().isForbidden());

    mockMvc.perform(get(DOCUMENTS_API)
            .with(SecurityMockMvcRequestPostProcessors.httpBasic(employeeUsername, employeePassword)))
        .andExpect(status().isForbidden());
  }

  @Test
  void anEmployeeCannotResetUserPrompts() throws Exception {
    Assumptions.assumeTrue(!employeeUsername.isBlank() && !employeePassword.isBlank(),
        "FinFlow employee test account is not configured");

    mockMvc.perform(post("/api/admin/prompts/reset-user")
            .with(SecurityMockMvcRequestPostProcessors.csrf())
            .with(SecurityMockMvcRequestPostProcessors.httpBasic(employeeUsername, employeePassword)))
        .andExpect(status().isForbidden());
  }

  @Test
  void anItAdminCanReachTheAdminConsole() throws Exception {
    var admin = accounts.withRole("IT_ADMIN").orElseThrow();

    mockMvc.perform(get(DOCUMENTS_API)
            .with(SecurityMockMvcRequestPostProcessors.httpBasic(
                admin.username(), admin.password())))
        .andExpect(status().isOk());
  }
}
