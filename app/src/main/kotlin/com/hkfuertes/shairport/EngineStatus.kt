package com.hkfuertes.shairport

import java.util.concurrent.CopyOnWriteArraySet

/**
 * Live state of each part of the receiver, shown in the settings screen. Written by
 * ReceiverService (engine process, its metadata hub, NQPTP watcher, Wi-Fi) and VolumeSync (Shairport's metadata).
 */
object EngineStatus {
    @Volatile var nqptp = false
        private set
    /** First of the two UDP ports of the running NQPTP, null without one. */
    @Volatile var nqptpPortBase: Int? = null
        private set
    @Volatile var shairport = false
        private set
    /** Registered with NsdManager, at all and as an AirPlay 2 receiver (`_airplay._tcp`). */
    @Volatile var advertising = false
        private set
    @Volatile var airplay2 = false
        private set
    /** Current Wi-Fi IPv4 address. */
    @Volatile var address: String? = null
        private set
    /** Sender currently playing to us, null when idle. */
    @Volatile var source: String? = null
        private set
    @Volatile private var sourceName: String? = null
    data class Track(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val artworkUri: String? = null,
        val remoteAvailable: Boolean = false,
        val playbackActive: Boolean = false,
        val durationMs: Long = -1,
    )

    @Volatile var track = Track()
        private set

    @Volatile var lyricsTiming: LyricsTiming? = null
        private set

    @Volatile private var reportedPositionMs = -1L
    @Volatile private var reportedAtMs = 0L
    @Volatile private var playingNow = false
    @Volatile private var trackEstimate: TrackEstimate? = null
    @Volatile internal var radioTiming = false
        private set

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) = listeners.add(listener)
    fun removeListener(listener: () -> Unit) = listeners.remove(listener)
    private fun changed() = listeners.forEach { it() }

    /** [ArtistNames.display] has changed; lookups and timing keep the artist as sent. */
    internal fun artistConfirmed() = changed()

    fun wifiAddress(address: String?) {
        this.address = address
        changed()
    }

    fun advertised(advertising: Boolean, airplay2: Boolean) {
        this.advertising = advertising
        this.airplay2 = airplay2
        changed()
    }

    fun nqptpRunning(running: Boolean, portBase: Int? = null) {
        nqptp = running
        nqptpPortBase = portBase.takeIf { running }
        changed()
    }

    fun shairportRunning(running: Boolean) {
        shairport = running
        if (!running) playing(false)
        changed()
    }

    fun engineStopped() {
        shairport = false
        advertising = false
        airplay2 = false
        playing(false)
    }

    /** Shairport metadata: `snam` names the sender, `pbeg`/`pend` bracket playback. */
    fun senderName(name: String) {
        sourceName = name
    }

    fun playing(playing: Boolean) {
        source = if (playing) sourceName ?: "AirPlay" else null
        if (!playing) {
            lyricsTiming = null
            reportedPositionMs = -1
            reportedAtMs = 0
            playingNow = false
            trackEstimate = null
            radioTiming = false
            track = Track()
        }
        changed()
    }

    internal fun songPosition(nowMs: Long): SongPosition? {
        lyricsTiming?.let { return SongPosition(it.positionAt(nowMs)) }
        val reported = reportedPositionMs
        if (!radioTiming && reported >= 0) {
            // The sender reports where it is, not where we are: keep it running until the
            // next report. AirPlay 2 has no frame-accurate playout position, so this
            // estimate is what drives the progress bar and the lyrics there.
            val advance = if (playingNow) (nowMs - reportedAtMs).coerceAtLeast(0) else 0
            return SongPosition(reported + advance)
        }
        return trackEstimate?.let { SongPosition(it.positionAt(nowMs), estimated = true) }
    }

    fun updateTrack(track: Track, timing: LyricsTiming?, positionMs: Long, playing: Boolean, nowMs: Long) {
        val previous = this.track
        val titleChanged = previous.title != track.title
        if (!track.playbackActive || titleChanged ||
            previous.artist != track.artist || previous.album != track.album
        ) {
            lyricsTiming = null
        }
        if (timing != null && track.playbackActive) lyricsTiming = timing
        val wasRadio = radioTiming
        val outsideTrack = track.durationMs > 0 && positionMs - 2_000 > track.durationMs
        radioTiming = track.playbackActive && lyricsTiming == null &&
            (outsideTrack || wasRadio && positionMs < 0 && !titleChanged)
        val reported = positionMs.takeIf { track.playbackActive && !outsideTrack } ?: -1
        val wasPlaying = playingNow
        playingNow = playing && track.playbackActive
        // AirPlay 2 sends the position once per now-playing message and then repeats the same
        // value. Re-anchoring on every repeat would freeze the estimate, so only anchor when
        // it actually moves (or playback starts).
        if (reported != reportedPositionMs || (playingNow && !wasPlaying)) {
            reportedPositionMs = reported
            reportedAtMs = nowMs
        }
        trackEstimate = when {
            !track.playbackActive || track.title.isNullOrBlank() -> null
            titleChanged -> {
                if (previous.playbackActive && !previous.title.isNullOrBlank()) {
                    TrackEstimate(playingSinceMs = nowMs.takeIf { playing })
                } else null
            }
            else -> trackEstimate?.withPlaybackState(playing, nowMs)
        }
        if (previous == track && wasRadio == radioTiming) return
        this.track = track
        changed()
    }
}
