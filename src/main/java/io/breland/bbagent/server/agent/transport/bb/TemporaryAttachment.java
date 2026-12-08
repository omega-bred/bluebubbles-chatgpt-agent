package io.breland.bbagent.server.agent.transport.bb;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/** Owns a temporary attachment file for the duration of a download or upload. */
public record TemporaryAttachment(Path path) implements AutoCloseable {
  public static TemporaryAttachment create(String prefix, String suffix) throws IOException {
    return new TemporaryAttachment(Files.createTempFile(prefix, suffix));
  }

  /** Bound the actual read even if the file changes after the size check. */
  public Optional<byte[]> readWithinLimit(int maxBytes) throws IOException {
    if (Files.size(path) > maxBytes) return Optional.empty();
    try (var input = Files.newInputStream(path)) {
      byte[] bytes = input.readNBytes(maxBytes + 1);
      return bytes.length > maxBytes ? Optional.empty() : Optional.of(bytes);
    }
  }

  @Override
  public void close() {
    try {
      Files.deleteIfExists(path);
    } catch (IOException ignored) {
      // Best effort cleanup.
    }
  }
}
