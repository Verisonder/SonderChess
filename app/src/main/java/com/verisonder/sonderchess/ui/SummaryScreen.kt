package com.verisonder.sonderchess.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.verisonder.sonderchess.core.Explain
import com.verisonder.sonderchess.core.Label
import com.verisonder.sonderchess.core.Phase
import com.verisonder.sonderchess.core.Review
import kotlin.math.roundToInt

/** The first page after analysis: coach, graph, accuracy, label counts. */
@Composable
fun SummaryScreen(o: Opened) {
    val r = o.review
    val me = o.saved.meWhite
    val fresh = remember(o.saved.id) { Played.first("summary" to o.saved.id) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Game Review", onBack = { AppModel.screen = Screen.Home })
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Coach(72.dp)
                Spacer(Modifier.width(6.dp))
                Bubble(Modifier.weight(1f)) { Text(Explain.summary(r, me), style = body(15, FontWeight.Medium, C.bubbleText)) }
            }
            Spacer(Modifier.height(12.dp))
            val marks =
                r.moves
                    .filter { it.label in setOf(Label.Brilliant, Label.Great, Label.Tricky, Label.Miss, Label.Mistake, Label.Blunder) }
                    .map { it.ply to it.label }
            EvalGraph(r.evals, marks, null, animate = fresh, onPick = { AppModel.screen = Screen.Board(o.saved.id, it - 1) })
            Spacer(Modifier.height(16.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                RowTitle("Players")
                PlayerCell(o.saved.white.name, true, o.saved.white.avatar)
                Spacer(Modifier.width(28.dp))
                PlayerCell(o.saved.black.name, false, o.saved.black.avatar)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowTitle("Accuracy")
                CountedScore(r.accuracyWhite, true, Modifier.weight(1f), decimals = true, animate = fresh)
                Spacer(Modifier.width(28.dp))
                CountedScore(r.accuracyBlack, false, Modifier.weight(1f), decimals = true, animate = fresh)
            }
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))
            Spacer(Modifier.height(6.dp))
            // The labels that tell the story; the rest (and empty ones) fold away until asked for.
            var all by rememberSaveable(o.saved.id) { mutableStateOf(false) }
            val shown =
                Label.entries.filter { l ->
                    all || (l !in QUIET && (r.count(true, l) > 0 || r.count(false, l) > 0))
                }
            Column(Modifier.animateContentSize(tween(260))) {
                for ((i, l) in shown.withIndex()) {
                    // Tapping a count opens that player's first move with this label; tapping the
                    // row opens yours (or the opponent's when you have none).
                    fun first(white: Boolean) = r.moves.firstOrNull { it.white == white && it.label == l }?.ply
                    val mine = first(me) ?: first(!me)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(36.dp)
                            .appear(i, listOf("summary", o.saved.id, l.ordinal))
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = mine != null) { mine?.let { AppModel.screen = Screen.Board(o.saved.id, it) } },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RowTitle(l.title)
                        Count(r.count(true, l), l, Modifier.weight(1f), fresh) {
                            first(true)?.let { AppModel.screen = Screen.Board(o.saved.id, it) }
                        }
                        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { LabelIcon(l, 22.dp) }
                        Count(r.count(false, l), l, Modifier.weight(1f), fresh) {
                            first(false)?.let { AppModel.screen = Screen.Board(o.saved.id, it) }
                        }
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { all = !all },
                contentAlignment = Alignment.Center,
            ) {
                val turn by animateFloatAsState(if (all) 180f else 0f, tween(260), label = "fold")
                Canvas(Modifier.size(16.dp).graphicsLayer { rotationZ = turn }) {
                    val w = 2.5.dp.toPx()
                    drawLine(
                        C.dim,
                        Offset(size.width * 0.15f, size.height * 0.35f),
                        Offset(size.width / 2, size.height * 0.7f),
                        w,
                        StrokeCap.Round,
                    )
                    drawLine(
                        C.dim,
                        Offset(size.width * 0.85f, size.height * 0.35f),
                        Offset(size.width / 2, size.height * 0.7f),
                        w,
                        StrokeCap.Round,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                RowTitle("Game Rating")
                CountedScore(r.rating(true).toDouble(), true, Modifier.weight(1f), decimals = false, animate = fresh)
                Spacer(Modifier.width(28.dp))
                CountedScore(r.rating(false).toDouble(), false, Modifier.weight(1f), decimals = false, animate = fresh)
            }
            Highlights(o)
            Spacer(Modifier.height(16.dp))
            PhaseRatings(o, fresh)
            r.opening?.let {
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.Top) {
                    RowTitle("Opening")
                    Text(it, style = body(14, FontWeight.Medium, C.dim), modifier = Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Depth ${o.saved.depth} · estimates, not official ratings",
                style = body(11, color = C.faint),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
        }
        Box(Modifier.padding(16.dp)) {
            GreenButton("Start Review") { AppModel.screen = Screen.Board(o.saved.id, -1) }
        }
    }
}

@Composable
private fun RowTitle(t: String) {
    Text(t, style = body(15, FontWeight.Bold, C.dim), modifier = Modifier.width(112.dp), maxLines = 1)
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.PlayerCell(
    name: String,
    white: Boolean,
    url: String?,
) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, style = body(13, FontWeight.Bold, C.dim), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        Avatar(name, white, 52.dp, url)
    }
}

