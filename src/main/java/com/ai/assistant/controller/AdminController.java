package com.ai.assistant.controller;

import com.ai.assistant.persistence.Tenant;
import com.ai.assistant.service.AssistantService;
import com.ai.assistant.service.TenantAuditLog;
import com.ai.assistant.service.TenantDocumentService;
import com.ai.assistant.service.TenantDocumentService.UploadedFile;
import com.ai.assistant.service.TenantPromptService;
import com.ai.assistant.service.TenantService;
import com.ai.assistant.service.VectorStoreService;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Admin console API for one tenant's documents, prompts and audit log.
 *
 * <p>The tenant is always the one the logged-in admin belongs to. No request can name another
 * tenant, so an admin cannot change another tenant's data.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

  private final TenantService tenantService;
  private final TenantDocumentService documentService;
  private final VectorStoreService vectorStoreService;
  private final TenantPromptService promptService;
  private final AssistantService assistantService;
  private final TenantAuditLog auditLog;

  public AdminController(
      TenantService tenantService,
      TenantDocumentService documentService,
      VectorStoreService vectorStoreService,
      TenantPromptService promptService,
      AssistantService assistantService,
      TenantAuditLog auditLog) {
    this.tenantService = tenantService;
    this.documentService = documentService;
    this.vectorStoreService = vectorStoreService;
    this.promptService = promptService;
    this.assistantService = assistantService;
    this.auditLog = auditLog;
  }

  public record PromptUpdate(String systemPrompt, String userPrompt) {
  }

  public record TryRequest(String question, String systemPrompt, String userPrompt) {
  }

  // ------------------------------------------------------------------ documents

  @GetMapping("/documents")
  public List<TenantDocumentService.DocumentSummary> listDocuments(Authentication authentication) {
    return documentService.list(tenantFor(authentication));
  }

  @PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public List<TenantDocumentService.UploadResult> uploadDocuments(
      @RequestParam("files") List<MultipartFile> files,
      Authentication authentication) throws IOException {

    Tenant tenant = tenantFor(authentication);
    List<UploadedFile> uploads = new java.util.ArrayList<>();

    for (MultipartFile file : files) {
      uploads.add(new UploadedFile(file.getOriginalFilename(), file.getBytes()));
    }

    List<TenantDocumentService.UploadResult> results =
        documentService.save(tenant, uploads, authentication.getName());

    long saved = results.stream().filter(TenantDocumentService.UploadResult::saved).count();
    auditLog.record(tenant.getId(), authentication.getName(), "DOCUMENTS_UPLOADED",
        saved + " of " + results.size() + " files saved");

    return results;
  }

  @GetMapping(path = "/documents/{filename:.+}", produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> readDocument(@PathVariable String filename,
      Authentication authentication) {
    return documentService.find(tenantFor(authentication), filename)
        .map(document -> ResponseEntity.ok(document.content()))
        .orElse(ResponseEntity.notFound().build());
  }

  @DeleteMapping("/documents/{filename:.+}")
  public ResponseEntity<Void> deleteDocument(@PathVariable String filename,
      Authentication authentication) {
    Tenant tenant = tenantFor(authentication);

    if (!documentService.delete(tenant, filename)) {
      return ResponseEntity.notFound().build();
    }

    auditLog.record(tenant.getId(), authentication.getName(), "DOCUMENT_DELETED", filename);
    return ResponseEntity.noContent().build();
  }

  /** Re-indexes every document whose content changed since its last load. */
  @PostMapping("/documents/load")
  public VectorStoreService.LoadResult loadDocuments(Authentication authentication)
      throws IOException {
    Tenant tenant = tenantFor(authentication);

    VectorStoreService.LoadResult result = vectorStoreService.loadDocuments(tenant);

    auditLog.record(tenant.getId(), authentication.getName(), "DOCUMENTS_LOADED",
        "indexed " + result.indexed() + ", updated " + result.updated()
            + ", skipped " + result.skipped());
    return result;
  }

  // ------------------------------------------------------------------ prompts

  @GetMapping("/prompts")
  public TenantPromptService.Prompts currentPrompts(Authentication authentication) {
    return promptService.current(tenantFor(authentication));
  }

  @PutMapping("/prompts")
  public TenantPromptService.Prompts updatePrompts(@RequestBody PromptUpdate update,
      Authentication authentication) {
    Tenant tenant = tenantFor(authentication);

    promptService.update(tenant, update.systemPrompt(), update.userPrompt(),
        authentication.getName());

    return promptService.current(tenant);
  }

  @PostMapping("/prompts/reset-user")
  public TenantPromptService.Prompts resetUserPrompt(Authentication authentication) {
    Tenant tenant = tenantFor(authentication);

    promptService.resetUserPrompt(tenant, authentication.getName());

    return promptService.current(tenant);
  }

  /** Previous values of one prompt. {@code kind} is SYSTEM or USER. */
  @GetMapping("/prompts/history")
  public List<TenantPromptService.Version> promptHistory(@RequestParam String kind,
      Authentication authentication) {
    return promptService.history(tenantFor(authentication), kind);
  }

  @PostMapping("/prompts/versions/{versionId}/rollback")
  public TenantPromptService.Prompts rollbackPrompt(@PathVariable long versionId,
      Authentication authentication) {
    Tenant tenant = tenantFor(authentication);

    promptService.rollback(tenant, versionId, authentication.getName());

    return promptService.current(tenant);
  }

  /** Answers one question with draft prompts. Nothing is saved and no conversation is kept. */
  @PostMapping("/prompts/try")
  public Map<String, String> tryPrompts(@RequestBody TryRequest request,
      Authentication authentication) {
    Tenant tenant = tenantFor(authentication);

    if (request.question() == null || request.question().isBlank()) {
      throw new IllegalArgumentException("Enter a question to try.");
    }
    if (request.question().length() > PublicChatController.MAX_QUESTION_LENGTH) {
      throw new IllegalArgumentException("The question is too long.");
    }

    String system = request.systemPrompt() == null ? "" : request.systemPrompt().strip();
    TenantPromptService.validateSystem(system);

    String user = request.userPrompt() == null || request.userPrompt().isBlank()
        ? promptService.current(tenant).defaultUserPrompt()
        : request.userPrompt().strip();
    TenantPromptService.validateUser(user);

    String answer = assistantService.trialAnswer(request.question(), tenant, system, user);
    return Map.of("answer", answer == null ? "" : answer);
  }

  // ------------------------------------------------------------------ audit

  @GetMapping("/audit")
  public List<TenantAuditLog.Entry> audit(Authentication authentication) {
    return auditLog.recent(tenantFor(authentication).getId(), 100);
  }

  // ------------------------------------------------------------------ helpers

  private Tenant tenantFor(Authentication authentication) {
    return tenantService.resolveForUsername(authentication.getName());
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException exception) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .body(Map.of("error", exception.getMessage()));
  }

  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<Map<String, String>> conflict(IllegalStateException exception) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(Map.of("error", exception.getMessage()));
  }
}
