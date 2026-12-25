// SPDX-License-Identifier: GPL-3.0-or-later
package com.github.leaf.hyperportal.screenrec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader

class MotionPhotoMuxerTest {

    private val gcamNs = "http://ns.google.com/photos/1.0/camera/"
    private val containerNs = "http://ns.google.com/photos/1.0/container/"
    private val itemNs = "http://ns.google.com/photos/1.0/container/item/"
    private val rdfNs = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
    private val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(StandardCharsets.UTF_8)

    private data class Seg(val marker: Int, val start: Int, val end: Int)
    private data class JpegLayout(val segments: List<Seg>, val eoiEnd: Int)

    private fun makeJpeg(width: Int = 80, height: Int = 60): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val r = (x * 255) / width
                val g = (y * 255) / height
                val b = ((x + y) * 127) / (width + height)
                img.setRGB(x, y, (r shl 16) or (g shl 8) or b)
            }
        }
        val baos = ByteArrayOutputStream()
        assertTrue(ImageIO.write(img, "JPEG", baos))
        val bytes = baos.toByteArray()
        assertTrue(bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
        assertTrue(bytes[bytes.size - 2] == 0xFF.toByte() && bytes[bytes.size - 1] == 0xD9.toByte())
        return bytes
    }

    private fun makeMp4(size: Int = 50_037, brand: String = "isom"): ByteArray {
        require(size >= 64)
        val out = ByteArray(size)
        val boxLen = 24
        out[0] = ((boxLen shr 24) and 0xFF).toByte()
        out[1] = ((boxLen shr 16) and 0xFF).toByte()
        out[2] = ((boxLen shr 8) and 0xFF).toByte()
        out[3] = (boxLen and 0xFF).toByte()
        "ftyp".toByteArray(StandardCharsets.US_ASCII).copyInto(out, 4)
        brand.toByteArray(StandardCharsets.US_ASCII).copyInto(out, 8)
        // minor version 0 at 12..16, compatible brands at 16..24
        "isommp42".toByteArray(StandardCharsets.US_ASCII).copyInto(out, 16)
        val rng = java.util.Random(1234567L)
        val fill = ByteArray(size - 24)
        rng.nextBytes(fill)
        // Plant FF D8 / FF D9 sequences inside MP4 to ensure we never rely on marker search.
        if (fill.size > 64) {
            fill[10] = 0xFF.toByte(); fill[11] = 0xD9.toByte()
            fill[50] = 0xFF.toByte(); fill[51] = 0xD8.toByte()
        }
        fill.copyInto(out, 24)
        return out
    }

    private fun parseJpeg(data: ByteArray): JpegLayout {
        assertTrue(data.size >= 4 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte())
        val segs = ArrayList<Seg>()
        var pos = 2
        while (pos < data.size) {
            assertEquals("Expected marker FF", 0xFF, data[pos].toInt() and 0xFF)
            val start = pos
            while (pos < data.size && (data[pos].toInt() and 0xFF) == 0xFF) pos++
            val marker = data[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9) {
                segs.add(Seg(marker, start, pos))
                return JpegLayout(segs, pos)
            }
            if (marker == 0x01 || marker in 0xD0..0xD8) {
                segs.add(Seg(marker, start, pos))
                continue
            }
            val len = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += len
            segs.add(Seg(marker, start, pos))
            if (marker == 0xDA) {
                var i = pos
                while (i + 1 < data.size) {
                    if ((data[i].toInt() and 0xFF) == 0xFF) {
                        val nxt = data[i + 1].toInt() and 0xFF
                        if (nxt == 0x00 || nxt in 0xD0..0xD7) {
                            i += 2
                            continue
                        }
                        pos = i
                        break
                    }
                    i++
                }
            }
        }
        throw AssertionError("JPEG EOI not reached in test parser")
    }

    private fun xmpSegments(data: ByteArray, layout: JpegLayout): List<Seg> {
        return layout.segments.filter { seg ->
            if (seg.marker != 0xE1) return@filter false
            var p = seg.start
            while ((data[p].toInt() and 0xFF) == 0xFF) p++
            p++
            val payloadStart = p + 2
            if (seg.end - payloadStart < xmpHeader.size) return@filter false
            for (i in xmpHeader.indices) {
                if (data[payloadStart + i] != xmpHeader[i]) return@filter false
            }
            true
        }
    }

    private fun readXmpString(data: ByteArray, seg: Seg): String {
        var p = seg.start
        while ((data[p].toInt() and 0xFF) == 0xFF) p++
        p++
        val payloadStart = p + 2
        val xmpStart = payloadStart + xmpHeader.size
        return String(data, xmpStart, seg.end - xmpStart, StandardCharsets.UTF_8)
    }

    private fun parseXml(xml: String): org.w3c.dom.Document {
        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return dbf.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }

    private fun makeAppSegment(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        val out = ByteArray(4 + payload.size)
        out[0] = 0xFF.toByte()
        out[1] = marker.toByte()
        out[2] = ((len shr 8) and 0xFF).toByte()
        out[3] = (len and 0xFF).toByte()
        payload.copyInto(out, 4)
        return out
    }

    @Test
    fun muxProducesStandardMotionPhotoWithExactTailAndOffsets() {
        val jpeg = makeJpeg(80, 60)
        val mp4 = makeMp4(50_037, "isom")
        val out = MotionPhotoMuxer.mux(jpeg, mp4)

        assertEquals(0xFF, out[0].toInt() and 0xFF)
        assertEquals(0xD8, out[1].toInt() and 0xFF)

        val mp4Start = out.size - mp4.size
        assertTrue(mp4Start > jpeg.size) // XMP APP1 grew header size
        assertEquals(0xFF, out[mp4Start - 2].toInt() and 0xFF)
        assertEquals(0xD9, out[mp4Start - 1].toInt() and 0xFF)
        assertArrayEquals(mp4, out.copyOfRange(mp4Start, out.size))

        // Cover JPEG structure must terminate cleanly at EOI and still decode as an image.
        val coverBytes = out.copyOfRange(0, mp4Start)
        val layout = parseJpeg(coverBytes)
        assertEquals("JPEG EOI must be last 2 bytes of cover", coverBytes.size, layout.eoiEnd)

        val decoded = ImageIO.read(ByteArrayInputStream(coverBytes))
        assertNotNull("Cover JPEG must decode cleanly", decoded)
        assertEquals(80, decoded.width)
        assertEquals(60, decoded.height)

        val xmpSegs = xmpSegments(coverBytes, layout)
        assertEquals(1, xmpSegs.size)
        val xmpXml = readXmpString(coverBytes, xmpSegs[0])
        assertTrue(xmpXml.contains("GCamera:MotionPhoto=\"1\""))
        assertTrue(xmpXml.contains("GCamera:MotionPhotoVersion=\"1\""))
        assertTrue(xmpXml.contains("GCamera:MotionPhotoPresentationTimestampUs=\"0\""))
        assertTrue(xmpXml.contains("GCamera:MicroVideo=\"1\""))
        assertTrue(xmpXml.contains("GCamera:MicroVideoVersion=\"1\""))
        assertTrue(xmpXml.contains("GCamera:MicroVideoOffset=\"${mp4.size}\""))

        // Namespace-aware DOM verification of XMP + Container:Directory struct fields.
        val doc = parseXml(xmpXml)
        val descs = doc.getElementsByTagNameNS(rdfNs, "Description")
        assertTrue(descs.length >= 1)
        val desc = descs.item(0) as Element
        assertEquals("1", desc.getAttributeNS(gcamNs, "MotionPhoto"))
        assertEquals("1", desc.getAttributeNS(gcamNs, "MotionPhotoVersion"))
        assertEquals("0", desc.getAttributeNS(gcamNs, "MotionPhotoPresentationTimestampUs"))
        assertEquals("1", desc.getAttributeNS(gcamNs, "MicroVideo"))
        assertEquals("1", desc.getAttributeNS(gcamNs, "MicroVideoVersion"))
        assertEquals(mp4.size.toString(), desc.getAttributeNS(gcamNs, "MicroVideoOffset"))

        val dirs = doc.getElementsByTagNameNS(containerNs, "Directory")
        assertEquals(1, dirs.length)
        val items = (dirs.item(0) as Element).getElementsByTagNameNS(rdfNs, "li")
        assertEquals(2, items.length)
        val item1 = items.item(0) as Element
        assertEquals("image/jpeg", item1.getElementsByTagNameNS(itemNs, "Mime").item(0).textContent)
        assertEquals("Primary", item1.getElementsByTagNameNS(itemNs, "Semantic").item(0).textContent)
        val item2 = items.item(1) as Element
        assertEquals("video/mp4", item2.getElementsByTagNameNS(itemNs, "Mime").item(0).textContent)
        assertEquals("MotionPhoto", item2.getElementsByTagNameNS(itemNs, "Semantic").item(0).textContent)
        assertEquals(mp4.size.toString(), item2.getElementsByTagNameNS(itemNs, "Length").item(0).textContent)
    }

    @Test
    fun preservesApp0ExifApp1AndMergesExistingXmpInsteadOfDroppingIt() {
        val jpeg = makeJpeg(64, 48)
        val layout0 = parseJpeg(jpeg)
        // Keep everything from DQT onward (skip ImageIO's own APP0) so structure stays intact.
        val bodyStart = layout0.segments.first { it.marker != 0xE0 && it.marker != 0xE1 }.start
        val body = jpeg.copyOfRange(bodyStart, layout0.eoiEnd)

        val app0Payload = byteArrayOf('J'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(), 0, 1, 1, 0, 0, 1, 0, 1, 0, 0, 0)
        val exifPayload = ("Exif\u0000\u0000II*\u0000").toByteArray(StandardCharsets.UTF_8) +
            byteArrayOf(8, 0, 0, 0)
        val app0 = makeAppSegment(0xE0, app0Payload)
        val exifApp1 = makeAppSegment(0xE1, exifPayload)

        val oldXmp = (
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
                "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
                "<rdf:Description rdf:about=\"\"" +
                " xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"" +
                " xmlns:GCamera=\"$gcamNs\"" +
                " xmp:CreatorTool=\"HyperPortalUnitTest\"" +
                " GCamera:MotionPhoto=\"0\"/>" +
                "</rdf:RDF></x:xmpmeta>"
            )
        val oldXmpApp1 = makeAppSegment(0xE1, xmpHeader + oldXmp.toByteArray(StandardCharsets.UTF_8))

        val coverWithMeta = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            app0 + exifApp1 + oldXmpApp1 + body
        assertEquals(layout0.eoiEnd - bodyStart, body.size) // sanity


        val mp4 = makeMp4(33_333)
        val out = MotionPhotoMuxer.mux(coverWithMeta, mp4, presentationTimestampUs = 424242L)
        val mp4Start = out.size - mp4.size
        val coverPart = out.copyOfRange(0, mp4Start)
        val layout = parseJpeg(coverPart)
        assertEquals(coverPart.size, layout.eoiEnd)

        // APP0 and EXIF APP1 remain byte-identical and ahead of XMP APP1 & SOS.
        val segBytes = layout.segments.map { coverPart.copyOfRange(it.start, it.end) }
        val app0Idx = segBytes.indexOfFirst { it.contentEquals(app0) }
        val exifIdx = segBytes.indexOfFirst { it.contentEquals(exifApp1) }
        val xmpSegs = xmpSegments(coverPart, layout)
        val sosSeg = layout.segments.first { it.marker == 0xDA }
        val xmpIdx = layout.segments.indexOf(xmpSegs[0])
        assertEquals(0, app0Idx)
        assertEquals(1, exifIdx)
        assertEquals(2, xmpIdx)
        assertTrue(xmpIdx < layout.segments.indexOf(sosSeg))
        assertEquals(1, xmpSegs.size)

        val mergedXml = readXmpString(coverPart, xmpSegs[0])
        assertTrue(mergedXml.contains("HyperPortalUnitTest"))
        assertTrue(mergedXml.contains("GCamera:MotionPhoto=\"1\""))
        assertFalse(mergedXml.contains("GCamera:MotionPhoto=\"0\""))
        assertTrue(mergedXml.contains("GCamera:MotionPhotoPresentationTimestampUs=\"424242\""))
        assertTrue(mergedXml.contains("GCamera:MicroVideoOffset=\"${mp4.size}\""))
        assertTrue(mergedXml.contains("<Item:Length>${mp4.size}</Item:Length>"))
        parseXml(mergedXml) // must be well-formed XML

        val decoded = ImageIO.read(ByteArrayInputStream(coverPart))
        assertNotNull(decoded)
        assertEquals(64, decoded.width)
        assertEquals(48, decoded.height)
        assertArrayEquals(mp4, out.copyOfRange(mp4Start, out.size))
    }

    @Test
    fun handlesSelfClosingDescriptionAndBrokenExistingXmpGracefully() {
        val jpeg = makeJpeg(40, 30)
        val mp4 = makeMp4(20_000)
        val brokenXmp = "<x:xmpmeta><rdf:RDF><rdf:Description broken"
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            makeAppSegment(0xE1, xmpHeader + brokenXmp.toByteArray(StandardCharsets.UTF_8)) +
            jpeg.copyOfRange(2, jpeg.size)

        val out = MotionPhotoMuxer.mux(cover, mp4)
        val mp4Start = out.size - mp4.size
        val coverPart = out.copyOfRange(0, mp4Start)
        val layout = parseJpeg(coverPart)
        val xmpSegs = xmpSegments(coverPart, layout)
        assertEquals(1, xmpSegs.size)
        val xml = readXmpString(coverPart, xmpSegs[0])
        parseXml(xml)
        assertTrue(xml.contains("GCamera:MotionPhoto=\"1\""))
        assertTrue(xml.contains("<Item:Length>${mp4.size}</Item:Length>"))
        assertArrayEquals(mp4, out.copyOfRange(mp4Start, out.size))
    }

    @Test
    fun isMp4ChecksFtypBoxAndRejectsStillImageBrands() {
        assertTrue(MotionPhotoMuxer.isMp4(makeMp4(4096, "isom")))
        assertTrue(MotionPhotoMuxer.isMp4(makeMp4(4096, "mp42")))
        assertTrue(MotionPhotoMuxer.isMp4(makeMp4(4096, "qt  ")))
        assertFalse(MotionPhotoMuxer.isMp4(makeMp4(4096, "heic")))
        assertFalse(MotionPhotoMuxer.isMp4(makeMp4(4096, "mif1")))
        assertFalse(MotionPhotoMuxer.isMp4(makeMp4(4096, "avif")))
        assertFalse(MotionPhotoMuxer.isMp4(makeJpeg(16, 16)))
        assertFalse(MotionPhotoMuxer.isMp4(byteArrayOf(0, 0, 0, 8, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 0, 0, 0, 0)))
        assertFalse(MotionPhotoMuxer.isMp4(null))
    }

    @Test
    fun rejectsInvalidCoverOrNonMp4Video() {
        val mp4 = makeMp4(20_000)
        val jpeg = makeJpeg(20, 20)
        assertThrows(IllegalArgumentException::class.java) {
            MotionPhotoMuxer.mux(byteArrayOf(1, 2, 3, 4), mp4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionPhotoMuxer.mux(jpeg, byteArrayOf(0, 0, 0, 24, 'f'.code.toByte()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MotionPhotoMuxer.mux(jpeg.copyOfRange(0, jpeg.size - 40), mp4)
        }
    }

    private fun makeBoxedMp4(brand: String = "isom", mdatSize: Int = 64): ByteArray {
        fun box(type: String, payloadSize: Int): ByteArray {
            val len = 8 + payloadSize
            val b = ByteArray(len)
            b[0] = ((len shr 24) and 0xFF).toByte()
            b[1] = ((len shr 16) and 0xFF).toByte()
            b[2] = ((len shr 8) and 0xFF).toByte()
            b[3] = (len and 0xFF).toByte()
            type.toByteArray(StandardCharsets.US_ASCII).copyInto(b, 4)
            return b
        }
        val ftyp = box("ftyp", 16)
        brand.toByteArray(StandardCharsets.US_ASCII).copyInto(ftyp, 8)
        "isommp42".toByteArray(StandardCharsets.US_ASCII).copyInto(ftyp, 16)
        val moov = box("moov", 16)
        val mdat = box("mdat", mdatSize)
        return ftyp + moov + mdat
    }

    @Test
    fun isCompleteMp4ValidatesBoxTilingAndRejectsPaddedOrTruncatedStreams() {
        val valid = makeBoxedMp4("isom", 256)
        assertTrue(MotionPhotoMuxer.isCompleteMp4(valid))

        // Zero-padded 1MB preload tail (like XHS live_photo_netcache without -map slicing)
        val padded = valid + ByteArray(2048)
        assertFalse(MotionPhotoMuxer.isCompleteMp4(padded))

        // Truncated inside mdat
        assertFalse(MotionPhotoMuxer.isCompleteMp4(valid.copyOfRange(0, valid.size - 16)))

        // Still-image HEIC brand
        assertFalse(MotionPhotoMuxer.isCompleteMp4(makeBoxedMp4("heic", 256)))

        // Missing moov box (ftyp + mdat only)
        val ftypAndMdat = ByteArray(64)
        ftypAndMdat[3] = 24
        "ftyp".toByteArray(StandardCharsets.US_ASCII).copyInto(ftypAndMdat, 4)
        "isom".toByteArray(StandardCharsets.US_ASCII).copyInto(ftypAndMdat, 8)
        ftypAndMdat[24 + 3] = 40
        "mdat".toByteArray(StandardCharsets.US_ASCII).copyInto(ftypAndMdat, 28)
        assertFalse(MotionPhotoMuxer.isCompleteMp4(ftypAndMdat))

        // Random non-MP4 bytes (e.g. music stream / HTML error)
        assertFalse(MotionPhotoMuxer.isCompleteMp4("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0000music-bytes-padding-1234".toByteArray()))
        assertFalse(MotionPhotoMuxer.isCompleteMp4(null))
    }
}
