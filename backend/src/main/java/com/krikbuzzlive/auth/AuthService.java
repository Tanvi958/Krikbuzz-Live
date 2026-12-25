package com.krikbuzzlive.auth;

import java.util.Locale;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public record AuthResponse(String token, UserView user) {
    }

    public static final class EmailAlreadyExistsException extends RuntimeException {
        public EmailAlreadyExistsException(String message) {
            super(message);
        }
    }

    public static final class InvalidCredentialsException extends RuntimeException {
        public InvalidCredentialsException(String message) {
            super(message);
        }
    }

    public AuthResponse signup(String rawEmail, String rawPassword, String rawDisplayName) {
        String email = normalizeEmail(rawEmail);
        if (email.isEmpty() || !email.contains("@")) {
            throw new IllegalArgumentException("A valid email address is required");
        }
        if (rawPassword == null || rawPassword.length() < 6) {
            throw new IllegalArgumentException("Password must be at least 6 characters");
        }
        String displayName = (rawDisplayName == null || rawDisplayName.isBlank())
                ? deriveDisplayName(email)
                : rawDisplayName.trim();
        if (displayName.length() > 100) {
            displayName = displayName.substring(0, 100);
        }

        // Always create a fan; never accept a role from signup payloads.
        String passwordHash = passwordEncoder.encode(rawPassword);
        try {
            UserAccount created = userRepository.createFan(email, displayName, passwordHash);
            UserView view = created.toView();
            return new AuthResponse(jwtService.issueToken(view), view);
        } catch (DuplicateKeyException ex) {
            throw new EmailAlreadyExistsException("An account with this email already exists");
        }
    }

    public AuthResponse login(String rawEmail, String rawPassword) {
        String email = normalizeEmail(rawEmail);
        if (email.isEmpty() || rawPassword == null || rawPassword.isEmpty()) {
            throw new InvalidCredentialsException("Invalid email or password");
        }
        UserAccount account = userRepository.findByEmail(email)
                .orElseThrow(() -> new InvalidCredentialsException("Invalid email or password"));
        if (!passwordEncoder.matches(rawPassword, account.passwordHash())) {
            throw new InvalidCredentialsException("Invalid email or password");
        }
        UserView view = account.toView();
        return new AuthResponse(jwtService.issueToken(view), view);
    }

    private String normalizeEmail(String rawEmail) {
        return rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
    }

    private String deriveDisplayName(String email) {
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }
}
