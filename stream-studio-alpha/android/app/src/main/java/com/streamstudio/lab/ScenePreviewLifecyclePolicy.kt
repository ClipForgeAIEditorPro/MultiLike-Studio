package com.streamstudio.lab

internal object ScenePreviewLifecyclePolicy {
    fun shouldRenderScene(
        activityStarted: Boolean,
        isFinishing: Boolean,
        isDestroyed: Boolean
    ): Boolean = activityStarted && !isFinishing && !isDestroyed
}
