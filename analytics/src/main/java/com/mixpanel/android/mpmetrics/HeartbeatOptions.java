package com.mixpanel.android.mpmetrics;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Options for {@link MixpanelAPI#heartbeat(String, String, org.json.JSONObject, HeartbeatOptions)}
 * and {@link MixpanelAPI#startHeartbeat(String, String, org.json.JSONObject, HeartbeatOptions)}.
 *
 * <p>Options are read when a session starts; later calls for the same session only use
 * {@link Builder#heartbeatId(String)} to find it.
 *
 * <pre>{@code
 * HeartbeatOptions options = new HeartbeatOptions.Builder()
 *         .heartbeatId(playerSessionId)              // keep concurrent sessions apart
 *         .reducer("bitrate", HeartbeatOptions.Reducer.AVG)
 *         .reducer("scroll_depth", HeartbeatOptions.Reducer.MAX)
 *         .build();
 * }</pre>
 */
public final class HeartbeatOptions {

    /** How a property's values are combined across beats. */
    public enum Reducer { SUM, MIN, MAX, AVG, FIRST, LAST, COUNT }

    public static final int DEFAULT_TIMEOUT_SECONDS = 30;
    public static final int DEFAULT_INTERVAL_SECONDS = 10;

    static final HeartbeatOptions DEFAULT = new Builder().build();

    private final String mHeartbeatId;
    private final long mTimeoutMillis;
    private final long mIntervalMillis;
    private final Map<String, Reducer> mReducers;

    private HeartbeatOptions(Builder builder) {
        mHeartbeatId = builder.mHeartbeatId;
        mTimeoutMillis = builder.mTimeoutSeconds * 1000L;
        mIntervalMillis = builder.mIntervalSeconds * 1000L;
        mReducers = Collections.unmodifiableMap(new HashMap<>(builder.mReducers));
    }

    @Nullable String getHeartbeatId() { return mHeartbeatId; }
    long getTimeoutMillis() { return mTimeoutMillis; }
    long getIntervalMillis() { return mIntervalMillis; }
    @NonNull Map<String, Reducer> getReducers() { return mReducers; }

    public static final class Builder {
        private String mHeartbeatId;
        private int mTimeoutSeconds = DEFAULT_TIMEOUT_SECONDS;
        private int mIntervalSeconds = DEFAULT_INTERVAL_SECONDS;
        private final Map<String, Reducer> mReducers = new HashMap<>();

        /**
         * Your own id for the session, such as a player session id. Use it when two sessions can
         * share an event name and content id, or pass the id of a running session (even an
         * SDK-generated one) to add a beat to it. Defaults to an SDK-generated UUID.
         */
        public Builder heartbeatId(@Nullable String heartbeatId) {
            mHeartbeatId = heartbeatId == null || heartbeatId.isEmpty() ? null : heartbeatId;
            return this;
        }

        /** Seconds without a beat before a {@code heartbeat()} session is sent. Default 30. */
        public Builder timeoutSeconds(int seconds) {
            if (seconds > 0) mTimeoutSeconds = seconds;
            return this;
        }

        /** Seconds between the SDK's own beats in a {@code startHeartbeat()} session. Default 10. */
        public Builder intervalSeconds(int seconds) {
            if (seconds > 0) mIntervalSeconds = seconds;
            return this;
        }

        /**
         * Overrides how {@code property} is combined. By default numbers are summed, strings and
         * booleans keep the latest value, arrays are appended and objects are shallow-merged.
         */
        public Builder reducer(@NonNull String property, @NonNull Reducer reducer) {
            mReducers.put(property, reducer);
            return this;
        }

        public HeartbeatOptions build() {
            return new HeartbeatOptions(this);
        }
    }
}
