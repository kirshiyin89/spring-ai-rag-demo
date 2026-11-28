package com.ai.assistant.service;

import com.ai.assistant.persistence.Tenant;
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
 * Stores each tenant's Markdown knowledge files in the database and removes their vectors.
 *
 * <p>The bundled files under {@code classpath:/tenants/<slug>/} are copied in once, the first
 * time a tenant is loaded. After that the database is the only source, so an admin can delete a
 * bundled file without it coming back.
 */
@Slf4j
@Service
public class TenantDocumentService {

  static final int MAX_FILES_PER_TENANT = 100;
  static final int MAX_FILE_BYTES = 1_000_000;

  private static final Pattern FILENAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,150}\\.md");

  private final JdbcTemplate jdbcTemplate;

  public TenantDocumentService(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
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

  /** Copies the bundled files into the database the first time this tenant is loaded. */
  @Transactional
  public void seedFromBundledIfNeeded(Tenant tenant) {
    Boolean seeded = jdbcTemplate.queryForObject(
        "SELECT documents_seeded FROM tenants WHERE id = ?", Boolean.class, tenant.getId());

    if (Boolean.TRUE.equals(seeded)) {
      return;
    }

    for (Resource resource : bundledResources(tenant)) {
      String filename = Objects.requireNonNull(resource.getFilename());
      String content = readBundled(resource);

      jdbcTemplate.update(
          """
          INSERT INTO tenant_documents (tenant_id, filename, content, uploaded_by)
          VALUES (?, ?, ?, 'bundled')
          ON CONFLICT (tenant_id, filename) DO NOTHING
          """,
          tenant.getId(), filename, content);
    }

    jdbcTemplate.update("UPDATE tenants SET documents_seeded = TRUE WHERE id = ?", tenant.getId());
    log.info("Copied bundled documents into the database for tenant {}", tenant.getSlug());
  }

  public List<StoredDocument> findAll(Tenant tenant) {
    return jdbcTemplate.query(
        """
        SELECT filename, content, uploaded_by, uploaded_at
        FROM tenant_documents
        WHERE tenant_id = ?
        ORDER BY filename
        """,
        (rs, rowNum) -> new StoredDocument(
            rs.getString("filename"),
            rs.getString("content"),
            rs.getString("uploaded_by"),
            rs.getTimestamp("uploaded_at").toInstant()),
        tenant.getId());
  }

  public Optional<StoredDocument> find(Tenant tenant, String filename) {
    validateFilename(filename);

    return jdbcTemplate.query(
        """
        SELECT filename, content, uploaded_by, uploaded_at
        FROM tenant_documents
        WHERE tenant_id = ? AND filename = ?
        """,
        (rs, rowNum) -> new StoredDocument(
            rs.getString("filename"),
            rs.getString("content"),
            rs.getString("uploaded_by"),
            rs.getTimestamp("uploaded_at").toInstant()),
        tenant.getId(), filename).stream().findFirst();
  }

  /**
   * Each document with its chunk count and whether the vectors match its current content.
   * A document is "not up to date" when it was uploaded or changed after its last load.
   */
  public List<DocumentSummary> list(Tenant tenant) {
    Map<String, VectorInfo> vectors = vectorInfoByFilename(tenant);

    return findAll(tenant).stream()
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
  public List<UploadResult> save(Tenant tenant, List<UploadedFile> files, String actor) {
    List<UploadResult> results = new java.util.ArrayList<>();
    int existing = countDocuments(tenant);

    for (UploadedFile file : files) {
      String reason = validationProblem(file.filename(), file.bytes());
      if (reason != null) {
        results.add(new UploadResult(file.filename(), false, reason));
        continue;
      }

      boolean replacing = find(tenant, file.filename()).isPresent();
      if (!replacing && existing >= MAX_FILES_PER_TENANT) {
        results.add(new UploadResult(file.filename(), false,
            "The limit is " + MAX_FILES_PER_TENANT + " documents per tenant."));
        continue;
      }

      String content = new String(file.bytes(), StandardCharsets.UTF_8);

      jdbcTemplate.update(
          """
          INSERT INTO tenant_documents (tenant_id, filename, content, uploaded_by, uploaded_at)
          VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP)
          ON CONFLICT (tenant_id, filename)
          DO UPDATE SET content = EXCLUDED.content,
                        uploaded_by = EXCLUDED.uploaded_by,
                        uploaded_at = EXCLUDED.uploaded_at
          """,
          tenant.getId(), file.filename(), content, actor);

      if (!replacing) {
        existing++;
      }
      results.add(new UploadResult(file.filename(), true, replacing ? "replaced" : "added"));
    }
    return results;
  }

  /** Deletes a document and its vectors. Returns false when no such document exists. */
  @Transactional
  public boolean delete(Tenant tenant, String filename) {
    validateFilename(filename);

    int removed = jdbcTemplate.update(
        "DELETE FROM tenant_documents WHERE tenant_id = ? AND filename = ?",
        tenant.getId(), filename);

    jdbcTemplate.update(
        """
        DELETE FROM vector_store
        WHERE metadata->>'tenantId' = ?
          AND metadata->>'source' = ?
          AND metadata->>'filename' = ?
        """,
        tenant.getId().toString(), tenant.getKnowledgeSource(), filename);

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

  /** Rejects names that could escape the tenant's documents (paths, spaces, odd characters). */
  static void validateFilename(String filename) {
    if (filename == null || !FILENAME.matcher(filename).matches()) {
      throw new IllegalArgumentException("Invalid document name: " + filename);
    }
  }

  // ---------------------------------------------------------------- helpers

  private record VectorInfo(int chunks, String hash) {
  }

  private Map<String, VectorInfo> vectorInfoByFilename(Tenant tenant) {
    Map<String, VectorInfo> byName = new HashMap<>();

    jdbcTemplate.query(
        """
        SELECT metadata->>'filename' AS filename,
               COUNT(*) AS chunks,
               MAX(metadata->>'contentHash') AS content_hash
        FROM vector_store
        WHERE metadata->>'tenantId' = ?
          AND metadata->>'source' = ?
        GROUP BY metadata->>'filename'
        """,
        rs -> {
          byName.put(rs.getString("filename"),
              new VectorInfo(rs.getInt("chunks"), rs.getString("content_hash")));
        },
        tenant.getId().toString(), tenant.getKnowledgeSource());

    return byName;
  }

  private int countDocuments(Tenant tenant) {
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM tenant_documents WHERE tenant_id = ?", Integer.class, tenant.getId());
    return count == null ? 0 : count;
  }

  private List<Resource> bundledResources(Tenant tenant) {
    if (!tenant.getSlug().matches("[a-z0-9-]+")) {
      throw new IllegalArgumentException("Invalid tenant slug: " + tenant.getSlug());
    }
    try {
      return List.of(new PathMatchingResourcePatternResolver()
          .getResources("classpath:/tenants/" + tenant.getSlug() + "/*.md"));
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
