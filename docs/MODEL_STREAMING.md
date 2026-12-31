# On-device engine, streaming answers (local-model slice 9e)

The answer now arrives while it is being written. Each piece goes from the native loop
into the same answer card, and the card carries one more line: which model answered, and
that it ran on the phone.

## What it adds

| piece | what it is |
|---|---|
| `vision_llama_jni.cpp` | `nativeGenerateStream(handle, prompt, maxTokens, timeoutMillis, sink)`, sharing one generation loop with the plain call |
| `LocalModelRuntime.TokenSink` | one method, `onToken(String piece)`, called in the order the model produced the pieces |
| `LocalModelRuntime.generate(prompt, sink)` | the same rules, bounds and reporting as before, with the pieces pushed out as they come |
| `LlamaEngine` | `nativeGenerateStream` behind the engine seam; a null sink takes the plain path |
| `ModelScreenState` | `generate(question, sink)` and `loadedTitle()` for the attribution line |
| `ModelScreenActivity` | the card fills in piece by piece, and says who answered |

## Streaming does not change the rules

The token cap, the deadline and the refusal order are untouched. The sink is a way to
show progress, never a source of truth: the runtime still returns the whole text and
whether it was cut short, and the screen still ends on the runtime's sentence.

That matters for a stalled stream. A stream that stops at the deadline keeps what it
wrote in the card and says `The model stopped at the time limit, so this answer is cut
short.` A stream that produces nothing usable leaves no card at all, only
`The model produced nothing usable. Try a shorter question.` A half-written answer is
never presented as a complete one.

The status line says `Thinking…` until the first piece lands, then `Answering…`, and the
runtime's own sentence when it is done.

## The attribution line

Under the answer, in the card:

> Answered by <the catalog's display name> on this phone.

It is built from the loaded model's catalog entry, so it names what actually answered
rather than a generic label, and it says where the answer was produced. Nothing in this
path sends anything anywhere: the model, the prompt and the answer stay in the app.

## Tests

Six new JVM/Robolectric tests, 486 in total, no instrumented tests added:

- `LlamaEngineTest`: every piece reaches the sink and the whole answer still comes back;
  a call with no sink takes the plain path.
- `LocalModelRuntimeTest`: the pieces arrive in order and their concatenation is the
  answer the result carries.
- `ModelScreenStateTest`: the same at the screen level, plus `loadedTitle` naming the
  loaded model and going empty on unload.
- `ModelScreenUiTest`: the screen is inspected from inside the first piece, so the card
  is proven to fill in rather than appear at the end, and the attribution line is
  asserted.

The native side compiles for both ABIs in CI. Still nothing on a real phone: no model has
been loaded on one, and no real answer or stream has been seen from a real model.

## What is still not here

No conversation history, no sampling controls beyond greedy, and no wiring into the
assistant's own conversation. One question, one answer, and the last one kept.
