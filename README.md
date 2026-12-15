# FinFlow AI Assistant

A Spring AI demo: an internal assistant for the fictional company **FinFlow**. Employees ask about
onboarding, equipment, access and IT support. The assistant answers from the company documents
(RAG), looks up YouTrack issues by ID, drafts YouTrack issues for approval (structured output
and a human in the loop), and understands screenshots and voice. YouTrack is the only ticket
system: there is no Postgres ticket table.

Stack: Spring Boot 4, Spring AI, PostgreSQL + pgvector, Groq (OpenAI-compatible API), Liquibase.

## What to look at, by Spring AI topic

| Topic | Where |
|---|---|
| `ChatClient`, system and user prompts | `RagChatService`, `prompts/*.st` |
| RAG: retrieval advisor, query expansion, reranking | `AiConfig`, `RagAdvisorFactory`, `KeywordOverlapDocumentPostProcessor` |
| Chunking and the vector store (pgvector) | `SectionChunker`, `VectorStoreService` |
| Chat memory (bounded, per user) | `AiConfig`, `BoundedChatMemoryRepository`, `ConversationKeys` |
| Streaming answers (Server-Sent Events) | `AssistantService.stream`, `ChatController.stream` |
| Role-gated YouTrack lookups by ticket ID | `TicketSourceRouter`, `TicketContextService`, `TicketAuthorizationService` |
| Structured output and a draft workflow | `IssueDraftWorkflow`, `AssistantResponse`, `PendingIssueDraftStore` |
| MCP client (tools, prompts, resources) | `YouTrackMcpGateway`, `/api/youtrack/*` |
| Multimodal input (screenshots) | `ImageController`, `ImageAnalysisService` |
| Speech to text | `VoiceController`, `SpeechToTextService` |
| Query classification and clarification | `QueryCategoryService`, `prompts/classifier.st`, `prompts/clarification.st` |

Admin console (`/finflow/admin/`): upload Markdown documents, re-index them, edit the system and
user prompts with version history and rollback, and read the audit log.

## Run it

1. Copy `.env.example` to `.env` and fill it in.
2. Start the database: `docker compose up -d`
3. Start the app: `set -a; . ./.env; set +a; ./mvnw spring-boot:run`
4. Open <http://localhost:8080> and sign in. Liquibase creates the tables on first start.
5. Sign in as an admin, open the admin console and press **Load into search** once. The bundled
   documents in `src/main/resources/knowledge/` are indexed into pgvector.

The YouTrack features need the YouTrack MCP server and a YouTrack project; without them the rest
of the assistant still works.

## Prompts

Every prompt is a file in `src/main/resources/prompts/`. The admin console can override the system
and user prompts; an override is stored in the database and wins over the file. The classifier and
clarification prompts are files only.

## Call the API with curl or Postman

The endpoints below are for testing with curl in a terminal or with Postman. Every request uses
HTTP Basic authentication with an account from `.env`. Every `POST`, `PUT` and `DELETE` also needs
a CSRF token. Use the same `BASE` address for all examples: `http://localhost:8080`.

### Accounts and what each role may call

Accounts come from `.env`. The `USER` account is optional: it exists only if `EMPLOYEE_USERNAME`
is set.

| `.env` account | Role | Source of the rule |
|---|---|---|
| `ADMIN_USERNAME` / `ADMIN_PASSWORD` | `ADMIN` | admin console and chat |
| `IT_ADMIN_USERNAME` / `IT_ADMIN_PASSWORD` | `IT_ADMIN` | admin console, YouTrack review and chat |
| `IT_SUPPORT_USERNAME` / `IT_SUPPORT_PASSWORD` | `IT_SUPPORT` | YouTrack review and chat |
| `EMPLOYEE_USERNAME` / `EMPLOYEE_PASSWORD` | `USER` | chat only |

