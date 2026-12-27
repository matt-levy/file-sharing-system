package com.example.filesharing.platform.scanning;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "RUN_STORAGE_TESTS", matches = "true")
class ClamAvIntegrationTest {
    @Test
    void recognizesCleanAndEicarSamples() throws Exception {
        var scanner = new ClamAvScanner(System.getenv().getOrDefault("MALWARE_SCANNER_HOST", "localhost"), 3310);
        scanner.assertReady();
        byte[] clean = "ordinary text".getBytes(StandardCharsets.US_ASCII);
        assertThat(scanner.scan(new ByteArrayInputStream(clean), clean.length)).isEqualTo(MalwareScanner.Result.CLEAN);
        String eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
        byte[] official = eicar.getBytes(StandardCharsets.US_ASCII);
        assertThat(official).hasSize(68);
        assertThat(scanner.scan(new ByteArrayInputStream(official), official.length))
                .isEqualTo(MalwareScanner.Result.INFECTED);
    }
}
