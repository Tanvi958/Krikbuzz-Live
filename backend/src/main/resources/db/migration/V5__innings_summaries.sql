CREATE TABLE innings_summaries (
    match_id VARCHAR(64) NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
    innings INT NOT NULL CHECK (innings > 0),
    batting_team VARCHAR(64) NOT NULL,
    final_seq INT NOT NULL,
    source VARCHAR(8) NOT NULL CHECK (source IN ('facts', 'gemini')),
    highlight_one TEXT NOT NULL,
    highlight_two TEXT NOT NULL,
    highlight_three TEXT NOT NULL,
    PRIMARY KEY (match_id, innings)
);

CREATE INDEX idx_deliveries_match_innings_seq ON deliveries (match_id, innings, seq);
