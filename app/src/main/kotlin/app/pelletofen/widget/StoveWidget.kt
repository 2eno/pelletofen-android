package app.pelletofen.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.pelletofen.MainActivity
import app.pelletofen.R
import app.pelletofen.core.backend.StoveDevice
import app.pelletofen.core.formula.toPlainNumber
import app.pelletofen.core.stove.StoveState
import app.pelletofen.core.stove.StoveView
import app.pelletofen.data.repo.ReadingListener
import app.pelletofen.data.repo.StoveRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.math.RoundingMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun summaryLoader(): SummaryLoader

    fun repository(): StoveRepository
}

/** Home screen widget: status, water temperature, on/off (with confirmation in the app). */
class StoveWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entry = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)
        val summary = runCatching { entry.summaryLoader().load() }.getOrNull()
        provideContent { GlanceTheme { WidgetContent(context, summary) } }
    }

    @Composable
    private fun WidgetContent(context: Context, s: StoveSummary?) {
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val (bg, fg) = colors(s?.state)
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .cornerRadius(16.dp)
                .background(GlanceTheme.colors.widgetBackground)
                .padding(12.dp)
                .clickable(actionStartActivity(open)),
        ) {
            if (s == null) {
                Text(context.getString(R.string.widget_no_data), style = TextStyle(color = GlanceTheme.colors.onSurface))
                return@Column
            }
            Text(s.name, style = TextStyle(color = GlanceTheme.colors.onSurface, fontWeight = FontWeight.Medium, fontSize = 13.sp), maxLines = 1)
            Row(
                GlanceModifier.fillMaxWidth().cornerRadius(8.dp).background(ColorProvider(bg)).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.alarm ?: s.statusText ?: "–", style = TextStyle(color = ColorProvider(fg), fontWeight = FontWeight.Bold, fontSize = 15.sp), maxLines = 1)
            }
            val water = s.water?.setScale(0, RoundingMode.HALF_UP)?.toPlainNumber()?.let { "$it °C" } ?: "–"
            val setpoint = s.setpoint?.toPlainNumber()?.let { " / $it °C" } ?: ""
            Text(
                water + setpoint,
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 22.sp, fontWeight = FontWeight.Bold),
                modifier = GlanceModifier.semantics { contentDescription = context.getString(R.string.widget_water_description, water, setpoint) },
            )
            Text(
                context.getString(
                    R.string.widget_updated,
                    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(s.updated.atZone(ZoneId.systemDefault())),
                ),
                style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
            )
            Spacer(GlanceModifier.defaultWeight())
            Row(GlanceModifier.fillMaxWidth()) {
                Button(context.getString(R.string.action_refresh), onClick = actionRunCallback<RefreshAction>())
                Spacer(GlanceModifier.width(8.dp))
                if (s.canToggle) {
                    Button(
                        context.getString(R.string.widget_on_off),
                        onClick = actionStartActivity(
                            Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_CONFIRM_TOGGLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        ),
                    )
                }
            }
        }
    }

    private fun colors(state: StoveState?): Pair<Color, Color> = when (state) {
        StoveState.ALARM -> Color(0xFFBA1A1A) to Color.White
        StoveState.HEATING -> Color(0xFFFFB38A) to Color(0xFF3A1500)
        StoveState.STARTING -> Color(0xFFFFE08A) to Color(0xFF3B2F00)
        StoveState.IDLE -> Color(0xFFC7E7FF) to Color(0xFF001E2E)
        StoveState.SHUTTING_DOWN -> Color(0xFFE2DAF5) to Color(0xFF1F1A33)
        else -> Color(0xFFE7E1DE) to Color(0xFF2E2A28)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val entry = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java)
        entry.summaryLoader().selectedDeviceKey()?.let { key -> runCatching { entry.repository().refresh(key) } }
        StoveWidget().updateAll(context)
    }
}

class StoveWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = StoveWidget()
}

/** Keeps widget and tile up to date after every reading. */
@Singleton
class WidgetUpdater @Inject constructor(@ApplicationContext private val context: Context) : ReadingListener {
    override suspend fun onReading(device: StoveDevice, view: StoveView) {
        runCatching { StoveWidget().updateAll(context) }
        app.pelletofen.tile.StoveTileService.requestUpdate(context)
    }
}
