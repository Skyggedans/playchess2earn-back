// A real game played to its end — Kasparov - Topalov, Wijk aan Zee 1999, 44
// moves, 87 plies — over REST and raw STOMP, against a running stack (EG-500).
// The class of defect this is for is the one a scenario of three moves cannot
// reach: a record that outgrows its column. Every move writes the game's whole
// SAN list into `games.sans` and the round's `game_rounds.sans`; both were
// varchar(255), so the move that took the list past 255 characters — the 62nd
// ply here, 31...Kxa3 — failed on save, and the game could not go on. Then
// black resigns, and the record is read back: the round's 87 moves and the
// PGN export, whose movetext IS `game_rounds.sans`. CI boots the real jar and
// runs this on every push, after e2e/rematch.js (.github/workflows/tests.yml,
// job `e2e`); by hand, against the dev stack:
//
//   docker run --rm -i --network host -e HTTP_URL=http://localhost:8080 \
//     -e SERVICE_ACCOUNTS='a@x:pw,b@x:pw' grafana/k6:1.8.1 run --quiet - < e2e/long-game.js
//
// Environment: HTTP_URL, WS_URL (default: HTTP_URL as ws(s) + /ws/websocket),
// WHITE_URL / BLACK_URL (each player's server, default HTTP_URL; the socket
// follows as ws(s) + /ws/websocket, or WHITE_WS_URL / BLACK_WS_URL — as in
// e2e/rematch.js, for the two replicas of scripts/e2e-cluster.sh),
// SERVICE_ACCOUNTS (`email:password,email:password`), CLOCK_MS (the lobby
// clock, default 600000 — the game is played as fast as the frames arrive, and
// nothing here is about the clock), TIMEOUT_MS (the whole run, default 90000).
//
// Self-contained on purpose, like e2e/rematch.js: the STOMP framing and the
// login/parse/must/expect helpers are copies of the ones there, in
// scripts/canary.js and in e2e/black.js; keep all four in step by hand.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail, sleep } from 'k6';

const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:8080').replace(/\/$/, '');
const WS_URL = __ENV.WS_URL || HTTP_URL.replace(/^http/, 'ws') + '/ws/websocket';
const WHITE_URL = (__ENV.WHITE_URL || HTTP_URL).replace(/\/$/, '');
const BLACK_URL = (__ENV.BLACK_URL || HTTP_URL).replace(/\/$/, '');
const wsUrlOf = (url, own) => own || (url === HTTP_URL ? WS_URL : url.replace(/^http/, 'ws') + '/ws/websocket');
const WHITE_WS_URL = wsUrlOf(WHITE_URL, __ENV.WHITE_WS_URL);
const BLACK_WS_URL = wsUrlOf(BLACK_URL, __ENV.BLACK_WS_URL);
const CLOCK_MS = parseInt(__ENV.CLOCK_MS || '600000');
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '90000');
const ACCOUNTS = (__ENV.SERVICE_ACCOUNTS || '').split(',').map((s) => s.trim()).filter(Boolean);

