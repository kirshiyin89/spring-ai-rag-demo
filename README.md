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
