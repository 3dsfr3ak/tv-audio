package com.hkfuertes.shairport

import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.test.InstrumentationTestCase
import android.view.KeyEvent
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Exercises actual MediaSession dispatch with notifications off and no track metadata. */
@Suppress("DEPRECATION")
class NowPlayingMediaButtonTest : InstrumentationTestCase() {
    fun testRemoteMediaKeysWithoutNotificationOrTitle() {
        val commands = LinkedBlockingQueue<Int>()
        val data = Bundle().apply {
            putInt(NowPlaying.KEY_STATE, PlaybackState.STATE_PLAYING)
            putBoolean(NowPlaying.KEY_REMOTE, true)
        }
        lateinit var nowPlaying: NowPlaying
        instrumentation.runOnMainSync {
            nowPlaying = NowPlaying(instrumentation.targetContext) { commands.add(it) }
            nowPlaying.update(data)
        }
        try {
            val field = NowPlaying::class.java.getDeclaredField("session").apply { isAccessible = true }
            val controller = (field.get(nowPlaying) as MediaSession).controller
            val keys = mapOf(
                KeyEvent.KEYCODE_MEDIA_PLAY to NowPlaying.PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE to NowPlaying.PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to NowPlaying.PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_STOP to NowPlaying.STOP,
                KeyEvent.KEYCODE_MEDIA_NEXT to NowPlaying.NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS to NowPlaying.PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to NowPlaying.NEXT,
                KeyEvent.KEYCODE_MEDIA_REWIND to NowPlaying.PREVIOUS,
            )
            for ((key, command) in keys) {
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                controller.dispatchMediaButtonEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                assertEquals("Unexpected command for key $key", command, commands.poll(2, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()
                assertTrue("Duplicate command for key $key", commands.isEmpty())
            }
            instrumentation.runOnMainSync {
                nowPlaying.update(Bundle.EMPTY)
                assertNull(field.get(nowPlaying))
            }
        } finally {
            instrumentation.runOnMainSync { nowPlaying.release() }
        }
    }
}
