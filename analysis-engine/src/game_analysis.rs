//! Post-mortem analysis: turns a per-position engine eval series into per-move
//! quality judgments and per-player accuracy, using Lichess-style win% maths.

use crate::models::{MoveAnalysis, PlayerAccuracy};

/// One position's raw engine output. `cp`/`mate` are from the *side-to-move*
/// point of view (UCI convention), i.e. how the player about to move stands.
#[derive(Clone, Debug, Default)]
pub struct RawEval {
    pub cp: Option<i32>,
    pub mate: Option<i32>,
    pub depth: Option<i32>,
    pub best_move: Option<String>,
    pub pv: Vec<String>,
}

/// Centipawn value a forced mate is treated as for accuracy/ACPL maths.
const MATE_CP: i32 = 1000;
/// Slight first-move edge assumed for the (un-evaluated) starting position.
const START_CP: i32 = 20;

/// Win-percentage deltas (0–100) at which a move is flagged. Tunable.
const BLUNDER: f64 = 30.0;
const MISTAKE: f64 = 20.0;
const INACCURACY: f64 = 10.0;

/// Lichess win% for White: maps a White-POV centipawn score onto 0–100.
fn win_percent(white_cp: i32) -> f64 {
    let p = 50.0 + 50.0 * (2.0 / (1.0 + (-0.003_682_08 * white_cp as f64).exp()) - 1.0);

    p.clamp(0.0, 100.0)
}

/// Per-move accuracy from the win% the mover gave up. Lichess curve.
fn move_accuracy(win_percent_lost: f64) -> f64 {
    let accuracy = 103.166_8 * (-0.043_54 * win_percent_lost).exp() - 3.166_9;

    accuracy.clamp(0.0, 100.0)
}

/// White-POV centipawns for a position, clamping mates to ±[`MATE_CP`].
/// `white_to_move` flips the side-to-move eval into White's frame.
fn white_cp(eval: &RawEval, white_to_move: bool) -> i32 {
    let stm = match (eval.mate, eval.cp) {
        (Some(mate), _) if mate > 0 => MATE_CP,
        (Some(mate), _) if mate < 0 => -MATE_CP,
        (_, Some(cp)) => cp.clamp(-MATE_CP, MATE_CP),
        _ => 0,
    };

    if white_to_move {
        stm
    } else {
        -stm
    }
}

fn judgment(win_percent_lost: f64) -> Option<&'static str> {
    if win_percent_lost >= BLUNDER {
        Some("blunder")
    } else if win_percent_lost >= MISTAKE {
        Some("mistake")
    } else if win_percent_lost >= INACCURACY {
        Some("inaccuracy")
    } else {
        None
    }
}

