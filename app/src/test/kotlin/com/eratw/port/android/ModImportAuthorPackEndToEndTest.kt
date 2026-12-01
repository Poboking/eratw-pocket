package com.eratw.port.android

import com.eratw.port.core.compile.PatchCompiler
import com.eratw.port.core.loader.BootMetadata
import com.eratw.port.core.mod.ModResourceStore
import com.eratw.port.core.patch.ManifestCodec
import com.eratw.port.core.proc.FuncMeta
import com.eratw.port.platform.storage.ModStore
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「作者从零到玩家可装」真闭环烟测（第二段：玩家侧导入 + 运行期读回资源）。
 *
 * ## 这是「两段接力」，不是同进程 A/B
 *
 * 第一段在 `tools/modgen` 侧（`AuthorClosedLoopSmokeTest`）：真跑
 * `new-mod → 作者补 ERB 源与资源 → check-mod → pack-mod`（两次同字节），并把真产物 zip 的字节
 * 冻结成 Base64 常量 [FIXTURE_BASE64]。本段（`:app` 测试源集）内嵌**同一份** Base64 夹具，走真
 * 导入 `ModImportController`，再用运行期 `ModResourceStore` 按导入端派生的目标 packageId 读回
 * 原字节 —— 两段由同一份字节钉住：第一段断言「新产物 == 该夹具」，本段断言「该夹具玩家侧收得下、
 * 资源读得回原字节」。夹具含 `pack-mod` 写的包级元数据条目 `eratw-pack.json`，本段另断言它的
 * version 经真导入链路落进产物 manifest（不再是硬编码 `"1"`）。本段不读任何别的测试留下的临时文件。
 *
 * 为什么必须拆两段：`pack-mod` 的实现是 `internal object PackMod`（`PackMod.kt:34`），
 * 其 CLI 入口 `ManifestBuild.kt:46-57` 对 `pack-mod` 直接 `exitProcess`；`:app` 测试源集不依赖
 * `:tools:modgen`，本 lane 授权写面也不含 `app/build.gradle.kts`，无法在本进程真跑 pack-mod。
 *
 * 刷新夹具：本夹具逐字节冻结 scaffold 全部生成物（含 `<pkg>.assets/README.txt`，其正文来自
 * `NewModTemplates.assetsReadmeFaces()`），任何修改 `NewModTemplates` 正文的波次都必须同步刷新它。
 * 常量正文夹在两行锚点注释 `// @eratw-pack-fixture-begin` / `// @eratw-pack-fixture-end` 之间：
 * 给测试 JVM 置位刷新旋钮 `-Deratw.refreshPackFixture=true`（或环境变量
 * `ERATW_REFRESH_PACK_FIXTURE=true`）后单跑本类 ⇒ 从 modgen 侧 `AuthorClosedLoopSmokeTest.kt`
 * 的锚点区取权威 Base64 重钉本文件（不用手工粘）；modgen 侧置位时也会顺手重写本文件，两处始终
 * 是同一份 dump。未置位时行为与加旋钮前逐位一致。
 */
class ModImportAuthorPackEndToEndTest {

