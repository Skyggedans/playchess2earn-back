"""Generate a verified puzzle seed set for V46__puzzle_seed.sql.

Every position emitted is machine-checked with python-chess:
  * the FEN is legal and the side to move is not already mated/stalemated;
  * every ply of the stored line is legal in turn;
  * the final position of a "mate" puzzle really is checkmate;
  * a 3-ply line is genuinely forced -- black has exactly one legal reply.

Positions are built by randomised sparse placement rather than copied from a
database, so the seed carries no third-party content and the whole set can be
regenerated from this script.
"""

import random
import chess

random.seed(20260801)

PIECES_WHITE = [chess.QUEEN, chess.ROOK, chess.ROOK, chess.BISHOP, chess.KNIGHT, chess.PAWN]
PIECES_BLACK = [chess.QUEEN, chess.ROOK, chess.BISHOP, chess.KNIGHT, chess.PAWN, chess.PAWN]


def random_position(rng, n_white, n_black, side):
    board = chess.Board(None)
    squares = rng.sample(range(64), n_white + n_black + 2)

    board.set_piece_at(squares[0], chess.Piece(chess.KING, chess.WHITE))
    board.set_piece_at(squares[1], chess.Piece(chess.KING, chess.BLACK))

    idx = 2
    for _ in range(n_white):
        piece = rng.choice(PIECES_WHITE)
        sq = squares[idx]
        idx += 1
        if piece == chess.PAWN and chess.square_rank(sq) in (0, 7):
            piece = chess.ROOK
        board.set_piece_at(sq, chess.Piece(piece, chess.WHITE))

    for _ in range(n_black):
        piece = rng.choice(PIECES_BLACK)
        sq = squares[idx]
        idx += 1
        if piece == chess.PAWN and chess.square_rank(sq) in (0, 7):
            piece = chess.ROOK
        board.set_piece_at(sq, chess.Piece(piece, chess.BLACK))

    board.turn = side
    board.castling_rights = 0
    return board


def usable(board):
    if not board.is_valid():
        return False
    if board.is_check():
        return False  # a position already in check reads as a defence, not a tactic
    if board.is_game_over():
        return False
    return len(list(board.legal_moves)) >= 4


def mate_in_one(board):
    """Every move that mates immediately."""
    out = []
    for move in board.legal_moves:
        board.push(move)
        if board.is_checkmate():
            out.append(move)
        board.pop()
    return out


def forced_mate_in_two(board):
    """A 3-ply line where the defender's reply is its only legal move."""
    for move in board.legal_moves:
        board.push(move)
        if board.is_checkmate() or board.is_stalemate():
            board.pop()
            continue
        replies = list(board.legal_moves)
        if len(replies) != 1:
            board.pop()
            continue
        reply = replies[0]
        board.push(reply)
        finishers = mate_in_one(board)
        board.pop()
        board.pop()
        if finishers:
            return [move, reply, finishers[0]]
    return None


def themes_for(board, line, is_mate):
    themes = []
    themes.append("mateIn1" if len(line) == 1 else "mateIn2")

    solver_move = chess.Move.from_uci(line[0])
    if solver_move.promotion:
        themes.append("promotion")

    end = board.copy()
    for uci in line:
        end.push(chess.Move.from_uci(uci))

    if is_mate:
        loser = end.turn
        king_sq = end.king(loser)
        back_rank = 0 if loser == chess.WHITE else 7
        if king_sq is not None and chess.square_rank(king_sq) == back_rank:
            themes.append("backRank")

    piece_count = chess.popcount(board.occupied)
    themes.append("endgame" if piece_count <= 7 else "middlegame")

    moved = board.piece_at(solver_move.from_square)
    if moved is not None:
        themes.append({
            chess.QUEEN: "queenMove",
            chess.ROOK: "rookMove",
            chess.BISHOP: "bishopMove",
            chess.KNIGHT: "knightMove",
            chess.PAWN: "pawnMove",
            chess.KING: "kingMove",
        }.get(moved.piece_type, "tactic"))

    return " ".join(themes)


def verify(fen, line):
    """Re-check a candidate the same way the server will."""
    board = chess.Board(fen)
    for uci in line:
        move = chess.Move.from_uci(uci)
        if move not in board.legal_moves:
            return None
        board.push(move)
    return board


def rating_for(board, line, rng):
    """A plausible band from line length and material, jittered deterministically.

    These are uncalibrated by construction, which is exactly why the rows carry a
    wide rating deviation -- Glicko then moves a player less on the strength of
    a seed puzzle than on an imported, play-calibrated one.
    """
    base = 900 if len(line) == 1 else 1500
    pieces = chess.popcount(board.occupied)
    base += (pieces - 4) * 45
    return max(600, min(2400, base + rng.randint(-120, 200)))


def collect(target=220):
    rng = random.Random(20260801)
    seen_fens = set()
    out = []
    attempts = 0

    while len(out) < target and attempts < 4_000_000:
        attempts += 1
        want_two = len(out) % 3 == 2
        side = chess.WHITE if len(out) % 4 != 3 else chess.BLACK
        n_white = rng.randint(1, 4)
        n_black = rng.randint(0, 3)

        board = random_position(rng, n_white, n_black, side)
        if not usable(board):
            continue

        if want_two:
            line_moves = forced_mate_in_two(board)
            if not line_moves:
                continue
            line = [m.uci() for m in line_moves]
        else:
            mates = mate_in_one(board)
            if len(mates) != 1:
                continue  # a unique key move makes a better puzzle
            line = [mates[0].uci()]

        fen = board.fen()
        if fen in seen_fens:
            continue

        end = verify(fen, line)
        if end is None or not end.is_checkmate():
            continue

        seen_fens.add(fen)
        out.append({
            "fen": fen,
            "line": line,
            "themes": themes_for(board, line, True),
            "rating": rating_for(board, line, rng),
        })

    return out, attempts


def main():
    puzzles, attempts = collect()
    print(f"-- generated {len(puzzles)} puzzles in {attempts} attempts")

    rng = random.Random(99)
    rows = []
    for i, p in enumerate(puzzles, start=1):
        lichess_id = f"seed{i:04d}"
        solution = " ".join(p["line"])
        rows.append(
            "    ('{}', '{}', '{}', {}, {}, 100, 0, 0, '{}', {:.6f})".format(
                lichess_id,
                p["fen"],
                solution,
                len(p["line"]),
                p["rating"],
                p["themes"],
                rng.random(),
            )
        )

    with open("seed_rows.sql", "w") as fh:
        fh.write(",\n".join(rows))

    by_len = {}
    for p in puzzles:
        by_len[len(p["line"])] = by_len.get(len(p["line"]), 0) + 1
    print("plies:", by_len)
    ratings = sorted(p["rating"] for p in puzzles)
    print("rating range:", ratings[0], "-", ratings[-1])
    black_to_move = sum(1 for p in puzzles if " b " in p["fen"])
    print("black to move:", black_to_move)
    longest_fen = max(len(p["fen"]) for p in puzzles)
    longest_sol = max(len(" ".join(p["line"])) for p in puzzles)
    print("max fen len:", longest_fen, "max solution len:", longest_sol)


main()
