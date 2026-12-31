# On-device engine, first load action (local-model slice 9c)

The first slice where a person can see the runtime do something. An installed model on
the Models screen offers Load, and Load opens the file in memory through the JNI bridge
from slice 9b. The switch for it is its own, and it turns on one action rather than the
whole local-model path.

## What it adds

| piece | what it is |
|---|---|
| `LocalModelFeature.LOAD_ACTION_ENABLED` | the switch for this one action, on. `RUNTIME_ENABLED` stays false |
| `LocalModelRuntime.forModelScreenLoad(...)` | the only way to get an enabled runtime: the factory carries `LOAD_ACTION_ENABLED`, and the screen's Load button is its only caller |
| `LocalModelRuntime.isEnabled()` | so a caller can ask whether its runtime may load at all |
| `ModelScreenState.load` / `unload` / `canLoad` / `loadedId` | the load rules and the sentences the screen shows, with no Android types |
| `ModelScreenActivity` | a Load button on installed rows that becomes Unload when loaded, and a release on the way out |

## The scoped switch

Two switches now sit in front of a load, and they mean different things.

`RUNTIME_ENABLED` is the default for every runtime built the ordinary way, and it is
still false. `LOAD_ACTION_ENABLED` is the model screen's own, and the factory above is
the only production code that reads it. So the flag that is on reaches exactly one
button: turning it off puts every row back to no Load control and every load back to a
refusal, without touching the runtime contract underneath.

Building a runtime is not loading anything. Every rule in `LocalModelRuntime.load` still
runs in its order: switch, engine, nothing already loaded, pinned catalog id, readable
store, installed record, file present, bytes re-verified against the recorded size, GGUF
header and sha256. Only then does the engine see the file.

Constructing `LlamaEngine` loads no shared object; the library is opened on the first
load, so a build without it still opens the screen and refuses with a plain sentence
rather than crashing.

## What the screen does

- An installed row offers **Load**; nothing else on the screen changed.
- Tapping it shows `Loading…`, disables the row buttons, and runs the load on the
  screen's single background thread. The screen never blocks on a load.
- Success: `Loaded Model …`, the row reads `Loaded` instead of `Installed`, and the
  button becomes **Unload**.
- Failure: `Could not load Model …: <the runtime's own words>.` The row stays installed
  and Load is offered again. A file that no longer matches its record is refused before
  the engine is asked to open anything, and the message says so.
- A loaded model cannot be deleted: `Unload Model … before deleting it.` The file stays
  under a live handle until the handle is released.
- Leaving the screen unloads. The model is not kept in memory behind the screen.

## Tests

Nine new JVM/Robolectric tests, 454 in total, no instrumented tests added (the emulator
workflow gates an exact count, so screen behaviour stays in Robolectric):

- `ModelScreenStateTest`: load by title, an engine refusal keeping its words, a
  truncated file refused before the engine sees it, load before install, no runtime at
  all, and the delete guard that lifts after unload.
- `ModelScreenUiTest`: Load offered only on an installed row, loaded state, Unload back
  to Load, and a failed load that says why and keeps the row installed. Screenshots are
  written for the offered, loaded, unloaded and failed states.
- `LocalModelRuntimeTest`: the factory carries the load switch and the plain constructor
  does not.

The native side is unchanged by this slice, and both ABIs still build through the CI
jobs added in 9b.

## What is still not here

No generation in this slice: loading a model is the last thing it does with it. See
[the first generation](MODEL_GENERATION.md) (slice 9d), which asks one question and shows
one short answer behind the same switch.

Nothing here is wired into a conversation. A model is loaded, or it is not.
