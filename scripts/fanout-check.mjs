#!/usr/bin/env node
/**
 * Repeatable WebSocket fan-out check for Krikbuzz Live (Milestone 2).
 *
 * Uses Node.js built-in WebSocket and fetch (Node 22+).
 *
 * Usage:
 *   node scripts/fanout-check.mjs --url http://localhost:8080 --clients 50 --balls 3
 *   node scripts/fanout-check.mjs --url https://your-public-app.example.com --clients 50 --balls 3
 */

function parseArgs(argv) {
  const args = {
    url: 'http://localhost:8080',
    match: 'demo',
    clients: 50,
    balls: 3,
    timeoutMs: 30000,
  };
  for (let i = 0; i < argv.length; i++) {
    const key = argv[i];
    const value = argv[i + 1];
    if (key === '--url' && value) {
      args.url = value.replace(/\/+$/, '');
      i++;
    } else if (key === '--match' && value) {
      args.match = value;
      i++;
    } else if (key === '--clients' && value) {
      args.clients = Number(value);
      i++;
    } else if (key === '--balls' && value) {
      args.balls = Number(value);
      i++;
    } else if (key === '--timeout' && value) {
      args.timeoutMs = Number(value);
      i++;
    }
  }
  return args;
}

function toWsBase(httpUrl) {
  if (httpUrl.startsWith('https://')) {
    return 'wss://' + httpUrl.slice('https://'.length);
  }
  if (httpUrl.startsWith('http://')) {
    return 'ws://' + httpUrl.slice('http://'.length);
  }
  throw new Error(`--url must start with http:// or https:// (got ${httpUrl})`);
}

