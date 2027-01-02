package com.openvm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Structural invariants of the repo-root manifest.json — the public catalog
 * the app fetches (schema 1). Mirrors tools/manifest_check.py so CI fails at
 * the unit-test stage when a catalog push breaks the asset-naming contract:
 *
 *  - tag == "v" + version, version is plain X.Y.Z
 *  - filename == "openvm-<id>-aarch64-<version>.tar.gz"
 *  - url == "https://github.com/glimmora/OpenVM/releases/download/<tag>/<filename>"
 *  - sha256 is 64 lowercase hex chars and unique
 *  - size_bytes > 0, arch == "aarch64", distro/desktop present
 *  - ids and distro/desktop combos are unique
 */
class ManifestImageInvariantsTest {

    private val manifestFile: File = run {
        val rootDir = File(System.getProperty("user.dir") ?: ".")
            .let { if (it.name == "app") it.parentFile ?: it else it }
        File(rootDir, "manifest.json")
    }

    private val manifest by lazy { ContainerImageCatalog.parse(manifestFile.readText()) }

    @Test
    fun manifestExistsAndCarriesThePublishedCatalogSize() {
        assertTrue("manifest.json must exist at ${manifestFile.absolutePath}", manifestFile.isFile)
        // The catalog only grows: every "Build container images" /
        // "Build desktop variants" run appends entries (59 at the v6 wave,
        // more once desktop variants are published), so pin the baseline
        // floor instead of an exact count.
        assertTrue(
            "Public catalog must carry at least the 59 v6-wave images (got ${manifest.images.size})",
            manifest.images.size >= 59
        )
        assertEquals(1, manifest.schema)
    }

    @Test
    fun everyEntryHasRequiredKeysAndTypes() {
        for (image in manifest.images) {
            val where = "${image.distro}/${image.desktop}"
            assertTrue("id must be present for $where", image.id.isNotBlank())
            assertTrue("distro must be present for ${image.id}", image.distro.isNotBlank())
            assertTrue("desktop must be present for ${image.id}", image.desktop.isNotBlank())
            assertTrue("filename must be present for ${image.id}", image.filename.isNotBlank())
            assertTrue("size_bytes must be > 0 for $where", image.sizeBytes > 0)
            assertTrue("arch must be aarch64 for $where", image.arch == "aarch64")
        }
    }

    @Test
    fun tagMatchesVersionPrefix() {
        for (image in manifest.images) {
            assertEquals(
                "tag must be v+version for ${image.id}",
                "v${image.version}",
                image.tag
            )
            assertTrue(
                "version must be plain X.Y.Z for ${image.id}, got ${image.version}",
                Regex("""^\d+\.\d+\.\d+$""").matches(image.version)
            )
        }
    }

    @Test
    fun filenameFollowsAssetNamingContract() {
        for (image in manifest.images) {
            assertEquals(
                "filename must follow openvm-<id>-aarch64-<version>.tar.gz for ${image.id}",
                "openvm-${image.id}-aarch64-${image.version}.tar.gz",
                image.filename
            )
        }
    }

    @Test
    fun urlPointsAtThePublicReleaseAsset() {
        for (image in manifest.images) {
            assertEquals(
                "url must be the public release asset for ${image.id}",
                "https://github.com/glimmora/OpenVM/releases/download/" +
                    "${image.tag}/${image.filename}",
                image.url
            )
        }
    }

    @Test
    fun sha256IsLowercaseHexAndUnique() {
        val seen = mutableSetOf<String>()
        for (image in manifest.images) {
            assertTrue(
                "sha256 must be 64 lowercase hex chars for ${image.id}, got ${image.sha256}",
                Regex("^[0-9a-f]{64}$").matches(image.sha256)
            )
            assertTrue(
                "sha256 must be unique for ${image.id} (duplicate of another image)",
                seen.add(image.sha256)
            )
        }
    }

    @Test
    fun idsAndCombosAreUnique() {
        val ids = manifest.images.map { it.id }
        assertEquals(
            "catalog ids must be unique",
            ids.size,
            ids.toSet().size
        )
        val combos = manifest.images.map {
            "${it.normalizedDistro}/${ContainerImageCatalog.catalogDesktopId(it.desktop)}"
        }
        assertEquals(
            "one catalog entry per distro/desktop combo",
            combos.size,
            combos.toSet().size
        )
    }

    @Test
    fun catalogIsPublicAndUnencrypted() {
        for (image in manifest.images) {
            assertTrue(
                "public catalog ships .tar.gz only for ${image.id}",
                image.filename.endsWith(".tar.gz") && image.url.endsWith(".tar.gz")
            )
            assertTrue(
                "public catalog must not carry encrypted (.plbk) metadata for ${image.id}",
                !image.hasEncryptedVariant
            )
        }
    }

    @Test
    fun everyPublishedComboResolvesViaSelectImage() {
        // Feature-2 matrix: every catalog combo must be selectable end-to-end
        // (exact distro + desktop match), and the distro list stays stable.
        for (image in manifest.images) {
            val selected = ContainerImageCatalog.selectImage(
                manifest,
                preferredDistro = image.distro,
                preferredDesktop = image.desktop,
                preferredArch = "aarch64"
            )
            assertEquals(image.normalizedDistro, selected.normalizedDistro)
            assertEquals(image.normalizedDesktop, selected.normalizedDesktop)
        }
        assertTrue(ContainerImageCatalog.availableDistroIds(manifest, "aarch64").isNotEmpty())
    }

    @Test
    fun ubuntuXfceSelectionResolvesThePublishedV101Asset() {
        // ubuntu-xfce is published at 1.0.1 (most combos at 1.0.0) — the
        // per-combo resolution must return exactly that entry, not a global
        // "latest" pin or a different ubuntu image.
        val selected = ContainerImageCatalog.selectImage(
            manifest,
            preferredDistro = "ubuntu",
            preferredDesktop = "xfce4",
            preferredArch = "aarch64"
        )
        val ubuntuXfce = manifest.images.first { it.id == "ubuntu-xfce" }
        assertEquals("1.0.1", selected.version)
        assertEquals("v1.0.1", selected.tag)
        assertEquals(ubuntuXfce.sha256, selected.sha256)
        assertEquals(ubuntuXfce.url, selected.url)
    }
}