// The game, ply by ply, as the client sends it (from and to; castling is the
// king's two-square step, which the server records as e1a1 — king takes
// rook) and as the server must record it (SAN). Checked with python-chess:
// every move legal, 87 plies, the SAN list 366 characters, past 255 at the
// 62nd ply.
const UCI = (
  'e2e4 d7d6 d2d4 g8f6 b1c3 g7g6 c1e3 f8g7 d1d2 c7c6 f2f3 b7b5 g1e2 b8d7 e3h6 g7h6 d2h6 c8b7 a2a3 e7e5 ' +
  'e1c1 d8e7 c1b1 a7a6 e2c1 e8c8 c1b3 e5d4 d1d4 c6c5 d4d1 d7b6 g2g3 c8b8 b3a5 b7a8 f1h3 d6d5 h6f4 b8a7 ' +
  'h1e1 d5d4 c3d5 b6d5 e4d5 e7d6 d1d4 c5d4 e1e7 a7b6 f4d4 b6a5 b2b4 a5a4 d4c3 d6d5 e7a7 a8b7 a7b7 d5c4 ' +
  'c3f6 a4a3 f6a6 a3b4 c2c3 b4c3 a6a1 c3d2 a1b2 d2d1 h3f1 d8d2 b7d7 d2d7 f1c4 b5c4 b2h8 d7d3 h8a8 c4c3 ' +
  'a8a4 d1e1 f3f4 f7f5 b1c1 d3d2 a4a7'
).split(' ');
const SANS =
  'e4 d6 d4 Nf6 Nc3 g6 Be3 Bg7 Qd2 c6 f3 b5 Nge2 Nbd7 Bh6 Bxh6 Qxh6 Bb7 a3 e5 ' +
  'O-O-O Qe7 Kb1 a6 Nc1 O-O-O Nb3 exd4 Rxd4 c5 Rd1 Nb6 g3 Kb8 Na5 Ba8 Bh3 d5 ' +
  'Qf4+ Ka7 Rhe1 d4 Nd5 Nbxd5 exd5 Qd6 Rxd4 cxd4 Re7+ Kb6 Qxd4+ Kxa5 b4+ Ka4 ' +
  'Qc3 Qxd5 Ra7 Bb7 Rxb7 Qc4 Qxf6 Kxa3 Qxa6+ Kxb4 c3+ Kxc3 Qa1+ Kd2 Qb2+ Kd1 ' +
  'Bf1 Rd2 Rd7 Rxd7 Bxc4 bxc4 Qxh8 Rd3 Qa8 c3 Qa4+ Ke1 f4 f5 Kc1 Rd2 Qa7';
const SAN = SANS.split(' ');
const PLIES = UCI.length;

export const options = {
  scenarios: {
    'long-game': { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 30 + 's' },
  },
  // Every check must pass, or k6 exits non-zero: that is the whole contract.
  thresholds: { checks: ['rate==1'] },
};

const NUL = String.fromCharCode(0);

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

function login(entry, url) {
  const colon = entry.indexOf(':');
  must(colon > 0, 'service account entry is email:password', entry.split(':')[0]);
  const email = entry.substring(0, colon);
  const res = http.post(url + '/auth/login',
    JSON.stringify({ username: email, password: entry.substring(colon + 1) }),
    { headers: { 'Content-Type': 'application/json' } });
  must(res.status === 200, 'login ' + email, 'HTTP ' + res.status + ' ' + res.body);
  return res.json('accessToken');
}

function nicknameOf(token, url) {
  const res = http.get(url + '/user/@me', authed(token));
  must(res.status === 200, 'GET /user/@me', 'HTTP ' + res.status);
  return res.json('nickname');
}

