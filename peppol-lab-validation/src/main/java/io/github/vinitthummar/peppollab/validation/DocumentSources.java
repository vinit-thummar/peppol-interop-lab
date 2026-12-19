package io.github.vinitthummar.peppollab.validation;

import io.github.vinitthummar.peppollab.api.AdapterException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * Loads a business document named by a scenario.
 *
 * <ul>
 *   <li>{@code bundled:<name>.xml} — a synthetic document shipped with the laboratory;
 *   <li>{@code file:/absolute/path.xml} or a plain path — a local file, relative paths resolving
 *       against the working directory.
 * </ul>
 */
final class DocumentSources {
  static final String BUNDLED_PREFIX = "bundled:";
  static final String BUNDLED_DIRECTORY = "/peppol-lab/documents/v0.1/";
  static final int MAX_DOCUMENT_BYTES = 16 * 1024 * 1024;
  private static final Pattern BUNDLED_NAME = Pattern.compile("[a-z0-9][a-z0-9.-]*\\.xml");

  private DocumentSources() {}

  static byte[] load(String reference) throws AdapterException {
    if (reference == null || reference.isBlank()) {
      throw new AdapterException("Document validation requires a 'document' reference", true);
    }
    if (reference.startsWith(BUNDLED_PREFIX)) return bundled(reference);
    Path path;
    try {
      path = reference.startsWith("file:") ? Path.of(URI.create(reference)) : Path.of(reference);
    } catch (RuntimeException ex) {
      throw new AdapterException("Invalid document reference '" + reference + "'", true);
    }
    try {
      if (!Files.isRegularFile(path)) {
        throw new AdapterException("Document file not found: " + reference, true);
      }
      if (Files.size(path) > MAX_DOCUMENT_BYTES) {
        throw new AdapterException("Document exceeds " + MAX_DOCUMENT_BYTES + " bytes", true);
      }
      return Files.readAllBytes(path);
    } catch (IOException ex) {
      throw new AdapterException("Cannot read document " + reference, ex, true);
    }
  }

  private static byte[] bundled(String reference) throws AdapterException {
    String name = reference.substring(BUNDLED_PREFIX.length());
    if (!BUNDLED_NAME.matcher(name).matches()) {
      throw new AdapterException("Invalid bundled document name '" + name + "'", true);
    }
    try (InputStream in = DocumentSources.class.getResourceAsStream(BUNDLED_DIRECTORY + name)) {
      if (in == null) throw new AdapterException("Bundled document not found: " + reference, true);
      byte[] bytes = in.readNBytes(MAX_DOCUMENT_BYTES + 1);
      if (bytes.length > MAX_DOCUMENT_BYTES) {
        throw new AdapterException("Document exceeds " + MAX_DOCUMENT_BYTES + " bytes", true);
      }
      return bytes;
    } catch (IOException ex) {
      throw new AdapterException("Cannot read bundled document " + reference, ex, true);
    }
  }
}
