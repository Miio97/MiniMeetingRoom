package client.UI.dialogs;

import client.UI.components.Ui;
import client.media.AudioCallController;
import client.media.HarmoChronoAbTester;
import client.media.HarmoChronoAbTester.ActiveMode;
import client.media.HarmoChronoAbTester.OffBaseline;
import client.media.HarmoChronoAbTester.SamplePreset;
import client.media.HarmoChronoAbTester.Snapshot;
import client.media.HarmoChronoAbTester.SourceMode;
import client.media.HarmoChronoAbTester.SpectrogramColumn;
import client.media.MicrophoneConsentStore;

import dev.onvoid.webrtc.media.audio.AudioDevice;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.geometry.VPos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.*;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Real-time visual A/B comparison window for HarmoChrono AI noise suppression (60 FPS Canvas +
 * scrolling {@link WritableImage} spectrogram, symmetric spectrum analyzer, live waveform, and A/B
 * timeline history).
 */
public final class HarmoChronoAbTestWindow {
    private static HarmoChronoAbTestWindow activeWindow;

    private static final int SPEC_TEX_W = 360;
    private static final int SPEC_TEX_H = 180;
    private static final int HISTORY_SLICES = 240;
    private static final int BG_PIXEL_ARGB = 0xFF070B14;
    private static final int[] HEATMAP_LUT = buildSpectrogramLut();

    private static final Color COLOR_CANVAS_BG = Color.web("#070B14");
    private static final Color COLOR_PANEL_DIVIDER = Color.web("#1E293B");
    private static final Color COLOR_GRID = Color.rgb(148, 163, 184, 0.14);
    private static final Color COLOR_AXIS_TEXT = Color.web("#94A3B8");
    private static final Color COLOR_CYAN = Color.web("#22D3EE");
    private static final Color COLOR_CYAN_BRIGHT = Color.web("#A5F3FC");
    private static final Color COLOR_CYAN_GLOW = Color.rgb(34, 211, 238, 0.16);
    private static final Color COLOR_RED = Color.web("#EF4444");
    private static final Color COLOR_RED_BRIGHT = Color.web("#FCA5A5");
    private static final Color COLOR_RED_GLOW = Color.rgb(239, 68, 68, 0.16);
    private static final Color COLOR_HISTORY_IDLE = Color.web("#161E31");

    private final Stage stage = new Stage();
    private final AudioCallController audioController;
    private final Supplier<AudioDevice> microphoneSupplier;
    private final Supplier<AudioDevice> speakerSupplier;
    private final HarmoChronoAbTester tester = new HarmoChronoAbTester();

    private final ToggleButton wavModeBtn = new ToggleButton("File mẫu (.wav)");
    private final ToggleButton micModeBtn = new ToggleButton("Mic trực tiếp (Loopback)");
    private final ToggleButton rawBaselineBtn = new ToggleButton("BYPASS (RAW)");
    private final ToggleButton webrtcBaselineBtn = new ToggleButton("WEBRTC DEFAULT");
    private final ComboBox<SamplePreset> presetCombo = new ComboBox<>();
    private final Button chooseWavBtn;
    private final Label wavNameLabel = Ui.label("", "ab-card-caption");
    private final Button playStopBtn;
    private boolean updatingPresetCombo;

    private final HBox headphoneBanner;
    private final HBox errorBanner;
    private final Label errorLabel = Ui.label("", "caption");

    private final VBox switchCard = new VBox(4);
    private final VBox modeCard = new VBox(4);
    private final VBox latencyCard = new VBox(4);
    private final Button abSwitchBtn;
    private final Label modeValueLabel = Ui.label("BYPASS (RAW)", "ab-card-value");
    private final Label modeCaptionLabel =
            Ui.label("Tín hiệu gốc 48 kHz chưa qua xử lý", "ab-card-caption");
    private final Label latencyValueLabel = Ui.label("0.00 ms (OFF)", "ab-card-value");
    private final Label latencyCaptionLabel =
            Ui.label("Ngân sách thời gian thực: 10.00 ms / hop", "ab-card-caption");

    private final Canvas spectrogramCanvas = new Canvas(10, 10);
    private final Canvas spectrumWaveCanvas = new Canvas(10, 10);
    private final Canvas historyCanvas = new Canvas(10, 10);
    private final Label timelineInfoLabel =
            Ui.label("Đỏ: OFF · Xanh ngọc: HarmoChrono ON", "ab-chart-legend");

    private final WritableImage spectrogramImage = new WritableImage(SPEC_TEX_W, SPEC_TEX_H);
    private final int[] spectrogramPixels = new int[SPEC_TEX_W * SPEC_TEX_H];
    private final float[] smoothedBars = new float[HarmoChronoAbTester.SPECTRUM_BARS];
    private final float[] peakHoldBars = new float[HarmoChronoAbTester.SPECTRUM_BARS];
    // 0 = empty, 1 = OFF (red), 2 = ON (cyan)
    private final byte[] historyModes = new byte[HISTORY_SLICES];
    private final float[] historyEnergy = new float[HISTORY_SLICES];
    private long lastRenderedSeq;
    private boolean prevColumnOn;
    private boolean hasPrevColumn;

    private final AnimationTimer renderLoop;
    private long playbackToken;
    private boolean running;
    private boolean disposed;

    public static void open(
            Window owner,
            AudioCallController audioController,
            Supplier<AudioDevice> microphoneSupplier,
            Supplier<AudioDevice> speakerSupplier) {
        if (activeWindow != null && !activeWindow.disposed && activeWindow.stage.isShowing()) {
            activeWindow.stage.toFront();
            activeWindow.stage.requestFocus();
            return;
        }
        activeWindow =
                new HarmoChronoAbTestWindow(
                        owner, audioController, microphoneSupplier, speakerSupplier);
        activeWindow.show();
    }

