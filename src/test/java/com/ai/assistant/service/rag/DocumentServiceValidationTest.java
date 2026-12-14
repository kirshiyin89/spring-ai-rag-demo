package com.ai.assistant.service.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class DocumentServiceValidationTest {

  private static final byte[] TEXT = "# Gitlab\n\nUse your work email.\n".getBytes(StandardCharsets.UTF_8);

  @Test
  void acceptsAPlainMarkdownFile() {
    assertThat(DocumentService.validationProblem("gitlab-access.md", TEXT)).isNull();
  }

  @Test
  void rejectsNamesThatCouldEscapeTheDocumentsFolder() {
    assertThat(DocumentService.validationProblem("../secrets.md", TEXT)).isNotNull();
    assertThat(DocumentService.validationProblem("sub/dir.md", TEXT)).isNotNull();
    assertThat(DocumentService.validationProblem("a b.md", TEXT)).isNotNull();
    assertThat(DocumentService.validationProblem("notes.txt", TEXT)).isNotNull();
    assertThat(DocumentService.validationProblem(".hidden.md", TEXT)).isNotNull();
    assertThat(DocumentService.validationProblem(null, TEXT)).isNotNull();
  }

  @Test
  void rejectsEmptyFilesAndFilesOverTheLimit() {
    assertThat(DocumentService.validationProblem("empty.md", new byte[0])).isNotNull();

    byte[] tooBig = new byte[DocumentService.MAX_FILE_BYTES + 1];
    java.util.Arrays.fill(tooBig, (byte) 'a');
    assertThat(DocumentService.validationProblem("big.md", tooBig)).isNotNull();
  }

  @Test
  void rejectsBinaryAndNonUtf8Content() {
    byte[] withNul = {'a', 0, 'b'};
    assertThat(DocumentService.validationProblem("binary.md", withNul)).isNotNull();

    byte[] latin1 = {(byte) 0xE9, 't', 'e'};
    assertThat(DocumentService.validationProblem("latin.md", latin1)).isNotNull();
  }

  @Test
  void validateFilenameRejectsTraversal() {
    assertThatThrownBy(() -> DocumentService.validateFilename("../etc/passwd.md"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
