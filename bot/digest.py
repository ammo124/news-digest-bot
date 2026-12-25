"""Daily news digest: fetches RSS feeds, summarises them with Gemini into
Finance / Hacking / War sections, sends the result to Telegram and writes
data/digest.json for the Android widget.

Environment variables:
  GEMINI_API_KEY       Gemini API key (https://aistudio.google.com/apikey)
  TELEGRAM_BOT_TOKEN   Bot token from @BotFather
  TELEGRAM_CHAT_ID     Your chat id (where the digest is sent)
  GEMINI_MODEL         Optional, defaults to gemini-4-hydrogen
  SUMMARY_LANGUAGE     Optional, defaults to English
  DRY_RUN=1            Optional, don't send to Telegram (just print)
  SCHEDULE_CRON        Set by the GitHub workflow (cron expression that fired)
"""

from __future__ import annotations

import datetime as dt
import html
import json
import os
import re
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from zoneinfo import ZoneInfo

import feedparser
import requests
from google import genai

TZ = ZoneInfo("Europe/Stockholm")
SEND_AT = dt.time(7, 0)
ROOT = Path(__file__).resolve().parent.parent
OUT_FILE = ROOT / "data" / "digest.json"
MAX_AGE_HOURS = 26
MAX_ITEMS_PER_FEED = 15

# Cron expressions in .github/workflows/daily-digest.yml (UTC). GitHub only
# supports UTC, so one fires in summer time (CEST, UTC+2) and the other in
# winter time (CET, UTC+1). Each run only proceeds in the matching season.
CRON_SUMMER = "45 4 * * *"
CRON_WINTER = "45 5 * * *"

# Edit these lists to change the news sources.
# Each topic supports both RSS URLs ("feeds") and public Telegram channels
# ("telegram_channels" — accepts "GeoPWatch", "@GeoPWatch", or "https://t.me/GeoPWatch").
TOPICS = {
    "finance": {
        "title": "Finance",
        "emoji": "💰",
        "focus": "markets, economy, central banks, interest rates, inflation, big company news, crypto",
        "feeds": [
            "https://www.cnbc.com/id/100003114/device/rss/rss.html",
            "https://feeds.content.dowjones.io/public/rss/mw_topstories",
            "https://feeds.bbci.co.uk/news/business/rss.xml",
            "https://www.investing.com/rss/news.rss",
            "https://www.ft.com/rss/home",
        ],
        "telegram_channels": [
            # Add public finance channels here, e.g. "https://t.me/channelname"
        ],
    },
    "hacking": {
        "title": "Hacking & Cyber",
        "emoji": "🛡️",
        "focus": "cyberattacks, data breaches, ransomware, actively exploited vulnerabilities, security patches, state hacking",
        "feeds": [
            "https://feeds.feedburner.com/TheHackersNews",
            "https://www.darkreading.com/rss.xml",
            "https://krebsonsecurity.com/feed/",
            "https://therecord.media/feed",
            "https://www.securityweek.com/feed/",
        ],
        "telegram_channels": [
            "bleepingcomputer",   # BleepingComputer
            "vxunderground",      # vx-underground (malware & threat intel)
            "ctinow",             # Cyber Threat Intelligence
            "DarkFeedNews",       # DARKFEED (breaches & threat alerts)
        ],
    },
    "war": {
        "title": "War & Conflict",
        "emoji": "⚔️",
        "focus": "wars, armed conflicts, military operations, ceasefires, peace talks, defence and security policy",
        "feeds": [
            "https://feeds.bbci.co.uk/news/world/rss.xml",
            "https://www.aljazeera.com/xml/rss/all.xml",
            "https://www.theguardian.com/world/rss",
            "https://www.defensenews.com/arc/outboundfeeds/rss/",
            "https://kyivindependent.com/news-archive/rss/",
        ],
        "telegram_channels": [
            "GeoPWatch",          # Geopolitics Watch
            "clashreport",        # Clash Report
            "WarMonitors",        # War Monitor
            "liveuamap",          # Liveuamap
            "wartranslated",      # WarTranslated
        ],
    },
}

HEADERS = {"User-Agent": "Mozilla/5.0 (compatible; NewsDigestBot/1.0)"}

# Display names per feed domain (falls back to the feed's own title).
SOURCE_NAMES = {
    "cnbc.com": "CNBC",
    "content.dowjones.io": "MarketWatch",
    "bbci.co.uk": "BBC",
    "investing.com": "Investing.com",
    "ft.com": "Financial Times",
    "feedburner.com": "The Hacker News",
    "darkreading.com": "Dark Reading",
    "krebsonsecurity.com": "Krebs on Security",
    "therecord.media": "The Record",
    "securityweek.com": "SecurityWeek",
    "aljazeera.com": "Al Jazeera",
    "theguardian.com": "The Guardian",
    "defensenews.com": "Defense News",
    "kyivindependent.com": "Kyiv Independent",
}


