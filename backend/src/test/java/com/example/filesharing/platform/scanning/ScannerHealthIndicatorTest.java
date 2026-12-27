package com.example.filesharing.platform.scanning;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ScannerHealthIndicatorTest {
    @Test
    void readinessReflectsScannerFailure() throws Exception {
        MalwareScanner scanner = mock(MalwareScanner.class);
        var health = new ScannerHealthIndicator(scanner);
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);
        doThrow(new IOException("unavailable or stale")).when(scanner).assertReady();
        assertThat(health.health().getStatus()).isEqualTo(Status.DOWN);
    }
}
