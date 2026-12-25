package com.eratw.port.android.market

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MarketZip] 数据区边界与 `compressedSize`（u32）定向回归。
 *
 * 旧实现用 `dataStart + entry.compressedSize.toInt()` 算 `dataEnd`：当中央目录 `compressedSize`
 * 是 `0x80000000` / `0xFFFFFFFF` 时 `toInt()` 翻负值，`dataEnd > zip.size` 闸失效，随后
 * `Inflater.setInput` 抛未包装的 `IllegalArgumentException`，逃逸 `MarketZip.Reject` 封闭契约。
 */
class MarketZipBoundsTest {

    @Test
    fun `正常 STORE 与 DEFLATE 条目照常解出`() {
        val dir = tempDir("ok")
        try {
            val a = Payload("files/a.txt", "hello".toByteArray(), method = METHOD_STORE)
            val b = Payload("files/b.txt", "hello world".toByteArray(), method = METHOD_DEFLATE)
            val zip = File(dir, "in.zip").apply { writeBytes(buildZip(listOf(a, b))) }
            val out = File(dir, "out")
            val result = MarketZip.extract(zip, out)
            assertEquals(16L, result.totalBytes)
            assertEquals("hello", File(out, "files/a.txt").readText())
            assertEquals("hello world", File(out, "files/b.txt").readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `中央目录压缩尺寸 0xFFFFFFFF 溢出翻负时折 MarketZip Reject 而非裸异常`() {
        val err = extractFailureOf(compressedSize = U32_MAX)
        assertTrue("期望 MarketZip.Reject，实际 $err", err is MarketZip.Reject)
        assertEquals(MarketRejectCodes.EXTRACT_FAILED, (err as MarketZip.Reject).code)
    }

    @Test
    fun `中央目录压缩尺寸 0x80000000 越 Int 正界时折 MarketZip Reject 而非裸异常`() {
        val err = extractFailureOf(compressedSize = INT_OVERFLOW_U32)
        assertTrue("期望 MarketZip.Reject，实际 $err", err is MarketZip.Reject)
        assertEquals(MarketRejectCodes.EXTRACT_FAILED, (err as MarketZip.Reject).code)
    }

    @Test
    fun `本地头压缩尺寸越界截断时折 MarketZip Reject`() {
        val err = extractFailureOf(compressedSize = 4096L)
        assertTrue("期望 MarketZip.Reject，实际 $err", err is MarketZip.Reject)
        assertEquals(MarketRejectCodes.EXTRACT_FAILED, (err as MarketZip.Reject).code)
    }

    private fun extractFailureOf(compressedSize: Long): Throwable? {
        val dir = tempDir("bad")
        return try {
            val body = "x".toByteArray()
            val payload = Payload("files/a.txt", body, method = METHOD_DEFLATE).let { base ->
                base.copy(centralCompressed = compressedSize, localCompressed = compressedSize)
            }
            val zip = File(dir, "bad.zip").apply { writeBytes(buildZip(listOf(payload))) }
            runCatching { MarketZip.extract(zip, File(dir, "out")) }.exceptionOrNull()
        } finally {
            dir.deleteRecursively()
        }
    }

    private data class Payload(
        val name: String,
        val raw: ByteArray,
        val method: Int,
        val compressed: ByteArray = if (method == METHOD_DEFLATE) deflateRaw(raw) else raw,
        val declaredSize: Long = raw.size.toLong(),
        val centralCompressed: Long = compressed.size.toLong(),
        val localCompressed: Long = centralCompressed,
    )

    private fun buildZip(entries: List<Payload>): ByteArray {
        val out = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        for (e in entries) {
            offsets += out.size()
            val nameBytes = e.name.toByteArray(Charsets.UTF_8)
            out.write(le32(LOCAL_SIG))
            out.write(le16(VERSION_NEEDED))
            out.write(le16(0)) // flags
            out.write(le16(e.method))
            out.write(le16(0)) // time
            out.write(le16(DOS_DATE))
            out.write(le32(crc32(e.raw)))
            out.write(le32(e.localCompressed))
            out.write(le32(e.declaredSize))
            out.write(le16(nameBytes.size))
            out.write(le16(0)) // extra len
            out.write(nameBytes)
            out.write(e.compressed)
        }
        val cdOffset = out.size()
        for ((i, e) in entries.withIndex()) {
            val nameBytes = e.name.toByteArray(Charsets.UTF_8)
            out.write(le32(CENTRAL_SIG))
            out.write(le16(VERSION_NEEDED))
            out.write(le16(VERSION_NEEDED))
            out.write(le16(0))
            out.write(le16(e.method))
            out.write(le16(0))
            out.write(le16(DOS_DATE))
            out.write(le32(crc32(e.raw)))
            out.write(le32(e.centralCompressed))
            out.write(le32(e.declaredSize))
            out.write(le16(nameBytes.size))
            out.write(le16(0))
            out.write(le16(0))
            out.write(le16(0))
            out.write(le16(0))
            out.write(le32(0)) // external attrs
            out.write(le32(offsets[i].toLong()))
            out.write(nameBytes)
        }
        val cdSize = out.size() - cdOffset
        out.write(le32(EOCD_SIG))
        out.write(le16(0))
        out.write(le16(0))
        out.write(le16(entries.size))
        out.write(le16(entries.size))
        out.write(le32(cdSize.toLong()))
        out.write(le32(cdOffset.toLong()))
        out.write(le16(0))
        return out.toByteArray()
    }

    private fun le16(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun le32(v: Long): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun crc32(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    private fun tempDir(tag: String): File =
        kotlin.io.path.createTempDirectory("market-zip-bounds-$tag").toFile()

    private companion object {
        const val LOCAL_SIG = 0x04034B50L
        const val CENTRAL_SIG = 0x02014B50L
        const val EOCD_SIG = 0x06054B50L
        const val VERSION_NEEDED = 20
        const val DOS_DATE = 0x21
        const val METHOD_STORE = 0
        const val METHOD_DEFLATE = 8
        const val U32_MAX = 0xFFFFFFFFL
        const val INT_OVERFLOW_U32 = 0x80000000L
    }
}

private fun deflateRaw(raw: ByteArray): ByteArray {
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
    return try {
        deflater.setInput(raw)
        deflater.finish()
        val buf = ByteArray(256)
        val out = ByteArrayOutputStream()
        while (!deflater.finished()) {
            out.write(buf, 0, deflater.deflate(buf))
        }
        out.toByteArray()
    } finally {
        deflater.end()
    }
}
