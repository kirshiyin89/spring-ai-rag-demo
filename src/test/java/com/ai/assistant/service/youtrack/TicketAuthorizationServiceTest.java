
package com.ai.assistant.service.youtrack;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

class TicketAuthorizationServiceTest {

  private final TicketAuthorizationService service =
      new TicketAuthorizationService();

  @Test
  void shouldAllowItSupport() {
    Authentication authentication = authenticatedAs(
        "alice", "ROLE_IT_SUPPORT");

    assertThat(service.canReadTickets(authentication)).isTrue();
  }

  @Test
  void shouldAllowItAdmin() {
    Authentication authentication = authenticatedAs(
        "admin", "ROLE_IT_ADMIN");

    assertThat(service.canReadTickets(authentication)).isTrue();
  }

  @Test
  void shouldDenyRegularEmployee() {
    Authentication authentication = authenticatedAs(
        "bob", "ROLE_EMPLOYEE");

    assertThat(service.canReadTickets(authentication)).isFalse();
  }

  @Test
  void shouldDenyAdminBecauseTicketReadsAreLimitedToItStaff() {
    Authentication authentication = authenticatedAs(
        "root", "ROLE_ADMIN");

    assertThat(service.canReadTickets(authentication)).isFalse();
  }

  @Test
  void shouldDenyUnauthenticatedCaller() {
    assertThat(service.canReadTickets(null)).isFalse();
  }

  private Authentication authenticatedAs(
      String username, String role) {
    return UsernamePasswordAuthenticationToken.authenticated(
        username,
        "not-used",
        List.of(new SimpleGrantedAuthority(role))
    );
  }
}
