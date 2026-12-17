package com.example.jtorrent.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class AuthManager {

    private final Map<String, TokenInfo> tokens = new ConcurrentHashMap<>();
    private final String masterPassword;
    private final String passwordHash;
    private final SecureRandom random = new SecureRandom();
    private final long tokenValidityMs;

    public AuthManager(String masterPassword, long tokenValidityMs) {
        this(masterPassword, null, tokenValidityMs);
    }

    private AuthManager(String masterPassword, String passwordHash, long tokenValidityMs) {
        this.masterPassword = masterPassword;
        this.passwordHash = passwordHash;
        this.tokenValidityMs = tokenValidityMs;
    }

    /**
     * An authenticator that checks against a stored salted hash, so the password itself is never held.
     *
     * @param storedHash a value made by {@link WebCredentials#hash}
     * @return the authenticator
     */
    public static AuthManager withHash(String storedHash) {
        return new AuthManager(null, storedHash, 24 * 60 * 60 * 1000L);
    }

    /**
     * Whether anyone may use the API without a password.
     *
     * @return true when no password is set
     */
    public boolean isOpen() {
        return hasNoPassword();
    }

    private boolean hasNoPassword() {
        return (masterPassword == null || masterPassword.isEmpty()) && (passwordHash == null || passwordHash.isEmpty());
    }

    public AuthManager(String masterPassword) {
        this(masterPassword, 24 * 60 * 60 * 1000L);
    }

    public boolean authenticate(String authHeader) {
        if (authHeader == null || authHeader.isEmpty()) {
            return hasNoPassword();
        }

        if (authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);
            return validateToken(token);
        }

        if (authHeader.startsWith("Basic ")) {
            String credentials = new String(Base64.getDecoder().decode(authHeader.substring(6)),
                    StandardCharsets.UTF_8);
            String[] parts = credentials.split(":", 2);
            if (parts.length == 2) {
                return validatePassword(parts[1]);
            }
        }

        return false;
    }

    public String generateToken(String username) {
        byte[] tokenBytes = new byte[32];
        random.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        tokens.put(token, new TokenInfo(username, System.currentTimeMillis() + tokenValidityMs));
        return token;
    }

    public void revokeToken(String token) {
        tokens.remove(token);
    }

    public void revokeAllTokens() {
        tokens.clear();
    }

    private boolean validateToken(String token) {
        TokenInfo info = tokens.get(token);
        if (info == null) {
            return false;
        }
        if (System.currentTimeMillis() > info.expiresAt) {
            tokens.remove(token);
            return false;
        }
        return true;
    }

    private boolean validatePassword(String password) {
        if (hasNoPassword()) {
            return true;
        }
        if (passwordHash != null && !passwordHash.isEmpty()) {
            return WebCredentials.verify(password, passwordHash);
        }
        return constantTimeEquals(masterPassword, password);
    }

    private boolean constantTimeEquals(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        int result = 0;
        for (int i = 0; i < a.length(); i++) {
            result |= a.charAt(i) ^ b.charAt(i);
        }
        return result == 0;
    }

    public String hashPassword(String password) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(password.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private record TokenInfo(String username, long expiresAt) {
    }
}
