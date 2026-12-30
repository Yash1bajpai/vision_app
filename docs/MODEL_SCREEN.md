# Model screen (local-model slice 7)

The first slice of the on-device model work that a person can actually see. It is
behind its own switch, `LocalModelFeature.MODEL_SCREEN_ENABLED`, which is on; the
metadata store's default (`METADATA_STORE_ENABLED`) stays off, so the screen is the
only place that turns the store on, for itself. Setting the screen's switch back to
false puts the app exactly where it was.

## What it does

Type `models` (or `open models`) on the main screen to open it.

- Lists the bundled catalog: name and size for each pinned model.
- Shows what is installed, marked on the row, with a Delete action instead of Download.
- Download runs the whole route from the previous slices: resolve the pinned entry,
  fetch it, stage it into a part file, publish atomically, verify size, GGUF header
  and sha256, and only then record it. Nothing is recorded for bytes that failed a
  check, and the failed file is removed.
- Delete removes the record and then the file.
- One action at a time: while a download or delete runs, the buttons are disabled and
  the status line says so. The work runs off the main thread.
- The status line is plain and colour-coded: mint for done, warm for a problem, muted
  for information. Failures keep the reason ("Could not install Qwen 2.5 1.5B Instruct
  (Q4_K_M): connection reset").
- With the screen's switch off, the screen says "Model screen is off." and shows no
  controls.

## Structure

| class | role |
|---|---|
| `ModelScreenState` | Rows, status text and status kind, download and delete. No Android types, so every rule is testable without a device. |
| `ModelScreenActivity` | Renders the state in the app's existing palette and runs one action at a time on a single background thread. |

The activity reads the bundled catalog asset, builds a store over the private models
directory (`getFilesDir()/models`, no permission needed) with the screen's flag as its
enabled value, and hands a `LocalModelManager` to the state. If the asset cannot be
read or parsed, the screen says so and offers nothing; it never falls back to another
source.

## What the screen does not do

No model is loaded or run: `LocalModelRuntime` defines the load contract but its switch
is off and no engine exists on main (see `docs/MODEL_RUNTIME.md`). The screen has no settings, no progress bar, no free-space estimate, no cancel,
and no way to add a model outside the pinned catalog. Those are later slices, and
each one has to keep the same rule: the catalog is the only source and verification
happens before a record exists.

## Tests

17 new JVM tests, all Robolectric:

- `ModelScreenStateTest` (14): rows from the catalog with installed flags, the empty-store line, a damaged record reported rather than shown as empty, an unreadable record reported, the off state, a successful download and delete reported by name, a failed download keeping its reason, a verification failure recording nothing, deleting something not installed, an unknown model, the size labels, the models directory location, a null manager, and stable row order.
- `ModelScreenUiTest` (3): the screen renders the catalog, downloads one row and shows it installed with a Delete action and the file on disk, deletes it again, and writes screenshots of the empty, installed, deleted and failed states to the temporary directory for inspection; a failed download shows its reason and keeps both rows; and the main screen opens the model screen on the `open models` command.

The screenshots were inspected at 360dp width before this landed: header, status line,
two catalog cards with mint Download buttons, the installed card with a warm Delete
action and a mint "Installed" line, and a failure status that stays on one line.

## What this slice does not add

No native code, no new permission (the manifest already declares `INTERNET`), no
provider wiring, no change to any existing command beyond the new `models` command,
and no release or version bump.
