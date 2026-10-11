// What only the production topology can get wrong: two pc2e replicas, the
// STOMP relay through Artemis, no affinity between a player and a replica —
// run against scripts/e2e-cluster.sh's stack, players pinned to replicas by
// container name (WHITE_URL / BLACK_URL), k6 inside the project network. Each
// CLUSTER_SCENARIO puts one cross-replica path under load and prints what it
// saw; the database side (a ledger row, a rating, a notification exactly
// once) is checked by the caller afterwards, from the `CLUSTER_GAME=<id>` lines.
//
//   accept-race       black accepts on its replica; white subscribes to the game
//                     on the other at once — before the asynchronous listener
//                     wrote the row — and again when its own topics announce it
//   timeout           a staked board per pair, white's clock runs out
//   late-move         a staked board per pair; white's clock runs out and white
//                     moves LATE_MS after it all the same: lost on time, never
//                     played (EG-516). HOLD_CLAIM=1 is the caller's: it holds
//                     the sweep's claim on each game from the mark on
//                     (`disrupt-on-mark <log> claim`), as a replica that died
//                     holding it would
//   stale-clock       a board per pair; white plays 2.Nf3 STALE_THINK_MS after
//                     black's reply, and the caller (`disrupt-on-mark <log>
//                     stale-clock`) puts back the clock Redis had before it --
//                     the payload's own bytes -- and indexes it due at once,
//                     as a replica that died between the commit and Redis
//                     leaves it: white must not lose on time, and black, on
//                     move with time left, replies (EG-518); CLOCK_MS 20000
//   first-move        a staked board per pair, nobody moves (EG-492)
//   disconnect        black leaves after four plies and never comes back
//   reconnect         black leaves its replica and comes back on the other one
//                     inside the grace window
//   draw-resign       black accepts white's draw while white resigns
//   takeback-cancel   black grants white's takeback while white withdraws it
//   takeback-move     black, in two tabs on two replicas, grants the takeback
//                     in one and moves in the other
//   rematch-both      both offer a rematch at once
//   rematch-confirm2  black offers; white confirms from two tabs at once
//   rematch-decline   black offers; white confirms in one tab, declines in the other
//   matchmaking       both search the pool, each through its own replica
//   chat              game chat, a refused line, a friend request, across replicas
//   idle              both sockets say nothing for IDLE_MS (Artemis's TTL);
//                     with IDLE_CLOSE_MS, each must instead be closed by the
//                     broker that long after its last broker-bound frame
//                     (EG-512)
//   ghost             white's replica dies (no DISCONNECT), white comes back on
//                     the other after GHOST_AWAY_MS, then leaves for good: it
//                     must still forfeit, GRACE_MS after the crash is found
//                     (within DETECT_MS) at the latest (EG-504); GHOST_AWAY_MS
//                     past DETECT_MS makes the prune come before the return
//   maintenance       the wall goes up mid-game with white to move on a short
//                     clock: no game may end behind it, and once it is down the
//                     game goes on with white's time as the wall found it and is
//                     played to mate (EG-505); AFTER_WALL=flag: white never
//                     moves again and loses on time once the resume grace is over;
//                     WALL_AWAY=black: black leaves as the wall goes up and comes
//                     back only after it, past its grace window, and must not
//                     have forfeited
//   cap               SESSIONS anonymous STOMP sessions held at once, half per
//                     replica: how many the relay carries (through the artemis
//                     balancer, EG-506); held HOLD_MS (default 15000), and each
//                     replica's relay-connection gauge must count them
//   double-accept     one staked public lobby, two acceptors at once on two replicas
//   two-games         one player resigns two rated games at the same instant on
//                     two replicas: both settlements hit one user_ratings row
//   running-list      one player in two games, one per replica, both changing
//                     the player's running-games list at once (EG-517):
//                     RUNNING_RACE=flag (default), board 1's clock runs out
//                     (CLOCK_MS) and RACE_AFTER_MS (default 1500) later the
//                     player resigns board 2 -- the caller holds each TIMEOUT's
//                     commit a few seconds with a stand-only deferred trigger,
//                     so the resignation lands inside it; RUNNING_RACE=resign,
//                     the player resigns both at the same instant. The last
//                     list pushed to each of the player's sockets, and a fresh
//                     subscription's snapshot on each replica, must name the
//                     games the rows say are running, after SETTLE_MS
//                     (default 5000)
//   running-lock      the caller holds running_games_lock:{white's id} for
//                     30 s, as a replica that died holding the Redisson lock
//                     leaves it; white challenges and black accepts: the game
//                     must exist, and be in white's running list, within 3 s
//                     (EG-517)
//   online-flags      the lobby list read through each replica while the
//                     creator's socket is on one of them
//   topic-acl         sockets on white's replica, a guest's and white's own,
//                     try to publish a marker to the game topic and to white's
//                     own topic, and to subscribe by pattern while the server
//                     notifies black; black, on the other replica, must hear no
//                     marker and each of those sockets must be refused (EG-523)
//   revoked-token     white signs in twice, once per replica, and revokes the
//                     second session from the first: on either replica the
//                     revoked token's socket is a guest's, refused white's own
//                     topic, and the live token's is not (EG-535)
//   revoked-socket    white signs in twice, A and B, each with a socket on
//                     both replicas; B revokes A through white's replica: A's
//                     socket there closes at once and the other within one
//                     presence sweep (SWEEP_MS), both told SESSION_REVOKED;
//                     B's still hear white's notifications; a new socket with
//                     A's token is told and closed at its CONNECTED (EG-537)
//   logout            white signs in twice, A with a socket on both replicas and
//                     B; A signs out through white's replica: 204, A's sockets
//                     close (at once there, within one sweep on the other), A's
//                     token is 401 and its refresh refused on both replicas, a
//                     new socket with it is refused; B is untouched; a second
//                     sign-out is 204 too (EG-538)
//   subscribe-snapshot guests open the board, one per replica, and black takes
//                     its subscription again: each subscriber gets one full
//                     frame, and nobody else in the room any (EG-536)
//   long              a whole game, a ply every PLY_MS, players reconnecting
//                     (through RECONNECT_URL) whenever their socket drops;
//                     prints CLUSTER_MARK=disrupt for the caller to kill a
//                     replica, restart them or fail the broker over
//   stale-board       after 1.e4 e5 the caller (`disrupt-on-mark <log>
//                     stale-board`) keeps the board cache's bytes, and puts
//                     them back once STALE_PLIES more plies are played -- the
//                     cache write after those commits lost; the next move must
//                     be judged on the saved game: played, the record whole,
//                     pc2e_game_board_desync_total{reason="cache_behind"} one
//                     up on the mover's replica (EG-542)
//   broker-outage     the caller fails the broker over (`disrupt-on-mark <log>
//                     failover <s>`); in each of the relay's two outages, the
//                     failover and the failback, a fresh pair searches the
//                     pool, one player on each replica, while the relay has no
//                     broker: both searches answer 200 with their own state,
//                     the second with the offer, which its player confirms at
//                     once; once the relay and their sockets are back both
//                     read the same state -- the offer, which the first then
//                     confirms and both are matched, or, when the outage
//                     outlasted the offer's 8 s, both searching again;
//                     reports each replica's pc2e_stomp_push_dropped_total
//                     (EG-509)
//   arena-outage      white creates an arena starting ARENA_LEAD_MS from now and
//                     both join; a second before it opens, the caller takes
//                     the broker away (CLUSTER_MARK=disrupt; the balancer's
//                     restart is long enough to cover the opening), so the
//                     PAIRED frames go nowhere. Once the relay is back, what
//                     each player's resubscribe gets: the arena's snapshot,
//                     the running games, the unread notifications; then they
//                     play their first moves inside the first-move window
//                     (EG-509)
//
// Environment: WHITE_URL / BLACK_URL (each player's server; default HTTP_URL),
// WHITE_WS_URL / BLACK_WS_URL (default the URL as ws + /ws/websocket),
// RECONNECT_URL (where a dropped socket reconnects; default the player's own
// URL), PAIRS (`white:pw,black:pw;white:pw,black:pw…` — one pair per VU) or
// E2E_WHITE / E2E_BLACK (one pair), BET (default 0), CLOCK_MS (default
// 600000), GRACE_MS (the server's GAME_DISCONNECT_GRACE, default 60000),
// FIRST_MOVE_MS (GAME_FIRST_MOVE_TIMEOUT, default 30000), ROUNDS (repeats per
// VU, default 1), START_AT (epoch ms all VUs wait for, default now), HB (the
// client's STOMP heart-beat, default 0,0), HB_SEND_MS (how often the client
// really sends the heart-beat HB promises, default as promised; 60000 is a
// hidden Chrome tab, which fires its timers once a minute, EG-512),
// IDLE_MS (default 45000), IDLE_CLOSE_MS (default none), PLY_MS
// (default 3000), DISRUPT_AT_PLY (default 10), TIMEOUT_MS (default 300000),
// AFTER_WALL (`play` or `flag`, default play), RESUME_GRACE_MS (the server's
// MAINTENANCE_RESUME_GRACE, default 30000), WALL_AWAY (`black`, default none),
// INCREMENT_MS (every challenge's increment, default 0), LATE_MS (how long
// after its flag white moves in late-move, default 1500), STALE_THINK_MS (how
// long white thinks before 2.Nf3 in stale-clock, default 8000), HOLD_CLAIM (1 when
// the caller holds the sweep's claim, for the report; default 0), SWEEP_MS
// (the server's presence.replica.sweep-every, default 12000), STALE_PLIES (how
// many plies the board cache loses in stale-board, 1 or 2, default 1), ARENA_LEAD_MS
// (how long until the arena-outage arena opens, default 75000).
//
// Self-contained, like the other e2e scripts; the framing and helpers are
// copies. Every check must pass or k6 exits non-zero.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail } from 'k6';
import exec from 'k6/execution';

const SCENARIO = (__ENV.CLUSTER_SCENARIO || '').trim();
const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:18080').replace(/\/$/, '');
const WHITE_URL = (__ENV.WHITE_URL || HTTP_URL).replace(/\/$/, '');
const BLACK_URL = (__ENV.BLACK_URL || HTTP_URL).replace(/\/$/, '');
const RECONNECT_URL = (__ENV.RECONNECT_URL || '').replace(/\/$/, '');
const wsOf = (url) => url.replace(/^http/, 'ws') + '/ws/websocket';
const PAIRS = (__ENV.PAIRS || ((__ENV.E2E_WHITE || '') + ',' + (__ENV.E2E_BLACK || '')))
  .split(';').map((p) => p.trim()).filter((p) => p && p !== ',').map((p) => p.split(','));
const BET = parseFloat(__ENV.BET || '0');
const CLOCK_MS = parseInt(__ENV.CLOCK_MS || '600000');
const GRACE_MS = parseInt(__ENV.GRACE_MS || '60000');
const FIRST_MOVE_MS = parseInt(__ENV.FIRST_MOVE_MS || '30000');
const ROUNDS = parseInt(__ENV.ROUNDS || '1');
const START_AT = parseInt(__ENV.START_AT || '0');
const HB = (__ENV.HB || '0,0').trim();
const HB_SEND_MS = parseInt(__ENV.HB_SEND_MS || HB.split(',')[0]);
const IDLE_MS = parseInt(__ENV.IDLE_MS || '45000');
const IDLE_CLOSE_MS = parseInt(__ENV.IDLE_CLOSE_MS || '0');
const PLY_MS = parseInt(__ENV.PLY_MS || '3000');
const DISRUPT_AT_PLY = parseInt(__ENV.DISRUPT_AT_PLY || '10');
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '300000');
const SUB_SWEEP_MS = parseInt(__ENV.SUB_SWEEP_MS || '0');
const RACE = (__ENV.RACE || '1') !== '0';
const AFTER_WALL = (__ENV.AFTER_WALL || 'play').trim();
const RESUME_GRACE_MS = parseInt(__ENV.RESUME_GRACE_MS || '30000');
const WALL_AWAY = (__ENV.WALL_AWAY || '').trim();
const INCREMENT_MS = parseInt(__ENV.INCREMENT_MS || '0');
const LATE_MS = parseInt(__ENV.LATE_MS || '1500');
const STALE_THINK_MS = parseInt(__ENV.STALE_THINK_MS || '8000');
const HOLD_CLAIM = (__ENV.HOLD_CLAIM || '0') === '1';
const GHOST_AWAY_MS = parseInt(__ENV.GHOST_AWAY_MS || '25000');
const SWEEP_MS = parseInt(__ENV.SWEEP_MS || '12000');
const STALE_PLIES = parseInt(__ENV.STALE_PLIES || '1');
const ARENA_LEAD_MS = parseInt(__ENV.ARENA_LEAD_MS || '75000');
// How long the live replicas take to find a crashed one, at most: its mark
// lapses 30 s after its last refresh, and the sweep runs every 12 s.
const DETECT_MS = parseInt(__ENV.DETECT_MS || '45000');

const TERMINAL = ['FINISH', 'TIMEOUT', 'DRAW', 'RESIGN', 'FORFEIT', 'CANCEL'];
const START_FEN = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w';

// Kasparov - Topalov, Wijk aan Zee 1999 (e2e/long-game.js): 87 plies, enough
// for a game that outlives a restart.
const KASPAROV = (
  'e2e4 d7d6 d2d4 g8f6 b1c3 g7g6 c1e3 f8g7 d1d2 c7c6 f2f3 b7b5 g1e2 b8d7 e3h6 g7h6 d2h6 c8b7 a2a3 e7e5 ' +
  'e1c1 d8e7 c1b1 a7a6 e2c1 e8c8 c1b3 e5d4 d1d4 c6c5 d4d1 d7b6 g2g3 c8b8 b3a5 b7a8 f1h3 d6d5 h6f4 b8a7 ' +
  'h1e1 d5d4 c3d5 b6d5 e4d5 e7d6 d1d4 c5d4 e1e7 a7b6 f4d4 b6a5 b2b4 a5a4 d4c3 d6d5 e7a7 a8b7 a7b7 d5c4 ' +
  'c3f6 a4a3 f6a6 a3b4 c2c3 b4c3 a6a1 c3d2 a1b2 d2d1 h3f1 d8d2 b7d7 d2d7 f1c4 b5c4 b2h8 d7d3 h8a8 c4c3 ' +
  'a8a4 d1e1 f3f4 f7f5 b1c1 d3d2 a4a7'
).trim().split(/\s+/);

const vus = ['timeout', 'late-move', 'stale-clock', 'first-move', 'disconnect', 'draw-resign', 'takeback-cancel', 'matchmaking'].indexOf(SCENARIO) >= 0
  ? Math.max(1, PAIRS.length) : 1;

export const options = {
  scenarios: {
    cluster: { executor: 'per-vu-iterations', vus, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 120 + 's' },
  },
  thresholds: { checks: ['rate==1'] },
};

const NUL = String.fromCharCode(0);

const delay = (ms) => new Promise((r) => setTimeout(r, ms));

function frame(command, headers, body) {
  let f = command + '\n';
  for (const k in headers) f += k + ':' + headers[k] + '\n';
  return f + '\n' + (body || '') + NUL;
}

function parse(raw) {
  if (raw === '\n' || raw === '\r\n') return { command: 'HEARTBEAT', headers: {}, body: null };
  const sep = raw.indexOf('\n\n');
  if (sep < 0) return { command: raw.split('\n')[0].trim(), headers: {}, body: null };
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
  return { command: head[0].trim(), headers, body: parsed };
}

function must(cond, name, detail) {
  if (!check(cond, { [name]: () => cond })) fail(name + (detail ? ' — ' + detail : ''));
}

function expect(cond, name) {
  return check(!!cond, { [name]: () => !!cond });
}

function authed(token) {
  return { headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token } };
}

