package client.UI.dialogs;

import client.UI.components.Ui;
import client.media.WindowsDesktop;
import client.scan.*;
import client.scan.ScanResult.*;
import javafx.animation.*;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.stage.Window;
import javafx.util.Duration;
import client.scan.ScanResult.Region;
import java.util.UUID;
import java.util.function.*;

/** The menu, recognition and crops all use one immutable snapshot, never the live ImageView. */
public final class ScreenScanDialog {
    private final ScreenReader reader;
    private final Supplier<Image> frame;
    private final BooleanSupplier current;
    private final Dialog<Void> dialog = new Dialog<>();
    private final Canvas overlay = new Canvas();
    private final ImageView photo = new ImageView();
    private final ListView<Hit> items = new ListView<>();
    private final TextArea text = new TextArea();
    private final Label status = Ui.label("Chọn chế độ quét", "muted");
    private final ToggleButton crop = new ToggleButton("Chọn vùng");
    private final Button qr = Ui.button("Quét mã QR","primary",()->run(true,null));
    private final Button ocr = Ui.button("Nhận diện văn bản","secondary",()->run(false,null));
    private final Button retry = Ui.button("Quét lại","secondary",this::retry);
    private final Button copy = Ui.button("Sao chép","primary",this::copy);
    private final Button open = Ui.button("Mở liên kết","secondary",this::openLink);
    private final Button all = Ui.button("Toàn văn","secondary",this::fullText);
    private final Timeline watch = new Timeline(new KeyFrame(Duration.millis(250),e->check()));
    private ScanResult result;
    private Region highlight;
    private Point2D drag;
    private boolean isQr, busy;
    private int revision;