| Endpoint | USER | IT_SUPPORT | IT_ADMIN | ADMIN | Anonymous |
|---|:-:|:-:|:-:|:-:|:-:|
| `GET /api/me`, `GET /api/chat/csrf` | yes | yes | yes | yes | 401 |
| `POST /api/chat/rag`, `POST /api/chat/stream` | yes | yes | yes | yes | 401 |
| `POST /api/images/analyze` | yes | yes | yes | yes | 401 |
| `POST /api/voice/transcribe` | yes | yes | yes | yes | 401 |
| `GET /api/youtrack/workflow`, `/review-prompt`, `/review` | 403 | yes | yes | 403 | 401 |
| `/api/admin/**` (and `/finflow/admin/`) | 403 | 403 | yes | yes | 401 |

Status codes you will see:

| Situation | Status |
|---|---|
| No credentials, or a wrong username or password | `401` |
| Signed in, but the role is not allowed (table above) | `403` |
| A `POST`, `PUT` or `DELETE` without a valid `X-XSRF-TOKEN` header | `403` |
| Too many questions in a minute (10 per user, shared by `rag` and `stream`) | `429` |

A `403` with a valid login means either the role or the CSRF header is wrong. Check the role first
with `/api/me`, then fetch a fresh CSRF token.

### curl

**1. Set the variables once per terminal session.** Type the password at the prompt, so it stays
out of your shell history. The cookie jar is a temporary file that holds the CSRF cookie.

```bash
export BASE=http://localhost:8080
export JAR=$(mktemp)
read -r -p "Username: " USER_NAME
read -r -s -p "Password: " USER_PASS; echo
```

**2. Check who you are.** This also confirms the role for the table above.

```bash
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/me" | jq
```

**3. Fetch a CSRF token.** The server sets the `XSRF-TOKEN` cookie in the jar and returns the same
value in JSON. Every write request must send that value back in the `X-XSRF-TOKEN` header, and the
jar must go with the request (`-b`). Run this again if a write request returns `403`.

```bash
csrf() {
  TOKEN=$(curl -s -c "$JAR" -b "$JAR" -u "$USER_NAME:$USER_PASS" "$BASE/api/chat/csrf" | jq -r .token)
}
csrf && echo "CSRF token: $TOKEN"
```

**4. Ask a question (non-streaming).** The conversation ID must be a UUID. Reuse the same ID for
follow-up questions in the same conversation. Another user's ID does not share the memory.

```bash
export CONV=$(uuidgen)
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" \
  -H "X-XSRF-TOKEN: $TOKEN" -H "Content-Type: application/json" \
  -d "{\"conversationId\": \"$CONV\", \"question\": \"How do I request a laptop?\"}" \
  "$BASE/api/chat/rag"; echo
```

**5. Ask a question (streaming).** Use `-N` so the tokens print as they arrive. The stream sends
`event: token` lines with `{"text": ...}` payloads, then `event: done`. A model failure sends
`event: error`.

```bash
curl -N -s -b "$JAR" -u "$USER_NAME:$USER_PASS" \
  -H "X-XSRF-TOKEN: $TOKEN" -H "Content-Type: application/json" -H "Accept: text/event-stream" \
  -d "{\"conversationId\": \"$CONV\", \"question\": \"What is the VPN procedure?\"}" \
  "$BASE/api/chat/stream"
```

**6. Analyze a screenshot.** PNG or JPEG only, up to 5 MB. The question is optional, and the
analysis is also added to the conversation. Use `--form-string` for text fields and `-F` with
`@file` for the image. The `;type=` suffix sets the part's content type, which the server checks.

```bash
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  --form-string "conversationId=$CONV" \
  --form-string "question=What does this error mean?" \
  -F "image=@/path/to/screenshot.png;type=image/png" \
  "$BASE/api/images/analyze"; echo
```

**7. Transcribe a voice question.** The server returns the text only. It does not send the question
to the chat.

```bash
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -F "audio=@/path/to/question.wav;type=audio/wav" \
  "$BASE/api/voice/transcribe"; echo
```

**8. YouTrack (IT_SUPPORT or IT_ADMIN).** These are `GET` requests, so no CSRF header is needed.
Replace `PROJ-123` with a real issue ID. The review endpoints call the YouTrack MCP server, which
must be running.