const isTerminal = (f) => f && TERMINAL.indexOf(f.s) >= 0;
const isFull = (f) => f && f.l !== undefined;
const short = (o) => JSON.stringify(o).substring(0, 400);

/** pc2e_stomp_relay_connections on one replica (EG-506), or null where there is none. */
function relayConnections(url) {
  const res = http.get(url + '/actuator/prometheus');
  const m = res.status === 200 ? /^pc2e_stomp_relay_connections(?:\{[^}]*\})?\s+(\S+)$/m.exec(res.body) : null;
  return m ? Math.round(parseFloat(m[1])) : null;
}

function say(msg) {
  console.log(new Date().toISOString() + ' [vu' + exec.vu.idInTest + '] ' + msg);
}

/** One player: a token, a STOMP socket that may be dropped and reopened, and everything it received. */
class Player {
  constructor(name, url, entry) {
    const colon = entry.indexOf(':');
    must(colon > 0, name + ' account is email:password', entry);
    this.name = name;
    this.url = url;
    const res = http.post(url + '/auth/login',
      JSON.stringify({ username: entry.substring(0, colon), password: entry.substring(colon + 1) }),
      { headers: { 'Content-Type': 'application/json' } });
    must(res.status === 200, 'login ' + entry.substring(0, colon), 'HTTP ' + res.status + ' ' + res.body);
    this.token = res.json('accessToken');
    this.refreshToken = res.json('refreshToken');
    const meRes = http.get(url + '/user/@me', authed(this.token));
    must(meRes.status === 200, 'GET /user/@me', 'HTTP ' + meRes.status);
    this.id = meRes.json('id');
    this.nickname = meRes.json('nickname');
    this.msgs = [];
    this.waiters = [];
    this.subs = {};
    this.nextSub = 0;
    this.ws = null;
    this.open = false;
    this.wsUrl = null;
    this.autoReconnect = false;
    this.reconnectUrl = null;
    this.reconnects = 0;
    this.closes = [];
    // How long the broker had heard nothing from this socket when each close
    // came: its relay connection carries only CONNECT, SUBSCRIBEs and
    // heart-beats; moves and commands go to /app and never reach it.
    this.silences = [];
    this.brokerAt = 0;
    this.hbTimer = 0;
  }

  /** Opens a socket at [wsUrl] (default this player's own), resolves on CONNECTED; re-subscribes everything. */
  connect(wsUrl) {
    this.wsUrl = wsUrl || wsOf(this.url);
    return new Promise((resolve, reject) => {
      const ws = new WebSocket(this.wsUrl + '?token=' + this.token);
      this.ws = ws;
      let connected = false;
      ws.onopen = () => {
        ws.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': HB, host: '/' }));
        this.brokerAt = Date.now();
      };
      ws.onmessage = (e) => {
        // Only the current socket speaks for this player: a socket a newer
        // attempt replaced is closed on sight, so it can neither hold a
        // broker session nor mark the player open.
        if (this.ws !== ws) { try { ws.close(); } catch (err) {} return; }
        const f = parse(e.data);
        if (f.command === 'HEARTBEAT') return;
        if (f.command === 'CONNECTED') {
          connected = true;
          this.open = true;
          this.record({ kind: 'CONNECTED', headers: f.headers });
          for (const id in this.subs) ws.send(frame('SUBSCRIBE', { id, destination: this.subs[id] }));
          this.brokerAt = Date.now();
          if (parseInt(HB.split(',')[0]) > 0 && HB_SEND_MS > 0) {
            if (this.hbTimer) clearInterval(this.hbTimer);
            this.hbTimer = setInterval(() => {
              try {
                if (this.open && this.ws === ws) {
                  ws.send('\n');
                  this.brokerAt = Date.now();
                }
              } catch (err) {}
            }, HB_SEND_MS);
          }
          resolve(this);
        } else if (f.command === 'MESSAGE') {
          const dest = this.subs[f.headers.subscription] || f.headers.destination || '';
          this.record({ kind: 'MESSAGE', dest, body: f.body });
        } else if (f.command === 'ERROR') {
          this.record({ kind: 'ERROR', dest: 'ERROR', body: (f.headers.message || '') + ' ' + short(f.body) });
          say(this.name + ' got a STOMP ERROR: ' + (f.headers.message || '') + ' ' + short(f.body));
        }
      };
      ws.onerror = (e) => {
        if (this.ws !== ws) return;
        this.record({ kind: 'SOCKET_ERROR', body: short(e) });
        if (!connected) reject(new Error(this.name + ' could not connect to ' + this.wsUrl + ': ' + short(e)));
      };
      ws.onclose = () => {
        if (this.ws !== ws) return;
        this.open = false;
        if (this.hbTimer) { clearInterval(this.hbTimer); this.hbTimer = 0; }
        this.closes.push(Date.now());
        this.silences.push(Date.now() - this.brokerAt);
        this.record({ kind: 'CLOSED' });
        if (!connected) reject(new Error(this.name + ' socket closed before CONNECTED at ' + this.wsUrl));
        if (this.autoReconnect) this.scheduleReconnect();
      };
    });
  }

  // One reconnect in flight at a time: a failed attempt reports through both
  // its promise and its close, and two timers would open two sockets.
  scheduleReconnect() {
    if (this.reconnectTimer) return;
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = 0;
      if (!this.autoReconnect || this.open) return;
      this.reconnects++;
      const target = this.reconnectUrl || this.wsUrl;
      say(this.name + ' reconnects (#' + this.reconnects + ') at ' + target);
      this.connect(target).catch((e) => { say(e.message); this.scheduleReconnect(); });
    }, 1000);
  }

  sub(destination) {
    const id = 's' + (this.nextSub++);
    this.subs[id] = destination;
    if (this.open) {
      this.ws.send(frame('SUBSCRIBE', { id, destination }));
      this.brokerAt = Date.now();
    }
  }

  watchGame(gameId) {
    this.gameId = gameId;
    this.sub('/topic/game/' + gameId);
    this.sub('/topic/game/' + gameId + '/errors');
    this.sub('/topic/game/' + gameId + '/presence');
    this.sub('/topic/game/' + gameId + '/chat');
    // A refused command reaches only its sender, here (GR-INTER-02).
    if (!this.watchingErrors) {
      this.watchingErrors = true;
      this.sub('/topic/user/' + this.id + '/game/errors');
    }
  }

  watchMine() {
    if (!this.watchingErrors) {
      this.watchingErrors = true;
      this.sub('/topic/user/' + this.id + '/game/errors');
    }
    for (const s of ['/chat/errors', '/notifications', '/running', '/matchmaking']) {
      this.sub('/topic/user/' + this.id + s);
    }
  }

  // A send during a disruption may race the socket closing (open was true, then
  // the ws dropped): k6 throws InvalidStateError synchronously. Returns whether
  // the frame went out, so a caller that must land (a resign) can retry on the
  // next socket rather than letting the whole iteration die.
  send(destination, body) {
    if (!this.open) return false;
    try {
      this.ws.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
      return true;
    } catch (e) {
      this.record({ kind: 'SEND_FAILED', dest: destination, body: short(e) });
      return false;
    }
  }

  /** Send, retrying on each fresh socket, until it goes out or [ms] elapses. */
  async sendWhenOpen(destination, body, ms) {
    const deadline = Date.now() + (ms || 30000);
    while (Date.now() < deadline) {
      if (this.open && this.send(destination, body)) return true;
      await delay(500);
    }
    return false;
  }

  move(uci, n, rn) {
    return this.send('/app/game/' + this.gameId + '/move', moveBody(uci, n, rn));
  }

  act(a, i, extra) {
    this.send('/app/game/' + this.gameId + '/interaction', Object.assign({ a, i }, extra || {}));
  }

  record(m) {
    m.at = Date.now();
    this.msgs.push(m);
    const left = [];
    for (const w of this.waiters) {
      if (w.pred(m)) { clearTimeout(w.timer); w.resolve(m); } else left.push(w);
    }
    this.waiters = left;
  }

  /** The first message from index [since] on (default: only future ones) that [pred] accepts; null on timeout. */
  wait(pred, ms, label, since) {
    const from = since === undefined ? this.msgs.length : since;
    for (let i = from; i < this.msgs.length; i++) if (pred(this.msgs[i])) return Promise.resolve(this.msgs[i]);
    return new Promise((resolve) => {
      const w = { pred, resolve };
      w.timer = setTimeout(() => {
        this.waiters = this.waiters.filter((x) => x !== w);
        if (label) say(this.name + ' timed out after ' + ms + ' ms waiting for ' + label);
        resolve(null);
      }, ms);
      this.waiters.push(w);
    });
  }

  game(pred) {
    return (m) => m.kind === 'MESSAGE' && m.dest === '/topic/game/' + this.gameId && m.body && typeof m.body === 'object' && pred(m.body);
  }

  frames() {
    return this.msgs.filter((m) => m.kind === 'MESSAGE' && m.dest === '/topic/game/' + this.gameId).map((m) => m.body);
  }

  errors() {
    return this.msgs.filter((m) => m.kind === 'ERROR' || (m.kind === 'MESSAGE' && m.dest.endsWith('/errors')));
  }

  /** Distinct endings seen, keyed by round and status. */
  endings() {
    const seen = {};
    for (const f of this.frames()) if (isTerminal(f)) seen[f.rn + ':' + f.s] = (seen[f.rn + ':' + f.s] || 0) + 1;
    return seen;
  }

  close() {
    this.autoReconnect = false;
    if (this.hbTimer) { clearInterval(this.hbTimer); this.hbTimer = 0; }
    try { if (this.ws) this.ws.close(); } catch (e) {}
  }
}

/** A move by its squares; a drop (`P@e4`) by its UCI alone. */
function moveBody(uci, n, rn) {
  return uci.indexOf('@') > 0
    ? { t: uci.substring(2), u: uci, tm: 0, n, rn }
    : { f: uci.substring(0, 2), t: uci.substring(2, 4), u: '', tm: 0, n, rn };
}

function pairFor(i) {
  const p = PAIRS[i % PAIRS.length];
  must(!!p && p.length === 2, 'a pair of accounts for VU ' + (i + 1), 'set PAIRS or E2E_WHITE/E2E_BLACK');
  return p;
}

/** White challenges black, black accepts; resolves once the game row answers. */
function challenge(white, black, opts) {
  const o = Object.assign({ bet: BET, time: CLOCK_MS, increment: INCREMENT_MS, variant: 'CLASSIC' }, opts || {});
  const created = http.post(white.url + '/lobby', JSON.stringify({
    bet: o.bet, time: o.time, timeIncrement: o.increment, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: o.variant,
    recordable: o.bet > 0, side: 'WHITE', type: 'CHALLENGE', nicknameToChallenge: black.nickname,
  }), authed(white.token));
  must(created.status === 200 || created.status === 201, 'POST /lobby', 'HTTP ' + created.status + ' ' + created.body);
  const id = created.json('id');
  const accepted = http.put(black.url + '/lobby/' + id + '/accept', null, authed(black.token));
  if (accepted.status !== 200) http.del(white.url + '/lobby/' + id, null, authed(white.token));
  must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status + ' ' + accepted.body);
  return id;
}

async function awaitRow(player, gameId) {
  for (let i = 0; i < 80; i++) {
    if (http.get(player.url + '/game/' + gameId).status === 200) return true;
    await delay(100);
  }
  return false;
}

async function startGame(white, black, opts) {
  const gameId = challenge(white, black, opts);
  must(await awaitRow(black, gameId), 'the game row exists after the accept', gameId);
  console.log('CLUSTER_GAME=' + gameId);
  for (const p of [white, black]) {
    p.watchGame(gameId);
    if (!p.open) await p.connect();
  }
  const snaps = await Promise.all([white, black].map((p) => p.wait(p.game((f) => isFull(f) && f.rn === 1), 5000, 'the snapshot', 0)));
  must(snaps.every(Boolean), 'both players got the snapshot', gameId);
  return gameId;
}

/** Plays [ucis] from ply [from] (1-based), each side when the ply before has reached it. */
async function play(white, black, ucis, from, rn) {
  const round = rn || 1;
  for (let i = 0; i < ucis.length; i++) {
    const ply = from + i;
    const mover = (ply % 2 === 1) === (round % 2 === 1) ? white : black;
    const prev = await mover.wait(mover.game((f) => f.rn === round && f.hm >= ply - 1), 10000, 'ply ' + (ply - 1), 0);
    if (!prev) return false;
    mover.move(ucis[i], ply, round);
    const both = await Promise.all([white, black].map((p) => p.wait(p.game((f) => f.rn === round && f.hm >= ply), 10000, 'ply ' + ply + ' (' + ucis[i] + ')', 0)));
    if (!both.every(Boolean)) return false;
  }
  return true;
}

/** When GET /maintenance/status on white's replica first says [enabled]; null if not within [ms]. */
async function wallSays(enabled, ms) {
  const deadline = Date.now() + ms;
  while (Date.now() < deadline) {
    const res = http.get(WHITE_URL + '/maintenance/status');
    if (res.status === 200 && res.json('enabled') === enabled) return Date.now();
    await delay(500);
  }
  return null;
}

function waitStart() {
  if (START_AT > Date.now()) return delay(START_AT - Date.now());
  return Promise.resolve();
}

function report(white, black, label) {
  for (const p of [white, black]) {
    const errs = p.errors().map((m) => short(m.body));
    say(label + ' ' + p.name + ' endings ' + JSON.stringify(p.endings()) + ' errors ' + JSON.stringify(errs) +
      ' closes ' + p.closes.length + ' reconnects ' + p.reconnects);
  }
}

/**
 * A bare STOMP session at [url]: a guest's without [token], else that
 * account's. Records every frame with the destination the broker sent, which
 * for a pattern subscription is the topic the frame came from.
 */
function rawSession(name, url, token) {
  return new Promise((resolve, reject) => {
    const s = { name, msgs: [], open: false };
    const ws = new WebSocket(wsOf(url) + (token ? '?token=' + token : ''));
    let nextSub = 0;
    s.ws = ws;
    s.send = (destination, body) => {
      try { ws.send(frame('SEND', { destination, 'content-type': 'text/plain' }, body)); } catch (e) {}
    };
    s.sub = (destination) => {
      const id = 's' + (nextSub++);
      try { ws.send(frame('SUBSCRIBE', { id, destination }, '')); } catch (e) {}
      return id;
    };
    s.refused = () => s.msgs.some((m) => m.kind === 'ERROR' || m.kind === 'CLOSED');
    s.close = () => { try { ws.close(); } catch (e) {} };
    ws.onopen = () => ws.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '0,0', host: '/' }));
    ws.onmessage = (e) => {
      const f = parse(e.data);
      if (f.command === 'CONNECTED') { s.open = true; resolve(s); } else if (f.command === 'ERROR') {
        s.msgs.push({ kind: 'ERROR', body: f.headers.message || '', at: Date.now() });
        // A CONNECT refused is an answer too (EG-537): the ERROR may even
        // overtake the CONNECTED it follows.
        resolve(s);
      } else if (f.command === 'MESSAGE') {
        s.msgs.push({ kind: 'MESSAGE', dest: f.headers.destination || '', sub: f.headers.subscription, body: f.body });
      }
    };
    ws.onclose = () => { s.open = false; s.msgs.push({ kind: 'CLOSED', at: Date.now() }); };
    ws.onerror = (e) => { if (!s.open) reject(new Error(name + ' could not connect: ' + short(e))); };
    setTimeout(() => { if (!s.open) reject(new Error(name + ' never got CONNECTED')); }, 10000);
  });
}

// --- scenarios ------------------------------------------------------------------

