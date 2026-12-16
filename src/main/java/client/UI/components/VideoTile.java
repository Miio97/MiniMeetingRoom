package client.UI.components;

import client.UI.model.MeetingUiModels;
import client.UI.util.DisplayFormat;

import javafx.animation.*;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.*;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.util.Duration;

import java.util.Objects;

public final class VideoTile extends StackPane {
    private final Label name, cameraState, hostTag;
    private final StackPane mic = new StackPane();
    private final Timeline pulse;
    private final Region border = new Region();
    private boolean live;
    private Boolean currentMuted;
    private javafx.scene.image.ImageView realVideo;
    private IconButton pinButton;
    private StackPane placeholder;

    public VideoTile(
            common.meeting.ParticipantView participant,
            boolean self,
            javafx.beans.property.ReadOnlyObjectProperty<javafx.scene.image.Image> image) {
        live = true;
        getStyleClass().add("video-tile");
        setMinSize(90, 100);
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        clipCorners();
        realVideo = new javafx.scene.image.ImageView();
        realVideo.setPreserveRatio(true);
        realVideo.setSmooth(true);
        realVideo.fitWidthProperty().bind(Bindings.max(1, widthProperty()));
        realVideo.fitHeightProperty().bind(Bindings.max(1, heightProperty()));
        realVideo.imageProperty().addListener((observable, before, after) -> updateViewport());
        widthProperty().addListener((observable, before, after) -> updateViewport());
        heightProperty().addListener((observable, before, after) -> updateViewport());
        realVideo.imageProperty().bind(image);
        updateViewport();
        cameraState = Ui.label("Camera đang tắt hoặc đang chờ video", "caption");
        cameraState.visibleProperty().bind(image.isNull());
        cameraState.managedProperty().bind(cameraState.visibleProperty());
        placeholder = avatar(participant.displayName());
        placeholder.visibleProperty().bind(image.isNull());
        StackPane.setMargin(placeholder, new Insets(8, 8, 28, 8));
        name = Ui.label(participant.displayName() + (self ? " (Bạn)" : ""), "tile-name");
        name.setWrapText(false);
        name.setMinWidth(0);
        name.setMaxWidth(Double.MAX_VALUE);
        name.setTooltip(new Tooltip(name.getText()));
        HBox.setHgrow(name, Priority.ALWAYS);
        setMuted(!participant.mediaState().audioPublishing());
        hostTag =
                Ui.label(
                        participant.role() == common.meeting.RoomRole.HOST ? "HOST" : "",
                        "tile-tag");
        hostTag.setManaged(participant.role() == common.meeting.RoomRole.HOST);
        hostTag.setVisible(hostTag.isManaged());
        hostTag.setWrapText(false);
        hostTag.setMinWidth(USE_PREF_SIZE);
        HBox footer = Ui.row(8, mic, name, Ui.spacer(), hostTag);
        footer.setMaxHeight(USE_PREF_SIZE);
        footer.getStyleClass().add("tile-footer");
        StackPane.setAlignment(footer, Pos.BOTTOM_CENTER);
        getChildren().addAll(realVideo, placeholder, footer);
        pulse = new Timeline();
        animateEntrance();
    }

    public void portrait(ProfilePictures pictures, long userId) {
        pictures.attach(placeholder, userId);
    }

    private StackPane avatar(String displayName) {
        var size = Bindings.min(132, Bindings.max(32, Bindings.min(widthProperty(), heightProperty()).multiply(.26)));
        var circle = new Circle();
        circle.radiusProperty().bind(size.divide(2));
        circle.setStyle("-fx-fill: " + DisplayFormat.avatarColor(displayName));
        var letters = Ui.label(DisplayFormat.initials(displayName), "avatar-text");
        letters.styleProperty().bind(Bindings.concat("-fx-font-size: ", size.multiply(.32), "px;"));
        var avatar = new StackPane(circle, letters);
        avatar.getStyleClass().add("room-portrait");
        avatar.setMouseTransparent(true);
        avatar.minWidthProperty().bind(size); avatar.maxWidthProperty().bind(size);
        avatar.minHeightProperty().bind(size); avatar.maxHeightProperty().bind(size);
        return avatar;
    }

