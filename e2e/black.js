// The other player for a test that drives the real web client: black, over
// REST and raw STOMP, while the client under test plays white. Black posts a
// public free game, waits for somebody to take the white seat and then plays
// the scenario E2E_SCENARIO names:
//
//   first-game (the default): white e2e4 -> black e7e5, g1f3 -> b8c6,
//     f1c4 -> g8f6, white resigns -> black wins by resignation -> exit 0.
//   rematch: the first game, then two more rounds on the same board, and
//     every rematch swaps the colours (EG-501). White offers a rematch and
//     black accepts; round 2 seats this script at white, and it opens:
//     e2e4/e7e5, g1f3/b8c6, then it resigns; it offers the rematch and the
//     client accepts; round 3 has the colours back, e2e4/e7e5, and the client
//     resigns. Each player's wins go with them, so the score, white's first,
//     runs 0-1, then 1-0 as round 2 opens, 1-1, and 1-2.
//   takeback: e2e4/e7e5, white plays g1f3 and asks for it back, black grants
//     it; white plays d2d4 instead and black answers d7d5; white offers a
//     draw, black leaves it standing, and white resigns over it.
//   phone: the game screen at a phone's width (EG-565). e2e4/e7e5,
//     g1f3/b8c6; white offers a draw from the "…" menu and black leaves it
//     standing; white resigns over it from the phase button, offers a rematch
//     from the info bar once the result card is closed, and black accepts.
//     Round 2 seats this script at white: it opens e2e4, the client answers
//     e7e5 and black resigns -- 1-1.
//   crazyhouse: a crazyhouse game (EG-464). e2e4/d7d5, e4d5/d8d5 -- each side
//     now holds the pawn it took -- then white drops P@e3 and black answers
//     with its own drop, P@e4; both hands are empty again and black resigns.
//     Each drop's frame must carry it as scalachess writes it (u and s P@e3,
//     d true, no f) and the board with both hands in its FEN.
//
// Any other white move, any other ending, an error frame, nobody taking the
// seat within ACCEPT_TIMEOUT_MS or the whole run outliving TIMEOUT_MS exits
// non-zero, saying which step it was waiting for. A lobby nobody accepted is
// deleted on the way out, and black's waiting lobbies from an earlier run are
// deleted on the way in, so the client never finds a stale one.
//
// Locally, against scripts/e2e-stack.sh with the players from
// scripts/e2e-accounts.sh:
//
//   eval "$(scripts/e2e-accounts.sh)"
//   docker run --rm -i --network host -e HTTP_URL=http://localhost:18080 \
//     -e E2E_BLACK -e E2E_WHITE_NICKNAME -e E2E_SCENARIO=rematch \
//     grafana/k6:1.8.1 run --quiet - < e2e/black.js
//
// Environment: HTTP_URL (default http://localhost:18080), WS_URL (default:
// HTTP_URL as ws(s) + /ws/websocket), E2E_BLACK (`email:password`, required),
// E2E_SCENARIO (first-game, rematch, takeback, phone or crazyhouse), E2E_WHITE_NICKNAME
// (optional: when set, the player who sits down must be them), CLOCK_MS (the
// lobby clock, default 900000 — nothing may run out while the client compiles
// and plays), ACCEPT_TIMEOUT_MS (how long the lobby waits for white, default
// 900000 — a first debug compile of the web app can take ten minutes),
// TIMEOUT_MS (the whole run, default 1200000), POLL_MS (how often the lobby is
// asked whether it was accepted, default 1000).
//
// Self-contained on purpose, like e2e/rematch.js: the STOMP framing, login,
// parse and must/expect helpers are copies of the ones there (and in
// scripts/canary.js). Keep the three in step by hand.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail } from 'k6';

const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:18080').replace(/\/$/, '');
const WS_URL = __ENV.WS_URL || HTTP_URL.replace(/^http/, 'ws') + '/ws/websocket';
const ACCOUNT = (__ENV.E2E_BLACK || '').trim();
const WHITE_NICKNAME = (__ENV.E2E_WHITE_NICKNAME || '').trim();
const SCENARIO = (__ENV.E2E_SCENARIO || 'first-game').trim();
const CLOCK_MS = parseInt(__ENV.CLOCK_MS || '900000');
const ACCEPT_TIMEOUT_MS = parseInt(__ENV.ACCEPT_TIMEOUT_MS || '900000');
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '1200000');
const POLL_MS = parseInt(__ENV.POLL_MS || '1000');

