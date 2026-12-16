package com.containercraft.persistence;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * Makes sure only one ContainerCraft supervises a data directory at a time (shell or desktop app).
 *
 * <p>An operating-system file lock on {@code <data>/.containercraft.lock}. The lock disappears when the
 * holder closes it <em>or when its process dies</em>, so a crash never leaves the directory locked.
 * The file's text says who holds it (PID and start time), for the error message of the second one.
 *
 * <p>Windows note: Windows file locks are mandatory (a locked range cannot even be read), so the lock
 * covers one byte far beyond the text; the text itself stays readable for other programs.
 */
public final class DataDirectoryLock implements AutoCloseable {

    public static final String FILE_NAME = ".containercraft.lock";
    private static final long LOCK_POSITION = 1L << 20;       // past any text in the file

    private final Path file;
    private final FileChannel channel;
    private final FileLock lock;

    private DataDirectoryLock(Path file, FileChannel channel, FileLock lock) {
        this.file = file;
        this.channel = channel;
        this.lock = lock;
    }

    /**
     * Locks the directory (creating it if needed).
     *
     * @throws DataDirectoryInUseException if another ContainerCraft holds it
     * @throws IOException                 if the lock file cannot be created
     */
    public static DataDirectoryLock acquire(Path dataDir) throws IOException {
        Files.createDirectories(dataDir);
        Path file = dataDir.resolve(FILE_NAME);
        FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock l;
        try {
            l = ch.tryLock(LOCK_POSITION, 1, false);
        } catch (OverlappingFileLockException e) {           // held by this same program
            l = null;
        } catch (IOException e) {
            ch.close();
            throw e;
        }
        if (l == null) {
            String holder = holderText(ch);
            ch.close();
            throw new DataDirectoryInUseException("The data folder " + dataDir.toAbsolutePath()
                    + " is already used by another ContainerCraft" + (holder.isEmpty() ? "" : " (" + holder + ")")
                    + ". Close that shell or app first, or choose another data folder.");
        }
        String text = "process " + ProcessHandle.current().pid() + " since "
                + Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS) + "\n";
        ch.truncate(0);
        ch.write(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)), 0);
        ch.force(false);
        return new DataDirectoryLock(file, ch, l);
    }

    private static String holderText(FileChannel ch) {
        try {
            ByteBuffer buf = ByteBuffer.allocate(200);
            int n = ch.read(buf, 0);
            return n <= 0 ? "" : new String(buf.array(), 0, n, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    public Path file() {
        return file;
    }

    /** Releases the lock. Idempotent. The file stays (deleting it could race with a new holder). */
    @Override
    public synchronized void close() {
        try {
            if (lock.isValid()) {
                lock.release();
            }
            channel.close();
        } catch (IOException e) {
            // the lock is released anyway when the channel or the process goes away
        }
    }
}
