package com.containercraft.events;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;

/**
 * Append-only, file-based event log: the source of truth of what happened (decision 2, spec Module H).
 *
 * <h2>Format (JSON Lines, one event per line)</h2>
 * <pre>
 * {"seq":12,"crc":"9f3a01bc","event":{"v":1,"id":"...","type":"PROCESS_CRASHED","at":"2026-...Z",
 *  "workload":"api","instance":"api-1","data":{"exitCode":"3","from":"RUNNING",...}}}
 * </pre>
 * <ul>
 *   <li><b>Ordering</b>: {@code seq} starts at 1 and grows by exactly 1 per line. The log order is the
 *       order events were published (the publisher is synchronized). Timestamps are informative;
 *       {@code seq} is the order.</li>
 *   <li><b>Integrity</b>: {@code crc} is the CRC32 (8 hex digits) of the exact UTF-8 bytes of the
 *       {@code event} object as written. Any change to those bytes is detected.</li>
 *   <li><b>Versioning</b>: {@code v} is the event schema version ({@link DomainEvent#SCHEMA_VERSION}).
 *       A newer version is refused with a clear message; unknown data keys are simply kept.</li>
 *   <li><b>Append only</b>: lines are only ever added. The one exception is recovery below.</li>
 * </ul>
 *
 * <h2>Recovery after an interrupted write</h2>
 * A crash or power cut during {@link #append} can leave a <em>last</em> line that is unfinished (no
 * newline) or damaged (bad JSON, wrong CRC). {@link #recover} cuts the file back to the end of the
 * last good line and reports it. A bad line <em>before</em> the last one cannot come from an
 * interrupted append, so it is real damage: {@link CorruptEventLogException}, nothing is changed.
 *
 * <p>Thread-safe: {@code append}, {@code recover} and {@code readAll} are {@code synchronized}.
 * With {@code sync = true} every append is forced to disk before it returns.
 */
public final class EventLog implements AutoCloseable {

    /** An event with its position in the log. */
    /** Thrown by {@link #append} after {@link #close}: the log no longer takes events. */
    public static final class ClosedException extends IOException {
        public ClosedException(Path file) {
            super("the event log " + file + " is closed");
        }
    }

    public record Stored(long seq, DomainEvent event) {
    }

    /**
     * What {@link #recover} found.
     *
     * @param events          number of good events in the log
     * @param truncatedBytes  bytes cut off the end (0 if the log was intact)
     * @param detail          human-readable description, empty if nothing was repaired
     */
    public record Recovery(long events, long truncatedBytes, String detail) {
        public boolean repaired() {
            return truncatedBytes > 0;
        }
    }

    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final Pattern LINE = Pattern.compile("^\\{\"seq\":(\\d+),\"crc\":\"([0-9a-f]{8})\",\"event\":(.*)\\}$");

    private final Path file;
    private final boolean sync;
    private FileChannel channel;
    private Recovery recovery;
    private long lastSeq;
    private boolean closed;
    private long end = -1;                                     // length of the complete lines; -1 = unknown

    /**
     * @param file the log file (created on first append if missing)
     * @param sync force every append to disk (real mode); false for tests and simulations
     */
    public EventLog(Path file, boolean sync) {
        this.file = file;
        this.sync = sync;
    }

    public Path file() {
        return file;
    }

    // ------------------------------------------------------------------ writing

