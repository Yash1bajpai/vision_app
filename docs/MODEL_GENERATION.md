# On-device engine, first generation (local-model slice 9d)

The loaded model now answers. A question typed on the Models screen goes through the JNI
bridge, and the answer comes back into a card of its own. It is bounded in tokens and in
time, and every outcome that is not a usable answer is a sentence in the status line.

## What it adds

| piece | what it is |
|---|---|
| `vision_llama_jni.cpp` | `nativeGenerate(handle, prompt, maxTokens, timeoutMillis)`: tokenize, decode, sample greedily, stop at the end token, the token cap or the deadline |
| `LlamaEngine` | `generate(handle, prompt, maxNewTokens, timeoutMillis)` on the engine seam, plus the native method and the handle's native accessor |
| `LocalModelRuntime` | `generate(prompt)` with the two refusals it adds (`NOT_LOADED`, `PROMPT_INVALID`), the limits, and a result that says whether the answer was cut short |
| `ChatPrompt` | the text a model is asked, built from its catalog template hint |
| `ModelScreenState` | the question rules and the sentences the screen shows |
| `ModelScreenActivity` | a question field and Ask button while a model is loaded, and an answer card |

## The two bounds

A slow phone must not be able to hang the screen, so generation is bounded twice:

- **Tokens.** `MAX_NEW_TOKENS` is 64. The loop stops at the cap whether or not the model
  wanted to keep going.
- **Time.** `TIMEOUT_MILLIS` is 8000. The native loop checks a steady-clock deadline
  before every token, so it stops as soon as it is past it.

The deadline is checked between tokens, so a single slow decode can still overshoot it.
That is why the runtime also measures the elapsed time itself: an engine that returns at
or after its budget is reported as cut short even when it produced text. A half answer is
never presented as a whole one.

The native side refuses rather than truncates: if the prompt plus the answer would not fit
the model's context, it returns nothing and the screen says so.

## What the screen shows

- A question field and **Ask** appear only while a model is loaded. Leaving the screen
  unloads, so the field goes with the model.
- `Thinking…` while it works, on the screen's own background thread.
- An answer: a card labelled Answer with the model's words, and `Answered in …` in the
  status line.
- An answer cut at the time limit: the card keeps what came back, and the status line
  says `The model stopped at the time limit, so this answer is cut short.`
- Nothing usable: no card at all, and `The model produced nothing usable. Try a shorter
  question.` or, when the budget ran out first, `The model did not finish in time. Try a
  shorter question.`
- A question over 400 characters is refused before anything runs.

## The prompt

`ChatPrompt.forHint` turns the catalog's template hint into the wrapper. `chatml`, which
both pinned entries carry, becomes a user turn followed by an assistant turn; any other
hint sends the bare question on its own line rather than inventing a format. Each answer
clears the model's memory first, so one question never inherits another's tokens.

## Tests

Twenty-six new JVM/Robolectric tests, 480 in total, no instrumented tests added:

- `ChatPromptTest`: the chatml wrapper, hint matching, unknown hints, a null question,
  and that a question's own whitespace is trimmed without losing its lines.
- `LlamaEngineTest`: the question and both limits reach the library, a foreign handle is
  refused, a missing library is refused, and a native null comes back as null.
- `LocalModelRuntimeTest`: an answer inside its limits, nothing loaded, an empty or
  oversized question refused before the engine, an engine that cannot answer, a null
  answer, an answer cut at the budget, and generation off with the runtime off.
- `ModelScreenStateTest`: the answer and its timing, an empty answer, a cut-short answer,
  an empty answer that timed out, asking with nothing loaded, the 400-character cap, the
  engine's own words, and the answer cleared on unload.
- `ModelScreenUiTest`: the field appears only when a model is loaded, a question is
  answered into the card, and an empty answer leaves no card.

The native side compiles for both ABIs in the CI jobs added in 9b, which is the only place
the NDK exists. Nothing here is exercised on a real phone: no model has been loaded on
one, and no answer has been seen from a real model yet.

See also: [the load action](MODEL_LOAD_ACTION.md) (slice 9c), which is what puts a model
in memory for this to ask.

## What is still not here

No conversation history, no sampling controls beyond greedy, and no wiring into the
assistant's own conversation: the screen asks one question at a time and keeps only the
last answer. See [streaming answers](MODEL_STREAMING.md) (slice 9e), which fills the card
in as the answer is written.
