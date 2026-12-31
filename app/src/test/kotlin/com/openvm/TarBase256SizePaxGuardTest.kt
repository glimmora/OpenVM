package com.openvm

import com.openvm.util.TarHardlinkSafeExtract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * GNU base-256 size fields and header-payload bomb guards in the pure-JVM
 * safe extractor ([TarHardlinkSafeExtract]).
 */
class TarBase256SizePaxGuardTest {

    private val twoMiB = 2 * 1024 * 1024

    @Test
    fun base256SizeMemberExtractsWithFullPayload() {
        val payload = ByteArray(700) { 'A'.code.toByte() }
        val bos = ByteArrayOutputStream()
        writeMember(bos, "big.img", '0', payload, sizeBase256(payload.size.toLong()))
        val passwd = "root:x:0:0:root:/root:/bin/sh\n".toByteArray()
        writeMember(bos, "etc/passwd", '0', passwd, sizeOctal(passwd.size.toLong()))
        finishArchive(bos)

        val out = createTempDirectory("tar-b256").toFile()
        try {
            TarHardlinkSafeExtract.extractStream(ByteArrayInputStream(bos.toByteArray()), out)
            val big = File(out, "big.img")
            val etc = File(out, "etc/passwd")
            assertTrue("base-256 sized member must exist", big.isFile)
            assertEquals("size must be honored, not parsed as 0", 700L, big.length())
            assertTrue(payload.contentEquals(big.readBytes()))
            // A misparsed size would desync the stream and lose this member.
            assertTrue(etc.isFile)
            assertEquals(
                "root:x:0:0:root:/root:/bin/sh\n",
                etc.readText()
            )
        } finally {
            out.deleteRecursively()
        }
    }

    @Test
    fun base256HardlinkSizeFieldDoesNotDesyncFollowers() {
        // A hardlink member whose (normally zero) size field is base-256 encoded
        // and non-zero must still consume its payload bytes, or every member
        // after it is misread.
        val content = "hardlink-payload\n".toByteArray()
        val bos = ByteArrayOutputStream()
        writeMember(bos, "usr/bin/perl", '0', content, sizeOctal(content.size.toLong()))
        writeMember(
            bos, "usr/bin/perl5", '1', ByteArray(0),
            sizeBase256(512L), linkname = "usr/bin/perl"
        )
        // 512 filler bytes: the payload the lying hardlink size field claims.
        bos.write(ByteArray(512))
        writeMember(bos, "etc/issue", '0', "regression\n".toByteArray(), sizeOctal(11L))
        finishArchive(bos)

        val out = createTempDirectory("tar-b256-hl").toFile()
        try {
            TarHardlinkSafeExtract.extractStream(ByteArrayInputStream(bos.toByteArray()), out)
            assertTrue(File(out, "usr/bin/perl").isFile)
            assertEquals("hardlink-payload\n", File(out, "usr/bin/perl5").readText())
            assertEquals("regression\n", File(out, "etc/issue").readText())
        } finally {
            out.deleteRecursively()
        }
    }

    @Test
    fun oversizedGnuLongNameRecordIsSkippedNotAllocated() {
        val bos = ByteArrayOutputStream()
        // 'L' record claiming 2 MiB (> 1 MiB cap) with the payload fully present.
        writeMember(
            bos, "./@LongLink", 'L',
            ByteArray(twoMiB) { 'x'.code.toByte() },
            sizeOctal(twoMiB.toLong())
        )
        val passwd = "root:x:0:0\n".toByteArray()
        writeMember(bos, "etc/passwd", '0', passwd, sizeOctal(passwd.size.toLong()))
        finishArchive(bos)

        val out = createTempDirectory("tar-L-bomb").toFile()
        try {
            val count = TarHardlinkSafeExtract.extractStream(
                ByteArrayInputStream(bos.toByteArray()), out
            )
            // The bomb record is dropped (never applied as a member name) and the
            // stream stays aligned: the following member extracts normally.
            assertTrue(count >= 1)
            assertEquals("root:x:0:0\n", File(out, "etc/passwd").readText())
            assertFalse(
                "no 2 MiB garbage filename member may be created",
                out.listFiles()!!.any { it.name.length > 260 }
            )
        } finally {
            out.deleteRecursively()
        }
    }

