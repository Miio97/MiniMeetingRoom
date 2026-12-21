package client.UI.components;

import client.UI.dialogs.HarmoChronoAbTestWindow;
import client.media.*;

import dev.onvoid.webrtc.media.audio.AudioDevice;

import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Window;

import java.util.concurrent.*;
import java.util.function.Function;

/** Permission is requested only by an explicit toggle, never by opening a view. */
public final class AudioControls extends VBox {
    private final AudioCallController audio;
    private final Function<Window, CompletableFuture<Boolean>> prompt;
    private final Button toggle;
    private final CheckBox aiDenoise = new CheckBox("Lọc ồn AI (HarmoChrono)");
    private final Button abTestBtn;
    private final HBox aiDenoiseRow;
    private final Label level = Ui.label("Mức mic: Chưa có dữ liệu", "caption");
    private VBox inputField, outputField;
    private ComboBox<AudioDevice> inputChoices, outputChoices;
    private AudioDeviceTester speakerTester;
    private boolean refreshingDevices, popoverLayout, syncingAiDenoise;
    private final Label error = Ui.label("", "error-text");
    private final ChangeListener<String> statusChanged =
            (o, b, a) -> error.setText(a == null ? "" : a);
    private final ChangeListener<Boolean> changed = (observable, before, after) -> update();
    private final ChangeListener<Boolean> aiChanged =
            (observable, before, after) -> syncAiDenoise(Boolean.TRUE.equals(after));
    private final CompletableFuture<MicrophoneConsentStore.Choice> initialChoice;
    private MicrophoneConsentStore.Access access = MicrophoneConsentStore.Access.ASK;
    private boolean disposed, loaded, prompting;
    private Alert permissionDialog;
    private CompletableFuture<Void> operation;
    private record DeviceChoices(MicrophoneConsentStore.Choice preference, java.util.List<AudioDevice> devices) {}

    public AudioControls(AudioCallController audio) {
        this(audio, null, true);
    }

