package com.eratw.port.android.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * 状态点 + 一句话（WORKSHOP-1 起用的可复用资产）。
 *
 * 用在「一行记录处于哪一档」这种**离散状态**上：已启用 / 未生效 / 待启用。颜色只是第二信号，
 * 文本本身已经说清状态（色盲与灰度屏下仍可读）；点只有 6dp，不抢行内主行动的视觉重量。
 *
 * 与 [ShellTag] 的分工：`ShellTag` 是带边框的提醒签（实验性、待处理），面积大、会抢眼；
 * 本件是行内读数，永远贴着一句话，同屏出现多枚也不吵。与 [ShellListBadge] 的分工：
 * badge 是中性分类（kind / 版本），本件允许带语义色。
 *
 * 换档（待启用 → 已启用）时点与字一起走一段 [ShellMotion.content] 的色过渡：状态是「同一枚
 * 读数换了档」，不是「旧读数消失、新读数出现」；文本本身仍是主信号，动效只负责把这次变化
 * 标出来。Compose 的动画时长受系统「移除动画」偏好约束，关掉动效时直接落到终态。
 */
@Composable
fun ShellStatusDot(
    text: String,
    tone: Color,
    modifier: Modifier = Modifier,
) {
    val ink by animateColorAsState(
        targetValue = tone,
        animationSpec = ShellMotion.content(),
        label = "shell-status-tone",
    )
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(ink),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            color = ink,
            style = ShellType.Label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
