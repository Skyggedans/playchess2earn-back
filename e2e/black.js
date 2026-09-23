// The other player for a test that drives the real web client: black, over
// REST and raw STOMP, while the client under test plays white. Black posts a
// public free game, waits for somebody to take the white seat, answers three
// scripted moves and expects white to resign:
//
//   white e2e4 -> black e7e5, white g1f3 -> black b8c6, white f1c4 -> black g8f6,
//   white resigns -> RESIGN, black wins by resignation -> exit 0.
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
//     -e E2E_BLACK -e E2E_WHITE_NICKNAME grafana/k6:1.8.1 run --quiet - < e2e/black.js
//
// Environment: HTTP_URL (default http://localhost:18080), WS_URL (default:
// HTTP_URL as ws(s) + /ws/websocket), E2E_BLACK (`email:password`, required),
// E2E_WHITE_NICKNAME (optional: when set, the player who sits down must be
// them), CLOCK_MS (the lobby clock, default 900000 — nothing may run out while
// the client compiles and plays), ACCEPT_TIMEOUT_MS (how long the lobby waits
// for white, default 900000 — a first debug compile of the web app can take
// ten minutes), TIMEOUT_MS (the whole run, default 1200000), POLL_MS (how often
// the lobby is asked whether it was accepted, default 1000).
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
const CLOCK_MS = parseInt(__ENV.CLOCK_MS || '900000');
const ACCEPT_TIMEOUT_MS = parseInt(__ENV.ACCEPT_TIMEOUT_MS || '900000');
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '1200000');
const POLL_MS = parseInt(__ENV.POLL_MS || '1000');

/** White's move, black's answer; plies 1-6 of round 1. */
const SCRIPT = [
  ['e2e4', 'e7e5'],
  ['g1f3', 'b8c6'],
  ['f1c4', 'g8f6'],
];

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

export default function () {
  const startedAt = Date.now();
  const token = login(ACCOUNT);
  const me = nicknameOf(token);
  say('signed in as ' + me + ' at ' + HTTP_URL);

  sweepWaiting(token);

  const created = http.post(HTTP_URL + '/lobby', JSON.stringify({
    bet: 0, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: 'CLASSIC',
    recordable: false, side: 'BLACK', type: 'PUBLIC',
  }), authed(token));
  must(created.status === 200 || created.status === 201, 'POST /lobby (public, black)', 'HTTP ' + created.status + ' ' + created.body);
  const gameId = created.json('id');
  must(!!gameId, 'lobby has an id');
  say('lobby ' + gameId + ' posted: public, bet 0, ' + (CLOCK_MS / 60000) + '+0 min, black ' + me +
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

  function problem(msg) {
    problems.push(msg);
    finish();
  }

  /**
   * The scenario, driven by the head step as in e2e/rematch.js: a frame the
   * head's `when` does not want is ignored (the snapshot arrives once per
   * subscriber, evaluation frames repeat a ply), and a step's `run` returns a
   * problem or nothing. `again` hands the same frame on to the next step: the
   * snapshot can already carry white's first move when black subscribes late.
   */
  const steps = [
    {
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
    },
  ];

  SCRIPT.forEach(([white, black], i) => {
    const ply = 2 * i + 1;
    steps.push({
      name: 'white\'s ' + white + ' (ply ' + ply + ')',
      when: (f) => f.rn === 1 && (f.hm >= ply || isTerminal(f)),
      run: (f) => {
        if (isTerminal(f)) {
          return 'the game ended (' + f.s + ', ' + f.cr + ', winner ' + f.w + ') while black waited for white\'s ' + white;
        }
        const played = lastUci(f);
        if (f.hm !== ply || played !== white) {
          return 'white played ' + played + ' at ply ' + f.hm + '; the script expects ' + white + ' at ply ' + ply;
        }
        say('white played ' + white + '; black answers ' + black);
        send('/app/game/' + gameId + '/move', { f: black.substring(0, 2), t: black.substring(2, 4), u: '', tm: 0, n: ply + 1 });
        return null;
      },
    });
  });

  steps.push({
    name: 'white\'s resignation',
    // Black's own last move and any evaluation frames come first; only an
    // ending, or a white move nobody scripted, is an answer.
    when: (f) => f.rn === 1 && (isTerminal(f) || f.hm > 2 * SCRIPT.length),
    run: (f) => {
      if (!isTerminal(f)) {
        return 'white played ' + lastUci(f) + ' at ply ' + f.hm + ' instead of resigning';
      }
      say('the game ended: ' + f.s + ', ' + f.cr + ', winner ' + f.w + ', concluded by ' + f.cb);
      if (f.s !== 'RESIGN' || f.w !== 'BLACK' || f.cr !== 'RESIGNATION') {
        return 'expected white to resign (RESIGN, winner BLACK, RESIGNATION), got ' + f.s + ', winner ' + f.w + ', ' + f.cr;
      }
      expect(f.cb === (WHITE_NICKNAME || whiteNickname), 'the resignation is white\'s');
      expect(f.hm === 2 * SCRIPT.length, 'resigned after the six scripted plies');
      finish();
      return null;
    },
  });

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
        send('/app/game/' + gameId + '/interaction',
          (last.hm || 0) < 2 ? { a: 'OFFER', i: 'CANCEL_GAME' } : { a: 'OFFER', i: 'RESIGN' });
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

    const game = http.get(HTTP_URL + '/game/' + gameId);
    const g = game.status === 200 ? game.json() : {};
    expect(game.status === 200 && g.s === 'RESIGN' && g.w === 'BLACK' && g.cr === 'RESIGNATION' && g.hm === 2 * SCRIPT.length,
      'GET /game/{id}: RESIGN, black won by resignation, six plies');
    say('game ' + gameId + ' ' + (g.wp || whiteNickname) + ' vs ' + me + ' -> ' + (g.s || 'HTTP ' + game.status) +
      ', winner ' + g.w + ', ' + at + '/' + steps.length + ' steps, ' + Math.round((Date.now() - startedAt) / 1000) + ' s');
  }
}
