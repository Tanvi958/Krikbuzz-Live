package com.krikbuzzlive.ai;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class InningsSummaryRepository {
    record Summary(String matchId, int innings, String battingTeam, int finalSeq, String source,
                   List<String> highlights) {}

    private final JdbcTemplate jdbc;

    InningsSummaryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Summary> latest(String matchId) {
        return jdbc.query("""
                SELECT match_id, innings, batting_team, final_seq, source, highlight_one,
                       highlight_two, highlight_three
                FROM innings_summaries WHERE match_id = ? ORDER BY innings DESC LIMIT 1
                """, (rs, rowNum) -> new Summary(rs.getString("match_id"), rs.getInt("innings"),
                rs.getString("batting_team"), rs.getInt("final_seq"), rs.getString("source"),
                List.of(rs.getString("highlight_one"), rs.getString("highlight_two"), rs.getString("highlight_three"))),
                matchId).stream().findFirst();
    }

    Optional<Integer> latestCompletedInnings(String matchId) {
        return jdbc.query("""
                SELECT d.innings FROM deliveries d JOIN matches m ON m.id = d.match_id
                WHERE d.match_id = ? AND (d.total_wickets >= 10 OR d.total_legal_balls >= m.overs_limit * 6)
                ORDER BY d.seq DESC LIMIT 1
                """, (rs, rowNum) -> rs.getInt("innings"), matchId).stream().findFirst();
    }

    boolean insert(Summary summary) {
        return jdbc.update("""
                INSERT INTO innings_summaries (match_id, innings, batting_team, final_seq, source,
                    highlight_one, highlight_two, highlight_three)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (match_id, innings) DO NOTHING
                """, summary.matchId(), summary.innings(), summary.battingTeam(), summary.finalSeq(),
                summary.source(), summary.highlights().get(0), summary.highlights().get(1),
                summary.highlights().get(2)) == 1;
    }

    void updateHighlights(Summary summary) {
        jdbc.update("""
                UPDATE innings_summaries
                SET source = ?, highlight_one = ?, highlight_two = ?, highlight_three = ?
                WHERE match_id = ? AND innings = ?
                """, summary.source(), summary.highlights().get(0), summary.highlights().get(1),
                summary.highlights().get(2), summary.matchId(), summary.innings());
    }
}
