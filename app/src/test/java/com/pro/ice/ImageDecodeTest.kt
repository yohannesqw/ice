package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

/** v2.10 artwork decoder pure-logic tests (sniff/SVG/TIFF/errors). */
class ImageDecodeTest {

    // ---- Sniffing ---------------------------------------------------------

    private fun asciiBytes(text: String): ByteArray = text.toByteArray(Charsets.US_ASCII)

    private fun ftyp(major: String, vararg compatible: String): ByteArray {
        val size = 16 + compatible.size * 4
        val bytes = ByteArray(size)
        bytes[3] = size.toByte()
        "ftyp".toByteArray(Charsets.US_ASCII).copyInto(bytes, 4)
        major.toByteArray(Charsets.US_ASCII).copyInto(bytes, 8)
        compatible.forEachIndexed { index, brand ->
            brand.toByteArray(Charsets.US_ASCII).copyInto(bytes, 16 + index * 4)
        }
        return bytes
    }

    @Test
    fun sniffAllSupportedFormats() {
        assertEquals(
            ImageFormat.JPEG,
            sniffImageFormat(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
        )
        assertEquals(
            ImageFormat.PNG,
            sniffImageFormat(
                byteArrayOf(
                    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0
                )
            )
        )
        assertEquals(ImageFormat.WEBP, sniffImageFormat(asciiBytes("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ")))
        assertEquals(ImageFormat.GIF, sniffImageFormat(asciiBytes("GIF89a....")))
        assertEquals(ImageFormat.GIF, sniffImageFormat(asciiBytes("GIF87a....")))
        assertEquals(
            ImageFormat.BMP,
            sniffImageFormat(asciiBytes("BM") + ByteArray(40))
        )
        assertEquals(ImageFormat.HEIC, sniffImageFormat(ftyp("heic", "heic", "mif1")))
        assertEquals(ImageFormat.HEIF, sniffImageFormat(ftyp("mif1", "mif1")))
        assertEquals(ImageFormat.AVIF, sniffImageFormat(ftyp("avif", "avif", "mif1")))
        // Compatible brands count even when the major brand is generic.
        assertEquals(ImageFormat.HEIC, sniffImageFormat(ftyp("xxxx", "heic")))
        assertEquals(
            ImageFormat.TIFF,
            sniffImageFormat(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 8, 0, 0, 0))
        )
        assertEquals(
            ImageFormat.TIFF,
            sniffImageFormat(byteArrayOf(0x4D, 0x4D, 0x00, 0x2A, 0, 0, 0, 8))
        )
        assertEquals(
            ImageFormat.TIFF,
            sniffImageFormat(byteArrayOf(0x49, 0x49, 0x2B, 0x00, 8, 0, 0, 0))
        )
    }

    @Test
    fun sniffSvgVariants() {
        assertEquals(
            ImageFormat.SVG,
            sniffImageFormat(asciiBytes("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>"))
        )
        assertEquals(
            ImageFormat.SVG,
            sniffImageFormat(
                asciiBytes(
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                        "<!-- icon -->\n<svg viewBox=\"0 0 10 10\"/>"
                )
            )
        )
        assertEquals(
            ImageFormat.SVG,
            sniffImageFormat(
                asciiBytes(
                    "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"x.dtd\">" +
                        "<svg></svg>"
                )
            )
        )
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "<svg></svg>".toByteArray(Charsets.UTF_16LE)
        assertEquals(ImageFormat.SVG, sniffImageFormat(utf16))
        // Not SVG: HTML, generic XML, plain text.
        assertEquals(ImageFormat.UNKNOWN, sniffImageFormat(asciiBytes("<html><svg/></html>")))
        assertEquals(ImageFormat.UNKNOWN, sniffImageFormat(asciiBytes("<?xml version=\"1.0\"?><note/>")))
        assertEquals(ImageFormat.UNKNOWN, sniffImageFormat(asciiBytes("just some text")))
    }

