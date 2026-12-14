package com.ai.assistant.service.support;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** The signed-in user of the current request. */
public final class CurrentUser {

  private CurrentUser() {
  }

  /** The username, or an {@link AccessDeniedException} when nobody is signed in. */
  public static String requireUsername() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

    if (authentication == null || !authentication.isAuthenticated()) {
      throw new AccessDeniedException("Authentication required");
    }

    return authentication.getName();
  }
}
