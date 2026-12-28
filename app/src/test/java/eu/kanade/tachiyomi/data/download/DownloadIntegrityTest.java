package eu.kanade.tachiyomi.data.download;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class DownloadIntegrityTest {
    @Test
    public void completePagesCanContainWholeOrSplitImages() {
        assertTrue(DownloadIntegrity.isCompletePageSet(
                List.of("001.png", "002__001.jpg", "002__002.jpg", "003.webp"), 3));
        assertTrue(DownloadIntegrity.isCompletePageSet(List.of("٠٠١.jpg", "٠٠٢.jpg"), 2));
        assertTrue(DownloadIntegrity.isCompleteSplitSet(List.of("002__001.jpg", "002__002.jpg"), 2));
    }

    @Test
    public void missingDuplicateAndIncompleteSplitPagesAreNotComplete() {
        assertFalse(DownloadIntegrity.isCompletePageSet(List.of("001.jpg", "003.jpg"), 3));
        assertFalse(DownloadIntegrity.isCompletePageSet(List.of("001.jpg", "001.png", "002.jpg"), 2));
        assertFalse(DownloadIntegrity.isCompletePageSet(List.of("001.jpg", "001__001.jpg"), 1));
        assertFalse(DownloadIntegrity.isCompletePageSet(List.of("001__001.jpg", "001__003.jpg"), 1));
        assertFalse(DownloadIntegrity.isCompletePageSet(List.of("001__000.jpg"), 1));
        assertFalse(DownloadIntegrity.isCompletePageSet(List.of("001.jpg", "pages.tmp"), 1));
        assertFalse(DownloadIntegrity.isCompleteSplitSet(List.of("002__002.jpg"), 2));
    }

    @Test
    public void validStoredArchiveContainsExactlyTheExpectedPageBytes() throws IOException {
        Fixture fixture = new Fixture();
        byte[] zip = fixture.writeArchive();
        DownloadIntegrity.verifyArchive(() -> new ByteArrayInputStream(zip), zip.length, fixture.expected);
    }

    @Test
    public void archiveWithMissingCentralDirectoryIsRejectedEvenWithIntactPages() throws IOException {
        Fixture fixture = new Fixture();
        byte[] zip = fixture.writeArchive();
        byte[] truncated = Arrays.copyOf(zip, zip.length - 22);
        assertThrows(IOException.class, () ->
                DownloadIntegrity.verifyArchive(() -> new ByteArrayInputStream(truncated), truncated.length, fixture.expected));
    }

    @Test
    public void corruptStoredEntryIsRejected() throws IOException {
        Fixture fixture = new Fixture();
        byte[] zip = fixture.writeArchive();
        // First local file data comes after the 30 byte header + filename + extra lengths.
        int fileNameLength = (zip[26] & 255) | ((zip[27] & 255) << 8);
        int extraLength = (zip[28] & 255) | ((zip[29] & 255) << 8);
        zip[30 + fileNameLength + extraLength] ^= 1;
        assertThrows(IOException.class, () ->
                DownloadIntegrity.verifyArchive(() -> new ByteArrayInputStream(zip), zip.length, fixture.expected));
    }

    @Test
    public void damagedCentralDirectoryIsRejectedEvenWithValidLocalEntries() throws IOException {
        Fixture fixture = new Fixture();
        byte[] zip = fixture.writeArchive();
        int endRecord = zip.length - 22; // no archive comment
        int centralOffset = (zip[endRecord + 16] & 255) |
                ((zip[endRecord + 17] & 255) << 8) |
                ((zip[endRecord + 18] & 255) << 16) |
                ((zip[endRecord + 19] & 255) << 24);
        zip[centralOffset + 16] ^= 1; // central CRC differs, local CRC untouched
        assertThrows(IOException.class, () ->
                DownloadIntegrity.verifyArchive(() -> new ByteArrayInputStream(zip), zip.length, fixture.expected));
    }

    @Test
    public void missingUnexpectedOrChangedManifestIsRejected() throws IOException {
        Fixture fixture = new Fixture();
        byte[] zip = fixture.writeArchive();
        fixture.expected.remove("002.png");
        assertThrows(IOException.class, () ->
                DownloadIntegrity.verifyArchive(() -> new ByteArrayInputStream(zip), zip.length, fixture.expected));
        assertThrows(IOException.class, fixture::writeArchive);
    }

    @Test
    public void sourceChangedAfterFingerprintCannotBePacked() throws IOException {
        Fixture fixture = new Fixture();
        fixture.sources.put("002.png", () -> new ByteArrayInputStream(new byte[] {100, 99, 98}));
        assertThrows(IOException.class, fixture::writeArchive);
    }

    private static final class Fixture {
        final Map<String, DownloadIntegrity.InputSupplier> sources = new LinkedHashMap<>();
        final Map<String, DownloadIntegrity.Fingerprint> expected = new LinkedHashMap<>();

        Fixture() throws IOException {
            add("001.jpg", new byte[] { 1, 2, 3, 4, 5 });
            add("002.png", new byte[] { 8, 9, 10 });
        }

        void add(String name, byte[] content) throws IOException {
            sources.put(name, () -> new ByteArrayInputStream(content));
            expected.put(name, DownloadIntegrity.fingerprint(new ByteArrayInputStream(content)));
        }

        byte[] writeArchive() throws IOException {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            DownloadIntegrity.writeArchive(output, sources, expected);
            return output.toByteArray();
        }
    }
}
