package com.aliothmoon.maafw.remote.internal

import android.os.SystemClock
import com.aliothmoon.maafw.third.Ln
import com.aliothmoon.maafw.third.wrappers.ServiceManager
import com.aliothmoon.maafw.util.RomInfo

/**
 * HyperOS 主屏防变暗保活。
 *
 * 小米 HyperOS 持主屏常亮约 180 秒后会降级到 POLICY_DIM 并屏蔽触控；虚拟屏如果落在独立电源组，
 * 只给虚拟屏发 userActivity 不会刷新主屏，之后点击会被系统吞掉。这里在主屏仍醒着时每 32 秒补一次
 * 主屏 userActivity，不主动点亮已熄灭的主屏。
 *
 * 单独成文件，避免和 PowerController 的既有 rebase 改动混在一起。
 */
object PrimaryScreenAntiDim {
    private const val TAG = "PrimaryScreenAntiDim"
    private const val PRIMARY_DISPLAY_ID = 0
    private const val INTERVAL_MS = 32_000L

    private val lock = Any()
    private var displayId = -1
    private var thread: Thread? = null

    fun start(targetDisplayId: Int) {
        if (!RomInfo.isXiaomi || targetDisplayId == PRIMARY_DISPLAY_ID) {
            return
        }
        synchronized(lock) {
            displayId = targetDisplayId
            if (thread != null) {
                return
            }
            Ln.i("$TAG: start for displayId=$targetDisplayId")
            thread = Thread(::run).apply {
                name = "primary-anti-dim"
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            displayId = -1
            // 线程自己退出；不 join，避免在 binder / 电源回收路径上卡住
        }
    }

    private fun run() {
        while (true) {
            val target = synchronized(lock) {
                if (displayId == -1) {
                    thread = null
                    return
                }
                displayId
            }
            if (shouldPokePrimary(target)) {
                runCatching { ServiceManager.getPowerManager().userActivity(PRIMARY_DISPLAY_ID) }
                    .onFailure { Ln.w("$TAG: primary userActivity failed", it) }
            }
            SystemClock.sleep(INTERVAL_MS)
        }
    }

    private fun shouldPokePrimary(targetDisplayId: Int): Boolean {
        if (targetDisplayId == PRIMARY_DISPLAY_ID || !RomInfo.isXiaomi) {
            return false
        }
        val ownPowerGroup = runCatching {
            ServiceManager.getDisplayManager().getDisplayGroupId(targetDisplayId) > 0
        }.getOrDefault(false)
        if (!ownPowerGroup) {
            return false
        }
        return runCatching {
            ServiceManager.getPowerManager().isScreenOnOrNull(PRIMARY_DISPLAY_ID) == true
        }.getOrDefault(false)
    }
}
