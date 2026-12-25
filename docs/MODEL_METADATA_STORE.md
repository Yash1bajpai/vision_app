# Model metadata store (local-model slice 2)

The second slice of the on-device model runtime. Main now carries the record of
which models are installed and the one place that writes it, `models.json`. It is
inert: nothing constructs the store, no model is downloaded or loaded, and the
feature flag that gates it is off, so behaviour on the device is unchanged.

## What it adds

| class | role |
|---|---|
| `InstalledModel` | One installed record: id, display name, bare `.gguf` file name, byte size, sha256 (or absent for an import), source (`catalog` or `import`), licence id, chat-template hint, added-at timestamp. Every field is checked in the constructor, so an invalid record cannot exist. |
| `InstalledModelRegistry` | The `models.json` document: `{"version":"1","models":[…]}`. Encodes and parses it, rejecting the whole document on any structural problem. |
| `ModelMetadataStore` | `list`, `install`, `delete`. Publishes atomically and refuses to write over a document it could not read. |
| `FileModelMetadataStorage` | The real file operations: read with a size cap, write-temp-then-atomic-rename, delete one artifact, refuse a name that escapes the models directory. |
| `LocalModelFeature` | `METADATA_STORE_ENABLED = false`. With the flag off, `list` reports `DISABLED` without touching storage and `install`/`delete` throw. |

## Why atomic publication matters

A model install rewrites the whole document. If a crash or a full disk left a
half-written `models.json`, a reader could parse a prefix, believe it, and act on
a list that does not match the disk. So:

1. The complete document is written to `models.json.tmp` in the same directory,
   flushed and `fsync`ed.
2. It replaces `models.json` with one `ATOMIC_MOVE` + `REPLACE_EXISTING` rename.
3. There is no non-atomic fallback. If the platform refuses an atomic move, the
   write fails and the previous document stands, rather than exposing a partial one.

Durability across a power cut is not claimed: the directory entry itself is not
synced. The guarantee is only that a reader sees the whole previous document or
the whole new one, never a partial file.

A leftover `.tmp` from a crash is ignored by readers and overwritten by the next
write. A `models.json` that is nevertheless corrupt (truncated by something else,
or oversized) is reported as `REJECTED` with no records, and the store then refuses
`install` and `delete` rather than overwriting the file it could not understand.

## Delete order

The record is removed and the new document published **first**, then the artifact
is deleted. A crash between the two leaves an unreferenced file, which a later
sweep can reclaim, rather than a record pointing at a file that is already gone. If
the artifact delete itself fails, the record is already gone and the error names
the file that remains.

## Statuses

`ModelMetadataStore.Snapshot` reports `OK`, `ABSENT`, `REJECTED`, `UNAVAILABLE` or
`DISABLED`, with a problem string when there is one. `list` never throws; callers
decide what to show. Only `OK` and `ABSENT` are usable, so a mutation can never be
built on a document the store did not understand.

## Record rules

| field | rule |
|---|---|
| `id` | `[a-z0-9][a-z0-9._-]{0,63}` |
| `displayName` | non-blank, at most 80 characters |
| `fileName` | bare name only, `[A-Za-z0-9._-]{1,96}.gguf`; no separators or traversal |
| `sizeBytes` | 1 MiB to 4 GiB |
| `sha256` | 64 lowercase hex characters, or `null` for a user import with no pinned hash |
| `source` | `catalog` or `import` |
| `licenseSpdx` | 1 to 40 characters of `A-Za-z0-9.+-` |
| `templateHint` | `chatml` or `llama3` |
| `addedAtMillis` | positive epoch milliseconds |

Unknown keys and missing keys are both rejected, so a record written by a different
schema cannot be read as if it were this one. The document is capped at 16 records
and 64 KiB, and a duplicated id rejects the whole document.

## Tests

43 new JVM tests, all under Robolectric because `org.json` comes from the Android
runtime:

- `InstalledModelTest` (12): a valid catalog record and an import without a hash, then every field rule, JSON round trip including the absent hash, and unknown or missing keys.
- `InstalledModelRegistryTest` (8): round trip and order, the empty document, document shape, oversized input, duplicate ids in both directions, one bad record rejecting a healthy neighbour, the 16-record cap, and null inputs.
- `ModelMetadataStoreTest` (13): the shipped flag is off and the store honours it without touching storage; absent, rejected and unreadable documents; install, replace by id, and the 16-record list; a rejected document is never overwritten; a failed publication leaves the previous document readable; delete order, unknown id, and a failed artifact delete; immutable snapshots.
- `FileModelMetadataStorageTest` (10): absent file, publication with no surviving temp file, a leftover temp ignored, a half-written document rejected and left untouched, an oversized document rejected, delete of record and artifact, delete with the artifact already gone, a name that escapes the directory refused without deleting anything, directory creation, and a path that is a file instead of a directory.

## What this slice does not add

No download, no import, no hashing of artifacts, no native code, no new permission,
no UI, no provider wiring and no change to any existing command. (Slice 3 adds the
checksum and GGUF header check that an install needs before it publishes a record;
see `docs/MODEL_ARTIFACT_VERIFICATION.md`.) Nothing constructs
the store, and the flag is off, so the class cannot change what the app does. The
flag gets turned on in the slice that first wires a caller to it.
