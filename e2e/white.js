// The other side of e2e/black.js: white, over REST and raw STOMP, playing what
// the web client plays in each of black's scenarios — so that black.js runs
// with no browser, and the two players can sit on two different servers (the
// replicas of scripts/e2e-cluster.sh). White finds black's waiting lobby
// (E2E_LOBBY_ID, or the newest public lobby black's nickname posted), takes
// the white seat and plays E2E_SCENARIO:
//
//   first-game (the default): e2e4, g1f3, f1c4 against black's e7e5, b8c6,
//     g8f6, then resigns.
//   rematch: the first game; white offers a rematch, black accepts; round 2
//     seats white at black (EG-501): it answers e2e4 with e7e5 and g1f3 with
//     b8c6, and black resigns; black offers the next rematch, white accepts
//     (naming the offer, `oid`); round 3, the colours back: e2e4, and white
//     resigns after black's e7e5.
//   takeback: e2e4, g1f3 — and asks for g1f3 back; black grants it; d2d4,
//     then a draw offer, and white resigns over it.
//   crazyhouse: e2e4, e4d5, the drop P@e3; black drops P@e4 and resigns.
//
// Every command names its round (`rn`), every answer its offer (`oid`), as a
// current client does (EG-478). Any other black move, any other ending, an
// error frame or the run outliving TIMEOUT_MS exits non-zero, naming the step.
// Then white reads the game and its rounds back from its own server.
//
// With scripts/e2e-cluster.sh, black on replica 2 and white on replica 1:
//
//   eval "$(scripts/e2e-cluster.sh env)"
//   eval "$(HTTP_URL=$TRAEFIK_URL scripts/e2e-accounts.sh)"
//   scripts/e2e-cluster.sh k6 e2e/black.js -e HTTP_URL=$REPLICA_2_URL -e E2E_BLACK \
//     -e E2E_WHITE_NICKNAME -e E2E_SCENARIO=rematch -e CLOCK_MS=600000 &
//   scripts/e2e-cluster.sh k6 e2e/white.js -e HTTP_URL=$REPLICA_1_URL -e E2E_WHITE \
//     -e E2E_BLACK_NICKNAME -e E2E_SCENARIO=rematch
//
// Environment: HTTP_URL (default http://localhost:18080), WS_URL (default:
// HTTP_URL as ws(s) + /ws/websocket), E2E_WHITE (`email:password`, required),
// E2E_BLACK_NICKNAME (required: whose lobby to take), E2E_LOBBY_ID (optional:
// that lobby, as black.js prints it), E2E_SCENARIO (as black.js), FIND_TIMEOUT_MS
// (how long to look for the lobby, default 60000), TIMEOUT_MS (the whole run,
// default 120000).
//
// Self-contained on purpose, like the other e2e scripts: the STOMP framing and
// the login/parse/must/expect helpers are copies of e2e/black.js's. Keep them
// in step by hand.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail, sleep } from 'k6';

const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:18080').replace(/\/$/, '');
const WS_URL = __ENV.WS_URL || HTTP_URL.replace(/^http/, 'ws') + '/ws/websocket';
const ACCOUNT = (__ENV.E2E_WHITE || '').trim();
const BLACK_NICKNAME = (__ENV.E2E_BLACK_NICKNAME || '').trim();
const LOBBY_ID = (__ENV.E2E_LOBBY_ID || '').trim();
const SCENARIO = (__ENV.E2E_SCENARIO || 'first-game').trim();
const FIND_TIMEOUT_MS = parseInt(__ENV.FIND_TIMEOUT_MS || '60000');
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '120000');

const SCENARIOS = ['first-game', 'rematch', 'takeback', 'crazyhouse'];
const TERMINAL = ['FINISH', 'TIMEOUT', 'DRAW', 'RESIGN', 'FORFEIT', 'CANCEL'];

