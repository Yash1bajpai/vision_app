package com.vision.app;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * {@link ModelMetadataStore.Storage} on a real directory.
 *
 * Publication writes {@code models.json.tmp} in the same directory, flushes it to
 * the device and then replaces {@code models.json} with one atomic rename. There is
 * deliberately no non-atomic fallback: if the move cannot be atomic, the write fails
 * instead of exposing a partial document. Durability across a power cut is not
 * claimed (the directory itself is not synced); the guarantee is only that a reader
 * never observes a half-written file.
 *
 * A rejected write leaves the target untouched. A leftover {@code .tmp} file from a
 * crash is ignored by readers and overwritten by the next write.
 */
public final class FileModelMetadataStorage implements ModelMetadataStore.Storage {
    public static final String FILE_NAME = "models.json";
    public static final String TEMP_FILE_NAME = FILE_NAME + ".tmp";

    private final File directory;

    public FileModelMetadataStorage(File directory) {
        if (directory == null) throw new IllegalArgumentException("directory is null");
        this.directory = directory;
    }

    public File getDirectory() {
        return directory;
    }

    @Override public String read() throws IOException {
        File file = new File(directory, FILE_NAME);
        if (!file.isFile()) return null;
        // Read one byte past the limit so an oversized document is rejected as oversized
        // rather than truncated into something that might parse.
        byte[] buffer = new byte[InstalledModelRegistry.MAX_DOCUMENT_LENGTH + 1];
        int total = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            int read;
            while (total < buffer.length && (read = in.read(buffer, total, buffer.length - total)) != -1) {
                total += read;
            }
        }
        return new String(buffer, 0, total, StandardCharsets.UTF_8);
    }

    @Override public void writeAtomic(String document) throws IOException {
        if (document == null) throw new IllegalArgumentException("document is null");
        File target = new File(directory, FILE_NAME);
        File temp = new File(directory, TEMP_FILE_NAME);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("models directory could not be created: " + directory.getAbsolutePath());
        }
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(document.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getFD().sync();
        }
        try {
            Files.move(temp.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // No non-atomic fallback by design: a rename that is not atomic would let a
            // reader see a partial document.
            throw new IOException("models.json could not be replaced atomically; the previous"
                    + " document is unchanged and " + TEMP_FILE_NAME + " may remain", e);
        } catch (IOException e) {
            // The move may have completed before the failure was reported, so the state is
            // uncertain and nothing is deleted or repaired here.
            throw new IOException("models.json publication state is uncertain: the target holds"
                    + " either the previous or the new complete document", e);
        }
    }

    @Override public void deleteFile(String fileName) throws IOException {
        File target = resolve(fileName);
        if (!target.exists()) return;
        if (!target.delete()) {
            throw new IOException("model file could not be deleted: " + fileName);
        }
    }

    @Override public boolean fileExists(String fileName) {
        try {
            return resolve(fileName).isFile();
        } catch (IOException e) {
            return false;
        }
    }

    /** A bare name inside the models directory only: anything else is refused. */
    private File resolve(String fileName) throws IOException {
        if (fileName == null || fileName.isEmpty()) {
            throw new IOException("model file name is empty");
        }
        File directoryCanonical = directory.getCanonicalFile();
        File target = new File(directoryCanonical, fileName).getCanonicalFile();
        if (!target.getParentFile().equals(directoryCanonical)) {
            throw new IOException("model file name escapes the models directory: " + fileName);
        }
        return target;
    }
}
