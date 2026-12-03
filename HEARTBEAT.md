# Heartbeat (hackathon prototype)

Measure how long something lasts (watching, listening, reading, waiting, playing) and send it as **one** Mixpanel event instead of hundreds of pings. It works the same for any vertical: you choose the event name, what is being measured (`contentId`) and the properties.

## Use it

On every tick of your player or timer:

```java
mixpanel.heartbeat("Video Watched", videoId,
        new JSONObject().put("rebuffer_ms", rebufferMs).put("quality", "1080p"));
```

When there's no natural tick, let the SDK beat for you:

```java
String id = mixpanel.startHeartbeat("Article Read", articleId);
// ...
mixpanel.stopHeartbeat(id);
```

Pause and resume either kind of session. Paused time isn't counted and a paused session doesn't time out:

```java
mixpanel.pauseHeartbeat(id);   // e.g. the user paused the video
mixpanel.resumeHeartbeat(id);
```

Options (all optional):

```java
HeartbeatOptions options = new HeartbeatOptions.Builder()
        .heartbeatId(playerSessionId)                      // keep concurrent sessions apart
        .timeoutSeconds(30)                                // heartbeat(): silence before sending
        .intervalSeconds(10)                               // startHeartbeat(): SDK beat interval
        .reducer("bitrate", HeartbeatOptions.Reducer.AVG)  // SUM MIN MAX AVG FIRST LAST COUNT
        .build();
```

## What gets sent

| Property | Meaning |
|---|---|
| `$heartbeat_id` | The session id: yours if you passed one, otherwise a UUID. Returned by every call. |
| `$contentId` | The content id you passed, if any. |
| `$duration` | Active seconds from the first beat to the last, not counting paused time. |
| `$heartbeats` | Number of beats. |
| `$flush_reason` | `timeout`, `stop`, `background`, `reset` or `recovered`. |
| `time`, `$insert_id` | The time of the last beat, and a stable id so retries are deduplicated. |

Your properties are combined across beats. By default numbers are summed, strings and booleans keep the latest value, arrays are appended (up to 100 items) and objects are shallow-merged. Use a reducer to change this for any property.

## How it behaves

- **Session key.** A session is keyed by `heartbeatId` if you set one, otherwise by event name + `contentId`. Repeated calls with the same key update the same session.
- **When it's sent.** A session is sent after 30s without a beat, on `stopHeartbeat`, when the app goes to the background, and on `reset()`. A beat after that starts a new session.
- **Pause and resume.** While paused, a `heartbeat()` session doesn't time out and a `startHeartbeat()` session stops beating. A `heartbeat()` call for a paused session resumes it. A paused session is still sent on `stopHeartbeat`, background and `reset()`. Pausing doesn't count as a beat.
- **Kill-safe.** Every beat is saved to `SharedPreferences`. A session cut short by a crash or kill is sent on the next launch with `$flush_reason` set to `recovered`.
- **Opt-out.** Calls return `null` and open sessions are dropped.
- **Limits.** At most 50 open sessions per instance, and lists are capped at 100 items.

## Known limitations

- Sessions end when the app goes to the background. Audio that keeps playing in the background starts a new session on its next beat. That session is still saved, and recovered if the app is killed.
- `$duration` runs from the first beat to the last, so a `heartbeat()` session undercounts by up to one tick.

## Run the demo

1. In `analytics/mixpaneldemo/src/main/java/com/mixpanel/mixpaneldemo/MainActivity.kt`, set `MIXPANEL_PROJECT_TOKEN` to your project token. **Don't commit it.** Put the placeholder back after building, or add a local pre-commit hook that rejects the token.
2. Run `./gradlew :analytics:mixpaneldemo:installDebug`. The demo pins a **JDK 8** toolchain, so you need JDK 8 installed (Gradle can't download one on Apple Silicon).
3. Open **Heartbeat** on the landing page. Tap **Play** and/or **Start reading**, and try **Pause**/**Resume**. End the sessions with **Next episode** and **Stop reading**, or by backgrounding the app, then tap **Flush queue**.

## Status

- `HeartbeatTest`: 19 Robolectric tests pass, including pause and resume.
- The full `:analytics:testDebugUnitTest` suite passes (546 tests). `animalsnifferRelease` passes, so only APIs available on minSdk 21 are used.
- The demo page compiles (checked with JDK 17 because no JDK 8 is available). It hasn't been run on a device or emulator yet.
- The same API has been run end to end on the iOS simulator (see `HEARTBEAT.md` in the Swift fork).

Code: `HeartbeatOptions.java` and `HeartbeatManager.java` in `analytics/src/main/java/com/mixpanel/android/mpmetrics/`. Tests: `HeartbeatTest.java`. Demo: `analytics/mixpaneldemo/.../HeartbeatPage.kt`.
