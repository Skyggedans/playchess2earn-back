// The protocol, end to end: one board between the two service accounts that
// is resigned, rematched with the colours swapped, played again and lost on
// the clock, then rematched once more, the colours back, and voided because
// white never makes a first move (EG-492) — over REST and raw STOMP, against a
// running stack. The class of defect this is for is "the second round on the
// same page": a score that does not follow the rounds or their players, a
// rematch that keeps the colours (EG-501) or leaves the last round's ending on
// the new board, a clock that does not run out, a round nobody plays that
// never ends, a late command from the round before acting on this one
// (EG-478: every command names its round `rn`, an accepted rematch the offer
// `oid` it accepts). `white` and `black` below name the two players by their
// seats in round 1: in round 2 `black` sits white and moves first. CI
// boots the real jar and runs this on every push
// (.github/workflows/tests.yml, job `e2e`); by hand, against the dev stack:
//
//   docker run --rm -i --network host -e HTTP_URL=http://localhost:8080 \
//     -e SERVICE_ACCOUNTS='a@x:pw,b@x:pw' grafana/k6:1.8.1 run --quiet - < e2e/rematch.js
//
// Environment: HTTP_URL, WS_URL (default: HTTP_URL as ws(s) + /ws/websocket),
// WHITE_URL / BLACK_URL (each player's server, default HTTP_URL — two replicas
// of scripts/e2e-cluster.sh's stack put the players on different JVMs; each
// player's socket goes to its own URL as ws(s) + /ws/websocket, or to
// WHITE_WS_URL / BLACK_WS_URL), SERVICE_ACCOUNTS (`email:password,email:password`),
// CLOCK_MS (the lobby clock, default 4000 — long enough that round 1 never runs
// out, short enough that round 2 does inside the run), SLACK_MS (how late the
// timeout frame may be, default 6000), FIRST_MOVE_MS (the server's GAME_FIRST_MOVE_TIMEOUT,
// default 30000; CI boots with 5 s), TIMEOUT_MS (the whole run, default 90000).
//
// Self-contained on purpose: the STOMP framing and the login/lobby helpers are
// the ones in scripts/canary.js, and a shared module would tie this file to the
// deploy gate's Docker invocation. e2e/black.js and e2e/long-game.js carry a
// third and a fourth copy of the framing and the login/parse/must/expect
// helpers; keep all four in step by hand.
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
const CLOCK_MS = parseInt(__ENV.CLOCK_MS || '4000');
const SLACK_MS = parseInt(__ENV.SLACK_MS || '6000');
const FIRST_MOVE_MS = parseInt(__ENV.FIRST_MOVE_MS || '30000');
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '90000');
const ACCOUNTS = (__ENV.SERVICE_ACCOUNTS || '').split(',').map((s) => s.trim()).filter(Boolean);

const START_FEN = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w';