    @Test
    fun giantHeaderPayloadClaimWithShortStreamTerminatesWithoutAllocation() {
        val bos = ByteArrayOutputStream()
        // Claim 1.5 GiB of long-name payload but end the stream right after the
        // header. Before the guard this tried a 1.5 GiB ByteArray allocation.
        writeMember(bos, "./@LongLink", 'L', ByteArray(0), sizeOctal(1610612736L))
        // no payload, no further members, no end blocks

        val out = createTempDirectory("tar-L-short").toFile()
        try {
            val count = TarHardlinkSafeExtract.extractStream(
                ByteArrayInputStream(bos.toByteArray()), out
            )
            assertEquals("nothing may be extracted from a lying header", 0, count)
            assertFalse(File(out, "@LongLink").exists())
        } finally {
            out.deleteRecursively()
        }
    }

    @Test
    fun oversizedPaxRecordIsDroppedAndNextMemberSurvives() {
        val bos = ByteArrayOutputStream()
        writeMember(
            bos, "pax-header", 'x',
            ByteArray(twoMiB) { 'p'.code.toByte() },
            sizeOctal(twoMiB.toLong())
        )
        writeMember(
            bos, "etc/decoy.txt", '0', "decoy\n".toByteArray(),
            sizeOctal(6L)
        )
        finishArchive(bos)

        val out = createTempDirectory("tar-pax-bomb").toFile()
        try {
            TarHardlinkSafeExtract.extractStream(ByteArrayInputStream(bos.toByteArray()), out)
            assertEquals("decoy\n", File(out, "etc/decoy.txt").readText())
        } finally {
            out.deleteRecursively()
        }
    }

    @Test
    fun smallPaxPathRecordStillAppliesToNextMember() {
        val record = "25 path=etc/from-pax.txt\n"
        val bos = ByteArrayOutputStream()
        writeMember(
            bos, "pax-header", 'x', record.toByteArray(),
            sizeOctal(record.length.toLong())
        )
        // The size field must cover the full payload ("via-pax\n" is 8 bytes) —
        // the extractor honors the header size, so a short field would silently
        // drop the trailing newline into the block padding.
        writeMember(
            bos, "etc/decoy.txt", '0', "via-pax\n".toByteArray(),
            sizeOctal(8L)
        )
        finishArchive(bos)

        val out = createTempDirectory("tar-pax-ok").toFile()
        try {
            TarHardlinkSafeExtract.extractStream(ByteArrayInputStream(bos.toByteArray()), out)
            assertEquals(
                "a legit small pax path record must still rename the next member",
                "via-pax\n",
                File(out, "etc/from-pax.txt").readText()
            )
        } finally {
            out.deleteRecursively()
        }
    }

    // ── ustar writer ─────────────────────────────────────────────────────────

    private fun finishArchive(bos: ByteArrayOutputStream) {
        bos.write(ByteArray(512))
        bos.write(ByteArray(512))
    }

    private fun sizeOctal(size: Long): ByteArray {
        val text = size.toString(8).padStart(11, '0') + "\u0000"
        return text.toByteArray(Charsets.US_ASCII)
    }

    /** GNU base-256 encoding (0x80 in byte 0) for values too big for octal. */
    private fun sizeBase256(size: Long): ByteArray {
        val out = ByteArray(12)
        out[0] = (0x80 or ((size ushr 88).toInt() and 0x7F)).toByte()
        for (i in 1 until 12) {
            out[i] = ((size ushr (8 * (11 - i))) and 0xFF).toByte()
        }
        return out
    }

    private fun writeMember(
        out: ByteArrayOutputStream,
        name: String,
        typeflag: Char,
        content: ByteArray,
        sizeField: ByteArray,
        linkname: String = "",
        mode: Int = 0b111_101_101
    ) {
        val header = ByteArray(512)
        fun put(s: String, off: Int, len: Int) {
            val b = s.toByteArray(Charsets.UTF_8)
            System.arraycopy(b, 0, header, off, minOf(b.size, len - 1))
        }
        put(name, 0, 100)
        put((mode and 0x1FF).toString(8).padStart(7, '0'), 100, 8)
        put("0000000", 108, 8)
        put("0000000", 116, 8)
        // size field: octal or base-256 depending on the encoder under test
        System.arraycopy(sizeField, 0, header, 124, minOf(sizeField.size, 12))
        put("00000000000", 136, 12)
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = typeflag.code.toByte()
        put(linkname, 157, 100)
        put("ustar\u0000", 257, 6)
        put("00", 263, 2)
        var sum = 0
        for (b in header) sum += b.toInt().and(0xFF)
        val chk = (sum.toString(8).padStart(6, '0') + "\u0000 ").toByteArray(Charsets.US_ASCII)
        System.arraycopy(chk, 0, header, 148, minOf(chk.size, 8))
        out.write(header)
        if (content.isNotEmpty()) {
            out.write(content)
            val pad = (512 - (content.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
    }
}
