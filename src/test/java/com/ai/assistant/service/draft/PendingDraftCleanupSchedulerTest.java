package com.ai.assistant.service.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class PendingDraftCleanupSchedulerTest {

  @Test
  void passesTheConfiguredRetentionToTheStore() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    when(store.deleteDraftsNotUpdatedFor(Duration.ofDays(7))).thenReturn(3);

    PendingDraftCleanupScheduler scheduler =
        new PendingDraftCleanupScheduler(store, Duration.ofDays(7));

    assertThat(scheduler.runCleanup()).isEqualTo(3);
    verify(store).deleteDraftsNotUpdatedFor(eq(Duration.ofDays(7)));
  }

  @Test
  void aFailedCleanupReturnsZeroInsteadOfThrowing() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    when(store.deleteDraftsNotUpdatedFor(any(Duration.class)))
        .thenThrow(new IllegalStateException("database unavailable"));

    PendingDraftCleanupScheduler scheduler =
        new PendingDraftCleanupScheduler(store, Duration.ofDays(7));

    assertThat(scheduler.runCleanup()).isZero();
  }
}
