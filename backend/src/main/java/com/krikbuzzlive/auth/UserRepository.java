package com.krikbuzzlive.auth;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private static final RowMapper<UserAccount> ROW_MAPPER = (rs, rowNum) -> new UserAccount(
            rs.getLong("id"),
            rs.getString("email"),
            rs.getString("display_name"),
            rs.getString("password_hash"),
            rs.getString("role")
    );

    private final JdbcTemplate jdbcTemplate;

    public UserRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public Optional<UserAccount> findByEmail(String email) {
        List<UserAccount> rows = jdbcTemplate.query(
                "SELECT id, email, display_name, password_hash, role FROM users WHERE LOWER(email) = LOWER(?)",
                ROW_MAPPER,
                email
        );
        return rows.stream().findFirst();
    }

    public Optional<UserAccount> findById(long id) {
        List<UserAccount> rows = jdbcTemplate.query(
                "SELECT id, email, display_name, password_hash, role FROM users WHERE id = ?",
                ROW_MAPPER,
                id
        );
        return rows.stream().findFirst();
    }

    public UserAccount createFan(String email, String displayName, String passwordHash) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO users (email, display_name, password_hash, role)
                VALUES (?, ?, ?, 'fan')
                RETURNING id, email, display_name, password_hash, role
                """,
                ROW_MAPPER,
                email,
                displayName,
                passwordHash
        );
    }

    public UserAccount upsertAdmin(String email, String displayName, String passwordHash) {
        return jdbcTemplate.queryForObject(
                """
                INSERT INTO users (email, display_name, password_hash, role)
                VALUES (?, ?, ?, 'admin')
                ON CONFLICT (email) DO UPDATE
                SET display_name = EXCLUDED.display_name,
                    password_hash = EXCLUDED.password_hash,
                    role = 'admin',
                    updated_at = NOW()
                RETURNING id, email, display_name, password_hash, role
                """,
                ROW_MAPPER,
                email,
                displayName,
                passwordHash
        );
    }
}
