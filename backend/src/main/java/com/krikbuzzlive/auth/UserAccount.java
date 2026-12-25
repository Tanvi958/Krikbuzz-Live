package com.krikbuzzlive.auth;

public record UserAccount(
        long id,
        String email,
        String displayName,
        String passwordHash,
        String role
) {
    public UserView toView() {
        return new UserView(id, email, displayName, role);
    }
}
