package com.ai.assistant.service.rag;

import com.ai.assistant.config.FinFlowProperties;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores the Markdown knowledge files in the database and removes their vectors.
 *
 * <p>The bundled files under {@code classpath:/knowledge/} are copied in the first time the
 * documents table is found empty. After that the database is the source, so an admin can delete
 * or replace a bundled file without it coming back.
 */
@Slf4j
@Service
public class DocumentService {

  static final int MAX_FILES = 100;
  static final int MAX_FILE_BYTES = 1_000_000;

  private static final Pattern FILENAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,150}\\.md");

  private final JdbcTemplate jdbcTemplate;
  private final FinFlowProperties properties;

  public DocumentService(JdbcTemplate jdbcTemplate, FinFlowProperties properties) {
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
  }

  public record StoredDocument(String filename, String content, String uploadedBy,
                               Instant uploadedAt) {
  }

  /** A document as the admin console shows it, with its index status. */
  public record DocumentSummary(String filename, int sizeBytes, String uploadedBy,
                                Instant uploadedAt, int chunks, boolean upToDate) {
  }

  /** The outcome of one file in an upload. */
  public record UploadResult(String filename, boolean saved, String reason) {
  }

  // ---------------------------------------------------------------- reading

  /** Copies the bundled files into the database when no document has been stored yet. */
  @Transactional
  public void seedFromBundledIfNeeded() {
    if (countDocuments() > 0) {
      return;
    }

    for (Resource resource : bundledResources()) {
      String filename = Objects.requireNonNull(resource.getFilename());

      jdbcTemplate.update(
          """
          INSERT INTO documents (filename, content, uploaded_by)
          VALUES (?, ?, 'bundled')
          ON CONFLICT (filename) DO NOTHING
          """,
          filename, readBundled(resource));
    }

    log.info("Copied the bundled documents into the database");
  }

  public List<StoredDocument> findAll() {
    return jdbcTemplate.query(
        """
        SELECT filename, content, uploaded_by, uploaded_at
        FROM documents
        ORDER BY filename
        """,
        (rs, rowNum) -> new StoredDocument(
            rs.getString("filename"),
            rs.getString("content"),
            rs.getString("uploaded_by"),
            rs.getTimestamp("uploaded_at").toInstant()));
  }

  public Optional<StoredDocument> find(String filename) {
    validateFilename(filename);

    return jdbcTemplate.query(
        """
        SELECT filename, content, uploaded_by, uploaded_at
        FROM documents
        WHERE filename = ?
        """,
        (rs, rowNum) -> new StoredDocument(
            rs.getString("filename"),
            rs.getString("content"),
            rs.getString("uploaded_by"),
            rs.getTimestamp("uploaded_at").toInstant()),
        filename).stream().findFirst();
  }

  /**
   * Each document with its chunk count and whether the vectors match its current content.
   * A document is "not up to date" when it was uploaded or changed after its last load.
   */
  public List<DocumentSummary> list() {
    Map<String, VectorInfo> vectors = vectorInfoByFilename();

    return findAll().stream()
        .map(document -> {
          VectorInfo info = vectors.get(document.filename());
          String expectedHash = ContentHash.sha256(
              SectionChunker.VERSION + "\n" + document.content());
          boolean upToDate = info != null && expectedHash.equals(info.hash());

          return new DocumentSummary(
              document.filename(),
              document.content().getBytes(StandardCharsets.UTF_8).length,
              document.uploadedBy(),
              document.uploadedAt(),
              info == null ? 0 : info.chunks(),
              upToDate);
        })
        .toList();
  }

  // ---------------------------------------------------------------- writing

  /**
   * Saves uploaded files, one result per file. A file that fails validation is reported and the
   * others still go through. Replacing an existing file does not count toward the file limit.
   */
  @Transactional
  public List<UploadResult> save(List<UploadedFile> files, String actor) {
    List<UploadResult> results = new java.util.ArrayList<>();
    int existing = countDocuments();

    for (UploadedFile file : files) {
      String reason = validationProblem(file.filename(), file.bytes());
      if (reason != null) {
        results.add(new UploadResult(file.filename(), false, reason));
        continue;
      }

      boolean replacing = find(file.filename()).isPresent();
      if (!replacing && existing >= MAX_FILES) {
        results.add(new UploadResult(file.filename(), false,
            "The limit is " + MAX_FILES + " documents."));
        continue;
      }

      String content = new String(file.bytes(), StandardCharsets.UTF_8);

      jdbcTemplate.update(
          """
          INSERT INTO documents (filename, content, uploaded_by, uploaded_at)
          VALUES (?, ?, ?, CURRENT_TIMESTAMP)
          ON CONFLICT (filename)
          DO UPDATE SET content = EXCLUDED.content,
                        uploaded_by = EXCLUDED.uploaded_by,
                        uploaded_at = EXCLUDED.uploaded_at
          """,
          file.filename(), content, actor);

      if (!replacing) {
        existing++;
      }
      results.add(new UploadResult(file.filename(), true, replacing ? "replaced" : "added"));
    }
    return results;
  }

  /** Deletes a document and its vectors. Returns false when no such document exists. */
  @Transactional
  public boolean delete(String filename) {
    validateFilename(filename);

    int removed = jdbcTemplate.update("DELETE FROM documents WHERE filename = ?", filename);

    jdbcTemplate.update(
        """
        DELETE FROM vector_store
        WHERE metadata->>'source' = ?
          AND metadata->>'filename' = ?
        """,
        properties.knowledgeSource(), filename);

    return removed > 0;
  }

  /** A file from an upload request. */
  public record UploadedFile(String filename, byte[] bytes) {
  }

  // ---------------------------------------------------------------- validation

  /** The reason a file is not acceptable, or null when it is. */
  static String validationProblem(String filename, byte[] bytes) {
    if (filename == null || !FILENAME.matcher(filename).matches()) {
      return "The file name must be letters, digits, dots, dashes or underscores, ending in .md.";
    }
    if (bytes.length == 0) {
      return "The file is empty.";
    }
    if (bytes.length > MAX_FILE_BYTES) {
      return "The file is larger than " + (MAX_FILE_BYTES / 1_000_000) + " MB.";
    }
    for (byte b : bytes) {
      if (b == 0) {
        return "The file is not text (it contains a NUL byte).";
      }
    }
    try {
      StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(java.nio.ByteBuffer.wrap(bytes));
    } catch (CharacterCodingException exception) {
      return "The file is not valid UTF-8 text.";
    }
    return null;
  }

  /** Rejects names that could escape the documents folder (paths, spaces, odd characters). */
  static void validateFilename(String filename) {
    if (filename == null || !FILENAME.matcher(filename).matches()) {
      throw new IllegalArgumentException("Invalid document name: " + filename);
    }
  }

  // ---------------------------------------------------------------- helpers

  private record VectorInfo(int chunks, String hash) {
  }

  private Map<String, VectorInfo> vectorInfoByFilename() {
    Map<String, VectorInfo> byName = new HashMap<>();

    jdbcTemplate.query(
        """
        SELECT metadata->>'filename' AS filename,
               COUNT(*) AS chunks,
               MAX(metadata->>'contentHash') AS content_hash
        FROM vector_store
        WHERE metadata->>'source' = ?
        GROUP BY metadata->>'filename'
        """,
        rs -> {
          byName.put(rs.getString("filename"),
              new VectorInfo(rs.getInt("chunks"), rs.getString("content_hash")));
        },
        properties.knowledgeSource());

    return byName;
  }

  private int countDocuments() {
    Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM documents", Integer.class);
    return count == null ? 0 : count;
  }

  private List<Resource> bundledResources() {
    try {
      return List.of(new PathMatchingResourcePatternResolver()
          .getResources("classpath:/knowledge/*.md"));
    } catch (IOException exception) {
      throw new IllegalStateException("Could not list bundled documents", exception);
    }
  }

  private static String readBundled(Resource resource) {
    try (InputStream inputStream = resource.getInputStream()) {
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read " + resource.getFilename(), exception);
    }
  }
}
