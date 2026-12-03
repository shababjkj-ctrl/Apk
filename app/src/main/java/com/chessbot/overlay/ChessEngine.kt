package com.chessbot.overlay

import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max

data class ChessMove(
    val from: Int,
    val to: Int,
    val promo: Int = 0,
    val isEnPassant: Boolean = false,
    val isCastle: Boolean = false
) {
    fun toUci(): String {
        val fFile = 'a' + (from % 8)
        val fRank = '8' - (from / 8)
        val tFile = 'a' + (to % 8)
        val tRank = '8' - (to / 8)
        val pChar = when (abs(promo)) {
            5 -> "q"
            4 -> "r"
            3 -> "b"
            2 -> "n"
            else -> ""
        }
        return "$fFile$fRank$tFile$tRank$pChar"
    }
}

data class EngineResult(
    val move: ChessMove?,
    val uci: String,
    val scoreCp: Int,
    val nodes: Int
)

class ChessEngine {
    // 0 = empty, +1..+6 White (P,N,B,R,Q,K), -1..-6 Black
    val board = IntArray(64)
    var sideToMove: Int = 1 // 1 = White, -1 = Black
    var castlingRights: Int = 15 // 1=WK, 2=WQ, 4=BK, 8=BQ
    var enPassantSquare: Int = -1
    private var nodesSearched = 0

    init {
        resetToStart()
    }

    fun resetToStart() {
        loadFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
    }

    fun copyState(): ChessEngine {
        val copy = ChessEngine()
        System.arraycopy(board, 0, copy.board, 0, 64)
        copy.sideToMove = sideToMove
        copy.castlingRights = castlingRights
        copy.enPassantSquare = enPassantSquare
        return copy
    }

