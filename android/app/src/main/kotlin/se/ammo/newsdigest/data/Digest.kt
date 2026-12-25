package se.ammo.newsdigest.data

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

const val DIGEST_URL = "https://raw.githubusercontent.com/ammo124/news-digest-bot/main/data/digest.json"

data class NewsItem(val title: String, val summary: String, val source: String, val url: String)

data class Topic(
  val id: String,
  val title: String,
  val emoji: String,
  val headline: String,
  val items: List<NewsItem>,
)

data class Digest(val generatedAt: String, val date: String, val topics: List<Topic>) {
  /** e.g. "Tue 07:00" in the device's time zone. */
  fun updatedLabel(): String = runCatching {
    OffsetDateTime.parse(generatedAt)
      .atZoneSameInstant(java.time.ZoneId.systemDefault())
      .format(DateTimeFormatter.ofPattern("EEE HH:mm"))
  }.getOrDefault(date)

  companion object {
    fun parse(json: String): Digest? = runCatching {
      val root = JSONObject(json)
      val topics = root.getJSONArray("topics").let { arr ->
        (0 until arr.length()).map { i ->
          val t = arr.getJSONObject(i)
          val items = t.optJSONArray("items")?.let { ia ->
            (0 until ia.length()).map { j ->
              val it = ia.getJSONObject(j)
              NewsItem(
                title = it.optString("title"),
                summary = it.optString("summary"),
                source = it.optString("source"),
                url = it.optString("url"),
              )
            }
          } ?: emptyList()
          Topic(
            id = t.optString("id"),
            title = t.optString("title"),
            emoji = t.optString("emoji"),
            headline = t.optString("headline"),
            items = items,
          )
        }
      }
      Digest(root.optString("generated_at"), root.optString("date"), topics)
    }.getOrNull()
  }
}

/** Downloads the digest published by the bot and caches it on disk for offline/widget use. */
object DigestRepository {
  private fun cacheFile(context: Context) = File(context.filesDir, "digest.json")

  fun cachedJson(context: Context): String? =
    cacheFile(context).takeIf { it.exists() }?.readText()

  fun cached(context: Context): Digest? = cachedJson(context)?.let(Digest::parse)

  /** Fetches the latest digest. Returns the raw JSON, or null on failure. Blocking: call off the main thread. */
  fun fetch(context: Context): String? = runCatching {
    // Cache-busting query so we don't get a stale CDN copy right after 07:00.
    val conn = URL("$DIGEST_URL?t=${System.currentTimeMillis() / 60_000}").openConnection() as HttpURLConnection
    conn.connectTimeout = 15_000
    conn.readTimeout = 15_000
    conn.setRequestProperty("Cache-Control", "no-cache")
    try {
      if (conn.responseCode != 200) return null
      val body = conn.inputStream.bufferedReader().use { it.readText() }
      if (Digest.parse(body) == null) return null
      cacheFile(context).writeText(body)
      body
    } finally {
      conn.disconnect()
    }
  }.getOrNull()
}
