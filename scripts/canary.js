// The deploy canary: one scripted game between the two service accounts,
// through the same doors a player uses — login, lobby, STOMP over WebSocket,
// moves, a resignation, the frames back — against a running stack. Exits
// non-zero when anything along the way does not happen, so deploy.sh can roll
// back on it. Run it through scripts/canary.sh (k6 in Docker); by hand:
//
//   docker run --rm -i --network host -e HTTP_URL=http://localhost:8099 \
//     -e SERVICE_ACCOUNTS='a@x:pw,b@x:pw' grafana/k6 run --quiet - < scripts/canary.js
//
// Environment: HTTP_URL, WS_URL (default: HTTP_URL as ws(s) + /ws/websocket),
// SERVICE_ACCOUNTS (`email:password,email:password` — the backend's own
// variable) or TOKEN_A/TOKEN_B (access tokens taken before the maintenance
// wall went up; service accounts act behind it, but nobody logs in behind it),
// TIMEOUT_MS (default 45000).
//
// The STOMP framing and the hm-driven move loop follow loadtest/players.js.
// e2e/rematch.js and e2e/black.js carry copies of the framing and the login
// helpers (self-contained on purpose); keep them in step by hand.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail, sleep } from 'k6';

const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:8099').replace(/\/$/, '');
const WS_URL = __ENV.WS_URL || HTTP_URL.replace(/^http/, 'ws') + '/ws/websocket';
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '45000');
const ACCOUNTS = (__ENV.SERVICE_ACCOUNTS || '').split(',').map((s) => s.trim()).filter(Boolean);
const TOKENS = [__ENV.TOKEN_A, __ENV.TOKEN_B];

// White, black, white — then black resigns. Resigning needs PROGRESS, which
// the server enters on black's first move.
const MOVES = [['e2', 'e4'], ['e7', 'e5'], ['g1', 'f3']];

export const options = {
  scenarios: {
    canary: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 30 + 's' },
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

function json(res) {
  try { return res.json(); } catch (e) { return null; }
}

function authed(token) {
  return { headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token } };
}

