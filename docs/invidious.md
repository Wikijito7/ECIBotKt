# Invidious playback

The player can route YouTube playback through an Invidious instance. This is useful when the bot
runs on a VPS whose IP range YouTube blocks.

## Configuration

Add this section to the shared `./data/config.json`:

```json
"invidious": {
  "enabled": true,
  "base_url": "https://invidious.example.org",
  "token": "your-instance-token",
  "use_invidious_proxy": true
}
```

- `base_url` accepts a full URL or a bare host (`invidious.example.org` → `https://invidious.example.org`).
- `token` is sent on every API request as `X-Invidious-Token` and is redacted from logs. It is also
  attached to media requests made to the configured host only — it never leaks to third parties.
- `use_invidious_proxy` (default `true`) asks the instance for `/videoplayback` URLs instead of
  direct Google media URLs. Set it to `false` only when the bot runs on a network YouTube allows.

## Provider order

- When YouTube and Invidious are both enabled, YouTube (including its yt-dlp provider) is tried
  first. Invidious takes over on load failures and on playback failures.
- Disabling YouTube leaves Invidious as the only provider — the recommended setup on a blocked VPS.
- Tracks that end in a permanent provider failure are skipped instead of being retried five times.
  A `Retry-After` header on HTTP 429 is honoured before the next retry.

## Supported inputs

- `youtube.com/watch?v=…`, `youtu.be/…`, `/embed/…`, `/shorts/…`, `/live/…`
- `youtube.com/playlist?list=…` and channel URLs (`/channel/…`, `/c/…`, `/user/…`, `/@handle`)
- `ytsearch:query` and `ivsearch:query`

Plain `/play lofi` text is **not** rewritten to a search prefix; use an explicit search prefix if
you want the query resolved through Invidious.

Keep `./data/config.json` private — it contains the Discord token and the Invidious token.
