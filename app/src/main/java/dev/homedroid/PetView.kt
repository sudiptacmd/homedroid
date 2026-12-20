package dev.homedroid

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import kotlin.math.min

/**
 * Shows the cat. Redraws a few times a second while [animating] (breathing, blinking, tail),
 * crossfades when the pose changes, and stands still when the system's animations are off.
 */
class PetView(ctx: Context) : View(ctx) {
    private val art = CatArt()
    private var pose = PetCore.Pose.SIT
    private var previous: PetCore.Pose? = null
    private var coat = PetCore.Coat.CALICO
    private var look = PetCore.Look()
    private var palette = CatScene.palette(coat, look)
    private var fade = 1f
    private var fader: ValueAnimator? = null
    private val start = SystemClock.uptimeMillis()
    private val reduced get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    /** Whether the idle animation runs. The dock turns it off while the screen is blank. */
    var animating = false
        set(v) { if (field != v) { field = v; if (v) { removeCallbacks(frame); post(frame) } else removeCallbacks(frame) } }

    private val frame = object : Runnable {
        override fun run() {
            if (!animating || !isAttachedToWindow) return
            invalidate()
            if (!reduced) postDelayed(this, FRAME_MS)
        }
    }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    /** Sets what to show. A new pose crossfades in; the same pose only refreshes colours and the description. */
    fun update(pose: PetCore.Pose, coat: PetCore.Coat, look: PetCore.Look, description: String) {
        contentDescription = description
        if (coat != this.coat || look != this.look) { this.coat = coat; this.look = look; palette = CatScene.palette(coat, look) }
        if (pose != this.pose) {
            if (reduced || !isAttachedToWindow) { this.pose = pose; previous = null; fade = 1f }
            else {
                previous = this.pose; this.pose = pose; fade = 0f
                fader?.cancel()
                fader = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = FADE_MS
                    addUpdateListener { fade = it.animatedValue as Float; if (fade >= 1f) previous = null; invalidate() }
                    start()
                }
            }
        }
        invalidate()
    }

    /** Colours only (night, dimming, accent): used when the display state changes. */
    fun setLook(look: PetCore.Look) {
        if (look == this.look) return
        this.look = look; palette = CatScene.palette(coat, look); invalidate()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (animating) post(frame) }
    override fun onDetachedFromWindow() { removeCallbacks(frame); fader?.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val t = if (reduced) 0.0 else (SystemClock.uptimeMillis() - start) / 1000.0
        canvas.save()
        canvas.translate((width - size) / 2f, (height - size) / 2f)
        val k = size / CatScene.SIZE
        canvas.scale(k, k)
        val prev = previous
        if (prev != null && fade < 1f) {
            // Each pose is composited as one layer, so overlapping shapes do not show through each other.
            canvas.saveLayerAlpha(0f, 0f, CatScene.SIZE, CatScene.SIZE, ((1f - fade) * 255).toInt())
            art.draw(canvas, CatScene.of(prev), palette, t)
            canvas.restore()
            canvas.saveLayerAlpha(0f, 0f, CatScene.SIZE, CatScene.SIZE, (fade * 255).toInt())
            art.draw(canvas, CatScene.of(pose), palette, t)
            canvas.restore()
        } else art.draw(canvas, CatScene.of(pose), palette, t)
        canvas.restore()
    }

    private companion object {
        const val FRAME_MS = 100L
        const val FADE_MS = 400L
    }
}