const SCENARIOS = ['first-game', 'rematch', 'takeback', 'phone', 'crazyhouse'];
/** The variant black posts: the scenario's own, else a classic board. */
const VARIANTS = { crazyhouse: 'CRAZY_HOUSE' };
const START_FEN = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w';
const TERMINAL = ['FINISH', 'TIMEOUT', 'DRAW', 'RESIGN', 'FORFEIT', 'CANCEL'];

export const options = {
  scenarios: {
    black: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 60 + 's' },
  },
  // Every check must pass, or k6 exits non-zero: that is the whole contract.
  thresholds: { checks: ['rate==1'] },
};

const NUL = String.fromCharCode(0);

function say(msg) {
  console.log(new Date().toISOString() + ' black: ' + msg);
}

function frame(command, headers, body) {
  let f = command + '\n';
  for (const k in headers) f += k + ':' + headers[k] + '\n';
  return f + '\n' + (body || '') + NUL;
}

/** A check that ends the run when it fails: nothing after it makes sense. */
function must(cond, name, detail) {
  if (!check(cond, { [name]: () => cond })) {
    fail(name + (detail ? ' — ' + detail : ''));
  }
}

/** A check that records and goes on; the threshold fails the run at the end. */
function expect(cond, name) {
  return check(!!cond, { [name]: () => !!cond });
}

function authed(token) {
  return { headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token } };
}

function login(entry) {
  const colon = entry.indexOf(':');
  must(colon > 0, 'E2E_BLACK is email:password', entry ? entry.split(':')[0] : 'set E2E_BLACK');
  const email = entry.substring(0, colon);
  const res = http.post(HTTP_URL + '/auth/login',
    JSON.stringify({ username: email, password: entry.substring(colon + 1) }),
    { headers: { 'Content-Type': 'application/json' } });
  must(res.status === 200, 'login ' + email, 'HTTP ' + res.status + ' ' + res.body);
  return res.json('accessToken');
}

function nicknameOf(token) {
  const res = http.get(HTTP_URL + '/user/@me', authed(token));
  must(res.status === 200, 'GET /user/@me', 'HTTP ' + res.status);
  return res.json('nickname');
}

/** The account's id: its private error topic is /topic/user/{id}/game/errors. */
function idOf(token) {
  const res = http.get(HTTP_URL + '/user/@me', authed(token));
  must(res.status === 200, 'GET /user/@me (id)', 'HTTP ' + res.status);
  return res.json('id');
}

/** Parses one STOMP frame: command, headers, JSON body (or the raw text). */
function parse(raw) {
  const sep = raw.indexOf('\n\n');
  if (sep < 0) return { command: raw.split('\n')[0], headers: {}, body: null };
  const head = raw.substring(0, sep).split('\n');
  const headers = {};
  for (const line of head.slice(1)) {
    const i = line.indexOf(':');
    if (i > 0) headers[line.substring(0, i)] = line.substring(i + 1);
  }
  let body = raw.substring(sep + 2);
  const z = body.indexOf(NUL);
  if (z >= 0) body = body.substring(0, z);
  let parsed = null;
  try { parsed = JSON.parse(body); } catch (e) { parsed = body; }
  return { command: head[0], headers, body: parsed };
}

/** A full frame carries the lobby `l`; see e2e/rematch.js. */
function isFull(f) {
  return f.l !== undefined;
}

function isTerminal(f) {
  return TERMINAL.indexOf(f.s) >= 0;
}

function ending(f) {
  return f.s + ', ' + f.cr + ', winner ' + f.w + ', concluded by ' + f.cb;
}

/** The move that produced the frame's position, from `lm` or a full frame's `m`. */
function lastUci(f) {
  if (f.lm && f.lm.u) return f.lm.u;
  if (isFull(f) && f.m && f.hm > 0 && f.m[f.hm - 1]) return f.m[f.hm - 1].u;
  return null;
}

/** Black's own lobbies still waiting from an earlier run: the client must not find them. */
function sweepWaiting(token) {
  const res = http.get(HTTP_URL + '/lobby?status=WAIT&owner=@me&size=50', authed(token));
  must(res.status === 200, 'GET /lobby (my waiting lobbies)', 'HTTP ' + res.status + ' ' + res.body);
  const content = (res.json('page.content') || []);
  for (const lobby of content) {
    const del = http.del(HTTP_URL + '/lobby/' + lobby.id, null, authed(token));
    say('deleted a waiting lobby from an earlier run: ' + lobby.id + ' (HTTP ' + del.status + ')');
  }
}

