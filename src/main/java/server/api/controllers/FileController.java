package server.api.controllers;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import common.filetransfer.TransferException;
import common.filetransfer.TransferProtocol;
import server.api.ApiError;
import server.filetransfer.FileTransferService;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;

public final class FileController {
    private static final String CONTENT_TYPE = "application/vnd.minimeeting.transfer";
    private final FileTransferService files;

    public FileController(FileTransferService files) {
        this.files = files;
    }

    public boolean enabled() { return files != null; }

    public boolean supportsResume() { return enabled() && files.supportsResume(); }

    public long storageMaximum() {
        return enabled() && server.admin.AdminPolicy.fileBackup() ? files.webStorageMaximum() : 0;
    }

    public void transfer(HttpExchange exchange, String token) throws IOException {
        if (!enabled()) throw new ApiError(503, "FILES_DISABLED");
        if (!CONTENT_TYPE.equals(exchange.getRequestHeaders().getFirst("Content-Type")))
            throw new ApiError(415, "TRANSFER_CONTENT_TYPE");

        DataInputStream input = new DataInputStream(exchange.getRequestBody());
        var initial = TransferProtocol.read(input);
        if (!FileTransferService.FILE_COMMANDS.contains(initial.type())) throw new ApiError(400, "INVALID_REQUEST");
        JsonObject header = initial.header().deepCopy();
        header.addProperty("token", token);
        var request = new TransferProtocol.Frame(initial.type(), initial.transferId(), header, initial.payload());
        exchange.getResponseHeaders().set("Content-Type", CONTENT_TYPE);
        // An upload may be rejected before the request body has been consumed.
        if (initial.type() == TransferProtocol.Type.UPLOAD_INIT)
            exchange.getResponseHeaders().set("Connection", "close");
        exchange.sendResponseHeaders(200, 0);
        DataOutputStream output = new DataOutputStream(exchange.getResponseBody());
        try {
            files.handle(request, input, output, () -> {}, files.webStorageMaximum());
        } catch (TransferException failure) {
            TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.ERROR,
                    request.transferId(), TransferProtocol.json(Map.of("code", failure.code(),
                            "message", failure.getMessage())), new byte[0]));
        } catch (SQLException failure) {
            TransferProtocol.write(output, new TransferProtocol.Frame(TransferProtocol.Type.ERROR,
                    request.transferId(), TransferProtocol.json(Map.of("code", "DATABASE_UNAVAILABLE")), new byte[0]));
        }
    }
}
