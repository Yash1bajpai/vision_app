package com.vision.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The model screen: the catalog, what is installed, and one download, delete or load at
 * a time.
 *
 * The screen adds no source of models and no transfer of its own. It reads the bundled
 * catalog, shows each entry, and calls the manager, which resolves the pinned entry,
 * verifies the bytes and records only after verification. Everything is gated by
 * {@link LocalModelFeature#MODEL_SCREEN_ENABLED}: with it off the screen shows that the
 * feature is off and offers no controls, so turning the flag off puts the app back
 * exactly where it was.
 *
 * An installed row also offers Load, which builds the one runtime the app allows and
 * opens the model in memory through the JNI bridge. That action is gated by its own
 * switch, {@link LocalModelFeature#LOAD_ACTION_ENABLED}; with it off no row offers Load
 * and nothing constructs the engine. A load that fails says why in the status line, and
 * leaving the screen releases the model.
 *
 * While a model is loaded the screen also takes one short question and shows the answer
 * in a card of its own. The answer is bounded in tokens and time by the runtime, so a
 * slow phone cannot hang the screen, and a question that times out or produces nothing
 * usable is a sentence in the status line rather than an empty card.
 */
public final class ModelScreenActivity extends Activity {
    private static final int BG = Color.rgb(16, 21, 29);
    private static final int PANEL = Color.rgb(26, 33, 43);
    private static final int TEXT = Color.rgb(239, 244, 242);
    private static final int MUTED = Color.rgb(151, 165, 170);
    private static final int MINT = Color.rgb(158, 230, 194);
    private static final int WARN = Color.rgb(232, 176, 132);

    /** Test seams: a manager and a runtime to use, and an executor to run work on. */
    interface ManagerFactory {
        LocalModelManager create(ModelScreenActivity activity);
    }

    interface RuntimeFactory {
        LocalModelRuntime create(ModelScreenActivity activity);
    }

    private static ManagerFactory managerFactoryForTesting;
    private static RuntimeFactory runtimeFactoryForTesting;
    private static Executor executorForTesting;

    static void setManagerFactoryForTesting(ManagerFactory factory) {
        managerFactoryForTesting = factory;
    }

    static void setRuntimeFactoryForTesting(RuntimeFactory factory) {
        runtimeFactoryForTesting = factory;
    }

    static void setExecutorForTesting(Executor executor) {
        executorForTesting = executor;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ModelScreenState state;
    private TextView statusView;
    private LinearLayout listView;
    /** The answer as it arrives, before the runtime has finished with it. */
    private String streamingReply = "";
    private TextView replyTextView;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (managerFactoryForTesting != null) {
            LocalModelManager manager = managerFactoryForTesting.create(this);
            LocalModelRuntime runtime = runtimeFactoryForTesting == null
                    ? null : runtimeFactoryForTesting.create(this);
            state = manager == null ? null : new ModelScreenState(manager, runtime);
        } else {
            Parts parts = buildParts();
            state = parts == null ? null : new ModelScreenState(parts.manager, parts.runtime);
        }
        buildScreen();
        if (state != null) state.refresh();
        render();
    }

    @Override protected void onDestroy() {
        if (state != null) state.unload();
        worker.shutdownNow();
        super.onDestroy();
    }

    /** The manager and the runtime, built once over the same store, directory and catalog. */
    private static final class Parts {
        final LocalModelManager manager;
        final LocalModelRuntime runtime;

        Parts(LocalModelManager manager, LocalModelRuntime runtime) {
            this.manager = manager;
            this.runtime = runtime;
        }
    }

    /** The real pieces: bundled catalog, private models directory, real transport, JNI engine. */
    private Parts buildParts() {
        try {
            String json = readCatalogAsset();
            List<CatalogEntry> catalog = ModelCatalog.parse(json);
            File modelsDirectory = ModelScreenState.modelsDirectory(getFilesDir());
            ModelMetadataStore store = new ModelMetadataStore(
                    new FileModelMetadataStorage(modelsDirectory),
                    LocalModelFeature.MODEL_SCREEN_ENABLED);
            LocalModelManager manager = new LocalModelManager(store,
                    modelsDirectory, new HttpModelTransport(), catalog);
            // Constructing the engine loads nothing: the library is opened on the first load.
            LocalModelRuntime runtime = LocalModelRuntime.forModelScreenLoad(store,
                    modelsDirectory, new LlamaEngine(), catalog);
            return new Parts(manager, runtime);
        } catch (Exception e) {
            return null;
        }
    }

    private String readCatalogAsset() throws Exception {
        try (InputStream in = getAssets().open("models/catalog.json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                if (out.size() > ModelCatalog.MAX_JSON_LENGTH) throw new IllegalStateException("catalog is oversized");
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void buildScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(24), dp(22), dp(16));
        root.setBackgroundColor(BG);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = label("\u2039", 26, TEXT);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        TextView title = label("Models", 22, TEXT);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        titleBox.addView(title);
        titleBox.addView(label("Run a model on this phone", 12, MUTED));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMargins(dp(8), 0, 0, 0);
        header.addView(titleBox, titleParams);
        TextView refresh = label("Refresh", 12, MINT);
        refresh.setGravity(Gravity.CENTER);
        refresh.setOnClickListener(v -> {
            if (state == null) return;
            state.refresh();
            render();
        });
        header.addView(refresh, new LinearLayout.LayoutParams(dp(64), dp(36)));
        root.addView(header);

        statusView = label("", 13, MUTED);
        statusView.setPadding(0, dp(18), 0, dp(12));
        root.addView(statusView);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        listView = new LinearLayout(this);
        listView.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listView, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        root.addView(label("Models are downloaded from the pinned catalog only. "
                + "Each file is checked against its size, header and checksum before it is recorded. "
                + "Loading opens a model in memory on this phone; nothing is sent anywhere.",
                11, MUTED));

        setContentView(root);
    }

    private void render() {
        if (statusView == null || listView == null) return;
        listView.removeAllViews();
        replyTextView = null;
        if (!LocalModelFeature.MODEL_SCREEN_ENABLED) {
            statusView.setText("Model screen is off.");
            return;
        }
        if (state == null) {
            statusView.setText("The bundled model list could not be read.");
            return;
        }
        statusView.setText(state.status());
        statusView.setTextColor(colorFor(state.statusKind()));
        if (!state.isAvailable()) {
            statusView.setText("Model screen is off.");
            return;
        }
        String answer = state.reply().isEmpty() ? streamingReply : state.reply();
        if (!answer.trim().isEmpty()) {
            listView.addView(replyView(answer));
        }
        if (state.canLoad() && state.loadedId() != null) {
            listView.addView(promptView());
        }
        for (ModelScreenState.Row row : state.rows()) {
            listView.addView(rowView(row));
        }
    }

    /** The question field, shown only while a model is loaded. */
    private View promptView() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        EditText field = new EditText(this);
        field.setHint("Ask this model something");
        field.setHintTextColor(MUTED);
        field.setTextSize(13);
        field.setTextColor(TEXT);
        field.setSingleLine(true);
        field.setBackground(round(PANEL, 10));
        field.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.addView(field, new LinearLayout.LayoutParams(0, -2, 1));

        Button ask = actionButton("Ask", BG, MINT);
        ask.setOnClickListener(v -> onAsk(field));
        row.addView(ask, actionParams());

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, 0, 0, dp(10));
        row.setLayoutParams(params);
        return row;
    }

    /**
     * The answer, kept apart from the status line so it reads as the model's words, with
     * the line that says which model wrote it and that it never left the phone.
     */
    private View replyView(String reply) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(12), dp(12));
        card.setBackground(round(PANEL, 12));
        card.addView(label("Answer", 11, MUTED));
        TextView text = label(reply, 14, TEXT);
        text.setPadding(0, dp(6), 0, 0);
        card.addView(text);
        replyTextView = text;

        String title = state.loadedTitle();
        card.addView(label("Answered by " + (title.isEmpty() ? "the loaded model" : title)
                + " on this phone.", 11, MUTED));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(params);
        return card;
    }

    private View rowView(ModelScreenState.Row row) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(12), dp(12));
        card.setBackground(round(PANEL, 12));

        TextView title = label(row.title, 15, TEXT);
        card.addView(title);
        String detail = row.loaded ? "  \u2022  Loaded" : (row.installed ? "  \u2022  Installed" : "");
        card.addView(label(row.sizeLabel + detail, 12, row.installed ? MINT : MUTED));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, -2);
        actionsParams.setMargins(0, dp(10), 0, 0);
        card.addView(actions, actionsParams);

        if (row.installed && state.canLoad()) {
            Button load = actionButton(row.loaded ? "Unload" : "Load",
                    row.loaded ? MUTED : BG, row.loaded ? PANEL : MINT);
            load.setOnClickListener(v -> onLoad(row));
            actions.addView(load, actionParams());
        }

        Button action = actionButton(row.installed ? "Delete" : "Download",
                row.installed ? WARN : BG, row.installed ? PANEL : MINT);
        action.setOnClickListener(v -> onAction(row));
        actions.addView(action, actionParams());

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(params);
        return card;
    }

    private Button actionButton(String text, int textColor, int background) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setText(text);
        button.setTextColor(textColor);
        button.setBackground(round(background, 10));
        button.setEnabled(!state.isBusy());
        return button;
    }

    private LinearLayout.LayoutParams actionParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(88), dp(38));
        params.setMargins(dp(8), 0, 0, 0);
        return params;
    }

    private int colorFor(ModelScreenState.StatusKind kind) {
        switch (kind) {
            case GOOD: return MINT;
            case BAD: return WARN;
            case INFO:
            case NONE:
            default: return MUTED;
        }
    }

    private void onAction(ModelScreenState.Row row) {
        if (state == null || state.isBusy()) return;
        statusView.setText(row.installed ? "Deleting\u2026" : "Downloading\u2026");
        statusView.setTextColor(MUTED);
        setButtonsEnabled(false);
        final boolean deleting = row.installed;
        runWork(() -> {
            if (deleting) {
                state.delete(row.id);
            } else {
                state.download(row.id, System.currentTimeMillis());
            }
            runOnUiThread(this::render);
        });
    }

    private void onAsk(EditText field) {
        if (state == null || state.isBusy()) return;
        String question = field.getText() == null ? "" : field.getText().toString();
        if (question.trim().isEmpty()) {
            statusView.setText("Type a question first.");
            statusView.setTextColor(WARN);
            return;
        }
        statusView.setText("Thinking\u2026");
        statusView.setTextColor(MUTED);
        setButtonsEnabled(false);
        streamingReply = "";
        runWork(() -> {
            state.generate(question, piece -> {
                streamingReply = streamingReply + piece;
                final String soFar = streamingReply;
                runOnUiThread(() -> showPiece(soFar));
            });
            runOnUiThread(this::render);
        });
    }

    /** Repaints the answer card with what has arrived so far, building it on the first piece. */
    private void showPiece(String soFar) {
        if (replyTextView == null) render();
        if (replyTextView != null) replyTextView.setText(soFar);
        statusView.setText("Answering\u2026");
        statusView.setTextColor(MUTED);
    }

    private void onLoad(ModelScreenState.Row row) {
        if (state == null || state.isBusy()) return;
        statusView.setText(row.loaded ? "Unloading\u2026" : "Loading\u2026");
        statusView.setTextColor(MUTED);
        setButtonsEnabled(false);
        final boolean unloading = row.loaded;
        runWork(() -> {
            if (unloading) {
                state.unload();
            } else {
                state.load(row.id);
            }
            runOnUiThread(this::render);
        });
    }

    private void setButtonsEnabled(boolean enabled) {
        if (listView == null) return;
        for (int i = 0; i < listView.getChildCount(); i++) {
            setButtonsEnabled(listView.getChildAt(i), enabled);
        }
    }

    private void setButtonsEnabled(View view, boolean enabled) {
        if (view instanceof Button) {
            view.setEnabled(enabled);
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setButtonsEnabled(group.getChildAt(i), enabled);
            }
        }
    }

    private void runWork(Runnable work) {
        Executor executor = executorForTesting;
        if (executor != null) {
            executor.execute(work);
        } else {
            worker.execute(work);
        }
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Where the models directory lives, exposed for the screen's own tests. */
    File modelsDirectory() {
        return ModelScreenState.modelsDirectory(getFilesDir());
    }
}
