package com.ai.assistant.controller;

import com.ai.assistant.persistence.Tenant;
import com.ai.assistant.service.TenantService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who is signed in: name, tenant and roles. The pages use this to show the name and to offer the
 * admin link. It is a display hint only; the server checks every request itself.
 */
@RestController
@RequestMapping("/api")
public class MeController {

  private final TenantService tenantService;

  public MeController(TenantService tenantService) {
    this.tenantService = tenantService;
  }

  @GetMapping("/me")
  public Map<String, Object> me(Authentication authentication) {
    String tenantSlug = tenantService.findForUsername(authentication.getName())
        .map(Tenant::getSlug)
        .orElse(null);

    List<String> roles = authentication.getAuthorities().stream()
        .map(GrantedAuthority::getAuthority)
        .map(authority -> authority.replaceFirst("^ROLE_", ""))
        .toList();

    // HashMap, because the tenant can be null for a user without a tenant.
    Map<String, Object> body = new HashMap<>();
    body.put("username", authentication.getName());
    body.put("tenant", tenantSlug);
    body.put("roles", roles);
    return body;
  }
}
