package com.ai.assistant.service;

import com.ai.assistant.service.youtrack.YouTrackMcpGateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * Calls a running YouTrack MCP server on localhost:8090. It is tagged "integration", so the
 * default build skips it. Run it with {@code ./mvnw test -Dsurefire.groups=integration
 * -Dsurefire.excludedGroups=} while the MCP server is up, with MCP_SHARED_SECRET set.
 */
@Tag("integration")
@SpringJUnitConfig(YouTrackMcpNetworkIntegrationTest.TestConfig.class)
@TestPropertySource(properties = {
    "app.integrations.youtrack.url=http://localhost:8090",
    "app.integrations.youtrack.endpoint=/mcp",
    "app.integrations.youtrack.request-timeout=10s",
    "app.integrations.youtrack.base-url=https://something",
    "app.integrations.youtrack.shared-secret=${MCP_SHARED_SECRET}"
})
class YouTrackMcpNetworkIntegrationTest {

  @Autowired
  private YouTrackMcpGateway youTrackMcpGateway;

  @Test
  void shouldConnectToMcpServerAndRetrieveIssue() {
    String response = youTrackMcpGateway.getIssue("DEMO-123");

    assertThat(response)
        .isNotBlank()
        .contains("DEMO-123");
  }

  @Configuration
  static class TestConfig {

    @Bean
    YouTrackMcpGateway youTrackMcpGateway(
        @Value("${app.integrations.youtrack.url}") String url,
        @Value("${app.integrations.youtrack.endpoint}") String endpoint,
        @Value("${app.integrations.youtrack.request-timeout}") String timeout,
        @Value("${app.integrations.youtrack.shared-secret}") String sharedSecret,
        @Value("${app.integrations.youtrack.base-url}") String youTrackBaseUrl) {

      return new YouTrackMcpGateway(
          url,
          endpoint,
          Duration.parse("PT" + timeout.replace("s", "S")),
          sharedSecret,
          youTrackBaseUrl
      );
    }
  }
}
