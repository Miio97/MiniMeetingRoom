package client.UI.components;

import client.UI.SceneManager;
import client.meeting.MeetingSession;
import client.meeting.RoomInteraction;
import com.google.gson.JsonObject;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Shared room document redesigned in Codex "New page" minimal style. */
public final class MeetingDocumentPane extends BorderPane implements RoomInteraction.Listener, AutoCloseable {
    private static final class DocPage {
        String title;
        String text;
        final boolean shared;

        DocPage(String title, String text, boolean shared) {
            this.title = title;
            this.text = text;
            this.shared = shared;
        }
    }

    private final MeetingSession session;
    private final BoardImages images;
    private final List<DocPage> pages = new ArrayList<>();
    private int activePage = 0;

    private final HBox tabStrip = new HBox(4);
    private final Label syncBadge = Ui.label("✓ Đã lưu", "doc-sync-badge");
    private final TextField title = new TextField();
    private final TextArea text = new TextArea();
    private final FlowPane templates = new FlowPane(8, 8);
    private final HBox floatingBar = new HBox(4);
    private final HBox conflictBanner = new HBox(8);
    private final Label conflictText = Ui.label("", "caption");
    private final Button reloadBtn = Ui.button("Tải bản mới", "small-button", this::reload);
    private final ContextMenu slashMenu = new ContextMenu();
    private final PauseTransition timer = new PauseTransition(Duration.millis(900));

    private boolean templatesDismissed;
    private boolean readOnly;
    private int revision;
    private boolean loading, dirty, saving, conflict, closed;
    private JsonObject latest;

    public MeetingDocumentPane(MeetingSession session, Runnable onClose) {
        this(session, onClose, null);
    }

