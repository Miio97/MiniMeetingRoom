package client.scan;

import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import com.sun.jna.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static client.scan.ScanResult.*;

/** One reader per meeting. Only the reader thread touches the native handle. */
public final class ScreenReader implements AutoCloseable {
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("screen-scan").factory());
    private ScheduledFuture<?> expiry;
    private NativeLibrary lept;
    private Ocr api;
    private Pointer engine;
    private boolean closed;
    private Future<?> task;
    private CompletableFuture<ScanResult> pending;

    public ScreenReader() {
        worker.setRemoveOnCancelPolicy(true);
        worker.setKeepAliveTime(65,TimeUnit.SECONDS);
        worker.allowCoreThreadTimeOut(true);
        worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }
    public synchronized CompletableFuture<ScanResult> read(boolean qr, int[] pixels, int w, int h, int x, int y) {
        if (closed) return CompletableFuture.failedFuture(new CancellationException());
        cancelPending();
        var result = new CompletableFuture<ScanResult>();
        pending = result;
        task=worker.submit(()->{
            try {
                result.complete(qr ? codes(pixels,w,h,x,y) : recognize(pixels,w,h,x,y));
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        result.whenComplete((value,error) -> {
            synchronized (this) {
                if (pending == result) pending = null;
            }
        });
        return result;
    }

    public synchronized void cancelPending() {
        if (task!=null) task.cancel(false);
        if (pending!=null) pending.cancel(false);
    }

    static ScanResult codes(int[] rgb, int w, int h, int left, int top) {
        var lum = new RGBLuminanceSource(w,h,rgb);
        var hits=new ArrayList<Hit>();
        for (var input : List.of(lum,lum.invert())) {
            try {
                var bitmap=new BinaryBitmap(new HybridBinarizer(input));
                var all=new QRCodeMultiReader().decodeMultiple(bitmap,Map.of(DecodeHintType.TRY_HARDER,true));
                for (var item:all) {
                    float x1=w,y1=h,x2=0,y2=0;
                    for (var p:item.getResultPoints()) {
                        x1=Math.min(x1,p.getX()); x2=Math.max(x2,p.getX());
                        y1=Math.min(y1,p.getY()); y2=Math.max(y2,p.getY());
                    }
                    int pad=(int)(Math.max(x2-x1,y2-y1)*.15)+3;
                    int x=Math.max(0,(int)x1-pad),y=Math.max(0,(int)y1-pad);
                    var box=new Region(left+x,top+y,Math.min(w,(int)x2+pad)-x,Math.min(h,(int)y2+pad)-y,0,0);
                    hits.add(ScanResult.qr(item,box));
                }
            } catch (NotFoundException missing) { /* Try the other polarity. */ }
        }
        return new ScanResult("",List.of(),hits);
    }
    interface Ocr extends Library {
        Pointer TessBaseAPICreate();
        int TessBaseAPIInit3(Pointer p,String path,String languages);
        void TessBaseAPISetPageSegMode(Pointer p,int mode);
        void TessBaseAPISetImage(Pointer p,byte[] pixels,int width,int height,int channels,int stride);
        void TessBaseAPISetSourceResolution(Pointer p,int ppi);
        Pointer TessBaseAPIGetTsvText(Pointer p,int page);
        void TessDeleteText(Pointer text);
        void TessBaseAPIClear(Pointer p);
        void TessBaseAPIDelete(Pointer p);
    }

    private void startEngine() throws Exception {
        if (engine!=null) return;
        Path location=Path.of(ScreenReader.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path dir=Files.isDirectory(location)?location:location.getParent();
        if (dir.endsWith("target/classes")) dir=dir.getParent();
        Path folder=dir.getParent().resolve(dir.endsWith("app")?"tools/scanner":".tools/scanner");
        if (!Files.isRegularFile(folder.resolve("vie.traineddata"))) throw new IllegalStateException("SCANNER_ASSETS");
        lept=NativeLibrary.getInstance(folder.resolve("libleptonica1850.dll").toString());
        api=Native.load(folder.resolve("libtesseract551.dll").toString(),Ocr.class,
                Map.of(Library.OPTION_STRING_ENCODING,"UTF-8"));
        Pointer handle=api.TessBaseAPICreate();
        if (handle==null) throw new IllegalStateException("OCR_INIT");
        try {
            if (api.TessBaseAPIInit3(handle,folder.toString(),"vie+eng")!=0)
                throw new IllegalStateException("OCR_INIT");
            api.TessBaseAPISetPageSegMode(handle,11);
            engine=handle;
        } finally {
            if (engine==null) api.TessBaseAPIDelete(handle);
        }
    }
    private ScanResult recognize(int[] rgb,int width,int height,int x,int y) throws Exception {
        if (expiry!=null) expiry.cancel(false);
        byte[] gray=new byte[rgb.length];
        for(int i=0;i<gray.length;i++) {
            int c=rgb[i];
            gray[i]=(byte)((77*(c>>16&255)+150*(c>>8&255)+29*(c&255))>>8);
        }
        startEngine();
        Pointer tsv=null;
        try {
            api.TessBaseAPISetImage(engine,gray,width,height,1,width);
            api.TessBaseAPISetSourceResolution(engine,150);
            tsv=api.TessBaseAPIGetTsvText(engine,0);
            if(tsv==null) throw new IllegalStateException("OCR_FAILED");
            return ScanResult.tsv(tsv.getString(0,"UTF-8"),x,y);
        } finally {
            if(tsv!=null) api.TessDeleteText(tsv);
            api.TessBaseAPIClear(engine);
            synchronized(this) {
                if (!closed) expiry=worker.schedule(this::release,60,TimeUnit.SECONDS);
            }
        }
    }
    private void release() {
        if(engine!=null) api.TessBaseAPIDelete(engine);
        engine=null;
        api=null;
        lept=null;
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed=true;
        cancelPending();
        if(expiry!=null) expiry.cancel(false);
        worker.execute(this::release);
        worker.shutdown();
    }
}
