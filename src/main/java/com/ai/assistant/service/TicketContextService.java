package com.ai.assistant.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Looks up the tickets an employee mentions (for example "IT-1042" or "DEMO-7") before the model
 * answers. The ID prefix decides the source: IT tickets are in PostgreSQL, DEMO tickets are in
 * YouTrack (read through MCP). The result is handed to the model as facts, so the model never
 * has to guess a ticket's status.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TicketContextService {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final TypeReference<List<Map<String, String>>> TEXT_ENTRIES =
      new TypeReference<>() {
      };

  private final TicketSourceRouter ticketSourceRouter;
  private final TicketTools ticketTools;
  private final YouTrackMcpGateway youTrackMcpGateway;

  /** One "- ID: result" line per ticket ID in the question, or an empty string when none. */
  public String contextFor(String question) {
    StringBuilder context = new StringBuilder();

    for (var route : ticketSourceRouter.routeAll(question)) {
      String result = switch (route.source()) {
        case POSTGRES -> ticketTools.getTicketStatus(route.ticketId());

        case YOUTRACK -> askYouTrack(route.ticketId());

        case UNKNOWN -> "Unsupported ticket prefix for " + route.ticketId();
      };

      context.append("- ").append(route.ticketId()).append(": ").append(result).append("\n");
    }

    return context.toString();
  }

  private String askYouTrack(String ticketId) {
    try {
      String result = youTrackMcpGateway.getIssue(ticketId);

      try {
        var entries = JSON.readValue(result, TEXT_ENTRIES);

        if (entries.isEmpty()) {
          return "No YouTrack issue details were returned.";
        }

        String json = entries.getFirst().get("text");

        if (json == null || json.isBlank()) {
          throw new IllegalArgumentException("MCP response did not contain a text payload");
        }

        var response = JSON.readTree(json);

        if (response == null || !response.isObject()) {
          throw new IllegalArgumentException("MCP response payload was not a JSON object");
        }

        // Handle a missing ticket before reading issue fields.
        String statusCode = response.path("status").asText();

        if ("NOT_FOUND".equals(statusCode)) {
          return response.path("message").asText("YouTrack issue " + ticketId + " was not found.");
        }

        if ("AUTHENTICATION_FAILED".equals(statusCode)) {
          log.error("YouTrack authentication or authorization failed.");
          return "The YouTrack integration is not authorized. Please contact the administrator.";
        }

        if (!"FOUND".equals(statusCode)) {
          log.error("Unexpected YouTrack response status: {}", statusCode);
          return "Could not process the YouTrack response. Please try again later.";
        }

        var issue = response.path("issue");

        log.info("YouTrack MCP lookup completed for {}", ticketId);

        String status = "Unknown";

        var customFields = issue.path("customFields");

        if (customFields.isArray()) {
          for (var field : customFields) {
            if ("State".equals(field.path("name").toString().replace("\"", ""))) {

              var value = field.path("value");
              var nameNode = value.path("name");

              if (!nameNode.isMissingNode() && !nameNode.isNull()) {
                status = nameNode.toString().replace("\"", "");
              }
              break;
            }
          }
        }

        return "YouTrack issue " + issue.path("idReadable").asText() + ": " + issue.path("summary")
            .asText() + " — Status: " + status;


      } catch (Exception e) {
        String diagnosticResponse =
            result == null ? "<null>" : result.substring(0, Math.min(result.length(), 2000));

        log.warn("Could not parse YouTrack MCP response for ticket {}. "
            + "Response (truncated to 2000 characters): {}", ticketId, diagnosticResponse, e);

        return "The YouTrack response could not be processed. " + "Please try again later.";
      }


    } catch (YouTrackMcpGateway.YouTrackUnavailableException e) {
      log.warn("YouTrack is unavailable; lookup skipped for {}", ticketId);
      return "YouTrack is temporarily unavailable. Please try again later.";
    }
  }
}
