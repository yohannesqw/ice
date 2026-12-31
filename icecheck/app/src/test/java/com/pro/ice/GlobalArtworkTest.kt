package com.pro.ice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Global Custom Default Artwork (v2.8) pure-logic tests. */
class GlobalArtworkTest {

    // ---- Priority matrix -------------------------------------------------

    @Test
    fun manualAlwaysWins() {
        for (retrieved in listOf(true, false)) {
            for (global in listOf(true, false)) {
                assertEquals(
                    ArtworkSourceKind.Manual,
                    resolveArtworkSource(hasManual = true, hasRetrieved = retrieved, hasGlobal = global)
                )
            }
        }
    }

    @Test
    fun retrievedBeatsGlobal() {
        assertEquals(
            ArtworkSourceKind.Retrieved,
            resolveArtworkSource(hasManual = false, hasRetrieved = true, hasGlobal = true)
        )
        assertEquals(
            ArtworkSourceKind.Retrieved,
            resolveArtworkSource(hasManual = false, hasRetrieved = true, hasGlobal = false)
        )
    }

    @Test
    fun globalOnlyFillsGaps() {
        assertEquals(
            ArtworkSourceKind.Global,
            resolveArtworkSource(hasManual = false, hasRetrieved = false, hasGlobal = true)
        )
    }

    @Test
    fun missingEverythingFallsBackToTransparent() {
        // hasGlobal is false when the stored file is missing/corrupt.
        assertEquals(
            ArtworkSourceKind.Transparent,
            resolveArtworkSource(hasManual = false, hasRetrieved = false, hasGlobal = false)
        )
    }

    @Test
    fun regressionRealArtworkNeverResolvesToFallback() {
        // v2.8.1 regression guard for "artworks stopped showing": any song
        // with manual or retrieved artwork must resolve to that artwork,
        // never to the global image or the transparent fallback.
        for (global in listOf(true, false)) {
            assertEquals(
                ArtworkSourceKind.Manual,
                resolveArtworkSource(hasManual = true, hasRetrieved = false, hasGlobal = global)
            )
            assertEquals(
                ArtworkSourceKind.Retrieved,
                resolveArtworkSource(hasManual = false, hasRetrieved = true, hasGlobal = global)
            )
        }
        // Only a genuine gap with no global image is transparent.
        assertEquals(
            ArtworkSourceKind.Transparent,
            resolveArtworkSource(hasManual = false, hasRetrieved = false, hasGlobal = false)
        )
    }

    // ---- Display-mode crop math ------------------------------------------

    @Test
    fun fitKeepsWholeImage() {
        val rect = globalArtworkCropRect(1600, 900, 500, 500, GlobalArtworkDisplayMode.Fit)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(0f, rect.top, 0.01f)
        assertEquals(1600f, rect.right, 0.01f)
        assertEquals(900f, rect.bottom, 0.01f)
    }

    @Test
    fun centerCropWideSourceIntoSquare() {
        val rect = globalArtworkCropRect(1600, 900, 500, 500, GlobalArtworkDisplayMode.CenterCrop)
        assertEquals(900f, rect.width, 0.01f)
        assertEquals(900f, rect.height, 0.01f)
        assertEquals(350f, rect.left, 0.01f)
        assertEquals(0f, rect.top, 0.01f)
    }

    @Test
    fun centerCropTallSourceIntoSquare() {
        val rect = globalArtworkCropRect(900, 1600, 500, 500, GlobalArtworkDisplayMode.CenterCrop)
        assertEquals(900f, rect.width, 0.01f)
        assertEquals(900f, rect.height, 0.01f)
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(350f, rect.top, 0.01f)
    }

    @Test
    fun fillAnchorsTopForTallSource() {
        val rect = globalArtworkCropRect(900, 1600, 500, 500, GlobalArtworkDisplayMode.Fill)
        assertEquals(0f, rect.top, 0.01f)
        assertEquals(900f, rect.bottom, 0.01f)
        // Fill and Center Crop genuinely differ for tall images.
        val centered = globalArtworkCropRect(900, 1600, 500, 500, GlobalArtworkDisplayMode.CenterCrop)
        assertTrue(rect.top != centered.top)
    }

