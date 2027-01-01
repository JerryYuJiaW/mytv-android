package com.github.mytv.android

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import android.util.Log

internal interface SeekHost {
    fun valid(): Boolean
    fun apply(target: Long, end: Long, live: Boolean)
}

/** The HUD never takes focus. A key burst owns a single seek, even during slow URL reloads. */
internal object KeySeekPreview {
    private val handler = Handler(Looper.getMainLooper())
    private var activity: Activity? = null
    private var hud: SeekHud? = null
    private var pending: SeekTimeline? = null
    private var host: SeekHost? = null
    private var key = KeyEvent.KEYCODE_UNKNOWN
    private var holding = false
    private var lastSignal = 0L

    @JvmStatic fun onKey(event: KeyEvent) {
        val code = event.keyCode
        holding = event.action == KeyEvent.ACTION_DOWN && event.repeatCount > 0
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            key = code
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_DPAD_CENTER ||
                code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN) cancel()
        }
        val active = pending ?: return
        if (code != key) return
        if (event.isCanceled) {
            cancel()
        } else if (event.action == KeyEvent.ACTION_UP || event.repeatCount == 0) {
            handler.removeCallbacks(settle)
            lastSignal = SystemClock.uptimeMillis()
            if (event.action == KeyEvent.ACTION_UP) hud?.release(lastSignal)
            handler.postDelayed(settle, SeekTimeline.SETTLE_MS)
        } else if (event.repeatCount > 0 &&
            (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || code == KeyEvent.KEYCODE_MEDIA_REWIND)) {
            move(active, code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, true)
        }
    }

    @JvmStatic fun attach(owner: Activity) {
        if (activity !== owner) cancel()
        activity = owner
    }

    @JvmStatic fun detach(owner: Activity) {
        if (activity !== owner) return
        cancel()
        activity = null
    }

    private val hide = Runnable {
        hud?.let { (it.parent as? FrameLayout)?.removeView(it) }
        hud = null
    }

    private val settle = Runnable {
        val session = pending ?: return@Runnable
        val sink = host
        pending = null
        host = null
        if (sink == null || !sink.valid()) {
            hide.run()
            return@Runnable
        }
        if (session.changed) {
            Log.d("SeekPreview", "commit deltaMs=${session.target - session.origin} idleMs=${SystemClock.uptimeMillis() - lastSignal} live=${session.atLiveEdge}")
            sink.apply(session.target, session.playableEnd, session.atLiveEdge)
        }
        handler.postDelayed(hide, 1_650L)
    }

    private fun cancel() {
        handler.removeCallbacks(settle)
        handler.removeCallbacks(hide)
        pending = null
        host = null
        hide.run()
    }

    @JvmStatic fun missingProgramme(repeat: Boolean) {
        val owner = activity ?: return
        if (!repeat && pending == null) Toast.makeText(owner, "暂无当前节目信息，无法调节进度", Toast.LENGTH_SHORT).show()
    }

    @JvmStatic fun step(
        sink: SeekHost, start: Long, end: Long, current: Long, mode: Int, forward: Boolean, repeat: Boolean,
        now: Long,
    ) {
        if (activity == null) return
        if (host?.valid() == false) cancel()
        val timeline = pending ?: SeekTimeline(start, end.coerceAtLeast(start), current, mode, now).also {
            pending = it
            host = sink
        }
        move(timeline, forward, repeat)
    }

    private fun move(timeline: SeekTimeline, forward: Boolean, repeat: Boolean) {
        val owner = activity ?: return
        if (owner.isFinishing || owner.isDestroyed) return
        handler.removeCallbacks(hide)
        handler.removeCallbacks(settle)
        val before = timeline.target
        lastSignal = SystemClock.uptimeMillis()
        timeline.signal(forward, repeat, lastSignal)
        handler.postAtTime(settle, timeline.dueAt)
        if (hud?.timeline === timeline && before == timeline.target) return
        val panel = hud ?: SeekHud(owner).also {
            val root = owner.findViewById<FrameLayout>(android.R.id.content)
            root.addView(it, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            hud = it
        }
        panel.update(timeline, holding || repeat, lastSignal)
    }
}

private class SeekHud(owner: Activity) : View(owner) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bold = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val accent = 0xFF71D7FF.toInt()
    private val muted = 0xFFC5D0DB.toInt()
    var timeline: SeekTimeline? = null
        private set
    private var startLabel = ""
    private var endLabel = ""
    private var cursor = ""
    private var origin = ""
    private var delta = ""

    private var motion = SeekMotion(0f)

    fun release(now: Long) = motion.release(now)

    fun update(t: SeekTimeline, held: Boolean, now: Long) {
        if (timeline !== t) motion = SeekMotion(t.fraction(t.origin))
        motion.slide(t.fraction(t.target), held, now)
        timeline = t
        startLabel = t.label(t.left)
        endLabel = if (t.end == Long.MAX_VALUE) "" else t.label(t.right)
        cursor = t.label(t.target)
        origin = "当前  " + t.label(t.origin)
        delta = when {
            t.atLiveEdge -> if (t.changed) "回到直播" else "已到直播"
            !t.changed && t.target == t.origin && t.target > t.start -> "当前位置"
            !t.changed -> "已到开头"
            else -> (if (t.target < t.origin) "快退  " else "快进  ") + t.offset()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val t = timeline ?: return
        val unit = width / 1280f
        canvas.save()
        canvas.translate(width / 2f, height - 56f * unit)
        canvas.scale(unit, unit)
        paint.color = 0xEB101720.toInt()
        canvas.drawRoundRect(-458f, -119f, 458f, 0f, 12f, 12f, paint)
        fun label(text: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align) {
            paint.typeface = bold
            paint.textSize = size
            paint.color = color
            paint.textAlign = align
            canvas.drawText(text, x, y, paint)
        }
        label(origin, -426f, -78f, 20f, muted, Paint.Align.LEFT)
        label(cursor, 0f, -76f, 31f, -1, Paint.Align.CENTER)
        label(delta, 426f, -78f, 21f, accent, Paint.Align.RIGHT)
        val now = SystemClock.uptimeMillis()
        val x = -426f + motion.position(now) * 852f
        val from = -426f + t.fraction(t.origin) * 852f
        paint.color = 0xFF303C4D.toInt()
        canvas.drawRoundRect(-426f, -55f, 426f, -49f, 3f, 3f, paint)
        paint.color = 0xFF79899A.toInt()
        val available = -426f + t.fraction(t.playableEnd) * 852f
        canvas.drawRoundRect(-426f, -55f, available, -49f, 3f, 3f, paint)
        paint.color = accent
        canvas.drawRoundRect(-426f, -55f, x, -49f, 3f, 3f, paint)
        paint.color = -1
        canvas.drawRoundRect(from - 1.5f, -59f, from + 1.5f, -45f, 1.5f, 1.5f, paint)
        canvas.drawCircle(x, -52f, 10f, paint)
        paint.color = accent
        canvas.drawCircle(x, -52f, 6.5f, paint)
        label(startLabel, -426f, -17f, 17f, muted, Paint.Align.LEFT)
        label(endLabel, 426f, -17f, 17f, muted, Paint.Align.RIGHT)
        canvas.restore()
        if (motion.running(now)) postInvalidateOnAnimation()
    }
}
