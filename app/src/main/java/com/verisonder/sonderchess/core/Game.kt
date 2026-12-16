package com.verisonder.sonderchess.core

/** A finished game: who played, from where, and every move. */
data class Game(
    val headers: Map<String, String>,
    val startFen: String,
    val moves: List<Move>,
    /** Seconds left on the mover's clock after each move (empty, or null where unknown). */
    val clocks: List<Double?> = emptyList(),
) {
    val white: String get() = headers["White"] ?: "White"
    val black: String get() = headers["Black"] ?: "Black"
    val result: String get() = headers["Result"] ?: "*"

    /** A player's rating when the game carries one. */
    fun elo(ofWhite: Boolean): Int? = headers[if (ofWhite) "WhiteElo" else "BlackElo"]?.toIntOrNull()?.takeIf { it > 0 }

    /** Every position, from the start to after the last move (moves.size + 1 entries). */
    fun positions(): List<Position> {
        val out = ArrayList<Position>(moves.size + 1)
        var p = Position.fromFen(startFen)
        out.add(p)
        for (m in moves) {
            p = p.play(m)
            out.add(p)
        }
        return out
    }

    /** Starting time and increment in seconds, from the TimeControl header ("600", "180+2"); null for daily games. */
    fun timeControl(): Pair<Int, Int>? {
        val tc = headers["TimeControl"] ?: return null
        val m = Regex("""^(\d+)(?:\+(\d+))?$""").find(tc.trim()) ?: return null
        return m.groupValues[1].toInt() to (m.groupValues[2].toIntOrNull() ?: 0)
    }

    /** Seconds each move took, from the clocks; null where it can't be told. */
    fun spent(): List<Double?> {
        if (clocks.size != moves.size) return List(moves.size) { null }
        val tc = timeControl()
        return moves.indices.map { i ->
            val before = if (i >= 2) clocks[i - 2] else tc?.first?.toDouble()
            val after = clocks[i]
            if (before == null || after == null) null else (before - after + (tc?.second ?: 0)).coerceAtLeast(0.0)
        }
    }

    fun sans(): List<String> {
        val ps = positions()
        return moves.mapIndexed { i, m -> ps[i].san(m) }
    }

    fun toPgn(): String {
        val sb = StringBuilder()
        for ((k, v) in headers) {
            sb
                .append("[")
                .append(k)
                .append(" \"")
                .append(v.replace("\"", "'"))
                .append("\"]\n")
        }
        sb.append('\n')
        val ps = positions()
        val sans = sans()
        for (i in moves.indices) {
            val p = ps[i]
            if (p.white) {
                sb.append(p.fullmove).append(". ")
            } else if (i == 0 || clocks.getOrNull(i - 1) != null) {
                // After a {clock} note, Black's move gets its number again ("1... e5").
                sb.append(p.fullmove).append("... ")
            }
            sb.append(sans[i]).append(' ')
            clocks.getOrNull(i)?.let { sb.append("{[%clk ").append(Clock.pgn(it)).append("]} ") }
        }
        sb.append(result)
        return sb.toString()
    }
}

/** Chess.com's compact "TCN" move list: two characters per move. */
object Tcn {
    private const val T = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!?{~}(^)[_]@#\$,./&-*++="

    fun decode(
        moveList: String,
        startFen: String = Position.START_FEN,
    ): List<Move> {
        var p = Position.fromFen(startFen)
        val out = ArrayList<Move>(moveList.length / 2)
        var i = 0
        while (i + 1 < moveList.length) {
            val from = T.indexOf(moveList[i])
            var to = T.indexOf(moveList[i + 1])
            require(from in 0..63 && to >= 0) { "Bad move code at $i" }
            var promo = Piece.NONE
            if (to > 63) {
                promo =
                    when ((to - 64) / 3) {
                        0 -> Piece.QUEEN
                        1 -> Piece.KNIGHT
                        2 -> Piece.ROOK
                        else -> Piece.BISHOP
                    }
                to = from + (if (from < 16) -8 else 8) + (to - 1) % 3 - 1
            }
            // Castling is written king-takes-own-rook (e1h1); turn it into the king's real step.
            val piece = p[from]
            if (Math.abs(piece) == Piece.KING && p[to] == (if (piece > 0) Piece.ROOK else -Piece.ROOK)) {
                to = if (to > from) from + 2 else from - 2
            }
            val m = Move(from, to, promo)
            require(p.legalMoves().contains(m)) { "Illegal move ${m.uci} at ply ${out.size + 1}" }
            out.add(m)
            p = p.play(m)
            i += 2
        }
        return out
    }
}

object Pgn {
    private val header = Regex("""\[(\w+)\s+"((?:[^"\\]|\\.)*)"\]""")