    public HarmoChronoAbTestWindow(
            Window owner,
            AudioCallController audioController,
            Supplier<AudioDevice> microphoneSupplier,
            Supplier<AudioDevice> speakerSupplier) {
        this.audioController = audioController;
        this.microphoneSupplier = microphoneSupplier != null ? microphoneSupplier : () -> null;
        this.speakerSupplier = speakerSupplier != null ? speakerSupplier : () -> null;

        Arrays.fill(spectrogramPixels, BG_PIXEL_ARGB);
        pushSpectrogramPixels();
        tester.loadBuiltInDemoSample();
        wavNameLabel.setText(tester.loadedWavName());

        if (owner != null) {
            stage.initOwner(owner);
        }
        stage.setTitle("Kiểm tra lọc ồn AI (HarmoChrono A/B Test)");
        stage.setMinWidth(760);
        stage.setMinHeight(520);

        // 1. Source & playback toolbar
        ToggleGroup sourceGroup = new ToggleGroup();
        wavModeBtn.setId("ab-source-wav");
        micModeBtn.setId("ab-source-mic");
        wavModeBtn.getStyleClass().add("ab-segment-btn");
        micModeBtn.getStyleClass().add("ab-segment-btn");
        wavModeBtn.setToggleGroup(sourceGroup);
        micModeBtn.setToggleGroup(sourceGroup);
        wavModeBtn.setSelected(true);
        sourceGroup
                .selectedToggleProperty()
                .addListener(
                        (obs, oldToggle, newToggle) -> {
                            if (newToggle == null) {
                                oldToggle.setSelected(true);
                                return;
                            }
                            onSourceModeChanged();
                        });
        HBox sourceBox = Ui.row(4, wavModeBtn, micModeBtn);
        sourceBox.getStyleClass().add("ab-segment-group");

        presetCombo.setId("ab-preset-selector");
        presetCombo.setAccessibleText("Chọn mẫu giọng nói lẫn tạp âm thực tế");
        presetCombo.setPrefWidth(340);
        presetCombo.getItems().setAll(SamplePreset.values());
        presetCombo.setPromptText("Chọn mẫu tiếng ồn thực tế…");
        updatingPresetCombo = true;
        try {
            SamplePreset matched = SamplePreset.SYNTHETIC_DEMO;
            for (SamplePreset candidate : SamplePreset.values()) {
                if (candidate.displayName().equals(tester.loadedWavName())) {
                    matched = candidate;
                    break;
                }
            }
            presetCombo.setValue(matched);
        } finally {
            updatingPresetCombo = false;
        }
        presetCombo.setOnAction(
                e -> {
                    if (!updatingPresetCombo && presetCombo.getValue() != null) {
                        selectPreset(presetCombo.getValue());
                    }
                });

        chooseWavBtn = Ui.button("Chọn file .wav riêng…", "ab-action-btn", this::chooseWavFile);
        chooseWavBtn.setId("ab-choose-wav");
        chooseWavBtn.setMinWidth(Region.USE_PREF_SIZE);

        ToggleGroup baselineGroup = new ToggleGroup();
        rawBaselineBtn.setId("ab-baseline-raw");
        webrtcBaselineBtn.setId("ab-baseline-webrtc");
        rawBaselineBtn.getStyleClass().add("ab-segment-btn");
        webrtcBaselineBtn.getStyleClass().add("ab-segment-btn");
        rawBaselineBtn.setToggleGroup(baselineGroup);
        webrtcBaselineBtn.setToggleGroup(baselineGroup);
        rawBaselineBtn.setSelected(true);
        baselineGroup
                .selectedToggleProperty()
                .addListener(
                        (obs, oldT, newT) -> {
                            if (newT == null) {
                                oldT.setSelected(true);
                                return;
                            }
                            tester.setOffBaseline(
                                    webrtcBaselineBtn.isSelected()
                                            ? OffBaseline.WEBRTC_DEFAULT
                                            : OffBaseline.BYPASS_RAW);
                            refreshStatusCards(tester.snapshot());
                        });
        HBox baselineBox = Ui.row(4, rawBaselineBtn, webrtcBaselineBtn);
        baselineBox.getStyleClass().add("ab-segment-group");

        playStopBtn = Ui.button("▶ Phát kiểm tra", "ab-play-btn", this::toggleStartStop);
        playStopBtn.setId("ab-play-stop");

        Label presetLabel = Ui.label("Mẫu ồn:", "ab-card-eyebrow");
        presetLabel.setMinWidth(Region.USE_PREF_SIZE);
        HBox wavControlsRow =
                Ui.row(8, presetLabel, presetCombo, chooseWavBtn, wavNameLabel);
        wavControlsRow.visibleProperty().bind(wavModeBtn.selectedProperty());
        wavControlsRow.managedProperty().bind(wavControlsRow.visibleProperty());

        HBox toolbarTop =
                Ui.row(
                        12,
                        Ui.label("Nguồn:", "ab-card-eyebrow"),
                        sourceBox,
                        Ui.label("Chế độ OFF:", "ab-card-eyebrow"),
                        baselineBox,
                        Ui.spacer(),
                        playStopBtn);
        VBox toolbarCard = Ui.column(8, toolbarTop, wavControlsRow);
        toolbarCard.getStyleClass().add("ab-toolbar-card");

        headphoneBanner =
                Ui.row(
                        8,
                        Ui.label(
                                "⚠ Khuyên đeo tai nghe khi bật Mic trực tiếp (Loopback) để tránh"
                                        + " tiếng hú và vọng âm từ loa.",
                                "caption"));
        headphoneBanner.getStyleClass().add("ab-headphone-banner");
        headphoneBanner.visibleProperty().bind(micModeBtn.selectedProperty());
        headphoneBanner.managedProperty().bind(headphoneBanner.visibleProperty());

        errorBanner = Ui.row(8, errorLabel);
        errorBanner.getStyleClass().add("ab-error-banner");
        errorBanner.setVisible(false);
        errorBanner.setManaged(false);

        // 2. Top 3 status cards
        abSwitchBtn =
                Ui.button("● HARMOCHRONO: OFF", "ab-switch-btn", this::toggleHarmoChronoHot);
        abSwitchBtn.setId("ab-harmochrono-toggle");
        abSwitchBtn.setMaxWidth(Double.MAX_VALUE);

        switchCard.getStyleClass().addAll("ab-status-card", "ab-card-off");
        switchCard
                .getChildren()
                .addAll(
                        Ui.label("CÔNG TẮC LỌC ỒN AI (GẠT NÓNG)", "ab-card-eyebrow"),
                        abSwitchBtn,
                        Ui.label("Nhấn nút hoặc phím Space khi đang nghe", "ab-card-caption"));

        modeValueLabel.setId("ab-active-mode");
        modeCard.getStyleClass().add("ab-status-card");
        modeCard.getChildren()
                .addAll(
                        Ui.label("CHẾ ĐỘ ĐẦU RA HIỆN TẠI", "ab-card-eyebrow"),
                        modeValueLabel,
                        modeCaptionLabel);

        latencyValueLabel.setId("ab-live-latency");
        latencyCard.getStyleClass().add("ab-status-card");
        latencyCard
                .getChildren()
                .addAll(
                        Ui.label("ĐỘ TRỄ XỬ LÝ (EMA / 10 MS)", "ab-card-eyebrow"),
                        latencyValueLabel,
                        latencyCaptionLabel);

        GridPane statusGrid = new GridPane();
        statusGrid.setHgap(12);
        for (int i = 0; i < 3; i++) {
            ColumnConstraints col = new ColumnConstraints();
            col.setPercentWidth(100.0 / 3.0);
            col.setHgrow(Priority.ALWAYS);
            col.setMinWidth(0);
            statusGrid.getColumnConstraints().add(col);
        }
        statusGrid.add(switchCard, 0, 0);
        statusGrid.add(modeCard, 1, 0);
        statusGrid.add(latencyCard, 2, 0);

        // 3. Chart 1 — Live Spectrogram (0–8 kHz)
        Region specHolder =
                responsiveCanvasPane(spectrogramCanvas, 88, 136, Double.MAX_VALUE, this::drawSpectrogramCanvas);
        VBox spectrogramCard =
                Ui.column(
                        4,
                        Ui.row(
                                12,
                                Ui.label("LIVE SPECTROGRAM (0 – 8 kHz · STFT 2048)", "ab-chart-title"),
                                Ui.spacer(),
                                Ui.label(
                                        "Nền nhiễu sáng khi OFF · Chuyển tối sạch khi ON",
                                        "ab-chart-legend")),
                        specHolder);
        spectrogramCard.getStyleClass().add("ab-chart-card");
        spectrogramCard.setMinHeight(116);
        VBox.setVgrow(spectrogramCard, Priority.ALWAYS);
        VBox.setVgrow(specHolder, Priority.ALWAYS);

        // 4. Chart 2 — Symmetric Spectrum Analyzer (Left) + Live Waveform (Right)
        Region waveHolder =
                responsiveCanvasPane(
                        spectrumWaveCanvas,
                        76,
                        116,
                        Double.MAX_VALUE,
                        () -> drawSpectrumAndWaveformCanvas(tester.snapshot()));
        VBox analyzerCard =
                Ui.column(
                        4,
                        Ui.row(
                                12,
                                Ui.label(
                                        "SYMMETRIC SPECTRUM ANALYZER (0 – 8 kHz)",
                                        "ab-chart-title"),
                                Ui.spacer(),
                                Ui.label("LIVE WAVEFORM (20 ms)", "ab-chart-title")),
                        waveHolder);
        analyzerCard.getStyleClass().add("ab-chart-card");
        analyzerCard.setMinHeight(104);
        VBox.setVgrow(analyzerCard, Priority.ALWAYS);
        VBox.setVgrow(waveHolder, Priority.ALWAYS);

        // 5. Bottom real-time A/B history & progress bar (guaranteed visible, never clipped)
        Region historyHolder =
                responsiveCanvasPane(
                        historyCanvas, 22, 26, 30, () -> drawHistoryCanvas(tester.snapshot()));
        VBox historyCard =
                Ui.column(
                        4,
                        Ui.row(
                                12,
                                Ui.label("TIẾN ĐỘ & LỊCH SỬ SO SÁNH A/B", "ab-chart-title"),
                                Ui.spacer(),
                                timelineInfoLabel),
                        historyHolder);
        historyCard.getStyleClass().add("ab-chart-card");
        historyCard.setMinHeight(Region.USE_PREF_SIZE);

        Button closeBtn = Ui.button("Đóng", "ab-action-btn", stage::close);
        closeBtn.setId("ab-close-window");
        HBox header =
                Ui.row(
                        12,
                        Ui.column(
                                2,
                                Ui.label(
                                        "Kiểm tra lọc ồn AI (HarmoChrono A/B Test)",
                                        "ab-header-title"),
                                Ui.label(
                                        "Kiểm thử cục bộ 48 kHz mono · 10 ms/hop · Không gửi dữ"
                                                + " liệu lên máy chủ",
                                        "ab-header-subtitle")),
                        Ui.spacer(),
                        closeBtn);

        VBox root =
                Ui.column(
                        8,
                        header,
                        toolbarCard,
                        headphoneBanner,
                        errorBanner,
                        statusGrid,
                        spectrogramCard,
                        analyzerCard,
                        historyCard);
        root.setId("harmochrono-ab-test-root");
        root.getStyleClass().addAll("theme-dark", "ab-studio-root");

        Rectangle2D visual = resolveVisualScreenBounds(owner);
        double initW = Math.min(920, Math.max(760, visual.getWidth() - 64));
        double initH = Math.min(620, Math.max(520, visual.getHeight() - 72));
        Scene scene = new Scene(root, initW, initH);
        scene.setFill(COLOR_CANVAS_BG);
        scene.getStylesheets()
                .add(HarmoChronoAbTestWindow.class.getResource("/styles/app.css").toExternalForm());
        scene.addEventFilter(
                KeyEvent.KEY_PRESSED,
                event -> {
                    if (event.getCode() == KeyCode.SPACE
                            && !(scene.getFocusOwner() instanceof TextInputControl)) {
                        toggleHarmoChronoHot();
                        event.consume();
                    }
                });
        stage.setScene(scene);

        renderLoop =
                new AnimationTimer() {
                    @Override
                    public void handle(long now) {
                        renderFrame();
                    }
                };

        stage.setOnShown(
                e -> {
                    Rectangle2D bounds = resolveVisualScreenBounds(owner);
                    if (stage.getHeight() > bounds.getHeight() - 32) {
                        stage.setHeight(Math.max(520, bounds.getHeight() - 40));
                    }
                    if (stage.getWidth() > bounds.getWidth() - 32) {
                        stage.setWidth(Math.max(760, bounds.getWidth() - 40));
                    }
                    stage.setX(bounds.getMinX() + (bounds.getWidth() - stage.getWidth()) * 0.5);
                    stage.setY(bounds.getMinY() + (bounds.getHeight() - stage.getHeight()) * 0.5);
                    renderLoop.start();
                    if (!running) {
                        restartPlayback();
                    }
                    refreshStatusCards(tester.snapshot());
                    renderFrame();
                });
        stage.setOnHidden(e -> dispose());
    }

