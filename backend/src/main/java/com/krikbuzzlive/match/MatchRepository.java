package com.krikbuzzlive.match;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MatchRepository {

    private static final String DELIVERY_COLUMNS = """
            SELECT match_id, seq, innings, over_number, ball_in_over,
                   batting_team, bowling_team, runs, bat_runs, extra_runs,
                   extra_type, is_legal_ball, is_wicket, wicket_type,
                   batsman, bowler, commentary, total_runs, total_wickets,
                   total_legal_balls, created_at, ai_commentary, ai_commentary_status
            FROM deliveries
            """;

    private final JdbcTemplate jdbcTemplate;

    public MatchRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<MatchSummary> findAllMatches() {
        String sql = """
                SELECT m.id, m.title, m.team_batting, m.team_bowling, m.venue, m.status, m.overs_limit,
                       m.current_innings, m.last_seq, m.innings_runs, m.innings_wickets,
                       m.innings_legal_balls, m.updated_at,
                       EXISTS(
                           SELECT 1 FROM deliveries d
                           WHERE d.match_id = m.id
                             AND d.innings = m.current_innings
                             AND d.over_number = (m.innings_legal_balls / 6)
                       ) AS current_over_started
                FROM matches m
                ORDER BY m.id ASC
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> mapMatchSummary(rs));
    }

    public Optional<MatchSummary> findMatchById(String matchId) {
        String sql = """
                SELECT m.id, m.title, m.team_batting, m.team_bowling, m.venue, m.status, m.overs_limit,
                       m.current_innings, m.last_seq, m.innings_runs, m.innings_wickets,
                       m.innings_legal_balls, m.updated_at,
                       EXISTS(
                           SELECT 1 FROM deliveries d
                           WHERE d.match_id = m.id
                             AND d.innings = m.current_innings
                             AND d.over_number = (m.innings_legal_balls / 6)
                       ) AS current_over_started
                FROM matches m
                WHERE m.id = ?
                """;
        List<MatchSummary> results = jdbcTemplate.query(sql, (rs, rowNum) -> mapMatchSummary(rs), matchId);
        return results.stream().findFirst();
    }

    public boolean existsById(String matchId) {
        Boolean exists = jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM matches WHERE id = ?)",
                Boolean.class,
                matchId
        );
        return Boolean.TRUE.equals(exists);
    }

    public Optional<ScoringEngine.MatchState> findMatchForUpdate(String matchId) {
        String sql = """
                SELECT id, team_batting, team_bowling, overs_limit, current_innings,
                       last_seq, innings_runs, innings_wickets, innings_legal_balls
                FROM matches
                WHERE id = ?
                FOR UPDATE
                """;
        List<ScoringEngine.MatchState> results = jdbcTemplate.query(sql, (rs, rowNum) ->
                new ScoringEngine.MatchState(
                        rs.getString("id"),
                        rs.getString("team_batting"),
                        rs.getString("team_bowling"),
                        rs.getInt("overs_limit"),
                        rs.getInt("current_innings"),
                        rs.getInt("last_seq"),
                        rs.getInt("innings_runs"),
                        rs.getInt("innings_wickets"),
                        rs.getInt("innings_legal_balls")
                ), matchId);
        return results.stream().findFirst();
    }

    public record TopScorerStat(String batsman, int batRuns, int legalBallsFaced) {
    }

    public List<BallEvent> findBallsSince(String matchId, int sinceSeq) {
        String sql = DELIVERY_COLUMNS + """
                WHERE match_id = ? AND seq > ?
                ORDER BY seq ASC
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> mapBallEvent(rs), matchId, sinceSeq);
    }

    public List<BallEvent> findInningsBalls(String matchId, int innings) {
        return jdbcTemplate.query(DELIVERY_COLUMNS + "WHERE match_id = ? AND innings = ? ORDER BY seq",
                (rs, rowNum) -> mapBallEvent(rs), matchId, innings);
    }

    public void updateAiCommentary(String matchId, int seq, String aiCommentary, String status) {
        jdbcTemplate.update(
                """
                UPDATE deliveries
                SET ai_commentary = ?, ai_commentary_status = ?
                WHERE match_id = ? AND seq = ?
                """,
                aiCommentary,
                status,
                matchId,
                seq
        );
    }

    public Optional<TopScorerStat> findTopScorer(String matchId, int innings) {
        String sql = """
                SELECT batsman,
                       COALESCE(SUM(bat_runs), 0) AS bat_runs,
                       COUNT(*) FILTER (WHERE is_legal_ball = true) AS legal_balls_faced
                FROM deliveries
                WHERE match_id = ? AND innings = ?
                GROUP BY batsman
                HAVING COALESCE(SUM(bat_runs), 0) > 0
                ORDER BY bat_runs DESC, legal_balls_faced ASC, batsman ASC
                LIMIT 1
                """;
        List<TopScorerStat> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new TopScorerStat(
                        rs.getString("batsman"),
                        rs.getInt("bat_runs"),
                        rs.getInt("legal_balls_faced")
                ),
                matchId,
                innings
        );
        return rows.stream().findFirst();
    }

    public void insertDelivery(BallEvent ball) {
        String sql = """
                INSERT INTO deliveries (
                    match_id, seq, innings, over_number, ball_in_over,
                    batting_team, bowling_team, runs, bat_runs, extra_runs,
                    extra_type, is_legal_ball, is_wicket, wicket_type,
                    batsman, bowler, commentary, total_runs, total_wickets,
                    total_legal_balls, created_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        jdbcTemplate.update(
                sql,
                ball.matchId(),
                ball.seq(),
                ball.innings(),
                ball.overNumber(),
                ball.ballInOver(),
                ball.battingTeam(),
                ball.bowlingTeam(),
                ball.runs(),
                ball.batRuns(),
                ball.extraRuns(),
                ball.extraType(),
                ball.legalBall(),
                ball.wicket(),
                ball.wicketType(),
                ball.batsman(),
                ball.bowler(),
                ball.commentary(),
                ball.totalRuns(),
                ball.totalWickets(),
                ball.totalLegalBalls(),
                Timestamp.from(ball.createdAt())
        );
    }

    public void updateMatchState(ScoringEngine.MatchState nextState, Instant updatedAt) {
        String sql = """
                UPDATE matches
                SET team_batting = ?,
                    team_bowling = ?,
                    current_innings = ?,
                    last_seq = ?,
                    innings_runs = ?,
                    innings_wickets = ?,
                    innings_legal_balls = ?,
                    updated_at = ?
                WHERE id = ?
                """;
        jdbcTemplate.update(
                sql,
                nextState.teamBatting(),
                nextState.teamBowling(),
                nextState.currentInnings(),
                nextState.lastSeq(),
                nextState.inningsRuns(),
                nextState.inningsWickets(),
                nextState.inningsLegalBalls(),
                Timestamp.from(updatedAt),
                nextState.id()
        );
    }

    private MatchSummary mapMatchSummary(ResultSet rs) throws SQLException {
        int runs = rs.getInt("innings_runs");
        int wickets = rs.getInt("innings_wickets");
        int legalBalls = rs.getInt("innings_legal_balls");
        int oversLimit = rs.getInt("overs_limit");
        int currentInnings = rs.getInt("current_innings");
        boolean currentOverStarted = rs.getBoolean("current_over_started");

        int openInnings = currentInnings;
        int openOver;
        if (wickets >= 10 || legalBalls >= oversLimit * 6) {
            openInnings = currentInnings + 1;
            openOver = 0;
        } else {
            int currentOver = legalBalls / 6;
            int candidate = currentOverStarted ? currentOver + 1 : currentOver;
            if (candidate >= oversLimit) {
                openInnings = currentInnings + 1;
                openOver = 0;
            } else {
                openOver = candidate;
            }
        }

        Timestamp updatedTs = rs.getTimestamp("updated_at");
        return new MatchSummary(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("team_batting"),
                rs.getString("team_bowling"),
                rs.getString("venue"),
                rs.getString("status"),
                oversLimit,
                currentInnings,
                rs.getInt("last_seq"),
                runs,
                wickets,
                legalBalls,
                ScoringEngine.formatOvers(legalBalls),
                ScoringEngine.calculateRunRate(runs, legalBalls),
                openInnings,
                openOver,
                updatedTs != null ? updatedTs.toInstant() : Instant.now()
        );
    }

    private BallEvent mapBallEvent(ResultSet rs) throws SQLException {
        int totalRuns = rs.getInt("total_runs");
        int totalLegalBalls = rs.getInt("total_legal_balls");
        boolean legalBall = rs.getBoolean("is_legal_ball");
        int overNumber = rs.getInt("over_number");
        int ballInOver = rs.getInt("ball_in_over");
        String overLabel = legalBall
                ? ScoringEngine.formatOvers(totalLegalBalls)
                : ScoringEngine.formatOvers(overNumber * 6 + ballInOver);
        Timestamp createdTs = rs.getTimestamp("created_at");
        return new BallEvent(
                BallEvent.TYPE_BALL,
                rs.getString("match_id"),
                rs.getInt("seq"),
                rs.getInt("innings"),
                overNumber,
                ballInOver,
                overLabel,
                rs.getString("batting_team"),
                rs.getString("bowling_team"),
                rs.getInt("runs"),
                rs.getInt("bat_runs"),
                rs.getInt("extra_runs"),
                rs.getString("extra_type"),
                legalBall,
                rs.getBoolean("is_wicket"),
                rs.getString("wicket_type"),
                rs.getString("batsman"),
                rs.getString("bowler"),
                rs.getString("commentary"),
                totalRuns,
                rs.getInt("total_wickets"),
                totalLegalBalls,
                ScoringEngine.formatOvers(totalLegalBalls),
                ScoringEngine.calculateRunRate(totalRuns, totalLegalBalls),
                createdTs != null ? createdTs.toInstant() : Instant.now(),
                rs.getString("ai_commentary"),
                rs.getString("ai_commentary_status")
        );
    }
}
