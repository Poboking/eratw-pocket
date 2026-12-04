package com.eratw.port.android

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 跨仓端到端：**私仓产出的纯 DEX 包必须被本仓导入端识别并接受**（PLUGIN-SPLIT-1 §3.2）。
 *
 * 为什么要这条测试：官方玩法已迁到 `eratw-himera-mod`，本仓只剩导入链。两侧各自自洽
 * 并不等于联得上——私仓的 manifest 编码、`code.mod` 内层结构、packageId 三方一致只要
 * 有一处漂移，玩家侧表现就是「装上去什么都没有」。这里用私仓真实产物（fixture）钉死
 * 本仓导入端的判据，属于跨仓契约的落地点。
 *
 * fixture 来源：`eratw-himera-mod` 的 `./gradlew jar` → `d8` → `modgen pack-dex`
 * （产物 `mod.himera.official.zip`，外层根级 `code.mod` + `mod.himera.official.manifest`）。
 * 私仓换 API 或改声明后重新产出并替换本 fixture，本测试会立刻暴露不兼容。
 */
class HimeraDexPackImportTest {

    private fun packBytes(): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(FIXTURE)) {
            "缺跨仓 fixture $FIXTURE（应从 eratw-himera-mod 重新导出）"
        }.use { it.readBytes() }

    @Test
    fun `私仓产物被识别为纯 DEX 包且身份一致`() {
        when (val scan = ModDexPackImport.scan(packBytes())) {
            is DexPackScan.Match -> {
                assertEquals("mod.himera.official", scan.shape.packageId)
                assertEquals("1", scan.shape.descriptor.version)
            }

            is DexPackScan.Malformed -> error("私仓产物被判不可信：${scan.reason}")
            DexPackScan.NotDexPack -> error("私仓产物未被识别为纯 DEX 包（缺 code.mod 或 manifest）")
        }
    }

    @Test
    fun `外层包只含根级两件套`() {
        val names = java.util.zip.ZipInputStream(packBytes().inputStream()).use { zin ->
            generateSequence { zin.nextEntry }.map { it.name }.toList()
        }
        assertEquals(listOf("code.mod", "mod.himera.official.manifest"), names.sorted())
    }

    private companion object {
        const val FIXTURE = "dex-packs/mod.himera.official.zip"
    }
}
