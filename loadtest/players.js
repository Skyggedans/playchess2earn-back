// Authenticated player load test — exercises the game write path (move ->
// saveGame, timer ZSET, running-games RLock, position-eval executor, broadcast).
//
// Each VU drives ONE seeded game: logs in both players, opens both WebSocket/STOMP
// sockets, subscribes to the game topic, and replays a fixed legal opening,
// alternating sockets per ply. Requires the games + players to be seeded first
// (see loadtest/seed_games.sql / the load-test setup). Run alongside the Grafana
// "PC2E — Scaling" dashboard to watch the write path under concurrency.
//
//   docker run --rm -i --network host --ulimit nofile=65535:65535 \
//     -e GAMES=100 grafana/k6 run - < loadtest/players.js
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { Counter } from 'k6/metrics';

const HTTP_URL = __ENV.HTTP_URL || 'http://localhost:8099';
const WS_URL = __ENV.WS_URL || 'ws://localhost:8099/ws/websocket';
const GAMES = parseInt(__ENV.GAMES || '50');
const PASSWORD = __ENV.PASSWORD || 'loadtest';
// Watchdog interval: how long without progress before re-syncing a game from REST.
const WATCHDOG_MS = parseInt(__ENV.WATCHDOG_MS || '2500');

// Symmetric, all-legal-from-start opening (Four Knights-ish), no captures/castling.
// Even ply = white socket, odd ply = black socket.
const MOVES = [
  ['e2', 'e4'], ['e7', 'e5'],
  ['g1', 'f3'], ['b8', 'c6'],
  ['b1', 'c3'], ['g8', 'f6'],
  ['f1', 'b5'], ['f8', 'b4'],
  ['d2', 'd3'], ['d7', 'd6'],
  ['c1', 'g5'], ['c8', 'g4'],
];

const movesSent = new Counter('game_moves_sent');
const loginFailures = new Counter('login_failures');
const stompErrors = new Counter('stomp_error_frames');

export const options = {
  scenarios: {
    players: { executor: 'per-vu-iterations', vus: GAMES, iterations: 1, maxDuration: '3m' },
  },
};

const NUL = String.fromCharCode(0);
function frame(command, headers, body) {
  let f = command + '\n';
  for (const k in headers) f += k + ':' + headers[k] + '\n';
  return f + '\n' + (body || '') + NUL;
}

function login(email) {
  const res = http.post(HTTP_URL + '/auth/login', JSON.stringify({ username: email, password: PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } });
  if (res.status !== 200) { loginFailures.add(1); return null; }
  return res.json('accessToken');
}

export default function () {
  const i = __VU; // 1..GAMES
  const gameId = 'lg' + String(i).padStart(6, '0');
  const wToken = login('lgw' + i + '@load.local');
  const bToken = login('lgb' + i + '@load.local');
  if (!wToken || !bToken) return;

  const wsW = new WebSocket(WS_URL + '?token=' + wToken);
  const wsB = new WebSocket(WS_URL + '?token=' + bToken);
  let wReady = false, bReady = false, lastSent = -1, done = false, safety = 0, watchdog = 0;

  function finish() {
    if (done) return;
    done = true;
    if (safety) clearTimeout(safety);
    if (watchdog) clearTimeout(watchdog);
    try { wsW.close(); } catch (e) {}
    try { wsB.close(); } catch (e) {}
  }

  // State-driven: `hm` (applied half-moves, from the broadcast or REST) IS the
  // index of the next ply to send. Idempotent (lastSent guards duplicate
  // broadcasts) and self-correcting (any later state snapshot re-syncs us), so a
  // missed/duplicated broadcast can't desync or stall the game.
  function driveTo(hm) {
    if (done || hm == null) return;
    if (hm >= MOVES.length) { finish(); return; }
    if (hm > lastSent) {
      const mv = MOVES[hm];
      const sock = (hm % 2 === 0) ? wsW : wsB;
      sock.send(frame('SEND',
        { destination: '/app/game/' + gameId + '/move', 'content-type': 'application/json' },
        JSON.stringify({ f: mv[0], t: mv[1], u: '', tm: 0, n: hm + 1 })));
      movesSent.add(1);
      lastSent = hm;
    }
  }

  function hmOf(stompFrameStr) {
    const sep = stompFrameStr.indexOf('\n\n');
    if (sep < 0) return null;
    let body = stompFrameStr.substring(sep + 2);
    const z = body.indexOf(NUL); // STOMP frames end with a NUL byte; JSON.parse rejects it
    if (z >= 0) body = body.substring(0, z);
    try { return JSON.parse(body).hm; } catch (e) { return null; }
  }

  // Watchdog: only polls REST when no progress happened since it was armed (a
  // lost broadcast), then re-syncs from the authoritative game state. Costs
  // nothing while moves are flowing.
  function arm() {
    if (done) return;
    const snapshot = lastSent;
    watchdog = setTimeout(() => {
      if (done) return;
      if (lastSent === snapshot) {
        const r = http.get(HTTP_URL + '/game/' + gameId);
        if (r.status === 200) driveTo(r.json('hm'));
      }
      arm();
    }, WATCHDOG_MS);
  }

  function wire(sock, onReady, drive) {
    sock.onopen = () => sock.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
    sock.onmessage = (e) => {
      const d = e.data;
      if (d.indexOf('CONNECTED') === 0) onReady();
      else if (drive && d.indexOf('MESSAGE') === 0) driveTo(hmOf(d));
      else if (d.indexOf('ERROR') === 0) { stompErrors.add(1); if (__ENV.DEBUG) console.log('ERR ' + d.substring(0, 300)); }
    };
    sock.onerror = () => {};
  }

  // Drive off the white socket's broadcasts (the SUBSCRIBE-triggered initial
  // state with hm=0 kicks off ply 0); the watchdog covers any lost broadcast.
  wire(wsW, () => { wsW.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId })); wReady = true; if (wReady && bReady) arm(); }, true);
  wire(wsB, () => { wsB.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId })); bReady = true; if (wReady && bReady) arm(); }, false);

  // Safety: end the iteration even if a game can't make progress at all.
  safety = setTimeout(finish, 120000);
}
