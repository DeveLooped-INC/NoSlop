package com.noslop.app.ui.react

/**
 * NOSLOP_REACT_VIDEO_V1: turns what happened during the recording into the parts of the finished video. While the
 * camera records, the original starts, pauses, resumes and sometimes waits for its stream; each change is noted
 * with the recording's own time. From that the original is laid out again beside the camera's recording: played
 * where it played, a still picture (and silence) where it stood.
 */
internal object ReactTimeline {

    /** From [atMs] of the recording the original is [playing] from [positionMs], or stands as picture [still]. */
    data class Change(val atMs: Long, val playing: Boolean, val positionMs: Long, val still: Int)

    /** [fromMs] is where in the original this part starts; null for a still picture. */
    data class Part(val durationMs: Long, val fromMs: Long?, val still: Int)

    /** Where the camera's picture stands from [atMs] on: 0 to 1 across and down the room it has. */
    data class Place(val atMs: Long, val x: Float, val y: Float)

    /** Shorter parts hold only a frame or two: they join their neighbour. */
    const val SHORTEST_MS = 250L

    /**
     * The parts, always exactly [totalMs] long together. [originalMs] is the original's length, or 0 if unknown:
     * nothing is played beyond its end.
     */
    fun parts(changes: List<Change>, totalMs: Long, originalMs: Long): List<Part> {
        if (totalMs <= 0) return emptyList()
        val sorted = changes.sortedBy { it.atMs }.map { it.copy(atMs = it.atMs.coerceIn(0, totalMs)) }
        val raw = mutableListOf<Part>()
        val firstAt = sorted.firstOrNull()?.atMs ?: totalMs
        if (firstAt > 0) raw += Part(firstAt, null, sorted.firstOrNull()?.still ?: 0)
        for ((i, change) in sorted.withIndex()) {
            val length = (sorted.getOrNull(i + 1)?.atMs ?: totalMs) - change.atMs
            if (length <= 0) continue
            if (!change.playing) {
                raw += Part(length, null, change.still)
                continue
            }
            val left = if (originalMs > 0) (originalMs - change.positionMs).coerceAtLeast(0) else length
            val played = minOf(length, left)
            if (played > 0) raw += Part(played, change.positionMs, change.still)
            if (length > played) raw += Part(length - played, null, change.still)
        }
        return joinShort(raw, originalMs)
    }

    private fun joinShort(raw: List<Part>, originalMs: Long): List<Part> {
        val parts = raw.toMutableList()
        while (parts.size > 1) {
            val i = parts.indexOfFirst { it.durationMs < SHORTEST_MS }
            if (i < 0) break
            val short = parts.removeAt(i)
            // Into the still picture beside it if there is one: a played part would have to be stretched.
            val before = parts.getOrNull(i - 1)
            val after = parts.getOrNull(i)
            when {
                before != null && before.fromMs == null -> parts[i - 1] = before.longer(short.durationMs)
                after != null && after.fromMs == null -> parts[i] = after.longer(short.durationMs)
                // Between two played parts, or before the first: start the next one that much earlier.
                after?.fromMs != null && after.fromMs >= short.durationMs ->
                    parts[i] = after.copy(durationMs = after.durationMs + short.durationMs, fromMs = after.fromMs - short.durationMs)
                before?.fromMs != null && (originalMs <= 0 || before.fromMs + before.durationMs + short.durationMs <= originalMs) ->
                    parts[i - 1] = before.longer(short.durationMs)
                // The original starts at its very beginning: let it run that much longer at the end instead.
                after != null -> parts[i] = after.longer(short.durationMs)
                else -> { parts.add(i, short); return parts }
            }
        }
        return parts.withoutOverrun(originalMs)
    }

    private fun Part.longer(byMs: Long) = copy(durationMs = durationMs + byMs)

    private fun List<Part>.withoutOverrun(originalMs: Long): List<Part> = if (originalMs <= 0) this else flatMap { part ->
        val over = if (part.fromMs == null) 0 else part.fromMs + part.durationMs - originalMs
        if (over <= 0 || over >= part.durationMs) listOf(part)
        else listOf(part.copy(durationMs = part.durationMs - over), Part(over, null, part.still))
    }

    /** Where the camera's picture is at [timeMs]. */
    fun placeAt(places: List<Place>, timeMs: Long): Place =
        places.lastOrNull { it.atMs <= timeMs } ?: places.firstOrNull() ?: Place(0, 1f, 1f)
}

/**
 * The finished video's measurements, in pixels. The recording screen draws itself to the same proportions, so what
 * is seen while recording is what comes out.
 */
internal data class ReactCanvas(val width: Int, val height: Int, val cameraWidth: Int, val cameraHeight: Int) {
    private val margin = minOf(width, height) * 0.03f

    /** The camera picture's left edge for a place of 0 (left) to 1 (right); [topOf] likewise. */
    fun leftOf(x: Float): Float = margin + x.coerceIn(0f, 1f) * (width - cameraWidth - 2 * margin)
    fun topOf(y: Float): Float = margin + y.coerceIn(0f, 1f) * (height - cameraHeight - 2 * margin)

    /** How far the place moves for a drag of so many of these pixels. */
    fun placeShift(dx: Float, dy: Float): Pair<Float, Float> =
        dx / (width - cameraWidth - 2 * margin) to dy / (height - cameraHeight - 2 * margin)

    /** The camera picture's middle as Media3 counts it: -1 to 1, with 1 at the right and at the top. */
    fun middleOf(place: ReactTimeline.Place): Pair<Float, Float> {
        val x = 2 * (leftOf(place.x) + cameraWidth / 2f) / width - 1
        val y = 1 - 2 * (topOf(place.y) + cameraHeight / 2f) / height
        return x to y
    }

    companion object {
        const val LONG_SIDE = 1280

        /** For an original of this shape; something extremely wide or tall gets bars. Sound alone gets a wide picture. */
        fun forOriginal(width: Int, height: Int): ReactCanvas {
            val ratio = if (width > 0 && height > 0) (width.toFloat() / height).coerceIn(9f / 16f, 16f / 9f) else 16f / 9f
            val w = if (ratio >= 1f) LONG_SIDE else even(LONG_SIDE * ratio)
            val h = if (ratio >= 1f) even(LONG_SIDE / ratio) else LONG_SIDE
            // Upright, 3 by 4, like the phone that films it.
            val cameraWidth = if (ratio >= 1f) even(h * 0.55f * 3 / 4) else even(w * 0.38f)
            return ReactCanvas(w, h, cameraWidth, even(cameraWidth * 4 / 3f))
        }

        private fun even(value: Float): Int = (value / 2).toInt() * 2
    }
}