```bash
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/youtrack/workflow"; echo
curl -s -u "$USER_NAME:$USER_PASS" --get --data-urlencode "issueId=PROJ-123" \
  "$BASE/api/youtrack/review-prompt"; echo
curl -s -u "$USER_NAME:$USER_PASS" --get --data-urlencode "issueId=PROJ-123" \
  "$BASE/api/youtrack/review"; echo
```

**9. Admin console API (IT_ADMIN or ADMIN).** Each call below needs the CSRF header if it writes.

```bash
# Knowledge documents
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/admin/documents" | jq
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/admin/documents/laptop-request.md"
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -F "files=@/path/to/new-document.md;type=text/markdown" "$BASE/api/admin/documents" | jq
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -X POST "$BASE/api/admin/documents/load" | jq
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -X DELETE "$BASE/api/admin/documents/new-document.md" -o /dev/null -w "%{http_code}\n"

# Prompts (kind is SYSTEM or USER)
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/admin/prompts" | jq
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/admin/prompts/history?kind=SYSTEM" | jq
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -H "Content-Type: application/json" -X PUT "$BASE/api/admin/prompts" \
  -d '{"systemPrompt": "You are the FinFlow assistant.", "userPrompt": "{question}"}' | jq
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -X POST "$BASE/api/admin/prompts/versions/1/rollback" | jq
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -X POST "$BASE/api/admin/prompts/reset-user" | jq

# Try draft prompts without saving them
curl -s -b "$JAR" -u "$USER_NAME:$USER_PASS" -H "X-XSRF-TOKEN: $TOKEN" \
  -H "Content-Type: application/json" "$BASE/api/admin/prompts/try" \
  -d "{\"question\": \"How do I request a laptop?\", \"systemPrompt\": \"You are the FinFlow assistant.\"}" | jq

# Audit log (latest 100 entries)
curl -s -u "$USER_NAME:$USER_PASS" "$BASE/api/admin/audit" | jq
```

Check the `versionId` in the history output before you run the rollback example, because `1` is
only a placeholder.

### Postman

Create one environment per role, so you can switch roles from the top-right menu.

1. **Create an environment** named for the role, for example `FinFlow - IT_SUPPORT`. Add these
   variables: `baseUrl` = `http://localhost:8080`, `username` and `password` (type *secret*), and
   `csrfToken` (leave it empty).
2. **Get the CSRF token.** Create a `GET` request to `{{baseUrl}}/api/chat/csrf`. On the
   *Authorization* tab choose *Basic Auth* and enter `{{username}}` and `{{password}}`. On the
   *Scripts* tab, under *Post-response*, add this line:
   ```js
   pm.environment.set("csrfToken", pm.response.json().token);
   ```
   Postman stores the `XSRF-TOKEN` cookie for `localhost` in its cookie jar on its own.
3. **Send the CSRF header on writes.** On each `POST`, `PUT` or `DELETE` request add the header
   `X-XSRF-TOKEN` with the value `{{csrfToken}}`. Set *Authorization* to *Basic Auth* with
   `{{username}}` and `{{password}}`, as in step 2.
4. **Choose the body type.** Use *raw → JSON* for `rag`, `stream`, prompts and `try`. Use
   *form-data* for `images/analyze` (text keys `conversationId` and `question`, and a *File* key
   `image`), for `voice/transcribe` (*File* key `audio`), and for document upload (*File* key
   `files`; add one row per file).
5. **Switch roles.** Pick the other environment and run the *Get the CSRF token* request again.
   This refreshes both the `csrfToken` variable and the cookie.

Postman shows the `stream` response as raw text, so you see the `event:` and `data:` lines.

## Tests

`./mvnw test` needs Docker (Testcontainers) and the variables from `.env`. Some tests start the
whole application against the local `finflow` database.

## Inspect the vector store

```sql
SELECT COUNT(*) FROM vector_store;

SELECT metadata->>'filename' AS filename, COUNT(*) AS chunks
FROM vector_store
GROUP BY 1 ORDER BY 1;

-- Start over (the table is recreated by Spring AI; re-run "Load into search"):
TRUNCATE TABLE vector_store;
```

Connect with `docker compose exec postgres psql -U "$DB_USERNAME" -d finflow`.