    public void show() {
        stage.show();
    }

    private static Rectangle2D resolveVisualScreenBounds(Window owner) {
        if (owner != null && owner.getWidth() > 0 && owner.getHeight() > 0) {
            var screens =
                    Screen.getScreensForRectangle(
                            owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight());
            if (!screens.isEmpty()) return screens.getFirst().getVisualBounds();
        }
        return Screen.getPrimary().getVisualBounds();
    }

    private static Region responsiveCanvasPane(
            Canvas canvas, double minH, double prefH, double maxH, Runnable onResize) {
        return new Region() {
            {
                canvas.setManaged(false);
                getChildren().add(canvas);
            }

            @Override
            protected double computeMinWidth(double height) {
                return 120.0;
            }

            @Override
            protected double computeMinHeight(double width) {
                return minH;
            }

            @Override
            protected double computePrefWidth(double height) {
                return 720.0;
            }

            @Override
            protected double computePrefHeight(double width) {
                return prefH;
            }

            @Override
            protected double computeMaxWidth(double height) {
                return Double.MAX_VALUE;
            }

            @Override
            protected double computeMaxHeight(double width) {
                return maxH;
            }

            @Override
            protected void layoutChildren() {
                double w = Math.max(1.0, getWidth());
                double h = Math.max(1.0, getHeight());
                if (Math.abs(canvas.getWidth() - w) > 0.5
                        || Math.abs(canvas.getHeight() - h) > 0.5) {
                    canvas.setWidth(w);
                    canvas.setHeight(h);
                    if (onResize != null) onResize.run();
                }
            }
        };
    }

