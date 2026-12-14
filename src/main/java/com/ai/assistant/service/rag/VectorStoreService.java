package com.ai.assistant.service.rag;

import com.ai.assistant.config.FinFlowProperties;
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
 * Loads the Markdown knowledge documents into the vector store.
 *
 * <p>The documents come from the database ({@code documents}), where the admin console uploads
 * them. The first load copies the bundled files in once. The "source", "documentType" and
 * per-file metadata come from {@link FinFlowProperties}.
 */
@Slf4j
@Service
public class VectorStoreService {

  /** Counts for one load. "updated" documents had changed and were re-indexed. */
  public record LoadResult(int indexed, int updated, int skipped) {
  }

  private final VectorStore vectorStore;
  private final JdbcTemplate jdbcTemplate;
  private final DocumentService documentService;
  private final FinFlowProperties properties;

  public VectorStoreService(
      VectorStore vectorStore,
      JdbcTemplate jdbcTemplate,
      DocumentService documentService,
      FinFlowProperties properties
  ) {
    this.vectorStore = vectorStore;
    this.jdbcTemplate = jdbcTemplate;
    this.documentService = documentService;
    this.properties = properties;
  }

  @Transactional(rollbackFor = Exception.class)
  public LoadResult loadDocuments() {

    documentService.seedFromBundledIfNeeded();

    int indexed = 0;
    int skipped = 0;
    int updated = 0;

    for (DocumentService.StoredDocument document : documentService.findAll()) {

      String filename = document.filename();
      String content = document.content();

      // The chunking version is part of the hash, so a change to the chunking rules
      // re-indexes files whose content did not change.
      String contentHash = ContentHash.sha256(SectionChunker.VERSION + "\n" + content);

      List<String> storedHashes = jdbcTemplate.query(
          """
          SELECT DISTINCT COALESCE(metadata->>'contentHash', '')
          FROM vector_store
          WHERE metadata->>'source' = ?
            AND metadata->>'filename' = ?
          """,
          (rs, rowNum) -> rs.getString(1),
          properties.knowledgeSource(),
          filename
      );

      // Skip unchanged documents.
      if (storedHashes.size() == 1 && storedHashes.getFirst().equals(contentHash)) {
        log.info("Skipping unchanged document: {}", filename);
        skipped++;
        continue;
      }

      // Remove the previous chunks of this document.
      if (!storedHashes.isEmpty()) {
        jdbcTemplate.update(
            """
            DELETE FROM vector_store
            WHERE metadata->>'source' = ?
              AND metadata->>'filename' = ?
            """,
            properties.knowledgeSource(),
            filename
        );

        log.info("Removed old chunks: {}", filename);
        updated++;
      }

      Map<String, Object> metadata = new HashMap<>(properties.metadataFor(filename));
      metadata.put("filename", filename);
      metadata.put("source", properties.knowledgeSource());
      metadata.put("documentType", properties.knowledgeDocumentType());
      metadata.put("sourceDocumentId", filename);
      metadata.put("contentHash", contentHash);

      List<SectionChunker.Section> sections = SectionChunker.fromMarkdown(content);
      String title = SectionChunker.titleOf(sections, filename);

      List<Document> chunks = SectionChunker.chunk(title, sections).stream()
          .map(text -> new Document(text, new HashMap<>(metadata)))
          .toList();

      vectorStore.add(chunks);

      log.info("Indexed {} chunks from {}", chunks.size(), filename);
      indexed++;
    }

    log.info("Document ingestion finished. Indexed: {}, updated: {}, skipped: {}",
        indexed, updated, skipped);

    return new LoadResult(indexed, updated, skipped);
  }
}
