package com.example.filesharing.file;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.DataFormatException;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Component;

/**
 * Strict, intentionally narrow PNG policy. Unsupported PNG features are
 * rejected.
 */
@Component
class FileContentValidator {
    private static final int MAX_BYTES = 20 * 1024 * 1024;
    private static final byte[] SIGNATURE = { (byte) 137, 80, 78, 71, 13, 10, 26, 10 };

    String validate(InputStream input, long expectedSize) throws IOException {
        if (expectedSize < 1 || expectedSize > MAX_BYTES)
            throw new IOException("Invalid object size");
        byte[] bytes = input.readNBytes((int) expectedSize + 1);
        if (bytes.length != expectedSize)
            throw new IOException("Incomplete or oversized object");
        if (bytes.length >= 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-')
            return PdfContentValidator.isAllowed(bytes) ? "application/pdf" : null;
        if (bytes.length < 45 || !Arrays.equals(Arrays.copyOf(bytes, 8), SIGNATURE))
            return null;
        ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        data.position(8);
        boolean header = false, image = false, ended = false;
        int width = 0, height = 0, channels = 0;
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        while (data.remaining() >= 12) {
            int length = data.getInt();
            if (length < 0 || length > data.remaining() - 8)
                return null;
            int typeOffset = data.position();
            byte[] type = new byte[4];
            data.get(type);
            String chunk = new String(type, java.nio.charset.StandardCharsets.US_ASCII);
            int payload = data.position();
            CRC32 crc = new CRC32();
            crc.update(bytes, typeOffset, length + 4);
            long stored = Integer.toUnsignedLong(ByteBuffer.wrap(bytes, payload + length, 4).getInt());
            if (crc.getValue() != stored)
                return null;
            if (chunk.equals("IHDR")) {
                if (header || data.position() != 16 || length != 13)
                    return null;
                width = data.getInt();
                height = data.getInt();
                int depth = Byte.toUnsignedInt(data.get()), color = Byte.toUnsignedInt(data.get());
                int compression = Byte.toUnsignedInt(data.get()), filter = Byte.toUnsignedInt(data.get()),
                        interlace = Byte.toUnsignedInt(data.get());
                if (width < 1 || height < 1 || width > 2048 || height > 2048 || depth != 8 || (color != 2 && color != 6)
                        || compression != 0 || filter != 0 || interlace != 0)
                    return null;
                channels = color == 2 ? 3 : 4;
                header = true;
            } else if (chunk.equals("IDAT")) {
                if (!header || ended || length == 0)
                    return null;
                compressed.write(bytes, payload, length);
                image = true;
            } else if (chunk.equals("IEND")) {
                if (!header || !image || length != 0)
                    return null;
                ended = true;
            } else
                return null;
            data.position(payload + length + 4);
            if (ended)
                break;
        }
        if (!ended || data.hasRemaining())
            return null;
        int rowSize = 1 + width * channels, expectedPixels = rowSize * height, decodedBytes = 0;
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed.toByteArray());
            byte[] decodedChunk = new byte[8192];
            while (!inflater.finished()) {
                int count = inflater.inflate(decodedChunk);
                if (count == 0)
                    return null;
                if (decodedBytes + count > expectedPixels)
                    return null;
                for (int i = 0; i < count; i++)
                    if ((decodedBytes + i) % rowSize == 0 && Byte.toUnsignedInt(decodedChunk[i]) > 4)
                        return null;
                decodedBytes += count;
            }
            if (decodedBytes != expectedPixels || inflater.getRemaining() != 0)
                return null;
        } catch (DataFormatException invalid) {
            return null;
        } finally {
            inflater.end();
        }
        try {
            var decoded = ImageIO.read(new ByteArrayInputStream(bytes));
            if (decoded == null || decoded.getWidth() != width || decoded.getHeight() != height)
                return null;
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
        return "image/png";
    }
}
