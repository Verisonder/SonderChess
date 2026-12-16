package com.verisonder.sonderchess.core

/**
 * The coach's words for a move: a headline ("Nf3 is excellent") and one short line about
 * what the move did. [mine] is true when the move was played by the person reviewing.
 */
object Explain {
    data class Words(
        val headline: String,
        val line: String,
    )

    fun move(
        review: Review,
        index: Int,
        mine: Boolean,
        /** Seconds the move took, when the game had clocks. */
        spent: Double? = null,
    ): Words {
        val mr = review.moves[index]
        val ps = review.game.positions()
        val before = ps[index]
        val after = ps[index + 1]
        val m = review.game.moves[index]
        val headline = "${mr.san} ${mr.label.phrase}"
        val you = if (mine) "You" else "Your opponent"
        val your = if (mine) "your" else "their"
        val piece = Piece.name(Math.abs(before[m.from]))
        val captured =
            when {
                before[m.to] != 0 -> Piece.name(Math.abs(before[m.to]))
                before.isCapture(m) -> "pawn"
                else -> null
            }
        val line =
            when (mr.label) {
                Label.Book -> mr.opening?.let { "A known opening move: the $it." } ?: "A well-known opening move."
                Label.Brilliant ->
                    if (captured != null) {
                        "$you gave up material on purpose, and it works. A real sacrifice."
                    } else {
                        "$you left a piece hanging on purpose. The engine agrees: it holds."
                    }
                Label.Great -> "The only move that keeps the edge. Everything else is worse."
                Label.Tricky ->
                    "Not the best move, but a sneaky one: it sets a trap (a piece to grab, a fork or a mate threat) that is easy to miss."
                Label.Best, Label.Excellent, Label.Good -> goodLine(mr, before, after, m, you, your, piece, captured)
                Label.Inaccuracy, Label.Mistake, Label.Blunder -> badLine(mr, after, you, your)
                Label.Miss -> "${mr.bestSan ?: "Another move"} would have punished the last move. That chance is gone now."
            }
        return Words(headline, line + timeNote(mr, spent, you))
    }

    private fun goodLine(
        mr: MoveReview,
        before: Position,
        after: Position,
        m: Move,
        you: String,
        your: String,
        piece: String,
        captured: String?,
    ): String {
        val close = if (mr.label == Label.Best) "" else " Close to the best move."
        return when {
            after.isCheckmate() -> "Checkmate. Game over."
            before.isCastle(m) -> "Castling: the king is safer and a rook joins the game.$close"
            m.promo != Piece.NONE -> "The pawn makes it to the end and becomes a ${Piece.name(m.promo)}.$close"
            captured != null && after.inCheck() -> "$you ${verb(you, "take")} the $captured, with check.$close"
            captured != null -> "$you ${verb(you, "take")} the $captured.$close"
            after.inCheck() -> "Check! The king has to deal with it.$close"
            isDevelopment(before, m) -> "Developing the $piece toward the center.$close"
            Math.abs(before[m.from]) == Piece.PAWN && fileOf(m.to) in 2..5 && before.fullmove <= 12 ->
                "A pawn grabs space in the center.$close"
            mr.label == Label.Best -> "The engine's top choice here."
            else -> "A solid move that keeps $your position healthy."
        }
    }

    private fun badLine(
        mr: MoveReview,
        after: Position,
        you: String,
        your: String,
    ): String {
        val better = mr.bestSan?.let { "$it was better." } ?: "There was a better move."
        val hang = if (after.isCheckmate()) 0 else after.hanging(mr.white)
        return when {
            mr.evalAfter.score.let { (if (mr.white) -it else it) >= 9000 } -> "This walks into a forced mate. $better"
            hang >= 3 -> "It leaves $your ${hangingName(after, mr.white)} open to capture. $better"
            mr.label == Label.Inaccuracy -> "Not terrible, but it lets the advantage slip a little. $better"
            else -> "This hands the other side a big edge. $better"
        }
    }

    /**
     * A word about the clock: a bad move played fast deserved a longer look; a great or
     * brilliant one found with time to think gets the credit. Empty when there's nothing to say.
     */
    private fun timeNote(
        mr: MoveReview,
        spent: Double?,
        you: String,
    ): String {
        if (spent == null) return ""
        val took = Clock.spent(spent)
        return when {
            mr.label in setOf(Label.Mistake, Label.Miss, Label.Blunder) && spent < 5.0 ->
                " Played in $took: this one needed a longer think."
            mr.label in setOf(Label.Brilliant, Label.Great) && spent >= 20.0 -> " $you took $took and found it."
            else -> ""
        }
    }

    /** "You take" / "Your opponent takes". */
    private fun verb(
        subject: String,
        base: String,
    ) = if (subject == "You") base else base + "s"

    private fun hangingName(
        p: Position,
        owner: Boolean,
    ): String {
        var best = 0
        var name = "piece"
        for (s in 0 until 64) {
            val v = p[s]
            if (v == 0 || (v > 0) != owner) continue
            val t = Math.abs(v)
            if (t == Piece.PAWN || t == Piece.KING) continue
            val g = p.see(s)
            if (g > best) {
                best = g
                name = "${Piece.name(t)} on ${sqName(s)}"
            }
        }
        return name
    }

    private fun isDevelopment(
        before: Position,
        m: Move,
    ): Boolean {
        val t = Math.abs(before[m.from])
        if (t != Piece.KNIGHT && t != Piece.BISHOP) return false
        val home = if (before.white) 0 else 7
        return rankOf(m.from) == home && before.fullmove <= 15
    }

