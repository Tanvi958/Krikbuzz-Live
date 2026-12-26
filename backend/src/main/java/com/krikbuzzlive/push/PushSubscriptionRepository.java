package com.krikbuzzlive.push;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class PushSubscriptionRepository {
    record Subscription(long id, String endpoint, String p256dh, String auth) {}

    private final JdbcTemplate jdbc;

    PushSubscriptionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void save(String matchId, long userId, String endpoint, String p256dh, String auth) {
        jdbc.update("""
                INSERT INTO wicket_push_subscriptions (match_id, user_id, endpoint, p256dh, auth)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (match_id, endpoint) DO UPDATE
                SET user_id = EXCLUDED.user_id, p256dh = EXCLUDED.p256dh, auth = EXCLUDED.auth
                """, matchId, userId, endpoint, p256dh, auth);
    }

    boolean exists(String matchId, long userId, String endpoint) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM wicket_push_subscriptions
                    WHERE match_id = ? AND user_id = ? AND endpoint = ?
                )
                """, Boolean.class, matchId, userId, endpoint));
    }

    void remove(String matchId, long userId, String endpoint) {
        jdbc.update("""
                DELETE FROM wicket_push_subscriptions WHERE match_id = ? AND user_id = ? AND endpoint = ?
                """, matchId, userId, endpoint);
    }

    void removeExpired(Subscription subscription) {
        jdbc.update("""
                DELETE FROM wicket_push_subscriptions WHERE id = ? AND p256dh = ? AND auth = ?
                """, subscription.id(), subscription.p256dh(), subscription.auth());
    }

    List<Subscription> nextBatch(String matchId, long afterId, int size) {
        return jdbc.query("""
                SELECT id, endpoint, p256dh, auth FROM wicket_push_subscriptions
                WHERE match_id = ? AND id > ? ORDER BY id LIMIT ?
                """, (rs, rowNum) -> new Subscription(rs.getLong("id"), rs.getString("endpoint"),
                rs.getString("p256dh"), rs.getString("auth")), matchId, afterId, size);
    }
}