    @Test
    fun `作者包——真导入后运行期按目标packageId读回原字节资源`() {
        val zip = fixtureZipForRun()
        val readmeBytes = assertFixtureLayout(zip)

        val tmp = Files.createTempDirectory("eratw-authorpacke2e").toFile()
        val detail = imported(controllerIn(tmp).import(listOf(PickedModFile("mod-mymod.ZIP", zip))))

        // 目标 packageId 由导入端派生（重挂），必然不等于模块包源码里的 PACKAGE_ID。
        val targetPackageId = detail.patchFileName.removeSuffix(ModPackageInventory.MODULE_EXTENSION)
        assertNotEquals("目标 packageId 必须由导入端派生", MODULE_PACKAGE_ID, targetPackageId)
        assertTrue("目标 packageId 形态：$targetPackageId", targetPackageId.startsWith("kojo-"))
        // 包级元数据条目在 zip 根、不是 `<prefix>.assets/` 前缀 ⇒ 不算资源，资源数仍是两条。
        assertEquals("两条资源都应计数（元数据条目不是资源）", 2, detail.resourceEntryCount)

        // 包级元数据 → 产物 manifest 版本：真链路上版本号不再硬编码 "1"。
        val manifest = File(rt2Of(tmp), targetPackageId + ModPackageInventory.MANIFEST_EXTENSION)
        assertEquals(
            "包级元数据 version 应随导入落到产物 manifest",
            PACK_META_VERSION,
            ManifestCodec.decode(manifest.readBytes()).version,
        )

        // 落盘口径：mods/rt2/<目标 packageId>.assets/<相对路径>。
        val assets = assetDirOf(tmp, targetPackageId)
        assertTrue("资源目录应落在目标包名下：$assets", assets.isDirectory)
        assertArrayEquals("README 字节原样", readmeBytes, File(assets, ASSET_README).readBytes())
        assertArrayEquals("图片字节原样", PNG, File(assets, ASSET_LOGO).readBytes())
        assertFalse("不得按模块包 PACKAGE_ID 建目录", File(rt2Of(tmp), "$MODULE_PACKAGE_ID.assets").exists())

        // 运行期读口径：ModResourceStore 按目标 packageId 装配后读得回原字节。
        val api = ModResourceStore(rt2Of(tmp)).apiFor(targetPackageId)
        assertArrayEquals("运行期按目标 packageId 读回 README", readmeBytes, api.open(ASSET_README)!!)
        assertArrayEquals("运行期按目标 packageId 读回图片", PNG, api.open(ASSET_LOGO)!!)

        // 重挂必须留一条玩家可见 WARN（点名来源目录名），不静默搬。
        val warnings = detail.resourceWarnings
        assertEquals("重挂汇总成一条 WARN：$warnings", 1, warnings.size)
        assertTrue("WARN 点名来源目录名：${warnings[0]}", warnings[0].contains(MODULE_PACKAGE_ID))
        assertTrue("临时目录不得残留：${residueOf(tmp)}", residueOf(tmp).isEmpty())
    }

    /** 夹具自检：真 pack-mod 产物的条目布局/字节（防「假链路」）；返回骨架资源原字节。 */
    private fun assertFixtureLayout(zip: ByteArray): ByteArray {
        assertEquals(
            "条目布局（字典序；包级元数据条目在 zip 根，排最前）",
            listOf(
                PACK_META_ENTRY_NAME,
                "$MODULE_PACKAGE_ID.assets/$ASSET_README",
                "$MODULE_PACKAGE_ID.assets/$ASSET_LOGO",
                "main.ERB",
            ),
            zipEntryNames(zip),
        )
        assertEquals(
            "包级元数据内容（schema / packageId / version）",
            "{\"schema\":1,\"packageId\":\"$MODULE_PACKAGE_ID\",\"version\":\"$PACK_META_VERSION\"}",
            String(zipEntryBytes(zip, PACK_META_ENTRY_NAME), Charsets.UTF_8),
        )
        assertEquals("补丁源原样", PATCH_SOURCE, String(zipEntryBytes(zip, "main.ERB"), Charsets.UTF_8))
        assertArrayEquals("作者资源原字节", PNG, zipEntryBytes(zip, "$MODULE_PACKAGE_ID.assets/$ASSET_LOGO"))
        return zipEntryBytes(zip, "$MODULE_PACKAGE_ID.assets/$ASSET_README")
    }

    // ------------------------------------------------------------------
    // 夹具：mini base + 临时 mods（与其它导入用例同款，private 故复制）
    // ------------------------------------------------------------------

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

    private fun controllerIn(tmp: File): ModImportController =
        ModImportController(
            modStore = ModStore(File(tmp, "mods")),
            baseSource = { BaseCompileContext(miniMetadata(), miniBaseCounts(), BASE_SHA, csvDir = null) },
            gameRoot = tmp,
        )

