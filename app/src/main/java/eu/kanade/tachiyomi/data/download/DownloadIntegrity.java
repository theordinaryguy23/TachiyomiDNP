package eu.kanade.tachiyomi.data.download;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Stream-based download checks, usable for ordinary files and document-provider streams. */
final class DownloadIntegrity {
    private static final Pattern PAGE_NAME = Pattern.compile(
            "(\\p{Nd}+)(?:__(\\p{Nd}+))?\\.[A-Za-z0-9]+");
    private static final int ZIP_MAX_END_RECORD_SIZE = 22 + 65535;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final int CENTRAL_HEADER_SIZE = 46;

    private DownloadIntegrity() {}

    static int pageNumber(String name) {
        Matcher matcher = PAGE_NAME.matcher(name);
        try {
            return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static boolean isCompleteSplitSet(Collection<String> names, int pageNumber) {
        if (names.isEmpty() || pageNumber <= 0) return false;
        Set<Integer> parts = new HashSet<>();
        for (String name : names) {
            Matcher matcher = PAGE_NAME.matcher(name);
            try {
                if (!matcher.matches() || Integer.parseInt(matcher.group(1)) != pageNumber
                        || matcher.group(2) == null
                        || !parts.add(Integer.parseInt(matcher.group(2)))) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        for (int part = 1; part <= parts.size(); part++) {
            if (!parts.contains(part)) return false;
        }
        return true;
    }

    /** Every original page must appear once, either as a full image or contiguous split images. */
    static boolean isCompletePageSet(Collection<String> names, int expectedCount) {
        if (expectedCount <= 0) return false;
        Map<Integer, Set<Integer>> pages = new HashMap<>();
        for (String name : names) {
            Matcher matcher = PAGE_NAME.matcher(name);
            if (!matcher.matches()) return false;
            int number;
            int part;
            try {
                number = Integer.parseInt(matcher.group(1));
                part = matcher.group(2) == null ? 0 : Integer.parseInt(matcher.group(2));
                if (matcher.group(2) != null && part == 0) return false;
            } catch (NumberFormatException e) {
                return false;
            }
            if (number < 1 || number > expectedCount || part < 0) return false;
            if (!pages.computeIfAbsent(number, unused -> new HashSet<>()).add(part)) return false;
        }
        if (pages.size() != expectedCount) return false;
        for (Set<Integer> parts : pages.values()) {
            if (parts.contains(0)) {
                if (parts.size() != 1) return false;
            } else {
                for (int part = 1; part <= parts.size(); part++) {
                    if (!parts.contains(part)) return false;
                }
            }
        }
        return true;
    }

    static final class Fingerprint {
        final long size;
        final long crc;

        Fingerprint(long size, long crc) {
            this.size = size;
            this.crc = crc;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Fingerprint)) return false;
            Fingerprint fingerprint = (Fingerprint) other;
            return size == fingerprint.size && crc == fingerprint.crc;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(size) * 31 + Long.hashCode(crc);
        }
    }

    @FunctionalInterface
    interface InputSupplier {
        InputStream open() throws IOException;
    }

    /** Does not close input (the caller owns it). */
    static Fingerprint fingerprint(InputStream input) throws IOException {
        CRC32 crc = new CRC32();
        long size = 0;
        byte[] buffer = new byte[BUFFER_SIZE];
        int count;
        while ((count = input.read(buffer)) != -1) {
            crc.update(buffer, 0, count);
            size += count;
        }
        return new Fingerprint(size, crc.getValue());
    }

    /** Stream pages into a STORED CBZ instead of materializing an entire page in memory. */
    static void writeArchive(OutputStream output, Map<String, InputSupplier> sources,
                             Map<String, Fingerprint> expected) throws IOException {
        if (!sources.keySet().equals(expected.keySet()) || sources.isEmpty()) {
            throw new IOException("Incomplete archive manifest");
        }
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(output))) {
            zip.setMethod(ZipEntry.STORED);
            byte[] buffer = new byte[BUFFER_SIZE];
            for (Map.Entry<String, InputSupplier> source : sources.entrySet()) {
                Fingerprint value = expected.get(source.getKey());
                ZipEntry entry = new ZipEntry(source.getKey());
                entry.setSize(value.size);
                entry.setCompressedSize(value.size);
                entry.setCrc(value.crc);
                zip.putNextEntry(entry);
                try (InputStream data = source.getValue().open()) {
                    int count;
                    while ((count = data.read(buffer)) != -1) zip.write(buffer, 0, count);
                }
                zip.closeEntry();
            }
        }
    }

