package com.hkfuertes.shairport

/** Timestamp for a frame scheduled at the audio output, in Android elapsed-realtime milliseconds. */
data class LyricsTiming(val frameMs: Long, val audibleAtMs: Long) {
    fun positionAt(nowMs: Long): Long =
        (frameMs + (nowMs - audibleAtMs).coerceIn(-2_000, 375)).coerceAtLeast(0)
}


/** Elapsed playback since a track change observed during an already active stream. */
internal data class TrackEstimate(val elapsedMs: Long = 0, val playingSinceMs: Long?) {
    fun positionAt(nowMs: Long): Long =
        elapsedMs + (playingSinceMs?.let { (nowMs - it).coerceAtLeast(0) } ?: 0L)

    fun withPlaybackState(playing: Boolean, nowMs: Long): TrackEstimate =
        if (playing == (playingSinceMs != null)) this
        else TrackEstimate(positionAt(nowMs), nowMs.takeIf { playing })
}

internal data class SongPosition(val elapsedMs: Long, val estimated: Boolean = false)