/** The account's id: its private error topic is /topic/user/{id}/game/errors. */
function idOf(token, url) {
  const res = http.get(url + '/user/@me', authed(token));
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

/** A full frame carries the lobby `l`; a short one (moves, terminals) does not. */
function isFull(f) {
  return f.l !== undefined;
}

export default function () {
  must(ACCOUNTS.length >= 2, 'two service accounts configured', 'set SERVICE_ACCOUNTS');

  const white = login(ACCOUNTS[0], WHITE_URL);
  const black = login(ACCOUNTS[1], BLACK_URL);
  const blackNickname = nicknameOf(black, BLACK_URL);
  const whiteId = idOf(white, WHITE_URL);
  const blackId = idOf(black, BLACK_URL);

  const created = http.post(WHITE_URL + '/lobby', JSON.stringify({
    bet: 0, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: 'CLASSIC',
    recordable: false, side: 'WHITE', type: 'CHALLENGE', nicknameToChallenge: blackNickname,
  }), authed(white));
  must(created.status === 200 || created.status === 201, 'POST /lobby (challenge)', 'HTTP ' + created.status + ' ' + created.body);
  const gameId = created.json('id');
  must(!!gameId, 'lobby has an id');

  const accepted = http.put(BLACK_URL + '/lobby/' + gameId + '/accept', null, authed(black));
  if (accepted.status !== 200) {
    // A waiting challenge from white to black blocks the next run.
    http.del(WHITE_URL + '/lobby/' + gameId, null, authed(white));
  }
  must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status + ' ' + accepted.body);

  // The game row is written by the listener that follows the accept's commit.
  let gameRes = http.get(BLACK_URL + '/game/' + gameId);
  for (let i = 0; i < 40 && gameRes.status !== 200; i++) {
    sleep(0.25);
    gameRes = http.get(BLACK_URL + '/game/' + gameId);
  }
  must(gameRes.status === 200, 'the game exists after the accept', 'HTTP ' + gameRes.status);

  // --- the board, over two STOMP sessions ------------------------------------
  let wsW = null;
  let wsB = null;
  let finished = false;
  let last = null;
  let at = 0;
  const problems = [];

  function send(sock, destination, body) {
    sock.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  /** Ply `n` (1-based), by the side whose turn it is. */
  function play(n) {
    const uci = UCI[n - 1];
    send(n % 2 === 1 ? wsW : wsB, '/app/game/' + gameId + '/move',
      { f: uci.substring(0, 2), t: uci.substring(2, 4), u: '', tm: 0, n, rn: 1 });
  }

  /**
   * One step per ply, consumed one per frame from the head as in
   * e2e/rematch.js: the frame that shows ply n-1 on the board sends ply n.
   * The plies are keyed on `hm`, so a repeated frame cannot send one twice.
   */
  const steps = [
    {
      name: 'snapshot',
      when: (f) => isFull(f) && f.rn === 1 && f.s === 'START' && f.hm === 0,
      check: (f) => expect(f.m.length === 0, 'snapshot: no moves yet'),
      do: () => play(1),
    },
  ];

  for (let n = 1; n <= PLIES; n++) {
    steps.push({
      name: 'ply ' + n + ' (' + SAN[n - 1] + ')',
      when: (f) => f.rn === 1 && f.hm === n,
      check: (f) => {
        // Only the failures are named one by one; 87 passing checks per run
        // would drown the summary.
        if (!(f.lm && f.lm.s === SAN[n - 1])) expect(false, 'ply ' + n + ': the last move is ' + SAN[n - 1]);
        if (f.s !== (n === 1 ? 'START' : 'PROGRESS')) expect(false, 'ply ' + n + ': the board is still being played');
      },
      do: () => (n < PLIES ? play(n + 1) : send(wsB, '/app/game/' + gameId + '/interaction', { a: 'OFFER', i: 'RESIGN', rn: 1 })),
    });
  }

  steps.push({
    name: 'resign',
    when: (f) => ['RESIGN', 'TIMEOUT', 'FINISH', 'DRAW', 'CANCEL', 'FORFEIT'].indexOf(f.s) >= 0,
    check: (f) => {
      expect(f.s === 'RESIGN' && f.w === 'WHITE' && f.cr === 'RESIGNATION', 'resign: black resigned after 44.Qa7');
      expect(f.rn === 1 && f.hm === PLIES, 'resign: all ' + PLIES + ' plies on the board');
    },
    do: () => finish(),
  });

  let safety = 0;

  function finish() {
    if (finished) return;
    finished = true;
    if (safety) clearTimeout(safety);
    // A run that failed mid-board leaves it running between the two accounts;
    // best effort to end it so the next run starts clean.
    if (problems.length > 0 && wsW && at > 0 && at < steps.length) {
      try {
        send(wsW, '/app/game/' + gameId + '/interaction',
          (last && last.hm || 0) < 2 ? { a: 'OFFER', i: 'CANCEL_GAME' } : { a: 'OFFER', i: 'RESIGN' });
      } catch (e) {}
    }
    try { wsW && wsW.close(); } catch (e) {}
    try { wsB && wsB.close(); } catch (e) {}
  }

  function drive(f) {
    if (finished || at >= steps.length) return;
    last = f;
    const step = steps[at];
    if (!step.when(f)) return;
    step.check(f);
    at++;
    step.do();
  }

  function wire(sock, name, onConnected) {
    sock.onopen = () => sock.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
    sock.onmessage = (e) => {
      const f = parse(e.data);
      if (f.command === 'CONNECTED') {
        sock.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId }));
        sock.send(frame('SUBSCRIBE', { id: 'e', destination: '/topic/game/' + gameId + '/errors' }));
        // A refused command reaches only its sender (GR-INTER-02).
        sock.send(frame('SUBSCRIBE', {
          id: 'u',
          destination: '/topic/user/' + (name === 'white' ? whiteId : blackId) + '/game/errors',
        }));
        if (onConnected) onConnected();
      } else if (f.command === 'MESSAGE') {
        if ((f.headers.destination || '').endsWith('/errors')) {
          problems.push(name + ' got an error frame: ' + JSON.stringify(f.body));
          finish();
        } else if (name === 'white' && f.body && typeof f.body === 'object') {
          drive(f.body);
        }
      } else if (f.command === 'ERROR') {
        problems.push(name + ' STOMP ERROR: ' + JSON.stringify(f.headers) + ' ' + JSON.stringify(f.body));
        finish();
      }
    };
    sock.onerror = (e) => { problems.push(name + ' socket error: ' + JSON.stringify(e)); finish(); };
  }

  let closed = 0;
  const onClose = () => { if (++closed === 2) settle(); };

  // Black first, so it can answer by the time white's snapshot starts the
  // driver; white is opened from black's CONNECTED.
  wsB = new WebSocket(BLACK_WS_URL + '?token=' + black);
  wsB.onclose = onClose;
  wire(wsB, 'black', () => {
    wsW = new WebSocket(WHITE_WS_URL + '?token=' + white);
    wsW.onclose = onClose;
    wire(wsW, 'white', null);
  });

  safety = setTimeout(() => {
    if (finished) return;
    problems.push('timed out after ' + TIMEOUT_MS + ' ms, still waiting for step "' +
      (at < steps.length ? steps[at].name : '(none)') + '"; last frame: ' + JSON.stringify(last));
    finish();
  }, TIMEOUT_MS);

  let settled = false;

  // Runs once both sockets are closed; k6 keeps the iteration alive while
  // handles are open.
  function settle() {
    if (settled) return;
    settled = true;
    for (const p of problems) console.error('e2e: ' + p);
    expect(problems.length === 0, 'no error frames, no STOMP errors, no timeout');
    expect(at === steps.length, 'every step of the scenario fired (' + at + ' of ' + steps.length + ')');

    // What the server keeps: the round's moves, from the moves table...
    const rounds = http.get(WHITE_URL + '/game/' + gameId + '/rounds');
    const r1 = (rounds.status === 200 ? rounds.json() : [])[0] || {};
    expect(r1.status === 'RESIGN' && r1.winnerSide === 'WHITE' && (r1.moves || []).map((m) => m.s).join(' ') === SANS,
      'GET /game/{id}/rounds: round 1, RESIGN, white, the ' + PLIES + ' moves in order');

    // ...and the record itself: the PGN's movetext is game_rounds.sans as stored.
    const pgn = http.post(WHITE_URL + '/game/pgn', JSON.stringify({ gameIds: [gameId] }), authed(white));
    expect(pgn.status === 200 && pgn.body.indexOf('\n\n' + SANS + ' 1-0\n') >= 0,
      'POST /game/pgn: the movetext is the whole game, 44.Qa7 and 1-0 included');

    console.log('e2e: game ' + gameId + ' -> ' + (r1.status || rounds.status) + ', ' +
      (r1.moves || []).length + ' moves, ' + at + '/' + steps.length + ' steps');
  }
}
