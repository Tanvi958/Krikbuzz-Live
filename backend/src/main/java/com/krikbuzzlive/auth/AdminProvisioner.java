package com.krikbuzzlive.auth;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class AdminProvisioner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminProvisioner.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final String adminEmail;
    private final String adminPassword;
    private final String adminDisplayName;

    public AdminProvisioner(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            @Value("${krikbuzz.admin.email:}") String adminEmail,
            @Value("${krikbuzz.admin.password:}") String adminPassword,
            @Value("${krikbuzz.admin.display-name:Demo Admin}") String adminDisplayName
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.adminEmail = adminEmail;
        this.adminPassword = adminPassword;
        this.adminDisplayName = adminDisplayName;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (adminEmail == null || adminEmail.isBlank() || adminPassword == null || adminPassword.isBlank()) {
            log.info("ADMIN_EMAIL/ADMIN_PASSWORD not configured; skipping demo admin provisioning.");
            return;
        }
        String normalizedEmail = adminEmail.trim().toLowerCase(Locale.ROOT);
        String name = (adminDisplayName == null || adminDisplayName.isBlank()) ? "Demo Admin" : adminDisplayName.trim();
        userRepository.upsertAdmin(normalizedEmail, name, passwordEncoder.encode(adminPassword));
        log.info("Provisioned demo admin account: {}", normalizedEmail);
    }
}
