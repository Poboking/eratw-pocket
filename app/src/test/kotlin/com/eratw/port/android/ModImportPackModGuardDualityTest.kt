package com.eratw.port.android

import com.kotera.port.core.compile.PatchCompiler
import com.kotera.port.core.loader.BootMetadata
import com.kotera.port.core.proc.FuncMeta
import com.kotera.port.platform.storage.ModStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `pack-mod` 产出 ↔ [ModZipGuard] 接受：对偶契约的 app 侧半段。
 *
 * ## 为什么要两段接力（而不是同进程 A/B）
 *
 * `pack-mod` 的实现是 `tools:modgen` 的 `internal object PackMod`/`PackModZip`，`:app` 的测试源集
 * 看不见；`ModZipGuard` 又不在 modgen 的测试类路径上。⇒ 契约拆两段，靠**同一份 zip 字节**焊住：
 *
 * - modgen 侧 `tools/modgen/src/test/kotlin/com/eratw/port/modgen/PackModGuardDualityTest.kt`
 *   真跑 `PackMod.runCli` 出包，把条目数/单条目/总量/压缩比/重名对照**从 [ModZipGuard] 源码现场解析**
 *   出的 `MAX_*` 常量，并断言产出的 sha256 == [REAL_PACK_FIXTURE_SHA256]；
 * - 本类（app 侧）内嵌同一份字节（[REAL_PACK_FIXTURE_B64]），真走 [ModZip.unpack] 与真
 *   [ModImportController.import] 导入成功。
 *
 * 两侧都绿 = 「pack-mod 产出的正常包必被 guard 接受并完整导入」成立；任一侧判据漂移（pack 产物
 * 形态变了 / guard 收紧到误杀正常包）都会让对偶用例红。
 *
 * ## 边界与拒收
 *
 * - 边界（任务书口径：500 条目 / 单条目 7 MiB / 总量 30 MiB / 压缩比近 110）不得误杀；
 * - 超限（条目数 / 单条目 / 总量 / 压缩比 / 重名）必拒，拒因经 [ModZipGuard.rejectMessage] 在
 *   ZH/EN/JA 三语文案里点名；
 * - 至少一条走真导入路径，证明闸拒折成 STORAGE 失败面且盘上零半套。
 */
class ModImportPackModGuardDualityTest {

    // ------------------------------------------------------------------
    // 1. 真 pack-mod 产出字节：guard 接受 + 真导入成功（两段接力焊点）
    // ------------------------------------------------------------------

    @Test
    fun `真pack产出字节——sha256与pack侧一致且条目形态完整`() {
        val bytes = realPackFixture()

        assertEquals(
            "夹具字节漂移：必须与 modgen 侧 PackModGuardDualityTest.PACKED_FIXTURE_SHA256 相同",
            REAL_PACK_FIXTURE_SHA256,
            sha256Hex(bytes),
        )
        // modgen 侧同一份字节是 3 条目：main.ERB + 骨架自带 .assets/README.txt + pack-mod 元数据。
        val names = ModZip.entryNames(bytes)
        assertEquals("pack-mod 合同：3 条目（源/资源/元数据）", 3, names.size)
        assertTrue("源条目应为模块根下的 main.ERB：$names", REAL_PACK_SOURCE_ENTRY in names)
        assertTrue("资源条目应带模块 PACKAGE_ID 前缀：$names", "$PACKAGE_ID.assets/README.txt" in names)
        assertTrue("pack-mod 应写元数据条目：$names", names.any { it == "eratw-pack.json" })
        val entries = ModZip.unpack(bytes)
        assertEquals("只有 1 条 .ERB 命中导入筛选", 1, entries.size)
        assertEquals(REAL_PACK_SOURCE_ENTRY, entries[0].name)
        assertArrayEquals(
            "源字节原样解出",
            PATCH_SOURCE.toByteArray(Charsets.UTF_8),
            entries[0].bytes,
        )
    }

    @Test
    fun `真pack产出字节——真导入成功且资源重挂到目标包`() {
        val tmp = Files.createTempDirectory("eratw-dualcontract").toFile()
        val controller = controllerIn(tmp)

        val detail = imported(controller.import(listOf(PickedModFile("eratw-mymod-pack.ZIP", realPackFixture()))))

        val packageId = detail.patchFileName.removeSuffix(ModPackageInventory.MODULE_EXTENSION)
        assertTrue("目标 packageId 由导入端派生：$packageId", packageId.startsWith("kojo-"))
        assertEquals("骨架自带 1 条资源应全部导入", 1, detail.resourceEntryCount)
        val assets = File(File(File(tmp, "mods"), "rt2"), "$packageId.assets")
        assertTrue("资源目录应落在目标包名下：$assets", assets.isDirectory)
        assertTrue("骨架 README 应重挂到目标包：$assets", File(assets, "README.txt").isFile)
        val residue = File(File(tmp, "mods"), "rt2").list()?.filter { it.contains(".tmp-") || it.contains(".bak-") }
        assertTrue("临时/备份目录不得残留：$residue", residue.isNullOrEmpty())
    }

    // ------------------------------------------------------------------
    // 2. 边界包：不误杀（口径同任务书 ①500 条目 / ②单条目 7MiB / ③总量 30MiB / ④压缩比近 110）
    // ------------------------------------------------------------------

    @Test
    fun `边界包500条目——不被条目数闸误杀且全部读出`() {
        val entries = ArrayList<String>()
        entries += REAL_PACK_SOURCE_ENTRY
        repeat(BOUNDARY_ENTRY_COUNT - 1) { index -> entries += "src/f%03d.ERB".format(index) }
        val zip = packContractZip(entries.map { it to "RETURN 0\n".toByteArray(Charsets.UTF_8) })

        val unpacked = ModZip.unpack(zip)

        assertEquals("500 条目 < 上限 ${ModZipGuard.MAX_ENTRIES}，必须全放行", BOUNDARY_ENTRY_COUNT, unpacked.size)
        assertEquals("条目名不得被改写", BOUNDARY_ENTRY_COUNT, ModZip.entryNames(zip).size)
    }

