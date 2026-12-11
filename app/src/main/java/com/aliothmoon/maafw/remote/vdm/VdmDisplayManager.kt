package com.aliothmoon.maafw.remote.vdm

import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.view.Display
import android.view.Surface
import com.aliothmoon.maafw.BuildConfig
import com.aliothmoon.maafw.bridge.NativeBridgeLib
import com.aliothmoon.maafw.constant.DefaultDisplayConfig
import com.aliothmoon.maafw.remote.internal.DisplayLifecycle
import com.aliothmoon.maafw.remote.internal.RemoteUtils
import com.aliothmoon.maafw.third.FakeContext
import com.aliothmoon.maafw.third.Ln
import com.aliothmoon.maafw.third.wrappers.ServiceManager
import com.aliothmoon.maafw.third.wrappers.WindowManager
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Android 14+ 的后台虚拟屏实现，独立于旧的 [com.aliothmoon.maafw.remote.internal.VirtualDisplayManager]。
 *
 * 只接受 VDM 路径：进程必须是 shell（uid 2000），通过 `cmd companiondevice associate`
 * 建立 app-streaming 关联，再用 VirtualDevice 创建独立 display group 的 720p 虚拟屏。
 * 不保留 DisplayManager 降级路径，避免把 VDM 的生命周期和旧实现混在一起。
 */
@SuppressLint("NewApi")
object VdmDisplayManager {

    private const val TAG = "VdmDisplay"
    private const val STATE_IDLE = 0
    private const val STATE_CAPTURING = 1

    private const val USER_ID = 0
    private const val STREAMING_PROFILE = "android.app.role.COMPANION_DEVICE_APP_STREAMING"
    private const val ASSOCIATION_TIMEOUT_MS = 17_000L
    private const val DISPLAY_TIMEOUT_MS = 2_000L
    private const val POLL_MS = 100L

    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_TOUCH_FEEDBACK_DISABLED = 1 shl 13
    private const val FLAG_OWN_FOCUS = 1 shl 14
    private const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16

    private val DISPLAY_FLAGS =
        FLAG_SUPPORTS_TOUCH or FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_TRUSTED or
            FLAG_TOUCH_FEEDBACK_DISABLED or FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED

    const val DISPLAY_NONE = -1
    const val FLAG_TIER_NONE = -1

    data class DisplayConfig(
        val width: Int = DefaultDisplayConfig.WIDTH,
        val height: Int = DefaultDisplayConfig.HEIGHT,
        val dpi: Int = DefaultDisplayConfig.DPI,
    )

    private class Session(
        val device: VirtualDeviceManager.VirtualDevice,
        val display: VirtualDisplay,
        val surface: Surface,
    )

    private val state = AtomicInteger(STATE_IDLE)
    private val config = AtomicReference(DisplayConfig())
    private val displayId = AtomicInteger(DISPLAY_NONE)

    private var session: Session? = null
    private var associationActive = false

    private val address: String by lazy {
        associationAddress(BuildConfig.APPLICATION_ID, USER_ID)
    }

