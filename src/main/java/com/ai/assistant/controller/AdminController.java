package com.ai.assistant.controller;

import com.ai.assistant.controller.dto.ChatLimits;
import com.ai.assistant.service.chat.RagChatService;
import com.ai.assistant.service.prompt.AuditLog;
import com.ai.assistant.service.rag.DocumentService;
import com.ai.assistant.service.rag.DocumentService.UploadedFile;
import com.ai.assistant.service.prompt.PromptService;
import com.ai.assistant.service.rag.VectorStoreService;
import java.io.IOException;
import java.util.ArrayList;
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

/** Admin console API for the knowledge documents, the prompts and the audit log. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

  private final DocumentService documentService;
  private final VectorStoreService vectorStoreService;
  private final PromptService promptService;
  private final RagChatService ragChatService;
  private final AuditLog auditLog;

  public AdminController(
      DocumentService documentService,
      VectorStoreService vectorStoreService,
      PromptService promptService,
      RagChatService ragChatService,
      AuditLog auditLog) {
    this.documentService = documentService;
    this.vectorStoreService = vectorStoreService;
    this.promptService = promptService;
    this.ragChatService = ragChatService;
    this.auditLog = auditLog;
  }

  public record PromptUpdate(String systemPrompt, String userPrompt) {
  }

  public record TryRequest(String question, String systemPrompt, String userPrompt) {
  }

  // ------------------------------------------------------------------ documents

  @GetMapping("/documents")
  public List<DocumentService.DocumentSummary> listDocuments() {
    return documentService.list();
  }

  @PostMapping(path = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public List<DocumentService.UploadResult> uploadDocuments(
      @RequestParam("files") List<MultipartFile> files,
      Authentication authentication) throws IOException {

    List<UploadedFile> uploads = new ArrayList<>();

    for (MultipartFile file : files) {
      uploads.add(new UploadedFile(file.getOriginalFilename(), file.getBytes()));
    }

    List<DocumentService.UploadResult> results =
        documentService.save(uploads, authentication.getName());

    long saved = results.stream().filter(DocumentService.UploadResult::saved).count();
    auditLog.record(authentication.getName(), "DOCUMENTS_UPLOADED",
        saved + " of " + results.size() + " files saved");

    return results;
  }

  @GetMapping(path = "/documents/{filename:.+}", produces = MediaType.TEXT_PLAIN_VALUE)
  public ResponseEntity<String> readDocument(@PathVariable String filename) {
    return documentService.find(filename)
        .map(document -> ResponseEntity.ok(document.content()))
        .orElse(ResponseEntity.notFound().build());
  }

  @DeleteMapping("/documents/{filename:.+}")
  public ResponseEntity<Void> deleteDocument(@PathVariable String filename,
      Authentication authentication) {

    if (!documentService.delete(filename)) {
      return ResponseEntity.notFound().build();
    }

    auditLog.record(authentication.getName(), "DOCUMENT_DELETED", filename);
    return ResponseEntity.noContent().build();
  }

  /** Re-indexes every document whose content changed since its last load. */
  @PostMapping("/documents/load")
  public VectorStoreService.LoadResult loadDocuments(Authentication authentication) {
    VectorStoreService.LoadResult result = vectorStoreService.loadDocuments();

    auditLog.record(authentication.getName(), "DOCUMENTS_LOADED",
        "indexed " + result.indexed() + ", updated " + result.updated()
            + ", skipped " + result.skipped());
    return result;
  }

  // ------------------------------------------------------------------ prompts

  @GetMapping("/prompts")
  public PromptService.Prompts currentPrompts() {
    return promptService.current();
  }

  @PutMapping("/prompts")
  public PromptService.Prompts updatePrompts(@RequestBody PromptUpdate update,
      Authentication authentication) {
    promptService.update(update.systemPrompt(), update.userPrompt(), authentication.getName());

    return promptService.current();
  }

  @PostMapping("/prompts/reset-user")
  public PromptService.Prompts resetUserPrompt(Authentication authentication) {
    promptService.resetUserPrompt(authentication.getName());

    return promptService.current();
  }

  /** Previous values of one prompt. {@code kind} is SYSTEM or USER. */
  @GetMapping("/prompts/history")
  public List<PromptService.Version> promptHistory(@RequestParam String kind) {
    return promptService.history(kind);
  }

  @PostMapping("/prompts/versions/{versionId}/rollback")
  public PromptService.Prompts rollbackPrompt(@PathVariable long versionId,
      Authentication authentication) {
    promptService.rollback(versionId, authentication.getName());

    return promptService.current();
  }

  /** Answers one question with draft prompts. Nothing is saved and no conversation is kept. */
  @PostMapping("/prompts/try")
  public Map<String, String> tryPrompts(@RequestBody TryRequest request) {

    if (request.question() == null || request.question().isBlank()) {
      throw new IllegalArgumentException("Enter a question to try.");
    }
    if (request.question().length() > ChatLimits.MAX_QUESTION_LENGTH) {
      throw new IllegalArgumentException("The question is too long.");
    }

    String system = request.systemPrompt() == null ? "" : request.systemPrompt().strip();
    PromptService.validateSystem(system);

    String user = request.userPrompt() == null || request.userPrompt().isBlank()
        ? promptService.defaultUserPrompt()
        : request.userPrompt().strip();
    PromptService.validateUser(user);

    String answer = ragChatService.trial(request.question(), system, user);
    return Map.of("answer", answer == null ? "" : answer);
  }

  // ------------------------------------------------------------------ audit

  @GetMapping("/audit")
  public List<AuditLog.Entry> audit() {
    return auditLog.recent(100);
  }

  // ------------------------------------------------------------------ errors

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
