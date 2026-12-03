package com.mixpanel.android.mpmetrics;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import com.mixpanel.android.util.MPLog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;

/**
 * Aggregates heartbeats into sessions and sends one event per session.
 *
 * <p>A session is keyed by its custom heartbeat id, or else by event name + content id. Each beat
 * folds its properties into the session and saves it, so a killed process loses at most the time
 * since the last beat; leftovers are sent on the next launch with {@code $flush_reason=recovered}.
 *
 * <p>State is guarded by {@link #mLock}. Timers and disk writes run on one shared background
 * thread, and events are tracked outside the lock.
 */
class HeartbeatManager {

    interface Tracker {
        void track(String eventName, JSONObject properties);
    }

    interface Clock {
        long now();
    }

    static final String REASON_TIMEOUT = "timeout";
    static final String REASON_STOP = "stop";
    static final String REASON_BACKGROUND = "background";
    static final String REASON_RESET = "reset";
    static final String REASON_RECOVERED = "recovered";

    static final int MAX_SESSIONS = 50;
    static final int MAX_LIST_LENGTH = 100;

    private static final String LOGTAG = "MixpanelAPI.Heartbeat";
    private static Looper sLooper;

    private final Object mLock = new Object();
    private final Map<String, Session> mSessions = new HashMap<>();
    private final Future<SharedPreferences> mPrefs;
    private final Tracker mTracker;
    private final Handler mHandler;
    private final Clock mClock;

    HeartbeatManager(Future<SharedPreferences> prefs, Tracker tracker) {
        this(prefs, tracker, sharedLooper(), System::currentTimeMillis);
    }

    HeartbeatManager(Future<SharedPreferences> prefs, Tracker tracker, Looper looper, Clock clock) {
        mPrefs = prefs;
        mTracker = tracker;
        mHandler = new Handler(looper);
        mClock = clock;
    }