    public ScreenScanDialog(Window owner, ScreenReader reader, Supplier<Image> frame, BooleanSupplier current, Runnable onClosed) {
        this.reader=reader;
        this.frame=frame;
        this.current=current;
        dialog.initOwner(owner);
        dialog.initModality(javafx.stage.Modality.NONE);
        dialog.setTitle("Quét nội dung · "+UUID.randomUUID());
        dialog.setHeaderText("Quét nội dung màn hình chia sẻ");
        dialog.setResizable(true);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        ((Button)dialog.getDialogPane().lookupButton(ButtonType.CLOSE)).setText("Đóng");
        var stage=new StackPane(photo,overlay);
        stage.setStyle("-fx-background-color:#141724; -fx-background-radius:12;");
        stage.setMinSize(160,160);
        stage.setPrefSize(0,0);
        photo.setPreserveRatio(true);
        photo.fitWidthProperty().bind(stage.widthProperty());
        photo.fitHeightProperty().bind(stage.heightProperty());
        photo.layoutBoundsProperty().addListener((o,b,v)->{
            overlay.setWidth(v.getWidth());
            overlay.setHeight(v.getHeight());
            paint();
        });
        overlay.setCursor(javafx.scene.Cursor.CROSSHAIR);
        overlay.setOnMousePressed(e->{if(!busy && e.isPrimaryButtonDown()) drag=point(e);});
        overlay.setOnMouseDragged(e->{
            if(drag==null)return;
            paint();
            var gc=overlay.getGraphicsContext2D();
            gc.setStroke(Color.DEEPSKYBLUE);
            gc.setLineWidth(2);
            gc.strokeRect(drag.getX()*sx(),drag.getY()*sy(),e.getX()-drag.getX()*sx(),e.getY()-drag.getY()*sy());
        });
        overlay.setOnMouseReleased(e->{
            if(drag==null)return;
            var a=drag; drag=null;
            select(a,point(e));
        });
        items.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Hit hit, boolean empty) {
                super.updateItem(hit, empty);
                setText(empty || hit==null ? null : (isQr ? (getIndex()+1)+". " : "")+hit);
            }
        });
        items.setPrefHeight(122);
        items.setMinHeight(50);
        items.setPlaceholder(new Label("Không có mục riêng"));
        items.getSelectionModel().selectedItemProperty().addListener((o,a,hit)->{
            if(hit!=null) showHit(hit);
        });
        text.setWrapText(true);
        text.setPromptText("Nội dung đã nhận diện");
        text.setPrefRowCount(7);
        text.setMinHeight(65);
        text.textProperty().addListener((o,a,b)->{
            copy.setDisable(b.isBlank());
            open.setVisible(ScanResult.webAddress(b)!=null);
        });
        text.selectionProperty().addListener((o,a,b)->{
            if (result!=null && !isQr && text.getText().equals(result.text())) paint();
        });
        open.managedProperty().bind(open.visibleProperty());
        var actions=new FlowPane(6,6,copy,open,all);
        var info=Ui.column(10,status,items,text,actions);
        info.setPrefWidth(345);
        info.setMinWidth(240);
        VBox.setVgrow(text,Priority.ALWAYS);
        HBox.setHgrow(stage,Priority.ALWAYS);
        var body=Ui.row(14,stage,info);
        VBox.setVgrow(body,Priority.ALWAYS);
        var root=Ui.column(12,new FlowPane(8,6,qr,ocr,crop,retry),body);
        var bounds = javafx.stage.Screen.getScreensForRectangle(owner.getX(),owner.getY(),owner.getWidth(),owner.getHeight())
                .stream().findFirst().orElse(javafx.stage.Screen.getPrimary()).getVisualBounds();
        root.setPrefSize(Math.min(1030,bounds.getWidth()*.86),Math.min(590,bounds.getHeight()*.68));
        dialog.getDialogPane().setContent(root);
        Ui.styleRoomDialog(dialog);
        watch.setCycleCount(Animation.INDEFINITE);
        dialog.setOnHidden(e->{
            revision++;watch.stop();result=null;highlight=null;
            if (busy) reader.cancelPending();
            items.getItems().clear();text.setText("");photo.setImage(null);
            onClosed.run();
        });
        dialog.setOnShown(e->{
            if(WindowsDesktop.supported()) WindowsDesktop.excludeFromCapture(WindowsDesktop.ownWindow(dialog.getTitle()));
            dialog.setTitle("Quét nội dung");
            watch.play();
        });
    }

    public boolean show() {
        if(!freeze())return false;
        idle(false);
        dialog.show();
        return true;
    }
    public void close(){dialog.close();}
    public boolean showing(){return dialog.isShowing();}
    private boolean check(){
        if(!dialog.isShowing())return false;
        if(current.getAsBoolean())return true;
        close();
        return false;
    }
    private boolean freeze() {
        Image src=frame.get();
        if(src==null || src.getPixelReader()==null || src.getWidth()*src.getHeight()>33_177_600)return false;
        photo.setImage(new WritableImage(src.getPixelReader(),(int)src.getWidth(),(int)src.getHeight()));
        return true;
    }
    private void retry(){
        if(check() && freeze())run(isQr,null);
    }
    private void idle(boolean scanned){
        qr.setDisable(busy);ocr.setDisable(busy);
        retry.setDisable(!scanned || busy);crop.setDisable(!scanned || busy);
        all.setVisible(!isQr && result!=null && !result.text().isBlank());
        all.setManaged(all.isVisible());
        copy.setDisable(text.getText().isBlank());open.setVisible(ScanResult.webAddress(text.getText())!=null);
    }
    private void run(boolean mode, Region area){
        if(busy || !check())return;
        isQr=mode; busy=true;result=null;highlight=null;drag=null;
        crop.setSelected(false);items.getItems().clear();text.setText("");
        text.setPromptText("Nội dung đã nhận diện");
        status.setText(isQr?"Đang đọc mã QR…":"Đang nhận diện chữ…");
        idle(true);paint();
        var image=photo.getImage();
        int x=area==null?0:area.x(),y=area==null?0:area.y();
        int w=area==null?(int)image.getWidth():area.width(),h=area==null?(int)image.getHeight():area.height();
        int[] pixels=new int[w*h];
        image.getPixelReader().getPixels(x,y,w,h,PixelFormat.getIntArgbInstance(),pixels,0,w);
        int id=++revision;
        reader.read(mode,pixels,w,h,x,y).whenComplete((value,error)->Platform.runLater(()->{
            if(id!=revision || !check())return;
            busy=false; result=value;
            if(error!=null)status.setText("Không thể quét. Hãy kiểm tra gói nhận diện.");
            else if(value.hits().isEmpty() && value.text().isBlank())
                status.setText("Không đọc được. Chọn vùng rõ hơn hoặc quét lại.");
            else {
                items.getItems().setAll(value.hits());
                status.setText(mode?value.hits().size()+" mã QR":"Chọn chữ trên ảnh hoặc sửa kết quả bên dưới.");
                if(!mode) fullText();
                else if(value.hits().size()==1 && !value.hits().get(0).kind().equals("Wi-Fi"))
                    items.getSelectionModel().select(0);
                else text.setPromptText("Chọn mã để xem nội dung");
            }
            idle(true);paint();
        }));
    }
    private void fullText(){
        items.getSelectionModel().clearSelection();
        highlight=null;
        text.setStyle("");text.setWrapText(true);
        text.setText(result.text());text.positionCaret(0);
        paint();
    }
    private void showHit(Hit hit){
        highlight=hit.box();
        boolean code=hit.kind().equals("Mã lập trình");
        text.setWrapText(!code);
        text.setStyle(code?"-fx-font-family:Consolas;":"");
        text.setText(hit.value());text.positionCaret(0);
        paint();
    }
    private double sx(){return overlay.getWidth()/photo.getImage().getWidth();}
    private double sy(){return overlay.getHeight()/photo.getImage().getHeight();}
    private Point2D point(MouseEvent e){
        return new Point2D(Math.clamp(e.getX()/sx(),0,photo.getImage().getWidth()),
                Math.clamp(e.getY()/sy(),0,photo.getImage().getHeight()));
    }
    private void select(Point2D a,Point2D b){
        paint();
        int x=(int)Math.min(a.getX(),b.getX()),y=(int)Math.min(a.getY(),b.getY());
        int w=(int)Math.abs(a.getX()-b.getX()),h=(int)Math.abs(a.getY()-b.getY());
        if(crop.isSelected()){
            if(w>=10 && h>=10)run(isQr,new Region(x,y,w,h,0,0));
            else status.setText("Kéo chuột để khoanh vùng lớn hơn.");
            return;
        }
        if(result==null)return;
        var rect=new Rectangle2D(x,y,Math.max(w,1),Math.max(h,1));
        if(isQr){
            for(var hit:result.hits()){
                Region r=hit.box();
                if(rect.intersects(r.x(),r.y(),r.width(),r.height())){
                    items.getSelectionModel().select(hit); items.scrollTo(hit);break;
                }
            }
        }else{
            var selected=result.words().stream().filter(r->rect.intersects(r.x(),r.y(),r.width(),r.height())).toList();
            if(!selected.isEmpty()){
                fullText();text.requestFocus();
                text.selectRange(selected.getFirst().start(),selected.getLast().end());
            }
        }
    }
    private void paint(){
        var g=overlay.getGraphicsContext2D();
        g.clearRect(0,0,overlay.getWidth(),overlay.getHeight());
        if(result==null || photo.getImage()==null)return;
        if(isQr){
            int i=0;
            for(Hit hit:result.hits()){
                var r=hit.box();
                double x=r.x()*sx(),y=r.y()*sy();
                g.setStroke(r==highlight?Color.ORANGE:Color.DEEPSKYBLUE);
                g.setLineWidth(3);g.strokeRect(x,y,r.width()*sx(),r.height()*sy());
                g.setFill(Color.web("#5043bc"));g.fillRoundRect(x,y,23,21,5,5);
                g.setFill(Color.WHITE);g.fillText(""+(++i),x+5,y+15);
            }
        }else{
            var sel=text.getSelection();
            int from=highlight==null?sel.getStart():highlight.start(),to=highlight==null?sel.getEnd():highlight.end();
            for(var r:result.words()) {
                boolean chosen=to>from && r.end()>from && r.start()<to;
                g.setFill(Color.rgb(73,150,255,chosen?.45:.09));
                g.fillRect(r.x()*sx(),r.y()*sy(),r.width()*sx(),r.height()*sy());
            }
        }
    }
    private void copy(){
        if(!check())return;
        var data=new ClipboardContent();
        data.putString(text.getSelectedText().isEmpty()?text.getText():text.getSelectedText());
        status.setText(Clipboard.getSystemClipboard().setContent(data)?"Đã sao chép":"Không sao chép được");
    }
    private void openLink(){
        var uri=ScanResult.webAddress(text.getText());
        if(uri==null || !check())return;
        Thread.ofVirtual().start(()->{
            try { java.awt.Desktop.getDesktop().browse(uri); }
            catch(Exception error){ Platform.runLater(()->{ if(check())status.setText("Không mở được trình duyệt."); }); }
        });
    }
}