    @Test
    fun cropPreservesFrameAspectWithoutDistortion() {
        for (mode in listOf(GlobalArtworkDisplayMode.Fill, GlobalArtworkDisplayMode.CenterCrop)) {
            val rect = globalArtworkCropRect(2000, 1200, 800, 600, mode)
            assertEquals(800f / 600f, rect.width / rect.height, 0.001f)
            val rect2 = globalArtworkCropRect(1200, 2000, 600, 800, mode)
            assertEquals(600f / 800f, rect2.width / rect2.height, 0.001f)
        }
    }

    @Test
    fun squareSourceNeedsNoCrop() {
        val rect = globalArtworkCropRect(1024, 1024, 512, 512, GlobalArtworkDisplayMode.CenterCrop)
        assertEquals(1024f, rect.width, 0.01f)
        assertEquals(1024f, rect.height, 0.01f)
    }

    // ---- Downscale / sampling ---------------------------------------------

    @Test
    fun downscaleHugeImageTo1024() {
        assertEquals(1024 to 576, downscaleTarget(8000, 4500, 1024))
        assertEquals(576 to 1024, downscaleTarget(4500, 8000, 1024))
        assertEquals(1024 to 1024, downscaleTarget(4000, 4000, 1024))
    }

    @Test
    fun downscaleLeavesSmallImageAlone() {
        assertEquals(800 to 600, downscaleTarget(800, 600, 1024))
        assertEquals(1024 to 10, downscaleTarget(1024, 10, 1024))
    }

    @Test
    fun downscalePanoramaKeepsAspect() {
        val (w, h) = downscaleTarget(20000, 500, 1024)
        assertEquals(1024, w)
        assertEquals(26, h)
    }

    @Test
    fun sampleSizePowersOfTwo() {
        assertEquals(1, artworkSampleSize(512, 512, 512))
        assertEquals(4, artworkSampleSize(2048, 2048, 512))
        assertEquals(8, artworkSampleSize(4096, 4096, 512))
        assertEquals(1, artworkSampleSize(100, 4000, 512))
    }

    // ---- Config serialization ----------------------------------------------

    @Test
    fun configRoundTrip() {
        val config = GlobalArtworkConfig(
            fileName = "global_default.img",
            version = 123456789L,
            mode = GlobalArtworkDisplayMode.Fit,
            cornerRadiusDp = 24f
        )
        assertEquals(config, GlobalArtworkConfig.parse(config.serialize()))
        assertTrue(config.isConfigured)
    }

    @Test
    fun configDefaultsAndGarbage() {
        assertEquals(GlobalArtworkConfig.DEFAULT, GlobalArtworkConfig.parse(null))
        assertEquals(GlobalArtworkConfig.DEFAULT, GlobalArtworkConfig.parse(""))
        assertEquals(GlobalArtworkConfig.DEFAULT, GlobalArtworkConfig.parse("garbage"))
        assertEquals(GlobalArtworkConfig.DEFAULT, GlobalArtworkConfig.parse("v9|a|1|Fit|2"))
        assertFalse(GlobalArtworkConfig.DEFAULT.isConfigured)
        // Removed state: options kept, not configured.
        val removed = GlobalArtworkConfig(
            fileName = null, version = 0L,
            mode = GlobalArtworkDisplayMode.Fill, cornerRadiusDp = 12f
        )
        val parsed = GlobalArtworkConfig.parse(removed.serialize())
        assertEquals(removed, parsed)
        assertFalse(parsed.isConfigured)
        // Corner radius is clamped on parse.
        val wild = GlobalArtworkConfig.parse("v1|global_default.img|7|CenterCrop|999")
        assertEquals(64f, wild.cornerRadiusDp, 0.01f)
    }

    @Test
    fun displayModeParse() {
        assertEquals(GlobalArtworkDisplayMode.Fill, GlobalArtworkDisplayMode.parse("Fill"))
        assertEquals(GlobalArtworkDisplayMode.Fit, GlobalArtworkDisplayMode.parse("Fit"))
        assertEquals(
            GlobalArtworkDisplayMode.CenterCrop,
            GlobalArtworkDisplayMode.parse("CenterCrop")
        )
        assertEquals(
            GlobalArtworkDisplayMode.CenterCrop,
            GlobalArtworkDisplayMode.parse(null)
        )
        assertEquals(
            GlobalArtworkDisplayMode.CenterCrop,
            GlobalArtworkDisplayMode.parse("bogus")
        )
    }

