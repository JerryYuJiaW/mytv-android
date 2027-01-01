package com.github.mytv.android

import android.os.Handler
import android.os.Looper

/** A tune owns one pending reveal. Replaced or dismissed panels never reopen themselves. */
abstract class BannerGate {
    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null
    private var settling = false

    protected abstract fun publish(ready: Boolean)

    @Synchronized
    fun begin() {
        pending?.let { main.removeCallbacks(it) }
        publish(false)
        settling = false
        schedule(1600L) // Allow channel information even if the stream never reports ready.
    }

    @Synchronized
    fun ready() {
        val timeout = pending ?: return
        if (settling) return
        settling = true
        main.removeCallbacks(timeout)
        // Coalesce format notifications adjacent to STATE_READY. Never delay playback.
        schedule(80L)
    }

    private fun schedule(delayMs: Long) {
        val task = object : Runnable {
            override fun run() = reveal(this)
        }
        pending = task
        main.postDelayed(task, delayMs)
    }

    @Synchronized
    private fun reveal(task: Runnable) {
        if (pending !== task) return
        pending = null
        publish(true)
    }
}
