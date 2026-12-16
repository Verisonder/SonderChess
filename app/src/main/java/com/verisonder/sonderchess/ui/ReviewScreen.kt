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
import com.verisonder.sonderchess.core.Classifier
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
    var ply by rememberSaveable(o.saved.id, startPly) { mutableStateOf(startPly) }
    var showBest by remember { mutableStateOf(false) }
    val arrows = AppModel.showArrows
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

    // Retry: back to before a bad move, to find the better one yourself.
    var retryFor by remember { mutableStateOf(-2) }
    var retryState by remember { mutableStateOf(RetryState.Waiting) }
    var retryTries by remember { mutableStateOf(0) }
    var retryMove by remember { mutableStateOf<Move?>(null) }

    fun stopRetry() {
        retryFor = -2
        retryState = RetryState.Waiting
        retryTries = 0
        retryMove = null
    }

    fun go(p: Int) {
        val n = p.coerceIn(-1, last)
        showBest = false
        explore = emptyList()
        stopExplain()
        stopRetry()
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
    val retrying = retryFor >= 0 && retryFor == ply && !exploring
    val canRetry = !exploring && mr != null && mr.label in BAD && mr.bestUci != null
    // While retrying: the position before the bad move, or after your try / the answer.
    val retryShown: Move? =
        when {
            !retrying -> null
            retryState == RetryState.Shown -> bestMove
            else -> retryMove
        }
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
            retrying -> retryShown?.let { positions[ply].play(it) } ?: positions[ply]
            explainPos != null -> explainPos
            else -> gamePos
        }
    val shownMove: Move? =
        when {
            exploring -> explore.last().second
            retrying -> retryShown ?: if (ply > 0) r.game.moves[ply - 1] else null
            ref != null && explainStep > 0 -> ref.moves[explainStep - 1]
            else -> boardMove
        }
    val retryLabel: Label? =
        when {
            !retrying || retryShown == null -> null
            retryState == RetryState.Wrong -> Label.Mistake
            else -> Label.Best
        }
    val shownLabel: Label? =
        when {
            !AppModel.boardLabels -> null
            retrying -> retryLabel
            exploring || (ref != null && explainStep > 0) -> null
            else -> boardLabel
        }
    val evalNow: EngineLine =
        if (exploring) {
            liveEval?.lines?.firstOrNull() ?: r.evals[ply + 1]
        } else {
            r.evals[ply + 1]
        }
    // The arrow shows the best move for whoever is to move in the position on the board (after
    // your move, your opponent's best reply). "Best" still shows what you could have played.
    val boardArrows =
        if (retrying) {
            emptyList()
        } else if (ref != null) {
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
                            e.analyse(fen, 24, lines = 3) { pe ->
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

    // A wrong try stays on the board for a moment, then goes back so you can try again.
    LaunchedEffect(retryState, retryMove, retryTries) {
        if (retryState != RetryState.Wrong || retryMove == null) return@LaunchedEffect
        kotlinx.coroutines.delay(900)
        retryMove = null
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
                Box(
                    Modifier.size(48.dp).clickable {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, r.game.toPgn())
                        context.startActivity(Intent.createChooser(send, "Share PGN"))
                    },
                    contentAlignment = Alignment.Center,
                ) { ToolGlyph("Share", C.dim, 22.dp) }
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
                    val retryKey = if (retrying) retryState.ordinal * 100 + retryTries else -1
                    AnimatedContent(
                        targetState = BubbleKey(ply, showingBest, explore.size, explainKey, retryKey),
                        transitionSpec = {
                            (fadeIn(tween(180, delayMillis = 60)) + scaleIn(tween(220, delayMillis = 60), initialScale = 0.94f))
                                .togetherWith(fadeOut(tween(90)))
                                .using(SizeTransform(clip = false))
                        },
                        label = "coach",
                    ) { k ->
                        when {
                            k.side > 0 -> SideBubble(o, explore.take(k.side), gamePos, sideEvals)
                            k.retry >= 0 -> RetryBubble(o, k.ply, retryState, retryMove, retryTries)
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
                        if (retrying) {
                            if (retryState == RetryState.Waiting || retryState == RetryState.Wrong) {
                                retryMove = m
                                retryTries++
                                retryState = if (goodEnough(o, ply, m)) RetryState.Right else RetryState.Wrong
                                if (retryState == RetryState.Right) Sounds.play(SoundEvent.Brilliant)
                            }
                            return@InteractiveBoard
                        }
                        if (explaining) stopExplain()
                        explore = explore + (shownPos.play(m) to m)
                    }
                }
            }
            ReviewPlayer(o, !topWhite, shownPos, positions[0], ply, spent)
            // Below the board: your own analysis lines while you try moves, then the game's moves
            // in two columns. Swipe sideways anywhere here to step through.
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(if (backgroundIsDark) Color.Transparent else C.bg.copy(alpha = 0.88f))
                    .pointerInput(ply, exploring, explaining) {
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
            ) {
                if (exploring) {
                    EngineLines(shownPos, liveEval) { m ->
                        Sounds.play(Sounds.eventFor(shownPos, m))
                        explore = explore + (shownPos.play(m) to m)
                    }
                }
                MoveList(o, ply, spent, Modifier.weight(1f), onPick = { go(it) })
            }
            // Bottom bar: Explain, Best and Retry on the left, the big green button, then back and forward.
            Row(
                Modifier.fillMaxWidth().background(C.bar).padding(horizontal = 6.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarIcon("Explain", on = explaining, enabled = canExplain || explaining) {
                    if (explaining) {
                        stopExplain()
                    } else {
                        stopRetry()
                        explainStep = 0
                        refutation = null
                        explainFor = ply
                    }
                }
                BarIcon(
                    "Best",
                    on = showingBest,
                    enabled =
                        !exploring &&
                            !explaining &&
                            !retrying &&
                            mr != null &&
                            bestMove != null &&
                            mr.label != Label.Best &&
                            mr.label != Label.Book,
                ) {
                    showBest = !showBest
                }
                BarIcon("Retry", on = retrying, enabled = canRetry || retrying) {
                    if (retrying) {
                        stopRetry()
                    } else {
                        stopExplain()
                        showBest = false
                        retryTries = 0
                        retryState = RetryState.Waiting
                        retryFor = ply
                    }
                }
                Spacer(Modifier.width(6.dp))
                Box(Modifier.weight(1f)) {
                    val rf = ref
                    val label =
                        when {
                            exploring -> "Back to game"
                            retrying && (retryState == RetryState.Right || retryState == RetryState.Shown) -> "Continue"
                            retrying -> "Show me"
                            explaining && rf != null && explainStep < rf.moves.size -> "Next step"
                            explaining -> "Got it"
                            ply >= last -> "Done"
                            else -> ""
                        }
                    val arrowIcon: @Composable () -> Unit = { NextArrow() }
                    GreenButton(
                        label,
                        height = 52.dp,
                        icon = if (label.isEmpty()) arrowIcon else null,
                    ) {
                        if (retrying) {
                            if (retryState == RetryState.Right || retryState == RetryState.Shown) {
                                stopRetry()
                            } else {
                                retryState = RetryState.Shown
                            }
                        } else if (explaining) {
                            if (rf != null && explainStep < rf.moves.size) explainStep++ else stopExplain()
                        } else if (exploring) {
                            explore = emptyList()
                        } else if (ply >= last) {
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
                Spacer(Modifier.width(2.dp))
                Box(
                    Modifier.size(44.dp).clickable {
                        if (explore.isNotEmpty()) explore = explore.dropLast(1) else go(ply - 1)
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    ChevronIcon(left = true)
                }
                Box(Modifier.size(44.dp).clickable { go(ply + 1) }, contentAlignment = Alignment.Center) {
                    ChevronIcon(left = false)
                }
            }
        }
    }
}

/** A bottom-bar button: just its icon, dimmed when it can't be used, white while it's on. */
@Composable
private fun BarIcon(
    kind: String,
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
    Box(
        Modifier
            .size(46.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (on) C.panel2 else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { ToolGlyph(kind, col, 26.dp) }
}

/** The review's tool icons, all in one outline style: Explain, Best, Retry, Share. */
@Composable
private fun ToolGlyph(
    kind: String,
    col: Color,
    size: androidx.compose.ui.unit.Dp,
) {
    Canvas(Modifier.size(size)) {
        val st = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val u = this.size.width / 24f

        fun o(
            x: Float,
            y: Float,
        ) = Offset(x * u, y * u)
        val p = Path()
        when (kind) {
            "Best" -> {
                // A five-pointed star.
                for (k in 0 until 10) {
                    val r = if (k % 2 == 0) 9.5f else 4.2f
                    val a = Math.toRadians(-90.0 + k * 36.0)
                    val x = 12f + r * kotlin.math.cos(a).toFloat()
                    val y = 12.6f + r * kotlin.math.sin(a).toFloat()
                    if (k == 0) p.moveTo(x * u, y * u) else p.lineTo(x * u, y * u)
                }
                p.close()
                drawPath(p, col, style = st)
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
            "Retry" -> {
                // A circle going back round, arrowhead at the top pointing left.
                drawArc(
                    col,
                    -60f,
                    300f,
                    false,
                    o(4.5f, 4.5f),
                    androidx.compose.ui.geometry
                        .Size(15f * u, 15f * u),
                    style = st,
                )
                p.moveTo(8.2f * u, 2.2f * u)
                p.lineTo(12.6f * u, 4.5f * u)
                p.lineTo(9.4f * u, 8.2f * u)
                drawPath(p, col, style = st)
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
}

/** The green button's arrow. */
@Composable
private fun NextArrow() {
    Canvas(Modifier.size(26.dp)) {
        val w = 3.2.dp.toPx()
        val c = Color.White
        drawLine(c, Offset(size.width * 0.14f, size.height / 2), Offset(size.width * 0.84f, size.height / 2), w, StrokeCap.Round)
        drawLine(c, Offset(size.width * 0.84f, size.height / 2), Offset(size.width * 0.56f, size.height * 0.2f), w, StrokeCap.Round)
        drawLine(c, Offset(size.width * 0.84f, size.height / 2), Offset(size.width * 0.56f, size.height * 0.8f), w, StrokeCap.Round)
    }
}

@Composable
private fun ChevronIcon(left: Boolean) {
    Canvas(Modifier.size(16.dp)) {
        val w = 2.6.dp.toPx()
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
        drawPath(p, C.dim, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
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
            Explain.Words("Best", "${figurine(mr.bestSan.orEmpty(), mr.white)} was the best move here.")
        } else {
            Explain.move(r, p, mr.white == o.saved.meWhite, spent.getOrNull(p))
        }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LabelIcon(if (best) Label.Best else mr.label, 20.dp)
            Spacer(Modifier.width(6.dp))
            // Like a review card: the verdict up top, the move itself is on the board.
            Text(
                if (best) "Best" else mr.label.title,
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
                mr.label.title,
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
    /** -1 when not retrying, else the retry's state and number of tries. */
    val retry: Int = -1,
)

/** Where a retry stands. */
private enum class RetryState { Waiting, Wrong, Right, Shown }

/**
 * Is [m] as good as the engine's choice before move [ply]: the best move itself, or its second
 * line when that is nearly as good (within 3 % of expected points).
 */
private fun goodEnough(
    o: Opened,
    ply: Int,
    m: Move,
): Boolean {
    val lines =
        o.saved.evals
            .getOrNull(ply)
            ?.lines
            .orEmpty()
    val best = lines.firstOrNull() ?: return false
    if (m.uci == best.move) return true
    val second = lines.getOrNull(1) ?: return false
    if (m.uci != second.move) return false
    val sg =
        if (o.review.game
                .positions()[ply]
                .white
        ) {
            1
        } else {
            -1
        }
    return Classifier.win(sg * best.score) - Classifier.win(sg * second.score) <= 0.03
}

/** The coach during a retry. */
@Composable
private fun RetryBubble(
    o: Opened,
    ply: Int,
    state: RetryState,
    tried: Move?,
    tries: Int,
) {
    val mr = o.review.moves[ply]
    val before = o.review.game.positions()[ply]
    val best = mr.bestSan.orEmpty()
    val (label, title, line) =
        when (state) {
            RetryState.Waiting -> Triple(null, "Retry", "There was a better move than ${figurine(mr.san, mr.white)}. Can you find it?")
            RetryState.Wrong ->
                Triple(
                    Label.Mistake,
                    "Not quite",
                    (tried?.let { figurine(before.san(it), before.white) + " isn't it. " } ?: "") +
                        if (tries >= 3) "Tap Show me to see it." else "Try again.",
                )
            RetryState.Right ->
                Triple(
                    Label.Best,
                    "That's it!",
                    (tried?.let { figurine(before.san(it), before.white) } ?: figurine(best, mr.white)) + " keeps you on track.",
                )
            RetryState.Shown -> Triple(Label.Best, "Best", "${figurine(best, mr.white)} was the move here.")
        }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (label != null) LabelIcon(label, 20.dp) else ToolGlyph("Retry", C.bubbleText, 20.dp)
            Spacer(Modifier.width(6.dp))
            Text(title, style = body(16, FontWeight.Bold, C.bubbleText))
        }
        Spacer(Modifier.height(4.dp))
        Text(line, style = body(14, color = C.bubbleText))
    }
}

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

/**
 * The game's moves in two columns, like a scoresheet: badges on the moves that matter, the
 * one on the board highlighted, and (when the game had clocks) a bar for how long each took.
 */
@Composable
private fun MoveList(
    o: Opened,
    ply: Int,
    spent: List<Double?>,
    modifier: Modifier,
    onPick: (Int) -> Unit,
) {
    val r = o.review
    // Each row: move number and the plies of White's and Black's move (-1 when there is none).
    val rows =
        remember(o) {
            val out = ArrayList<Triple<Int, Int, Int>>()
            val first = r.game.positions()[0]
            var i = 0
            var num = first.fullmove
            if (!first.white && r.moves.isNotEmpty()) {
                out.add(Triple(num, -1, 0))
                i = 1
                num++
            }
            while (i < r.moves.size) {
                out.add(Triple(num, i, if (i + 1 < r.moves.size) i + 1 else -1))
                i += 2
                num++
            }
            out
        }
    val showTime = AppModel.showTimeSpent && spent.any { it != null }
    val longest = remember(spent) { spent.filterNotNull().maxOrNull()?.coerceAtLeast(1.0) ?: 1.0 }
    val state = rememberLazyListState()
    LaunchedEffect(ply) {
        val row = rows.indexOfFirst { it.second == ply || it.third == ply }
        if (row >= 0) state.animateScrollToItem(maxOf(0, row - 2))
    }
    androidx.compose.foundation.lazy.LazyColumn(state = state, modifier = modifier.fillMaxWidth()) {
        items(rows.size) { k ->
            val (num, w, b) = rows[k]
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .background(if (k % 2 == 1) Color(0x14FFFFFF) else Color.Transparent)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$num.", style = body(14, color = C.faint), modifier = Modifier.width(36.dp))
                MoveCell(r, w, w == ply, Modifier.weight(1f), onPick)
                MoveCell(r, b, b == ply, Modifier.weight(1f), onPick)
                if (showTime) {
                    Column(Modifier.width(78.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        TimeBar(spent.getOrNull(w), longest, white = true)
                        TimeBar(if (b >= 0) spent.getOrNull(b) else null, longest, white = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveCell(
    r: com.verisonder.sonderchess.core.Review,
    i: Int,
    on: Boolean,
    modifier: Modifier,
    onPick: (Int) -> Unit,
) {
    Box(modifier) {
        if (i < 0) return@Box
        val m = r.moves[i]
        val punished = i > 0 && r.moves[i - 1].label in BAD
        val marked = m.label in MARKED || (m.label == Label.Best && punished) || m.label == Label.Book
        Row(
            Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(chipBg(on))
                .clickable { onPick(i) }
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (marked) {
                LabelIcon(m.label, 16.dp)
                Spacer(Modifier.width(4.dp))
            }
            Text(
                figurine(m.san, m.white),
                style =
                    body(
                        15,
                        FontWeight.Bold,
                        if (on) {
                            C.text
                        } else if (marked && m.label != Label.Book) {
                            m.label.colour()
                        } else {
                            C.dim
                        },
                    ),
            )
        }
    }
}

/** How long one move took: a bar against the game's longest think, and the time. */
@Composable
private fun TimeBar(
    secs: Double?,
    longest: Double,
    white: Boolean,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(36.dp).height(8.dp), contentAlignment = Alignment.CenterStart) {
            if (secs != null) {
                val f = (secs / longest).toFloat().coerceIn(0.04f, 1f)
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(f)
                        .clip(RoundedCornerShape(2.dp))
                        .background(if (white) Color(0xFFDDDDDD) else Color(0xFF8A8783)),
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        Text(secs?.let { Clock.spent(it) } ?: "", style = body(10, color = C.faint), maxLines = 1)
    }
}

/**
 * The engine's top lines for the position on the board while you try your own moves: the
 * score and the first moves of each. Tap one to play its first move.
 */
@Composable
private fun EngineLines(
    pos: Position,
    eval: PositionEval?,
    onPlay: (Move) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
        val lines = eval?.lines.orEmpty()
        if (lines.isEmpty()) {
            Text("Thinking…", style = body(13, color = C.faint), modifier = Modifier.padding(vertical = 6.dp))
            return@Column
        }
        for (l in lines.take(3)) {
            var p = pos
            val sans = ArrayList<String>()
            for (u in l.pv.ifEmpty { listOf(l.move) }.take(6)) {
                val m = runCatching { Move.fromUci(u) }.getOrNull() ?: break
                if (!p.legalMoves().contains(m)) break
                sans.add(figurine(p.san(m), p.white))
                p = p.play(m)
            }
            val first = runCatching { Move.fromUci(l.move) }.getOrNull()?.takeIf { pos.legalMoves().contains(it) }
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(32.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = first != null) { first?.let(onPlay) }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val whiteAhead = l.score >= 0
                Box(
                    Modifier
                        .width(54.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(if (whiteAhead) Color(0xFFEEEEEE) else Color(0xFF3A3835))
                        .padding(vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(evalText(l, null), style = body(12, FontWeight.Bold, if (whiteAhead) C.bubbleText else C.text)) }
                Spacer(Modifier.width(8.dp))
                Text(
                    sans.joinToString(" "),
                    style = body(13, FontWeight.Medium, C.dim),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
    }
}
