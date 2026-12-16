package client.UI.components;

import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.*;

/** Native footer: room status at left, call controls in the center, room tools at right. */
public final class MeetingToolbar extends VBox {
    private final VBox content;
    private final Label activity = Ui.label("Trong cuộc họp", "meeting-footer-activity");

    public MeetingToolbar(ControlBar controls, Node error, Node... roomTools) {
        setId("meeting-toolbar");
        getStyleClass().add("meeting-footer");
        var time = Ui.label("", "meeting-footer-time");
        var clock = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1),
                e -> time.setText(java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")))));
        time.setText(java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")));
        clock.setCycleCount(javafx.animation.Animation.INDEFINITE);
        sceneProperty().addListener((o, a, b) -> { if (b == null) clock.stop(); else clock.play(); });
        controls.chat.setId("meeting-chat-toggle");
        controls.chat.setAccessibleText("Mở hoặc đóng panel trong cuộc họp");
        controls.chat.setTooltip(new javafx.scene.control.Tooltip("Trong cuộc họp · Thành viên, Chat và Tệp"));
        var left = Ui.row(10, time, activity);
        left.getStyleClass().add("meeting-footer-left");
        var right = Ui.row(8, controls.chat);
        right.getChildren().addAll(roomTools);
        var row = new FooterRow(left, controls, right);
        activity.visibleProperty().bind(row.widthProperty().greaterThan(1100));
        activity.managedProperty().bind(activity.visibleProperty());
        content = error == null ? Ui.column(8, row) : Ui.column(8, error, row);
        content.setId("meeting-toolbar-content");
        getChildren().add(content);
        expanded(true);
    }

    private final javafx.animation.PauseTransition idle=new javafx.animation.PauseTransition(javafx.util.Duration.seconds(3));
    private boolean pinned;
    public void stopIdle(){idle.stop();}
    public void autoHide(Region room){
        var pin=new javafx.scene.control.CheckMenuItem("Ghim thanh điều khiển");
        pin.setOnAction(e->{pinned=pin.isSelected();idle.playFromStart();});
        var menu=new javafx.scene.control.ContextMenu(pin);
        setOnContextMenuRequested(e->menu.show(this,e.getScreenX(),e.getScreenY()));
        idle.setOnFinished(e->{
            if(getScene()==null||!isVisible()||pinned)return;
            var focus=getScene().getFocusOwner();
            while(focus!=null && focus!=this)focus=focus.getParent();
            if(isHover()||focus==this||javafx.stage.Window.getWindows().stream().anyMatch(w->w instanceof javafx.stage.PopupWindow&&w.isShowing())){
                idle.playFromStart();return;
            }
            expanded(false);
        });
        room.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_MOVED,e->{
            var point=room.sceneToLocal(e.getSceneX(),e.getSceneY());
            if(point.getY()>=room.getHeight()-48){if(!isVisible())expanded(true);idle.playFromStart();}
        });
        room.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED,e->{if(e.getCode()==javafx.scene.input.KeyCode.TAB&&!isVisible())expanded(true);});
        visibleProperty().addListener((o,a,b)->{if(b)idle.playFromStart();else idle.stop();});
        hoverProperty().addListener((o,a,b)->{if(!b&&isVisible())idle.playFromStart();});
        idle.playFromStart();
    }
    public void activity(String text) { activity.setText(text); }

    public void expanded(boolean expanded) {
        content.setVisible(expanded); content.setManaged(expanded);
        setVisible(expanded); setManaged(expanded);
    }

    public VBox content() { return content; }

    /** Falls back to two rows when a narrow window cannot fit all three groups. */
    private static final class FooterRow extends Pane {
        private final HBox left, center, right;
        FooterRow(HBox left, HBox center, HBox right) {
            this.left = left; this.center = center; this.right = right;
            getChildren().addAll(left, center, right);
            left.setAlignment(Pos.CENTER_LEFT); right.setAlignment(Pos.CENTER_RIGHT);
            setMinWidth(0);
        }
        @Override public Orientation getContentBias() { return Orientation.HORIZONTAL; }
        private boolean stacked(double w) {
            return w > 0 && w < center.prefWidth(-1) + 2 * Math.max(left.prefWidth(-1), right.prefWidth(-1)) + 32;
        }
        @Override protected double computePrefWidth(double h) { return 1000; }
        @Override protected double computePrefHeight(double w) { return stacked(w) ? 108 : 56; }
        @Override protected void layoutChildren() {
            double w = getWidth();
            boolean stack = stacked(w);
            double cw = center.prefWidth(-1), ch = center.prefHeight(cw);
            double side = stack ? w / 2 : (w - cw) / 2 - 16;
            left.resizeRelocate(0, 0, Math.max(0, side), stack ? 44 : 56);
            right.resizeRelocate(w - side, 0, Math.max(0, side), stack ? 44 : 56);
            center.resizeRelocate((w - cw) / 2, stack ? 52 : (56 - ch) / 2, cw, ch);
        }
    }
}
