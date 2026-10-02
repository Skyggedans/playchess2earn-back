// A staked series, end to end: two ordinary players, money enforcement on, a
// $10 board played for three rounds — each round escrowed by its own rematch
// and settled on it — and a fourth the short player cannot cover, refused to
// them alone. What it backs: GR-SCORE-08 (a staked rematch escrows both
// stakes), GR-INTER-16 (a stake refusal reaches only the player it is about)
// and, checked on the database afterwards by scripts/e2e-staked-series.sh,
// GR-SCORE-09 (each round keeps what it settled for).
//
// Run it through scripts/e2e-staked-series.sh, which boots the throwaway stack
// with E2E_MONEY_ENFORCE=true, registers the two players and funds them (white
// $20, black $100). By hand, against that stack:
//
//   docker run --rm -i --network host -e HTTP_URL=http://localhost:18080 \
//     -e E2E_WHITE -e E2E_BLACK grafana/k6:1.8.1 run --quiet - < e2e/staked-rematch.js
//
// `white` and `black` name the two players by their seats in round 1: every
// rematch swaps the seats (EG-501), so in round 2 `black` sits white, opens,
// and resigns as white — and round 2's pot must still reach `white`, who won
// it as black. The money, available / pending, with a stake of 10 and a rake
// of 5% of one stake (0.50):
//
//   start                                   white 20.00 / 0    black 100.00 / 0
//   white posts the challenge, black joins  white 10.00 / 10   black  90.00 / 10
//   round 1: white resigns                  white 10.00 / 0    black 109.50 / 0
//   black offers, white accepts: escrowed   white  0.00 / 10   black  99.50 / 10
//   round 2, seats swapped: black resigns   white 19.50 / 0    black  99.50 / 0
//   white offers, black accepts: escrowed   white  9.50 / 10   black  89.50 / 10
//   round 3, seats back: white resigns      white  9.50 / 0    black 109.00 / 0
//   black offers, white accepts: white cannot cover 10 — STAKE_REFUSED on
//   white's own error topic, nothing on the game's or black's; nothing moves;
//   black withdraws the offer.
//
// Environment: HTTP_URL (default http://localhost:18080), WS_URL (default:
// HTTP_URL as ws(s) + /ws/websocket), WHITE_URL / BLACK_URL (each player's
// server, default HTTP_URL; the socket follows as ws(s) + /ws/websocket, or
// WHITE_WS_URL / BLACK_WS_URL — as in e2e/rematch.js), E2E_WHITE and E2E_BLACK (`email:password`,
// required — scripts/e2e-accounts.sh prints them), TIMEOUT_MS (the whole run,
// default 120000). Prints `E2E_GAME_ID=<id>` for the wrapper's database check.
//
// Self-contained on purpose, like e2e/rematch.js and e2e/black.js: the STOMP
// framing and the login/parse/must/expect helpers are copies of theirs (and of
// scripts/canary.js). Keep all four in step by hand.
import { WebSocket } from 'k6/websockets';
import http from 'k6/http';
import { check, fail, sleep } from 'k6';

const HTTP_URL = (__ENV.HTTP_URL || 'http://localhost:18080').replace(/\/$/, '');
const WS_URL = __ENV.WS_URL || HTTP_URL.replace(/^http/, 'ws') + '/ws/websocket';
const WHITE_URL = (__ENV.WHITE_URL || HTTP_URL).replace(/\/$/, '');
const BLACK_URL = (__ENV.BLACK_URL || HTTP_URL).replace(/\/$/, '');
const wsUrlOf = (url, own) => own || (url === HTTP_URL ? WS_URL : url.replace(/^http/, 'ws') + '/ws/websocket');
const WHITE_WS_URL = wsUrlOf(WHITE_URL, __ENV.WHITE_WS_URL);
const BLACK_WS_URL = wsUrlOf(BLACK_URL, __ENV.BLACK_WS_URL);
const WHITE = (__ENV.E2E_WHITE || '').trim();
const BLACK = (__ENV.E2E_BLACK || '').trim();
const TIMEOUT_MS = parseInt(__ENV.TIMEOUT_MS || '120000');

const STAKE = 10;
const CLOCK_MS = 600000;
/** How long the other sockets are watched for a stray copy of a private refusal. */
const QUIET_MS = 1500;

