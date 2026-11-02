package com.mediaguardian.core.storage.compress

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.mediaguardian.core.common.compress.EncoderCandidate
import com.mediaguardian.core.common.compress.VideoBudget
import com.mediaguardian.core.common.compress.VideoEncoderChoice
import com.mediaguardian.core.common.compress.VideoFrameGate
import com.mediaguardian.core.common.compress.VideoFrameSize
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What one finished pipeline run wrote, before the caller decides whether it was worth keeping. */
data class TranscodeOutcome(
    val outputBytes: Long,
    val frames: Int,
    val droppedFrames: Int,
    val outputWidthPx: Int,
    val outputHeightPx: Int,
    val bitrateBps: Int,
    val fps: Int,
    val hasAudio: Boolean,
)

/**
 * MediaExtractor → decoding MediaCodec → encoding MediaCodec → MediaMuxer, in byte buffers.
 *
 * Three choices are worth stating because they explain the shape of this file:
 *
 *  - **No GL.** Scaling through a surface would need an EGL context, an external texture and a shader
 *    merely to shrink frames. Here the decoded [Image] planes are resampled into the encoder's input
 *    buffer instead: slower per frame, but none of the surface plumbing that behaves differently on
 *    each vendor's codecs.
 *  - **Audio is copied, never re-encoded.** Compressed samples go straight from the extractor to the
 *    muxer, so the soundtrack loses nothing and no second codec pair is opened.
 *  - **H.264 out, whatever came in.** HEVC would save another ~30%, but a file that will not play on
 *    a TV or survive sending is not a win, and the input codec is already handled by the decoder.
 *
 * Orientation rides along as `KEY_ROTATION` metadata while the frames stay in the orientation the
 * source stored them in, which is what every player expects.
 */