export const options = {
  scenarios: {
    rematch: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 30 + 's' },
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

/**
 * A full frame — the snapshot on SUBSCRIBE and every REMATCH interaction —
 * carries the round's moves `m`, the lobby `l` and the nicknames `wp`/`bp`;
 * a short frame (moves, terminals) does not. The lobby is always mapped on
 * the full one, so its presence is the discriminator; `m` can be empty and
 * the nicknames can be null. Only full frames may be asked about `m`/`l`/`wp`.
 */
function isFull(f) {
  return f.l !== undefined;
}

export default function () {
  must(ACCOUNTS.length >= 2, 'two service accounts configured', 'set SERVICE_ACCOUNTS');

  const white = login(ACCOUNTS[0], WHITE_URL);
  const black = login(ACCOUNTS[1], BLACK_URL);
  const whiteNickname = nicknameOf(white, WHITE_URL);
  const blackNickname = nicknameOf(black, BLACK_URL);
  const whiteId = idOf(white, WHITE_URL);
  const blackId = idOf(black, BLACK_URL);

  // One clock for both rounds: CLOCK_MS is round 1's budget between frames as
  // much as round 2's way of ending.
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
  let clockStartedAt = 0;
  let round3StartedAt = 0;
  let last = null;
  let at = 0;
  let offerId = null;
  let firstOfferId = null;
  const problems = [];
  // Refusals the scenario provokes on purpose: one of these on a player's error
  // topic is the point, not a problem.
  const refusals = [];

  function send(sock, destination, body) {
    sock.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  // A current client names the round it is in (`rn`) on every command, and the
  // offer it answers (`oid`) on an accept or a decline.
  const move = (sock, from, to, n, rn) => () => send(sock, '/app/game/' + gameId + '/move', { f: from, t: to, u: '', tm: 0, n, rn });
  const interaction = (sock, a, i, names) => () =>
    send(sock, '/app/game/' + gameId + '/interaction', Object.assign({ a, i }, names));

  /**
   * The scenario, one step per frame. The head step's `when` decides whether
   * a frame is the one it waits for; then its `check`s run and its `do` sends
   * the next command. Head-matching is what makes repeated frames harmless —
   * the snapshot arrives once per subscribed socket, an evaluation frame
   * repeats a move's `hm` — and one step per frame is what keeps two sends
   * apart. Every step is keyed on a distinct (rn, hm, s), so each fires once.
   */
  const steps = [
    {
      name: 'r1/snapshot',
      when: (f) => isFull(f) && f.rn === 1 && f.s === 'START' && f.hm === 0,
      check: (f) => {
        expect(f.m.length === 0, 'r1/snapshot: no moves yet');
        expect(f.l.t === CLOCK_MS && f.l.tl === 'LIMITED', 'r1/snapshot: the lobby clock is the one asked for');
        expect(f.wp === whiteNickname && f.bp === blackNickname, 'r1/snapshot: white and black are the two service accounts');
        expect(f.wt === CLOCK_MS && f.bt === CLOCK_MS, 'r1/snapshot: both clocks are full');
        expect(f.ws === 0 && f.bs === 0, 'r1/snapshot: the score is nil-nil');
        // No clock runs yet, but white's first move is due (GR-CLOCK-08).
        expect(typeof f.fmd === 'number' && f.fmw === FIRST_MOVE_MS / 1000,
          'r1/snapshot: white\'s first move is due, and the frame says within what window');
      },
      do: () => move(wsW, 'e2', 'e4', 1, 1)(),
    },
    {
      name: 'r1/w-e2e4',
      when: (f) => f.rn === 1 && f.hm === 1,
      check: (f) => {
        expect(f.s === 'START' && f.c === 'BLACK', 'r1/w-e2e4: still START, black to move');
        expect(f.lm && f.lm.u === 'e2e4', 'r1/w-e2e4: the last move is e2e4');
        expect(typeof f.fmd === 'number', 'r1/w-e2e4: black\'s first move is due now');
      },
      do: () => move(wsB, 'e7', 'e5', 2, 1)(),
    },
    {
      name: 'r1/b-e7e5',
      when: (f) => f.rn === 1 && f.hm === 2,
      // Black's first move is what starts the clock, and ends the first-move deadline.
      check: (f) => {
        expect(f.s === 'PROGRESS' && f.c === 'WHITE', 'r1/b-e7e5: PROGRESS from black\'s first move, white to move');
        expect(f.fmd == null, 'r1/b-e7e5: no first move is due any more');
      },
      do: () => move(wsW, 'g1', 'f3', 3, 1)(),
    },
    {
      name: 'r1/w-g1f3',
      when: (f) => f.rn === 1 && f.hm === 3,
      check: (f) => expect(f.s === 'PROGRESS' && f.c === 'BLACK', 'r1/w-g1f3: PROGRESS, black to move'),
      do: () => interaction(wsB, 'OFFER', 'RESIGN', { rn: 1 })(),
    },
    {
      // TIMEOUT is accepted here so that a round 1 that outran CLOCK_MS fails
      // by name, not by a mute stall.
      name: 'r1/resign',
      when: (f) => f.s === 'RESIGN' || f.s === 'TIMEOUT',
      check: (f) => {
        expect(f.s === 'RESIGN', 'r1/resign: the round ended by resignation, not on the clock');
        expect(f.w === 'WHITE' && f.cr === 'RESIGNATION' && f.cb === blackNickname, 'r1/resign: white won, black resigned');
        expect(f.rn === 1 && f.hm === 3, 'r1/resign: round 1, three plies');
        expect(f.ws === 1 && f.bs === 0, 'r1/resign: the score is 1-0');
      },
      do: () => interaction(wsB, 'OFFER', 'REMATCH', { rn: 1 })(),
    },
    {
      name: 'r1/rematch-offered',
      when: (f) => isFull(f) && f.ro === true,
      check: (f) => {
        expect(f.on === blackNickname, 'r1/rematch-offered: black is the one offering');
        expect(f.rn === 1 && f.s === 'RESIGN' && f.m.length === 3, 'r1/rematch-offered: the finished board is still round 1');
        expect(f.ws === 1 && f.bs === 0, 'r1/rematch-offered: the score stands');
        expect(typeof f.oid === 'string' && f.oid.length > 0, 'r1/rematch-offered: the offer has an id');
        offerId = firstOfferId = f.oid;
      },
      do: () => interaction(wsW, 'CONFIRM', 'REMATCH', { oid: offerId, rn: 1 })(),
    },
    {
      name: 'r2/started',
      when: (f) => f.rn === 2,
      check: (f) => {
        expect(isFull(f), 'r2/started: the new round comes as a full frame');
        expect(f.s === 'START' && f.hm === 0 && f.fm === 1, 'r2/started: START, no plies');
        expect(isFull(f) && f.m.length === 0, 'r2/started: no moves carried over');
        expect(typeof f.f === 'string' && f.f.startsWith(START_FEN), 'r2/started: the start position');
        expect(f.w == null && f.cr == null && f.cb == null, 'r2/started: nothing of the last ending is left');
        expect(f.ro == null && f.on == null && f.oid == null, 'r2/started: the offer is consumed, its id with it');
        expect(f.wp === blackNickname && f.bp === whiteNickname, 'r2/started: the colours swapped, round 1\'s black has white');
        expect(isFull(f) && f.l.wp && f.l.wp.n === blackNickname && f.l.bp && f.l.bp.n === whiteNickname,
          'r2/started: the lobby seats them the same way');
        expect(f.c === 'WHITE' && typeof f.fmd === 'number', 'r2/started: the new white moves first, on the deadline');
        expect(f.ws === 0 && f.bs === 1, 'r2/started: the score went with its player, 0-1 as they sit now');
        expect(f.wt === CLOCK_MS && f.bt === CLOCK_MS, 'r2/started: both clocks are full again');
      },
      // Plies are numbered from 1 within a round.
      do: () => move(wsB, 'e2', 'e4', 1, 2)(),
    },
    {
      name: 'r2/w-e2e4',
      when: (f) => f.rn === 2 && f.hm === 1,
      check: (f) => expect(f.s === 'START' && f.c === 'BLACK', 'r2/w-e2e4: still START, black to move'),
      do: () => move(wsW, 'e7', 'e5', 2, 2)(),
    },
    {
      name: 'r2/b-e7e5',
      when: (f) => f.rn === 2 && f.hm === 2,
      check: (f) => {
        expect(f.s === 'PROGRESS' && f.c === 'WHITE', 'r2/b-e7e5: PROGRESS, white to move');
        expect(f.ws === 0 && f.bs === 1, 'r2/b-e7e5: the score is still 0-1');
      },
      // White's deadline is now + CLOCK_MS; nobody moves again. The
      // resignation round 1's black sent in round 1 arrives late, on a board
      // where a resignation is valid again: it names round 1, so it is refused
      // and round 2 goes on to its timeout (GR-INTER-18).
      do: () => {
        clockStartedAt = Date.now();
        refusals.push({ who: 'black', code: 'ROUND_MISMATCH', seen: false });
        interaction(wsB, 'OFFER', 'RESIGN', { rn: 1 })();
      },
    },
    {
      name: 'r2/timeout',
      when: (f) => f.s === 'TIMEOUT',
      check: (f) => {
        const waited = Date.now() - clockStartedAt;
        expect(f.w === 'BLACK' && f.cr === 'TIMEOUT', 'r2/timeout: white, round 1\'s black, lost on the clock');
        expect(f.wt === 0, 'r2/timeout: white\'s clock reads zero');
        expect(f.rn === 2 && f.hm === 2, 'r2/timeout: round 2, two plies');
        expect(f.ws === 0 && f.bs === 2, 'r2/timeout: the score is 0-2, both rounds won by round 1\'s white');
        expect(waited >= CLOCK_MS - 500 && waited <= CLOCK_MS + SLACK_MS,
          'r2/timeout: the clock ran out on time (' + waited + ' ms for a ' + CLOCK_MS + ' ms clock)');
      },
      do: () => interaction(wsB, 'OFFER', 'REMATCH', { rn: 2 })(),
    },
    {
      name: 'r2/rematch-offered',
      when: (f) => isFull(f) && f.rn === 2 && f.ro === true,
      check: (f) => {
        expect(f.on === blackNickname, 'r2/rematch-offered: round 1\'s black is the one offering');
        expect(typeof f.oid === 'string' && f.oid !== firstOfferId, 'r2/rematch-offered: a fresh offer, a fresh id');
        offerId = f.oid;
      },
      do: () => interaction(wsW, 'CONFIRM', 'REMATCH', { oid: offerId, rn: 2 })(),
    },
    {
      name: 'r3/started',
      when: (f) => f.rn === 3,
      check: (f) => {
        expect(isFull(f) && f.s === 'START' && f.hm === 0, 'r3/started: a fresh board');
        expect(f.wp === whiteNickname && f.bp === blackNickname, 'r3/started: the colours swapped back');
        expect(f.ws === 2 && f.bs === 0, 'r3/started: the score went back with its player, 2-0');
        expect(typeof f.fmd === 'number', 'r3/started: every round\'s first move is on the deadline');
      },
      // Nobody moves: white's first move is due within FIRST_MOVE_MS.
      do: () => { round3StartedAt = Date.now(); },
    },
    {
      // Any ending is accepted so that a round settled some other way fails
      // by name, not by a mute stall.
      name: 'r3/void',
      when: (f) => f.rn === 3 && ['CANCEL', 'TIMEOUT', 'FORFEIT', 'RESIGN', 'FINISH', 'DRAW'].indexOf(f.s) >= 0,
      check: (f) => {
        const waited = Date.now() - round3StartedAt;
        expect(f.s === 'CANCEL' && f.cr === 'NO_FIRST_MOVE', 'r3/void: voided for a first move never made');
        expect(f.cb === whiteNickname && f.w == null, 'r3/void: nobody won, and white is the one named');
        expect(f.ws === 2 && f.bs === 0, 'r3/void: nothing scored, still 2-0');
        expect(waited >= FIRST_MOVE_MS - 500 && waited <= FIRST_MOVE_MS + SLACK_MS,
          'r3/void: on time (' + waited + ' ms for a ' + FIRST_MOVE_MS + ' ms window)');
      },
      do: () => finish(),
    },
  ];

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
          const awaited = refusals.find((r) => !r.seen && r.who === name && f.body && f.body.code === r.code);
          if (awaited) {
            awaited.seen = true;
            return;
          }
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
    expect(refusals.length > 0 && refusals.every((r) => r.seen),
      'a late command from the round before was refused as ROUND_MISMATCH, to its sender alone');
    expect(at === steps.length, 'every step of the scenario fired (' + at + ' of ' + steps.length + ')');

    // What the server keeps: the match and its three rounds.
    const game = http.get(WHITE_URL + '/game/' + gameId);
    const g = game.status === 200 ? game.json() : {};
    expect(game.status === 200 && g.rn === 3 && g.s === 'CANCEL' && g.cr === 'NO_FIRST_MOVE' && g.cb === whiteNickname && g.hm === 0,
      'GET /game/{id}: round 3, voided for white\'s first move, no plies');
    expect(g.ws === 2 && g.bs === 0, 'GET /game/{id}: the score is 2-0');
    expect(g.fmd == null, 'GET /game/{id}: no first move is due on a voided board');

    const rounds = http.get(WHITE_URL + '/game/' + gameId + '/rounds');
    const r = rounds.status === 200 ? rounds.json() : [];
    expect(rounds.status === 200 && r.length === 3, 'GET /game/{id}/rounds: three rounds');
    const r1 = r[0] || {};
    const r2 = r[1] || {};
    const r3 = r[2] || {};
    expect(r1.number === 1 && r1.status === 'RESIGN' && r1.winnerSide === 'WHITE' && r1.conclusionReason === 'RESIGNATION' && (r1.moves || []).length === 3,
      'round 1 on record: RESIGN, white, by resignation, three moves');
    expect(r2.number === 2 && r2.status === 'TIMEOUT' && r2.winnerSide === 'BLACK' && r2.conclusionReason === 'TIMEOUT' && (r2.moves || []).length === 2,
      'round 2 on record: TIMEOUT, black, two moves');
    expect(r3.number === 3 && r3.status === 'CANCEL' && r3.conclusionReason === 'NO_FIRST_MOVE' && r3.concludedBy === whiteNickname && (r3.moves || []).length === 0,
      'round 3 on record: CANCEL, no first move from white, no moves');
    expect(r1.whitePlayerNickname === whiteNickname && r2.whitePlayerNickname === blackNickname && r3.whitePlayerNickname === whiteNickname &&
      r1.blackPlayerNickname === blackNickname && r2.blackPlayerNickname === whiteNickname && r3.blackPlayerNickname === blackNickname,
      'every round on record with the seats it was played in');

    console.log('e2e: game ' + gameId + ' ' + whiteNickname + ' vs ' + blackNickname +
      ' -> ' + (g.s || game.status) + ' rn=' + g.rn + ' ' + g.ws + '-' + g.bs + ', ' + at + '/' + steps.length + ' steps');
  }
}