function login(entry) {
  const colon = entry.indexOf(':');
  must(colon > 0, 'service account entry is email:password', entry.split(':')[0]);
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

/** Parses one STOMP frame: command, headers, JSON body (or null). */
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

export default function () {
  const tokens = TOKENS[0] && TOKENS[1]
    ? TOKENS
    : (must(ACCOUNTS.length >= 2, 'two service accounts configured', 'set SERVICE_ACCOUNTS or TOKEN_A/TOKEN_B'),
      [login(ACCOUNTS[0]), login(ACCOUNTS[1])]);

  const [white, black] = tokens;
  const blackNickname = nicknameOf(black);
  const whiteNickname = nicknameOf(white);
  const blackId = idOf(black);
  const whiteId = idOf(white);

  // A private, unstaked challenge: the only game a service account may post.
  const created = http.post(HTTP_URL + '/lobby', JSON.stringify({
    bet: 0, time: 180000, timeIncrement: 2000, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: 'CLASSIC',
    recordable: false, side: 'WHITE', type: 'CHALLENGE', nicknameToChallenge: blackNickname,
  }), authed(white));
  must(created.status === 200 || created.status === 201, 'POST /lobby (challenge)', 'HTTP ' + created.status + ' ' + created.body);
  const gameId = created.json('id');
  must(!!gameId, 'lobby has an id');

  let started = false;

  function cancelIfWaiting() {
    if (started) return;
    http.del(HTTP_URL + '/lobby/' + gameId, null, authed(white));
  }

  const accepted = http.put(HTTP_URL + '/lobby/' + gameId + '/accept', null, authed(black));
  if (accepted.status !== 200) cancelIfWaiting();
  must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status + ' ' + accepted.body);
  started = true;

  // The accept commits the lobby; the game row is written by the module
  // listener that follows, after the commit and on another thread. A client
  // learns of it from its own topic; here the REST read stands in — and its
  // latency is the event pipeline's, worth a line in the log.
  const acceptedAt = Date.now();
  let gameRes = http.get(HTTP_URL + '/game/' + gameId);
  for (let i = 0; i < 40 && gameRes.status !== 200; i++) {
    sleep(0.25);
    gameRes = http.get(HTTP_URL + '/game/' + gameId);
  }
  must(gameRes.status === 200, 'the game exists after the accept', 'HTTP ' + gameRes.status + ' after ' + (Date.now() - acceptedAt) + ' ms');
  console.log('canary: game ' + gameId + ' created ' + (Date.now() - acceptedAt) + ' ms after the accept');

  // --- the game itself, over two STOMP sessions -----------------------------
  const wsW = new WebSocket(WS_URL + '?token=' + white);
  const wsB = new WebSocket(WS_URL + '?token=' + black);

  let connected = 0;
  let lastSent = -1;        // index of the last ply sent; `hm` from a frame is the next one
  let resigned = false;
  let finished = false;
  let last = { hm: null, s: null, w: null };
  let problems = [];
  let safety = 0;

  function finish() {
    if (finished) return;
    finished = true;
    if (safety) clearTimeout(safety);
    // A run that failed mid-game leaves a board running between the two
    // accounts; best effort to end it so the next run starts clean — abort
    // while nothing has been played, resign once something has.
    if (problems.length > 0 && connected > 0) {
      try {
        send(wsW, '/app/game/' + gameId + '/interaction',
          (last.hm || 0) < 2 ? { a: 'OFFER', i: 'CANCEL_GAME' } : { a: 'OFFER', i: 'RESIGN' });
      } catch (e) {}
    }
    try { wsW.close(); } catch (e) {}
    try { wsB.close(); } catch (e) {}
  }

  function send(sock, destination, body) {
    sock.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  function drive(state) {
    if (finished || state.hm == null) return;
    last = { hm: state.hm, s: state.s, w: state.w };

    if (state.s === 'RESIGN') {
      check(state.w === 'WHITE', { 'white wins by resignation': () => state.w === 'WHITE' });
      finish();
      return;
    }

    if (state.hm < MOVES.length && state.hm > lastSent) {
      const mv = MOVES[state.hm];
      send(state.hm % 2 === 0 ? wsW : wsB, '/app/game/' + gameId + '/move',
        { f: mv[0], t: mv[1], u: '', tm: 0, n: state.hm + 1 });
      lastSent = state.hm;
    } else if (state.hm === MOVES.length && !resigned && state.s === 'PROGRESS') {
      resigned = true;
      send(wsB, '/app/game/' + gameId + '/interaction', { a: 'OFFER', i: 'RESIGN' });
    }
  }

  function wire(sock, name) {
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
        connected++;
      } else if (f.command === 'MESSAGE') {
        if ((f.headers.destination || '').endsWith('/errors')) {
          problems.push(name + ' got an error frame: ' + JSON.stringify(f.body));
          finish();
        } else if (f.body && typeof f.body === 'object') {
          // Both sockets hear every frame; the driver is idempotent by hm.
          if (name === 'white') drive(f.body);
        }
      } else if (f.command === 'ERROR') {
        problems.push(name + ' STOMP ERROR: ' + JSON.stringify(f.headers) + ' ' + JSON.stringify(f.body));
        finish();
      }
    };
    sock.onerror = (e) => { problems.push(name + ' socket error: ' + JSON.stringify(e)); finish(); };
  }

  wire(wsW, 'white');
  wire(wsB, 'black');

  safety = setTimeout(() => {
    if (finished) return;
    problems.push('timed out after ' + TIMEOUT_MS + ' ms; sockets connected: ' + connected +
      ', last frame: ' + JSON.stringify(last));
    finish();
  }, TIMEOUT_MS);

  // The event loop runs until both sockets are closed; the checks below land
  // once the second one has — k6 keeps the iteration alive while handles are
  // open. A socket the server drops early counts as closed too, and the
  // driver then times out on the other one.
  let closed = 0;
  wsW.onclose = () => { if (++closed === 2) settle(); };
  wsB.onclose = () => { if (++closed === 2) settle(); };

  let settled = false;
  function settle() {
    if (settled) return;
    settled = true;
    for (const p of problems) console.error('canary: ' + p);
    check(problems.length === 0, { 'no error frames, no timeout': () => problems.length === 0 });
    check(last.s === 'RESIGN', { 'game ended by resignation over STOMP': () => last.s === 'RESIGN' });

    // What the server keeps: the game is over, three plies, white won.
    const res = http.get(HTTP_URL + '/game/' + gameId);
    const game = json(res) || {};
    check(res.status === 200 && game.s === 'RESIGN' && game.hm === 3 && game.w === 'WHITE',
      { 'GET /game/{id} shows RESIGN after 3 plies, WHITE won': () => res.status === 200 && game.s === 'RESIGN' && game.hm === 3 && game.w === 'WHITE' });
    console.log('canary: game ' + gameId + ' ' + whiteNickname + ' vs ' + blackNickname + ' -> ' + (game.s || res.status) + ' hm=' + game.hm);
  }
}
