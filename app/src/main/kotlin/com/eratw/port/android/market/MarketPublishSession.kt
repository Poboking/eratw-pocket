package com.eratw.port.android.market

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 发布会话的进程级落点（object 持有 Compose 快照状态）。
 *
 * ## 为什么状态不留在 Activity 成员里
 *
 * 打包 + 上传是一条**跨 Activity 生命周期**的后台线：旋转 / 深色切换 / 手电筒等任何重建都会
 * 换掉 Activity 实例，而上传线程回来要落屏的 [MarketPublishState]、作者选好的 [files]、
 * 面板开关，全都长在旧实例上——线程一回来写的是死实例，新实例却显示 Idle 空表单。
 * 作者看到「什么都没发生」，最自然的动作就是再点一次上传 = **重复开 PR**。
 *
 * 状态放进 object 后：重建只是换观察者，快照状态（mutableStateOf）天然跨实例存活；
 * [busy] / [cancelRequested] 两把闸与 [publisher] 的单飞闸也随进程存活，重建后
 * 「上传中锁表单 / 取消按钮」的语义原样接上。
 *
 * ## 边界与边界外
 *
 * - **进程被杀**：上传线程随之死亡、连接中断——Worker 收不到完整 Content-Length 必拒，
 *   不会留下半条 PR（这是通道设计送的天然安全）；代价是本轮表单与文件作废，作者重开重填。
 *   文件字节不落盘（几 MB 到几十 MB 的临时缓存只为一键发布，不值得常驻存储）。
 * - **不占市场安装互斥**：发布与安装零耦合，装卸包照常进行（与旧口径一致）。
 * - app 层单例先例：[com.eratw.port.android.UpdateDownloadService] 的伴生落盘；
 *   core 层「禁静态可变全局」的铁律不约束 app 壳层。
 */
object MarketPublishSession {

    /** 发布面板是否打开。上传中关面板被拦（线程还在跑，摘掉面板作者就看不到回执了）。 */
    var visible by mutableStateOf(false)

    /** 已选好的待发布文件（SAF 读成字节；路径相对包根，`files/` 前缀由打包器统一加）。 */
    var files by mutableStateOf<List<MarketPackBuilder.SourceFile>>(emptyList())

    /** 从已有 zip 解包时带出来的元数据（表单初值）；散文件发布时为 null。 */
    var prefill by mutableStateOf<MarketPackBuilder.Draft?>(null)

    /**
     * 正在读选中的文件（SAF 流读 / 解 zip）。
     *
     * 单独一格而不是塞进 [state]：读文件不是发布状态机的一档（没上传、没结果），但它是玩家
     * 按下「选择文件」之后那几秒的唯一反馈——几 MB 的 zip 解包、几十份 ERB 逐份读都会占住
     * 后台线程，界面上不给字就只剩「点了没反应」。
     */
    var reading by mutableStateOf(false)

    /** 发布流程状态（空闲 / 上传中 / 成功 / 失败 / 已取消）。 */
    var state by mutableStateOf<MarketPublishState>(MarketPublishState.Idle)

    /** 单飞闸：打包与上传都在后台线程，重复点按钮不该开第二条 PR。 */
    val busy = AtomicBoolean(false)

    /**
     * 「这一轮发布已经有人喊停了」：横跨「打包 → 上传」两段（取消可能落在打包期，
     * 那时上传器还没被调用），让作者在打包中途点取消也能真的停下来。
     */
    val cancelRequested = AtomicBoolean(false)

    /**
     * 上传器实例复用（不是每次现场 new）：[MarketPublisher] 的单飞闸是实例内的
     * AtomicBoolean，每次 new 等于那道闸恒开；取消上传也只认这一个实例上那条连接。
     */
    val publisher = MarketPublisher()

    /** 打开面板前的清场：每次发布从空表单起（残留上一次的预填会让人以为已经选好文件）。 */
    fun resetForNewSheet() {
        state = MarketPublishState.Idle
        files = emptyList()
        prefill = null
        reading = false
    }

    /** 宿主重建时是否要把面板自动弹回来（上传中 / 有回执没看，都不能静默吞掉）。 */
    fun shouldResurface(): Boolean = visible || busy.get() || state !is MarketPublishState.Idle
}