    @Test
    fun sniffRecognizedUnsupportedAndUnknown() {
        assertEquals(
            ImageFormat.JPEG_XL,
            sniffImageFormat(byteArrayOf(0xFF.toByte(), 0x0A, 0, 0))
        )
        assertEquals(ImageFormat.PSD, sniffImageFormat(asciiBytes("8BPS....")))
        assertEquals(
            ImageFormat.ICO,
            sniffImageFormat(byteArrayOf(0, 0, 1, 0, 1, 0))
        )
        assertEquals(ImageFormat.UNKNOWN, sniffImageFormat(ByteArray(0)))
        assertEquals(ImageFormat.UNKNOWN, sniffImageFormat(asciiBytes("%PDF-1.7")))
        assertEquals(
            ImageFormat.UNKNOWN,
            sniffImageFormat(byteArrayOf(0xFF.toByte()))
        )
        assertFalse(ImageFormat.JPEG_XL.decodable)
        assertTrue(ImageFormat.SVG.decodable)
        assertTrue(ImageFormat.TIFF.decodable)
    }

    // ---- Errors / sampling / reading --------------------------------------

    @Test
    fun errorMessagesAreSpecific() {
        assertTrue(
            imageDecodeErrorMessage(ImageDecodeErrorKind.TOO_LARGE).contains("64 MB")
        )
        assertTrue(
            imageDecodeErrorMessage(
                ImageDecodeErrorKind.UNSUPPORTED_FORMAT, ImageFormat.JPEG_XL
            ).contains("JPEG XL")
        )
        assertTrue(
            imageDecodeErrorMessage(
                ImageDecodeErrorKind.CORRUPT, ImageFormat.HEIC
            ).contains("HEIC")
        )
        assertTrue(
            imageDecodeErrorMessage(ImageDecodeErrorKind.UNREADABLE)
                .contains("could not be read")
        )
        assertEquals(
            "custom detail",
            imageDecodeErrorMessage(
                ImageDecodeErrorKind.UNSUPPORTED_FEATURE,
                ImageFormat.TIFF, "custom detail"
            )
        )
    }

    @Test
    fun sampleSizeHandlesPanoramasAndHugeSquares() {
        assertEquals(1, imageDecodeSampleSize(512, 512, 512))
        assertEquals(4, imageDecodeSampleSize(2048, 2048, 512))
        // Panorama: longest side drives sampling (old both-sides rule
        // decoded 20000x500 at full size).
        assertEquals(16, imageDecodeSampleSize(20000, 500, 1024))
        assertEquals(16, imageDecodeSampleSize(500, 20000, 1024))
        // Pixel-count cap for huge squares.
        val sample = imageDecodeSampleSize(16384, 16384, 4096)
        assertTrue((16384 / sample).toLong() * (16384 / sample) <= 16_777_216L)
        assertEquals(1, imageDecodeSampleSize(0, 0, 512))
        assertEquals(1, imageDecodeSampleSize(100, 100, 0))
    }