    public MeetingDocumentPane(MeetingSession session, Runnable onClose, BoardImages images) {
        this.session = session;
        this.images = images;
        pages.add(new DocPage("", "", true));

        getStyleClass().add("doc-shell");
        setMinSize(0, 0);
        timer.setOnFinished(e -> {
            if (dirty && latest != null && pages.get(activePage).shared) save();
        });

        // 1. Top tab bar
        tabStrip.setAlignment(Pos.CENTER_LEFT);
        var addTabBtn = iconBtn("＋", "Trang mới", this::addPage);
        var fullscreenBtn = iconBtn("⛶", "Toàn màn hình", this::toggleFullscreen);
        var closeBtn = iconBtn("×", "Đóng tài liệu", onClose);
        syncBadge.getStyleClass().add("doc-sync-saved");

        var tabBar = new HBox(6, tabStrip, addTabBtn, Ui.spacer(), syncBadge, fullscreenBtn, closeBtn);
        tabBar.setAlignment(Pos.CENTER_LEFT);
        tabBar.getStyleClass().add("doc-tab-bar");

        // 2. Compact glassmorphic toolbar
        var textMenu = toolMenu("T", "Định dạng chữ",
                menuItem("Tiêu đề lớn (H1)", () -> wrap("# ", "")),
                menuItem("Tiêu đề phụ (H2)", () -> wrap("## ", "")),
                menuItem("In đậm", () -> wrap("**", "**")),
                menuItem("In nghiêng", () -> wrap("*", "*")),
                menuItem("Gạch ngang", () -> wrap("~~", "~~")));

        var imageBtn = toolBtn("Ảnh", "Chèn ảnh (hỗ trợ Ctrl+V)", this::pickImage);
        imageBtn.setVisible(images != null);
        imageBtn.setManaged(images != null);

        var tableBtn = toolBtn("Bảng", "Chèn bảng", () -> insertBlock(
                "\n| Cột 1 | Cột 2 | Cột 3 |\n| --- | --- | --- |\n|  |  |  |\n"));

        var insertMenu = toolMenu("＋", "Chèn khối",
                menuItem("Checklist", () -> wrap("- [ ] ", "")),
                menuItem("Danh sách gạch đầu dòng", () -> wrap("- ", "")),
                menuItem("Đường phân cách", () -> insertBlock("\n---\n")),
                menuItem("Khối mã", () -> insertBlock("\n```\n\n```\n")));

        var moreMenu = toolMenu("⋯", "Tùy chọn khác",
                menuItem("Xuất tài liệu (.txt)", this::export),
                menuItem("Hoàn tác", text::undo),
                menuItem("Làm lại", text::redo),
                menuItem("Tải lại từ phòng", this::reload));

        var toolbarPill = new HBox(2, textMenu, imageBtn, tableBtn, insertMenu, moreMenu);
        toolbarPill.setAlignment(Pos.CENTER_LEFT);
        toolbarPill.getStyleClass().add("doc-toolbar-pill");

        var permMenu = new MenuButton("Phân quyền");
        permMenu.getStyleClass().add("doc-perm-btn");
        var allEdit = new RadioMenuItem("Tất cả thành viên có thể sửa");
        var viewOnly = new RadioMenuItem("Chỉ xem (khóa soạn thảo)");
        var permGroup = new ToggleGroup();
        allEdit.setToggleGroup(permGroup);
        viewOnly.setToggleGroup(permGroup);
        allEdit.setSelected(true);
        allEdit.setOnAction(e -> setReadOnly(false));
        viewOnly.setOnAction(e -> setReadOnly(true));
        permMenu.getItems().addAll(allEdit, viewOnly);

        var toolbarRow = new HBox(8, toolbarPill, Ui.spacer(), permMenu);
        toolbarRow.setAlignment(Pos.CENTER_LEFT);
        toolbarRow.getStyleClass().add("doc-toolbar-row");

        // Conflict banner (hidden unless conflict)
        conflictBanner.setAlignment(Pos.CENTER_LEFT);
        conflictBanner.getStyleClass().add("doc-conflict-banner");
        conflictBanner.getChildren().addAll(conflictText, Ui.spacer(), reloadBtn);
        conflictBanner.setVisible(false);
        conflictBanner.setManaged(false);

        // Floating selection formatting bar
        floatingBar.setAlignment(Pos.CENTER_LEFT);
        floatingBar.getStyleClass().add("doc-floating-bar");
        floatingBar.getChildren().addAll(
                toolBtn("B", "In đậm", () -> wrap("**", "**")),
                toolBtn("I", "In nghiêng", () -> wrap("*", "*")),
                toolBtn("H1", "Tiêu đề", () -> wrap("# ", "")),
                toolBtn("•", "Danh sách", () -> wrap("- ", "")),
                toolBtn("☑", "Checklist", () -> wrap("- [ ] ", "")));
        floatingBar.setVisible(false);
        floatingBar.setManaged(false);

        // 3. Borderless title, Codex templates, and clean editor canvas
        title.setId("meeting-document-title");
        title.setPromptText("Tiêu đề tài liệu");
        title.setTextFormatter(limit(120));
        title.getStyleClass().add("doc-title-input");

        templates.getChildren().addAll(
                templateChip("Công việc", "doc-dot-green", "Danh sách công việc",
                        "- [ ] Việc cần làm 1\n- [ ] Việc cần làm 2\n- [ ] Việc cần làm 3\n"),
                templateChip("Biên bản", "doc-dot-blue", "Biên bản cuộc họp",
                        "# Thành phần tham dự\n- \n\n# Nội dung chính\n- \n\n# Hành động tiếp theo\n- [ ] \n"),
                templateChip("Kế hoạch", "doc-dot-purple", "Kế hoạch dự án",
                        "# Mục tiêu\n- \n\n# Mốc thời gian\n| Giai đoạn | Phụ trách | Hạn |\n| --- | --- | --- |\n|  |  |  |\n"),
                templateChip("Tiến độ", "doc-dot-orange", "Báo cáo tiến độ",
                        "# Đã hoàn thành\n- \n\n# Đang thực hiện\n- \n\n# Vướng mắc\n- \n"),
                templateChip("Trang trống", "doc-dot-neutral", "", ""));

        text.setId("meeting-document-text");
        text.setTextFormatter(limit(16000));
        text.setWrapText(true);
        text.setPromptText("Nhập nội dung hoặc gõ / để chọn công cụ...");
        text.getStyleClass().addAll("docs-editor", "doc-editor-area");
        VBox.setVgrow(text, Priority.ALWAYS);

        setupSlashMenu();
        setupImageInput();

        text.selectionProperty().addListener((o, oldSel, sel) -> {
            boolean hasSelection = sel != null && sel.getLength() > 0 && !readOnly;
            floatingBar.setVisible(hasSelection);
            floatingBar.setManaged(hasSelection);
        });

        var canvas = new VBox(8, conflictBanner, title, templates, floatingBar, text);
        canvas.getStyleClass().add("doc-canvas");

        var topBox = new VBox(tabBar, toolbarRow);
        setTop(topBox);
        setCenter(canvas);

        title.textProperty().addListener((o, a, b) -> {
            if (!loading) {
                pages.get(activePage).title = b;
                rebuildTabs();
                edited();
            }
        });
        text.textProperty().addListener((o, a, b) -> {
            if (!loading) {
                pages.get(activePage).text = b;
                updateTemplatesVisibility();
                edited();
            }
        });

        rebuildTabs();
        updateTemplatesVisibility();

        session.interaction().addListener(this);
        latest = session.interaction().document();
        if (latest != null) load(latest);
        else reload();
    }

