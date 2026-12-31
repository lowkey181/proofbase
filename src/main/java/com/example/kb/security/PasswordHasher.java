package com.example.kb.security;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.springframework.stereotype.Component;

/** 本地账号的 PBKDF2-HMAC-SHA256 密码哈希（不依赖外部安全库）。 */
@Component
public class PasswordHasher {

    public static final int DEFAULT_ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private final SecureRandom random = new SecureRandom();

    public record HashedPassword(String hash, String salt, int iterations) {
    }

    public HashedPassword hash(String password) {
        return hash(password, DEFAULT_ITERATIONS);
    }

    public HashedPassword hash(String password, int iterations) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] derived = derive(password, salt, Math.max(10_000, iterations));
        return new HashedPassword(Base64.getEncoder().encodeToString(derived),
                Base64.getEncoder().encodeToString(salt), Math.max(10_000, iterations));
    }

    public boolean matches(String password, String expectedHash, String salt, int iterations) {
        if (password == null || expectedHash == null || salt == null) {
            return false;
        }
        try {
            byte[] saltBytes = Base64.getDecoder().decode(salt);
            byte[] expected = Base64.getDecoder().decode(expectedHash);
            byte[] actual = derive(password, saltBytes, Math.max(10_000, iterations));
            return MessageDigest.isEqual(expected, actual);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        }
    }
}
