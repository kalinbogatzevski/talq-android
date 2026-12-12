package talq.app.call

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.tensorflow.lite.Interpreter
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import org.webrtc.VideoProcessor
import org.webrtc.VideoSink

/**
 * Blur or a picture behind the user, on the camera's frames before they reach the encoder and the own preview: a
 * libwebrtc [VideoProcessor] that [WebRtcEngine] puts on the camera's video source only while the camera is on and a
 * background is chosen (Off = no processor, no cost). TalQ for desktop's BackgroundEngine, in its way:
 *
 * - **Who is the person**: the MediaPipe Selfie Segmenter (`assets/selfie_segmenter.tflite`, Apache-2.0; its one
 *   MediaPipe-only operator rewritten into the built-in transposed convolution at development time, weights unchanged)
 *   on LiteRT's CPU interpreter (XNNPACK), on a 256 x 256 copy of the frame turned upright, on its own thread, at most
 *   [SEGMENT_INTERVAL_MS] apart. The last mask is used for the frames in between.
 * - **A steady edge** (TalQ for desktop's compositor, `BackgroundCompositor.cpp` + `bg_mask_refine.frag` +
 *   `bg_compose.frag`, on the CPU), once per mask on the segmenter's thread:
 *   1. over time, at the model's 256 x 256: each mask is mixed with the one before. Desktop mixes 0.7 new + 0.3 old
 *      everywhere; here a small change (model noise at the edge, under [MASK_JITTER]) takes only
 *      [MASK_SMOOTHING_STILL] of the new value and a large one (the person moved, over [MASK_MOTION]) all of it, so
 *      the edge is calmer and a person moving away does not leave a strip of the room behind any longer than before;
 *   2. the mask is brought to the frame's half size (the chroma planes' size) and refined there with desktop's joint
 *      bilateral filter (7 x 7, space sigma 2 pixels, colour sigma 0.1), guided by the frame the model saw: the
 *      mask's edge moves onto the person's real outline. Only pixels near an edge are filtered;
 *   3. desktop's coverage curve: smoothstep from [COVERAGE_LOW] to [COVERAGE_HIGH], no half-transparent fringe of
 *      the room around the person. The luma mask is the refined one enlarged twice.
 * - **Light wrap** (Image only, desktop's 0.30 rim-only bell `4 m (1 - m)`): a little of the picture, blurred, is
 *   screened into the person's rim, so the cut-out looks lit by the picture instead of pasted on.
 * - **The frame**: composed on the CPU from I420, at the frame's own size, which the engine keeps at most 640 x 480
 *   pixels while a background is on. Blur: the frame shrunk four times, box-blurred twice, enlarged again; desktop's
 *   default strength (10 at 720 px wide). Image: the picture cut to fill the frame (as CSS "cover"), upright for whoever
 *   watches, made once per picture, size and rotation.
 * - **Never the room by mistake** (desktop's fail-closed rule): while no mask fits the frame (the model is loading or
 *   failed, the camera turned or switched, the last mask is older than [MASK_MAX_AGE_MS]), the frame is ALL background:
 *   all blurred, or only the picture. A frame that cannot be composed is dropped, never sent as it came. [trouble] says
 *   when the model cannot run on this phone.
 * - **Never stalls the camera**: segmentation runs on its own thread and is skipped while one is under way; the camera's
 *   thread only composes.
 *
 * Threads: [choose] and [release] from any thread; the frame callbacks on the camera's thread; the model, the mask and
 * the picture decoding on [segmenter]'s thread.
 */
class CallBackground(context: Context) : VideoProcessor {
    private val appContext = context.applicationContext
    private val segmenter = Executors.newSingleThreadExecutor { r -> Thread(r, "talq-background") }

    private class Config(val mode: BackgroundMode, val picture: String)

    @Volatile private var config = Config(BackgroundMode.Off, "")
    @Volatile private var sink: VideoSink? = null

    private val _trouble = MutableStateFlow(false)

    /** The model could not be loaded or keeps failing: the whole picture is covered then (see the class header). */
    val trouble: StateFlow<Boolean> = _trouble.asStateFlow()

    /** A background is chosen (the engine puts this processor on the camera only then). */
    val active: Boolean get() = config.mode != BackgroundMode.Off

    // ------------------------------------------------------------ the segmenter's thread

    private var interpreter: Interpreter? = null
    private var modelFailed = false
    private var failures = 0
    private val input: ByteBuffer = ByteBuffer.allocateDirect(MODEL_SIZE * MODEL_SIZE * 3 * 4).order(ByteOrder.nativeOrder())
    private val output: ByteBuffer = ByteBuffer.allocateDirect(MODEL_SIZE * MODEL_SIZE * 4).order(ByteOrder.nativeOrder())
    private val smoothed = FloatArray(MODEL_SIZE * MODEL_SIZE)
    private var smoothedRotation = -1
    private val slots = arrayOfNulls<Mask>(2)

