package com.vision.app;

/**
 * Switches for the on-device model runtime.
 *
 * Everything the runtime adds lands behind these flags. The store's default stays
 * off, so no caller anywhere else can read or write model metadata. The model screen
 * has its own switch, on, and it is the only place that turns the store on for itself:
 * setting it back to false puts the app exactly where it was before the screen existed.
 *
 * The load action has its own switch for the same reason. It is on, and it is the only
 * place that turns the runtime on: the screen's Load button builds one runtime with it
 * and nothing else does. Setting it to false puts every load back to a refusal, which
 * is where the app stood before the load action existed.
 */
public final class LocalModelFeature {
    /** Off: any caller using the default store constructor reads and writes nothing. */
    public static final boolean METADATA_STORE_ENABLED = false;

    /** On: the model screen may list, download and delete, through its own store instance. */
    public static final boolean MODEL_SCREEN_ENABLED = true;

    /**
     * On: the model screen's Load button may open one installed model in memory through
     * the JNI bridge. Off: nothing can load a model anywhere.
     */
    public static final boolean LOAD_ACTION_ENABLED = true;

    /**
     * Off: the default for every runtime. Nothing is loaded unless a caller passes a
     * switch of its own, and the model screen's Load action is the only caller that does.
     */
    public static final boolean RUNTIME_ENABLED = false;

    private LocalModelFeature() { }
}