/// Build per-move analysis + per-player summaries from the post-ply eval series.
///
/// `evals[i]` is the engine's read of the position *after* ply `i + 1`. `sans`
/// and `ucis` are optional parallel arrays (shorter is tolerated → `None`).
pub fn analyze(
    evals: &[RawEval],
    sans: &[String],
    ucis: &[String],
) -> (Vec<MoveAnalysis>, PlayerAccuracy, PlayerAccuracy, Option<i32>) {
    // White-POV centipawns + win% for every position, index 0 = start.
    // Position k (k >= 1) corresponds to the board after ply k → evals[k - 1].
    let mut white_cps = Vec::with_capacity(evals.len() + 1);

    white_cps.push(START_CP);

    for (index, eval) in evals.iter().enumerate() {
        // Position k = index + 1; White is to move when k is even.
        let white_to_move = (index + 1) % 2 == 0;

        white_cps.push(white_cp(eval, white_to_move));
    }

    let win_percents: Vec<f64> = white_cps.iter().map(|cp| win_percent(*cp)).collect();

    let mut moves = Vec::with_capacity(evals.len());
    let mut white_acc = Vec::new();
    let mut black_acc = Vec::new();
    let mut white_cpl = Vec::new();
    let mut black_cpl = Vec::new();
    let mut white = PlayerAccuracy::default();
    let mut black = PlayerAccuracy::default();

    for (zero_based, eval) in evals.iter().enumerate() {
        let ply = (zero_based + 1) as i32;
        let mover_white = ply % 2 == 1;
        let before = zero_based; // position index before this ply
        let after = zero_based + 1; // position index after this ply

        // Win% from the mover's point of view, before and after the move.
        let to_mover = |white_pov: f64| if mover_white { white_pov } else { 100.0 - white_pov };
        let before_mover = to_mover(win_percents[before]);
        let after_mover = to_mover(win_percents[after]);
        let win_percent_lost = (before_mover - after_mover).max(0.0);

        // Centipawns lost vs. the best line, mover's point of view.
        let to_mover_cp = |white_pov: i32| if mover_white { white_pov } else { -white_pov };
        let cp_loss =
            (to_mover_cp(white_cps[before]) - to_mover_cp(white_cps[after])).clamp(0, MATE_CP);

        let accuracy = move_accuracy(win_percent_lost);
        let judgment = judgment(win_percent_lost);

        if mover_white {
            white_acc.push(accuracy);
            white_cpl.push(cp_loss);
        } else {
            black_acc.push(accuracy);
            black_cpl.push(cp_loss);
        }

        let summary = if mover_white { &mut white } else { &mut black };

        match judgment {
            Some("inaccuracy") => summary.inaccuracies += 1,
            Some("mistake") => summary.mistakes += 1,
            Some("blunder") => summary.blunders += 1,
            _ => {}
        }

        // Report the resulting eval in White's frame, and the engine's preferred
        // move in the position the mover faced (the previous position's PV).
        let (cp, mate) = white_pov_report(eval, !mover_white);
        let before = zero_based.checked_sub(1).map(|index| &evals[index]);
        let best_move = before.and_then(|eval| eval.best_move.clone());
        let pv = before
            .map(|eval| eval.pv.clone())
            .filter(|line| !line.is_empty());

        moves.push(MoveAnalysis {
            ply,
            side: if mover_white { "white" } else { "black" },
            san: sans.get(zero_based).cloned(),
            uci: ucis.get(zero_based).cloned(),
            cp,
            mate,
            best_move,
            pv,
            cp_loss,
            judgment,
        });
    }

    white.accuracy = mean(&white_acc);
    white.acpl = mean_i32(&white_cpl);
    black.accuracy = mean(&black_acc);
    black.acpl = mean_i32(&black_cpl);

    (moves, white, black, median_depth(evals))
}

/// A representative search depth for the game: the median of the per-position
/// depths, ignoring terminal positions (mate/stalemate) which return depth 0 or
/// none. Avoids a single fast-resolved position dragging a `min` down to 0.
fn median_depth(evals: &[RawEval]) -> Option<i32> {
    let mut depths: Vec<i32> = evals
        .iter()
        .filter_map(|eval| eval.depth)
        .filter(|depth| *depth > 0)
        .collect();

    if depths.is_empty() {
        return None;
    }

    depths.sort_unstable();

    Some(depths[depths.len() / 2])
}

/// Re-express a side-to-move eval in White's frame for reporting (preserves
/// mate distance rather than clamping). `white_to_move` is the side to move in
/// the position the eval describes.
fn white_pov_report(eval: &RawEval, white_to_move: bool) -> (Option<i32>, Option<i32>) {
    let sign = if white_to_move { 1 } else { -1 };

    match (eval.cp, eval.mate) {
        (_, Some(mate)) => (None, Some(mate * sign)),
        (Some(cp), _) => (Some(cp * sign), None),
        _ => (None, None),
    }
}

fn mean(values: &[f64]) -> f64 {
    if values.is_empty() {
        return 100.0;
    }

    let sum: f64 = values.iter().sum();

    (sum / values.len() as f64 * 10.0).round() / 10.0
}