    @Test
    fun `边界包单条目7MiB——不被单条目闸误杀`() {
        // 7 MiB < 8 MiB 上限；用高熵字节，避免顺带触发压缩比闸（那是另一道判据）。
        val payload = randomBytes(7 * 1024 * 1024, seed = 41L)
        val zip = packContractZip(listOf("big.ERB" to payload))

        val entries = ModZip.unpack(zip)

        assertEquals(1, entries.size)
        assertEquals("7 MiB 条目应原样解出", payload.size, entries[0].bytes.size)
        assertArrayEquals("字节原样", payload, entries[0].bytes)
    }

    @Test
    fun `边界包总量30MiB——不被总量闸误杀`() {
        // 30 MiB < 32 MiB 上限；随机字节 ⇒ 压缩比约 1，专门把「总量闸」与「压缩比闸」分开验。
        val chunk = randomBytes(6 * 1024 * 1024, seed = 42L)
        val zip = packContractZip((0 until 5).map { "part$it.ERB" to chunk })

        val entries = ModZip.unpack(zip)

        assertEquals(5, entries.size)
        assertEquals("总解压 30 MiB 应全部放行", 30L * 1024 * 1024, entries.sumOf { it.bytes.size.toLong() })
    }

    @Test
    fun `边界包压缩比接近上限110——不被压缩比闸误杀`() {
        // 高压缩比但未越线：1.5 MiB 里每 256 字节只有一个随机字节，其余全零 ⇒ ratio 量级在 100 上下。
        // 压缩比闸门槛是总解压 > 1 MiB，本样本恰好越过门槛，所以这条用例真的压在闸边缘上。
        val payload = highRatioPayload(sizeBytes = 1536 * 1024, noisePeriod = 256, seed = 43L)
        val zip = packContractZip(listOf("highratio.ERB" to payload))
        val ratio = payload.size.toLong() / zip.size.toLong()

        assertTrue(
            "压缩比样本应贴近闸上限（实测 $ratio，上限 ${ModZipGuard.MAX_COMPRESSION_RATIO}）",
            ratio > 90L,
        )
        assertTrue("构造样本必须仍在 guard 接受范围内：ratio=$ratio", ratio < ModZipGuard.MAX_COMPRESSION_RATIO)
        val entries = ModZip.unpack(zip)
        assertEquals("高压缩比但未越线的包不得误杀", 1, entries.size)
        assertEquals("解压后字节原样", payload.size, entries[0].bytes.size)
    }

    // ------------------------------------------------------------------
    // 3. 超限包：必拒 + 拒因点名（ZH/EN/JA 三语文案，来自既有键）
    // ------------------------------------------------------------------

    @Test
    fun `超限包条目数——拒因点名且三语文案同源`() {
        val entries = (0 until ModZipGuard.MAX_ENTRIES + 1).map { "g%03d.txt".format(it) to byteArrayOf(1) }
        val rejected = assertRejected(packContractZip(entries), ModZipGuard.Reason.ENTRY_COUNT)
        assertTrue("读数越过上限：${rejected.observed}", rejected.observed > ModZipGuard.MAX_ENTRIES)
        assertTriLingual(rejected, "文件数量超过上限", "too many entries", "エントリ数が上限を超えています")
    }

    @Test
    fun `超限包单条目——拒因点名且三语文案同源`() {
        val overLimit = randomBytes(ModZipGuard.MAX_ENTRY_BYTES.toInt() + 1024, seed = 44L)
        val rejected = assertRejected(packContractZip(listOf("big.ERB" to overLimit)), ModZipGuard.Reason.ENTRY_SIZE)
        assertEquals("拒因要点名越界条目：${rejected.entryName}", "big.ERB", rejected.entryName)
        assertTriLingual(rejected, "解压后超过大小限制", "over the size limit after unpacking", "展開後に上限を超えています")
    }

    @Test
    fun `超限包总量——拒因点名且三语文案同源`() {
        val chunk = randomBytes((6.5 * 1024 * 1024).toInt(), seed = 45L)
        // 条目数按总闸推导，不写死 5：D4 把 ARCHIVE_TOTAL_BYTES 从 32 抬到 64 MiB 后，
        // 固定 5×6.5=32.5 MiB 的夹具不再越限，这条用例会因「没被拒」而失败。按上限推导后，
        // 将来调总闸（升或降）这条用例都仍然真的越限。
        val parts = (ModZipGuard.MAX_TOTAL_BYTES / chunk.size).toInt() + 1
        val zip = packContractZip((0 until parts).map { "part$it.ERB" to chunk })
        val rejected = assertRejected(zip, ModZipGuard.Reason.TOTAL_SIZE)
        assertTrue("读数越过总量上限：${rejected.observed}", rejected.observed > ModZipGuard.MAX_TOTAL_BYTES)
        assertTriLingual(rejected, "总大小超过上限", "over the total size limit", "全体の展開後サイズが上限を超えています")
    }

    @Test
    fun `超限包压缩比——拒因点名且三语文案同源`() {
        val rejected = assertRejected(zeroBombZip("bomb.ERB", 4 * 1024 * 1024), ModZipGuard.Reason.COMPRESSION_RATIO)
        assertTriLingual(rejected, "压缩比例异常", "abnormal compression ratio", "圧縮比率が異常です")
    }

