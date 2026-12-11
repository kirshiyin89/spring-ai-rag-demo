package com.ai.assistant.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the FinFlow knowledge base, bound from {@code app.finflow} in application.yaml.
 *
 * <pre>
 * app:
 *   finflow:
 *     knowledge-source: onboarding
 *     knowledge-document-type: internal-documentation
 *     out-of-scope-message: "I can help with ..."
 *     document-metadata:
 *       "[*]": { category: other }
 *       "[gitlab-access.md]": { category: access }
 * </pre>
 *
 * <p>The prompts themselves are plain files under {@code src/main/resources/prompts/}.
 *
 * @param knowledgeSource       stored as the "source" metadata of every indexed chunk
 * @param knowledgeDocumentType stored as the "documentType" metadata of every indexed chunk
 * @param outOfScopeMessage     the reply to questions the classifier marks as unrelated
 * @param documentMetadata      extra metadata per document filename; the key "*" is the default
 */
@ConfigurationProperties(prefix = "app.finflow")
public record FinFlowProperties(
    String knowledgeSource,
    String knowledgeDocumentType,
    String outOfScopeMessage,
    Map<String, Map<String, String>> documentMetadata) {

  private static final String DEFAULT_KEY = "*";

  public FinFlowProperties {
    requireText(knowledgeSource, "app.finflow.knowledge-source");
    requireText(knowledgeDocumentType, "app.finflow.knowledge-document-type");
    requireText(outOfScopeMessage, "app.finflow.out-of-scope-message");
    documentMetadata = documentMetadata == null ? Map.of() : Map.copyOf(documentMetadata);
  }

  /** Metadata for one document: its own entry, or the "*" defaults when it has none. */
  public Map<String, String> metadataFor(String filename) {
    Map<String, String> own = documentMetadata.get(filename);
    return own != null ? own : documentMetadata.getOrDefault(DEFAULT_KEY, Map.of());
  }

  private static void requireText(String value, String property) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(property + " must be set");
    }
  }
}
