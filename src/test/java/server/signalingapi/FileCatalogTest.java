package server.signalingapi;
import common.filetransfer.FileMetadata;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FileCatalogTest {
    private FileMetadata file(long id) { return new FileMetadata(id, 1, 1, "Owner", "file"+id, "text/plain", 10, "a".repeat(64), "2026-12-09T00:00:00Z"); }
    @Test void transportsCanReuseIdsAndOnlyChangedMetadataIsSent() throws Exception {
        var catalog = new FileCatalog();
        var first = catalog.update("r", List.of(file(1)), List.of(file(1)), List.of(file(1)));
        assertEquals(3, first.getAsJsonArray("added").size());
        assertNull(catalog.update("r", List.of(file(1)), List.of(file(1)), List.of(file(1))));
        var delta = catalog.update("r", List.of(file(1)), List.of(), List.of(file(2)));
        assertEquals(1, delta.getAsJsonArray("added").size());
        assertEquals(2, delta.getAsJsonArray("removed").size());
        assertEquals(first.get("version").getAsLong(), delta.get("baseVersion").getAsLong());
        assertEquals(2, catalog.page("r", new JsonObject()).getAsJsonArray("files").size());
    }
    @Test void snapshotPagesRejectConcurrentChanges() throws Exception {
        var catalog = new FileCatalog();
        var files = java.util.stream.LongStream.rangeClosed(1, 8).mapToObj(this::file).toList();
        catalog.update("r", files, List.of(), List.of());
        var page = catalog.page("r", new JsonObject());
        assertTrue(page.get("more").getAsBoolean());
        var request = new JsonObject();
        request.add("version", page.get("version")); request.add("offset", page.get("next"));
        catalog.update("r", List.of(), List.of(), List.of());
        assertThrows(common.signaling.SignalException.class, () -> catalog.page("r", request));
    }
}
