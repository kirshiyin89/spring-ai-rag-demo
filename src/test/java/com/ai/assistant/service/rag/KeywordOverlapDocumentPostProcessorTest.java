package com.ai.assistant.service.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;

class KeywordOverlapDocumentPostProcessorTest {

  private final KeywordOverlapDocumentPostProcessor postProcessor =
      new KeywordOverlapDocumentPostProcessor();

  @Test
  void promotesTheChunkThatSharesMoreWordsWithTheQuestion() {
    Query query = Query.builder()
        .text("Who approves a paid software license request?")
        .build();

    Document general = new Document(
        "Software requests: employees should contact IT to request software. "
            + "The IT team reviews installation requests.",
        Map.of("filename", "software-license-request.md"));
    Document specific = new Document(
        "Software license approval: a manager approves the business need for paid software. "
            + "IT reviews the request before purchase.",
        Map.of("filename", "license-approval.md"));

    List<Document> reranked = postProcessor.process(query, List.of(general, specific));

    assertThat(reranked)
        .extracting(document -> document.getMetadata().get("filename"))
        .containsExactly("license-approval.md", "software-license-request.md");
  }
}