    /** Reads the first game in [text]. Throws IllegalArgumentException when it can't. */
    fun parse(text: String): Game {
        val headers = LinkedHashMap<String, String>()
        header.findAll(text).forEach { headers[it.groupValues[1]] = it.groupValues[2] }
        var body = text.replace(header, " ")
        body = stripNested(body.replace(Regex("""\{[^}]*\}"""), " ").replace(Regex(""";[^\n]*"""), " "))
        val startFen = headers["FEN"]?.takeIf { it.isNotBlank() } ?: Position.START_FEN
        var p = Position.fromFen(startFen)
        val moves = ArrayList<Move>()
        for (raw in body.split(Regex("\\s+"))) {
            var tok = raw.trim()
            if (tok.isEmpty()) continue
            if (tok in setOf("1-0", "0-1", "1/2-1/2", "*")) break
            if (tok.startsWith("$")) continue
            tok = tok.replace(Regex("""^\d+\.+"""), "")
            if (tok.isEmpty()) continue
            val m = p.parseSan(tok) ?: throw IllegalArgumentException("Can't read move \"$tok\" (move ${p.fullmove})")
            moves.add(m)
            p = p.play(m)
        }
        require(moves.isNotEmpty()) { "No moves found" }
        val clk = clocks(text).map { Clock.seconds(it) }
        return Game(headers, startFen, moves, if (clk.size == moves.size && clk.any { it != null }) clk else emptyList())
    }

    /** Drops (variations), which may nest. */
    private fun stripNested(s: String): String {
        val sb = StringBuilder()
        var depth = 0
        for (ch in s) {
            when {
                ch == '(' -> depth++
                ch == ')' -> if (depth > 0) depth--
                depth == 0 -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** Clock time left after each move ("0:09:55.4"), from Chess.com's {[%clk …]} notes; null where missing. */
    fun clocks(text: String): List<String?> {
        val body = text.replace(header, " ")
        val out = ArrayList<String?>()
        val tok = Regex("""\{[^}]*\}|[^\s{}]+""")
        val clk = Regex("""%clk\s+([0-9:.]+)""")
        var pending = false
        for (m in tok.findAll(body)) {
            val t = m.value
            if (t.startsWith("{")) {
                if (pending) {
                    out[out.size - 1] = clk.find(t)?.groupValues?.get(1)
                    pending = false
                }
                continue
            }
            if (t in setOf("1-0", "0-1", "1/2-1/2", "*") || t.startsWith("$")) continue
            val san = t.replace(Regex("""^\d+\.+"""), "")
            if (san.isEmpty()) continue
            out.add(null)
            pending = true
        }
        return out
    }

    /** "A_Nidal won by resignation" → "by Resignation"; "Game drawn by repetition" → "by Repetition". */
    fun endingOf(termination: String?): String? {
        val t = termination ?: return null
        val m = Regex("""\b(by|on)\s+(.+)$""", RegexOption.IGNORE_CASE).find(t.trim()) ?: return null
        val what =
            m.groupValues[2]
                .trim()
                .trimEnd('.')
                .split(' ')
                .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        return "${m.groupValues[1].lowercase()} $what"
    }

    fun looksLikePgn(text: String) =
        text.contains(Regex("""\[\s*(Event|White|Black)\s+"""")) ||
            text.contains(Regex("""(^|\s)1\.\s*[a-hNBRQKO]"""))
}

/** Clock times: "0:09:55.4" ↔ seconds, and how they're shown. */
object Clock {
    fun seconds(c: String?): Double? {
        if (c == null) return null
        val parts = c.split(':')
        var t = 0.0
        for (part in parts) t = t * 60 + (part.toDoubleOrNull() ?: return null)
        return t
    }

    /** For PGN: "0:09:55.4". */
    fun pgn(s: Double): String {
        val tenths = Math.round(s * 10).toInt()
        val h = tenths / 36000
        val m = tenths / 600 % 60
        val sec = tenths / 10 % 60
        return String.format(java.util.Locale.US, "%d:%02d:%02d.%d", h, m, sec, tenths % 10)
    }

    /** On screen: "9:55", "1:02:03", or "0:08.4" under 20 seconds. */
    fun show(s: Double): String {
        val whole = s.toInt()
        val h = whole / 3600
        val m = whole / 60 % 60
        val sec = whole % 60
        return when {
            h > 0 -> "%d:%02d:%02d".format(h, m, sec)
            s < 20 -> "%d:%02d.%d".format(m, sec, ((s - whole) * 10).toInt())
            else -> "%d:%02d".format(m, sec)
        }
    }

    /** How long a move took: "0.4s", "12s", "1m 05s". */
    fun spent(s: Double): String =
        when {
            s < 10 -> String.format(java.util.Locale.US, "%.1fs", s)
            s < 60 -> "${s.toInt()}s"
            else -> "%dm %02ds".format(s.toInt() / 60, s.toInt() % 60)
        }
}
