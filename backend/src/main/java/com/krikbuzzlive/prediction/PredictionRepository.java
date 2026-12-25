package com.krikbuzzlive.prediction;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PredictionRepository {

    private final JdbcTemplate jdbcTemplate;

    public PredictionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean hasDeliveryInOver(String matchId, int innings, int overNumber) {
        Boolean exists = jdbcTemplate.queryForObject(
                """
                SELECT EXISTS(
                    SELECT 1 FROM deliveries
                    WHERE match_id = ? AND innings = ? AND over_number = ?
                )
                """,
                Boolean.class,
                matchId,
                innings,
                overNumber
        );
        return Boolean.TRUE.equals(exists);
    }

    public int sumRunsInOver(String matchId, int innings, int overNumber) {
        Integer total = jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(runs), 0)
                FROM deliveries
                WHERE match_id = ? AND innings = ? AND over_number = ?
                """,
                Integer.class,
                matchId,
                innings,
                overNumber
        );
        return total == null ? 0 : total;
    }

    public PredictionRecord insert(long userId, String matchId, int innings, int overNumber, String bucket) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO predictions (user_id, match_id, innings, over_number, bucket, status)
                VALUES (?, ?, ?, ?, ?, 'pending')
                RETURNING id, user_id, match_id, innings, over_number, bucket, status,
                          actual_runs, actual_bucket, points_awarded, created_at, scored_at
                """,
                (rs, rowNum) -> mapPrediction(rs),
                userId,
                matchId,
                innings,
                overNumber,
                bucket
        );
    }

    public List<PredictionRecord> findPendingForOver(String matchId, int innings, int overNumber) {
        return jdbcTemplate.query(
                """
                SELECT id, user_id, match_id, innings, over_number, bucket, status,
                       actual_runs, actual_bucket, points_awarded, created_at, scored_at
                FROM predictions
                WHERE match_id = ? AND innings = ? AND over_number = ? AND status = 'pending'
                ORDER BY id ASC
                """,
                (rs, rowNum) -> mapPrediction(rs),
                matchId,
                innings,
                overNumber
        );
    }

    public List<PredictionRecord> findPendingAfterOver(String matchId, int innings, int overNumber) {
        return jdbcTemplate.query(
                """
                SELECT id, user_id, match_id, innings, over_number, bucket, status,
                       actual_runs, actual_bucket, points_awarded, created_at, scored_at
                FROM predictions
                WHERE match_id = ? AND innings = ? AND over_number > ? AND status = 'pending'
                ORDER BY id ASC
                """,
                (rs, rowNum) -> mapPrediction(rs),
                matchId,
                innings,
                overNumber
        );
    }

    public int markScored(long predictionId, int actualRuns, String actualBucket, int points, Instant scoredAt) {
        return jdbcTemplate.update(
                """
                UPDATE predictions
                SET status = 'scored',
                    actual_runs = ?,
                    actual_bucket = ?,
                    points_awarded = ?,
                    scored_at = ?
                WHERE id = ? AND status = 'pending'
                """,
                actualRuns,
                actualBucket,
                points,
                Timestamp.from(scoredAt),
                predictionId
        );
    }

    public int markVoid(long predictionId, Integer actualRuns, Instant scoredAt) {
        return jdbcTemplate.update(
                """
                UPDATE predictions
                SET status = 'void',
                    actual_runs = ?,
                    actual_bucket = NULL,
                    points_awarded = 0,
                    scored_at = ?
                WHERE id = ? AND status = 'pending'
                """,
                actualRuns,
                Timestamp.from(scoredAt),
                predictionId
        );
    }

    public List<PredictionRecord> findByUserAndMatch(long userId, String matchId) {
        return jdbcTemplate.query(
                """
                SELECT id, user_id, match_id, innings, over_number, bucket, status,
                       actual_runs, actual_bucket, points_awarded, created_at, scored_at
                FROM predictions
                WHERE user_id = ? AND match_id = ?
                ORDER BY innings DESC, over_number DESC
                LIMIT 50
                """,
                (rs, rowNum) -> mapPrediction(rs),
                userId,
                matchId
        );
    }

    public List<LeaderboardEntry> findLeaderboard(String matchId) {
        String sql;
        Object[] params;
        if (matchId != null && !matchId.isBlank()) {
            sql = """
                    SELECT u.id AS user_id,
                           u.display_name,
                           COALESCE(SUM(CASE WHEN p.status = 'scored' THEN p.points_awarded ELSE 0 END), 0) AS points,
                           COUNT(*) FILTER (WHERE p.status = 'scored') AS predictions_scored,
                           COUNT(*) FILTER (WHERE p.status = 'scored' AND p.points_awarded = 10) AS exact_hits,
                           COUNT(*) FILTER (WHERE p.status = 'scored' AND p.points_awarded = 3) AS adjacent_hits
                    FROM users u
                    INNER JOIN predictions p ON p.user_id = u.id AND p.match_id = ?
                    WHERE p.status = 'scored'
                    GROUP BY u.id, u.display_name
                    ORDER BY points DESC, exact_hits DESC, adjacent_hits DESC, u.display_name ASC
                    """;
            params = new Object[]{matchId};
        } else {
            sql = """
                    SELECT u.id AS user_id,
                           u.display_name,
                           COALESCE(SUM(CASE WHEN p.status = 'scored' THEN p.points_awarded ELSE 0 END), 0) AS points,
                           COUNT(*) FILTER (WHERE p.status = 'scored') AS predictions_scored,
                           COUNT(*) FILTER (WHERE p.status = 'scored' AND p.points_awarded = 10) AS exact_hits,
                           COUNT(*) FILTER (WHERE p.status = 'scored' AND p.points_awarded = 3) AS adjacent_hits
                    FROM users u
                    INNER JOIN predictions p ON p.user_id = u.id
                    WHERE p.status = 'scored'
                    GROUP BY u.id, u.display_name
                    ORDER BY points DESC, exact_hits DESC, adjacent_hits DESC, u.display_name ASC
                    """;
            params = new Object[]{};
        }

        List<LeaderboardEntry> entries = new ArrayList<>();
        List<LeaderboardEntry> raw = jdbcTemplate.query(sql, (rs, rowNum) -> new LeaderboardEntry(
                0,
                rs.getLong("user_id"),
                rs.getString("display_name"),
                rs.getInt("points"),
                rs.getInt("predictions_scored"),
                rs.getInt("exact_hits"),
                rs.getInt("adjacent_hits")
        ), params);

        int rank = 1;
        for (LeaderboardEntry entry : raw) {
            entries.add(new LeaderboardEntry(
                    rank++,
                    entry.userId(),
                    entry.displayName(),
                    entry.points(),
                    entry.predictionsScored(),
                    entry.exactHits(),
                    entry.adjacentHits()
            ));
        }
        return entries;
    }

    private PredictionRecord mapPrediction(ResultSet rs) throws SQLException {
        Integer actualRuns = rs.getObject("actual_runs", Integer.class);
        Timestamp createdTs = rs.getTimestamp("created_at");
        Timestamp scoredTs = rs.getTimestamp("scored_at");
        return new PredictionRecord(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("match_id"),
                rs.getInt("innings"),
                rs.getInt("over_number"),
                rs.getString("bucket"),
                rs.getString("status"),
                actualRuns,
                rs.getString("actual_bucket"),
                rs.getInt("points_awarded"),
                createdTs != null ? createdTs.toInstant() : Instant.now(),
                scoredTs != null ? scoredTs.toInstant() : null
        );
    }
}
