# Model artifact intake (local-model slice 4)

The fourth slice of the on-device model runtime. A model file now has one route into
the models directory, and it ends with a verified artifact and a record that matches
it. It is inert: nothing constructs the intake, the metadata store's flag
(`LocalModelFeature.METADATA_STORE_ENABLED`) is still false, and behaviour on the
device is unchanged.

## What it adds

| class | role |
|---|---|
| `ModelArtifactStaging` | Writes an incoming stream to `<name>.part`, flushes and syncs it, then publishes it under the final name with one atomic rename. Refuses to replace an existing file, refuses to read past a byte limit, and removes its own part file on any failure. |
| `ModelIntake` | The route: stage, publish, then hand the published file to `ModelInstaller`, which verifies it before any record exists. |

The download itself is not here. A caller supplies an open stream from wherever the
bytes come from, which keeps the network, the download manager and the UI out of this
slice.

## The order, and what each failure leaves behind

1. Stage: stream into `model.gguf.part`, capped at the record's byte count, synced.
2. Publish: one atomic rename from the part name to the final name.
3. Verify and record: `ModelInstaller` checks size, GGUF header and sha256, then
   publishes the record.

| failure | what is left |
|---|---|
| the stream is longer than the record | no part file, no final file, no record |
| the stream fails mid-transfer | no part file, no final file, no record |
| the final name already exists | the existing file untouched, nothing staged, no record |
| the bytes fail size, header or hash | the published file is **removed**, no record |
| the store refuses to publish (damaged document, unwritable storage) | the verified file is **kept** and named in the error, no record |

Two deliberate asymmetries there. A file that failed verification is deleted, because
it can never become a valid model and would only take up space on the phone. A file
that passed verification is kept when the store fails, because the transfer and the
checksum were paid for and a retry should not have to download 1 GiB again.

A half-transferred file never sits under the final name, so a record can never point
at a truncated model, and a crash leaves a part file that the next attempt overwrites
or `discard` removes.

## Names

The only names the staging path will write are the ones a record can hold: a bare
`[A-Za-z0-9._-]{1,96}.gguf` with no separators and no traversal. The check is shared
with `InstalledModel`, so a name that cannot be recorded cannot be written either.

## Free space

There is no free-space estimate here. A phone that runs out of space mid-write gets
an `IOException` from the write, the part file is removed, and no record is written,
which is the correct outcome; warning the person before the transfer is a job for the
screen that starts it, where the size and the phone's free space are both on hand.

## Tests

21 new JVM tests:

- `ModelArtifactStagingTest` (10): staged bytes published exactly, the part file gone after publication, an existing model never overwritten, a stream over the limit refused with nothing left, a stream that fails mid-transfer leaving no part file, committing with nothing staged, committing onto a name that appeared meanwhile, discard, unusable names refused everywhere, directory creation, null arguments.
- `ModelIntakeTest` (11): a valid stream published and recorded, and nothing left behind for a hash mismatch, a non-GGUF stream, a short stream, an oversized stream, a failing stream, an existing file, or a disabled store; an import recorded with the hash of the bytes that arrived; a store that cannot publish keeping the verified file; null arguments.

## What this slice does not add

No network, no download manager, no resume, no progress reporting, no free-space
estimate, no native code, no new permission, no UI, no provider wiring and no change
to any existing command. (Slice 5 adds the download that feeds this intake from a
pinned catalog entry; see `docs/MODEL_DOWNLOAD.md`.) Nothing constructs `ModelIntake`, so the device cannot reach
any of it.
