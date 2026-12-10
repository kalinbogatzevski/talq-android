package talq.app.files

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import talq.core.model.RichObject

data class VoiceShape(val durationMs: Long, val bars: List<Float>)

/**
 * The length and 64 loudness values of voice messages and audio files, for their cards: the file is downloaded once
 * through [ReceivedFiles] (into its cache, so the player then plays it from there), decoded, and only the result is
 * kept, in memory and in a tiny file per file id + etag under `cache/waveforms/`. Cleared at sign-out.
 *
 * What starts it: a card on screen ([load], from its effect), automatically only for files of known size up to
 * [AUTO_LIMIT]; a play or seek ([request]) also for a voice message up to [PLAYED_LIMIT]. A shape already on disk is
 * read at once. A download waits for one of [DOWNLOADS] turns, and a card that leaves the screen while it waits
 * leaves the queue; a download that has its turn runs to its end (another card may want the file) but holds the turn
 * meanwhile, so a fast scroll cannot start more than that many. One decode at a time. Main thread.
 */
class VoiceWaveform(private val context: Context, private val scope: CoroutineScope, private val received: ReceivedFiles) {
    private val downloads = Semaphore(DOWNLOADS)
    private val decoding = Mutex()
    private val _shapes = MutableStateFlow<Map<String, VoiceShape>>(emptyMap())
    val shapes: StateFlow<Map<String, VoiceShape>> = _shapes.asStateFlow()

    /** Keys asked for and not done yet; one request per key. */
    private val pending = HashSet<String>()

    /** Work that no card owns (a play's request, a download that has its turn): cancelled at sign-out. */
    private val jobs = HashSet<Job>()

    /** Raised at sign-out: work started before it keeps nothing. */
    private var generation = 0

    fun key(file: RichObject): String = file.id + ":" + file.etag

