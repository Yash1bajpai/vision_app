package com.vision.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * Writes an incoming artifact into the models directory without ever exposing a
 * partial file under the name a record would point at.
 *
 * Bytes are streamed into {@code <name>.part}, flushed and synced, and only then
 * renamed to the final name in one atomic move. So the final name either does not
 * exist or holds the complete artifact; a crash or a full disk leaves a part file,
 * never a truncated model. The rename refuses to replace an existing file, so an
 * installed model is never silently overwritten.
 *
 * The directory is the same one the metadata store uses, which is what makes the
 * rename atomic (same volume). Nothing in the app constructs this class yet.
 */
public final class ModelArtifactStaging {
    public static final String PART_SUFFIX = ".part";
    public static final int BUFFER_BYTES = 64 * 1024;

    private final File directory;

    public ModelArtifactStaging(File directory) {
        if (directory == null) throw new IllegalArgumentException("directory is null");
        this.directory = directory;
    }

    public File getDirectory() {
        return directory;
    }

    public File partFile(String fileName) {
        requireName(fileName);
        return new File(directory, fileName + PART_SUFFIX);
    }

    public File finalFile(String fileName) {
        requireName(fileName);
        return new File(directory, fileName);
    }

    /**
     * Streams {@code source} into a part file, refusing to read past {@code maxBytes}.
     *
     * @return the part file, complete and synced
     * @throws IOException when the source is too large, the directory cannot be used,
     *                     the final name already exists, or the write fails; the part
     *                     file is removed in every one of those cases
     */
    public File stage(InputStream source, String fileName, long maxBytes) throws IOException {
        if (source == null) throw new IllegalArgumentException("source is null");
        requireName(fileName);
        if (maxBytes < 1) throw new IllegalArgumentException("maxBytes must be positive");
        File finalFile = finalFile(fileName);
        if (finalFile.exists()) {
            throw new IOException("a file named " + fileName + " is already in the models directory");
        }
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("models directory could not be created: " + directory.getAbsolutePath());
        }
        File part = partFile(fileName);
        long total = 0L;
        try {
            try (FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[BUFFER_BYTES];
                int read;
                while ((read = source.read(buffer)) != -1) {
                    if (read == 0) continue;
                    total += read;
                    if (total > maxBytes) {
                        throw new IOException("source is larger than the " + maxBytes + " bytes allowed");
                    }
                    out.write(buffer, 0, read);
                }
                out.flush();
                out.getFD().sync();
            }
        } catch (IOException e) {
            part.delete();
            throw e;
        }
        return part;
    }

    /**
     * Publishes a staged part file under its final name with one atomic rename.
     * There is deliberately no non-atomic fallback.
     */
    public File commit(String fileName) throws IOException {
        requireName(fileName);
        File part = partFile(fileName);
        File finalFile = finalFile(fileName);
        if (!part.isFile()) throw new IOException("nothing was staged for " + fileName);
        if (finalFile.exists()) {
            throw new IOException("a file named " + fileName + " is already in the models directory");
        }
        try {
            Files.move(part.toPath(), finalFile.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            throw new IOException("staged file could not be published atomically; it remains at "
                    + part.getName(), e);
        } catch (IOException e) {
            // The move may have completed before the failure was reported, so the state is
            // uncertain and nothing is deleted or repaired here.
            throw new IOException("publication state is uncertain for " + fileName, e);
        }
        return finalFile;
    }

    /** Removes a part file, if there is one. Never throws. */
    public void discard(String fileName) {
        if (!InstalledModel.isValidFileName(fileName)) return;
        new File(directory, fileName + PART_SUFFIX).delete();
    }

    /** Removes a published artifact. Returns whether it is gone. */
    boolean discardPublished(String fileName) {
        if (!InstalledModel.isValidFileName(fileName)) return false;
        File file = new File(directory, fileName);
        return !file.exists() || file.delete();
    }

    private static void requireName(String fileName) {
        if (!InstalledModel.isValidFileName(fileName)) {
            throw new IllegalArgumentException("not a usable model file name: " + fileName);
        }
    }
}