    /**
     * Verify all entry names, lengths and contents, and that the central directory's end record
     * exists. ZipInputStream alone accepts streams that are missing the central directory.
     */
    static void verifyArchive(InputSupplier source, long size, Map<String, Fingerprint> expected)
            throws IOException {
        if (size < 22 || expected.isEmpty()) throw new IOException("Empty/incomplete CBZ");
        Set<String> seen = new HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(source.open()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Fingerprint value = expected.get(entry.getName());
                if (entry.isDirectory() || value == null || !seen.add(entry.getName())) {
                    throw new IOException("Unexpected or duplicate CBZ entry");
                }
                // Stop immediately when entry exceeds expected size (corrupt archive).
                CRC32 crc = new CRC32();
                long actualSize = 0;
                byte[] buffer = new byte[BUFFER_SIZE];
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    actualSize += count;
                    if (actualSize > value.size) throw new IOException("CBZ entry size mismatch");
                    crc.update(buffer, 0, count);
                }
                if (!value.equals(new Fingerprint(actualSize, crc.getValue()))) {
                    throw new IOException("CBZ entry integrity check failed");
                }
                zip.closeEntry();
            }
        }
        if (!seen.equals(expected.keySet())) throw new IOException("Missing CBZ entry");
        int tailSize = (int) Math.min(size, ZIP_MAX_END_RECORD_SIZE);
        byte[] tail = new byte[tailSize];
        try (InputStream input = source.open()) {
            long remaining = size - tailSize;
            while (remaining > 0) {
                long skipped = input.skip(remaining);
                if (skipped == 0) {
                    if (input.read() == -1) throw new EOFException("Truncated CBZ");
                    skipped = 1;
                }
                remaining -= skipped;
            }
            int offset = 0;
            while (offset < tail.length) {
                int count = input.read(tail, offset, tail.length - offset);
                if (count == -1) throw new EOFException("Truncated CBZ end record");
                offset += count;
            }
            if (input.read() != -1) throw new IOException("CBZ length differs from file metadata");
        }
        for (int at = tail.length - 22; at >= 0; at--) {
            if (tail[at] == 0x50 && tail[at + 1] == 0x4b
                    && tail[at + 2] == 0x05 && tail[at + 3] == 0x06) {
                int comment = (tail[at + 20] & 0xff) | ((tail[at + 21] & 0xff) << 8);
                if (at + 22 + comment != tail.length) continue;
                int disk = little16(tail, at + 4);
                int centralDisk = little16(tail, at + 6);
                int entriesOnDisk = little16(tail, at + 8);
                int totalEntries = little16(tail, at + 10);
                long centralSize = little32(tail, at + 12);
                long centralOffset = little32(tail, at + 16);
                long endRecordOffset = size - tail.length + at;
                if (disk != 0 || centralDisk != 0 || entriesOnDisk != totalEntries) {
                    throw new IOException("Unsupported multi-disk CBZ");
                }
                // Zip64 archives have sentinel fields. Their local entry CRC/size and the
                // complete stage/final archive fingerprints are still checked above/in the caller.
                if (totalEntries == 0xffff || centralSize == 0xffffffffL
                        || centralOffset == 0xffffffffL) return;
                if (totalEntries != expected.size() || centralOffset + centralSize != endRecordOffset) {
                    throw new IOException("CBZ central directory bounds mismatch");
                }
                verifyCentralDirectory(source, centralOffset, centralSize, expected);
                return;
            }
        }
        throw new IOException("Missing CBZ central directory end record");
    }
    private static int little16(byte[] bytes, int at) {
        return (bytes[at] & 0xff) | ((bytes[at + 1] & 0xff) << 8);
    }

    private static long little32(byte[] bytes, int at) {
        return little16(bytes, at) | ((long) little16(bytes, at + 2) << 16);
    }

    private static void skipFully(InputStream input, long remaining) throws IOException {
        while (remaining > 0) {
            long skipped = input.skip(remaining);
            if (skipped == 0) {
                if (input.read() == -1) throw new EOFException("Truncated CBZ");
                skipped = 1;
            }
            remaining -= skipped;
        }
    }

    private static byte[] readFully(InputStream input, int count) throws IOException {
        byte[] result = new byte[count];
        int offset = 0;
        while (offset < count) {
            int read = input.read(result, offset, count - offset);
            if (read == -1) throw new EOFException("Truncated central directory");
            offset += read;
        }
        return result;
    }

    /** Confirm the standard central directory that a real ZipFile-based reader will use. */
    private static void verifyCentralDirectory(InputSupplier source, long offset, long size,
                                               Map<String, Fingerprint> expected) throws IOException {
        Set<String> seen = new HashSet<>();
        try (InputStream input = new BufferedInputStream(source.open())) {
            skipFully(input, offset);
            long remaining = size;
            while (remaining > 0) {
                if (remaining < CENTRAL_HEADER_SIZE) throw new IOException("Truncated central header");
                byte[] header = readFully(input, CENTRAL_HEADER_SIZE);
                remaining -= CENTRAL_HEADER_SIZE;
                if (little32(header, 0) != 0x02014b50L) throw new IOException("Invalid central header");
                int method = little16(header, 10);
                long crc = little32(header, 16);
                long compressedSize = little32(header, 20);
                long uncompressedSize = little32(header, 24);
                int nameLength = little16(header, 28);
                int extraLength = little16(header, 30);
                int commentLength = little16(header, 32);
                int disk = little16(header, 34);
                long entryOffset = little32(header, 42);
                long variableLength = (long) nameLength + extraLength + commentLength;
                if (nameLength == 0 || variableLength > remaining || disk != 0 || entryOffset >= offset) {
                    throw new IOException("Invalid central record bounds");
                }
                // Entries were authored with ZipOutputStream's UTF-8 encoding.
                String name = new String(readFully(input, nameLength), StandardCharsets.UTF_8);
                Fingerprint value = expected.get(name);
                boolean zip64Entry = compressedSize == 0xffffffffL || uncompressedSize == 0xffffffffL;
                if (value == null || !seen.add(name) || method != ZipEntry.STORED
                        || value.crc != crc || (!zip64Entry &&
                        (value.size != compressedSize || value.size != uncompressedSize))) {
                    throw new IOException("Central directory entry mismatch");
                }
                skipFully(input, (long) extraLength + commentLength);
                remaining -= variableLength;
            }
        }
        if (!seen.equals(expected.keySet())) throw new IOException("Missing central directory entry");
    }

}
