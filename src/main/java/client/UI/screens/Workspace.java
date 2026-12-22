package client.UI.screens;

import client.UI.SceneManager;
import client.UI.components.*;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.shape.SVGPath;

public abstract class Workspace extends StackPane {
    protected final SceneManager manager;

    // Only workspace preferences persist. Never store account data or device names here.
    protected static void remember(String key, String value) {
        try {
            java.util.prefs.Preferences.userNodeForPackage(Workspace.class).put(key, value);
        } catch (SecurityException ignored) {
            // Session preferences still work on machines with restricted storage.
        }
    }

    static String saved(String key, String fallback) {
        try {
            return java.util.prefs.Preferences.userNodeForPackage(Workspace.class).get(key, fallback);
        } catch (SecurityException ignored) {
            return fallback;
        }
    }
    protected final BorderPane body = new BorderPane();
    private final StackPane backdrop = new StackPane(body);
    protected final VBox main = new VBox(16);
    protected final ScrollPane scroll = Ui.scroll(main);
    private final String selected;

    protected Workspace(SceneManager manager, String selected) {
        this.manager = manager;
        this.selected = selected;
        if (manager.preference("workspaceInitialized", "false").equals("false")) {
            manager.preferenceSet("workspaceInitialized", "true");
            var light = saved("light", "");
            if (!light.isBlank()) client.UI.ThemeManager.setLight(Boolean.parseBoolean(light));
            var quality = saved("quality", "");
            if (!quality.isBlank()) manager.preferenceSet("quality", quality);
            manager.preferenceSet("notifySound", "true");
            Sounds.enabled(true);
        }
        getStyleClass().addAll("workspace", "room-theme");
        getStylesheets().add(Workspace.class.getResource("/styles/workspace.css").toExternalForm());
        body.getStyleClass().add("wash");
        main.getStyleClass().add("page");
        main.setMinWidth(0);
        body.setCenter(scroll);
        backdrop.getStyleClass().add("workspace-background");
        getChildren().add(backdrop);
        header();
        widthProperty().addListener((o, before, width) ->
                pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("compact"), width.doubleValue() < 1180));
    }

    protected final void header() {
        var logo = new StackPane(Ui.brandIcon(Icons.icon("video", 22)));
        logo.getStyleClass().add("wordmark");
        var tabs = Ui.row(4, tab("Sảnh chính", "home", manager::lobby),
                tab("Bản ghi", "video", manager::recordings), tab("Khám phá", "explore", manager::explore),
                tab("Lịch", "calendar", this::calendar),
                tab("Cài đặt", "settings", manager::settings));
        String[] parts = manager.user().strip().split("\\s+");
        var account = new MenuButton(parts[parts.length - 1], manager.pictures().self(32));
        account.setMaxWidth(142);
        account.setMinWidth(70);
        account.setAccessibleText("Tài khoản");
        account.setTooltip(new Tooltip("Tài khoản"));
        var theme = new MenuItem();
        Runnable syncTheme = () -> theme.setText(
                client.UI.ThemeManager.isLight() ? "Giao diện tối" : "Giao diện sáng");
        syncTheme.run();
        theme.setOnAction(e -> {
            client.UI.ThemeManager.setLight(!client.UI.ThemeManager.isLight());
            remember("light", Boolean.toString(client.UI.ThemeManager.isLight()));
            syncTheme.run();
        });
        account.setOnShowing(e -> syncTheme.run());
        var profile = new MenuItem("Hồ sơ");
        profile.setOnAction(e -> manager.settingsAccount());
        var exit = new MenuItem("Đăng xuất");
        exit.disableProperty().bind(manager.logoutPendingProperty());
        exit.setOnAction(e -> Sidebar.confirmLogout(manager));
        account.getItems().addAll(theme, profile, exit);
        var right = Ui.row(10, account);
        if (manager.usesSignalingRooms() && manager.sessionToken() != null)
            right.getChildren().addFirst(InboxView.dropdown(manager, this));
        right.setAlignment(Pos.CENTER_RIGHT);
        var name = Sidebar.brandLabel(manager, logo, "brand-text");
        name.setWrapText(false);
        name.setMinWidth(0);
        name.setTextOverrun(javafx.scene.control.OverrunStyle.ELLIPSIS);
        var brand = Ui.row(8, logo, name);
        boolean custom = client.UI.WindowChrome.custom(manager.stage());
        if (!custom && manager.usesSignalingRooms()) {
            var addRoom = new javafx.scene.control.Button("+");
            addRoom.setId("workspace-add-room");
            addRoom.setMinSize(34, 34);
            addRoom.setPrefSize(34, 34);
            addRoom.setMaxSize(34, 34);
            addRoom.setTooltip(new javafx.scene.control.Tooltip("Thêm phòng"));
            addRoom.setOnAction(e -> manager.addRoomMenu(addRoom));
            addRoom.setVisible(!manager.hasOpenRooms());
            addRoom.managedProperty().bind(addRoom.visibleProperty());
            brand.getChildren().add(addRoom);
        }
        HBox bar;
        if (custom) {
            brand.setPrefWidth(190);
            right.setPrefWidth(190);
            bar = Ui.row(6, brand, Ui.spacer(), tabs, Ui.spacer(), right);
            bar.getStyleClass().add("desktop-nav");
        } else {
            right.setPrefWidth(244);
            brand.setPrefWidth(244);
            bar = Ui.row(8, brand, Ui.spacer(), tabs, Ui.spacer(), right);
        }
        bar.getStyleClass().add("topbar");
        body.setTop(bar);
        // Fade the blurred wallpaper into the page without obscuring controls or adding a solid bar.
        var glass = new Region();
        glass.getStyleClass().add("workspace-background");
        glass.setMouseTransparent(true);
        glass.setEffect(new javafx.scene.effect.BoxBlur(11, 11, 3));
        var clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(backdrop.widthProperty());
        clip.heightProperty().bind(bar.heightProperty().add(22));
        clip.setFill(javafx.scene.paint.Paint.valueOf(
                "linear-gradient(to bottom, black 58%, transparent 100%)"));
        glass.setClip(clip);
        backdrop.getChildren().addFirst(glass);
    }

    private Button tab(String text, String icon, Runnable action) {
        var b = Ui.button(text, "tab-link", selected.equals(icon) ? () -> {} : action);
        if (selected.equals(icon)) b.getStyleClass().add("current");
        if (icon.equals("calendar") && !manager.usesSignalingRooms()) b.setDisable(true);

        b.setMinWidth(USE_PREF_SIZE);
        return b;
    }

    private static Node compass(int size) {
        var path = new SVGPath();
        path.setContent("M12 2a10 10 0 1 0 .01 0 M16 8l-3 5-5 3 3-5Z");
        path.getStyleClass().add("sidebar-icon");
        path.getTransforms().add(new javafx.scene.transform.Scale(size / 21., size / 21.));
        return new javafx.scene.Group(path);
    }

    /** Keep focus and keyboard traversal within the active surface. */
    public Runnable overlay(Region panel, Node source, boolean dropdown, Runnable onHidden) {
        return GlassOverlay.show(this, panel, source, dropdown ? null : backdrop, onHidden);
    }

    protected static VBox sheet(Node... children) {
        var box = Ui.column(12, children);
        box.getStyleClass().add("sheet");
        box.setMinWidth(0);
        return box;
    }

    protected static GridPane columns(Region left, Region right, double percent) {
        var grid = new GridPane();
        grid.setHgap(18);
        for (double width : new double[]{percent, 100 - percent}) {
            var column = new ColumnConstraints();
            column.setPercentWidth(width);
            column.setMinWidth(0);
            grid.getColumnConstraints().add(column);
        }
        grid.addRow(0, left, right);
        grid.setMinWidth(0);
        return grid;
    }

    protected void calendar() {
        manager.calendar();
    }

    public abstract void dispose();
}