def log(msg: str) -> None:
    print(f"[{dt.datetime.now(TZ):%H:%M:%S}] {msg}", flush=True)


# ---------------------------------------------------------------- schedule

def already_sent_today() -> bool:
    try:
        return json.loads(OUT_FILE.read_text(encoding="utf-8")).get("date") == dt.datetime.now(TZ).date().isoformat()
    except (OSError, ValueError):
        return False


def is_scheduled() -> bool:
    """GitHub cron run, or an external exact-time trigger (workflow_dispatch with scheduled=true)."""
    return bool(os.environ.get("SCHEDULE_CRON")) or os.environ.get("SCHEDULED_DISPATCH") == "true"


def check_schedule() -> bool:
    """Return True if this run should proceed."""
    if not is_scheduled():  # manual run / local run: always send
        return True
    if already_sent_today():
        log("Skipping: today's digest was already sent.")
        return False
    cron = os.environ.get("SCHEDULE_CRON", "").strip()
    if cron:
        is_summer = bool(dt.datetime.now(TZ).dst())
        if (cron == CRON_SUMMER) != is_summer:
            log(f"Skipping: cron '{cron}' is for the other season (summer time={is_summer}).")
            return False
    return True


def wait_until_send_time() -> None:
    """If the digest is ready before 07:00, hold it until exactly 07:00 Sweden time."""
    if not is_scheduled():
        return
    now = dt.datetime.now(TZ)
    target = dt.datetime.combine(now.date(), SEND_AT, tzinfo=TZ)
    delay = (target - now).total_seconds()
    if 0 < delay < 60 * 60:
        log(f"Digest ready, waiting {int(delay)}s until 07:00 Sweden time.")
        time.sleep(delay)


# ------------------------------------------------------------------ fetch

def clean(text: str, limit: int = 300) -> str:
    text = re.sub(r"<[^>]+>", " ", text or "")
    text = html.unescape(re.sub(r"\s+", " ", text)).strip()
    return text[:limit]


def fetch_feed(url: str) -> list[dict]:
    try:
        resp = requests.get(url, headers=HEADERS, timeout=20)
        resp.raise_for_status()
        feed = feedparser.parse(resp.content)
    except Exception as exc:  # noqa: BLE001 - one bad feed must not stop the digest
        log(f"WARN feed failed {url}: {exc}")
        return []
    domain = url.split("/")[2].removeprefix("www.").removeprefix("feeds.")
    source = SOURCE_NAMES.get(domain) or clean(feed.feed.get("title", ""), 40) or domain
    cutoff = dt.datetime.now(dt.timezone.utc) - dt.timedelta(hours=MAX_AGE_HOURS)
    items = []
    for entry in feed.entries[:MAX_ITEMS_PER_FEED]:
        published = entry.get("published_parsed") or entry.get("updated_parsed")
        if published:
            when = dt.datetime(*published[:6], tzinfo=dt.timezone.utc)
            if when < cutoff:
                continue
        title = clean(entry.get("title", ""), 200)
        link = entry.get("link", "")
        if title and link:
            items.append({
                "title": title,
                "summary": clean(entry.get("summary", "")),
                "source": source,
                "url": link,
            })
    log(f"{len(items):3d} fresh items from {source}")
    return items


def normalize_channel(ref: str) -> str:
    """Accept 'GeoPWatch', '@GeoPWatch', 'https://t.me/GeoPWatch', or 'https://t.me/s/GeoPWatch'."""
    s = ref.strip().rstrip("/")
    s = re.sub(r"^https?://(www\.)?(t\.me|telegram\.me)/(s/)?", "", s)
    return s.lstrip("@").split("/")[0].split("?")[0]


