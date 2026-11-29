# Lights

A Wear OS **tile** for Alex's Pixel Watch 5 that controls the Hue lights through Home Assistant.
Built 2026-11-26. Tapping a button changes Alex's real lights: test on the office lights only (any hour), never press
All off, and leave the office as found (`ha state light.office` before and after).

```
          Bedroom   (app icon)   Living         outer ring: 10 rooms round the edge, a gap at 12 o'clock
     Hall     [   Max   ]       Kitchen             for the app icon; All off in red near 6 o'clock
         Closet          Office                 inner ring: two arcs at 9 and 3 o'clock (bedroom wing left,
 Hall      [      +      ]          Piano           office wing right)
 bath  Bed  [ 62% · Warm ]  Ofc             middle pill = the colour button (todo znq8)
       bath[      −      ]bath              fill = on (amber, yellow text) or off (grey);
     Laundry  [   Off   ]    Ofc closet     selected = white outline round its fill
              All off   Gym
```

Screenshot (Pixel Watch 5, 240 dp, drawn by the real tile renderer under Robolectric): `docs/tile.png`.
Regenerate with `./gradlew :app:testDebugUnitTest --tests '*LayoutRenderTest*'` → `app/build/render/*.png`
(no emulator or watch needed; the test also taps every button through the renderer's own hit-testing).
Robolectric draws no rounded corners on boxes (Max / + / − / Off); on the watch they are pills. The ring buttons are
arc lines with round ends, which it does draw.

- **Rooms** (`LightsLayout.Rings`): tap a room to select it; the choice persists (SharedPreferences, `TapStore`).
  Grouped by part of the house (`Lights.RING_OUTER` / `RING_LEFT` / `RING_RIGHT`). Outer ring, clockwise from just right
  of 12 o'clock: Living, Kitchen, Piano, Ofc closet, Gym, **All off**, Laundry, Hall bath, Hall, Bedroom. Inner ring, left
  arc (bottom to top): Bed bath, Closet (bedroom closet); right arc (top to bottom): Office, Ofc bath. So the bedroom
  wing is on the left, the office wing on the right, the hall wing lower left, living / kitchen / piano upper right.
- **Colours:** a room's fill says whether it is on: dark amber with yellow text = on, grey with grey text = off. The
  selected room gets a white outline round that same fill, so a selected room that is off still looks off. All off is
  red. The status line between + and − names the selected room and its level (yellow if on, grey if off).
- **Ring buttons** are curved pills (an `ArcLine` with round ends, its label an `ArcText` along it), one arc element
  each, so there are no wedge gaps between flat buttons. The outer ring's bottom half runs anticlockwise so its labels
  read upright. One font size for every ring label: the largest (≤ 16 sp) at which every label fits, measured with the
  system bold font (`Paint`); about 14 sp on the watch (0.2's single rim: about 11 sp). Each slot is its label's width
  plus room for the round ends, scaled up together so each ring is full. The labels shrink by the watch's text size
  setting (`fontScale`) so they still fit. Short labels are `Room.short`.
- **App icon:** the tile carousel draws the app's icon over the top centre of the tile. The outer ring leaves 32° free at
  12 o'clock (about ±30 dp either side of centre) and Max starts about 47 dp below the top edge, so nothing sits under it.
- **Max / + / − / Off** (top to bottom, like the Hue dimmer switch: buttons 1 / 2 / 3 / 4) press that room's wall
  switch. + / − are the widest pills that fit inside the inner ring (about 117 x 32 dp); Max / Off sit above and below
  it, between the inner ring's arcs (84 x 28 dp). When the room reads Off the Off button is labelled **Night** (button 4 on a dark room lights its
  night-light bulb).
- **Colour button** (0.4, todo znq8): the pill between + and − reads the selected room's level and colour, "62% · Warm".
  A tap steps the room's colour temperature Auto → Warm (2200 K) → Neutral (3500 K) → Cool (6500 K) → Auto. Auto =
  AppDaemon's sun schedule; the others pin the room (the schedule leaves it alone, and a switch press that lights it uses
  the pin) until it is set back to Auto or the room has been fully off for a schedule tick (10 min) and the pin is over
  10 min old. The pill's fill hints at the pin: grey (Auto), orange, beige, blue. Only the bulbs that are on change
  colour; a lone night light keeps its warm colour. Instant like every tap (predicted, queued, sent in order).
- **All off** presses button 4 with `hold: true` (every light in the house off), like holding a switch's Off. The room
  sent with it is the first room; AppDaemon ignores it for a hold.
