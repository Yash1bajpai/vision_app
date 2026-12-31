# On-device engine, native build (local-model slice 9b)

The llama.cpp build behind `LlamaEngine`. It compiles the library for both ABIs the app
targets, so the Java side added in slice 9a has something to load. It is inert:
`LocalModelFeature.RUNTIME_ENABLED` is false, nothing constructs the engine, and no
code path calls into the native library.

## What it adds

| piece | what it is |
|---|---|
| `.gitmodules` + gitlink | llama.cpp pinned at commit `2cbca389f515df455412dafa07e2b1359cc72a6d` under `app/src/main/cpp/llama.cpp` |
| `app/src/main/cpp/CMakeLists.txt` | builds llama.cpp as a static library with examples, tools, server, tests and curl off, then links it into one `libvision_llama.so` |
| `app/src/main/cpp/vision_llama_jni.cpp` | the two native methods the Java side declares: open a model, release a model |
| `app/build.gradle` | `externalNativeBuild` pointing at that CMake file, `abiFilters "arm64-v8a", "x86_64"` |
| both workflows | `submodules: recursive` on checkout, and `ndk;26.1.10909125` plus `cmake;3.22.1` in the SDK packages |

## The native surface

```cpp
jlong Java_com_vision_app_LlamaEngine_nativeOpen(JNIEnv*, jclass, jstring path, jint n_ctx, jint n_threads);
void  Java_com_vision_app_LlamaEngine_nativeClose(JNIEnv*, jclass, jlong handle);
```

`nativeOpen` initialises the backend once, loads the model with mmap, creates a context
sized by the catalog entry's `defaultCtx` with the thread count the Java side passed,
and returns a handle to a small struct holding both. Every failure returns 0 and frees
whatever it had already created, so the Java layer turns it into a typed refusal rather
than a crash. `nativeClose` frees the context, frees the model and deletes the struct;
it is safe on a zero handle.

There is no generation yet. It needs a prompt, sampling settings and a token callback,
and it should be designed against a model that actually loads on his phone, not before.

## Why the submodule and not copied sources

llama.cpp is a large, fast-moving C++ project with its own build system. A submodule
pinned at a commit keeps the app repo small, makes the exact upstream revision
auditable in the history, and lets a later bump be a one-line review. The cost is that
a checkout without `--recursive` has no engine sources; the CMake file fails with a
clear message naming the command to fix it.

## If the two-ABI build does not fit the CI limits

The fallback agreed before starting: build `arm64-v8a` only for the APK and keep
`x86_64` for the emulator job, by making the ABI list depend on a Gradle property that
only the emulator workflow sets. The numbers that decide this are the CI job durations
with the native build included, reported on the pull request.

## Tests

See also: [the first load action](MODEL_LOAD_ACTION.md) (slice 9c), which is the first
code that constructs the engine and calls into this library.

No new JVM tests: this slice adds C++ and build configuration, and the Java behaviour it
serves is already covered by `LlamaEngineTest` and `LocalModelRuntimeTest`, including
the case where the library is absent. The build itself is verified by CI on Linux,
Windows and the emulator, which is the only place the NDK and both ABIs exist.
