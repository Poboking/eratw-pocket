package com.eratw.port.android.render

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 当前 SurfaceView 的**真机取帧**（S4 P4-2 采集 / P4-3 对拍的数据入口）。
 *
 * ## 为什么是 PixelCopy 而不是 `renderer.readPixels()`
 *
 * `readPixels` 读的是原生 wgpu 会话的离屏缓冲；「玩家屏幕上到底显示了什么」还叠着
 * SurfaceView 合成、framing/stretch（P4-5 5g）与系统合成器。对拍要比的是**屏上那一张**，
 * 所以取帧必须走 [PixelCopy]——它拷的是 Surface 合成后的内容。
 *
 * ## 版本口径
 *
 * [PixelCopy.request] 是 API 24 引入的，但 `request(SurfaceView, …)` 这个重载
 * **API 26 (O) 才有**；minSdk 24 ⇒ 24/25 明确回一条「不支持」，不假装成功（静默产出空图正是
 * 对拍最怕的假绿）。
 *
 * ## 只给 debug 包
 *
 * 抓帧落 PNG 到 dev 目录，属于取证面而不是观测面：release 包（含玩家授权档）一律拒。
 * 判据是编译期 `FLAG_DEBUGGABLE`，与 `DevToolsHost.diagnosticsAllowed` 同一枚标记，
 * 不另设开关、不进 Intent、不采集任何个人数据。
 */
internal object WgpuFrameCapture {

    /** `PixelCopy.request(SurfaceView, …)` 的起始 API。 */
    const val MIN_API: Int = 26

    /** 等待抓帧完成的上限：PixelCopy 在 UI 线程走一次合成拷贝，正常几十 ms。 */
    private const val TIMEOUT_MS: Long = 3_000L

    /**
     * 抓帧前的判据（**纯函数**，JVM 单测直测）：返回 `null` = 可以抓，否则是人读的拒绝文本。
     *
     * 拒绝理由按「先环境、后数据」排：版本不支持 > 非 debug 包 > Surface 未就绪 > 尺寸为 0。
     */
    internal fun refusal(
        apiLevel: Int,
        debuggable: Boolean,
        surfaceValid: Boolean,
        width: Int,
        height: Int,
    ): String? = when {
        apiLevel < MIN_API ->
            "PixelCopy 抓帧需要 API $MIN_API+（本机 API $apiLevel）；24/25 不支持，改用 renderer 读回或桌面离屏"
        !debuggable -> "抓帧只给 debug 包（本包 FLAG_DEBUGGABLE=0）：取证面不进玩家授权档"
        !surfaceValid -> "Surface 尚未就绪（holder.surface 无效）：先让 wgpu 跑起来再抓"
        width <= 0 || height <= 0 -> "SurfaceView 尺寸为 ${width}x$height（未布局）：先等一帧再抓"
        else -> null
    }

    /**
     * 抓一帧到 [dest]（PNG）。**可在非 UI 线程调用**：内部 post 到主线程发起 PixelCopy，
     * 再阻塞等回执（DevTools 的 daemon 线程就是这么用的）。
     *
     * @return 一行结果文本（成功含路径/尺寸/字节数；失败含具体原因），**绝不抛**
     */
    fun capture(surfaceView: SurfaceView, dest: File): String = runCatching {
        val debuggable = surfaceView.context.applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val verdict = refusal(
            Build.VERSION.SDK_INT, debuggable,
            surfaceView.holder.surface.isValid, surfaceView.width, surfaceView.height,
        )
        if (verdict != null) return@runCatching verdict
        if (Build.VERSION.SDK_INT < MIN_API) return@runCatching "PixelCopy 需要 API $MIN_API+"
        copyOnMain(surfaceView, dest)
    }.getOrElse { e -> "抓帧异常：${e.javaClass.simpleName}: ${e.message}" }

    /** 主线程发起 + 后台等回执（调用方可能是 daemon 线程，也可能已经是主线程）。 */
    @RequiresApi(MIN_API)
    private fun copyOnMain(surfaceView: SurfaceView, dest: File): String {
        val width = surfaceView.width
        val height = surfaceView.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        val text = AtomicReference("抓帧超时（${TIMEOUT_MS}ms 内没有回执）")
        val main = Handler(Looper.getMainLooper())
        main.post {
            PixelCopy.request(
                surfaceView,
                bitmap,
                { result ->
                    text.set(
                        if (result == PixelCopy.SUCCESS) write(bitmap, dest, width, height)
                        else "PixelCopy 失败 rc=$result（${pixelCopyReason(result)}）",
                    )
                    latch.countDown()
                },
                main,
            )
        }
        latch.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        return text.get()
    }

    private fun write(bitmap: Bitmap, dest: File, width: Int, height: Int): String {
        dest.parentFile?.mkdirs()
        FileOutputStream(dest).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        return "抓帧成功 ${width}x$height → ${dest.absolutePath}（${dest.length()} B）"
    }

    /** PixelCopy 失败码 → 人读原因（`PixelCopy.ERROR_*` 的公开常量）。 */
    private fun pixelCopyReason(result: Int): String = when (result) {
        PixelCopy.ERROR_DESTINATION_INVALID -> "目标 Bitmap 失效"
        PixelCopy.ERROR_SOURCE_INVALID -> "源 Surface 失效（已销毁/重建中）"
        PixelCopy.ERROR_TIMEOUT -> "系统侧超时"
        PixelCopy.ERROR_SOURCE_NO_DATA -> "源没有可拷内容（还没出帧）"
        else -> "其它（见 Android PixelCopy 错误码）"
    }
}