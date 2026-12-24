package com.vision.app;

/**
 * Single switch for the on-device model runtime.
 *
 * Everything the runtime adds lands behind this flag, disabled by default, so
 * main never changes behaviour for the person using the app until the runtime is
 * complete and deliberately turned on. Nothing in the app reads the flag yet;
 * the classes it gates are inert until a later slice wires them in.
 */
public final class LocalModelFeature {
    /** Off: the model metadata store refuses to read or write anything. */
    public static final boolean METADATA_STORE_ENABLED = false;

    private LocalModelFeature() { }
}
