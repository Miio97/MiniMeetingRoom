package client.UI.dialogs;

import client.UI.SceneManager;
import client.UI.components.Ui;
import javafx.scene.control.*;
import javafx.scene.layout.Region;

/** Lobby forms own their action row, including a keyboard-accessible cancel button. */
public abstract class LobbyDialog<T> extends Dialog<T> {
    protected boolean pending;

    protected LobbyDialog(SceneManager manager, String title, double width) {
        initOwner(manager.stage());
        setTitle(title);
        Ui.styleRoomDialog(this);
        var pane = getDialogPane();
        pane.getStyleClass().add("lobby-dialog");
        pane.getStylesheets().add(getClass().getResource("/styles/lobby-dialog.css").toExternalForm());
        pane.setPrefWidth(width);
        pane.getButtonTypes().add(ButtonType.CANCEL);
        var bar = (ButtonBar) pane.lookup(".button-bar");
        bar.setMinHeight(0);
        bar.setPrefHeight(0);
        bar.setMaxHeight(0);
        bar.setManaged(false);
        bar.setVisible(false);
        setResultConverter(button -> null);
        setOnCloseRequest(event -> { if (pending) event.consume(); });
    }

    protected Button cancelButton(String text) {
        var button = Ui.button(text, "secondary", this::close);
        button.setCancelButton(true);
        button.setMinWidth(Region.USE_PREF_SIZE);
        return button;
    }

    protected void resizeOnVisibility(Region field) {
        field.managedProperty().addListener((o, old, visible) -> {
            if (isShowing()) javafx.application.Platform.runLater(() -> {
                if (isShowing()) getDialogPane().getScene().getWindow().sizeToScene();
            });
        });
    }
}
