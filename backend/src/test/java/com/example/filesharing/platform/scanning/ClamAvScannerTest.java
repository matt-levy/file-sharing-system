package com.example.filesharing.platform.scanning;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ClamAvScannerTest {
    @Test
    void staleAndInvalidSignatureVersionsFailClosed() throws Exception {
        var format = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US);
        var now = ZonedDateTime.now(ZoneOffset.UTC);
        ClamAvScanner.verifyVersion("ClamAV 1.4/123/" + format.format(now), Duration.ofDays(7));
        assertThatThrownBy(() -> ClamAvScanner.verifyVersion("ClamAV 1.4/123/" + format.format(now.minusDays(8)),
                Duration.ofDays(7))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> ClamAvScanner.verifyVersion("bad version", Duration.ofDays(7)))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> ClamAvScanner.verifyVersion("ClamAV 1.4/123/" + format.format(now.plusDays(1)),
                Duration.ofDays(7))).isInstanceOf(IOException.class);
    }

    @Test
    void refusesToScanBeyondTheConfiguredUploadLimit() {
        var scanner = new ClamAvScanner("127.0.0.1", 1);
        assertThatThrownBy(() -> scanner.scan(new ByteArrayInputStream(new byte[0]), 20L * 1024 * 1024 + 1))
                .isInstanceOf(IOException.class).hasMessageContaining("length");
    }

    @Test
    void unavailableScannerFailsClosed() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        ClamAvScanner scanner = new ClamAvScanner("127.0.0.1", port);
        assertThatThrownBy(() -> scanner.scan(new ByteArrayInputStream("test".getBytes(StandardCharsets.UTF_8)), 4))
                .isInstanceOf(IOException.class);
    }

    @Test
    void shortObjectAndUnterminatedResponseFailClosed() throws Exception {
        try (ServerSocket server = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor()) {
            var accepted = executor.submit(() -> {
                try (var socket = server.accept()) {
                    socket.getInputStream().readAllBytes();
                }
                return null;
            });
            var scanner = new ClamAvScanner("127.0.0.1", server.getLocalPort(), 1000);
            assertThatThrownBy(() -> scanner.scan(new ByteArrayInputStream(new byte[3]), 4))
                    .isInstanceOf(IOException.class);
            accepted.get();
        }
        try (ServerSocket server = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor()) {
            var accepted = executor.submit(() -> {
                try (var socket = server.accept()) {
                    var in = new DataInputStream(socket.getInputStream());
                    while (in.readByte() != 0) {
                    }
                    int length = in.readInt();
                    in.readNBytes(length);
                    in.readInt();
                    socket.getOutputStream().write("stream: OK".getBytes(StandardCharsets.US_ASCII));
                }
                return null;
            });
            var scanner = new ClamAvScanner("127.0.0.1", server.getLocalPort(), 1000);
            assertThatThrownBy(() -> scanner.scan(new ByteArrayInputStream(new byte[3]), 3))
                    .isInstanceOf(IOException.class);
            accepted.get();
        }
    }

    @Test
    void silentScannerTimesOut() throws Exception {
        try (ServerSocket server = new ServerSocket(0); var executor = Executors.newSingleThreadExecutor()) {
            var accepted = executor.submit(() -> {
                try (var socket = server.accept()) {
                    Thread.sleep(300);
                }
                return null;
            });
            var scanner = new ClamAvScanner("127.0.0.1", server.getLocalPort(), 50);
            assertThatThrownBy(() -> scanner.scan(new ByteArrayInputStream(new byte[3]), 3))
                    .isInstanceOf(IOException.class);
            accepted.get();
        }
    }
}
