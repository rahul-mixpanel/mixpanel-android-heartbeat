# Heartbeat (hackathon prototype)

Measure how long something lasts (watching, listening, reading, waiting, playing) and send it as **one** Mixpanel event instead of hundreds of pings. It works the same for any vertical: you choose the event name, what is being measured (`contentId`) and the properties.

## Use it

Let the SDK beat for you while something is playing:

```java
String id = mixpanel.startHeartbeat("Video Watched", videoId,
        new JSONObject().put("quality", "720p"), null);
// ...
mixpanel.stopHeartbeat(id, new JSONObject().put("completed", true));
```

Or beat on every tick of your own player or timer:

```java
mixpanel.heartbeat("Video Watched", videoId, new JSONObject().put("rebuffer_ms", rebufferMs));
```

Send a beat into a running session from anywhere, using its id, e.g. on a player state change:

```java
mixpanel.heartbeat("Video Watched", null, new JSONObject().put("seeks", 1),
        new HeartbeatOptions.Builder().heartbeatId(id).build());
```

Pause and resume. Paused time isn't counted in `$duration` and is sent as `$paused_duration`. While paused the timer keeps ticking and adds the properties you pass on every tick (numbers incremented, strings replaced):

```java
mixpanel.pauseHeartbeat(id, new JSONObject().put("paused_s", 10).put("player_state", "paused"));
mixpanel.resumeHeartbeat(id);
```

Options (all optional):

```java
HeartbeatOptions options = new HeartbeatOptions.Builder()
        .heartbeatId(playerSessionId)                      // your own id, or a running session's id
        .timeoutSeconds(30)                                // heartbeat(): silence before sending
        .intervalSeconds(10)                               // auto beats and pause ticks
        .reducer("bitrate", HeartbeatOptions.Reducer.AVG)  // SUM MIN MAX AVG FIRST LAST COUNT
        .build();
```

Send sessions when the app goes to the background (off by default, so picture-in-picture and background audio stay one session):

```java
MixpanelAPI.getInstance(context, token, false,
        new MixpanelOptions.Builder().heartbeatFlushOnBackground(true).build());
```

## What gets sent

| Property | Meaning |
|---|---|
| `$heartbeat_id` | The session id: yours if you passed one, otherwise a UUID. Returned by every call. |
| `$contentId` | The content id you passed, if any. |
| `$duration` | Active seconds from the first beat to the last, not counting paused time. |
| `$paused_duration` | Seconds spent paused, exact (not rounded to pause ticks). An open pause counts up to the stop or flush, or to the last pause tick saved before a kill. `0` if never paused. |
| `$heartbeats` | Number of beats. Pause ticks aren't beats. |
| `$flush_reason` | `timeout`, `stop`, `background`, `reset` or `recovered`. |
| `time`, `$insert_id` | The time of the last beat, and a stable id so retries are deduplicated. |

Your properties are combined across beats. By default numbers are summed, strings and booleans keep the latest value, arrays are appended (up to 100 items) and objects are shallow-merged. Use a reducer to change this for any property.

## How it behaves

- **Session key.** A session is keyed by event name + `contentId`, or found by `heartbeatId` if you pass one. That can be your own id or the id the SDK returned. Repeated calls update the same session.
- **Manual beats.** A beat into a `startHeartbeat()` session doesn't move its next auto beat, and a beat into a paused session is recorded but doesn't resume it.
- **When it's sent.** On `stopHeartbeat`, after 30s without a beat (`heartbeat()` sessions), on `reset()`, and on background only if `heartbeatFlushOnBackground` is set. A beat after that starts a new session.
- **Pause.** No timeout, no auto beats and no `$duration` until `resumeHeartbeat` or `stopHeartbeat`. A pause tick runs every `intervalSeconds` and folds in the pause properties.
- **Background and suspension.** Sessions stay open in the background. While the process is alive, the SDK's `Handler` timers keep running, so PiP or background audio stays one session. The timers use uptime, which stops in deep sleep, so a timeout can fire late. When that happens, a `heartbeat()` session that missed its timeout is sent as `timeout` at its last beat, and a `startHeartbeat()` session leaves the gap out of `$duration`.
- **Kill-safe.** Every beat is saved to `SharedPreferences`. A session cut short by a crash or kill is sent on the next launch with `$flush_reason` set to `recovered`.
- **Opt-out.** Calls return `null` and open sessions are dropped.
- **Limits.** At most 50 open sessions per instance, and lists are capped at 100 items.

## Known limitations

- Pause ticks stop while the device is in deep sleep or the process is frozen, so `paused_s`-style counters can undercount long pauses.
- A session recovered at the next launch can be days old. Mixpanel's `/track` accepts events up to 5 days old.
- `$duration` for a `heartbeat()` session runs from the first beat to the last, so it undercounts by up to one tick.

## Run the demo

1. In `analytics/mixpaneldemo/src/main/java/com/mixpanel/mixpaneldemo/MainActivity.kt`, set `MIXPANEL_PROJECT_TOKEN` to your project token. **Don't commit it.** Put the placeholder back after building, or add a local pre-commit hook that rejects the token.
2. Run `./gradlew :analytics:mixpaneldemo:installDebug`. The demo pins a **JDK 8** toolchain, so you need JDK 8 installed (Gradle can't download one on Apple Silicon).
3. Open **Heartbeat** on the landing page. The screen is a mock video player with a running timer:
   - **Play** calls `startHeartbeat` (SDK beats every 5s).
   - **Pause** / **Resume** call `pauseHeartbeat` (adds 5 to `paused_s` per tick) and `resumeHeartbeat`.
   - **+10s** and **720p/1080p** send a manual beat into the session by its id.
   - **Stop** or **Next** ends the session. The event the SDK sent appears under "Last event sent by the SDK", read live from `MixpanelEventBridge`.
   - **Flush to Mixpanel** sends it now.

## Status

- `HeartbeatTest`: 25 Robolectric tests pass. They cover pause ticks, manual beats by id, catching up after suspension, the background option and recovery.
- The full `:analytics:testDebugUnitTest` suite and `animalsnifferRelease` pass.
- The demo page compiles (checked with JDK 17 because no JDK 8 is available). It hasn't been run on a device or emulator. The same screen has been run end to end on the iOS simulator (see `HEARTBEAT.md` in the Swift fork).

Code: `HeartbeatOptions.java` and `HeartbeatManager.java` in `analytics/src/main/java/com/mixpanel/android/mpmetrics/`, with the option in `MixpanelOptions.java`. Tests: `HeartbeatTest.java`. Demo: `analytics/mixpaneldemo/.../HeartbeatPage.kt`.
