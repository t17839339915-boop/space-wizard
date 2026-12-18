package com.moodwizard.space

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class MagicLaunchTest {
    @Test
    fun opensInHeadset() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val i = checkNotNull(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName))
        val a = inst.startActivitySync(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        inst.waitForIdleSync()
        assertFalse(a.isDestroyed)
        assertTrue(ctx.assets.list("").orEmpty().toList().containsAll(signs.map { it + ".glb" }))
    }
}
