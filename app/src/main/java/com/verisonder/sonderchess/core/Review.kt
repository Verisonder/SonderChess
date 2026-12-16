package com.verisonder.sonderchess.core

import kotlin.math.exp

/** Move labels, best to worst, with their badge colour (ARGB) and symbol. */
enum class Label(
    val title: String,
    val color: Long,
    val symbol: String,
) {
    Brilliant("Brilliant", 0xFF1BACA6, "!!"),
    Great("Great", 0xFF5C8BB0, "!"),

    /** A good move that leaves bait: something looks free to take, but taking it doesn't pay. */
    Tricky("Tricky", 0xFF9B6BD3, "!?"),
    Best("Best", 0xFF81B64C, "★"),
    Excellent("Excellent", 0xFF96BC4B, "✓✓"),
    Good("Good", 0xFF95B776, "✓"),
    Book("Book", 0xFFA88865, "B"),
    Inaccuracy("Inaccuracy", 0xFFF7C631, "?!"),
    Mistake("Mistake", 0xFFFFA459, "?"),
    Miss("Miss", 0xFFFF7769, "✕"),
    Blunder("Blunder", 0xFFFA412D, "??"),
    ;

    /** How it reads in a sentence: "is brilliant", "is a mistake". */
    val phrase: String get() =
        when (this) {
            Book -> "is a book move"
            Inaccuracy -> "is an inaccuracy"
            Mistake -> "is a mistake"
            Miss -> "is a miss"
            Blunder -> "is a blunder"
            Tricky -> "is tricky"
            else -> "is ${title.lowercase()}"
        }

    val good: Boolean get() = ordinal <= Book.ordinal
}

/**
 * One engine line: first move (UCI) and score from White's side. [pv] is the whole line when
 * the engine gave it (not saved with reviews: only used while looking at a position).
 */
data class EngineLine(
    val move: String,
    val cp: Int? = null,
    val mate: Int? = null,
    val pv: List<String> = emptyList(),
) {
    /** Centipawns, mates folded into ±10000 (sooner mates score higher). */
    val score: Int get() =
        when {
            mate != null && mate > 0 -> 10000 - mate * 10
            mate != null -> -10000 - mate * 10
            else -> cp ?: 0
        }
}

/** The engine's view of one position: best line first. Empty when the game is over. */
data class PositionEval(
    val lines: List<EngineLine>,
    val depth: Int = 0,
)

/**
 * The next move worth stopping on after [ply]: a brilliant, great or bad move, the reply
 * to one, or the first move out of the opening book. The last move if nothing else is left.
 */
fun nextKeyMove(
    moves: List<MoveReview>,
    ply: Int,
    /** When set, only that side's key moves count (and the replies to them are skipped). */
    onlyWhite: Boolean? = null,
): Int {
    fun key(l: Label) = l in setOf(Label.Brilliant, Label.Great, Label.Tricky, Label.Inaccuracy, Label.Mistake, Label.Miss, Label.Blunder)
    for (i in (ply + 1)..moves.lastIndex) {
        if (onlyWhite != null) {
            if (moves[i].white == onlyWhite && (i == 0 || key(moves[i].label))) return i
            continue
        }
        if (i == 0 || key(moves[i].label)) return i
        val prev = moves[i - 1].label
        if (key(prev)) return i
        if (prev == Label.Book && moves[i].label != Label.Book) return i
    }
    return moves.lastIndex
}

data class MoveReview(
    val ply: Int,
    val white: Boolean,
    val san: String,
    val uci: String,
    val label: Label,
    /** Engine's best move before this one was played. */
    val bestUci: String?,
    val bestSan: String?,
    /** Evaluation after the move, White's side. */
    val evalAfter: EngineLine,
    /** Expected-points loss, 0..1. */
    val loss: Double,
    val winBefore: Double,
    val winAfter: Double,
    /** Per-move accuracy 0..100. */
    val accuracy: Double,
    /** The mover left a piece en prise worth this much (sacrifices), else 0. */
    val sacrificed: Int,
    /** For book moves: the opening's name at this point. */
    val opening: String? = null,
)

