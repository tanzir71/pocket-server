package dev.tanzir.pocketserver.data;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public final class PasswordHasher {
    public static final int DEFAULT_ITERATIONS = 120_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    // A-Z and 2-9 excluding look-alikes I, L, O, 0, 1
    private static final char[] PASS_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {}

    public record HashResult(String saltBase64, String hashBase64) {}

    /**
     * Normalizes a password by stripping all whitespace and converting to lower case.
     * Visitors may type pass passwords with or without spaces and in any case.
     */
    public static String normalize(String password) {
        if (password == null) return "";
        StringBuilder sb = new StringBuilder(password.length());
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (!Character.isWhitespace(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    public static HashResult hash(String password) {
        return hash(password, DEFAULT_ITERATIONS);
    }

    public static HashResult hash(String password, int iterations) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = derive(normalize(password), salt, iterations);
        Base64.Encoder encoder = Base64.getEncoder();
        return new HashResult(encoder.encodeToString(salt), encoder.encodeToString(derived));
    }

    public static boolean verify(String candidate, String saltBase64, String expectedHashBase64) {
        return verify(candidate, saltBase64, expectedHashBase64, DEFAULT_ITERATIONS);
    }

    public static boolean verify(String candidate, String saltBase64, String expectedHashBase64, int iterations) {
        if (candidate == null || saltBase64 == null || expectedHashBase64 == null
                || saltBase64.isEmpty() || expectedHashBase64.isEmpty()) {
            return false;
        }
        try {
            Base64.Decoder decoder = Base64.getDecoder();
            byte[] salt = decoder.decode(saltBase64);
            byte[] expected = decoder.decode(expectedHashBase64);
            byte[] actual = derive(normalize(candidate), salt, iterations);
            return MessageDigest.isEqual(actual, expected);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * Generates a 12-character password grouped in three sets of 4: e.g. "K7Q4 MX2P 9TFA".
     */
    public static String generatePassword() {
        StringBuilder sb = new StringBuilder(14);
        for (int i = 0; i < 12; i++) {
            if (i == 4 || i == 8) sb.append(' ');
            sb.append(PASS_ALPHABET[RANDOM.nextInt(PASS_ALPHABET.length)]);
        }
        return sb.toString();
    }

    public static String sha256Base64Url(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String randomTokenBase64Url(int numBytes) {
        byte[] bytes = new byte[numBytes];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] derive(String normalized, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(normalized.toCharArray(), salt, iterations, KEY_BITS);
            try {
                SecretKeyFactory factory = SecretKeyFactory.getInstance(ALGORITHM);
                return factory.generateSecret(spec).getEncoded();
            } finally {
                spec.clearPassword();
            }
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        }
    }
}
