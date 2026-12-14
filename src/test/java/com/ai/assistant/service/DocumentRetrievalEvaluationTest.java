package com.ai.assistant.service;

import com.ai.assistant.service.rag.KeywordOverlapDocumentPostProcessor;
import com.ai.assistant.service.rag.SectionChunker;

import static org.assertj.core.api.Assertions.assertThat;

import com.ai.assistant.service.rag.SectionChunker.Section;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.transformers.TransformersEmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Measures retrieval on the real knowledge files: for each employee question, is the document
 * that answers it near the top of the results?
 *
 * <p>The pipeline is the production one, without the LLM query expansion: the bundled files are
 * chunked with {@link SectionChunker}, embedded with the local ONNX model, stored in pgvector,
 * searched with the same top-k and similarity threshold as {@code app.rag}, and re-ranked with
 * {@link KeywordOverlapDocumentPostProcessor}.
 *
 * <p>This test downloads the embedding model on first run and starts a PostgreSQL container, so
 * it is tagged {@code evaluation} and skipped by the default build. Run it with:
 * {@code ./mvnw test -Dsurefire.groups=evaluation -Dsurefire.excludedGroups=}
 *
 * <p>If a question fails, the assertion message shows the full ranking. Fix the chunking or the
 * wording of the document first; only change the question if it is not something an employee
 * would reasonably ask.
 */
@Tag("evaluation")
@Testcontainers
class DocumentRetrievalEvaluationTest {

  /** Same as {@code app.rag.similarity-threshold} in application.yaml. */
  private static final double SIMILARITY_THRESHOLD = 0.25;
  /** Same as the top-k in {@code AiConfig}. */
  private static final int TOP_K = 10;
  /** An employee sees the first few sources, so the right one must be in the top three. */
  private static final int VISIBLE_RANK = 3;

  record GoldenQuestion(String question, String expectedFilename) {
  }

  static final List<GoldenQuestion> GOLDEN_QUESTIONS = List.of(
      // Direct questions
      new GoldenQuestion("Who should I contact to request GitLab access?", "gitlab-access.md"),
      new GoldenQuestion("How can I connect to the company VPN?", "vpn-and-wlan-access.md"),
      new GoldenQuestion("Can I install any software I want?", "software-license-request.md"),
      new GoldenQuestion("What does FinFlow Technologies do?", "company-overview.md"),
      new GoldenQuestion("How do I request a company laptop?", "laptop-request.md"),
      new GoldenQuestion("Who approves a paid software license request?", "software-license-request.md"),
      new GoldenQuestion("What are the IT Service Desk opening hours?", "it-service-desk-contacts.md"),

      // Paraphrased questions
      new GoldenQuestion("I need access to our Git repositories. How do I get it?", "gitlab-access.md"),
      new GoldenQuestion("I work from home. How do I connect to the company network?", "vpn-and-wlan-access.md"),
      new GoldenQuestion("My laptop is too old. How can I get a replacement?", "laptop-request.md"),
      new GoldenQuestion("I just joined the company. What should I do first?", "new-employee-onboarding.md"),
      new GoldenQuestion("What information must I include when submitting a software license request?",
          "software-license-request.md"),
      new GoldenQuestion("What equipment can I get for my home office?", "equipment-request.md"),
      new GoldenQuestion("What should I do if my laptop is lost or stolen?", "laptop-request.md"),
      new GoldenQuestion("My laptop will not start. How fast will IT respond?", "it-service-desk-contacts.md"),

      // Questions about production deployment, which the access documents must answer
      new GoldenQuestion("Can I deploy directly to production?", "gitlab-access.md"),
      new GoldenQuestion("how i get prod deploy access?", "gitlab-access.md"),
      new GoldenQuestion("can i deploy directly to production without testing?", "gitlab-access.md")
  );

  @Container
  // Same image as docker-compose: the pgvector extension is needed by the vector store.
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
      DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
      .withDatabaseName("retrieval")
      .withUsername("retrieval")
      .withPassword("retrieval");

