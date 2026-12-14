package com.ai.assistant.service.draft;

import com.ai.assistant.service.support.AssistantResponse;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jdbc.test.autoconfigure.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs the draft store against a real PostgreSQL, with the schema created by the Liquibase
 * baseline. The store's rules are conditional SQL statements, so only a real database can prove
 * them. Each test rolls back, so tests do not see each other's drafts.
 */
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(PendingIssueDraftStore.class)
@Testcontainers
class PendingIssueDraftStoreTest {

  @Container
  // Same image as docker-compose: the Liquibase baseline creates the pgvector "vector" extension.
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
      DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
      .withDatabaseName("drafts")
      .withUsername("drafts")
      .withPassword("drafts");

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  @Autowired
  private PendingIssueDraftStore store;

  @Autowired
  private JdbcClient jdbc;

  @Test
  void startCollectingPersistsContextAndSavePromotesTheSameDraft() {
    var collecting = store.startCollecting("alice", "conversation-1", "My laptop is locked.");
    var saved = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("Laptop access issue", "User cannot access laptop."));

    assertThat(collecting.status()).isEqualTo(PendingIssueDraftStore.Status.COLLECTING);
    assertThat(collecting.draft().description()).contains("My laptop is locked.");
    assertThat(saved.draftId()).isEqualTo(collecting.draftId());
    assertThat(saved.createdAt()).isEqualTo(collecting.createdAt());
    assertThat(saved.status()).isEqualTo(PendingIssueDraftStore.Status.PENDING);
    assertThat(saved.draft().summary()).isEqualTo("Laptop access issue");
  }

  @Test
  void followUpMessagesAreAppendedWhileCollecting() {
    store.startCollecting("alice", "conversation-1", "My laptop is locked.");
    var again = store.startCollecting("alice", "conversation-1", "It says error 0x80070005.");

    assertThat(again.status()).isEqualTo(PendingIssueDraftStore.Status.COLLECTING);
    assertThat(again.draft().description())
        .contains("My laptop is locked.")
        .contains("Employee follow-up:")
        .contains("It says error 0x80070005.");
  }

  @Test
  void startCollectingLeavesAFinishedDraftUntouched() {
    var saved = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));

    var result = store.startCollecting("alice", "conversation-1", "Another message");

    assertThat(result.draftId()).isEqualTo(saved.draftId());
    assertThat(result.status()).isEqualTo(PendingIssueDraftStore.Status.PENDING);
    assertThat(result.draft().description()).isEqualTo("VPN disconnects.");
  }

  @Test
  void claimAndCompleteRemoveOnlyTheClaimedPendingDraft() {
    var draft = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));

    var claimed = store.claim("alice", "conversation-1", draft.draftId());

    assertThat(claimed).isPresent();
    assertThat(claimed.get().status()).isEqualTo(PendingIssueDraftStore.Status.CREATING);
    assertThat(store.complete("alice", "conversation-1", draft.draftId())).isTrue();
    assertThat(store.get("alice", "conversation-1")).isEmpty();
  }

  @Test
  void aDraftCanOnlyBeClaimedOnce() {
    var draft = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));

    assertThat(store.claim("alice", "conversation-1", draft.draftId())).isPresent();
    // A second approval (for example a double click) must not create a second issue.
    assertThat(store.claim("alice", "conversation-1", draft.draftId())).isEmpty();
  }

  @Test
  void releaseReturnsAFailedClaimToPendingSoItCanBeRetried() {
    var draft = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));
    assertThat(store.claim("alice", "conversation-1", draft.draftId())).isPresent();

    assertThat(store.release("alice", "conversation-1", draft.draftId())).isTrue();

    assertThat(store.get("alice", "conversation-1").orElseThrow().status())
        .isEqualTo(PendingIssueDraftStore.Status.PENDING);
    assertThat(store.claim("alice", "conversation-1", draft.draftId())).isPresent();
  }

  @Test
  void releaseIgnoresDraftsThatAreNotBeingCreated() {
    var draft = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));

    assertThat(store.release("alice", "conversation-1", draft.draftId())).isFalse();
    assertThat(store.release("alice", "conversation-1", UUID.randomUUID().toString())).isFalse();
  }

  @Test
  void savingAgainDoesNotResetADraftThatIsBeingCreated() {
    var saved = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));
    store.claim("alice", "conversation-1", saved.draftId());

    var resaved = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("Another summary", "Other text."));

    // Back to PENDING here would let a second approval create a duplicate YouTrack issue.
    assertThat(resaved.status()).isEqualTo(PendingIssueDraftStore.Status.CREATING);
    assertThat(resaved.draft().summary()).isEqualTo("VPN problem");
  }

  @Test
  void cannotClaimOrCancelWithTheWrongDraftId() {
    var draft = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));

    assertThat(store.claim("alice", "conversation-1", UUID.randomUUID().toString())).isEmpty();
    assertThat(store.claim("alice", "conversation-1", "not-a-uuid")).isEmpty();
    assertThat(store.cancel("alice", "conversation-1", UUID.randomUUID().toString())).isFalse();
    assertThat(store.get("alice", "conversation-1").orElseThrow().status())
        .isEqualTo(PendingIssueDraftStore.Status.PENDING);
    assertThat(store.cancel("alice", "conversation-1", draft.draftId())).isTrue();
  }

  @Test
  void anotherEmployeeCannotTouchTheDraft() {
    var draft = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("VPN problem", "VPN disconnects."));

    assertThat(store.get("bob", "conversation-1")).isEmpty();
    assertThat(store.claim("bob", "conversation-1", draft.draftId())).isEmpty();
    assertThat(store.cancel("bob", "conversation-1", draft.draftId())).isFalse();
    assertThat(store.get("alice", "conversation-1")).isPresent();
  }

  @Test
  void updateChangesOnlyAPendingDraft() {
    var collecting = store.startCollecting("alice", "conversation-1", "Laptop is locked.");
    var changed = new AssistantResponse.IssueDraft("New summary", "New description");

    assertThat(store.update("alice", "conversation-1", collecting.draftId(), changed)).isFalse();

    var pending = store.save("alice", "conversation-1",
        new AssistantResponse.IssueDraft("Old summary", "Old description"));

    assertThat(store.update("alice", "conversation-1", pending.draftId(), changed)).isTrue();
    assertThat(store.get("alice", "conversation-1").orElseThrow().draft()).isEqualTo(changed);
  }

  @Test
  void cleanupDeletesOnlyDraftsOlderThanTheRetentionPeriod() {
    store.save("alice", "old-conversation",
        new AssistantResponse.IssueDraft("Old", "An abandoned draft."));
    store.save("alice", "new-conversation",
        new AssistantResponse.IssueDraft("New", "A recent draft."));
    jdbc.sql("UPDATE pending_issue_drafts SET updated_at = now() - interval '10 days' "
        + "WHERE conversation_id = 'old-conversation'").update();

    int deleted = store.deleteDraftsNotUpdatedFor(Duration.ofDays(7));

    assertThat(deleted).isEqualTo(1);
    assertThat(store.get("alice", "old-conversation")).isEmpty();
    assertThat(store.get("alice", "new-conversation")).isPresent();
  }
}
