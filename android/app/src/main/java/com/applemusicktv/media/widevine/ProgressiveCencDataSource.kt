package com.applemusicktv.media.widevine

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Progressive, fragment-by-fragment CENC decryption session feeding Media3 [HlsMediaSource].
 *
 * Parses Apple's HLS media playlist (`#EXT-X-MAP` + `#EXTINF` + optional `#EXT-X-BYTERANGE`),
 * rewrites it into a clean virtual playlist (`amcenc://playlist`, `amcenc://init`, `amcenc://seg/<k>`)
 * with `#EXT-X-KEY` and `#EXT-X-BYTERANGE` stripped so Media3 treats every segment as an independent
 * clear fMP4 chunk starting at offset 0 (preserving instant seeking from 0:00 and eliminating any
 * byte-range mismatch after `senc`/`saiz`/`saio` removal).
 *
 * As ExoPlayer streams segments `0..N-1`, each chunk is fetched via the shared [httpClient] pool,
 * decrypted through [CencDecryptor.processInit] / [CencDecryptor.decryptSegmentWithMeta], cached in
 * RAM for zero-latency re-seeks, and once all segments are decrypted, assembled into a seekable
 * `clear_<id>.mp4` file (with synthesized `sidx`) in the cache directory in the background.
 */
@UnstableApi
class HlsCencSession(
    val songId: String,
    val parsed: ParsedPlaylist,
    private val decryptor: CencDecryptor,
    private val httpClient: OkHttpClient,
    private val bearer: String,
    private val mut: String,
    private val cacheFile: File,
    private val onCacheWritten: (File) -> Unit = {},
) {
    data class ByteRange(val offset: Long, val length: Long)

    data class SegmentSpec(
        val url: String,
        val range: ByteRange?,
        val durationSec: Double,
    )

    data class ParsedPlaylist(
        val init: SegmentSpec,
        val segments: List<SegmentSpec>,
        val virtualPlaylistBytes: ByteArray,
    ) {
        /** Real average bitrate (kbps) computed from total byte-range size and playlist duration. */
        val estimatedAvgBitrateKbps: Int
            get() {
                if (segments.isEmpty()) return 0
                var totalBytes = 0L
                var totalSec = 0.0
                for (seg in segments) {
                    val r = seg.range ?: return 0
                    totalBytes += r.length
                    totalSec += seg.durationSec
                }
                if (totalBytes <= 0L || totalSec <= 1.0) return 0
                return ((totalBytes * 8.0) / totalSec / 1000.0).toInt()
            }
    }

    @Volatile private var clearInitBytes: ByteArray? = null
    @Volatile private var timescale: Int = 44_100
    private val decryptedSegs = arrayOfNulls<CencDecryptor.DecryptedSegment>(parsed.segments.size)
    private val segLocks = Array(parsed.segments.size) { Any() }
    private val initLock = Any()
    private val completedCount = AtomicInteger(0)
    private val cachePersistStarted = AtomicBoolean(false)

    /** Pre-seed clear init (called after parallel warm-up in PlayerViewModel). */
    fun seedInit(rawInitBytes: ByteArray) {
        synchronized(initLock) {
            if (clearInitBytes != null) return
            timescale = decryptor.readTimescale(rawInitBytes)
            clearInitBytes = decryptor.processInit(rawInitBytes)
        }
    }

    /** Pre-seed decrypted segment [index] (typically segment 0 from parallel warm-up). */
    fun seedSegment(index: Int, rawSegmentBytes: ByteArray) {
        if (index !in decryptedSegs.indices) return
        synchronized(segLocks[index]) {
            if (decryptedSegs[index] != null) return
            decryptedSegs[index] = decryptor.decryptSegmentWithMeta(rawSegmentBytes)
            if (completedCount.incrementAndGet() == parsed.segments.size) {
                persistCacheAsync()
            }
        }
    }

    fun getClearInit(): ByteArray {
        clearInitBytes?.let { return it }
        synchronized(initLock) {
            clearInitBytes?.let { return it }
            val raw = fetchSpec(parsed.init)
            timescale = decryptor.readTimescale(raw)
            return decryptor.processInit(raw).also { clearInitBytes = it }
        }
    }

    fun getClearSegment(index: Int): ByteArray {
        if (index !in decryptedSegs.indices) throw IOException("Segment index out of range: $index")
        decryptedSegs[index]?.let { return it.bytes }
        synchronized(segLocks[index]) {
            decryptedSegs[index]?.let { return it.bytes }
            // Ensure init ran first so ivSize is learned from tenc before decrypting.
            if (clearInitBytes == null) getClearInit()
            val raw = fetchSpec(parsed.segments[index])
            val dec = decryptor.decryptSegmentWithMeta(raw)
            decryptedSegs[index] = dec
            if (completedCount.incrementAndGet() == parsed.segments.size) {
                persistCacheAsync()
            }
            return dec.bytes
        }
    }

    fun fetchSpec(spec: SegmentSpec): ByteArray {
        val reqBuilder = Request.Builder()
            .url(spec.url)
            .addHeader("Authorization", "Bearer $bearer")
            .addHeader("Cookie", "media-user-token=$mut")
        spec.range?.let { r ->
            val endInclusive = r.offset + r.length - 1L
            reqBuilder.addHeader("Range", "bytes=${r.offset}-$endInclusive")
        }
        val resp = httpClient.newCall(reqBuilder.build()).execute()
        resp.use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} fetching CENC chunk")
            return r.body?.bytes() ?: throw IOException("Empty CENC chunk body")
        }
    }

    private fun persistCacheAsync() {
        if (cacheFile.exists() && cacheFile.length() > 0) return
        if (!cachePersistStarted.compareAndSet(false, true)) return
        val initBytes = clearInitBytes ?: return
        val segsSnapshot = decryptedSegs.map { it ?: return }
        val ts = timescale
        Thread({
            runCatching {
                val allSizes = ArrayList<Int>(segsSnapshot.size)
                val allDurs = ArrayList<Long>(segsSnapshot.size)
                var totalFragBytes = 0
                for (s in segsSnapshot) {
                    totalFragBytes += s.bytes.size
                    for (sz in s.fragSizes) allSizes.add(sz)
                    for (d in s.fragDurations) allDurs.add(d)
                }
                val sidx = decryptor.buildSidx(ts, allDurs, allSizes)
                val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
                tmp.outputStream().buffered().use { out ->
                    out.write(initBytes)
                    out.write(sidx)
                    for (s in segsSnapshot) out.write(s.bytes)
                }
                if (tmp.renameTo(cacheFile)) {
                    Log.i("AMCENC", "progressive cache saved song=$songId bytes=${cacheFile.length()}")
                    onCacheWritten(cacheFile)
                } else {
                    tmp.delete()
                }
            }.onFailure { e ->
                Log.w("AMCENC", "progressive cache save skipped for $songId: ${e.message}")
            }
        }, "am-cenc-cache").start()
    }

    companion object {
        const val PLAYLIST_URI = "amcenc://playlist"

        /** Parse Apple's HLS media playlist into init + segment specs + clear virtual playlist. */
        fun parsePlaylist(hlsText: String, playlistUrl: String): ParsedPlaylist? {
            if (hlsText.isBlank()) return null
            val base = playlistUrl.substring(0, playlistUrl.lastIndexOf('/') + 1)
            fun abs(u: String) = if (u.startsWith("http://") || u.startsWith("https://")) u else base + u

            var targetDuration = 6
            var initSpec: SegmentSpec? = null
            var lastEndOffset = 0L
            var pendingDuration = 6.0
            var pendingRange: ByteRange? = null
            val segments = ArrayList<SegmentSpec>()

            val mapUriRegex = Regex("""URI="([^"]+)"""")
            val mapRangeRegex = Regex("""BYTERANGE="([^"]+)"""")

            fun parseByteRange(raw: String): ByteRange? {
                val parts = raw.trim().split("@")
                val len = parts.getOrNull(0)?.toLongOrNull() ?: return null
                if (len <= 0L) return null
                val off = parts.getOrNull(1)?.toLongOrNull() ?: lastEndOffset
                lastEndOffset = off + len
                return ByteRange(off, len)
            }

            for (rawLine in hlsText.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                when {
                    line.startsWith("#EXT-X-TARGETDURATION:") -> {
                        targetDuration = line.substringAfter(":").trim().toIntOrNull()?.coerceAtLeast(1) ?: 6
                    }
                    line.startsWith("#EXT-X-MAP:") -> {
                        val u = mapUriRegex.find(line)?.groupValues?.get(1) ?: continue
                        val rangeStr = mapRangeRegex.find(line)?.groupValues?.get(1)
                        val br = rangeStr?.let(::parseByteRange)
                        initSpec = SegmentSpec(abs(u), br, 0.0)
                    }
                    line.startsWith("#EXTINF:") -> {
                        pendingDuration = line.substringAfter(":").substringBefore(",").trim().toDoubleOrNull() ?: 6.0
                    }
                    line.startsWith("#EXT-X-BYTERANGE:") -> {
                        pendingRange = parseByteRange(line.substringAfter(":"))
                    }
                    line.startsWith("#") -> { /* ignore EXT-X-KEY and other tags */ }
                    else -> {
                        segments.add(SegmentSpec(abs(line), pendingRange, pendingDuration))
                        pendingRange = null
                    }
                }
            }

            val init = initSpec ?: return null
            if (segments.isEmpty()) return null

            val virtualPlaylist = buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-VERSION:7")
                appendLine("#EXT-X-TARGETDURATION:$targetDuration")
                appendLine("#EXT-X-MEDIA-SEQUENCE:0")
                appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
                appendLine("#EXT-X-INDEPENDENT-SEGMENTS")
                appendLine("#EXT-X-MAP:URI=\"amcenc://init\"")
                segments.forEachIndexed { idx, seg ->
                    appendLine("#EXTINF:${"%.5f".format(java.util.Locale.US, seg.durationSec)},")
                    appendLine("amcenc://seg/$idx")
                }
                appendLine("#EXT-X-ENDLIST")
            }

            return ParsedPlaylist(
                init = init,
                segments = segments,
                virtualPlaylistBytes = virtualPlaylist.toByteArray(Charsets.UTF_8),
            )
        }
    }
}