- Tap anywhere else (the black gaps, e.g. the notch at 12 o'clock) to re-read. It also re-reads on tile enter when the last read is over 1 minute
  old, and every 10 minutes (`freshnessIntervalMillis`).
- Sizes are set for 240 dp and scale with the screen width (`k = screenDp / 240`); a 192 dp render is in the test too.

## HA contract (already live, not changed here)

- **Press:** `POST /api/events/light_tile_press` with `{"room": "<room>", "button": N, "hold": false}`. AppDaemon
  (`~/appdaemon/apps/hue_switches`, `route_tile_press`) presses that room's wall switch: 1 = brightest, 2 = brighter
  (x1.8, or medium if the room is off), 3 = dimmer (/1.8 down to 1, or dim if off; on lit bulbs already at 1 it sends
  nothing, todo ms17), 4 = off, or night light if the room is fully dark.
  `{"button":4,"hold":true}` = all lights off.
- **Colour** (0.4, AppDaemon commit 38bd65bf74ed): `POST /api/events/light_tile_color` with
  `{"room": "<room>", "temp": "warm"|"neutral"|"cool"|"auto"}` (`route_tile_color`, `TILE_COLOR_PRESETS` 454 / 286 /
  153 mired in `config.py`). AppDaemon publishes the pins on `sensor.light_tile_color` (attribute `pins` = {room: preset})
  and restores them from it on restart; the tile reads it in the same template call (the 14th entry).
- **Read:** one `POST /api/template` (`HaClient.getStates`) returns state + `brightness` (0-255) of all 13 `light.<room>`
  groups, and `only_on`: whether the only member (group `entity_id`) that is on is the room's night bulb
  (`Room.night`, copied from AppDaemon's `NIGHT_LIGHT_BY_ROOM` in `hue_switches/config.py`; keep the two in step).
  Group brightness is the average of the bulbs that are on. "Night light" = just the night bulb, at <= 1; bulbs − took
  down to 1 read "1%".

## Taps

- **Instant redraw.** A tap does no network: the predicted result is drawn at once (Max 100%; + x1.8 or medium from off;
  − /1.8 down to 1, or dim from off; Off = Off, or Night light on a dark room; All off = every room Off). + and − step
  exactly like AppDaemon's `LightController._scale` (`Lights.scale`: x1.8 or /1.8 but at least 5% of the range). Medium /
  dim are AppDaemon's levels (150 / 25 by day, 75 / 1 from 23:00 to 06:00 by the watch's clock). Anything at <= 1 counts
  as off for +; for − only the night light does, and lit bulbs at 1 stay at 1 (AppDaemon's "stay", todo ms17). Then the tile re-reads HA to show what stuck: 2 s after a send, about every 2 s
  during a burst of taps, and once more after the last (`Reread`). HA shows a press 0.1-1.3 s after it is sent (office,
  measured 2026-11-26), so a read draws the taps sent in the 1.5 s before it on top, as predictions.
- **No coalescing.** Every tap is its own event, sent in the order tapped (`TapQueue.drain` stops at the first failure so
  order is kept): two + taps are two presses. Unlike thermotile there is no send debounce either.
- **Never dropped silently.** Each tap is written to disk (`TapStore`, commit()) before the tile is answered and sent by an
  expedited WorkManager job (`SendWorker`). Network errors / 5xx retry for 2 minutes (10 s, 20 s... backoff); then, or at
  once on a 4xx, the tile shows "Bedroom + not sent: Can't reach HA" in amber and the watch buzzes twice.
- A room switch (ring tap) is drawn from the cached read of all 13 rooms, so it is instant; a stale cache is re-read behind it.
- `HaClient`: LAN URL first, then Nabu Casa, last-good first, sockets kept warm (no `disconnect()` on success).
- On-watch perf log (`PerfLog.kt`, same as thermotile): `/sdcard/Android/data/com.lightstile/files/perf/`;
  metrics `ha.<op>.<lan|nabu>.<warm|cold>` (op `event`, `states`...), `tile.tap`, `tile.redraw`, `tile.enter`, `tile.send`,
  `tile.send.dropped`. Read with `../volume-complication/tools/perf.py`.

## Token

A dedicated HA long-lived token named **"lightstile (Pixel Watch tile)"** (10 years), made 2026-11-26 with `tools/mktoken.py`
(run in a venv with aiohttp). It lives at `~/.config/lightstile/ha_token` (600), is baked into the APK at build time and is
never committed. Revoke it in HA: Profile → Security → Long-lived access tokens → "lightstile (Pixel Watch tile)".
Overrides go in `local.properties` (not committed): `ha.tokenFile`, `ha.urls`.

## Build, test, install

```bash
./gradlew :app:testDebugUnitTest          # unit tests: LightsTest, HaClientTest, PerfTest
./gradlew :app:assembleRelease            # app/build/outputs/apk/release/app-release.apk
W=$(~/.claude/skills/connect-watch/connect.sh)   # Pixel Watch 5 (connect-watch skill)
flock ~/.local/state/wear-adb/lock adb -s "$W" install -r app/build/outputs/apk/release/app-release.apk
```

Then on the watch: long-press the watch face's tile carousel → **+** → **Lights**. Over adb, on the
**first install only** (the carousel is Alex's; updates never add or move tiles, connect-watch skill):
`adb -s "$W" shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation add-tile --ecn component com.lightstile/.LightsTileService`.

The HA side is AppDaemon `~/appdaemon/apps/hue_switches` (`route_tile_press`, `TILE_SWITCH_BY_ROOM` in
`config.py`; appdaemon commit 203efb93da8e).
On an emulator, swipe left from the face (`input swipe 400 213 20 213 150`) to reach it.

Release is signed with `~/.android/debug.keystore` (`gradle.properties`, copied from thermotile / noisedose).

## Decisions

- 0.2 (2026-11-26, todo dqvm: "same four buttons as the physical switch, rooms as selector buttons around the rim, use
  space better, tiny buttons suck"): the ‹ › room stepper and the row of small 36 dp buttons were replaced by the rim
  and the big vertical stack. The status line shows the room's short name and level between + and −.
- 0.3 (2026-11-26, todo rd8v: after All off the selected Bedroom still looked lit; the top chip sat under the app
  icon; rim labels too small, "two rings of rooms with smaller Max/+/−/Night in the middle"): two rings, selection as an
  outline. Why this arrangement: one ring of 14 can't get labels past ~11 sp (and loses more to the icon notch). Two full
  rings would leave a ~60 dp circle in the middle, too small for a five-row stack. So the inner ring is only two arcs at
  the sides, beside + / −, which leaves the top and bottom of the middle free for Max and Off; the long labels go on the
  outer ring, where there is the most length. Curved pills rather than flat rotated boxes gained about 2 sp. Cost: + / −
  shrank from 170 x 34 to about 117 x 32 dp, still the biggest targets on the tile; Max / Off from about 105 to 84 dp wide.
  Selected = white outline (not yellow) so it can't be confused with the amber "on" fill. The icon zone is estimated
  (Google gives no dp for it); check on the watch.
- Text labels (Max, +, −, Off, All off) rather than icons: clearer and no icon assets to match. "Max" rather than the
  switch's "I", because that button always goes to brightest.
- No "Sending…" line (thermotile has one): the predicted state is the feedback; only errors use the status line.
- The tile reads from a cache shared by all rooms; a tap with no cache at all (first ever) reads first, then predicts.
- 0.3.1 (todo 9xmz): during fast − taps the tile showed only predictions until 2 s after the last send, so it drifted
  from the real lights. Now it re-reads about every 2 s during a burst. A read draws the taps sent in the 1.5 s before it
  on top of HA (HA's lag), replacing 0.3's "skip re-reads for 1.9 s after a send", which blocked mid-burst reads. A
  read can be off by a tap at that edge (counted twice or missed); the next read, at most about 2 s later, corrects it.
- The 0.2 bug where the highlight stayed on Bedroom after tapping Living (todo 9xmz) was the renderer: the tile host
  diffs each new layout into the old views and skips changes inside an `ArcAdapter`'s content, which is what 0.2's rim
  chips were. 0.3's ArcLine / ArcText chips diff correctly; `LayoutRenderTest.selectingAnotherRoomRedraws` draws one room,
  then another on the same renderer, and checks the result matches a fresh draw.
- An unavailable group shows "Unavailable" and ignores predictions.
- 0.3.2 (todo ff45, after AppDaemon's ms17 change): − at the floor predicts "stay" (it used to predict a jump to dim),
  the floor is 1 like AppDaemon's (it was 3), and "Night light" needs `only_on`. Checked live on the office 2026-11-26
  23:30: Off on dark → night bulb only, `only_on` true; − on dark (late) → every bulb at 1, `only_on` false; − again →
  AppDaemon "stay at 1", as predicted.
- 0.4 (2026-11-27, todo znq8: "add color temperature button"): one button that cycles presets rather than a −/+ pair
  or a slider, since the tile has no free room for two more buttons; the status line became that button (a 22 dp pill),
  + / − went from 32 to 28 dp tall to make room, and the pill drops the room name (the ring's white outline already
  says which room; with it, "Bed bath · Night light · Neutral" shrank to about 7 sp). Pinning, rather than just sending
  `light.turn_on`, because AppDaemon's sun schedule rewrites every lit room's colour every 10 minutes; a pin that ends
  when the room goes dark is the usual "manual override" rule (like Adaptive Lighting). Checked live on the office
  2026-11-27 17:19 (cool 5779 K, warm 2233 K, off+on kept the pin, auto back to the sun's 2344 K, left off) and the
  pins read through the tile's template; 0.4 installed on the watch 17:27. Not tried: tapping the pill on the watch.
- Tested on the VolumeW6 emulator against live HA 2026-11-26 16:44: Gym Max (HA brightness 255, on) then Off (off), both
  drawn at once and `sent` in logcat. Not tested: All off, anything on the physical watch. The emulator's clock reads
  04:43, which is "late" for the + / − prediction there only.
