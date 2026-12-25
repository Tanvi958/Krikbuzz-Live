package com.krikbuzzlive.ws;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

public final class ClientConnection {

    private static final Logger log = LoggerFactory.getLogger(ClientConnection.class);
    static final int MAX_OUTBOUND_QUEUE = 512;
    static final int MAX_REPLAY_BUFFER = 2048;

    public record QueuedBall(int seq, String json) {
    }

    private final WebSocketSession session;
    private final String matchId;
    private final int since;
    private final Runnable onClosed;
    private final Object lock = new Object();
    private final ArrayBlockingQueue<String> sendQueue = new ArrayBlockingQueue<>(MAX_OUTBOUND_QUEUE);
    private final List<QueuedBall> replayBuffer = new ArrayList<>();

    private boolean replaying = true;
    private int lastEnqueuedSeq;
    private volatile boolean closed = false;
    private volatile Thread writerThread;
    private volatile Thread replayThread;

    public ClientConnection(WebSocketSession session, String matchId, int since, Runnable onClosed) {
        this.session = session;
        this.matchId = matchId;
        this.since = since;
        this.lastEnqueuedSeq = since;
        this.onClosed = onClosed;
    }

    public String sessionId() {
        return session.getId();
    }

    public String matchId() {
        return matchId;
    }

    public boolean isClosed() {
        return closed;
    }

    public void startWriter() {
        writerThread = Thread.ofVirtual()
                .name("ws-writer-" + session.getId())
                .start(this::runWriterLoop);
    }

    public void startReplayAsync(Supplier<List<QueuedBall>> historySupplier) {
        replayThread = Thread.ofVirtual()
                .name("ws-replay-" + session.getId())
                .start(() -> runReplay(historySupplier));
    }

    /**
     * Called by the broadcaster thread. Strictly non-blocking so a slow client
     * can never delay broadcasts to other clients.
     */
    public void onLiveBall(int seq, String json) {
        if (closed) {
            return;
        }
        boolean dropSlowClient = false;
        synchronized (lock) {
            if (closed) {
                return;
            }
            if (replaying) {
                if (replayBuffer.size() >= MAX_REPLAY_BUFFER) {
                    dropSlowClient = true;
                } else {
                    replayBuffer.add(new QueuedBall(seq, json));
                    return;
                }
            } else {
                if (seq <= lastEnqueuedSeq) {
                    return;
                }
                if (!sendQueue.offer(json)) {
                    dropSlowClient = true;
                } else {
                    lastEnqueuedSeq = seq;
                    return;
                }
            }
        }
        if (dropSlowClient) {
            log.warn("Closing slow WebSocket client session={} match={}", session.getId(), matchId);
            closeAsync(CloseStatus.POLICY_VIOLATION);
        }
    }

    /**
     * Best-effort non-blocking notification (e.g., leaderboard_updated).
     * Never modifies seq tracking or delays the broadcaster.
     */
    public void onNotification(String json) {
        if (closed) {
            return;
        }
        synchronized (lock) {
            if (closed || replaying) {
                return;
            }
            sendQueue.offer(json);
        }
    }

    private void runReplay(Supplier<List<QueuedBall>> historySupplier) {
        try {
            List<QueuedBall> history = historySupplier.get();
            int replayCursor = since;

            for (QueuedBall item : history) {
                if (closed || !session.isOpen()) {
                    return;
                }
                if (item.seq() <= replayCursor) {
                    continue;
                }
                if (!offerWithTimeout(item.json())) {
                    closeAsync(CloseStatus.POLICY_VIOLATION);
                    return;
                }
                replayCursor = item.seq();
            }

            while (!closed && session.isOpen()) {
                List<QueuedBall> overflow;
                synchronized (lock) {
                    if (closed || !session.isOpen()) {
                        return;
                    }
                    replayBuffer.sort(Comparator.comparingInt(QueuedBall::seq));
                    List<QueuedBall> deduped = new ArrayList<>(replayBuffer.size());
                    int cursor = replayCursor;
                    for (QueuedBall buffered : replayBuffer) {
                        if (buffered.seq() > cursor) {
                            deduped.add(buffered);
                            cursor = buffered.seq();
                        }
                    }
                    replayBuffer.clear();

                    if (deduped.size() <= sendQueue.remainingCapacity()) {
                        for (QueuedBall item : deduped) {
                            sendQueue.offer(item.json());
                            replayCursor = item.seq();
                        }
                        lastEnqueuedSeq = replayCursor;
                        replaying = false;
                        return;
                    }
                    overflow = deduped;
                }

                // Drain overflow outside lock so broadcaster never blocks.
                for (QueuedBall item : overflow) {
                    if (closed || !session.isOpen()) {
                        return;
                    }
                    if (!offerWithTimeout(item.json())) {
                        closeAsync(CloseStatus.POLICY_VIOLATION);
                        return;
                    }
                    replayCursor = item.seq();
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            closeQuietly(CloseStatus.GOING_AWAY);
        } catch (Exception ex) {
            log.warn("Replay failed for session={} match={}: {}", session.getId(), matchId, ex.getMessage());
            closeQuietly(CloseStatus.SERVER_ERROR);
        }
    }

    private boolean offerWithTimeout(String payload) throws InterruptedException {
        return sendQueue.offer(payload, 10, TimeUnit.SECONDS);
    }

    private void runWriterLoop() {
        try {
            while (!closed && session.isOpen()) {
                String payload = sendQueue.take();
                if (closed || !session.isOpen()) {
                    break;
                }
                session.sendMessage(new TextMessage(payload));
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException ex) {
            log.debug("WebSocket write failed session={}: {}", session.getId(), ex.getMessage());
        } catch (Exception ex) {
            log.debug("WebSocket writer stopped session={}: {}", session.getId(), ex.getMessage());
        } finally {
            closeQuietly(CloseStatus.NORMAL);
        }
    }

    public void closeAsync(CloseStatus status) {
        if (markClosed()) {
            Thread.ofVirtual()
                    .name("ws-close-" + session.getId())
                    .start(() -> finishClose(status));
        }
    }

    public void closeQuietly(CloseStatus status) {
        if (markClosed()) {
            finishClose(status);
        }
    }

    private boolean markClosed() {
        synchronized (lock) {
            if (closed) {
                return false;
            }
            closed = true;
            replayBuffer.clear();
        }
        onClosed.run();
        Thread w = writerThread;
        if (w != null && w != Thread.currentThread()) {
            w.interrupt();
        }
        Thread r = replayThread;
        if (r != null && r != Thread.currentThread()) {
            r.interrupt();
        }
        return true;
    }

    private void finishClose(CloseStatus status) {
        if (session.isOpen()) {
            try {
                session.close(status);
            } catch (IOException ignored) {
                // Session already closing or disconnected.
            }
        }
    }
}
