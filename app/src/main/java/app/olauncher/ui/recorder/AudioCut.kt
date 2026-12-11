package app.olauncher.ui.recorder

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteBuffer

/**
 * Cuts the end off a recording (the meeting ended, the recorder went on): the sound is copied as it
 * is up to the point chosen, without being encoded again, and the transcript is shortened with it.
 */
object AudioCut {

    /** How the transcript went: shortened, left as it was (edited by hand), or there was none. */
    enum class Transcript { SHORTENED, KEPT, NONE }

    /** The kinds of file that can be cut: the ones the recorder writes. */
    fun canCut(audio: File): Boolean = muxerFormat(audio) != null

    private fun muxerFormat(audio: File): Int? = when (audio.extension.lowercase()) {
        "ogg", "opus" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG else null
        "m4a", "mp4", "aac", "m4b" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        else -> null
    }

    /**
     * Keeps the sound of [audio] up to [keepMs], its file then dated [endTime] (the clock time it now
     * ends at). Null when it could not be done, the recording untouched.
     */
    fun cut(ctx: Context, audio: File, keepMs: Long, endTime: Long): Transcript? {
        val format = muxerFormat(audio) ?: return null
        val gaps = RecorderStore.gaps(ctx, audio)
        val temp = File(audio.parentFile, "." + audio.name + ".cut")
        temp.delete()
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            extractor.setDataSource(audio.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return null
            val trackFormat = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val m = MediaMuxer(temp.absolutePath, format)
            muxer = m
            val out = m.addTrack(trackFormat)
            m.start()
            val size = if (trackFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) trackFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val buffer = ByteBuffer.allocate(size.coerceAtLeast(256 * 1024))
            val info = MediaCodec.BufferInfo()
            val limitUs = keepMs * 1000
            var written = 0
            while (true) {
                buffer.clear()
                val read = extractor.readSampleData(buffer, 0)
                if (read < 0) break
                val time = extractor.sampleTime
                if (time > limitUs) break
                info.set(0, read, time, if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                m.writeSampleData(out, buffer, info)
                written++
                if (!extractor.advance()) break
            }
            m.stop()
            m.release()
            muxer = null
            if (written == 0 || temp.length() == 0L) {
                temp.delete()
                return null
            }
        } catch (e: Exception) {
            e.printStackTrace()
            runCatching { muxer?.release() }
            temp.delete()
            return null
        } finally {
            extractor.release()
        }

        // The new file in the place of the old one
        RecorderStore.dropGaps(ctx, audio)
        if (!audio.delete() || !temp.renameTo(audio)) {
            temp.delete()
            return null
        }
        audio.setLastModified(endTime)
        val kept = gaps.filter { it[0] < keepMs }
        if (kept.isNotEmpty()) RecorderStore.setGaps(ctx, audio, kept)
        return shortenTranscript(audio, keepMs / 1000.0)
    }

    /** The transcript as it was made is cut where the sound now ends; one edited by hand stays as it is. */
    private fun shortenTranscript(audio: File, end: Double): Transcript {
        val text = RecorderStore.transcript(audio)
        if (!text.isFile) return Transcript.NONE
        return try {
            val body = text.readText()
            val timing = RecorderStore.timing(audio)
            val (segments, words) = TranscriptText.load(timing) ?: return Transcript.KEPT
            val times = body.startsWith("[")
            if (TranscriptText.build(segments, times).text.trimEnd() != body.trimEnd()) return Transcript.KEPT
            val keptSegments = segments.filter { it.start < end }.map { Groq.Segment(it.start, minOf(it.end, end), it.text) }
            val keptWords = words.filter { it.start < end }.map { Groq.Segment(it.start, minOf(it.end, end), it.text) }
            if (keptSegments.isEmpty()) {
                text.writeText("")
                timing.delete()
            } else {
                text.writeText(TranscriptText.build(keptSegments, times).text)
                TranscriptText.save(timing, keptSegments, keptWords)
            }
            Transcript.SHORTENED
        } catch (e: Exception) {
            e.printStackTrace()
            Transcript.KEPT
        }
    }
}
