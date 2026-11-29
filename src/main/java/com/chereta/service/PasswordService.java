package com.chereta.service;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** PBKDF2-HMAC-SHA256 (JDK built-in). Stored as p1$iterations$salt$hash. */
@Service
public class PasswordService {
    private static final int ITER = 600_000;
    private final SecureRandom rnd = new SecureRandom();
    private String dummy;

    @PostConstruct
    void init() { dummy = hash("dummy-password-for-timing"); }

    public String hash(String pw) {
        byte[] salt = new byte[16];
        rnd.nextBytes(salt);
        return "p1$" + ITER + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(derive(pw, salt, ITER));
    }

    /** Pass a null stored hash to spend the same time as a real check (unknown user). */
    public boolean check(String pw, String stored) {
        String s = stored == null ? dummy : stored;
        String[] p = s.split("\\$");
        if (p.length != 4 || !"p1".equals(p[0])) return false;
        byte[] got = derive(pw, Base64.getDecoder().decode(p[2]), Integer.parseInt(p[1]));
        boolean ok = MessageDigest.isEqual(got, Base64.getDecoder().decode(p[3]));
        return ok && stored != null;
    }

    private static byte[] derive(String pw, byte[] salt, int iter) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(pw.toCharArray(), salt, iter, 256)).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    public String generate() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) sb.append(ALPHABET.charAt(rnd.nextInt(ALPHABET.length())));
        return sb.toString();
    }
}