    private void setupSlashMenu() {
        slashMenu.getItems().addAll(
                menuItem("H1 · Tiêu đề lớn", () -> applySlash("# ")),
                menuItem("☑ · Checklist công việc", () -> applySlash("- [ ] ")),
                menuItem("• · Danh sách gạch đầu dòng", () -> applySlash("- ")),
                menuItem("▦ · Chèn bảng", () -> applySlash("| Cột 1 | Cột 2 |\n| --- | --- |\n|  |  |\n")),
                menuItem("</> · Khối mã", () -> applySlash("```\n\n```\n")),
                menuItem("— · Đường phân cách", () -> applySlash("---\n")));
        if (images != null) {
            slashMenu.getItems().add(menuItem("🖼 · Chèn ảnh", () -> {
                removeTrailingSlash();
                pickImage();
            }));
        }
        text.addEventHandler(KeyEvent.KEY_TYPED, e -> {
            if ("/".equals(e.getCharacter()) && !readOnly) {
                int pos = text.getCaretPosition();
                String content = text.getText();
                if (pos == 0 || content.charAt(pos - 1) == '\n' || content.charAt(pos - 1) == ' ') {
                    Platform.runLater(() -> slashMenu.show(text, Side.BOTTOM, 16, -24));
                }
            } else if (slashMenu.isShowing()) {
                slashMenu.hide();
            }
        });
    }

    private void removeTrailingSlash() {
        int pos = text.getCaretPosition();
        if (pos > 0 && text.getText(pos - 1, pos).equals("/")) {
            text.deleteText(pos - 1, pos);
        }
    }

    private void applySlash(String snippet) {
        removeTrailingSlash();
        insertBlock(snippet);
    }