    private static synchronized Looper sharedLooper() {
        if (sLooper == null) {
            final HandlerThread thread = new HandlerThread(
                    "com.mixpanel.android.Heartbeat", android.os.Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            sLooper = thread.getLooper();
        }
        return sLooper;
    }

    /**
     * Records a beat, creating the session on first use. {@code autoBeat} makes the SDK beat on
     * its own until {@link #stop}. Returns the session's heartbeat id, or null if not recorded.
     */
    String beat(String eventName, String contentId, JSONObject properties,
                HeartbeatOptions options, boolean autoBeat) {
        if (eventName == null || eventName.isEmpty()) {
            MPLog.e(LOGTAG, "heartbeat requires an event name");
            return null;
        }
        if (options == null) options = HeartbeatOptions.DEFAULT;
        final String key = options.getHeartbeatId() != null
                ? "id:" + options.getHeartbeatId()
                : eventName + '\u0000' + (contentId == null ? "" : contentId);

        JSONObject expired = null;
        final String id;
        synchronized (mLock) {
            final long now = mClock.now();
            // A custom id finds any open session with that id, including an SDK-generated one.
            Session session = options.getHeartbeatId() != null
                    ? find(options.getHeartbeatId()) : mSessions.get(key);
            if (session != null && session.expired(now)) {
                // Its timer was held up (e.g. the app was suspended); it ended at its last beat.
                expired = end(session, REASON_TIMEOUT);
                session = null;
            }
            final boolean isNew = session == null;
            if (isNew) {
                if (mSessions.size() >= MAX_SESSIONS) {
                    MPLog.w(LOGTAG, "Too many open heartbeat sessions; dropping " + eventName);
                    id = null;
                } else {
                    session = new Session(key, eventName, contentId, options, now);
                    mSessions.put(key, session);
                    id = session.id;
                }
            } else {
                id = session.id;
            }
            if (session != null) {
                final boolean startsAutoBeat = autoBeat && !session.autoBeat;
                if (startsAutoBeat) {
                    session.autoBeat = true;
                    session.intervalMillis = options.getIntervalMillis();
                }
                session.skipGap(now);
                session.record(now, properties);
                // A manual beat into an auto-beat or paused session keeps that session's cadence.
                if (isNew || startsAutoBeat || (!session.autoBeat && !session.paused)) schedule(session);
                persist(session);
            }
        }
        send(expired);
        return id;
    }

    /** Ends the session with this heartbeat id and sends it now. */
    void stop(String heartbeatId, JSONObject properties) {
        if (heartbeatId == null) return;
        final JSONObject event;
        synchronized (mLock) {
            final Session session = findOpen(heartbeatId);
            if (session == null) return;
            session.record(mClock.now(), properties);
            event = end(session, REASON_STOP);
        }
        send(event);
    }

    /**
     * Stops counting time for a session. Until resumed or stopped it doesn't time out, and every
     * interval its timer folds {@code properties} in (numbers incremented, strings replaced).
     */
    void pause(String heartbeatId, JSONObject properties) {
        if (heartbeatId == null) return;
        final JSONObject pauseProps;
        try {
            pauseProps = properties == null ? null : new JSONObject(properties.toString());
        } catch (JSONException e) {
            MPLog.w(LOGTAG, "Could not read pause properties", e);
            return;
        }
        synchronized (mLock) {
            final Session session = findOpen(heartbeatId);
            if (session == null) return;
            session.pause(mClock.now());
            session.pauseProps = pauseProps;
            schedule(session);
            persist(session);
        }
    }

    /** Restarts the clock for a paused session. */
    void resume(String heartbeatId) {
        if (heartbeatId == null) return;
        synchronized (mLock) {
            final Session session = findOpen(heartbeatId);
            if (session == null || !session.paused) return;
            session.resume(mClock.now());
            session.pauseProps = null;
            schedule(session);
            persist(session);
        }
    }

    /** Ends and sends every open session, e.g. on background or reset. */
    void flushAll(String reason) {
        final List<JSONObject> events = new ArrayList<>();
        synchronized (mLock) {
            final long now = mClock.now();
            for (Session session : new ArrayList<>(mSessions.values())) {
                session.touchPaused(now);
                events.add(end(session, reason));
            }
        }
        for (JSONObject event : events) send(event);
    }

    /** Drops every session without sending it (opt-out). */
    void clear() {
        synchronized (mLock) {
            for (Session session : mSessions.values()) mHandler.removeCallbacksAndMessages(session);
            mSessions.clear();
        }
        mHandler.post(() -> {
            final SharedPreferences prefs = prefs();
            if (prefs != null) prefs.edit().clear().apply();
        });
    }

    /** Sends sessions a previous process left on disk. Call once, at startup. */
    void recover() {
        mHandler.post(() -> {
            final SharedPreferences prefs = prefs();
            if (prefs == null) return;
            final Map<String, ?> stored = prefs.getAll();
            if (stored.isEmpty()) return;
            prefs.edit().clear().apply();
            for (Object json : stored.values()) {
                try {
                    send(Session.fromJson(new JSONObject((String) json)).toEvent(REASON_RECOVERED));
                } catch (Exception e) {
                    MPLog.w(LOGTAG, "Dropping unreadable heartbeat session", e);
                }
            }
        });
    }

    // Must hold mLock.
    private JSONObject end(Session session, String reason) {
        mSessions.remove(session.key);
        mHandler.removeCallbacksAndMessages(session);
        final String id = session.id;
        mHandler.post(() -> {
            final SharedPreferences prefs = prefs();
            if (prefs != null) prefs.edit().remove(id).apply();
        });
        return session.toEvent(reason);
    }

    // Must hold mLock. One pending timer per session, tagged with the session as its token.
    private void schedule(final Session session) {
        mHandler.removeCallbacksAndMessages(session);
        final long delay = session.autoBeat || session.paused
                ? session.intervalMillis : session.timeoutMillis;
        mHandler.postAtTime(() -> onTimer(session), session, SystemClock.uptimeMillis() + delay);
    }

    private void onTimer(Session session) {
        JSONObject event = null;
        synchronized (mLock) {
            if (mSessions.get(session.key) != session) return;
            final long now = mClock.now();
            if (session.paused) {
                session.pauseTick(now);
                schedule(session);
                persist(session);
            } else if (session.autoBeat) {
                session.skipGap(now);
                session.record(now, null);
                schedule(session);
                persist(session);
            } else {
                event = end(session, REASON_TIMEOUT);
            }
        }
        if (event != null) send(event);
    }

    // Must hold mLock. Serialize now, write on the background thread.
    private void persist(Session session) {
        final String id = session.id;
        final String json;
        try {
            json = session.toJson().toString();
        } catch (JSONException e) {
            MPLog.w(LOGTAG, "Could not save heartbeat session", e);
            return;
        }
        mHandler.post(() -> {
            final SharedPreferences prefs = prefs();
            if (prefs != null) prefs.edit().putString(id, json).apply();
        });
    }

    // Must hold mLock.
    private Session find(String heartbeatId) {
        for (Session session : mSessions.values()) {
            if (session.id.equals(heartbeatId)) return session;
        }
        return null;
    }

    // Must hold mLock.
    private Session findOpen(String heartbeatId) {
        final Session session = find(heartbeatId);
        if (session == null) MPLog.w(LOGTAG, "No open heartbeat session " + heartbeatId);
        return session;
    }

    private void send(JSONObject event) {
        if (event == null) return;
        try {
            final String name = (String) event.remove("event");
            mTracker.track(name, event);
        } catch (Exception e) {
            MPLog.e(LOGTAG, "Failed to send heartbeat event", e);
        }
    }

    private SharedPreferences prefs() {
        try {
            return mPrefs.get();
        } catch (Exception e) {
            MPLog.e(LOGTAG, "Heartbeat storage unavailable", e);
            return null;
        }
    }

    /** One aggregated session. Mutated only while holding the manager's lock. */
    static final class Session {
        final String key;
        final String id;
        final String insertId;
        final String eventName;
        final String contentId;
        final long timeoutMillis;
        final Map<String, HeartbeatOptions.Reducer> reducers;
        final JSONObject props = new JSONObject();
        final Map<String, Integer> counts = new HashMap<>();
        boolean autoBeat;
        long intervalMillis;
        long start;          // start of the current unpaused stretch
        long activeMillis;   // time counted before the current stretch
        long lastBeat;
        boolean paused;
        JSONObject pauseProps;   // folded in on each tick while paused
        long pausedAt;           // start of the current pause
        long pausedMillis;       // finished pauses
        int beats;

        Session(String key, String eventName, String contentId, HeartbeatOptions options, long now) {
            this(key,
                    options.getHeartbeatId() != null ? options.getHeartbeatId() : UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), eventName, contentId,
                    options.getTimeoutMillis(), options.getIntervalMillis(),
                    new HashMap<>(options.getReducers()));
            start = now;
        }

        private Session(String key, String id, String insertId, String eventName, String contentId,
                        long timeoutMillis, long intervalMillis,
                        Map<String, HeartbeatOptions.Reducer> reducers) {
            this.key = key;
            this.id = id;
            this.insertId = insertId;
            this.eventName = eventName;
            this.contentId = contentId;
            this.timeoutMillis = timeoutMillis;
            this.intervalMillis = intervalMillis;
            this.reducers = reducers;
        }

        void record(long now, JSONObject properties) {
            beats++;
            lastBeat = Math.max(lastBeat, now);
            if (properties == null) return;
            final Iterator<String> keys = properties.keys();
            while (keys.hasNext()) {
                final String name = keys.next();
                try {
                    merge(name, properties.get(name));
                } catch (JSONException e) {
                    MPLog.w(LOGTAG, "Skipping heartbeat property " + name, e);
                }
            }
        }

        void pause(long now) {
            if (paused) return;
            lastBeat = Math.max(lastBeat, now);
            activeMillis += Math.max(0L, now - start);
            pausedAt = now;
            paused = true;
        }

        void resume(long now) {
            if (!paused) return;
            paused = false;
            pausedMillis += Math.max(0L, now - pausedAt);
            start = now;
            lastBeat = Math.max(lastBeat, now);
        }

        /** Pause tick: numbers in pauseProps are added, everything else replaced. */
        void pauseTick(long now) {
            touchPaused(now);
            if (pauseProps == null) return;
            final Iterator<String> keys = pauseProps.keys();
            while (keys.hasNext()) {
                final String name = keys.next();
                try {
                    final Object value = pauseProps.get(name);
                    final Object current = props.opt(name);
                    props.put(name, value instanceof Number && current instanceof Number
                            ? add((Number) current, (Number) value) : copy(value));
                } catch (JSONException e) {
                    MPLog.w(LOGTAG, "Skipping heartbeat property " + name, e);
                }
            }
        }

        /** A tick session whose timeout passed without its timer firing. */
        boolean expired(long now) {
            return !paused && !autoBeat && now - lastBeat >= timeoutMillis;
        }

        /**
         * An auto-beat session that missed beats was suspended with the app; leave that gap out
         * of {@code $duration} instead of counting it as activity.
         */
        void skipGap(long now) {
            if (paused || !autoBeat || now - lastBeat <= 2 * intervalMillis) return;
            activeMillis += Math.max(0L, lastBeat - start);
            start = now;
        }

        // Active time: completed stretches plus the open one, up to the last beat.
        long durationMillis() {
            return activeMillis + (paused ? 0L : Math.max(0L, lastBeat - start));
        }

        // Paused time: finished pauses plus an open one, up to the last time the session was seen.
        long pausedDurationMillis() {
            return pausedMillis + (paused ? Math.max(0L, lastBeat - pausedAt) : 0L);
        }

        /**
         * Marks a paused session as still open at {@code now}, so an open pause counts up to here.
         * Doesn't touch {@code $duration}, which ignores lastBeat while paused.
         */
        void touchPaused(long now) {
            if (paused) lastBeat = Math.max(lastBeat, now);
        }

        private void merge(String name, Object value) throws JSONException {
            final Integer seen = counts.get(name);
            final int count = seen == null ? 1 : seen + 1;
            counts.put(name, count);
            final Object current = props.opt(name);
            final HeartbeatOptions.Reducer reducer = reducers.get(name);

            if (reducer == null) {
                props.put(name, combineByType(current, value));
                return;
            }
            switch (reducer) {
                case SUM:
                case AVG:   // keeps the running sum; divided by count in toEvent()
                    props.put(name, value instanceof Number && current instanceof Number
                            ? add((Number) current, (Number) value) : value);
                    break;
                case MIN:
                case MAX:
                    if (value instanceof Number && current instanceof Number) {
                        final double a = ((Number) current).doubleValue();
                        final double b = ((Number) value).doubleValue();
                        final boolean takeNew = reducer == HeartbeatOptions.Reducer.MIN ? b < a : b > a;
                        if (!takeNew) break;
                    }
                    props.put(name, value);
                    break;
                case FIRST:
                    if (current == null) props.put(name, copy(value));
                    break;
                case LAST:
                    props.put(name, copy(value));
                    break;
                case COUNT:
                    props.put(name, count);
                    break;
            }
        }

        // Default rules: numbers sum, arrays append (capped), objects shallow-merge, rest last-wins.
        private static Object combineByType(Object current, Object value) throws JSONException {
            if (value instanceof Number && current instanceof Number) {
                return add((Number) current, (Number) value);
            }
            if (value instanceof JSONArray && current instanceof JSONArray) {
                final JSONArray list = (JSONArray) current;
                final JSONArray more = (JSONArray) value;
                for (int i = 0; i < more.length() && list.length() < MAX_LIST_LENGTH; i++) {
                    list.put(more.get(i));
                }
                return list;
            }
            if (value instanceof JSONObject && current instanceof JSONObject) {
                final JSONObject merged = (JSONObject) current;
                final JSONObject more = (JSONObject) value;
                final Iterator<String> keys = more.keys();
                while (keys.hasNext()) {
                    final String k = keys.next();
                    merged.put(k, more.get(k));
                }
                return merged;
            }
            return copy(value);
        }

        // Containers are copied so later beats never mutate the caller's objects.
        private static Object copy(Object value) throws JSONException {
            if (value instanceof JSONArray) {
                final JSONArray source = (JSONArray) value;
                final JSONArray out = new JSONArray();
                for (int i = 0; i < source.length() && i < MAX_LIST_LENGTH; i++) out.put(source.get(i));
                return out;
            }
            if (value instanceof JSONObject) {
                return new JSONObject(value.toString());
            }
            return value;
        }

        private static Number add(Number a, Number b) {
            if (isWhole(a) && isWhole(b)) return a.longValue() + b.longValue();
            return a.doubleValue() + b.doubleValue();
        }

        private static boolean isWhole(Number n) {
            return n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte;
        }

        /** The event to send: aggregated properties plus the heartbeat's own fields. */
        JSONObject toEvent(String reason) {
            try {
                final JSONObject event = new JSONObject(props.toString());
                for (Map.Entry<String, HeartbeatOptions.Reducer> entry : reducers.entrySet()) {
                    final Object sum = event.opt(entry.getKey());
                    final Integer count = counts.get(entry.getKey());
                    if (entry.getValue() == HeartbeatOptions.Reducer.AVG
                            && sum instanceof Number && count != null && count > 0) {
                        event.put(entry.getKey(), ((Number) sum).doubleValue() / count);
                    }
                }
                event.put("event", eventName);
                event.put("$heartbeat_id", id);
                if (contentId != null) event.put("$contentId", contentId);
                event.put("$duration", durationMillis() / 1000.0);
                event.put("$paused_duration", pausedDurationMillis() / 1000.0);
                event.put("$heartbeats", beats);
                event.put("$flush_reason", reason);
                event.put("time", lastBeat);
                event.put("$insert_id", insertId);
                return event;
            } catch (JSONException e) {
                MPLog.e(LOGTAG, "Could not build heartbeat event", e);
                return null;
            }
        }

        JSONObject toJson() throws JSONException {
            final JSONObject reducerJson = new JSONObject();
            for (Map.Entry<String, HeartbeatOptions.Reducer> e : reducers.entrySet()) {
                reducerJson.put(e.getKey(), e.getValue().name());
            }
            return new JSONObject()
                    .put("key", key)
                    .put("id", id)
                    .put("insertId", insertId)
                    .put("event", eventName)
                    .putOpt("contentId", contentId)
                    .put("timeout", timeoutMillis)
                    .put("interval", intervalMillis)
                    .put("autoBeat", autoBeat)
                    .put("start", start)
                    .put("active", activeMillis)
                    .put("paused", paused)
                    .put("pausedAt", pausedAt)
                    .put("pausedTotal", pausedMillis)
                    .putOpt("pauseProps", pauseProps)
                    .put("last", lastBeat)
                    .put("beats", beats)
                    .put("reducers", reducerJson)
                    .put("counts", new JSONObject(counts))
                    .put("props", props);
        }

        static Session fromJson(JSONObject json) throws JSONException {
            final Map<String, HeartbeatOptions.Reducer> reducers = new HashMap<>();
            final JSONObject reducerJson = json.getJSONObject("reducers");
            for (Iterator<String> it = reducerJson.keys(); it.hasNext(); ) {
                final String k = it.next();
                reducers.put(k, HeartbeatOptions.Reducer.valueOf(reducerJson.getString(k)));
            }
            final Session s = new Session(json.getString("key"), json.getString("id"),
                    json.getString("insertId"), json.getString("event"),
                    json.has("contentId") ? json.getString("contentId") : null,
                    json.getLong("timeout"), json.getLong("interval"), reducers);
            s.autoBeat = json.getBoolean("autoBeat");
            s.start = json.getLong("start");
            s.activeMillis = json.optLong("active");
            s.paused = json.optBoolean("paused");
            s.pauseProps = json.optJSONObject("pauseProps");
            s.lastBeat = json.getLong("last");
            s.pausedAt = json.optLong("pausedAt", s.lastBeat);
            s.pausedMillis = json.optLong("pausedTotal");
            s.beats = json.getInt("beats");
            final JSONObject counts = json.getJSONObject("counts");
            for (Iterator<String> it = counts.keys(); it.hasNext(); ) {
                final String k = it.next();
                s.counts.put(k, counts.getInt(k));
            }
            final JSONObject props = json.getJSONObject("props");
            for (Iterator<String> it = props.keys(); it.hasNext(); ) {
                final String k = it.next();
                s.props.put(k, props.get(k));
            }
            return s;
        }
    }
}
