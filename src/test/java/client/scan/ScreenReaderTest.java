package client.scan;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.*;
import static org.junit.jupiter.api.Assertions.*;

class ScreenReaderTest {
    @Test void multipleCodesAndCropCoordinates() throws Exception {
        var image=new BufferedImage(900,400,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setColor(Color.WHITE);g.fillRect(0,0,900,400);g.dispose();
        for(int i=0;i<2;i++){
            var bits=new QRCodeWriter().encode(i==0?"https://example.org":"WIFI:T:WPA;S:Demo;P:demo-pass;;",
                    BarcodeFormat.QR_CODE,280,280);
            for(int y=0;y<280;y++) for(int x=0;x<280;x++)
                if(bits.get(x,y)) image.setRGB(x+40+450*i,y+60,0);
        }
        var hits=ScreenReader.codes(image.getRGB(0,0,900,400,null,0,900),900,400,0,0).hits();
        assertEquals(2,hits.size());
        var crop=ScreenReader.codes(image.getRGB(450,0,450,400,null,0,450),450,400,450,0).hits();
        assertEquals(1,crop.size());
        assertTrue(crop.get(0).box().x()>450);
        assertEquals("Wi-Fi",crop.get(0).kind());
        assertFalse(crop.get(0).toString().contains("demo-pass"));
        assertTrue(ScreenReader.codes(new int[10000],100,100,0,0).hits().isEmpty());
    }
    @Test void webOnly() {
        for(String bad:new String[]{"file:///C:/foo","javascript:alert(1)","https://me@host.test","https://bad url"})
            assertNull(ScanResult.webAddress(bad));
        assertEquals("https",ScanResult.webAddress("www.example.org").getScheme());
    }
    @Test void typedLinksAndWordOffsets(){
        var tsv=new StringBuilder();
        int n=0;
        for(var line:new String[]{"Điểm danh","https://example.org","teacher@example.org","10.2.3.4:8080","0901 234 567","Mã lớp: MMR-123","int main() {"})
            tsv.append("5\t1\t1\t1\t").append(++n).append("\t1\t10\t20\t200\t30\t99\t").append(line).append('\n');
        var r=ScanResult.tsv(tsv.toString(),40,50);
        assertEquals(50,r.words().get(0).x());
        assertEquals(7,r.words().size());
        assertEquals(java.util.List.of("Website","Email","IP","Điện thoại","Mã tham gia","Mã lập trình"),
                r.hits().stream().map(ScanResult.Hit::kind).toList());
        for(var hit:r.hits())assertEquals(hit.value(),r.text().substring(hit.box().start(),hit.box().end()));
    }
    @Test @EnabledOnOs(OS.WINDOWS)
    void realBilingualOcr() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isRegularFile(java.nio.file.Path.of(".tools/scanner/vie.traineddata")));
        var image=new BufferedImage(1024,270,BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        g.setColor(Color.WHITE);g.fillRect(0,0,1024,270);g.setColor(Color.BLACK);
        g.setFont(new Font("Arial",Font.PLAIN,43));
        g.drawString("Điểm danh lớp học mạng máy tính",40,88);
        g.drawString("https://example.org/class",40,190);
        g.dispose();
        try(var reader=new ScreenReader()){
            for(int i=0;i<2;i++){
                var out=reader.read(false,image.getRGB(0,0,1024,270,null,0,1024),1024,270,0,0).get(20,TimeUnit.SECONDS);
                assertTrue(out.text().contains("lớp học"),out.text());
                assertTrue(out.hits().stream().anyMatch(h->h.value().equals("https://example.org/class")),out.text());
            }
        }
    }
}
