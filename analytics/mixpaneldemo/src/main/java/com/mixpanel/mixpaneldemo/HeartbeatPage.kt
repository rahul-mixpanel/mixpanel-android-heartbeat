@file:OptIn(ExperimentalMaterial3Api::class)

package com.mixpanel.mixpaneldemo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.mixpanel.android.mpmetrics.HeartbeatOptions
import com.mixpanel.android.mpmetrics.MixpanelAPI
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val TICK_MS = 2_000L
private val EPISODES = listOf("ep_812", "ep_813", "ep_814")

/**
 * Two ways to use heartbeat:
 * - Tick: a fake player calls heartbeat() every 2s while playing. Pause calls pauseHeartbeat(),
 *   so the session stays open and paused time isn't counted. Background the app or switch
 *   episodes and one "Episode Listened" event is sent per episode.
 * - Start/stop: startHeartbeat() beats on its own until stopHeartbeat(), with pause/resume.
 */
@Composable
fun HeartbeatPage(navController: NavHostController) {
    val context = LocalContext.current
    val mixpanel = remember { MixpanelAPI.getInstance(context, MIXPANEL_PROJECT_TOKEN, true) }
    val options = remember {
        HeartbeatOptions.Builder()
            .reducer("position_s", HeartbeatOptions.Reducer.MAX)
            .reducer("bitrate_kbps", HeartbeatOptions.Reducer.AVG)
            .build()
    }

    var playing by remember { mutableStateOf(false) }
    var episode by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var playerSession by remember { mutableStateOf<String?>(null) }
    var readingSession by remember { mutableStateOf<String?>(null) }
    var readingPaused by remember { mutableStateOf(false) }

    LaunchedEffect(playing, episode) {
        while (playing) {
            playerSession = mixpanel.heartbeat(
                "Episode Listened",
                EPISODES[episode],
                JSONObject()
                    .put("position_s", position)
                    .put("bitrate_kbps", listOf(64, 96, 128).random())
                    .put("output", "speaker"),
                options
            )
            delay(TICK_MS)
            position += (TICK_MS / 1000).toInt()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Heartbeat") },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Player (tick)", style = MaterialTheme.typography.titleMedium)
            Text("${EPISODES[episode]} · ${position}s · ${if (playing) "playing" else "paused"}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    playing = !playing
                    if (playing) mixpanel.resumeHeartbeat(playerSession)
                    else mixpanel.pauseHeartbeat(playerSession)
                }) { Text(if (playing) "Pause" else "Play") }
                OutlinedButton(onClick = {
                    playerSession?.let { mixpanel.stopHeartbeat(it) }
                    playerSession = null
                    episode = (episode + 1) % EPISODES.size
                    position = 0
                }) { Text("Next episode") }
            }
            Text("Session: ${playerSession ?: "none"}", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()

            Text("Reading (start/stop)", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    readingSession = readingSession?.let {
                        mixpanel.stopHeartbeat(it, JSONObject().put("finished", true))
                        null
                    } ?: mixpanel.startHeartbeat(
                        "Article Read", "article_42", JSONObject().put("section", "news"), null
                    )
                    readingPaused = false
                }) { Text(if (readingSession == null) "Start reading" else "Stop reading") }
                OutlinedButton(
                    enabled = readingSession != null,
                    onClick = {
                        if (readingPaused) mixpanel.resumeHeartbeat(readingSession)
                        else mixpanel.pauseHeartbeat(readingSession)
                        readingPaused = !readingPaused
                    }
                ) { Text(if (readingPaused) "Resume" else "Pause") }
            }
            Text("Session: ${readingSession ?: "none"}", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { mixpanel.flush() }) {
                Text("Flush queue")
            }
        }
    }
}
