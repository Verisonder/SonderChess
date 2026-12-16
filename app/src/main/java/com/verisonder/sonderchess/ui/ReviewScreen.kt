package com.verisonder.sonderchess.ui

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.verisonder.sonderchess.core.Clock
import com.verisonder.sonderchess.core.EngineLine
import com.verisonder.sonderchess.core.Explain
import com.verisonder.sonderchess.core.Label
import com.verisonder.sonderchess.core.Move
import com.verisonder.sonderchess.core.Piece
import com.verisonder.sonderchess.core.Position
import com.verisonder.sonderchess.core.PositionEval
import com.verisonder.sonderchess.engine.Stockfish
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.thread

/**
 * Move-by-move review. [startPly] is the move shown first (-1 = the starting position).
 */
@Composable
fun ReviewScreen(
    o: Opened,
    startPly: Int,
) {
    val r = o.review
    val positions = remember(o) { r.game.positions() }
    val spent = remember(o) { r.game.spent() }
    var ply by rememberSaveable(o.saved.id) { mutableStateOf(startPly) }
    var showBest by remember { mutableStateOf(false) }
    var arrows by rememberSaveable { mutableStateOf(AppModel.showArrows) }
    var flipped by rememberSaveable(o.saved.id) { mutableStateOf(!o.saved.meWhite) }
    val context = LocalContext.current
    val last = r.game.moves.size - 1

    // Your own moves from the position on the board (a side line): the game's moves stay as they
    // are; any step through the game (arrows, the strip, Next) goes back to it.
    var explore by remember { mutableStateOf<List<Pair<Position, Move>>>(emptyList()) }
    var liveEval by remember { mutableStateOf<PositionEval?>(null) }

    /** What the engine found for each position of the side line (and the one it starts from). */
    val sideEvals = remember { androidx.compose.runtime.mutableStateMapOf<String, PositionEval>() }

    // Explain: after a bad move, the engine's punishing line, one move at a time in plain words.
    var explainFor by remember { mutableStateOf(-2) }
    var refutation by remember { mutableStateOf<Explain.Refutation?>(null) }
    var explainStep by remember { mutableStateOf(0) }

    fun stopExplain() {
        explainFor = -2
        refutation = null
        explainStep = 0
    }

    fun go(p: Int) {
        val n = p.coerceIn(-1, last)
        showBest = false
        explore = emptyList()
        stopExplain()
        ply = n
    }

    val mr = if (ply >= 0) r.moves[ply] else null
    val bestMove =
        mr
            ?.bestUci
            ?.let { runCatching { Move.fromUci(it) }.getOrNull() }
            ?.takeIf { bm -> positions[ply].legalMoves().contains(bm) }
    val showingBest = showBest && mr != null && bestMove != null && mr.label != Label.Best
    val boardPos: Position =
        when {
            mr == null -> positions[0]
            showingBest -> positions[ply].play(bestMove!!)
            else -> positions[ply + 1]
        }
    val boardMove: Move? =
        when {
            mr == null -> null
            showingBest -> bestMove
            else -> r.game.moves[ply]
        }
    val boardLabel: Label? =
        when {
            mr == null -> null
            showingBest -> Label.Best
            else -> mr.label
        }
    val exploring = explore.isNotEmpty()
    val gamePos = boardPos
    val explaining = explainFor >= 0 && explainFor == ply && !exploring
    val ref = if (explaining) refutation else null
    val canExplain =
        !exploring && !showingBest && mr != null && mr.label in BAD && positions[ply + 1].legalMoves().isNotEmpty()
    // While explaining: the position after the first [explainStep] moves of the punishing line.
    val explainPos: Position? =
        ref?.let { rf ->
            var p = positions[ply + 1]
            for (m in rf.moves.take(explainStep)) p = p.play(m)
            p
        }
    val shownPos: Position =
        when {
            exploring -> explore.last().first
            explainPos != null -> explainPos
            else -> gamePos
        }
    val shownMove: Move? =
        when {
            exploring -> explore.last().second
            ref != null && explainStep > 0 -> ref.moves[explainStep - 1]
            else -> boardMove
        }
    val shownLabel: Label? = if (exploring || (ref != null && explainStep > 0) || !AppModel.boardLabels) null else boardLabel
    val evalNow: EngineLine =
        if (exploring) {
            liveEval?.lines?.firstOrNull() ?: r.evals[ply + 1]
        } else {
            r.evals[ply + 1]
        }
    // The arrow shows the best move for whoever is to move in the position on the board (after
    // your move, your opponent's best reply). "Best" still shows what you could have played.
    val boardArrows =
        if (ref != null) {
            // The next move of the line, in the threat colour.
            listOfNotNull(ref.moves.getOrNull(explainStep))
        } else if (arrows && !showingBest && (!exploring || liveEval != null)) {
            listOfNotNull(
                runCatching { Move.fromUci(evalNow.move) }
                    .getOrNull()
                    ?.takeIf { m -> shownPos.legalMoves().contains(m) },
            )
        } else {
            emptyList()
        }
    // After a bad move the arrow is the reply that punishes it: drawn as a threat.
    val threatArrow = ref != null || (!exploring && !showingBest && mr != null && mr.label in BAD)

    // Stockfish keeps looking at your side line as you play it, deeper and deeper, so the arrow
    // and the bar always show the best move there. Started the first time you move a piece.
    var engine by remember { mutableStateOf<Stockfish?>(null) }
    val lock = remember { Mutex() }
    LaunchedEffect(exploring) {
        if (exploring && engine == null) engine = runCatching { Stockfish.start(context) }.getOrNull()
    }
    DisposableEffect(Unit) {
        onDispose { engine?.let { e -> thread { runCatching { e.stop() }.also { e.close() } } } }
    }
    LaunchedEffect(explainFor) {
        val at = explainFor
        if (at < 0) return@LaunchedEffect
        if (engine == null) engine = runCatching { Stockfish.start(context) }.getOrNull()
        val e = engine ?: return@LaunchedEffect stopExplain()
        val from = positions[at + 1]
        val found =
            lock.withLock {
                runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { e.analyse(from.fen(), 18) } }.getOrNull()
            }
        if (explainFor != at) return@LaunchedEffect
        val line =
            found
                ?.lines
                ?.firstOrNull()
                ?.pv
                .orEmpty()
        refutation = Explain.refutation(from, line)
        if (refutation == null) stopExplain()
    }
    // The position the side line starts from already has the game's evaluation.
    LaunchedEffect(exploring) {
        if (exploring && !showingBest) sideEvals.putIfAbsent(gamePos.fen(), PositionEval(listOf(r.evals[ply + 1])))
        if (!exploring) sideEvals.clear()
    }
    val beforePos: Position? = if (exploring) (if (explore.size >= 2) explore[explore.size - 2].first else gamePos) else null
    LaunchedEffect(shownPos.fen(), engine, exploring) {
        liveEval = sideEvals[shownPos.fen()]
        val e = engine ?: return@LaunchedEffect
        if (!exploring) return@LaunchedEffect
        val fen = shownPos.fen()
        if (shownPos.legalMoves().isEmpty()) {
            sideEvals[fen] = PositionEval(emptyList())
            return@LaunchedEffect
        }
        lock.withLock {
            // The coach needs the position before your move too (it can't judge the move without it).
            val prev = beforePos
            if (prev != null && sideEvals[prev.fen()] == null && prev.legalMoves().isNotEmpty()) {
                runCatching { kotlinx.coroutines.withContext(Dispatchers.IO) { e.analyse(prev.fen(), 16) } }
                    .getOrNull()
                    ?.let { sideEvals[prev.fen()] = it }
            }
            coroutineScope {
                var live = true
                val work =
                    async(Dispatchers.IO) {
                        runCatching {
                            e.analyse(fen, 24) { pe ->
                                if (live) {
                                    liveEval = pe
                                    sideEvals[fen] = pe
                                }
                            }
                        }
                    }
                try {
                    work.await()
                } finally {
                    if (!work.isCompleted) {
                        live = false
                        runCatching { e.stop() }
                    }
                }
            }
        }
    }

    // A sound for every step, not for the first screen.
    val firstShow = remember { booleanArrayOf(true) }
    LaunchedEffect(ply, showingBest) {
        if (firstShow[0]) {
            firstShow[0] = false
            Sounds.preload(AppModel.soundSet)
            return@LaunchedEffect
        }
        if (ply < 0) return@LaunchedEffect
        val m = if (showingBest) bestMove else r.game.moves[ply]
        // A brilliant move gets its own sparkle instead of the plain move sound.
        val brilliant = !showingBest && r.moves[ply].label == Label.Brilliant
        if (m != null) Sounds.play(if (brilliant) SoundEvent.Brilliant else Sounds.eventFor(positions[ply], m))
    }

    // "Explain plays by itself": the next step after the chosen pause.
    LaunchedEffect(explainStep, ref, AppModel.explainAuto) {
        val rf = ref ?: return@LaunchedEffect
        val secs = AppModel.explainAuto
        if (secs <= 0 || explainStep >= rf.moves.size) return@LaunchedEffect
        kotlinx.coroutines.delay(secs * 1000L + if (explainStep == 0) 600L else 0L)
        explainStep++
    }
    LaunchedEffect(explainStep, ref) {
        val rf = ref ?: return@LaunchedEffect
        if (explainStep == 0) return@LaunchedEffect
        var p = positions[ply + 1]
        for (m in rf.moves.take(explainStep - 1)) p = p.play(m)
        Sounds.play(Sounds.eventFor(p, rf.moves[explainStep - 1]))
    }

    Box(Modifier.fillMaxSize()) {
        ReviewBackground()
        Column(Modifier.fillMaxSize()) {
            TopBar("Game Review", onBack = { AppModel.screen = Screen.Summary(o.saved.id) }) {
                Box(Modifier.size(48.dp).clickable { flipped = !flipped }, contentAlignment = Alignment.Center) {
                    FlipIcon()
                }
            }
            // Coach and speech bubble.
            Row(
                Modifier.fillMaxWidth().heightIn(min = 112.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Coach(68.dp, reactTo = ply)
                Spacer(Modifier.width(4.dp))
                Bubble(Modifier.weight(1f)) {
                    val explainKey =
                        when {
                            !explaining -> -1
                            ref == null -> 100
                            else -> explainStep
                        }
                    AnimatedContent(
                        targetState = BubbleKey(ply, showingBest, explore.size, explainKey),
                        transitionSpec = {
                            (fadeIn(tween(180, delayMillis = 60)) + scaleIn(tween(220, delayMillis = 60), initialScale = 0.94f))
                                .togetherWith(fadeOut(tween(90)))
                                .using(SizeTransform(clip = false))
                        },
                        label = "coach",
                    ) { k ->
                        when {
                            k.side > 0 -> SideBubble(o, explore.take(k.side), gamePos, sideEvals)
                            k.explain >= 0 -> ExplainBubble(ref, explainStep, r.evals[k.ply + 1])
                            else -> BubbleBody(o, positions, k.ply, k.best, spent)
                        }
                    }
                }
            }
            // Both players around the board: what each has taken, and the clocks at this move.
            val topWhite = flipped
            ReviewPlayer(o, topWhite, shownPos, positions[0], ply, spent)
            // Board with the eval bar.
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val boardSize = maxWidth - 18.dp
                Row(Modifier.height(boardSize)) {
                    EvalBar(evalNow, flipped, Modifier.fillMaxHeight())
                    InteractiveBoard(
                        position = shownPos,
                        flipped = flipped,
                        last = shownMove,
                        arrows = boardArrows,
                        label = shownLabel,
                        modifier = Modifier.size(boardSize),
                        arrowColor = if (threatArrow) C.threat else C.arrow,
                    ) { m ->
                        Sounds.play(Sounds.eventFor(shownPos, m))
                        if (explaining) stopExplain()
                        explore = explore + (shownPos.play(m) to m)
                    }
                }
            }
            ReviewPlayer(o, !topWhite, shownPos, positions[0], ply, spent)
            Box(Modifier.background(if (backgroundIsDark) Color.Transparent else C.bg.copy(alpha = 0.88f))) {
                MoveStrip(o, ply, onPick = { go(it) })
            }
            // The free space under the moves: swipe left for the next move, right for the one before.
            Box(
                Modifier.weight(1f).fillMaxWidth().pointerInput(ply, exploring, explaining) {
                    var dx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dx = 0f },
                        onDragEnd = {
                            val rf = refutation
                            if (explaining && rf != null) {
                                // In an explanation: step through its line.
                                if (dx < -60f && explainStep < rf.moves.size) explainStep++
                                if (dx > 60f && explainStep > 0) explainStep--
                            } else if (dx < -60f) {
                                go(ply + 1)
                            } else if (dx > 60f) {
                                // In a side line: one of your moves back first.
                                if (explore.isNotEmpty()) explore = explore.dropLast(1) else go(ply - 1)
                            }
                        },
                    ) { _, d -> dx += d }
                },
            )
            // Bottom bar.
            Row(
                Modifier.fillMaxWidth().background(C.bar).padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarButton("Show", on = arrows, enabled = true) { arrows = !arrows }
                BarButton(
                    "Best",
                    on = showingBest,
                    enabled =
                        !exploring && !explaining && mr != null && bestMove != null && mr.label != Label.Best && mr.label != Label.Book,
                ) {
                    showBest = !showBest
                }
                BarButton("Explain", on = explaining, enabled = canExplain || explaining) {
                    if (explaining) {
                        stopExplain()
                    } else {
                        explainStep = 0
                        refutation = null
                        explainFor = ply
                    }
                }
                BarButton("Share", on = false, enabled = true) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, r.game.toPgn())
                    context.startActivity(Intent.createChooser(send, "Share PGN"))
                }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    val rf = ref
                    val label =
                        when {
                            exploring -> "Back to game"
                            explaining && rf != null && explainStep < rf.moves.size -> "Next step"
                            explaining -> "Got it"
                            ply >= last -> "Done"
                            else -> "Next"
                        }
                    GreenButton(label, height = 52.dp) {
                        if (explaining) {
                            if (rf != null && explainStep < rf.moves.size) explainStep++ else stopExplain()
                        } else if (exploring) {
                            explore = emptyList()
                        } else if (ply >=
                            last
                        ) {
                            AppModel.screen = Screen.Summary(o.saved.id)
                        } else {
                            val only = if (AppModel.keyMovesMine) o.saved.meWhite else null
                            go(
                                com.verisonder.sonderchess.core
                                    .nextKeyMove(r.moves, ply, only),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveStrip(
    o: Opened,
    ply: Int,
    onPick: (Int) -> Unit,
) {
    val r = o.review
    val state = rememberLazyListState()
    LaunchedEffect(ply) { if (ply >= 0) state.animateScrollToItem(maxOf(0, ply - 2)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Chevron(left = true) { onPick(ply - 1) }
        LazyRow(state = state, modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items(r.moves.size) { i ->
                val m = r.moves[i]
                val on = i == ply
                Row(
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(chipBg(on))
                        .clickable { onPick(i) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (m.white) Text("${i / 2 + 1}.", style = body(14, color = C.faint))
                    if (m.white) Spacer(Modifier.width(4.dp))
                    // Only the moments that matter get a badge: a best move only when it punished a slip.
                    val punished = i > 0 && r.moves[i - 1].label in BAD
                    if (m.label in MARKED || (m.label == Label.Best && punished)) {
                        LabelIcon(m.label, 15.dp)
                        Spacer(Modifier.width(3.dp))
                    }
                    Text(
                        figurine(m.san, m.white),
                        style =
                            body(
                                15,
                                FontWeight.Bold,
                                if (on) {
                                    C.text
                                } else if (m.label in MARKED || (m.label == Label.Best && punished)) {
                                    m.label.colour()
                                } else {
                                    C.dim
                                },
                            ),
                    )
                }
            }
        }
        Chevron(left = false) { onPick(ply + 1) }
    }
}

@Composable
private fun Chevron(
    left: Boolean,
    onClick: () -> Unit,
) {
    Box(Modifier.size(40.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(14.dp)) {
            val w = 2.5.dp.toPx()
            val p =
                Path().apply {
                    if (left) {
                        moveTo(size.width * 0.7f, 0f)
                        lineTo(size.width * 0.25f, size.height / 2)
                        lineTo(size.width * 0.7f, size.height)
                    } else {
                        moveTo(size.width * 0.3f, 0f)
                        lineTo(size.width * 0.75f, size.height / 2)
                        lineTo(size.width * 0.3f, size.height)
                    }
                }
            drawPath(p, C.dim, style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}

@Composable
private fun BarButton(
    text: String,
    on: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val col =
        when {
            !enabled -> Color(0xFF5E5C59)
            on -> C.text
            else -> C.dim
        }
    Column(
        Modifier
            .width(56.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // All three icons share one stroke width, round ends and outline style.
        Canvas(Modifier.size(24.dp)) {
            val st = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val u = size.width / 24f

            fun o(
                x: Float,
                y: Float,
            ) = Offset(x * u, y * u)
            val p = Path()
            when (text) {
                "Show" -> {
                    p.moveTo(5f * u, 19f * u)
                    p.lineTo(18f * u, 6f * u)
                    p.moveTo(9.5f * u, 6f * u)
                    p.lineTo(18f * u, 6f * u)
                    p.lineTo(18f * u, 14.5f * u)
                    drawPath(p, col, style = st)
                }
                "Best" -> {
                    drawCircle(col, 6.5f * u, o(10.5f, 10.5f), style = st)
                    drawLine(col, o(15.3f, 15.3f), o(20f, 20f), st.width, StrokeCap.Round)
                }
                "Explain" -> {
                    // A light bulb: round top, narrow neck, two base lines.
                    p.moveTo(9f * u, 15.5f * u)
                    p.cubicTo(6.2f * u, 13.6f * u, 5.2f * u, 10.8f * u, 6.4f * u, 8.2f * u)
                    p.cubicTo(7.6f * u, 5.4f * u, 10f * u, 4f * u, 12f * u, 4f * u)
                    p.cubicTo(14f * u, 4f * u, 16.4f * u, 5.4f * u, 17.6f * u, 8.2f * u)
                    p.cubicTo(18.8f * u, 10.8f * u, 17.8f * u, 13.6f * u, 15f * u, 15.5f * u)
                    p.close()
                    drawPath(p, col, style = st)
                    drawLine(col, o(9.5f, 18.5f), o(14.5f, 18.5f), st.width, StrokeCap.Round)
                    drawLine(col, o(10.5f, 21f), o(13.5f, 21f), st.width, StrokeCap.Round)
                }
                else -> {
                    drawLine(col, o(8.4f, 10.8f), o(15.6f, 7.2f), st.width, StrokeCap.Round)
                    drawLine(col, o(8.4f, 13.2f), o(15.6f, 16.8f), st.width, StrokeCap.Round)
                    drawCircle(col, 2.6f * u, o(6f, 12f), style = st)
                    drawCircle(col, 2.6f * u, o(18f, 6f), style = st)
                    drawCircle(col, 2.6f * u, o(18f, 18f), style = st)
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(text, style = body(12, FontWeight.Medium, col))
    }
}

@Composable
private fun FlipIcon() {
    Canvas(Modifier.size(22.dp)) {
        val w = 2.dp.toPx()
        drawLine(C.dim, Offset(size.width * 0.3f, size.height * 0.1f), Offset(size.width * 0.3f, size.height * 0.9f), w, StrokeCap.Round)
        drawLine(C.dim, Offset(size.width * 0.3f, size.height * 0.1f), Offset(size.width * 0.1f, size.height * 0.32f), w, StrokeCap.Round)
        drawLine(C.dim, Offset(size.width * 0.7f, size.height * 0.9f), Offset(size.width * 0.7f, size.height * 0.1f), w, StrokeCap.Round)
        drawLine(C.dim, Offset(size.width * 0.7f, size.height * 0.9f), Offset(size.width * 0.9f, size.height * 0.68f), w, StrokeCap.Round)
    }
}

/** What the coach says for move [p] (or the engine's best move there when [best]). */
@Composable
private fun BubbleBody(
    o: Opened,
    positions: List<Position>,
    p: Int,
    best: Boolean,
    spent: List<Double?>,
) {
    val r = o.review
    val mr = if (p >= 0) r.moves[p] else null
    if (mr == null) {
        Text(
            r.opening?.let { "This game opened with the $it. Tap next to step through it." }
                ?: "Tap next to step through the game.",
            style = body(14, FontWeight.Medium, C.bubbleText),
        )
        return
    }
    val words =
        if (best) {
            Explain.Words("${mr.bestSan} is best", "This is what the engine would have played.")
        } else {
            Explain.move(r, p, mr.white == o.saved.meWhite, spent.getOrNull(p))
        }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LabelIcon(if (best) Label.Best else mr.label, 20.dp)
            Spacer(Modifier.width(6.dp))
            val shownSan = if (best) mr.bestSan.orEmpty() else mr.san
            Text(
                figurine(shownSan, mr.white) + words.headline.removePrefix(shownSan),
                style = body(16, FontWeight.Bold, C.bubbleText),
                modifier = Modifier.weight(1f),
            )
            val ev = if (best) r.evals[p] else r.evals[p + 1]
            val over = if (!best && p == r.moves.size - 1 && positions.last().isCheckmate()) r.game.result else null
            Box(
                Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFEEEEEE)).padding(horizontal = 6.dp, vertical = 2.dp),
            ) { Text(evalText(ev, over), style = body(12, FontWeight.Bold, C.bubbleText)) }
        }
        Spacer(Modifier.height(4.dp))
        Text(words.line, style = body(14, color = C.bubbleText))
    }
}

@Composable
private fun chipBg(on: Boolean): Color {
    val c by animateColorAsState(if (on) C.panel2 else C.bg.copy(alpha = 0f), tween(180), label = "chip")
    return c
}

/**
 * The coach on your own side line: judges your last move the same way as the game's moves,
 * once Stockfish has looked at the positions before and after it.
 */
@Composable
private fun SideBubble(
    o: Opened,
    line: List<Pair<Position, Move>>,
    start: Position,
    evals: Map<String, PositionEval>,
) {
    if (line.isEmpty()) return
    val before = if (line.size >= 2) line[line.size - 2].first else start
    val (after, m) = line.last()
    val eb = evals[before.fen()]
    val ea = evals[after.fen()]
    if (eb == null || ea == null) {
        Column {
            Text(figurine(before.san(m), before.white) + " — let me look at that…", style = body(16, FontWeight.Bold, C.bubbleText))
            Spacer(Modifier.height(4.dp))
            Text("Your own moves now. Back to game, or step through the game, to leave.", style = body(14, color = C.bubbleText))
        }
        return
    }
    val game =
        com.verisonder.sonderchess.core
            .Game(emptyMap(), before.fen(), listOf(m))
    val mini =
        com.verisonder.sonderchess.core.Classifier
            .review(game, listOf(eb, ea))
    val mr = mini.moves.first()
    val words = Explain.move(mini, 0, before.white == o.saved.meWhite)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LabelIcon(mr.label, 20.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                figurine(mr.san, mr.white) + words.headline.removePrefix(mr.san),
                style = body(16, FontWeight.Bold, C.bubbleText),
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFEEEEEE)).padding(horizontal = 6.dp, vertical = 2.dp),
            ) { Text(evalText(mini.evals[1], null), style = body(12, FontWeight.Bold, C.bubbleText)) }
        }
        Spacer(Modifier.height(4.dp))
        Text(words.line, style = body(14, color = C.bubbleText))
    }
}

/** Labels that always get a badge in the move list. */
private val MARKED = setOf(Label.Brilliant, Label.Great, Label.Tricky, Label.Miss, Label.Mistake, Label.Blunder, Label.Inaccuracy)

/** Bad moves the coach can explain (and whose punishing reply is drawn as a threat). */
private val BAD = setOf(Label.Inaccuracy, Label.Mistake, Label.Miss, Label.Blunder)

/** What the coach bubble is showing, so it animates when that changes. */
private data class BubbleKey(
    val ply: Int,
    val best: Boolean,
    val side: Int,
    /** -1 when not explaining, 100 while the engine is still looking, else the step. */
    val explain: Int,
)

/** The coach walking through what punishes a bad move, one step at a time. */
@Composable
private fun ExplainBubble(
    ref: Explain.Refutation?,
    step: Int,
    eval: EngineLine,
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BulbIcon(20.dp)
            Spacer(Modifier.width(6.dp))
            Text("Explaining", style = body(16, FontWeight.Bold, C.bubbleText), modifier = Modifier.weight(1f))
            Box(
                Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFEEEEEE)).padding(horizontal = 6.dp, vertical = 2.dp),
            ) { Text(evalText(eval, null), style = body(12, FontWeight.Bold, C.bubbleText)) }
        }
        Spacer(Modifier.height(4.dp))
        val text =
            when {
                ref == null -> "Let me show you what this allows…"
                step == 0 -> "${ref.summary} Here's how."
                step == ref.moves.size -> "${ref.steps[step - 1]} ${ref.summary}"
                else -> ref.steps[step - 1]
            }
        Text(text, style = body(14, color = C.bubbleText))
    }
}