    public AudioControls(
            AudioCallController audio,
            Function<Window, CompletableFuture<Boolean>> prompt,
            boolean devices) {
        super(8);
        this.audio = audio;
        this.prompt = prompt == null ? this::ask : prompt;
        toggle = Ui.button("Bật mic", "primary", this::toggle);
        toggle.setId("audio-microphone-toggle");
        aiDenoise.setId("audio-ai-denoise");
        aiDenoise.setAccessibleText("Lọc ồn AI (HarmoChrono)");
        aiDenoise.setOnAction(event -> toggleAiDenoise());
        abTestBtn = Ui.button("Thử A/B…", "small-button", this::openAbTest);
        abTestBtn.setId("audio-open-ab-test");
        abTestBtn.setMinWidth(Region.USE_PREF_SIZE);
        aiDenoiseRow = Ui.row(8, aiDenoise, Ui.spacer(), abTestBtn);
        syncAiDenoise(audio.aiNoiseSuppressionProperty().get());
        error.setWrapText(true);
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());
        getChildren().addAll(toggle, level, error);
        audio.requestedProperty().addListener(changed);
        audio.pendingProperty().addListener(changed);
        audio.aiNoiseSuppressionProperty().addListener(aiChanged);
        audio.statusProperty().addListener(statusChanged);
        update();
        initialChoice = audio.choice();
        initialChoice.whenComplete(
                (choice, failure) ->
                        Platform.runLater(
                                () -> {
                                    if (disposed) return;
                                    loaded = true;
                                    if (failure == null) {
                                        access = choice.access();
                                        syncAiDenoise(choice.aiNoiseSuppression());
                                    } else error.setText(CameraErrors.audioMessage(failure));
                                    update();
                                }));
        if (devices) {
            addDevices(true);
            getChildren().add(aiDenoiseRow);
            addDevices(false);
        }
    }

    private void addDevices(boolean input) {
        ComboBox<AudioDevice> choices = new ComboBox<>();
        if (input) inputChoices = choices; else outputChoices = choices;
        choices.setAccessibleText(input ? "Chọn microphone" : "Chọn loa");
        choices.setPrefWidth(320);
        choices.setId(input ? "audio-input-device" : "audio-output-device");
        DeviceChoiceStyle.apply(choices, AudioDevice::getName);
        choices.setPlaceholder(Ui.label(input ? "Không có microphone" : "Không có loa", "caption"));
        choices.setPromptText(input ? "Microphone mặc định Windows" : "Loa mặc định Windows");
        choices.setConverter(
                new javafx.util.StringConverter<>() {
                    public String toString(AudioDevice device) {
                        return device == null ? "" : device.getName();
                    }

                    public AudioDevice fromString(String value) {
                        return null;
                    }
                });
        choices.setOnShowing(event -> refreshDevices(input));
        if (input)
            choices.disableProperty().bind(audio.requestedProperty().or(audio.pendingProperty()));
        choices.setOnAction(
                event -> {
                    if (refreshingDevices || choices.getValue() == null) return;
                    error.setText("");
                    (input
                                    ? audio.selectMicrophone(choices.getValue())
                                    : audio.selectSpeaker(choices.getValue()))
                            .whenComplete(
                                    (value, failure) ->
                                            Platform.runLater(
                                                    () -> {
                                                        if (!disposed && failure != null)
                                                            error.setText(
                                                                    "Tắt mic trước khi đổi"
                                                                            + " microphone.");
                                                    }));
                });
        var field = Ui.field(input ? "Microphone" : "Loa", choices);
        field.setMinWidth(0);
        if (input) inputField = field; else outputField = field;
        getChildren().add(field);
    }

    private void refreshDevices(boolean input) {
        var choices = input ? inputChoices : outputChoices;
        audio.choice().thenCombine(input ? audio.microphones() : audio.speakers(),
                DeviceChoices::new)
                .whenComplete((result, failure) -> Platform.runLater(() -> {
                    if (disposed) return;
                    if (failure != null) {
                        error.setText("Không đọc được danh sách thiết bị âm thanh.");
                        return;
                    }
                    var choice = result.preference();
                    var devices = result.devices();
                    String preferred = input ? choice.preferredDevice() : choice.preferredSpeaker();
                    refreshingDevices = true;
                    try {
                        choices.getItems().setAll(devices);
                        choices.setValue(devices.stream().filter(d -> d.getDescriptor().equals(preferred)).findFirst().orElse(null));
                        choices.setPromptText(devices.isEmpty() ? (input ? "Không có microphone" : "Không có loa")
                                : input ? "Microphone mặc định Windows" : "Loa mặc định Windows");
                    } finally { refreshingDevices = false; }
                }));
    }

    /** Compact selectors for the footer popover; opening never starts capture. */
    public void usePopoverLayout(Runnable settings) {
        popoverLayout = true;
        getChildren().clear();
        setSpacing(12);
        var micStatus = Ui.label("", "caption");
        micStatus.setId("meeting-microphone-state");
        micStatus.textProperty().bind(javafx.beans.binding.Bindings.when(audio.pendingProperty())
                .then("Đang chuyển trạng thái micro…").otherwise(javafx.beans.binding.Bindings.when(audio.requestedProperty())
                        .then("Micro đang bật · Tắt mic để đổi thiết bị").otherwise("Micro đang tắt")));
        var test = Ui.button("Kiểm tra loa", "device-menu-link", () -> {});
        test.setId("meeting-test-speaker");
        test.setOnAction(e -> {
            if (speakerTester == null) speakerTester = new AudioDeviceTester();
            test.setDisable(true); test.setText("Đang phát thử…"); error.setText("");
            speakerTester.playSpeakerTest(outputChoices.getValue()).whenComplete((v, failure) -> Platform.runLater(() -> {
                if (disposed) return;
                test.setDisable(false); test.setText("Kiểm tra loa");
                if (failure != null) error.setText("Không phát được âm thanh thử. Vui lòng kiểm tra loa đã chọn.");
            }));
        });
        var advanced = Ui.button("Cài đặt âm thanh", "device-menu-link", settings);
        advanced.setId("meeting-audio-settings");
        aiDenoise.setText("Lọc ồn AI (HarmoChrono)");
        abTestBtn.setText("Thử A/B…");
        abTestBtn.getStyleClass().setAll("button", "device-menu-link");
        aiDenoiseRow.getChildren().setAll(aiDenoise, Ui.spacer(), abTestBtn);
        getChildren().addAll(popoverField(inputField, "MICROPHONE", "mic"), aiDenoiseRow, micStatus,
                new Separator(), popoverField(outputField, "LOA", "volume"), Ui.row(8, test, Ui.spacer(), advanced), error);
        getProperties().put("popover-status", micStatus);
        refreshDevices(true); refreshDevices(false);
    }

    private VBox popoverField(VBox field, String title, String icon) {
        var control = field.getChildren().removeLast();
        HBox.setHgrow(control, Priority.ALWAYS);
        return Ui.column(6, Ui.label(title, "device-menu-heading"), Ui.row(8, IconButton.icon(icon), control));
    }

    /** Reuses the live device fields and toggle in the in-meeting settings layout. */
    public void useMeetingLayout() {
        getChildren().clear();
        setSpacing(12);
        getStyleClass().add("meeting-audio-settings");
        var title = Ui.column(4, Ui.label("Âm thanh", "settings-section-title"), level);
        var header = Ui.row(12, title, Ui.spacer(), toggle);
        var devices = new GridPane();
        devices.setHgap(12);
        for (int i = 0; i < 2; i++) {
            var column = new ColumnConstraints(); column.setPercentWidth(50);
            column.setMinWidth(0); column.setHgrow(Priority.ALWAYS);
            devices.getColumnConstraints().add(column);
        }
        if (inputField != null) devices.add(inputField, 0, 0);
        if (outputField != null) devices.add(outputField, 1, 0);
        aiDenoise.setText("");
        abTestBtn.setText("Kiểm tra A/B…");
        abTestBtn.getStyleClass().setAll("button", "secondary", "small-button");
        var aiDesc =
                Ui.column(
                        4,
                        Ui.label("Lọc ồn AI (HarmoChrono)", "settings-option-title"),
                        Ui.label(
                                "Khử tạp âm nền thời gian thực trên máy; tự chuyển về lọc chuẩn"
                                        + " khi CPU quá tải",
                                "settings-subtitle"));
        aiDesc.setMinWidth(0);
        HBox.setHgrow(aiDesc, Priority.ALWAYS);
        var aiRow = Ui.row(12, aiDesc, abTestBtn, aiDenoise);
        aiRow.getStyleClass().add("settings-room-options");
        getChildren().addAll(header, devices, aiRow, error);
    }

    private CompletableFuture<Boolean> ask(Window owner) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        ButtonType allow = new ButtonType("Cho phép", ButtonBar.ButtonData.YES),
                deny = new ButtonType("Không cho phép", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert dialog = new Alert(Alert.AlertType.CONFIRMATION, "", allow, deny);
        permissionDialog = dialog;
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle("Quyền sử dụng microphone");
        dialog.setHeaderText("Cho phép MiniMeetingRoom sử dụng microphone?");
        dialog.setContentText(
                "Lựa chọn được ghi nhớ trên máy. Windows vẫn kiểm soát quyền Microphone dành cho"
                        + " desktop apps.");
        Ui.style(dialog);
        dialog.setOnHidden(
                event -> {
                    permissionDialog = null;
                    result.complete(dialog.getResult() == allow);
                });
        dialog.show();
        return result;
    }

    public void toggle() {
        if (disposed || prompting) return;
        if (!loaded) {
            initialChoice.whenComplete(
                    (choice, failure) ->
                            Platform.runLater(
                                    () -> {
                                        if (!disposed
                                                && loaded
                                                && !prompting
                                                && (operation == null || operation.isDone())
                                                && !audio.pendingProperty().get()) toggle();
                                    }));
            return;
        }
        if (audio.requestedProperty().get() || access == MicrophoneConsentStore.Access.ALLOWED) {
            apply();
            return;
        }
        prompting = true;
        update();
        prompt.apply(getScene() == null ? null : getScene().getWindow())
                .whenComplete(
                        (allowed, failure) ->
                                Platform.runLater(
                                        () -> {
                                            if (disposed) return;
                                            if (failure != null) {
                                                prompting = false;
                                                update();
                                                return;
                                            }
                                            boolean accepted = Boolean.TRUE.equals(allowed);
                                            audio.access(accepted)
                                                    .whenComplete(
                                                            (value, saveFailure) ->
                                                                    Platform.runLater(
                                                                            () -> {
                                                                                if (disposed)
                                                                                    return;
                                                                                prompting = false;
                                                                                update();
                                                                                if (saveFailure
                                                                                        != null) {
                                                                                    error.setText(
                                                                                            "Chưa lưu"
                                                                                                + " được"
                                                                                                + " quyền"
                                                                                                + " microphone.");
                                                                                    return;
                                                                                }
                                                                                access =
                                                                                        accepted
                                                                                                ? MicrophoneConsentStore
                                                                                                        .Access
                                                                                                        .ALLOWED
                                                                                                : MicrophoneConsentStore
                                                                                                        .Access
                                                                                                        .DENIED;
                                                                                if (accepted)
                                                                                    apply();
                                                                                else
                                                                                    error.setText(
                                                                                            "Microphone"
                                                                                                + " đang"
                                                                                                + " tắt."
                                                                                                + " Nhấn"
                                                                                                + " Bật mic"
                                                                                                + " để thử"
                                                                                                + " lại.");
                                                                            }));
                                        }));
    }

    private void apply() {
        CompletableFuture<Void> next = audio.toggle();
        if (operation == next) return;
        operation = next;
        error.setText("");
        update();
        next.whenComplete(
                (value, failure) ->
                        Platform.runLater(
                                () -> {
                                    if (!disposed && operation == next) {
                                        error.setText(
                                                failure == null
                                                        ? ""
                                                        : CameraErrors.audioMessage(failure));
                                        update();
                                    }
                                }));
    }

    /** Move only the existing button; permission/device ownership stays with this component. */
    public Button separatePreviewToggle() {
        getChildren().remove(toggle);
        // Fields first, then the honest unavailable-level message and any error.
        getChildren().remove(level);
        getChildren().remove(error);
        int insertAt = getChildren().contains(aiDenoiseRow)
                ? getChildren().indexOf(aiDenoiseRow) + 1
                : (inputField != null ? getChildren().indexOf(inputField) + 1 : 0);
        getChildren().add(Math.max(0, Math.min(insertAt, getChildren().size())), level);
        getChildren().add(error);
        return toggle;
    }

    private void openAbTest() {
        Window owner = getScene() == null ? null : getScene().getWindow();
        while (owner instanceof javafx.stage.PopupWindow popup) {
            Window next = popup.getOwnerWindow();
            popup.hide();
            owner = next;
        }
        HarmoChronoAbTestWindow.open(
                owner,
                audio,
                () -> inputChoices == null ? null : inputChoices.getValue(),
                () -> outputChoices == null ? null : outputChoices.getValue());
    }

    private void syncAiDenoise(boolean enabled) {
        syncingAiDenoise = true;
        try {
            aiDenoise.setSelected(enabled);
        } finally {
            syncingAiDenoise = false;
        }
    }

    private void toggleAiDenoise() {
        if (syncingAiDenoise || disposed) return;
        boolean wanted = aiDenoise.isSelected();
        error.setText("");
        audio.aiNoiseSuppression(wanted)
                .whenComplete(
                        (value, failure) ->
                                Platform.runLater(
                                        () -> {
                                            if (disposed) return;
                                            if (failure != null) {
                                                syncAiDenoise(!wanted);
                                                error.setText(
                                                        "Chưa lưu được tùy chọn lọc ồn AI.");
                                            }
                                        }));
    }

    private void update() {
        toggle.setText(
                prompting
                        ? "Đang xin quyền…"
                        : audio.requestedProperty().get() ? "Tắt mic" : "Bật mic");
        toggle.setDisable(!loaded || prompting);
    }

    public javafx.beans.property.ReadOnlyStringProperty errorProperty() {
        return error.textProperty();
    }

    public void dispose() {
        disposed = true;
        if (inputChoices != null) inputChoices.hide();
        if (outputChoices != null) outputChoices.hide();
        if (speakerTester != null) speakerTester.close();
        if (popoverLayout && getProperties().get("popover-status") instanceof Label status) status.textProperty().unbind();
        audio.requestedProperty().removeListener(changed);
        audio.pendingProperty().removeListener(changed);
        audio.aiNoiseSuppressionProperty().removeListener(aiChanged);
        audio.statusProperty().removeListener(statusChanged);
        if (permissionDialog != null) permissionDialog.close();
    }
}
