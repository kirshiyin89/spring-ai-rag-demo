package com.ai.assistant.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.ClassPathResource;

/** Reads a prompt file from {@code src/main/resources/prompts/}, so prompts are not Java strings. */
final class ClasspathPrompts {

  private ClasspathPrompts() {
  }

  /** @param name the file name without the ".st" extension, for example "issue-draft-system" */
  static String load(String name) {
    ClassPathResource resource = new ClassPathResource("prompts/" + name + ".st");

    try (InputStream inputStream = resource.getInputStream()) {
      return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8).strip();
    } catch (IOException exception) {
      throw new IllegalStateException("Could not read prompt " + name, exception);
    }
  }
}