internal class VideoTranscodePipeline(
    private val source: File,
    private val target: File,
    private val request: VideoCompressRequest,
    private val probe: VideoProbe,
    private val onProgress: (Float) -> Unit,
) {

    private val bufferInfo = MediaCodec.BufferInfo()
    private var muxer: MediaMuxer? = null
    private var videoMuxTrack = -1
    private var audioMuxTrack = -1
    private var audioFormat: MediaFormat? = null
    private var encoderDone = false
    private var lastVideoPtsUs = 0L

    suspend fun run(): TranscodeOutcome {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var audio: AudioCopier? = null
        var outcome: TranscodeOutcome? = null
        try {
            extractor.setDataSource(source.absolutePath)
            val videoTrack = extractor.trackIndexStartingWith(VIDEO_MIME_PREFIX)
                ?: throw TranscodeUnavailable("这个文件里没有视频轨。")
            val videoFormat = extractor.getTrackFormat(videoTrack)
            val inputMime = videoFormat.getString(MediaFormat.KEY_MIME)
                ?: throw TranscodeUnavailable("视频轨没有声明它是什么编码。")

            val sourceFps = frameRateOf(videoFormat)
            val fps = VideoBudget.effectiveFps(sourceFps, request.maxFps)
            val rotation = videoFormat.intOr(MediaFormat.KEY_ROTATION, 0)
            val size = outputSizeOf(videoFormat, request.targetLongEdgePx)
            val bitrate = targetBitrate(videoFormat, size, fps)
            val (encoderInfo, colorFormat) = chooseEncoder(size, bitrate)

            decoder = MediaCodec.createDecoderByType(inputMime).apply {
                configure(videoFormat, null, null, 0)
                start()
            }
            encoder = MediaCodec.createByCodecName(encoderInfo.name).apply {
                configure(
                    MediaFormat.createVideoFormat(OUTPUT_MIME, size.widthPx, size.heightPx).apply {
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SECONDS)
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                        if (rotation != 0) setInteger(MediaFormat.KEY_ROTATION, rotation)
                    },
                    null,
                    null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE,
                )
                start()
            }
            audio = extractor.audioTrackIndexOrNull()?.let { track ->
                AudioCopier(source.absolutePath, track, MAX_AUDIO_SAMPLE_BYTES).also { audioFormat = it.format }
            }

            val gate = VideoFrameGate(sourceFps, fps)
            val frames = pump(decoder!!, encoder!!, extractor, videoTrack, FrameWriter(size, colorFormat), audio, gate)
            outcome = TranscodeOutcome(
                outputBytes = target.length(),
                frames = frames,
                droppedFrames = gate.dropped,
                outputWidthPx = size.widthPx,
                outputHeightPx = size.heightPx,
                bitrateBps = bitrate,
                fps = fps,
                hasAudio = audioMuxTrack >= 0,
            )
        } finally {
            runCatching { audio?.close() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { extractor.release() }
            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null
            // A half-written mp4 has no usable moov atom, so an aborted run must leave nothing behind.
            if (outcome == null) target.delete()
        }
        return checkNotNull(outcome)
    }

    /**
     * One loop, four moves: hand the decoder a sample, turn the decoded frame into encoder input, hand
     * the muxer whatever the encoder produced, then release audio samples whose timestamp has been
     * passed. Every move is a timed dequeue, so no stage can starve the others, and each turn checks
     * for cancellation so a stopped batch does not have to finish the clip first.
     */
    private suspend fun pump(
        decoder: MediaCodec,
        encoder: MediaCodec,
        extractor: MediaExtractor,
        videoTrack: Int,
        writer: FrameWriter,
        audio: AudioCopier?,
        gate: VideoFrameGate,
    ): Int {
        extractor.selectTrack(videoTrack)
        var decoderFormat = extractor.getTrackFormat(videoTrack)
        var fedSourceEos = false
        var frames = 0
        var lastProgressAtMillis = 0L

        while (!encoderDone) {
            currentCoroutineContext().ensureActive()

            if (!fedSourceEos) {
                val index = decoder.dequeueInputBuffer(TIMEOUT_MICROS)
                if (index >= 0) {
                    val input = decoder.getInputBuffer(index)
                        ?: throw TranscodeUnavailable("解码器没有给出输入缓冲区。")
                    val sampleSize = extractor.readSampleData(input, 0)
                    if (sampleSize < 0) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fedSourceEos = true
                    } else {
                        decoder.queueInputBuffer(index, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }

            val decodedIndex = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_MICROS)
            when {
                decodedIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> decoderFormat = decoder.outputFormat
                decodedIndex >= 0 -> {
                    // bufferInfo is shared by every stage, so this frame's timestamp is taken now: the
                    // encoder drain below overwrites it, and a frame queued with the wrong timestamp
                    // plays as a stutter that no filter can undo.
                    val presentationTimeUs = bufferInfo.presentationTimeUs
                    val endOfStream = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (!endOfStream && bufferInfo.size > 0) {
                        // A frame-rate cap throws frames away here, and the ones that survive are
                        // retimed onto the target timeline, so the clip keeps its length and its
                        // pictures stay evenly spaced.
                        if (gate.accepts(presentationTimeUs)) {
                            val outputPts = if (gate.retimes) gate.outputTimestampUs() else presentationTimeUs
                            pushFrame(decoder, decodedIndex, decoderFormat, encoder, writer, outputPts)
                            frames++
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastProgressAtMillis > PROGRESS_MIN_INTERVAL_MILLIS) {
                            lastProgressAtMillis = now
                            onProgress(progressOf(presentationTimeUs))
                        }
                    }
                    decoder.releaseOutputBuffer(decodedIndex, false)
                    if (endOfStream) queueEncoderEndOfStream(encoder)
                }
            }

            drainEncoder(encoder)
            audio?.pumpUpTo(lastVideoPtsUs, muxer, audioMuxTrack)
        }
        audio?.drainRemaining(muxer, audioMuxTrack)
        onProgress(1f)
        return frames
    }

    private fun pushFrame(
        decoder: MediaCodec,
        decoderIndex: Int,
        decoderFormat: MediaFormat,
        encoder: MediaCodec,
        writer: FrameWriter,
        presentationTimeUs: Long,
    ) {
        val image = decoder.getOutputImage(decoderIndex)
            ?: throw TranscodeUnavailable("这台设备的解码器不输出平面图像，无法重采样。")
        val sourceWidth = decoderFormat.intOr(MediaFormat.KEY_WIDTH, image.width)
        val sourceHeight = decoderFormat.intOr(MediaFormat.KEY_HEIGHT, image.height)
        val index = awaitEncoderInput(encoder)
        val input = encoder.getInputBuffer(index)
            ?: throw TranscodeUnavailable("编码器没有给出输入缓冲区。")
        input.clear()
        val written = writer.convert(image, sourceWidth, sourceHeight, input)
        encoder.queueInputBuffer(index, 0, written, presentationTimeUs, 0)
    }

    /** The encoder frees input slots only as it works, so waiting for one means draining the other end. */
    private fun awaitEncoderInput(encoder: MediaCodec): Int {
        repeat(INPUT_SLOT_ATTEMPTS) { attempt ->
            val index = encoder.dequeueInputBuffer(if (attempt == 0) TIMEOUT_MICROS else 0L)
            if (index >= 0) return index
            drainEncoder(encoder)
        }
        throw TranscodeUnavailable("编码器长时间没有腾出输入缓冲区，已中止本次转码。")
    }

    private fun queueEncoderEndOfStream(encoder: MediaCodec) {
        val index = awaitEncoderInput(encoder)
        encoder.queueInputBuffer(index, 0, 0, lastVideoPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
    }

    private fun drainEncoder(encoder: MediaCodec) {
        while (true) {
            val index = encoder.dequeueOutputBuffer(bufferInfo, 0L)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                startMuxer(encoder.outputFormat)
                continue
            }
            if (index < 0) return
            try {
                if (bufferInfo.size > 0) {
                    val started = muxer
                        ?: throw TranscodeUnavailable("编码器给了画面数据却没先报格式，这台设备的顺序不符合预期。")
                    encoder.getOutputBuffer(index)?.let { started.writeSampleData(videoMuxTrack, it, bufferInfo) }
                    lastVideoPtsUs = maxOf(lastVideoPtsUs, bufferInfo.presentationTimeUs)
                }
            } finally {
                encoder.releaseOutputBuffer(index, false)
            }
            if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                encoderDone = true
                return
            }
        }
    }

    /** The muxer cannot start until the encoder reveals its output format; the audio track joins in the same call. */
    private fun startMuxer(encoderOutputFormat: MediaFormat) {
        if (muxer != null) return
        val started = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        videoMuxTrack = started.addTrack(encoderOutputFormat)
        audioFormat?.let { audioMuxTrack = started.addTrack(it) }
        started.start()
        muxer = started
    }

    private fun outputSizeOf(videoFormat: MediaFormat, targetLongEdgePx: Int): VideoFrameSize {
        val width = videoFormat.intOr(MediaFormat.KEY_WIDTH, probe.widthPx)
        val height = videoFormat.intOr(MediaFormat.KEY_HEIGHT, probe.heightPx)
        if (width <= 0 || height <= 0) throw TranscodeUnavailable("读不到视频分辨率，无法确定目标尺寸。")
        return VideoBudget.scaledDimensions(width, height, targetLongEdgePx)
    }

    private fun targetBitrate(videoFormat: MediaFormat, size: VideoFrameSize, fps: Int): Int {
        val declared = videoFormat.longOr(MediaFormat.KEY_BIT_RATE, 0L)
        val sourceBitrate = if (declared > 0L) declared else probe.sourceVideoBitrateBps
        return VideoBudget.targetBitrateBps(size, fps, request.bitsPerPixel, sourceBitrate).toInt()
    }

    private fun progressOf(presentationTimeUs: Long): Float =
        if (probe.durationMillis <= 0L) 0f
        else (presentationTimeUs / 1_000f / probe.durationMillis.toFloat()).coerceIn(0f, 1f)

    /**
     * Picks the encoder to work with: hardware first, and only among the ones that say they can do
     * this size and rate. A software encoder would still produce the same file, just far slower.
     */
    private fun chooseEncoder(size: VideoFrameSize, bitrateBps: Int): Pair<MediaCodecInfo, Int> {
        val offered = mutableListOf<Offered>()
        for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            if (!info.isEncoder) continue
            val capabilities = runCatching { info.getCapabilitiesForType(OUTPUT_MIME) }.getOrNull() ?: continue
            val color = PREFERRED_COLOR_FORMATS.firstOrNull { want -> capabilities.colorFormats.any { it == want } }
                ?: continue
            offered += Offered(info, color, supportsTarget(capabilities, size, bitrateBps))
        }
        val chosen = VideoEncoderChoice.pick(
            offered.map { EncoderCandidate(it.info.name, isHardware(it.info), it.fits) },
        ) ?: throw TranscodeUnavailable("这台设备上没有可用的 H.264 编码器，无法转码。")
        val match = offered.first { it.info.name == chosen.name }
        return match.info to match.colorFormat
    }

    private fun supportsTarget(
        capabilities: MediaCodecInfo.CodecCapabilities,
        size: VideoFrameSize,
        bitrateBps: Int,
    ): Boolean {
        val video = runCatching { capabilities.videoCapabilities }.getOrNull() ?: return true
        val sizeFits = runCatching { video.isSizeSupported(size.widthPx, size.heightPx) }.getOrDefault(true)
        val range = runCatching { video.bitrateRange }.getOrNull()
        val bitrateFits = range == null || bitrateBps in range
        return sizeFits && bitrateFits
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isHardwareAccelerated
        else !SOFTWARE_ENCODER_PREFIXES.any { info.name.startsWith(it) }

    private class Offered(
        val info: MediaCodecInfo,
        val colorFormat: Int,
        val fits: Boolean,
    )

    private fun frameRateOf(format: MediaFormat): Int =
        if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
            format.getInteger(MediaFormat.KEY_FRAME_RATE).coerceIn(1, MAX_FPS)
        } else {
            DEFAULT_FPS
        }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int = if (containsKey(key)) getInteger(key) else fallback

    private fun MediaFormat.longOr(key: String, fallback: Long): Long = if (containsKey(key)) getLong(key) else fallback

    private fun MediaExtractor.trackIndexStartingWith(prefix: String): Int? =
        (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true }

    private fun MediaExtractor.audioTrackIndexOrNull(): Int? = trackIndexStartingWith(AUDIO_MIME_PREFIX)

    /**
     * Decoded planes → one encoder input buffer, returning the number of bytes written.
     *
     * The decoder hands over whatever layout it likes — `Image` exposes a row stride and, for the
     * chroma planes, a pixel stride that says whether U and V interleave — and the encoder was
     * configured with one of the two planar layouts it declares. The general path reads each plane
     * with those strides, which makes NV12 and I420 sources both correct; the bulk path only applies
     * when the size is unchanged and both ends are NV12, which is the ordinary "keep 1080p, drop the
     * bitrate" case.
     */
    private class FrameWriter(private val output: VideoFrameSize, private val colorFormat: Int) {

        private val destinationIsSemiPlanar = colorFormat == SEMI_PLANAR_COLOR_FORMAT
        private var rowScratch = ByteArray(0)

        fun convert(image: Image, sourceWidth: Int, sourceHeight: Int, destination: ByteBuffer): Int {
            val planes = image.planes
            if (planes.size < 3) throw TranscodeUnavailable("解码帧的平面数不是 3，无法转换颜色布局。")
            val luma = planes[0].buffer
            val u = planes[1].buffer
            val v = planes[2].buffer
            val lumaStride = planes[0].rowStride
            val chromaStride = planes[1].rowStride
            val chromaPixelStride = planes[1].pixelStride
            val byteSize = output.widthPx * output.heightPx * 3 / 2
            if (byteSize > destination.capacity()) {
                throw TranscodeUnavailable("编码器输入缓冲区比一帧还小（需要 $byteSize 字节）。")
            }
            val unchanged = sourceWidth == output.widthPx && sourceHeight == output.heightPx
            val bothSemiPlanar = destinationIsSemiPlanar && chromaPixelStride == 2

            if (unchanged && bothSemiPlanar) {
                copyRows(luma, u, lumaStride, chromaStride, output.heightPx, sourceWidth, destination)
            } else {
                sample(
                    luma = luma,
                    u = u,
                    v = v,
                    lumaStride = lumaStride,
                    chromaStride = chromaStride,
                    chromaPixelStride = chromaPixelStride,
                    sourceWidth = sourceWidth,
                    sourceHeight = sourceHeight,
                    destination = destination,
                )
            }
            return byteSize
        }

        private fun copyRows(
            luma: ByteBuffer,
            chroma: ByteBuffer,
            lumaStride: Int,
            chromaStride: Int,
            rows: Int,
            rowWidth: Int,
            destination: ByteBuffer,
        ) {
            val scratch = scratch(rowWidth)
            for (row in 0 until rows) {
                luma.position(row * lumaStride)
                luma.get(scratch, 0, rowWidth)
                destination.put(scratch, 0, rowWidth)
            }
            // An NV12 chroma row already holds U and V interleaved, so one source row is one output row.
            for (row in 0 until rows / 2) {
                chroma.position(row * chromaStride)
                chroma.get(scratch, 0, rowWidth)
                destination.put(scratch, 0, rowWidth)
            }
            destination.position(0)
        }

        private fun sample(
            luma: ByteBuffer,
            u: ByteBuffer,
            v: ByteBuffer,
            lumaStride: Int,
            chromaStride: Int,
            chromaPixelStride: Int,
            sourceWidth: Int,
            sourceHeight: Int,
            destination: ByteBuffer,
        ) {
            for (row in 0 until output.heightPx) {
                val sourceRow = row * sourceHeight / output.heightPx
                for (column in 0 until output.widthPx) {
                    destination.put(luma.get(sourceRow * lumaStride + column * sourceWidth / output.widthPx))
                }
            }
            val chromaWidth = output.widthPx / 2
            val chromaHeight = output.heightPx / 2
            if (destinationIsSemiPlanar) {
                for (chromaRow in 0 until chromaHeight) {
                    val sourceRow = chromaRow * sourceHeight / output.heightPx
                    for (column in 0 until chromaWidth) {
                        val sourceColumn = column * sourceWidth / output.widthPx
                        destination.put(u.get(sourceRow * chromaStride + sourceColumn * chromaPixelStride))
                        destination.put(v.get(sourceRow * chromaStride + sourceColumn * chromaPixelStride))
                    }
                }
            } else {
                val area = chromaWidth * chromaHeight
                val uScratch = ByteArray(area)
                val vScratch = ByteArray(area)
                for (chromaRow in 0 until chromaHeight) {
                    val sourceRow = chromaRow * sourceHeight / output.heightPx
                    for (column in 0 until chromaWidth) {
                        val sourceColumn = column * sourceWidth / output.widthPx
                        val offset = sourceRow * chromaStride + sourceColumn * chromaPixelStride
                        uScratch[chromaRow * chromaWidth + column] = u.get(offset)
                        vScratch[chromaRow * chromaWidth + column] = v.get(offset)
                    }
                }
                destination.put(uScratch, 0, area)
                destination.put(vScratch, 0, area)
            }
            destination.position(0)
        }

        private fun scratch(size: Int): ByteArray {
            if (rowScratch.size < size) rowScratch = ByteArray(size)
            return rowScratch
        }
    }

    /** Reads one audio track with its own extractor, so the video loop never juggles two sample streams. */
    private class AudioCopier(path: String, track: Int, sampleCapacityBytes: Int) {

        val format: MediaFormat
        private val extractor = MediaExtractor()
        private val buffer = ByteBuffer.allocate(sampleCapacityBytes)
        private val info = MediaCodec.BufferInfo()
        private var hasSample = false
        private var exhausted = false

        init {
            extractor.setDataSource(path)
            extractor.selectTrack(track)
            format = extractor.getTrackFormat(track)
        }

        /** Samples whose timestamp has been passed by are safe to write; a later one waits. */
        fun pumpUpTo(presentationTimeUs: Long, muxer: MediaMuxer?, trackIndex: Int) {
            if (muxer == null || trackIndex < 0) return
            load()
            while (hasSample && info.presentationTimeUs <= presentationTimeUs) {
                muxer.writeSampleData(trackIndex, buffer, info)
                load()
            }
        }

        fun drainRemaining(muxer: MediaMuxer?, trackIndex: Int) {
            if (muxer == null || trackIndex < 0) return
            load()
            while (hasSample) {
                muxer.writeSampleData(trackIndex, buffer, info)
                load()
            }
        }

        fun close() = extractor.release()

        private fun load() {
            if (exhausted || hasSample) return
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) {
                exhausted = true
                return
            }
            info.set(0, size, extractor.sampleTime, extractor.sampleFlags)
            hasSample = true
            extractor.advance()
        }
    }

    private companion object {
        const val OUTPUT_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        const val VIDEO_MIME_PREFIX = "video/"
        const val AUDIO_MIME_PREFIX = "audio/"

        /** 10 ms: long enough not to spin, short enough that a cancel or a decline stays prompt. */
        const val TIMEOUT_MICROS = 10_000L
        const val INPUT_SLOT_ATTEMPTS = 64
        const val PROGRESS_MIN_INTERVAL_MILLIS = 250L
        const val I_FRAME_INTERVAL_SECONDS = 2
        const val MAX_FPS = 120
        const val DEFAULT_FPS = 30
        const val MAX_AUDIO_SAMPLE_BYTES = 1 shl 20

        /** The encoders that run on the CPU; on API 28 and older the codec list does not say so. */
        val SOFTWARE_ENCODER_PREFIXES = listOf("OMX.google.", "c2.android.", "OMX.ffmpeg.")

        // Deprecated in favour of the "packed" spellings, but those describe the same byte layout
        // and the hardware encoders we run against still only advertise these two constants.
        @Suppress("DEPRECATION")
        val PREFERRED_COLOR_FORMATS = listOf(
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
        )

        /** NV12: the semi-planar entry of [PREFERRED_COLOR_FORMATS], first choice for every encoder. */
        val SEMI_PLANAR_COLOR_FORMAT = PREFERRED_COLOR_FORMATS.first()
    }
}
