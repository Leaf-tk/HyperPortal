// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * Builds standard Motion Photo JPEGs compatible with both Android/Google
 * Motion Photo v1 (`GCamera:MotionPhoto` + `Container:Directory`) and legacy
 * MicroVideo (`GCamera:MicroVideo` + `GCamera:MicroVideoOffset`), as consumed by
 * HyperOS/MIUI Gallery and other Google-compatible galleries.
 *
 * <p>File layout:
 * ```
 * FF D8 ... [existing non-XMP APP0/EXIF APP1] ... [new/merged XMP APP1] ... SOS ... FF D9
 * <mp4Bytes — starts immediately after JPEG EOI, MicroVideoOffset == mp4Bytes.size>
 * ```
 *
 * <p>Core {@link #mux(byte[], byte[], long)} and {@link #isMp4(byte[], int)} are
 * pure JVM byte/array operations (unit-testable without Android stubs).
 */
object MotionPhotoMuxer {
    const val JPEG_MIME = "image/jpeg"
    const val JPEG_QUALITY = 95

    private val JPEG_SOI = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val XMP_HEADER =
        "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(StandardCharsets.UTF_8)

    private val NS_GCAMERA = "http://ns.google.com/photos/1.0/camera/"
    private val NS_CONTAINER = "http://ns.google.com/photos/1.0/container/"
    private val NS_ITEM = "http://ns.google.com/photos/1.0/container/item/"

    private val HEIF_AVIF_BRANDS = setOf(
        "heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif", "avis",
    )

    private val GCAMERA_ATTR_NAMES = listOf(
        "MotionPhoto",
        "MotionPhotoVersion",
        "MotionPhotoPresentationTimestampUs",
        "MicroVideo",
        "MicroVideoVersion",
        "MicroVideoOffset",
        "MicroVideoPresentationTimestampUs",
    )

    private data class Segment(
        val marker: Int,
        val start: Int,
        val end: Int,
    )

    @JvmStatic
    fun isJpeg(data: ByteArray?): Boolean {
        return data != null && data.size >= 2 &&
            data[0] == JPEG_SOI[0] && data[1] == JPEG_SOI[1]
    }

    /** ISO-BMFF ftyp box check, excluding HEIF/AVIF still-image brands. */
    @JvmStatic
    @JvmOverloads
    fun isMp4(bytes: ByteArray?, length: Int = bytes?.size ?: 0): Boolean {
        if (bytes == null || length < 12 || bytes.size < 12) return false
        if (bytes[4] != 'f'.code.toByte() || bytes[5] != 't'.code.toByte() ||
            bytes[6] != 'y'.code.toByte() || bytes[7] != 'p'.code.toByte()
        ) {
            return false
        }
        val boxSize = ((bytes[0].toLong() and 0xFFL) shl 24) or
            ((bytes[1].toLong() and 0xFFL) shl 16) or
            ((bytes[2].toLong() and 0xFFL) shl 8) or
            (bytes[3].toLong() and 0xFFL)
        if (boxSize != 1L && boxSize < 16L) return false
        val brand = String(bytes, 8, 4, StandardCharsets.US_ASCII)
        return brand !in HEIF_AVIF_BRANDS
    }

    /**
     * Full ISO-BMFF top-level box chain validation: ensures the bytes start with a
     * valid non-HEIF/AVIF `ftyp`, tile cleanly to `length` with no truncation or
     * zero-padded tail, and contain both `moov` and `mdat`.
     */
    @JvmStatic
    @JvmOverloads
    fun isCompleteMp4(data: ByteArray?, length: Int = data?.size ?: 0): Boolean {
        if (data == null || length < 24 || length > data.size) return false
        if (!isMp4(data, length)) return false
        var pos = 0L
        val end = length.toLong()
        var hasMoov = false
        var hasMdat = false
        while (pos + 8L <= end) {
            val idx = pos.toInt()
            var size = ((data[idx].toLong() and 0xFFL) shl 24) or
                ((data[idx + 1].toLong() and 0xFFL) shl 16) or
                ((data[idx + 2].toLong() and 0xFFL) shl 8) or
                (data[idx + 3].toLong() and 0xFFL)
            val headerSize: Long
            if (size == 1L) {
                if (pos + 16L > end) return false
                size = ((data[idx + 8].toLong() and 0xFFL) shl 56) or
                    ((data[idx + 9].toLong() and 0xFFL) shl 48) or
                    ((data[idx + 10].toLong() and 0xFFL) shl 40) or
                    ((data[idx + 11].toLong() and 0xFFL) shl 32) or
                    ((data[idx + 12].toLong() and 0xFFL) shl 24) or
                    ((data[idx + 13].toLong() and 0xFFL) shl 16) or
                    ((data[idx + 14].toLong() and 0xFFL) shl 8) or
                    (data[idx + 15].toLong() and 0xFFL)
                headerSize = 16L
            } else if (size == 0L) {
                size = end - pos
                headerSize = 8L
            } else {
                headerSize = 8L
            }
            if (size < headerSize || pos + size > end) return false
            val t0 = data[idx + 4]
            val t1 = data[idx + 5]
            val t2 = data[idx + 6]
            val t3 = data[idx + 7]
            val b0 = t0.toInt() and 0xFF
            val b1 = t1.toInt() and 0xFF
            val b2 = t2.toInt() and 0xFF
            val b3 = t3.toInt() and 0xFF
            if (b0 !in 0x20..0x7E || b1 !in 0x20..0x7E || b2 !in 0x20..0x7E || b3 !in 0x20..0x7E) {
                return false
            }
            if (t0 == 'm'.code.toByte() && t1 == 'o'.code.toByte() &&
                t2 == 'o'.code.toByte() && t3 == 'v'.code.toByte()
            ) {
                hasMoov = true
            } else if (t0 == 'm'.code.toByte() && t1 == 'd'.code.toByte() &&
                t2 == 'a'.code.toByte() && t3 == 't'.code.toByte()
            ) {
                hasMdat = true
            }
            pos += size
        }
        return pos == end && hasMoov && hasMdat
    }

    /**
     * Converts non-JPEG cover bytes (PNG / WebP / GIF first frame) into a
     * high-quality (95%) JPEG. Android runtime only; unit tests call
     * {@link #mux} directly with JPEG bytes.
     */
    @JvmStatic
    fun coverToJpegBytes(coverBytes: ByteArray): ByteArray? {
        if (coverBytes.isEmpty()) return null
        if (isJpeg(coverBytes)) return coverBytes
        var bitmap: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            if (maxDim > 6000) {
                while (maxDim / sample > 4096) sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            bitmap = BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.size, opts)
            val bmp = bitmap ?: return null
            val baos = ByteArrayOutputStream(maxOf(64 * 1024, bmp.width * bmp.height / 2))
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)) return null
            val out = baos.toByteArray()
            if (isJpeg(out)) out else null
        } catch (_: Throwable) {
            null
        } finally {
            try {
                bitmap?.let { if (!it.isRecycled) it.recycle() }
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Muxes a JPEG cover and an MP4 video into a single Motion Photo JPEG byte array.
     *
     * @throws IllegalArgumentException if {@code coverJpeg} lacks SOI or EOI, or
     *         {@code mp4} is not a valid ftyp ISO-BMFF payload.
     */
    @JvmStatic
    @JvmOverloads
    fun mux(coverJpeg: ByteArray, mp4: ByteArray, presentationTimestampUs: Long = 0L): ByteArray {
        require(isJpeg(coverJpeg)) { "cover must be a JPEG (missing FF D8 SOI)" }
        require(isMp4(mp4, mp4.size)) { "mp4 must contain a valid ISO-BMFF ftyp box" }

        val n = coverJpeg.size
        val segments = ArrayList<Segment>()
        var pos = 2
        var eoiEnd = -1
        var tailStart = -1

        while (pos < n) {
            if ((coverJpeg[pos].toInt() and 0xFF) != 0xFF) {
                throw IllegalArgumentException("Expected JPEG marker 0xFF at offset $pos")
            }
            val segStart = pos
            while (pos < n && (coverJpeg[pos].toInt() and 0xFF) == 0xFF) pos++
            if (pos >= n) throw IllegalArgumentException("Truncated JPEG marker prefix")
            val marker = coverJpeg[pos].toInt() and 0xFF
            pos++

            if (marker == 0xD9) { // EOI
                eoiEnd = pos
                break
            }
            if (marker == 0x00) {
                throw IllegalArgumentException("Unexpected stuffed 0xFF00 outside scan data")
            }
            // Standalone markers (no length field): TEM (01), RST0..7 (D0..D7), SOI (D8).
            if (marker == 0x01 || marker in 0xD0..0xD8) {
                segments.add(Segment(marker, segStart, pos))
                continue
            }
            if (pos + 2 > n) throw IllegalArgumentException("Truncated JPEG segment length")
            val segLen = ((coverJpeg[pos].toInt() and 0xFF) shl 8) or
                (coverJpeg[pos + 1].toInt() and 0xFF)
            if (segLen < 2) throw IllegalArgumentException("Invalid JPEG segment length $segLen")
            val segEnd = pos + segLen
            if (segEnd > n) throw IllegalArgumentException("JPEG segment exceeds file bounds")
            segments.add(Segment(marker, segStart, segEnd))
            pos = segEnd

            if (marker == 0xDA) { // SOS: entropy-coded data follows until next real marker.
                if (tailStart < 0) tailStart = segStart
                var i = pos
                var foundNext = false
                while (i + 1 < n) {
                    if ((coverJpeg[i].toInt() and 0xFF) == 0xFF) {
                        var j = i + 1
                        while (j < n && (coverJpeg[j].toInt() and 0xFF) == 0xFF) j++
                        if (j >= n) break
                        val next = coverJpeg[j].toInt() and 0xFF
                        if (next == 0x00 || next in 0xD0..0xD7) {
                            i = j + 1
                            continue
                        }
                        pos = i // back up to first 0xFF of next marker
                        foundNext = true
                        break
                    }
                    i++
                }
                if (!foundNext) {
                    throw IllegalArgumentException("JPEG scan data has no terminating EOI")
                }
            }
        }

        if (eoiEnd < 0) throw IllegalArgumentException("JPEG EOI (FF D9) not found")
        if (tailStart < 0) tailStart = eoiEnd - 2

        // Existing XMP APP1 segment (if any) is merged and replaced in place.
        var existingXmp: String? = null
        val keptBeforeTail = ArrayList<Segment>()
        for (seg in segments) {
            if (seg.end > tailStart) continue
            if (isXmpApp1(coverJpeg, seg)) {
                if (existingXmp == null) {
                    existingXmp = extractXmpString(coverJpeg, seg)
                }
                continue
            }
            keptBeforeTail.add(seg)
        }

        val mp4Size = mp4.size.toLong()
        val mergedXmp = buildMergedXmp(existingXmp, mp4Size, presentationTimestampUs)
        val xmpPayload = XMP_HEADER + mergedXmp.toByteArray(StandardCharsets.UTF_8)
        val segLen = xmpPayload.size + 2
        require(segLen <= 65535) { "XMP APP1 payload too large: ${xmpPayload.size}" }

        val app1 = ByteArray(4 + xmpPayload.size)
        app1[0] = 0xFF.toByte()
        app1[1] = 0xE1.toByte()
        app1[2] = ((segLen shr 8) and 0xFF).toByte()
        app1[3] = (segLen and 0xFF).toByte()
        System.arraycopy(xmpPayload, 0, app1, 4, xmpPayload.size)

        // Insert XMP APP1 after leading APP0 / EXIF APP1 segments (before DQT/SOF/ICC/SOS).
        var insertAfterCount = 0
        for (seg in keptBeforeTail) {
            if (seg.marker == 0xE0 || seg.marker == 0xE1) {
                insertAfterCount++
            } else {
                break
            }
        }

        val tailLength = eoiEnd - tailStart
        var coverOutSize = 2 + app1.size + tailLength
        for (seg in keptBeforeTail) coverOutSize += (seg.end - seg.start)

        val result = ByteArray(coverOutSize + mp4.size)
        var off = 0
        result[0] = JPEG_SOI[0]
        result[1] = JPEG_SOI[1]
        off = 2

        for (i in 0 until insertAfterCount) {
            val seg = keptBeforeTail[i]
            val len = seg.end - seg.start
            System.arraycopy(coverJpeg, seg.start, result, off, len)
            off += len
        }
        System.arraycopy(app1, 0, result, off, app1.size)
        off += app1.size
        for (i in insertAfterCount until keptBeforeTail.size) {
            val seg = keptBeforeTail[i]
            val len = seg.end - seg.start
            System.arraycopy(coverJpeg, seg.start, result, off, len)
            off += len
        }
        System.arraycopy(coverJpeg, tailStart, result, off, tailLength)
        off += tailLength

        // coverOutSize is immediately after the JPEG EOI FF D9; MP4 follows verbatim.
        require(off == coverOutSize)
        require(result[coverOutSize - 2] == 0xFF.toByte() && result[coverOutSize - 1] == 0xD9.toByte()) {
            "JPEG EOI boundary invariant broken"
        }
        System.arraycopy(mp4, 0, result, coverOutSize, mp4.size)
        return result
    }

    private fun isXmpApp1(jpeg: ByteArray, seg: Segment): Boolean {
        if (seg.marker != 0xE1) return false
        // Segment layout from seg.start: FF E1 lenHi lenLo <payload...>
        // Find payload start via marker byte position: seg.start may have fill 0xFFs,
        // but length bytes are at seg.end - segLen; simpler: compute from end.
        // payload starts right after 2-byte big-endian length field.
        var p = seg.start
        val limit = seg.end - 2
        while (p < limit && (jpeg[p].toInt() and 0xFF) == 0xFF) p++
        p++ // skip marker byte 0xE1
        val payloadStart = p + 2
        val payloadLen = seg.end - payloadStart
        if (payloadLen < XMP_HEADER.size) return false
        for (i in XMP_HEADER.indices) {
            if (jpeg[payloadStart + i] != XMP_HEADER[i]) return false
        }
        return true
    }

    private fun extractXmpString(jpeg: ByteArray, seg: Segment): String? {
        var p = seg.start
        val limit = seg.end - 2
        while (p < limit && (jpeg[p].toInt() and 0xFF) == 0xFF) p++
        p++
        val payloadStart = p + 2
        val xmpStart = payloadStart + XMP_HEADER.size
        val xmpLen = seg.end - xmpStart
        if (xmpLen <= 0) return null
        return try {
            String(jpeg, xmpStart, xmpLen, StandardCharsets.UTF_8).trimEnd('\u0000')
        } catch (_: Throwable) {
            null
        }
    }

    private fun buildContainerDirectoryXml(mp4Size: Long): String {
        return (
            "<Container:Directory>" +
                "<rdf:Seq>" +
                "<rdf:li rdf:parseType=\"Resource\">" +
                "<Item:Mime>image/jpeg</Item:Mime>" +
                "<Item:Semantic>Primary</Item:Semantic>" +
                "</rdf:li>" +
                "<rdf:li rdf:parseType=\"Resource\">" +
                "<Item:Mime>video/mp4</Item:Mime>" +
                "<Item:Semantic>MotionPhoto</Item:Semantic>" +
                "<Item:Length>$mp4Size</Item:Length>" +
                "</rdf:li>" +
                "</rdf:Seq>" +
                "</Container:Directory>"
            )
    }

    private fun buildCleanXmp(mp4Size: Long, presentationTimestampUs: Long): String {
        val dir = buildContainerDirectoryXml(mp4Size)
        return (
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
                "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                "<rdf:Description rdf:about=\"\"" +
                " xmlns:GCamera=\"$NS_GCAMERA\"" +
                " xmlns:Container=\"$NS_CONTAINER\"" +
                " xmlns:Item=\"$NS_ITEM\"" +
                " GCamera:MotionPhoto=\"1\"" +
                " GCamera:MotionPhotoVersion=\"1\"" +
                " GCamera:MotionPhotoPresentationTimestampUs=\"$presentationTimestampUs\"" +
                " GCamera:MicroVideo=\"1\"" +
                " GCamera:MicroVideoVersion=\"1\"" +
                " GCamera:MicroVideoOffset=\"$mp4Size\"" +
                " GCamera:MicroVideoPresentationTimestampUs=\"$presentationTimestampUs\">" +
                dir +
                "</rdf:Description>" +
                "</rdf:RDF>" +
                "</x:xmpmeta>"
            )
    }

    internal fun buildMergedXmp(
        existingXmp: String?,
        mp4Size: Long,
        presentationTimestampUs: Long,
    ): String {
        val fallback = buildCleanXmp(mp4Size, presentationTimestampUs)
        if (existingXmp.isNullOrBlank() || !existingXmp.contains("<rdf:Description")) {
            return fallback
        }
        return try {
            var xml = existingXmp.trim()
            // Strip prior Motion Photo / Container properties (attribute + element forms).
            xml = xml.replace(
                Regex("<Container:Directory\\b[^>]*>.*?</Container:Directory>", RegexOption.DOT_MATCHES_ALL),
                "",
            )
            xml = xml.replace(Regex("<Container:Directory\\b[^>]*/>"), "")
            for (prop in GCAMERA_ATTR_NAMES) {
                xml = xml.replace(
                    Regex("\\s+GCamera:$prop\\s*=\\s*(\"[^\"]*\"|'[^']*')"),
                    "",
                )
                xml = xml.replace(
                    Regex("<GCamera:$prop\\b[^>]*>.*?</GCamera:$prop>", RegexOption.DOT_MATCHES_ALL),
                    "",
                )
            }

            // Inject namespaces (missing on rdf:Description) and GCamera attributes,
            // then place Container:Directory inside that rdf:Description in one splice.
            val descIdx = xml.indexOf("<rdf:Description")
            if (descIdx < 0) return fallback
            val tagEnd = findOpeningTagEnd(xml, descIdx + "<rdf:Description".length)
            if (tagEnd < 0) return fallback
            val rawOpenTag = xml.substring(descIdx, tagEnd + 1)
            val selfClosing = rawOpenTag.endsWith("/>")
            val baseOpenTag = if (selfClosing) {
                rawOpenTag.substring(0, rawOpenTag.length - 2)
            } else {
                rawOpenTag.substring(0, rawOpenTag.length - 1)
            }
            val ns = StringBuilder()
            if (!rawOpenTag.contains("xmlns:GCamera=")) {
                ns.append(" xmlns:GCamera=\"").append(NS_GCAMERA).append("\"")
            }
            if (!rawOpenTag.contains("xmlns:Container=")) {
                ns.append(" xmlns:Container=\"").append(NS_CONTAINER).append("\"")
            }
            if (!rawOpenTag.contains("xmlns:Item=")) {
                ns.append(" xmlns:Item=\"").append(NS_ITEM).append("\"")
            }
            val attrs = (
                " GCamera:MotionPhoto=\"1\"" +
                    " GCamera:MotionPhotoVersion=\"1\"" +
                    " GCamera:MotionPhotoPresentationTimestampUs=\"$presentationTimestampUs\"" +
                    " GCamera:MicroVideo=\"1\"" +
                    " GCamera:MicroVideoVersion=\"1\"" +
                    " GCamera:MicroVideoOffset=\"$mp4Size\"" +
                    " GCamera:MicroVideoPresentationTimestampUs=\"$presentationTimestampUs\""
                )
            val dirXml = buildContainerDirectoryXml(mp4Size)
            if (selfClosing) {
                val replacement = baseOpenTag + ns + attrs + ">" + dirXml + "</rdf:Description>"
                xml = xml.substring(0, descIdx) + replacement + xml.substring(tagEnd + 1)
            } else {
                val closeIdx = xml.indexOf("</rdf:Description>", tagEnd)
                if (closeIdx < 0) return fallback
                val inner = xml.substring(tagEnd + 1, closeIdx)
                val replacement = baseOpenTag + ns + attrs + ">" + inner + dirXml
                xml = xml.substring(0, descIdx) + replacement + xml.substring(closeIdx)
            }

            val finalXml = if (!xml.contains("<x:xmpmeta")) {
                "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">$xml</x:xmpmeta>"
            } else {
                xml
            }
            if (finalXml.toByteArray(StandardCharsets.UTF_8).size <= 60_000 &&
                finalXml.contains("GCamera:MotionPhoto") &&
                finalXml.contains("GCamera:MicroVideoOffset") &&
                finalXml.contains("<Item:Length>$mp4Size</Item:Length>") &&
                isWellFormedXml(finalXml)
            ) {
                finalXml
            } else {
                fallback
            }
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun findOpeningTagEnd(text: String, fromIndex: Int): Int {
        var quote: Char? = null
        var i = fromIndex
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else {
                if (c == '"' || c == '\'') quote = c
                else if (c == '>') return i
            }
            i++
        }
        return -1
    }

    private fun isWellFormedXml(xml: String): Boolean {
        return try {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Throwable) {}
                try { setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Throwable) {}
                try { setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Throwable) {}
            }
            val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            doc != null && doc.documentElement != null
        } catch (_: Throwable) {
            false
        }
    }
}