    private void toggleHarmoChronoHot() {
        boolean next = !tester.isHarmoChronoEnabled();
        tester.setHarmoChronoEnabled(next);
        if (!running) {
            restartPlayback();
        }
        refreshStatusCards(tester.snapshot());
    }

    private void onSourceModeChanged() {
        showError("");
        restartPlayback();
    }

    private void selectPreset(SamplePreset preset) {
        showError("");
        presetCombo.setDisable(true);
        wavNameLabel.setText("Đang nạp mẫu: " + preset.displayName() + "…");
        tester.loadPresetAsync(preset)
                .whenComplete(
                        (frames, failure) ->
                                Platform.runLater(
                                        () -> {
                                            if (disposed) return;
                                            presetCombo.setDisable(false);
                                            if (failure != null) {
                                                wavNameLabel.setText(tester.loadedWavName());
                                                showError(
                                                        "Không tải được mẫu "
                                                                + preset.displayName()
                                                                + ". Kiểm tra kết nối mạng.");
                                                return;
                                            }
                                            double sec = frames * 0.010;
                                            wavNameLabel.setText(
                                                    String.format(
                                                            Locale.ROOT,
                                                            "Đang dùng: %s (%.1f s · 48 kHz)",
                                                            preset.displayName(),
                                                            sec));
                                            if (wavModeBtn.isSelected()) {
                                                restartPlayback();
                                            }
                                        }));
    }

