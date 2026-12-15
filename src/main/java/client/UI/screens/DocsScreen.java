package client.UI.screens;

import client.UI.components.ToastLayer;

import client.UI.SceneManager;
import client.UI.components.Sidebar;
import client.UI.components.Ui;

import javafx.animation.PauseTransition;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Properties;

/** Standalone document editor with local save (.md/.txt), open, and auto-saved draft. */
public final class DocsScreen extends BorderPane {
    private final SceneManager manager;
    private final TextField title = new TextField();
    private final TextArea area = new TextArea();
    private final Label wordCount = Ui.label("0 từ · 0 ký tự", "caption");
    private final PauseTransition autoSave = new PauseTransition(Duration.seconds(2));
    private final Path draftPath;
    private boolean loading;

    public DocsScreen(SceneManager manager) {
        this.manager = manager;
        this.draftPath = resolveDraftPath();
        setLeft(new Sidebar(manager, "docs"));

        title.setPromptText("Tiêu đề tài liệu…");
        area.setPromptText("Soạn thảo ghi chú, biên bản cuộc họp hoặc tài liệu tại đây…");
        area.setWrapText(true);
        area.getStyleClass().add("docs-editor");
        VBox.setVgrow(area, Priority.ALWAYS);

        Button saveBtn = Ui.button("Lưu về máy", "primary", this::save);
        Button openBtn = Ui.button("Mở tệp", "secondary", this::open);
        Button newBtn = Ui.button("Tài liệu mới", "secondary", this::clearDoc);

        HBox footer = Ui.row(10, saveBtn, openBtn, newBtn, Ui.spacer(), wordCount);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox main =
                Ui.column(
                        16,
                        Ui.label("Tài liệu", "title"),
                        Ui.label("Viết ghi chú độc lập và lưu trực tiếp về máy tính.", "muted"),
                        title,
                        area,
                        footer);
        main.setPadding(new Insets(32));
        setCenter(main);

        autoSave.setOnFinished(e -> saveDraft());
        title.textProperty().addListener((o, a, b) -> onEdit());
        area.textProperty().addListener((o, a, b) -> onEdit());

        loadDraft();
        updateWordCount();
    }

    private void onEdit() {
        updateWordCount();
        if (!loading) autoSave.playFromStart();
    }

    private void updateWordCount() {
        String text = area.getText();
        String trimmed = text == null ? "" : text.trim();
        int words = trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
        int chars = text == null ? 0 : text.length();
        wordCount.setText(words + " từ · " + chars + " ký tự");
    }

    private void save() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Lưu tài liệu");
        String base = title.getText() == null || title.getText().isBlank() ? "tai-lieu" : title.getText().strip();
        chooser.setInitialFileName(base);
        chooser.getExtensionFilters()
                .addAll(
                        new FileChooser.ExtensionFilter("Markdown (*.md)", "*.md"),
                        new FileChooser.ExtensionFilter("Văn bản (*.txt)", "*.txt"));
        File file = chooser.showSaveDialog(manager.stage());
        if (file == null) return;
        try {
            StringBuilder out = new StringBuilder();
            if (!title.getText().isBlank() && file.getName().endsWith(".md")) {
                out.append("# ").append(title.getText().strip()).append("\n\n");
            }
            out.append(area.getText() == null ? "" : area.getText());
            Files.writeString(file.toPath(), out.toString(), StandardCharsets.UTF_8);
            ToastLayer.on(this).success("Thành công", "Đã lưu: " + file.getName());
        } catch (IOException e) {
            ToastLayer.on(this).error("Không lưu được: " + e.getMessage());
        }
    }

    private void open() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Mở tài liệu");
        chooser.getExtensionFilters()
                .addAll(
                        new FileChooser.ExtensionFilter("Tài liệu (*.md, *.txt)", "*.md", "*.txt"),
                        new FileChooser.ExtensionFilter("Tất cả tệp", "*.*"));
        File file = chooser.showOpenDialog(manager.stage());
        if (file == null) return;
        try {
            String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            loading = true;
            String name = file.getName();
            int dot = name.lastIndexOf('.');
            title.setText(dot > 0 ? name.substring(0, dot) : name);
            area.setText(content);
            loading = false;
            saveDraft();
            ToastLayer.on(this).success("Thành công", "Đã mở: " + name);
        } catch (IOException e) {
            loading = false;
            ToastLayer.on(this).error("Không mở được: " + e.getMessage());
        }
    }

    private void clearDoc() {
        loading = true;
        title.clear();
        area.clear();
        loading = false;
        saveDraft();
        ToastLayer.on(this).success("Thành công", "Đã tạo tài liệu mới.");
    }

    private static Path resolveDraftPath() {
        String localAppData = System.getenv("LOCALAPPDATA");
        Path dir =
                (localAppData != null && !localAppData.isBlank())
                        ? Path.of(localAppData, "MiniMeetingRoom")
                        : Path.of(System.getProperty("user.home"), ".minimeetingroom");
        return dir.resolve("docs-draft.properties");
    }

    private void loadDraft() {
        if (!Files.exists(draftPath)) return;
        Properties props = new Properties();
        try (Reader r = Files.newBufferedReader(draftPath, StandardCharsets.UTF_8)) {
            props.load(r);
            loading = true;
            title.setText(props.getProperty("title", ""));
            area.setText(props.getProperty("body", ""));
            loading = false;
            ToastLayer.on(this).success("Thành công", "Đã khôi phục bản nháp.");
        } catch (IOException ignored) {
            loading = false;
        }
    }

    private void saveDraft() {
        Properties props = new Properties();
        props.setProperty("title", title.getText() == null ? "" : title.getText());
        props.setProperty("body", area.getText() == null ? "" : area.getText());
        try {
            Files.createDirectories(draftPath.getParent());
            try (Writer w = Files.newBufferedWriter(draftPath, StandardCharsets.UTF_8)) {
                props.store(w, "MiniMeetingRoom Docs Draft");
            }
        } catch (IOException ignored) {
        }
    }

    public void dispose() {
        autoSave.stop();
        saveDraft();
    }
}
