package com.vision.app;

/**
 * The exact text a catalog model is asked, built from its template hint.
 *
 * A model is not a person: it continues whatever text it is given, so the question has
 * to arrive in the shape the model was trained on. The catalog carries that shape as a
 * hint, and this class turns one hint into the wrapper. Anything unknown falls back to
 * the bare question on its own line, which is what an untemplated model expects.
 */
public final class ChatPrompt {
    static final String CHATML = "chatml";
    private static final String IM_START = "<|im_start|>";
    private static final String IM_END = "<|im_end|>";

    private ChatPrompt() { }

    /** The text to send, or the bare question when the hint is unknown. */
    public static String forHint(String templateHint, String question) {
        String text = question == null ? "" : question.trim();
        if (CHATML.equalsIgnoreCase(templateHint == null ? "" : templateHint.trim())) {
            return IM_START + "user\n" + text + IM_END + "\n"
                    + IM_START + "assistant\n";
        }
        return text + "\n";
    }
}
