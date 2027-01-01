package com.github.mytv.android

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** Visual progress only. Redrawing or reversing a slide never issues a seek. */
internal class SeekMotion(origin: Float) {
    private var from = origin
    private var to = origin
    private var started = 0L
    private var duration = 0L
    private var holding = false

    fun position(now: Long): Float {
        if (!running(now)) return to
        val t = (now - started).coerceAtLeast(0L).toFloat() / duration
        val progress = if (holding) t else t * (2f - t)
        return from + (to - from) * progress
    }

    fun running(now: Long) = from != to && now < started + duration

    fun slide(target: Float, held: Boolean, now: Long) {
        from = position(now)
        to = target
        started = now
        holding = held
        // Overlap the next 400 ms step to absorb jitter in the remote's repeat interval.
        duration = if (held) SeekTimeline.SETTLE_MS - 20L else 160L
    }

    fun release(now: Long) {
        if (!holding || !running(now)) return
        val remaining = started + duration - now
        slide(to, false, now)
        duration = minOf(remaining, 120L)
    }
}

/** One sequence of remote key events. All positions and timestamps are in milliseconds. */
internal class SeekTimeline(
    val start: Long,
    val end: Long,
    position: Long,
    val mode: Int,
    now: Long = end,
) {
    companion object {
        const val MEDIA = 0
        const val REPLAY = 1
        const val LIVE = 2
        private const val MIN_STEP = 15_000L
        private const val MAX_STEP = 30_000L
        private const val RAMP_MS = 3_000L
        const val REPEAT_MS = 400L
        const val SETTLE_MS = 500L
    }

    val playableEnd = if (mode == LIVE) now.coerceIn(start, end) else end
    val origin = position.coerceIn(start, playableEnd)
    var target = origin
        private set
    var dueAt = 0L
        private set
    private var lastStep = -REPEAT_MS
    private var holdStart = 0L
    private var direction = 0

    // Repeats that do not move the cursor still postpone the single stream reload.
    fun signal(forward: Boolean, repeat: Boolean, uptime: Long) {
        dueAt = uptime + SETTLE_MS
        val sign = if (forward) 1 else -1
        // Each new press starts slowly, even if it joins a pending seek.
        // Ramp by elapsed time so the remote's repeat frequency doesn't set the speed.
        if (!repeat || direction != sign) {
            holdStart = uptime
        } else if (uptime - lastStep < REPEAT_MS) return
        lastStep = uptime
        direction = sign
        val held = (uptime - holdStart).coerceIn(0L, RAMP_MS)
        val step = MIN_STEP + (MAX_STEP - MIN_STEP) * held / RAMP_MS
        val next = (target + sign * step).coerceIn(start, playableEnd)
        target = when {
            mode == LIVE && forward && playableEnd - next < 10_000L -> playableEnd
            // Finite replay URLs require at least a minute of playable material.
            mode == REPLAY && forward -> maxOf(target, minOf(next, end - 60_000L))
            mode == REPLAY && next < target -> minOf(next, maxOf(start, end - 60_000L))
            else -> next
        }
    }

    val atLiveEdge get() = mode == LIVE && target == playableEnd
    val changed get() = target != origin

    val right: Long get() = if (end == Long.MAX_VALUE) maxOf(origin, target) + 60_000L else end
    val left get() = start

    fun fraction(value: Long): Float =
        ((value - left).toDouble() / (right - left).coerceAtLeast(1L)).coerceIn(0.0, 1.0).toFloat()

    fun label(value: Long): String {
        if (mode == MEDIA) {
            val seconds = value / 1000L
            return String.format(Locale.US, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
        val day = SimpleDateFormat("yyyyMMdd", Locale.US)
        val pattern = if (day.format(Date(left)) != day.format(Date(right))) "MM/dd HH:mm:ss" else "HH:mm:ss"
        return SimpleDateFormat(pattern, Locale.US).format(Date(value))
    }

    fun offset(): String {
        val seconds = abs(target - origin) / 1000L
        val sign = if (target < origin) "−" else "+"
        return String.format(Locale.US, "%s%02d:%02d", sign, seconds / 60, seconds % 60)
    }
}