const scenarios = {
  async 'accept-race'() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    white.watchMine();
    await white.connect();
    await black.connect();
    let immediateOk = 0;
    let notFound = 0;
    for (let r = 0; r < ROUNDS; r++) {
      const mark = white.msgs.length;
      const created = http.post(white.url + '/lobby', JSON.stringify({
        bet: 0, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED', ratingRangeMin: -750, ratingRangeMax: 750,
        variant: 'CLASSIC', recordable: false, side: 'WHITE', type: 'CHALLENGE', nicknameToChallenge: black.nickname,
      }), authed(white.token));
      must(created.status === 200 || created.status === 201, 'POST /lobby', 'HTTP ' + created.status);
      const gameId = created.json('id');
      const t0 = Date.now();
      const accepted = http.put(black.url + '/lobby/' + gameId + '/accept', null, authed(black.token));
      must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status);
      const t1 = Date.now();
      // At once, as a client that took the accept's answer as its cue — or, with
      // SUB_SWEEP_MS, a little later each round, to land on the row's write.
      const late = SUB_SWEEP_MS > 0 ? r % SUB_SWEEP_MS : 0;
      if (late > 0) await delay(late);
      white.watchGame(gameId);
      const first = await white.wait((m) => (m.kind === 'MESSAGE' && (m.dest === '/topic/game/' + gameId || m.dest.endsWith('/errors'))) || m.kind === 'ERROR', 3000, null);
      const snapshot = first && first.dest === '/topic/game/' + gameId && isFull(first.body);
      if (first && !snapshot) notFound++;
      // Before the row exists the snapshot is the lobby's placeholder (rn 0); the
      // board itself — round 1 — must follow on the topic, or the client waits forever.
      const board = await white.wait(white.game((f) => f.rn >= 1), 3000, null, mark);
      if (board) immediateOk++;
      const own = white.msgs.slice(mark).filter((m) => m.kind === 'MESSAGE' && m.dest.indexOf('/topic/user/') === 0)
        .map((m) => m.dest.replace('/topic/user/' + white.id, '') + '@+' + (m.at - t1) + 'ms');
      let rowAt = -1;
      for (let i = 0; i < 40; i++) {
        if (http.get(white.url + '/game/' + gameId).status === 200) { rowAt = Date.now() - t1; break; }
        await delay(50);
      }
      say('round ' + (r + 1) + ' ' + gameId + ' (subscribed +' + late + ' ms): accept took ' + (t1 - t0) + ' ms; immediate subscribe got ' +
        (first ? (first.kind + ' ' + first.dest.replace(gameId, '{id}') + ' ' + short(first.body).substring(0, 160)) : 'nothing in 3 s') +
        '; round 1 framed after it: ' + (board ? '+' + (board.at - t1) + ' ms ' + board.body.s : 'NO') + '; own topics: ' + JSON.stringify(own) + '; row readable at +' + rowAt + ' ms');
      // End the board: an abort below two plies.
      if (rowAt >= 0) {
        white.act('OFFER', 'CANCEL_GAME', { rn: 1 });
        const ended = await white.wait(white.game((f) => isTerminal(f)), 3000, 'the abort', mark);
        expect(!!ended, 'the board was aborted');
      }
    }
    say('accept-race: ' + immediateOk + '/' + ROUNDS + ' immediate subscriptions saw round 1 framed, ' + notFound + ' got an error first');
    expect(immediateOk === ROUNDS, 'an immediate subscription on the other replica ends up on round 1 (' + immediateOk + '/' + ROUNDS + ')');
    white.close();
    black.close();
  },

  async timeout() {
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    await startGame(white, black, { time: CLOCK_MS });
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played');
    const ends = await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), CLOCK_MS + 15000, 'the timeout', 0)));
    await delay(3000);
    report(white, black, 'timeout');
    for (const [i, p] of [white, black].entries()) {
      const f = ends[i] && ends[i].body;
      expect(f && f.s === 'TIMEOUT' && f.w === 'BLACK', p.name + ': white lost on time, got ' + (f ? f.s + '/' + f.w : 'nothing'));
      expect(Object.keys(p.endings()).length === 1, p.name + ': one ending, ' + JSON.stringify(p.endings()));
      expect(p.errors().length === 0, p.name + ': no error frames');
    }
    white.close();
    black.close();
  },

  async 'late-move'() {
    // White's flag falls and white moves LATE_MS after it all the same
    // (EG-516). Whenever that move beat the 1 s sweep it used to be played:
    // framed at ply 3 with white's clock below zero, or, with an increment
    // larger than LATE_MS, above it -- the flag erased. Now it is lost on time:
    // white is refused GAME_NOT_STARTED, and both players see one TIMEOUT at
    // ply 2 with white's clock at 0, whoever found the flag first.
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    const gameId = await startGame(white, black, { time: CLOCK_MS });
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played, white to move');
    // White's clock runs from black's reply; white counts from when it landed.
    const armed = white.msgs.find(white.game((f) => f.hm >= 2)).at;
    console.log('CLUSTER_MARK=disrupt late-move game=' + gameId);
    await delay(Math.max(0, armed + CLOCK_MS + LATE_MS - Date.now()));
    const from = [white.msgs.length, black.msgs.length];
    const sent = Date.now();
    white.move('g1f3', 3, 1);
    const ends = await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), 10000, 'an ending', 0)));
    await delay(10000);
    const refusals = white.msgs.slice(from[0]).filter((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/game/errors')).map((m) => m.body);
    const played = [white, black].map((p) => p.frames().some((f) => f.rn === 1 && f.hm >= 3));
    const late = white.frames().filter((f) => f.rn === 1 && f.hm >= 3).map((f) => ({ s: f.s, wt: f.wt, bt: f.bt }));
    const end = ends[0] && ends[0].body;
    const after = ends[0] ? ends[0].at - sent : null;
    const final = white.frames().filter(isTerminal).slice(-1)[0];
    say('late-move ' + gameId + ' (+' + LATE_MS + ' ms, increment ' + INCREMENT_MS + ', claim held ' + HOLD_CLAIM + '): ' +
      (played[0] || played[1] ? 'PLAYED ' + JSON.stringify(late) : 'not played') +
      '; white told ' + JSON.stringify(refusals.map((b) => b && b.code)) +
      '; ending ' + (end ? short({ s: end.s, w: end.w, cr: end.cr, wt: end.wt, hm: end.hm }) : 'none') +
      (after === null ? '' : (after >= 0 ? ' +' + after + ' ms after the move was sent' : ' ' + (-after) + ' ms before the move was sent')) +
      '; final ' + (final ? short({ s: final.s, w: final.w, cr: final.cr, wt: final.wt, bt: final.bt, hm: final.hm }) : 'none'));
    report(white, black, 'late-move');
    // Before the fix a played late move left the game running; end it, so the
    // audit sees the stake settled once whatever happened.
    if (!isTerminal(white.frames().slice(-1)[0])) {
      white.act('OFFER', 'RESIGN', { rn: 1 });
      await white.wait(white.game(isTerminal), 5000, 'the resignation', from[0]);
    }
    for (const [i, p] of [white, black].entries()) {
      const f = ends[i] && ends[i].body;
      expect(!played[i], p.name + ': the late move was not played');
      expect(f && f.s === 'TIMEOUT' && f.w === 'BLACK' && f.cr === 'TIMEOUT' && f.wt === 0 && f.hm === 2,
        p.name + ': white lost on time at ply 2 with its clock at 0, got ' + (f ? short({ s: f.s, w: f.w, cr: f.cr, wt: f.wt, hm: f.hm }) : 'nothing'));
      expect(Object.keys(p.endings()).length === 1, p.name + ': one ending, ' + JSON.stringify(p.endings()));
    }
    expect(refusals.length === 1 && refusals[0] && refusals[0].code === 'GAME_NOT_STARTED',
      'white is refused GAME_NOT_STARTED, got ' + JSON.stringify(refusals));
    white.close();
    black.close();
  },

  async 'stale-clock'() {
    // The write of white's move lost (EG-518): the replica that committed
    // 2.Nf3 died before Redis, so Redis still holds white's clock as black's
    // reply armed it, and an entry that comes due. The caller does it
    // (`disrupt-on-mark <log> stale-clock`): it reads the payload before
    // white's move and, after it, puts those bytes back and indexes the game
    // as due at once. The sweep used to judge by that payload and time out
    // white -- who had just moved -- once white's old deadline passed. Now it
    // judges by the saved game: black is on move with time left, the clock
    // is armed again as saved, and the game goes on. CLOCK_MS short (20 s),
    // white thinking STALE_THINK_MS before 2.Nf3.
    must(CLOCK_MS <= 60000 && CLOCK_MS > STALE_THINK_MS + 8000, 'CLOCK_MS between STALE_THINK_MS + 8 s and 60 s', String(CLOCK_MS));
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    const gameId = await startGame(white, black, { time: CLOCK_MS });
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played, white to move');
    // White's clock runs from black's reply: Redis has it out at about this.
    const armed = white.msgs.find(white.game((f) => f.hm >= 2)).at;
    console.log('CLUSTER_MARK=disrupt stale-clock snap game=' + gameId);
    await delay(Math.max(0, armed + STALE_THINK_MS - Date.now()));
    must(await play(white, black, ['g1f3'], 3), 'white played 2.Nf3, black to move');
    const moved = Date.now();
    console.log('CLUSTER_MARK=disrupt stale-clock restore game=' + gameId);
    // Past white's old deadline by 3 s, still inside black's real clock.
    const watchUntil = armed + CLOCK_MS + 3000;
    const early = await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), Math.max(0, watchUntil - Date.now()), null, 0)));
    let replied = false;
    if (!early[0] && !early[1]) {
      replied = await play(white, black, ['b8c6'], 4);
      console.log('CLUSTER_MARK=disrupt stale-clock check game=' + gameId);
      await delay(2000);
    }
    const flagged = early.map((m) => m && m.body);
    const end = flagged[0] || flagged[1];
    say('stale-clock ' + gameId + ' (clock ' + CLOCK_MS + ' ms, white thought ' + (moved - armed) + ' ms): ' +
      (end ? 'ENDED ' + short({ s: end.s, w: end.w, cr: end.cr, wt: end.wt, bt: end.bt, hm: end.hm }) + ' +' +
        ((early[0] || early[1]).at - moved) + ' ms after white moved' : 'no ending by white\'s old deadline + 3 s') +
      '; black ' + (replied ? 'replied 2...Nc6' : 'did not reply'));
    // End it, so the audit sees the stake settled once, and wait for both
    // to hear it.
    if (!isTerminal(white.frames().slice(-1)[0])) {
      const from = [white.msgs.length, black.msgs.length];
      white.act('OFFER', 'RESIGN', { rn: 1 });
      await Promise.all([white, black].map((p, i) => p.wait(p.game(isTerminal), 5000, 'the resignation', from[i])));
    }
    report(white, black, 'stale-clock');
    expect(!end, 'white, who had just moved, did not lose on time; got ' + (end ? short({ s: end.s, w: end.w, hm: end.hm }) : 'nothing'));
    expect(replied, 'black, on move with time left, replied and the game went on');
    for (const p of [white, black]) {
      expect(Object.keys(p.endings()).length === 1, p.name + ': one ending, ' + JSON.stringify(p.endings()));
      expect(p.errors().length === 0, p.name + ': no error frames');
    }
    white.close();
    black.close();
  },

  async 'first-move'() {
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    await startGame(white, black, { time: CLOCK_MS });
    const ends = await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), FIRST_MOVE_MS + 15000, 'the void', 0)));
    await delay(3000);
    report(white, black, 'first-move');
    for (const [i, p] of [white, black].entries()) {
      const f = ends[i] && ends[i].body;
      expect(f && f.s === 'CANCEL' && f.cr === 'NO_FIRST_MOVE' && f.cb === white.nickname,
        p.name + ': voided for white\'s first move, got ' + (f ? f.s + '/' + f.cr + '/' + f.cb : 'nothing'));
      expect(Object.keys(p.endings()).length === 1, p.name + ': one ending, ' + JSON.stringify(p.endings()));
    }
    white.close();
    black.close();
  },

  async disconnect() {
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    await startGame(white, black);
    must(await play(white, black, ['e2e4', 'e7e5', 'g1f3', 'b8c6'], 1), 'four plies played');
    const left = Date.now();
    black.close();
    const dark = await white.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/presence') && m.body && m.body.bo === false, 10000, 'black offline on the presence topic');
    const end = await white.wait(white.game(isTerminal), GRACE_MS + 20000, 'the forfeit', 0);
    await delay(3000);
    report(white, black, 'disconnect');
    expect(!!dark, 'white is told black went offline');
    const f = end && end.body;
    expect(f && f.s === 'FORFEIT' && f.w === 'WHITE', 'black forfeits, got ' + (f ? f.s + '/' + f.w : 'nothing'));
    if (end) {
      const waited = end.at - left;
      expect(waited >= GRACE_MS - 1000 && waited <= GRACE_MS + 10000, 'the forfeit came after the grace window (' + waited + ' ms for ' + GRACE_MS + ')');
    }
    expect(Object.keys(white.endings()).length === 1, 'white: one ending ' + JSON.stringify(white.endings()));
    white.close();
  },

  async reconnect() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await startGame(white, black);
    must(await play(white, black, ['e2e4', 'e7e5', 'g1f3', 'b8c6'], 1), 'four plies played');
    black.close();
    const dark = await white.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/presence') && m.body && m.body.bo === false, 10000, 'black offline');
    await delay(Math.min(5000, GRACE_MS / 3));
    const back = RECONNECT_URL || WHITE_URL;
    say('black comes back at ' + back);
    black.watchGame(black.gameId);
    await black.connect(wsOf(back));
    black.url = back;
    const lit = await white.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/presence') && m.body && m.body.bo === true, 10000, 'black online again', 0);
    // Past the original grace window: nobody may forfeit.
    await delay(GRACE_MS + 5000);
    expect(!white.frames().some(isTerminal), 'no ending while black was back inside the window, got ' + JSON.stringify(white.endings()));
    must(await play(white, black, ['f1c4', 'g8f6'], 5), 'the game goes on after the reconnect');
    white.act('OFFER', 'RESIGN', { rn: 1 });
    const end = await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), 5000, 'the resignation', 0)));
    report(white, black, 'reconnect');
    expect(!!dark && !!lit, 'presence went offline and back online');
    expect(end.every((m) => m && m.body.s === 'RESIGN'), 'the game ends by white\'s resignation, seen by both');
    white.close();
    black.close();
  },

  async 'draw-resign'() {
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    for (let r = 0; r < ROUNDS; r++) {
      await startGame(white, black);
      must(await play(white, black, ['e2e4', 'e7e5', 'g1f3', 'b8c6'], 1), 'four plies played');
      white.act('OFFER', 'DRAW', { rn: 1 });
      const offer = await black.wait(black.game((f) => f.s === 'OFFER_DRAW'), 5000, 'the draw offer', 0);
      must(!!offer, 'the draw offer reached black');
      const mark = [white.msgs.length, black.msgs.length];
      // The same instant, from two replicas.
      black.act('CONFIRM', 'DRAW', { rn: 1, oid: offer.body.oid });
      // RACE=0: the draw alone, the control for what a race adds.
      if (RACE) white.act('OFFER', 'RESIGN', { rn: 1 });
      await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), 5000, 'an ending', 0)));
      await delay(2000);
      const we1 = white.frames().filter(isTerminal).map((f) => f.s);
      const be1 = black.frames().filter(isTerminal).map((f) => f.s);
      report(white, black, 'draw-resign #' + (r + 1) + ' ' + white.gameId);
      expect(we1.length >= 1 && new Set(we1).size === 1 && new Set(be1).size === 1 && we1[0] === be1[0],
        'one ending, the same for both: white ' + JSON.stringify(we1) + ', black ' + JSON.stringify(be1));
      const errs = white.msgs.slice(mark[0]).concat(black.msgs.slice(mark[1])).filter((m) => m.kind === 'ERROR' || (m.kind === 'MESSAGE' && m.dest.endsWith('/errors')));
      say('draw-resign #' + (r + 1) + ': the loser was told ' + JSON.stringify(errs.map((m) => m.dest.replace(/\/topic\/user\/\d+/, '/user') + ' ' + short(m.body))));
      expect(errs.every((m) => m.kind === 'MESSAGE' && m.dest.indexOf('/topic/user/') === 0),
        'a refused command is told to its sender alone, never as a STOMP ERROR or on the game topic');
    }
    white.close();
    black.close();
  },

  async 'takeback-cancel'() {
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    for (let r = 0; r < ROUNDS; r++) {
      await startGame(white, black);
      must(await play(white, black, ['e2e4', 'e7e5', 'g1f3'], 1), 'three plies played');
      white.act('OFFER', 'REVERT_MOVE', { rn: 1 });
      const offer = await black.wait(black.game((f) => f.s === 'OFFER_REVERT_MOVE'), 5000, 'the takeback request', 0);
      must(!!offer, 'the takeback request reached black');
      black.act('CONFIRM', 'REVERT_MOVE', { rn: 1, oid: offer.body.oid });
      white.act('CANCEL', 'REVERT_MOVE', { rn: 1, oid: offer.body.oid });
      await delay(2500);
      const lastW = white.frames().slice(-1)[0];
      const lastB = black.frames().slice(-1)[0];
      say('takeback-cancel #' + (r + 1) + ' ' + white.gameId + ': white ends at ' + short({ s: lastW.s, hm: lastW.hm, c: lastW.c, on: lastW.on }) +
        ', black at ' + short({ s: lastB.s, hm: lastB.hm, c: lastB.c, on: lastB.on }));
      expect(lastW.hm === lastB.hm && lastW.s === lastB.s, 'both boards agree after the race');
      // Whoever is to move now can move: the board is not wedged.
      const reverted = lastW.hm === 2;
      const ok = reverted ? await play(white, black, ['d2d4'], 3) : await play(white, black, ['b8c6'], 4);
      expect(ok, 'the game goes on after the race (' + (reverted ? 'reverted' : 'not reverted') + ')');
      report(white, black, 'takeback-cancel #' + (r + 1));
      white.act('OFFER', 'RESIGN', { rn: 1 });
      await white.wait(white.game(isTerminal), 5000, 'the resignation', 0);
    }
    white.close();
    black.close();
  },

  async 'takeback-move'() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    const tab = new Player('black-tab2', WHITE_URL, be);
    for (let r = 0; r < ROUNDS; r++) {
      const gameId = await startGame(white, black);
      tab.watchGame(gameId);
      if (!tab.open) await tab.connect();
      must(await play(white, black, ['e2e4', 'e7e5', 'g1f3'], 1), 'three plies played');
      white.act('OFFER', 'REVERT_MOVE', { rn: 1 });
      const offer = await tab.wait(tab.game((f) => f.s === 'OFFER_REVERT_MOVE'), 5000, 'the takeback request', 0);
      must(!!offer, 'the takeback request reached the second tab');
      black.act('CONFIRM', 'REVERT_MOVE', { rn: 1, oid: offer.body.oid });
      tab.move('b8c6', 4, 1);
      await delay(2500);
      const f = white.frames().slice(-1)[0];
      say('takeback-move #' + (r + 1) + ' ' + gameId + ': white ends at ' + short({ s: f.s, hm: f.hm, c: f.c, lm: f.lm && f.lm.u, on: f.on }) +
        '; black tab1 errors ' + JSON.stringify(black.errors().map((m) => short(m.body))) + ', tab2 errors ' + JSON.stringify(tab.errors().map((m) => short(m.body))));
      const fb = black.frames().slice(-1)[0];
      const ft = tab.frames().slice(-1)[0];
      expect(f.hm === fb.hm && f.hm === ft.hm && f.s === fb.s, 'all three sockets agree after the race');
      expect(f.on == null, 'no offer is left standing');
      const ok = f.hm === 2 ? await play(white, black, ['d2d4'], 3) : await play(white, black, ['f1c4'], 5);
      expect(ok, 'the game goes on after the race');
      white.act('OFFER', 'RESIGN', { rn: 1 });
      await white.wait(white.game(isTerminal), 5000, 'the resignation', 0);
    }
    for (const p of [white, black, tab]) p.close();
  },

  async 'rematch-both'() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    for (let r = 0; r < ROUNDS; r++) {
      await startGame(white, black);
      must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played');
      white.act('OFFER', 'RESIGN', { rn: 1 });
      must(!!(await black.wait(black.game(isTerminal), 5000, 'the resignation', 0)), 'round 1 over');
      white.act('OFFER', 'REMATCH', { rn: 1 });
      black.act('OFFER', 'REMATCH', { rn: 1 });
      await delay(2500);
      const offers = white.frames().filter((f) => f.ro === true).map((f) => f.on);
      const r2 = white.frames().filter((f) => f.rn === 2);
      say('rematch-both #' + (r + 1) + ' ' + white.gameId + ': offers seen ' + JSON.stringify(offers) + ', round 2 frames ' + r2.length +
        '; errors white ' + JSON.stringify(white.errors().map((m) => short(m.body))) + ' black ' + JSON.stringify(black.errors().map((m) => short(m.body))));
      // Whatever stands, it must be answerable, and answering it must open exactly one round 2.
      let last = white.frames().slice(-1)[0];
      if (last.rn === 1 && last.ro === true) {
        const answerer = last.on === white.nickname ? black : white;
        answerer.act('CONFIRM', 'REMATCH', { rn: 1, oid: last.oid });
        await delay(2500);
        last = white.frames().slice(-1)[0];
      }
      const starts = white.frames().filter((f) => f.rn === 2 && isFull(f) && f.hm === 0 && f.s === 'START');
      expect(last.rn === 2 && starts.length >= 1, 'a single round 2 opened (' + starts.length + ' START frames)');
      white.act('OFFER', 'CANCEL_GAME', { rn: 2 });
      black.act('OFFER', 'CANCEL_GAME', { rn: 2 });
      await delay(1500);
    }
    white.close();
    black.close();
  },

  async 'rematch-confirm2'() {
    await rematchTwoTabs('CONFIRM');
  },

  async 'rematch-decline'() {
    await rematchTwoTabs('CANCEL');
  },

  async matchmaking() {
    // Every player searches on its own replica and answers its own private
    // frames, as a client does; with several VUs the pool holds them all at
    // once, so who meets whom is the matcher's call. Each player prints one
    // MM line per round; the caller checks that every game has exactly two
    // players, who name each other, and nobody is in two games at once.
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const players = [new Player('a', WHITE_URL, we), new Player('b', BLACK_URL, be)];
    for (const p of players) {
      p.watchMine();
      await p.connect();
    }
    await waitStart();
    for (let r = 0; r < ROUNDS; r++) {
      const criteria = { bet: BET, time: 300000, timeIncrement: 0, timeLimit: 'LIMITED', variant: 'CLASSIC', recordable: BET > 0, side: 'RANDOM' };
      const outcomes = await Promise.all(players.map(async (p) => {
        const mark = p.msgs.length;
        const accepted = {};
        const started = http.post(p.url + '/matchmaking', JSON.stringify(criteria), authed(p.token));
        if (started.status !== 200) return { p, error: 'search HTTP ' + started.status + ' ' + started.body };
        const deadline = Date.now() + 45000;
        let cursor = mark;
        while (Date.now() < deadline) {
          const m = await p.wait((x) => x.kind === 'MESSAGE' && x.dest.endsWith('/matchmaking') && x.body && x.body.phase, deadline - Date.now(), null, cursor);
          if (!m) break;
          cursor = p.msgs.indexOf(m) + 1;
          const st = m.body;
          if (st.phase === 'PROPOSED' && st.pairing && !accepted[st.pairing.id]) {
            accepted[st.pairing.id] = true;
            http.put(p.url + '/matchmaking/' + st.pairing.id + '/accept', null, authed(p.token));
          } else if (st.phase === 'MATCHED' && st.gameId) {
            return { p, gameId: st.gameId, pairing: st.pairing && st.pairing.id, opponent: st.pairing && st.pairing.opponent && st.pairing.opponent.nickname, proposals: Object.keys(accepted).length };
          }
        }
        const state = http.get(p.url + '/matchmaking', authed(p.token));
        http.del(p.url + '/matchmaking', null, authed(p.token));
        return { p, error: 'no MATCHED frame in 45 s; state ' + state.body };
      }));
      for (const o of outcomes) {
        if (o.error) {
          say('MM round=' + (r + 1) + ' player=' + o.p.nickname + ' error=' + o.error.substring(0, 300));
          expect(false, 'every searcher was matched');
        } else {
          console.log('MM round=' + (r + 1) + ' player=' + o.p.nickname + ' game=' + o.gameId + ' opponent=' + o.opponent + ' pairing=' + o.pairing + ' proposals=' + o.proposals);
          console.log('CLUSTER_GAME=' + o.gameId);
        }
      }
      // End every board before the next round: an abort below two plies.
      await delay(1500);
      for (const o of outcomes) {
        if (!o.gameId) continue;
        o.p.watchGame(o.gameId);
      }
      await delay(1000);
      for (const o of outcomes) {
        if (o.gameId && o.p.open) { o.p.gameId = o.gameId; o.p.act('OFFER', 'CANCEL_GAME', { rn: 1 }); }
      }
      await delay(2000);
    }
    for (const p of players) p.close();
  },

  async chat() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    white.watchMine();
    black.watchMine();
    const gameId = await startGame(white, black);
    white.send('/app/game/' + gameId + '/chat', { message: 'hello from replica 1' });
    const heard = await black.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/chat') && short(m.body).indexOf('hello from replica 1') >= 0, 5000, 'white\'s line', 0);
    expect(!!heard, 'a chat line sent on one replica reaches the player on the other');
    // A refused line: too long for the policy.
    black.send('/app/game/' + gameId + '/chat', { message: 'x'.repeat(5000) });
    const refused = await black.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/chat/errors'), 5000, 'the refusal', 0);
    await delay(1000);
    expect(!!refused, 'a refused line is told to its sender (' + (refused ? short(refused.body) : 'nothing') + ')');
    expect(!white.msgs.some((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/chat/errors')), 'and not to the other player');
    // A notification raised on one replica, for a socket on the other.
    const mark = black.msgs.length;
    const fr = http.post(white.url + '/friends/' + black.id, null, authed(white.token));
    const note = await black.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/notifications'), 5000, 'the friend request notification', mark);
    say('chat: friend request HTTP ' + fr.status + ', notification ' + (note ? short(note.body) : 'none'));
    expect(fr.status !== 200 || !!note, 'a notification raised on one replica reaches the socket on the other');
    http.del(white.url + '/friends/' + black.id + '/request', null, authed(white.token));
    white.act('OFFER', 'CANCEL_GAME', { rn: 1 });
    await delay(1000);
    report(white, black, 'chat');
    white.close();
    black.close();
  },

  async ghost() {
    // Replica 1 dies with white's socket on it (no DISCONNECT); white comes
    // back on replica 2, plays on, then leaves for good. Its last disconnect
    // must arm the grace window and forfeit it — unless the dead replica's
    // session id is still in white's presence set.
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    const gameId = await startGame(white, black);
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played');
    white.autoReconnect = false;
    console.log('CLUSTER_MARK=disrupt ghost');
    await white.wait((m) => m.kind === 'CLOSED', 20000, 'the killed replica dropping white', 0);
    const killed = Date.now();
    const awayFrom = black.msgs.length;
    await delay(GHOST_AWAY_MS);
    white.url = BLACK_URL;
    white.watchGame(gameId);
    await white.connect(wsOf(BLACK_URL));
    must(await play(white, black, ['g1f3', 'b8c6'], 3), 'the game goes on after white came back on replica 2');
    const isPresence = (online) => (m) => m.kind === 'MESSAGE' && m.dest.endsWith('/presence') && m.body && m.body.wo === online;
    const awayDark = black.msgs.slice(awayFrom).find(isPresence(false));
    const back = awayDark ? black.msgs.slice(awayFrom).find((m) => m.at >= awayDark.at && isPresence(true)(m)) : null;
    say('ghost: away ' + (Date.now() - killed) + ' ms; ' + (awayDark
      ? 'the crash was found while white was away (+' + (awayDark.at - killed) + ' ms), ' + (back ? 'back online +' + (back.at - killed) + ' ms' : 'NEVER back online')
      : 'white was back before the crash was found'));
    if (awayDark) expect(!!back, 'white coming back stands down the window the crash opened');
    // Only from here on: a frame from white's time away is not its departure.
    const from = black.msgs.length;
    const left = Date.now();
    white.close();
    const dark = await black.wait(isPresence(false), DETECT_MS + 10000, 'white offline', from);
    const end = await black.wait(black.game(isTerminal), GRACE_MS + DETECT_MS + 20000, 'the forfeit', from);
    const waited = end ? end.at - left : null;
    say('ghost: white offline frame ' + (dark ? '+' + (dark.at - left) + ' ms' : 'NEVER') +
      '; ending ' + (end ? end.body.s + ' +' + waited + ' ms' : 'NONE within ' + (GRACE_MS + DETECT_MS + 20000) + ' ms') +
      ' (grace ' + GRACE_MS + ', detection up to ' + DETECT_MS + ')');
    expect(!!dark, 'black is told white went offline after white leaves for good');
    expect(end && end.body.s === 'FORFEIT' && end.body.w === 'BLACK', 'white forfeits after the grace window');
    expect(waited !== null && waited >= GRACE_MS - 1000 && waited <= GRACE_MS + DETECT_MS + 10000,
      'the forfeit came a grace window after white left, or after the crash was found (' + waited + ' ms)');
    if (!end) black.act('OFFER', 'RESIGN', { rn: 1 });
    await delay(1000);
    black.close();
  },

  async maintenance() {
    // The wall goes up mid-game with white to move on a short clock. Nobody
    // can move behind it, and every clock stands still while it is up and for
    // the resume grace after it (EG-505): no game may end behind it, and once
    // it is down the game goes on with the time white had when it went up.
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    for (const p of [white, black]) { p.autoReconnect = true; }
    const gameId = await startGame(white, black, { time: CLOCK_MS });
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played, white to move');
    const clockFrom = white.msgs.find(white.game((f) => f.hm >= 2)).at;
    const raised = Date.now();
    console.log('CLUSTER_MARK=disrupt maintenance');
    const up = await wallSays(true, 30000);
    must(!!up, 'the wall goes up', 'GET /maintenance/status never said enabled');
    say('maintenance: wall up +' + (up - raised) + ' ms after the mark, white on move for ' + (up - clockFrom) + ' ms of its ' + CLOCK_MS);
    if (WALL_AWAY === 'black') {
      // A client that stops retrying behind the wall: its grace window would
      // run out inside a wall longer than GRACE_MS.
      black.autoReconnect = false;
      black.close();
      say('maintenance: black leaves the board as the wall goes up');
    }
    const down = await wallSays(false, TIMEOUT_MS);
    must(!!down, 'the wall comes down', 'GET /maintenance/status still says enabled');
    const behind = [white, black].map((p) => p.msgs.find((m) => p.game(isTerminal)(m) && m.at <= down)).find(Boolean);
    if (WALL_AWAY === 'black') {
      // Only white is at the board to be told; black comes back once the wall is gone.
      await delay(6000);
      black.autoReconnect = true;
      await black.connect();
      say('maintenance: black back at the board +' + (Date.now() - up) + ' ms after the wall went up (grace ' + GRACE_MS + ' ms)');
    }
    say('maintenance: wall down +' + (down - raised) + ' ms after the mark; ' +
      (behind ? 'ENDED behind it: ' + behind.body.s + '/' + behind.body.cr + ' winner ' + behind.body.w : 'nothing ended behind it'));
    expect(!behind, 'no game ends on the clock or a forfeit while the maintenance wall is up');
    // The other replica notices the wall is gone up to 5 s later; the clocks
    // stand still for the resume grace (30 s) after it, which is when the
    // players find their way back.
    await delay(6000);
    for (const p of [white, black]) for (let i = 0; i < 30 && !p.open; i++) await delay(1000);
    must(white.open && black.open, 'both players are back at the board after the wall', 'white ' + white.open + ', black ' + black.open);
    const row = http.get(white.url + '/game/' + gameId);
    say('maintenance: after the wall GET /game ' + row.status + (row.status === 200 ? ' s=' + row.json('s') + ' wt=' + row.json('wt') : ''));
    expect(row.status === 200 && row.json('s') === 'PROGRESS', 'the game is still being played after the wall');
    if (AFTER_WALL === 'flag') {
      // White never moves again. Its clock starts once the resume grace is
      // over, with what it had when the wall went up, and runs out.
      const left = CLOCK_MS - (up - clockFrom);
      const flag = await black.wait(black.game(isTerminal), RESUME_GRACE_MS + CLOCK_MS + 20000, 'the flag after the wall', 0);
      const after = flag ? flag.at - down : null;
      say('maintenance: ending ' + (flag ? flag.body.s + '/' + flag.body.cr + ' winner ' + flag.body.w + ' +' + after + ' ms after the wall came down' : 'none') +
        '; due at +' + (RESUME_GRACE_MS + left) + ' ms (grace ' + RESUME_GRACE_MS + ' + about ' + left + ' left at the wall)');
      expect(!!flag && flag.body.s === 'TIMEOUT' && flag.body.w === 'BLACK', 'white loses on time once its clock runs again');
      expect(after !== null && after >= RESUME_GRACE_MS + left - 3000 && after <= RESUME_GRACE_MS + CLOCK_MS + 5000,
        'not before the resume grace and the time white had at the wall, nor long after (+' + after + ' ms)');
      report(white, black, 'maintenance');
      for (const p of [white, black]) p.close();
      return;
    }
    // 3.Qh5 Nc6 4.Bc4 Nf6 5.Qxf7#
    must(await play(white, black, ['d1h5', 'b8c6', 'f1c4', 'g8f6', 'h5f7'], 3), 'the game goes on after the wall and is played to the end');
    const first = white.frames().find((f) => f.hm >= 3 && f.wt !== undefined);
    const wt = first ? first.wt : null;
    say('maintenance: white\'s first move after the wall leaves wt=' + wt + ' ms; it had at most ' + (CLOCK_MS - (up - clockFrom)) + ' ms when the wall went up');
    expect(wt !== null && wt > CLOCK_MS - 8000, 'white is charged for its own thinking, not for the wall (wt ' + wt + ')');
    const end = await black.wait(black.game(isTerminal), 10000, 'the mate', 0);
    say('maintenance: ending ' + (end ? end.body.s + '/' + end.body.cr + ' winner ' + end.body.w : 'none'));
    expect(!!end && end.body.cr === 'CHECKMATE' && end.body.w === 'WHITE', 'the game ends on the board: white mates');
    report(white, black, 'maintenance');
    for (const p of [white, black]) p.close();
  },

  async 'topic-acl'() {
    // A client publishes only to /app and subscribes only to what it may read
    // (EG-523). Each probe is its own socket on white's replica, since a
    // refusal closes the socket it came on; black listens on the other one.
    const MARK = 'eg523-marker';
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    white.watchMine();
    black.watchMine();
    const gameId = await startGame(white, black);
    const marked = (p) => p.msgs.filter((m) => m.kind === 'MESSAGE' && short(m.body).indexOf(MARK) >= 0);

    const probes = [];
    const probe = async (name, token, act) => {
      const s = await rawSession(name, WHITE_URL, token);
      probes.push(s);
      act(s);
      await delay(3000);
      say('topic-acl: ' + name + ' ' + (s.refused() ? 'refused' : 'accepted') + ' ' + short(s.msgs.map((m) => m.kind + (m.body ? ' ' + short(m.body).substring(0, 80) : ''))));
      return s;
    };

    const guestSend = await probe('guest SEND to the game topic', null, (s) => s.send('/topic/game/' + gameId, MARK));
    const userSend = await probe('white SEND to the game topic', white.token, (s) => s.send('/topic/game/' + gameId, MARK));
    const ownSend = await probe('white SEND to its own topic', white.token, (s) => s.send('/topic/user/' + white.id + '/notifications', MARK));

    // Pattern subscriptions, held while the server notifies black the
    // ordinary way: a friend request from white.
    const patterns = [];
    for (const pattern of ['/topic/#', '/topic/**']) {
      const s = await rawSession('white SUBSCRIBE ' + pattern, WHITE_URL, white.token);
      probes.push(s);
      s.sub(pattern);
      patterns.push({ pattern, s });
    }
    await delay(1000);
    const mark = black.msgs.length;
    const fr = http.post(white.url + '/friends/' + black.id, null, authed(white.token));
    const note = await black.wait((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/notifications'), 5000, 'the friend request notification', mark);
    await delay(2000);
    http.del(white.url + '/friends/' + black.id + '/request', null, authed(white.token));
    for (const { pattern, s } of patterns) {
      const others = s.msgs.filter((m) => m.kind === 'MESSAGE' && m.dest.indexOf('user/' + black.id + '/') >= 0);
      say('topic-acl: SUBSCRIBE ' + pattern + ' ' + (s.refused() ? 'refused' : 'accepted') + ', ' +
        s.msgs.filter((m) => m.kind === 'MESSAGE').length + ' frames, ' + others.length + ' of them from black\'s own topics');
      expect(s.refused(), 'a pattern subscription (' + pattern + ') is refused');
      expect(others.length === 0, 'a pattern subscription hears nothing of black\'s topics (' + pattern + ')');
    }
    say('topic-acl: friend request HTTP ' + fr.status + ', black notified ' + !!note);
    expect(fr.status !== 200 || !!note, 'the server still reaches black\'s own topic');

    // The game itself goes on: a legal move from white's own socket.
    const moved = await play(white, black, ['e2e4'], 1);
    expect(moved, 'a move sent to /app still reaches both replicas');

    say('topic-acl: black heard the marker ' + marked(black).length + ' times, white ' + marked(white).length);
    expect(guestSend.refused(), 'a guest SEND to the game topic is refused');
    expect(userSend.refused(), 'a signed-in SEND to the game topic is refused');
    expect(ownSend.refused(), 'a SEND to one\'s own topic is refused');
    expect(marked(black).length === 0, 'black never hears the marker');
    expect(marked(white).length === 0, 'white\'s own socket never hears the marker');
    expect(white.closes.length === 0 && black.closes.length === 0, 'the players\' own sockets stay open');

    white.act('OFFER', 'CANCEL_GAME', { rn: 1 });
    await delay(1000);
    report(white, black, 'topic-acl');
    for (const s of probes) s.close();
    white.close();
    black.close();
  },

  async cap() {
    // Anonymous STOMP sessions, half on each replica, held open together: how
    // many does the relay (through the artemis TCP balancer) carry?
    const n = parseInt(__ENV.SESSIONS || '600');
    let connected = 0;
    let refused = 0;
    let closedEarly = 0;
    const socks = [];
    await Promise.all(Array.from({ length: n }, (_, i) => new Promise((resolve) => {
      const url = wsOf(i % 2 === 0 ? WHITE_URL : BLACK_URL);
      const ws = new WebSocket(url);
      socks.push(ws);
      let done = false;
      const finish = (ok) => { if (!done) { done = true; ok ? connected++ : refused++; resolve(); } };
      ws.onopen = () => ws.send(frame('CONNECT', { 'accept-version': '1.2', 'heart-beat': '10000,10000', host: '/' }));
      ws.onmessage = (e) => {
        const f = parse(e.data);
        if (f.command === 'CONNECTED') {
          ws.send(frame('SUBSCRIBE', { id: 's', destination: '/topic/games/live' }));
          finish(true);
        } else if (f.command === 'ERROR') finish(false);
      };
      ws.onclose = () => { if (done) closedEarly++; finish(false); };
      ws.onerror = () => finish(false);
      setTimeout(() => finish(false), 20000);
    })));
    say('cap: ' + n + ' sessions asked, ' + connected + ' CONNECTED, ' + refused + ' refused or never answered');
    // Each replica's relay holds one broker connection per session plus its
    // own (EG-506); an image without the gauge reads null and is not judged.
    const gauges = [WHITE_URL, BLACK_URL].map(relayConnections);
    say('cap: relay connections by replica ' + JSON.stringify(gauges));
    if (gauges.every((g) => g !== null)) {
      expect(gauges[0] + gauges[1] === connected + 2, 'the replicas\' relays count ' + connected + ' sessions plus their own (' + (gauges[0] + gauges[1]) + ')');
    }
    const hold = parseInt(__ENV.HOLD_MS || '15000');
    say('cap: holding ' + hold + ' ms');
    await delay(hold);
    say('cap: ' + closedEarly + ' of the connected closed during the hold');
    expect(connected === n, 'all ' + n + ' sessions connected (' + connected + ')');
    for (const ws of socks) { try { ws.close(); } catch (e) {} }
  },

  async 'revoked-token'() {
    // A token whose session was revoked opens a guest's socket and nothing
    // more, on either replica (EG-535): white's own topics refuse it, and
    // since EG-537 its CONNECTED is answered SESSION_REVOKED and the socket
    // closed. The session that revoked it keeps its own socket. White signs
    // in a second time on black's replica; the first session revokes that
    // one on white's.
    const [we] = pairFor(0);
    const live = new Player('white', WHITE_URL, we);
    const revoked = new Player('white-2', BLACK_URL, we);
    const listed = http.get(revoked.url + '/user/@me/sessions', authed(revoked.token));
    must(listed.status === 200, 'GET /user/@me/sessions', 'HTTP ' + listed.status + ' ' + listed.body);
    const own = listed.json().filter((x) => x.isCurrent === true || x.current === true);
    must(own.length === 1, 'the second session is listed as the current one', listed.body);
    const gone = http.del(live.url + '/user/@me/sessions/' + own[0].id, null, authed(live.token));
    must(gone.status === 200 || gone.status === 204, 'DELETE /user/@me/sessions/{id}', 'HTTP ' + gone.status + ' ' + gone.body);
    const me = http.get(revoked.url + '/user/@me', authed(revoked.token));
    say('revoked-token: session ' + own[0].id + ' revoked through white\'s replica; GET /user/@me with its token: HTTP ' + me.status);
    expect(me.status === 401 || me.status === 403, 'the revoked token is anonymous on HTTP');

    const own_topic = '/topic/user/' + live.id + '/notifications';
    for (const [label, url] of [['white\'s replica', WHITE_URL], ['black\'s replica', BLACK_URL]]) {
      for (const [who, token, refusedOk] of [['revoked', revoked.token, true], ['live', live.token, false]]) {
        const s = await rawSession(who + ' token at ' + label, url, token);
        s.sub(own_topic);
        await delay(2000);
        say('revoked-token: the ' + who + ' token\'s socket at ' + label + ' ' + (s.refused() ? 'was refused' : 'follows') + ' ' + own_topic +
          ' ' + short(s.msgs.map((m) => m.kind + (m.body ? ' ' + short(m.body).substring(0, 80) : ''))));
        expect(s.refused() === refusedOk, refusedOk
          ? 'a revoked token\'s socket may not follow the user\'s own topic (' + label + ')'
          : 'a live token\'s socket follows the user\'s own topic (' + label + ')');
        s.close();
      }
    }
  },

  async 'revoked-socket'() {
    // A revoke closes the sockets its session already had open (EG-537): at
    // once on the replica that handles it, within one presence sweep on the
    // other, each told SESSION_REVOKED. White signs in twice: session A, whose
    // sockets wait on both replicas, and session B, which revokes A through
    // white's replica and keeps its own sockets on both.
    const [we, be] = pairFor(0);
    const b = new Player('white-B', WHITE_URL, we);
    const a = new Player('white-A', BLACK_URL, we);
    const black = new Player('black', BLACK_URL, be);
    const listed = http.get(a.url + '/user/@me/sessions', authed(a.token));
    must(listed.status === 200, 'GET /user/@me/sessions', 'HTTP ' + listed.status + ' ' + listed.body);
    const own = listed.json().filter((x) => x.isCurrent === true || x.current === true);
    must(own.length === 1, 'session A is listed as the current one', listed.body);

    const topic = '/topic/user/' + b.id + '/notifications';
    const sockets = [];
    for (const [who, token] of [['A', a.token], ['B', b.token]]) {
      for (const [label, url] of [['white\'s replica', WHITE_URL], ['black\'s replica', BLACK_URL]]) {
        const s = await rawSession(who + '\'s socket at ' + label, url, token);
        s.who = who;
        s.label = label;
        s.sub(topic);
        sockets.push(s);
      }
    }
    await delay(2000);
    for (const s of sockets) must(!s.refused(), s.name + ' follows white\'s own topic before the revoke', short(s.msgs));

    const t0 = Date.now();
    const gone = http.del(b.url + '/user/@me/sessions/' + own[0].id, null, authed(b.token));
    must(gone.status === 200 || gone.status === 204, 'DELETE /user/@me/sessions/{id}', 'HTTP ' + gone.status + ' ' + gone.body);
    const ofA = sockets.filter((s) => s.who === 'A');
    const ofB = sockets.filter((s) => s.who === 'B');
    const closedAfter = (s) => {
      const c = s.msgs.find((m) => m.kind === 'CLOSED');
      return c ? c.at - t0 : null;
    };
    const told = (s) => s.msgs.some((m) => m.kind === 'ERROR' && m.body.indexOf('SESSION_REVOKED') === 0);
    const deadline = t0 + SWEEP_MS + 5000;
    while (Date.now() < deadline && ofA.some((s) => closedAfter(s) === null)) await delay(100);
    for (const s of ofA) {
      say('revoked-socket: ' + s.name + ' ' + (closedAfter(s) === null ? 'still open' : 'closed ' + closedAfter(s) + ' ms after the revoke') +
        ', ' + short(s.msgs.filter((m) => m.kind !== 'MESSAGE').map((m) => m.kind + (m.body ? ' ' + m.body : ''))));
      expect(told(s), s.name + ' is told its session is revoked');
    }
    const here = closedAfter(ofA.find((s) => s.label === 'white\'s replica'));
    const there = closedAfter(ofA.find((s) => s.label === 'black\'s replica'));
    expect(here !== null && here < 2000, 'A\'s socket on the replica that handled the revoke closes at once');
    expect(there !== null && there <= SWEEP_MS + 2000, 'A\'s socket on the other replica closes within one presence sweep');

    // B's sockets stay open and still hear white's own topic: a friend
    // request from black notifies white.
    const marks = ofB.map((s) => s.msgs.length);
    const fr = http.post(black.url + '/friends/' + b.id, null, authed(black.token));
    await delay(3000);
    http.del(black.url + '/friends/' + b.id + '/request', null, authed(black.token));
    expect(fr.status === 200, 'black\'s friend request to white (HTTP ' + fr.status + ')');
    ofB.forEach((s, i) => {
      const heard = s.msgs.slice(marks[i]).filter((m) => m.kind === 'MESSAGE');
      say('revoked-socket: ' + s.name + ' is ' + (s.open ? 'open' : 'closed') + ', heard ' + heard.length + ' notification(s) after the revoke');
      expect(s.open && !s.refused(), s.name + ' stays open');
      expect(heard.length > 0, s.name + ' still hears white\'s notifications');
    });

    // A socket opened with A's token now: told and closed at its CONNECTED,
    // so a client that slept through the revoke signs out instead of looping.
    for (const [label, url] of [['white\'s replica', WHITE_URL], ['black\'s replica', BLACK_URL]]) {
      const s = await rawSession('A\'s token again at ' + label, url, a.token);
      await delay(2000);
      say('revoked-socket: ' + s.name + ': ' + short(s.msgs.map((m) => m.kind + (m.body ? ' ' + m.body : ''))));
      expect(told(s) && !s.open, 'a new socket with A\'s token is told its session is revoked, and closed (' + label + ')');
      s.close();
    }
    for (const s of sockets) s.close();
  },

  async 'logout'() {
    // Signing out ends the session (EG-538). It used to end nothing: the
    // client forgot its tokens and the server never heard of it, so a copy of
    // them kept working, for as long as the refresh token lasted. White signs
    // in on black's replica (session A), with a socket on both replicas, and
    // on white's (session B); A signs out through white's replica.
    const [we] = pairFor(0);
    const b = new Player('white-B', WHITE_URL, we);
    const a = new Player('white-A', BLACK_URL, we);
    const topic = '/topic/user/' + a.id + '/notifications';
    const sockets = [];
    for (const [label, url] of [['white\'s replica', WHITE_URL], ['black\'s replica', BLACK_URL]]) {
      const s = await rawSession('A\'s socket at ' + label, url, a.token);
      s.label = label;
      s.sub(topic);
      sockets.push(s);
    }
    await delay(2000);
    for (const s of sockets) must(!s.refused(), s.name + ' follows white\'s own topic before the sign-out', short(s.msgs));
    const before = http.get(a.url + '/user/@me/sessions', authed(a.token));
    must(before.status === 200, 'A\'s token works before the sign-out', 'HTTP ' + before.status);
    const own = before.json().filter((x) => x.isCurrent === true || x.current === true);
    must(own.length === 1, 'session A is listed as the current one', before.body);

    const pair = JSON.stringify({ accessToken: a.token, refreshToken: a.refreshToken });
    const t0 = Date.now();
    const out = http.post(WHITE_URL + '/auth/logout', pair, authed(a.token));
    say('logout: A signed out through white\'s replica: HTTP ' + out.status);
    expect(out.status === 204, 'POST /auth/logout answers 204');

    const closedAfter = (s) => {
      const c = s.msgs.find((m) => m.kind === 'CLOSED');
      return c ? c.at - t0 : null;
    };
    const told = (s) => s.msgs.some((m) => m.kind === 'ERROR' && m.body.indexOf('SESSION_REVOKED') === 0);
    const deadline = t0 + SWEEP_MS + 5000;
    while (Date.now() < deadline && sockets.some((s) => closedAfter(s) === null)) await delay(100);
    for (const s of sockets) {
      say('logout: ' + s.name + ' ' + (closedAfter(s) === null ? 'still open' : 'closed ' + closedAfter(s) + ' ms after the sign-out') +
        ', ' + short(s.msgs.filter((m) => m.kind !== 'MESSAGE').map((m) => m.kind + (m.body ? ' ' + m.body : ''))));
      expect(told(s), s.name + ' is told its session is revoked');
    }
    const here = closedAfter(sockets.find((s) => s.label === 'white\'s replica'));
    const there = closedAfter(sockets.find((s) => s.label === 'black\'s replica'));
    expect(here !== null && here < 2000, 'A\'s socket on the replica that handled the sign-out closes at once');
    expect(there !== null && there <= SWEEP_MS + 2000, 'A\'s socket on the other replica closes within one presence sweep');

    for (const [label, url] of [['white\'s replica', WHITE_URL], ['black\'s replica', BLACK_URL]]) {
      const me = http.get(url + '/user/@me/sessions', authed(a.token));
      const refreshed = http.post(url + '/auth/token', pair, { headers: { 'Content-Type': 'application/json' } });
      say('logout: at ' + label + ' A\'s token: HTTP ' + me.status + '; its refresh: HTTP ' + refreshed.status);
      expect(me.status === 401, 'A\'s access token is anonymous on HTTP (' + label + ')');
      expect(refreshed.status === 401, 'A\'s refresh token is refused (' + label + ')');

      const s = await rawSession('A\'s token again at ' + label, url, a.token);
      await delay(2000);
      say('logout: ' + s.name + ': ' + short(s.msgs.map((m) => m.kind + (m.body ? ' ' + m.body : ''))));
      expect(told(s) && !s.open, 'a new socket with A\'s token is refused (' + label + ')');
      s.close();
    }

    // B was not signed out: its token works, and A is gone from its list.
    const listed = http.get(b.url + '/user/@me/sessions', authed(b.token));
    say('logout: B\'s sessions: HTTP ' + listed.status + ' ' + short(listed.body));
    expect(listed.status === 200, 'B\'s token still works');
    expect(listed.status === 200 && listed.json().every((x) => x.id !== own[0].id), 'A is no longer among white\'s sessions');

    const again = http.post(WHITE_URL + '/auth/logout', pair, { headers: { 'Content-Type': 'application/json' } });
    say('logout: a second sign-out with A\'s tokens: HTTP ' + again.status);
    expect(again.status === 204, 'a second sign-out answers 204 too');
    for (const s of sockets) s.close();
  },

  async 'subscribe-snapshot'() {
    // The answer to a SUBSCRIBE goes to the subscriber alone (EG-536). Guests
    // open the board, one on each replica, then black takes its subscription
    // again, as a client recovering from a desync does: each of them gets one
    // full frame of the board as it stands, and nobody else in the room any.
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    const gameId = await startGame(white, black);
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies across both replicas');
    await delay(1000);
    const board = '/topic/game/' + gameId;
    const presence = board + '/presence';
    const full = (p, from) => p.msgs.slice(from).filter((m) => m.kind === 'MESSAGE' && m.dest === board && isFull(m.body));
    const on = (p, dest, from) => p.msgs.slice(from).filter((m) => m.kind === 'MESSAGE' && m.dest === dest);
    let mark = { white: white.msgs.length, black: black.msgs.length };

    const guests = [];
    for (const [label, url] of [['white\'s replica', WHITE_URL], ['black\'s replica', BLACK_URL]]) {
      const g = await rawSession('guest at ' + label, url, null);
      g.label = label;
      g.boardSub = g.sub(board);
      g.presenceSub = g.sub(presence);
      guests.push(g);
    }
    await delay(3000);
    for (const g of guests) {
      const boards = g.msgs.filter((m) => m.kind === 'MESSAGE' && m.sub === g.boardSub && isFull(m.body));
      const tables = g.msgs.filter((m) => m.kind === 'MESSAGE' && m.sub === g.presenceSub);
      say('subscribe-snapshot: guest at ' + g.label + ' got ' + boards.length + ' board frame(s) at ply ' +
        boards.map((m) => m.body.hm).join(',') + ', ' + tables.length + ' presence frame(s)');
      expect(boards.length === 1 && boards[0].body.hm === 2, 'a guest opening the board gets it once, as it stands (' + g.label + ')');
      expect(tables.length === 1, 'a guest gets the table\'s presence once (' + g.label + ')');
    }
    for (const p of [white, black]) {
      say('subscribe-snapshot: ' + p.name + ' got ' + full(p, mark[p.name]).length + ' board snapshot(s) and ' +
        on(p, presence, mark[p.name]).length + ' presence frame(s) while the guests subscribed');
      expect(full(p, mark[p.name]).length === 0, p.name + ' gets no snapshot when guests open the board');
      expect(on(p, presence, mark[p.name]).length === 0, p.name + ' gets no presence frame when guests open the board');
    }

    // Black takes its board subscription again, on its own replica.
    mark = { white: white.msgs.length, black: black.msgs.length };
    const id = Object.keys(black.subs).filter((k) => black.subs[k] === board)[0];
    black.ws.send(frame('UNSUBSCRIBE', { id }));
    black.ws.send(frame('SUBSCRIBE', { id, destination: board }));
    await delay(3000);
    say('subscribe-snapshot: on black\'s new subscription black got ' + full(black, mark.black).length + ', white ' +
      full(white, mark.white).length + ' board snapshot(s)');
    expect(full(black, mark.black).length === 1, 'black gets its own snapshot on subscribing again');
    expect(full(white, mark.white).length === 0, 'white gets nothing when black subscribes again');
    for (const g of guests) {
      expect(g.msgs.filter((m) => m.kind === 'MESSAGE' && m.sub === g.boardSub && isFull(m.body)).length === 1,
        'the guest at ' + g.label + ' gets nothing when black subscribes again');
    }

    // The room still hears the game itself.
    expect(await play(white, black, ['g1f3'], 3), 'the game goes on across both replicas');
    await delay(1000);
    for (const g of guests) {
      expect(g.msgs.some((m) => m.kind === 'MESSAGE' && m.sub === g.boardSub && m.body && m.body.hm === 3),
        'the guest at ' + g.label + ' sees the next move');
    }
    expect(white.closes.length === 0 && black.closes.length === 0, 'the players\' own sockets stay open');

    white.act('OFFER', 'RESIGN', { rn: 1 });
    await delay(1000);
    report(white, black, 'subscribe-snapshot');
    for (const g of guests) g.close();
    white.close();
    black.close();
  },

  async 'double-accept'() {
    // One staked public lobby, two players accepting at once through the two
    // replicas: exactly one seat, one escrow kept.
    const pairs = PAIRS;
    must(pairs.length >= 2, 'two pairs: the creator and one acceptor from the first, the second acceptor from the second');
    const creator = new Player('creator', WHITE_URL, pairs[0][0]);
    const x = new Player('x', WHITE_URL, pairs[0][1]);
    const y = new Player('y', BLACK_URL, pairs[1][1]);
    for (let r = 0; r < ROUNDS; r++) {
      const created = http.post(creator.url + '/lobby', JSON.stringify({
        bet: BET, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED', ratingRangeMin: -2000, ratingRangeMax: 2000,
        variant: 'CLASSIC', recordable: BET > 0, side: 'WHITE', type: 'PUBLIC',
      }), authed(creator.token));
      must(created.status === 200 || created.status === 201, 'POST /lobby (public)', 'HTTP ' + created.status + ' ' + created.body);
      const id = created.json('id');
      const [rx, ry] = await Promise.all([
        http.asyncRequest('PUT', x.url + '/lobby/' + id + '/accept', null, authed(x.token)),
        http.asyncRequest('PUT', y.url + '/lobby/' + id + '/accept', null, authed(y.token)),
      ]);
      console.log('CLUSTER_GAME=' + id);
      console.log('DOUBLE id=' + id + ' x=' + rx.status + ' y=' + ry.status);
      await delay(1500);
      // End whatever started: the creator aborts below two plies.
      creator.watchGame(id);
      if (!creator.open) await creator.connect();
      await delay(1000);
      if (__ENV.PLAY_OUT === '1') {
        // Play the board the game row seated: white e2e4, its black e7e5, then
        // white resigns, so the ledger says who was paid for it.
        const g = http.get(creator.url + '/game/' + id);
        const bp = g.status === 200 ? g.json('bp') : null;
        const seated = bp === x.nickname ? x : bp === y.nickname ? y : null;
        console.log('PLAYOUT id=' + id + ' game_black=' + bp + ' lobby_accepted=' + http.get(creator.url + '/lobby/' + id, authed(creator.token)).json('acceptedNickname'));
        if (seated) {
          seated.watchGame(id);
          if (!seated.open) await seated.connect();
          await delay(800);
          if (await play(creator, seated, ['e2e4', 'e7e5'], 1)) {
            creator.act('OFFER', 'RESIGN', { rn: 1 });
            await seated.wait(seated.game(isTerminal), 5000, 'the resignation', 0);
          }
          seated.close();
          seated.subs = {};
          seated.watchingErrors = false;
        }
      } else {
        creator.act('OFFER', 'CANCEL_GAME', { rn: 1 });
      }
      await delay(1500);
    }
    creator.close();
  },

  async 'two-games'() {
    // One player in two rated games on two replicas, resigning both at the same
    // instant: both settlements touch that player's one user_ratings row. The
    // caller compares games_count before and after (+2) and the rating history.
    must(PAIRS.length >= 2, 'two pairs: the player and one opponent from the first, the second opponent from the second');
    const p1 = new Player('p@r1', WHITE_URL, PAIRS[0][0]);
    const p2 = new Player('p@r2', BLACK_URL, PAIRS[0][0]);
    const q1 = new Player('q1', BLACK_URL, PAIRS[0][1]);
    const q2 = new Player('q2', WHITE_URL, PAIRS[1][1]);
    for (let r = 0; r < ROUNDS; r++) {
      const g1 = await startGame(p1, q1);
      const g2 = await startGame(p2, q2);
      must(await play(p1, q1, ['e2e4', 'e7e5'], 1), 'two plies on board 1');
      must(await play(p2, q2, ['d2d4', 'd7d5'], 1), 'two plies on board 2');
      console.log('TWO round=' + (r + 1) + ' g1=' + g1 + ' g2=' + g2 + ' player=' + p1.nickname);
      p1.act('OFFER', 'RESIGN', { rn: 1 });
      p2.act('OFFER', 'RESIGN', { rn: 1 });
      const ends = await Promise.all([q1.wait(q1.game(isTerminal), 8000, 'board 1 ending', 0), q2.wait(q2.game(isTerminal), 8000, 'board 2 ending', 0)]);
      expect(ends.every(Boolean), 'both boards ended');
      await delay(1500);
    }
    for (const p of [p1, p2, q1, q2]) p.close();
  },

  async 'running-list'() {
    // One player in two games, each change on its own replica, both changing
    // the player's running-games list at once (EG-517). RUNNING_RACE=flag:
    // board 1's clock runs out (the sweep settles it, in its transaction) and
    // RACE_AFTER_MS later the player resigns board 2 on the other replica --
    // the caller holds every TIMEOUT's commit for a while (a stand-only
    // deferred trigger), so the resignation lands inside it. RUNNING_RACE=
    // resign: the player resigns both at the same instant, one per replica.
    // Then the last list pushed to each of the player's sockets, and the
    // snapshot a fresh subscription gets on each replica, must be what the
    // games' rows say: nothing running.
    must(PAIRS.length >= 2, 'two pairs: the player and one opponent from the first, the second opponent from the second');
    const p1 = new Player('p@r1', WHITE_URL, PAIRS[0][0]);
    const p2 = new Player('p@r2', BLACK_URL, PAIRS[0][0]);
    const q1 = new Player('q1', BLACK_URL, PAIRS[0][1]);
    const q2 = new Player('q2', WHITE_URL, PAIRS[1][1]);
    const race = (__ENV.RUNNING_RACE || 'flag').trim();
    const raceAfterMs = parseInt(__ENV.RACE_AFTER_MS || '1500');
    const running = '/topic/user/' + p1.id + '/running';
    const ids = (list) => (Array.isArray(list) ? list.map((g) => g.id) : ['not a list: ' + short(list)]);
    for (const p of [p1, p2]) {
      p.watchMine();
      await p.connect();
    }
    let bad = 0;
    for (let r = 0; r < ROUNDS; r++) {
      const from = [p1.msgs.length, p2.msgs.length];
      const g1 = await startGame(p1, q1, { time: race === 'flag' ? CLOCK_MS : 600000 });
      const g2 = await startGame(p2, q2, { time: 600000 });
      must(await play(p2, q2, ['d2d4', 'd7d5'], 1), 'two plies on board 2');
      must(await play(p1, q1, ['e2e4', 'e7e5'], 1), 'two plies on board 1');
      if (race === 'flag') {
        // White's clock on board 1 runs from black's reply.
        const armed = p1.msgs.find(p1.game((f) => f.hm >= 2)).at;
        await delay(Math.max(0, armed + CLOCK_MS + raceAfterMs - Date.now()));
        p2.act('OFFER', 'RESIGN', { rn: 1 });
      } else {
        p1.act('OFFER', 'RESIGN', { rn: 1 });
        p2.act('OFFER', 'RESIGN', { rn: 1 });
      }
      const ends = await Promise.all([q1.wait(q1.game(isTerminal), 15000, 'board 1 ending', 0), q2.wait(q2.game(isTerminal), 15000, 'board 2 ending', 0)]);
      must(ends.every(Boolean), 'both boards ended');
      // Past any commit the caller holds, and the pushes after it.
      await delay(parseInt(__ENV.SETTLE_MS || '5000'));
      const rows = [g1, g2].map((id) => http.get(p1.url + '/game/' + id).json('s'));
      const expected = [g1, g2].filter((id, i) => ['START', 'PROGRESS', 'OFFER_DRAW', 'OFFER_REVERT_MOVE', 'REVERT_MOVE', 'OFFER_REMATCH'].indexOf(rows[i]) >= 0);
      const pushed = [p1, p2].map((p, i) => {
        const last = p.msgs.slice(from[i]).filter((m) => m.kind === 'MESSAGE' && m.dest === running).slice(-1)[0];
        return last ? ids(last.body) : ['no push'];
      });
      const fresh = [];
      for (const url of [WHITE_URL, BLACK_URL]) {
        const s = await rawSession('fresh', url, p1.token);
        s.sub(running);
        const deadline = Date.now() + 5000;
        while (Date.now() < deadline && !s.msgs.some((m) => m.kind === 'MESSAGE')) await delay(100);
        const snap = s.msgs.find((m) => m.kind === 'MESSAGE');
        fresh.push(snap ? ids(snap.body) : ['no snapshot']);
        s.close();
      }
      const same = (list) => JSON.stringify(list.slice().sort()) === JSON.stringify(expected.slice().sort());
      const ok = pushed.every(same) && fresh.every(same);
      if (!ok) bad++;
      console.log('RUNNING race=' + race + ' round=' + (r + 1) + ' g1=' + g1 + ':' + rows[0] + ' g2=' + g2 + ':' + rows[1] +
        ' db=' + JSON.stringify(expected) + ' lastPush r1=' + JSON.stringify(pushed[0]) + ' r2=' + JSON.stringify(pushed[1]) +
        ' fresh r1=' + JSON.stringify(fresh[0]) + ' r2=' + JSON.stringify(fresh[1]) + (ok ? ' OK' : ' MISMATCH'));
      expect(ok, 'round ' + (r + 1) + ': the last push to each socket and a fresh snapshot on each replica read the rows');
      await delay(1000);
    }
    console.log('RUNNING race=' + race + ' rounds=' + ROUNDS + ' mismatches=' + bad);
    for (const p of [p1, p2, q1, q2]) p.close();
  },

  async 'running-lock'() {
    // The caller holds running_games_lock:{white's id} for 30 s just before
    // this starts, as a replica that died holding the Redisson lock leaves it
    // (EG-517). White challenges, black accepts: the game is made by the
    // ready listener, in its transaction, which used to take that lock before
    // it committed. The game must exist, and be in white's list, at once.
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    for (const p of [white, black]) {
      p.watchMine();
      await p.connect();
    }
    const gameId = challenge(white, black, { time: 600000 });
    const accepted = Date.now();
    let rowAt = 0;
    for (let i = 0; i < 450 && !rowAt; i++) {
      if (http.get(black.url + '/game/' + gameId).status === 200) rowAt = Date.now(); else await delay(100);
    }
    const listed = await white.wait((m) => m.kind === 'MESSAGE' && m.dest === '/topic/user/' + white.id + '/running' &&
      Array.isArray(m.body) && m.body.some((g) => g.id === gameId), 45000, 'the new game in the running list', 0);
    console.log('RUNNING_LOCK game=' + gameId + ' rowAfterAcceptMs=' + (rowAt ? rowAt - accepted : 'never') +
      ' listedAfterAcceptMs=' + (listed ? listed.at - accepted : 'never'));
    expect(rowAt > 0 && rowAt - accepted < 3000, 'the game exists within 3 s of the accept, whatever lock is held');
    expect(!!listed && listed.at - accepted < 3000, 'the game is in white\'s running list within 3 s of the accept');
    white.watchGame(gameId);
    await delay(500);
    white.act('OFFER', 'CANCEL_GAME', { rn: 1 });
    await delay(1000);
    for (const p of [white, black]) p.close();
  },

  async 'online-flags'() {
    // The creator's only socket is on replica 2; the lobby list is read through
    // each replica. Both must say the creator is online.
    const [we, be] = pairFor(0);
    const creator = new Player('creator', BLACK_URL, we);
    const reader = new Player('reader', WHITE_URL, be);
    await creator.connect();
    await delay(1000);
    const created = http.post(creator.url + '/lobby', JSON.stringify({
      bet: 0, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED', ratingRangeMin: -2000, ratingRangeMax: 2000,
      variant: 'CLASSIC', recordable: false, side: 'WHITE', type: 'PUBLIC',
    }), authed(creator.token));
    must(created.status === 200 || created.status === 201, 'POST /lobby (public)', 'HTTP ' + created.status);
    const id = created.json('id');
    const seen = {};
    for (const [name, url] of [['replica of the socket', BLACK_URL], ['other replica', WHITE_URL]]) {
      const flags = [];
      for (let i = 0; i < 6; i++) {
        const res = http.get(url + '/lobby?status=WAIT&size=50', authed(reader.token));
        const lobby = (res.json('page.content') || []).find((l) => l.id === id);
        flags.push(lobby ? lobby.creatorOnline : 'missing');
      }
      seen[name] = flags;
    }
    say('online-flags: creatorOnline as read through ' + JSON.stringify(seen));
    expect(seen['other replica'].every((f) => f === true), 'the other replica also shows the connected creator online');
    http.del(creator.url + '/lobby/' + id, null, authed(creator.token));
    creator.close();
  },

  async idle() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    white.autoReconnect = false;
    const gameId = await startGame(white, black);
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played');
    say('idle: both sockets quiet for ' + IDLE_MS + ' ms with heart-beat ' + HB + ', sent every ' + HB_SEND_MS + ' ms');
    await delay(IDLE_MS);
    const closed = [white, black].map((p) => p.msgs.filter((m) => m.kind === 'ERROR' || m.kind === 'CLOSED').map((m) => m.kind + ' ' + short(m.body || '') + ' @' + new Date(m.at).toISOString()));
    say('idle: white saw ' + JSON.stringify(closed[0]) + '; black saw ' + JSON.stringify(closed[1]));
    say('idle: broker silence at each close, ms: white ' + JSON.stringify(white.silences) + ', black ' + JSON.stringify(black.silences));
    if (IDLE_CLOSE_MS > 0) {
      // Artemis looks for lapsed connections every 2 s.
      for (const p of [white, black]) {
        expect(p.silences.length === 1 && p.silences[0] >= IDLE_CLOSE_MS - 1000 && p.silences[0] <= IDLE_CLOSE_MS + 5000,
          p.name + '\'s socket was closed after ' + IDLE_CLOSE_MS + ' ms of broker silence, not before');
        expect(p.errors().some((m) => (m.body || '').indexOf('AMQ229014') >= 0), p.name + ' was told it was the connection TTL (AMQ229014)');
      }
    } else {
      expect(closed[0].length === 0 && closed[1].length === 0, 'no socket was closed while it was quiet (heart-beat ' + HB + ', sent every ' + HB_SEND_MS + ' ms)');
    }
    if (white.open && black.open) {
      const ok = await play(white, black, ['g1f3'], 3);
      expect(ok, 'a move after the quiet spell reaches both');
    }
    if (white.open) white.act('OFFER', 'RESIGN', { rn: 1 });
    await delay(1000);
    console.log('CLUSTER_GAME=' + gameId);
    white.close();
    black.close();
  },

  async long() {
    const [we, be] = pairFor(0);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    const gameId = await startGame(white, black);
    for (const p of [white, black]) {
      p.autoReconnect = true;
      p.reconnectUrl = RECONNECT_URL ? wsOf(RECONNECT_URL) : null;
    }
    const sent = [];
    let ply = 0;
    for (const uci of KASPAROV) {
      ply++;
      if (ply === DISRUPT_AT_PLY) console.log('CLUSTER_MARK=disrupt ply=' + ply + ' at=' + Date.now());
      const mover = ply % 2 === 1 ? white : black;
      // Wait for the ply before on the mover's own board (frame or snapshot), and an open socket.
      const seen = await mover.wait(mover.game((f) => f.rn === 1 && f.hm >= ply - 1), 120000, 'ply ' + (ply - 1), 0);
      if (!seen) break;
      await delay(PLY_MS);
      // Send until the ply lands on the mover's own board (its frame, or the
      // snapshot after a reconnect): a send can fall into a socket swap, and a
      // client resends what it cannot see applied. A copy that did land is
      // refused by its number (n), which is harmless.
      let landed = null;
      for (let attempt = 0; attempt < 6 && !landed; attempt++) {
        if (!(await mover.sendWhenOpen('/app/game/' + gameId + '/move', moveBody(uci, ply, 1), 120000))) break;
        landed = await mover.wait(mover.game((f) => f.rn === 1 && f.hm >= ply), 10000, null, 0);
        if (!landed) say(mover.name + '\'s ply ' + ply + ' (' + uci + ') not seen applied; resending');
      }
      if (!landed) break;
      sent.push(ply);
      if (isTerminal(mover.frames().slice(-1)[0])) break;
    }
    // Black resigns after the last move, as in the game.
    await Promise.all([white, black].map((p) => p.wait(p.game((f) => f.hm >= KASPAROV.length), 60000, 'the last ply', 0)));
    for (let i = 0; i < 300 && !black.open; i++) await delay(200);
    await black.sendWhenOpen('/app/game/' + black.gameId + '/interaction', { a: 'OFFER', i: 'RESIGN', rn: 1 }, 30000);
    await Promise.all([white, black].map((p) => p.wait(p.game(isTerminal), 30000, 'the ending', 0)));
    await delay(2000);
    const g = http.get(WHITE_URL + '/game/' + gameId);
    const body = g.status === 200 ? g.json() : {};
    report(white, black, 'long');
    for (const p of [white, black]) {
      const plies = new Set(p.frames().filter((f) => f.rn === 1 && typeof f.hm === 'number').map((f) => f.hm));
      const missing = [];
      for (let i = 1; i <= KASPAROV.length; i++) if (!plies.has(i)) missing.push(i);
      say('long ' + p.name + ': ' + p.frames().length + ' frames, plies never framed to this socket: ' + JSON.stringify(missing) +
        '; closes at ' + JSON.stringify(p.closes.map((t) => new Date(t).toISOString())) +
        ' after broker silences (ms) ' + JSON.stringify(p.silences));
    }
    expect(g.status === 200 && body.hm === KASPAROV.length && body.s === 'RESIGN' && body.w === 'WHITE',
      'the whole game is on record: ' + KASPAROV.length + ' plies, black resigned (got ' + body.s + ' ' + body.hm + ' ' + body.w + ')');
    expect(!white.frames().some((f) => f.s === 'FORFEIT' || f.s === 'TIMEOUT'), 'nobody forfeited or lost on time through the disruption');
    white.close();
    black.close();
  },

  async 'stale-board'() {
    // The board cache's write lost (EG-542): after 1.e4 e5 the caller keeps
    // the cache's bytes (`snap`), and once white's 2.Nf3 -- and, with
    // STALE_PLIES=2, black's 2...Nc6 -- is played it puts them back
    // (`restore`), as a replica that died between the commit and Redis, or a
    // Redis blip that is only logged, leaves it. The next move was judged on
    // that board: a ply behind, black's 2...Nc6 was refused NOT_YOUR_TURN; two
    // behind, white's 3.Bb5 was played on the position after 1...e5 and
    // recorded as "e4 e5 Bb5". Now it is judged on the saved game: played, on
    // the right position, and counted as a desync on the replica that took it.
    must(STALE_PLIES === 1 || STALE_PLIES === 2, 'STALE_PLIES is 1 or 2', String(STALE_PLIES));
    const [we, be] = pairFor(exec.vu.idInTest - 1);
    const white = new Player('white', WHITE_URL, we);
    const black = new Player('black', BLACK_URL, be);
    await waitStart();
    const gameId = await startGame(white, black, { time: CLOCK_MS });
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played, white to move');
    console.log('CLUSTER_MARK=disrupt stale-board snap game=' + gameId);
    // The caller polls its log every 0.2 s.
    await delay(1500);
    must(await play(white, black, ['g1f3', 'b8c6'].slice(0, STALE_PLIES), 3), STALE_PLIES + ' more plies played');
    console.log('CLUSTER_MARK=disrupt stale-board restore game=' + gameId);
    await delay(1500);
    const ply = 3 + STALE_PLIES;
    const [uci, mover, url, fen] = STALE_PLIES === 1
      ? ['b8c6', black, BLACK_URL, 'r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3']
      : ['f1b5', white, WHITE_URL, 'r1bqkbnr/pppp1ppp/2n5/1B2p3/4P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 3 3'];
    const before = boardDesyncs(url);
    const from = mover.msgs.length;
    mover.move(uci, ply, 1);
    const seen = await Promise.all([white, black].map((p) => p.wait(p.game((f) => f.rn === 1 && f.hm >= ply), 5000, 'ply ' + ply, 0)));
    await delay(1000);
    console.log('CLUSTER_MARK=disrupt stale-board check game=' + gameId);
    // The caller reads the cache and the record before the game is ended.
    await delay(1500);
    const counted = boardDesyncs(url) - before;
    const refusals = mover.msgs.slice(from).filter((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/game/errors')).map((m) => m.body && m.body.code);
    const got = seen.map((m) => m && m.body);
    say('stale-board ' + gameId + ' (' + STALE_PLIES + ' behind, ' + mover.name + ' plays ' + uci + '): ' +
      (got[0] ? 'played ' + short({ hm: got[0].hm, f: got[0].f, s: got[0].lm && got[0].lm.s })
        : 'NOT played at ply ' + ply + ', last frame ' + short((({ hm, f, lm }) => ({ hm, f, s: lm && lm.s }))(white.frames().slice(-1)[0] || {}))) +
      '; ' + mover.name + ' told ' + JSON.stringify(refusals) + '; cache_behind +' + counted + ' on ' + mover.name + "'s replica");
    // End it, so the audit sees one ending whatever happened.
    if (!isTerminal(white.frames().slice(-1)[0])) {
      const marks = [white.msgs.length, black.msgs.length];
      white.act('OFFER', 'RESIGN', { rn: 1 });
      await Promise.all([white, black].map((p, i) => p.wait(p.game(isTerminal), 5000, 'the resignation', marks[i])));
    }
    report(white, black, 'stale-board');
    for (const [i, p] of [white, black].entries()) {
      expect(got[i] && got[i].hm === ply && got[i].f === fen,
        p.name + ': ply ' + ply + ' played on the saved position, got ' + (got[i] ? short({ hm: got[i].hm, f: got[i].f }) : 'nothing'));
      expect(Object.keys(p.endings()).length === 1, p.name + ': one ending, ' + JSON.stringify(p.endings()));
    }
    expect(refusals.length === 0, mover.name + ' was refused nothing, got ' + JSON.stringify(refusals));
    expect(counted === 1, 'one cache_behind desync counted on ' + mover.name + "'s replica, got " + counted);
    white.close();
    black.close();
  },

  async 'broker-outage'() {
    const outages = ['failover', 'failback'];
    const pairs = outages.map((_, i) => {
      const [ae, be] = pairFor(i);
      return [new Player('a' + (i + 1), WHITE_URL, ae), new Player('b' + (i + 1), BLACK_URL, be)];
    });
    for (const p of pairs.flat()) {
      p.autoReconnect = true;
      p.watchMine();
      await p.connect();
    }
    const dropsBefore = [WHITE_URL, BLACK_URL].map(droppedPushes);
    console.log('CLUSTER_MARK=disrupt broker-outage at=' + Date.now());
    // A pool of its own per outage of this run: a seek lives 10 minutes, and
    // one left by an earlier run would meet these players instead.
    const pool = 2 * (Math.floor(Date.now() / 1000) % 500);
    for (const [i, outage] of outages.entries()) {
      const [a, b] = pairs[i];
      const criteria = { bet: BET, time: 300000, timeIncrement: (pool + i) * 1000, timeLimit: 'LIMITED', variant: 'CLASSIC', recordable: BET > 0, side: 'RANDOM' };
      const down = await relayAvailable(false, 90000);
      must(down !== null, 'the relay lost the broker at the ' + outage);
      // A first, B second: B's search makes the pairing and pushes it to both.
      const searches = [a, b].map((p) => http.post(p.url + '/matchmaking', JSON.stringify(criteria), authed(p.token)));
      const stillDown = [WHITE_URL, BLACK_URL].map(brokerAvailable).every((v) => v === 0);
      say('broker-outage ' + outage + ': relay down for ' + (Date.now() - down) + ' ms when searched (still down after: ' + stillDown + '); ' +
        searches.map((r, k) => [a, b][k].name + ' HTTP ' + r.status + ' ' + short(r.status === 200 ? { phase: r.json('phase'), pairing: r.json('pairing.id') } : r.body)).join('; '));
      // B's answer holds the offer, so B confirms it at once, still inside the outage.
      const offer = searches[1].status === 200 ? searches[1].json('pairing.id') : null;
      const early = offer ? http.put(b.url + '/matchmaking/' + offer + '/accept', null, authed(b.token)) : null;
      const up = await relayAvailable(true, 90000);
      must(up !== null, 'the relay has the broker again after the ' + outage);
      // A client re-reads its state once its socket is back, and only then
      // acts on it. Both must read the same offer, open -- PROPOSED to one,
      // AWAITING_OPPONENT to the one who confirmed -- or, when the outage
      // outlasted its window (MATCHMAKING_PROPOSAL_TIMEOUT, 8 s), both
      // searching again.
      for (let w = 0; w < 150 && !(a.open && b.open); w++) await delay(100);
      await delay(1000);
      const read = [a, b].map((p) => http.get(p.url + '/matchmaking', authed(p.token)));
      const phases = read.map((r) => (r.status === 200 ? r.json('phase') : 'HTTP ' + r.status));
      const pairing = read.map((r) => (r.status === 200 ? r.json('pairing.id') : null));
      const open = phases.every((ph) => ph === 'PROPOSED' || ph === 'AWAITING_OPPONENT');
      const confirm = open && phases[0] === 'PROPOSED' ? http.put(a.url + '/matchmaking/' + pairing[0] + '/accept', null, authed(a.token)) : null;
      const game = confirm && confirm.status === 200 ? confirm.json('gameId') : null;
      const matched = game ? await Promise.all([a, b].map((p) => p.wait((x) => x.kind === 'MESSAGE' && x.dest.endsWith('/matchmaking') && x.body && x.body.phase === 'MATCHED', 10000, null, 0))) : [];
      say('broker-outage ' + outage + ': back after ' + (up - down) + ' ms; ' + b.name + ' confirmed in the outage: ' +
        (early ? early.status + ' ' + early.json('phase') : 'no offer') + '; read ' + phases.join(', ') +
        '; ' + a.name + ' confirmed: ' + (confirm ? confirm.status + ' ' + confirm.json('phase') : 'nothing to confirm') + '; game ' + game +
        '; MATCHED frames ' + matched.filter(Boolean).length + '; reconnects ' + [a, b].map((p) => p.reconnects).join('/'));
      for (const [k, r] of searches.entries()) expect(r.status === 200, outage + ': ' + [a, b][k].name + "'s search answered 200, got " + r.status);
      expect(!!offer, outage + ': the second search answered with the offer');
      expect(!!early && early.status === 200, outage + ': ' + b.name + "'s confirmation in the outage answered 200, got " + (early && early.status));
      expect((open && !!pairing[0] && pairing[0] === pairing[1]) || phases.every((ph) => ph === 'SEARCHING'),
        outage + ': both read the same state after the outage, got ' + JSON.stringify({ phases, pairing }));
      if (open) {
        expect(!!game, outage + ': ' + a.name + ' confirmed the open offer and the game started');
        expect(matched.filter(Boolean).length === 2, outage + ': both sockets heard MATCHED once the relay was back');
      }
      for (const p of [a, b]) http.del(p.url + '/matchmaking', null, authed(p.token));
      if (game) {
        console.log('CLUSTER_GAME=' + game);
        for (const p of [a, b]) p.watchGame(game);
        await delay(1500);
        a.act('OFFER', 'CANCEL_GAME', { rn: 1 });
        b.act('OFFER', 'CANCEL_GAME', { rn: 1 });
        await delay(1500);
      }
    }
    const drops = [WHITE_URL, BLACK_URL].map(droppedPushes);
    say('broker-outage: pushes dropped per replica ' + JSON.stringify(drops.map((d, k) => d - dropsBefore[k])) +
      ' (pc2e_stomp_push_dropped_total, absent before EG-509)');
    for (const p of pairs.flat()) p.close();
  },

  async 'arena-outage'() {
    const [we, be] = pairFor(0);
    const players = [new Player('white', WHITE_URL, we), new Player('black', BLACK_URL, be)];
    const startsAt = Date.now() + ARENA_LEAD_MS;
    const created = http.post(WHITE_URL + '/tournaments',
      JSON.stringify({ name: 'eg509 ' + players[0].nickname, startsAt, durationMins: 10, maxPlayers: 20, minPlayers: 2 }),
      authed(players[0].token));
    must(created.status >= 200 && created.status < 300, 'the arena was created', 'HTTP ' + created.status + ' ' + created.body);
    const tid = created.json('id');
    for (const p of players) {
      const joined = http.post(p.url + '/tournaments/' + tid + '/join', null, authed(p.token));
      must(joined.status >= 200 && joined.status < 300, p.name + ' joined', 'HTTP ' + joined.status + ' ' + joined.body);
      p.autoReconnect = true;
      p.sub('/topic/tournament/' + tid);
      p.sub('/topic/user/' + p.id + '/tournament');
      p.sub('/topic/user/' + p.id + '/running');
      p.sub('/topic/user/' + p.id + '/notifications');
      await p.connect();
    }
    // The relay's state, sampled through the whole run.
    const relay = [];
    let sampling = true;
    (async () => {
      while (sampling) {
        const v = [WHITE_URL, BLACK_URL].map(brokerAvailable).join('');
        if (!relay.length || relay[relay.length - 1].v !== v) relay.push({ at: Date.now(), v });
        await delay(200);
      }
    })();
    await delay(Math.max(0, startsAt - 1000 - Date.now()));
    console.log('CLUSTER_MARK=disrupt arena-outage tournament=' + tid + ' startsAt=' + startsAt);
    let board = null;
    for (let i = 0; i < 300 && !board; i++) {
      const res = http.get(WHITE_URL + '/tournaments/' + tid + '/boards', authed(players[0].token));
      const boards = res.status === 200 ? res.json() : [];
      board = (boards || []).find((b) => !b.isFinished) || null;
      if (!board) await delay(200);
    }
    must(!!board, 'the arena seated the two players');
    const back = await relayAvailable(true, 60000);
    must(back !== null, 'the relay has the broker again');
    // Both sockets back, and the answers to their resubscribes in.
    for (let i = 0; i < 150 && !players.every((p) => p.open); i++) await delay(200);
    await delay(3000);
    const learned = players.map((p) => {
      const lastConnect = p.msgs.map((m) => m.kind).lastIndexOf('CONNECTED');
      const after = p.msgs.slice(lastConnect + 1).filter((m) => m.kind === 'MESSAGE');
      const paired = p.msgs.filter((m) => m.kind === 'MESSAGE' && m.dest.endsWith('/tournament') && m.body && m.body.kind === 'PAIRED');
      const running = after.filter((m) => m.dest.endsWith('/running') && Array.isArray(m.body)).map((m) => m.body.map((g) => g.id));
      const unread = after.filter((m) => m.dest.endsWith('/notifications') && Array.isArray(m.body)).map((m) => m.body.map((n) => n.t));
      const standings = after.filter((m) => m.dest === '/topic/tournament/' + tid).length;
      return { p, paired: paired.length, running, unread, standings, reconnects: p.reconnects };
    });
    say('arena-outage ' + tid + ': opened at +' + (board.startedAt - startsAt) + ' ms, board ' + board.gameId +
      '; relay ' + JSON.stringify(relay.map((r) => ({ at: r.at - startsAt, v: r.v }))));
    for (const l of learned) {
      say('arena-outage ' + l.p.name + ': PAIRED frames ' + l.paired + '; after its last CONNECTED: arena snapshots ' + l.standings +
        ', running ' + JSON.stringify(l.running) + ', unread ' + JSON.stringify(l.unread) + '; reconnects ' + l.reconnects);
    }
    // They play: the first move of each side, inside the first-move window.
    for (const p of players) p.watchGame(board.gameId);
    await delay(1500);
    const white = board.white.userId === players[0].id ? players[0] : players[1];
    const black = white === players[0] ? players[1] : players[0];
    const opened = await play(white, black, ['e2e4', 'e7e5'], 1);
    const g = http.get(WHITE_URL + '/game/' + board.gameId);
    say('arena-outage: first moves ' + (opened ? 'played' : 'NOT played') + ' at +' + (Date.now() - board.startedAt) + ' ms after the opening; game ' +
      (g.status === 200 ? g.json('s') + ' hm=' + g.json('hm') : 'HTTP ' + g.status));
    sampling = false;
    for (const l of learned) {
      expect(l.running.some((ids) => ids.indexOf(board.gameId) >= 0) || l.unread.some((ts) => ts.indexOf('TOURNAMENT_GAME_READY') >= 0),
        l.p.name + ' learned its board from its resubscribe');
    }
    expect(opened, 'both first moves were played on the board the arena opened');
    if (opened && !isTerminal(white.frames().slice(-1)[0])) white.act('OFFER', 'RESIGN', { rn: 1 });
    await delay(1500);
    console.log('CLUSTER_GAME=' + board.gameId);
    console.log('CLUSTER_TOURNAMENT=' + tid);
    for (const p of players) p.close();
  },
};

/** pc2e_stomp_broker_available on the replica at [url]: 1, 0, or null when unreadable. */
function brokerAvailable(url) {
  const res = http.get(url + '/actuator/prometheus', { timeout: '2s' });
  const line = (res.body || '').split('\n').find((l) => l.startsWith('pc2e_stomp_broker_available'));
  return line ? parseFloat(line.substring(line.lastIndexOf(' ') + 1)) : null;
}

/** Resolves with the time both replicas' relays said [available], or null after [ms]. */
async function relayAvailable(available, ms) {
  const want = available ? 1 : 0;
  const deadline = Date.now() + ms;
  while (Date.now() < deadline) {
    const now = [WHITE_URL, BLACK_URL].map(brokerAvailable);
    if (available ? now.every((v) => v === want) : now.some((v) => v === want)) return Date.now();
    await delay(100);
  }
  return null;
}

/** Every pc2e_stomp_push_dropped_total series on the replica at [url], summed; 0 where it is not exported. */
function droppedPushes(url) {
  const res = http.get(url + '/actuator/prometheus');
  return (res.body || '').split('\n').filter((l) => l.startsWith('pc2e_stomp_push_dropped_total{'))
    .reduce((sum, l) => sum + parseFloat(l.substring(l.lastIndexOf(' ') + 1)), 0);
}

/** pc2e_game_board_desync_total{reason="cache_behind"} on the replica at [url]; 0 where it is not exported. */
function boardDesyncs(url) {
  const res = http.get(url + '/actuator/prometheus');
  const line = (res.body || '').split('\n').find((l) => l.startsWith('pc2e_game_board_desync_total{') && l.indexOf('reason="cache_behind"') > 0);
  return line ? parseFloat(line.substring(line.lastIndexOf(' ') + 1)) : 0;
}

/** Black offers a rematch; white answers it twice at once, from two tabs on two replicas. */
async function rematchTwoTabs(second) {
  const [we, be] = pairFor(0);
  const white = new Player('white', WHITE_URL, we);
  const black = new Player('black', BLACK_URL, be);
  const tab = new Player('white-tab2', BLACK_URL, we);
  for (let r = 0; r < ROUNDS; r++) {
    const gameId = await startGame(white, black);
    tab.watchGame(gameId);
    if (!tab.open) await tab.connect();
    must(await play(white, black, ['e2e4', 'e7e5'], 1), 'two plies played');
    white.act('OFFER', 'RESIGN', { rn: 1 });
    must(!!(await black.wait(black.game(isTerminal), 5000, 'the resignation', 0)), 'round 1 over');
    black.act('OFFER', 'REMATCH', { rn: 1 });
    const offer = await tab.wait(tab.game((f) => f.ro === true), 5000, 'the rematch offer', 0);
    must(!!offer, 'the offer reached the second tab');
    white.act('CONFIRM', 'REMATCH', { rn: 1, oid: offer.body.oid });
    tab.act(second, 'REMATCH', { rn: 1, oid: offer.body.oid });
    await delay(3000);
    // A refused second answer republishes the board as it is (a resync): an
    // identical copy of the opening is harmless; a second, different opening is not.
    const starts = black.frames().filter((f) => f.rn === 2 && isFull(f) && f.hm === 0)
      .filter((f, i, all) => all.findIndex((g) => g.fmd === f.fmd && g.wp === f.wp && g.wt === f.wt) === i);
    const last = black.frames().slice(-1)[0];
    if (starts.length > 1) {
      for (const f of starts) {
        say('rematch-' + second.toLowerCase() + ' #' + (r + 1) + ' round-2 opening: ' +
          short({ s: f.s, rn: f.rn, hm: f.hm, wt: f.wt, bt: f.bt, wp: f.wp, bp: f.bp, ws: f.ws, bs: f.bs, fmd: f.fmd, oid: f.oid, ro: f.ro, sq: f.sq, ts: f.ts }));
      }
    }
    say('rematch-' + second.toLowerCase() + ' #' + (r + 1) + ' ' + gameId + ': black ends at ' + short({ rn: last.rn, s: last.s, ro: last.ro, wp: last.wp }) +
      ', distinct round-2 openings ' + starts.length + '; errors tab1 ' + JSON.stringify(white.errors().map((m) => short(m.body))) +
      ' tab2 ' + JSON.stringify(tab.errors().map((m) => short(m.body))));
    expect(starts.length <= 1 && (second === 'CANCEL' || starts.length === 1), 'one round 2 at most (exactly one for two confirms)');
    const lw = white.frames().slice(-1)[0];
    const lt = tab.frames().slice(-1)[0];
    expect(lw.rn === last.rn && lt.rn === last.rn && lw.s === last.s, 'every socket agrees on the round and status');
    if (last.rn === 2) {
      white.act('OFFER', 'CANCEL_GAME', { rn: 2 });
      black.act('OFFER', 'CANCEL_GAME', { rn: 2 });
    }
    await delay(1500);
  }
  for (const p of [white, black, tab]) p.close();
}

export default async function () {
  must(!!scenarios[SCENARIO], 'CLUSTER_SCENARIO is one of ' + Object.keys(scenarios).join(', '), 'got "' + SCENARIO + '"');
  const safety = setTimeout(() => fail('timed out after ' + TIMEOUT_MS + ' ms'), TIMEOUT_MS);
  try {
    await scenarios[SCENARIO]();
  } finally {
    clearTimeout(safety);
  }
}
