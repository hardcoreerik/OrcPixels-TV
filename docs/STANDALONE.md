# Standalone mode (v0.5.0, phase 0)

The TV app now runs on its own by default. The PC is optional.

## Modes
- **Standalone** (default): the TV plays its own rotation of live screens, bundled loops and preset cards.
- **PC (LAN)**: the TV shows frames pushed by the OrcPixels PC app, as before. Switch with the Mode button
  in the TV menu or on the setup page.

## Setup page
Open `http://<tv-ip>:18766/setup` in a browser on the same network and enter the 6-digit PIN shown on the TV.
Signing in there does not unpair the PC: the page uses its own short-lived session.
From the page you can pick screens, order them, set seconds per screen, shuffle, switch modes and
step or pause the rotation. There are no token fields yet; `TvVault` has encrypted secret slots ready for a
later phase. Never put tokens or account details in this repo; users enter them on the TV after install.

## Rotation
One playlist drives both the main screen and the screensaver (`rotation/Playlist.kt`):

```json
{"schema":1,"shuffle":false,"default_seconds":25,
 "items":[{"screen":"live:clock","seconds":30},{"screen":"loop:tv_16x9_aurora"},{"screen":"preset:orcsdr_style10"}]}
```

Screen ids: `live:<feed>`, `loop:<animation or scene>`, `preset:<preset id>`. Seconds are clamped to 5..3600.

## Bundled content
`app/src/main/assets/standalone/` is generated from the OrcPixels Python renderers:

```
python tools/build_standalone_assets.py <OrcPixels checkout> app/src/main/assets/standalone app/src/test/resources/golden
```

Every loop is checked to join seamlessly (last frame flows into the first) before it is written.
Presets are reviewed for personal data. To leave presets out, list their ids in
`tools/excluded_presets.local.json` (gitignored; a JSON list of ids). The public build works without it.
`python tools/build_standalone_assets.py --selftest` checks the exclusion mechanism.