data class Review(
    val game: Game,
    val moves: List<MoveReview>,
    /** White-side evaluation of every position (moves.size + 1). */
    val evals: List<EngineLine>,
    val accuracyWhite: Double,
    val accuracyBlack: Double,
    val opening: String?,
    val eco: String?,
) {
    fun count(
        white: Boolean,
        label: Label,
    ) = moves.count { it.white == white && it.label == label }

    /** A rough game rating from accuracy and the player's own rating (shown as an estimate). */
    fun rating(white: Boolean): Int = ratingFor(if (white) accuracyWhite else accuracyBlack, game.elo(white))

    /**
     * How one side did in each part of the game: average accuracy of its moves there, null
     * when it played none. Opening: book moves and the first ten moves. Endgame: few pieces
     * left. In between, Tactics are the sharp moments (captures, checks, a big difference
     * between the best move and the rest, or a big swing) and Strategy the quiet ones.
     */
    fun phases(white: Boolean): Map<Phase, Double?> {
        val ps = game.positions()
        val acc = HashMap<Phase, MutableList<Double>>()
        for (mr in moves) {
            if (mr.white != white) continue
            val p = ps[mr.ply]
            val m = game.moves[mr.ply]
            val phase =
                when {
                    mr.label == Label.Book || p.fullmove <= 10 -> Phase.Opening
                    p.pieceMaterial(true) + p.pieceMaterial(false) <= 26 -> Phase.Endgame
                    p.isCapture(m) ||
                        ps[mr.ply + 1].inCheck() ||
                        mr.label in setOf(Label.Brilliant, Label.Great, Label.Tricky, Label.Miss, Label.Blunder) ||
                        mr.loss >= 0.10 -> Phase.Tactics
                    else -> Phase.Strategy
                }
            acc.getOrPut(phase) { ArrayList() }.add(mr.accuracy)
        }
        return Phase.entries.associateWith { acc[it]?.average() }
    }

    /**
     * The moments worth going back to for one side, in game order: its finest move, the turning
     * point of the game, its biggest mistake and a chance it missed. Each at most once.
     */
    fun highlights(white: Boolean): List<Highlight> {
        val out = ArrayList<Highlight>()
        val mine = moves.filter { it.white == white }
        listOf(Label.Brilliant, Label.Great, Label.Tricky)
            .firstNotNullOfOrNull { l -> mine.firstOrNull { it.label == l } }
            ?.let { out.add(Highlight(it.ply, "Your best moment", it.label)) }
        // Where the game swung most, seen from this side.
        val swing =
            moves.maxByOrNull { m ->
                val before = if (m.white == white) m.winBefore else 1.0 - m.winBefore
                val after = if (m.white == white) m.winAfter else 1.0 - m.winAfter
                Math.abs(after - before)
            }
        if (swing != null && swing.loss >= 0.10) out.add(Highlight(swing.ply, "The turning point", swing.label))
        mine
            .filter { it.loss >= 0.10 }
            .maxByOrNull { it.loss }
            ?.let { out.add(Highlight(it.ply, "Your biggest slip", it.label)) }
        mine.firstOrNull { it.label == Label.Miss }?.let { out.add(Highlight(it.ply, "A chance you missed", it.label)) }
        return out.distinctBy { it.ply }.sortedBy { it.ply }
    }

    companion object {
        /**
         * Game Rating from accuracy and, when known, the player's rating: fitted on Chess.com's
         * Game Ratings for players from about 250 to 2700.
         */
        fun ratingFor(
            accuracy: Double,
            elo: Int? = null,
        ): Int {
            val r =
                if (elo == null) {
                    28.5 * accuracy - 1270.0
                } else {
                    34.6 * accuracy + 0.687 * elo.coerceIn(100, 3200) - 2120.0
                }
            return Math
                .round(r / 50.0)
                .toInt()
                .times(50)
                .coerceIn(100, 3200)
        }
    }
}

/** One moment worth going back to: the move ([ply]), what it was, and its label. */
data class Highlight(
    val ply: Int,
    val title: String,
    val label: Label,
)

/** The parts of a game the summary rates separately. */
enum class Phase(
    val title: String,
) {
    Opening("Opening"),
    Tactics("Tactics"),
    Strategy("Strategy"),
    Endgame("Endgame"),
}

/** Opening book: board key → (ECO, name). */
class OpeningBook(
    private val map: Map<String, Pair<String, String>>,
) {
    fun lookup(p: Position): Pair<String, String>? = map[p.bookKey()]

    companion object {
        fun parse(tsv: String): OpeningBook {
            val m = HashMap<String, Pair<String, String>>(9000)
            for (line in tsv.lineSequence()) {
                val parts = line.split('\t')
                if (parts.size >= 3) m[parts[0]] = parts[1] to parts[2]
            }
            return OpeningBook(m)
        }

        val EMPTY = OpeningBook(emptyMap())
    }
}