    @Test
    fun `超限包重名——拒因点名且三语文案同源`() {
        val duplicate = corruptEntryName(
            packContractZip(listOf("keep/aaa1.txt" to byteArrayOf(11), "keep/bbb2.txt" to byteArrayOf(22))),
            from = "bbb2.txt",
            to = "aaa1.txt",
        )
        val rejected = assertRejected(duplicate, ModZipGuard.Reason.DUPLICATE_NAME)
        assertEquals("keep/aaa1.txt", rejected.entryName)
        assertTriLingual(rejected, "存在重名文件", "duplicate entries", "同名のエントリがあります")
    }

    // ------------------------------------------------------------------
    // 4. 闸拒走真导入路径：折成 STORAGE 失败面，盘上零半套
    // ------------------------------------------------------------------

    @Test
    fun `闸拒真导入——STORAGE失败面点名拒因且盘上零半套`() {
        val tmp = Files.createTempDirectory("eratw-dualcontract").toFile()
        val controller = controllerIn(tmp)
        val entries = (0 until ModZipGuard.MAX_ENTRIES + 1).map { "h%03d.ERB".format(it) to "RETURN 0\n".toByteArray() }

        val failed = failedOf(controller.import(listOf(PickedModFile("huge-pack.ZIP", packContractZip(entries)))))

        assertEquals(ModImportFailureKind.STORAGE, failed.kind)
        assertTrue("要点名 zip：${failed.message}", failed.message.contains("huge-pack.ZIP"))
        assertTrue("要点名拒因：${failed.message}", failed.message.contains("文件数量超过上限"))
        val leftovers = File(tmp, "mods").walkTopDown().filter { it.isFile }.toList()
        assertTrue("拒导后不得有半套产物：$leftovers", leftovers.isEmpty())
    }

    // ------------------------------------------------------------------
    // 夹具与断言助手
    // ------------------------------------------------------------------

    private fun realPackFixture(): ByteArray = Base64.getDecoder().decode(REAL_PACK_FIXTURE_B64)