    private void setupImageInput() {
        if (images == null) return;
        text.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (!readOnly && e.isShortcutDown() && e.getCode() == KeyCode.V
                    && Clipboard.getSystemClipboard().hasImage()) {
                e.consume();
                insertImage(Clipboard.getSystemClipboard().getImage());
            }
        });
        text.setOnDragOver(e -> {
            if (!readOnly && e.getDragboard().hasFiles()) {
                e.acceptTransferModes(TransferMode.COPY);
                e.consume();
            }
        });
        text.setOnDragDropped(e -> {
            if (readOnly || !e.getDragboard().hasFiles()) return;
            var file = e.getDragboard().getFiles().getFirst();
            insertImage(new Image(file.toURI().toString(), 1280, 1280, true, true));
            e.setDropCompleted(true);
            e.consume();
        });
    }

    private void setReadOnly(boolean locked) {
        readOnly = locked;
        title.setEditable(!locked);
        text.setEditable(!locked);
        if (locked) {
            floatingBar.setVisible(false);
            floatingBar.setManaged(false);
        }
    }

    private void rebuildTabs() {
        tabStrip.getChildren().clear();
        for (int i = 0; i < pages.size(); i++) {
            int idx = i;
            DocPage page = pages.get(i);
            String labelText = page.title.isBlank()
                    ? (page.shared ? "Biên bản cuộc họp" : "Trang mới " + (i + 1))
                    : page.title;
            if (labelText.length() > 22) labelText = labelText.substring(0, 21) + "…";
            var tabLabel = Ui.label("📄 " + labelText, "doc-tab-title");
            var tabBox = new HBox(6, tabLabel);
            tabBox.setAlignment(Pos.CENTER_LEFT);
            tabBox.getStyleClass().add("doc-tab");
            if (i == activePage) tabBox.getStyleClass().add("doc-tab-active");
            tabBox.setOnMouseClicked(e -> switchPage(idx));
            if (!page.shared) {
                var closeTab = iconBtn("×", "Đóng trang", () -> closePage(idx));
                tabBox.getChildren().add(closeTab);
            }
            tabStrip.getChildren().add(tabBox);
        }
    }

    private void addPage() {
        pages.add(new DocPage("", "", false));
        templatesDismissed = false;
        switchPage(pages.size() - 1);
    }

    private void closePage(int idx) {
        if (idx <= 0 || idx >= pages.size()) return;
        pages.remove(idx);
        if (activePage >= pages.size()) activePage = pages.size() - 1;
        switchPage(activePage);
    }

    private void switchPage(int idx) {
        if (idx < 0 || idx >= pages.size()) return;
        activePage = idx;
        DocPage page = pages.get(idx);
        loading = true;
        title.setText(page.title);
        text.setText(page.text);
        loading = false;
        rebuildTabs();
        updateTemplatesVisibility();
    }

    private void toggleFullscreen() {
        if (getScene() != null && getScene().getWindow() instanceof Stage stage) {
            stage.setFullScreen(!stage.isFullScreen());
        }
    }

    private Button templateChip(String label, String dotClass, String sampleTitle, String sampleBody) {
        var dot = new Circle(4);
        dot.getStyleClass().add(dotClass);
        var btn = new Button(label, dot);
        btn.getStyleClass().add("doc-template-chip");
        btn.setOnAction(e -> {
            if (readOnly) return;
            templatesDismissed = true;
            if (!sampleTitle.isEmpty()) title.setText(sampleTitle);
            if (!sampleBody.isEmpty()) text.setText(sampleBody);
            updateTemplatesVisibility();
            text.requestFocus();
            text.positionCaret(text.getText().length());
        });
        return btn;
    }

    private void updateTemplatesVisibility() {
        boolean show = !templatesDismissed && text.getText().isBlank();
        templates.setVisible(show);
        templates.setManaged(show);
    }

    private static Button iconBtn(String text, String tip, Runnable action) {
        var btn = new Button(text);
        btn.getStyleClass().add("doc-icon-btn");
        btn.setTooltip(new Tooltip(tip));
        btn.setOnAction(e -> action.run());
        return btn;
    }

    private Button toolBtn(String label, String tip, Runnable action) {
        var btn = new Button(label);
        btn.getStyleClass().add("doc-tool-btn");
        btn.setTooltip(new Tooltip(tip));
        btn.setOnAction(e -> { if (!readOnly) action.run(); });
        return btn;
    }

    private MenuButton toolMenu(String label, String tip, MenuItem... items) {
        var menu = new MenuButton(label);
        menu.getStyleClass().add("doc-tool-btn");
        menu.setTooltip(new Tooltip(tip));
        menu.getItems().addAll(items);
        return menu;
    }

    private MenuItem menuItem(String label, Runnable action) {
        var item = new MenuItem(label);
        item.setOnAction(e -> { if (!readOnly) action.run(); });
        return item;
    }

    private static TextFormatter<String> limit(int max) {
        return new TextFormatter<>(change -> change.getControlNewText().length() <= max ? change : null);
    }

    private void wrap(String prefix, String suffix) {
        int from = text.getSelection().getStart();
        if (suffix.isEmpty()) from = text.getText().lastIndexOf('\n', from - 1) + 1;
        int end = text.getSelection().getEnd();
        text.replaceText(from, end, prefix + text.getText(from, end) + suffix);
        text.positionCaret(end + prefix.length());
        text.requestFocus();
    }

    private void insertBlock(String snippet) {
        int pos = text.getCaretPosition();
        text.insertText(pos, snippet);
        text.positionCaret(pos + snippet.length());
        text.requestFocus();
    }

    private void pickImage() {
        if (images == null || getScene() == null) return;
        FileChooser picker = new FileChooser();
        picker.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ảnh", "*.jpg", "*.jpeg", "*.png"));
        var file = picker.showOpenDialog(getScene().getWindow());
        if (file != null) insertImage(new Image(file.toURI().toString(), 1280, 1280, true, true));
    }

    private void insertImage(Image image) {
        if (images == null) return;
        if (image.isError()) {
            setSyncStatus("Không đọc được ảnh", false);
            return;
        }
        setSyncStatus("Đang tải ảnh…", false);
        images.upload(image).whenComplete((file, error) -> Platform.runLater(() -> {
            if (closed) return;
            if (error != null) {
                setSyncStatus("Lỗi tải ảnh", false);
                return;
            }
            text.insertText(text.getCaretPosition(), "\n![75](mm:" + file.fileId() + ")\n");
            setSyncStatus("✓ Đã chèn ảnh", true);
        }));
    }

    private void setSyncStatus(String label, boolean saved) {
        syncBadge.setText(label);
        syncBadge.getStyleClass().remove("doc-sync-saved");
        if (saved) syncBadge.getStyleClass().add("doc-sync-saved");
    }

    private void setConflictVisible(boolean show, String message) {
        conflictText.setText(message);
        conflictBanner.setVisible(show);
        conflictBanner.setManaged(show);
    }

    private void edited() {
        if (loading || !pages.get(activePage).shared) return;
        dirty = true;
        if (!conflict) timer.playFromStart();
        setSyncStatus(conflict ? "Có xung đột" : "Đang soạn…", false);
    }

    private void load(JsonObject doc) {
        timer.stop();
        String docTitle = doc.get("title").getAsString();
        String docText = doc.get("text").getAsString();
        revision = doc.get("revision").getAsInt();
        pages.get(0).title = docTitle;
        pages.get(0).text = docText;
        if (activePage == 0) {
            loading = true;
            title.setText(docTitle);
            text.setText(docText);
            loading = false;
            updateTemplatesVisibility();
        }
        rebuildTabs();
        dirty = false;
        conflict = false;
        setConflictVisible(false, "");
        setSyncStatus("✓ Đã lưu", true);
    }

    @Override
    public void document(JsonObject doc) {
        Platform.runLater(() -> {
            if (closed) return;
            if (doc.get("revision").getAsInt() < revision
                    || (latest != null && doc.get("revision").getAsInt() < latest.get("revision").getAsInt())) return;
            latest = doc;
            if (!dirty && !saving) load(doc);
            else if (!doc.has("format") && doc.get("revision").getAsInt() > revision) {
                conflict = true;
                timer.stop();
                setSyncStatus("Có xung đột", false);
                setConflictVisible(true, "Có bản mới từ thành viên khác. Hãy lưu về máy trước khi tải bản mới.");
            }
        });
    }

    private void save() {
        if (saving || conflict || closed) return;
        timer.stop();
        DocPage shared = pages.get(0);
        var body = new JsonObject();
        body.addProperty("format", 1);
        body.addProperty("title", shared.title);
        body.addProperty("text", shared.text);
        body.addProperty("revision", revision);
        saving = true;
        reloadBtn.setDisable(true);
        setSyncStatus("Đang lưu…", false);
        session.interact("DOC_SAVE", body).whenComplete((reply, failure) -> Platform.runLater(() -> {
            if (closed) return;
            saving = false;
            reloadBtn.setDisable(false);
            if (failure != null) {
                setSyncStatus("Chưa lưu", false);
                ToastLayer.forView(this).error(SceneManager.connectionError(failure));
                return;
            }
            if (latest == null || reply.get("revision").getAsInt() >= latest.get("revision").getAsInt()) latest = reply;
            if (!reply.get("accepted").getAsBoolean()) {
                conflict = true;
                setSyncStatus("Có xung đột", false);
                setConflictVisible(true, "Thành viên khác đã lưu trước. Lưu về máy rồi tải bản mới.");
                session.interaction().updateDocument(latest);
                return;
            }
            revision = reply.get("revision").getAsInt();
            dirty = !shared.title.equals(body.get("title").getAsString())
                    || !shared.text.equals(body.get("text").getAsString());
            if (!dirty) {
                if (!shared.text.equals(latest.get("text").getAsString())
                        || !shared.title.equals(latest.get("title").getAsString())) load(latest);
                else revision = latest.get("revision").getAsInt();
            }
            conflict = dirty && (latest.get("revision").getAsInt() > revision
                    || !body.get("text").equals(reply.get("text")) || !body.get("title").equals(reply.get("title")));
            if (dirty && !conflict) timer.playFromStart();
            if (conflict) {
                setSyncStatus("Có xung đột", false);
                setConflictVisible(true, "Có bản mới hơn. Lưu bản đang soạn về máy rồi tải bản mới.");
            } else {
                setConflictVisible(false, "");
                setSyncStatus(dirty ? "Đang soạn…" : "✓ Đã lưu", !dirty);
            }
            session.interaction().updateDocument(latest);
        }));
    }

    private void reload() {
        if (saving || closed) return;
        if (dirty) {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "Thay nội dung đang soạn bằng bản đã lưu trong phòng? Bạn có thể Hủy và lưu về máy trước.",
                    ButtonType.OK, ButtonType.CANCEL);
            if (getScene() != null) confirm.initOwner(getScene().getWindow());
            Ui.style(confirm);
            if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        }
        timer.stop();
        title.setDisable(true);
        text.setDisable(true);
        reloadBtn.setDisable(true);
        session.interact("DOC_GET", new JsonObject()).whenComplete((reply, failure) -> Platform.runLater(() -> {
            if (closed) return;
            title.setDisable(false);
            text.setDisable(false);
            reloadBtn.setDisable(false);
            if (failure != null) {
                setSyncStatus("Lỗi tải", false);
                ToastLayer.forView(this).error(SceneManager.connectionError(failure));
                return;
            }
            if (latest == null || reply.get("revision").getAsInt() >= latest.get("revision").getAsInt()) latest = reply;
            load(latest);
            session.interaction().updateDocument(latest);
        }));
    }

    private void export() {
        if (getScene() == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Lưu tài liệu về máy");
        chooser.setInitialFileName("tai-lieu-cuoc-hop.txt");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Văn bản UTF-8 (*.txt)", "*.txt"));
        var file = chooser.showSaveDialog(getScene().getWindow());
        if (file == null) return;
        try {
            Files.writeString(file.toPath(), title.getText() + "\n\n" + text.getText(), StandardCharsets.UTF_8);
            ToastLayer.forView(this).success("Thành công", "Đã lưu về máy: " + file.getName());
        } catch (java.io.IOException e) {
            ToastLayer.forView(this).error("Không lưu được: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        closed = true;
        timer.stop();
        slashMenu.hide();
        if (images != null) images.close();
        session.interaction().removeListener(this);
    }
}