    public VideoTile(MeetingUiModels.Participant participant, boolean self) {
        getStyleClass().add("video-tile");
        setMinSize(90, 100);
        setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        clipCorners();
        // Avatar thu nhỏ theo chiều cao tile để lưới 10 người không đè lên tên.
        var avatarSize = Bindings.min(76, Bindings.max(24, heightProperty().subtract(64)));
        Circle circle = new Circle();
        circle.radiusProperty().bind(avatarSize.divide(2));
        circle.setStyle("-fx-fill: " + DisplayFormat.avatarColor(participant.name()));
        Label letters = Ui.label(DisplayFormat.initials(participant.name()), "avatar-text");
        letters.styleProperty()
                .bind(Bindings.concat("-fx-font-size: ", avatarSize.multiply(.32), "px;"));
        StackPane avatar = new StackPane(circle, letters);
        avatar.minWidthProperty().bind(avatarSize);
        avatar.maxWidthProperty().bind(avatarSize);
        avatar.minHeightProperty().bind(avatarSize);
        avatar.maxHeightProperty().bind(avatarSize);
        cameraState = Ui.label("", "caption");
        cameraState.visibleProperty().bind(heightProperty().greaterThan(170));
        cameraState.managedProperty().bind(cameraState.visibleProperty());
        VBox center = Ui.column(10, avatar, cameraState);
        center.setAlignment(Pos.CENTER);
        center.setMaxHeight(USE_PREF_SIZE);
        StackPane.setMargin(center, new Insets(8, 8, 40, 8));
        name = Ui.label(participant.name() + (self ? " (Bạn)" : ""), "tile-name");
        name.setWrapText(false);
        name.setMinWidth(0);
        name.setTooltip(new Tooltip(name.getText()));
        HBox.setHgrow(name, Priority.ALWAYS);
        HBox bottom = Ui.row(8, mic, name, Ui.spacer());
        bottom.setMaxHeight(USE_PREF_SIZE);
        bottom.getStyleClass().add("tile-footer");
        StackPane.setAlignment(bottom, Pos.BOTTOM_CENTER);
        hostTag = Ui.label(participant.host() ? "HOST" : "", "tile-tag");
        hostTag.setVisible(participant.host());
        StackPane.setAlignment(hostTag, Pos.TOP_LEFT);
        StackPane.setMargin(hostTag, new Insets(14));
        border.getStyleClass().add("speaking-border");
        border.setMouseTransparent(true);
        border.setVisible(false);
        getChildren().addAll(center, bottom, hostTag, border);
        setMuted(participant.muted());
        setCamera(participant.camera());
        pulse =
                new Timeline(
                        new KeyFrame(Duration.ZERO, new KeyValue(border.opacityProperty(), .5)),
                        new KeyFrame(
                                Duration.millis(900), new KeyValue(border.opacityProperty(), 1)));
        pulse.setAutoReverse(true);
        pulse.setCycleCount(Animation.INDEFINITE);
        animateEntrance();
    }

    private void animateEntrance() {
        setOpacity(0);
        var fade = new FadeTransition(Duration.millis(180), this);
        fade.setFromValue(0);
        fade.setToValue(1);
        fade.setInterpolator(Interpolator.EASE_OUT);
        fade.setOnFinished(e -> setOpacity(1));
        fade.play();
    }

    private void clipCorners() {
        Rectangle clip = new Rectangle();
        clip.setArcWidth(24);
        clip.setArcHeight(24);
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
    }

