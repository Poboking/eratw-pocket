package com.eratw.port.android.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * C3 双状态「游戏内已生效 / 未生效」的定向单测：判据派生（[MarketGameEffect]）+ 上屏链路
 * （快照 → [MarketViewModel.reduce] → 已装行）。
 *
 * 状态三态与依据：
 * - **null** = 台账里没有这个 `(kind,id)` 的记录 ⇒ 行内不说话（玩家可能用补丁导入 / 手工放过
 *   同名包，那个身份我们不知道，编「未生效」是假读数）；
 * - **true** = 台账末条的版本 = 库内版本，且 `mods/rt2/<packageId>.manifest` 在盘；
 * - **false** = 台账说装进过游戏，但产物不在盘，或台账版本是旧版（本版本一定不在游戏里）。
 *
 * 反向证明锚：把 [MarketGameEffect.of] 的 manifest 在盘判定摘掉（恒 true），
 * `产物被清掉后回未生效` 用例即转红；把 [MarketViewModel.MarketOptimistic.buildInstalledRows]
 * 的版本比对摘掉（只看 live），`台账版本是旧版⇒本版本未生效` 用例即转红。
 */
class MarketGameEffectTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val copy = MarketCopy.ZH

    private fun pack(
        id: String = "demo",
        version: String = "1.0.0",
        kind: String = MarketContract.KIND_KOJO,
    ) = InstalledPack(
        kind = kind,
        id = id,
        version = version,
        name = id,
        author = "作者",
        license = "MIT",
        installedAtMs = 0L,
        containerSha256 = null,
        contentDigest = "0123456789abcdef".repeat(4),
        fileCount = 2,
        bytes = 100L,
    )

    private fun record(
        id: String = "demo",
        version: String = "1.0.0",
        packageId: String = "kojo-aaaaaaaa",
        kind: String = MarketContract.KIND_KOJO,
        importedAtMs: Long = 1_700_000_000_000L,
    ) = MarketImportRecord(kind, id, version, packageId, importedAtMs)

    /** 在 rt2 目录（测试里 = 临时根）落一份产物 manifest。 */
    private fun putManifest(packageId: String): File =
        File(tmp.root, packageId + ".manifest").also { it.writeText("RT2MANIFEST/9\n") }

    private fun gameStateOf(
        installed: List<InstalledPack>,
        records: List<MarketImportRecord>,
    ): Map<String, MarketGameState> = MarketGameEffect.of(installed, records, tmp.root)

    // ---------------------------------------------------------------- 判据派生

    @Test
    fun `台账没有这个包的记录时表里没有该键——行内状态留空不猜`() {
        val state = gameStateOf(listOf(pack()), emptyList())
        assertTrue("台账无记录 ⇒ 空表（不编未生效）", state.isEmpty())
        // 别的包的记录也不许串到本包
        val other = gameStateOf(listOf(pack()), listOf(record(id = "other")))
        assertNull(other[MarketGameEffect.keyOf(MarketContract.KIND_KOJO, "demo")])
    }

    @Test
    fun `台账有记录且产物在盘 = 已生效`() {
        putManifest("kojo-aaaaaaaa")
        val state = gameStateOf(listOf(pack()), listOf(record()))
        assertEquals(
            MarketGameState(version = "1.0.0", live = true),
            state[MarketGameEffect.keyOf(MarketContract.KIND_KOJO, "demo")],
        )
    }

    @Test
    fun `台账有记录但产物被清掉 = 未生效（台账事实还在，不是不知道）`() {
        val state = gameStateOf(listOf(pack()), listOf(record()))
        assertEquals(
            MarketGameState(version = "1.0.0", live = false),
            state[MarketGameEffect.keyOf(MarketContract.KIND_KOJO, "demo")],
        )
    }

    @Test
    fun `同键多条台账取末条（append 序即时间序）`() {
        putManifest("kojo-bbbbbbbb")
        val state = gameStateOf(
            listOf(pack(version = "1.1.0")),
            listOf(
                record(version = "1.0.0", packageId = "kojo-aaaaaaaa", importedAtMs = 1L),
                record(version = "1.1.0", packageId = "kojo-bbbbbbbb", importedAtMs = 2L),
            ),
        )
        assertEquals(
            MarketGameState(version = "1.1.0", live = true),
            state[MarketGameEffect.keyOf(MarketContract.KIND_KOJO, "demo")],
        )
    }

    @Test
    fun `台账里有但库内已装的包没这个键——不进表`() {
        putManifest("kojo-aaaaaaaa")
        val state = gameStateOf(listOf(pack(id = "kept")), listOf(record(id = "gone")))
        assertTrue(state.keys.none { it.endsWith("/gone") })
        assertTrue(state.isEmpty())
    }

    // ---------------------------------------------------------------- 上屏链路（快照 → 已装行）

    private fun snapshotWith(state: Map<String, MarketGameState>) = MarketOptimistic.snapshotOf(
        index = MarketIndexState.Absent,
        updates = emptyMap(),
        installed = listOf(pack()),
        installedBytes = 100L,
        endpoint = MarketContract.DEFAULT_INDEX_URL,
        gameState = state,
    )

    private fun row(gameState: Map<String, MarketGameState>): MarketViewModel.MarketInstalledRow =
        MarketViewModel.reduce(
            MarketViewModel.initial("1.0.0"),
            MarketViewModel.MarketUiEvent.LocalLoaded(snapshotWith(gameState)),
            copy,
        ).installedRows.single()

    @Test
    fun `库内有已装、游戏侧无记录——行内不显状态（null）`() {
        assertNull(row(emptyMap()).gameEffective)
    }

    @Test
    fun `桥成功后同一版本产物在盘——行内显已生效（true）`() {
        assertEquals(true, row(mapOf(key() to MarketGameState("1.0.0", live = true))).gameEffective)
    }

    @Test
    fun `库内已装、游戏侧产物不在盘——行内显未生效（false）`() {
        assertEquals(false, row(mapOf(key() to MarketGameState("1.0.0", live = false))).gameEffective)
    }

    @Test
    fun `台账版本是旧版——本版本一定不在游戏里，显未生效（false）`() {
        assertEquals(false, row(mapOf(key() to MarketGameState("0.9.0", live = true))).gameEffective)
    }

    @Test
    fun `卸载联动后行与生效态一并消失——不回显旧状态`() {
        var state = MarketViewModel.reduce(
            MarketViewModel.initial("1.0.0"),
            MarketViewModel.MarketUiEvent.LocalLoaded(
                snapshotWith(mapOf(key() to MarketGameState("1.0.0", live = true))),
            ),
            copy,
        )
        assertEquals(true, state.installedRows.single().gameEffective)
        state = MarketViewModel.reduce(
            state,
            MarketViewModel.MarketUiEvent.PackageUninstallFinished(
                key = MarketViewModel.installedKey(MarketContract.KIND_KOJO, "demo", "1.0.0"),
                note = "已卸掉",
                removed = pack(),
            ),
            copy,
        )
        assertTrue(state.installedRows.isEmpty())
        assertTrue("卸载后不留陈旧生效态", state.snapshot!!.gameState.isEmpty())
    }

    private fun key(): String = MarketGameEffect.keyOf(MarketContract.KIND_KOJO, "demo")
}
