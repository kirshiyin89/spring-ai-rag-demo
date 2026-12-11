package com.ai.assistant.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The plain-Java rules that decide, without asking the model, what an employee message means. */
class IssueDraftWorkflowTest {

  @ParameterizedTest
  @ValueSource(strings = {
      "I need a support request. My laptop is locked",
      "Please create a ticket for my VPN problem",
      "open an IT ticket",
      "Can you raise an issue for this?",
      "log a new request",
      "service desk please",
      "create a YouTrack ticket"
  })
  void recognisesExplicitTicketWording(String question) {
    assertThat(IssueDraftWorkflow.hasTicketKeywords(question)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "How do I connect to the VPN?",
      "What is the status of IT-1042?",
      "Who is my manager?"
  })
  void leavesOrdinaryQuestionsToTheKnowledgePath(String question) {
    assertThat(IssueDraftWorkflow.hasTicketKeywords(question)).isFalse();
  }

  @Test
  void aNullQuestionHasNoTicketWording() {
    assertThat(IssueDraftWorkflow.hasTicketKeywords(null)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"yes", "Yes, create it.", "  go ahead!  ", "Looks good", "SUBMIT IT"})
  void treatsClearConsentAsApproval(String reply) {
    assertThat(IssueDraftWorkflow.isExplicitApproval(reply)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "yes but change the summary",
      "maybe",
      "what will the ticket say?",
      "no",
      "Actually, add the error code"
  })
  void doesNotTreatAnythingElseAsApproval(String reply) {
    // These go to the model, which decides between edit, question, cancel or keep waiting.
    assertThat(IssueDraftWorkflow.isExplicitApproval(reply)).isFalse();
  }
}