/**
 * Turns engine evaluations into labels and accuracy. The curve, thresholds and the Great and
 * Miss rules were tuned move by move on 16 real games against Chess.com's own review (about
 * 1,100 moves), so the numbers land close to what players expect.
 */
object Classifier {
    /** Logistic slope: centipawns → expected points. */
    const val K = 0.0035

    /** Per-move accuracy steepness (per percentage point of expected points lost). */
    const val A = 0.16

    fun win(cp: Int): Double = 1.0 / (1.0 + exp(-K * cp.coerceIn(-2000, 2000)))

    /**
     * Expected points for a player of rating [elo]: stronger players turn an edge into a win
     * more often, so the same evaluation is worth more to them.
     */
    fun win(
        cp: Int,
        elo: Int?,
    ): Double = 1.0 / (1.0 + exp(-K * (1 + 0.25 * (eloOf(elo) - 600) / 1000.0) * cp.coerceIn(-2000, 2000)))

    private fun eloOf(elo: Int?) = (elo ?: 600).coerceIn(100, 3000)

    /** Accuracy of one move; stronger players are held to a gentler curve, as on Chess.com. */
    fun moveAccuracy(
        loss: Double,
        elo: Int? = null,
    ): Double {
        val a = A * (1 - 0.2 * (eloOf(elo) - 600) / 1000.0)
        return (103.1668 * exp(-a * loss * 100.0) - 3.1669).coerceIn(0.0, 100.0)
    }

    /** White-side score of a position, including finished ones. */
    private fun scoreOf(
        p: Position,
        e: PositionEval,
    ): EngineLine =
        when {
            e.lines.isNotEmpty() -> e.lines[0]
            // The side to move is mated.
            p.isCheckmate() -> EngineLine("", cp = if (p.white) -10000 else 10000)
            else -> EngineLine("", cp = 0)
        }

    fun review(
        game: Game,
        evals: List<PositionEval>,
        book: OpeningBook = OpeningBook.EMPTY,
    ): Review {
        val ps = game.positions()
        require(evals.size == ps.size) { "Need one evaluation per position" }
        val scores = ps.indices.map { scoreOf(ps[it], evals[it]) }
        val out = ArrayList<MoveReview>(game.moves.size)
        var inBook = true
        var opening: Pair<String, String>? = null
        for (i in game.moves.indices) {
            val before = ps[i]
            val after = ps[i + 1]
            val m = game.moves[i]
            val me = before.white
            val sg = if (me) 1 else -1
            val elo = game.elo(me)
            val wb = win(sg * scores[i].score, elo)
            val wa = win(sg * scores[i + 1].score, elo)
            val loss = (wb - wa).coerceAtLeast(0.0)
            // Accuracy is measured on the plain curve, then scaled for the player's rating.
            val plainLoss = (win(sg * scores[i].score) - win(sg * scores[i + 1].score)).coerceAtLeast(0.0)
            val lines = evals[i].lines
            val bestUci = lines.firstOrNull()?.move
            val bestMove = bestUci?.let { runCatching { Move.fromUci(it) }.getOrNull() }
            val bestSan = bestMove?.let { bm -> if (before.legalMoves().contains(bm)) before.san(bm) else null }
            val second = lines.getOrNull(1)?.let { win(sg * it.score, elo) }

            val bookHit = if (inBook) book.lookup(after) else null
            if (bookHit != null) opening = bookHit else inBook = false

            // Sacrifice: after the move a piece can be won, more than what the move took, and
            // the danger is new (made by this move, or by the opponent's last move and ignored).
            val took = if (before.isCapture(m)) Piece.value(Math.abs(before[m.to]).let { if (it == 0) Piece.PAWN else it }) else 0
            val hangAfter = if (after.isCheckmate()) 0 else after.hanging(me)
            val hangBefore = before.passTurn().hanging(me)
            val hangPrev = if (i >= 1) ps[i - 1].hanging(me) else 0
            val sac = hangAfter > took && hangAfter >= 2 && (hangAfter > hangBefore || hangAfter > hangPrev)

            var label =
                when {
                    bookHit != null -> Label.Book
                    m.uci == bestUci || after.isCheckmate() -> Label.Best
                    loss <= 0.03 -> Label.Excellent
                    loss <= 0.05 -> Label.Good
                    loss <= 0.10 -> Label.Inaccuracy
                    loss <= 0.15 + 0.04 * (eloOf(elo) - 600) / 1000.0 -> Label.Mistake
                    else -> Label.Blunder
                }
            if (label != Label.Book) {
                if (loss <= 0.08 && sac && wa >= 0.5 && wb < 0.95) {
                    label = Label.Brilliant
                } else if ((label == Label.Good || label == Label.Inaccuracy) &&
                    trickyMove(before, after, m, sac, bestMove, game.moves.getOrNull(i - 1))
                ) {
                    // Not the best, but it sets a real trap: a sacrifice, a fork or a mate threat
                    // the best move doesn't make.
                    label = Label.Tricky
                } else if (label == Label.Best &&
                    i >= 1 &&
                    out.last().loss >= 0.10 &&
                    second != null &&
                    wb - second >= 0.03
                ) {
                    // The opponent just slipped and this is the move that punishes it (the
                    // others don't, or not as well).
                    label = Label.Great
                } else if (loss >= 0.09 && i >= 1 && out.last().loss >= 0.10 && wb >= 0.5) {
                    // The opponent just slipped, you had the upper hand, and this move let it go.
                    label = Label.Miss
                }
            }
            out.add(
                MoveReview(
                    ply = i,
                    white = me,
                    san = before.san(m),
                    uci = m.uci,
                    label = label,
                    bestUci = bestUci,
                    bestSan = bestSan,
                    evalAfter = scores[i + 1],
                    loss = loss,
                    winBefore = wb,
                    winAfter = wa,
                    accuracy = moveAccuracy(plainLoss, elo),
                    sacrificed = if (label == Label.Brilliant) hangAfter else 0,
                    opening = bookHit?.second,
                ),
            )
        }

        fun acc(white: Boolean): Double {
            val list = out.filter { it.white == white }.map { it.accuracy }
            return if (list.isEmpty()) 100.0 else list.average()
        }
        return Review(game, out, scores, acc(true), acc(false), opening?.second, opening?.first)
    }
}

