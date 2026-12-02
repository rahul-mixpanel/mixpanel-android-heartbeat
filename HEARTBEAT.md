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
| `$duration` | Seconds from the first beat to the last. |
| `$heartbeats` | Number of beats. |
| `$flush_reason` | `timeout`, `stop`, `background`, `reset` or `recovered`. |
| `time`, `$insert_id` | The time of the last beat, and a stable id so retries are deduplicated. |

Your properties are combined across beats. By default numbers are summed, strings and booleans keep the latest value, arrays are appended (up to 100 items) and objects are shallow-merged. Use a reducer to change this for any property.

## How it behaves

- **Session key.** A session is keyed by `heartbeatId` if you set one, otherwise by event name + `contentId`. Repeated calls with the same key update the same session.
- **When it's sent.** A session is sent after 30s without a beat, on `stopHeartbeat`, when the app goes to the background, and on `reset()`. A beat after that starts a new session.
- **Kill-safe.** Every beat is saved to `SharedPreferences`. A session cut short by a crash or kill is sent on the next launch with `$flush_reason` set to `recovered`.
- **Opt-out.** Calls return `null` and open sessions are dropped.
- **Limits.** At most 50 open sessions per instance, and lists are capped at 100 items.

Code: `HeartbeatOptions.java` and `HeartbeatManager.java` in `analytics/src/main/java/com/mixpanel/android/mpmetrics/`. Tests: `HeartbeatTest.java`. Demo: **Heartbeat** on the demo app's landing page.
