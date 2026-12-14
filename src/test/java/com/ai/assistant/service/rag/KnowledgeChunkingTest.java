package com.ai.assistant.service.rag;

import static org.assertj.core.api.Assertions.assertThat;

import com.ai.assistant.service.rag.SectionChunker.Section;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Checks the chunking of the real knowledge files, the same way {@code VectorStoreService}
 * indexes them. These are the properties that make a chunk usable for retrieval:
 * <ul>
 *   <li>no chunk is longer than the limit, so the embedding model sees all of it;</li>
 *   <li>every chunk starts with its label, so it carries its page and section;</li>
 *   <li>no word of the source is lost.</li>
 * </ul>
 * Tests that run the whole pipeline with embeddings are in the evaluation test.
 */
class KnowledgeChunkingTest {

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

  @Test
  void everyBundledFileProducesChunks() throws Exception {
    List<BundledFile> files = bundledFiles();

    assertThat(files).isNotEmpty();
    assertThat(files).allSatisfy(file -> assertThat(file.chunks()).as(file.name()).isNotEmpty());
  }

  @Test
  void noChunkExceedsTheLimit() throws Exception {
    for (BundledFile file : bundledFiles()) {
      assertThat(file.chunks())
          .as(file.name())
          .allSatisfy(chunk -> assertThat(chunk.length())
              .isLessThanOrEqualTo(SectionChunker.MAX_CHUNK_CHARS));
    }
  }

  @Test
  void everyChunkStartsWithThePageTitleLabel() throws Exception {
    for (BundledFile file : bundledFiles()) {
      String pageTitle = file.title();

      assertThat(file.chunks())
          .as(file.name())
          .allSatisfy(chunk -> assertThat(chunk.split("\n", 2)[0])
              .as("label of a chunk from " + file.name())
              .startsWith(pageTitle));
    }
  }

  @Test
  void noWordOfTheSourceIsLostInChunking() throws Exception {
    for (BundledFile file : bundledFiles()) {
      Set<String> sourceWords = words(file.markdown());
      Set<String> chunkWords = new HashSet<>();
      file.chunks().forEach(chunk -> chunkWords.addAll(words(chunk)));

      Set<String> missing = new HashSet<>(sourceWords);
      missing.removeAll(chunkWords);

      assertThat(missing)
          .as("words of " + file.name() + " that appear in no chunk")
          .isEmpty();
    }
  }

  @Test
  void reportsChunkSizesPerFileForReview() throws Exception {
    // Printed for a human to judge: a file with many tiny chunks, or one giant chunk, is the
    // sign that the chunking rules need a change. The numbers are not asserted.
    System.out.println("\nfile                          chunks   min   median   max");
    for (BundledFile file : bundledFiles()) {
      List<Integer> lengths = file.chunks().stream().map(String::length).sorted().toList();
      System.out.printf("%-28s  %5d  %4d  %7d  %4d%n",
          file.name(), lengths.size(), lengths.getFirst(),
          lengths.get(lengths.size() / 2), lengths.getLast());
    }
  }

  /** A bundled knowledge file and its chunks, built the way the indexer builds them. */
  private record BundledFile(String name, String markdown, String title, List<String> chunks) {
  }

  private static List<BundledFile> bundledFiles() throws Exception {
    Resource[] resources = new PathMatchingResourcePatternResolver()
        .getResources("classpath:/knowledge/*.md");

    return Arrays.stream(resources)
        .sorted((a, b) -> a.getFilename().compareTo(b.getFilename()))
        .map(KnowledgeChunkingTest::build)
        .toList();
  }

  private static BundledFile build(Resource resource) {
    try {
      String markdown = resource.getContentAsString(StandardCharsets.UTF_8);
      List<Section> sections = SectionChunker.fromMarkdown(markdown);
      String title = SectionChunker.titleOf(sections, resource.getFilename());

      return new BundledFile(resource.getFilename(), markdown, title,
          SectionChunker.chunk(title, sections));
    } catch (Exception exception) {
      throw new IllegalStateException("Could not chunk " + resource.getFilename(), exception);
    }
  }

  private static Set<String> words(String text) {
    Set<String> words = new HashSet<>();
    var matcher = WORD.matcher(text.toLowerCase(java.util.Locale.ROOT));
    while (matcher.find()) {
      words.add(matcher.group());
    }
    return words;
  }
}
