package com.noslop.app.ui

/**
 * NOSLOP_SIDE_BUTTONS_FIT_V1: how large the buttons at a slide's right edge are. A column on a phone too short for it
 * drops its last buttons, and those are Edit and Delete: with "Video react" added, your own video on the mesh has six.
 * They get smaller first, and lose their labels (which screen readers still read out) only when that isn't enough.
 */
internal enum class SideButtonSize(val circleDp: Int, val iconDp: Int, val gapDp: Int, val labelled: Boolean) {
    NORMAL(circleDp = 50, iconDp = 26, gapDp = 12, labelled = true),
    COMPACT(circleDp = 44, iconDp = 24, gapDp = 4, labelled = true),
    ICONS(circleDp = 44, iconDp = 24, gapDp = 4, labelled = false);

    /** The height of [count] of them, in dp. */
    fun heightOf(count: Int, fontScale: Float): Float {
        val label = if (labelled) LABEL_PADDING_DP + LABEL_LINE_SP * fontScale else 0f
        return count * (circleDp + label) + (count - 1).coerceAtLeast(0) * gapDp
    }

    companion object {
        const val LABEL_PADDING_DP = 4
        private const val LABEL_LINE_SP = 16 // labelSmall

        /** The space kept free under the column. */
        const val BOTTOM_DP = 48

        /** Three reaction counters above each other, and the gap under them. */
        private const val REACTIONS_DP = 104

        /** Status bar, the app's bottom bar and Android's three buttons. */
        private const val BARS_DP = 176

        fun forScreen(screenHeightDp: Int, fontScale: Float, count: Int, hasReactions: Boolean): SideButtonSize {
            val room = screenHeightDp - BARS_DP - BOTTOM_DP - (if (hasReactions) REACTIONS_DP else 0)
            return entries.firstOrNull { it.heightOf(count, fontScale) <= room } ?: ICONS
        }
    }
}
