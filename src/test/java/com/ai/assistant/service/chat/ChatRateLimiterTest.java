package com.ai.assistant.service.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class ChatRateLimiterTest {

  private static final long WINDOW_MILLIS = 60_000L;

  @Test
  void shouldAllowRequestsUpToLimitThenBlock() {
    var clock = new AtomicLong(0L);
    var limiter = new ChatRateLimiter(3, WINDOW_MILLIS, clock::get);

    assertThat(limiter.tryAcquire("alice")).isTrue();
    assertThat(limiter.tryAcquire("alice")).isTrue();
    assertThat(limiter.tryAcquire("alice")).isTrue();
    assertThat(limiter.tryAcquire("alice")).isFalse();
  }

  @Test
  void shouldResetAfterWindowElapses() {
    var clock = new AtomicLong(0L);
    var limiter = new ChatRateLimiter(1, WINDOW_MILLIS, clock::get);

    assertThat(limiter.tryAcquire("alice")).isTrue();
    assertThat(limiter.tryAcquire("alice")).isFalse();

    clock.set(WINDOW_MILLIS);

    assertThat(limiter.tryAcquire("alice")).isTrue();
  }

  @Test
  void shouldTrackEmployeesIndependently() {
    var clock = new AtomicLong(0L);
    var limiter = new ChatRateLimiter(1, WINDOW_MILLIS, clock::get);

    assertThat(limiter.tryAcquire("alice")).isTrue();
    assertThat(limiter.tryAcquire("alice")).isFalse();
    assertThat(limiter.tryAcquire("bob")).isTrue();
  }
}
