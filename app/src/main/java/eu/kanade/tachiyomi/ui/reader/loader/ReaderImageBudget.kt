package eu.kanade.tachiyomi.ui.reader.loader

/** Auxiliary image processing only. Display decoder still receives original-size data. */
internal object ReaderImageBudget {
    private const val PREVIEW_PIXELS = 1_048_576L

    fun previewSampleSize(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (ceilDiv(width, sample) * ceilDiv(height, sample) > PREVIEW_PIXELS) {
            sample *= 2
        }
        return sample
    }

    /** Leave headroom for full-resolution ARGB input/output, encoding and tiled display. */
    fun canStackSpread(width: Int, height: Int, gap: Int, maxHeapBytes: Long): Boolean {
        if (width <= height || height <= 0 || gap < 0 || maxHeapBytes <= 0) return false
        val resultHeight = 2L * height + gap
        if (resultHeight > Int.MAX_VALUE) return false
        val inputPixels = width.toLong() * height
        val outputPixels = ceilDiv(width, 2) * resultHeight
        val pixelBudget = maxHeapBytes / 16
        return inputPixels <= pixelBudget && outputPixels <= pixelBudget - inputPixels
    }

    private fun ceilDiv(value: Int, divisor: Int): Long = (value.toLong() + divisor - 1) / divisor
}
