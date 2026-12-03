@file:OptIn(ExperimentalMaterial3Api::class)

package com.mixpanel.mixpaneldemo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import com.mixpanel.android.eventbridge.MixpanelEvent
import com.mixpanel.android.eventbridge.MixpanelEventBridge
import com.mixpanel.android.mpmetrics.HeartbeatOptions
import com.mixpanel.android.mpmetrics.MixpanelAPI
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class Video(val id: String, val title: String, val length: Int)

private val VIDEOS = listOf(
    Video("vid_101", "Intro to Heartbeats", 180),
    Video("vid_102", "Funnels Deep Dive", 240),
    Video("vid_103", "Session Replay 101", 150),
)
private const val EVENT = "Video Watched"
private val SHOWN = setOf(
    "\$heartbeat_id", "\$contentId", "\$duration", "\$paused_duration", "\$heartbeats", "\$flush_reason", "title",
    "quality", "quality_changes", "seeks", "max_position_s", "paused_s", "player_state", "completed",
)

private enum class PlayerState(val label: String) { IDLE("Stopped"), PLAYING("Playing"), PAUSED("Paused") }

/**
 * Hackathon demo: a mock video player that tracks one "Video Watched" event per viewing.
 * - Play starts a session the SDK beats for (startHeartbeat, every 5s).
 * - Pause/Resume stop and restart the watch-time clock; while paused the SDK adds 5 to paused_s
 *   on every tick.
 * - +10s and Quality send a manual beat into the running session by its id.
 * - Stop or Next ends the session. The event the SDK sent shows up below.
 */
