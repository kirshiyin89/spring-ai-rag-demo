package com.ai.assistant.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

class FinFlowPropertiesTest {

  private static final Map<String, Map<String, String>> METADATA = Map.of(
      "*", Map.of("category", "other"),
      "gitlab-access.md", Map.of("category", "access"));

  @Test
  void aDocumentWithItsOwnEntryGetsThatEntry() {
    assertThat(properties(METADATA).metadataFor("gitlab-access.md"))
        .containsEntry("category", "access");
  }

  @Test
  void otherDocumentsGetTheDefaultEntry() {
    assertThat(properties(METADATA).metadataFor("new-file.md"))
        .containsEntry("category", "other");
  }

  @Test
  void noMetadataAtAllIsAllowed() {
    assertThat(properties(null).metadataFor("any.md")).isEmpty();
  }

  @Test
  void refusesToStartWithoutAnOutOfScopeMessage() {
    assertThatThrownBy(() -> new FinFlowProperties("onboarding", "internal-documentation", " ", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("out-of-scope-message");
  }

  @Test
  void refusesToStartWithoutAKnowledgeSource() {
    assertThatThrownBy(() -> new FinFlowProperties(null, "internal-documentation", "No.", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("knowledge-source");
  }

  private static FinFlowProperties properties(Map<String, Map<String, String>> metadata) {
    return new FinFlowProperties("onboarding", "internal-documentation", "Out of scope.", metadata);
  }
}
