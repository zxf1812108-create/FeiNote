package com.feiji.bulletnotes.data

import android.content.Context
import android.os.SystemClock
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * 可选的应用安全锁管理器（默认关闭）：
 * - 支持系统指纹/面容以及无指纹设备（含墨水屏）自动回退到系统锁屏 PIN/图案/密码；
 * - 未设置任何系统锁屏验证的设备（如无锁屏墨水屏）自动降级为仅保持本地数据库透明硬件加密，绝不把用户锁在门外；
 * - 使用单调时钟 SystemClock.elapsedRealtime() 计算退后台宽限时间，防系统改时绕过。
 */
object AppLockManager {
    private const val PREFS_NAME = "feiji_app_lock_prefs_v1"
    private const val KEY_ENABLED = "app_lock_enabled"
    private const val KEY_GRACE_PERIOD_MS = "app_lock_grace_period_ms"

    const val DEFAULT_GRACE_PERIOD_MS = 10 * 60_000L // 默认退后台 10 分钟内免重验

    val GRACE_PERIOD_OPTIONS: List<Pair<String, Long>> = listOf(
        "立即" to 0L,
        "1分" to 60_000L,
        "5分" to 5 * 60_000L,
        "10分" to 10 * 60_000L,
        "30分" to 30 * 60_000L
    )

    // BIOMETRIC_WEAK | DEVICE_CREDENTIAL 兼容 Android 7 (API 24) 至 Android 15 (API 35)，
    // 既支持指纹/面容，也在无指纹设备上自动支持锁屏 PIN/图案/密码。
    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    @Volatile
    private var sessionUnlocked: Boolean = false

    @Volatile
    private var lastBackgroundElapsedMs: Long = 0L

    @Volatile
    private var isAuthenticating: Boolean = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAppLockEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(KEY_ENABLED, false)
    }

    fun setAppLockEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        sessionUnlocked = true
        lastBackgroundElapsedMs = 0L
    }

    fun getGracePeriodMs(context: Context): Long {
        val stored = prefs(context).getLong(KEY_GRACE_PERIOD_MS, DEFAULT_GRACE_PERIOD_MS)
        return if (stored < 0L) DEFAULT_GRACE_PERIOD_MS else stored
    }

    fun setGracePeriodMs(context: Context, graceMs: Long) {
        prefs(context).edit().putLong(KEY_GRACE_PERIOD_MS, graceMs.coerceAtLeast(0L)).apply()
    }

    /** 检查当前设备是否具备指纹/面容或系统锁屏密码能力。 */
    fun canAuthenticate(context: Context): Boolean {
        val status = BiometricManager.from(context.applicationContext)
            .canAuthenticate(ALLOWED_AUTHENTICATORS)
        return status == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun isSessionUnlocked(): Boolean = sessionUnlocked

    fun isPromptActive(): Boolean = isAuthenticating

    fun markUnlocked() {
        sessionUnlocked = true
        lastBackgroundElapsedMs = 0L
    }

    fun onAppBackgrounded(context: Context) {
        if (!isAppLockEnabled(context) || isAuthenticating) return
        val graceMs = getGracePeriodMs(context)
        if (graceMs == 0L) {
            sessionUnlocked = false
            lastBackgroundElapsedMs = 0L
        } else if (sessionUnlocked) {
            lastBackgroundElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    /**
     * 判断冷启动或回到前台时是否需要验证解锁。
     * 若用户后续在系统设置中移除了全部指纹与锁屏密码，自动降级放行并保持数据库透明加密，避免死锁。
     */
    fun shouldRequireUnlock(context: Context): Boolean {
        if (!isAppLockEnabled(context)) {
            sessionUnlocked = true
            lastBackgroundElapsedMs = 0L
            return false
        }
        if (!canAuthenticate(context)) {
            sessionUnlocked = true
            lastBackgroundElapsedMs = 0L
            return false
        }
        if (!sessionUnlocked) {
            return true
        }
        val bgAt = lastBackgroundElapsedMs
        if (bgAt > 0L) {
            val elapsed = SystemClock.elapsedRealtime() - bgAt
            val graceMs = getGracePeriodMs(context)
            if (elapsed >= graceMs) {
                sessionUnlocked = false
                lastBackgroundElapsedMs = 0L
                return true
            }
            // 仍在宽限时间内：清除后台时间戳继续当前已解锁会话
            lastBackgroundElapsedMs = 0L
        }
        return false
    }

    /** 根据应用锁开关同步窗口防截屏标记（开启时阻止系统最近任务列表截取笔记缩略图）。 */
    fun syncWindowSecureFlag(activity: FragmentActivity) {
        if (isAppLockEnabled(activity)) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** 调起系统生物识别或锁屏密码验证弹窗。 */
    fun authenticate(
        activity: FragmentActivity,
        title: String = "解锁飞记",
        subtitle: String = "请使用指纹或系统锁屏密码验证",
        onSuccess: () -> Unit,
        onError: (userMessage: String?) -> Unit = {}
    ) {
        if (isAuthenticating) return
        isAuthenticating = true
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    isAuthenticating = false
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    isAuthenticating = false
                    val isUserCancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    onError(if (isUserCancelled) null else errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // 单次指纹不匹配由系统弹窗内自动提示重试，不中断当前认证会话
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        runCatching {
            prompt.authenticate(promptInfo)
        }.onFailure {
            isAuthenticating = false
            onError("无法调起系统验证，请确认已设置指纹或锁屏密码")
        }
    }
}
