package com.hippo.ehviewer.library.videothumb

private const val SAMPLE_GRID = 12
private const val BLACK_LUMA = 24
internal const val MIN_VISIBLE_SAMPLES = SAMPLE_GRID * SAMPLE_GRID * 15 / 100

internal inline fun frameScore(width: Int, height: Int, pixel: (Int, Int) -> Int): Int {
    var visible = 0
    var low = 255
    var high = 0
    for (row in 0 until SAMPLE_GRID) {
        for (column in 0 until SAMPLE_GRID) {
            val color = pixel(column * width / SAMPLE_GRID, row * height / SAMPLE_GRID)
            val luma = (77 * (color shr 16 and 255) + 150 * (color shr 8 and 255) + 29 * (color and 255)) shr 8
            low = minOf(low, luma)
            high = maxOf(high, luma)
            if (luma >= BLACK_LUMA) visible++
        }
    }
    // Flat fades and solid title backgrounds can be bright but contain no detail.
    return if (high - low < 12) 0 else visible
}
