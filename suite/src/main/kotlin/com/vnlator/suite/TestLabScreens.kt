package com.vnlator.suite

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R

/* The screens of the test mode; no state of their own beyond what is open. */

/** One shortcut on the setup screen. */
data class GameChoice(val key: String, val name: String, val engine: String, val cover: Bitmap?, val checked: Boolean)

data class PastRun(val id: String, val label: String)

class SetupModel(
    val games: List<GameChoice>?,
    val options: RunOptions,
    val warnings: List<String>,
    val overlayAllowed: Boolean,
    val pastRuns: List<PastRun>
)

interface SetupActions {
    fun toggle(key: String)
    fun selectAll(on: Boolean)
    fun selectUntested()
    fun options(options: RunOptions)
    fun start()
    fun allowOverlay()
    fun openRun(id: String)
}

@Composable
private fun Screen(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(12.dp), content = content)
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** [badge]: what is known about a game (tested before, movies), loaded by the caller. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SetupScreen(model: SetupModel, actions: SetupActions, badge: @Composable (GameChoice) -> Unit) {
    val games = model.games
    Screen(stringResource(R.string.testlab_title)) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(stringResource(R.string.testlab_intro), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(model.warnings) { warning ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Warning, null, Modifier.size(18.dp), tint = Color(0xFFFFB74D))
                    Spacer(Modifier.width(8.dp))
                    Text(warning, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (!model.overlayAllowed) item {
                Card {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.testlab_overlay), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.testlab_overlay_desc), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(actions::allowOverlay) { Text(stringResource(R.string.testlab_allow)) }
                    }
                }
            }
            item {
                Card {
                    val o = model.options
                    Label(stringResource(R.string.testlab_minutes))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (m in listOf(5, 10, 20, 30)) FilterChip(o.minutes == m, { actions.options(o.copy(minutes = m)) }, { Text("$m") })
                    }
                    Label(stringResource(R.string.testlab_tries))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (t in 1..TestRun.MAX_TRIES) FilterChip(o.tries == t, { actions.options(o.copy(tries = t)) }, { Text("$t") })
                    }
                    Label(stringResource(R.string.testlab_after_movie))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(o.afterMovie == AfterMovie.NEXT_GAME, { actions.options(o.copy(afterMovie = AfterMovie.NEXT_GAME)) },
                            { Text(stringResource(R.string.testlab_after_next)) })
                        FilterChip(o.afterMovie == AfterMovie.GO_ON, { actions.options(o.copy(afterMovie = AfterMovie.GO_ON)) },
                            { Text(stringResource(R.string.testlab_after_go_on)) })
                    }
                    Row(Modifier.clickable { actions.options(o.copy(dimScreen = !o.dimScreen)) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(o.dimScreen, { actions.options(o.copy(dimScreen = it)) })
                        Text(stringResource(R.string.testlab_dim))
                    }
                }
            }
            if (games == null) item { Box(Modifier.fillMaxWidth(), Alignment.Center) { CircularProgressIndicator() } }
            else if (games.isEmpty()) item { Text(stringResource(R.string.testlab_no_games)) }
            else {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
                        Text(stringResource(R.string.testlab_selected, games.count { it.checked }, games.size),
                            Modifier.align(Alignment.CenterVertically).padding(end = 8.dp))
                        TextButton({ actions.selectAll(true) }) { Text(stringResource(R.string.testlab_select_all)) }
                        TextButton({ actions.selectAll(false) }) { Text(stringResource(R.string.testlab_select_none)) }
                        TextButton(actions::selectUntested) { Text(stringResource(R.string.testlab_select_untested)) }
                    }
                }
                items(games, key = { it.key }) { game ->
                    Card(onClick = { actions.toggle(game.key) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(game.checked, { actions.toggle(game.key) })
                            val cover = game.cover
                            val shape = Modifier.size(44.dp, 60.dp).clip(RoundedCornerShape(6.dp))
                            if (cover != null) Image(cover.asImageBitmap(), null, shape, contentScale = ContentScale.Crop)
                            else Box(shape.background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) {
                                Text(game.name.take(1), style = MaterialTheme.typography.titleMedium)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(game.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (game.engine.isNotEmpty()) Text(game.engine, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                badge(game)
                            }
                        }
                    }
                }
            }
            if (model.pastRuns.isNotEmpty()) {
                item { Label(stringResource(R.string.testlab_past_runs)) }
                items(model.pastRuns, key = { "run:" + it.id }) { run -> Card(onClick = { actions.openRun(run.id) }) { Text(run.label) } }
            }
        }
        Spacer(Modifier.height(8.dp))
        Button(actions::start, Modifier.fillMaxWidth().height(52.dp), enabled = games?.any { it.checked } == true) {
            Text(stringResource(R.string.testlab_start), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Between two games. */
@Composable
fun ProgressScreen(headline: String, message: String, finished: List<Pair<String, Outcome>>, onStop: (() -> Unit)?) {
    Screen(stringResource(R.string.testlab_title)) {
        Text(headline, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(message)
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(finished) { (name, outcome) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(colorOf(outcome))
                    Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(outcomeText(outcome)), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (onStop != null) OutlinedButton(onStop, Modifier.fillMaxWidth()) { Text(stringResource(R.string.testlab_stop)) }
    }
}

interface ResultActions {
    fun export()
    fun upload()
    fun retryFailed()
    fun resume()
    fun done()
}

private fun colorOf(status: TestStatus) = when (status) {
    TestStatus.WORKS -> Color(0xFF66BB6A)
    TestStatus.MINOR -> Color(0xFFFFB74D)
    TestStatus.BROKEN -> Color(0xFFEF5350)
    TestStatus.NOT_TESTED -> Color(0xFF9E9E9E)
}

private fun colorOf(outcome: Outcome) = colorOf(testStatus(GameReport("", outcome = outcome)))

@Composable
private fun Dot(color: Color) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
    Spacer(Modifier.width(8.dp))
}

fun outcomeText(outcome: Outcome) = when (outcome) {
    Outcome.NOT_TESTED -> R.string.testlab_outcome_none
    Outcome.NO_START -> R.string.testlab_outcome_no_start
    Outcome.NO_PICTURE -> R.string.testlab_outcome_no_picture
    Outcome.CRASHED -> R.string.testlab_outcome_crashed
    Outcome.HUNG -> R.string.testlab_outcome_hung
    Outcome.STARTS -> R.string.testlab_outcome_starts
    Outcome.REACHES_TITLE -> R.string.testlab_outcome_title
    Outcome.PLAYS -> R.string.testlab_outcome_plays
}

private fun movieText(state: MovieState) = when (state) {
    MovieState.WORKS -> R.string.testlab_movies_ok
    MovieState.BROKEN -> R.string.testlab_movies_broken
    MovieState.NONE -> R.string.testlab_movies_none
    MovieState.UNKNOWN -> R.string.testlab_movies_unseen
}

/**
 * The popup of the end of a run: what works, what does not and why. [picture] loads the small pictures of a game.
 * [busy]: the pack is being written.
 */
@Composable
fun ResultScreen(report: TestReport, pictures: Map<String, List<Bitmap>>, stopReason: String, canContinue: Boolean,
                 busy: Boolean, actions: ResultActions, initiallyOpen: String? = null) {
    var open by remember { mutableStateOf(initiallyOpen) }
    val counts = report.games.groupingBy { testStatus(it) }.eachCount()
    fun n(s: TestStatus) = counts[s] ?: 0
    Screen(stringResource(R.string.testlab_results)) {
        Text(stringResource(R.string.testlab_count, report.games.size, n(TestStatus.WORKS), n(TestStatus.MINOR),
            n(TestStatus.BROKEN), n(TestStatus.NOT_TESTED)))
        if (stopReason.isNotEmpty()) Text(stringResource(R.string.testlab_stopped, stopReason),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(report.sorted()) { _, game ->
                Card(onClick = { open = if (open == game.title) null else game.title }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(colorOf(testStatus(game)))
                        Text(game.title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(outcomeText(game.outcome)), style = MaterialTheme.typography.bodySmall)
                    }
                    if (game.outcome != Outcome.NOT_TESTED) Text(stringResource(movieText(movieState(game))),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (movieState(game) == MovieState.BROKEN) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    if (game.reason.isNotEmpty()) Text(game.reason, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (open == game.title) Details(game, pictures[game.title].orEmpty())
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Buttons(canContinue, busy, n(TestStatus.BROKEN) + n(TestStatus.MINOR) > 0, actions)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(canContinue: Boolean, busy: Boolean, anyFailed: Boolean, actions: ResultActions) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (canContinue) Button(actions::resume) { Text(stringResource(R.string.testlab_continue)) }
        Button(actions::export, enabled = !busy) { Text(stringResource(R.string.testlab_export)) }
        OutlinedButton(actions::upload, enabled = !busy) { Text(stringResource(R.string.testlab_upload)) }
        if (anyFailed) OutlinedButton(actions::retryFailed, enabled = !busy) { Text(stringResource(R.string.testlab_retry_failed)) }
        OutlinedButton(actions::done) { Text(stringResource(R.string.testlab_done)) }
    }
}

@Composable
private fun Details(game: GameReport, pictures: List<Bitmap>) {
    Spacer(Modifier.height(6.dp))
    val facts = listOf(game.engine, game.exe).filter { it.isNotEmpty() }.joinToString(" · ")
    if (facts.isNotEmpty()) Text(facts, style = MaterialTheme.typography.bodySmall)
    if (game.setup.isNotEmpty()) Text(stringResource(R.string.testlab_setup, game.setup), style = MaterialTheme.typography.bodySmall)
    for (movie in game.movies) Text("▶ ${movie.name.ifEmpty { movie.format }}  ${movie.format}  ${movie.verdict.name.lowercase()}  ${movie.seconds.toInt()} s",
        style = MaterialTheme.typography.bodySmall)
    for (problem in game.problems.take(12)) Text("• $problem", style = MaterialTheme.typography.bodySmall)
    if (pictures.isNotEmpty()) LazyRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(pictures) { Image(it.asImageBitmap(), null, Modifier.size(160.dp, 90.dp), contentScale = ContentScale.Fit) }
    }
}