    private void chooseWavFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Chọn file âm thanh WAV để kiểm thử A/B");
        chooser.getExtensionFilters()
                .add(new FileChooser.ExtensionFilter("WAV Audio (*.wav)", "*.wav"));
        File chosen = chooser.showOpenDialog(stage);
        if (chosen == null) return;
        try {
            int frames = tester.loadWavFile(chosen.toPath());
            double seconds = frames * 0.010;
            updatingPresetCombo = true;
            try {
                presetCombo.setValue(null);
            } finally {
                updatingPresetCombo = false;
            }
            wavNameLabel.setText(
                    String.format(Locale.ROOT, "%s (%.1f s · 48 kHz)", chosen.getName(), seconds));
            showError("");
            if (wavModeBtn.isSelected()) {
                restartPlayback();
            }
        } catch (IOException failure) {
            showError(
                    failure.getMessage() != null
                            ? failure.getMessage()
                            : "Không đọc được file WAV đã chọn.");
        }
    }

    private void toggleStartStop() {
        if (running) {
            playbackToken++;
            setRunningUi(false);
            tester.stop()
                    .whenComplete(
                            (v, err) ->
                                    Platform.runLater(
                                            () -> {
                                                if (!disposed) refreshStatusCards(tester.snapshot());
                                            }));
            return;
        }
        restartPlayback();
    }

    private void restartPlayback() {
        showError("");
        final long token = ++playbackToken;
        if (wavModeBtn.isSelected()) {
            setRunningUi(true);
            tester.startWavPlayback(speakerSupplier.get())
                    .whenComplete(
                            (v, failure) ->
                                    Platform.runLater(
                                            () -> {
                                                if (disposed || token != playbackToken) return;
                                                if (failure != null) {
                                                    setRunningUi(false);
                                                    showError(
                                                            "Không mở được thiết bị loa để phát"
                                                                    + " file thử.");
                                                }
                                            }));
            return;
        }

        // Mic loopback mode: verify or request microphone consent first
        if (audioController != null && audioController.requestedProperty().get()) {
            tester.stop();
            setRunningUi(false);
            showError(
                    "Micro đang bật trong phòng họp. Vui lòng tắt mic phòng họp hoặc chuyển sang"
                            + " chế độ File mẫu (.wav).");
            return;
        }
        if (audioController == null) {
            startMicLoopbackNow(token);
            return;
        }
        audioController
                .choice()
                .whenComplete(
                        (choice, failure) ->
                                Platform.runLater(
                                        () -> {
                                            if (disposed || token != playbackToken) return;
                                            if (failure != null) {
                                                setRunningUi(false);
                                                showError("Không đọc được quyền sử dụng microphone.");
                                                return;
                                            }
                                            if (choice.access()
                                                    == MicrophoneConsentStore.Access.ALLOWED) {
                                                startMicLoopbackNow(token);
                                            } else {
                                                tester.stop();
                                                setRunningUi(false);
                                                promptMicPermissionAndStart(token);
                                            }
                                        }));
    }

    private void promptMicPermissionAndStart(long token) {
        ButtonType allow = new ButtonType("Cho phép", ButtonBar.ButtonData.YES);
        ButtonType deny = new ButtonType("Không cho phép", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert dialog =
                new Alert(
                        Alert.AlertType.CONFIRMATION,
                        "Microphone chỉ được thu và phát lặp cục bộ trên máy này để kiểm thử lọc"
                                + " ồn.",
                        allow,
                        deny);
        dialog.initOwner(stage);
        dialog.setTitle("Quyền sử dụng microphone");
        dialog.setHeaderText("Cho phép kiểm thử microphone trực tiếp?");
        Ui.style(dialog);
        dialog.setOnHidden(
                e -> {
                    if (disposed || token != playbackToken) return;
                    boolean accepted = dialog.getResult() == allow;
                    audioController
                            .access(accepted)
                            .whenComplete(
                                    (v, err) ->
                                            Platform.runLater(
                                                    () -> {
                                                        if (disposed || token != playbackToken)
                                                            return;
                                                        if (err != null) {
                                                            showError(
                                                                    "Chưa lưu được quyền"
                                                                            + " microphone.");
                                                        } else if (accepted) {
                                                            startMicLoopbackNow(token);
                                                        } else {
                                                            showError(
                                                                    "Cần cấp quyền microphone để"
                                                                        + " dùng chế độ Loopback.");
                                                        }
                                                    }));
                });
        dialog.show();
    }

    private void startMicLoopbackNow(long token) {
        setRunningUi(true);
        tester.startMicLoopback(microphoneSupplier.get(), speakerSupplier.get())
                .whenComplete(
                        (v, failure) ->
                                Platform.runLater(
                                        () -> {
                                            if (disposed || token != playbackToken) return;
                                            if (failure != null) {
                                                setRunningUi(false);
                                                showError(
                                                        "Không mở được microphone hoặc loa. Kiểm"
                                                                + " tra thiết bị âm thanh và quyền"
                                                                + " Windows.");
                                            }
                                        }));
    }

    private void setRunningUi(boolean active) {
        this.running = active;
        playStopBtn.setText(active ? "■ Dừng phát" : "▶ Phát kiểm tra");
        playStopBtn.getStyleClass().removeAll("ab-play-btn", "ab-stop-btn");
        playStopBtn.getStyleClass().add(active ? "ab-stop-btn" : "ab-play-btn");
    }

    private void showError(String message) {
        String text = message == null ? "" : message.trim();
        errorLabel.setText(text);
        boolean show = !text.isEmpty();
        errorBanner.setVisible(show);
        errorBanner.setManaged(show);
    }

    private void renderFrame() {
        if (disposed) return;
        Snapshot snap = tester.snapshot();
        List<SpectrogramColumn> newCols = tester.drainColumnsSince(lastRenderedSeq);
        if (!newCols.isEmpty()) {
            appendSpectrogramAndHistory(newCols);
            lastRenderedSeq = newCols.getLast().sequence();
        }
        refreshStatusCards(snap);
        drawSpectrogramCanvas();
        drawSpectrumAndWaveformCanvas(snap);
        drawHistoryCanvas(snap);
    }

    private void refreshStatusCards(Snapshot snap) {
        boolean wantOn = tester.isHarmoChronoEnabled();
        boolean effectiveOn = snap.running() ? snap.harmoChronoEffective() : wantOn;

        abSwitchBtn.setText(wantOn ? "● HARMOCHRONO: ON" : "● HARMOCHRONO: OFF");
        abSwitchBtn.getStyleClass().removeAll("ab-switch-on", "ab-switch-off");
        abSwitchBtn.getStyleClass().add(wantOn ? "ab-switch-on" : "ab-switch-off");

        switchCard.getStyleClass().removeAll("ab-card-on", "ab-card-off");
        switchCard.getStyleClass().add(wantOn ? "ab-card-on" : "ab-card-off");

        ActiveMode mode =
                (snap.running() && snap.fallbackActive())
                        ? snap.activeMode()
                        : (wantOn
                                ? ActiveMode.ISOLATED_VOICE
                                : (tester.getOffBaseline() == OffBaseline.WEBRTC_DEFAULT
                                        ? ActiveMode.WEBRTC_DEFAULT
                                        : ActiveMode.BYPASS_RAW));
        modeValueLabel.setText(mode.label());
        modeValueLabel
                .getStyleClass()
                .removeAll("ab-value-on", "ab-value-off", "ab-value-warn");
        if (snap.fallbackActive()) {
            modeValueLabel.getStyleClass().add("ab-value-warn");
            modeCaptionLabel.setText("Tự động chuyển về WebRTC để bảo toàn tiếng nói");
        } else if (mode == ActiveMode.ISOLATED_VOICE) {
            modeValueLabel.getStyleClass().add("ab-value-on");
            modeCaptionLabel.setText("HarmoChrono Base 48 kHz INT8 · Khử tạp âm sâu");
        } else if (mode == ActiveMode.WEBRTC_DEFAULT) {
            modeValueLabel.getStyleClass().add("ab-value-off");
            modeCaptionLabel.setText("Bộ lọc ồn chuẩn WebRTC AudioProcessing");
        } else {
            modeValueLabel.getStyleClass().add("ab-value-off");
            modeCaptionLabel.setText("Tín hiệu gốc 48 kHz chưa qua xử lý");
        }

        latencyCard.getStyleClass().removeAll("ab-card-on", "ab-card-off", "ab-card-warn");
        latencyValueLabel
                .getStyleClass()
                .removeAll("ab-value-on", "ab-value-off", "ab-value-warn");

        if (snap.fallbackActive() && wantOn) {
            latencyCard.getStyleClass().add("ab-card-warn");
            latencyValueLabel.getStyleClass().add("ab-value-warn");
            latencyValueLabel.setText("FALLBACK WEBRTC");
            latencyCaptionLabel.setText(
                    snap.fallbackReason().isEmpty()
                            ? "Quá tải CPU · Đã chuyển sang lọc chuẩn"
                            : snap.fallbackReason());
        } else if (snap.modelLoading() && wantOn) {
            latencyValueLabel.getStyleClass().add("ab-value-on");
            latencyValueLabel.setText("Đang nạp ONNX…");
            latencyCaptionLabel.setText("Âm thanh vẫn phát liên tục không gián đoạn");
        } else if (effectiveOn && snap.running()) {
            latencyCard.getStyleClass().add("ab-card-on");
            latencyValueLabel.getStyleClass().add(
                    snap.latencyEmaMs() <= 9.5 ? "ab-value-on" : "ab-value-warn");
            latencyValueLabel.setText(
                    String.format(Locale.ROOT, "%.2f ms / 10 ms", snap.latencyEmaMs()));
            latencyCaptionLabel.setText("EMA mỗi frame 10 ms · Real-time CPU ONNX");
        } else {
            latencyValueLabel.setText("0.00 ms (OFF)");
            latencyCaptionLabel.setText("Suy luận ONNX đang tắt (0% tải AI)");
        }

        if (snap.running() && snap.sourceMode() == SourceMode.WAV_FILE && snap.totalFrames() > 0) {
            double curSec = snap.currentFrame() * 0.010;
            double totSec = snap.totalFrames() * 0.010;
            timelineInfoLabel.setText(
                    String.format(
                            Locale.ROOT,
                            "Vòng lặp WAV: %02d:%04.1f / %02d:%04.1f  ·  Đỏ: OFF  |  Xanh ngọc:"
                                    + " HarmoChrono ON",
                            (int) (curSec / 60),
                            curSec % 60.0,
                            (int) (totSec / 60),
                            totSec % 60.0));
        } else {
            timelineInfoLabel.setText("Đỏ: HARMOCHRONO OFF  ·  Xanh ngọc (#22d3ee): HARMOCHRONO ON");
        }
    }

    private void appendSpectrogramAndHistory(List<SpectrogramColumn> columns) {
        int shift = Math.min(SPEC_TEX_W, columns.size());
        if (shift <= 0) return;

        // 1. Scroll spectrogram ARGB pixel buffer left by `shift` pixels
        if (shift < SPEC_TEX_W) {
            int keep = SPEC_TEX_W - shift;
            for (int y = 0; y < SPEC_TEX_H; y++) {
                int rowStart = y * SPEC_TEX_W;
                System.arraycopy(
                        spectrogramPixels, rowStart + shift, spectrogramPixels, rowStart, keep);
            }
        }

        int startIdx = columns.size() - shift;
        int binsCount = HarmoChronoAbTester.BINS_0_TO_8K;
        for (int c = 0; c < shift; c++) {
            SpectrogramColumn col = columns.get(startIdx + c);
            int x = SPEC_TEX_W - shift + c;
            float[] bins = col.bins0To8k();
            boolean isOn = col.harmoChronoEffective();
            boolean toggledEdge = hasPrevColumn && (prevColumnOn != isOn);
            prevColumnOn = isOn;
            hasPrevColumn = true;

            int stripColor = isOn ? 0xFF22D3EE : 0xFFEF4444;
            // Top 4 rows: Red/Cyan live A/B indicator ribbon along the scrolling spectrogram
            for (int y = 0; y < 4; y++) {
                spectrogramPixels[y * SPEC_TEX_W + x] = stripColor;
            }
            for (int y = 4; y < SPEC_TEX_H; y++) {
                if (toggledEdge && (y % 6 < 3)) {
                    spectrogramPixels[y * SPEC_TEX_W + x] = stripColor;
                    continue;
                }
                // Map y=4 (8 kHz top) .. y=SPEC_TEX_H-1 (0 Hz bottom)
                double normFreq = 1.0 - ((y - 4) / (double) (SPEC_TEX_H - 5));
                double exactBin = normFreq * (binsCount - 1);
                int b0 = Math.max(0, Math.min(binsCount - 1, (int) exactBin));
                int b1 = Math.min(binsCount - 1, b0 + 1);
                float frac = (float) (exactBin - b0);
                float mag = bins[b0] * (1.0f - frac) + bins[b1] * frac;
                float shaped = mag <= 0.0f ? 0.0f : (float) Math.pow(mag, 0.80);
                int lutIdx = Math.max(0, Math.min(255, Math.round(shaped * 255.0f)));
                spectrogramPixels[y * SPEC_TEX_W + x] = HEATMAP_LUT[lutIdx];
            }

            // 2. Scroll real-time A/B history strip (every column = 10 ms; downsample 3:1 = 30 ms/slice -> 12 s history)
            if (col.sequence() % 3 == 0) {
                System.arraycopy(historyModes, 1, historyModes, 0, HISTORY_SLICES - 1);
                System.arraycopy(historyEnergy, 1, historyEnergy, 0, HISTORY_SLICES - 1);
                historyModes[HISTORY_SLICES - 1] = (byte) (isOn ? 2 : 1);
                float sum = 0.0f;
                for (int k = 2; k < Math.min(180, bins.length); k++) sum += bins[k];
                historyEnergy[HISTORY_SLICES - 1] = Math.min(1.0f, (sum / 178.0f) * 1.6f);
            }
        }
        pushSpectrogramPixels();
    }

    private void pushSpectrogramPixels() {
        spectrogramImage
                .getPixelWriter()
                .setPixels(
                        0,
                        0,
                        SPEC_TEX_W,
                        SPEC_TEX_H,
                        PixelFormat.getIntArgbPreInstance(),
                        spectrogramPixels,
                        0,
                        SPEC_TEX_W);
    }

    private void drawSpectrogramCanvas() {
        double w = spectrogramCanvas.getWidth();
        double h = spectrogramCanvas.getHeight();
        if (w <= 2 || h <= 2) return;
        GraphicsContext gc = spectrogramCanvas.getGraphicsContext2D();
        gc.setFill(COLOR_CANVAS_BG);
        gc.fillRect(0, 0, w, h);

        double axisW = 44.0;
        double plotX = axisW;
        double plotW = Math.max(10.0, w - axisW - 4.0);
        double plotH = Math.max(10.0, h - 4.0);
        double plotY = 2.0;

        gc.drawImage(spectrogramImage, 0, 0, SPEC_TEX_W, SPEC_TEX_H, plotX, plotY, plotW, plotH);

        // Frequency grid & labels (0, 2, 4, 6, 8 kHz)
        gc.setFont(Font.font("Consolas", 10.5));
        gc.setTextAlign(TextAlignment.RIGHT);
        gc.setTextBaseline(VPos.CENTER);
        int[] khzMarks = {0, 2, 4, 6, 8};
        for (int khz : khzMarks) {
            double ratio = khz / 8.0;
            double y = plotY + 4.0 + (1.0 - ratio) * (plotH - 6.0);
            gc.setStroke(COLOR_GRID);
            gc.setLineWidth(1.0);
            gc.strokeLine(plotX, y, plotX + plotW, y);
            gc.setFill(COLOR_AXIS_TEXT);
            gc.fillText(khz + " kHz", axisW - 6.0, y);
        }
    }

    private void drawSpectrumAndWaveformCanvas(Snapshot snap) {
        double w = spectrumWaveCanvas.getWidth();
        double h = spectrumWaveCanvas.getHeight();
        if (w <= 2 || h <= 2) return;
        GraphicsContext gc = spectrumWaveCanvas.getGraphicsContext2D();
        gc.setFill(COLOR_CANVAS_BG);
        gc.fillRect(0, 0, w, h);

        boolean isOn =
                snap.running()
                        ? snap.harmoChronoEffective()
                        : tester.isHarmoChronoEnabled();
        Color primary = isOn ? COLOR_CYAN : COLOR_RED;
        Color highlight = isOn ? COLOR_CYAN_BRIGHT : COLOR_RED_BRIGHT;
        Color glow = isOn ? COLOR_CYAN_GLOW : COLOR_RED_GLOW;

        double gap = 16.0;
        double halfW = Math.max(20.0, (w - gap) * 0.5);
        double midY = h * 0.5;

        // Divider between Symmetric Spectrum (left) and Live Waveform (right)
        gc.setStroke(COLOR_PANEL_DIVIDER);
        gc.setLineWidth(1.0);
        gc.strokeLine(halfW + gap * 0.5, 6, halfW + gap * 0.5, h - 6);

        // Center zero-lines
        gc.setStroke(COLOR_GRID);
        gc.strokeLine(8, midY, halfW - 4, midY);
        gc.strokeLine(halfW + gap + 4, midY, w - 8, midY);

        // --- LEFT: Symmetric Spectrum Analyzer (48 bars mirrored around midY) ---
        float[] targetBars = snap.spectrumBars();
        int nBars = HarmoChronoAbTester.SPECTRUM_BARS;
        double usableLeftW = halfW - 16.0;
        double step = usableLeftW / nBars;
        double barW = Math.max(2.0, step * 0.66);
        double maxHalfBar = Math.max(8.0, midY - 10.0);

        for (int i = 0; i < nBars; i++) {
            float target = (snap.running() && i < targetBars.length) ? targetBars[i] : 0.0f;
            float prev = smoothedBars[i];
            float alpha = target > prev ? 0.55f : 0.16f;
            float val = prev + alpha * (target - prev);
            smoothedBars[i] = val;
            if (val >= peakHoldBars[i]) {
                peakHoldBars[i] = val;
            } else {
                peakHoldBars[i] = Math.max(0.0f, peakHoldBars[i] - 0.012f);
            }

            double bh = Math.max(1.5, val * maxHalfBar);
            double x = 8.0 + i * step + (step - barW) * 0.5;

            gc.setFill(glow);
            gc.fillRoundRect(x - 1, midY - bh - 2, barW + 2, bh * 2 + 4, 4, 4);

            gc.setFill(primary);
            gc.fillRoundRect(x, midY - bh, barW, bh * 2, 3, 3);

            if (bh > 4.0) {
                gc.setFill(highlight);
                gc.fillRect(x, midY - 1.0, barW, 2.0);
            }

            double peakYOffset = peakHoldBars[i] * maxHalfBar;
            if (peakYOffset > 3.0) {
                gc.setFill(highlight);
                gc.fillRect(x, midY - peakYOffset - 2.0, barW, 1.5);
                gc.fillRect(x, midY + peakYOffset + 0.5, barW, 1.5);
            }
        }

        // --- RIGHT: Live Oscilloscope Waveform ---
        double waveX0 = halfW + gap + 6.0;
        double waveW = Math.max(10.0, w - waveX0 - 8.0);
        float[] wave = snap.waveform();
        int nSamples = wave.length;
        int stride = Math.max(1, nSamples / 240);

        gc.setStroke(glow);
        gc.setLineWidth(4.0);
        strokeWaveformPath(gc, wave, nSamples, stride, waveX0, waveW, midY, maxHalfBar, snap.running());

        gc.setStroke(primary);
        gc.setLineWidth(1.8);
        strokeWaveformPath(gc, wave, nSamples, stride, waveX0, waveW, midY, maxHalfBar, snap.running());
    }

    private static void strokeWaveformPath(
            GraphicsContext gc,
            float[] wave,
            int nSamples,
            int stride,
            double x0,
            double width,
            double midY,
            double ampScale,
            boolean running) {
        gc.beginPath();
        int count = 0;
        int totalPts = Math.max(2, (nSamples + stride - 1) / stride);
        for (int i = 0; i < nSamples; i += stride) {
            double x = x0 + (count / (double) (totalPts - 1)) * width;
            double s = running ? Math.tanh(wave[i] * 2.4) : 0.0;
            double y = midY - s * ampScale * 0.92;
            if (count == 0) gc.moveTo(x, y);
            else gc.lineTo(x, y);
            count++;
        }
        gc.stroke();
    }

    private void drawHistoryCanvas(Snapshot snap) {
        double w = historyCanvas.getWidth();
        double h = historyCanvas.getHeight();
        if (w <= 2 || h <= 2) return;
        GraphicsContext gc = historyCanvas.getGraphicsContext2D();
        gc.setFill(COLOR_CANVAS_BG);
        gc.fillRect(0, 0, w, h);

        double pad = 4.0;
        double innerW = Math.max(10.0, w - pad * 2);
        double innerH = Math.max(8.0, h - pad * 2);
        double sliceW = innerW / HISTORY_SLICES;

        for (int i = 0; i < HISTORY_SLICES; i++) {
            byte state = historyModes[i];
            double x = pad + i * sliceW;
            if (state == 0) {
                gc.setFill(COLOR_HISTORY_IDLE);
                gc.fillRect(x, pad + innerH * 0.35, Math.max(1.0, sliceW - 0.5), innerH * 0.30);
            } else {
                gc.setFill(state == 2 ? COLOR_CYAN : COLOR_RED);
                double energy = 0.30 + 0.70 * historyEnergy[i];
                double barH = Math.max(4.0, innerH * energy);
                gc.fillRect(
                        x,
                        pad + (innerH - barH) * 0.5,
                        Math.max(1.0, sliceW + 0.25),
                        barH);
            }
        }

        // Overlay WAV file loop progress indicator line at bottom when in WAV mode
        if (snap.sourceMode() == SourceMode.WAV_FILE && snap.totalFrames() > 0) {
            double progX = pad + Math.max(0.0, Math.min(1.0, snap.progress())) * innerW;
            gc.setFill(Color.WHITE);
            gc.fillRect(progX - 1.0, 1.0, 2.0, h - 2.0);
        }
    }

    private static int[] buildSpectrogramLut() {
        // High-contrast calibrated 256-step acoustic dB heatmap:
        // 0 (-88 dB): pitch-dark #070B14 -> deep violet #2A1659 -> vivid magenta noise floor #A21CAF
        // -> fiery coral #F97316 -> bright gold/white #FEF08A harmonic peaks
        int[][] stops = {
            {0, 0x07, 0x0B, 0x14},
            {28, 0x11, 0x16, 0x33},
            {76, 0x3B, 0x1B, 0x78},
            {132, 0xA2, 0x1C, 0xAF},
            {192, 0xF9, 0x73, 0x16},
            {235, 0xFA, 0xCC, 0x15},
            {255, 0xFF, 0xFF, 0xF0}
        };
        int[] lut = new int[256];
        for (int i = 0; i < 256; i++) {
            int s = 0;
            while (s + 1 < stops.length - 1 && i > stops[s + 1][0]) s++;
            int[] a = stops[s];
            int[] b = stops[s + 1];
            double t = (i - a[0]) / (double) Math.max(1, b[0] - a[0]);
            int r = (int) Math.round(a[1] + t * (b[1] - a[1]));
            int g = (int) Math.round(a[2] + t * (b[2] - a[2]));
            int bl = (int) Math.round(a[3] + t * (b[3] - a[3]));
            lut[i] = (0xFF << 24) | (r << 16) | (g << 8) | bl;
        }
        return lut;
    }

    public void dispose() {
        if (disposed) return;
        disposed = true;
        presetCombo.hide();
        renderLoop.stop();
        tester.close();
        if (activeWindow == this) {
            activeWindow = null;
        }
    }
}
