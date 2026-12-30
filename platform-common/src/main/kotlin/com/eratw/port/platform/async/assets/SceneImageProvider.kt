package com.eratw.port.platform.async.assets

/**
 * 渲染侧按资源名取图的薄缝（ASYNC-P2 取图收口）。
 *
 * 生产实现 [AssetTableImageProvider] 把取图统一接到 core-async 的
 * `AssetTable.acquire`（[com.kotera.port.core.async.resource.AssetTable.load]）；
 * 台架 / 既有纯 JVM 测试可注入假实现。`SpriteBitmapSource` 只依赖本接口，
 * 不认识 AssetTable / 协程 / 邮箱，分层不后退。
 *
 * 本接口刻意泛型化产物类型 [B]（生产 `B = android.graphics.Bitmap`，纯 JVM 测试可用
 * String 等假产物），因此 platform 主源的这个缝文件**不 import android.**，不触发
 * `AndroidApiSurfaceGuardTest` 的 Android-API 面登记；Android 位图类型只出现在已登记的
 * `SpriteBitmapSource`（消费方）与 app 侧装配层。
 *
 * 线程口径：[bitmap] 可在 UI 线程（`onDraw`）与 VM 线程（HTML 展平查尺寸）调用，
 * 实现必须并发安全；未就绪时返回 null 并自行触发一次 [request]（单飞由 AssetTable 保证）。
 *
 * @param B 解码产物类型；生产为 `android.graphics.Bitmap`。
 */
interface SceneImageProvider<B> {

    /**
     * 查一张已就绪的位图；未就绪 / 未挂载返回 null，并触发一次异步装载（[request]）。
     * 返回 null 与 `SpriteBitmapSource` 既有「这帧没有像素」分支同口径，不新造缺图语义。
     */
    fun bitmap(resource: String): B?

    /**
     * 显式请求装载一张资源图（预取 / 未就绪补请求）；单飞、代际、失败重试均归 AssetTable。
     */
    fun request(resource: String)
}
