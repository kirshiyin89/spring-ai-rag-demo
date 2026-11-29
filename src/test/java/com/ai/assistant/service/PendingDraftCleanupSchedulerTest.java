package com.ai.assistant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    assertEquals(3, scheduler.runCleanup());
    verify(store).deleteDraftsNotUpdatedFor(eq(Duration.ofDays(7)));
  }

  @Test
  void aFailedCleanupReturnsZeroInsteadOfThrowing() {
    PendingIssueDraftStore store = mock(PendingIssueDraftStore.class);
    when(store.deleteDraftsNotUpdatedFor(any(Duration.class)))
        .thenThrow(new IllegalStateException("database unavailable"));

    PendingDraftCleanupScheduler scheduler =
        new PendingDraftCleanupScheduler(store, Duration.ofDays(7));

    assertEquals(0, scheduler.runCleanup());
  }
}
