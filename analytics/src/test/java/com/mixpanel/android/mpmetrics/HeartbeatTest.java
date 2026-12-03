package com.mixpanel.android.mpmetrics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.SystemClock;

import androidx.test.core.app.ApplicationProvider;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

@RunWith(RobolectricTestRunner.class)
public class HeartbeatTest {

    private final List<JSONObject> mSent = new ArrayList<>();
    private Future<SharedPreferences> mPrefs;
    private HeartbeatManager mManager;

    @Before
    public void setUp() {
        final SharedPreferences prefs = ApplicationProvider.getApplicationContext()
                .getSharedPreferences("heartbeat-test-" + UUID.randomUUID(), Context.MODE_PRIVATE);
        mPrefs = CompletableFuture.completedFuture(prefs);
        mManager = newManager();
    }

    private HeartbeatManager newManager() {
        // Robolectric's paused main looper drives both the timers and the clock.
        return new HeartbeatManager(mPrefs, (name, props) -> {
            try {
                mSent.add(new JSONObject(props.toString()).put("event", name));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }, Looper.getMainLooper(), SystemClock::uptimeMillis);
    }

    private static void advance(int seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds));
    }

    private static JSONObject props(Object... pairs) throws Exception {
        final JSONObject json = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) json.put((String) pairs[i], pairs[i + 1]);
        return json;
    }

    @Test
    public void beatsAggregateAndFlushAfterTimeout() throws Exception {
        final String id = mManager.beat("Video Watched", "ep_1", props("rebuffer_ms", 400), null, false);
        advance(10);
        mManager.beat("Video Watched", "ep_1", props("rebuffer_ms", 250), null, false);
        advance(10);
        assertEquals(id, mManager.beat("Video Watched", "ep_1", null, null, false));

        advance(29);
        assertTrue("not sent before the timeout", mSent.isEmpty());
        advance(1);

        assertEquals(1, mSent.size());
        final JSONObject event = mSent.get(0);
        assertEquals("Video Watched", event.getString("event"));
        assertEquals(id, event.getString("$heartbeat_id"));
        assertEquals("ep_1", event.getString("$contentId"));
        assertEquals(20.0, event.getDouble("$duration"), 0.001);
        assertEquals(0.0, event.getDouble("$paused_duration"), 0.001);
        assertEquals(3, event.getInt("$heartbeats"));
        assertEquals(650, event.getLong("rebuffer_ms"));
        assertEquals("timeout", event.getString("$flush_reason"));
        assertTrue(event.has("$insert_id"));
        assertTrue(event.has("time"));
    }

    @Test
    public void defaultRulesPerType() throws Exception {
        mManager.beat("E", null, props("quality", "720p", "skips", new JSONArray().put(12),
                "meta", props("lang", "hi"), "live", true), null, false);
        mManager.beat("E", null, props("quality", "1080p", "skips", new JSONArray().put(48),
                "meta", props("subs", true), "live", false), null, false);
        mManager.flushAll(HeartbeatManager.REASON_BACKGROUND);

        final JSONObject event = mSent.get(0);
        assertEquals("1080p", event.getString("quality"));
        assertEquals("[12,48]", event.getJSONArray("skips").toString());
        assertEquals("hi", event.getJSONObject("meta").getString("lang"));
        assertTrue(event.getJSONObject("meta").getBoolean("subs"));
        assertFalse(event.getBoolean("live"));
        assertFalse("no content id sent when none given", event.has("$contentId"));
        assertEquals("background", event.getString("$flush_reason"));
    }

    @Test
    public void customReducers() throws Exception {
        final HeartbeatOptions options = new HeartbeatOptions.Builder()
                .reducer("depth", HeartbeatOptions.Reducer.MAX)
                .reducer("low", HeartbeatOptions.Reducer.MIN)
                .reducer("bitrate", HeartbeatOptions.Reducer.AVG)
                .reducer("screen", HeartbeatOptions.Reducer.FIRST)
                .reducer("taps", HeartbeatOptions.Reducer.COUNT)
                .build();
        mManager.beat("E", "c", props("depth", 30, "low", 5, "bitrate", 1000, "screen", "a", "taps", 1), options, false);
        mManager.beat("E", "c", props("depth", 80, "low", 9, "bitrate", 2000, "screen", "b", "taps", 1), null, false);
        mManager.beat("E", "c", props("depth", 50, "low", 2, "bitrate", 3000, "taps", 1), null, false);
        mManager.flushAll(HeartbeatManager.REASON_BACKGROUND);

        final JSONObject event = mSent.get(0);
        assertEquals(80, event.getInt("depth"));
        assertEquals(2, event.getInt("low"));
        assertEquals(2000.0, event.getDouble("bitrate"), 0.001);
        assertEquals("a", event.getString("screen"));
        assertEquals(3, event.getInt("taps"));
    }

    @Test
    public void listsAreCapped() throws Exception {
        for (int i = 0; i < HeartbeatManager.MAX_LIST_LENGTH + 20; i++) {
            mManager.beat("E", null, props("ids", new JSONArray().put(i)), null, false);
        }
        mManager.flushAll(HeartbeatManager.REASON_BACKGROUND);
        assertEquals(HeartbeatManager.MAX_LIST_LENGTH, mSent.get(0).getJSONArray("ids").length());
    }

    @Test
    public void sessionsAreKeyedByEventAndContentOrCustomId() throws Exception {
        final String a = mManager.beat("Watch", "v1", null, null, false);
        final String b = mManager.beat("Watch", "v2", null, null, false);
        final String c = mManager.beat("Ad", "v1", null, null, false);
        final HeartbeatOptions player2 = new HeartbeatOptions.Builder().heartbeatId("player-2").build();
        final String d = mManager.beat("Watch", "v1", null, player2, false);

        assertNotEquals(a, b);
        assertNotEquals(a, c);
        assertEquals("player-2", d);
        assertEquals(d, mManager.beat("Watch", "v1", null, player2, false));

        mManager.flushAll(HeartbeatManager.REASON_BACKGROUND);
        assertEquals(4, mSent.size());
    }

    @Test
    public void startBeatsOnItsOwnUntilStopped() throws Exception {
        final String id = mManager.beat("Read", "article_9", props("words", 100), null, true);
        advance(65);
        assertTrue("auto-beat sessions never time out", mSent.isEmpty());

        mManager.stop(id, props("words", 50));
        assertEquals(1, mSent.size());
        final JSONObject event = mSent.get(0);
        assertEquals("stop", event.getString("$flush_reason"));
        assertEquals(65.0, event.getDouble("$duration"), 0.001);
        assertEquals(8, event.getInt("$heartbeats")); // start + 6 auto beats + stop
        assertEquals(150, event.getInt("words"));

        advance(60);
        assertEquals("nothing more after stop", 1, mSent.size());
    }

    @Test
    public void stopWorksForTickSessionsAndIgnoresUnknownIds() throws Exception {
        final String id = mManager.beat("E", "c", null, null, false);
        mManager.stop("unknown", null);
        assertTrue(mSent.isEmpty());
        mManager.stop(id, null);
        assertEquals("stop", mSent.get(0).getString("$flush_reason"));
        advance(60);
        assertEquals(1, mSent.size());
    }

    @Test
    public void pausedTickSessionNeverTimesOutAndSkipsPausedTime() throws Exception {
        final String id = mManager.beat("Video Watched", "v", null, null, false);
        advance(10);
        mManager.beat("Video Watched", "v", null, null, false);
        advance(2);
        mManager.pause(id, null);       // 12s active
        advance(300);
        assertTrue("paused sessions don't time out", mSent.isEmpty());

        // A beat while paused is recorded but doesn't resume or add time.
        assertEquals(id, mManager.beat("Video Watched", "v", props("seeks", 1), null, false));
        advance(10);
        mManager.resume(id);
        advance(5);
        mManager.beat("Video Watched", "v", null, null, false);  // +5s
        advance(3);
        mManager.stop(id, null);        // +3s

        final JSONObject event = mSent.get(0);
        assertEquals(20.0, event.getDouble("$duration"), 0.001);
        assertEquals(310.0, event.getDouble("$paused_duration"), 0.001);
        assertEquals(5, event.getInt("$heartbeats"));
        assertEquals(1, event.getInt("seeks"));
        assertEquals("stop", event.getString("$flush_reason"));
    }

    @Test
    public void pauseTicksIncrementNumbersAndReplaceStrings() throws Exception {
        final String id = mManager.beat("Video Watched", "v", props("state", "playing"), null, false);
        advance(4);
        mManager.pause(id, props("paused_s", 10, "state", "paused"));
        advance(35);                    // 3 pause ticks at the 10s interval
        mManager.resume(id);
        advance(20);                    // no more pause ticks after resume
        mManager.beat("Video Watched", "v", props("state", "playing"), null, false);
        mManager.stop(id, null);

        final JSONObject event = mSent.get(0);
        assertEquals(30, event.getInt("paused_s"));
        assertEquals("exact, not rounded to ticks", 35.0, event.getDouble("$paused_duration"), 0.001);
        assertEquals("playing", event.getString("state"));
        assertEquals(24.0, event.getDouble("$duration"), 0.001);
        assertEquals(3, event.getInt("$heartbeats"));
    }

    @Test
    public void resumedTickSessionTimesOutAgain() {
        final String id = mManager.beat("E", "c", null, null, false);
        mManager.pause(id, null);
        advance(100);
        mManager.resume(id);
        advance(29);
        assertTrue(mSent.isEmpty());
        advance(1);
        assertEquals(1, mSent.size());
    }

    @Test
    public void pausedAutoBeatSessionStopsBeating() throws Exception {
        final String id = mManager.beat("Read", "a", null, null, true);
        advance(20);                    // 2 auto beats
        mManager.pause(id, null);
        advance(100);                   // none while paused
        mManager.resume(id);
        advance(10);                    // 1 more
        mManager.stop(id, null);

        final JSONObject event = mSent.get(0);
        assertEquals(30.0, event.getDouble("$duration"), 0.001);
        assertEquals(100.0, event.getDouble("$paused_duration"), 0.001);
        assertEquals(5, event.getInt("$heartbeats"));  // start + 3 auto + stop
    }

    @Test
    public void pauseAndResumeIgnoreUnknownIdsAndPausedSessionsFlush() throws Exception {
        mManager.pause("unknown", null);
        mManager.resume("unknown");
        mManager.pause(null, null);
        final String id = mManager.beat("E", "c", null, null, false);
        advance(7);
        mManager.pause(id, null);
        mManager.pause(id, null);       // no-op
        advance(50);
        mManager.flushAll(HeartbeatManager.REASON_BACKGROUND);
        assertEquals(7.0, mSent.get(0).getDouble("$duration"), 0.001);
        assertEquals("open pause counts up to the flush",
                50.0, mSent.get(0).getDouble("$paused_duration"), 0.001);
    }

    @Test
    public void pausedSessionIsRecoveredWithItsActiveTime() throws Exception {
        final String id = mManager.beat("Listen", "ep", null, null, false);
        advance(6);
        mManager.pause(id, null);
        advance(100);
        shadowOf(Looper.getMainLooper()).idle();

        final HeartbeatManager relaunched = newManager();
        relaunched.recover();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, mSent.size());
        assertEquals("recovered", mSent.get(0).getString("$flush_reason"));
        assertEquals(6.0, mSent.get(0).getDouble("$duration"), 0.001);
        assertEquals("up to the last pause tick saved before the kill",
                100.0, mSent.get(0).getDouble("$paused_duration"), 0.001);
    }

    // Manual beats by id

    @Test
    public void manualBeatJoinsRunningSessionByGeneratedId() throws Exception {
        final String id = mManager.beat("Video Watched", "v1", props("seeks", 0), null, true);
        advance(5);
        final HeartbeatOptions byId = new HeartbeatOptions.Builder().heartbeatId(id).build();
        assertEquals(id, mManager.beat("Player State", null, props("seeks", 1, "state", "buffering"), byId, false));
        advance(5);                     // auto beat still lands at 10s, not 15s
        mManager.beat("Player State", null, props("seeks", 1), byId, false);
        mManager.stop(id, null);

        assertEquals(1, mSent.size());
        final JSONObject event = mSent.get(0);
        assertEquals("Video Watched", event.getString("event"));
        assertEquals(id, event.getString("$heartbeat_id"));
        assertEquals(2, event.getInt("seeks"));
        assertEquals("buffering", event.getString("state"));
        assertEquals(5, event.getInt("$heartbeats"));  // start + 2 manual + 1 auto + stop
        assertEquals(10.0, event.getDouble("$duration"), 0.001);
    }

    @Test
    public void manualBeatDoesNotResetAutoBeatInterval() {
        final String id = mManager.beat("Read", "a", null, null, true);
        final HeartbeatOptions byId = new HeartbeatOptions.Builder().heartbeatId(id).build();
        for (int i = 0; i < 4; i++) {
            advance(3);
            mManager.beat("Read", null, null, byId, false);
        }
        // 12s in: the 10s auto beat must have happened despite manual beats every 3s.
        mManager.stop(id, null);
        assertEquals(7, mSent.get(0).optInt("$heartbeats"));  // start + 4 manual + 1 auto + stop
    }

    // Suspension

    @Test
    public void lateTickSessionEndsAtItsLastBeat() throws Exception {
        final FakeClock clock = new FakeClock(0);
        final HeartbeatManager manager = fakeClockManager(clock);
        manager.beat("E", "c", null, null, false);
        clock.now = 5_000;
        manager.beat("E", "c", null, null, false);
        clock.now = 3_605_000;          // an hour later; the timer was held up and hasn't fired
        final String next = manager.beat("E", "c", null, null, false);

        assertEquals(1, mSent.size());
        assertEquals("timeout", mSent.get(0).getString("$flush_reason"));
        assertEquals(5.0, mSent.get(0).getDouble("$duration"), 0.001);
        assertNotEquals(mSent.get(0).getString("$heartbeat_id"), next);
    }

    @Test
    public void autoBeatSessionSkipsSuspendedGap() throws Exception {
        final FakeClock clock = new FakeClock(0);
        final HeartbeatManager manager = fakeClockManager(clock);
        final String id = manager.beat("Read", "a", null, null, true);
        clock.now = 10_000;
        advance(10);                    // auto beat at 10s
        clock.now = 3_600_000;          // suspended for an hour
        advance(10);                    // the next auto beat sees the gap
        clock.now = 3_604_000;
        manager.stop(id, null);

        assertEquals(14.0, mSent.get(0).getDouble("$duration"), 0.001);
    }

    private HeartbeatManager fakeClockManager(HeartbeatManager.Clock clock) {
        return new HeartbeatManager(mPrefs, (name, p) -> {
            try {
                mSent.add(new JSONObject(p.toString()).put("event", name));
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }, Looper.getMainLooper(), clock);
    }

    private static final class FakeClock implements HeartbeatManager.Clock {
        long now;

        FakeClock(long now) {
            this.now = now;
        }

        @Override
        public long now() {
            return now;
        }
    }

    @Test
    public void newSessionAfterFlush() throws Exception {
        final String first = mManager.beat("E", "c", null, null, false);
        advance(30);
        final String second = mManager.beat("E", "c", null, null, false);
        assertNotEquals(first, second);
    }

    @Test
    public void killedSessionsAreRecoveredOnNextLaunch() throws Exception {
        final String id = mManager.beat("Listen", "ep_7", props("ms", 10), null, false);
        advance(5);
        mManager.beat("Listen", "ep_7", props("ms", 5), null, false);
        shadowOf(Looper.getMainLooper()).idle(); // let the disk write land

        // A new process: same storage, fresh manager.
        mSent.clear();
        final HeartbeatManager relaunched = newManager();
        relaunched.recover();
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals(1, mSent.size());
        final JSONObject event = mSent.get(0);
        assertEquals(id, event.getString("$heartbeat_id"));
        assertEquals("recovered", event.getString("$flush_reason"));
        assertEquals(15, event.getInt("ms"));
        assertEquals(5.0, event.getDouble("$duration"), 0.001);
        assertTrue(mPrefs.get().getAll().isEmpty());
    }

    @Test
    public void sentSessionsAreRemovedFromDisk() throws Exception {
        mManager.beat("E", "c", null, null, false);
        mManager.flushAll(HeartbeatManager.REASON_BACKGROUND);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(mPrefs.get().getAll().isEmpty());
    }

    @Test
    public void clearDropsEverything() throws Exception {
        mManager.beat("E", "c", null, null, false);
        mManager.clear();
        advance(60);
        assertTrue(mSent.isEmpty());
        assertTrue(mPrefs.get().getAll().isEmpty());
    }

    @Test
    public void rejectsMissingEventName() {
        assertNull(mManager.beat(null, "c", null, null, false));
        assertNull(mManager.beat("", "c", null, null, false));
    }

    @Test
    public void sessionLimit() {
        for (int i = 0; i < HeartbeatManager.MAX_SESSIONS; i++) {
            assertNotNull(mManager.beat("E", "c" + i, null, null, false));
        }
        assertNull(mManager.beat("E", "one-too-many", null, null, false));
    }

    @Test
    public void mixpanelApiSendsOnBackgroundAndRespectsOptOut() throws Exception {
        final List<String> tracked = new ArrayList<>();
        final MixpanelAPI mixpanel = new TestUtils.CleanMixpanelAPI(
                ApplicationProvider.getApplicationContext(),
                new TestUtils.EmptyPreferences(ApplicationProvider.getApplicationContext()),
                "heartbeat-token-" + UUID.randomUUID()) {
            @Override
            public void track(String eventName, JSONObject properties) {
                if (properties != null && properties.has("$heartbeat_id")) tracked.add(eventName);
            }
        };

        assertNotNull(mixpanel.heartbeat("Watch", "v1", props("n", 1)));
        mixpanel.onBackground();
        assertTrue("sessions stay open on background by default", tracked.isEmpty());
        mixpanel.reset();
        assertEquals(1, tracked.size());
        assertEquals("Watch", tracked.get(0));

        mixpanel.optOutTracking();
        assertNull(mixpanel.heartbeat("Watch", "v1"));
        assertNull(mixpanel.startHeartbeat("Watch", "v1"));
    }

    @Test
    public void flushOnBackgroundOption() throws Exception {
        final List<String> tracked = new ArrayList<>();
        final MixpanelAPI mixpanel = new TestUtils.CleanMixpanelAPI(
                ApplicationProvider.getApplicationContext(),
                new TestUtils.EmptyPreferences(ApplicationProvider.getApplicationContext()),
                "heartbeat-token-" + UUID.randomUUID(),
                new MixpanelOptions.Builder().heartbeatFlushOnBackground(true).build()) {
            @Override
            public void track(String eventName, JSONObject properties) {
                if (properties != null && properties.has("$heartbeat_id")) tracked.add(eventName);
            }
        };
        mixpanel.heartbeat("Watch", "v1");
        mixpanel.onBackground();
        assertEquals(1, tracked.size());
    }
}
