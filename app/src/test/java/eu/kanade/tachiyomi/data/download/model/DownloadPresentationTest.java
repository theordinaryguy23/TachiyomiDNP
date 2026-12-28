package eu.kanade.tachiyomi.data.download.model;

import org.junit.Test;
import static org.junit.Assert.*;
import static eu.kanade.tachiyomi.data.download.model.DownloadPresentation.*;

public class DownloadPresentationTest {
    @Test public void waitingChapterDoesNotAnimate() {
        assertEquals(Phase.PAUSED, phase(false, false, false, false, 0, 0));
        assertEquals(Phase.QUEUED, phase(false, false, false, true, 0, 0));
    }

    @Test public void slowListingAndIncrementalPageTransferAreDistinct() {
        assertEquals(Phase.PREPARING, phase(false, false, true, true, 0, 0));
        assertEquals(Phase.TRANSFERRING, phase(false, false, true, true, 2, 6));
        assertEquals(Phase.PAUSED, phase(false, false, true, false, 2, 6));
    }

    @Test public void allBytesStillRequireCommitBeforeChapterCompletion() {
        assertEquals(Phase.TRANSFERRING, phase(false, false, true, true, 2, 3));
        assertEquals(Phase.SAVING, phase(false, false, true, true, 3, 3));
        assertEquals(Phase.FAILED, phase(true, false, false, false, 3, 3));
        assertEquals(Phase.COMPLETE, phase(false, true, false, false, 3, 3));
    }

    @Test public void failedChapterStaysFailedEvenWhileAnotherSourceRuns() {
        assertEquals(Phase.FAILED, phase(true, false, false, true, 2, 6));
        assertEquals(Phase.FAILED, phase(true, false, false, false, 2, 6));
    }

    @Test public void unknownLengthAndOutOfBoundsByteProgressCannotLie() {
        assertEquals(0, clampPageProgress(-1, false));
        assertEquals(0, clampPageProgress(Integer.MIN_VALUE, false));
        assertEquals(68, clampPageProgress(68, false));
        assertEquals(99, clampPageProgress(Integer.MAX_VALUE, false));
        assertEquals(100, clampPageProgress(0, true));
        assertEquals(99, clampPageProgress(100, false));
        assertEquals(0, percent(0, 0));
        assertEquals(0, percent(-100, 2));
        assertEquals(100, percent(Long.MAX_VALUE, 200));
    }

    @Test public void resumedProgressReflectsActuallyVerifiedPages() {
        assertEquals(50, percent(clampPageProgress(100, true) + clampPageProgress(-1, false), 2));
        assertEquals(66, percent(clampPageProgress(100, true) + clampPageProgress(32, false), 2));
    }
}
