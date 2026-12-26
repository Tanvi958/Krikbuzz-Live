import { useCallback, useEffect, useRef, useState } from 'react';
import './App.css';
import VoiceQuestionButton from './VoiceQuestionButton.jsx';
import WicketAlerts from './WicketAlerts.jsx';
import { buildWebSocketUrl, formatBallChip, formatDeliveryPause, ordinal } from './utils/live.js';

const MAX_DISPLAYED_BALLS = 80;
const PHONE_FEED_PREVIEW = 8;
const MAX_CHAT_MESSAGES = 100;
const MAX_BACKOFF_MS = 10000;
const HEARTBEAT_INTERVAL_MS = 30000;
const STREAM_TIMEOUT_MS = 75000;
const TOKEN_KEY = 'krikbuzz_token';
const SCORECARD_KEY = 'krikbuzz_scorecard_v1';
const BUCKETS = ['0-5', '6-10', '11+'];
const ASK_SUGGESTIONS = [
  'Current score?',
  'Who is the top scorer?',
  'How many wickets?',
  'Overs bowled?',
  'Current run rate?',
];

const CONNECTION_LABELS = {
  loading: 'Connecting',
  live: 'Live',
  reconnecting: 'Reconnecting',
  disconnected: 'Disconnected',
};

function getAuthHeaders(token) {
  const headers = { Accept: 'application/json' };
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  return headers;
}

