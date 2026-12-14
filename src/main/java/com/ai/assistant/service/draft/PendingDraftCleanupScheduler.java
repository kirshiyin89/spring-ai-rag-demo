package com.ai.assistant.service.draft;

import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes abandoned ticket drafts every night. A draft that nobody has touched for the
 * retention period (7 days by default) is no longer useful, and the table would otherwise grow
 * without limit.
 */
@Slf4j
@Component
public class PendingDraftCleanupScheduler {

  private final PendingIssueDraftStore draftStore;
  private final Duration retention;

  public PendingDraftCleanupScheduler(
      PendingIssueDraftStore draftStore,
      @Value("${app.drafts.cleanup.retention:7d}") Duration retention) {
    this.draftStore = draftStore;
    this.retention = retention;
  }

  @Scheduled(cron = "${app.drafts.cleanup.cron}", zone = "${app.drafts.cleanup.zone}")
  public void deleteAbandonedDrafts() {
    runCleanup();
  }

  /** Runs one cleanup pass and returns the number of deleted drafts. Package-private for tests. */
  int runCleanup() {
    try {
      int deleted = draftStore.deleteDraftsNotUpdatedFor(retention);
      log.info("Draft cleanup removed {} drafts not updated for {}", deleted, retention);
      return deleted;
    } catch (RuntimeException exception) {
      // A failed cleanup must not stop the application. The next night tries again.
      log.error("Draft cleanup failed. It will run again at the next scheduled time", exception);
      return 0;
    }
  }
}
