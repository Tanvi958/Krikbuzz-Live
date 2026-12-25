CREATE TABLE IF NOT EXISTS chat_messages (
    id BIGSERIAL PRIMARY KEY,
    match_id VARCHAR(64) NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    display_name VARCHAR(100) NOT NULL,
    text VARCHAR(500) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_chat_messages_match_id_desc
    ON chat_messages (match_id, id DESC);

ALTER TABLE deliveries
    ADD COLUMN IF NOT EXISTS ai_commentary TEXT,
    ADD COLUMN IF NOT EXISTS ai_commentary_status VARCHAR(24) NOT NULL DEFAULT 'pending';
