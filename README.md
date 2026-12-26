# Krikbuzz Live

Live cricket platform built with Java 21, Spring Boot (Maven Wrapper, Flyway, Spring Security, JWT, native WebSocket), React (JavaScript, Vite, CSS), PostgreSQL, and Docker Compose.

[Open the live match centre](https://krikbuzz-live-3pci.onrender.com/) · [Stadium simulator](https://krikbuzz-live-3pci.onrender.com/stadium-momentum.html) · [Architecture](ARCHITECTURE.md)

## Evaluate the live demo

Open the match centre in a private window. The public scoreboard, delivery feed, leaderboard, chat history, and Ask the Match work without an account. The demo match ID is `demo`. On a phone, the links below the scoreboard jump to the feed, predictions, leaderboard, Ask, and chat.

| Test role | How to sign in |
| --- | --- |
| Hosted fan | Choose **Sign up** with a unique test email and password, then use those credentials to log in and test predictions and chat. |
| Local admin | Use `admin@krikbuzz.local` and the password set in `ADMIN_PASSWORD` in your local `.env`. |
| Hosted admin | The account is configured on the host. Dedicated credentials can be provided through the evaluator's private channel. |

### Feature status

| Area | Live status |
| --- | --- |
| Auth and roles | Fan signup and login, plus server-side restrictions on admin simulation. |
| Score and replay | PostgreSQL stores each sequenced delivery. The scoreboard counts legal balls for overs, and reconnecting clients replay the balls after their last sequence number. |
| Realtime | In a public check, 50 clients received all four measured live deliveries within one second. A separate reconnect check received three missed balls followed by two live balls in order. |
| Predictions and leaderboard | Picks lock when the first delivery is bowled. Duplicate picks are rejected, completed overs are scored, and the leaderboard updates live. |
| Fan chat | Approved messages persist and broadcast over WebSocket. Groq handles moderation. Abuse returns HTTP 422 and the sixth attempt within ten seconds returns HTTP 429. |
| Ask and commentary | Ask uses Groq for question classification and PostgreSQL for the answer values. Gemini generates commentary asynchronously. The factual delivery line stays visible when AI enrichment is delayed or unavailable. |
| Bonus features | Offline scorecard, voice Ask, and opt-in wicket push alerts are deployed. Wicket alert delivery depends on browser permissions and the simulator running. |

The hosted app uses **Render Free and Neon PostgreSQL**. The simulator delivers a ball about every 2.5 seconds while the service is running. When Render spins down the app, the simulator pauses and resumes at the next sequence after startup. The live link can take longer to open after inactivity. Redis fan-out across multiple instances is an open extension.

## Setup (Windows PowerShell)

Install Docker with Compose for the single-origin stack. For local development and tests, also install Java 21 and Node.js 22 or newer. Create `.env` from [the template](.env.example) and replace the password and JWT placeholders. Keep `.env` out of Git. If port `5432` is in use, set `POSTGRES_PORT=15432` in `.env`.

```powershell
Copy-Item .env.example .env
```

Install frontend dependencies:

```powershell
Push-Location frontend
npm install
Pop-Location
```

## Startup

### Option A: Production-style single-origin stack (Docker Compose)

```powershell
docker compose up --build -d
docker compose ps
```

Open `http://localhost:8080` (or set `$env:APP_PORT="18080"` if `8080` is busy). Flyway applies the database migrations, seeds match `demo`, and starts the generator at one delivery every 2.5 seconds. Stop with `docker compose down`.

### Option B: Local development

Start PostgreSQL, then run backend and frontend in separate PowerShell windows. Vite proxies `/api` and `/ws` to `http://localhost:8080`.

```powershell
docker compose up -d postgres

Push-Location backend
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://localhost:5432/krikbuzz_live"
$env:SPRING_DATASOURCE_USERNAME = "krikbuzz"
$env:SPRING_DATASOURCE_PASSWORD = "your-local-dev-password"
$env:JWT_SECRET = "replace-with-32-plus-char-random-secret"
$env:ADMIN_EMAIL = "admin@krikbuzz.local"
$env:ADMIN_PASSWORD = "your-local-admin-password"
.\mvnw.cmd spring-boot:run
Pop-Location

Push-Location frontend
npm run dev
Pop-Location
```

Use the port, database password, JWT secret, and admin credentials from your local `.env` in the backend terminal. Set the provider variables there to exercise AI features when running outside Docker Compose.

## API & Rules

- Public: `GET /api/health`, `GET /api/matches`, `GET /api/matches/{id}/balls?since=<seq>`, `GET /api/matches/{id}/leaderboard`, `WS /ws?matchId=demo&since=<seq>`.
- Auth: `POST /api/auth/signup` with `{email, password, name}` creates a `fan`. `POST /api/auth/login` takes `{email, password}`. Both return `{token, user}`. Use the token as `Authorization: Bearer <token>` for protected endpoints.
- Admin only: `POST /api/matches/{id}/simulate` (triggers a delivery through the shared generator + commit-before-broadcast pipeline).
- Authenticated: `POST /api/matches/{id}/predictions` with `{innings, over, bucket}` (`over` is 0-based; `bucket` is `0-5`, `6-10`, or `11+`), `GET /api/matches/{id}/predictions/me`.
- Fan chat: `POST /api/matches/{id}/chat` (`{text}`, auth required, max `5` posts / `10s` per user → `429`, moderated before store/broadcast → `422` blocked, `503` retryable if moderation is unavailable) and `GET /api/matches/{id}/chat?sinceId=<id>&limit=<n>` (public recent history).
- Ask the match: `POST /api/matches/{id}/ask` (`{question}` → `{"answer":"..."}`). Uses the LLM only to classify into a fixed intent enum (`TOP_SCORER`, `CURRENT_SCORE`, `WICKETS`, `OVERS`, `RUN_RATE`, `UNSUPPORTED`); all numbers are queried via parameterized SQL and formatted in Java with explicit innings scope.
- AI commentary: a bounded background worker generates lines from stored ball facts and sends them as separate `commentary_updated` events keyed by `seq`. The worker uses the shared LLM in the default profile. The Groq Free preview can use a separate Gemini configuration for commentary.
- Innings highlights: `GET /api/matches/{id}/innings-summary` returns the latest completed innings summary, or `{"summary":null}` before the first one. Each summary contains three stored scorecard facts. A separate worker asks Gemini to pick the three most useful facts within the existing Gemini request caps, then sends an `innings_summary` update. The factual summary remains available when Gemini is unavailable.
- Locking: enforced under the same `matches` row lock as delivery generation. Any delivery in an over (including a wide or no-ball) immediately locks predictions for that over. One prediction per user/match/innings/over is enforced by a DB unique constraint.
- Scoring: completed 6-legal-ball overs are scored once using total runs **including extras** (`10` exact, `3` adjacent, `0` otherwise). If an innings ends partway through an over (10th wicket with fewer than 6 legal balls), pending predictions for that partial over and any unbowled future overs in the innings are marked `void` (`0` pts).

## Testing & Build

```powershell
Push-Location backend
.\mvnw.cmd test
Pop-Location

Push-Location frontend
npm run build
Pop-Location

node scripts/fanout-check.mjs --url http://localhost:8080 --match demo --clients 50 --balls 3
node scripts/fanout-check.mjs --url https://krikbuzz-live-3pci.onrender.com --match demo --clients 50 --balls 4
```

## Deployment

The submitted service builds the repository's [Dockerfile](Dockerfile) on Render and serves the React build, REST API, and WebSocket from one origin. Flyway manages schema migrations in Neon PostgreSQL. Set the database, JWT, admin, and AI credentials in the service environment. PostgreSQL keeps match history, predictions, accounts, and chat across deploys.

### Alternative deployment on Fly.io

The repo includes [fly.toml](fly.toml) with idle auto-stop disabled so React, `/api/**`, and `/ws` can share one always-on HTTPS service. Deploy with one Machine because the simulator and WebSocket hub run in the same process.

```powershell
# 1. Authenticate Fly.io
flyctl auth login

# 2. Launch without deploying yet (choose a unique app name; skip Fly Postgres if using Neon)
flyctl launch --no-deploy --copy-config

# 3. Set secrets via Fly (replace placeholders locally; never commit real values)
flyctl secrets set `
  SPRING_DATASOURCE_URL="jdbc:postgresql://<neon-host>/<db>?sslmode=require" `
  SPRING_DATASOURCE_USERNAME="<neon-user>" `
  SPRING_DATASOURCE_PASSWORD="<neon-password>" `
  JWT_SECRET="<32+-char-random-secret>" `
  ADMIN_EMAIL="admin@krikbuzz.local" `
  ADMIN_PASSWORD="<strong-admin-password>" `
  ADMIN_DISPLAY_NAME="Demo Admin" `
  LLM_API_URL="<provider-chat-completions-url>" `
  LLM_MODEL="<provider-model-id>" `
  LLM_API_KEY="<llm-api-key>" `
  WS_ALLOWED_ORIGINS="https://<your-app>.fly.dev"

# 4. Deploy and verify
flyctl deploy --ha=false --remote-only
flyctl machine list
Invoke-RestMethod https://<your-app>.fly.dev/api/health
node scripts/fanout-check.mjs --url https://<your-app>.fly.dev --match demo --clients 50 --balls 3
```

Check that `flyctl machine list` shows one app Machine. Confirm that your hosting plan can run continuously through the evaluation window. At a 2.5-second cadence, per-ball commentary can make 34,560 model requests per day. Check your provider's quota and budget for that volume before enabling it on the public app.

## Groq Free preview

Set the following variables under the web service's **Environment** settings. Supply the API key as a secret through the hosting dashboard.

```dotenv
LLM_REQUEST_PROFILE=groq-free
LLM_API_URL=https://api.groq.com/openai/v1/chat/completions
LLM_MODEL=openai/gpt-oss-20b
LLM_API_KEY=
```

The free profile uses Groq's low-reasoning chat request format. It allows a combined 10 model requests per rolling minute and 100 per rolling day in the single app process, subject to any lower provider limit. It reserves all calls for fan chat moderation and Ask the Match. The scoreboard and factual delivery text are available by default. If Groq is unavailable or the budget is exhausted, chat stays unpublished and the UI reports a retryable error.

Validate with one benign chat message, one clearly abusive test message, a supported match question, and an unsupported question. Check that the WebSocket still delivers balls during those requests.

### Optional Gemini commentary

Keep the current `LLM_*` settings. On Render, set the following environment variables on the web service. Use a Gemini project eligible for the free tier and check the selected model's [active rate limits](https://aistudio.google.com/docs/rate-limits). Supply the key privately in the dashboard.

| Variable | Value |
| --- | --- |
| `GEMINI_COMMENTARY_API_KEY` | Gemini API key |
| `GEMINI_COMMENTARY_MODEL` | Gemini model ID available in the project |
| `GEMINI_COMMENTARY_RPM` | Positive request cap per rolling minute |
| `GEMINI_COMMENTARY_RPD` | Positive request cap per rolling day |
| `GEMINI_COMMENTARY_BATCH_SIZE` | Deliveries per request, from 1 to 48 (default 6) |

Commentary uses Gemini only when a key, model and both positive caps are present. Set either cap to `0` to turn it off. The limits count request attempts per app process and reset on restart. Choose caps within the project's actual limits and leave room for any other clients using that project.

Scores publish immediately with factual delivery text. Gemini processes small groups of stored ball facts and sends each accepted line as a separate update. At one delivery every 2.5 seconds, six-ball batches can use 5,760 requests per day. The first ball in a full batch waits about 12.5 seconds plus model response time. Larger batches use fewer requests and wait longer. If a queue, quota or provider failure prevents enrichment, the factual line stays in place and the worker spends no Groq requests on it.

After deployment, watch several new deliveries receive commentary and test chat and Ask the Match again. The Render Free service can sleep when idle.

## Bonus walkthroughs

### Bonus demo: offline scorecard

Open the deployed HTTPS app and wait for the first score and ball feed. From a browser that supports installing web apps, use its Install app menu if you want to open it as a standalone app. Turn off the network and reload the same URL. The offline scorecard shows the most recently saved score, update time, and up to 12 deliveries. Turn the network back on and select **Reconnect to live match**. The offline card only stores public score data on the device.

### Bonus demo: voice questions

In a browser with Web Speech recognition, choose **Speak question** in Ask the Match, allow microphone access, and say “What is the current score?” Review the transcript and choose **Ask**. Krikbuzz sends only the submitted text to its existing grounded Q&A endpoint. Some browsers use an online speech recognition service. The typed question form is available on all supported browsers.

### Bonus demo: wicket alerts

Generate one VAPID key pair for the deployment in PowerShell:

```powershell
npx --yes web-push@3.6.7 generate-vapid-keys
```

Add the public and private outputs as `VAPID_PUBLIC_KEY` and `VAPID_PRIVATE_KEY` in Render's Environment settings. Set `VAPID_SUBJECT` to a contact URI such as `mailto:you@example.com` using your own contact address. Keep the private key in the host's environment and reuse the pair for redeployments. Set these same values in your local `.env` for Docker Compose testing.

After deployment, close any old Krikbuzz tabs so the updated service worker can activate. Open the HTTPS app in a regular Chrome or Edge window, sign in, choose **Turn on wicket alerts**, and allow notifications. Close that tab and wait for the next wicket while the simulator is running. Clicking the system notification opens the match. Reopen the site and choose **Turn off wicket alerts** when done.

Wicket alerts are opt-in per browser and match. The server persists subscriptions in PostgreSQL and sends alerts on a bounded background worker after committing a wicket. A provider response of 404 or 410 removes the expired subscription. Hosting uptime determines whether the simulator can generate wickets while fans are away.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the data model, replay flow, and scaling trade-offs.

## AI usage log

| Tool | Use |
| --- | --- |
| Antigravity | Generated the main implementation from milestone prompts covering the starter app, live match, auth and predictions, chat, and LLM features. |
| OpenAI Codex | Structured the milestone prompts, reviewed code against the event contract, corrected signup and leaderboard compatibility and replay behavior, ran local checks, and drafted submission documentation. |
| Configured LLM provider | At runtime, classifies chat for moderation, generates commentary from stored delivery facts, and selects a supported Ask the Match query. Java reads and formats the answer from stored match data. |
