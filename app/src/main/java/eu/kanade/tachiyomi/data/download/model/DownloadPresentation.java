package eu.kanade.tachiyomi.data.download.model;

/** UI-only state math. A completed transfer is not a completed chapter until validation/commit. */
public final class DownloadPresentation {
    private DownloadPresentation() {}

    public enum Phase {
        QUEUED, PAUSED, PREPARING, TRANSFERRING, SAVING, FAILED, COMPLETE
    }

    public static Phase phase(boolean failed, boolean complete, boolean active,
                              boolean queueRunning, int ready, int total) {
        if (complete) return Phase.COMPLETE;
        if (failed) return Phase.FAILED;
        if (!queueRunning) return Phase.PAUSED;
        if (!active) return Phase.QUEUED;
        if (total <= 0) return Phase.PREPARING;
        return ready >= total ? Phase.SAVING : Phase.TRANSFERRING;
    }

    /** Unknown response lengths (-1) and invalid percentage values never go negative. */
    public static int clampPageProgress(int progress, boolean ready) {
        if (ready) return 100;
        return Math.max(0, Math.min(99, progress));
    }

    public static int percent(long sum, int total) {
        if (total <= 0) return 0;
        return (int) Math.max(0L, Math.min(100L, sum / total));
    }
}
