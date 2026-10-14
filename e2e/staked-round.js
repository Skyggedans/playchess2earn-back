// One staked round, settled for real: white posts a $10 challenge to black,
// black joins, 1.e4 e5, and LOSER resigns. With money enforced the round is
// escrowed and settled on the ledger (`game_rounds.settled = true`), which is
// what a fair-play refund needs before it will pay anything — so this is the
// game scripts/e2e-fairplay.sh opens its engine case about.
//
// Run it through scripts/e2e-fairplay.sh, which boots nothing itself: the
// stack must already run with E2E_MONEY_ENFORCE=true and both players must be
// registered (scripts/e2e-accounts.sh) and funded (scripts/e2e-fund.sh). By
// hand, against that stack:
//
//   docker run --rm -i --network host -e HTTP_URL=http://localhost:18080 \
//     -e E2E_WHITE -e E2E_BLACK -e LOSER=black grafana/k6:1.8.1 run --quiet - < e2e/staked-round.js
//
// Environment: HTTP_URL (default http://localhost:18080), WS_URL (default:
// HTTP_URL as ws(s) + /ws/websocket), E2E_WHITE and E2E_BLACK (`email:password`,
// required), LOSER (`white` or `black`, required — who resigns), TIMEOUT_MS
// (the whole run, default 60000). Prints `E2E_GAME_ID=<id>`.
//
// Self-contained on purpose, like e2e/staked-rematch.js, e2e/rematch.js and
// e2e/black.js: the STOMP framing and the login/parse/must/expect helpers are
// copies of theirs (and of scripts/canary.js). Keep them in step by hand.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail, sleep } from 'k6';

const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:18080').replace(/\/$/, '');
const WS_URL = __ENV.WS_URL || HTTP_URL.replace(/^http/, 'ws') + '/ws/websocket';
const WHITE = (__ENV.E2E_WHITE || '').trim();
const BLACK = (__ENV.E2E_BLACK || '').trim();
const LOSER = (__ENV.LOSER || '').trim();
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '60000');

const STAKE = 10;
const CLOCK_MS = 300000;

export const options = {
  scenarios: {
    round: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 30 + 's' },
  },
  // Every check must pass, or k6 exits non-zero: that is the whole contract.
  thresholds: { checks: ['rate==1'] },
};

const NUL = String.fromCharCode(0);