    /** The mask at the chroma planes' size: as sampled from [smoothed], refined, and the refine's edge band. */
    private var rawMask = IntArray(0)
    private var refinedMask = IntArray(0)
    private var bandRows = IntArray(0)
    private var band = IntArray(0)

    /** The picture behind [Picture.key], decoded (any thread reads it; the segmenter's thread writes it). */
    private class Picture(val key: String, val bitmap: Bitmap)

    @Volatile private var picture: Picture? = null

    /** A person mask in the frame's own (buffer) layout: 255 = the person, 0 = background; one byte per pixel. */
    private class Mask(val width: Int, val height: Int, val rotation: Int) {
        val luma = ByteArray(width * height)
        val chroma = ByteArray(((width + 1) / 2) * ((height + 1) / 2))
        @Volatile var at = 0L
    }

    /** The newest mask (written by the segmenter's thread, read by the camera's). */
    @Volatile private var mask: Mask? = null

    /** Set by the camera's thread when it hands [input] over, cleared by the segmenter's once its mask is published. */
    private val busy = AtomicBoolean(false)

    // ------------------------------------------------------------ the camera's thread

    private var lastSegment = 0L
    private var width = 0
    private var height = 0
    private var y = ByteArray(0)
    private var u = ByteArray(0)
    private var v = ByteArray(0)
    private var backY = ByteArray(0)
    private var backU = ByteArray(0)
    private var backV = ByteArray(0)
    private var smallY = IntArray(0)
    private var smallU = IntArray(0)
    private var smallV = IntArray(0)
    private var scratch = IntArray(0)

    /** The picture blurred, for the light wrap; valid while [wrapOn]. */
    private var wrapY = ByteArray(0)
    private var wrapU = ByteArray(0)
    private var wrapV = ByteArray(0)
    private var wrapOn = false

    /**
     * The refine's guide, at the chroma planes' size: the luma averaged 2 x 2, and the chroma as it is. Filled from the
     * frame handed to the model and then read only by the segmenter's thread (handed over like [input], under [busy]).
     */
    private var guideY = ByteArray(0)
    private var guideU = ByteArray(0)
    private var guideV = ByteArray(0)

    /** What [backY]/[backU]/[backV] hold now: "blur" (redone every frame) or the picture key, size and rotation. */
    private var backFor = ""
    private var slowLogged = false

    /** Takes [choice] from the next frame on. Loads (or, for Off, lets go of) the model and the picture off this thread. */
    fun choose(choice: CallBackgroundChoice) {
        config = Config(choice.mode, choice.picture)
        onSegmenter {
            if (choice.mode == BackgroundMode.Off) {
                closeModel()
                picture = null
                mask = null
                slots.fill(null)
            } else {
                loadModel()
                if (choice.mode == BackgroundMode.Image && picture?.key != choice.picture) {
                    picture = CallBackgroundStore.decode(appContext, choice.picture, PICTURE_EDGE_PX)?.let { Picture(choice.picture, it) }
                    if (picture == null) Log.w(TAG, "the background picture could not be loaded")
                }
            }
        }
    }

    /** At the end of the call, after the camera stopped. */
    fun release() {
        sink = null
        onSegmenter {
            closeModel()
            picture = null
            mask = null
        }
        segmenter.shutdown()
    }

    override fun setSink(sink: VideoSink?) {
        this.sink = sink
    }

    override fun onCapturerStarted(success: Boolean) {}

    override fun onCapturerStopped() {}

    /** The camera's thread; [frame] is already cropped and scaled as the video source asks. */
    override fun onFrameCaptured(frame: VideoFrame) {
        val out = sink ?: return
        val cfg = config
        if (cfg.mode == BackgroundMode.Off) {
            out.onFrame(frame)
            return
        }
        val started = SystemClock.elapsedRealtime()
        val composed = try {
            compose(frame, cfg)
        } catch (e: Exception) {
            Log.w(TAG, "a frame could not be composed (${e::class.simpleName})")
            null
        } catch (e: OutOfMemoryError) {
            null
        }
        // Dropped rather than sent as it came: the room must not show.
        composed ?: return
        try {
            out.onFrame(composed)
        } finally {
            composed.release()
        }
        val took = SystemClock.elapsedRealtime() - started
        if (took > SLOW_FRAME_MS && !slowLogged) {
            slowLogged = true
            Log.i(TAG, "composing a ${width}x$height frame took $took ms")
        }
    }

