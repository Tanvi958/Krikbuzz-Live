CREATE TABLE IF NOT EXISTS matches (
    id VARCHAR(64) PRIMARY KEY,
    title VARCHAR(160) NOT NULL,
    team_batting VARCHAR(64) NOT NULL,
    team_bowling VARCHAR(64) NOT NULL,
    venue VARCHAR(128) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'live',
    overs_limit INT NOT NULL DEFAULT 20,
    current_innings INT NOT NULL DEFAULT 1,
    last_seq INT NOT NULL DEFAULT 0,
    innings_runs INT NOT NULL DEFAULT 0,
    innings_wickets INT NOT NULL DEFAULT 0,
    innings_legal_balls INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS deliveries (
    id BIGSERIAL PRIMARY KEY,
    match_id VARCHAR(64) NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    seq INT NOT NULL,
    innings INT NOT NULL,
    over_number INT NOT NULL,
    ball_in_over INT NOT NULL,
    batting_team VARCHAR(64) NOT NULL,
    bowling_team VARCHAR(64) NOT NULL,
    runs INT NOT NULL,
    bat_runs INT NOT NULL,
    extra_runs INT NOT NULL,
    extra_type VARCHAR(16),
    is_legal_ball BOOLEAN NOT NULL,
    is_wicket BOOLEAN NOT NULL,
    wicket_type VARCHAR(32),
    batsman VARCHAR(64) NOT NULL,
    bowler VARCHAR(64) NOT NULL,
    commentary TEXT NOT NULL,
    total_runs INT NOT NULL,
    total_wickets INT NOT NULL,
    total_legal_balls INT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_deliveries_match_seq UNIQUE (match_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_deliveries_match_seq ON deliveries (match_id, seq);

INSERT INTO matches (id, title, team_batting, team_bowling, venue, status, overs_limit)
VALUES ('demo', 'India vs Australia — Live Demo', 'India', 'Australia', 'MCG, Melbourne', 'live', 20)
ON CONFLICT (id) DO NOTHING;