    /** What punishes a bad move, step by step: [summary] first, then one sentence per move of [moves]. */
    data class Refutation(
        val moves: List<Move>,
        val summary: String,
        val steps: List<String>,
    )

    /**
     * Turns the engine's line after a bad move into plain words. [start] is the position right
     * after the bad move; [uci] the engine's line from there. Keeps the part that matters: up
     * to the last capture, check or mate within the first eight moves (at least two).
     */
    fun refutation(
        start: Position,
        uci: List<String>,
    ): Refutation? {
        val all = ArrayList<Move>()
        val ps = arrayListOf(start)
        for (u in uci.take(8)) {
            val m = runCatching { Move.fromUci(u) }.getOrNull() ?: break
            val p = ps.last()
            if (!p.legalMoves().contains(m)) break
            all.add(m)
            ps.add(p.play(m))
            if (ps.last().isCheckmate()) break
        }
        if (all.isEmpty()) return null
        // Where the action ends: the last capture, check or promotion.
        var keep = 0
        for (i in all.indices) {
            val p = ps[i]
            val m = all[i]
            if (p.isCapture(m) || ps[i + 1].inCheck() || m.promo != Piece.NONE) keep = i + 1
        }
        val n = keep.coerceAtLeast(minOf(2, all.size))
        val moves = all.take(n)
        val gainer = start.white
        val end = ps[n]
        val side = { w: Boolean -> if (w) "White" else "Black" }
        val steps =
            moves.indices.map { i ->
                val p = ps[i]
                val m = moves[i]
                stepLine(p, m, ps[i + 1], side(p.white))
            }
        val net = (end.material(gainer) - end.material(!gainer)) - (start.material(gainer) - start.material(!gainer))
        // The biggest piece the winning side takes and doesn't give back.
        val took = IntArray(7)
        for (i in moves.indices) {
            val p = ps[i]
            val m = moves[i]
            if (!p.isCapture(m)) continue
            val t = if (p[m.to] == 0) Piece.PAWN else Math.abs(p[m.to])
            if (p.white == gainer) took[t]++ else took[t]--
        }
        val g = side(gainer)
        val summary =
            when {
                end.isCheckmate() -> "$g forces checkmate."
                took[Piece.QUEEN] > 0 && net >= 5 -> "$g wins the queen."
                took[Piece.ROOK] > 0 && net >= 4 -> "$g wins a rook."
                net >= 3 -> "$g wins a piece."
                net == 2 -> "$g wins two pawns."
                net == 1 -> "$g wins a pawn."
                else -> "$g gets a much better position."
            }
        return Refutation(moves, summary, steps)
    }

    private fun stepLine(
        p: Position,
        m: Move,
        after: Position,
        side: String,
    ): String {
        val san = p.san(m)
        val t = Math.abs(p[m.from])
        val piece = Piece.name(t)
        val check = if (after.inCheck()) ", with check" else ""
        return when {
            after.isCheckmate() -> "$side plays $san. Checkmate."
            m.promo != Piece.NONE -> "$side plays $san: the pawn becomes a ${Piece.name(m.promo)}$check."
            p.isCapture(m) -> {
                val taken = if (p[m.to] == 0) "pawn" else Piece.name(Math.abs(p[m.to]))
                "$side plays $san, taking the $taken on ${sqName(m.to)}$check."
            }
            after.inCheck() -> "$side plays $san, check."
            else -> {
                val target = attackedTarget(after, m.to, p.white)
                if (target != null) "$side plays $san: the $piece attacks the $target." else "$side plays $san."
            }
        }
    }

    /**
     * What the piece just moved to [s] now threatens: the most valuable enemy piece it attacks
     * that is either worth more than it or not defended. Null when nothing.
     */
    private fun attackedTarget(
        after: Position,
        s: Int,
        moverWhite: Boolean,
    ): String? {
        val own = Piece.value(Math.abs(after[s]).let { if (it == Piece.KING) Piece.QUEEN else it })
        var best = 0
        var name: String? = null
        for (q in 0 until 64) {
            val v = after[q]
            if (v == 0 || (v > 0) == moverWhite) continue
            val t = Math.abs(v)
            if (t == Piece.KING) continue
            if (!after.attackers(q, moverWhite).contains(s)) continue
            val worth = Piece.value(t)
            val loose = after.attackers(q, !moverWhite).isEmpty()
            if ((worth > own || loose) && worth > best) {
                best = worth
                name = "${Piece.name(t)} on ${sqName(q)}"
            }
        }
        return name
    }

    /** One line for the summary card. */
    fun summary(
        review: Review,
        meWhite: Boolean,
    ): String {
        val mine = review.moves.filter { it.white == meWhite }
        val brilliant = mine.count { it.label == Label.Brilliant }
        val blunders = mine.count { it.label == Label.Blunder }
        val acc = if (meWhite) review.accuracyWhite else review.accuracyBlack
        val result = review.game.result
        val won = (result == "1-0" && meWhite) || (result == "0-1" && !meWhite)
        return when {
            brilliant > 0 && won -> "A brilliant move and a win. You were cooking! Let's review."
            brilliant > 0 -> "You found a brilliant move in this one. Let's take a look."
            won && blunders == 0 && acc >= 80 -> "Clean, accurate and a win. Great game!"
            won && blunders > 0 -> "You won, but there were a few slips on the way. Let's find them."
            won -> "A win! Let's see where it could have been even smoother."
            result == "1/2-1/2" -> "A draw. Let's see where the winning chances were."
            blunders > 0 -> "Bouncing back from a worse position is hard. Let's see where it turned."
            else -> "A close fight. Let's see what decided it."
        }
    }
}
