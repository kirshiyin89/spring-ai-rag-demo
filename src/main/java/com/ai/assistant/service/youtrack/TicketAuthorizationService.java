
package com.ai.assistant.service.youtrack;

import com.ai.assistant.config.Roles;
import java.util.Set;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class TicketAuthorizationService {

  private static final Set<String> ALLOWED_AUTHORITIES =
      Set.of("ROLE_" + Roles.IT_SUPPORT, "ROLE_" + Roles.IT_ADMIN);

  public boolean canReadTickets(Authentication authentication) {
    if (authentication == null
        || !authentication.isAuthenticated()) {
      return false;
    }

    return authentication.getAuthorities().stream()
        .anyMatch(authority ->
            ALLOWED_AUTHORITIES.contains(authority.getAuthority())
        );
  }
}