@Composable
private fun CountedScore(
    value: Double,
    white: Boolean,
    modifier: Modifier,
    decimals: Boolean,
    animate: Boolean,
) {
    // Counts up from zero the first time this game's summary shows.
    val shown = remember { Animatable(if (animate) 0f else value.toFloat()) }
    LaunchedEffect(value) { shown.animateTo(value.toFloat(), tween(900, delayMillis = 150, easing = FastOutSlowInEasing)) }
    val text = if (decimals) "%.1f".format(shown.value) else (shown.value.toInt() / 50 * 50).toString()
    Box(
        modifier.height(44.dp).clip(RoundedCornerShape(6.dp)).background(if (white) C.bubble else C.panel2),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = body(19, FontWeight.Bold, if (white) C.bubbleText else C.text)) }
}

@Composable
private fun Count(
    n: Int,
    l: Label,
    modifier: Modifier,
    animate: Boolean,
    onClick: () -> Unit,
) {
    val shown = remember { Animatable(if (animate) 0f else n.toFloat()) }
    LaunchedEffect(
        n,
    ) { shown.animateTo(n.toFloat(), tween(500 + n * 25, delayMillis = 250 + l.ordinal * 45, easing = FastOutSlowInEasing)) }
    val v = shown.value.roundToInt()
    Text(
        v.toString(),
        style = body(17, FontWeight.Bold, if (n == 0) Color(0xFF6E6C69) else l.colour()),
        modifier = modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled = n > 0, onClick = onClick).padding(vertical = 4.dp),
        textAlign = TextAlign.Center,
    )
}

/** Labels left out of the folded table: they rarely tell you anything about the game. */
private val QUIET = setOf(Label.Book, Label.Good, Label.Inaccuracy)

/**
 * Your rating for each part of this game (opening, tactics, strategy, endgame), from how
 * accurate your moves were there: a tick when it went well, a question mark when it didn't.
 */
@Composable
private fun PhaseRatings(
    o: Opened,
    fresh: Boolean,
) {
    val me = o.saved.meWhite
    val phases = remember(o) { o.review.phases(me) }
    if (phases.values.all { it == null }) return
    Text("How you played", style = display(17), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    Spacer(Modifier.height(8.dp))
    for ((i, ph) in Phase.entries.withIndex()) {
        val acc = phases[ph]
        Row(
            Modifier.fillMaxWidth().height(40.dp).appear(i, listOf("phase", o.saved.id, i)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowTitle(ph.title)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when {
                    acc == null -> Text("—", style = body(17, FontWeight.Bold, C.faint))
                    acc >= 75.0 -> LabelIcon(Label.Excellent, 24.dp)
                    else -> LabelIcon(Label.Mistake, 24.dp)
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (acc != null) {
                    val shown = remember { Animatable(if (fresh) 0f else Review.ratingFor(acc, o.review.game.elo(me)).toFloat()) }
                    LaunchedEffect(acc) {
                        shown.animateTo(
                            Review.ratingFor(acc, o.review.game.elo(me)).toFloat(),
                            tween(800, delayMillis = 200 + i * 80, easing = FastOutSlowInEasing),
                        )
                    }
                    Text(
                        (shown.value.toInt() / 50 * 50).toString(),
                        style = body(17, FontWeight.Bold, C.text),
                    )
                }
            }
        }
    }
}

/** The moments worth going back to; tap one to open the review right there. */
@Composable
private fun Highlights(o: Opened) {
    val r = o.review
    val list = remember(o) { r.highlights(o.saved.meWhite) }
    if (list.isEmpty()) return
    Spacer(Modifier.height(16.dp))
    Text("Highlights", style = display(17), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
    Spacer(Modifier.height(6.dp))
    for ((i, h) in list.withIndex()) {
        val m = r.moves[h.ply]
        val num = r.game.positions()[h.ply].fullmove
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { AppModel.screen = Screen.Board(o.saved.id, h.ply) }
                .appear(i, listOf("highlight", o.saved.id, i))
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LabelIcon(h.label, 24.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(h.title, style = body(15, FontWeight.Bold))
                Text(
                    "$num${if (m.white) "." else "..."} ${figurine(m.san, m.white)} · ${h.label.title}",
                    style = body(13, color = C.faint),
                )
            }
            Text("›", style = body(22, FontWeight.Bold, C.faint))
        }
    }
}