  private static VectorStore vectorStore;
  private static final KeywordOverlapDocumentPostProcessor POST_PROCESSOR =
      new KeywordOverlapDocumentPostProcessor();

  @BeforeAll
  static void indexTheBundledKnowledge() throws Exception {
    TransformersEmbeddingModel embeddings = new TransformersEmbeddingModel();
    embeddings.afterPropertiesSet();

    JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    PgVectorStore store = PgVectorStore.builder(jdbc, embeddings)
        .dimensions(embeddings.dimensions())
        .initializeSchema(true)
        .build();
    store.afterPropertiesSet();
    vectorStore = store;

    vectorStore.add(bundledChunks());
  }

  static Stream<Arguments> goldenQuestions() {
    return GOLDEN_QUESTIONS.stream()
        .map(question -> Arguments.of(question.question(), question.expectedFilename()));
  }

  @ParameterizedTest(name = "{1} <- \"{0}\"")
  @MethodSource("goldenQuestions")
  void theDocumentThatAnswersTheQuestionIsVisible(String question, String expectedFilename) {
    List<String> ranking = rankedFilenames(question);

    assertThat(ranking.stream().limit(VISIBLE_RANK).toList())
        .as("top %d for \"%s\" (full ranking: %s)", VISIBLE_RANK, question, ranking)
        .contains(expectedFilename);
  }

  @Test
  void printsTheRetrievalReport() {
    int hitsAtOne = 0;
    int hitsAtVisibleRank = 0;
    double reciprocalRankSum = 0;

    System.out.println("=== Retrieval report (threshold " + SIMILARITY_THRESHOLD + ", top-k "
        + TOP_K + ") ===");
    for (GoldenQuestion golden : GOLDEN_QUESTIONS) {
      List<String> ranking = rankedFilenames(golden.question());
      int rank = ranking.indexOf(golden.expectedFilename()) + 1;

      if (rank == 1) {
        hitsAtOne++;
      }
      if (rank >= 1 && rank <= VISIBLE_RANK) {
        hitsAtVisibleRank++;
      }
      if (rank >= 1) {
        reciprocalRankSum += 1.0 / rank;
      }
      System.out.printf("rank %-3s %-32s %s%n",
          rank == 0 ? "-" : String.valueOf(rank), golden.expectedFilename(), golden.question());
    }

    int total = GOLDEN_QUESTIONS.size();
    System.out.printf("hit@1 %d/%d, hit@%d %d/%d, MRR %.3f%n",
        hitsAtOne, total, VISIBLE_RANK, hitsAtVisibleRank, total, reciprocalRankSum / total);
  }

  /** Filenames in the order the production pipeline would show them, each listed once. */
  static List<String> rankedFilenames(String question) {
    List<Document> found = vectorStore.similaritySearch(SearchRequest.builder()
        .query(question)
        .topK(TOP_K)
        .similarityThreshold(SIMILARITY_THRESHOLD)
        .build());

    return POST_PROCESSOR.process(new Query(question), found).stream()
        .map(document -> String.valueOf(document.getMetadata().get("filename")))
        .distinct()
        .toList();
  }

  private static List<Document> bundledChunks() throws Exception {
    Resource[] resources = new PathMatchingResourcePatternResolver()
        .getResources("classpath:/knowledge/*.md");

    List<Document> chunks = new ArrayList<>();
    for (Resource resource : resources) {
      String filename = resource.getFilename();
      String markdown = resource.getContentAsString(StandardCharsets.UTF_8);
      List<Section> sections = SectionChunker.fromMarkdown(markdown);
      String title = SectionChunker.titleOf(sections, filename);

      for (String text : SectionChunker.chunk(title, sections)) {
        chunks.add(new Document(text, new HashMap<>(Map.of("filename", filename))));
      }
    }
    return chunks;
  }
}
