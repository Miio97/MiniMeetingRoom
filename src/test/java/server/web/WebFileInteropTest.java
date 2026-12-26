package server.web;

import server.api.ApiRouter;
import server.api.ApiServer;
import server.api.middleware.WebOrigins;

import client.filetransfer.FileTransferClient;
import common.auth.AuthResponse;
import common.filetransfer.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import server.auth.*;
import server.filetransfer.*;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Actual HTTPS -> shared JDBC/storage -> JavaFX TCP/TLS and reverse, on isolated H2 only. */
class WebFileInteropTest {
    @TempDir Path directory;
    @Test void httpsAndDesktopExchangeFilesAndEnforceMembership() throws Exception {
        String url = "jdbc:h2:mem:webfiles_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1";
        ConnectionProvider connections = () -> DriverManager.getConnection(url);
        String token1 = WebTestSupport.TOKEN, token2 = "B".repeat(43), token3 = "C".repeat(43);
        try (var connection = connections.getConnection(); var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE Nguoi_Dung(Ma_Nguoi_Dung BIGINT PRIMARY KEY, Ten_Hien_Thi VARCHAR(100), Trang_Thai VARCHAR(30))");
            sql.execute("CREATE TABLE Phien_Dang_Nhap(Ma_Phien BIGINT AUTO_INCREMENT PRIMARY KEY, Ma_Nguoi_Dung BIGINT, Token_Bam VARCHAR(43), Het_Han_Luc TIMESTAMP, Thu_Hoi_Luc TIMESTAMP)");
            sql.execute("CREATE TABLE Phong_Hop(Ma_Phong BIGINT PRIMARY KEY, Ten_Phong VARCHAR(100), Ma_Phong_Tham_Gia VARCHAR(64), So_Nguoi_Toi_Da INT, Ma_Chu_Phong BIGINT, Ma_PIN_Bam VARCHAR(100), Da_Khoa BOOLEAN, Trang_Thai VARCHAR(30), Ngay_Dong TIMESTAMP)");
            sql.execute("CREATE TABLE Thanh_Vien_Phong(Ma_Thanh_Vien_Phong BIGINT AUTO_INCREMENT PRIMARY KEY, Ma_Phong BIGINT, Ma_Nguoi_Dung BIGINT, Roi_Phong_Luc TIMESTAMP)");
            sql.execute("CREATE TABLE MMR_Phong_Van_Hanh(Ma_Phong BIGINT PRIMARY KEY, Server_Epoch VARCHAR(96), Room_Opaque_ID VARCHAR(96))");
            sql.execute("CREATE TABLE Tin_Nhan(Ma_Tin_Nhan BIGINT AUTO_INCREMENT PRIMARY KEY, Ma_Phong BIGINT, Ma_Nguoi_Gui BIGINT, Loai_Tin_Nhan VARCHAR(20), Noi_Dung VARCHAR(4000), Ngay_Gui TIMESTAMP, Ngay_Xoa TIMESTAMP)");
            sql.execute("CREATE TABLE Tep_Dinh_Kem(Ma_Tep BIGINT AUTO_INCREMENT PRIMARY KEY, Ma_Tin_Nhan BIGINT, Ten_Tep_Goc VARCHAR(255), Duong_Dan_Luu_Tru VARCHAR(500), Loai_MIME VARCHAR(100), Kich_Thuoc_Byte BIGINT, Ma_Kiem_Tra VARCHAR(64), Ngay_Tao TIMESTAMP, Transfer_Id VARCHAR(36) UNIQUE)");
            for (int user = 1; user <= 3; user++) {
                sql.execute("INSERT INTO Nguoi_Dung VALUES(" + user + ",'User " + user + "','HOAT_DONG')");
                String hash = AuthService.tokenHash(List.of(token1, token2, token3).get(user - 1));
                sql.execute("INSERT INTO Phien_Dang_Nhap(Ma_Nguoi_Dung,Token_Bam,Het_Han_Luc) VALUES(" + user + ",'" + hash + "',TIMESTAMP '2099-01-01 00:00:00')");
            }
            sql.execute("INSERT INTO Phong_Hop VALUES(1,'Interop','MMR-TEST',10,1,NULL,FALSE,'DANG_HOAT_DONG',NULL)");
            sql.execute("INSERT INTO Thanh_Vien_Phong(Ma_Phong,Ma_Nguoi_Dung) VALUES(1,1),(1,2)");
            sql.execute("INSERT INTO MMR_Phong_Van_Hanh VALUES(1,'test-epoch','room-opaque')");
        }
        var repository = new FileMetadataRepository(connections);
        repository.roomSessionGate((room, user, hash) -> user == 1 || user == 2);
        var config = new TransferConfig(true, "127.0.0.1", 0, 65536, 4, 2, 10000,
                directory.resolve("storage"), 1024 * 1024, 16 * 1024 * 1024, 4, Duration.ofHours(1), true);
        var tls = WebTestSupport.serverTls(directory);
        try (var storage = new FileStorageService(config.storagePath(), config.quotaBytes(), config.maxFileBytes(), 4, config.expiry(), true)) {
            var service = new FileTransferService(repository, storage, config);
            try (var tcp = new FileTransferServer(tls, config, repository, storage, service);
                 var api = new ApiServer(tls, new InetSocketAddress("127.0.0.1", 0),
                         new WebOrigins("https://meeting.test"),
                         new ApiRouter(request -> AuthResponse.ok("ok", null, null, null),
                                 new SessionValidator(connections, Clock.systemUTC()), null, null, service,
                                 "wss://meeting.test/signaling"), new StaticFileHandler(directory));
                 var http = HttpClient.newBuilder().sslContext(WebTestSupport.clientTls()).build();
                 var desktop = new FileTransferClient("localhost", tcp.port(), WebTestSupport.clientTls(), 10000)) {
                tcp.start(); api.start();
                assertEquals("INVALID_REQUEST", assertThrows(TransferException.class,
                        () -> desktop.createRoom(token1, "Legacy", "", 10)).code());
                assertEquals("INVALID_REQUEST", assertThrows(TransferException.class,
                        () -> desktop.joinRoom(token1, "MMR-TEST", "")).code());
                assertEquals("INVALID_REQUEST", assertThrows(TransferException.class,
                        () -> desktop.leaveRoom(token1, 1)).code());
                byte[] source = new byte[70000]; new Random(7).nextBytes(source);
                String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
                UUID id = UUID.randomUUID();
                var uploadHeader = TransferProtocol.json(Map.of("roomId", 1, "roomIdentity", "room-opaque",
                        "originalName", "web.bin", "mimeType", "application/octet-stream", "sizeBytes", source.length, "checksum", checksum));
                var body = new ByteArrayOutputStream();
                var output = new DataOutputStream(body);
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_INIT, id, uploadHeader, new byte[0]));
                for (int offset = 0; offset < source.length; offset += 65536)
                    TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_CHUNK, id,
                            TransferProtocol.json(Map.of("offset", offset)), Arrays.copyOfRange(source, offset, Math.min(source.length, offset + 65536))));
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_COMPLETE, id, new com.google.gson.JsonObject(), new byte[0]));
                assertEquals(512L * 1048576, FileTransferService.webMaximum());
                var blocked = exchange(http, api.port(), token1, body.toByteArray());
                assertEquals("FILES_DISABLED", blocked.getLast().header().get("code").getAsString());
                server.admin.FilePolicyFixture.enable(8);
                assertEquals(8L * 1048576, FileTransferService.webMaximum());
                assertEquals(config.maxFileBytes(), service.webStorageMaximum());
                var prefix = Arrays.copyOf(source, 65536);
                body.reset();
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_INIT, id, uploadHeader, new byte[0]));
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_CHUNK, id,
                        TransferProtocol.json(Map.of("offset", 0)), prefix));
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.TRANSFER_STATUS, id,
                        new com.google.gson.JsonObject(), new byte[0]));
                var first = exchange(http, api.port(), token1, body.toByteArray());
                assertEquals(65536, first.getLast().header().get("offset").getAsLong());
                body.reset();
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_INIT, id, uploadHeader, new byte[0]));
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_CHUNK, id,
                        TransferProtocol.json(Map.of("offset", 65536)), Arrays.copyOfRange(source, 65536, source.length)));
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.UPLOAD_COMPLETE, id, new com.google.gson.JsonObject(), new byte[0]));
                var uploaded = exchange(http, api.port(), token1, body.toByteArray());
                assertEquals(TransferProtocol.Type.UPLOAD_ACCEPT, uploaded.get(0).type());
                var file = TransferProtocol.GSON.fromJson(uploaded.getLast().header(), FileMetadata.class);
                Path downloaded = directory.resolve("desktop.bin");
                desktop.download(token2, file, downloaded, new FileTransferClient.Cancellation(), null);
                assertArrayEquals(source, Files.readAllBytes(downloaded));

                Path desktopSource = directory.resolve("desktop-upload.bin"); Files.write(desktopSource, source);
                var prepared = desktop.prepareUpload(1, desktopSource, UUID.randomUUID(), new FileTransferClient.Cancellation(), null);
                var desktopFile = desktop.upload(token2, prepared, new FileTransferClient.Cancellation(), null);
                body.reset();
                TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.DOWNLOAD_REQUEST, UUID.randomUUID(),
                        TransferProtocol.json(Map.of("fileId", desktopFile.id(), "offset", 0, "checksum", desktopFile.checksum())), new byte[0]));
                var webDownload = exchange(http, api.port(), token1, body.toByteArray());
                assertEquals(TransferProtocol.Type.DOWNLOAD_COMPLETE, webDownload.getLast().type());
                var result = new ByteArrayOutputStream();
                for (var frame : webDownload) if (frame.type() == TransferProtocol.Type.DOWNLOAD_CHUNK) result.write(frame.payload());
                assertArrayEquals(source, result.toByteArray());
                var denied = exchange(http, api.port(), token3, body.toByteArray());
                assertEquals(TransferProtocol.Type.ERROR, denied.getLast().type());
                assertEquals("PERMISSION_DENIED", denied.getLast().header().get("code").getAsString());
            }
        } finally {
            server.admin.FilePolicyFixture.clear();
            try (var connection = connections.getConnection(); var sql = connection.createStatement()) { sql.execute("DROP ALL OBJECTS"); }
        }
    }
    private static List<TransferProtocol.Frame> exchange(HttpClient client, int port, String token, byte[] body) throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/api/v1/transfers"))
                .header("Content-Type", "application/vnd.minimeeting.transfer").header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());
        var input = new DataInputStream(new ByteArrayInputStream(response.body()));
        var frames = new ArrayList<TransferProtocol.Frame>();
        while (input.available() > 0) frames.add(TransferProtocol.read(input));
        return frames;
    }
}
