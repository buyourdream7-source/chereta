package com.chereta.service;

import com.chereta.core.Db;
import com.chereta.core.TimeSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Runs once after the schema is migrated: default settings, and the first administrator. */
@Component
public class Bootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(Bootstrap.class);
    private final Db db;
    private final SettingsService settings;
    private final PasswordService passwords;
    private final AuditService audit;
    private final TimeSource time;
    private final String adminUser, adminPass;

    public Bootstrap(Db db, SettingsService settings, PasswordService passwords, AuditService audit, TimeSource time,
                     @Value("${chereta.admin-username:admin}") String adminUser, @Value("${chereta.admin-password:}") String adminPass) {
        this.db = db; this.settings = settings; this.passwords = passwords; this.audit = audit; this.time = time;
        this.adminUser = adminUser; this.adminPass = adminPass;
    }

    @Override
    public void run(ApplicationArguments args) {
        settings.ensureDefaults();
        if (db.exists("SELECT 1 FROM users WHERE role='admin'")) return;
        String username = adminUser.isBlank() ? "admin" : adminUser.toLowerCase();
        boolean generated = adminPass.isBlank();
        String password = generated ? passwords.generate() : adminPass;
        db.run("INSERT INTO users(username,name,role,pass,must_change,created_at) VALUES(?,?,'admin',?,?,?)", username, "Commission administrator", passwords.hash(password), generated, time.now());
        audit.log(null, "admin.bootstrap", username);
        log.warn("\n==============================================\n First start: administrator account created\n   username: {}\n   password: {}{}\n==============================================",
                username, password, generated ? "   (change it after you sign in)" : "");
    }
}
