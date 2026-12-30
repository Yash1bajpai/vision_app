package com.vision.app;

/**
 * Switches for the on-device model runtime.
 *
 * Everything the runtime adds lands behind these flags. The store's default stays
 * off, so no caller anywhere else can read or write model metadata. The model screen
 * has its own switch, on, and it is the only place that turns the store on for itself:
 * setting it back to false puts the app exactly where it was before the screen existed.
 */
public final class LocalModelFeature {
    /** Off: any caller using the default store constructor reads and writes nothing. */
    public static final boolean METADATA_STORE_ENABLED = false;

    /** On: the model screen may list, download and delete, through its own store instance. */
    public static final boolean MODEL_SCREEN_ENABLED = true;

    /** Off: nothing can load a model into memory, whatever engine is attached. */
    public static final boolean RUNTIME_ENABLED = false;

    private LocalModelFeature() { }
}
