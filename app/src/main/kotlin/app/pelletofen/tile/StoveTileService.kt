package app.pelletofen.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.pelletofen.MainActivity
import app.pelletofen.R
import app.pelletofen.widget.SummaryLoader
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Quick settings tile: shows the status, a tap opens the on/off confirmation in the app. */
@AndroidEntryPoint
class StoveTileService : TileService() {
    @Inject lateinit var loader: SummaryLoader

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        scope.launch {
            val summary = runCatching { loader.load() }.getOrNull()
            val tile = qsTile ?: return@launch
            tile.label = summary?.name ?: getString(R.string.app_name)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = summary?.alarm ?: summary?.statusText ?: getString(R.string.widget_no_data)
            tile.state = when {
                summary == null -> Tile.STATE_UNAVAILABLE
                summary.state.isRunning -> Tile.STATE_ACTIVE
                else -> Tile.STATE_INACTIVE
            }
            tile.icon = Icon.createWithResource(this@StoveTileService, R.drawable.ic_stat_flame)
            tile.contentDescription = listOfNotNull(summary?.name, summary?.statusText).joinToString(", ")
            tile.updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_CONFIRM_TOGGLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun requestUpdate(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, StoveTileService::class.java)) }
        }
    }
}
