package se.ammo.newsdigest.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import se.ammo.newsdigest.MainActivity
import se.ammo.newsdigest.R
import se.ammo.newsdigest.data.Digest
import se.ammo.newsdigest.data.DigestRepository
import se.ammo.newsdigest.work.RefreshWorker

/** Topic choices offered when adding a widget. */
enum class WidgetTopic(val id: String, val label: String, val emoji: String) {
  ALL("all", "All topics", "🗞️"),
  FINANCE("finance", "Finance", "💰"),
  HACKING("hacking", "Hacking & Cyber", "🛡️"),
  WAR("war", "War & Conflict", "⚔️");

  companion object {
    fun from(id: String?) = entries.firstOrNull { it.id == id } ?: ALL
  }
}

object WidgetKeys {
  val TOPIC = stringPreferencesKey("topic")
  val DIGEST = stringPreferencesKey("digest_json")
}

class NewsWidget : GlanceAppWidget() {
  override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val fallbackDigest = DigestRepository.cached(context)
    provideContent {
      GlanceTheme {
        val prefs = currentState<Preferences>()
        val topic = WidgetTopic.from(prefs[WidgetKeys.TOPIC])
        val digest = prefs[WidgetKeys.DIGEST]?.let(Digest::parse) ?: fallbackDigest
        WidgetContent(topic, digest)
      }
    }
  }

  companion object {
    /** Pushes the latest cached digest into every widget and redraws them. */
    suspend fun updateAllWidgets(context: Context) {
      val json = DigestRepository.cachedJson(context) ?: return
      val manager = GlanceAppWidgetManager(context)
      for (glanceId in manager.getGlanceIds(NewsWidget::class.java)) {
        updateAppWidgetState(context, glanceId) { it[WidgetKeys.DIGEST] = json }
        NewsWidget().update(context, glanceId)
      }
    }
  }
}

@Composable
private fun WidgetContent(topic: WidgetTopic, digest: Digest?) {
  val openApp = actionStartActivity<MainActivity>()
  Column(
    modifier = GlanceModifier
      .fillMaxSize()
      .appWidgetBackground()
      .background(GlanceTheme.colors.widgetBackground)
      .cornerRadius(20.dp)
      .padding(12.dp),
  ) {
    // Header: emoji + title (opens app) and refresh button
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      val title = if (topic == WidgetTopic.ALL) "Morning briefing" else "${topic.emoji} ${topic.label}"
      Column(modifier = GlanceModifier.defaultWeight().clickable(openApp)) {
        Text(
          text = title,
          style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 15.sp, fontWeight = FontWeight.Bold),
          maxLines = 1,
        )
        if (digest != null) {
          Text(
            text = "Updated ${digest.updatedLabel()}",
            style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 11.sp),
            maxLines = 1,
          )
        }
      }
      Image(
        provider = ImageProvider(R.drawable.ic_refresh),
        contentDescription = "Refresh",
        colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
        modifier = GlanceModifier.size(32.dp).padding(6.dp).clickable(actionRunCallback<RefreshAction>()),
      )
    }
    Spacer(GlanceModifier.height(6.dp))

    if (digest == null) {
      Text(
        text = "No digest yet — tap ↻ to load.",
        style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp),
        modifier = GlanceModifier.clickable(actionRunCallback<RefreshAction>()),
      )
      return@Column
    }

    if (topic == WidgetTopic.ALL) {
      // One line per topic: the most important story.
      LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
        items(digest.topics, itemId = { it.id.hashCode().toLong() and 0x7FFFFFFFL }) { t ->
          val url = t.items.firstOrNull()?.url?.takeIf { it.isNotBlank() }
          Row(
            modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp)
              .clickable(if (url != null) openUrl(url) else openApp),
          ) {
            Text(text = t.emoji, style = TextStyle(fontSize = 14.sp), modifier = GlanceModifier.padding(end = 6.dp))
            Text(
              text = t.headline,
              style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp),
              maxLines = 2,
            )
          }
        }
      }
    } else {
      // Single topic: top 3 stories.
      val items = digest.topics.firstOrNull { it.id == topic.id }?.items.orEmpty().take(3)
      if (items.isEmpty()) {
        Text("No major news.", style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp))
      } else {
        LazyColumn(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
          items(items, itemId = { it.url.hashCode().toLong() and 0x7FFFFFFFL }) { item ->
            val action = if (item.url.isNotBlank()) openUrl(item.url) else openApp
            Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 4.dp).clickable(action)) {
              Text(text = "•", style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 13.sp), modifier = GlanceModifier.padding(end = 6.dp))
              Text(
                text = item.title,
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp),
                maxLines = 2,
              )
            }
          }
        }
      }
    }
  }
}

private fun openUrl(url: String) =
  androidx.glance.appwidget.action.actionStartActivity(
    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
  )

/** Refresh button: fetch immediately for fast feedback, then redraw all widgets. */
class RefreshAction : ActionCallback {
  override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
    val fetched = withContext(Dispatchers.IO) { DigestRepository.fetch(context) }
    if (fetched != null) {
      NewsWidget.updateAllWidgets(context)
    } else {
      RefreshWorker.refreshNow(context)
    }
  }
}

class NewsWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = NewsWidget()

  override fun onEnabled(context: Context) {
    super.onEnabled(context)
    RefreshWorker.schedule(context)
  }
}
