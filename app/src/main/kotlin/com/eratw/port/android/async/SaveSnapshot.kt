package com.eratw.port.android.async

import com.kotera.port.core.fn.EmDataNames
import com.kotera.port.core.save.SaveCapture
import com.kotera.port.core.save.SaveCodec
import com.kotera.port.core.save.SaveConfig
import com.kotera.port.core.save.SaveWiring
import com.kotera.port.core.vars.ModCsvValueBagSink
import com.kotera.port.core.vars.VariableStore

/**
 * 异步存档的目标档型。
 *
 * - [NORMAL]：普通槽档 `save{no:00}.sav`，走 [SaveCapture.normal]（生产路 `emitNormal` 同段序）；
 * - [GLOBAL]：全局档 `global.sav`，走 [SaveCapture.global]（生产路 `emitGlobal` 同段序）。
 */
internal enum class SaveSnapshotKind { NORMAL, GLOBAL }

/**
 * 一次异步快照的可选项（与同步 `FileSystemOps.saveData` 生产二进制路同源的序列化参数）。
 *
 * @param text 普通档描述文本（`SAVEDATA_TEXT`）；全局档忽略（原版恒空串）
 * @param config 落盘策略；null = 从 [SaveWiring.of] 现读，再缺省 [SaveConfig.DEFAULT]
 * @param emData EM 扩展段名字表；null = 按 [kind] 从 `SaveWiring.emSets` 取 save / global
 * @param sink 普通档 Mod CSV 值袋收集器（角色块旁挂）；null = 不收集
 */
internal data class SaveSnapshotOptions(
    val text: String = "",
    val config: SaveConfig? = null,
    val emData: EmDataNames? = null,
    val sink: ModCsvValueBagSink? = null,
)

/**
 * 异步存档管线的**真实 snapshot 生产者**：把 core-vm 既有序列化段接到 [AsyncSavePipeline]。
 *
 * ## 为什么走公开物化入口而不是 `emitNormal` / `emitGlobal`
 *
 * `SaveCapture.emitNormal` / `emitGlobal` 是 core-vm 模块内 `internal` 发射口（逐条目直写
 * `SaveFormat.SaveWriter`，零拷贝列视图），`:app` 模块不可见。本对象复用其**公开物化入口**
 * [SaveCapture.normal] / [SaveCapture.global]：它们内部先以同一发射口写进字节缓冲、再用同一
 * 解码器读回 `com.kotera.port.core.data.save.SaveData`；core-vm 的
 * `SaveStreamByteIdentityTest` 已钉死物化产物与流式发射产物逐字节一致，随后经 [SaveCodec.write]
 * 编码成与同步 `FileSystemOps.saveData` 同格式的容器字节。app 侧不手写任何条目枚举。
 *
 * ## 段序对应（与 `FileSystemOps.saveData` 生产二进制路同源）
 *
 * 普通档（`SaveCapture.emitNormal`，SaveCapture.kt:105-140）：头四字段
 * （fileType / gameCode / version / text）→ 角色数 + 每角色块（`EOC`）→ 变量段（`EOF`）
 * → 顶层未认领切片 → EM 扩展段（`EmDataPools.emitSnapshot`，`EOF`）→ EM 未认领切片。
 *
 * 全局档（`SaveCapture.emitGlobal`，SaveCapture.kt:146 起）：头三字段
 * （fileType / gameCode / version，text 恒空串）→ 全局变量段（`EOF`）→ 未认领切片
 * → EM 扩展段（`EOF`）→ EM 未认领切片。
 *
 * EM 段由 `SaveCapture` 内部调 `EmDataPools.emitSnapshot` 写出，本对象不单独调
 * `EmDataPools.snapshot`（后者同为 core-vm `internal`，且本就包含在 `emitNormal/emitGlobal`
 * 的发射序列里，不另接以免漏段或重复）。
 *
 * ## 线程与副作用
 *
 * [produce] 是纯内存序列化：**只在 VM 线程调用、绝不落盘**（不碰 `java.io.File`）；
 * 落盘由管线 io 线程的 `AtomicFile.write` 负责。`config` / `emData` 缺省时从
 * [SaveWiring.of] 现读（与 `FileSystemOps` 构造缺省同源），未装配则回退 [SaveConfig.DEFAULT]
 * 与 [EmDataNames.EMPTY]。
 */
internal object SaveSnapshot {

    /**
     * 产出指定档型的存档字节。
     *
     * @param store 会话变量池（与 `FileSystemOps.saveData` 同源的那套）
     * @param kind 普通槽档或全局档
     * @param options 文本 / 落盘策略 / EM 名字表 / Mod 值袋等可选项，缺省走同源装配
     */
    fun produce(
        store: VariableStore,
        kind: SaveSnapshotKind,
        options: SaveSnapshotOptions = SaveSnapshotOptions(),
    ): ByteArray {
        val wiring = SaveWiring.of(store)
        val effectiveConfig = options.config ?: wiring?.config ?: SaveConfig.DEFAULT
        val effectiveEmData = options.emData ?: when (kind) {
            SaveSnapshotKind.NORMAL -> wiring?.emSets?.save ?: EmDataNames.EMPTY
            SaveSnapshotKind.GLOBAL -> wiring?.emSets?.global ?: EmDataNames.EMPTY
        }
        val compressed = effectiveConfig.systemSaveInBinary && effectiveConfig.zipSaveData
        val data = when (kind) {
            SaveSnapshotKind.NORMAL ->
                SaveCapture.normal(store, options.text, compressed, effectiveEmData, options.sink)
            SaveSnapshotKind.GLOBAL ->
                SaveCapture.global(store, compressed, effectiveEmData)
        }
        return SaveCodec.write(data, store.registry, effectiveConfig)
    }

    /**
     * 构造绑定会话的 [AsyncSaveSnapshotProducer]，供 `AsyncSavePipeline` 构造注入。
     *
     * 返回的生产者在管线 VM 线程回调时才执行 [produce]，调用方无需自行持有字节。
     */
    fun producer(
        store: VariableStore,
        kind: SaveSnapshotKind,
        options: SaveSnapshotOptions = SaveSnapshotOptions(),
    ): AsyncSaveSnapshotProducer = AsyncSaveSnapshotProducer {
        produce(store, kind, options)
    }
}