    private void updateViewport() {
        if (realVideo == null) return;
        var img = realVideo.getImage();
        double tileW = getWidth(), tileH = getHeight();
        if (img == null
                || img.getWidth() <= 0
                || img.getHeight() <= 0
                || tileW <= 0
                || tileH <= 0) {
            realVideo.setViewport(null);
            return;
        }
        double imgW = img.getWidth(), imgH = img.getHeight();
        double tileRatio = tileW / tileH, imgRatio = imgW / imgH;
        double vpW = imgW, vpH = imgH, vpX = 0, vpY = 0;
        if (imgRatio > tileRatio) {
            vpW = imgH * tileRatio;
            vpX = (imgW - vpW) / 2.0;
        } else if (imgRatio < tileRatio) {
            vpH = imgW / tileRatio;
            vpY = (imgH - vpH) / 2.0;
        }
        realVideo.setViewport(new Rectangle2D(vpX, vpY, vpW, vpH));
    }

    @Override
    protected double computePrefWidth(double height) {
        return 160;
    }

    @Override
    protected double computePrefHeight(double width) {
        return 100;
    }

    public void updateParticipant(common.meeting.ParticipantView participant, boolean self) {
        String display = participant.displayName() + (self ? " (Bạn)" : "");
        if (!Objects.equals(name.getText(), display)) {
            name.setText(display);
            if (name.getTooltip() != null) name.getTooltip().setText(display);
        }
        setMuted(!participant.mediaState().audioPublishing());
        String roleText = participant.role() == common.meeting.RoomRole.HOST ? "HOST" : "";
        if (!Objects.equals(hostTag.getText(), roleText)) hostTag.setText(roleText);
        hostTag.setVisible(!roleText.isEmpty());
        hostTag.setManaged(!roleText.isEmpty());
    }

    public void setMuted(boolean muted) {
        if (currentMuted != null && currentMuted == muted) return;
        currentMuted = muted;
        mic.getChildren().setAll(IconButton.icon(muted ? "mic-off" : "mic"));
        mic.getStyleClass().setAll(muted ? "muted-mic" : "tile-mic");
    }

    public void setCamera(boolean on) {
        cameraState.setText(
                on ? live ? "Đang nhận video" : "Chưa có luồng video" : "Camera đang tắt");
    }

    public void setSpeaking(boolean speaking) {
        border.setVisible(speaking);
        if (speaking) pulse.play();
        else pulse.stop();
    }

    public void pinAction(String participantName, boolean pinned, Runnable action) {
        String tip = (pinned ? "Bỏ ghim " : "Ghim ") + participantName;
        if (pinButton == null) {
            pinButton = new IconButton("pin", tip);
            pinButton.getStyleClass().add("pin-action");
            StackPane.setAlignment(pinButton, Pos.TOP_RIGHT);
            StackPane.setMargin(pinButton, new Insets(8));
            getChildren().add(pinButton);
        } else if (pinButton.getTooltip() != null
                && !Objects.equals(pinButton.getTooltip().getText(), tip)) {
            pinButton.getTooltip().setText(tip);
        }
        pinButton.active(pinned);
        pinButton.setOnAction(e -> action.run());
    }

    private Label handBadge;

    public void handRaised(boolean raised) {
        if (handBadge == null) {
            if (!raised) return;
            handBadge = Ui.label("✋", "tile-tag");
            handBadge.getStyleClass().add("hand-badge");
            StackPane.setAlignment(handBadge, Pos.TOP_LEFT);
            StackPane.setMargin(handBadge, new Insets(10));
            getChildren().add(handBadge);
        }
        handBadge.setVisible(raised);
    }

    public void dispose() {
        pulse.stop();
        if (placeholder != null) placeholder.visibleProperty().unbind();
        if (realVideo != null) {
            realVideo.imageProperty().unbind();
            realVideo.setImage(null);
            realVideo.fitWidthProperty().unbind();
            realVideo.fitHeightProperty().unbind();
            cameraState.visibleProperty().unbind();
            cameraState.managedProperty().unbind();
        }
    }
}
