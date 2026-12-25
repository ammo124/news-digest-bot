package se.ammo.newsdigest.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import se.ammo.newsdigest.data.DigestRepository
import se.ammo.newsdigest.ui.theme.NewsDigestTheme
import se.ammo.newsdigest.work.RefreshWorker

/** Shown when a widget is added (or reconfigured): pick All topics or a single topic. */
class WidgetConfigActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val appWidgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
      ?: AppWidgetManager.INVALID_APPWIDGET_ID
    // If the user backs out, the widget is not added.
    setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
    if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
      finish()
      return
    }

    enableEdgeToEdge()
    setContent {
      NewsDigestTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          Column(
            modifier = Modifier.safeDrawingPadding().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text("What should this widget show?", style = MaterialTheme.typography.headlineSmall)
            Text(
              "You can add several widgets with different topics.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WidgetTopic.entries.forEach { topic ->
              Card(modifier = Modifier.fillMaxWidth().clickable { choose(appWidgetId, topic) }) {
                Row(modifier = Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                  Text(topic.emoji, fontSize = 24.sp, modifier = Modifier.padding(end = 14.dp))
                  Column {
                    Text(topic.label, style = MaterialTheme.typography.titleMedium)
                    Text(
                      if (topic == WidgetTopic.ALL) "The most important headline per topic" else "Top 3 stories",
                      style = MaterialTheme.typography.bodySmall,
                      color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  private fun choose(appWidgetId: Int, topic: WidgetTopic) {
    lifecycleScope.launch {
      val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
      val cached = DigestRepository.cachedJson(this@WidgetConfigActivity)
      updateAppWidgetState(this@WidgetConfigActivity, glanceId) { prefs ->
        prefs[WidgetKeys.TOPIC] = topic.id
        if (cached != null) prefs[WidgetKeys.DIGEST] = cached
      }
      NewsWidget().update(this@WidgetConfigActivity, glanceId)
      RefreshWorker.schedule(this@WidgetConfigActivity)
      RefreshWorker.refreshNow(this@WidgetConfigActivity)
      setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
      finish()
    }
  }
}
