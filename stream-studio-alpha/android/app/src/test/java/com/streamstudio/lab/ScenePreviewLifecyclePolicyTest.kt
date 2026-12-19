package com.streamstudio.lab

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenePreviewLifecyclePolicyTest {
    @Test
    fun allowsPreviewOnlyWhileEditorActivityIsStarted() {
        assertTrue(
            ScenePreviewLifecyclePolicy.shouldRenderScene(
                activityStarted = true,
                isFinishing = false,
                isDestroyed = false
            )
        )
        assertFalse(
            ScenePreviewLifecyclePolicy.shouldRenderScene(
                activityStarted = false,
                isFinishing = false,
                isDestroyed = false
            )
        )
    }

    @Test
    fun rejectsPreviewUpdatesWhenActivityIsFinishingOrDestroyed() {
        assertFalse(
            ScenePreviewLifecyclePolicy.shouldRenderScene(
                activityStarted = true,
                isFinishing = true,
                isDestroyed = false
            )
        )
        assertFalse(
            ScenePreviewLifecyclePolicy.shouldRenderScene(
                activityStarted = true,
                isFinishing = false,
                isDestroyed = true
            )
        )
    }
}
