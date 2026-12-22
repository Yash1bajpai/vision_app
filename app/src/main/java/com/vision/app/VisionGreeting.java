package com.vision.app;

/**
 * Greeting wording only. A saved name is display data: it never becomes model
 * input, a recipient, a command or an approval. No name means a neutral greeting.
 */
public final class VisionGreeting {
    private VisionGreeting() { }

    public static String text(String savedName) {
        return savedName == null || savedName.isEmpty() ? "Welcome" : "Welcome, " + savedName;
    }
}
