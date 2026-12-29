package com.vision.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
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
 * The model screen: the catalog, what is installed, and one download or delete at a
 * time through {@link LocalModelManager}.
 *
 * The screen adds no source of models and no transfer of its own. It reads the bundled
 * catalog, shows each entry, and calls the manager, which resolves the pinned entry,
 * verifies the bytes and records only after verification. Everything is gated by
 * {@link LocalModelFeature#MODEL_SCREEN_ENABLED}: with it off the screen shows that the
 * feature is off and offers no controls, so turning the flag off puts the app back
 * exactly where it was.
 */
public final class ModelScreenActivity extends Activity {
    private static final int BG = Color.rgb(16, 21, 29);
    private static final int PANEL = Color.rgb(26, 33, 43);
    private static final int TEXT = Color.rgb(239, 244, 242);
    private static final int MUTED = Color.rgb(151, 165, 170);
    private static final int MINT = Color.rgb(158, 230, 194);
    private static final int WARN = Color.rgb(232, 176, 132);

    /** Test seams: a manager to use and an executor to run work on. */
    interface ManagerFactory {
        LocalModelManager create(ModelScreenActivity activity);
    }

    private static ManagerFactory managerFactoryForTesting;
    private static Executor executorForTesting;

    static void setManagerFactoryForTesting(ManagerFactory factory) {
        managerFactoryForTesting = factory;
    }

    static void setExecutorForTesting(Executor executor) {
        executorForTesting = executor;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private ModelScreenState state;
    private TextView statusView;
    private LinearLayout listView;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        LocalModelManager manager = managerFactoryForTesting != null
                ? managerFactoryForTesting.create(this)
                : buildManager();
        state = manager == null ? null : new ModelScreenState(manager);
        buildScreen();
        if (state != null) state.refresh();
        render();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    /** The real manager: bundled catalog, private models directory, real transport. */
    private LocalModelManager buildManager() {
        try {
            String json = readCatalogAsset();
            List<CatalogEntry> catalog = ModelCatalog.parse(json);
            ModelMetadataStore store = new ModelMetadataStore(
                    new FileModelMetadataStorage(ModelScreenState.modelsDirectory(getFilesDir())),
                    LocalModelFeature.MODEL_SCREEN_ENABLED);
            return new LocalModelManager(store,
                    ModelScreenState.modelsDirectory(getFilesDir()), new HttpModelTransport(), catalog);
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
                + "Each file is checked against its size, header and checksum before it is recorded.",
                11, MUTED));

        setContentView(root);
    }

    private void render() {
        if (statusView == null || listView == null) return;
        listView.removeAllViews();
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
        for (ModelScreenState.Row row : state.rows()) {
            listView.addView(rowView(row));
        }
    }

    private View rowView(ModelScreenState.Row row) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(12), dp(10), dp(12));
        card.setBackground(round(PANEL, 12));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView title = label(row.title, 15, TEXT);
        texts.addView(title);
        TextView detail = label(row.sizeLabel + (row.installed ? "  \u2022  Installed" : ""), 12,
                row.installed ? MINT : MUTED);
        texts.addView(detail);
        card.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));

        Button action = new Button(this);
        action.setAllCaps(false);
        action.setTextSize(12);
        action.setText(row.installed ? "Delete" : "Download");
        action.setTextColor(row.installed ? WARN : BG);
        action.setBackground(round(row.installed ? PANEL : MINT, 10));
        action.setEnabled(!state.isBusy());
        action.setOnClickListener(v -> onAction(row));
        card.addView(action, new LinearLayout.LayoutParams(dp(96), dp(38)));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, 0, 0, dp(10));
        card.setLayoutParams(params);
        return card;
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

    private void setButtonsEnabled(boolean enabled) {
        if (listView == null) return;
        for (int i = 0; i < listView.getChildCount(); i++) {
            View card = listView.getChildAt(i);
            if (card instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) card;
                for (int j = 0; j < group.getChildCount(); j++) {
                    View child = group.getChildAt(j);
                    if (child instanceof Button) child.setEnabled(enabled);
                }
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