/**
 * What the server must hold once a scenario is through: the game row
 * (round, plies, ending, score) and the rounds on record, each as
 * [status, winner, plies]. `offerGone` says the draw offer white resigned
 * over must have fallen with the resignation.
 */
const OUTCOMES = {
  'first-game': { rn: 1, hm: 6, w: 'BLACK', ws: 0, bs: 1, rounds: [['RESIGN', 'BLACK', 6]] },
  // Round 2 seats the client at black (EG-501), and this script, white, resigns it.
  rematch: { rn: 3, hm: 2, w: 'BLACK', ws: 1, bs: 2, rounds: [['RESIGN', 'BLACK', 6], ['RESIGN', 'BLACK', 4], ['RESIGN', 'BLACK', 2]] },
  takeback: { rn: 1, hm: 4, w: 'BLACK', ws: 0, bs: 1, rounds: [['RESIGN', 'BLACK', 4]], offerGone: true },
  // Round 2 seats the client at black, and this script, white, resigns it.
  phone: { rn: 2, hm: 2, w: 'BLACK', ws: 1, bs: 1, rounds: [['RESIGN', 'BLACK', 4], ['RESIGN', 'BLACK', 2]] },
  crazyhouse: { rn: 1, hm: 6, w: 'WHITE', ws: 1, bs: 0, rounds: [['RESIGN', 'WHITE', 6]] },
};

