package com.example.filesharing.platform.scanning;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ClamAvScanner implements MalwareScanner {
    private static final java.util.concurrent.ScheduledExecutorService DEADLINES = Executors
            .newSingleThreadScheduledExecutor(task -> {
                Thread thread = new Thread(task, "clamav-deadline");
                thread.setDaemon(true);
                return thread;
            });
    private final String host;
    private final int port;
    private final int readTimeoutMillis;
    private final Duration maxSignatureAge;

    @org.springframework.beans.factory.annotation.Autowired
    ClamAvScanner(@Value("${app.scanner.host:localhost}") String host, @Value("${app.scanner.port:3310}") int port,
            @Value("${app.scanner.max-signature-age-hours:168}") long maxAgeHours) {
        this(host, port, 60_000, Duration.ofHours(maxAgeHours));
    }

    ClamAvScanner(String host, int port) {
        this(host, port, 60_000, Duration.ofDays(7));
    }

    ClamAvScanner(String host, int port, int readTimeoutMillis) {
        this(host, port, readTimeoutMillis, Duration.ofDays(7));
    }

    ClamAvScanner(String host, int port, int readTimeoutMillis, Duration maxSignatureAge) {
        if (maxSignatureAge.isNegative() || maxSignatureAge.isZero())
            throw new IllegalArgumentException("Signature age must be positive");
        this.host = host;
        this.port = port;
        this.readTimeoutMillis = readTimeoutMillis;
        this.maxSignatureAge = maxSignatureAge;
    }

    @Override
    public void assertReady() throws IOException {
        String response;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(readTimeoutMillis);
            socket.getOutputStream().write("zVERSION\0".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            int next;
            while ((next = socket.getInputStream().read()) != -1 && next != 0) {
                if (bytes.size() >= 4096)
                    throw new IOException("Scanner version response too long");
                bytes.write(next);
            }
            if (next != 0)
                throw new IOException("Scanner version response incomplete");
            response = bytes.toString(StandardCharsets.US_ASCII);
        }
        verifyVersion(response, maxSignatureAge);
    }

    static void verifyVersion(String response, Duration maxAge) throws IOException {
        try {
            String[] fields = response.split("/", 3);
            if (fields.length != 3 || !fields[0].startsWith("ClamAV ") || Long.parseLong(fields[1]) <= 0)
                throw new IllegalArgumentException();
            var format = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US);
            var generated = LocalDateTime.parse(fields[2].trim().replaceAll("\\s+", " "), format)
                    .toInstant(ZoneOffset.UTC);
            var now = java.time.Instant.now();
            if (generated.isAfter(now.plus(Duration.ofMinutes(5))) || generated.isBefore(now.minus(maxAge)))
                throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            throw new IOException("Scanner signatures are unavailable, stale or have an invalid version response",
                    invalid);
        }
    }

    @Override
    public Result scan(InputStream data, long expectedSize) throws IOException {
        if (expectedSize < 1 || expectedSize > 20L * 1024 * 1024)
            throw new IOException("Invalid scan length");
        try (Socket socket = new Socket()) {
            var deadline = DEADLINES.schedule(() -> {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }, readTimeoutMillis + 5000L, TimeUnit.MILLISECONDS);
            try {
                socket.connect(new InetSocketAddress(host, port), 5000);
                socket.setSoTimeout(readTimeoutMillis);
                DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                output.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
                byte[] buffer = new byte[8192];
                long total = 0;
                for (int n; (n = data.read(buffer)) != -1;) {
                    if (n == 0)
                        continue;
                    total += n;
                    if (total > expectedSize)
                        throw new IOException("Object is longer than expected");
                    output.writeInt(n);
                    output.write(buffer, 0, n);
                }
                if (total != expectedSize)
                    throw new IOException("Object stream is incomplete");
                output.writeInt(0);
                output.flush();
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                int next;
                while ((next = socket.getInputStream().read()) != -1 && next != 0) {
                    if (response.size() >= 4096)
                        throw new IOException("Scanner response too long");
                    response.write(next);
                }
                if (next != 0)
                    throw new IOException("Scanner response was incomplete");
                String result = response.toString(StandardCharsets.US_ASCII);
                if (result.equals("stream: OK"))
                    return Result.CLEAN;
                if (result.startsWith("stream: ") && result.endsWith(" FOUND"))
                    return Result.INFECTED;
                throw new IOException("Scanner failed or returned an invalid response");
            } finally {
                deadline.cancel(false);
            }
        }
    }
}