export const options = {
  scenarios: {
    white: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil((TIMEOUT_MS + FIND_TIMEOUT_MS) / 1000) + 60 + 's' },
  },
  // Every check must pass, or k6 exits non-zero: that is the whole contract.
  thresholds: { checks: ['rate==1'] },
};

const NUL = String.fromCharCode(0);

function say(msg) {
  console.log(new Date().toISOString() + ' white: ' + msg);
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
  must(colon > 0, 'E2E_WHITE is email:password', entry ? entry.split(':')[0] : 'set E2E_WHITE');
  const email = entry.substring(0, colon);
  const res = http.post(HTTP_URL + '/auth/login',
    JSON.stringify({ username: email, password: entry.substring(colon + 1) }),
    { headers: { 'Content-Type': 'application/json' } });
  must(res.status === 200, 'login ' + email, 'HTTP ' + res.status + ' ' + res.body);
  return res.json('accessToken');
}

function me(token) {
  const res = http.get(HTTP_URL + '/user/@me', authed(token));
  must(res.status === 200, 'GET /user/@me', 'HTTP ' + res.status);
  return { id: res.json('id'), nickname: res.json('nickname') };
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

/** Black's lobby: the one named, or the newest waiting public lobby black posted. */
function findLobby(token) {
  if (LOBBY_ID) return LOBBY_ID;
  const deadline = Date.now() + FIND_TIMEOUT_MS;
  while (Date.now() < deadline) {
    const res = http.get(HTTP_URL + '/lobby?status=WAIT&size=50', authed(token));
    if (res.status === 200) {
      const mine = (res.json('page.content') || []).filter((l) => l.creatorNickname === BLACK_NICKNAME);
      if (mine.length > 0) return mine[0].id;
    }
    sleep(0.5);
  }
  return null;
}

/** What the server must hold afterwards: as e2e/black.js's OUTCOMES. */
const OUTCOMES = {
  'first-game': { rn: 1, hm: 6, w: 'BLACK', ws: 0, bs: 1, rounds: [['RESIGN', 'BLACK', 6]] },
  rematch: { rn: 3, hm: 2, w: 'BLACK', ws: 1, bs: 2, rounds: [['RESIGN', 'BLACK', 6], ['RESIGN', 'BLACK', 4], ['RESIGN', 'BLACK', 2]] },
  takeback: { rn: 1, hm: 4, w: 'BLACK', ws: 0, bs: 1, rounds: [['RESIGN', 'BLACK', 4]] },
  crazyhouse: { rn: 1, hm: 6, w: 'WHITE', ws: 1, bs: 0, rounds: [['RESIGN', 'WHITE', 6]] },
};

export default function () {
  must(SCENARIOS.indexOf(SCENARIO) >= 0, 'E2E_SCENARIO is one of ' + SCENARIOS.join(', '), 'got "' + SCENARIO + '"');
  must(!!BLACK_NICKNAME, 'E2E_BLACK_NICKNAME is set', 'whose lobby to take');

  const startedAt = Date.now();
  const token = login(ACCOUNT);
  const self = me(token);
  say('signed in as ' + self.nickname + ' at ' + HTTP_URL + '; scenario ' + SCENARIO);

  const gameId = findLobby(token);
  must(!!gameId, 'black\'s lobby found', BLACK_NICKNAME + ' posted nothing within ' + FIND_TIMEOUT_MS + ' ms');
  const accepted = http.put(HTTP_URL + '/lobby/' + gameId + '/accept', null, authed(token));
  must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status + ' ' + accepted.body);
  say('took the white seat of ' + gameId);

  // The game row is written by the listener that follows the accept's commit.
  let gameRes = http.get(HTTP_URL + '/game/' + gameId);
  for (let i = 0; i < 40 && gameRes.status !== 200; i++) {
    sleep(0.25);
    gameRes = http.get(HTTP_URL + '/game/' + gameId);
  }
  must(gameRes.status === 200, 'the game exists after the accept', 'HTTP ' + gameRes.status);

  let ws = null;
  let finished = false;
  let settled = false;
  let last = null;
  let at = 0;
  let safety = 0;
  const problems = [];

  function send(destination, body) {
    ws.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  function move(uci, n, rn) {
    if (uci.indexOf('@') > 0) {
      send('/app/game/' + gameId + '/move', { t: uci.substring(2), u: uci, tm: 0, n, rn });
    } else {
      send('/app/game/' + gameId + '/move', { f: uci.substring(0, 2), t: uci.substring(2, 4), u: '', tm: 0, n, rn });
    }
  }

  function interaction(a, i, rn, oid) {
    send('/app/game/' + gameId + '/interaction', oid ? { a, i, rn, oid } : { a, i, rn });
  }

  /** This script's side in round [rn]: white in round 1, swapped by every rematch (EG-501). */
  function mySide(rn) {
    return rn % 2 === 1 ? 'WHITE' : 'BLACK';
  }

  function problem(msg) {
    problems.push(msg);
    finish();
  }

  // --- the steps, head-matched one per frame as in e2e/black.js -----------------

  /** The snapshot, or round [rn]'s first frame: the seats, then [then]. */
  function opened(rn, then) {
    return {
      name: 'round ' + rn + ' open',
      when: (f) => f.rn === rn && isFull(f) && !isTerminal(f) && f.hm === 0,
      run: (f) => {
        const white = mySide(rn) === 'WHITE' ? self.nickname : BLACK_NICKNAME;
        expect(f.wp === white, 'round ' + rn + ': ' + white + ' has white');
        say('round ' + rn + ' open: ' + f.wp + ' (white) vs ' + f.bp + ' (black)');
        if (then) then();
        return null;
      },
    };
  }

  /** Black's [uci] at [ply] of round [rn], answered with [reply] (null: only noted); [then] follows. */
  function theirMove(rn, ply, uci, reply, then) {
    return {
      name: 'their ' + uci + ' (round ' + rn + ', ply ' + ply + ')',
      when: (f) => f.rn === rn && (f.hm >= ply || isTerminal(f)),
      run: (f) => {
        if (isTerminal(f)) return 'the game ended (' + ending(f) + ') while white waited for ' + uci;
        if (f.hm !== ply || lastUci(f) !== uci) {
          return lastUci(f) + ' was played at ply ' + f.hm + '; the script expects ' + uci + ' at ply ' + ply;
        }
        if (reply) move(reply, ply + 1, rn);
        if (then) then(f);
        return null;
      },
    };
  }

  /** Our own move's frame at [ply] of round [rn]; [then] follows. */
  function ourMove(rn, ply, uci, then) {
    return {
      name: 'our ' + uci + ' (round ' + rn + ', ply ' + ply + ')',
      when: (f) => f.rn === rn && (f.hm >= ply || isTerminal(f)),
      run: (f) => {
        if (isTerminal(f)) return 'the game ended (' + ending(f) + ') before ' + uci + ' landed';
        if (f.hm !== ply || lastUci(f) !== uci) return lastUci(f) + ' landed at ply ' + f.hm + ', not ' + uci;
        if (then) then(f);
        return null;
      },
    };
  }

  /** Round [rn] ends by resignation, [winner] winning, after [plies]; score [ws]-[bs]; [then] follows. */
  function resigned(rn, winner, plies, ws, bs, then) {
    return {
      name: 'the resignation of round ' + rn,
      when: (f) => f.rn === rn && (isTerminal(f) || f.hm > plies),
      run: (f) => {
        if (!isTerminal(f)) return lastUci(f) + ' was played at ply ' + f.hm + ' instead of a resignation';
        say('round ' + rn + ' ended: ' + ending(f) + ', score ' + f.ws + '-' + f.bs);
        if (f.s !== 'RESIGN' || f.w !== winner || f.cr !== 'RESIGNATION') return 'expected RESIGN, ' + winner + ', got ' + ending(f);
        expect(f.hm === plies, 'round ' + rn + ': resigned after ' + plies + ' plies');
        expect(f.ws === ws && f.bs === bs, 'round ' + rn + ': the score is ' + ws + '-' + bs);
        if (then) then(f); else finish();
        return null;
      },
    };
  }

  /** A rematch offered on round [rn] by [who]; [then] gets the frame (its `oid`). */
  function rematchOffered(rn, who, then) {
    return {
      name: 'a rematch offer on round ' + rn,
      when: (f) => f.rn === rn && isFull(f) && f.ro === true,
      run: (f) => {
        expect(f.on === who, 'round ' + rn + ': the rematch is offered by ' + who);
        expect(typeof f.oid === 'string' && f.oid.length > 0, 'round ' + rn + ': the offer has an id');
        then(f);
        return null;
      },
    };
  }

  /** A standing offer frame ([status]) after ply [ply]; [then] follows. */
  function offered(status, ply, then) {
    return {
      name: status + ' at ply ' + ply,
      when: (f) => isTerminal(f) || f.s === status,
      run: (f) => {
        if (isTerminal(f)) return 'the game ended (' + ending(f) + ') before ' + status;
        expect(f.hm === ply, status + ': at ply ' + ply);
        if (then) then(f);
        return null;
      },
    };
  }

  const firstGame = [
    opened(1, () => move('e2e4', 1, 1)),
    ourMove(1, 1, 'e2e4'),
    theirMove(1, 2, 'e7e5', 'g1f3'),
    ourMove(1, 3, 'g1f3'),
    theirMove(1, 4, 'b8c6', 'f1c4'),
    ourMove(1, 5, 'f1c4'),
    theirMove(1, 6, 'g8f6', null, () => interaction('OFFER', 'RESIGN', 1)),
  ];

  const scenarios = {
    'first-game': () => firstGame.concat([resigned(1, 'BLACK', 6, 0, 1)]),
    rematch: () => firstGame.concat([
      resigned(1, 'BLACK', 6, 0, 1, () => interaction('OFFER', 'REMATCH', 1)),
      rematchOffered(1, self.nickname, () => say('waiting for black to accept')),
      opened(2),
      theirMove(2, 1, 'e2e4', 'e7e5'),
      ourMove(2, 2, 'e7e5'),
      theirMove(2, 3, 'g1f3', 'b8c6'),
      ourMove(2, 4, 'b8c6'),
      resigned(2, 'BLACK', 4, 1, 1, () => say('waiting for black\'s rematch offer')),
      rematchOffered(2, BLACK_NICKNAME, (f) => interaction('CONFIRM', 'REMATCH', 2, f.oid)),
      opened(3, () => move('e2e4', 1, 3)),
      ourMove(3, 1, 'e2e4'),
      theirMove(3, 2, 'e7e5', null, () => interaction('OFFER', 'RESIGN', 3)),
      resigned(3, 'BLACK', 2, 1, 2),
    ]),
    takeback: () => [
      opened(1, () => move('e2e4', 1, 1)),
      ourMove(1, 1, 'e2e4'),
      theirMove(1, 2, 'e7e5', 'g1f3'),
      ourMove(1, 3, 'g1f3', () => interaction('OFFER', 'REVERT_MOVE', 1)),
      offered('OFFER_REVERT_MOVE', 3),
      {
        name: 'the takeback',
        when: (f) => isTerminal(f) || f.s === 'REVERT_MOVE',
        run: (f) => {
          if (isTerminal(f)) return 'the game ended (' + ending(f) + ') before the takeback landed';
          expect(f.hm === 2 && lastUci(f) === 'e7e5' && f.c === 'WHITE', 'takeback: back at ply 2, white to move');
          move('d2d4', 3, 1);
          return null;
        },
      },
      ourMove(1, 3, 'd2d4'),
      theirMove(1, 4, 'd7d5', null, () => interaction('OFFER', 'DRAW', 1)),
      offered('OFFER_DRAW', 4, () => interaction('OFFER', 'RESIGN', 1)),
      resigned(1, 'BLACK', 4, 0, 1),
    ],
    crazyhouse: () => [
      opened(1, () => move('e2e4', 1, 1)),
      ourMove(1, 1, 'e2e4'),
      theirMove(1, 2, 'd7d5', 'e4d5'),
      ourMove(1, 3, 'e4d5'),
      theirMove(1, 4, 'd8d5', 'P@e3'),
      ourMove(1, 5, 'P@e3'),
      theirMove(1, 6, 'P@e4'),
      resigned(1, 'WHITE', 6, 1, 0),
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
    if (trouble) problem('at "' + step.name + '": ' + trouble);
  }

  function finish() {
    if (finished) return;
    finished = true;
    if (safety) clearTimeout(safety);
    if (problems.length > 0 && ws && last && !isTerminal(last)) {
      try {
        interaction('OFFER', (last.hm || 0) < 2 ? 'CANCEL_GAME' : 'RESIGN', last.rn);
      } catch (e) {}
    }
    try { ws.close(); } catch (e) { settle(); }
  }

  ws = new WebSocket(WS_URL + '?token=' + token);
  ws.onopen = () => ws.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
  ws.onmessage = (e) => {
    const f = parse(e.data);
    if (f.command === 'CONNECTED') {
      ws.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId }));
      ws.send(frame('SUBSCRIBE', { id: 'e', destination: '/topic/game/' + gameId + '/errors' }));
      ws.send(frame('SUBSCRIBE', { id: 'u', destination: '/topic/user/' + self.id + '/game/errors' }));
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
    if (!finished) problems.push('the socket closed before the game ended');
    settle();
  };

  safety = setTimeout(() => {
    problem('timed out after TIMEOUT_MS=' + TIMEOUT_MS + ', still waiting for step "' +
      (at < steps.length ? steps[at].name : '(none)') + '"; last frame: ' + JSON.stringify(last));
  }, TIMEOUT_MS);

  // Runs once the socket is closed; k6 keeps the iteration alive while it is open.
  function settle() {
    if (settled) return;
    settled = true;
    for (const p of problems) console.error(new Date().toISOString() + ' white: FAILED ' + p);
    expect(problems.length === 0, 'no error frames, no unexpected moves, no timeout');
    expect(at === steps.length, 'every step of the scenario fired (' + at + ' of ' + steps.length + ')');
    if (problems.length > 0) return;

    const game = http.get(HTTP_URL + '/game/' + gameId);
    const g = game.status === 200 ? game.json() : {};
    expect(game.status === 200 && g.s === 'RESIGN' && g.w === outcome.w && g.rn === outcome.rn && g.hm === outcome.hm,
      'GET /game/{id}: round ' + outcome.rn + ', RESIGN, ' + outcome.w + ', ' + outcome.hm + ' plies');
    expect(g.ws === outcome.ws && g.bs === outcome.bs, 'GET /game/{id}: the score is ' + outcome.ws + '-' + outcome.bs);
    const rounds = http.get(HTTP_URL + '/game/' + gameId + '/rounds');
    const r = rounds.status === 200 ? rounds.json() : [];
    expect(rounds.status === 200 && r.length === outcome.rounds.length, 'GET /game/{id}/rounds: ' + outcome.rounds.length + ' round(s)');
    outcome.rounds.forEach(([status, winner, plies], i) => {
      const round = r[i] || {};
      expect(round.number === i + 1 && round.status === status && round.winnerSide === winner && (round.moves || []).length === plies,
        'round ' + (i + 1) + ' on record: ' + status + ', ' + winner + ', ' + plies + ' plies');
    });
    say('game ' + gameId + ' -> ' + (g.s || 'HTTP ' + game.status) + ', winner ' + g.w + ', round ' + g.rn +
      ', score ' + g.ws + '-' + g.bs + ', ' + at + '/' + steps.length + ' steps, ' + Math.round((Date.now() - startedAt) / 1000) + ' s');
  }
}
