package com.eratw.port.android.hybrid

import android.graphics.Bitmap
import com.eratw.port.platform.image.SpriteThumbCache

/**
 * 进程级缩略图缓存的「懒建 + 认主」句柄（照 [com.eratw.port.android.RenderOpenStatusEntry] 的
 * install/uninstall 范式）。
 *
 * ## 为什么是一个只在这里存在的句柄
 *
 * - **不放 core**：core 是纯 JVM 引擎层，禁 Android API；缩略图缓存的生产实例是
 *   [SpriteThumbCache]`<Bitmap>`（[com.eratw.port.platform.image.newBitmapThumbCache]），
 *   Bitmap 属于 Android 平台面。core 若持有它，等于把图形对象拖进引擎语义层。
 * - **不放 platform**：platform 里的 [SpriteThumbCache] 不知道自己属于哪个进程/哪一局；
 *   谁安装、谁关停、换主时旧实例怎么办，是**壳层装配职责**（会话生命周期归 GameHost）。
 *   本对象只做「谁装的谁摘」这一件事，不含任何解码 / 绘制 / 预算逻辑。
 * - **为什么懒建**：约 16 MiB 预算与一个后台解码线程只在玩家真的遇到声明式图片槽
 *   （[com.kotera.port.render.api.RenderNode.ImageSlot]）时才值得付；混合界面关、本局没人画图时
 *   一块内存与一条线程都不该起。所以 [install] 只登记工厂，[currentOrCreate] 才建，
 *   [currentOrNull] 永远只读（MemoryGovernor 的 trim / 账面读数用它，绝不在内存压力路径上
 *   顺手创建一个缓存 —— 那会在最缺内存的时刻再要 16 MiB）。
 *
 * ## 认主语义（与 RenderOpenStatusEntry 同口径）
 *
 * 宿主重装时序不保证「旧 owner 先卸载、新 owner 后安装」：[uninstall] 只对**当前 owner** 生效，
 * 免得后装的口子被前一个的卸载顺手抹掉。重复 [install] 以最后一次为准（后者生效）；
 * 换主时旧实例就地 close，下一次图片槽请求按新工厂重建。
 *
 * 线程纪律：install / uninstall 在装配期（主线程）调用；[currentOrCreate] 可能被多个
 * ImageSlot 组合并发调用，故用 @Volatile + synchronized 双检，并发首用只建一个实例。
 */
internal object SpriteThumbCacheHolder {

    /** 创建工厂；null = 没有任何一方 install 过（此时 [currentOrCreate] 恒返回 null）。 */
    @Volatile
    private var factory: (() -> SpriteThumbCache<Bitmap>)? = null

    /** 已建实例；null = 还没人请求过（懒建口径）或已卸载。 */
    @Volatile
    private var live: SpriteThumbCache<Bitmap>? = null

    /** 当前认主方；只有它能 [uninstall]。 */
    @Volatile
    private var wiredOwner: Any? = null

    private val lock = Any()

    /**
     * 登记工厂并认主（重复安装 = 后者生效，同一 owner 重复安装幂等）。
     *
     * 只登记、不创建：真正实例化推迟到第一个 [currentOrCreate]。换主时旧实例被 close（不泄漏
     * worker 线程与缓存字节），已拿到旧实例的调用方 get 恒返 null，自然退回 altText 占位。
     */
    fun install(owner: Any, factory: () -> SpriteThumbCache<Bitmap>) {
        val previous: SpriteThumbCache<Bitmap>?
        synchronized(lock) {
            previous = live
            wiredOwner = owner
            this.factory = factory
            live = null
        }
        previous?.close()
    }

    /** 只读当前实例；没安装过 / 还没懒建出来 / 已卸载一律 null。绝不在本方法里创建。 */
    fun currentOrNull(): SpriteThumbCache<Bitmap>? = live

    /**
     * 取当前实例，没有就按已登记的工厂建一个（并发首用只建一个）。
     *
     * @return null = 没有任何一方 install 过（壳层没接这一路，图片槽按 altText 占位）。
     */
    fun currentOrCreate(): SpriteThumbCache<Bitmap>? {
        live?.let { return it }
        return synchronized(lock) {
            live ?: factory?.invoke()?.also { live = it }
        }
    }

    /** 摘掉句柄：只有当前 owner 能摘；被摘掉的实例就地 close。 */
    fun uninstall(owner: Any) {
        val dropped: SpriteThumbCache<Bitmap>?
        synchronized(lock) {
            if (wiredOwner !== owner) return
            dropped = live
            live = null
            factory = null
            wiredOwner = null
        }
        dropped?.close()
    }

    /** 测试用：清空认主与实例（不假设当前 owner 是谁）。 */
    internal fun resetForTest() {
        val dropped: SpriteThumbCache<Bitmap>?
        synchronized(lock) {
            dropped = live
            live = null
            factory = null
            wiredOwner = null
        }
        dropped?.close()
    }
}
