package com.ai.assistant.config;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
public class SecurityConfig {

  /** The page every user is sent to after signing in. */
  public static final String LANDING_PATH = "/finflow/index.html";

  @Bean
  SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {

    return http
        // CSRF protection with a cookie-based token. The pages are same-origin, so they read the
        // token from /api/chat/csrf and send it back in a header on every POST.
        .csrf(csrf -> csrf
            .csrfTokenRepository(
                CookieCsrfTokenRepository.withHttpOnlyFalse()
            )
            .csrfTokenRequestHandler(
                new CsrfTokenRequestAttributeHandler()
            )
        )

        // Create an HTTP session when authentication succeeds.
        .sessionManagement(session -> session
            .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
        )

        .authorizeHttpRequests(auth -> auth

            // Public endpoints.
            // Health check for hosts and uptime monitors. Shows only UP or DOWN (details are off by default).
            .requestMatchers(
                "/login",
                "/error",
                "/actuator/health",
                "/actuator/health/**"
            ).permitAll()

            // Image analysis endpoint.
            .requestMatchers(
                HttpMethod.POST,
                "/api/images/analyze"
            ).authenticated()

            // Only IT_ADMIN can approve ticket changes.
            .requestMatchers(
                org.springframework.http.HttpMethod.POST,
                "/api/tickets/changes/*/approve"
            ).hasRole("IT_ADMIN")

            // Ticket review endpoints.
            .requestMatchers(
                org.springframework.http.HttpMethod.GET,
                "/api/youtrack/workflow",
                "/api/youtrack/review-prompt",
                "/api/youtrack/review"
            ).hasAnyRole("IT_SUPPORT", "IT_ADMIN", "ADMIN")

            .requestMatchers(
                org.springframework.http.HttpMethod.GET,
                "/api/chat/rag"
            ).hasAnyRole("IT_SUPPORT", "IT_ADMIN", "ADMIN", "USER")

            // FinFlow admin console pages and the API behind them.
            .requestMatchers("/finflow/admin/**", "/api/admin/**")
            .hasAnyRole("IT_ADMIN", "ADMIN")

            // All remaining endpoints require authentication.
            .anyRequest().authenticated()
        )

        // Form login. Everyone lands on the FinFlow site after signing in.
        .formLogin(form -> form
            .defaultSuccessUrl(LANDING_PATH, true)
        )

        // Support HTTP Basic authentication for API clients such as curl.
        .httpBasic(Customizer.withDefaults())

        // A browser asking for a page is sent to the login form. API clients still get 401.
        .exceptionHandling(exceptions -> exceptions
            .defaultAuthenticationEntryPointFor(
                new LoginUrlAuthenticationEntryPoint("/login"),
                pageRequestMatcher())
        )

        // Enable session-based logout.
        .logout(Customizer.withDefaults())

        .build();
  }


  /** Matches requests that explicitly accept HTML, which is what a browser sends for a page. */
  private static RequestMatcher pageRequestMatcher() {
    MediaTypeRequestMatcher matcher = new MediaTypeRequestMatcher(MediaType.TEXT_HTML);
    // Compare exact media types, so "*/*" from API clients does not count as a page request.
    matcher.setUseEquals(true);
    return matcher;
  }

  @Bean
  UserDetailsService userDetailsService(
      SecurityAccountsProperties accounts,
      PasswordEncoder passwordEncoder) {

    List<UserDetails> users = accounts.accounts().stream()
        .map(account -> User.withUsername(account.username())
            .password(passwordEncoder.encode(account.password()))
            .roles(account.role())
            .build())
        .map(UserDetails.class::cast)
        .toList();

    return new InMemoryUserDetailsManager(users);
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder();
  }
}