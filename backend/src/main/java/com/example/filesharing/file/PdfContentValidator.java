package com.example.filesharing.file;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;

/** Conservative PDF policy: interactive and embedded content is not supported. */
final class PdfContentValidator {
    private static final Set<String> FORBIDDEN_KEYS = Set.of("OpenAction", "AA", "A", "JS", "JavaScript",
            "EmbeddedFiles", "EF", "AF", "AcroForm", "XFA", "RichMedia", "Annots", "Collection");
    private static final Set<String> FORBIDDEN_NAMES = Set.of("JavaScript", "EmbeddedFile", "Filespec", "Launch",
            "URI", "SubmitForm", "ImportData", "GoToR", "GoToE", "RichMedia", "Action");

    private PdfContentValidator() { }

    private static final class StrictParser extends PDFParser {
        StrictParser(RandomAccessReadBuffer source) throws IOException {
            super(source);
            setLenient(false);
        }
    }

    static boolean isAllowed(byte[] bytes) {
        // Reject trailing data and incremental revisions, so all accepted objects belong to one revision.
        String raw = new String(bytes, StandardCharsets.ISO_8859_1).stripTrailing();
        if (!raw.endsWith("%%EOF") || raw.indexOf("%%EOF") != raw.lastIndexOf("%%EOF")) return false;
        try (var source = new RandomAccessReadBuffer(bytes); var document = new StrictParser(source).parse()) {
            if (document.isEncrypted() || document.getNumberOfPages() < 1 || document.getNumberOfPages() > 1000)
                return false;
            Set<COSBase> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            ArrayDeque<COSBase> pending = new ArrayDeque<>();
            pending.add(document.getDocument().getTrailer());
            long decodedBytes = 0;
            while (!pending.isEmpty()) {
                COSBase item = pending.removeFirst();
                if (!seen.add(item)) continue;
                if (seen.size() > 100_000) return false;
                if (item instanceof COSObject object) {
                    COSBase resolved = object.getObject();
                    if (resolved != null) pending.add(resolved);
                } else if (item instanceof COSDictionary dictionary) {
                    if (dictionary instanceof COSStream stream) {
                        try (var decoded = stream.createInputStream()) {
                            byte[] buffer = new byte[8192];
                            int count;
                            while ((count = decoded.read(buffer)) != -1) {
                                decodedBytes += count;
                                if (decodedBytes > 64L * 1024 * 1024) return false;
                            }
                        }
                    }
                    for (var entry : dictionary.entrySet()) {
                        if (FORBIDDEN_KEYS.contains(entry.getKey().getName())) return false;
                        COSBase value = entry.getValue();
                        if (value != null) pending.add(value);
                    }
                } else if (item instanceof COSArray array) {
                    for (COSBase value : array) if (value != null) pending.add(value);
                } else if (item instanceof org.apache.pdfbox.cos.COSName name && FORBIDDEN_NAMES.contains(name.getName())) {
                    return false;
                }
            }
            return true;
        } catch (IOException | RuntimeException invalid) {
            return false;
        }
    }
}
