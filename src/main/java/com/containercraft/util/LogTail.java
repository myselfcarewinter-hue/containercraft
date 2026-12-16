package com.containercraft.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads the last N lines of a log file using Java NIO, scanning <em>backwards</em> from the end.
 *
 * <p>Why not {@code Files.readAllLines}? A long-running service can write a log of hundreds of
 * megabytes; loading all of it to show 20 lines would be wasteful. This reads only as many
 * 8 KB blocks from the end as needed.
 */
public final class LogTail {

    private static final int BLOCK = 8192;

    private LogTail() {
    }

    public static List<String> lastLines(Path file, int maxLines) throws IOException {
        if (maxLines <= 0 || !Files.exists(file)) {
            return List.of();
        }
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size == 0) {
                return List.of();
            }
            long pos = size;
            int newlines = 0;
            // Ignore a trailing newline so "a\nb\n" yields [a, b] rather than [a, b, ""].
            byte[] last = new byte[1];
            ch.read(ByteBuffer.wrap(last), size - 1);
            long end = last[0] == '\n' ? size - 1 : size;
            // Windows programs end lines with "\r\n": drop the '\r' too, or the last line keeps it.
            if (end > 0 && end < size) {
                ch.read(ByteBuffer.wrap(last), end - 1);
                if (last[0] == '\r') {
                    end--;
                }
            }
            pos = end;
            long start = 0;
            ByteBuffer buf = ByteBuffer.allocate(BLOCK);
            outer:
            while (pos > 0) {
                int len = (int) Math.min(BLOCK, pos);
                pos -= len;
                buf.clear().limit(len);
                ch.read(buf, pos);
                byte[] bytes = buf.array();
                for (int i = len - 1; i >= 0; i--) {
                    if (bytes[i] == '\n' && ++newlines == maxLines) {
                        start = pos + i + 1;
                        break outer;
                    }
                }
            }
            int length = (int) (end - start);
            ByteBuffer out = ByteBuffer.allocate(length);
            while (out.hasRemaining() && ch.read(out, start + out.position()) > 0) {
                // keep reading until the buffer is full
            }
            String text = new String(out.array(), StandardCharsets.UTF_8);
            List<String> lines = new ArrayList<>(Arrays.asList(text.split("\r?\n", -1)));
            return List.copyOf(lines);
        }
    }
}