function percentile(sorted, p) {
  if (sorted.length === 0) return 0;
  const idx = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[Math.max(0, idx)];
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (typeof WebSocket === 'undefined') {
    throw new Error('This script requires Node.js 22+ with global WebSocket support.');
  }

  const matchesRes = await fetch(`${opts.url}/api/matches`);
  if (!matchesRes.ok) {
    throw new Error(`GET ${opts.url}/api/matches failed with HTTP ${matchesRes.status}`);
  }
  const matchesData = await matchesRes.json();
  const match = (matchesData.matches || []).find((m) => m.id === opts.match);
  if (!match) {
    throw new Error(`Match "${opts.match}" not found in /api/matches response`);
  }

  const since = Number(match.lastSeq || 0);
  const wsUrl = `${toWsBase(opts.url)}/ws?matchId=${encodeURIComponent(opts.match)}&since=${since}`;
  console.log(`Target: ${wsUrl}`);
  console.log(`Opening ${opts.clients} clients, waiting for ${opts.balls} deliveries after seq ${since}...`);

  const sockets = [];
  const arrivalBySeq = new Map(); // seq -> Array<number (ms timestamp)>
  const clientSeqs = Array.from({ length: opts.clients }, () => []);
  const clientErrors = [];
  const worstLatencyBySeq = new Map();
  let connected = 0;
  let allOpenAt = null;
  const liveSeqs = new Set();

  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      reject(
        new Error(
          `Timed out after ${opts.timeoutMs}ms (connected=${connected}/${opts.clients}, errors=${clientErrors.length})`
        )
      );
    }, opts.timeoutMs);

    const checkDone = () => {
      const fullLiveSeqs = [...liveSeqs].filter((seq) => arrivalBySeq.get(seq)?.length === opts.clients);
      if (fullLiveSeqs.length >= opts.balls) {
        clearTimeout(timer);
        resolve();
      }
    };

    for (let i = 0; i < opts.clients; i++) {
      const ws = new WebSocket(wsUrl);
      sockets.push(ws);

      ws.addEventListener('open', () => {
        connected++;
        if (connected === opts.clients && allOpenAt === null) {
          allOpenAt = Date.now();
        }
      });

      ws.addEventListener('message', (event) => {
        const now = performance.now();
        let data;
        try {
          data = JSON.parse(String(event.data));
        } catch {
          return;
        }
        if (data.type !== 'ball' || !Number.isInteger(data.seq) || data.seq <= since) {
          return;
        }

        const seqs = clientSeqs[i];
        if (seqs.length > 0 && data.seq <= seqs[seqs.length - 1]) {
          clientErrors.push(`Client ${i} out-of-order/duplicate seq ${data.seq} after ${seqs[seqs.length - 1]}`);
          return;
        }
        seqs.push(data.seq);

        const createdAt = Date.parse(data.createdAt);
        if (!Number.isFinite(createdAt)) {
          clientErrors.push(`Client ${i} received seq ${data.seq} without a valid createdAt`);
        } else if (allOpenAt !== null && createdAt > allOpenAt) {
          liveSeqs.add(data.seq);
          const latency = Date.now() - createdAt;
          worstLatencyBySeq.set(data.seq, Math.max(worstLatencyBySeq.get(data.seq) ?? 0, latency));
        }
        if (!arrivalBySeq.has(data.seq)) {
          arrivalBySeq.set(data.seq, []);
        }
        arrivalBySeq.get(data.seq).push(now);
        checkDone();
      });

      ws.addEventListener('error', () => {
        clientErrors.push(`Client ${i} WebSocket error`);
      });
    }
  });

  for (const ws of sockets) {
    ws.close();
  }

  // Validate ordering, duplicates, and completeness across every client.
  let orderingFailures = 0;
  let gapFailures = 0;
  for (let i = 0; i < opts.clients; i++) {
    const seqs = clientSeqs[i];
    if (seqs[0] !== since + 1) gapFailures++;
    for (let j = 1; j < seqs.length; j++) {
      if (seqs[j] <= seqs[j - 1]) orderingFailures++;
      if (seqs[j] !== seqs[j - 1] + 1) gapFailures++;
    }
  }

  // Compute fan-out spread per seq (first client -> last client arrival).
  const fullSeqSpreads = [];
  const liveLatencies = [];
  for (const [seq, times] of [...arrivalBySeq.entries()].sort((a, b) => a[0] - b[0])) {
    if (times.length < opts.clients) continue;
    const min = Math.min(...times);
    const max = Math.max(...times);
    const spread = max - min;
    const tag = liveSeqs.has(seq) ? 'live' : 'replay/connect';
    if (liveSeqs.has(seq)) liveLatencies.push(worstLatencyBySeq.get(seq));
    fullSeqSpreads.push(spread);
    console.log(`  seq #${seq} (${tag}): ${times.length}/${opts.clients} clients, fan-out spread = ${spread.toFixed(2)} ms`);
  }

  fullSeqSpreads.sort((a, b) => a - b);
  const summary = {
    clients: opts.clients,
    connected,
    ballsRequired: opts.balls,
    baselineSeq: since,
    fullSeqsMeasured: fullSeqSpreads.length,
    fullLiveSeqsMeasured: liveLatencies.length,
    maxLiveLatencyMs: liveLatencies.length ? Math.max(...liveLatencies) : null,
    spreadMinMs: fullSeqSpreads.length ? Number(fullSeqSpreads[0].toFixed(2)) : null,
    spreadP50Ms: fullSeqSpreads.length ? Number(percentile(fullSeqSpreads, 50).toFixed(2)) : null,
    spreadP95Ms: fullSeqSpreads.length ? Number(percentile(fullSeqSpreads, 95).toFixed(2)) : null,
    spreadMaxMs: fullSeqSpreads.length ? Number(fullSeqSpreads[fullSeqSpreads.length - 1].toFixed(2)) : null,
    orderingFailures,
    gapFailures,
    socketErrors: clientErrors.length,
  };

  console.log('SUMMARY:', JSON.stringify(summary));

  if (
    connected !== opts.clients ||
    orderingFailures > 0 ||
    gapFailures > 0 ||
    clientErrors.length > 0 ||
    liveLatencies.length < opts.balls ||
    liveLatencies.some((latency) => latency > 1000)
  ) {
    console.error('Errors:', clientErrors);
    process.exitCode = 1;
  }
}

main().catch((err) => {
  console.error('FANOUT_CHECK_FAILED:', err.message);
  process.exit(1);
});