    private fun compose(frame: VideoFrame, cfg: Config): VideoFrame? {
        val rotation = frame.rotation
        val i420 = frame.buffer.toI420() ?: return null
        try {
            take(i420)
        } finally {
            i420.release()
        }
        val w = width
        val h = height
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val now = SystemClock.elapsedRealtime()
        // The model reads this frame as it came, so before anything is drawn over it.
        if (now - lastSegment >= SEGMENT_INTERVAL_MS && busy.compareAndSet(false, true)) {
            lastSegment = now
            fillInput(w, h, rotation)
            fillGuide(w, h)
            val gY = guideY
            val gU = guideU
            val gV = guideV
            if (!onSegmenter { segment(w, h, rotation, gY, gU, gV) }) busy.set(false)
        }
        if (!background(cfg, w, h, rotation)) return null
        val m = mask?.takeIf { it.width == w && it.height == h && it.rotation == rotation && now - it.at <= MASK_MAX_AGE_MS }
        if (m == null) {
            backY.copyInto(y, 0, 0, w * h)
            backU.copyInto(u, 0, 0, cw * ch)
            backV.copyInto(v, 0, 0, cw * ch)
        } else if (wrapOn) {
            blendChromaWrapped(m.chroma, w, h)
            blendLumaWrapped(m.luma, w * h)
        } else {
            blend(y, backY, m.luma, w * h)
            blend(u, backU, m.chroma, cw * ch)
            blend(v, backV, m.chroma, cw * ch)
        }
        val buffer = JavaI420Buffer.allocate(w, h)
        buffer.dataY.put(y, 0, w * h)
        buffer.dataU.put(u, 0, cw * ch)
        buffer.dataV.put(v, 0, cw * ch)
        return VideoFrame(buffer, rotation, frame.timestampNs)
    }

    /** Copies the frame's planes into [y], [u], [v] (tightly packed), growing them when the size changed. */
    private fun take(b: VideoFrame.I420Buffer) {
        val w = b.width
        val h = b.height
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        if (w != width || h != height) {
            width = w
            height = h
            y = ByteArray(w * h)
            u = ByteArray(cw * ch)
            v = ByteArray(cw * ch)
            backY = ByteArray(w * h)
            backU = ByteArray(cw * ch)
            backV = ByteArray(cw * ch)
            wrapY = ByteArray(w * h)
            wrapU = ByteArray(cw * ch)
            wrapV = ByteArray(cw * ch)
            wrapOn = false
            backFor = ""
        }
        copyPlane(b.dataY, b.strideY, y, w, h)
        copyPlane(b.dataU, b.strideU, u, cw, ch)
        copyPlane(b.dataV, b.strideV, v, cw, ch)
    }

    private fun copyPlane(src: ByteBuffer, stride: Int, dst: ByteArray, w: Int, h: Int) {
        val s = src.duplicate()
        if (stride == w) {
            s.position(0)
            s.get(dst, 0, w * h)
            return
        }
        for (row in 0 until h) {
            s.position(row * stride)
            s.get(dst, row * w, w)
        }
    }

    /** Fills the back planes for this frame. False when there is nothing to show yet (the picture is still loading). */
    private fun background(cfg: Config, w: Int, h: Int, rotation: Int): Boolean {
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        if (cfg.mode == BackgroundMode.Blur) {
            blur(y, w, h, 4, backY, ::smallYArray)
            blur(u, cw, ch, 2, backU, ::smallUArray)
            blur(v, cw, ch, 2, backV, ::smallVArray)
            backFor = "blur"
            wrapOn = false
            return true
        }
        val p = picture
        if (p == null || p.key != cfg.picture) {
            // Still loading (or it failed): a plain dark frame, nothing of the room.
            wrapOn = false
            if (backFor != "plain") {
                backY.fill(PLAIN_Y)
                backU.fill(PLAIN_C)
                backV.fill(PLAIN_C)
                backFor = "plain"
            }
            return true
        }
        val key = "${p.key}|$w|$h|$rotation"
        if (backFor != key) {
            wrapOn = false
            backFor = ""
            drawPicture(p.bitmap, w, h, rotation)
            // The light wrap's picture: blurred as Blur blurs the room, once per picture, size and rotation.
            blur(backY, w, h, 4, wrapY, ::smallYArray)
            blur(backU, cw, ch, 2, wrapU, ::smallUArray)
            blur(backV, cw, ch, 2, wrapV, ::smallVArray)
            backFor = key
        }
        wrapOn = true
        return true
    }

    private fun smallYArray(n: Int): IntArray = (if (smallY.size >= n) smallY else IntArray(n).also { smallY = it })
    private fun smallUArray(n: Int): IntArray = (if (smallU.size >= n) smallU else IntArray(n).also { smallU = it })
    private fun smallVArray(n: Int): IntArray = (if (smallV.size >= n) smallV else IntArray(n).also { smallV = it })

