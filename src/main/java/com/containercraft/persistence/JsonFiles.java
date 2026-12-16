package com.containercraft.persistence;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Reads and writes JSON files with one shared, pre-configured Jackson {@link ObjectMapper}.
 *
 * <ul>
 *   <li>Instants are written as ISO-8601 text ({@code 2026-12-09T10:15:30Z}), so files are readable.</li>
 *   <li>Map keys are sorted, so the same data always produces the same bytes (diff-friendly).</li>
 *   <li>Unknown fields are ignored on read, so an older program can read a newer file.</li>
 * </ul>
 *
 * <p><b>Atomic replace:</b> {@link #write} writes to a temporary file in the same folder and then
 * renames it over the target. A crash or power cut during the write leaves either the complete old
 * file or the complete new file, never half a file.
 *
 * <p>Thread-safety: a configured {@code ObjectMapper} is thread-safe. Callers serialize writes to
 * the same file themselves ({@link FileStateStore} methods are synchronized).
 */
final class JsonFiles {

    static final ObjectMapper MAPPER = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private JsonFiles() {
    }

    static <T> T read(Path file, Class<T> type) throws IOException {
        try {
            return MAPPER.readValue(Files.readString(file, StandardCharsets.UTF_8), type);
        } catch (com.fasterxml.jackson.core.JacksonException e) {
            throw new IOException("cannot parse " + file + ": " + e.getOriginalMessage(), e);
        }
    }

    static void write(Path file, Object value) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        try {
            Files.writeString(tmp, MAPPER.writeValueAsString(value) + System.lineSeparator(),
                    StandardCharsets.UTF_8);
            moveIntoPlace(tmp, file);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Renames {@code tmp} over {@code target}. On Windows the rename can fail for a moment with
     * "access denied" while another program (an antivirus scanner, the search indexer) has the old
     * file open, so it is retried a few times.
     */
    private static void moveIntoPlace(Path tmp, Path target) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException e) {
                if (attempt == 5) {
                    throw e;
                }
                try {
                    Thread.sleep(50L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }
}
