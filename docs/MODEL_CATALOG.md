# Model catalog (data only)

The first slice of the on-device model runtime, landed inert. Main now carries a
bundled catalog of pinned model downloads and the validation that guards it.
Nothing reads it: there is no downloader, importer, inference path, settings
screen or flag attached, because no code path can reach it yet. Behaviour on the
device is unchanged.

## Why it exists

The local-model work was developed on a long-lived branch and could not merge as
one piece. Bringing it to main in reviewed slices starts here, with the data and
its rules, so later slices (import lifecycle, native bridge, provider, UI) can be
added behind a disabled-by-default flag without re-deciding what a valid pin is.

## Entries shipped today

| id | file | bytes | sha256 | licence |
|---|---|---|---|---|
| `llama-3.2-1b-instruct-q4_k_m` | `Llama-3.2-1B-Instruct-Q4_K_M.gguf` | 807,694,464 | `6f85a640a97cf2bf5b8e764087b1e83da0fdb51d7c9fab7d0fece9385611df83` | llama3.2 |
| `qwen2.5-1.5b-instruct-q4_k_m` | `qwen2.5-1.5b-instruct-q4_k_m.gguf` | 1,117,320,736 | `6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e` | Apache-2.0 |

Both are pinned to an upstream repository and commit, a licence identifier and a
licence URL, an exact byte size, a lowercase sha256 and a chat template hint.

## Validation rules

`ModelCatalog.parse` is fail-closed. The whole catalog is rejected if it is null,
empty, oversized (over 32 KiB), not a JSON array, has more than 16 entries, holds
an element that is not an object, repeats an id, or contains one entry that fails
validation. Entries are never dropped quietly, so a broken pin cannot hide behind
a healthy neighbour.

Per entry:

| field | rule |
|---|---|
| `id` | `[a-z0-9][a-z0-9._-]{0,63}` |
| `displayName` | non-blank, at most 80 characters |
| `fileName` | bare name only, `[A-Za-z0-9._-]{1,96}.gguf`; no separators or traversal |
| `sizeBytes` | 1 MiB to 4 GiB |
| `sha256` | exactly 64 lowercase hex characters |
| `downloadUrl` | `https` only, with a host and no embedded credentials |
| `upstreamRepo` | `owner/name` |
| `upstreamCommit` | 40 lowercase hex characters, not a branch name |
| `licenseSpdx` | 1 to 40 characters of `A-Za-z0-9.+-`, non-empty |
| `licenseUrl` | `https` only |
| `templateHint` | one of the known set: `chatml`, `llama3` |
| `defaultCtx` | 512 to 8192 |

## Tests

`ModelCatalogTest` (Robolectric, because `org.json` comes from the Android
runtime) reads the shipped asset and asserts both entries, their pins and their
licence facts. It then rejects a set of structural problems (null, empty, not
JSON, object instead of array, string element, duplicate id, missing keys, too
many entries, oversized input) and a set of unpinned or unsafe entries (http URL,
credentials in URL, hostless URL, uppercase or short sha256, zero and oversized
byte counts, path traversal, non-GGUF name, unknown template hint, out-of-range
context, branch name instead of commit, malformed repository, empty licence,
http licence URL, blank display name). One test asserts a single broken entry
rejects a healthy neighbour in either order.

## What this slice does not add

No download, no import, no delete, no native code, no new permission, no UI, no
provider wiring, and no change to any existing command. The catalog cannot be
reached from the app, so it needs no feature flag yet; the flag arrives with the
first slice that wires it.

The installed-model metadata store that arrived next (slice 2) is described in
`docs/MODEL_METADATA_STORE.md`; it reads this catalog's field rules but nothing
connects the two yet.