    // ---- Palette / cache key separation -------------------------------------

    @Test
    fun globalPaletteKeySeparateFromAlbum() {
        val albumKey = paletteCacheKey(42L, 7L, "content://media/albumart/42")
        val globalKey = paletteKeyForSource(ArtworkSourceKind.Global, albumKey, 999L)
        assertEquals("global-artwork:999", globalKey)
        assertTrue(globalKey != albumKey)
        // Real artwork sources keep their per-album key.
        for (source in listOf(
            ArtworkSourceKind.Manual,
            ArtworkSourceKind.Retrieved,
            ArtworkSourceKind.Transparent
        )) {
            assertEquals(albumKey, paletteKeyForSource(source, albumKey, 999L))
        }
        // Changing the global image changes only the global key.
        assertTrue(
            globalPaletteCacheKey(1L) != globalPaletteCacheKey(2L)
        )
    }

    @Test
    fun bitmapCacheKeyIncludesVersionAndSize() {
        assertTrue(globalBitmapCacheKey(1L, 256) != globalBitmapCacheKey(2L, 256))
        assertTrue(globalBitmapCacheKey(1L, 256) != globalBitmapCacheKey(1L, 512))
        assertEquals(globalBitmapCacheKey(5L, 256), globalBitmapCacheKey(5L, 256))
    }

    // ---- Supported formats ---------------------------------------------------

    @Test
    fun supportedMimeTypes() {
        assertTrue(isSupportedGlobalArtworkMime("image/jpeg"))
        assertTrue(isSupportedGlobalArtworkMime("image/png"))
        assertTrue(isSupportedGlobalArtworkMime("image/webp"))
        assertTrue(isSupportedGlobalArtworkMime("IMAGE/JPEG"))
        // Modern phone photos and other decodable formats are accepted;
        // the stored copy is re-encoded, so the source format is free.
        assertTrue(isSupportedGlobalArtworkMime("image/gif"))
        assertTrue(isSupportedGlobalArtworkMime("image/bmp"))
        assertTrue(isSupportedGlobalArtworkMime("image/heic"))
        assertTrue(isSupportedGlobalArtworkMime("image/heif"))
        assertTrue(isSupportedGlobalArtworkMime("image/avif"))
        assertFalse(isSupportedGlobalArtworkMime("application/pdf"))
        // v2.10: SVG and TIFF have real subset decoders in ICE.
        assertTrue(isSupportedGlobalArtworkMime("image/svg+xml"))
        assertTrue(isSupportedGlobalArtworkMime("image/tiff"))
    }

    @Test
    fun mimeNormalizationAndGenericTypes() {
        assertEquals("image/jpeg", normalizeArtworkMime(" IMAGE/JPEG "))
        assertEquals("image/jpeg", normalizeArtworkMime("image/jpeg; charset=binary"))
        assertEquals(null, normalizeArtworkMime(null))
        assertEquals(null, normalizeArtworkMime("  "))
        // Missing/generic types must not reject a decodable image; the
        // decoder, not the reported type, decides acceptance.
        assertTrue(isSupportedGlobalArtworkMime(null))
        assertTrue(isSupportedGlobalArtworkMime(""))
        assertTrue(isSupportedGlobalArtworkMime("application/octet-stream"))
        assertTrue(isSupportedGlobalArtworkMime("image/*"))
        assertTrue(isSupportedGlobalArtworkMime("image/heic; charset=binary"))
    }

