# Model runtime contract (local-model slice 8)

The eighth slice defines how a model gets loaded, and nothing else. It is inert:
`LocalModelFeature.RUNTIME_ENABLED` is false, nothing constructs `LocalModelRuntime`,
and no engine exists on main, so no load can happen on a device.

## Why a contract and not a loader

Loading a GGUF file needs a native inference engine. On the stranded branch that was a
vendored llama.cpp plus a JNI bridge, which is not a one-day reversible piece, and it
is the part that needs a decision from the person who owns the phone, recorded in the
pull request for this slice. What does not depend on that decision is the order and
the rules a load must follow. Those are here.

## What it adds

`LocalModelRuntime`, built from the store, the models directory, an `Engine` and the
pinned catalog.

```java
LocalModelRuntime.LoadResult result = runtime.load("qwen2.5-1.5b-instruct-q4_k_m");
if (result.ok()) { /* result.handle */ } else { /* result.refusal, result.message */ }
```

A caller passes a catalog id, never a path or a URL. The result is either a handle or
one typed refusal:

| refusal | when |
|---|---|
| `NOT_ENABLED` | the runtime switch is off; nothing else is touched |
| `NO_ENGINE` | no inference engine is attached |
| `ALREADY_LOADED` | a model is loaded; unload it first |
| `NOT_IN_CATALOG` | the id is not one of the pinned entries |
| `STORE_UNREADABLE` | the stored model list could not be read |
| `NOT_INSTALLED` | the model has no record |
| `ARTIFACT_MISSING` | the record exists but the file does not |
| `ARTIFACT_INVALID` | the file no longer matches its record |
| `ENGINE_FAILED` | the engine threw, crashed or returned nothing |

Only a null or empty id throws, because that is a caller bug rather than a state of
the world.

## The order that makes it safe

1. Switch on.
2. An engine exists.
3. Nothing already loaded.
4. The id is in the pinned catalog.
5. The stored model list is readable.
6. The model has a record.
7. The file exists.
8. The bytes still match the recorded size, GGUF header and sha256, re-verified now.
9. Only then does the engine see the file.

Step 8 is the point of re-verifying: a file can be replaced or truncated after it was
installed, and a load that trusted the record alone would hand the engine whatever is
on disk. The tests assert the engine's open count stays at zero for every refusal
before step 9.

A failed load leaves nothing behind: no handle is retained, `isLoaded()` is false, and
the next attempt starts clean. The tests reload successfully after an engine failure
without any reset call.

## Engine seam

```java
interface Engine { Handle open(CatalogEntry entry, File artifact) throws IOException; }
interface Handle extends Closeable { String id(); }
```

Whatever ends up loading the file implements those two methods. The runtime never
looks inside the artifact beyond verification and never knows what the engine does with
it. `LlamaEngine` is the implementation for the chosen runtime (llama.cpp); its native
build lands in a later slice, and until then it reports itself unavailable and every
load refuses with `ENGINE_FAILED` rather than crashing.

## Tests

17 new JVM tests:

- the shipped switch is off and nothing is touched;
- an installed, verified model loads, and the engine receives the catalog entry and the file;
- an unknown id is refused before storage or the engine is touched;
- a model that is not installed, an unreadable store, a missing file, and a file that no longer matches its record are each refused, with the engine never opened for the last one;
- an engine that throws, crashes or returns nothing is refused rather than thrown, and a clean retry works;
- no engine is its own refusal;
- a second load is refused until unload, unload closes the handle, closing the runtime unloads, and a handle whose close fails still leaves the runtime unloaded;
- a null or empty id is a caller bug;
- constructor arguments, including a null entry and a duplicate id;
- the catalog ids are listed as a copy.

## What this slice does not add

No native code, no vendored inference library, no model execution, no UI, no new
permission, no provider wiring, no change to any existing command, and no change to
what the app does for anyone who has not opted in.