export default function App() {
  const [match, setMatch] = useState(null);
  const [balls, setBalls] = useState([]);
  const [inningsSummary, setInningsSummary] = useState(null);
  const [showOlderBalls, setShowOlderBalls] = useState(false);
  const [connState, setConnState] = useState('loading');
  const [errorMsg, setErrorMsg] = useState(null);
  const [reconnectAttempt, setReconnectAttempt] = useState(0);
  const [manualDisconnect, setManualDisconnect] = useState(false);

  // Auth state
  const [token, setToken] = useState(() => localStorage.getItem(TOKEN_KEY) || '');
  const [user, setUser] = useState(null);
  const [authMode, setAuthMode] = useState('login');
  const [authForm, setAuthForm] = useState({ email: '', password: '', displayName: '' });
  const [authError, setAuthError] = useState('');
  const [authBusy, setAuthBusy] = useState(false);

  // Prediction & leaderboard state
  const [selectedBucket, setSelectedBucket] = useState('6-10');
  const [predBusy, setPredBusy] = useState(false);
  const [predFeedback, setPredFeedback] = useState(null);
  const [myPredictions, setMyPredictions] = useState([]);
  const [leaderboard, setLeaderboard] = useState([]);
  const [simBusy, setSimBusy] = useState(false);
  const [simMsg, setSimMsg] = useState('');

  // Chat & Ask the Match state
  const [chatMessages, setChatMessages] = useState([]);
  const [chatText, setChatText] = useState('');
  const [chatBusy, setChatBusy] = useState(false);
  const [chatFeedback, setChatFeedback] = useState(null);
  const [askQuestion, setAskQuestion] = useState('');
  const [askBusy, setAskBusy] = useState(false);
  const [askAnswer, setAskAnswer] = useState(null);

  const wsRef = useRef(null);
  const reconnectTimerRef = useRef(null);
  const attemptRef = useRef(0);
  const lastAppliedSeqRef = useRef(0);
  const lastStreamActivityRef = useRef(0);
  const seenChatIdsRef = useRef(new Set());
  const lastChatIdRef = useRef(0);
  const unmountedRef = useRef(false);
  const manualDisconnectRef = useRef(false);
  const activeMatchIdRef = useRef(null);
  const tokenRef = useRef(token);

  useEffect(() => {
    tokenRef.current = token;
  }, [token]);

  useEffect(() => {
    if (!match) return;
    const { title, teamBatting, teamBowling, currentInnings, runs, wickets, overs, runRate, lastSeq, updatedAt } = match;
    const recent = balls.slice(0, 12).map((ball) => ({
      label: formatBallChip(ball).label,
      over: ball.overLabel,
      commentary: ball.aiCommentary || ball.commentary,
    }));
    try {
      localStorage.setItem(SCORECARD_KEY, JSON.stringify({
        title, teamBatting, teamBowling, currentInnings, runs, wickets, overs, runRate, lastSeq, updatedAt, recent,
      }));
    } catch {
      // Live scoring continues if browser storage is unavailable.
    }
  }, [match, balls]);

  const appendChatMessages = useCallback((incoming) => {
    if (!Array.isArray(incoming) || incoming.length === 0) return;
    const fresh = [];
    for (const msg of incoming) {
      if (!msg || !Number.isFinite(msg.id) || seenChatIdsRef.current.has(msg.id)) {
        continue;
      }
      seenChatIdsRef.current.add(msg.id);
      if (msg.id > lastChatIdRef.current) {
        lastChatIdRef.current = msg.id;
      }
      fresh.push(msg);
    }
    if (fresh.length === 0) return;
    setChatMessages((prev) => {
      const merged = [...prev, ...fresh].sort((a, b) => a.id - b.id);
      return merged.length > MAX_CHAT_MESSAGES
        ? merged.slice(merged.length - MAX_CHAT_MESSAGES)
        : merged;
    });
  }, []);

  const fetchChatHistory = useCallback(
    async (matchId) => {
      if (!matchId) return;
      try {
        const sinceId = lastChatIdRef.current;
        const url = `/api/matches/${encodeURIComponent(matchId)}/chat?sinceId=${sinceId}&limit=50`;
        const res = await fetch(url, { cache: 'no-store' });
        if (!res.ok) return;
        const data = await res.json();
        appendChatMessages(data.messages);
      } catch {
        // Ignore transient refresh error.
      }
    },
    [appendChatMessages]
  );

  const fetchLeaderboard = useCallback(async () => {
    const matchId = activeMatchIdRef.current;
    if (!matchId) return;
    try {
      const res = await fetch(`/api/matches/${encodeURIComponent(matchId)}/leaderboard`, { cache: 'no-store' });
      if (!res.ok) return;
      const data = await res.json();
      setLeaderboard(Array.isArray(data.leaderboard) ? data.leaderboard : []);
    } catch {
      // Ignore transient refresh error.
    }
  }, []);

  const acceptInningsSummary = useCallback((summary) => {
    if (summary?.matchId !== activeMatchIdRef.current) return;
    setInningsSummary((previous) => {
      if (previous?.matchId !== summary.matchId || summary.innings > previous.innings
          || (summary.innings === previous.innings && summary.source === 'gemini')) {
        return summary;
      }
      return previous;
    });
  }, []);

  const fetchInningsSummary = useCallback(async (matchId) => {
    if (!matchId) return;
    try {
      const response = await fetch(`/api/matches/${encodeURIComponent(matchId)}/innings-summary`, {
        cache: 'no-store',
      });
      if (response.ok) acceptInningsSummary((await response.json()).summary);
    } catch {
      // A missed summary can be fetched again on reconnect.
    }
  }, [acceptInningsSummary]);

  useEffect(() => {
    fetchInningsSummary(match?.id);
  }, [match?.id, match?.currentInnings, fetchInningsSummary]);

  const fetchMyPredictions = useCallback(async (matchId, authToken) => {
    if (!matchId || !authToken) {
      setMyPredictions([]);
      return;
    }
    try {
      const res = await fetch(`/api/matches/${encodeURIComponent(matchId)}/predictions/me`, {
        headers: getAuthHeaders(authToken),
        cache: 'no-store',
      });
      if (!res.ok) return;
      const data = await res.json();
      setMyPredictions(Array.isArray(data.predictions) ? data.predictions : []);
    } catch {
      // Ignore transient refresh error.
    }
  }, []);

  // Validate stored token on load.
  useEffect(() => {
    if (!token) {
      setUser(null);
      return;
    }
    let cancelled = false;
    fetch('/api/auth/me', { headers: getAuthHeaders(token), cache: 'no-store' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (cancelled) return;
        if (data?.user) {
          setUser(data.user);
        } else {
          localStorage.removeItem(TOKEN_KEY);
          setToken('');
          setUser(null);
        }
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  }, [token]);

  useEffect(() => {
    if (match?.id && user && token) {
      fetchMyPredictions(match.id, token);
    } else {
      setMyPredictions([]);
    }
  }, [match?.id, user, token, fetchMyPredictions]);

  const clearReconnectTimer = useCallback(() => {
    if (reconnectTimerRef.current) {
      clearTimeout(reconnectTimerRef.current);
      reconnectTimerRef.current = null;
    }
  }, []);

  const applyBall = useCallback((ball) => {
    if (!ball || ball.type !== 'ball' || !Number.isInteger(ball.seq)) {
      return;
    }
    if (ball.seq <= lastAppliedSeqRef.current) {
      return;
    }

    lastAppliedSeqRef.current = ball.seq;

    setBalls((prev) => {
      const next = [ball, ...prev];
      return next.length > MAX_DISPLAYED_BALLS ? next.slice(0, MAX_DISPLAYED_BALLS) : next;
    });

    setMatch((prev) => {
      if (!prev || prev.id !== ball.matchId || ball.seq < prev.lastSeq) {
        return prev;
      }
      const inningsEnded =
        ball.totalWickets >= 10 || ball.totalLegalBalls >= prev.oversLimit * 6;
      let openPredictionInnings = ball.innings;
      let openPredictionOver;
      if (inningsEnded) {
        openPredictionInnings = ball.innings + 1;
        openPredictionOver = 0;
      } else {
        // Any delivery (including wides/no-balls) locks ball.overNumber immediately.
        const nextOver = ball.overNumber + 1;
        if (nextOver >= prev.oversLimit) {
          openPredictionInnings = ball.innings + 1;
          openPredictionOver = 0;
        } else {
          openPredictionOver = nextOver;
        }
      }

      return {
        ...prev,
        teamBatting: ball.battingTeam,
        teamBowling: ball.bowlingTeam,
        currentInnings: ball.innings,
        lastSeq: ball.seq,
        runs: ball.totalRuns,
        wickets: ball.totalWickets,
        legalBalls: ball.totalLegalBalls,
        overs: ball.overs,
        runRate: ball.runRate,
        openPredictionInnings,
        openPredictionOver,
        updatedAt: ball.createdAt,
      };
    });
  }, []);

  const connectWebSocket = useCallback(
    (matchId) => {
      if (unmountedRef.current || manualDisconnectRef.current) {
        return;
      }

      clearReconnectTimer();
      if (wsRef.current) {
        wsRef.current.onopen = null;
        wsRef.current.onmessage = null;
        wsRef.current.onerror = null;
        wsRef.current.onclose = null;
        wsRef.current.close();
      }

      const since = lastAppliedSeqRef.current;
      const wsUrl = buildWebSocketUrl(matchId, since);
      setConnState(attemptRef.current > 0 ? 'reconnecting' : 'loading');

      const socket = new WebSocket(wsUrl);
      wsRef.current = socket;

      socket.onopen = () => {
        if (unmountedRef.current || wsRef.current !== socket) {
          socket.close();
          return;
        }
        attemptRef.current = 0;
        lastStreamActivityRef.current = performance.now();
        setReconnectAttempt(0);
        setErrorMsg(null);
        setConnState('live');
        fetchChatHistory(matchId);
        fetchLeaderboard();
        fetchInningsSummary(matchId);
        if (tokenRef.current) fetchMyPredictions(matchId, tokenRef.current);
      };

      socket.onmessage = (event) => {
        if (unmountedRef.current || wsRef.current !== socket) {
          return;
        }
        lastStreamActivityRef.current = performance.now();
        try {
          const payload = JSON.parse(event.data);
          if (payload.type === 'ball') {
            if (Number.isInteger(payload.seq) && payload.seq > lastAppliedSeqRef.current + 1) {
              socket.onmessage = null;
              socket.close(4000, 'Replay missing deliveries');
              return;
            }
            applyBall(payload);
          } else if (payload.type === 'commentary_updated' && Number.isInteger(payload.seq)) {
            setBalls((prev) =>
              prev.map((ball) =>
                ball.seq === payload.seq
                  ? {
                      ...ball,
                      aiCommentary: payload.aiCommentary,
                      aiCommentaryStatus: payload.aiCommentaryStatus,
                    }
                  : ball
              )
            );
          } else if (payload.type === 'chat') {
            appendChatMessages([payload]);
          } else if (payload.type === 'innings_summary') {
            acceptInningsSummary(payload.summary);
          } else if (payload.type === 'leaderboard_updated') {
            fetchLeaderboard();
            if (activeMatchIdRef.current && tokenRef.current) {
              fetchMyPredictions(activeMatchIdRef.current, tokenRef.current);
            }
          } else if (payload.type === 'error') {
            setErrorMsg(payload.message || 'Server error on live stream.');
          }
        } catch {
          // Ignore malformed frame.
        }
      };

      socket.onerror = () => {
        if (unmountedRef.current || wsRef.current !== socket) {
          return;
        }
        setErrorMsg('Live connection interrupted.');
      };

      socket.onclose = () => {
        if (unmountedRef.current || wsRef.current !== socket) {
          return;
        }
        wsRef.current = null;

        if (manualDisconnectRef.current) {
          setConnState('disconnected');
          return;
        }

        const nextAttempt = attemptRef.current + 1;
        attemptRef.current = nextAttempt;
        setReconnectAttempt(nextAttempt);
        setConnState('reconnecting');

        const delayMs = Math.min(1000 * 2 ** (nextAttempt - 1), MAX_BACKOFF_MS);
        reconnectTimerRef.current = setTimeout(() => {
          connectWebSocket(matchId);
        }, delayMs);
      };
    },
    [
      acceptInningsSummary, applyBall, appendChatMessages, clearReconnectTimer, fetchChatHistory,
      fetchInningsSummary, fetchLeaderboard, fetchMyPredictions
    ]
  );

  useEffect(() => {
    if (connState !== 'live') return;
    const timer = window.setInterval(() => {
      const socket = wsRef.current;
      if (socket?.readyState !== WebSocket.OPEN) return;
      if (performance.now() - lastStreamActivityRef.current > STREAM_TIMEOUT_MS) {
        socket.close(4001, 'Stream timed out');
        return;
      }
      socket.send('ping');
    }, HEARTBEAT_INTERVAL_MS);
    return () => window.clearInterval(timer);
  }, [connState]);

  const loadMatchesAndConnect = useCallback(async (signal) => {
    setConnState('loading');
    setErrorMsg(null);
    manualDisconnectRef.current = false;
    setManualDisconnect(false);

    try {
      const response = await fetch('/api/matches', {
        headers: { Accept: 'application/json' },
        cache: 'no-store',
        signal,
      });
      if (!response.ok) {
        throw new Error(`HTTP ${response.status} loading matches`);
      }
      const data = await response.json();
      if (unmountedRef.current || signal?.aborted) return;
      const list = Array.isArray(data.matches) ? data.matches : [];
      if (list.length === 0) {
        setMatch(null);
        setConnState('disconnected');
        setErrorMsg('No matches are available right now.');
        return;
      }

      const selected = list.find((m) => m.id === 'demo') || list[0];
      if (activeMatchIdRef.current !== selected.id) {
        lastAppliedSeqRef.current = Math.max(0, selected.lastSeq - MAX_DISPLAYED_BALLS);
        setBalls([]);
      }
      activeMatchIdRef.current = selected.id;
      setMatch(selected);
      attemptRef.current = 0;
      setReconnectAttempt(0);
      connectWebSocket(selected.id);
    } catch (err) {
      if (unmountedRef.current || signal?.aborted) {
        return;
      }
      setConnState('disconnected');
      setErrorMsg(err instanceof Error ? err.message : 'Unable to reach match API.');
    }
  }, [connectWebSocket]);

  useEffect(() => {
    unmountedRef.current = false;
    const controller = new AbortController();
    loadMatchesAndConnect(controller.signal);

    return () => {
      controller.abort();
      unmountedRef.current = true;
      clearReconnectTimer();
      if (wsRef.current) {
        wsRef.current.close();
        wsRef.current = null;
      }
    };
  }, [clearReconnectTimer, loadMatchesAndConnect]);

  const handleDisconnect = () => {
    manualDisconnectRef.current = true;
    setManualDisconnect(true);
    clearReconnectTimer();
    if (wsRef.current) {
      wsRef.current.close();
      wsRef.current = null;
    }
    setConnState('disconnected');
  };

  const handleReconnect = () => {
    manualDisconnectRef.current = false;
    setManualDisconnect(false);
    setErrorMsg(null);
    attemptRef.current = 0;
    setReconnectAttempt(0);
    if (activeMatchIdRef.current) {
      connectWebSocket(activeMatchIdRef.current);
    } else {
      loadMatchesAndConnect();
    }
  };

  const handleAuthSubmit = async (e) => {
    e.preventDefault();
    setAuthError('');
    setAuthBusy(true);
    try {
      const endpoint = authMode === 'signup' ? '/api/auth/signup' : '/api/auth/login';
      const body =
        authMode === 'signup'
          ? {
              email: authForm.email,
              password: authForm.password,
              name: authForm.displayName,
            }
          : { email: authForm.email, password: authForm.password };

      const res = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
        body: JSON.stringify(body),
      });
      const data = await res.json();
      if (!res.ok) {
        setAuthError(data.error || `Request failed (${res.status})`);
        return;
      }
      localStorage.setItem(TOKEN_KEY, data.token);
      setToken(data.token);
      setUser(data.user);
      setAuthForm({ email: '', password: '', displayName: '' });
      setPredFeedback(null);
    } catch {
      setAuthError('Network error. Please try again.');
    } finally {
      setAuthBusy(false);
    }
  };

  const handleLogout = () => {
    localStorage.removeItem(TOKEN_KEY);
    setToken('');
    setUser(null);
    setMyPredictions([]);
    setPredFeedback(null);
    setSimMsg('');
  };

  const handleSimulateBall = async () => {
    if (!match || !token) return;
    setSimBusy(true);
    setSimMsg('');
    try {
      const res = await fetch(`/api/matches/${encodeURIComponent(match.id)}/simulate`, {
        method: 'POST',
        headers: getAuthHeaders(token),
      });
      const data = await res.json();
      if (!res.ok) {
        setSimMsg(data.error || `Failed (${res.status})`);
        return;
      }
      setSimMsg(`Simulated ball #${data.ball.seq}`);
    } catch {
      setSimMsg('Network error triggering ball.');
    } finally {
      setSimBusy(false);
    }
  };

  const handlePredictSubmit = async (e) => {
    e.preventDefault();
    if (!match || !token) return;
    const innings = match.openPredictionInnings ?? match.currentInnings;
    const over = match.openPredictionOver ?? 0;

    setPredBusy(true);
    setPredFeedback(null);
    try {
      const res = await fetch(`/api/matches/${encodeURIComponent(match.id)}/predictions`, {
        method: 'POST',
        headers: {
          ...getAuthHeaders(token),
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ innings, over, bucket: selectedBucket }),
      });
      const data = await res.json();
      if (!res.ok) {
        setPredFeedback({
          kind: res.status === 409 ? 'locked' : 'error',
          text: data.error || `Could not save prediction (${res.status}).`,
        });
        return;
      }
      setPredFeedback({
        kind: 'ok',
        text: `Locked in "${selectedBucket}" for ${ordinal(innings)} inn, Over ${over + 1}.`,
      });
      fetchMyPredictions(match.id, token);
    } catch {
      setPredFeedback({ kind: 'error', text: 'Network error submitting prediction.' });
    } finally {
      setPredBusy(false);
    }
  };

  const handleChatSubmit = async (e) => {
    e.preventDefault();
    if (!match || !token) return;
    const text = chatText.trim();
    if (!text) return;

    setChatBusy(true);
    setChatFeedback(null);
    try {
      const res = await fetch(`/api/matches/${encodeURIComponent(match.id)}/chat`, {
        method: 'POST',
        headers: {
          ...getAuthHeaders(token),
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ text }),
      });
      const data = await res.json();
      if (!res.ok) {
        const kind = res.status === 429 || res.status === 503 ? 'locked' : 'error';
        setChatFeedback({
          kind,
          text: data.error || `Message could not be posted (${res.status}).`,
        });
        return;
      }
      if (data.message) {
        appendChatMessages([data.message]);
      }
      setChatText('');
    } catch {
      setChatFeedback({
        kind: 'locked',
        text: 'Network error sending message. Please retry.',
      });
    } finally {
      setChatBusy(false);
    }
  };

  const handleAsk = async (questionText) => {
    if (!match) return;
    const question = (questionText ?? askQuestion).trim();
    if (!question) return;

    setAskBusy(true);
    setAskQuestion(question);
    setAskAnswer(null);
    try {
      const res = await fetch(`/api/matches/${encodeURIComponent(match.id)}/ask`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
        body: JSON.stringify({ question }),
      });
      const data = await res.json();
      setAskAnswer({
        ok: res.ok,
        text: data.answer || data.error || 'No answer available.',
      });
    } catch {
      setAskAnswer({ ok: false, text: 'Could not reach the match assistant. Please retry.' });
    } finally {
      setAskBusy(false);
    }
  };

  const recentBalls = balls.slice(0, 12).reverse();
  const isEmpty = connState === 'live' && balls.length === 0;
  const openInnings = match?.openPredictionInnings ?? match?.currentInnings ?? 1;
  const openOverIdx = match?.openPredictionOver ?? 0;
  const openOverLabel = openOverIdx + 1;
  const alreadyPickedOpenOver = myPredictions.some(
    (p) => p.innings === openInnings && p.over === openOverIdx
  );

  return (
    <div className="page">
      <header className="topbar">
        <div className="brand">
          <span className="brand-mark" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="20" height="20" fill="none">
              <circle cx="12" cy="12" r="9" stroke="currentColor" strokeWidth="2" />
              <path
                d="M7.5 6.5c2.5 3.5 2.5 7.5 0 11M16.5 6.5c-2.5 3.5-2.5 7.5 0 11"
                stroke="currentColor"
                strokeWidth="1.6"
                strokeDasharray="2 2"
                strokeLinecap="round"
              />
            </svg>
          </span>
          <div>
            <span className="brand-name">Krikbuzz Live</span>
            <span className="brand-sub">Real-time Match Center</span>
          </div>
        </div>

        <div className="topbar-actions">
          <a className="btn btn-secondary stadium-link" href="/stadium-momentum.html">
            Stadium simulator
          </a>
          <span className={`conn-pill conn-${connState}`} aria-live="polite">
            <span className="conn-dot" aria-hidden="true" />
            {CONNECTION_LABELS[connState]}
            {connState === 'reconnecting' && reconnectAttempt > 0 ? ` (#${reconnectAttempt})` : ''}
          </span>
          {connState === 'live' || connState === 'loading' ? (
            <button
              type="button"
              className="btn btn-secondary"
              onClick={handleDisconnect}
              disabled={!match}
            >
              Disconnect
            </button>
          ) : (
            <button type="button" className="btn btn-primary" onClick={handleReconnect}>
              Reconnect
            </button>
          )}
        </div>
      </header>

      {(connState === 'reconnecting' || connState === 'disconnected') && (
        <div className={`banner banner-${connState}`} role="status">
          <span>
            {connState === 'reconnecting'
              ? `Connection lost. Reconnecting from ball #${lastAppliedSeqRef.current} (attempt ${reconnectAttempt})...`
              : errorMsg ||
                (manualDisconnect
                  ? `Paused at ball #${lastAppliedSeqRef.current}. Click Reconnect to catch up with zero gaps.`
                  : `Disconnected at ball #${lastAppliedSeqRef.current}.`)}
          </span>
        </div>
      )}

      <main className="main">
        {!match && connState === 'loading' && (
          <section className="panel state-panel">
            <div className="spinner" aria-hidden="true" />
            <h2>Loading match center...</h2>
            <p>Fetching live matches and connecting to the WebSocket feed.</p>
          </section>
        )}

        {!match && connState === 'disconnected' && (
          <section className="panel state-panel">
            <h2>Unable to load match</h2>
            <p>{errorMsg || 'Check that the backend is running and try again.'}</p>
            <button type="button" className="btn btn-primary" onClick={handleReconnect}>
              Try again
            </button>
          </section>
        )}

        {match && (
          <>
            <section className="panel scoreboard" aria-label="Live scoreboard">
              <div className="score-header">
                <div>
                  <p className="match-eyebrow">
                    {ordinal(match.currentInnings)} Innings &middot; {match.oversLimit} overs loop
                  </p>
                  <h1 className="match-title">{match.title}</h1>
                  <p className="match-venue">{match.venue}</p>
                </div>
                <span className="seq-tag">Seq #{match.lastSeq}</span>
              </div>

              <div className="score-main">
                <div className="score-team">
                  <span className="team-batting">{match.teamBatting}</span>
                  <span className="team-versus">vs {match.teamBowling}</span>
                </div>
                <div className="score-figure">
                  <span className="score-runs">
                    {match.runs}/{match.wickets}
                  </span>
                  <span className="score-overs">({match.overs} ov)</span>
                </div>
              </div>

              <dl className="score-stats">
                <div>
                  <dt>Run Rate</dt>
                  <dd>{Number(match.runRate ?? 0).toFixed(2)}</dd>
                </div>
                <div>
                  <dt>Legal Balls</dt>
                  <dd>{match.legalBalls}</dd>
                </div>
                <div>
                  <dt>Last Synced</dt>
                  <dd>#{lastAppliedSeqRef.current}</dd>
                </div>
              </dl>

              <div className="recent-strip">
                <span className="recent-label">Recent</span>
                <div className="chip-row" aria-label="Recent deliveries">
                  {recentBalls.length === 0 ? (
                    <span className="recent-empty">Waiting for deliveries...</span>
                  ) : (
                    recentBalls.map((ball) => {
                      const chip = formatBallChip(ball);
                      return (
                        <span
                          key={ball.seq}
                          className={`ball-chip ball-${chip.variant}`}
                          title={`#${ball.seq} • ${ball.overLabel} ov`}
                        >
                          {chip.label}
                        </span>
                      );
                    })
                  )}
                </div>
              </div>
            </section>

            <nav className="match-shortcuts" aria-label="Match sections">
              <a href="#ball-feed">Feed</a>
              <a href="#predictions">Predict</a>
              <a href="#leaderboard">Leaderboard</a>
              <a href="#ask-match">Ask</a>
              <a href="#fan-chat">Chat</a>
            </nav>

            {inningsSummary?.matchId === match.id && (
              <section className="panel innings-highlights" aria-labelledby="innings-highlights-title">
                <div className="card-head">
                  <h2 id="innings-highlights-title">Innings {inningsSummary.innings} highlights</h2>
                  <span className="feed-count">
                    {inningsSummary.source === 'gemini' ? 'AI picks from the scorecard' : 'Scorecard highlights'}
                  </span>
                </div>
                <ol>
                  {inningsSummary.highlights.map((highlight) => <li key={highlight}>{highlight}</li>)}
                </ol>
              </section>
            )}

            <div className="content-grid">
              <section id="ball-feed" className="panel feed-panel" aria-label="Ball by ball commentary" tabIndex={-1}>
                <div className="feed-header">
                  <h2>Ball-by-ball feed</h2>
                  <span className="feed-count desktop-feed-count">{balls.length} shown</span>
                  <span className="feed-count mobile-feed-count">
                    {showOlderBalls || balls.length <= PHONE_FEED_PREVIEW
                      ? `${balls.length} shown`
                      : `${PHONE_FEED_PREVIEW} of ${balls.length} shown`}
                  </span>
                </div>

                {connState === 'loading' && balls.length === 0 && (
                  <div className="state-inline">
                    <div className="spinner spinner-sm" aria-hidden="true" />
                    <span>Syncing deliveries from the server...</span>
                  </div>
                )}

                {isEmpty && (
                  <div className="state-inline empty-state">
                    <p className="empty-title">No deliveries yet</p>
                    <p className="empty-sub">
                      Connected to the live stream. New deliveries appear here every 2.5 seconds.
                    </p>
                  </div>
                )}

                {balls.length > 0 && (
                  <ul id="delivery-list" className={`ball-list${showOlderBalls ? '' : ' is-compact'}`}>
                    {balls.map((ball, index) => {
                      const chip = formatBallChip(ball);
                      const pause = formatDeliveryPause(balls[index + 1], ball);
                      return (
                        <li key={ball.seq} className={index >= PHONE_FEED_PREVIEW ? 'older-delivery' : undefined}>
                          <div className="ball-row">
                            <div className="ball-left">
                              <span className="ball-over">
                                {ball.overLabel}
                                {!ball.legalBall && <span className="extra-flag">EX</span>}
                              </span>
                              <span className={`ball-chip ball-${chip.variant}`}>{chip.label}</span>
                            </div>
                            <div className="ball-body">
                              <p className="ball-matchup">
                                <strong>{ball.bowler}</strong> to <strong>{ball.batsman}</strong>
                                <span className="ball-score-after">
                                  {ball.totalRuns}/{ball.totalWickets}
                                </span>
                              </p>
                              <p className="ball-commentary">{ball.commentary}</p>
                              {ball.aiCommentary && (
                                <p className="ball-ai-commentary">
                                  <span className="ai-tag">AI</span> {ball.aiCommentary}
                                </p>
                              )}
                            </div>
                            <span className="ball-seq">#{ball.seq}</span>
                          </div>
                          {pause && <p className="delivery-pause">{pause} between deliveries</p>}
                        </li>
                      );
                    })}
                  </ul>
                )}
                {balls.length > PHONE_FEED_PREVIEW && (
                  <button
                    type="button"
                    className="btn btn-secondary feed-expand"
                    aria-expanded={showOlderBalls}
                    aria-controls="delivery-list"
                    onClick={() => setShowOlderBalls((shown) => !shown)}
                  >
                    {showOlderBalls ? 'Show fewer deliveries' : 'Show older deliveries'}
                  </button>
                )}
              </section>

              <aside className="sidebar">
                <section className="panel side-card" aria-label="Account and admin controls">
                  {!user ? (
                    <>
                      <div className="auth-tabs" role="group" aria-label="Account action">
                        <button
                          type="button"
                          aria-pressed={authMode === 'login'}
                          className={`tab-btn ${authMode === 'login' ? 'active' : ''}`}
                          onClick={() => {
                            setAuthMode('login');
                            setAuthError('');
                          }}
                        >
                          Log in
                        </button>
                        <button
                          type="button"
                          aria-pressed={authMode === 'signup'}
                          className={`tab-btn ${authMode === 'signup' ? 'active' : ''}`}
                          onClick={() => {
                            setAuthMode('signup');
                            setAuthError('');
                          }}
                        >
                          Sign up
                        </button>
                      </div>
                      <form className="auth-form" onSubmit={handleAuthSubmit}>
                        {authMode === 'signup' && (
                          <input
                            type="text"
                            aria-label="Display name"
                            placeholder="Display name"
                            value={authForm.displayName}
                            onChange={(e) =>
                              setAuthForm((f) => ({ ...f, displayName: e.target.value }))
                            }
                            autoComplete="name"
                          />
                        )}
                        <input
                          type="email"
                          aria-label="Email address"
                          required
                          placeholder="Email address"
                          value={authForm.email}
                          onChange={(e) => setAuthForm((f) => ({ ...f, email: e.target.value }))}
                          autoComplete="email"
                        />
                        <input
                          type="password"
                          aria-label="Password"
                          required
                          minLength={6}
                          placeholder="Password (min 6 chars)"
                          value={authForm.password}
                          onChange={(e) => setAuthForm((f) => ({ ...f, password: e.target.value }))}
                          autoComplete={authMode === 'signup' ? 'new-password' : 'current-password'}
                        />
                        <div role="status">
                          {authError && <p className="inline-msg msg-error">{authError}</p>}
                        </div>
                        <button type="submit" className="btn btn-primary" disabled={authBusy}>
                          {authBusy
                            ? 'Please wait...'
                            : authMode === 'signup'
                              ? 'Create fan account'
                              : 'Log in'}
                        </button>
                      </form>
                    </>
                  ) : (
                    <div className="account-box">
                      <div className="account-row">
                        <div>
                          <p className="account-name">{user.displayName}</p>
                          <p className="account-email">{user.email}</p>
                        </div>
                        <span className={`role-badge role-${user.role}`}>{user.role}</span>
                      </div>
                      <div className="account-actions">
                        {user.role === 'admin' && (
                          <button
                            type="button"
                            className="btn btn-primary"
                            onClick={handleSimulateBall}
                            disabled={simBusy}
                          >
                            {simBusy ? 'Simulating...' : 'Simulate ball'}
                          </button>
                        )}
                        <button
                          type="button"
                          className="btn btn-secondary"
                          onClick={handleLogout}
                        >
                          Log out
                        </button>
                      </div>
                      <div role="status">
                        {simMsg && <p className="inline-msg msg-ok">{simMsg}</p>}
                      </div>
                      <WicketAlerts key={match.id + ':' + user.id} matchId={match.id} token={token} />
                    </div>
                  )}
                </section>

                <section id="predictions" className="panel side-card" aria-label="Over predictions" tabIndex={-1}>
                  <div className="card-head">
                    <h2>Predict runs</h2>
                    <span className="open-pill">
                      {ordinal(openInnings)} inn &middot; Over {openOverLabel} open
                    </span>
                  </div>
                  <p className="card-sub">
                    Total runs including extras. Exact = <strong>10 pts</strong>, adjacent ={' '}
                    <strong>3 pts</strong>. Picks lock as soon as the first delivery (even a wide)
                    is bowled.
                  </p>
                  {openOverIdx > 0 && openInnings === match.currentInnings && (
                    <p className="lock-note">
                      Over {openOverIdx} is locked because its first delivery has been bowled.
                    </p>
                  )}

                  {!user ? (
                    <p className="muted-note">Log in or sign up above to submit predictions.</p>
                  ) : (
                    <form onSubmit={handlePredictSubmit} className="pred-form">
                      <div className="bucket-grid" role="group" aria-label="Run buckets">
                        {BUCKETS.map((b) => (
                          <button
                            key={b}
                            type="button"
                            className={`bucket-btn ${selectedBucket === b ? 'selected' : ''}`}
                            onClick={() => setSelectedBucket(b)}
                          >
                            {b}
                          </button>
                        ))}
                      </div>
                      <button
                        type="submit"
                        className="btn btn-primary"
                        disabled={predBusy || alreadyPickedOpenOver}
                      >
                        {alreadyPickedOpenOver
                          ? `Already predicted Over ${openOverLabel}`
                          : predBusy
                            ? 'Submitting...'
                            : `Lock in ${selectedBucket} for Over ${openOverLabel}`}
                      </button>
                      <div role="status">
                        {predFeedback && (
                          <p className={`inline-msg msg-${predFeedback.kind}`}>{predFeedback.text}</p>
                        )}
                      </div>
                    </form>
                  )}

                  {myPredictions.length > 0 && (
                    <ul className="my-preds">
                      {myPredictions.slice(0, 6).map((p) => (
                        <li key={p.id} className="my-pred-row">
                          <span>
                            {ordinal(p.innings)} Ov {p.over + 1} · <strong>{p.bucket}</strong>
                          </span>
                          <span className={`pred-status st-${p.status}`}>
                            {p.status === 'scored'
                              ? `${p.actualRuns}r (+${p.pointsAwarded})`
                              : p.status === 'void'
                                ? 'Void (0)'
                                : 'Pending'}
                          </span>
                        </li>
                      ))}
                    </ul>
                  )}
                </section>

                <section id="leaderboard" className="panel side-card" aria-label="Leaderboard" tabIndex={-1}>
                  <div className="card-head">
                    <h2>Leaderboard</h2>
                    <button
                      type="button"
                      className="link-btn"
                      onClick={fetchLeaderboard}
                    >
                      Refresh
                    </button>
                  </div>

                  {leaderboard.length === 0 ? (
                    <p className="muted-note">
                      No scored predictions yet. Complete an over to populate the standings.
                    </p>
                  ) : (
                    <ol className="lb-list">
                      {leaderboard.slice(0, 10).map((entry) => (
                        <li key={entry.userId} className="lb-row">
                          <span className="lb-rank">#{entry.rank}</span>
                          <span className="lb-name">{entry.displayName}</span>
                          <span className="lb-meta">
                            {entry.exactHits}E/{entry.adjacentHits}A
                          </span>
                          <strong className="lb-pts">{entry.points}</strong>
                        </li>
                      ))}
                    </ol>
                  )}
                </section>

                <section id="ask-match" className="panel side-card" aria-label="Ask the Match" tabIndex={-1}>
                  <div className="card-head">
                    <h2>Ask the match</h2>
                    <span className="ai-tag">Grounded</span>
                  </div>
                  <p className="card-sub">
                    Uses verified database stats for the current innings only.
                  </p>
                  <div className="chip-row ask-chips">
                    {ASK_SUGGESTIONS.map((q) => (
                      <button
                        key={q}
                        type="button"
                        className="ask-chip"
                        disabled={askBusy}
                        onClick={() => handleAsk(q)}
                      >
                        {q}
                      </button>
                    ))}
                  </div>
                  <form
                    className="inline-form"
                    onSubmit={(e) => {
                      e.preventDefault();
                      handleAsk(askQuestion);
                    }}
                  >
                    <input
                      type="text"
                      maxLength={300}
                      aria-label="Question about this match"
                      placeholder="Ask about score, wickets, overs, RR, top scorer..."
                      value={askQuestion}
                      onChange={(e) => setAskQuestion(e.target.value)}
                    />
                    <button type="submit" className="btn btn-primary" disabled={askBusy}>
                      {askBusy ? '...' : 'Ask'}
                    </button>
                  </form>
                  <VoiceQuestionButton disabled={askBusy} onTranscript={setAskQuestion} />
                  <div role="status">
                    {askAnswer && (
                      <p className={`inline-msg ${askAnswer.ok ? 'msg-ok' : 'msg-locked'}`}>
                        {askAnswer.text}
                      </p>
                    )}
                  </div>
                </section>

                <section id="fan-chat" className="panel side-card" aria-label="Fan chat" tabIndex={-1}>
                  <div className="card-head">
                    <h2>Fan chat</h2>
                    <span className="feed-count">{chatMessages.length} msgs</span>
                  </div>
                  <div className="chat-log">
                    {chatMessages.length === 0 ? (
                      <p className="muted-note">No messages yet. Join the conversation!</p>
                    ) : (
                      chatMessages.map((msg) => (
                        <div key={msg.id} className="chat-item">
                          <span className="chat-author">{msg.displayName}</span>
                          <p className="chat-text">{msg.text}</p>
                        </div>
                      ))
                    )}
                  </div>
                  {!user ? (
                    <p className="muted-note">Log in or sign up above to post (max 5 / 10s).</p>
                  ) : (
                    <form className="inline-form" onSubmit={handleChatSubmit}>
                      <input
                        type="text"
                        maxLength={500}
                        aria-label="Fan chat message"
                        placeholder="Say something (moderated, 5 / 10s)..."
                        value={chatText}
                        onChange={(e) => setChatText(e.target.value)}
                      />
                      <button type="submit" className="btn btn-primary" disabled={chatBusy}>
                        {chatBusy ? '...' : 'Send'}
                      </button>
                    </form>
                  )}
                  <div role="status">
                    {chatFeedback && (
                      <p className={`inline-msg msg-${chatFeedback.kind}`}>{chatFeedback.text}</p>
                    )}
                  </div>
                </section>
              </aside>
            </div>
          </>
        )}
      </main>

      <footer className="footer">
        <p>Krikbuzz Live &middot; Simulated cricket</p>
      </footer>
    </div>
  );
}
