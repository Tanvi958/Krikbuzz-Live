package com.krikbuzzlive.chat;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ChatRepository {

    private final JdbcTemplate jdbcTemplate;

    public ChatRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public ChatMessage insert(String matchId, long userId, String displayName, String text) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO chat_messages (match_id, user_id, display_name, text)
                VALUES (?, ?, ?, ?)
                RETURNING id, match_id, user_id, display_name, text, created_at
                """,
                (rs, rowNum) -> mapRow(rs),
                matchId,
                userId,
                displayName,
                text
        );
    }

    public List<ChatMessage> findRecent(String matchId, int limit) {
        List<ChatMessage> desc = jdbcTemplate.query(
                """
                SELECT id, match_id, user_id, display_name, text, created_at
                FROM chat_messages
                WHERE match_id = ?
                ORDER BY id DESC
                LIMIT ?
                """,
                (rs, rowNum) -> mapRow(rs),
                matchId,
                limit
        );
        Collections.reverse(desc);
        return desc;
    }

    public List<ChatMessage> findSinceId(String matchId, long sinceId, int limit) {
        return jdbcTemplate.query(
                """
                SELECT id, match_id, user_id, display_name, text, created_at
                FROM chat_messages
                WHERE match_id = ? AND id > ?
                ORDER BY id ASC
                LIMIT ?
                """,
                (rs, rowNum) -> mapRow(rs),
                matchId,
                sinceId,
                limit
        );
    }

    private ChatMessage mapRow(ResultSet rs) throws SQLException {
        Timestamp ts = rs.getTimestamp("created_at");
        return new ChatMessage(
                ChatMessage.TYPE_CHAT,
                rs.getLong("id"),
                rs.getString("match_id"),
                rs.getLong("user_id"),
                rs.getString("display_name"),
                rs.getString("text"),
                ts != null ? ts.toInstant() : Instant.now()
        );
    }
}
