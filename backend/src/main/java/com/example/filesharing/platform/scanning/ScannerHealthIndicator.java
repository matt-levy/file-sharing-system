package com.example.filesharing.platform.scanning;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Readiness only: no scanner details are returned to unauthenticated callers.
 */
@Component("malwareScanner")
@ConditionalOnProperty(name = "app.files.worker-enabled", havingValue = "true")
class ScannerHealthIndicator implements HealthIndicator {
    private final MalwareScanner scanner;

    ScannerHealthIndicator(MalwareScanner scanner) {
        this.scanner = scanner;
    }

    @Override
    public Health health() {
        try {
            scanner.assertReady();
            return Health.up().build();
        } catch (Exception error) {
            return Health.down().build();
        }
    }
}
