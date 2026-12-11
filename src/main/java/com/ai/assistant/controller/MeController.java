package com.ai.assistant.controller;

import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who is signed in: name and roles. The pages use this to show the name and to offer the admin
 * link. It is a display hint only; the server checks every request itself.
 */
@RestController
@RequestMapping("/api")
public class MeController {

  @GetMapping("/me")
  public Map<String, Object> me(Authentication authentication) {
    List<String> roles = authentication.getAuthorities().stream()
        .map(GrantedAuthority::getAuthority)
        .map(authority -> authority.replaceFirst("^ROLE_", ""))
        .toList();

    return Map.of("username", authentication.getName(), "roles", roles);
  }
}
