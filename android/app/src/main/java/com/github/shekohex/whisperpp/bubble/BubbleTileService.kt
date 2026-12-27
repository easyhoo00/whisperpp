package com.github.shekohex.whisperpp.bubble

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.datastore.preferences.core.edit
import com.github.shekohex.whisperpp.R
import com.github.shekohex.whisperpp.app.appContainer
import com.github.shekohex.whisperpp.data.PreferenceKeys.BUBBLE_ENABLED
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Quick Settings tile that shows or hides the floating bubble. It only flips [BUBBLE_ENABLED]: the accessibility
 * service stays on, because an app cannot turn that back on by itself. While the service is off, a tap opens the
 * accessibility settings instead.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class BubbleTileService : TileService() {
    private val scope = MainScope()
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            appContainer.settingsDataStore.data
                .map { it[BUBBLE_ENABLED] ?: true }
                .distinctUntilChanged()
                .collect(::render)
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val serviceOn = isBubbleServiceOn(this)
        // The system may unbind the tile right after the tap; the write must still finish.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                appContainer.settingsDataStore.edit { it[BUBBLE_ENABLED] = !serviceOn || !(it[BUBBLE_ENABLED] ?: true) }
            }
        }
        if (!serviceOn) openAccessibilitySettings()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render(enabled: Boolean) {
        val tile = qsTile ?: return
        val serviceOn = isBubbleServiceOn(this)
        tile.state = if (serviceOn && enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        // Null leaves the system's own on / off text.
        tile.subtitle = if (serviceOn) null else getString(R.string.bubble_tile_needs_accessibility)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        /**
         * Asks the system to offer the tile to the user. [onNotice] gets a message when there is no system dialog
         * to answer: the tile is already there, or the system refused to ask.
         */
        fun requestAdd(context: Context, onNotice: (Int) -> Unit) {
            val statusBar = context.getSystemService(StatusBarManager::class.java)
                ?: return onNotice(R.string.bubble_tile_add_manually)
            statusBar.requestAddTileService(
                ComponentName(context, BubbleTileService::class.java),
                context.getString(R.string.bubble_tile_label),
                Icon.createWithResource(context, R.drawable.ic_tile_bubble),
                context.mainExecutor,
            ) { result -> noticeFor(result)?.let(onNotice) }
        }

        @StringRes
        private fun noticeFor(result: Int): Int? = when (result) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> null
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.bubble_tile_already_added
            else -> R.string.bubble_tile_add_manually
        }

        private fun isBubbleServiceOn(context: Context): Boolean {
            val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
            return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                val service = it.resolveInfo?.serviceInfo ?: return@any false
                service.packageName == context.packageName && service.name == BubbleAccessibilityService::class.java.name
            }
        }
    }
}