    /**
     * For a card on screen, from its effect: cancelling the call (the card left the screen) takes the request out of
     * the queue. [played]: the user played or sought it, which lifts the automatic size limit.
     */
    suspend fun load(file: RichObject, played: Boolean = false) {
        if (file.size > (if (played) PLAYED_LIMIT else AUTO_LIMIT) || (!played && file.size <= 0)) return
        val key = key(file)
        if (key in _shapes.value || key in pending) return
        pending += key
        val mine = generation
        var handedOver = false
        try {
            // A shape already on disk never waits behind a download.
            val stored = withContext(Dispatchers.IO) { read(key) }
            if (stored != null) {
                if (mine == generation) _shapes.update { it + (key to stored) }
                return
            }
            // Only cards on screen wait, so this is hardly ever reached; it bounds the queue all the same.
            if (!played && pending.size > MAX_PENDING) return
            downloads.acquire()
            if (mine != generation) {
                downloads.release()
                return
            }
            handedOver = true
            // Undispatched: its `finally` runs even if it is cancelled at once, so the turn is always given back.
            track(scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    produce(file, key, mine)
                } finally {
                    downloads.release()
                    if (mine == generation) pending -= key
                }
            })
        } finally {
            if (!handedOver && mine == generation) pending -= key
        }
    }

    /** A play or a seek (the user's action): not withdrawn when the card leaves the screen. */
    fun request(file: RichObject, played: Boolean = false) {
        track(scope.launch { load(file, played) })
    }

    fun clear() {
        generation++
        jobs.toList().forEach { it.cancel() }
        jobs.clear()
        pending.clear()
        _shapes.value = emptyMap()
        scope.launch(Dispatchers.IO) { File(context.cacheDir, "waveforms").deleteRecursively() }
    }

    private fun track(job: Job) {
        if (job.isCompleted) return
        jobs += job
        job.invokeOnCompletion { scope.launch(Dispatchers.Main.immediate) { jobs -= job } }
    }

    private suspend fun produce(file: RichObject, key: String, mine: Int) {
        try {
            // On the main thread: ReceivedFiles is owned by it.
            val local = received.obtain(file)
            if (mine != generation) return
            val shape = decoding.withLock { withContext(Dispatchers.IO) { decode(local) } }
            if (mine != generation) return
            // A sign-out while it is written must still reach the check below. One `withContext(NonCancellable +
            // Dispatchers.IO)` would not do: a call that changes the dispatcher is cancelled on its way back; the outer
            // NonCancellable keeps the dispatcher, so neither its start nor its return can be cancelled.
            withContext(NonCancellable) { withContext(Dispatchers.IO) { write(key, shape) } }
            if (mine != generation) {
                // Signed out while it was written: the cache was already emptied.
                withContext(NonCancellable + Dispatchers.IO) { cache(key).delete() }
                return
            }
            _shapes.update { it + (key to shape) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Flat bars stay; the card asks again when it next comes on screen.
        }
    }

    private fun cache(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, "waveforms"), hash)
    }

    private fun read(key: String): VoiceShape? = runCatching {
        DataInputStream(cache(key).inputStream().buffered()).use { input ->
            if (input.readInt() != 1) return null
            VoiceShape(input.readLong(), List(64) { input.readUnsignedByte() / 255f })
        }
    }.getOrNull()

    private fun write(key: String, shape: VoiceShape) {
        val file = cache(key)
        file.parentFile?.mkdirs()
        DataOutputStream(file.outputStream().buffered()).use { output ->
            output.writeInt(1)
            output.writeLong(shape.durationMs)
            shape.bars.forEach { output.writeByte((it.coerceIn(0f, 1f) * 255).toInt()) }
        }
    }

    private fun decode(file: File): VoiceShape {
        if (file.extension.equals("wav", ignoreCase = true)) return decodeWav(file)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: error("audio type missing")
            val duration = format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            val codec = MediaCodec.createDecoderByType(mime)
            val peaks = FloatArray(64)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputEnded = false
                var outputEnded = false
                while (!outputEnded) {
                    if (!inputEnded) {
                        val index = codec.dequeueInputBuffer(10_000)
                        if (index >= 0) {
                            val bytes = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                            if (bytes < 0) {
                                codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                codec.queueInputBuffer(index, 0, bytes, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val index = codec.dequeueOutputBuffer(info, 10_000)
                    if (index >= 0) {
                        val buffer = codec.getOutputBuffer(index)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val bucket = ((info.presentationTimeUs * 64) / duration).toInt().coerceIn(0, 63)
                        var peak = 0f
                        while (buffer.remaining() >= 2) {
                            val sample = (buffer.get().toInt() and 255) or (buffer.get().toInt() shl 8)
                            peak = maxOf(peak, kotlin.math.abs(sample.toShort().toInt()) / 32768f)
                        }
                        peaks[bucket] = maxOf(peaks[bucket], peak)
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(index, false)
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release() }
            val top = peaks.maxOrNull()?.coerceAtLeast(0.001f) ?: 0.001f
            return VoiceShape(duration / 1000, peaks.map { ((kotlin.math.ln(1f + 32f * it / top) / kotlin.math.ln(33f))).coerceIn(0.08f, 1f) })
        } finally { extractor.release() }
    }

    private fun decodeWav(file: File): VoiceShape {
        RandomAccessFile(file, "r").use { input ->
            fun u16(): Int = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
            fun u32(): Long = (u16().toLong() or (u16().toLong() shl 16))
            fun tag(): String = ByteArray(4).also { input.readFully(it) }.toString(Charsets.US_ASCII)
            if (tag() != "RIFF") error("not a WAV file")
            u32()
            if (tag() != "WAVE") error("not a WAV file")
            var channels = 1
            var rate = 16_000L
            var bits = 16
            var dataAt = 0L
            var dataSize = 0L
            while (input.filePointer + 8 <= input.length()) {
                val chunk = tag()
                val length = u32()
                val start = input.filePointer
                if (chunk == "fmt ") {
                    if (u16() != 1) error("not PCM")
                    channels = u16()
                    rate = u32()
                    u32(); u16()
                    bits = u16()
                } else if (chunk == "data") { dataAt = start; dataSize = length }
                input.seek(start + length + (length % 2))
            }
            if (dataSize <= 0 || bits != 16 || channels <= 0 || rate <= 0) error("unsupported WAV")
            input.seek(dataAt)
            val peaks = FloatArray(64)
            var sample = 0L
            val totalSamples = minOf(dataSize, input.length() - dataAt) / 2
            if (totalSamples <= 0) error("unsupported WAV")
            val buffer = ByteArray(64 * 1024)
            while (sample < totalSamples) {
                val wanted = minOf(buffer.size.toLong(), (totalSamples - sample) * 2).toInt()
                input.readFully(buffer, 0, wanted)
                var index = 0
                while (index < wanted) {
                    val value = ((buffer[index].toInt() and 255) or (buffer[index + 1].toInt() shl 8)).toShort().toInt()
                    val bucket = ((sample * 64) / totalSamples).toInt().coerceIn(0, 63)
                    peaks[bucket] = maxOf(peaks[bucket], kotlin.math.abs(value) / 32768f)
                    sample++
                    index += 2
                }
            }
            val top = peaks.maxOrNull()?.coerceAtLeast(0.001f) ?: 0.001f
            return VoiceShape((totalSamples * 1000 / channels / rate), peaks.map {
                (kotlin.math.ln(1f + 32f * it / top) / kotlin.math.ln(33f)).coerceIn(0.08f, 1f)
            })
        }
    }

    private companion object {
        /** Fetched for any card on screen up to this size: a 16 kHz WAV of about a minute and a half. */
        const val AUTO_LIMIT = 3_000_000L

        /** After a play or seek, a voice message up to this size (about 15 minutes of 16 kHz WAV). */
        const val PLAYED_LIMIT = 30_000_000L

        /** Downloads at a time. */
        const val DOWNLOADS = 2

        /** Requests waiting at most. */
        const val MAX_PENDING = 24
    }
}
