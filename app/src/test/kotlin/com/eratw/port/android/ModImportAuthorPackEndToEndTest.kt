package com.eratw.port.android

import com.kotera.port.core.compile.PatchCompiler
import com.kotera.port.core.loader.BootMetadata
import com.kotera.port.core.mod.ModResourceStore
import com.kotera.port.core.patch.ManifestCodec
import com.kotera.port.core.proc.FuncMeta
import com.kotera.port.platform.storage.ModStore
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
            "OQAAUEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAfAAkAZXJhdHcubXltb2QuYXNzZXRzL2ltZy9sb2dvLmJpblVUBQABgDXO" +
            "EusM8HPn5ZLiYmRiBgBQSwcIMVtrxA0AAAALAAAAUEsDBBQACAgIAAAAIQAAAAAAAAAAAAAAAAAIAAkAbWFpbi5FUkJVVAUA" +
            "AYA1zhJzcIr3cPXx8edydvTxUXCM9/dz1TDW5AoI8vQL8VEAS8UHOIY4e3AFuYaEBvkpGHABAFBLBwj6BXSzMgAAADMAAABQ" +
            "SwECFAAUAAgICAAAACEATkyw0TcAAAA2AAAADwAJAAAAAAAAAAAAAAAAAAAAZXJhdHctcGFjay5qc29uVVQFAAGANc4SUEsB" +
            "AhQAFAAICAgAAAAhAI6VC9ZyHAAAujkAAB0ACQAAAAAAAAAAAAAAfQAAAGVyYXR3Lm15bW9kLmFzc2V0cy9SRUFETUUudHh0" +
            "VVQFAAGANc4SUEsBAhQAFAAICAgAAAAhADFba8QNAAAACwAAAB8ACQAAAAAAAAAAAAAAQx0AAGVyYXR3Lm15bW9kLmFzc2V0" +
            "cy9pbWcvbG9nby5iaW5VVAUAAYA1zhJQSwECFAAUAAgICAAAACEA+gV0szIAAAAzAAAACAAJAAAAAAAAAAAAAACmHQAAbWFp" +
            "bi5FUkJVVAUAAYA1zhJQSwUGAAAAAAQABAAvAQAAFx4AAAAA"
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
