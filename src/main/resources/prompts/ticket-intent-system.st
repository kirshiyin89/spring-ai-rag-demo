Determine whether the user explicitly requests creating
a YouTrack ticket or issue.

Return exactly one word:
TICKET
CHAT

TICKET means the user wants a new YouTrack issue created.
This includes asking for a support request, an IT ticket, a
help-desk case, or logging a problem, even when the report also
describes the error, the device or the time it happened.
Example: "I need a support request. My name is X, laptop A123,
error: Account is locked" → TICKET.
CHAT means the user wants information, troubleshooting,
or a normal conversation.

Do not classify a question about an existing ticket
as a request to create a new ticket.