    private fun hexBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun sniffRealImageBytes() {
        // Real 2x2 images generated per format (headers + full payload).
        val jpeg = hexBytes(
            "ffd8ffe000104a46494600010100000100010000ffdb00430008060607060508" +
                "070707090909080a0c140d0c0b0b0c1912130f141d1a1f1e1d1a1c1c20242e27" +
                "20222c231c1c2837292c30313434341f27393d38323c2e333432ffdb00430109" +
                "0909090c0b0c180d0d1832211c21323232323232323232323232323232323232" +
                "3232323232323232323232323232323232323232323232323232323232323232" +
                "3232323232323232323232ffc00011080002000203012200021101031101ffc4" +
                "001f0000010501010101010100000000000000000102030405060708090a0bff" +
                "c400b5100002010303020403050504040000017d010203000411051221314106" +
                "13516107227114328191a1082342b1c11552d1f02433627282090a161718191a" +
                "25262728292a3435363738393a434445464748494a535455565758595a636465" +
                "666768696a737475767778797a838485868788898a92939495969798999aa2a3" +
                "a4a5a6a7a8a9aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8" +
                "d9dae1e2e3e4e5e6e7e8e9eaf1f2f3f4f5f6f7f8f9faffc4001f010003010101" +
                "010101010101000000000000000102030405060708090a0bffc400b511000201" +
                "0204040304070504040001027700010203110405213106124151076171132232" +
                "8108144291a1b1c109233352f0156272d10a162434e125f11718191a26272829" +
                "2a35363738393a434445464748494a535455565758595a636465666768696a73" +
                "7475767778797a838485868788898a92939495969798999aa2a3a4a5a6a7a8a9" +
                "aab2b3b4b5b6b7b8b9bac2c3c4c5c6c7c8c9cad2d3d4d5d6d7d8d9dae2e3e4e5" +
                "e6e7e8e9eaf2f3f4f5f6f7f8f9faffda000c03010002110311003f00e428a28a" +
                "f14fd30fffd9"
        )
        assertEquals("image/jpeg", sniffArtworkFormat(jpeg))
        assertEquals(
            "image/png",
            sniffArtworkFormat(
                hexBytes(
                    "89504e470d0a1a0a0000000d4948445200000002000000020802000000" +
                        "fdd49a730000001649444154789c633c2127c7c0c0c0c4c0c0c0c0c00" +
                        "0000d0401087d71ca660000000049454e44ae426082"
                )
            )
        )
        assertEquals(
            "image/webp",
            sniffArtworkFormat(
                hexBytes(
                    "524946463a00000057454250565038202e000000b001009d012a020002" +
                        "0001402625a00274ba0004300000fef1dc8ff80dd7c5b4cbffbd82ffdd" +
                        "82ffdd82ffdd82ff5b0000"
                )
            )
        )
        assertEquals(
            "image/gif",
            sniffArtworkFormat(
                hexBytes(
                    "47494638376102000200810000c81e1e0000000000000000002c000000" +
                        "0002000200000806000108041010003b"
                )
            )
        )
        assertEquals(
            "image/bmp",
            sniffArtworkFormat(
                hexBytes(
                    "424d460000000000000036000000280000000200000002000000010018" +
                        "000000000010000000c40e0000c40e000000000000000000001e1ec81e" +
                        "1ec800001e1ec81e1ec80000"
                )
            )
        )
        // ISO-BMFF brands: HEIC camera photo and AVIF.
        assertEquals(
            "image/heic",
            sniffArtworkFormat(hexBytes("0000001866747970686569630000000068656963"))
        )
        assertEquals(
            "image/heif",
            sniffArtworkFormat(hexBytes("00000018667479706d696631000000006d696631"))
        )
        assertEquals(
            "image/avif",
            sniffArtworkFormat(hexBytes("0000002066747970617669660000000061766966"))
        )
        // v2.10 additions: TIFF and SVG sniffing.
        assertEquals(
            "image/tiff",
            sniffArtworkFormat(hexBytes("49492a0008000000"))
        )
        assertEquals(
            "image/tiff",
            sniffArtworkFormat(hexBytes("4d4d002a00000008"))
        )
        assertEquals(
            "image/svg+xml",
            sniffArtworkFormat(
                "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()
            )
        )
        // Non-images and truncated data are unrecognized, not crashes.
        assertEquals(null, sniffArtworkFormat("%PDF-1.7".toByteArray()))
        assertEquals(null, sniffArtworkFormat(ByteArray(0)))
        assertEquals(null, sniffArtworkFormat(byteArrayOf(0xFF.toByte())))
    }
}