function say(msg) {
  console.log(new Date().toISOString() + ' staked-round: ' + msg);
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

function login(entry, name) {
  const colon = entry.indexOf(':');
  must(colon > 0, name + ' is email:password', entry ? entry.split(':')[0] : 'set E2E_WHITE and E2E_BLACK');
  const email = entry.substring(0, colon);
  const res = http.post(HTTP_URL + '/auth/login',
    JSON.stringify({ username: email, password: entry.substring(colon + 1) }),
    { headers: { 'Content-Type': 'application/json' } });
  must(res.status === 200, 'login ' + email, 'HTTP ' + res.status + ' ' + res.body);
  return res.json('accessToken');
}

function profileOf(token) {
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

export default function () {
  must(LOSER === 'white' || LOSER === 'black', 'LOSER is white or black', 'got "' + LOSER + '"');
  const winnerSide = LOSER === 'white' ? 'BLACK' : 'WHITE';

  const whiteToken = login(WHITE, 'E2E_WHITE');
  const blackToken = login(BLACK, 'E2E_BLACK');
  const white = profileOf(whiteToken);
  const black = profileOf(blackToken);

  const created = http.post(HTTP_URL + '/lobby', JSON.stringify({
    bet: STAKE, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: 'CLASSIC',
    // A staked board must be recorded; nothing here dials LiveKit.
    recordable: true, side: 'WHITE', type: 'CHALLENGE', nicknameToChallenge: black.nickname,
  }), authed(whiteToken));
  must(created.status === 200 || created.status === 201, 'POST /lobby (a $' + STAKE + ' challenge)', 'HTTP ' + created.status + ' ' + created.body);
  const gameId = created.json('id');
  console.log('E2E_GAME_ID=' + gameId);

  const accepted = http.put(HTTP_URL + '/lobby/' + gameId + '/accept', null, authed(blackToken));
  if (accepted.status !== 200) http.del(HTTP_URL + '/lobby/' + gameId, null, authed(whiteToken));
  must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status + ' ' + accepted.body);

  let gameRes = http.get(HTTP_URL + '/game/' + gameId);
  for (let i = 0; i < 40 && gameRes.status !== 200; i++) {
    sleep(0.25);
    gameRes = http.get(HTTP_URL + '/game/' + gameId);
  }
  must(gameRes.status === 200, 'the game exists after the accept', 'HTTP ' + gameRes.status);

  // --- the board, over two STOMP sessions -----------------------------------
  let wsW = null;
  let wsB = null;
  let finished = false;
  let last = null;
  let at = 0;
  let safety = 0;
  const problems = [];

  function send(sock, destination, body) {
    sock.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  const move = (sock, uci, n) => send(sock, '/app/game/' + gameId + '/move', { f: uci.substring(0, 2), t: uci.substring(2, 4), u: '', tm: 0, n });
  const interaction = (sock, a, i) => send(sock, '/app/game/' + gameId + '/interaction', { a, i });

  // START is not resignable (GameStatus.RESIGNABLE): two plies first.
  const steps = [
    {
      name: 'snapshot',
      when: (f) => isFull(f) && f.rn === 1 && f.s === 'START' && f.hm === 0,
      check: (f) => expect(f.wp === white.nickname && f.bp === black.nickname, 'white and black are the two players'),
      do: () => move(wsW, 'e2e4', 1),
    },
    {
      name: 'e2e4',
      when: (f) => f.rn === 1 && f.hm === 1,
      do: () => move(wsB, 'e7e5', 2),
    },
    {
      name: 'e7e5',
      when: (f) => f.rn === 1 && f.hm === 2,
      do: () => interaction(LOSER === 'white' ? wsW : wsB, 'OFFER', 'RESIGN'),
    },
    {
      name: 'resigned',
      when: (f) => f.rn === 1 && f.s === 'RESIGN',
      check: (f) => expect(f.w === winnerSide && f.cr === 'RESIGNATION', LOSER + ' resigned, ' + winnerSide + ' won'),
      do: () => finish(),
    },
  ];

  function problem(msg) {
    problems.push(msg);
    finish();
  }

  function drive(f) {
    if (finished || at >= steps.length) return;
    last = f;
    const step = steps[at];
    if (!step.when(f)) return;
    if (step.check) step.check(f);
    at++;
    step.do();
  }

  function finish() {
    if (finished) return;
    finished = true;
    if (safety) clearTimeout(safety);
    try { wsW && wsW.close(); } catch (e) {}
    try { wsB && wsB.close(); } catch (e) {}
  }

  function wire(sock, name, userId, onConnected) {
    sock.onopen = () => sock.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
    sock.onmessage = (e) => {
      const f = parse(e.data);
      if (f.command === 'CONNECTED') {
        sock.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId }));
        sock.send(frame('SUBSCRIBE', { id: 'e', destination: '/topic/game/' + gameId + '/errors' }));
        sock.send(frame('SUBSCRIBE', { id: 'u', destination: '/topic/user/' + userId + '/game/errors' }));
        if (onConnected) onConnected();
      } else if (f.command === 'MESSAGE') {
        const destination = f.headers.destination || '';
        if (destination.endsWith('/errors')) {
          problem(name + ' got an error on ' + destination + ': ' + JSON.stringify(f.body));
        } else if (name === 'white' && f.body && typeof f.body === 'object') {
          drive(f.body);
        }
      } else if (f.command === 'ERROR') {
        problem(name + ' STOMP ERROR: ' + JSON.stringify(f.headers) + ' ' + JSON.stringify(f.body));
      }
    };
    sock.onerror = (e) => problem(name + ' socket error: ' + JSON.stringify(e));
  }

  let closed = 0;
  const onClose = () => { if (++closed === 2) settle(); };

  // Black first, so it can answer by the time white's snapshot starts the driver.
  wsB = new WebSocket(WS_URL + '?token=' + blackToken);
  wsB.onclose = onClose;
  wire(wsB, 'black', black.id, () => {
    wsW = new WebSocket(WS_URL + '?token=' + whiteToken);
    wsW.onclose = onClose;
    wire(wsW, 'white', white.id, null);
  });

  safety = setTimeout(() => {
    if (finished) return;
    problem('timed out after ' + TIMEOUT_MS + ' ms, still waiting for step "' +
      (at < steps.length ? steps[at].name : '(none)') + '"; last frame: ' + JSON.stringify(last));
  }, TIMEOUT_MS);

  let settled = false;

  // Runs once both sockets are closed; k6 keeps the iteration alive while handles are open.
  function settle() {
    if (settled) return;
    settled = true;
    for (const p of problems) console.error('staked-round: FAILED ' + p);
    expect(problems.length === 0, 'no error frames, no STOMP errors, no timeout');
    expect(at === steps.length, 'every step fired (' + at + ' of ' + steps.length + ')');

    const game = http.get(HTTP_URL + '/game/' + gameId);
    const g = game.status === 200 ? game.json() : {};
    expect(game.status === 200 && g.s === 'RESIGN' && g.w === winnerSide, 'GET /game/{id}: RESIGN, ' + winnerSide + ' won');
    say('game ' + gameId + ' -> ' + (g.s || game.status) + ', ' + winnerSide + ' won, ' + at + '/' + steps.length + ' steps');
  }
}