/** A small filled bulb in the threat colour, for the Explaining headline. */
@Composable
private fun BulbIcon(size: androidx.compose.ui.unit.Dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24f
        val bulb =
            Path().apply {
                moveTo(9f * u, 16f * u)
                cubicTo(5.8f * u, 14f * u, 4.8f * u, 10.8f * u, 6.1f * u, 7.9f * u)
                cubicTo(7.4f * u, 4.9f * u, 10f * u, 3f * u, 12f * u, 3f * u)
                cubicTo(14f * u, 3f * u, 16.6f * u, 4.9f * u, 17.9f * u, 7.9f * u)
                cubicTo(19.2f * u, 10.8f * u, 18.2f * u, 14f * u, 15f * u, 16f * u)
                close()
            }
        drawPath(bulb, Color(0xFFF7C631))
        drawLine(Color(0xFF8A8783), Offset(9.5f * u, 18.6f * u), Offset(14.5f * u, 18.6f * u), 2f * u, StrokeCap.Round)
        drawLine(Color(0xFF8A8783), Offset(10.5f * u, 21.2f * u), Offset(13.5f * u, 21.2f * u), 2f * u, StrokeCap.Round)
    }
}

/**
 * One player beside the board: picture, name and rating, the pieces they have taken so far
 * (with the material lead), and their clock after their latest move up to [ply], with how
 * long that move took.
 */