    /**
     * Appends one event and returns its sequence number. Recovers the log first if that has not
     * happened yet.
     *
     * <p><b>Interrupts.</b> A {@link FileChannel} closes itself when the writing thread is interrupted
     * (ClosedByInterruptException), and would then refuse every later write from any thread. Shutdown
     * interrupts the control thread ({@code shutdownNow}) while it may be recording an event, so the
     * interrupt flag is cleared for the write and restored afterwards; if an interrupt still arrives
     * during the write, the file is reopened, a half-written line is cut off (a damaged line in the
     * middle would make the log refuse to start) and the event is written again.
     *
     * @throws ClosedException after {@link #close}
     */
    public synchronized long append(DomainEvent event) throws IOException {
        if (closed) {
            throw new ClosedException(file);
        }
        boolean interrupted = Thread.interrupted();
        try {
            recover();
            long seq = lastSeq + 1;
            byte[] bytes = (line(seq, event) + "\n").getBytes(StandardCharsets.UTF_8);
            for (int attempt = 1; ; attempt++) {
                try {
                    write(bytes);
                    break;
                } catch (java.nio.channels.ClosedChannelException e) {
                    interrupted |= Thread.interrupted();       // an interrupt arrived during the write
                    channel = null;
                    if (attempt == 3) {
                        throw e;
                    }
                }
            }
            lastSeq = seq;
            return seq;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Writes one line at the end; a line left unfinished by an earlier failed attempt is cut off first. */
    private void write(byte[] bytes) throws IOException {
        if (channel == null || !channel.isOpen()) {
            Files.createDirectories(file.toAbsolutePath().getParent());
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            if (end < 0) {
                end = channel.size();                          // first open: after the recovered lines
            }
            channel.truncate(end);                             // drop a half-written line, if any
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        long pos = end;
        while (buf.hasRemaining()) {
            pos += channel.write(buf, pos);
        }
        if (sync) {
            channel.force(false);
        }
        end = pos;                                             // only a complete line moves the end
    }

    /** The full line (without newline) for an event. Package-visible for tests. */
    static String line(long seq, DomainEvent event) {
        String json = toJson(event);
        return "{\"seq\":" + seq + ",\"crc\":\"" + crc(json) + "\",\"event\":" + json + "}";
    }

    // ------------------------------------------------------------------ recovery and reading

    /**
     * Checks the whole log once; cuts off an unfinished or damaged last line. Later calls return the
     * first result.
     *
     * @throws CorruptEventLogException if a line other than the last is damaged
     */
    public synchronized Recovery recover() throws IOException {
        if (recovery != null) {
            return recovery;
        }
        if (!Files.exists(file)) {
            recovery = new Recovery(0, 0, "");
            return recovery;
        }
        Scan scan = scan(file);
        if (scan.badTail != null) {
            try (FileChannel ch = FileChannel.open(file, StandardOpenOption.WRITE)) {
                ch.truncate(scan.goodBytes);
                ch.force(true);
            }
        }
        lastSeq = scan.events.isEmpty() ? 0 : scan.events.get(scan.events.size() - 1).seq();
        long cut = scan.totalBytes - scan.goodBytes;
        recovery = new Recovery(scan.events.size(), cut, scan.badTail == null ? ""
                : "cut off a damaged last line of " + cut + " bytes (" + scan.badTail + "); "
                + scan.events.size() + " good events kept");
        return recovery;
    }

    /** Every event in the log, in order (recovers first). */
    public synchronized List<Stored> readAll() throws IOException {
        recover();
        return Files.exists(file) ? scan(file).events : List.of();
    }

    /**
     * Reads a log file without changing it (for offline commands). A damaged last line is skipped,
     * as recovery would cut it off.
     *
     * @throws CorruptEventLogException if a line other than the last is damaged
     */
    public static List<Stored> read(Path file) throws IOException {
        return scan(file).events;
    }

    private record Scan(List<Stored> events, long goodBytes, long totalBytes, String badTail) {
    }

    private static Scan scan(Path file) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        List<Stored> events = new ArrayList<>();
        long good = 0;
        long expected = 1;
        int start = 0;
        int lineNo = 0;
        while (start < bytes.length) {
            int nl = indexOf(bytes, (byte) '\n', start);
            lineNo++;
            boolean last = nl < 0 || nl == bytes.length - 1;
            String problem;
            Stored stored = null;
            if (nl < 0) {
                problem = "line " + lineNo + " has no end (unfinished write)";
            } else {
                String text = new String(bytes, start, nl - start, StandardCharsets.UTF_8);
                if (text.endsWith("\r")) {
                    text = text.substring(0, text.length() - 1);
                }
                try {
                    stored = parse(text, lineNo);
                    problem = stored.seq() == expected ? null
                            : "line " + lineNo + " has seq " + stored.seq() + ", expected " + expected;
                } catch (CorruptEventLogException e) {
                    problem = e.getMessage();
                }
            }
            if (problem != null) {
                if (!last) {
                    throw new CorruptEventLogException(file + ": " + problem
                            + "; this is not an interrupted write at the end, so the log was not changed");
                }
                return new Scan(events, good, bytes.length, problem);
            }
            events.add(stored);
            expected++;
            good = nl + 1L;
            start = nl + 1;
        }
        return new Scan(events, good, bytes.length, null);
    }

    private static int indexOf(byte[] b, byte v, int from) {
        for (int i = from; i < b.length; i++) {
            if (b[i] == v) {
                return i;
            }
        }
        return -1;
    }

    private static Stored parse(String text, int lineNo) throws CorruptEventLogException {
        Matcher m = LINE.matcher(text);
        if (!m.matches()) {
            throw new CorruptEventLogException("line " + lineNo + " is not a log line");
        }
        String json = m.group(3);
        if (!crc(json).equals(m.group(2))) {
            throw new CorruptEventLogException("line " + lineNo + " fails its CRC check");
        }
        try {
            return new Stored(Long.parseLong(m.group(1)), fromJson(json, lineNo));
        } catch (JacksonException | RuntimeException e) {
            throw new CorruptEventLogException("line " + lineNo + " cannot be read: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ JSON

    static String crc(String json) {
        CRC32 c = new CRC32();
        c.update(json.getBytes(StandardCharsets.UTF_8));
        return String.format(Locale.ROOT, "%08x", c.getValue());
    }

    static String toJson(DomainEvent e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", DomainEvent.SCHEMA_VERSION);
        m.put("id", e.id());
        m.put("type", e.type().name());
        m.put("at", e.at().toString());
        m.put("workload", e.workload());
        if (e.instanceId() != null) {
            m.put("instance", e.instanceId());
        }
        if (e.experiment() != null) {
            m.put("experiment", e.experiment());
        }
        m.put("data", e.data());
        try {
            return MAPPER.writeValueAsString(m);
        } catch (JacksonException ex) {
            throw new IllegalStateException("cannot serialize event " + e.id(), ex);
        }
    }

    static DomainEvent fromJson(String json, int lineNo) throws JacksonException, CorruptEventLogException {
        JsonNode n = MAPPER.readTree(json);
        int v = n.path("v").asInt(-1);
        if (v < 1) {
            throw new CorruptEventLogException("line " + lineNo + " has no schema version");
        }
        if (v > DomainEvent.SCHEMA_VERSION) {
            throw new CorruptEventLogException("line " + lineNo + " uses event schema version " + v
                    + ", newer than this ContainerCraft supports (" + DomainEvent.SCHEMA_VERSION + ")");
        }
        Map<String, String> data = new TreeMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = n.path("data").fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> f = it.next();
            data.put(f.getKey(), f.getValue().asText());
        }
        return new DomainEvent(n.path("id").asText(), EventType.valueOf(n.path("type").asText()),
                Instant.parse(n.path("at").asText()), n.path("workload").asText(),
                n.hasNonNull("instance") ? n.get("instance").asText() : null,
                n.hasNonNull("experiment") ? n.get("experiment").asText() : null, data);
    }

    @Override
    public synchronized void close() throws IOException {
        closed = true;
        if (channel != null) {
            channel.close();
            channel = null;
        }
    }
}
