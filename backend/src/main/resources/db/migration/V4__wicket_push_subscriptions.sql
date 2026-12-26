CREATE TABLE wicket_push_subscriptions (
    id BIGSERIAL PRIMARY KEY,
    match_id VARCHAR(64) NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    endpoint VARCHAR(2048) NOT NULL,
    p256dh VARCHAR(128) NOT NULL,
    auth VARCHAR(64) NOT NULL,
    UNIQUE (match_id, endpoint)
);

CREATE INDEX idx_wicket_push_match_id ON wicket_push_subscriptions (match_id, id);