fn mean_i32(values: &[i32]) -> i32 {
    if values.is_empty() {
        return 0;
    }

    let sum: i32 = values.iter().sum();

    sum / values.len() as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cp(cp: i32) -> RawEval {
        RawEval {
            cp: Some(cp),
            mate: None,
            depth: Some(20),
            best_move: Some("e2e4".to_string()),
            pv: vec!["e2e4".to_string(), "e7e5".to_string()],
        }
    }

    #[test]
    fn flags_a_black_blunder_when_white_eval_jumps() {
        // After 1.e4 the position is Black-to-move at -0.30 (i.e. White +0.30);
        // then a Black blunder leaves White-to-move at +9.00 (White winning).
        let evals = vec![cp(-30), cp(900)];
        let (moves, white, black, _) = analyze(&evals, &[], &[]);

        assert_eq!(moves.len(), 2);
        // Ply 2 is Black's move; White's win% jumped → blunder for Black.
        assert_eq!(moves[1].side, "black");
        assert_eq!(moves[1].judgment, Some("blunder"));
        assert_eq!(black.blunders, 1);
        assert_eq!(white.blunders, 0);
        assert!(black.accuracy < white.accuracy);
    }

    #[test]
    fn sound_moves_have_no_judgment_and_full_accuracy() {
        let evals = vec![cp(-20), cp(15), cp(-18), cp(12)];
        let (moves, white, black, _) = analyze(&evals, &[], &[]);

        assert!(moves.iter().all(|m| m.judgment.is_none()));
        assert!(white.accuracy > 95.0);
        assert!(black.accuracy > 95.0);
        assert_eq!(white.acpl, 0);
    }

    #[test]
    fn reports_white_pov_eval_and_side() {
        // Position after ply 1 is Black-to-move; a +50 stm eval there is
        // Black's view, so White's frame is -50.
        let evals = vec![RawEval {
            cp: Some(50),
            mate: None,
            depth: Some(18),
            best_move: None,
            pv: Vec::new(),
        }];
        let (moves, _, _, depth) = analyze(&evals, &[], &[]);

        assert_eq!(moves[0].side, "white");
        assert_eq!(moves[0].cp, Some(-50));
        assert_eq!(depth, Some(18));
    }

    #[test]
    fn echoes_sans_and_ucis_when_provided() {
        let evals = vec![cp(20), cp(-15)];
        let sans = vec!["e4".to_string(), "e5".to_string()];
        let ucis = vec!["e2e4".to_string(), "e7e5".to_string()];
        let (moves, _, _, _) = analyze(&evals, &sans, &ucis);

        assert_eq!(moves[0].san.as_deref(), Some("e4"));
        assert_eq!(moves[1].uci.as_deref(), Some("e7e5"));
        // Best move for ply 2 comes from the position before it (eval[0]).
        assert_eq!(moves[1].best_move.as_deref(), Some("e2e4"));
        assert!(moves[0].best_move.is_none());
    }

    #[test]
    fn a_move_carries_the_line_of_the_position_before_it() {
        let evals = vec![cp(20), cp(-15)];
        let (moves, _, _, _) = analyze(&evals, &[], &[]);

        assert!(moves[0].pv.is_none());
        assert_eq!(moves[1].pv.as_deref(), Some(&["e2e4".to_string(), "e7e5".to_string()][..]));
    }

    #[test]
    fn a_position_without_a_line_leaves_the_move_without_one() {
        let evals = vec![RawEval::default(), cp(-15)];
        let (moves, _, _, _) = analyze(&evals, &[], &[]);

        assert!(moves[1].pv.is_none());
    }

    #[test]
    fn empty_game_yields_full_accuracy() {
        let (moves, white, black, depth) = analyze(&[], &[], &[]);

        assert!(moves.is_empty());
        assert_eq!(white.accuracy, 100.0);
        assert_eq!(black.accuracy, 100.0);
        assert_eq!(depth, None);
    }
}