    fun loadFen(fen: String): Boolean {
        val parts = fen.trim().split(Regex("\\s+"))
        if (parts.isEmpty()) return false
        val rows = parts[0].split("/")
        if (rows.size != 8) return false

        val nextBoard = IntArray(64)
        for (r in 0 until 8) {
            var c = 0
            for (ch in rows[r]) {
                if (ch in '1'..'8') {
                    c += (ch - '0')
                } else {
                    if (c >= 8) return false
                    nextBoard[r * 8 + c] = when (ch) {
                        'P' -> 1; 'N' -> 2; 'B' -> 3; 'R' -> 4; 'Q' -> 5; 'K' -> 6
                        'p' -> -1; 'n' -> -2; 'b' -> -3; 'r' -> -4; 'q' -> -5; 'k' -> -6
                        else -> return false
                    }
                    c++
                }
            }
            if (c != 8) return false
        }

        System.arraycopy(nextBoard, 0, board, 0, 64)
        sideToMove = if (parts.getOrNull(1) == "b") -1 else 1

        var cr = 0
        val crStr = parts.getOrNull(2) ?: "-"
        if (crStr.contains('K')) cr = cr or 1
        if (crStr.contains('Q')) cr = cr or 2
        if (crStr.contains('k')) cr = cr or 4
        if (crStr.contains('q')) cr = cr or 8
        castlingRights = cr

        val epStr = parts.getOrNull(3) ?: "-"
        enPassantSquare = if (epStr.length == 2 && epStr[0] in 'a'..'h' && epStr[1] in '1'..'8') {
            val file = epStr[0] - 'a'
            val rank = '8' - epStr[1]
            rank * 8 + file
        } else {
            -1
        }
        return true
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 0 until 8) {
            var empty = 0
            for (c in 0 until 8) {
                val p = board[r * 8 + c]
                if (p == 0) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(
                        when (p) {
                            1 -> 'P'; 2 -> 'N'; 3 -> 'B'; 4 -> 'R'; 5 -> 'Q'; 6 -> 'K'
                            -1 -> 'p'; -2 -> 'n'; -3 -> 'b'; -4 -> 'r'; -5 -> 'q'; -6 -> 'k'
                            else -> '?'
                        }
                    )
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        sb.append(if (sideToMove == 1) " w " else " b ")
        val cr = StringBuilder()
        if ((castlingRights and 1) != 0) cr.append('K')
        if ((castlingRights and 2) != 0) cr.append('Q')
        if ((castlingRights and 4) != 0) cr.append('k')
        if ((castlingRights and 8) != 0) cr.append('q')
        sb.append(if (cr.isEmpty()) "-" else cr.toString())
        sb.append(' ')
        if (enPassantSquare in 0..63) {
            sb.append('a' + (enPassantSquare % 8))
            sb.append('8' - (enPassantSquare / 8))
        } else {
            sb.append('-')
        }
        sb.append(" 0 1")
        return sb.toString()
    }

    fun makeMove(move: ChessMove) {
        val piece = board[move.from]
        board[move.to] = if (move.promo != 0) move.promo else piece
        board[move.from] = 0

        if (move.isEnPassant) {
            val capturedSq = if (sideToMove == 1) move.to + 8 else move.to - 8
            board[capturedSq] = 0
        }

        if (move.isCastle) {
            when (move.to) {
                62 -> { board[61] = board[63]; board[63] = 0 }
                58 -> { board[59] = board[56]; board[56] = 0 }
                6 -> { board[5] = board[7]; board[7] = 0 }
                2 -> { board[3] = board[0]; board[0] = 0 }
            }
        }

        // Update castling rights
        if (move.from == 60 || move.to == 60) castlingRights = castlingRights and (1 or 2).inv()
        if (move.from == 4 || move.to == 4) castlingRights = castlingRights and (4 or 8).inv()
        if (move.from == 63 || move.to == 63) castlingRights = castlingRights and 1.inv()
        if (move.from == 56 || move.to == 56) castlingRights = castlingRights and 2.inv()
        if (move.from == 7 || move.to == 7) castlingRights = castlingRights and 4.inv()
        if (move.from == 0 || move.to == 0) castlingRights = castlingRights and 8.inv()

        enPassantSquare = if (abs(piece) == 1 && abs(move.to - move.from) == 16) {
            (move.from + move.to) / 2
        } else {
            -1
        }
        sideToMove = -sideToMove
    }

    fun generateLegalMoves(): List<ChessMove> {
        val pseudo = generatePseudoLegalMoves()
        val legal = ArrayList<ChessMove>(pseudo.size)
        val us = sideToMove
        for (m in pseudo) {
            val next = copyState()
            next.makeMove(m)
            if (!next.isKingInCheck(us)) {
                legal.add(m)
            }
        }
        return legal
    }

    fun findMatchingMoveByChangedSquares(changedVisualSquares: Set<Int>, playingWhite: Boolean): ChessMove? {
        if (changedVisualSquares.size < 2) return null
        val changedEngine = changedVisualSquares.map { vis ->
            if (playingWhite) vis else 63 - vis
        }.toSet()

        val legal = generateLegalMoves()
        var bestMatch: ChessMove? = null
        var bestScore = -1

        for (m in legal) {
            val affected = mutableSetOf(m.from, m.to)
            if (m.isEnPassant) {
                affected.add(if (sideToMove == 1) m.to + 8 else m.to - 8)
            }
            if (m.isCastle) {
                when (m.to) {
                    62 -> { affected.add(63); affected.add(61) }
                    58 -> { affected.add(56); affected.add(59) }
                    6 -> { affected.add(7); affected.add(5) }
                    2 -> { affected.add(0); affected.add(3) }
                }
            }
            if (affected.all { it in changedEngine }) {
                val score = affected.size * 10 - abs(changedEngine.size - affected.size)
                if (score > bestScore) {
                    bestScore = score
                    bestMatch = m
                }
            }
        }
        return bestMatch
    }

    fun findBestMove(maxDepth: Int): EngineResult {
        nodesSearched = 0
        val legal = generateLegalMoves()
        if (legal.isEmpty()) {
            return EngineResult(null, "", 0, 0)
        }
        val ordered = orderMoves(legal)
        var bestMove = ordered[0]
        var bestScore = -INF

        for (m in ordered) {
            val next = copyState()
            next.makeMove(m)
            val score = -next.negamax(maxDepth - 1, -INF, INF)
            if (score > bestScore) {
                bestScore = score
                bestMove = m
            }
        }
        return EngineResult(bestMove, bestMove.toUci(), bestScore, nodesSearched)
    }

    private fun negamax(depth: Int, alphaInit: Int, beta: Int): Int {
        nodesSearched++
        if (depth <= 0) {
            return quiescence(alphaInit, beta, 3)
        }
        val legal = generateLegalMoves()
        if (legal.isEmpty()) {
            return if (isKingInCheck(sideToMove)) -MATE + (10 - depth) else 0
        }
        var alpha = alphaInit
        val ordered = orderMoves(legal)
        for (m in ordered) {
            val next = copyState()
            next.makeMove(m)
            val score = -next.negamax(depth - 1, -beta, -alpha)
            if (score >= beta) return beta
            if (score > alpha) alpha = score
        }
        return alpha
    }

    private fun quiescence(alphaInit: Int, beta: Int, qDepth: Int): Int {
        nodesSearched++
        val standPat = evaluate()
        if (standPat >= beta) return beta
        var alpha = max(alphaInit, standPat)
        if (qDepth <= 0) return alpha

        val captures = generateLegalMoves().filter { board[it.to] != 0 || it.promo != 0 }
        val ordered = orderMoves(captures)
        for (m in ordered) {
            val next = copyState()
            next.makeMove(m)
            val score = -next.quiescence(-beta, -alpha, qDepth - 1)
            if (score >= beta) return beta
            if (score > alpha) alpha = score
        }
        return alpha
    }

    private fun orderMoves(moves: List<ChessMove>): List<ChessMove> {
        return moves.sortedByDescending { m ->
            val victim = abs(board[m.to])
            val attacker = abs(board[m.from])
            var score = 0
            if (victim != 0) {
                score += PIECE_VALUES[victim] * 10 - PIECE_VALUES[attacker]
            }
            if (m.promo != 0) score += PIECE_VALUES[abs(m.promo)]
            if (m.isCastle) score += 60
            score
        }
    }

    private fun evaluate(): Int {
        var score = 0
        for (sq in 0 until 64) {
            val p = board[sq]
            if (p == 0) continue
            val type = abs(p)
            val isWhite = p > 0
            val pstIndex = if (isWhite) sq else (7 - sq / 8) * 8 + (sq % 8)
            val pst = when (type) {
                1 -> PAWN_PST[pstIndex]
                2 -> KNIGHT_PST[pstIndex]
                3 -> BISHOP_PST[pstIndex]
                4 -> ROOK_PST[pstIndex]
                5 -> QUEEN_PST[pstIndex]
                6 -> KING_PST[pstIndex]
                else -> 0
            }
            val value = PIECE_VALUES[type] + pst
            score += if (isWhite) value else -value
        }
        return score * sideToMove
    }

    fun isKingInCheck(color: Int): Boolean {
        val targetKing = 6 * color
        var kingSq = -1
        for (sq in 0 until 64) {
            if (board[sq] == targetKing) {
                kingSq = sq
                break
            }
        }
        if (kingSq == -1) return true
        return isSquareAttacked(kingSq, -color)
    }

    private fun isSquareAttacked(sq: Int, byColor: Int): Boolean {
        val r = sq / 8
        val c = sq % 8

        // Pawns
        val pawnRow = r + byColor // White pawn attacks upward (r-1), so look r+1 for white attacker
        if (pawnRow in 0..7) {
            if (c - 1 >= 0 && board[pawnRow * 8 + (c - 1)] == 1 * byColor) return true
            if (c + 1 <= 7 && board[pawnRow * 8 + (c + 1)] == 1 * byColor) return true
        }

        // Knights
        for (d in KNIGHT_OFFSETS) {
            val nr = r + d[0]
            val nc = c + d[1]
            if (nr in 0..7 && nc in 0..7 && board[nr * 8 + nc] == 2 * byColor) return true
        }

        // Kings
        for (dr in -1..1) {
            for (dc in -1..1) {
                if (dr == 0 && dc == 0) continue
                val nr = r + dr
                val nc = c + dc
                if (nr in 0..7 && nc in 0..7 && board[nr * 8 + nc] == 6 * byColor) return true
            }
        }

        // Diagonals (Bishop / Queen)
        for (d in BISHOP_DIRS) {
            var nr = r + d[0]
            var nc = c + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != 0) {
                    if (p == 3 * byColor || p == 5 * byColor) return true
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }

        // Orthogonals (Rook / Queen)
        for (d in ROOK_DIRS) {
            var nr = r + d[0]
            var nc = c + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != 0) {
                    if (p == 4 * byColor || p == 5 * byColor) return true
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }
        return false
    }

    private fun generatePseudoLegalMoves(): List<ChessMove> {
        val moves = ArrayList<ChessMove>(48)
        val us = sideToMove
        for (sq in 0 until 64) {
            val p = board[sq]
            if (p == 0 || (p > 0) != (us > 0)) continue
            val r = sq / 8
            val c = sq % 8
            when (abs(p)) {
                1 -> {
                    val dir = if (us == 1) -1 else 1
                    val startRow = if (us == 1) 6 else 1
                    val promoRow = if (us == 1) 0 else 7
                    val oneStep = (r + dir) * 8 + c
                    if (r + dir in 0..7 && board[oneStep] == 0) {
                        if (r + dir == promoRow) {
                            moves.add(ChessMove(sq, oneStep, promo = 5 * us))
                            moves.add(ChessMove(sq, oneStep, promo = 2 * us))
                        } else {
                            moves.add(ChessMove(sq, oneStep))
                            val twoStep = (r + dir * 2) * 8 + c
                            if (r == startRow && board[twoStep] == 0) {
                                moves.add(ChessMove(sq, twoStep))
                            }
                        }
                    }
                    for (dc in intArrayOf(-1, 1)) {
                        val nc = c + dc
                        val nr = r + dir
                        if (nc in 0..7 && nr in 0..7) {
                            val targetSq = nr * 8 + nc
                            val target = board[targetSq]
                            if (target != 0 && (target > 0) != (us > 0)) {
                                if (nr == promoRow) {
                                    moves.add(ChessMove(sq, targetSq, promo = 5 * us))
                                    moves.add(ChessMove(sq, targetSq, promo = 2 * us))
                                } else {
                                    moves.add(ChessMove(sq, targetSq))
                                }
                            } else if (targetSq == enPassantSquare) {
                                moves.add(ChessMove(sq, targetSq, isEnPassant = true))
                            }
                        }
                    }
                }
                2 -> {
                    for (d in KNIGHT_OFFSETS) {
                        val nr = r + d[0]
                        val nc = c + d[1]
                        if (nr in 0..7 && nc in 0..7) {
                            val t = board[nr * 8 + nc]
                            if (t == 0 || (t > 0) != (us > 0)) {
                                moves.add(ChessMove(sq, nr * 8 + nc))
                            }
                        }
                    }
                }
                3, 4, 5 -> {
                    val dirs = when (abs(p)) {
                        3 -> BISHOP_DIRS
                        4 -> ROOK_DIRS
                        else -> QUEEN_DIRS
                    }
                    for (d in dirs) {
                        var nr = r + d[0]
                        var nc = c + d[1]
                        while (nr in 0..7 && nc in 0..7) {
                            val tSq = nr * 8 + nc
                            val t = board[tSq]
                            if (t == 0) {
                                moves.add(ChessMove(sq, tSq))
                            } else {
                                if ((t > 0) != (us > 0)) moves.add(ChessMove(sq, tSq))
                                break
                            }
                            nr += d[0]
                            nc += d[1]
                        }
                    }
                }
                6 -> {
                    for (dr in -1..1) {
                        for (dc in -1..1) {
                            if (dr == 0 && dc == 0) continue
                            val nr = r + dr
                            val nc = c + dc
                            if (nr in 0..7 && nc in 0..7) {
                                val t = board[nr * 8 + nc]
                                if (t == 0 || (t > 0) != (us > 0)) {
                                    moves.add(ChessMove(sq, nr * 8 + nc))
                                }
                            }
                        }
                    }
                    // Castling
                    if (us == 1 && sq == 60 && !isSquareAttacked(60, -1)) {
                        if ((castlingRights and 1) != 0 && board[61] == 0 && board[62] == 0 &&
                            board[63] == 4 && !isSquareAttacked(61, -1) && !isSquareAttacked(62, -1)
                        ) {
                            moves.add(ChessMove(60, 62, isCastle = true))
                        }
                        if ((castlingRights and 2) != 0 && board[59] == 0 && board[58] == 0 && board[57] == 0 &&
                            board[56] == 4 && !isSquareAttacked(59, -1) && !isSquareAttacked(58, -1)
                        ) {
                            moves.add(ChessMove(60, 58, isCastle = true))
                        }
                    } else if (us == -1 && sq == 4 && !isSquareAttacked(4, 1)) {
                        if ((castlingRights and 4) != 0 && board[5] == 0 && board[6] == 0 &&
                            board[7] == -4 && !isSquareAttacked(5, 1) && !isSquareAttacked(6, 1)
                        ) {
                            moves.add(ChessMove(4, 6, isCastle = true))
                        }
                        if ((castlingRights and 8) != 0 && board[3] == 0 && board[2] == 0 && board[1] == 0 &&
                            board[0] == -4 && !isSquareAttacked(3, 1) && !isSquareAttacked(2, 1)
                        ) {
                            moves.add(ChessMove(4, 2, isCastle = true))
                        }
                    }
                }
            }
        }
        return moves
    }

    companion object {
        private const val INF = 999999
        private const val MATE = 100000
        private val PIECE_VALUES = intArrayOf(0, 100, 320, 330, 500, 900, 20000)
        private val KNIGHT_OFFSETS = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
        )
        private val BISHOP_DIRS = arrayOf(
            intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1)
        )
        private val ROOK_DIRS = arrayOf(
            intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)
        )
        private val QUEEN_DIRS = BISHOP_DIRS + ROOK_DIRS

        private val PAWN_PST = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            50, 50, 50, 50, 50, 50, 50, 50,
            10, 10, 20, 30, 30, 20, 10, 10,
            5, 5, 10, 27, 27, 10, 5, 5,
            0, 0, 0, 24, 24, 0, 0, 0,
            5, -5, -10, 0, 0, -10, -5, 5,
            5, 10, 10, -22, -22, 10, 10, 5,
            0, 0, 0, 0, 0, 0, 0, 0
        )
        private val KNIGHT_PST = intArrayOf(
            -50, -40, -30, -30, -30, -30, -40, -50,
            -40, -20, 0, 0, 0, 0, -20, -40,
            -30, 0, 10, 15, 15, 10, 0, -30,
            -30, 5, 15, 20, 20, 15, 5, -30,
            -30, 0, 15, 20, 20, 15, 0, -30,
            -30, 5, 10, 15, 15, 10, 5, -30,
            -40, -20, 0, 5, 5, 0, -20, -40,
            -50, -40, -30, -30, -30, -30, -40, -50
        )
        private val BISHOP_PST = intArrayOf(
            -20, -10, -10, -10, -10, -10, -10, -20,
            -10, 0, 0, 0, 0, 0, 0, -10,
            -10, 0, 5, 10, 10, 5, 0, -10,
            -10, 5, 5, 10, 10, 5, 5, -10,
            -10, 0, 10, 10, 10, 10, 0, -10,
            -10, 10, 10, 10, 10, 10, 10, -10,
            -10, 5, 0, 0, 0, 0, 5, -10,
            -20, -10, -10, -10, -10, -10, -10, -20
        )
        private val ROOK_PST = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0,
            5, 10, 10, 10, 10, 10, 10, 5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            -5, 0, 0, 0, 0, 0, 0, -5,
            0, 0, 0, 5, 5, 0, 0, 0
        )
        private val QUEEN_PST = intArrayOf(
            -20, -10, -10, -5, -5, -10, -10, -20,
            -10, 0, 0, 0, 0, 0, 0, -10,
            -10, 0, 5, 5, 5, 5, 0, -10,
            -5, 0, 5, 5, 5, 5, 0, -5,
            0, 0, 5, 5, 5, 5, 0, -5,
            -10, 5, 5, 5, 5, 5, 0, -10,
            -10, 0, 5, 0, 0, 0, 0, -10,
            -20, -10, -10, -5, -5, -10, -10, -20
        )
        private val KING_PST = intArrayOf(
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -30, -40, -40, -50, -50, -40, -40, -30,
            -20, -30, -30, -40, -40, -30, -30, -20,
            -10, -20, -20, -20, -20, -20, -20, -10,
            20, 20, 0, 0, 0, 0, 20, 20,
            20, 30, 10, 0, 0, 10, 30, 20
        )

        fun squareToScreenPoint(sq: Int, boardRect: RectF, playingWhite: Boolean): PointF {
            val col = sq % 8
            val row = sq / 8
            val visCol = if (playingWhite) col else 7 - col
            val visRow = if (playingWhite) row else 7 - row
            val sqW = boardRect.width() / 8f
            val sqH = boardRect.height() / 8f
            return PointF(
                boardRect.left + (visCol + 0.5f) * sqW,
                boardRect.top + (visRow + 0.5f) * sqH
            )
        }
    }
}
