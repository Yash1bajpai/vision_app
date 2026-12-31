package com.vision.app;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowActivity;
import static org.junit.Assert.*;

/**
 * The model screen as it actually renders and responds: catalog rows, the status line,
 * a download, a delete, and the entry point from the main screen. Screenshots are
 * written to the temporary directory so the layout can be inspected, not only asserted.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28, qualifiers="w360dp-h640dp-xxhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ModelScreenUiTest {

    static final class FakeEngine implements LocalModelRuntime.Engine {
        int opens;
        IOException failure;
        File seenArtifact;
        String answer = "six times seven is forty-two.";
        String seenPrompt;

        @Override public LocalModelRuntime.Handle open(CatalogEntry entry, File artifact)
                throws IOException {
            opens++;
            seenArtifact = artifact;
            if (failure != null) throw failure;
            final String id = entry.id;
            return new LocalModelRuntime.Handle() {
                @Override public String id() { return id; }
                @Override public void close() { }
            };
        }

        int streamedPieces;
        /** Called after each piece is pushed, so a test can look at the screen mid-answer. */
        Runnable afterPiece;

        @Override public String generate(LocalModelRuntime.Handle handle, String prompt,
                int maxNewTokens, int timeoutMillis, LocalModelRuntime.TokenSink sink) {
            seenPrompt = prompt;
            if (sink != null && answer != null) {
                for (int i = 0; i < answer.length(); i += 5) {
                    streamedPieces++;
                    sink.onToken(answer.substring(i, Math.min(answer.length(), i + 5)));
                    if (afterPiece != null) afterPiece.run();
                }
            }
            return answer;
        }
    }

    static final class FakeTransport implements ModelDownload.Transport {
        byte[] bytes;
        IOException failure;

        @Override public InputStream open(String url) throws IOException {
            if (failure != null) throw failure;
            return new ByteArrayInputStream(bytes == null ? new byte[0] : bytes);
        }
    }

    static byte[] artifact() {
        return ArtifactVerifierTest.artifact(3, 150, 24, 1024 * 1024);
    }

    static String sha(byte[] bytes) throws Exception {
        return ArtifactVerifierTest.sha(bytes);
    }

    static CatalogEntry entry(String id, String fileName, byte[] bytes, String sha) {
        return new CatalogEntry(id, "Model " + id, fileName, bytes.length, sha,
                "https://huggingface.co/Qwen/" + id + "/resolve/main/" + fileName,
                "Qwen/Qwen2.5-1.5B-Instruct-GGUF", "91cad51170dc346986eccefdc2dd33a9da36ead9",
                "Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0", "chatml", 1024);
    }

    @After public void clearSeams() {
        ModelScreenActivity.setManagerFactoryForTesting(null);
        ModelScreenActivity.setRuntimeFactoryForTesting(null);
        ModelScreenActivity.setExecutorForTesting(null);
    }

    static List<String> texts(View view) {
        List<String> out = new ArrayList<>();
        collect(view, out);
        return out;
    }

    static void collect(View view, List<String> out) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.length() > 0) out.add(text.toString());
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
        }
    }

    static Button button(View view, String label) {
        if (view instanceof Button && label.contentEquals(((Button) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = button(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    static void capture(ModelScreenActivity activity, String name) throws Exception {
        View root = activity.getWindow().getDecorView();
        root.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, 1080, 1920);
        Bitmap bitmap = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        try (FileOutputStream out = new FileOutputStream(
                new File(System.getProperty("java.io.tmpdir"), name))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    /** A screen wired to a manager over a real directory and a fake transport. */
    ActivityController<ModelScreenActivity> screen(File modelsDir, byte[] bytes, FakeTransport transport)
            throws Exception {
        return screen(modelsDir, bytes, transport, new FakeEngine());
    }

    ActivityController<ModelScreenActivity> screen(File modelsDir, byte[] bytes,
            FakeTransport transport, FakeEngine engine) throws Exception {
        final ModelMetadataStore store = new ModelMetadataStore(
                new FileModelMetadataStorage(modelsDir), true);
        final List<CatalogEntry> catalog = Arrays.asList(
                entry("model-a", "model-a.gguf", bytes, sha(bytes)),
                entry("model-b", "model-b.gguf", bytes, sha(bytes)));
        ModelScreenActivity.setManagerFactoryForTesting(activity ->
                new LocalModelManager(store, modelsDir, transport, catalog));
        ModelScreenActivity.setRuntimeFactoryForTesting(activity ->
                new LocalModelRuntime(store, modelsDir, engine, catalog, true));
        ModelScreenActivity.setExecutorForTesting(Runnable::run);
        return Robolectric.buildActivity(ModelScreenActivity.class).setup();
    }

    @Test public void theScreenListsTheCatalogAndInstallsAndDeletesThroughTheManager() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-ui-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport);
        ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        List<String> shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("Models"));
        assertTrue(shown.toString(), shown.contains("Model model-a"));
        assertTrue(shown.toString(), shown.contains("Model model-b"));
        assertTrue(shown.toString(), shown.contains("No models installed yet."));
        assertEquals(2, count(activity, "Download"));
        capture(activity, "vision-models-empty.png");

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("Installed Model model-a."));
        assertTrue(shown.toString(), shown.contains("1 MB  \u2022  Installed"));
        assertEquals(1, count(activity, "Download"));
        assertEquals(1, count(activity, "Delete"));
        assertTrue(new File(modelsDir, "model-a.gguf").isFile());
        capture(activity, "vision-models-installed.png");

        button(activity.getWindow().getDecorView(), "Delete").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("Deleted Model model-a."));
        assertEquals(2, count(activity, "Download"));
        assertFalse(new File(modelsDir, "model-a.gguf").exists());
        capture(activity, "vision-models-deleted.png");
    }

    @Test public void aFailedDownloadShowsTheReasonAndKeepsTheCatalog() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-fail-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.failure = new IOException("no connection");
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport);
        ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        List<String> shown = texts(activity.getWindow().getDecorView());
        String status = null;
        for (String text : shown) {
            if (text.startsWith("Could not install")) status = text;
        }
        assertNotNull(shown.toString(), status);
        assertTrue(status, status.contains("no connection"));
        assertEquals(2, count(activity, "Download"));
        assertFalse(new File(modelsDir, "model-a.gguf").exists());
        capture(activity, "vision-models-failed.png");
    }

    @Test public void anInstalledModelLoadsAndUnloadsFromTheScreen() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-load-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        FakeEngine engine = new FakeEngine();
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport, engine);
        ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertEquals("nothing installed yet, so nothing to load", 0, count(activity, "Load"));

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, count(activity, "Load"));
        capture(activity, "vision-models-load-offered.png");

        button(activity.getWindow().getDecorView(), "Load").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        List<String> shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("Loaded Model model-a."));
        assertTrue(shown.toString(), shown.contains("1 MB  \u2022  Loaded"));
        assertEquals(1, count(activity, "Unload"));
        assertEquals(0, count(activity, "Load"));
        assertEquals(1, engine.opens);
        assertNotNull(engine.seenArtifact);
        capture(activity, "vision-models-loaded.png");

        button(activity.getWindow().getDecorView(), "Unload").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("Unloaded Model model-a."));
        assertEquals(1, count(activity, "Load"));
        assertEquals(1, count(activity, "Delete"));
        capture(activity, "vision-models-unloaded.png");
    }

    @Test public void aLoadThatFailsSaysWhyAndKeepsTheRowInstalled() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-loadfail-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        FakeEngine engine = new FakeEngine();
        engine.failure = new IOException("the phone is out of memory");
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport, engine);
        ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        button(activity.getWindow().getDecorView(), "Load").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        String status = null;
        for (String text : texts(activity.getWindow().getDecorView())) {
            if (text.startsWith("Could not load")) status = text;
        }
        assertNotNull(status);
        assertTrue(status, status.contains("out of memory"));
        assertEquals(1, count(activity, "Load"));
        assertEquals(1, count(activity, "Delete"));
        assertTrue(new File(modelsDir, "model-a.gguf").isFile());
        capture(activity, "vision-models-loadfailed.png");
    }

    static EditText field(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText found = field(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void aLoadedModelAnswersAQuestionOnTheScreen() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-ask-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        FakeEngine engine = new FakeEngine();
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport, engine);
        ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertNull("no question field before a model is loaded", field(activity.getWindow().getDecorView()));

        button(activity.getWindow().getDecorView(), "Load").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        EditText field = field(activity.getWindow().getDecorView());
        assertNotNull("a loaded model offers a question field", field);
        assertEquals("Ask this model something", field.getHint().toString());
        assertNotNull(button(activity.getWindow().getDecorView(), "Ask"));

        field.setText("what is six times seven?");
        button(activity.getWindow().getDecorView(), "Ask").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        List<String> shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("Answer"));
        assertTrue(shown.toString(), shown.contains("six times seven is forty-two."));
        String status = null;
        for (String text : shown) {
            if (text.startsWith("Answered in")) status = text;
        }
        assertNotNull(shown.toString(), status);
        assertTrue(engine.seenPrompt, engine.seenPrompt.contains("what is six times seven?"));
        assertTrue(engine.seenPrompt, engine.seenPrompt.contains("<|im_start|>assistant"));
        assertTrue(shown.toString(), shown.contains("Answered by Model model-a on this phone."));
        assertTrue("the answer must stream, not arrive in one piece", engine.streamedPieces > 1);
        capture(activity, "vision-models-answered.png");
    }

    @Test public void theAnswerCardFillsInWhileTheModelIsStillWriting() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-stream-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        final FakeEngine engine = new FakeEngine();
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport, engine);
        final ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        button(activity.getWindow().getDecorView(), "Load").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        // Look at the screen from inside the first piece: that is what streaming has to mean.
        final List<String> firstPiece = new java.util.ArrayList<>();
        engine.afterPiece = () -> {
            if (firstPiece.isEmpty()) firstPiece.addAll(texts(activity.getWindow().getDecorView()));
        };

        field(activity.getWindow().getDecorView()).setText("what is six times seven?");
        button(activity.getWindow().getDecorView(), "Ask").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        assertTrue(firstPiece.toString(), firstPiece.contains("Answer"));
        assertTrue(firstPiece.toString(), firstPiece.contains("six t"));
        assertFalse("the whole answer must not be on screen after one piece",
                firstPiece.contains("six times seven is forty-two."));
        assertTrue(firstPiece.toString(), firstPiece.contains("Answering\u2026"));

        List<String> shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(), shown.contains("six times seven is forty-two."));
        assertTrue(shown.toString(), shown.contains("Answered by Model model-a on this phone."));
        capture(activity, "vision-models-answered.png");
    }

    @Test public void anAnswerThatProducesNothingSaysSoInsteadOfAnEmptyCard() throws Exception {
        File modelsDir = new File(System.getProperty("java.io.tmpdir"), "vision-models-asknone-" + System.nanoTime());
        byte[] bytes = artifact();
        FakeTransport transport = new FakeTransport();
        transport.bytes = bytes;
        FakeEngine engine = new FakeEngine();
        engine.answer = "   ";
        ActivityController<ModelScreenActivity> controller = screen(modelsDir, bytes, transport, engine);
        ModelScreenActivity activity = controller.get();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        button(activity.getWindow().getDecorView(), "Download").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        button(activity.getWindow().getDecorView(), "Load").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        field(activity.getWindow().getDecorView()).setText("hello");
        button(activity.getWindow().getDecorView(), "Ask").performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        List<String> shown = texts(activity.getWindow().getDecorView());
        assertTrue(shown.toString(),
                shown.contains("The model produced nothing usable. Try a shorter question."));
        assertFalse("no answer card for an empty answer", shown.contains("Answer"));
        capture(activity, "vision-models-asknone.png");
    }

    @Test public void theMainScreenOpensTheModelScreenOnCommand() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        Field inputField = MainActivity.class.getDeclaredField("inputField");
        inputField.setAccessible(true);
        ((EditText) inputField.get(activity)).setText("open models");
        Button send = sendButton(activity.getWindow().getDecorView());
        assertNotNull(send);
        send.performClick();
        Shadows.shadowOf(Looper.getMainLooper()).idle();

        ShadowActivity shadow = Shadows.shadowOf(activity);
        Intent started = shadow.getNextStartedActivity();
        assertNotNull("the command must open the model screen", started);
        assertEquals(ModelScreenActivity.class.getName(), started.getComponent().getClassName());
    }

    static int count(ModelScreenActivity activity, String label) {
        return countIn(activity.getWindow().getDecorView(), label);
    }

    static int countIn(View view, String label) {
        int total = 0;
        if (view instanceof Button && label.contentEquals(((Button) view).getText())) total++;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) total += countIn(group.getChildAt(i), label);
        }
        return total;
    }

    static Button sendButton(View view) {
        if (view instanceof Button && "\u2191".contentEquals(((Button) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = sendButton(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
}
