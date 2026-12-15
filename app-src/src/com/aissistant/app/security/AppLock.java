package com.aissistant.app.security;

import java.security.GeneralSecurityException;
import com.aissistant.core.NativeCore;
import java.security.SecureRandom;
import java.util.Arrays;

/** Password hashing only. The stored record never contains the user's password. */
public final class AppLock {
    public static final int MIN_PASSWORD_LENGTH = 4;
    private static final int SALT_BYTES = 16;
    private static final int ITERATIONS = 180000;
    private static final String[] KDFS = { "PBKDF2WithHmacSHA256", "PBKDF2WithHmacSHA1" };
    private static final SecureRandom RANDOM = new SecureRandom();

    private AppLock() { }

    public static final class PasswordHash {
        public final String salt;
        public final String hash;
        public final String kdf;
        public final int iterations;

        PasswordHash(String salt, String hash, String kdf, int iterations) {
            this.salt = salt;
            this.hash = hash;
            this.kdf = kdf;
            this.iterations = iterations;
        }
    }

    public static PasswordHash create(char[] password) throws GeneralSecurityException {
        if (password == null || password.length < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Password must be at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        String saltHex = hex(salt);
        Arrays.fill(salt, (byte) 0);
        String kdf = KDFS[0];
        String hash = deriveHex(new String(password), saltHex, kdf, ITERATIONS);
        return new PasswordHash(saltHex, hash, kdf, ITERATIONS);
    }

    public static boolean verify(char[] password, String saltText, String expectedText, String kdf, int iterations) {
        if (password == null || password.length == 0 || iterations < 10000 || !knownKdf(kdf)) return false;
        return verifyPassword(new String(password), saltText, expectedText, kdf, iterations);
    }

    public static void wipe(char[] password) {
        if (password != null) Arrays.fill(password, '\0');
    }

    /** Deterministic JNI-bridgeable PBKDF2 hex derivation helper. */
    public static String deriveHex(String password, String saltHex, String kdf, int iterations) {
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password is required");
        }
        if (saltHex == null || (saltHex.length() & 1) != 0) {
            throw new IllegalArgumentException("bad hex");
        }
        if (iterations < 10000 || !knownKdf(kdf)) {
            throw new IllegalArgumentException("Unsupported KDF or iteration count");
        }
        return NativeCore.callString("platform.security", "deriveHex", password, saltHex, kdf, iterations);
    }

    /** Deterministic JNI-bridgeable password verification helper. */
    public static boolean verifyPassword(String password, String saltText, String expectedText,
                                         String kdf, int iterations) {
        if (password == null || saltText == null || expectedText == null || kdf == null) {
            return false;
        }
        return NativeCore.callBoolean("platform.security", "verifyPassword", password, saltText, expectedText, kdf, iterations);
    }

    private static boolean knownKdf(String value) {
        for (String candidate : KDFS) if (candidate.equals(value)) return true;
        return false;
    }

    private static String hex(byte[] value) {
        char[] out = new char[value.length * 2];
        final char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < value.length; i++) {
            int n = value[i] & 0xff;
            out[i * 2] = alphabet[n >>> 4];
            out[i * 2 + 1] = alphabet[n & 15];
        }
        return new String(out);
    }
}
