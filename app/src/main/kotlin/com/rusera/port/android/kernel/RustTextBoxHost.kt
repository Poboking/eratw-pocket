package com.rusera.port.android.kernel

import com.kotera.port.core.fn.TextBoxHost

/**
 * Rust 主链的控制台文本框宿主端口。
 *
 * 文本真源在 Rust `HostConsole.text_box`（脚本 `GETTEXTBOX` 直接读它，见
 * `eratw-vm-builtins/src/stateful/console.rs`）；宿主侧镜像缓存保证 `InputMirrorPort`
 * 在同一 UI 线程先 `setText` 后 `text` 立即一致，真实写回经 [postAction] 排进 VM 线程执行，
 * 绝不跨线程直调原生句柄。位置三元组只属宿主窗口布局缓存（原版 `SETTEXTBOX` 也只写文本），
 * 因此 `moveTextBox` / `resetTextBoxPos` 仅记本地坐标、不触碰文本。
 */
internal class RustTextBoxHost(
    private val postAction: ((RustKernelSession) -> Unit) -> Unit,
) : TextBoxHost {
    @Volatile
    private var mirrorText: String = ""

    @Volatile
    private var positionRect: IntArray? = null

    override val text: String
        get() = mirrorText

    override fun setText(text: String) {
        mirrorText = text
        postAction { session -> session.setTextBoxText(text) }
    }

    override fun moveTextBox(x: Int, y: Int, width: Int) {
        positionRect = intArrayOf(x, y, width)
    }

    override fun resetTextBoxPos() {
        positionRect = null
    }
}