@Composable
private fun ReviewPlayer(
    o: Opened,
    white: Boolean,
    pos: Position,
    start: Position,
    ply: Int,
    spent: List<Double?>,
) {
    val g = o.review.game
    val p = if (white) o.saved.white else o.saved.black
    // Their latest move up to here.
    val startWhite = start.white
    var mine = ply
    while (mine >= 0 && ((mine % 2 == 0) == startWhite) != white) mine--
    val clock =
        when {
            g.clocks.isEmpty() -> null
            mine >= 0 -> g.clocks.getOrNull(mine)
            else -> g.timeControl()?.first?.toDouble()
        }
    val took = if (AppModel.showTimeSpent && mine >= 0 && mine == ply) spent.getOrNull(mine) else null
    // Pieces of the other side that are gone from the board: the ones this player took.
    val taken = IntArray(7)
    for (t in Piece.PAWN..Piece.QUEEN) taken[t] = (count(start, !white, t) - count(pos, !white, t)).coerceAtLeast(0)
    val lead = pos.material(white) - pos.material(!white)
    val painters = piecePainters()
    Row(
        Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(p.name, white, 30.dp, p.avatar)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                p.name + (p.rating?.let { " ($it)" } ?: ""),
                style = body(13, FontWeight.Bold),
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (t in Piece.PAWN..Piece.QUEEN) {
                    if (taken[t] == 0) continue
                    // Same pieces overlap, like a small stack.
                    Box(Modifier.width((10 + 6 * taken[t]).dp).height(16.dp)) {
                        for (k in 0 until taken[t]) {
                            val painter = painters[(if (white) -t else t) + 6] ?: continue
                            androidx.compose.foundation.Image(
                                painter,
                                contentDescription = null,
                                modifier = Modifier.padding(start = (6 * k).dp).size(16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(2.dp))
                }
                if (lead > 0) Text("+$lead", style = body(11, FontWeight.Bold, C.dim))
            }
        }
        if (took != null) {
            Text(Clock.spent(took), style = body(12, FontWeight.Medium, C.faint))
            Spacer(Modifier.width(8.dp))
        }
        if (clock != null) {
            val moving = pos.white == white
            Box(
                Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (moving) Color(0xFFE6E6E6) else C.panel2)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) { Text(Clock.show(clock), style = body(15, FontWeight.Bold, if (moving) C.bubbleText else C.dim)) }
        }
    }
}

private fun count(
    p: Position,
    white: Boolean,
    type: Int,
): Int {
    var n = 0
    for (s in 0 until 64) if (p[s] == (if (white) type else -type)) n++
    return n
}