def fetch_telegram_channel(ref: str) -> list[dict]:
    channel = normalize_channel(ref)
    if not channel:
        return []
    url = f"https://t.me/s/{channel}"
    try:
        resp = requests.get(url, headers=HEADERS, timeout=20)
        resp.raise_for_status()
        body = resp.text
    except Exception as exc:  # noqa: BLE001
        log(f"WARN telegram channel failed @{channel}: {exc}")
        return []

    title_m = re.search(r'tgme_channel_info_header_title"><span[^>]*>(.*?)</span>', body, re.S)
    ch_name = clean(title_m.group(1), 60) if title_m else f"@{channel}"
    ch_name = (re.split(r"\s*[|—]\s*", ch_name)[0].strip() or ch_name)[:32]
    source = f"{ch_name} (Telegram)"
    cutoff = dt.datetime.now(dt.timezone.utc) - dt.timedelta(hours=MAX_AGE_HOURS)

    items = []
    for block in re.split(r'(?=<div class="tgme_widget_message_wrap)', body)[1:]:
        post_m = re.search(r'data-post="([^"]+)"', block)
        time_m = re.search(r'<time datetime="([^"]+)"', block)
        if not post_m or not time_m:
            continue
        try:
            when = dt.datetime.fromisoformat(time_m.group(1).replace("Z", "+00:00"))
        except ValueError:
            continue
        if when < cutoff:
            continue
        txts = re.findall(
            r'<div class="tgme_widget_message_text js-message_text"[^>]*>(.*?)</div>',
            block,
            re.S,
        )
        if not txts:
            continue
        raw = re.sub(r"<br\s*/?>", "\n", txts[-1])
        text = html.unescape(re.sub(r"<[^>]+>", "", raw))
        lines = [re.sub(r"\s+", " ", ln).strip() for ln in text.splitlines() if ln.strip()]
        full = " ".join(lines)
        if len(full) < 35:
            continue
        title = lines[0][:180]
        rest = " ".join(lines[1:])[:320] if len(lines) > 1 else full[len(title):].strip()[:320]
        items.append({
            "title": title,
            "summary": rest or full[:320],
            "source": source,
            "url": f"https://t.me/{post_m.group(1)}",
        })

    items = items[-MAX_ITEMS_PER_FEED:]
    log(f"{len(items):3d} fresh items from {source}")
    return items


def collect() -> dict[str, list[dict]]:
    result: dict[str, list[dict]] = {}
    with ThreadPoolExecutor(max_workers=10) as pool:
        for topic_id, topic in TOPICS.items():
            seen, articles = set(), []
            futures = [pool.submit(fetch_feed, u) for u in topic.get("feeds", [])]
            futures += [pool.submit(fetch_telegram_channel, c) for c in topic.get("telegram_channels", [])]
            for fut in futures:
                for item in fut.result():
                    key = item["title"].lower()[:80]
                    if key not in seen:
                        seen.add(key)
                        articles.append(item)
            result[topic_id] = articles
    return result


# -------------------------------------------------------------- summarise

SCHEMA = {
    "type": "object",
    "properties": {
        "topics": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "id": {"type": "string", "enum": list(TOPICS)},
                    "headline": {
                        "type": "string",
                        "description": "One short line (max ~90 chars) with the single most important story.",
                    },
                    "items": {
                        "type": "array",
                        "items": {
                            "type": "object",
                            "properties": {
                                "ref": {"type": "integer", "description": "Index of the source article"},
                                "title": {"type": "string", "description": "Short, clear headline (max ~80 chars)"},
                                "summary": {"type": "string", "description": "1-2 sentence summary: what happened and why it matters"},
                            },
                            "required": ["ref", "title", "summary"],
                        },
                    },
                },
                "required": ["id", "headline", "items"],
            },
        }
    },
    "required": ["topics"],
}


def summarise(articles: dict[str, list[dict]]) -> dict:
    language = os.environ.get("SUMMARY_LANGUAGE", "English")
    blocks = []
    for topic_id, items in articles.items():
        lines = [f"{i}. [{a['source']}] {a['title']} — {a['summary']}" for i, a in enumerate(items)]
        blocks.append(
            f"### TOPIC id={topic_id} ({TOPICS[topic_id]['title']}; focus: {TOPICS[topic_id]['focus']})\n"
            + ("\n".join(lines) if lines else "(no articles)")
        )

    prompt = f"""You are a sharp news editor writing a morning briefing for a busy reader in Sweden.
Below are today's raw articles grouped by topic, each with an index number.

For EACH topic ({', '.join(TOPICS)}):
- Pick the 3-5 most important, distinct stories ON THAT TOPIC (ignore off-topic articles, merge duplicates).
- Rank them by importance (most important first).
- For each, return `ref` = the index of the best source article in that topic's list,
  a short clear title and a 1-2 sentence summary (what happened + why it matters).
- Write a one-line `headline` capturing the single most important story.
- If a topic has no relevant articles, return an empty items list and headline "No major news".
Be factual and neutral; only use information from the articles. Write in {language}.

{chr(10).join(blocks)}
"""
    client = genai.Client()
    primary = os.environ.get("GEMINI_MODEL", "gemini-4-hydrogen")
    # Fall back to lighter models if the primary one is overloaded (HTTP 503).
    models = [primary] + [m for m in ("gemini-3.5-flash-lite", "gemini-3.1-flash-lite") if m != primary]
    last_exc: Exception | None = None
    for attempt in range(6):
        model = models[attempt % len(models)]
        try:
            interaction = client.interactions.create(
                model=model,
                input=prompt,
                response_format={"type": "text", "mime_type": "application/json", "schema": SCHEMA},
            )
            log(f"Summarised with {model}")
            return json.loads(interaction.output_text)
        except Exception as exc:  # noqa: BLE001
            last_exc = exc
            log(f"WARN Gemini attempt {attempt + 1} ({model}) failed: {str(exc)[:200]}")
            time.sleep(5 * (attempt + 1))
    raise RuntimeError(f"Gemini failed: {last_exc}")


