CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    email VARCHAR(255) NOT NULL UNIQUE,
    display_name VARCHAR(100) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    role VARCHAR(16) NOT NULL CHECK (role IN ('fan', 'admin')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS predictions (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    match_id VARCHAR(64) NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    innings INT NOT NULL CHECK (innings >= 1),
    over_number INT NOT NULL CHECK (over_number >= 0),
    bucket VARCHAR(8) NOT NULL CHECK (bucket IN ('0-5', '6-10', '11+')),
    status VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending', 'scored', 'void')),
    actual_runs INT,
    actual_bucket VARCHAR(8),
    points_awarded INT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    scored_at TIMESTAMPTZ,
    CONSTRAINT uq_predictions_user_match_innings_over UNIQUE (user_id, match_id, innings, over_number)
);

CREATE INDEX IF NOT EXISTS idx_predictions_match_innings_over_status
    ON predictions (match_id, innings, over_number, status);

CREATE INDEX IF NOT EXISTS idx_predictions_user_match
    ON predictions (user_id, match_id, innings DESC, over_number DESC);