    /** pack-mod 同合同造包：条目名排序、1980-01-01 固定时间戳、不写目录条目、BEST_COMPRESSION。 */
    private fun packContractZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.setLevel(java.util.zip.Deflater.BEST_COMPRESSION)
            for ((name, bytes) in entries.sortedBy { it.first }) {
                val entry = ZipEntry(name)
                entry.time = FIXED_ZIP_TIME_MILLIS
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun zeroBombZip(entryName: String, decompressedBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            val chunk = ByteArray(64 * 1024)
            var left = decompressedBytes
            while (left > 0) {
                val count = minOf(left, chunk.size)
                zip.write(chunk, 0, count)
                left -= count
            }
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun randomBytes(count: Int, seed: Long): ByteArray =
        ByteArray(count).also { Random(seed).nextBytes(it) }

    /** 高压缩比但不是「全零炸弹」：每 [noisePeriod] 字节一个随机字节，其余为零。 */
    private fun highRatioPayload(sizeBytes: Int, noisePeriod: Int, seed: Long): ByteArray {
        val bytes = ByteArray(sizeBytes)
        val random = Random(seed)
        var offset = 0
        while (offset < sizeBytes) {
            bytes[offset] = random.nextInt(256).toByte()
            offset += noisePeriod
        }
        return bytes
    }

    /** 与 ModZipGuardTest 同款：把第一次出现的 [from] 等长覆写，造条目重名样本。 */
    private fun corruptEntryName(zipBytes: ByteArray, from: String, to: String): ByteArray {
        val target = from.toByteArray(Charsets.US_ASCII)
        val replacement = to.toByteArray(Charsets.US_ASCII)
        require(target.size == replacement.size) { "等长替换才能不改字节偏移：$from -> $to" }
        val result = zipBytes.copyOf()
        for (offset in 0..result.size - target.size) {
            if (target.indices.all { result[offset + it] == target[it] }) {
                replacement.copyInto(result, offset)
                return result
            }
        }
        throw AssertionError("zip 里找不到待覆写的条目名：$from")
    }

    private fun assertRejected(zip: ByteArray, reason: ModZipGuard.Reason): ModZipGuard.Rejected {
        val rejected = assertThrows(ModZipGuard.Rejected::class.java) { ModZip.unpack(zip) }
        assertEquals("拒因必须是 $reason，实为 ${rejected.reason}", reason, rejected.reason)
        return rejected
    }

    /** 拒因必须在三语文案里各自点名（文案键与 [ModZipGuard.rejectMessage] 的映射同源）。 */
    private fun assertTriLingual(rejected: ModZipGuard.Rejected, zhToken: String, enToken: String, jaToken: String) {
        val zh = ModZipGuard.rejectMessage(ModImportCopy.ZH, "pkg.ZIP", rejected)
        assertTrue("ZH 要点名包名与拒因：$zh", zh.contains("pkg.ZIP") && zh.contains(zhToken))
        val en = ModZipGuard.rejectMessage(ModImportCopy.EN, "pkg.ZIP", rejected)
        assertTrue("EN 要点名 zip 与拒因：$en", en.contains("pkg.ZIP") && en.contains(enToken))
        val ja = ModZipGuard.rejectMessage(ModImportCopy.JA, "pkg.ZIP", rejected)
        assertTrue("JA 要点名 zip 与拒因：$ja", ja.contains("pkg.ZIP") && ja.contains(jaToken))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun controllerIn(tmp: File): ModImportController =
        ModImportController(
            modStore = ModStore(File(tmp, "mods")),
            baseSource = { BaseCompileContext(miniMetadata(), miniBaseCounts(), BASE_SHA, csvDir = null) },
            gameRoot = tmp,
        )

    private fun imported(outcome: ModImportOutcome): ImportedPatchDetail =
        (outcome as? ModImportOutcome.Imported)?.detail
            ?: throw AssertionError("导入应成功，实为 $outcome")

    private fun failedOf(outcome: ModImportOutcome): ModImportOutcome.Failed =
        outcome as? ModImportOutcome.Failed ?: throw AssertionError("导入应失败，实为 $outcome")

    private fun miniMetadata(): BootMetadata {
        val names = listOf("A_ONE", "A_TWO", "A_SUM", "A_DEF")
        val argCounts = mapOf("A_TWO" to 1, "A_DEF" to 3)
        return BootMetadata(
            functions = names.mapIndexed { i, name ->
                FuncMeta(
                    index = i,
                    key = name,
                    name = name,
                    isMethod = name == "A_SUM",
                    argIntCount = argCounts[name] ?: 0,
                    argStrCount = 0,
                    returnsStr = false,
                    defIndex = i,
                    position = "mini.ERB:${i + 1}",
                )
            },
            methodTypes = mapOf("A_SUM" to BootMetadata.MethodType.INT),
        )
    }

    private fun miniBaseCounts(): PatchCompiler.BaseCounts =
        PatchCompiler.BaseCounts(
            instructionCount = 4000,
            functionCount = 4,
            statementCount = 100,
            stringCount = 10,
            longCount = 5,
            exprCount = 20,
        )

    private companion object {
        /** 合成 base sha（64 位小写十六进制）。 */
        const val BASE_SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        /** app 侧模块包源码里的 PACKAGE_ID（= pack-mod 给资源加的前缀）。 */
        const val PACKAGE_ID = "eratw.mymod"

        /** 真 pack-mod 产出里的唯一条目（new-mod 骨架 + 补丁源）。 */
        const val REAL_PACK_SOURCE_ENTRY = "main.ERB"

        /** 边界口径：任务书要求的 500 条目。 */
        const val BOUNDARY_ENTRY_COUNT = 500

        /** 1980-01-01T00:00:00Z，pack-mod 的固定条目时间戳。 */
        const val FIXED_ZIP_TIME_MILLIS = 315532800000L

        /** 可编译的最小补丁源（与其它导入用例同款）。 */
        const val PATCH_SOURCE = "@B_HELLO\nCALL A_ONE(3)\nPRINTL HELLO_PATCH\nRETURN 0\n"

        /** 真 pack-mod 产出的 sha256（与 modgen 侧 PACKED_FIXTURE_SHA256 逐字相同）。 */
        const val REAL_PACK_FIXTURE_SHA256 = "8911c2e160a9329dbeac8efe010978c763930c4e2d2cd05c7357218d6e882b0e"

        /** 真 pack-mod 产出的 zip 字节（两段接力的焊点；改 pack-mod 合同须两侧同步重生成）。 */
        const val REAL_PACK_FIXTURE_B64 =
                "UEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAPAAkAZXJhdHctcGFjay5qc29uVVQFAAGANc4Sq1YqTs5IzU1UsjLUUSpITM5O" +
                "TE/1TFGyUkotSiwp18utzM1PUdJRKkstKs7MzwOKG+gZKtUCAFBLBwhOTLDRNwAAADYAAABQSwMEFAAICAgAAAAhAAAAAAAA" +
                "AAAAAAAAAB0ACQBlcmF0dy5teW1vZC5hc3NldHMvUkVBRE1FLnR4dFVUBQABgDXOEq1bbVNTWbb+nl+xi0/SVxK1e7rmdtlW" +
                "ocRuRkAv0D0zt26VFSFq2pBQSXB0uroqoIEEEgLIe0AI8uYLCSpiSAj8lzb7nJNP8xfus/Y65yQoOnNvTdfUmJycvfba6/VZ" +
                "ay+8IU/kb86+h33B3n8cLlYX0zIZM9491ooTeiYnyzP6erFyNOZwaEuv+AFeEXhZ4L1/HMb/7uv/x2GiUoga797L+LBMT4JK" +
                "v6fnXhO9o42OytwjbWavUn6iTe8bxxm1KqmPP5e5fZk/lLENbW7f2Hom47taoaDF0/riYweWhl2hyAXXRX5Ff5nX9o706RX8" +
                "SOwVX1ZK5UtOTzjsjYRdolIYAyf8qv2zPv1aDsdk7kA+ictCktd/iA7K8prcHBL3gr8Em857Ltz6uucbHDzpqBRS2ptjfXob" +
                "B9W2s3J5DpsJOonnjre1V/wencb/hIy/1JIj2lKGhSEnUvpOolIcF956OSY+RIeM4wkjm9SWViAceTSml9KOnmAg4n0QcYa8" +
                "4eBAqMcbFloyoWcKMn8AQka+hGO4sMVwdXEaRMAWuDI2B7WxQ/3ZoJ6ZN97n5dFjnIKfV46WjXezNif0/tEYTgcVOBxCfLKd" +
                "M9jvDZxp6HQ3t7S7nZEHkYZGIYTLJbC13JkzRrEyox8WtdmRSgnampaZpyIw4PefSsz7wBeOhD8iB2IfE7jt8Ye9p1K4530Y" +
                "PkMs1P8HCjK2XX20bQuGlJsakcU0ZHIqnbDv797TjsVn0mZ2P3csh7H1WMYXIC+ZfmHkCsKSPnTP27PEaf3moEykYGQuuXsE" +
                "H9Bml7TlVahCf17Ucu/ow9ABPricTsHfZTplv6SNb8n4PvjRX23Sq5l5fJDDUzL9HqbikOtbcjcthxfIHpSm5fgKTl6NTmCN" +
                "TB5UYySF5kBvKOjrhcGPajNp7fEKW5pMzfDRyCr2Y8bxiPhGtPsuwx7gevCI2vPz39IPtKWW2dNLwzinkd+pHCSMrUHbYEV7" +
                "sLfTFG5XJBjyCnKFay3BHlro0BJPFM1xeTijPRmH91UXJsBdny/Q3O/DpjKdr0YTpKxqad7IrdP2uaPqXAFihJzl0jbcDA5v" +
                "HD3SZncpmDR5+n3CeFSWoxll3NNYQk67lNHmtngb41mMjj23r0ELz3a1+XHbJZe2HRc7PH3eSy3eHr8HfugLBmBcEcU2qNc/" +
                "FjL3VKaHqiNJOboqJ8sQMj8RzL74XlzsuITTdIhL4pzAZohhjj5PwHfbG44IssP4rujsvtDe3NF61d3V7fpWyIN9qI4IqHNA" +
                "+2xv+tIgSHwv6s6frBS39MRzNkyIEMfTE3EKnyN7yuOV437E85kbzVeuNf/gvtnaclbc94bCeAiyP7s7u1qvd5ytcf5to/gV" +
                "UtkUvzkccqQILUFeciIpo4eVw1Vhh+WmJotXPiu459AsYwjWu1oqpyTHZKvTOcVZBhqAGcI+WCEOWAl+d5psiEp5nOJgh+Ag" +
                "DcurPjnSxqaMchlbaOkJZJIP0WR1KUoRLbNHqvf093+IptiKe+56TfbI7fZWwAjEVF1eq46ktdENh7uz83onuVX+oPpyHlvJ" +
                "8hN4pPiIDdpdmQfWiD83d3Zg8+raY31mgdzr7QxZVny9Or3AAfYcXJ4jOJODNpAAKBmMbihrrxQS8BD4l5aNg9T98+fIsNmM" +
                "RTDQFvT0CrImtaeK2FHtVVYvLVTLE+K/f3S5O1x/aoYJJLTsMzg1CJEo2dVgzPB3lQthIHo5h52M7ahMz1pvnojj4UjIF7gT" +
                "dvYq20DEq8s5zjshrzeCnxvOir/fhS00VMqrcqOMr14yloYfvX5/EN9+8dC3D4NPPgw9+TD48sNg9sNgvqHxlG2Ctz+zgxVd" +
                "waaSmcm1dTht6YWpARgfHq6+R7xVVpRUcs2cstddT/jzm2Ev6IRsaj4vJzaZOKKZkd8A2VOo+T2BOwNI25/klk8STR3/+uog" +
                "4Zm7MAhIzAVBkaJPZIg6lVv6ztRrVh7HqtlSvQUglFWXnyJFkJdNPBYXvxd/OH9BcCJgt8IROPlwBsBPWj7lYut33XQ5XU0E" +
                "T6ozx7K4Seu//eZjZ4FXBW+7IEKBuFopDlfKwzaI0d5khWkv8DQ4B7ar8wxttKwcouZqcvd1dXkBgZvVJQdH9OIaeyiCSuZI" +
                "T4wgSuh7q7T6XU6+HjoR8c03OL4drGjTRzZwJBEAefn6oJmw65YnEPCGnP2BO+yIBDhXB8mT0qb5UGjemSMfUBHxJ18rrTzT" +
                "8AkBWLXHH+mGBZBpM2Bl1pibhsY6lbd0tQn97SxothNNt9/b5w1EnEzbghSUTYjWp1s1nrAf7enjanRVLmyTDCbI9+XGnLaa" +
                "rb5IOmzAQRHmee0z7EGbzmvJQW31UB6m8QTwF0eX66+NvQ0ytNxxpVDSCm+0lSf2wbT4rEytVsopLTuMfGPkdk0VkpIqWLT3" +
                "XAEJtRZmIC77In2e/queHiTwh+YW0MCNjh+w459uuOmfP3tv3aDoJwsF5H8Qh7yYKzZNWSoauZxxdADrq2EIGHD/A9qsZoRg" +
                "gE9ta45ym6V4Pjo7r5Xq4jXx0Dkorit1k3TezggV7E2rs3GJ9nZbDifJjJRaxX+ISnG9UpyqZg8gB5xAMAyAYq3sHwy4A55b" +
                "fq+ZW2uhYsAH/HgHANYb+n+bFTKv50GXr9d744FQft34mQ3wJARFIG2fDHKwvAFQue8L+8AjaPwqIr6ee1eCA4EIwY828Vst" +
                "o9tnpXP5Pbe8/mvehyggRuTEJIfH+lSl4m0coFXbWUMdZAxOmzVXOg9BWemMlGztruXTCFvayoaRX9PHdzUcM3qovL668ra6" +
                "NqmS33mF6tT3L/m4Z6DXF3RF7sK3nME7/9TDM9UX29rTfaoW1RNQpFCL84Wd3T+62903m39qab1OcdBSqEA9BbOlgHU4A3vX" +
                "l1aM3Uf4cFLNihFnv9/z8MzH1M4KfzDYD6FHQgNeKCHoH1BOf875x9ucdOgHPGCfku/fyPScPjH8CfVwJNj/5UzzmeRzMATf" +
                "I8G8yWpLCZxYmwIUX5G5BAogC2L83C704rG+PWYdL87wix+Sk3K4GB0V/SFvP+K8KxzxhBAxki8ork+My/Que1J9RLJrBjg1" +
                "VwvC5ZDLaSqYF7aFS9UYKMindkgZC9vG2kvEH5YvF7T11R1BYGOiXBeSNBPJp/TVWS7sCfbkjuT6CKWXlbcAB3RWmOOjsja3" +
                "CoMgW2NDwDJuRLDTWfa3CMholuavXnGWNd5PCtKuQOrVH1OMMRlCbMALy1mLJeN4gQLQxqReRN0Vo0S4kNKLW8wkfgIiNPJ5" +
                "MOmAKOstHOcHOD5h4UDUE6lTjJyErbIA4hXyKGyS5feZYKk4P9PgdDqRVsDRV1/ZWRgflSf8m8IoHaveW8gA0vP4ig/a2KE2" +
                "vlEDArX8H5c5FLF57ZDwN/swoLuRe26MvNCeRfVMHlKtFF7wllgIybGVEtSOT9inUVFcAVx8B91+b0hJIuyNEMYLK+AAW/9C" +
                "FWcVYDbUZv0TS0w4+w5cydFt1D0otiEQco3oIQA2AcfkYOUgJpOz2IWNsHK0ReHEeL8td+YB4CgN4/PraOV4GbVCrX8DjI7A" +
                "OJZCSOQGzWfyTIvH53/YjehdK+N8gUgXn5CDT5e7u7u144ebP934obO5xX3zyo/NHVfcZ4HPbnsG/JRl/nCu7awIAb2qQNTm" +
                "dJ4/d66NssqtYND/RVrujubLbe6WemIUvmgtkkzfqWs7r7e13Wy/3nKCBfWG/cvNzuaOluvtZ0WPJ9Dr6/VEvGG840dau377" +
                "DAy3kTYA7D6Vfrf7L931pBsaTun1UCpaesVKJMcqr50oeUwLcUKWXxJiPcKz6w8CXq9L8ukYhaFXmzpqTjL0zGn0ScDqQFhE" +
                "dYT9maRH2lYPHDUzNoM2AHtsQ6afQeVmglUWxhapTRMwUSgdCJ+sJ0P9Q6S56KF++ASWR2U38h11DJJU2sQXsMYSxji8rTqS" +
                "QgGtoTCdRkUc5wbMUkqOZtmVYLSqG3stGPH7AoJ/4gp1UhYeabMHVsWierFPKbMnh6jbOk5sW/IZpbptP27sHWAFuWJ7ncMh" +
                "UXp6m28DxJh1GFgTt32B3o/rU2/ovo/6cf0Dt2Aid8+0P/xzMOTv7eLn330Hvw6Hnb947nvOogzo95+1l9p9VrKn+x6/MGnB" +
                "aj6hTjt/gbRZnUI/lWKRpXCi5Qcj41Nz1YU4QiHMkhZFvfVFOiM/mdtXJ4X0UKgtIM3pQ9SSlOmkelmh5FQBKqKQmksYz2KM" +
                "47GfVlqUqbfa1Hp1OsrUVBg+Na1Dr7b4KQ4fzVE0ytNXKJ76VJPbQMDA4YSDUTssJVjVHM+VWRjRObBrmkW+hBQI64Rd3T//" +
                "taDu/PACgh7htfl8pbxkRGPq1YRZMxBTfqi852EP0JVLAVH8czcYpH+891EkCZlBufsCEkBxi6iIz8r2OPCiJDH2NqkiVsSx" +
                "ETI7XqRf379GkKwUFsEwbN3IbuBllUtP2E/E1wdfdIY9MA0vN4ZJkcmEiAQjHn+HJxAMC6Rt1QnOsAPioCiVWcGosowsISRE" +
                "AG5WkT+NZk62jc1dUOp5IyZso10KMSrSlHkzTdAhTZRfyyeg89LsJX6GVk8w1HumwTMQuRsMAdxTZgDy7we4DxDXjZ+GvcQY" +
                "ywz2p7+a/pRmn9cTHqAmz6dEqSboDXYF+7yRuxR0G8VvDCipBIhyMIHCgfxZMw6HXlK3EGsL1akVxVG3D1gX/q962wA0L2GG" +
                "srhJteARtXYFoW0y7nBPsN9L9au+QCZOaPH8hT+aDQx6sMcEw6aHUFIFtgQrgpdSIyO+Ky784VuBsEFNP34OP1CQBcitrM9s" +
                "cGtYXxqjvrCyGIJ/1J0mXXDYm9uQx3Ns35aw/ABe3hBBTmV02vgUChiFUpMM606tehzctIH5naSDLHM7aAEyl/ibJxSoffOG" +
                "QsEQf6V0OBD2NhKm5u5dHlVTiVqPgIzvoNNRsEk3WSdKMuI8CVOS2aeEKNVxiMT0SqW4JW5wCGxTnCDQJojJ5ayehUnOYmF1" +
                "/g00ap5TrZXx93p8GNH5To8nopDcrBZbY3xjulaTAvrLWav9f+7cObv5tKjFX2izO5VCkdqodT8hcnyIJlF1nuE3GlWPNqnO" +
                "TN12c93BGClUoUcKbLQZ2wkimTYIKB33hS/7PYF7MNBKYRogn8XGAIlBZqWwJg8fma2m1CoBrpnd6toybNGiaQYaU1MQTBQB" +
                "mtml13eeqa5j0tgfrS5MEEfqCZNXtzAvUJlwMSBjj+TkqLGz6SAvBIM4JouyXj54kRRIdxrIyeN6aYdThmV/Jjgm1JJNkhQS" +
                "KRSH2uikjO+LDlquyq2U1TTTEtFKacPcZ3OQsTHtDBUfZyEpIGQynd1JfABJlrZ588eVcDBwNUQtKZdgMIpgB4clLFx+gg9G" +
                "foYuZVLKT767C98OeZoA1QjawNF2UVLxdUQ1OkFi4KZseQYM00FmVftTuZ7VxFX9fvC6TriXDVRhfbJIAH3saV9m3vWEer0B" +
                "NtszjVySYCuZpos35G/TvEm0LjYyM+xQPSGHU7y9qPNEdyAS8nnD3H4vTiGCsdP7an2UsN1c+REJim6UVaX4xR6QoLh24i6o" +
                "vrJQYUG1WPRMoVJOVaeeyx3YU5JEFYtbDYtxqwm1+LmShJerktPqWyVSnArNLrZFwawRrDPRSc7U9Ypu3PWEvc4bne7Gf7Wj" +
                "ULumUvwwJ9pWuS67fFaGn9n5V0YATZdObHRKS47A1Do1Seq25mRJ/9UR7/SGUQ44r1zvAI7/yf1/bJrYy6gszybhEa0d3Shz" +
                "f7rRDf3uIELiUaf7RlvzFbyTnoBKwcJvlAIn7cKAuVOXvS/5tgr/DznRdcBSUbUukma7bX4f+ZRtwV6uHDTDPqhN71N6az2p" +
                "xissbcdJo23txZaqIUv4yhO6442E8ak/5OvzhB52qwf0naSPf0Pefr+nx9vLAjNbOIpzACAHtANZtLR206XX78NTAg/Uv+3N" +
                "reaD613d6gOVTG3udndHt43OCIUOLmpzg8Z7CtQcnEggKDTKOW1sEzGeyqfSEz03h4da5lhLrbHPOtQOFPjWZ+meXL3Dt8gQ" +
                "GsycG1TErXJK8jJizvQoZPm9vJHLAtSSwghofbl3a8aBMbN9rqgQb5YSK6WSXQ79e8KAIgh7QPowVb9Vrj4qUxhAMP7U8U9z" +
                "9knGoeZN2BaBJ9RyFFBLkzK3aJtarV3wS/AWl7gtza1tf73Z3Xrl2lkC3qGHLZ6HVHafb2v815yEUya33aBajkvYgVyZt/jx" +
                "+vVrN7ubO39wo0Ini7Vd/mrrX/jJ9X6+fIZ5BkO+yENi4FyjCcptsdTjdxwAhTRVZx8dg8KI6yuVu8CNkq74ykWo9TTuSUBW" +
                "HLFVUbeNqkVqwetMg/tnmPbV1s6ubiAzN/16eaDnnjfi7Lje2d7cRrurpx9Hnt/qiJJo6mh+LCRnANb0qaSIND2zKIOYLzDg" +
                "PUFZuXPYGR64Fe4J+W55z1we8PnxGtNpaf7rzS7swTtYgprbMI4O9JmkktK/+dbiX7ikUKdHvPjpZlvzZXfbP7+hAM9UF4+U" +
                "mGHTW6lJikzeR5Xo+ha1SspTVIYg569smMMj6kWzahs7pBLbcgzU2tWFxzK6wDeLNFLBwY8yzVp1PkbjXaWiw5YgPIw+uzta" +
                "8Kn5CgVGqoRRTOQWEZt4NYEaK5tT633plfZ2DSRVL4fomUkTXxWD2t4RandETBPNAcxR7a3SHkKC2VnoVELkeEKoRkG2Fl9Y" +
                "xRuECa6/xEDAkjaFqukV4EBqRKueN5k8JLRRtmAjchACCRytUopWDuKqtfsYlPkr9SWXiioTxa3AOgmspsJghn+VMRBerBSO" +
                "+HyVwroqesybMLZgQQgtk9NWR+RIGcGYBvUSW9S/Tqi5q3Qeh1N5SOgrO8gWkG3XPV//9ZDvji/g8Qvj/Vt7Jed7yjtE+XOE" +
                "J8aJ8PgKP+ey0exql1L8DsAoSiq4PYXm0EDgeuCqx+dHOcw7VKepA4cNCFC9jqoKa4EkufzUtDxFmiMtCWgxbfYD0vP2fQuA" +
                "vAaZxrarmWHq6KRmbNEIcb7xo8hwLxD8W+DqQEA5yDWeWyMrVsvpPEich1EX9FApvEEpoZXWyezKKQq+c2kLCV1oFDBn5D26" +
                "9VdTN7V0QmdVEVq1Hi0TtZBnLF4pjlsnYmJfN34ufIH6WTNBknuCIIItLV5/rE8My4Vttf6b09dbU0d8wIkkC5Nn8qAS8tSp" +
                "p0Z583sqi9glJ5LCThN4VB0qkbGpQgg7GflNysjWnBcFTBosoi7c+h7MnO4YkkNUMat7Dhi1MTqkfEDd8ySoJ1ZSV+Rq5JSM" +
                "8DIURZ5d2BSq8+elqZgHJyYRtIVcNboozO4rFC7cnZfJi0ysPs5TrlRqMfHYNs2MKq/nUCCab7QqDHmUoXKIthVG7nmlvEoX" +
                "HVZby2q9MhWHahtFVcVaz1iCL7SsEVkKEeZWfGF0nNG3xxApjPeTNNGXe2SPznHj1x6apaJQ9Y4YAJOcd2hqwPH75KqgKvAw" +
                "CpF+KjhIVYuW1BAaXQ6TXIgzJ/V2VQfFLNtibznY/j6ZFfW97M8Rlaks2HZQr1JVN8gD9Go2R9wfZ5HA8RKOxIwSihpclDnI" +
                "PMXdbfBLOeF1lIDTs5hRLlMv9O229jjNfqq9WdBzr+me7mDF7OmMvdJfjrHI6OTMDg0kFqfp8gk12/Ij1QxIWi8l5d5zrfiI" +
                "BiUKm8a7XZqLxJYKIdlzhKozC+1WisPG1jNteQPmwQOH1kEsk4yyzPXD2XotO+hmzZrR7Gq5pjy694/Uea8NFR/OGvlJngKE" +
                "tpABhLIPe7azK0LXimopAYVewe9CxtS6XUo4zA2FOfabzvO9hpwd4swBcgqZqlkkuoJEKouZvX6+vjL1uGPe6fG9A8uejkuD" +
                "b9TvoJYMEhnoqTSjMOrFuuNdct0iBpsiwaA/7LrIk3OXXDhwU5Pfd+ujd5FDIreDob6wy8OPm77+xvro/MUTEv9jlopNTcGB" +
                "SP9ARCjqLjoOfzIP7rqn/M3V5/EFCGkoSc7na6+76lRCtrT0ijMsVXqWIMTV/yJwYEuCWyKqcWjmgPo5jXbqvbLqi0lWPeVq" +
                "BInXQ1ohhtRhR3HnL+FgwCGnkvWGIXg+nvXNy4QanEeoWCekvpyFNsk3IG/8ILTVA724xfo8QVlQ876woa0eij91Eb5JOiiT" +
                "FNN6bIsGcZfXqtmi6o/HrUFRlJz9vp/NL2QuS4NYVvcMJHnajB2/NvJumpCajnScqJgI0lBVZ8+lgiIAduhhf9BH9wTmHNy4" +
                "LV96u6mp7hWebEauUCMQyrZ+VQbQYO/f8J2on5ZpOMu/m+eiX885z1tPa6Q/WsbKazCbADXLX+QBWZ4tu+MN1KZjL5qeqvzr" +
                "EtujuIh3nVANfe8J9nrxwNbjpTrbrTvipxZ04u8i7OWCjU+b3ifrWJ+1HrMRkORoQ6dapwyFfBbgODpRzR7wJIHqZJvv/J5Y" +
                "54EOhEzHSeNRP537z2/NwXi8UFM2TRqoc/OfT/CAAd6oV2t5TR/drxSKjovmrCJdBaYuOS8yvKeEjq9CzW+PU31fWkeKqlc1" +
                "5bb0C720YImREpz6VtuHAEZ8VqZTBKOWKUjBQim2am9nABXV+DxFvGo0Ch1SJ0b9nQeFq4k4PIOfIyOI8/jR3IfnpKjNY03K" +
                "y515uFvt5Qtqfs4KEJRmabRxke9MhTvkgQZpkh9AQt1v9ggaW0kP2TOAxJiSQHVzlqc4WSw0S6CCK98MIgeZd4ixHX0rVTkY" +
                "g6zJBXhvFrI5v6EusGtxWKhrTcqJJ3dW4zqUGU02Rd1kIlVSh0OyUFCjhwryxpfl1phMzto/8WxnagTmRmYwPgUxO7TpA2vE" +
                "nDoX2uwu5y5OCIP8iJ2o9pX/Bif1FnGGcj4nZg7RyUT93+NA+nqGwDhBAKwCzORf1wF4ttVf44Dc2lNV9s3TMFJuTJ8hkM8j" +
                "8zQVM/3aTFpLK3TdOr1PA+fJBF+JIi7bgscLxtiGjBOckiPDhBGevCCUViqTL+UGtbEpMsTkEn1VWnJQgZJZheAJoKI2U3e7" +
                "5IzKDFIyPoeqlRVJcfyIkAjlTcUs25ZcX6TrUmZ28XG9NAwQTcY4d2hLL8g6c4vWXa51c8B4jTSSJ+zIIATGQTr8Z8hM2xwy" +
                "tuKMz8z2LM0fJLTVgpoYpvviZzH7z6Z+H55inIkPiCdGfpAgtB2vyEVwdIpKJNHjjDXStVjPhZHdqBRoyLRd3ZMyZRMiRhOc" +
                "8ZJUfStmqmuPFYeDjBWptU41FJmYMVFWxkG35c9InIUhuUQj1PW78UMiz35D50wy+mQYbL+g/kBtDHbAvV5wYB4CoAxVsnpN" +
                "Fp/Yy+uPiOUO4EVG6XT5oQ4FQ+OLO4XMF83iEuARn/PL7Hv8l180UhndAuBFbKfSU90FMRG+QPuglPklIyN4DWeUE3k5uGS/" +
                "Tm7O1l05nMeR1CybicbxNpxYwQDVpPgEaFucA3+MW7SscSe7UCCfNK9qMqYtIvqADM3189/lQZ4cexU0tysVvKPWj/P1yUf7" +
                "s3VbVnbCgk4wYuRHtdkdPpTDtmF1pZdHmFCXVwl9aczkFgqPvVUBmnoC4gQpbi9YIzSDLGdqd0/keRoOhFVsKBq5LDUrkL7U" +
                "WFjlaAuVLsGsL2nIDun1cZ6NDSe1pt34oEpO2ywPmqU8XqZgMTHObMNOyWjGTFk6GLCTTVpzR7Xw8L9QSwcIjpUL1nIcAAC6" +
                "OQAAUEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAIAAkAbWFpbi5FUkJVVAUAAYA1zhJzcIr3cPXx8edydvTxUXCM9/dz1TDW" +
                "5AoI8vQL8VEAS8UHOIY4e3AFuYaEBvkpGHABAFBLBwj6BXSzMgAAADMAAABQSwECFAAUAAgICAAAACEATkyw0TcAAAA2AAAA" +
                "DwAJAAAAAAAAAAAAAAAAAAAAZXJhdHctcGFjay5qc29uVVQFAAGANc4SUEsBAhQAFAAICAgAAAAhAI6VC9ZyHAAAujkAAB0A" +
                "CQAAAAAAAAAAAAAAfQAAAGVyYXR3Lm15bW9kLmFzc2V0cy9SRUFETUUudHh0VVQFAAGANc4SUEsBAhQAFAAICAgAAAAhAPoF" +
                "dLMyAAAAMwAAAAgACQAAAAAAAAAAAAAAQx0AAG1haW4uRVJCVVQFAAGANc4SUEsFBgAAAAADAAMA2QAAALQdAAAAAA=="
    }
}