    /**
     * Blurs plane [src] (w x h) into [dst]: averaged down by [factor], box-blurred twice there, then enlarged again
     * (bilinear). The radius follows desktop's default strength: 10 pixels at a frame 720 pixels wide.
     */
    private fun blur(src: ByteArray, w: Int, h: Int, factor: Int, dst: ByteArray, small: (Int) -> IntArray) {
        val sw = (w + factor - 1) / factor
        val sh = (h + factor - 1) / factor
        val s = small(sw * sh)
        for (sy in 0 until sh) {
            val y0 = sy * factor
            val y1 = minOf(y0 + factor, h)
            for (sx in 0 until sw) {
                val x0 = sx * factor
                val x1 = minOf(x0 + factor, w)
                var sum = 0
                for (yy in y0 until y1) {
                    val row = yy * w
                    for (xx in x0 until x1) sum += src[row + xx].toInt() and 0xFF
                }
                s[sy * sw + sx] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        // Luma is shrunk 4x from the full width, chroma 2x from half of it: the same small size, the same radius.
        val fullWidth = w * (if (factor == 4) 1 else 2)
        val radius = maxOf(1, (BLUR_STRENGTH * fullWidth / 720f / 4f).roundToInt())
        if (scratch.size < sw * sh) scratch = IntArray(sw * sh)
        repeat(2) {
            boxRows(s, scratch, sw, sh, radius)
            boxColumns(scratch, s, sw, sh, radius)
        }
        enlarge(s, sw, sh, dst, w, h)
    }

    private fun boxRows(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val span = 2 * r + 1
        for (row in 0 until h) {
            val base = row * w
            var sum = 0
            for (k in -r..r) sum += src[base + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                dst[base + x] = sum / span
                sum += src[base + (x + r + 1).coerceAtMost(w - 1)] - src[base + (x - r).coerceAtLeast(0)]
            }
        }
    }

    private fun boxColumns(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val span = 2 * r + 1
        for (x in 0 until w) {
            var sum = 0
            for (k in -r..r) sum += src[k.coerceIn(0, h - 1) * w + x]
            for (row in 0 until h) {
                dst[row * w + x] = sum / span
                sum += src[(row + r + 1).coerceAtMost(h - 1) * w + x] - src[(row - r).coerceAtLeast(0) * w + x]
            }
        }
    }

    /** Bilinear enlargement of [src] (sw x sh, values 0..255) into [dst] (w x h). */
    private fun enlarge(src: IntArray, sw: Int, sh: Int, dst: ByteArray, w: Int, h: Int) {
        val xScale = sw.toFloat() / w
        val yScale = sh.toFloat() / h
        for (row in 0 until h) {
            val fy = ((row + 0.5f) * yScale - 0.5f).coerceIn(0f, (sh - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, sh - 1)
            val wy = ((fy - y0) * 256).toInt()
            val r0 = y0 * sw
            val r1 = y1 * sw
            val out = row * w
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * xScale - 0.5f).coerceIn(0f, (sw - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, sw - 1)
                val wx = ((fx - x0) * 256).toInt()
                val top = src[r0 + x0] * (256 - wx) + src[r0 + x1] * wx
                val bottom = src[r1 + x0] * (256 - wx) + src[r1 + x1] * wx
                dst[out + x] = ((top * (256 - wy) + bottom * wy) shr 16).toByte()
            }
        }
    }

    /** [fg] = [back] where [alpha] is 0, [fg] where it is 255, mixed between. */
    private fun blend(fg: ByteArray, back: ByteArray, alpha: ByteArray, n: Int) {
        for (i in 0 until n) {
            val a = alpha[i].toInt() and 0xFF
            if (a == 255) continue
            val b = back[i].toInt() and 0xFF
            if (a == 0) {
                fg[i] = back[i]
                continue
            }
            val f = fg[i].toInt() and 0xFF
            fg[i] = ((b * (255 - a) + f * a + 127) / 255).toByte()
        }
    }

    /**
     * [blend] of the luma with desktop's light wrap first: on the rim ([RIM_WRAP], zero inside the person and in the
     * background) the frame is screened with the blurred picture, `f + k b (1 - f)` (desktop's `screen3`, on Y alone).
     */
    private fun blendLumaWrapped(alpha: ByteArray, n: Int) {
        for (i in 0 until n) {
            val a = alpha[i].toInt() and 0xFF
            if (a == 255) continue
            if (a == 0) {
                y[i] = backY[i]
                continue
            }
            var f = y[i].toInt() and 0xFF
            f += RIM_WRAP[a] * (wrapY[i].toInt() and 0xFF) * (255 - f) / (255 * 255)
            val b = backY[i].toInt() and 0xFF
            y[i] = ((b * (255 - a) + f * a + 127) / 255).toByte()
        }
    }

    /**
     * Both chroma planes, as [blendLumaWrapped]: the screen's colour is taken in YUV as a move towards the blurred
     * picture's colour, by as much as the luma's light weight there (a bright picture tints the rim more).
     */
    private fun blendChromaWrapped(alpha: ByteArray, w: Int, h: Int) {
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        for (cy in 0 until ch) {
            val lumaRow = minOf(cy * 2, h - 1) * w
            for (cx in 0 until cw) {
                val i = cy * cw + cx
                val a = alpha[i].toInt() and 0xFF
                if (a == 255) continue
                if (a == 0) {
                    u[i] = backU[i]
                    v[i] = backV[i]
                    continue
                }
                val l = lumaRow + minOf(cx * 2, w - 1)
                // 0..255*255: the share of the picture's colour mixed in.
                val k = RIM_WRAP[a] * (wrapY[l].toInt() and 0xFF)
                var fu = u[i].toInt() and 0xFF
                var fv = v[i].toInt() and 0xFF
                fu += ((wrapU[i].toInt() and 0xFF) - fu) * k / (255 * 255)
                fv += ((wrapV[i].toInt() and 0xFF) - fv) * k / (255 * 255)
                val bu = backU[i].toInt() and 0xFF
                val bv = backV[i].toInt() and 0xFF
                u[i] = ((bu * (255 - a) + fu * a + 127) / 255).toByte()
                v[i] = ((bv * (255 - a) + fv * a + 127) / 255).toByte()
            }
        }
    }

    /**
     * The picture, cut to fill a frame of w x h turned by [rotation] (as upright as the person watching sees it), in
     * the frame's own layout as I420.
     */
    private fun drawPicture(bitmap: Bitmap, w: Int, h: Int, rotation: Int) {
        val turned = rotation % 180 != 0
        val uw = if (turned) h else w
        val uh = if (turned) w else h
        val upright = Bitmap.createBitmap(uw, uh, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(uw * uh)
        try {
            // "Cover": the largest middle part of the picture with the frame's shape.
            val bw = bitmap.width
            val bh = bitmap.height
            val crop = if (bw.toLong() * uh > bh.toLong() * uw) {
                val cropW = (bh.toLong() * uw / uh).toInt()
                Rect((bw - cropW) / 2, 0, (bw - cropW) / 2 + cropW, bh)
            } else {
                val cropH = (bw.toLong() * uh / uw).toInt()
                Rect(0, (bh - cropH) / 2, bw, (bh - cropH) / 2 + cropH)
            }
            Canvas(upright).drawBitmap(bitmap, crop, Rect(0, 0, uw, uh), Paint(Paint.FILTER_BITMAP_FLAG))
            upright.getPixels(pixels, 0, uw, 0, 0, uw, uh)
        } finally {
            upright.recycle()
        }
        // From the frame's layout to the upright picture: the frame is shown turned clockwise by [rotation].
        fun at(bx: Int, by: Int): Int = when (rotation) {
            90 -> pixels[bx * uw + (h - 1 - by)]
            180 -> pixels[(h - 1 - by) * uw + (w - 1 - bx)]
            270 -> pixels[(w - 1 - bx) * uw + by]
            else -> pixels[by * uw + bx]
        }
        for (by in 0 until h) {
            for (bx in 0 until w) {
                val p = at(bx, by)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                backY[by * w + bx] = (16 + ((66 * r + 129 * g + 25 * b + 128) shr 8)).coerceIn(0, 255).toByte()
            }
        }
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        for (cy in 0 until ch) {
            for (cx in 0 until cw) {
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                for (dy in 0..1) for (dx in 0..1) {
                    val bx = cx * 2 + dx
                    val by = cy * 2 + dy
                    if (bx >= w || by >= h) continue
                    val p = at(bx, by)
                    r += (p shr 16) and 0xFF
                    g += (p shr 8) and 0xFF
                    b += p and 0xFF
                    n++
                }
                r /= n
                g /= n
                b /= n
                backU[cy * cw + cx] = (128 + ((-38 * r - 74 * g + 112 * b + 128) shr 8)).coerceIn(0, 255).toByte()
                backV[cy * cw + cx] = (128 + ((112 * r - 94 * g - 18 * b + 128) shr 8)).coerceIn(0, 255).toByte()
            }
        }
    }

    /**
     * Writes the model's input from [y], [u], [v]: 256 x 256 RGB in 0..1, the frame turned upright (the model knows
     * people standing up), nearest pixel. libwebrtc's camera frames are BT.601, limited range.
     */
    private fun fillInput(w: Int, h: Int, rotation: Int) {
        val f = input.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
        val cw = (w + 1) / 2
        for (my in 0 until MODEL_SIZE) {
            val vv = (my + 0.5f) / MODEL_SIZE
            for (mx in 0 until MODEL_SIZE) {
                val uu = (mx + 0.5f) / MODEL_SIZE
                // Upright (uu, vv) to the frame's own (s, t).
                val s: Float
                val t: Float
                when (rotation) {
                    90 -> { s = vv; t = 1f - uu }
                    180 -> { s = 1f - uu; t = 1f - vv }
                    270 -> { s = 1f - vv; t = uu }
                    else -> { s = uu; t = vv }
                }
                val bx = (s * w).toInt().coerceIn(0, w - 1)
                val by = (t * h).toInt().coerceIn(0, h - 1)
                val c = 1.164f * ((y[by * w + bx].toInt() and 0xFF) - 16)
                val d = (u[(by / 2) * cw + bx / 2].toInt() and 0xFF) - 128
                val e = (v[(by / 2) * cw + bx / 2].toInt() and 0xFF) - 128
                f.put(((c + 1.596f * e) / 255f).coerceIn(0f, 1f))
                f.put(((c - 0.392f * d - 0.813f * e) / 255f).coerceIn(0f, 1f))
                f.put(((c + 2.017f * d) / 255f).coerceIn(0f, 1f))
            }
        }
    }

    /** Fills the refine's guide from [y], [u], [v] (the frame the model is about to read). */
    private fun fillGuide(w: Int, h: Int) {
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val n = cw * ch
        // New arrays rather than resized ones: the segmenter's thread may still hold the old ones (it is not reading
        // them now: [busy] was just taken, but a reference is captured per hand-over).
        if (guideY.size != n) {
            guideY = ByteArray(n)
            guideU = ByteArray(n)
            guideV = ByteArray(n)
        }
        for (cy in 0 until ch) {
            val y0 = cy * 2
            val y1 = minOf(y0 + 1, h - 1)
            for (cx in 0 until cw) {
                val x0 = cx * 2
                val x1 = minOf(x0 + 1, w - 1)
                val sum = (y[y0 * w + x0].toInt() and 0xFF) + (y[y0 * w + x1].toInt() and 0xFF) +
                    (y[y1 * w + x0].toInt() and 0xFF) + (y[y1 * w + x1].toInt() and 0xFF)
                guideY[cy * cw + cx] = ((sum + 2) shr 2).toByte()
            }
        }
        u.copyInto(guideU, 0, 0, n)
        v.copyInto(guideV, 0, 0, n)
    }

    // ------------------------------------------------------------ the segmenter's thread

    private fun loadModel() {
        if (interpreter != null || modelFailed) return
        try {
            val bytes = appContext.assets.open(MODEL_ASSET).use { it.readBytes() }
            val model = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
            model.put(bytes)
            model.rewind()
            val options = Interpreter.Options().apply {
                setNumThreads(MODEL_THREADS)
                setUseXNNPACK(true)
            }
            interpreter = Interpreter(model, options)
            failures = 0
            _trouble.value = false
        } catch (e: Exception) {
            // UnsatisfiedLinkError (no native library for this phone) is an Error, caught below.
            Log.w(TAG, "the background model could not be loaded (${e::class.simpleName})")
            modelFailed = true
            _trouble.value = true
        } catch (e: LinkageError) {
            Log.w(TAG, "the background model could not be loaded (${e::class.simpleName})")
            modelFailed = true
            _trouble.value = true
        }
    }

    private fun closeModel() {
        runCatching { interpreter?.close() }
        interpreter = null
        smoothedRotation = -1
    }

    /**
     * Runs the model on [input] and publishes the new mask for frames of w x h turned by [rotation]; [gY], [gU], [gV]
     * are that frame's guide (see [fillGuide]).
     */
    private fun segment(w: Int, h: Int, rotation: Int, gY: ByteArray, gU: ByteArray, gV: ByteArray) {
        try {
            if (config.mode == BackgroundMode.Off) return
            loadModel()
            val model = interpreter ?: return
            input.rewind()
            output.rewind()
            model.run(input, output)
            output.rewind()
            val out = output.asFloatBuffer()
            val fresh = smoothedRotation != rotation
            smoothedRotation = rotation
            for (i in 0 until MODEL_SIZE * MODEL_SIZE) {
                val p = out.get(i).coerceIn(0f, 1f)
                smoothed[i] = if (fresh) {
                    p
                } else {
                    // Small change = noise: mostly the old value. Large change = movement: the new value at once.
                    val motion = ((abs(p - smoothed[i]) - MASK_JITTER) / (MASK_MOTION - MASK_JITTER)).coerceIn(0f, 1f)
                    val k = MASK_SMOOTHING_STILL + (1f - MASK_SMOOTHING_STILL) * motion
                    k * p + (1f - k) * smoothed[i]
                }
            }
            val cw = (w + 1) / 2
            val ch = (h + 1) / 2
            val n = cw * ch
            if (rawMask.size != n) {
                rawMask = IntArray(n)
                refinedMask = IntArray(n)
                bandRows = IntArray(n)
                band = IntArray(n)
            }
            fillMask(rawMask, cw, ch, rotation)
            refine(rawMask, gY, gU, gV, cw, ch, refinedMask)
            // Written into the slot the camera's thread is not reading: it reads [mask] only after handing a frame over,
            // and the next frame is handed over only once this one is published ([busy]).
            val index = if (slots[0] != null && slots[0] === mask) 1 else 0
            val slot = slots[index]?.takeIf { it.width == w && it.height == h && it.rotation == rotation }
                ?: Mask(w, h, rotation).also { slots[index] = it }
            for (i in 0 until n) slot.chroma[i] = COVERAGE[refinedMask[i]].toByte()
            enlarge(refinedMask, cw, ch, slot.luma, w, h)
            for (i in 0 until w * h) slot.luma[i] = COVERAGE[slot.luma[i].toInt() and 0xFF].toByte()
            slot.at = SystemClock.elapsedRealtime()
            mask = slot
            failures = 0
            if (_trouble.value) _trouble.value = false
        } catch (e: Exception) {
            if (++failures == FAILURES_TO_REPORT) {
                Log.w(TAG, "the background model keeps failing (${e::class.simpleName})")
                _trouble.value = true
            }
        } finally {
            busy.set(false)
        }
    }

    /**
     * Desktop's joint bilateral mask refine (`bg_mask_refine.frag`) on the CPU: each pixel of [raw] (w x h, 0..255)
     * becomes the average of its 7 x 7 neighbours, weighted by distance (sigma [REFINE_SIGMA_SPACE] pixels) and by how
     * close their colour in the guide is to its own (sigma [REFINE_SIGMA_COLOR] of the RGB distance, taken from YUV:
     * for BT.601 limited range a step of d in Y, U or V is about 2 d in RGB distance). So the mask stops at the
     * person's real outline. Only pixels within the kernel of a pixel that is neither clearly person nor clearly
     * background are filtered; the rest keep their value (the filter would give it back anyway).
     */
    private fun refine(raw: IntArray, gY: ByteArray, gU: ByteArray, gV: ByteArray, w: Int, h: Int, dst: IntArray) {
        val r = REFINE_RADIUS
        // The edge band: how many in-between pixels lie within r, first along each row, then down each column.
        for (row in 0 until h) {
            val base = row * w
            var count = 0
            for (k in 0..minOf(r, w - 1)) if (isEdge(raw[base + k])) count++
            for (x in 0 until w) {
                bandRows[base + x] = count
                val add = x + r + 1
                if (add < w && isEdge(raw[base + add])) count++
                val drop = x - r
                if (drop >= 0 && isEdge(raw[base + drop])) count--
            }
        }
        for (x in 0 until w) {
            var count = 0
            for (k in 0..minOf(r, h - 1)) if (bandRows[k * w + x] > 0) count++
            for (row in 0 until h) {
                band[row * w + x] = count
                val add = row + r + 1
                if (add < h && bandRows[add * w + x] > 0) count++
                val drop = row - r
                if (drop >= 0 && bandRows[drop * w + x] > 0) count--
            }
        }
        val span = 2 * r + 1
        for (row in 0 until h) {
            val y0 = maxOf(0, row - r)
            val y1 = minOf(h - 1, row + r)
            for (x in 0 until w) {
                val i = row * w + x
                if (band[i] == 0) {
                    dst[i] = raw[i]
                    continue
                }
                val cY = gY[i].toInt() and 0xFF
                val cU = gU[i].toInt() and 0xFF
                val cV = gV[i].toInt() and 0xFF
                val x0 = maxOf(0, x - r)
                val x1 = minOf(w - 1, x + r)
                var sum = 0f
                var total = 0f
                for (yy in y0..y1) {
                    val rowBase = yy * w
                    val spaceRow = (yy - row + r) * span - x + r
                    for (xx in x0..x1) {
                        val j = rowBase + xx
                        val dY = (gY[j].toInt() and 0xFF) - cY
                        val dU = (gU[j].toInt() and 0xFF) - cU
                        val dV = (gV[j].toInt() and 0xFF) - cV
                        val s = dY * dY + dU * dU + dV * dV
                        if (s >= COLOR_LUT_SIZE) continue // weight below 1e-5
                        val weight = SPACE_WEIGHTS[spaceRow + xx] * COLOR_WEIGHTS[s]
                        sum += raw[j] * weight
                        total += weight
                    }
                }
                // The pixel itself always counts with weight 1, so total >= 1.
                dst[i] = (sum / total + 0.5f).toInt().coerceIn(0, 255)
            }
        }
    }

    private fun isEdge(value: Int): Boolean = value > EDGE_LOW && value < EDGE_HIGH

    /** The smoothed 256 x 256 mask, sampled (bilinear, 0..255) for every pixel of a w x h plane in the frame's own layout. */
    private fun fillMask(dst: IntArray, w: Int, h: Int, rotation: Int) {
        val n = MODEL_SIZE
        for (by in 0 until h) {
            val t = (by + 0.5f) / h
            for (bx in 0 until w) {
                val s = (bx + 0.5f) / w
                // The frame's own (s, t) to upright (uu, vv): the inverse of fillInput's turn.
                val uu: Float
                val vv: Float
                when (rotation) {
                    90 -> { uu = 1f - t; vv = s }
                    180 -> { uu = 1f - s; vv = 1f - t }
                    270 -> { uu = t; vv = 1f - s }
                    else -> { uu = s; vv = t }
                }
                val fx = (uu * n - 0.5f).coerceIn(0f, (n - 1).toFloat())
                val fy = (vv * n - 0.5f).coerceIn(0f, (n - 1).toFloat())
                val x0 = fx.toInt()
                val y0 = fy.toInt()
                val x1 = minOf(x0 + 1, n - 1)
                val y1 = minOf(y0 + 1, n - 1)
                val ax = fx - x0
                val ay = fy - y0
                val top = smoothed[y0 * n + x0] * (1f - ax) + smoothed[y0 * n + x1] * ax
                val bottom = smoothed[y1 * n + x0] * (1f - ax) + smoothed[y1 * n + x1] * ax
                dst[by * w + bx] = ((top * (1f - ay) + bottom * ay) * 255f + 0.5f).toInt().coerceIn(0, 255)
            }
        }
    }

    /** Runs [block] on the segmenter's thread; false once [release] stopped it. */
    private fun onSegmenter(block: () -> Unit): Boolean = try {
        segmenter.execute(block)
        true
    } catch (e: RejectedExecutionException) {
        false
    }

    private companion object {
        const val TAG = "TalqBackground"
        const val MODEL_ASSET = "selfie_segmenter.tflite"
        const val MODEL_SIZE = 256
        const val MODEL_THREADS = 2

        /** At most this often (about 15 times a second) the model looks again; frames in between keep the last mask. */
        const val SEGMENT_INTERVAL_MS = 66L

        /** An older mask is not trusted (the person may have moved away from it): the frame is all background then. */
        const val MASK_MAX_AGE_MS = 500L

        /**
         * Smoothing over time at the model's size. Desktop mixes 0.7 new + 0.3 old everywhere; here the new mask counts
         * [MASK_SMOOTHING_STILL] where it changed by less than [MASK_JITTER] (noise), all of it from [MASK_MOTION] on
         * (movement: a trailing mask would show a strip of the room), in a straight line between.
         */
        const val MASK_SMOOTHING_STILL = 0.5f
        const val MASK_JITTER = 0.1f
        const val MASK_MOTION = 0.5f

        /** Desktop's joint bilateral refine: a 7 x 7 kernel, space sigma 2 pixels, colour sigma 0.1 (RGB 0..1). */
        const val REFINE_RADIUS = 3
        const val REFINE_SIGMA_SPACE = 2f
        const val REFINE_SIGMA_COLOR = 0.1f

        /** A mask value strictly between these (0..255) is "neither person nor background": it starts the refine. */
        const val EDGE_LOW = 3
        const val EDGE_HIGH = 252

        /**
         * The coverage edge: smoothstep over the refined mask. Desktop uses 0.45..0.70; on a phone that dropped the top of
         * the head in and out (owner's live test, 2026-12-12), so the person starts lower here.
         */
        const val COVERAGE_LOW = 0.30f
        const val COVERAGE_HIGH = 0.60f

        /** Desktop's light wrap strength (kLightWrapping), on its rim-only bell 4 m (1 - m). */
        const val LIGHT_WRAP = 0.30f

        /** Sum of squared Y, U, V steps past which a neighbour's colour weight is under 1e-5 (left out). */
        const val COLOR_LUT_SIZE = 4096

        val SPACE_WEIGHTS = FloatArray((2 * REFINE_RADIUS + 1) * (2 * REFINE_RADIUS + 1)) { i ->
            val dx = i % (2 * REFINE_RADIUS + 1) - REFINE_RADIUS
            val dy = i / (2 * REFINE_RADIUS + 1) - REFINE_RADIUS
            exp(-(dx * dx + dy * dy) / (2f * REFINE_SIGMA_SPACE * REFINE_SIGMA_SPACE))
        }

        /**
         * Colour weight by s = dY² + dU² + dV² (0..255 units). The RGB distance squared (0..1) is about 4 s / 255², and
         * desktop's weight is exp(-distance² / (2 sigma²)).
         */
        val COLOR_WEIGHTS = FloatArray(COLOR_LUT_SIZE) { s ->
            exp(-4f * s / (255f * 255f) / (2f * REFINE_SIGMA_COLOR * REFINE_SIGMA_COLOR))
        }

        /** The refined mask (0..255) through desktop's smoothstep coverage edge, back to 0..255. */
        val COVERAGE = IntArray(256) { v ->
            val t = ((v / 255f - COVERAGE_LOW) / (COVERAGE_HIGH - COVERAGE_LOW)).coerceIn(0f, 1f)
            (t * t * (3f - 2f * t) * 255f + 0.5f).toInt()
        }

        /** Light wrap per coverage (0..255): LIGHT_WRAP * 4 m (1 - m), as 0..255; zero at 0 and 255, about 77 at the middle. */
        val RIM_WRAP = IntArray(256) { a ->
            val m = a / 255f
            (LIGHT_WRAP * 4f * m * (1f - m) * 255f + 0.5f).toInt()
        }

        /** Desktop's default blur strength (its slider's 10, in pixels at a frame 720 pixels wide). */
        const val BLUR_STRENGTH = 10f

        /** Pictures are decoded at least this large on their long edge (the frame is at most 640). */
        const val PICTURE_EDGE_PX = 640

        const val FAILURES_TO_REPORT = 10
        const val SLOW_FRAME_MS = 50L

        /** A dark grey while a picture is still loading. */
        const val PLAIN_Y: Byte = 40
        const val PLAIN_C: Byte = -128 // 128 as an unsigned byte: no colour
    }
}