/** Kinds of trap a move sets: 1 a piece offered, 2 a fork, 4 a mate threat. */
internal fun trapKinds(
    before: Position,
    after: Position,
    m: Move,
    sac: Boolean,
): Int {
    val me = before.white
    var k = if (sac) 1 else 0
    val mover = Math.abs(after[m.to])
    if (mover != 0 && mover != Piece.KING) {
        val mv = Piece.value(mover)
        var hits = 0
        for (t in 0 until 64) {
            val p = after[t]
            if (p == 0 || (p > 0) == me) continue
            val a = Math.abs(p)
            if (a == Piece.PAWN || !after.attackers(t, me).contains(m.to)) continue
            if (a == Piece.KING || Piece.value(a) > mv || after.attackers(t, !me).isEmpty()) hits++
        }
        if (hits >= 2 && !after.attacked(m.to, !me)) k = k or 2
    }
    if (!after.inCheck() && !after.isCheckmate()) {
        val t = after.passTurn()
        if (t.legalMoves().any { t.play(it).isCheckmate() } && before.legalMoves().none { before.play(it).isCheckmate() }) k = k or 4
    }
    return k
}

/**
 * A Good move or Inaccuracy that sets a trap the best move doesn't: a sacrifice, a fork or a
 * mate threat. Retreats and recaptures don't count.
 */
internal fun trickyMove(
    before: Position,
    after: Position,
    m: Move,
    sac: Boolean,
    best: Move?,
    last: Move?,
): Boolean {
    val me = before.white
    val type = Math.abs(before[m.from])
    if (type == Piece.KING || after.isCheckmate()) return false
    val capture = before.isCapture(m)
    if (capture && last != null && last.to == m.to) return false
    if (!capture && type != Piece.PAWN && (if (me) rankOf(m.to) < rankOf(m.from) else rankOf(m.to) > rankOf(m.from))) return false
    val kinds = trapKinds(before, after, m, sac)
    if (kinds == 0) return false
    if (best == null || !before.legalMoves().contains(best)) return true
    val ba = before.play(best)
    val bestSac = !ba.isCheckmate() && ba.hanging(me) >= 2 && ba.hanging(me) > before.passTurn().hanging(me)
    return trapKinds(before, ba, best, bestSac) and kinds == 0
}
