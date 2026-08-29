package cn.mcbowser.client.browser;

import cn.mcbowser.McBowser;
import cn.mcbowser.client.McBowserClientConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Exposes an in-memory, loopback-only WebM stream for stock CEF. FFmpeg decodes
 * the remote H.264/AAC input and writes VP8/Opus directly to the HTTP response;
 * no converted video is stored on disk.
 */
final class LocalMediaRelay {
    private static final String PARSER_PREFIX = "http://ckapi.sevenbrothers.cn/bili/api?id=";
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/151.0.0.0 Safari/537.36";
    private static final String EMBEDDED_FFMPEG = "/offline-media/windows-x64/ffmpeg.exe";
    private static final String EMBEDDED_LICENSE = "/offline-media/windows-x64/LICENSE.txt";
    private static final String EMBEDDED_README = "/offline-media/windows-x64/README.txt";
    private static final String FFMPEG_SHA256 = "227AF0691433B703FFC5725E47F7D06EEFC34B4A72E7870E73D30E2CDA483ECF";
    private static final Map<String, StreamSpec> STREAMS = new ConcurrentHashMap<>();
    private static final Map<DisplayBrowserManager.Session, String> SESSION_TOKENS = new ConcurrentHashMap<>();
    private static final ExecutorService HTTP_WORKERS = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "MC Bowser media relay");
        thread.setDaemon(true);
        return thread;
    });

    private static volatile HttpServer server;
    private static volatile Path ffmpegExecutable;

    private LocalMediaRelay() {}

    static String open(DisplayBrowserManager.Session session, String sourceUrl, double elapsedSeconds,
                       boolean looping) throws IOException {
        validateSource(sourceUrl);
        HttpServer running = ensureServer();
        Path ffmpeg = resolveFfmpeg();
        close(session);

        String token = UUID.randomUUID().toString().replace("-", "");
        StreamSpec spec = new StreamSpec(ffmpeg, sourceUrl, Math.max(0.0, elapsedSeconds),
                McBowserClientConfig.videoQuality(), looping);
        STREAMS.put(token, spec);
        SESSION_TOKENS.put(session, token);
        return "http://127.0.0.1:" + running.getAddress().getPort() + "/watch/" + token;
    }

    static void close(DisplayBrowserManager.Session session) {
        String token = SESSION_TOKENS.remove(session);
        if (token == null) return;
        StreamSpec spec = STREAMS.remove(token);
        if (spec != null) spec.stop();
    }

    private static synchronized HttpServer ensureServer() throws IOException {
        if (server != null) return server;
        HttpServer created = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        created.createContext("/watch/", LocalMediaRelay::servePlayer);
        created.createContext("/stream/", LocalMediaRelay::serveStream);
        created.setExecutor(HTTP_WORKERS);
        created.start();
        server = created;
        McBowser.LOGGER.info("Local compatibility media relay listening on 127.0.0.1:{}",
                created.getAddress().getPort());
        return created;
    }

    private static void servePlayer(HttpExchange exchange) throws IOException {
        String token = tokenFromPath(exchange, "/watch/");
        StreamSpec spec = token == null ? null : STREAMS.get(token);
        if (spec == null) {
            sendText(exchange, 404, "Playback session is no longer available.");
            return;
        }
        if (!exchange.getRequestMethod().equalsIgnoreCase("GET")) {
            exchange.getResponseHeaders().set("Allow", "GET");
            sendText(exchange, 405, "Method not allowed.");
            return;
        }
        String endedHandler = spec.looping() ? """
                video.addEventListener('ended',()=>{
                  video.src='/stream/%s?restart=1&t='+Date.now();
                  video.load();video.play().catch(()=>{});
                });
                """.formatted(token) : "";
        String html = """
                <!doctype html><html><head><meta charset="utf-8"><style>
                html,body{margin:0;width:100%%;height:100%%;overflow:hidden;background:#000}
                video{display:block;width:100vw;height:100vh;object-fit:contain;background:#000}
                #error{display:none;position:fixed;inset:0;place-items:center;color:#fff;
                  background:#000;font:18px sans-serif;text-align:center;padding:24px}
                </style></head><body><video id="video" controls autoplay playsinline
                src="/stream/%s"></video><div id="error">视频流转换失败，请退出后重试。</div><script>
                 const video=document.getElementById('video');
                 video.volume=1;video.muted=false;video.play().catch(()=>{});
                 %s
                 video.addEventListener('error',()=>{document.getElementById('error').style.display='grid'});
                 </script></body></html>
                """.formatted(token, endedHandler);
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static void serveStream(HttpExchange exchange) throws IOException {
        String token = tokenFromPath(exchange, "/stream/");
        StreamSpec spec = token == null ? null : STREAMS.get(token);
        if (spec == null) {
            sendText(exchange, 404, "Playback session is no longer available.");
            return;
        }
        if (exchange.getRequestMethod().equalsIgnoreCase("HEAD")) {
            exchange.getResponseHeaders().set("Content-Type", "video/webm");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
        }
        if (!exchange.getRequestMethod().equalsIgnoreCase("GET")) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            sendText(exchange, 405, "Method not allowed.");
            return;
        }

        Process process = null;
        ErrorTail errors = new ErrorTail();
        try {
            boolean restartFromBeginning = exchange.getRequestURI().getRawQuery() != null
                    && exchange.getRequestURI().getRawQuery().contains("restart=1");
            process = new ProcessBuilder(command(spec, restartFromBeginning ? 0.0 : spec.elapsedSeconds())).start();
            spec.replaceProcess(process);
            Process running = process;
            Thread.ofPlatform().daemon().name("MC Bowser FFmpeg log").start(() -> errors.read(running.getErrorStream()));

            try (InputStream input = process.getInputStream()) {
                byte[] first = input.readNBytes(4096);
                if (first.length == 0) {
                    waitBriefly(process);
                    String detail = errors.text();
                    sendText(exchange, 502, detail.isBlank() ? "FFmpeg produced no media data." : detail);
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "video/webm");
                exchange.getResponseHeaders().set("Cache-Control", "no-store, no-cache, must-revalidate");
                exchange.getResponseHeaders().set("Accept-Ranges", "none");
                exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream output = exchange.getResponseBody()) {
                    output.write(first);
                    input.transferTo(output);
                }
            }
        } catch (IOException error) {
            if (!isClientDisconnect(error)) {
                McBowser.LOGGER.warn("Compatibility media relay failed: {}", errors.text(), error);
            }
        } finally {
            spec.clearProcess(process);
            stop(process);
            exchange.close();
        }
    }

    private static List<String> command(StreamSpec spec, double elapsedSeconds) {
        McBowserClientConfig.VideoQuality quality = spec.quality();
        List<String> command = new ArrayList<>();
        command.add(spec.ffmpeg().toString());
        command.addAll(List.of(
                "-hide_banner", "-loglevel", "warning", "-nostdin",
                "-protocol_whitelist", "http,https,tcp,tls",
                "-user_agent", USER_AGENT,
                "-headers", "Referer: https://www.bilibili.com/\r\n",
                "-rw_timeout", "15000000",
                "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_delay_max", "5",
                "-ss", Double.toString(elapsedSeconds), "-re", "-i", spec.sourceUrl(),
                "-map", "0:v:0", "-map", "0:a:0?",
                "-vf", "scale=min(" + quality.maximumWidth() + "\\,iw):-2",
                "-c:v", "libvpx", "-deadline", "realtime", "-cpu-used", "8",
                "-threads", "0", "-b:v", quality.bitrate(), "-maxrate", quality.maximumBitrate(),
                "-bufsize", quality.bufferSize(),
                "-g", "60", "-pix_fmt", "yuv420p",
                "-c:a", "libopus", "-b:a", "128k", "-ar", "48000",
                "-f", "webm", "-live", "1", "-cluster_time_limit", "1000",
                "-flush_packets", "1", "pipe:1"
        ));
        return command;
    }

    private static void validateSource(String sourceUrl) throws IOException {
        if (sourceUrl == null || !sourceUrl.startsWith(PARSER_PREFIX)) {
            throw new IOException("unsupported compatibility media source");
        }
        String bvid = sourceUrl.substring(PARSER_PREFIX.length());
        if (!bvid.matches("BV[0-9A-Za-z]{10}")) throw new IOException("invalid Bilibili BV id");
    }

    private static Path resolveFfmpeg() throws IOException {
        Path cached = ffmpegExecutable;
        if (cached != null && Files.isRegularFile(cached)) return cached;
        synchronized (LocalMediaRelay.class) {
            cached = ffmpegExecutable;
            if (cached != null && Files.isRegularFile(cached)) return cached;
            Path configured = configuredFfmpeg();
            if (configured != null) {
                ffmpegExecutable = configured;
                return configured;
            }
            Path embedded = extractEmbeddedFfmpeg();
            ffmpegExecutable = embedded;
            return embedded;
        }
    }

    private static Path configuredFfmpeg() throws IOException {
        Minecraft minecraft = Minecraft.getInstance();
        Path config = minecraft.gameDirectory.toPath().resolve("config/mc_bowser/media-bridge.properties");
        if (!Files.isRegularFile(config)) return null;
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(config, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        String direct = properties.getProperty("ffmpeg-path");
        if (direct != null && !direct.isBlank()) {
            Path candidate = Path.of(direct.trim()).toAbsolutePath().normalize();
            if (Files.isRegularFile(candidate)) return candidate;
        }
        String tools = properties.getProperty("tools-directory");
        if (tools == null || tools.isBlank()) return null;
        Path toolsDirectory = Path.of(tools.trim()).toAbsolutePath().normalize();
        if (!Files.isDirectory(toolsDirectory)) return null;
        try (var files = Files.walk(toolsDirectory)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().equalsIgnoreCase("ffmpeg.exe"))
                    .findFirst().orElse(null);
        }
    }

    private static Path extractEmbeddedFfmpeg() throws IOException {
        if (LocalMediaRelay.class.getResource(EMBEDDED_FFMPEG) == null) {
            throw new IOException("ffmpeg.exe is not configured and is not bundled in this mod build");
        }
        Minecraft minecraft = Minecraft.getInstance();
        Path directory = minecraft.gameDirectory.toPath().resolve("mc_bowser/runtime/ffmpeg-9.0");
        Path executable = directory.resolve("ffmpeg.exe");
        Files.createDirectories(directory);
        if (!Files.isRegularFile(executable) || !sha256(executable).equalsIgnoreCase(FFMPEG_SHA256)) {
            copyResourceAtomically(EMBEDDED_FFMPEG, executable);
            if (!sha256(executable).equalsIgnoreCase(FFMPEG_SHA256)) {
                Files.deleteIfExists(executable);
                throw new IOException("bundled ffmpeg.exe failed checksum validation");
            }
        }
        copyNoticeIfMissing(EMBEDDED_LICENSE, directory.resolve("LICENSE.txt"));
        copyNoticeIfMissing(EMBEDDED_README, directory.resolve("README.txt"));
        return executable;
    }

    private static void copyResourceAtomically(String resource, Path destination) throws IOException {
        Path temporary = destination.resolveSibling(destination.getFileName() + ".tmp");
        try (InputStream input = LocalMediaRelay.class.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("missing bundled resource " + resource);
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
        }
        try {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void copyNoticeIfMissing(String resource, Path destination) throws IOException {
        if (Files.isRegularFile(destination)) return;
        try (InputStream input = LocalMediaRelay.class.getResourceAsStream(resource)) {
            if (input != null) Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String sha256(Path path) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[128 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) digest.update(buffer, 0, read);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String tokenFromPath(HttpExchange exchange, String prefix) {
        String path = exchange.getRequestURI().getPath();
        if (!path.startsWith(prefix)) return null;
        String token = path.substring(prefix.length());
        return token.matches("[0-9a-f]{32}") ? token : null;
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static boolean isClientDisconnect(IOException error) {
        String message = error.getMessage();
        if (message == null) return false;
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("broken pipe") || lower.contains("connection reset")
                || lower.contains("an established connection was aborted");
    }

    private static void waitBriefly(Process process) {
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroy();
        try {
            if (!process.waitFor(1, TimeUnit.SECONDS)) process.destroyForcibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private static final class StreamSpec {
        private final Path ffmpeg;
        private final String sourceUrl;
        private final double elapsedSeconds;
        private final McBowserClientConfig.VideoQuality quality;
        private final boolean looping;
        private Process process;

        private StreamSpec(Path ffmpeg, String sourceUrl, double elapsedSeconds,
                           McBowserClientConfig.VideoQuality quality, boolean looping) {
            this.ffmpeg = ffmpeg;
            this.sourceUrl = sourceUrl;
            this.elapsedSeconds = elapsedSeconds;
            this.quality = quality;
            this.looping = looping;
        }

        Path ffmpeg() { return ffmpeg; }
        String sourceUrl() { return sourceUrl; }
        double elapsedSeconds() { return elapsedSeconds; }
        McBowserClientConfig.VideoQuality quality() { return quality; }
        boolean looping() { return looping; }

        synchronized void replaceProcess(Process replacement) {
            LocalMediaRelay.stop(process);
            process = replacement;
        }

        synchronized void clearProcess(Process completed) {
            if (process == completed) process = null;
        }

        synchronized void stop() {
            LocalMediaRelay.stop(process);
            process = null;
        }
    }

    private static final class ErrorTail {
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();

        void read(InputStream input) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) append(line);
            } catch (IOException ignored) {
            }
        }

        private synchronized void append(String line) {
            byte[] bytes = (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
            if (data.size() + bytes.length > 8192) data.reset();
            data.writeBytes(bytes);
        }

        synchronized String text() {
            return data.toString(StandardCharsets.UTF_8).trim();
        }
    }
}