/**
 * Custom Media3 [BaseDataSource] serving the clear virtual HLS playlist, clear init segment,
 * and progressively decrypted fMP4 fragments from an [HlsCencSession].
 */
@UnstableApi
class ProgressiveCencDataSource(
    private val session: HlsCencSession,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(private val session: HlsCencSession) : DataSource.Factory {
        override fun createDataSource(): DataSource = ProgressiveCencDataSource(session)
    }

    private var currentUri: Uri? = null
    private var data: ByteArray? = null
    private var readPosition: Int = 0
    private var bytesRemaining: Int = 0
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        val bytes = when (uri.host) {
            "playlist" -> session.parsed.virtualPlaylistBytes
            "init" -> session.getClearInit()
            "seg" -> {
                val idx = uri.lastPathSegment?.toIntOrNull()
                    ?: throw IOException("Invalid CENC segment URI: $uri")
                session.getClearSegment(idx)
            }
            else -> throw IOException("Unsupported amcenc URI: $uri")
        }

        val startPos = dataSpec.position.toInt()
        if (startPos < 0 || startPos > bytes.size) {
            throw IOException("Invalid position $startPos for CENC payload size ${bytes.size}")
        }
        val available = bytes.size - startPos
        val requested = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(available.toLong(), dataSpec.length).toInt()
        } else available

        data = bytes
        readPosition = startPos
        bytesRemaining = requested
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0) return C.RESULT_END_OF_INPUT
        val src = data ?: return C.RESULT_END_OF_INPUT
        val toRead = minOf(length, bytesRemaining)
        System.arraycopy(src, readPosition, buffer, offset, toRead)
        readPosition += toRead
        bytesRemaining -= toRead
        bytesTransferred(toRead)
        return toRead
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        data = null
        currentUri = null
        readPosition = 0
        bytesRemaining = 0
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}