    fun start(): Int = synchronized(DisplayLifecycle.lock) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Ln.e("$TAG: VDM requires Android 14 (API 34), current=${Build.VERSION.SDK_INT}")
            return DISPLAY_NONE
        }
        if (!state.compareAndSet(STATE_IDLE, STATE_CAPTURING)) {
            Ln.w("$TAG: start ignored, already capturing")
            return displayId.get()
        }
        startInternal()
    }

    fun stop(): Unit = synchronized(DisplayLifecycle.lock) {
        if (!state.compareAndSet(STATE_CAPTURING, STATE_IDLE)) {
            return
        }
        releaseResources()
        Ln.i("$TAG: stopped")
    }

    fun restart(): Unit = synchronized(DisplayLifecycle.lock) {
        if (state.get() != STATE_CAPTURING) {
            return
        }
        releaseResources()
        startInternal()
    }

    fun setResolution(width: Int, height: Int, dpi: Int = config.get().dpi): Unit =
        synchronized(DisplayLifecycle.lock) {
            val newConfig = DisplayConfig(width, height, dpi)
            val oldConfig = config.getAndSet(newConfig)
            if (state.get() == STATE_CAPTURING && oldConfig != newConfig) {
                Ln.i("$TAG: resolution changed ${oldConfig.width}x${oldConfig.height} -> ${width}x$height")
                restart()
            }
        }

    fun getDisplayId(): Int = displayId.get()

    /** 帧缓冲和触摸坐标空间都按它算，native controller 的 screen_resolution 必须一致。 */
    fun getConfig(): DisplayConfig = config.get()

    /** VDM 只有一条路径；保留接口给外壳查询兼容档，固定返回 -1。 */
    fun getFlagTier(): Int = FLAG_TIER_NONE

    private fun startInternal(): Int {
        try {
            check(Process.myUid() == Process.SHELL_UID && Os.geteuid() == Process.SHELL_UID) {
                "VDM owner must be shell uid 2000, uid=${Process.myUid()}, euid=${Os.geteuid()}"
            }

            val association = ensureAssociation()
            associationActive = true
            val cfg = config.get()
            val surface = NativeBridgeLib.setupNativeCapturer(cfg.width, cfg.height)
                ?: error("setupNativeCapturer returned null")
            val device = VdmServiceManager.getVirtualDeviceManager()
                .createVirtualDevice(association.id, true)
            val display = try {
                device.createVirtualDisplay(
                    VirtualDisplayConfig.Builder(
                        DefaultDisplayConfig.VD_NAME,
                        cfg.width,
                        cfg.height,
                        cfg.dpi,
                    )
                        .setSurface(surface)
                        .setFlags(DISPLAY_FLAGS)
                        .build()
                )
            } catch (failure: Throwable) {
                runCatching { device.close() }.onFailure { failure.addSuppressed(it) }
                runCatching { surface.release() }.onFailure { failure.addSuppressed(it) }
                throw failure
            }

            try {
                awaitDisplayReady(display.display)
            } catch (failure: Throwable) {
                releaseDisplay(display)
                runCatching { device.close() }.onFailure { failure.addSuppressed(it) }
                runCatching { surface.release() }.onFailure { failure.addSuppressed(it) }
                throw failure
            }

            session = Session(device, display, surface)
            val id = display.display.displayId
            displayId.set(id)
            Ln.i(
                "$TAG: started displayId=$id, group=${displayGroupId(id)}, " +
                    "size=${cfg.width}x${cfg.height}@${cfg.dpi}, " +
                    "flags=${describeDisplayFlags(display.display.flags)}"
            )
            fixDisplay(display, cfg)
            return id
        } catch (failure: Throwable) {
            Ln.e("$TAG: start failed", failure)
            runCatching { releaseResources() }.onFailure { Ln.e("$TAG: cleanup after failure failed", it) }
            state.set(STATE_IDLE)
            return DISPLAY_NONE
        }
    }

    private fun releaseResources() {
        session?.let(::releaseSession)
        session = null
        displayId.set(DISPLAY_NONE)
        if (associationActive) {
            associationActive = false
            runCatching { removeAssociation() }.onFailure { Ln.w("$TAG: remove association failed", it) }
        }
        NativeBridgeLib.releaseNativeCapturer()
    }

    private fun releaseSession(active: Session) {
        runCatching { releaseDisplay(active.display) }
            .onFailure { Ln.w("$TAG: release display failed", it) }
        runCatching { active.device.close() }
            .onFailure { Ln.w("$TAG: close device failed", it) }
        runCatching { active.surface.release() }
            .onFailure { Ln.w("$TAG: release surface failed", it) }
    }

    private fun releaseDisplay(display: VirtualDisplay) {
        try {
            display.setSurface(null)
        } finally {
            display.release()
        }
    }

    private fun fixDisplay(display: VirtualDisplay, cfg: DisplayConfig) {
        val wm = ServiceManager.getWindowManager()
        val id = display.display.displayId

        // 不设的话虚拟屏上的输入框一拿焦点，用户输入法会弹到主屏且收不回去。
        runCatching { wm.setDisplayImePolicy(id, WindowManager.DISPLAY_IME_POLICY_HIDE) }
            .onFailure { Ln.w("$TAG: setDisplayImePolicy(HIDE) failed: ${it.message}") }

        val physicalRotation = runCatching { wm.rotation }.getOrDefault(-1)
        if (display.display.rotation == Surface.ROTATION_0) return

        runCatching {
            wm.freezeRotation(id, Surface.ROTATION_0)
            Ln.i("$TAG: freezeRotation done, rotation=${display.display.rotation}")
        }.onFailure { Ln.w("$TAG: freezeRotation failed: ${it.message}") }

        if (physicalRotation == Surface.ROTATION_0) {
            runCatching {
                wm.setForcedDisplaySize(id, cfg.width, cfg.height)
                Ln.i("$TAG: setForcedDisplaySize(${cfg.width}x${cfg.height}) applied")
            }.onFailure { Ln.w("$TAG: setForcedDisplaySize failed: ${it.message}") }
        }
    }

    private fun ensureAssociation(): AssociationInfo {
        findAssociation()?.let { existing ->
            if (!requiresProfileMigration(existing.deviceProfile, Build.VERSION.SDK_INT)) {
                Ln.i("$TAG: association reused id=${existing.id} address=$address")
                return existing
            }
            Ln.i("$TAG: migration profile ${existing.deviceProfile} -> $STREAMING_PROFILE")
            removeAssociation()
        }

        try {
            val exitCode = RemoteUtils.shellExec(buildAssociateCommand(address, Build.VERSION.SDK_INT))
            check(exitCode == 0) { "companiondevice associate failed ($exitCode)" }
            val created = awaitAssociation() ?: error("Companion association was not created")
            Ln.i("$TAG: association created id=${created.id} address=$address")
            return created
        } catch (failure: Throwable) {
            // 命令已受理但关联晚到时也要清掉，避免下一轮复用半成品。
            runCatching { removeAssociation() }.onFailure { failure.addSuppressed(it) }
            throw failure
        }
    }

    private fun findAssociation(): AssociationInfo? = runCatching {
        VdmServiceManager.getCompanionDeviceManager()
            .getAssociations(FakeContext.PACKAGE_NAME, USER_ID)
            .firstOrNull { address.equals(it.deviceMacAddress?.toString(), ignoreCase = true) }
    }.onFailure { Ln.w("$TAG: read associations failed", it) }.getOrNull()

    private fun awaitAssociation(): AssociationInfo? {
        val deadline = SystemClock.elapsedRealtime() + ASSOCIATION_TIMEOUT_MS
        do {
            findAssociation()?.let { return it }
            SystemClock.sleep(POLL_MS)
        } while (SystemClock.elapsedRealtime() < deadline)
        return findAssociation()
    }

    private fun removeAssociation() {
        if (findAssociation() == null) return
        val exitCode = RemoteUtils.shellExec(
            "cmd companiondevice disassociate $USER_ID ${FakeContext.PACKAGE_NAME} $address"
        )
        check(exitCode == 0) { "companiondevice disassociate failed ($exitCode)" }
        check(awaitAssociationRemoval()) { "Companion association was not removed" }
        Ln.i("$TAG: association removed address=$address")
    }

    private fun awaitAssociationRemoval(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + ASSOCIATION_TIMEOUT_MS
        do {
            if (findAssociation() == null) return true
            SystemClock.sleep(POLL_MS)
        } while (SystemClock.elapsedRealtime() < deadline)
        return findAssociation() == null
    }

    private fun awaitDisplayReady(display: Display) {
        val deadline = SystemClock.elapsedRealtime() + DISPLAY_TIMEOUT_MS
        do {
            if (displayGroupId(display.displayId) > 0 && display.state == Display.STATE_ON) return
            SystemClock.sleep(20L)
        } while (SystemClock.elapsedRealtime() < deadline)
        error(
            "VDM display not ready: id=${display.displayId}, " +
                "group=${displayGroupId(display.displayId)}, state=${display.state}"
        )
    }

    private fun displayGroupId(displayId: Int): Int =
        runCatching { ServiceManager.getDisplayManager().getDisplayGroupId(displayId) }.getOrDefault(-1)

    internal fun associationAddress(appId: String, userId: Int): String {
        val hash = 31 * appId.hashCode() + userId
        return String.format(
            Locale.ROOT,
            "02:4D:41:%02X:%02X:%02X",
            hash ushr 16 and 0xff,
            hash ushr 8 and 0xff,
            hash and 0xff,
        )
    }

    internal fun buildAssociateCommand(address: String, sdkInt: Int): String = buildString {
        append("cmd companiondevice associate $USER_ID ${FakeContext.PACKAGE_NAME} $address")
        if (sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            append(" $STREAMING_PROFILE false")
        }
    }

    internal fun requiresProfileMigration(profile: String?, sdkInt: Int): Boolean =
        sdkInt >= Build.VERSION_CODES.VANILLA_ICE_CREAM && profile != STREAMING_PROFILE

    /** Display 的隐藏位；仅用于日志，不参与任何降档判断。 */
    @SuppressLint("WrongConstant")
    internal fun describeDisplayFlags(flags: Int): String = listOf(
        1 shl 7 to "TRUSTED",
        1 shl 8 to "OWN_DISPLAY_GROUP",
        1 shl 9 to "ALWAYS_UNLOCKED",
        1 shl 10 to "TOUCH_FEEDBACK_DISABLED",
        1 shl 11 to "OWN_FOCUS",
        1 shl 12 to "STEAL_TOP_FOCUS_DISABLED",
    ).filter { (bit, _) -> flags and bit != 0 }
        .joinToString(prefix = "[", postfix = "]") { it.second }
}
