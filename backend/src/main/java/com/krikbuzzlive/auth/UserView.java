package com.krikbuzzlive.auth;

public record UserView(
        long id,
        String email,
        String displayName,
        String role
) {
}
