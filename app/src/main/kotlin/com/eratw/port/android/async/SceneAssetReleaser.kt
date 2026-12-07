package com.eratw.port.android.async

/** 场景代际切换时的资源收口面：oldGeneration 的在途/暂存/已挂载产物一律作废。 */
interface SceneAssetReleaser {
    fun onGenerationChanged(oldGeneration: Long, newGeneration: Long)
}

/** 当前装配的收口实现；未装配为 null（此时 GameHost 打一行诊断，不静默）。 */
object SceneAssetReleasers {
    @Volatile var current: SceneAssetReleaser? = null
}
