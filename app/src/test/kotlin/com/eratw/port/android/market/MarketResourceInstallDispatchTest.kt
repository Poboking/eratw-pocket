package com.eratw.port.android.market

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装分流接线哨兵（CONTRACT-ASSETVAULT §2 要求 3）：判据单源 + 宿主真按判据接线。
 *
 * SettingsActivity 挂 Android 运行时，JVM 单测实例化不了，宿主侧照仓库既有
 * ResourcePackCleanupWireTest 的源码面口径钉形状；判据本体是纯函数，直接跑。
 */
class MarketResourceInstallDispatchTest {

    private fun entry(kind: String): MarketIndexEntry = MarketIndexEntry(
        kind = kind,
        id = "tw-background-pack",
        version = "1.0.0",
        name = "TW背景图资源包（260807）",
        author = "eratw",
        license = "see-pack",
        redistribute = true,
        minAppVersion = "0.2.489",
        summary = null,
        sourceUrl = null,
        gameId = null,
        zipUrl =
            "https://github.com/Poboking/eratw-vault/releases/download/v1.0.0/tw-background-20260807.zip",
        zipSha256 = "f7c3f4161b120ccb6160038ea63da52e5919d77edd00205dd774b83e73d06f57",
        zipBytes = 220262363L,
        fileCount = 1107,
        unpackedBytes = 268435456L,
        coverUrl = null,
    )

    @Test
    fun `分流判据只认resource-pack一个kind`() {
        assertTrue(MarketResourceInstallUi.isResource(entry(MarketContract.KIND_RESOURCE)))
        listOf(
            MarketContract.KIND_KOJO,
            MarketContract.KIND_DICT,
            MarketContract.KIND_TEMPLATE,
            MarketContract.KIND_MOD,
            "unknown-pack",
        ).forEach { kind ->
            assertFalse("kind=$kind 不该走资源包专用链", MarketResourceInstallUi.isResource(entry(kind)))
        }
    }

    @Test
    fun `宿主按判据分流并投递两段真实进度`() {
        val src = File("src/main/kotlin/com/eratw/port/android/SettingsActivity.kt")
            .readText(Charsets.UTF_8).replace("\r\n", "\n")
        val start = src.indexOf("    private fun marketInstall(")
        val end = src.indexOf("    /** 更新链的折叠结果")
        assertTrue("找不到 marketInstall 源码面", start >= 0 && end > start)
        val body = src.substring(start, end)

        assertTrue("分流判据必须和列表按钮同源", body.contains("if (MarketResourceInstallUi.isResource(entry))"))
        assertTrue("资源包必须走专用安装器", body.contains("MarketResourceInstaller(MarketFetcher()"))
        assertTrue("下载段投递 InstallProgress", body.contains("MarketUiEvent.InstallProgress(phase, done, total)"))
        assertTrue("导入段投递 ResourceImportProgress", body.contains("MarketUiEvent.ResourceImportProgress(progress)"))
        assertTrue("取消态也要上屏", body.contains("MarketResourceInstallOutcome.Cancelled"))
        assertEquals(
            "非资源包仍走 128 MiB 老链且只走一次（逐位保留）",
            1,
            body.split("service.install(entry)").size - 1,
        )
    }
}
