# Model artifact verification (local-model slice 3)

The third slice of the on-device model runtime. Main can now prove that a file is
the model a record claims before anything says it is installed. It is inert: nothing
constructs the verifier or the installer, the metadata store is still gated by
`LocalModelFeature.METADATA_STORE_ENABLED` (false), and behaviour on the device is
unchanged.

## What it adds

| class | role |
|---|---|
| `GgufHeader` | Parses the fixed 24-byte GGUF header: magic, format version, tensor count, metadata-entry count, with ceilings on the counts. |
| `ArtifactVerifier` | Streams an artifact once and checks exact size, GGUF header and sha256. Reports a result instead of throwing, and never holds the file in memory. |
| `ArtifactRejectedException` | Carries the failure reason out of an install attempt. |
| `ModelInstaller` | The one route from "a file is on disk" to "a record says a model is installed": verify, then publish. |

## Order matters

The installer verifies the artifact first and publishes the record second, so a
record can never describe bytes that failed a check. Every failure path leaves the
store untouched; the tests assert the write count is zero, not just that an error
came back.

A record that pins no hash (a user import) is verified by size and header, and the
record that gets published carries the hash computed from the bytes that were just
verified. So the published record is always complete, and the same file can be
re-verified later without re-reading a hash from anywhere else.

The artifact must already sit at its final name in the models directory, and that
name must equal the record's `fileName`. Downloading, moving or renaming a file is a
later slice.

## Header rules

Layout is little-endian: `GGUF`, a 32-bit version, a 64-bit tensor count, a 64-bit
metadata-entry count, 24 bytes in total.

| check | rule |
|---|---|
| magic | exactly `GGUF` |
| version | 2 or 3; version 1 and anything newer are refused |
| tensor count | 1 to 100,000 |
| metadata count | 1 to 100,000 |

A count whose top bit is set reads as a negative number and is refused. The
ceilings are far above a real model (Llama 3.2 1B has roughly 150 tensors and a few
hundred metadata entries), so a corrupt header cannot claim a shape that would send
a later reader off to parse gigabytes of nonsense.

## Verification rules

| check | rule |
|---|---|
| artifact present | a regular file; missing or a directory is reported, not thrown |
| recorded size above 4 GiB | refused before reading anything |
| bytes read | must equal the recorded size exactly, and the read stops one byte past it |
| header | the fixed header must pass the rules above |
| sha256 | must equal the recorded lowercase hex exactly, when the record pins one |

Verification is one sequential read: a 1.1 GiB artifact is hashed in a single pass
with a 64 KiB buffer. On a phone that is a few seconds of work, paid once per
install, and it is why the result reports the hash it computed even on failure: a
mismatch can be shown to the person without hashing the file a second time.

## Tests

35 new JVM tests:

- `GgufHeaderTest` (8): version 3 and 2 accepted, headers shorter than 24 bytes, wrong magic, versions 0, 1, 4, 99 and 0xffffffff, impossible and ceiling counts, a negative count, extra bytes after the header.
- `ArtifactVerifierTest` (16): a matching artifact, a wrong hash with the computed hash reported, an uppercase recorded hash, no pinned hash, size mismatch both ways, missing file and null inputs, a directory, non-GGUF bytes, an unsupported version, a short header, an impossible count, a recorded size above the limit, a stream longer than the record, an empty stream, a stream that fails mid-read, and a header-only artifact.
- `ModelInstallerTest` (11): a verified install, and nothing published on a hash mismatch, a size mismatch, a non-GGUF artifact, a missing artifact, a name that does not match the record, a disabled store, or a store that could not read its document; an import published with the computed hash; null inputs; and an install on a real directory that lists and deletes.

## What this slice does not add

No download, no download manager, no move or rename of an artifact, no native code,
no new permission, no UI, no provider wiring and no change to any existing command.
(Slice 4 adds the staging and intake path that moves a file into the models directory
before calling this verifier; see `docs/MODEL_ARTIFACT_INTAKE.md`.)
Nothing constructs `ModelInstaller` or `ArtifactVerifier`, and the flag that gates
the store is off, so the device cannot reach any of it yet.
