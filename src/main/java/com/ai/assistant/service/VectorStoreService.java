package com.ai.assistant.service;

import com.ai.assistant.persistence.Tenant;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loads a tenant's Markdown knowledge documents into the vector store.
 *
 * <p>The documents come from the database ({@code tenant_documents}), where the admin console
 * uploads them. The first load copies the bundled classpath files in once. The "source",
 * "documentType" and per-file metadata come from the tenant's row, so a new tenant needs no
 * change here.
 */
@Slf4j
@Service
public class VectorStoreService {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String DEFAULT_METADATA_KEY = "*";

  /** Counts for one load. "updated" documents had changed and were re-indexed. */
  public record LoadResult(int indexed, int updated, int skipped) {
  }

  private final VectorStore vectorStore;
  private final JdbcTemplate jdbcTemplate;
  private final TenantDocumentService documentService;

  public VectorStoreService(
      VectorStore vectorStore,
      JdbcTemplate jdbcTemplate,
      TenantDocumentService documentService
  ) {
    this.vectorStore = vectorStore;
    this.jdbcTemplate = jdbcTemplate;
    this.documentService = documentService;
  }

  @Transactional(rollbackFor = Exception.class)
  public LoadResult loadDocuments(Tenant tenant) {

    documentService.seedFromBundledIfNeeded(tenant);

    int indexed = 0;
    int skipped = 0;
    int updated = 0;

    for (TenantDocumentService.StoredDocument document : documentService.findAll(tenant)) {

      String filename = document.filename();
      String content = document.content();

      // The chunking version is part of the hash, so a change to the chunking rules
      // re-indexes files whose content did not change.
      String contentHash = ContentHash.sha256(SectionChunker.VERSION + "\n" + content);
      Long tenantId = tenant.getId();

      // Check the content hash within the current tenant and source only.
      List<String> storedHashes = jdbcTemplate.query(
          """
          SELECT DISTINCT COALESCE(metadata->>'contentHash', '')
          FROM vector_store
          WHERE metadata->>'tenantId' = ?
            AND metadata->>'source' = ?
            AND metadata->>'filename' = ?
          """,
          (rs, rowNum) -> rs.getString(1),
          tenantId.toString(),
          tenant.getKnowledgeSource(),
          filename
      );

      // Skip unchanged documents.
      if (storedHashes.size() == 1
          && storedHashes.getFirst().equals(contentHash)) {

        log.info(
            "Skipping unchanged document for tenant {}: {}",
            tenant.getSlug(),
            filename
        );

        skipped++;
        continue;
      }

      // Remove previous chunks belonging to this tenant only.
      if (!storedHashes.isEmpty()) {

        jdbcTemplate.update(
            """
            DELETE FROM vector_store
            WHERE metadata->>'tenantId' = ?
              AND metadata->>'source' = ?
              AND metadata->>'filename' = ?
            """,
            tenantId.toString(),
            tenant.getKnowledgeSource(),
            filename
        );

        log.info(
            "Removed old chunks for tenant {}: {}",
            tenant.getSlug(),
            filename
        );

        updated++;
      }

      Map<String, Object> metadata =
          createMetadata(filename, tenant);

      metadata.put("source", tenant.getKnowledgeSource());
      metadata.put("documentType", tenant.getKnowledgeDocumentType());
      metadata.put(
          "sourceDocumentId",
          tenant.getSlug() + ":" + filename
      );
      metadata.put("contentHash", contentHash);

      List<SectionChunker.Section> sections = SectionChunker.fromMarkdown(content);
      String title = SectionChunker.titleOf(sections, filename);

      List<Document> chunks = SectionChunker.chunk(title, sections).stream()
          .map(text -> new Document(text, new HashMap<>(metadata)))
          .toList();

      vectorStore.add(chunks);

      log.info(
          "Indexed {} chunks for tenant {} from {}",
          chunks.size(),
          tenant.getSlug(),
          filename
      );

      indexed++;
    }

    log.info(
        "Document ingestion finished for tenant {}. Indexed: {}, updated: {}, skipped: {}",
        tenant.getSlug(),
        indexed,
        updated,
        skipped
    );

    return new LoadResult(indexed, updated, skipped);
  }

  /**
   * Builds the per-document metadata from the tenant's {@code document_metadata} JSON.
   * A document without its own entry gets the entry under the "*" key.
   */
  private Map<String, Object> createMetadata(
      String filename,
      Tenant tenant
  ) {

    Map<String, Object> metadata = new HashMap<>();

    // Shared metadata: every document must have a tenant ID.
    metadata.put("tenantId", tenant.getId());
    metadata.put("filename", filename);

    Map<String, Map<String, String>> byFilename = parseDocumentMetadata(tenant);
    Map<String, String> attributes = byFilename.containsKey(filename)
        ? byFilename.get(filename)
        : byFilename.getOrDefault(DEFAULT_METADATA_KEY, Map.of());

    metadata.putAll(attributes);

    return metadata;
  }

  private Map<String, Map<String, String>> parseDocumentMetadata(Tenant tenant) {
    String json = tenant.getDocumentMetadata();
    if (json == null || json.isBlank()) {
      return Map.of();
    }

    try {
      return JSON.readValue(json, new TypeReference<Map<String, Map<String, String>>>() {
      });
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException(
          "Tenant " + tenant.getSlug() + " has invalid document_metadata JSON", exception);
    }
  }
}