@Composable
fun HeartbeatPage(navController: NavHostController) {
    val context = LocalContext.current
    val mixpanel = remember { MixpanelAPI.getInstance(context, MIXPANEL_PROJECT_TOKEN, true) }
    val options = remember {
        HeartbeatOptions.Builder()
            .intervalSeconds(5)
            .reducer("max_position_s", HeartbeatOptions.Reducer.MAX)
            .build()
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    var state by remember { mutableStateOf(PlayerState.IDLE) }
    var videoIndex by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var watched by remember { mutableIntStateOf(0) }
    var paused by remember { mutableIntStateOf(0) }
    var quality by remember { mutableStateOf("720p") }
    var sessionId by remember { mutableStateOf<String?>(null) }
    var lastEvent by remember { mutableStateOf<MixpanelEvent?>(null) }
    val log = remember { mutableStateListOf<String>() }
    val video = VIDEOS[videoIndex]

    fun record(text: String) = log.add(0, "${timeFormat.format(Date())}  $text")
    fun short(id: String?) = id?.take(8) ?: "null"

    // A manual beat into the running session, found by its id.
    fun beat(properties: JSONObject) {
        val id = sessionId ?: return
        mixpanel.heartbeat(EVENT, null, properties, HeartbeatOptions.Builder().heartbeatId(id).build())
    }

    fun play() {
        position = 0; watched = 0; paused = 0
        sessionId = mixpanel.startHeartbeat(
            EVENT, video.id, JSONObject().put("title", video.title).put("quality", quality), options
        )
        state = PlayerState.PLAYING
        record("startHeartbeat(${video.id}) → ${short(sessionId)}")
    }

    fun pause() {
        mixpanel.pauseHeartbeat(sessionId, JSONObject().put("paused_s", 5).put("player_state", "paused"))
        state = PlayerState.PAUSED
        record("pauseHeartbeat(${short(sessionId)}, paused_s +5 per tick)")
    }

    fun resume() {
        mixpanel.resumeHeartbeat(sessionId)
        beat(JSONObject().put("player_state", "playing"))
        state = PlayerState.PLAYING
        record("resumeHeartbeat(${short(sessionId)})")
    }

    fun stop() {
        if (state == PlayerState.IDLE) return
        mixpanel.stopHeartbeat(
            sessionId,
            JSONObject().put("max_position_s", position).put("completed", position >= video.length)
        )
        record("stopHeartbeat(${short(sessionId)})")
        state = PlayerState.IDLE
        sessionId = null
    }

    // One-second clock for the mock player.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            when (state) {
                PlayerState.PLAYING -> {
                    watched++
                    position++
                    if (position >= VIDEOS[videoIndex].length) stop()
                }
                PlayerState.PAUSED -> paused++
                PlayerState.IDLE -> Unit
            }
        }
    }

    // Shows heartbeat events as the SDK tracks them.
    LaunchedEffect(Unit) {
        MixpanelEventBridge.events().collect { event ->
            if (event.properties?.has("\$heartbeat_id") == true) lastEvent = event
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Heartbeat demo") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.padding(innerPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black, RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(video.title, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${clock(position)} / ${clock(video.length)}",
                        color = Color.White, fontSize = 40.sp, fontFamily = FontFamily.Monospace
                    )
                    LinearProgressIndicator(
                        progress = { position.toFloat() / video.length },
                        modifier = Modifier.fillMaxWidth(),
                        color = Color.Red, trackColor = Color.DarkGray
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(state.label, color = Color.LightGray)
                        Spacer(Modifier.weight(1f))
                        Text(quality, color = Color.LightGray)
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val (label, action) = when (state) {
                            PlayerState.IDLE -> "Play" to ::play
                            PlayerState.PLAYING -> "Pause" to ::pause
                            PlayerState.PAUSED -> "Resume" to ::resume
                        }
                        Button(onClick = action, modifier = Modifier.weight(1f)) { Text(label) }
                        OutlinedButton(
                            onClick = ::stop, enabled = state != PlayerState.IDLE,
                            modifier = Modifier.weight(1f)
                        ) { Text("Stop") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                position = minOf(position + 10, video.length)
                                beat(JSONObject().put("seeks", 1).put("max_position_s", position))
                                record("heartbeat(id: ${short(sessionId)}, seeks +1)")
                            },
                            enabled = state != PlayerState.IDLE, modifier = Modifier.weight(1f)
                        ) { Text("+10s") }
                        OutlinedButton(
                            onClick = {
                                quality = if (quality == "720p") "1080p" else "720p"
                                beat(JSONObject().put("quality", quality).put("quality_changes", 1))
                                record("heartbeat(id: ${short(sessionId)}, quality $quality)")
                            },
                            enabled = state != PlayerState.IDLE, modifier = Modifier.weight(1f)
                        ) { Text(if (quality == "720p") "1080p" else "720p") }
                        OutlinedButton(
                            onClick = {
                                stop()
                                videoIndex = (videoIndex + 1) % VIDEOS.size
                                position = 0; watched = 0; paused = 0
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Next") }
                    }
                    OutlinedButton(
                        onClick = { mixpanel.flush(); record("flush()") },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Flush to Mixpanel") }
                }
            }

            item { Header("Session") }
            item { Field("Heartbeat id", sessionId?.let { it.take(8) + "…" } ?: "none") }
            item { Field("Watch time", "${watched}s") }
            item { Field("Paused time", "${paused}s") }

            item { Header("Last event sent by the SDK") }
            val event = lastEvent
            if (event == null) {
                item { Text("Stop the video or tap Next to send one", color = Color.Gray) }
            } else {
                item { Text(event.eventName, fontWeight = FontWeight.SemiBold) }
                val props = event.properties ?: JSONObject()
                items(props.keys().asSequence().filter { it in SHOWN }.sorted().toList()) { key ->
                    Field(key, props.opt(key).toString())
                }
            }

            item { Header("Calls") }
            if (log.isEmpty()) item { Text("Tap Play to start", color = Color.Gray) }
            items(log) { line ->
                Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Column {
        Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = Color.Gray)
        HorizontalDivider()
    }
}

@Composable
private fun Field(name: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(name, color = Color.Gray)
        Spacer(Modifier.weight(1f))
        Text(value, fontFamily = FontFamily.Monospace, maxLines = 1)
    }
}

private fun clock(seconds: Int) = "%d:%02d".format(seconds / 60, seconds % 60)
