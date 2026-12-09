package client.filetransfer;
import com.google.gson.*;
import org.junit.jupiter.api.Test;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class FileMetadataCacheTest {
    @Test void listUsesLocalMetadataUntilVersionGap() throws Exception {
        var calls = new AtomicInteger();
        try (var files = new PeerFileClient(InetAddress::getLoopbackAddress, (type, body) -> {
            assertEquals("FILES_WATCH", type);
            calls.incrementAndGet();
            return JsonParser.parseString("{\"version\":2,\"files\":[],\"more\":false,\"next\":0}").getAsJsonObject();
        })) {
            var cancellation = new FileTransferClient.Cancellation();
            assertTrue(files.listFiles(0,cancellation,true).isEmpty());
            var delta = JsonParser.parseString("{\"baseVersion\":2,\"version\":3,\"added\":[],\"removed\":[]}").getAsJsonObject();
            var file = new Gson().toJsonTree(new common.filetransfer.FileMetadata(1,1,1,"Owner",
                    "x.txt","text/plain",1,"a".repeat(64),"2026-12-09T00:00:00Z")).getAsJsonObject();
            file.addProperty("transport","rtc");
            delta.getAsJsonArray("added").add(file);
            files.fileDelta(delta);
            assertEquals(1,files.listFiles(0,cancellation,true).size());
            assertEquals(1,calls.get());
            files.fileDelta(JsonParser.parseString("{\"baseVersion\":8,\"version\":9,\"added\":[],\"removed\":[]}").getAsJsonObject());
            assertTrue(files.listFiles(0,cancellation,true).isEmpty());
            assertEquals(2,calls.get());
        }
    }
}
