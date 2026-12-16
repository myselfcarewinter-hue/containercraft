package com.containercraft.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogTailTest {

    private Path dir;

    @BeforeEach
    void setUp() throws IOException {
        dir = Files.createTempDirectory("cc-logtail");
    }

    @AfterEach
    void tearDown() throws IOException {
        TestFiles.deleteRecursively(dir);
    }

    @Test
    void returnsLastLines() throws IOException {
        Path f = dir.resolve("a.log");
        Files.writeString(f, "one\ntwo\nthree\nfour\n");

        assertEquals(List.of("three", "four"), LogTail.lastLines(f, 2));
    }

    @Test
    void handlesWindowsLineEndings() throws IOException {
        Path f = dir.resolve("crlf.log");
        Files.writeString(f, "one\r\ntwo\r\nthree\r\n");

        assertEquals(List.of("two", "three"), LogTail.lastLines(f, 2));
    }

    @Test
    void returnsWholeFileWhenShorterThanRequested() throws IOException {
        Path f = dir.resolve("b.log");
        Files.writeString(f, "only\nlines");

        assertEquals(List.of("only", "lines"), LogTail.lastLines(f, 10));
    }

    @Test
    void handlesFilesLargerThanOneBlock() throws IOException {
        Path f = dir.resolve("big.log");
        String content = IntStream.range(0, 5000).mapToObj(i -> "line-" + i).collect(Collectors.joining("\n")) + "\n";
        Files.writeString(f, content);

        assertEquals(List.of("line-4997", "line-4998", "line-4999"), LogTail.lastLines(f, 3));
    }

    @Test
    void missingOrEmptyFileGivesEmptyList() throws IOException {
        assertTrue(LogTail.lastLines(dir.resolve("nope.log"), 5).isEmpty());
        Path empty = dir.resolve("empty.log");
        Files.createFile(empty);
        assertTrue(LogTail.lastLines(empty, 5).isEmpty());
    }
}
