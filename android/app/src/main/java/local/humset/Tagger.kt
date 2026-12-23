package local.humset

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import uniffi.humset_core.Track

/**
 * Turns a downloaded song into an ordinary .m4a that any player understands, with its title,
 * artist, album and cover inside. The sound itself is moved over untouched.
 */
object Tagger {
    fun isMp4(f: File): Boolean = runCatching {
        RandomAccessFile(f, "r").use { it.seek(4); it.readInt() == FTYP }
    }.getOrDefault(false)

    fun write(from: File, to: File, t: Track, cover: ByteArray?) {
        to.delete()
        repack(from, to)
        addTags(to, tags(t, cover))
    }

    /** YouTube's files come in fragments, which many players can't seek in. Write it as one piece. */
    private fun repack(from: File, to: File) {
        val ex = MediaExtractor()
        var mux: MediaMuxer? = null
        try {
            ex.setDataSource(from.path)
            val n = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: throw IOException("No sound in the file.")
            ex.selectTrack(n)
            val format = ex.getTrackFormat(n)
            val m = MediaMuxer(to.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            mux = m
            val out = m.addTrack(format)
            m.start()
            val buffer = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = ex.readSampleData(buffer, 0)
                if (size < 0) break
                info.set(0, size, ex.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                m.writeSampleData(out, buffer, info)
                ex.advance()
            }
            m.stop()
        } finally {
            runCatching { mux?.release() }
            ex.release()
        }
    }

    /**
     * The tags go into the file's index. Making that longer would shift the sound and break every
     * position in it, so the old index is marked as free space and a new one goes at the end.
     */
    private fun addTags(f: File, udta: ByteArray) = RandomAccessFile(f, "rw").use { r ->
        var at = 0L
        while (at + 8 <= r.length()) {
            r.seek(at)
            var size = r.readInt().toLong() and 0xFFFFFFFFL
            val type = r.readInt()
            if (size == 1L) size = r.readLong() else if (size == 0L) size = r.length() - at
            if (size < 8) throw IOException("The file couldn't be read.")
            if (type == MOOV) {
                val body = ByteArray((size - 8).toInt())
                r.seek(at + 8)
                r.readFully(body)
                if (at + size == r.length()) r.setLength(at) else { r.seek(at + 4); r.writeInt(FREE) }
                r.seek(r.length())
                r.writeInt(8 + body.size + udta.size)
                r.writeInt(MOOV)
                r.write(body)
                r.write(udta)
                return@use
            }
            at += size
        }
        throw IOException("The file has no index.")
    }

    private fun tags(t: Track, cover: ByteArray?): ByteArray {
        val list = ByteArrayOutputStream()
        fun text(name: ByteArray, s: String) { if (s.isNotBlank()) list.write(box(name, box("data".toByteArray(), int(1) + int(0) + s.toByteArray()))) }
        text(byteArrayOf(0xA9.toByte()) + "nam".toByteArray(), t.title)
        text(byteArrayOf(0xA9.toByte()) + "ART".toByteArray(), t.artistLine)
        t.album?.let { text(byteArrayOf(0xA9.toByte()) + "alb".toByteArray(), it.name) }
        if (cover != null && cover.size > 4) {
            val kind = when {
                cover[0] == 0xFF.toByte() && cover[1] == 0xD8.toByte() -> 13
                cover[0] == 0x89.toByte() && cover[1] == 'P'.code.toByte() -> 14
                else -> 0
            }
            if (kind != 0) list.write(box("covr".toByteArray(), box("data".toByteArray(), int(kind) + int(0) + cover)))
        }
        val handler = box("hdlr".toByteArray(), int(0) + int(0) + "mdir".toByteArray() + "appl".toByteArray() + int(0) + int(0) + byteArrayOf(0))
        return box("udta".toByteArray(), box("meta".toByteArray(), int(0) + handler + box("ilst".toByteArray(), list.toByteArray())))
    }

    private fun box(name: ByteArray, body: ByteArray) = int(8 + body.size) + name + body
    private fun int(v: Int): ByteArray = ByteBuffer.allocate(4).putInt(v).array()

    private const val FTYP = 0x66747970
    private const val MOOV = 0x6D6F6F76
    private const val FREE = 0x66726565
}
