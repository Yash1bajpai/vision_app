package com.vision.app;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * The text a model is asked. A model continues whatever it is given, so the wrapper has
 * to match the shape its catalog entry names, and an unknown shape must not be invented.
 */
public class ChatPromptTest {

    @Test public void chatmlWrapsTheQuestionAsAUserTurn() {
        String prompt = ChatPrompt.forHint("chatml", "  what is six times seven?  ");
        assertEquals("<|im_start|>user\nwhat is six times seven?<|im_end|>\n"
                + "<|im_start|>assistant\n", prompt);
    }

    @Test public void theHintIsMatchedWhateverItsCaseOrPadding() {
        assertEquals(ChatPrompt.forHint("chatml", "hi"), ChatPrompt.forHint("  ChatML ", "hi"));
    }

    @Test public void anUnknownHintSendsTheBareQuestion() {
        assertEquals("hi there\n", ChatPrompt.forHint("llama3", "hi there"));
        assertEquals("hi there\n", ChatPrompt.forHint(null, "hi there"));
        assertEquals("hi there\n", ChatPrompt.forHint("", "hi there"));
    }

    @Test public void aNullQuestionIsJustTheWrapper() {
        assertEquals("<|im_start|>user\n<|im_end|>\n<|im_start|>assistant\n",
                ChatPrompt.forHint("chatml", null));
        assertEquals("\n", ChatPrompt.forHint(null, null));
    }

    @Test public void theQuestionsOwnWhitespaceIsTrimmedNotItsWords() {
        String prompt = ChatPrompt.forHint("chatml", "  keep\nboth lines  ");
        assertTrue(prompt, prompt.contains("keep\nboth lines"));
    }
}
