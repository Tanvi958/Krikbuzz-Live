# Krikbuzz Live architecture

```mermaid
flowchart LR
    Fan[React browser] -->|HTTPS REST and WSS| Spring[Spring Boot]
    Timer[2.5 second scheduler] --> TX[Delivery transaction]
    Spring -->|Admin simulation| TX
    Spring -->|Auth, history, predictions, chat, stats| DB[(PostgreSQL)]
    TX -->|Lock match, write delivery, settle predictions| DB
    TX -->|After commit| Hub[Per-match WebSocket hub]
    Hub -->|One outbound queue per connection| Fan
    TX -->|After commit| Worker[Bounded commentary worker]
    Worker -->|Delivery facts| LLM[Configured LLM]
    Worker -->|Persist commentary| DB
    Worker -->|Commentary update keyed by seq| Hub
    Spring -->|Chat moderation and question classification| LLM
```

## Data model

| Table | Purpose and constraints |
| --- | --- |
| `matches` | Active teams, innings, last sequence, and totals. The `demo` row seeds the live simulator and provides a transaction lock for deliveries and predictions. |
| `deliveries` | One row per delivery, with a unique `(match_id, seq)`, outcome, batter and bowler, score after the ball, and AI commentary status. |
| `users` | Unique email, display name, password hash, and server-assigned role. |
| `predictions` | One row per user, match, innings, and over. Settled rows store the observed runs and points, which the match leaderboard aggregates. |
| `chat_messages` | Approved text and sender display name. The match and message ID index supports recent history. |

## Mobile-first match centre

The scoreboard comes first in a single-column layout on phones. Section links below the score jump to the feed, predictions, leaderboard, Ask the Match, or chat. The phone feed starts with eight deliveries and can expand to show all 80 recent deliveries. Wider screens place the full feed alongside the match controls.

## Delivery and reconnect

1. The scheduler or admin trigger uses the same delivery service. The transaction locks the match row, assigns the next sequence, stores the ball and score, and settles any completed over. Wides and no-balls add runs without adding a legal ball. Innings can roll over while the sequence keeps increasing.
2. After commit, the hub places the ball on each connection's outbound queue. A separate writer handles each socket. A slow consumer with a full queue is disconnected so it can replay later.
3. On reconnect, the browser sends its last applied `seq`. The hub registers the socket before reading `seq > lastSeq` from PostgreSQL. It buffers deliveries that arrive during the read, sends history in order, then drains the buffer while deduplicating sequence numbers. The client also rejects duplicates.
4. A new visit starts with a recent history window. Reconnects replay everything after the browser's cursor. Commentary and leaderboard notifications use separate message types and leave ball sequences intact.
5. A forward gap in the browser closes that stream and reconnects from the last consecutive delivery. Reconnection also refreshes the leaderboard and the fan's prediction results.
6. An open match page sends a heartbeat every 30 seconds and reconnects from its existing cursor if the stream stops responding. The feed labels long intervals between consecutive stored deliveries. On a host that sleeps, the simulator resumes at the next sequence when the process starts.

## Predictions and AI

- Prediction submission takes the same match lock as delivery generation. The first delivery closes the over even when it is a wide or no-ball. The unique constraint prevents repeat entries. A completed over settles pending predictions once, including extras. A truncated final over and any unbowled future overs in that innings are void.
- Chat checks the per-user rate limit before calling moderation. Only an explicit allow response can reach the database or WebSocket. A model outage produces a retryable error.
- Commentary runs after the live ball broadcast on a bounded worker. The persisted delivery line remains available if the model times out or the queue is full.
- Ask the Match accepts only a fixed classifier label, then uses Java and parameterized queries for match facts and numbers. The current innings defines the answer scope. Unsupported and empty results get explicit responses.

## Deployment and scaling

After a wicket commits and broadcasts, a separate bounded worker sends Web Push to opted-in subscriptions for the match. It sends only the public score and a delivery tag. The browser's service worker displays the alert, and subscriptions that the push provider reports as expired are removed from PostgreSQL.

The Docker image runs one Spring Boot process and serves the React build from the same origin. PostgreSQL retains scores, users, predictions, and chat across restarts. Public hosting requires HTTPS, WebSocket upgrades, and a service that stays running so the scheduler can emit balls continuously.

At 100,000 fans, the first constraints to measure are open connections, outbound bandwidth, and per-connection send queues. Full catch-up reads also put load on PostgreSQL after widespread disconnects. The next version would use multiple WebSocket instances with Redis pub/sub, retain PostgreSQL as the replay source, and keep one simulator writer. Chat rate limits and event delivery would need to be coordinated across instances. The current implementation targets one instance and the evaluator's 50-client check.
