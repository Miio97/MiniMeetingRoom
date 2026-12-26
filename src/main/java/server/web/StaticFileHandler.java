package server.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import server.api.ApiError;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;

/** Serves the Flutter build and its versioned assets on the existing HTTPS listener. */
public final class StaticFileHandler implements HttpHandler {
    private final Path staticRoot;
    private record AssetStamp(Path path, long size, FileTime modified) {}
    private List<AssetStamp> webAssets = List.of();
    private String webBuild;

    public StaticFileHandler(Path staticRoot) {
        this.staticRoot = staticRoot.toAbsolutePath().normalize();
    }

    private synchronized String webBuild(boolean openingPage) throws IOException {
        // A Flutter build may be replaced while meetings are running. Check
        // the file list on navigation only, never rehash the SDK per request.
        if (webBuild != null && !openingPage) return webBuild;
        var assets = new ArrayList<AssetStamp>();
        try (var paths = Files.walk(staticRoot)) {
            for (var path : paths.sorted().toList()) {
                var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isRegularFile()) assets.add(new AssetStamp(path, attrs.size(), attrs.lastModifiedTime()));
            }
        }
        if (webBuild != null && webAssets.equals(assets)) return webBuild;
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (var asset : assets) {
                digest.update(staticRoot.relativize(asset.path()).toString().getBytes(StandardCharsets.UTF_8));
                try (var stream = Files.newInputStream(asset.path())) {
                    int count;
                    while ((count = stream.read(buffer)) >= 0) digest.update(buffer, 0, count);
                }
            }
            webAssets = assets;
            return webBuild = java.util.HexFormat.of().formatHex(digest.digest()).substring(0, 24);
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    @Override public void handle(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("GET")) throw new ApiError(405, "METHOD_NOT_ALLOWED");
        String relative = exchange.getRequestURI().getPath();
        String build = webBuild(relative.equals("/") || relative.equals("/index.html"));
        boolean versioned = relative.startsWith("/_build/" + build + "/");
        if (versioned) relative = relative.substring(("/_build/" + build).length());
        else if (relative.startsWith("/_build/")) throw new ApiError(404, "BUILD_EXPIRED");
        Path file = staticRoot.resolve(relative.equals("/") ? "index.html" : relative.substring(1)).normalize();
        if (!file.startsWith(staticRoot) || !Files.isRegularFile(file)
                || !file.toRealPath().startsWith(staticRoot.toRealPath()))
            throw new ApiError(404, "NOT_FOUND");
        String name = file.getFileName().toString();
        String type = name.endsWith(".html") ? "text/html; charset=utf-8"
                : name.endsWith(".js") || name.endsWith(".mjs") ? "application/javascript"
                : name.endsWith(".wasm") ? "application/wasm"
                : name.endsWith(".ttf") ? "font/ttf"
                : name.endsWith(".otf") ? "font/otf"
                : name.endsWith(".json") ? "application/json"
                : name.endsWith(".css") ? "text/css"
                : name.endsWith(".png") ? "image/png"
                : name.endsWith(".svg") ? "image/svg+xml"
                : name.endsWith(".ico") ? "image/x-icon" : "application/octet-stream";
        exchange.getResponseHeaders().set("Content-Type", type);
        boolean startup = name.equals("index.html") || name.equals("flutter_bootstrap.js") || name.equals("version.json") || name.equals("flutter_service_worker.js");
        exchange.getResponseHeaders().set("Cache-Control", versioned && !startup ?
                "public, max-age=31536000, immutable" : "no-cache");
        String etag = "\"" + build + "-" + Files.size(file) + "\"";
        exchange.getResponseHeaders().set("ETag", etag);
        if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
            exchange.sendResponseHeaders(304, -1); return;
        }
        if (name.equals("index.html")) {
            String base = "<base href=\"/_build/" + build + "/\">";
            byte[] html = Files.readString(file).replace("<base href=\"/\" data-versioned>", base)
                    .replace("<base href=\"/\">", base)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, html.length);
            exchange.getResponseBody().write(html);
        } else {
            exchange.sendResponseHeaders(200, Files.size(file));
            Files.copy(file, exchange.getResponseBody());
        }
    }
}
