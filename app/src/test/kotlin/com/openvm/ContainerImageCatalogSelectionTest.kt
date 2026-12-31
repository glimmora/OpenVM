package com.openvm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Image selection rules in [ContainerImageCatalog]: semver filtering (numeric,
 * not lexicographic), exact-combo requirement, arch fallback and hidden-filter
 * defense in depth.
 */
class ContainerImageCatalogSelectionTest {

    private fun image(
        id: String,
        distro: String,
        desktop: String,
        version: String,
        arch: String = "aarch64"
    ): ContainerImageCatalog.Image = ContainerImageCatalog.Image(
        id = id,
        version = version,
        tag = "v${version.removePrefix("v")}",
        filename = "$id.tar.gz",
        url = "https://example/$id.tar.gz",
        sha256 = "0",
        sizeBytes = 10,
        arch = arch,
        distro = distro,
        desktop = desktop,
        notes = ""
    )

    @Test
    fun versionRankIsNumericNotLexicographic() {
        // "1.0.10" must beat "1.0.9" — string comparison would pick 1.0.9.
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("deb-9", "debian", "xfce", "1.0.9"),
                image("deb-10", "debian", "xfce", "1.0.10")
            ),
            manifestUrl = null
        )
        val selected = ContainerImageCatalog.selectImage(
            manifest, preferredDistro = "debian", preferredDesktop = "xfce4", preferredArch = "aarch64"
        )
        assertEquals("1.0.10", selected.version)
    }

    @Test
    fun versionRankHandlesVPrefixAndBuildSuffixes() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("deb-a", "debian", "xfce", "v1.0.2"),
                image("deb-b", "debian", "xfce", "1.0.3-rc1"),
                image("deb-c", "debian", "xfce", "1.0.2+build7")
            ),
            manifestUrl = null
        )
        val selected = ContainerImageCatalog.selectImage(
            manifest, preferredDistro = "debian", preferredDesktop = "xfce4", preferredArch = "aarch64"
        )
        assertEquals("1.0.3-rc1", selected.version)
    }

    @Test
    fun unpublishedComboThrowsActionableError() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(image("deb-xfce", "debian", "xfce", "1.0.0")),
            manifestUrl = null
        )
        val error = try {
            ContainerImageCatalog.selectImage(
                manifest, preferredDistro = "debian", preferredDesktop = "kde", preferredArch = "aarch64"
            )
            null
        } catch (e: Exception) {
            e
        }
        assertTrue(error?.message.orEmpty().contains("No published image for debian + kde"))
        assertTrue(error?.message.orEmpty().contains("Build container images"))
    }

    @Test
    fun noPreferencePicksHighestVersionOverall() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("deb", "debian", "xfce", "1.2.0"),
                image("alp", "alpine", "lxqt", "1.3.0"),
                image("fed", "fedora", "mate", "1.1.0")
            ),
            manifestUrl = null
        )
        val selected = ContainerImageCatalog.selectImage(
            manifest, preferredDistro = null, preferredDesktop = null, preferredArch = "aarch64"
        )
        assertEquals("1.3.0", selected.version)
        assertEquals("alpine", selected.normalizedDistro)
    }

    @Test
    fun archMismatchFallsBackToWholeCatalogInsteadOfThrowing() {
        // Device arch has no images → selectImage still resolves one (install
        // will fail later at runtime, but the picker must not crash).
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("x86", "debian", "xfce", "1.0.0", arch = "x86_64")
            ),
            manifestUrl = null
        )
        assertTrue(
            ContainerImageCatalog.imagesForDevice(manifest, preferredArch = "aarch64").isEmpty()
        )
        val selected = ContainerImageCatalog.selectImage(
            manifest, preferredDistro = "debian", preferredDesktop = "xfce4", preferredArch = "aarch64"
        )
        assertEquals("x86", selected.id)
    }

    @Test
    fun imagesForDeviceFiltersHiddenCombosButKeepsOtherDesktopsOfSameDistro() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("d-xfce", "debian", "xfce", "1.0.0"),
                image("d-mate", "debian", "mate", "1.0.0"),
                image("u-xfce", "ubuntu", "xfce", "1.0.0")
            ),
            manifestUrl = null,
            hiddenCombos = setOf("debian/mate")
        )
        val ids = ContainerImageCatalog.imagesForDevice(manifest, preferredArch = "aarch64")
            .map { it.id }
            .toSet()
        assertTrue("debian/mate must be filtered", "d-mate" !in ids)
        assertTrue("debian/xfce must stay", "d-xfce" in ids)
        assertTrue("ubuntu/xfce must stay", "u-xfce" in ids)
    }

    @Test
    fun hiddenDistroFilteringIsNormalizationInsensitive() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("d", "Debian", "xfce", "1.0.0"),
                image("u", "Ubuntu", "xfce", "1.0.0")
            ),
            manifestUrl = null,
            hiddenDistros = setOf("debian")
        )
        val ids = ContainerImageCatalog.imagesForDevice(manifest, preferredArch = "aarch64")
            .map { it.id }
        assertEquals(listOf("u"), ids)
        assertTrue(ContainerImageCatalog.isDistroHidden(manifest, "Debian GNU/Linux"))
    }

    @Test
    fun availableDistroIdsAreDedupedAndPickerOrdered() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("a1", "archlinux", "xfce", "1.0.0"),
                image("d1", "debian", "mate", "1.0.0"),
                image("d2", "Debian", "xfce", "1.0.1"),
                image("f1", "fedora", "xfce", "1.0.0"),
                image("k1", "kali", "xfce", "1.0.0"),
                image("a2", "alpine", "lxqt", "1.0.0"),
                image("u1", "ubuntu", "xfce", "1.0.0")
            ),
            manifestUrl = null
        )
        // debian, ubuntu, fedora, kali, alpine, archlinux — unknown ids sort last.
        assertEquals(
            listOf("debian", "ubuntu", "fedora", "kali", "alpine", "archlinux"),
            ContainerImageCatalog.availableDistroIds(manifest, preferredArch = "aarch64")
        )
    }

    @Test
    fun availableDesktopIdsOrderRealDesktopsBeforeMinimal() {
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = null,
            images = listOf(
                image("m", "debian", "minimal", "1.0.0"),
                image("k", "debian", "kde", "1.0.0"),
                image("x", "debian", "xfce", "1.0.0"),
                image("l", "debian", "lxqt", "1.0.0")
            ),
            manifestUrl = null
        )
        assertEquals(
            listOf("xfce4", "lxqt", "kde", "none"),
            ContainerImageCatalog.availableDesktopIds(manifest, "debian", preferredArch = "aarch64")
        )
    }

    @Test
    fun parseSkipsMalformedArrayEntriesAndDefaultsSchema() {
        val json = """
            {
              "images": [
                "just-a-string",
                42,
                null,
                {"id": "ok", "url": "https://example/ok.tar.gz", "distro": "debian", "desktop": "xfce"}
              ]
            }
        """.trimIndent()
        val manifest = ContainerImageCatalog.parse(json)
        assertEquals(1, manifest.schema)
        assertEquals(1, manifest.images.size)
        assertEquals("ok", manifest.images.single().id)
        assertNull(manifest.latest)
        assertNull(manifest.manifestUrl)
        assertTrue(manifest.hiddenDistros.isEmpty())
        assertTrue(manifest.hiddenCombos.isEmpty())
    }

    @Test
    fun parseDefaultsMissingImageFields() {
        val json = """
            {
              "schema": 1,
              "images": [
                {"url": "https://example/minimal-entry.tar.gz"}
              ]
            }
        """.trimIndent()
        val img = ContainerImageCatalog.parse(json).images.single()
        assertEquals("default", img.id)
        assertEquals("0.0.0", img.version)
        assertEquals("v0.0.0", img.tag)
        assertEquals("minimal-entry.tar.gz", img.filename)
        assertEquals("", img.sha256)
        assertEquals(0L, img.sizeBytes)
        assertEquals("aarch64", img.arch)
        assertEquals("", img.notes)
        assertFalse(img.hasEncryptedVariant)
    }

    @Test
    fun parseReadsEncryptedUrlFromFlatLegacyKey() {
        val json = """
            {
              "schema": 1,
              "images": [
                {
                  "id": "e",
                  "url": "https://example/e.tar.gz",
                  "distro": "debian",
                  "desktop": "xfce",
                  "encrypted_url": "http://example/e.plbk",
                  "encrypted_sha256": "enc-sha",
                  "encrypted_size_bytes": 42,
                  "encrypted_filename": "e.plbk"
                }
              ]
            }
        """.trimIndent()
        val img = ContainerImageCatalog.parse(json).images.single()
        assertTrue(img.hasEncryptedVariant)
        // Flat http:// encrypted URL is upgraded like the plain one.
        assertEquals("https://example/e.plbk", img.encryptedUrl)
        assertEquals("enc-sha", img.encryptedSha256)
        assertEquals(42L, img.encryptedSizeBytes)
        assertEquals("e.plbk", img.encryptedFilename)
        // Default resolution still prefers the unencrypted archive.
        assertEquals("https://example/e.tar.gz", img.resolveForDownload(false).url)
        assertEquals("https://example/e.plbk", img.resolveForDownload(true).url)
        assertEquals(img, img.resolveForDownload(true).unencryptedFallback)
    }

    @Test
    fun comboKeyNormalizesDistroAndCatalogDesktopIds() {
        assertEquals("debian/xfce", ContainerImageCatalog.comboKey("Debian", "xfce4"))
        assertEquals("debian/xfce", ContainerImageCatalog.comboKey("debian", "XFCE"))
        assertEquals("opensuse-tumbleweed/mate", ContainerImageCatalog.comboKey("openSUSE Tumbleweed", "mate"))
        // No separator or blank sides → no key (never hides anything).
        assertEquals("", ContainerImageCatalog.normalizeComboKey("debian"))
        assertEquals("", ContainerImageCatalog.normalizeComboKey("debian/"))
        assertEquals("", ContainerImageCatalog.normalizeComboKey("/mate"))
    }

    @Test
    fun manifestJsonRoundTripViaCacheSnapshotKeepsFilters() {
        // The offline cache snapshot must survive a parse round trip —
        // see [manifestCacheJson].
        val manifest = ContainerImageCatalog.Manifest(
            schema = 1,
            latest = "v1.0.1",
            images = listOf(
                image("d-xfce", "debian", "xfce", "1.0.0"),
                image("d-mate", "debian", "mate", "1.0.0")
            ),
            manifestUrl = "https://example.com/manifest.json",
            hiddenDistros = setOf("ubuntu"),
            hiddenCombos = setOf("debian/mate")
        )
        val reparsed = ContainerImageCatalog.parse(manifestCacheJson(manifest).toString())
        assertEquals(1, reparsed.schema)
        assertEquals(2, reparsed.images.size)
        assertEquals(setOf("ubuntu"), reparsed.hiddenDistros)
        assertEquals(setOf("debian/mate"), reparsed.hiddenCombos)
        assertEquals(
            listOf("d-xfce"),
            ContainerImageCatalog.imagesForDevice(reparsed, preferredArch = "aarch64").map { it.id }
        )
    }

    @Test
    fun catalogImageJsonRoundTripPreservesInstallFields() {
        val original = ContainerImageCatalog.Image(
            id = "debian-xfce",
            version = "1.0.1",
            tag = "v1.0.1",
            filename = "openvm-debian-xfce-aarch64-1.0.1.tar.gz",
            url = "https://github.com/glimmora/OpenVM/releases/download/v1.0.1/openvm-debian-xfce-aarch64-1.0.1.tar.gz",
            sha256 = "a".repeat(64),
            sizeBytes = 684114791L,
            arch = "aarch64",
            distro = "debian",
            desktop = "xfce",
            notes = "golden"
        )
        val restored = catalogImageFromJson(JSONObject(catalogImageToJson(original).toString()))
        assertEquals(original.id, restored?.id)
        assertEquals(original.version, restored?.version)
        assertEquals(original.tag, restored?.tag)
        assertEquals(original.filename, restored?.filename)
        assertEquals(original.url, restored?.url)
        assertEquals(original.sha256, restored?.sha256)
        assertEquals(original.sizeBytes, restored?.sizeBytes)
        assertEquals(original.arch, restored?.arch)
        assertEquals(original.distro, restored?.distro)
        assertEquals(original.desktop, restored?.desktop)
    }

    @Test
    fun catalogImageFromJsonRejectsMissingUrlAndDefaultsTag() {
        assertNull(catalogImageFromJson(JSONObject().put("id", "no-url")))
        val noTag = catalogImageFromJson(
            JSONObject()
                .put("url", "https://example/x.tar.gz")
                .put("version", "2.1.0")
        )
        assertEquals("v2.1.0", noTag?.tag)
        assertEquals("x.tar.gz", noTag?.filename)
    }
}
