package com.example.jtorrent.web;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * The web password. There is no default one: the first start makes a random password, shows it once and keeps only a
 * salted hash of it. A password given on the command line is used for that run and never written.
 */
public final class WebCredentials {

    private static final String PREFIX = "pbkdf2-sha256";
    private static final int ITERATIONS = 120_000;
    private static final String ALPHABET = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private WebCredentials() {
    }

    /**
     * What the web server checks, and the new password to show if one was just made.
     *
     * @param auth the authenticator to use
     * @param generated the password to show to the person, once; null when none was made
     */
    public record Outcome(AuthManager auth, String generated) {
    }

    /**
     * Decide the password for this run, making and saving one on the first start.
     *
     * @param config the settings; a plain password in it (from the command line or an old file) is replaced by its hash
     *     when it came from the file
     * @param store where the settings are saved
     * @param reachableFromElsewhere whether computers other than this one can connect
     * @return the authenticator, and the new password if one was made
     * @throws IOException if the settings cannot be saved
     * @throws IllegalStateException if there is no password and other computers can connect
     */
    public static Outcome prepare(Config config, ConfigStore store, boolean reachableFromElsewhere) throws IOException {
        String plain = config.getWebPassword();
        boolean oldDefault = "admin".equals(plain) && fromFile(config);
        if (plain != null && plain.isEmpty()) {
            if (reachableFromElsewhere) {
                throw new IllegalStateException("The server will not start without a password while other computers can "
                        + "reach it. Set one with --password <text>, or leave it unset to get a random one, or listen "
                        + "on this computer only with --bind 127.0.0.1.");
            }
            return new Outcome(new AuthManager(""), null);
        }
        if (plain != null && !oldDefault) {
            if (fromFile(config)) {
                config.setWebPasswordHash(hash(plain));
                config.setWebPassword(null);
                store.save(config);
                return new Outcome(AuthManager.withHash(config.getWebPasswordHash()), null);
            }
            return new Outcome(new AuthManager(plain), null);
        }
        if (oldDefault) {
            config.setWebPassword(null);
        }
        if (!config.getWebPasswordHash().isEmpty()) {
            return new Outcome(AuthManager.withHash(config.getWebPasswordHash()), null);
        }
        String generated = generatePassword();
        config.setWebPasswordHash(hash(generated));
        store.save(config);
        return new Outcome(AuthManager.withHash(config.getWebPasswordHash()), generated);
    }

    /** A plain password that is in the file (not given on the command line) is one that the file named. */
    private static boolean fromFile(Config config) {
        return config.isWebPasswordFromFile();
    }

    /**
     * Take the password from {@code PEERNEXUS_PASSWORD} when none was given on the command line: a program that starts
     * the server (the desktop shell) can pass one without it showing in the list of processes.
     *
     * @param config the settings, after the command line was applied
     * @param environment looks up an environment variable
     */
    public static void applyEnvironment(Config config, java.util.function.Function<String, String> environment) {
        String given = environment.apply("PEERNEXUS_PASSWORD");
        if (config.getWebPassword() == null && given != null && !given.isEmpty()) {
            config.setWebPassword(given);
        }
    }

    /**
     * Whether a listen address lets other computers connect.
     *
     * @param bind the address given to {@code --bind}, null for every address
     * @return false only for a loopback address
     */
    public static boolean reachableFromElsewhere(String bind) {
        if (bind == null || bind.isBlank()) {
            return true;
        }
        try {
            return !InetAddress.getByName(bind).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return true;
        }
    }

    /**
     * A random password of 24 characters that is easy to read out (no 0/O or 1/l/I).
     *
     * @return the password
     */
    public static String generatePassword() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 24; i++) {
            text.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return text.toString();
    }

    /**
     * A salted hash of a password.
     *
     * @param password the password
     * @return {@code pbkdf2-sha256$iterations$salt$hash}
     */
    public static String hash(String password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        Base64.Encoder base64 = Base64.getEncoder().withoutPadding();
        return PREFIX + "$" + ITERATIONS + "$" + base64.encodeToString(salt) + "$"
                + base64.encodeToString(derive(password, salt, ITERATIONS));
    }

    /**
     * Check a password against a hash made by {@link #hash}, in constant time.
     *
     * @param password what was typed
     * @param stored the stored hash
     * @return true when it matches; false for anything else, a malformed hash included
     */
    public static boolean verify(String password, String stored) {
        if (password == null || stored == null) {
            return false;
        }
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !parts[0].equals(PREFIX)) {
            return false;
        }
        try {
            byte[] expected = Base64.getDecoder().decode(parts[3]);
            byte[] actual = derive(password, Base64.getDecoder().decode(parts[2]), Integer.parseInt(parts[1]));
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] derive(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is not available: " + e.getMessage(), e);
        }
    }
}