    @Test
    fun readBytesCappedEnforcesLimitAndEmpty() {
        val data = ByteArray(1000) { (it % 251).toByte() }
        assertEquals(
            1000,
            readBytesCapped(ByteArrayInputStream(data), maxBytes = 2000).size
        )
        try {
            readBytesCapped(ByteArrayInputStream(data), maxBytes = 100)
            fail("expected TOO_LARGE")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.TOO_LARGE, e.kind)
        }
        try {
            readBytesCapped(ByteArrayInputStream(ByteArray(0)))
            fail("expected CORRUPT for empty")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.CORRUPT, e.kind)
        }
    }

    @Test
    fun exifOrientationTransformsAllEight() {
        assertTrue(exifOrientationTransform(1).isIdentity)
        assertTrue(exifOrientationTransform(0).isIdentity)
        assertEquals(
            OrientationTransform(0, flipHorizontal = true, flipVertical = false),
            exifOrientationTransform(2)
        )
        assertEquals(180, exifOrientationTransform(3).rotationDegrees)
        assertEquals(
            OrientationTransform(0, flipHorizontal = false, flipVertical = true),
            exifOrientationTransform(4)
        )
        // Transpose/transverse were ignored by the old decoder.
        assertEquals(
            OrientationTransform(90, flipHorizontal = false, flipVertical = true),
            exifOrientationTransform(5)
        )
        assertEquals(90, exifOrientationTransform(6).rotationDegrees)
        assertEquals(
            OrientationTransform(90, flipHorizontal = true, flipVertical = false),
            exifOrientationTransform(7)
        )
        assertEquals(270, exifOrientationTransform(8).rotationDegrees)
        assertTrue(exifOrientationTransform(6).swapsDimensions)
        assertFalse(exifOrientationTransform(3).swapsDimensions)
    }

    // ---- SVG path parsing ---------------------------------------------------

    @Test
    fun svgPathAbsoluteAndImplicit() {
        val commands = parseSvgPath("M10 20 L30 40 H50 V60 Z")
        assertEquals(
            listOf(
                SvgPathCommand.MoveTo(10f, 20f),
                SvgPathCommand.LineTo(30f, 40f),
                SvgPathCommand.LineTo(50f, 40f),
                SvgPathCommand.LineTo(50f, 60f),
                SvgPathCommand.Close
            ),
            commands
        )
        // Extra pairs after M are implicit L; repeats need no letter.
        assertEquals(
            listOf(
                SvgPathCommand.MoveTo(0f, 0f),
                SvgPathCommand.LineTo(10f, 10f),
                SvgPathCommand.LineTo(20f, 0f)
            ),
            parseSvgPath("M0 0 10 10 20 0")
        )
        // Packed numbers: sign and second dot separate values.
        assertEquals(
            listOf(
                SvgPathCommand.MoveTo(10f, -20f),
                SvgPathCommand.LineTo(0.5f, 0.5f)
            ),
            parseSvgPath("M10-20L.5.5")
        )
    }

    @Test
    fun svgPathRelativeCommands() {
        val commands = parseSvgPath("m10 10 l5 0 h5 v5 l-10 0 z")
        assertEquals(
            listOf(
                SvgPathCommand.MoveTo(10f, 10f),
                SvgPathCommand.LineTo(15f, 10f),
                SvgPathCommand.LineTo(20f, 10f),
                SvgPathCommand.LineTo(20f, 15f),
                SvgPathCommand.LineTo(10f, 15f),
                SvgPathCommand.Close
            ),
            commands
        )
        val curves = parseSvgPath("M0 0 c10 0 10 10 20 10 q5 5 10 0 a5 5 0 0 1 10 0")
        assertEquals(SvgPathCommand.CubicTo(10f, 0f, 10f, 10f, 20f, 10f), curves[1])
        assertEquals(SvgPathCommand.QuadTo(25f, 15f, 30f, 10f), curves[2])
        assertEquals(
            SvgPathCommand.ArcTo(5f, 5f, 0f, largeArc = false, sweep = true, 40f, 10f),
            curves[3]
        )
    }

    @Test
    fun svgPathSmoothReflectionAndPackedArcFlags() {
        val cubic = parseSvgPath("M0 0 C10 0 10 10 20 10 S30 20 40 20")
        // S reflects the previous second control point (10,10) about (20,10).
        assertEquals(
            SvgPathCommand.CubicTo(30f, 10f, 30f, 20f, 40f, 20f), cubic[2]
        )
        val quad = parseSvgPath("M0 0 Q10 10 20 0 T40 0")
        assertEquals(SvgPathCommand.QuadTo(30f, -10f, 40f, 0f), quad[2])
        // Packed arc flags: "0 0110 0" = rotation 0, large 0, sweep 1, x 10.
        val arc = parseSvgPath("M0 0 A5 5 0 0110 0")
        assertEquals(
            SvgPathCommand.ArcTo(5f, 5f, 0f, largeArc = false, sweep = true, 10f, 0f),
            arc[1]
        )
    }

    @Test
    fun svgArcToCubicsEndpointsAndBulge() {
        // Semicircle from (0,0) to (10,0), sweep=1 (clockwise; from the
        // leftmost point that bulges upward, negative y in SVG coords):
        // cubics must land exactly on (10,0) and reach about y=-5 midway.
        val cubics = svgArcToCubics(
            0f, 0f, 5f, 5f, 0f, largeArc = false, sweep = true, 10f, 0f
        )
        assertTrue(cubics.isNotEmpty())
        assertEquals(10f, cubics.last().x, 0.001f)
        assertEquals(0f, cubics.last().y, 0.001f)
        val minY = cubics.minOf { minOf(it.y, it.y1, it.y2) }
        assertTrue("expected upward bulge, minY=$minY", minY < -4f)
    }

    // ---- SVG document / style / gradient / transform ------------------------

    @Test
    fun svgColorsAndPaints() {
        assertEquals(0xFFFF0000.toInt(), parseSvgColorArgb("#f00"))
        assertEquals(0xFF00FF00.toInt(), parseSvgColorArgb("#00ff00"))
        assertEquals(0x8000FF00.toInt(), parseSvgColorArgb("#00ff0080"))
        assertEquals(0xFF0A141E.toInt(), parseSvgColorArgb("rgb(10, 20, 30)"))
        assertEquals(0x80FF0000.toInt(), parseSvgColorArgb("rgba(255,0,0,0.5)"))
        assertEquals(0xFFFF0000.toInt(), parseSvgColorArgb("hsl(0, 100%, 50%)"))
        assertEquals(0xFF008000.toInt(), parseSvgColorArgb("green"))
        assertEquals(0x00000000, parseSvgColorArgb("transparent"))
        assertEquals(null, parseSvgColorArgb("not-a-color"))
        assertEquals(SvgPaint.None, parseSvgPaint("none", 0))
        assertEquals(
            SvgPaint.Gradient("grad", 0xFFFF0000.toInt()),
            parseSvgPaint("url(#grad) red", 0)
        )
        assertEquals(
            SvgPaint.Solid(0xFF123456.toInt()),
            parseSvgPaint("currentColor", 0xFF123456.toInt())
        )
    }

    @Test
    fun svgTransformsCompose() {
        val matrix = parseSvgTransform("translate(10 20) scale(2)")
        assertEquals(12f, matrix.mapX(1f, 1f), 0.001f)
        assertEquals(22f, matrix.mapY(1f, 1f), 0.001f)
        val rotated = parseSvgTransform("rotate(90)")
        assertEquals(0f, rotated.mapX(1f, 0f), 0.001f)
        assertEquals(1f, rotated.mapY(1f, 0f), 0.001f)
        val aroundCenter = parseSvgTransform("rotate(90 10 10)")
        assertEquals(10f, aroundCenter.mapX(20f, 10f), 0.001f)
        assertEquals(20f, aroundCenter.mapY(20f, 10f), 0.001f)
        val explicit = parseSvgTransform("matrix(1 0 0 1 5 6)")
        assertEquals(5f, explicit.e, 0.001f)
        assertEquals(6f, explicit.f, 0.001f)
        assertEquals(SvgMatrix.IDENTITY, parseSvgTransform(null))
        assertEquals(SvgMatrix.IDENTITY, parseSvgTransform("bogus(1)"))
    }

    @Test
    fun svgDocumentShapesStyleGradientAndUse() {
        val svg = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 50">
              <defs>
                <linearGradient id="g" x1="0" y1="0" x2="1" y2="0">
                  <stop offset="0" stop-color="#ff0000"/>
                  <stop offset="100%" stop-color="#0000ff" stop-opacity="0.5"/>
                </linearGradient>
                <path id="tri" d="M0 0 L10 0 L5 10 Z" fill="#00ff00"/>
              </defs>
              <g transform="translate(10 20)" opacity="0.5" fill="url(#g)">
                <rect x="0" y="0" width="40" height="20" rx="4"/>
                <circle cx="50" cy="10" r="8" style="fill:#123456;stroke:#ffffff;stroke-width:2"/>
              </g>
              <use href="#tri" x="5" y="6"/>
              <text x="0" y="0">ignored</text>
              <rect x="0" y="0" width="5" height="5" display="none"/>
            </svg>
        """.trimIndent()
        val document = parseSvgDocument(svg)
        assertEquals(SvgViewBox(0f, 0f, 100f, 50f), document.viewBox)
        assertEquals(2f, document.aspectRatio, 0.001f)
        assertEquals(3, document.elements.size)
        assertEquals(1, document.unsupportedCount)

        val rect = document.elements[0] as SvgElement.RectEl
        assertEquals(4f, rect.rx, 0.001f)
        assertEquals(4f, rect.ry, 0.001f) // ry defaults to rx
        assertEquals(10f, rect.transform.e, 0.001f)
        assertEquals(20f, rect.transform.f, 0.001f)
        assertEquals(0.5f, rect.style.opacity, 0.001f)
        assertEquals(SvgPaint.Gradient("g"), rect.style.fill)

        val circle = document.elements[1] as SvgElement.CircleEl
        assertEquals(SvgPaint.Solid(0xFF123456.toInt()), circle.style.fill)
        assertEquals(SvgPaint.Solid(0xFFFFFFFF.toInt()), circle.style.stroke)
        assertEquals(2f, circle.style.strokeWidth, 0.001f)

        val used = document.elements[2] as SvgElement.PathEl
        assertEquals(5f, used.transform.e, 0.001f)
        assertEquals(6f, used.transform.f, 0.001f)
        assertEquals(SvgPaint.Solid(0xFF00FF00.toInt()), used.style.fill)

        val gradient = document.gradients.getValue("g")
        assertFalse(gradient.userSpace)
        assertEquals(2, gradient.stops.size)
        assertEquals(0f, gradient.stops[0].offset, 0.001f)
        assertEquals(0xFFFF0000.toInt(), gradient.stops[0].argb)
        assertEquals(1f, gradient.stops[1].offset, 0.001f)
        assertEquals(0x800000FF.toInt(), gradient.stops[1].argb)
    }

    @Test
    fun svgGradientUserSpaceAndHrefInheritance() {
        val svg = """
            <svg viewBox="0 0 10 10">
              <defs>
                <linearGradient id="base">
                  <stop offset="0" stop-color="#000000"/>
                  <stop offset="1" stop-color="#ffffff"/>
                </linearGradient>
                <linearGradient id="derived" href="#base"
                    gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="10" y2="10"/>
              </defs>
              <rect width="10" height="10" fill="url(#derived)"/>
            </svg>
        """.trimIndent()
        val document = parseSvgDocument(svg)
        val derived = document.gradients.getValue("derived")
        assertTrue(derived.userSpace)
        assertEquals(10f, derived.x2, 0.001f)
        assertEquals(2, derived.stops.size) // inherited stops
    }

    @Test
    fun svgTextOnlyAndNonSvgFailSpecifically() {
        try {
            parseSvgDocument(
                "<svg viewBox=\"0 0 10 10\"><text>hello</text></svg>"
            )
            fail("expected unsupported feature")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.UNSUPPORTED_FEATURE, e.kind)
            assertTrue(e.message!!.contains("text"))
        }
        try {
            parseSvgDocument("<html><body/></html>")
            fail("expected unsupported format")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.UNSUPPORTED_FORMAT, e.kind)
        }
    }

    // ---- TIFF ---------------------------------------------------------------

    /** Minimal classic-TIFF builder for fixtures (strip layout). */
    private fun buildTiff(
        width: Int,
        height: Int,
        samplesPerPixel: Int,
        bitsPerSample: Int,
        photometric: Int,
        compression: Int = 1,
        strips: List<ByteArray>,
        rowsPerStrip: Int = height,
        planar: Int = 1,
        predictor: Int = 1,
        orientation: Int = 1,
        colorMap: IntArray? = null,
        bigEndian: Boolean = false
    ): ByteArray {
        // tag -> (type, values); type 3=SHORT, 4=LONG.
        val entries = sortedMapOf<Int, Pair<Int, LongArray>>()
        entries[256] = 4 to longArrayOf(width.toLong())
        entries[257] = 4 to longArrayOf(height.toLong())
        entries[258] = 3 to LongArray(samplesPerPixel) { bitsPerSample.toLong() }
        entries[259] = 3 to longArrayOf(compression.toLong())
        entries[262] = 3 to longArrayOf(photometric.toLong())
        entries[273] = 4 to LongArray(strips.size) // filled below
        entries[274] = 3 to longArrayOf(orientation.toLong())
        entries[277] = 3 to longArrayOf(samplesPerPixel.toLong())
        entries[278] = 4 to longArrayOf(rowsPerStrip.toLong())
        entries[279] = 4 to strips.map { it.size.toLong() }.toLongArray()
        entries[284] = 3 to longArrayOf(planar.toLong())
        if (predictor != 1) entries[317] = 3 to longArrayOf(predictor.toLong())
        if (colorMap != null) {
            entries[320] = 3 to colorMap.map { it.toLong() }.toLongArray()
        }

        fun typeSize(type: Int) = if (type == 3) 2 else 4
        val ifdSize = 2 + entries.size * 12 + 4
        var externalSize = 0
        for ((_, typeAndValues) in entries) {
            val total = typeAndValues.second.size * typeSize(typeAndValues.first)
            if (total > 4) externalSize += total + (total % 2)
        }
        val stripDataStart = 8 + ifdSize + externalSize
        var stripOffset = stripDataStart
        val stripOffsets = strips.map { strip ->
            val at = stripOffset
            stripOffset += strip.size
            at.toLong()
        }
        entries[273] = 4 to stripOffsets.toLongArray()

        val bytes = ByteArray(stripOffset)
        fun put16(offset: Int, value: Int) {
            if (bigEndian) {
                bytes[offset] = (value ushr 8).toByte()
                bytes[offset + 1] = value.toByte()
            } else {
                bytes[offset] = value.toByte()
                bytes[offset + 1] = (value ushr 8).toByte()
            }
        }
        fun put32(offset: Int, value: Long) {
            for (i in 0..3) {
                val shift = if (bigEndian) (3 - i) * 8 else i * 8
                bytes[offset + i] = (value ushr shift).toByte()
            }
        }
        bytes[0] = if (bigEndian) 'M'.code.toByte() else 'I'.code.toByte()
        bytes[1] = bytes[0]
        put16(2, 42)
        put32(4, 8)
        put16(8, entries.size)
        var externalAt = 8 + ifdSize
        entries.entries.forEachIndexed { index, (tag, typeAndValues) ->
            val (type, values) = typeAndValues
            val at = 8 + 2 + index * 12
            put16(at, tag)
            put16(at + 2, type)
            put32(at + 4, values.size.toLong())
            val total = values.size * typeSize(type)
            val valueAt = if (total <= 4) {
                at + 8
            } else {
                val allocated = externalAt
                externalAt += total + (total % 2)
                put32(at + 8, allocated.toLong())
                allocated
            }
            values.forEachIndexed { i, value ->
                if (type == 3) {
                    put16(valueAt + i * 2, value.toInt())
                } else {
                    put32(valueAt + i * 4, value)
                }
            }
        }
        put32(8 + 2 + entries.size * 12, 0)
        strips.forEachIndexed { index, strip ->
            strip.copyInto(bytes, stripOffsets[index].toInt())
        }
        return bytes
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun tiffUncompressedRgb() {
        val strip = byteArrayOf(
            255.toByte(), 0, 0, 0, 255.toByte(), 0,
            0, 0, 255.toByte(), 255.toByte(), 255.toByte(), 0
        )
        val image = decodeTiff(
            buildTiff(2, 2, 3, 8, photometric = 2, strips = listOf(strip))
        )
        assertEquals(2, image.width)
        assertEquals(2, image.height)
        assertFalse(image.hasAlpha)
        assertEquals(
            listOf(
                argb(255, 255, 0, 0), argb(255, 0, 255, 0),
                argb(255, 0, 0, 255), argb(255, 255, 255, 0)
            ),
            image.pixels.toList()
        )
    }

    @Test
    fun tiffRgbaGrayAndPhotometricZero() {
        val rgba = decodeTiff(
            buildTiff(
                1, 1, 4, 8, photometric = 2,
                strips = listOf(byteArrayOf(10, 20, 30, 128.toByte()))
            )
        )
        assertTrue(rgba.hasAlpha)
        assertEquals(argb(128, 10, 20, 30), rgba.pixels[0])

        val inverted = decodeTiff(
            buildTiff(
                2, 1, 1, 8, photometric = 0,
                strips = listOf(byteArrayOf(0, 255.toByte()))
            )
        )
        assertEquals(argb(255, 255, 255, 255), inverted.pixels[0])
        assertEquals(argb(255, 0, 0, 0), inverted.pixels[1])
    }

    @Test
    fun tiffSixteenBitAndBigEndian() {
        // 16-bit gray, little endian: 0xFFFF -> 255, 0x8000 -> 128.
        val strip = byteArrayOf(
            0xFF.toByte(), 0xFF.toByte(), 0x00, 0x80.toByte()
        )
        val image = decodeTiff(
            buildTiff(2, 1, 1, 16, photometric = 1, strips = listOf(strip))
        )
        assertEquals(argb(255, 255, 255, 255), image.pixels[0])
        assertEquals(argb(255, 128, 128, 128), image.pixels[1])

        val bigEndian = decodeTiff(
            buildTiff(
                1, 1, 3, 8, photometric = 2,
                strips = listOf(byteArrayOf(1, 2, 3)),
                bigEndian = true
            )
        )
        assertEquals(argb(255, 1, 2, 3), bigEndian.pixels[0])
    }

    @Test
    fun tiffPackBits() {
        // Direct PackBits: literal run, repeat run, no-op.
        val packed = byteArrayOf(
            2, 10, 20, 30, // copy 3
            0xFD.toByte(), 7, // repeat 7 four times (-3)
            0x80.toByte() // no-op
        )
        assertEquals(
            listOf<Byte>(10, 20, 30, 7, 7, 7, 7),
            decodePackBits(packed, 0, packed.size, 7).toList()
        )
        // Gray 4x1 all 7s, PackBits repeat.
        val image = decodeTiff(
            buildTiff(
                4, 1, 1, 8, photometric = 1, compression = 32773,
                strips = listOf(byteArrayOf(0xFD.toByte(), 7))
            )
        )
        assertTrue(image.pixels.all { it == argb(255, 7, 7, 7) })
    }

    @Test
    fun tiffPalettePlanarPredictorAndMultiStrip() {
        val palette = decodeTiff(
            buildTiff(
                2, 1, 1, 8, photometric = 3,
                strips = listOf(byteArrayOf(0, 1)),
                colorMap = intArrayOf(65535, 0, 0, 65535, 0, 0)
            )
        )
        assertEquals(argb(255, 255, 0, 0), palette.pixels[0])
        assertEquals(argb(255, 0, 255, 0), palette.pixels[1])

        val planar = decodeTiff(
            buildTiff(
                2, 1, 3, 8, photometric = 2, planar = 2,
                strips = listOf(
                    byteArrayOf(255.toByte(), 0),
                    byteArrayOf(0, 255.toByte()),
                    byteArrayOf(0, 0)
                )
            )
        )
        assertEquals(argb(255, 255, 0, 0), planar.pixels[0])
        assertEquals(argb(255, 0, 255, 0), planar.pixels[1])

        val predictor = decodeTiff(
            buildTiff(
                2, 1, 3, 8, photometric = 2, predictor = 2,
                strips = listOf(byteArrayOf(10, 20, 30, 5, 5, 5))
            )
        )
        assertEquals(argb(255, 10, 20, 30), predictor.pixels[0])
        assertEquals(argb(255, 15, 25, 35), predictor.pixels[1])

        val multiStrip = decodeTiff(
            buildTiff(
                1, 2, 3, 8, photometric = 2, rowsPerStrip = 1,
                strips = listOf(
                    byteArrayOf(255.toByte(), 0, 0),
                    byteArrayOf(0, 0, 255.toByte())
                )
            )
        )
        assertEquals(argb(255, 255, 0, 0), multiStrip.pixels[0])
        assertEquals(argb(255, 0, 0, 255), multiStrip.pixels[1])
    }

    @Test
    fun tiffDownsampleAndOrientation() {
        val image = decodeTiff(
            buildTiff(
                4, 1, 1, 8, photometric = 1, orientation = 6,
                strips = listOf(byteArrayOf(10, 20, 30, 40))
            ),
            maxDimension = 2
        )
        assertEquals(2, image.width)
        assertEquals(4, image.sourceWidth)
        assertEquals(6, image.orientation)
        assertEquals(argb(255, 10, 10, 10), image.pixels[0])
        assertEquals(argb(255, 30, 30, 30), image.pixels[1])
    }

    @Test
    fun tiffUnsupportedAndCorruptAreSpecific() {
        try {
            decodeTiff(
                buildTiff(
                    1, 1, 3, 8, photometric = 2, compression = 5,
                    strips = listOf(byteArrayOf(0, 0, 0))
                )
            )
            fail("expected LZW unsupported")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.UNSUPPORTED_FEATURE, e.kind)
            assertTrue(e.message!!.contains("LZW"))
        }
        try {
            decodeTiff(
                buildTiff(
                    1, 1, 4, 8, photometric = 5,
                    strips = listOf(byteArrayOf(0, 0, 0, 0))
                )
            )
            fail("expected CMYK unsupported")
        } catch (e: ImageDecodeException) {
            assertTrue(e.message!!.contains("CMYK"))
        }
        try {
            // Strip claims 3 bytes but the file is cut short.
            val full = buildTiff(
                2, 2, 3, 8, photometric = 2,
                strips = listOf(ByteArray(12))
            )
            decodeTiff(full.copyOf(full.size - 6))
            fail("expected corrupt")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.CORRUPT, e.kind)
        }
        try {
            decodeTiff(byteArrayOf(0x49, 0x49, 0x2B, 0x00, 8, 0, 0, 0, 0, 0, 0, 0))
            fail("expected BigTIFF unsupported")
        } catch (e: ImageDecodeException) {
            assertEquals(ImageDecodeErrorKind.UNSUPPORTED_FEATURE, e.kind)
            assertTrue(e.message!!.contains("BigTIFF"))
        }
    }
}
