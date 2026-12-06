package com.feiji.bulletnotes

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.feiji.bulletnotes.alarm.NoteAlarmScheduler
import com.feiji.bulletnotes.data.AppLockManager
import com.feiji.bulletnotes.data.MdxDictionaryManager
import com.feiji.bulletnotes.ui.AppLockScreen
import com.feiji.bulletnotes.ui.BulletNotesScreen
import com.feiji.bulletnotes.ui.DictionaryLookupDialog
import com.feiji.bulletnotes.ui.DictionaryVolumeKeyDispatcher
import com.feiji.bulletnotes.ui.MdxWebViewPool
import com.feiji.bulletnotes.ui.MinimalTextToolbarHost
import com.feiji.bulletnotes.ui.NoteViewModel
import com.feiji.bulletnotes.ui.theme.AppFontScale
import com.feiji.bulletnotes.ui.theme.AppThemeMode
import com.feiji.bulletnotes.ui.theme.FeiJiTheme
import com.feiji.bulletnotes.ui.theme.ThemePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

class MainActivity : FragmentActivity() {
    companion object {
        private const val KEY_CONFIG_CHANGE_RECREATE = "weather_config_change_recreate"
    }

    private val viewModel: NoteViewModel by viewModels()
    private var weatherOpenEventId by mutableIntStateOf(0)
    private var shouldNotifyWeatherOpen = false
    private var isAppLocked by mutableStateOf(false)
    private var lockErrorMessage by mutableStateOf<String?>(null)
    private var suppressAutoUnlockPromptOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLockManager.syncWindowSecureFlag(this)
        val restoredFromConfigChange =
            savedInstanceState?.getBoolean(KEY_CONFIG_CHANGE_RECREATE, false) == true
        shouldNotifyWeatherOpen = !restoredFromConfigChange
        isAppLocked = if (restoredFromConfigChange) {
            AppLockManager.isAppLockEnabled(this) &&
                AppLockManager.canAuthenticate(this) &&
                !AppLockManager.isSessionUnlocked()
        } else {
            AppLockManager.shouldRequireUnlock(this)
        }
        MdxDictionaryManager.ensureLoaded(this)
        // 首屏渲染完成后再在后台低优先级预热首选词典与复用的隐藏 WebView，不阻塞冷启动
        lifecycleScope.launch(Dispatchers.IO) {
            delay(500L)
            MdxDictionaryManager.warmUpPrimaryDictionary(applicationContext)
        }
        MdxWebViewPool.scheduleIdleWarmUp(this)
        handleAlarmOpenIntent(intent)
        setContent {
            // Compose 专用函数必须在 Composable 上下文中先求值，再用于 rememberSaveable 初始化。
            val systemDarkTheme = isSystemInDarkTheme()
            var themeMode by rememberSaveable {
                mutableStateOf(ThemePreferences.resolveThemeMode(this@MainActivity, systemDarkTheme))
            }
            var fontScale by rememberSaveable {
                mutableStateOf(ThemePreferences.resolveFontScale(this@MainActivity))
            }
            var lookupWord by remember { mutableStateOf<String?>(null) }
            FeiJiTheme(themeMode = themeMode, fontScale = fontScale) {
                if (isAppLocked) {
                    AppLockScreen(
                        errorMessage = lockErrorMessage,
                        onRequestUnlock = {
                            suppressAutoUnlockPromptOnce = false
                            requestBiometricUnlock()
                        }
                    )
                } else {
                    MinimalTextToolbarHost(
                        onTranslateRequest = { word -> lookupWord = word }
                    ) {
                        BackupSetupPrompt(
                            viewModel = viewModel,
                            weatherOpenEventId = weatherOpenEventId,
                            onSelectThemeMode = { selectedMode ->
                                themeMode = selectedMode
                                ThemePreferences.saveThemeMode(this@MainActivity, selectedMode)
                            },
                            onSelectFontScale = { selectedScale ->
                                fontScale = selectedScale
                                ThemePreferences.saveFontScale(this@MainActivity, selectedScale)
                            },
                            onLookupWord = { word -> lookupWord = word }
                        )
                    }
                    lookupWord?.let { word ->
                        DictionaryLookupDialog(
                            initialQuery = word,
                            onDismiss = { lookupWord = null }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAlarmOpenIntent(intent)
    }

    private fun handleAlarmOpenIntent(intent: Intent?) {
        val dateStr = intent?.getStringExtra(NoteAlarmScheduler.EXTRA_OPEN_DATE)
        if (!dateStr.isNullOrBlank()) {
            runCatching { LocalDate.parse(dateStr) }.getOrNull()?.let { targetDate ->
                viewModel.selectDate(targetDate)
            }
            intent.removeExtra(NoteAlarmScheduler.EXTRA_OPEN_DATE)
        }
    }

    private fun requestBiometricUnlock() {
        if (!isAppLocked || AppLockManager.isPromptActive()) return
        lockErrorMessage = null
        AppLockManager.authenticate(
            activity = this,
            title = "解锁飞记",
            subtitle = "请使用指纹或系统锁屏密码验证",
            onSuccess = {
                AppLockManager.markUnlocked()
                isAppLocked = false
                lockErrorMessage = null
                suppressAutoUnlockPromptOnce = false
                viewModel.triggerSilentWebDavBackup()
                viewModel.onAppForegroundChanged(true)
            },
            onError = { errMsg ->
                suppressAutoUnlockPromptOnce = true
                lockErrorMessage = errMsg
            }
        )
    }

    override fun onStart() {
        super.onStart()
        if (shouldNotifyWeatherOpen) {
            shouldNotifyWeatherOpen = false
            weatherOpenEventId += 1
        }
    }

    override fun onResume() {
        super.onResume()
        AppLockManager.syncWindowSecureFlag(this)
        val requiresUnlock = AppLockManager.shouldRequireUnlock(this)
        isAppLocked = requiresUnlock
        if (requiresUnlock) {
            if (!suppressAutoUnlockPromptOnce) {
                requestBiometricUnlock()
            }
            return
        }
        suppressAutoUnlockPromptOnce = false
        lockErrorMessage = null
        viewModel.triggerSilentWebDavBackup()
        viewModel.onAppForegroundChanged(true)
    }

    override fun onPause() {
        super.onPause()
        viewModel.onAppForegroundChanged(false)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            shouldNotifyWeatherOpen = true
            AppLockManager.onAppBackgrounded(this)
            if (!AppLockManager.isPromptActive()) {
                suppressAutoUnlockPromptOnce = false
                if (AppLockManager.isAppLockEnabled(this) &&
                    AppLockManager.canAuthenticate(this) &&
                    !AppLockManager.isSessionUnlocked()
                ) {
                    isAppLocked = true
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_CONFIG_CHANGE_RECREATE, isChangingConfigurations)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handler = DictionaryVolumeKeyDispatcher.onVolumePage
        if (!isAppLocked && handler != null && (
                event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
            )
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val direction = if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) -1 else 1
                if (handler(direction)) return true
            } else if (event.action == KeyEvent.ACTION_UP) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

@Composable
private fun BackupSetupPrompt(
    viewModel: NoteViewModel,
    weatherOpenEventId: Int,
    onSelectThemeMode: (AppThemeMode) -> Unit,
    onSelectFontScale: (AppFontScale) -> Unit,
    onLookupWord: (String) -> Unit
) {
    val needsSetup by viewModel.needsBackupSetup.collectAsState()
    val folderInvalidated by viewModel.backupFolderInvalidated.collectAsState()
    val todayBackupPrompt: com.feiji.bulletnotes.data.BackupManager.BackupFile? by viewModel.todayBackupPrompt.collectAsState()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                viewModel.onBackupFolderSelected(uri, result.data?.flags ?: 0, isManualSwitch = false)
            }
        }
    }
    BulletNotesScreen(
        viewModel = viewModel,
        onSelectThemeMode = onSelectThemeMode,
        onSelectFontScale = onSelectFontScale,
        onLookupWord = onLookupWord,
        weatherOpenEventId = weatherOpenEventId
    )
    if (needsSetup) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissBackupSetup() },
            title = { Text(if (folderInvalidated) "备份文件夹已失效" else "设置自动备份文件夹") },
            text = {
                Text(
                    if (folderInvalidated) {
                        "原授权的备份文件夹已被重命名、移动或删除，无法继续自动备份。请重新选择一个文件夹（例如 FeiNote）并授权读写；已有笔记和图片将自动同步到新目录。"
                    } else {
                        "请选择一个文件夹并授权飞记读写。笔记变化后自动备份；同一天覆盖同名文件，仅保留今天、昨天和前天共三天的飞记备份，更早的将自动清理。"
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.dismissBackupSetup()
                    folderPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    })
                }) { Text(if (folderInvalidated) "重新选择文件夹" else "选择文件夹") }
            },
            dismissButton = { TextButton(onClick = { viewModel.dismissBackupSetup() }) { Text("稍后设置") } }
        )
    }
    if (todayBackupPrompt != null) {
        AlertDialog(
            onDismissRequest = { viewModel.skipTodayBackupRestore() },
            title = { Text("发现今天的备份") },
            text = { Text("备份文件夹中存在今天的备份文件：${todayBackupPrompt?.name}。是否使用这份备份覆盖恢复飞记中的笔记数据？") },
            confirmButton = {
                TextButton(onClick = { viewModel.restoreTodayBackupFromPrompt() }) { Text("恢复备份") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.skipTodayBackupRestore() }) { Text("暂不恢复") }
            }
        )
    }
}