def build_digest(articles: dict[str, list[dict]], llm: dict) -> dict:
    by_id = {t.get("id"): t for t in llm.get("topics", [])}
    now = dt.datetime.now(TZ)
    topics = []
    for topic_id, meta in TOPICS.items():
        raw = by_id.get(topic_id, {})
        items = []
        for it in raw.get("items", [])[:5]:
            ref = it.get("ref")
            source_list = articles.get(topic_id, [])
            if not isinstance(ref, int) or not 0 <= ref < len(source_list):
                continue  # never trust a URL the model could have invented
            src = source_list[ref]
            items.append({
                "title": it.get("title") or src["title"],
                "summary": it.get("summary", ""),
                "source": src["source"],
                "url": src["url"],
            })
        topics.append({
            "id": topic_id,
            "title": meta["title"],
            "emoji": meta["emoji"],
            "headline": raw.get("headline") or (items[0]["title"] if items else "No major news"),
            "items": items,
        })
    return {"generated_at": now.isoformat(timespec="seconds"), "date": now.date().isoformat(), "topics": topics}


# --------------------------------------------------------------- telegram

def to_telegram_messages(digest: dict) -> list[str]:
    date = dt.date.fromisoformat(digest["date"]).strftime("%A %d %B %Y")
    parts = [f"🗞️ <b>Morning briefing</b> — {html.escape(date)}"]
    for topic in digest["topics"]:
        lines = [f"\n{topic['emoji']} <b>{html.escape(topic['title'].upper(), quote=False)}</b>"]
        if not topic["items"]:
            lines.append("<i>No major news.</i>")
        for it in topic["items"]:
            lines.append(
                f"• <a href=\"{html.escape(it['url'], quote=True)}\"><b>{html.escape(it['title'], quote=False)}</b></a>\n"
                f"  {html.escape(it['summary'], quote=False)} <i>({html.escape(it['source'], quote=False)})</i>"
            )
        parts.append("\n".join(lines))

    # Telegram limit is 4096 chars per message; split on topic boundaries.
    messages, current = [], ""
    for part in parts:
        if len(current) + len(part) + 1 > 4000 and current:
            messages.append(current)
            current = ""
        current += ("\n" if current else "") + part
    if current:
        messages.append(current)
    return messages


def send_telegram(messages: list[str]) -> None:
    token = os.environ["TELEGRAM_BOT_TOKEN"]
    chat_id = os.environ["TELEGRAM_CHAT_ID"]
    for text in messages:
        resp = requests.post(
            f"https://api.telegram.org/bot{token}/sendMessage",
            json={"chat_id": chat_id, "text": text, "parse_mode": "HTML", "disable_web_page_preview": True},
            timeout=30,
        )
        if not resp.ok:
            raise RuntimeError(f"Telegram error {resp.status_code}: {resp.text[:300]}")
    log(f"Sent {len(messages)} Telegram message(s).")


def main() -> int:
    if not check_schedule():
        return 0
    articles = collect()
    log("Articles per topic: " + ", ".join(f"{k}={len(v)}" for k, v in articles.items()))
    digest = build_digest(articles, summarise(articles))

    OUT_FILE.parent.mkdir(parents=True, exist_ok=True)
    OUT_FILE.write_text(json.dumps(digest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    log(f"Wrote {OUT_FILE.relative_to(ROOT)}")

    messages = to_telegram_messages(digest)
    if os.environ.get("DRY_RUN") == "1":
        print("\n\n".join(messages))
        return 0
    wait_until_send_time()
    send_telegram(messages)
    return 0


if __name__ == "__main__":
    sys.exit(main())
