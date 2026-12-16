package client.UI.screens;

import client.UI.SceneManager;
import javafx.geometry.Insets;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;

public final class ExploreWorkspace extends Workspace {
    private final ExploreScreen studio;

    public ExploreWorkspace(SceneManager manager) {
        super(manager, "explore");
        studio = new ExploreScreen(manager, null);
        var clip = new Rectangle();
        clip.widthProperty().bind(studio.widthProperty());
        clip.heightProperty().bind(studio.heightProperty());
        clip.setArcWidth(40);
        clip.setArcHeight(40);
        studio.setClip(clip);
        var panel = new StackPane(studio);
        panel.setPadding(new Insets(16, 32, 24, 32));
        body.setCenter(panel);
    }

    @Override public void dispose() {
        studio.dispose();
    }
}
