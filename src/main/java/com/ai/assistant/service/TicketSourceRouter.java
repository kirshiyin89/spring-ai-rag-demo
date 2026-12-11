package com.ai.assistant.service;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Finds ticket IDs in a question and decides where each one lives. Plain Java does this, not the
 * model, so a ticket is never looked up in the wrong system.
 */
@Component
public class TicketSourceRouter {

  private static final Pattern TICKET_ID_PATTERN =
      Pattern.compile("\\b([A-Z]+-\\d+)\\b", Pattern.CASE_INSENSITIVE);

  /** The first ticket ID in the question, if any. */
  public Optional<TicketRoute> route(String question) {
    return routeAll(question).stream().findFirst();
  }

  /** Every distinct ticket ID in the question, in the order they appear. */
  public List<TicketRoute> routeAll(String question) {
    Matcher matcher = TICKET_ID_PATTERN.matcher(question);
    Set<String> ticketIds = new LinkedHashSet<>();

    while (matcher.find()) {
      ticketIds.add(matcher.group(1).toUpperCase(Locale.ROOT));
    }

    return ticketIds.stream().map(TicketSourceRouter::routeId).toList();
  }

  private static TicketRoute routeId(String ticketId) {
    if (ticketId.startsWith("IT-")) {
      return new TicketRoute(ticketId, TicketSource.POSTGRES);
    }

    if (ticketId.startsWith("DEMO-")) {
      return new TicketRoute(ticketId, TicketSource.YOUTRACK);
    }

    return new TicketRoute(ticketId, TicketSource.UNKNOWN);
  }

  public enum TicketSource {
    POSTGRES,
    YOUTRACK,
    UNKNOWN
  }

  public record TicketRoute(String ticketId, TicketSource source) {
  }
}