export default function () {
  must(SCENARIOS.indexOf(SCENARIO) >= 0, 'E2E_SCENARIO is one of ' + SCENARIOS.join(', '), 'got "' + SCENARIO + '"');

  const startedAt = Date.now();
  const token = login(ACCOUNT);
  const me = nicknameOf(token);
  const myId = idOf(token);
  say('signed in as ' + me + ' at ' + HTTP_URL + '; scenario ' + SCENARIO);

  sweepWaiting(token);

  const created = http.post(HTTP_URL + '/lobby', JSON.stringify({
    bet: 0, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: VARIANTS[SCENARIO] || 'CLASSIC',
    recordable: false, side: 'BLACK', type: 'PUBLIC',
  }), authed(token));
  must(created.status === 200 || created.status === 201, 'POST /lobby (public, black)', 'HTTP ' + created.status + ' ' + created.body);
  const gameId = created.json('id');
  must(!!gameId, 'lobby has an id');
  say('lobby ' + gameId + ' posted: public, ' + (VARIANTS[SCENARIO] || 'CLASSIC') + ', bet 0, ' + (CLOCK_MS / 60000) + '+0 min, black ' + me +
    '; waiting up to ' + (ACCEPT_TIMEOUT_MS / 1000) + ' s for white' + (WHITE_NICKNAME ? ' (' + WHITE_NICKNAME + ')' : ''));
  console.log('E2E_LOBBY_ID=' + gameId);

  let ws = null;
  let accepted = false;
  let whiteNickname = null;
  let finished = false;
  let settled = false;
  let socketClosed = false;
  let last = null;
  let at = 0;
  let pollTimer = 0;
  let safety = 0;
  let lastWaitLog = Date.now();
  const acceptDeadline = Date.now() + ACCEPT_TIMEOUT_MS;
  const problems = [];

  function send(destination, body) {
    ws.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  /** A move by its squares; a drop (`P@e4`) by its UCI alone, with no square to come from. */
  function move(uci, n) {
    if (uci.indexOf('@') > 0) {
      send('/app/game/' + gameId + '/move', { t: uci.substring(2), u: uci, tm: 0, n });
    } else {
      send('/app/game/' + gameId + '/move', { f: uci.substring(0, 2), t: uci.substring(2, 4), u: '', tm: 0, n });
    }
  }

  function interaction(a, i) {
    send('/app/game/' + gameId + '/interaction', { a, i });
  }

  /** The player under test: white in round 1, black in round 2 (EG-501). */
  function them() {
    return WHITE_NICKNAME || whiteNickname;
  }

  /**
   * This script's side in round [rn]: black in round 1, and every rematch
   * swaps the colours (EG-501).
   */
  function mySide(rn) {
    return rn % 2 === 1 ? 'BLACK' : 'WHITE';
  }

  function theirSide(rn) {
    return mySide(rn) === 'BLACK' ? 'WHITE' : 'BLACK';
  }

  function problem(msg) {
    problems.push(msg);
    finish();
  }

  // --- the steps ---------------------------------------------------------------
  //
  // A scenario is a list of steps, driven by the head step as in e2e/rematch.js:
  // a frame the head's `when` does not want is ignored (the snapshot arrives
  // once per subscriber, black's own move comes back as a frame of its own),
  // and a step's `run` returns a problem or nothing. `again` hands the same
  // frame on to the next step: the snapshot can already carry white's first
  // move when black subscribes late. Every `when` lets an ending through, so
  // a board that ends where the script expected a move fails by name rather
  // than by a stall.

  /** The snapshot on SUBSCRIBE: the board is open with the two players on it. */
  function snapshot() {
    return {
      name: 'the snapshot',
      when: (f) => isFull(f) && f.rn === 1,
      again: true,
      run: (f) => {
        expect(f.bp === me, 'snapshot: black is ' + me);
        expect(!WHITE_NICKNAME || f.wp === WHITE_NICKNAME, 'snapshot: white is ' + (WHITE_NICKNAME || 'anyone'));
        expect(f.l && f.l.t === CLOCK_MS && f.l.tl === 'LIMITED', 'snapshot: the lobby clock is the one posted');
        say('board open: ' + f.wp + ' (white) vs ' + f.bp + ' (black), status ' + f.s + ', ply ' + f.hm);
        return null;
      },
    };
  }

  /**
   * The client's [uci] at [ply] of round [rn], answered with [reply] — or
   * only noted, when the scenario leaves it unanswered; [then] follows it.
   */
  function theirMove(rn, ply, uci, reply, then) {
    const side = theirSide(rn).toLowerCase();
    return {
      name: side + '\'s ' + uci + ' (round ' + rn + ', ply ' + ply + ')',
      when: (f) => f.rn === rn && (f.hm >= ply || isTerminal(f)),
      run: (f) => {
        if (isTerminal(f)) {
          return 'the game ended (' + ending(f) + ') while ' + me + ' waited for ' + side + '\'s ' + uci;
        }
        const played = lastUci(f);
        if (f.hm !== ply || played !== uci) {
          return side + ' played ' + played + ' at ply ' + f.hm + '; the script expects ' + uci + ' at ply ' + ply;
        }
        if (reply) {
          say(side + ' played ' + uci + '; ' + me + ' answers ' + reply);
          move(reply, ply + 1);
        } else {
          say(side + ' played ' + uci + '; ' + me + ' leaves it unanswered');
        }
        if (then) then();
        return null;
      },
    };
  }

  /**
   * The client resigns round [rn] after [plies]: the frame that ends it, with
   * the score [ws]-[bs]. With `offerGone`, the draw offer it resigned over
   * must have fallen with it. [then] continues the scenario; without one the
   * run is over.
   */
  function theyResign(rn, plies, ws, bs, then, offerGone) {
    return {
      name: 'the client\'s resignation of round ' + rn,
      // This script's own last move comes first; only an ending, or a move
      // nobody scripted, is an answer.
      when: (f) => f.rn === rn && (isTerminal(f) || f.hm > plies),
      run: (f) => {
        if (!isTerminal(f)) {
          return them() + ' played ' + lastUci(f) + ' at ply ' + f.hm + ' instead of resigning';
        }
        say('the game ended: ' + ending(f) + ' (round ' + rn + ', score ' + f.ws + '-' + f.bs + ')');
        if (f.s !== 'RESIGN' || f.w !== mySide(rn) || f.cr !== 'RESIGNATION') {
          return 'expected ' + them() + ' to resign (RESIGN, winner ' + mySide(rn) + ', RESIGNATION), got ' + ending(f);
        }
        expect(f.cb === them(), 'round ' + rn + ': the resignation is ' + them() + '\'s');
        expect(f.hm === plies, 'round ' + rn + ': resigned after ' + plies + ' plies');
        expect(f.ws === ws && f.bs === bs, 'round ' + rn + ': the score is ' + ws + '-' + bs);
        if (offerGone) {
          expect(f.on == null, 'round ' + rn + ': the draw offer fell with the resignation');
        }
        if (then) then(); else finish();
        return null;
      },
    };
  }

  /** This script resigns round [rn] after [plies] — sent by an earlier step; this is the frame that ends it. */
  function weResigned(rn, plies, ws, bs, then) {
    return {
      name: me + '\'s resignation of round ' + rn,
      when: (f) => f.rn === rn && isTerminal(f),
      run: (f) => {
        say('the round ended: ' + ending(f) + ' (round ' + rn + ', score ' + f.ws + '-' + f.bs + ')');
        if (f.s !== 'RESIGN' || f.w !== theirSide(rn) || f.cr !== 'RESIGNATION') {
          return 'expected ' + me + '\'s resignation (RESIGN, winner ' + theirSide(rn) + ', RESIGNATION), got ' + ending(f);
        }
        expect(f.cb === me, 'round ' + rn + ': the resignation is ' + me + '\'s');
        expect(f.hm === plies, 'round ' + rn + ': resigned after ' + plies + ' plies');
        expect(f.ws === ws && f.bs === bs, 'round ' + rn + ': the score is ' + ws + '-' + bs);
        then();
        return null;
      },
    };
  }

  /** A rematch offered on the finished round [rn] by [who] (a function: the name is known late). */
  function rematchOffered(rn, who, then) {
    return {
      name: 'a rematch offer on round ' + rn,
      when: (f) => f.rn === rn && isFull(f) && f.ro === true,
      run: (f) => {
        say('rematch offered by ' + f.on + ' on round ' + rn);
        expect(f.on === who(), 'round ' + rn + ': the rematch is offered by ' + who());
        expect(isTerminal(f) && f.m.length === last.hm, 'round ' + rn + ': the finished board is still the same round');
        then();
        return null;
      },
    };
  }

  /**
   * Round [rn] opens: a full frame, a fresh board, nothing of the last ending,
   * the seats of the round — swapped by every rematch (EG-501) — and each
   * player's score beside them. [then] follows it: in a round this script
   * has white, its first move.
   */
  function roundStarted(rn, ws, bs, then) {
    return {
      name: 'round ' + rn + ' starting',
      when: (f) => f.rn === rn,
      run: (f) => {
        say('round ' + rn + ' started: status ' + f.s + ', ply ' + f.hm + ', score ' + f.ws + '-' + f.bs);
        expect(isFull(f), 'round ' + rn + ': the new round comes as a full frame');
        expect(f.s === 'START' && f.hm === 0 && f.fm === 1, 'round ' + rn + ': START, no plies');
        expect(isFull(f) && f.m.length === 0, 'round ' + rn + ': no moves carried over');
        expect(typeof f.f === 'string' && f.f.startsWith(START_FEN), 'round ' + rn + ': the start position');
        expect(f.w == null && f.cr == null && f.cb == null, 'round ' + rn + ': nothing of the last ending is left');
        expect(f.ro == null && f.on == null, 'round ' + rn + ': the offer is consumed');
        const white = mySide(rn) === 'WHITE' ? me : them();
        const black = mySide(rn) === 'WHITE' ? them() : me;
        expect(f.wp === white && f.bp === black, 'round ' + rn + ': ' + white + ' has white, ' + black + ' black');
        expect(f.c === 'WHITE', 'round ' + rn + ': white moves first');
        expect(f.ws === ws && f.bs === bs, 'round ' + rn + ': the score went with its players (' + ws + '-' + bs + ')');
        expect(f.wt === CLOCK_MS && f.bt === CLOCK_MS, 'round ' + rn + ': both clocks are full again');
        if (then) then();
        return null;
      },
    };
  }

  /** White asks for a takeback at [ply]; black grants it. */
  function takebackAsked(ply) {
    return {
      name: 'white\'s takeback request',
      when: (f) => isTerminal(f) || f.s === 'OFFER_REVERT_MOVE',
      run: (f) => {
        if (isTerminal(f)) {
          return 'the game ended (' + ending(f) + ') before white asked for a takeback';
        }
        say('white asks for a takeback at ply ' + f.hm + '; black grants it');
        expect(f.on === them(), 'takeback: the request is white\'s');
        expect(f.hm === ply, 'takeback: asked at ply ' + ply);
        interaction('CONFIRM', 'REVERT_MOVE');
        return null;
      },
    };
  }

  /** The takeback lands: one ply off the board, [uci] the last move again, white to move. */
  function takebackGranted(ply, uci) {
    return {
      name: 'the takeback',
      when: (f) => isTerminal(f) || f.s === 'REVERT_MOVE',
      run: (f) => {
        if (isTerminal(f)) {
          return 'the game ended (' + ending(f) + ') before the takeback landed';
        }
        say('the takeback landed: ply ' + f.hm + ', last move ' + lastUci(f) + ', ' + f.c + ' to move');
        expect(f.hm === ply && lastUci(f) === uci, 'takeback: the board is back at ply ' + ply + ' after ' + uci);
        expect(f.c === 'WHITE', 'takeback: white is to move again');
        expect(f.on == null, 'takeback: the request is consumed');
        return null;
      },
    };
  }

  /** White offers a draw at [ply]; black leaves it standing. */
  function drawOffered(ply) {
    return {
      name: 'white\'s draw offer',
      when: (f) => isTerminal(f) || f.s === 'OFFER_DRAW',
      run: (f) => {
        if (isTerminal(f)) {
          return 'the game ended (' + ending(f) + ') before white offered a draw';
        }
        say('white offers a draw at ply ' + f.hm + '; black leaves it standing');
        expect(f.on === them(), 'draw offer: the offer is white\'s');
        expect(f.hm === ply, 'draw offer: offered at ply ' + ply);
        return null;
      },
    };
  }

  /**
   * A drop's frame at [ply] of round [rn]: [uci] as scalachess writes it -- u
   * and s alike, d true, no f, t its square -- and the board, both hands
   * included, [fen]. [then] follows it.
   */
  function dropLanded(rn, ply, uci, fen, then) {
    return {
      name: 'the drop ' + uci + ' at ply ' + ply + ' of round ' + rn,
      when: (f) => f.rn === rn && (f.hm >= ply || isTerminal(f)),
      run: (f) => {
        if (isTerminal(f)) {
          return 'the game ended (' + ending(f) + ') while black waited for the drop ' + uci;
        }
        if (f.hm !== ply || lastUci(f) !== uci) {
          return lastUci(f) + ' was played at ply ' + f.hm + '; the script expects the drop ' + uci + ' at ply ' + ply;
        }
        const lm = f.lm || {};
        expect(lm.s === uci && lm.d === true && lm.f === undefined && lm.t === uci.substring(2),
          'drop ' + uci + ': framed as scalachess writes it (u and s ' + uci + ', d true, no f), got ' + JSON.stringify(lm));
        expect(f.f === fen, 'drop ' + uci + ': the board and both hands are ' + fen + ', got ' + f.f);
        then();
        return null;
      },
    };
  }

  const firstGame = [
    snapshot(),
    theirMove(1, 1, 'e2e4', 'e7e5'),
    theirMove(1, 3, 'g1f3', 'b8c6'),
    theirMove(1, 5, 'f1c4', 'g8f6'),
  ];

  const scenarios = {
    'first-game': () => firstGame.concat([
      theyResign(1, 6, 0, 1),
    ]),
    rematch: () => firstGame.concat([
      theyResign(1, 6, 0, 1, () => say('waiting for ' + them() + ' to offer a rematch')),
      rematchOffered(1, them, () => interaction('CONFIRM', 'REMATCH')),
      // Every rematch swaps the colours (EG-501): this script has white in
      // round 2, and its win of round 1 is now white's number.
      roundStarted(2, 1, 0, () => { say(me + ' has white in round 2 and opens with e2e4'); move('e2e4', 1); }),
      theirMove(2, 2, 'e7e5', 'g1f3'),
      theirMove(2, 4, 'b8c6', null, () => { say(me + ' resigns round 2'); interaction('OFFER', 'RESIGN'); }),
      weResigned(2, 4, 1, 1, () => { say(me + ' offers a rematch'); interaction('OFFER', 'REMATCH'); }),
      rematchOffered(2, () => me, () => say('waiting for ' + them() + ' to accept')),
      roundStarted(3, 1, 1),
      theirMove(3, 1, 'e2e4', 'e7e5'),
      theyResign(3, 2, 1, 2),
    ]),
    takeback: () => [
      snapshot(),
      theirMove(1, 1, 'e2e4', 'e7e5'),
      theirMove(1, 3, 'g1f3', null),
      takebackAsked(3),
      takebackGranted(2, 'e7e5'),
      theirMove(1, 3, 'd2d4', 'd7d5'),
      drawOffered(4),
      theyResign(1, 4, 0, 1, null, true),
    ],
    // Every action comes from the phone layout's own controls: the draw from
    // the "…" menu, the resignation from the phase button, the rematch from
    // the info bar's row once the result card is closed.
    phone: () => [
      snapshot(),
      theirMove(1, 1, 'e2e4', 'e7e5'),
      theirMove(1, 3, 'g1f3', 'b8c6'),
      drawOffered(4),
      theyResign(1, 4, 0, 1, () => say('waiting for ' + them() + ' to offer a rematch'), true),
      rematchOffered(1, them, () => interaction('CONFIRM', 'REMATCH')),
      roundStarted(2, 1, 0, () => { say(me + ' has white in round 2 and opens with e2e4'); move('e2e4', 1); }),
      theirMove(2, 2, 'e7e5', null, () => { say(me + ' resigns round 2'); interaction('OFFER', 'RESIGN'); }),
      weResigned(2, 2, 1, 1, () => finish()),
    ],
    crazyhouse: () => [
      snapshot(),
      theirMove(1, 1, 'e2e4', 'd7d5'),
      theirMove(1, 3, 'e4d5', 'd8d5'),
      dropLanded(1, 5, 'P@e3', 'rnb1kbnr/ppp1pppp/8/3q4/8/4P3/PPPP1PPP/RNBQKBNR/p b KQkq - 0 3', () => {
        say('white dropped P@e3; black answers with its own pawn, P@e4');
        move('P@e4', 6);
      }),
      dropLanded(1, 6, 'P@e4', 'rnb1kbnr/ppp1pppp/8/3q4/4p3/4P3/PPPP1PPP/RNBQKBNR/ w KQkq - 0 4', () => {
        say('black\'s drop landed, both hands empty; black resigns');
        interaction('OFFER', 'RESIGN');
      }),
      weResigned(1, 6, 1, 0, () => finish()),
    ],
  };

  const steps = scenarios[SCENARIO]();
  const outcome = OUTCOMES[SCENARIO];

  function drive(f) {
    if (finished || at >= steps.length) return;
    last = f;
    const step = steps[at];
    if (!step.when(f)) return;
    at++;
    const trouble = step.run(f);
    if (trouble) {
      problem('at "' + step.name + '": ' + trouble);
    } else if (step.again) {
      drive(f);
    }
  }

  function finish() {
    if (finished) return;
    finished = true;
    if (pollTimer) clearTimeout(pollTimer);
    if (safety) clearTimeout(safety);
    if (!accepted) {
      // Never leave a public lobby behind for the next run's client to find.
      const del = http.del(HTTP_URL + '/lobby/' + gameId, null, authed(token));
      say('deleted the unaccepted lobby ' + gameId + ' (HTTP ' + del.status + ')');
    } else if (problems.length > 0 && ws && last && !isTerminal(last)) {
      // A board that failed mid-game would stay open against the client;
      // end it from black's side, as e2e/rematch.js does.
      try {
        interaction('OFFER', (last.hm || 0) < 2 ? 'CANCEL_GAME' : 'RESIGN');
      } catch (e) {}
    }
    if (ws && !socketClosed) {
      try { ws.close(); } catch (e) { settle(); }
    } else {
      settle();
    }
  }

  function subscribe() {
    ws.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId }));
    ws.send(frame('SUBSCRIBE', { id: 'e', destination: '/topic/game/' + gameId + '/errors' }));
    // A refused command reaches only its sender, here (GR-INTER-02); the game's
    // own error topic is kept so a refusal published anywhere still fails the run.
    ws.send(frame('SUBSCRIBE', { id: 'u', destination: '/topic/user/' + myId + '/game/errors' }));
    say('subscribed to /topic/game/' + gameId);
  }

  /** The game row is written by the listener that follows the accept's commit. */
  function awaitGame(tries) {
    if (finished) return;
    const res = http.get(HTTP_URL + '/game/' + gameId);
    if (res.status === 200) {
      subscribe();
      return;
    }
    if (tries <= 0) {
      problem('the lobby was accepted but GET /game/' + gameId + ' still answers HTTP ' + res.status);
      return;
    }
    pollTimer = setTimeout(() => awaitGame(tries - 1), 250);
  }

  function pollAccept() {
    if (finished) return;
    const res = http.get(HTTP_URL + '/lobby/' + gameId, authed(token));
    if (res.status === 200) {
      const status = res.json('status');
      if (status === 'ACCEPTED') {
        accepted = true;
        whiteNickname = res.json('acceptedNickname');
        say('accepted by ' + whiteNickname + ' after ' + Math.round((Date.now() - startedAt) / 1000) + ' s');
        if (WHITE_NICKNAME && whiteNickname !== WHITE_NICKNAME) {
          problem('the white seat was taken by ' + whiteNickname + ', not ' + WHITE_NICKNAME);
          return;
        }
        awaitGame(80);
        return;
      }
      if (status !== 'WAIT') {
        problem('the lobby went ' + status + ' while waiting for white');
        return;
      }
    } else {
      say('GET /lobby/' + gameId + ': HTTP ' + res.status + ' (retrying)');
    }
    if (Date.now() >= acceptDeadline) {
      problem('nobody took the white seat within ACCEPT_TIMEOUT_MS=' + ACCEPT_TIMEOUT_MS);
      return;
    }
    if (Date.now() - lastWaitLog >= 30000) {
      lastWaitLog = Date.now();
      say('still waiting for white (' + Math.round((acceptDeadline - Date.now()) / 1000) + ' s left)');
    }
    pollTimer = setTimeout(pollAccept, POLL_MS);
  }

  // Connected from the start, so the lobby row shows its creator online the
  // way a person's would; the game topic waits for the accept, since a game
  // that does not exist yet answers a subscription with an error.
  ws = new WebSocket(WS_URL + '?token=' + token);
  ws.onopen = () => ws.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
  ws.onmessage = (e) => {
    const f = parse(e.data);
    if (f.command === 'CONNECTED') {
      say('STOMP connected');
      pollAccept();
    } else if (f.command === 'MESSAGE') {
      if ((f.headers.destination || '').endsWith('/errors')) {
        problem('error frame: ' + JSON.stringify(f.body));
      } else if (f.body && typeof f.body === 'object') {
        drive(f.body);
      }
    } else if (f.command === 'ERROR') {
      problem('STOMP ERROR: ' + JSON.stringify(f.headers) + ' ' + JSON.stringify(f.body));
    }
  };
  ws.onerror = (e) => problem('socket error: ' + JSON.stringify(e));
  ws.onclose = () => {
    socketClosed = true;
    if (!finished) problem('the socket closed before the game ended');
    settle();
  };

  safety = setTimeout(() => {
    problem('timed out after TIMEOUT_MS=' + TIMEOUT_MS + ', still waiting for ' +
      (accepted ? 'step "' + (at < steps.length ? steps[at].name : '(none)') + '"' : 'white to accept') +
      '; last frame: ' + JSON.stringify(last));
  }, Math.max(0, TIMEOUT_MS - (Date.now() - startedAt)));

  // Runs once the socket is closed; k6 keeps the iteration alive while it is open.
  function settle() {
    if (settled) return;
    settled = true;
    for (const p of problems) console.error(new Date().toISOString() + ' black: FAILED ' + p);
    expect(problems.length === 0, 'no error frames, no unexpected moves, no timeout');
    expect(at === steps.length, 'every step of the scenario fired (' + at + ' of ' + steps.length + ')');
    if (!accepted || problems.length > 0) return;

    // What the server keeps: the game row and the rounds on record.
    const game = http.get(HTTP_URL + '/game/' + gameId);
    const g = game.status === 200 ? game.json() : {};
    expect(game.status === 200 && g.s === 'RESIGN' && g.cr === 'RESIGNATION' && g.w === outcome.w && g.rn === outcome.rn && g.hm === outcome.hm,
      'GET /game/{id}: round ' + outcome.rn + ', RESIGN, ' + outcome.w + ' won by resignation, ' + outcome.hm + ' plies');
    expect(g.ws === outcome.ws && g.bs === outcome.bs, 'GET /game/{id}: the score is ' + outcome.ws + '-' + outcome.bs);
    if (outcome.offerGone) {
      expect(g.on == null, 'GET /game/{id}: no offer is left on the row');
    }

    const rounds = http.get(HTTP_URL + '/game/' + gameId + '/rounds');
    const r = rounds.status === 200 ? rounds.json() : [];
    expect(rounds.status === 200 && r.length === outcome.rounds.length, 'GET /game/{id}/rounds: ' + outcome.rounds.length + ' round(s)');
    outcome.rounds.forEach(([status, winner, plies], i) => {
      const round = r[i] || {};
      expect(round.number === i + 1 && round.status === status && round.winnerSide === winner && (round.moves || []).length === plies,
        'round ' + (i + 1) + ' on record: ' + status + ', ' + winner + ', ' + plies + ' plies');
    });

    say('game ' + gameId + ' ' + (g.wp || whiteNickname) + ' vs ' + me + ' -> ' + (g.s || 'HTTP ' + game.status) +
      ', winner ' + g.w + ', round ' + g.rn + ', score ' + g.ws + '-' + g.bs + ', ' + at + '/' + steps.length + ' steps, ' +
      Math.round((Date.now() - startedAt) / 1000) + ' s');
  }
}
