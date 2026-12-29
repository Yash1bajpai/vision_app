# Model manager (local-model slice 6)

The sixth slice of the on-device model runtime. One object now ties the pieces
together for a caller: what is installed, download a pinned catalog entry, delete an
installed one. It is inert: nothing constructs it, the metadata store's flag
(`LocalModelFeature.METADATA_STORE_ENABLED`) is still false, and behaviour on the
device is unchanged.

## What it adds

`LocalModelManager`, built from the store, the models directory, a transport and the
catalog it may download from.

| call | what it does | refusal |
|---|---|---|
| `isAvailable()` | whether the runtime is switched on | none |
| `catalog()` | the entries this manager will download, read only | none |
| `installed()` | the store's snapshot: `OK`, `ABSENT`, `REJECTED`, `UNAVAILABLE` or `DISABLED`, never throws | none |
| `isInstalled(id)` | whether one id is installed | a null id is simply false |
| `download(id, nowMillis)` | resolves the entry from this manager's catalog, then runs it through `ModelDownload` | flag off: `IllegalStateException`; null, empty or unknown id: `IllegalArgumentException`; already installed: `IOException` naming the id; failed verification: `ArtifactRejectedException` |
| `delete(id)` | removes the record, then the file | flag off: `IllegalStateException`; null or empty id: `IllegalArgumentException`; not installed: `IllegalArgumentException` |

Every refusal happens before anything is fetched or written. The tests assert that
the transport was never opened and the store was never written, not just that an
exception came back.

## Why the manager resolves the id itself

A caller passes a catalog id, never a URL or a record. The manager looks the id up in
the catalog it was built with, so a caller can only download something that is pinned,
and the size, hash and licence that the bytes are checked against are the ones that
were reviewed. An unknown id is refused before the transport is touched.

The manager also refuses a second download of an installed model rather than letting
it fail deeper in staging, because "already installed, delete it first" is the
sentence a person needs. Deleting is the way back: it removes the record and the file,
after which the same id can be downloaded again.

## Tests

12 new JVM tests:

- the flag off: listing reports `DISABLED` without reading storage, download and delete throw, and the transport is never opened;
- a download listed with its verified facts, and two catalog models installed side by side;
- an unknown catalog id and an empty id refused before anything is fetched;
- a second download of an installed model refused until it is deleted;
- a delete removing the record and the file on a real directory, after which the same id downloads again;
- deleting something that is not installed refused;
- a download that fails verification recording nothing and leaving no file or part file;
- the catalog exposed read only, in order, as the manager's own copy;
- constructor arguments checked: null store, directory, transport or catalog, a null entry, a duplicate id.

## What this slice does not add

No background work, no progress reporting, no free-space estimate, no native code,
no new permission, no provider wiring and no change to any existing command.
(Slice 7 adds the model screen that uses this manager; see `docs/MODEL_SCREEN.md`.) Nothing constructs `LocalModelManager`, so the device cannot reach it, and
the flag that would enable it is still off.
