package com.eratw.port.android.ui

import androidx.compose.foundation.layout.height
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 一条发丝分隔线：把「说明」与「按钮区」切开，不引入新的底色。 */
@Composable
internal fun EratwHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier.height(1.dp), color = EratwInk.border(), thickness = 1.dp)
}
