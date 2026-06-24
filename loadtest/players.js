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
const MOVE_INTERVAL_MS = parseInt(__ENV.MOVE_INTERVAL_MS || '1500');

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
  let wReady = false, bReady = false, started = false, ply = 0, awaiting = false, lastSend = 0, done = false, safety = 0;

  function finish() {
    if (done) return;
    done = true;
    if (safety) clearTimeout(safety); // don't keep the VU alive to the safety deadline once we're done
    try { wsW.close(); } catch (e) {}
    try { wsB.close(); } catch (e) {}
  }

  // Confirmation-driven: send the next ply only after the broadcast confirming the
  // previous move arrives. Keeps white/black alternation correct under latency
  // (a fixed timer desyncs the moment a move takes longer than the interval).
  function sendPly() {
    if (ply >= MOVES.length) { finish(); return; }
    const mv = MOVES[ply];
    const sock = (ply % 2 === 0) ? wsW : wsB;
    sock.send(frame('SEND',
      { destination: '/app/game/' + gameId + '/move', 'content-type': 'application/json' },
      JSON.stringify({ f: mv[0], t: mv[1], u: '', tm: 0, n: ply + 1 })));
    movesSent.add(1);
    ply++;
    awaiting = true;
    lastSend = Date.now();
  }

  function maybeStart() {
    if (wReady && bReady && !started) {
      started = true;
      // Settle so the SUBSCRIBE-triggered initial state broadcasts arrive before
      // we start; they must not be mistaken for a move confirmation (awaiting is
      // still false until the first sendPly).
      setTimeout(sendPly, 700);
    }
  }

  function onGameState() {
    // A game-state broadcast after our move => advance. The 700ms settle before
    // the first ply already excludes the SUBSCRIBE-triggered initial broadcasts,
    // so don't time-debounce here (move confirmations can arrive in <100ms).
    if (awaiting) { awaiting = false; setTimeout(sendPly, 20); }
  }

  function wire(sock, onReady, driveProgress) {
    sock.onopen = () => sock.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
    sock.onmessage = (e) => {
      const d = e.data;
      if (d.indexOf('CONNECTED') === 0) onReady();
      else if (d.indexOf('MESSAGE') === 0) { if (driveProgress) onGameState(); }
      else if (d.indexOf('ERROR') === 0) { stompErrors.add(1); if (__ENV.DEBUG) console.log('ERR ' + d.substring(0, 400)); }
    };
    sock.onerror = () => {};
  }

  // Drive progression off the white socket only (one trigger per broadcast).
  wire(wsW, () => { wsW.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId })); wReady = true; maybeStart(); }, true);
  wire(wsB, () => { wsB.send(frame('SUBSCRIBE', { id: 'g', destination: '/topic/game/' + gameId })); bReady = true; maybeStart(); }, false);

  // Safety: end the iteration even if a move stalls (no confirmation).
  safety = setTimeout(finish, 90000);
}
