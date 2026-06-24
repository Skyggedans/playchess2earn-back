// WebSocket/STOMP fan-out load test — the "game + N spectators" scaling scenario.
//
// Drives many concurrent spectator connections that subscribe to public topics
// (no auth needed): the home-page live-games feed (/topic/games/live, broadcast
// every ~5s) and optionally one game board (/topic/game/{id}). Measures WS
// connection capacity and broadcast fan-out — watch alongside the Grafana
// "PC2E — Scaling" dashboard (executor queues, Hikari, JVM, heap).
//
// Run (no host install needed):
//   docker run --rm -i --network host \
//     -e VUS=300 -e WS_URL=ws://localhost:8099/ws/websocket -e GAME_ID=<id> \
//     grafana/k6 run - < loadtest/spectators.js
//
// Spring's SockJS endpoint exposes a raw-websocket transport at /ws/websocket
// that takes STOMP frames directly (no SockJS envelope), which is what this hits.
import ws from 'k6/ws';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const WS_URL = __ENV.WS_URL || 'ws://localhost:8099/ws/websocket';
const GAME_ID = __ENV.GAME_ID || '';
const HOLD_S = parseInt(__ENV.HOLD_S || '30');
const VUS = parseInt(__ENV.VUS || '200');

const stompMessages = new Counter('stomp_messages_received');
const stompConnected = new Counter('stomp_connected');

export const options = {
  scenarios: {
    spectators: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '30s', target: VUS },
        { duration: '1m', target: VUS },
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    ws_connecting: ['p(95)<1000'],
    stomp_connected: ['count>0'],
  },
};

const NUL = String.fromCharCode(0);

function frame(command, headers, body) {
  let f = command + '\n';
  for (const k in headers) f += k + ':' + headers[k] + '\n';
  return f + '\n' + (body || '') + NUL;
}

export default function () {
  const res = ws.connect(WS_URL, {}, function (socket) {
    socket.on('open', function () {
      socket.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }, ''));
    });

    socket.on('message', function (msg) {
      if (msg.indexOf('CONNECTED') === 0) {
        stompConnected.add(1);
        socket.send(frame('SUBSCRIBE', { id: 'sub-live', destination: '/topic/games/live' }, ''));
        if (GAME_ID) {
          socket.send(frame('SUBSCRIBE', { id: 'sub-game', destination: '/topic/game/' + GAME_ID }, ''));
        }
      } else if (msg.indexOf('MESSAGE') === 0) {
        stompMessages.add(1);
      }
    });

    socket.setTimeout(function () { socket.close(); }, HOLD_S * 1000);
  });

  check(res, { 'ws handshake 101': function (r) { return r && r.status === 101; } });
}
