package com.example.filesharing.file;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FileContentValidatorTest {
    private final FileContentValidator validator = new FileContentValidator();

    private byte[] validPng() throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(3, 3, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    @Test
    void validPdfAcceptedAndInteractivePdfRejected() throws Exception {
        try (var document = new PDDocument(); var out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(out);
            byte[] data = out.toByteArray();
            assertThat(validator.validate(new ByteArrayInputStream(data), data.length)).isEqualTo("application/pdf");
            document.getDocumentCatalog().getCOSObject().setString(COSName.getPDFName("OpenAction"), "not supported");
            out.reset();
            document.save(out);
            data = out.toByteArray();
            assertThat(validator.validate(new ByteArrayInputStream(data), data.length)).isNull();
        }
    }

    @Test
    void encryptedPdfIsRejected() throws Exception {
        try (var document = new PDDocument(); var out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.protect(new StandardProtectionPolicy("owner-password", "", new AccessPermission()));
            document.save(out);
            byte[] data = out.toByteArray();
            assertThat(validator.validate(new ByteArrayInputStream(data), data.length)).isNull();
        }
    }

    @Test
    void embeddedFilesAndScriptsAreRejected() throws Exception {
        for (String prohibited : new String[] { "EmbeddedFiles", "JavaScript", "AcroForm", "Annots" }) {
            try (var document = new PDDocument(); var out = new ByteArrayOutputStream()) {
                document.addPage(new PDPage());
                document.getDocumentCatalog().getCOSObject().setString(COSName.getPDFName(prohibited), "forbidden");
                document.save(out);
                byte[] data = out.toByteArray();
                assertThat(validator.validate(new ByteArrayInputStream(data), data.length)).as(prohibited).isNull();
            }
        }
    }

    @Test
    void cleanDecodedPngIsAccepted() throws Exception {
        byte[] data = validPng();
        assertThat(validator.validate(new ByteArrayInputStream(data), data.length)).isEqualTo("image/png");
    }

    @Test
    void fakePdfAndTrailingPayloadAreRejected() throws Exception {
        byte[] fake = "%PDF-1.7\nnot a valid PDF\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        assertThat(validator.validate(new ByteArrayInputStream(fake), fake.length)).isNull();
        byte[] image = validPng();
        byte[] modified = Arrays.copyOf(image, image.length + 1);
        assertThat(validator.validate(new ByteArrayInputStream(modified), modified.length)).isNull();
        byte[] eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*"
                .getBytes(StandardCharsets.US_ASCII);
        byte[] appended = Arrays.copyOf(image, image.length + eicar.length);
        System.arraycopy(eicar, 0, appended, image.length, eicar.length);
        assertThat(validator.validate(new ByteArrayInputStream(appended), appended.length)).isNull();
    }

    @Test
    void corruptCrcAndTruncatedObjectsFailClosed() throws Exception {
        byte[] data = validPng();
        data[30] ^= 1;
        assertThat(validator.validate(new ByteArrayInputStream(data), data.length)).isNull();
        assertThatThrownBy(() -> validator.validate(new ByteArrayInputStream(new byte[3]), 4))
                .isInstanceOf(IOException.class);
    }
}
