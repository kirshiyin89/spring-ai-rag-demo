package com.ai.assistant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class TenantDocumentValidationTest {

  private static final byte[] TEXT = "# Gitlab\n\nUse your work email.\n".getBytes(StandardCharsets.UTF_8);

  @Test
  void acceptsAPlainMarkdownFile() {
    assertThat(TenantDocumentService.validationProblem("gitlab-access.md", TEXT)).isNull();
  }

  @Test
  void rejectsNamesThatCouldEscapeTheTenantFolder() {
    assertThat(TenantDocumentService.validationProblem("../secrets.md", TEXT)).isNotNull();
    assertThat(TenantDocumentService.validationProblem("sub/dir.md", TEXT)).isNotNull();
    assertThat(TenantDocumentService.validationProblem("a b.md", TEXT)).isNotNull();
    assertThat(TenantDocumentService.validationProblem("notes.txt", TEXT)).isNotNull();
    assertThat(TenantDocumentService.validationProblem(".hidden.md", TEXT)).isNotNull();
    assertThat(TenantDocumentService.validationProblem(null, TEXT)).isNotNull();
  }

  @Test
  void rejectsEmptyFilesAndFilesOverTheLimit() {
    assertThat(TenantDocumentService.validationProblem("empty.md", new byte[0])).isNotNull();

    byte[] tooBig = new byte[TenantDocumentService.MAX_FILE_BYTES + 1];
    java.util.Arrays.fill(tooBig, (byte) 'a');
    assertThat(TenantDocumentService.validationProblem("big.md", tooBig)).isNotNull();
  }

  @Test
  void rejectsBinaryAndNonUtf8Content() {
    byte[] withNul = {'a', 0, 'b'};
    assertThat(TenantDocumentService.validationProblem("binary.md", withNul)).isNotNull();

    byte[] latin1 = {(byte) 0xE9, 't', 'e'};
    assertThat(TenantDocumentService.validationProblem("latin.md", latin1)).isNotNull();
  }

  @Test
  void validateFilenameRejectsTraversal() {
    assertThatThrownBy(() -> TenantDocumentService.validateFilename("../etc/passwd.md"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
