package com.ai.assistant.controller;

/** Thrown when an employee asks too many questions in a short time. Mapped to HTTP 429. */
public class RateLimitExceededException extends RuntimeException {

  public RateLimitExceededException() {
    super("Rate limit exceeded");
  }
}