export const options = {
  scenarios: {
    staked: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: Math.ceil(TIMEOUT_MS / 1000) + 30 + 's' },
  },
  // Every check must pass, or k6 exits non-zero: that is the whole contract.
  thresholds: { checks: ['rate==1'] },
};

const NUL = String.fromCharCode(0);

function say(msg) {
  console.log(new Date().toISOString() + ' staked: ' + msg);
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

function login(entry, name, url) {
  const colon = entry.indexOf(':');
  must(colon > 0, name + ' is email:password', entry ? entry.split(':')[0] : 'set E2E_WHITE and E2E_BLACK');
  const email = entry.substring(0, colon);
  const res = http.post(url + '/auth/login',
    JSON.stringify({ username: email, password: entry.substring(colon + 1) }),
    { headers: { 'Content-Type': 'application/json' } });
  must(res.status === 200, 'login ' + email, 'HTTP ' + res.status + ' ' + res.body);
  return res.json('accessToken');
}

function profileOf(token, url) {
  const res = http.get(url + '/user/@me', authed(token));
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

function money(n) {
  return Number(n || 0).toFixed(2);
}

export default function () {
  const whiteToken = login(WHITE, 'E2E_WHITE', WHITE_URL);
  const blackToken = login(BLACK, 'E2E_BLACK', BLACK_URL);
  const white = profileOf(whiteToken, WHITE_URL);
  const black = profileOf(blackToken, BLACK_URL);

  /** Both balances, as `available/pending` pairs, against what the table above says. */
  function balances(label, whiteAvailable, whitePending, blackAvailable, blackPending) {
    const w = http.get(WHITE_URL + '/wallet/balance', authed(whiteToken));
    const b = http.get(BLACK_URL + '/wallet/balance', authed(blackToken));
    const got = money(w.json('availableUsd')) + '/' + money(w.json('pendingUsd')) + ' ' +
      money(b.json('availableUsd')) + '/' + money(b.json('pendingUsd'));
    const want = money(whiteAvailable) + '/' + money(whitePending) + ' ' + money(blackAvailable) + '/' + money(blackPending);
    say(label + ': white/black ' + got);
    return expect(w.status === 200 && b.status === 200 && got === want, label + ': balances ' + want + ' (got ' + got + ')');
  }

  balances('start', 20, 0, 100, 0);

  const created = http.post(WHITE_URL + '/lobby', JSON.stringify({
    bet: STAKE, time: CLOCK_MS, timeIncrement: 0, timeLimit: 'LIMITED',
    ratingRangeMin: -750, ratingRangeMax: 750, variant: 'CLASSIC',
    // A staked board must be recorded; nothing here dials LiveKit.
    recordable: true, side: 'WHITE', type: 'CHALLENGE', nicknameToChallenge: black.nickname,
  }), authed(whiteToken));
  must(created.status === 200 || created.status === 201, 'POST /lobby (a $' + STAKE + ' challenge)', 'HTTP ' + created.status + ' ' + created.body);
  const gameId = created.json('id');
  console.log('E2E_GAME_ID=' + gameId);

  const accepted = http.put(BLACK_URL + '/lobby/' + gameId + '/accept', null, authed(blackToken));
  if (accepted.status !== 200) http.del(WHITE_URL + '/lobby/' + gameId, null, authed(whiteToken));
  must(accepted.status === 200, 'PUT /lobby/{id}/accept', 'HTTP ' + accepted.status + ' ' + accepted.body);

  let gameRes = http.get(BLACK_URL + '/game/' + gameId);
  for (let i = 0; i < 40 && gameRes.status !== 200; i++) {
    sleep(0.25);
    gameRes = http.get(BLACK_URL + '/game/' + gameId);
  }
  must(gameRes.status === 200, 'the game exists after the accept', 'HTTP ' + gameRes.status);
  balances('both escrowed at the join', 10, 10, 90, 10);

  // --- the board, over two STOMP sessions -----------------------------------
  let wsW = null;
  let wsB = null;
  let finished = false;
  let last = null;
  let at = 0;
  let refusal = null;
  let refusalTimer = 0;
  let safety = 0;
  const problems = [];

  function send(sock, destination, body) {
    sock.send(frame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(body)));
  }

  const move = (sock, uci, n) => send(sock, '/app/game/' + gameId + '/move', { f: uci.substring(0, 2), t: uci.substring(2, 4), u: '', tm: 0, n });
  const interaction = (sock, a, i) => send(sock, '/app/game/' + gameId + '/interaction', { a, i });

  /** The socket of a player, by their round-1 name. */
  const sock = (who) => (who === 'white' ? wsW : wsB);

  /** Who sits white in round [rn], by round-1 name: the seats swap at every rematch (EG-501). */
  const whiteOf = (rn) => (rn % 2 === 1 ? 'white' : 'black');
  const blackOf = (rn) => (rn % 2 === 1 ? 'black' : 'white');

  /** A round's two plies and its resignation, one step per frame, keyed on (round, ply). */
  function round(rn, resigner, winnerSide, scoreWhite, scoreBlack, afterEnd) {
    return [
      {
        name: 'r' + rn + '/e2e4',
        when: (f) => f.rn === rn && f.hm === 1,
        do: () => move(sock(blackOf(rn)), 'e7e5', 2),
      },
      {
        name: 'r' + rn + '/e7e5',
        when: (f) => f.rn === rn && f.hm === 2,
        do: () => interaction(sock(resigner), 'OFFER', 'RESIGN'),
      },
      {
        name: 'r' + rn + '/resigned',
        when: (f) => f.rn === rn && f.s === 'RESIGN',
        check: (f) => {
          expect(f.w === winnerSide && f.cr === 'RESIGNATION', 'r' + rn + ': ' + resigner + ' resigned, ' + winnerSide + ' won');
          expect(f.ws === scoreWhite && f.bs === scoreBlack, 'r' + rn + ': the score is ' + scoreWhite + '-' + scoreBlack);
        },
        do: afterEnd,
      },
    ];
  }

  /** The rematch offer frame of round [rn], then the confirm from [confirmer]. */
  function rematch(rn, offerer, confirmer, onStart) {
    return [
      {
        name: 'r' + rn + '/rematch-offered',
        when: (f) => isFull(f) && f.rn === rn && f.ro === true,
        check: (f) => expect(f.on === offerer.nickname, 'r' + rn + ': the rematch is offered by ' + offerer.nickname),
        do: () => interaction(confirmer === 'white' ? wsW : wsB, 'CONFIRM', 'REMATCH'),
      },
      {
        name: 'r' + (rn + 1) + '/started',
        when: (f) => f.rn === rn + 1,
        check: (f) => {
          const seated = (who) => (who === 'white' ? white : black).nickname;
          expect(isFull(f) && f.s === 'START' && f.hm === 0, 'r' + (rn + 1) + ': a fresh board');
          expect(f.wp === seated(whiteOf(rn + 1)) && f.bp === seated(blackOf(rn + 1)),
            'r' + (rn + 1) + ': the seats swapped, ' + seated(whiteOf(rn + 1)) + ' has white');
          expect(f.stk == null && f.stl == null, 'r' + (rn + 1) + ': nothing settled yet');
        },
        do: onStart,
      },
    ];
  }

  const steps = [
    {
      name: 'r1/snapshot',
      when: (f) => isFull(f) && f.rn === 1 && f.s === 'START' && f.hm === 0,
      check: (f) => expect(f.wp === white.nickname && f.bp === black.nickname, 'r1: white and black are the two players'),
      do: () => move(wsW, 'e2e4', 1),
    },
    ...round(1, 'white', 'BLACK', 0, 1, () => {
      balances('r1 settled: black won', 10, 0, 109.5, 0);
      interaction(wsB, 'OFFER', 'REMATCH');
    }),
    ...rematch(1, black, 'white', () => {
      balances('r2 escrowed by its rematch', 0, 10, 99.5, 10);
      move(sock(whiteOf(2)), 'e2e4', 1);
    }),
    // Black of round 1 sits white and resigns; white of round 1 wins as black,
    // and the pot is theirs.
    ...round(2, 'black', 'BLACK', 1, 1, () => {
      balances('r2 settled: white of round 1 won, as black', 19.5, 0, 99.5, 0);
      interaction(wsW, 'OFFER', 'REMATCH');
    }),
    ...rematch(2, white, 'black', () => {
      balances('r3 escrowed by its rematch', 9.5, 10, 89.5, 10);
      move(sock(whiteOf(3)), 'e2e4', 1);
    }),
    ...round(3, 'white', 'BLACK', 1, 2, () => {
      balances('r3 settled: black won', 9.5, 0, 109, 0);
      interaction(wsB, 'OFFER', 'REMATCH');
    }),
    {
      name: 'r3/rematch-offered-again',
      when: (f) => isFull(f) && f.rn === 3 && f.ro === true,
      check: (f) => expect(f.on === black.nickname, 'r3: the rematch is offered by black'),
      // White has 9.50 and the stake is 10: the confirm must be refused, to
      // white alone, before anything is written.
      do: () => {
        refusalTimer = setTimeout(() => {
          if (!refusal) problem('no STAKE_REFUSED reached white within 5 s of the confirm');
        }, 5000);
        interaction(wsW, 'CONFIRM', 'REMATCH');
      },
    },
    {
      name: 'r3/withdrawn',
      when: (f) => isFull(f) && f.rn === 3 && f.ro !== true,
      check: (f) => {
        expect(f.s === 'RESIGN' && f.rn === 3, 'r3: the board is still the finished round 3');
        expect(refusal !== null, 'the refusal came before the withdrawal');
      },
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

  /** White's own error topic: the refusal, and only once it is expected. */
  function onWhitePrivate(body) {
    if (refusal !== null || at !== steps.length - 1) {
      problem('an unexpected refusal reached white: ' + JSON.stringify(body));
      return;
    }
    refusal = body;
    if (refusalTimer) clearTimeout(refusalTimer);
    say('white was refused privately: ' + JSON.stringify(body));
    expect(body.code === 'STAKE_REFUSED', 'the refusal is STAKE_REFUSED (got ' + body.code + ')');
    balances('nothing moved on the refused rematch', 9.5, 0, 109, 0);
    // Give a stray copy on the game's or black's topic time to arrive, then
    // black takes the offer back.
    setTimeout(() => interaction(wsB, 'CANCEL', 'REMATCH'), QUIET_MS);
  }

  function finish() {
    if (finished) return;
    finished = true;
    if (safety) clearTimeout(safety);
    if (refusalTimer) clearTimeout(refusalTimer);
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
        if (destination === '/topic/user/' + white.id + '/game/errors' && name === 'white') {
          onWhitePrivate(f.body);
        } else if (destination.endsWith('/errors')) {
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
  wsB = new WebSocket(BLACK_WS_URL + '?token=' + blackToken);
  wsB.onclose = onClose;
  wire(wsB, 'black', black.id, () => {
    wsW = new WebSocket(WHITE_WS_URL + '?token=' + whiteToken);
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
    for (const p of problems) console.error('staked: FAILED ' + p);
    expect(problems.length === 0, 'no stray error frames, no STOMP errors, no timeout');
    expect(at === steps.length, 'every step of the scenario fired (' + at + ' of ' + steps.length + ')');

    const game = http.get(WHITE_URL + '/game/' + gameId);
    const g = game.status === 200 ? game.json() : {};
    expect(game.status === 200 && g.rn === 3 && g.s === 'RESIGN' && g.w === 'BLACK' && g.ws === 1 && g.bs === 2,
      'GET /game/{id}: round 3, RESIGN, black won, 1-2');

    const rounds = http.get(WHITE_URL + '/game/' + gameId + '/rounds');
    const r = rounds.status === 200 ? rounds.json() : [];
    expect(rounds.status === 200 && r.length === 3, 'GET /game/{id}/rounds: three rounds');
    const winners = r.map((x) => x.winnerSide).join(',');
    expect(winners === 'BLACK,BLACK,BLACK', 'every round was won by black, the seats swapped between them (got ' + winners + ')');
    const won = r.map((x) => (x.winnerSide === 'WHITE' ? x.whitePlayerNickname : x.blackPlayerNickname)).join(',');
    const want = [black.nickname, white.nickname, black.nickname].join(',');
    expect(won === want, 'the rounds were won by black, white, black of round 1 (got ' + won + ')');

    say('game ' + gameId + ' -> ' + (g.s || game.status) + ' rn=' + g.rn + ' ' + g.ws + '-' + g.bs + ', ' + at + '/' + steps.length + ' steps');
  }
}
