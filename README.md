# 🗞️ News Digest Bot

Every morning at **07:00 Eu time** this bot:

1. Reads fresh news from RSS feeds (finance, hacking/cyber, war/conflict).
2. Uses Gemini to pick and summarise the most important stories per topic.
3. Sends the briefing to you on **Telegram** (shows up as a phone notification).
4. Publishes [`data/digest.json`](data/digest.json), which the **Android app and home-screen widgets** read.

It runs for free on **GitHub Actions** ([workflow](.github/workflows/daily-digest.yml)).

## Setup (already done for this repo)

Repository secrets (Settings → Secrets and variables → Actions):

| Secret | What |
|---|---|
| `GEMINI_API_KEY` | Key from https://aistudio.google.com/apikey |
| `TELEGRAM_BOT_TOKEN` | Token from @BotFather |
| `TELEGRAM_CHAT_ID` | Your Telegram chat id |

Optional repository *variable* `SUMMARY_LANGUAGE` (e.g. `Swedish`) changes the summary language.

## Everyday use

- **Get a digest right now:** Actions tab → *Daily news digest* → *Run workflow*.
- **Change news sources:** edit `"feeds"` (RSS URLs) or `"telegram_channels"` (public `t.me/...` channels) in `TOPICS` inside [`bot/digest.py`](bot/digest.py).
- **Run locally:** `pip install -r bot/requirements.txt && DRY_RUN=1 GEMINI_API_KEY=... python bot/digest.py`

## Timing

GitHub cron only supports UTC, so two schedules exist (04:45 and 05:45 UTC). Each run
checks whether Sweden is on summer or winter time, skips the wrong one, prepares the
digest and waits until exactly 07:00 before sending.

## Android app

Source is in [`android/`](android/). Download the APK from the
[Releases](../../releases/latest) page, install it, then long-press your home screen →
*Widgets* → *News Digest*, and pick **All topics** or a single topic per widget.
