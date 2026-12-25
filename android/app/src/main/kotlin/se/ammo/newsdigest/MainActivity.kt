package se.ammo.newsdigest

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import se.ammo.newsdigest.data.Digest
import se.ammo.newsdigest.data.DigestRepository
import se.ammo.newsdigest.data.NewsItem
import se.ammo.newsdigest.ui.theme.NewsDigestTheme
import se.ammo.newsdigest.widget.NewsWidget
import se.ammo.newsdigest.work.RefreshWorker

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    RefreshWorker.schedule(this)
    enableEdgeToEdge()
    setContent { NewsDigestTheme { DigestScreen() } }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DigestScreen() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var digest by remember { mutableStateOf<Digest?>(DigestRepository.cached(context)) }
  var refreshing by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }

  fun refresh() {
    scope.launch {
      refreshing = true
      val json = withContext(Dispatchers.IO) { DigestRepository.fetch(context) }
      if (json != null) {
        digest = Digest.parse(json)
        error = null
        NewsWidget.updateAllWidgets(context)
      } else {
        error = "Couldn't load the latest digest. Check your connection."
      }
      refreshing = false
    }
  }

  LaunchedEffect(Unit) { refresh() }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text("Morning briefing", fontWeight = FontWeight.Bold)
            digest?.let {
              Text("Updated ${it.updatedLabel()}", style = MaterialTheme.typography.bodySmall)
            }
          }
        },
        actions = {
          IconButton(onClick = { refresh() }) {
            Icon(painterResource(R.drawable.ic_refresh), contentDescription = "Refresh")
          }
        },
      )
    },
  ) { padding ->
    PullToRefreshBox(
      isRefreshing = refreshing,
      onRefresh = { refresh() },
      modifier = Modifier.fillMaxSize().padding(padding),
    ) {
      LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
      ) {
        error?.let { msg ->
          item { Text(msg, color = MaterialTheme.colorScheme.error) }
        }
        val d = digest
        if (d == null) {
          item { Text(if (refreshing) "Loading…" else "No digest yet. Pull down to refresh.") }
        } else {
          d.topics.forEach { topic ->
            item(key = "h-${topic.id}") {
              Text(
                "${topic.emoji}  ${topic.title}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 12.dp),
              )
            }
            if (topic.items.isEmpty()) {
              item(key = "e-${topic.id}") { Text("No major news.") }
            }
            items(topic.items, key = { "${topic.id}-${it.url}" }) { NewsCard(it) }
          }
          item {
            Text(
              "Tip: long-press your home screen → Widgets → News Digest to add a widget.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(top = 16.dp),
            )
          }
        }
      }
    }
  }
}

@Composable
private fun NewsCard(item: NewsItem) {
  val context = LocalContext.current
  Card(
    modifier = Modifier.fillMaxWidth().clickable {
      if (item.url.isNotBlank()) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url))) }
      }
    },
  ) {
    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(item.title, style = MaterialTheme.typography.titleMedium)
      if (item.summary.isNotBlank()) Text(item.summary, style = MaterialTheme.typography.bodyMedium)
      Text(item.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
  }
}