    private fun imported(outcome: ModImportOutcome): ImportedPatchDetail =
        (outcome as? ModImportOutcome.Imported)?.detail
            ?: throw AssertionError("导入应成功，实为 $outcome")

    private fun rt2Of(tmp: File): File = File(File(tmp, "mods"), "rt2")

    private fun assetDirOf(tmp: File, packageId: String): File = File(rt2Of(tmp), packageId + ".assets")

    /** rt2 下残留的临时/备份目录（原子落盘的收尾判据：正常路径必须为空）。 */
    private fun residueOf(tmp: File): List<String> =
        rt2Of(tmp).list()?.filter { it.contains(".tmp-") || it.contains(".bak-") } ?: emptyList()

    private fun zipEntryNames(zip: ByteArray): List<String> =
        ZipInputStream(ByteArrayInputStream(zip)).use { zin ->
            val names = ArrayList<String>()
            while (true) {
                val entry = zin.nextEntry ?: break
                names += entry.name
            }
            names
        }

    private fun zipEntryBytes(zip: ByteArray, name: String): ByteArray {
        ZipInputStream(ByteArrayInputStream(zip)).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                if (entry.name == name) return zin.readBytes()
            }
        }
        throw AssertionError("entry not found: $name")
    }

    private fun assertArrayEquals(message: String, expected: ByteArray, actual: ByteArray) {
        assertEquals(message, expected.toList(), actual.toList())
    }

    private companion object {
        /** 模块包源码里的 PACKAGE_ID（= pack-mod 给资源加的前缀）。 */
        private const val MODULE_PACKAGE_ID = "eratw.mymod"

        /** 包级元数据条目的 zip 根固定名（与 modgen 侧 `PackModMeta.PACK_META_ENTRY_NAME` 同合同）。 */
        private const val PACK_META_ENTRY_NAME = "eratw-pack.json"

        /** 骨架自述版本（`NewModTemplates.kt` 的 `const val VERSION`，经元数据条目落进产物 manifest）。 */
        private const val PACK_META_VERSION = "0.1"

        /** 骨架自带的资源相对路径。 */
        private const val ASSET_README = "README.txt"

        /** 作者放进去的资源相对路径。 */
        private const val ASSET_LOGO = "img/logo.bin"

        /** 合成 base sha（64 位小写十六进制）。 */
        private const val BASE_SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        /** 可编译的最小补丁源（= 第一段作者写进 zip 的 `main.ERB`）。 */
        private const val PATCH_SOURCE = "@B_HELLO\nCALL A_ONE(3)\nPRINTL HELLO_PATCH\nRETURN 0\n"

        /** 「一张图」的合成字节（读取侧不校验格式，= 第一段作者放进去的资源）。 */
        private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

        /**
         * 真 `pack-mod` 产物（zip 字节，Base64），与 `AuthorClosedLoopSmokeTest.FIXTURE_BASE64` 逐字节相同。
         * 内容（条目字典序、时间戳 1980-01-01）：`eratw-pack.json`（打包器写的包级元数据，
         * `{"schema":1,"packageId":"eratw.mymod","version":"0.1"}`）+ `<PACKAGE_ID>.assets/README.txt`
         * （骨架自带）+ `<PACKAGE_ID>.assets/img/logo.bin`（作者资源）+ `main.ERB`（作者源）。
         * 元数据条目在 zip 根、不带 `.assets/` 前缀 ⇒ 导入端不算资源（`resourceEntryCount` 仍是 2）。
         *
         * 本夹具逐字节冻结 scaffold 全部生成物（含 `<pkg>.assets/README.txt`），任何修改
         * `NewModTemplates` 正文的波次都必须同步刷新它（一条命令重钉，见类 KDoc 的「刷新夹具」段；
         * 与 modgen 侧 `AuthorClosedLoopSmokeTest.FIXTURE_BASE64` 同源，勿手工粘）。
         */
        // @eratw-pack-fixture-begin
        private const val FIXTURE_BASE64: String =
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
            "foYuZVLKT76j+xTgNMI18LJd1FN8F1GNTpAMuCNbngG3dIpZ1ftUfmd1cFWzH4yuE+hl61RAn8wRKB8b2jeZdz2hXm+AbfZM" +
            "I9cj2Eqm6dYNydu0bZKriy3MjDlUTMjhFG8v6tzQHYiEfN4w996LUwhf7PG+WhMlbHdWfkR2outkVSZ+sQEkKKiduAiqLytU" +
            "TFD9FT1TqJRT1anncgfGlCRRxeJWt2Lc6kAtfq4e4eWq3rSaVokU50GzhW1RMAsE60x0kjN1jaIbdz1hr/NGp7vxX20n1O6o" +
            "FD/MibZVrkstn5XhZ3b+ldN/06UTG53SjyMktU4dkrqtOVPSf3XEO71h1ALOK9c7AOJ/cv8fOyb2MqrJs0m4Q2tHN2rcn250" +
            "Q787CI941Om+0dZ8Be+kJ6BSsPAb5b9Juypg7tRN70u+qsL/Q050F7BUVH2LpNlrm99HMmVbsJcr78ywA2rT+5TbWk+q8QpL" +
            "23HSaFt7saXqxhK48oTueCNhfOoP+fo8oYfd6gF9J+nj35C33+/p8faywMz+jeIc6McB7UAWLa3ddOP1+/CUwAP1b3tzq/ng" +
            "ele3+kD1Upu73d3RbUMzgqCDi9rcoPGeojRHJhIIqoxyThvbRICn2qn0RM/N4aGWOdZSa+yzDrUDRb31WbokV+/wFTKEBjPn" +
            "7hRxq5ySvIyYMz0KKX4vb+SyQLSkMEJZX27cmnFgzOydKyrEm6XESqlk10L/njCgCMIekDtM1W+Vq4/KFAYQiT91/NOcfZJB" +
            "qHkNtkXICYUcBdTSpMwt2qZW6xX8ErzF9W1Lc2vbX292t165dpZQd+hhi+ch1dzn2xr/NSfhfMk9N6iW4xJ2IFfmLX68fv3a" +
            "ze7mzh/cKM/JYm2Xv9r6F35yvZ9vnmGewZAv8pAYONdoInJbLPXgHQdAFU2l2UfHoDDi+kolLnCjpCu+chFkPY17EpAVR2xV" +
            "1G2jCpFa8DrT4P4Zpn21tbOrG7DMTb9eHui55404O653tje30e7q6ceR57c6oiSaOpofC8kZgDV9KikiTc8syiDmCwx4T1BW" +
            "7hx2hgduhXtCvlveM5cHfH68xnRamv96swt78A6WoOY2jKMDfSappPRvvrL4F24o1OkRL3662dZ82d32z68nwDMVxSMlZtj0" +
            "VuqQIpP3URm6vkV9kvIU1SDI+Ssb5uSIetEs2cYOqb62HAOFdnXhsYwu8LUizVNw8KNMs1adj9FsV6nosCUID6PP7o4WfGq+" +
            "QoGRymBUErlFxCZeTaDGyubUd196pb1dA0nVyCF6ZtLEV8WgtneEwh0R04RyQHJUeKu0h5BgthU6lRA5nhCqUXitxRdW8QZh" +
            "gosvMRCwpE2hanoFIJC60KrhTSYPCW2ULcyIHIRAAkerlKKVg7jq6z4GZf5KTcmlospEcSuwTgKrqTCY4V9lDIQXK4UjPl+l" +
            "sK4qHvMajC1YEELL5LTVETlSRjCmKb3EFjWvE2roKp3H4VQeEvrKDrIFZNt1z9d/PeS74wt4/MJ4/9Zeyfme8g5R/hzhiXEi" +
            "PL7Cz7lmNFvapRS/AzCKegpuT6E5NBC4Hrjq8flRC/MO1Wlqv2EDAlSvo6q8WiBJLj81LU+R5khLAlpMm82A9Lx92QIUr0Gm" +
            "se1qZpjaOakZWzRCnG/8KDLcCwT/Frg6EFAOco2H1siK1XI6DxLnYdQFPVQKb1BHaKV1MrtyioLvXNpCQhcaBcwZeY+u/NXI" +
            "TS2d0FlVhFZ9R8tELeQZi1eK49aJmNjXjZ8LX6B+1kyQ5J4giGBLi9cf6xPDcmFbrf/m9PXWyBEfcCLJwuSBPKiEPHXqqVHe" +
            "/J5qInbJiaSw0wQeVYdKZGyqCsJORn6TMrI15EUBk6aKqAW3vgczpwuG5BCVy+qSA0ZtjA4pH1CXPAlqiJXU/biaNyUjvAxF" +
            "kWcXNoVq+3lpJObBiTEEbSFXjS4Ks/UKhQt352XyIhOrj/OIK9VZTDy2TQOjyus5FIjmG60KQx5lqByibYWRe14pr9Ith9XT" +
            "svquTMWhekZRVa7WM5bg2yxrPpZChLkV3xYdZ/TtMUQK4/0kjfPlHtlzc9z1tSdmqSJUjSMGwCTnHRoZcPw+uSqoBDyMQqSf" +
            "Cg5S1aIlNYFGN8MkF+LMSY1d1T4xy7bYWw62v09mRX0j+3NEZSoLth3UqFTVDfIAvZrNEffHWSRwvIQjMaOEogYXZQ4yT3Fr" +
            "G/xSTngdJeD0LGaUy9QIfbutPU6zn2pvFvTca7qkO1gxGzpjr/SXYywyOjmzQ9OIxWm6eULNtvxIdQKS1ktJufdcKz6iKYnC" +
            "pvFul4YisaVCSPYQoWrLQruV4rCx9Uxb3oB58LShdRDLJKMsc/1wtl7LDrpWswY0u1quKY/u/SO13WsTxYezRn6SRwChLWQA" +
            "oezDHuzsitCdolpKQKFX8LuQMfVtlxIOc0Nhzvym83ypIWeHOHOAnEKmahCJ7h+RymJmo5/vrkw97pgXenzpwLKn49LUGzU7" +
            "qB+DRAZ6Ks0ojHqx7niXXLeIwaZIMOgPuy7y2NwlFw7c1OT33froXeSQyO1gqC/s8vDjpq+/sT46f/GExP+YpWJTU3Ag0j8Q" +
            "EYq6i47Dn8yDu+4pf3P1eXwBQhpKkvP52uuuOpWQLS294gxLlZ4lCHH1vwgc2JLglojqGpo5oH5Io50ar6z6YpJVT7kaQeL1" +
            "kFaIIXXYUdz5SzgYcMipZL1hCB6OZ33zMqGm5hEq1gmpL2ehTfINyBs/CG31QC9usT5PUBbUuS9saKuH4k9dhG+SDsokxbQe" +
            "26Ip3OW1araomuNxa0oUJWe/72fzC5nL0iCW1T0DSR41Y8evzbubJqRGIx0nKiaCNFTV2UOpoAiAHXrYH/TRJYE5BDduy5fe" +
            "bmqqe4XHmpEr1PyDsq1flQE02Ps3fCfqR2UazvLv5rno13PO89bTGumPlrHyGswmQM3yF3k6lgfL7ngDtdHYi6anKv+6xPYo" +
            "LuJdJ1RD33uCvV48sPV4qc526474qQWd+KMIe7lg49Om98k61metx2wEJDna0KnWKUMhnwU4jk5Uswc8RqDa2OY7vyfWeZoD" +
            "IdNx0njUT+f+81tzKh4v1JRNYwbq3Py3EzxdgDfq1Vpe00f3K4Wi46I5qEj3gKlLzosM7ymh46tQw9vjVN+X1pGi6lVNuS39" +
            "Qi8tWGKkBKe+1fYhgBGflekUwahlClKwUIqt2tsZQEU1O08RrxqNQofUiVF/5EHhaiIOz+DnyAjiPH409+EhKWrzWGPycmce" +
            "7lZ7+YIanrMCBKVZmmtc5AtT4Q55oEEa4weQUJebPYJmVtJD9gAgMaYkUN2c5RFOFgsNEqjgyteCyEHmBWJsR99KVQ7GIGty" +
            "Ad6bhWwOb6jb61ocFupOk3LiyZ3VrA5lRpNNUTeWSJXU4ZAsFNTcoYK88WW5NSaTs/ZPPNiZGoG5kRmMT0HMDm36wJovp86F" +
            "NrvLuYsTwiA/YieqfeU/wEm9RZyhnM+JmUN0MlH/xziQvp4hME4QAKsAM/nXdQCebfWnOCC39lSVffM0iZQb02cI5PO8PI3E" +
            "TL82k9bSCt21Tu/TtHkywfehiMu24PGCMbYh4wSn5MgwYYQnLwillcrkS7lBbWyKDDG5RF+VlhxUoGRWIXgCqKjN1MUuOaMy" +
            "g5SMz6FqZUVSHD8iJEJ5UzHLtiXXF+mulJldfFwvDQNEkzHOHdrSC7LO3KJ1kWtdGzBeI43kCTsyCIFxkA7/GTLTNoeMrTjj" +
            "M7M9S8MHCW21oMaF6bL4Wcz+m6nfh6cYZ+ID4omRHyQIbccrchEcnaISSfQ4Y81zLdZzYWQ3KgWaMG1Xl6RM2YSI0QRnvCRV" +
            "34qZ6tpjxeEgY0VqrVMNRSZmTJSVcdBV+TMSZ2FILtH8dP1u/JDIs9/QOZOMPhkG2y+ov04bgx1wrxccmIcAKEOVrF6TxSf2" +
            "8vojYrkDeJFROl1+qEPB0PjWTiHzRbO4BHjE5/wy+x7/2RfNU0a3AHgR26n0VBdBTIRvzz4oZX7JyAhewxnlRF4OLtmvk5uz" +
            "dVcO53EkNchmonG8DSdWMEA1KT4B2hbnwB/jFi1r1skuFMgnzauajGmLiD4gQ0P9/Ed5kCfHXgXN7UoF76j143x98tH+bN2W" +
            "lZ2woBOMGPlRbXaHD+WwbVjd5+URJtTlVUJfGjO5hcJjb1WApp6AOEGK2wvW/Mwgy5na3RN5HoUDYRUbikYuS80KpC81E1Y5" +
            "2kKlSzDrSxqyQ3p9nGdjw0mtUTc+qJLTNsuDBimPlylYTIwz27BTMpoxU5YOBuxkk9bQUS08/C9QSwcIpdqARm8cAAC3OQAA" +
            "UEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAfAAkAZXJhdHcubXltb2QuYXNzZXRzL2ltZy9sb2dvLmJpblVUBQABgDXOEusM" +
            "8HPn5ZLiYmRiBgBQSwcIMVtrxA0AAAALAAAAUEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAIAAkAbWFpbi5FUkJVVAUAAYA1" +
            "zhJzcIr3cPXx8edydvTxUXCM9/dz1TDW5AoI8vQL8VEAS8UHOIY4e3AFuYaEBvkpGHABAFBLBwj6BXSzMgAAADMAAABQSwEC" +
            "FAAUAAgICAAAACEATkyw0TcAAAA2AAAADwAJAAAAAAAAAAAAAAAAAAAAZXJhdHctcGFjay5qc29uVVQFAAGANc4SUEsBAhQA" +
            "FAAICAgAAAAhAKXagEZvHAAAtzkAAB0ACQAAAAAAAAAAAAAAfQAAAGVyYXR3Lm15bW9kLmFzc2V0cy9SRUFETUUudHh0VVQF" +
            "AAGANc4SUEsBAhQAFAAICAgAAAAhADFba8QNAAAACwAAAB8ACQAAAAAAAAAAAAAAQB0AAGVyYXR3Lm15bW9kLmFzc2V0cy9p" +
            "bWcvbG9nby5iaW5VVAUAAYA1zhJQSwECFAAUAAgICAAAACEA+gV0szIAAAAzAAAACAAJAAAAAAAAAAAAAACjHQAAbWFpbi5F" +
            "UkJVVAUAAYA1zhJQSwUGAAAAAAQABAAvAQAAFB4AAAAA"
        // @eratw-pack-fixture-end

        /** 刷新旋钮的系统属性名（`-Deratw.refreshPackFixture=true`）。 */
        private const val REFRESH_FLAG = "eratw.refreshPackFixture"

        /** 刷新旋钮的等价环境变量名（Gradle 命令行 `-D` 默认不进 fork 的 test worker）。 */
        private const val REFRESH_ENV = "ERATW_REFRESH_PACK_FIXTURE"

        /** 夹具常量区起始锚点行（含行首缩进与换行：KDoc 散文里的同名字样不会被误认）。 */
        private const val FIXTURE_ANCHOR_LINE_BEGIN = "\n        // @eratw-pack-fixture-begin\n"

        /** 夹具常量区结束锚点行，形式同 [FIXTURE_ANCHOR_LINE_BEGIN]。 */
        private const val FIXTURE_ANCHOR_LINE_END = "\n        // @eratw-pack-fixture-end\n"

        /** 重写夹具常量的每行 Base64 字符数（`"…" +` 拼接线口径）。 */
        private const val FIXTURE_BASE64_LINE_WIDTH = 96

        /** 本文件里夹具常量区所在源文件（相对 `<worktree>/eratw-android`）。 */
        private const val APP_FIXTURE_SOURCE =
            "app/src/test/kotlin/com/eratw/port/android/ModImportAuthorPackEndToEndTest.kt"

        /** modgen 侧权威夹具常量区所在源文件（相对 `<worktree>/eratw-android`）。 */
        private const val MODGEN_FIXTURE_SOURCE =
            "tools/modgen/src/test/kotlin/com/eratw/port/modgen/AuthorClosedLoopSmokeTest.kt"

        /** 从锚点区里取 Base64 字面量的正则（`"…"` 逐段拼接，忽略 `+` 与换行）。 */
        private val BASE64_LITERAL = Regex("\"([A-Za-z0-9+/=]+)\"")

        /** 刷新旋钮：系统属性 `-Deratw.refreshPackFixture=true` 或环境变量等价入口置位时返回 true。 */
        private fun refreshRequested(): Boolean =
            System.getProperty(REFRESH_FLAG) == "true" || System.getenv(REFRESH_ENV) == "true"

        /** 测试用夹具字节：未置旋钮时直接解码 [FIXTURE_BASE64]（与加旋钮前逐位一致）。 */
        private fun fixtureZipForRun(): ByteArray {
            val base64 = if (refreshRequested()) refreshOwnFixtureFromModgenSource() else FIXTURE_BASE64
            return Base64.getDecoder().decode(base64)
        }

        /** 从 modgen 侧锚点区取权威 Base64（第一段真产物），重钉本文件锚点区后返回该串。 */
        private fun refreshOwnFixtureFromModgenSource(): String {
            val source = modgenSourceFile()
            require(Files.isRegularFile(source)) { "modgen 侧夹具源文件不存在：$source" }
            val base64 = readAnchorBase64(source)
            require(base64.isNotEmpty()) { "modgen 侧夹具锚点区为空：$source" }
            rewriteFixtureRegion(ownSourceFile(), fixtureBlock(base64))
            println(
                "pack-mod 夹具已从 $MODGEN_FIXTURE_SOURCE 重钉到 $APP_FIXTURE_SOURCE（${base64.length} 字符）；" +
                    "请去掉 $REFRESH_FLAG 重跑确认",
            )
            return base64
        }

        /** 取 [file] 锚点区里的 Base64 字面量（`"…"` 逐段拼接，忽略 `+` 与换行）。 */
        private fun readAnchorBase64(file: Path): String {
            val text = String(Files.readAllBytes(file), Charsets.UTF_8).replace("\r\n", "\n")
            val beginAt = text.indexOf(FIXTURE_ANCHOR_LINE_BEGIN)
            require(beginAt >= 0) { "夹具起始锚点缺失：$FIXTURE_ANCHOR_LINE_BEGIN @ $file" }
            val bodyStart = beginAt + FIXTURE_ANCHOR_LINE_BEGIN.length
            val endAt = text.indexOf(FIXTURE_ANCHOR_LINE_END, bodyStart)
            require(endAt >= 0) { "夹具结束锚点缺失：$FIXTURE_ANCHOR_LINE_END @ $file" }
            return BASE64_LITERAL.findAll(text.substring(bodyStart, endAt))
                .map { it.groupValues[1] }
                .joinToString("")
        }

        /** 渲染锚点区正文：常量声明 + 每行 96 字符的 `"…" +`（末行不带 `+`）。 */
        private fun fixtureBlock(base64: String): String {
            val chunks = base64.chunked(FIXTURE_BASE64_LINE_WIDTH)
            val body = chunks.mapIndexed { index, chunk ->
                val suffix = if (index == chunks.lastIndex) "" else " +"
                "            \"$chunk\"$suffix\n"
            }
            return "        private const val FIXTURE_BASE64: String =\n" + body.joinToString("")
        }

        /** 把 [file] 两个锚点行之间的正文换成 [block]；内容相同不落盘，换行符沿用原文件。 */
        private fun rewriteFixtureRegion(file: Path, block: String) {
            val raw = String(Files.readAllBytes(file), Charsets.UTF_8)
            val newline = if (raw.contains("\r\n")) "\r\n" else "\n"
            val text = raw.replace("\r\n", "\n")
            val beginAt = text.indexOf(FIXTURE_ANCHOR_LINE_BEGIN)
            require(beginAt >= 0) { "夹具起始锚点缺失：$FIXTURE_ANCHOR_LINE_BEGIN @ $file" }
            val bodyStart = beginAt + FIXTURE_ANCHOR_LINE_BEGIN.length
            val endAt = text.indexOf(FIXTURE_ANCHOR_LINE_END, bodyStart)
            require(endAt >= 0) { "夹具结束锚点缺失：$FIXTURE_ANCHOR_LINE_END @ $file" }
            val updated = (text.substring(0, bodyStart) + block + text.substring(endAt + 1))
                .replace("\n", newline)
            if (updated != raw) Files.write(file, updated.toByteArray(Charsets.UTF_8))
        }

        /** 从测试 JVM 的 cwd（`user.dir`）向上找 `settings.gradle.kts` ⇒ `<worktree>/eratw-android`。 */
        private fun gradleRoot(): Path {
            var dir: Path? = Path.of("").toAbsolutePath().normalize()
            while (dir != null) {
                if (Files.isRegularFile(dir.resolve("settings.gradle.kts"))) return dir
                dir = dir.parent
            }
            error("找不到 settings.gradle.kts（cwd=${Path.of("")}）")
        }

        /** 本文件路径。 */
        private fun ownSourceFile(): Path = gradleRoot().resolve(APP_FIXTURE_SOURCE)

        /** modgen 侧权威夹具源文件路径。 */
        private fun modgenSourceFile(): Path = gradleRoot().resolve(MODGEN_FIXTURE_SOURCE)

    }
}
