package com.eratw.port.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.io.File
import java.io.RandomAccessFile

/**
 * 诊断包专用屏上遥测：把 [EventJournal] 的尾部事件直接叠在游戏画面上。
 *
 * ## 为什么要它
 *
 * 弹窗选项「点了没反应」的分叉点在三条路上——命中不到按钮、命中被闸判假、
 * 交进去了但等待方拿到的是别的值。三条路的判别依据都已经落在 [EventJournal]
 * （`input.tap` / `input.tapRefused` / `input.submit` / `input.resolve`），
 * 但真机拿不回来：vivo 收走 logcat、大陆网络送不出报告、`run-as` 要连电脑。
 * 玩家截一张图 = 一段完整的因果链，比再问一轮「你点了哪里」便宜得多。
 *
 * ## 纪律
 *
 * - **只在诊断包出现**：调用点用 `BuildConfig.APPLICATION_ID.endsWith(".diag")` 这道
 *   编译期常量闸挡着，正式包里整段被 R8 摘掉（不留运行时分支）。
 * - **纯观察**：只读 `filesDir/eratw-events/events.jsonl` 的尾窗，不写、不改、
 *   不跟事件链抢锁（[EventJournal] 的写线程独占 append，本类只做一次 `RandomAccessFile`
 *   尾读）。读失败时保留上一屏内容，绝不把异常抛进组合。
 * - **不吃触摸**：没有 pointerInput/clickable，命中测试不进本节点，画布照常收点击。
 */
/** 屏上遥测浮层底色：≈66% 不透明黑，压住画面又不全遮（ARGB）。 */
private const val OVERLAY_BG_ARGB: Long = 0xA8000000

/** 屏上遥测文本色：终端诊断绿（ARGB），等宽小号字可读性最好。 */
private const val OVERLAY_TEXT_ARGB: Long = 0xFF7BFF7B

@Composable
internal fun DiagJournalOverlay() {
    val context = LocalContext.current
    var lines by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(context) {
        val file = File(File(context.filesDir, EventFilePolicy.DIR_NAME), EventFilePolicy.FILE_NAME)
        while (true) {
            val fresh = runCatching { tailLines(file, LINE_COUNT) }.getOrNull()
            if (fresh != null && fresh.isNotEmpty()) lines = fresh
            delay(POLL_MS)
        }
    }
    if (lines.isEmpty()) return
    Column(
        modifier = Modifier
            .background(Color(OVERLAY_BG_ARGB))
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        lines.forEach { line ->
            Text(
                text = line,
                color = Color(OVERLAY_TEXT_ARGB),
                fontSize = 9.sp,
                lineHeight = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

private const val POLL_MS = 400L

/** 屏上显示的条数：够放下「点了一下 → 命中 → 提交 → 等待结算」这一串。 */
private const val LINE_COUNT = 11

/** 只读文件尾 [TAIL_BYTES]，够盖住上面那串事件，不会把 256 KiB 全读进内存。 */
private const val TAIL_BYTES = 12 * 1024

/**
 * 取 [file] 尾部的 [count] 行并压成一行一条可读文本。
 *
 * 事件行形状见 `HostEventCodec.encode`：`{"v":1,"seq":N,"t":ms,"type":"...","payload":{...}}`。
 * 屏上空间只够一行，所以把 seq/type/payload 拼成 `N type k=v k=v`；解析不了的行原样保留
 * （宁可难看，也不能让取证面骗人）。
 */
private fun tailLines(file: File, count: Int): List<String> {
    if (!file.isFile) return emptyList()
    val bytes = RandomAccessFile(file, "r").use { raf ->
        val len = raf.length()
        val from = if (len > TAIL_BYTES) len - TAIL_BYTES else 0L
        raf.seek(from)
        val buf = ByteArray((len - from).toInt())
        raf.readFully(buf)
        buf
    }
    return bytes.toString(Charsets.UTF_8)
        .split('\n')
        .filter { it.isNotBlank() }
        .takeLast(count)
        .map(::compactEventLine)
}

private fun compactEventLine(raw: String): String {
    val seq = Regex("\"seq\":(\\d+)").find(raw)?.groupValues?.get(1) ?: "?"
    val type = Regex("\"type\":\"([^\"]+)\"").find(raw)?.groupValues?.get(1) ?: return raw
    val payload = raw.substringAfter("\"payload\":{", "").removeSuffix("}}")
        .replace("\",\"", " ")
        .replace("\"", "")
    return if (payload.isEmpty()) "$seq $type" else "$seq $type $payload"
}
