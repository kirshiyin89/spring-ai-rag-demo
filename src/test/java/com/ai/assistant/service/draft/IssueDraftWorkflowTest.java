package com.ai.assistant.service.draft;

import com.ai.assistant.service.support.AssistantResponse;
import com.ai.assistant.service.youtrack.YouTrackMcpGateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ai.assistant.service.draft.PendingIssueDraftStore.PendingDraft;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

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
      "What is the status of DEMO-1?",
      "Who is my manager?",
      "How do I request a laptop?"
  })
  void leavesOrdinaryQuestionsToTheKnowledgePath(String question) {
    assertThat(IssueDraftWorkflow.hasTicketKeywords(question)).isFalse();
  }

  @Test
  void aNullQuestionHasNoTicketWording() {
    assertThat(IssueDraftWorkflow.hasTicketKeywords(null)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"cancel", "Cancel the ticket.", "never mind", "  Forget it!  ", "stop"})
  void treatsCancelWordsAsLeavingAnOpenDraft(String reply) {
    assertThat(IssueDraftWorkflow.isCancelRequest(reply)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"cancel my VPN access, how do I do that?", "How do I request a laptop?",
      "stop the VPN service", "no"})
  void doesNotTreatQuestionsAsLeavingAnOpenDraft(String reply) {
    assertThat(IssueDraftWorkflow.isCancelRequest(reply)).isFalse();
  }

  @Test
  void aCreatedIssueIsNotReleasedWhenMarkingTheDraftDoneFails() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    YouTrackMcpGateway gateway = mock(YouTrackMcpGateway.class);
    PendingDraft claimed = claimedDraft();
    when(store.claim("alice", "conversation-1", DRAFT_ID)).thenReturn(Optional.of(claimed));
    when(gateway.createIssue(anyString(), anyString()))
        .thenReturn(new YouTrackMcpGateway.CreatedIssue("DEMO-7", "VPN", "https://yt/DEMO-7"));
    when(store.complete("alice", "conversation-1", DRAFT_ID))
        .thenThrow(new DataAccessResourceFailureException("connection lost"));

    AssistantResponse response = workflow(store, gateway).approveIssueDraft("conversation-1",
        DRAFT_ID);

    // The issue exists, so the reply must say it was created and the draft must not return to
    // PENDING, which would let a retry create a duplicate.
    assertThat(response.type()).isEqualTo(AssistantResponse.ResponseType.ISSUE_CREATED);
    assertThat(response.message()).contains("[DEMO-7]");
    verify(store, never()).release(anyString(), anyString(), anyString());
  }

  @Test
  void aFailedCreateReleasesTheDraftSoItCanBeRetried() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    YouTrackMcpGateway gateway = mock(YouTrackMcpGateway.class);
    when(store.claim("alice", "conversation-1", DRAFT_ID))
        .thenReturn(Optional.of(claimedDraft()));
    when(gateway.createIssue(anyString(), anyString()))
        .thenThrow(new IllegalStateException("YouTrack unavailable"));

    AssistantResponse response = workflow(store, gateway).approveIssueDraft("conversation-1",
        DRAFT_ID);

    assertThat(response.type()).isEqualTo(AssistantResponse.ResponseType.APPROVAL_REQUIRED);
    verify(store).release("alice", "conversation-1", DRAFT_ID);
  }

  @Test
  void aDraftWithoutUserIdIsNotSubmitted() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    YouTrackMcpGateway gateway = mock(YouTrackMcpGateway.class);
    when(store.claim("alice", "conversation-1", DRAFT_ID)).thenReturn(Optional.of(
        claimedDraft(new AssistantResponse.IssueDraft("VPN", "VPN disconnects.", null))));

    AssistantResponse response = workflow(store, gateway).approveIssueDraft("conversation-1",
        DRAFT_ID);

    assertThat(response.type()).isEqualTo(AssistantResponse.ResponseType.CLARIFICATION);
    assertThat(response.message()).contains("user ID");
    verify(gateway, never()).createIssue(anyString(), anyString());
    verify(store).release("alice", "conversation-1", DRAFT_ID);
  }

  @Test
  void theUserIdIsAddedToTheTicketDescription() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    YouTrackMcpGateway gateway = mock(YouTrackMcpGateway.class);
    when(store.claim("alice", "conversation-1", DRAFT_ID)).thenReturn(Optional.of(
        claimedDraft(new AssistantResponse.IssueDraft("VPN", "VPN disconnects.", "user567"))));
    when(gateway.createIssue(anyString(), anyString()))
        .thenReturn(new YouTrackMcpGateway.CreatedIssue("DEMO-8", "VPN", "https://yt/DEMO-8"));

    workflow(store, gateway).approveIssueDraft("conversation-1", DRAFT_ID);

    verify(gateway).createIssue("VPN", "VPN disconnects.\n\nUser ID: user567");
  }

  @Test
  void cancellingAPendingDraftDoesNotNeedTheModel() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    YouTrackMcpGateway gateway = mock(YouTrackMcpGateway.class);
    when(store.get("alice", "conversation-1")).thenReturn(Optional.of(new PendingDraft(DRAFT_ID,
        "alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN", "VPN disconnects.", "user567"),
        PendingIssueDraftStore.Status.PENDING, Instant.now())));
    when(store.cancel("alice", "conversation-1", DRAFT_ID)).thenReturn(true);

    // The model is not configured in this test, so any model call would fail. "cancel" must not
    // make one.
    AssistantResponse response = workflow(store, gateway).respond("conversation-1", "cancel")
        .orElseThrow();

    assertThat(response.type()).isEqualTo(AssistantResponse.ResponseType.CANCELLED);
    verify(store).cancel("alice", "conversation-1", DRAFT_ID);
    verify(gateway, never()).createIssue(anyString(), anyString());
  }

  private static final String DRAFT_ID = UUID.randomUUID().toString();

  private static PendingDraft claimedDraft() {
    return claimedDraft(new AssistantResponse.IssueDraft("VPN", "VPN disconnects.", "user567"));
  }

  private static PendingDraft claimedDraft(AssistantResponse.IssueDraft draft) {
    return new PendingDraft(DRAFT_ID, "alice", "conversation-1", draft,
        PendingIssueDraftStore.Status.CREATING, Instant.now());
  }

  private static IssueDraftWorkflow workflow(PendingIssueDraftStore store,
      YouTrackMcpGateway gateway) {
    ChatClient.Builder builder = mock(ChatClient.Builder.class);
    when(builder.clone()).thenReturn(builder);
    return new IssueDraftWorkflow(builder, mock(ChatMemory.class), store, gateway,
        mock(ConversationalIntentClassifier.class));
  }

  @BeforeEach
  void signInAsAlice() {
    TestingAuthenticationToken authentication =
        new TestingAuthenticationToken("alice", "n/a", "ROLE_USER");
    authentication.setAuthenticated(true);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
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
