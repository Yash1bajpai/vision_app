# On-device engine, Java side (local-model slice 9a)

The Java half of the llama.cpp engine he chose. It turns a verified model file into a
loaded handle through the native library and maps every native outcome to an exception
`LocalModelRuntime` already knows how to report. The native build itself is not in this
slice; see the last section for why and what it costs.

It is inert: `LocalModelFeature.RUNTIME_ENABLED` is false and nothing constructs
`LlamaEngine`.

## What it adds

`LlamaEngine implements LocalModelRuntime.Engine`.

- `open(entry, artifact)` passes the artifact's absolute path, the catalog entry's
  default context and the thread count to the native library, and returns a handle, or
  throws `IOException` when the library is absent, the native side reports failure, or
  the native side returns a zero handle.
- `LlamaHandle.close()` releases the native handle exactly once, even if called twice.
- Threads are bounded to 1..8, default 4, which matches the 4 to 6 threads he wants on
  his phone.
- The library is loaded once per process, lazily. A build without it is not an error:
  `isAvailable()` is false, `open` refuses with "the on-device engine library is not in
  this build", and nothing crashes. A JVM test asserts exactly that with the real
  `LlamaEngine`, because an app that dies on a missing shared object is worse than one
  that says the engine is missing.

## The JNI surface

```java
private static native long nativeOpen(String path, int contextTokens, int threads);
private static native void nativeClose(long handle);
```

Two calls, load and release. Generation is a later slice: it needs a prompt, sampling
settings and a token callback, and it should not be designed before a model actually
loads on a phone.

## Tests

9 new JVM tests, all Robolectric for consistency with the rest of the model suite:

- an available library loads the model with the catalog's context and the configured threads;
- a build without the library refuses, and the real engine on a test classpath reports itself unavailable;
- a zero handle is a failure, not a loaded model;
- a native failure is reported with its reason;
- closing a handle releases it exactly once;
- the thread bounds, and the default;
- null arguments;
- the runtime maps a missing library to `ENGINE_FAILED` and stays unloaded.

## Why the native build is its own slice

Vendoring llama.cpp is not a small follow-up to this file. Concretely, from the earlier
local-model branch:

- llama.cpp is a submodule pinned at a commit (`ggml-org/llama.cpp`), so both CI
  workflows need `submodules: recursive` and both checkouts get larger;
- the Android NDK (`ndk;26.1.10909125`) has to be installed on all three CI jobs, Linux,
  Windows and the emulator, which adds a large download and several minutes of native
  compilation to each;
- the library builds for `arm64-v8a` and `x86_64` (the emulator), with the ARM build
  being the one his phone would use;
- the JNI bridge, the CMake configuration and the Gradle `externalNativeBuild` wiring
  all have to be right before CI turns green, and a wrong guess there shows up as a red
  main rather than a failing test.

That is a real piece of work with its own verification, and it is worth doing with the
time to check both ABIs and all three jobs rather than alongside this file. The next
slice is exactly that: submodule, CMake, JNI, Gradle, NDK in both workflows, then a
local build for both ABIs before anything is pushed.
