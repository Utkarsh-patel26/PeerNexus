package com.example.jtorrent.core;

import com.example.jtorrent.logging.Logger;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IP ban list for IPv4 and IPv6: single addresses, ranges and CIDR blocks, loaded from P2P plaintext
 * ({@code name:start-end}) or eMule {@code ipfilter.dat} lists, or banned by hand.
 *
 * <p>
 * Every address is held as a 128-bit number (IPv4 as its IPv4-mapped IPv6 form), so IPv4 and IPv6 share one comparison.
 * Addresses are matched by their bytes; names are never resolved. Entries banned by hand are saved to the optional state
 * file after every change and reloaded on construction. Entries imported from a blocklist file are not saved (import
 * the file again, or keep its path in the settings).
 */
public class IPBanlistManager {

    private static final Logger logger = Logger.getLogger(IPBanlistManager.class);

    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    private static final Pattern EMULE = Pattern.compile(
            "^\\s*(\\d{1,3}(?:\\.\\d{1,3}){3})\\s*-\\s*(\\d{1,3}(?:\\.\\d{1,3}){3})\\s*,\\s*(\\d+)\\s*(?:,.*)?$");
    private static final BigInteger MAPPED_PREFIX = BigInteger.valueOf(0xFFFFL).shiftLeft(32);
    private static final BigInteger ALL_BITS = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE);
    /** eMule access levels below this value are filtered. */
    private static final int EMULE_FILTER_LEVEL = 128;

    private final ConcurrentHashMap<BigInteger, String> singles = new ConcurrentHashMap<>();
    private final List<BigInteger[]> ranges = new ArrayList<>();
    private final ReentrantReadWriteLock rangeLock = new ReentrantReadWriteLock();
    /** Entries added by hand, in the text form written to the state file ("ip" or "start-end"). */
    private final Set<String> manual = new LinkedHashSet<>();
    private final Path persistFile;
    private int totalEntries = 0;

    /** One list per state directory, shared by every session, the settings and the discovery filters. */
    private static final Map<Path, IPBanlistManager> SHARED = new ConcurrentHashMap<>();

    /** Blocklist files already loaded into a shared list, so a list is never loaded twice. */
    private final Set<Path> loadedBlocklists = ConcurrentHashMap.newKeySet();

    /**
     * The ban list for a configuration: saved as {@code banlist.txt} in its state directory and shared by everything
     * in this process that uses the same directory. The blocklist named in the settings is loaded the first time.
     *
     * @param config application settings
     * @return the shared list
     */
    public static IPBanlistManager forConfig(com.example.jtorrent.config.Config config) {
        Path directory = Path.of(config.getStateDirectory()).toAbsolutePath().normalize();
        IPBanlistManager banlist = SHARED.computeIfAbsent(directory,
                d -> new IPBanlistManager(d.resolve("banlist.txt")));
        String blocklist = config.getBlocklistPath();
        if (blocklist != null && !blocklist.isEmpty()) {
            banlist.loadBlocklistOnce(new File(blocklist));
        }
        return banlist;
    }

    private void loadBlocklistOnce(File file) {
        Path key = file.toPath().toAbsolutePath().normalize();
        if (loadedBlocklists.add(key)) {
            loadBlocklist(file);
        }
    }

    /** An in-memory list. */
    public IPBanlistManager() {
        this(null);
    }

    /**
     * A list whose manual bans are loaded from and saved to a file.
     *
     * @param persistFile state file, or null for an in-memory list
     */
    public IPBanlistManager(Path persistFile) {
        this.persistFile = persistFile;
        if (persistFile != null && Files.isRegularFile(persistFile)) {
            loadPersisted(persistFile);
        }
    }

    /**
     * Load a blocklist file (P2P plaintext, eMule .dat, CIDR, ranges or single addresses, one per line).
     *
     * @param file the blocklist file to load
     * @return number of entries loaded
     */
    public int loadBlocklist(File file) {
        if (!file.exists() || !file.isFile()) {
            logger.warn("Blocklist file does not exist: %s", file.getAbsolutePath());
            return 0;
        }
        logger.info("Loading blocklist from: %s", file.getAbsolutePath());
        int count = 0;
        loadedBlocklists.add(file.toPath().toAbsolutePath().normalize());
        try {
            for (String raw : Files.readAllLines(file.toPath(), StandardCharsets.ISO_8859_1)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) {
                    continue;
                }
                if (parseLine(line, false)) {
                    count++;
                }
            }
        } catch (IOException e) {
            logger.error("Failed to load blocklist: %s", e.getMessage());
        }
        totalEntries += count;
        logger.info("Loaded %d entries from blocklist (total: %d)", count, totalEntries);
        return count;
    }

    private boolean parseLine(String line, boolean byHand) {
        Matcher emule = EMULE.matcher(line);
        if (emule.matches()) {
            if (Integer.parseInt(emule.group(3)) >= EMULE_FILTER_LEVEL) {
                return false;
            }
            return addEntry(emule.group(1), emule.group(2), byHand);
        }
        // The whole line, or the text after any ':' (a P2P list has "name:range" and the name may contain colons)
        if (addEntryText(line, byHand)) {
            return true;
        }
        for (int colon = line.indexOf(':'); colon >= 0; colon = line.indexOf(':', colon + 1)) {
            if (colon < line.length() - 1 && addEntryText(line.substring(colon + 1).trim(), byHand)) {
                return true;
            }
        }
        return false;
    }

    private boolean addEntryText(String text, boolean byHand) {
        if (text.isEmpty()) {
            return false;
        }
        int slash = text.indexOf('/');
        if (slash > 0) {
            return addCidr(text.substring(0, slash).trim(), text.substring(slash + 1).trim(), byHand);
        }
        int dash = text.indexOf('-');
        if (dash > 0 && text.indexOf('-', dash + 1) < 0) {
            return addEntry(text.substring(0, dash).trim(), text.substring(dash + 1).trim(), byHand);
        }
        BigInteger single = parse(text);
        if (single == null) {
            return false;
        }
        addSingle(single, byHand);
        return true;
    }

    private boolean addCidr(String address, String prefixText, boolean byHand) {
        BigInteger base = parse(address);
        if (base == null) {
            return false;
        }
        int prefix;
        try {
            prefix = Integer.parseInt(prefixText);
        } catch (NumberFormatException e) {
            return false;
        }
        boolean v4 = isMappedIpv4(base) && !address.contains(":");
        int bits = v4 ? 32 : 128;
        if (prefix < 0 || prefix > bits) {
            return false;
        }
        int hostBits = bits - prefix;
        BigInteger hostMask = BigInteger.ONE.shiftLeft(hostBits).subtract(BigInteger.ONE);
        BigInteger start = base.andNot(hostMask);
        BigInteger end = start.or(hostMask);
        addRange(start, end, byHand ? text(start) + "-" + text(end) : null);
        return true;
    }

    private boolean addEntry(String from, String to, boolean byHand) {
        BigInteger start = parse(from);
        BigInteger end = parse(to);
        if (start == null || end == null) {
            return false;
        }
        if (start.compareTo(end) > 0) {
            BigInteger tmp = start;
            start = end;
            end = tmp;
        }
        if (start.equals(end)) {
            addSingle(start, byHand);
        } else {
            addRange(start, end, byHand ? text(start) + "-" + text(end) : null);
        }
        return true;
    }

    private void addSingle(BigInteger address, boolean byHand) {
        String text = text(address);
        singles.put(address, text);
        if (byHand) {
            synchronized (manual) {
                manual.add(text);
            }
        }
    }

    private void addRange(BigInteger start, BigInteger end, String manualText) {
        rangeLock.writeLock().lock();
        try {
            ranges.add(new BigInteger[] {start, end});
        } finally {
            rangeLock.writeLock().unlock();
        }
        if (manualText != null) {
            synchronized (manual) {
                manual.add(manualText);
            }
        }
    }

    /**
     * Ban a specific IP address (IPv4 or IPv6 literal); saved to the state file if there is one.
     *
     * @param ip the IP address to ban
     */
    public void banIP(String ip) {
        banAndSave(ip);
    }

    /** Apply the ban in memory and report whether it was also saved for the next launch. */
    public boolean banAndSave(String ip) {
        BigInteger address = parse(ip);
        if (address == null) {
            logger.warn("Not an IP address, not banned: %s", ip);
            return false;
        }
        addSingle(address, true);
        totalEntries++;
        logger.info("Banned IP: %s", ip);
        return save();
    }

    /**
     * Ban an IP range; saved to the state file if there is one.
     *
     * @param startIP start of range
     * @param endIP   end of range
     */
    public void banRange(String startIP, String endIP) {
        if (addEntry(startIP, endIP, true)) {
            totalEntries++;
            logger.info("Banned IP range: %s - %s", startIP, endIP);
            save();
        } else {
            logger.warn("Invalid IP range: %s - %s", startIP, endIP);
        }
    }

    /**
     * Unban a specific IP address.
     *
     * @param ip the IP address to unban
     * @return true if the IP was banned
     */
    public boolean unbanIP(String ip) {
        BigInteger address = parse(ip);
        if (address == null || singles.remove(address) == null) {
            return false;
        }
        synchronized (manual) {
            manual.remove(text(address));
        }
        logger.info("Unbanned IP: %s", ip);
        save();
        return true;
    }

    /**
     * Check if an IP address literal is banned. Names are never resolved.
     *
     * @param ip the IP address to check
     * @return true if banned
     */
    public boolean isBanned(String ip) {
        BigInteger address = parse(ip);
        return address != null && isBanned(address);
    }

    /**
     * Check if an address is banned, by its bytes.
     *
     * @param address the address to check
     * @return true if banned
     */
    public boolean isBanned(InetAddress address) {
        return address != null && isBanned(toNumber(address.getAddress()));
    }

    private boolean isBanned(BigInteger address) {
        if (singles.containsKey(address)) {
            return true;
        }
        rangeLock.readLock().lock();
        try {
            for (BigInteger[] range : ranges) {
                if (address.compareTo(range[0]) >= 0 && address.compareTo(range[1]) <= 0) {
                    return true;
                }
            }
        } finally {
            rangeLock.readLock().unlock();
        }
        return false;
    }

    /**
     * Parse an address literal without any name lookup.
     *
     * @return the 128-bit value (IPv4 as IPv4-mapped), or null if it is not an address literal
     */
    private static BigInteger parse(String text) {
        InetAddress address = literal(text);
        return address == null ? null : toNumber(address.getAddress());
    }

    /** Parse only a literal IPv4 or IPv6 address, without resolving a host name. */
    public static InetAddress literal(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        Matcher v4 = IPV4.matcher(trimmed);
        if (v4.matches()) {
            byte[] bytes = new byte[4];
            for (int i = 0; i < 4; i++) {
                int octet = Integer.parseInt(v4.group(i + 1));
                if (octet > 255) {
                    return null;
                }
                bytes[i] = (byte) octet;
            }
            try {
                return InetAddress.getByAddress(bytes);
            } catch (UnknownHostException invalid) {
                return null;
            }
        }
        if (trimmed.indexOf(':') < 0 || !trimmed.matches("[0-9a-fA-F:.]+")) {
            return null;
        }
        try {
            // contains ':' and only address characters, so this is parsed as a literal and never looked up
            return InetAddress.getByName(trimmed);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private static BigInteger toNumber(byte[] bytes) {
        if (bytes.length == 4) {
            return MAPPED_PREFIX.or(new BigInteger(1, bytes));
        }
        return new BigInteger(1, bytes);
    }

    private static boolean isMappedIpv4(BigInteger value) {
        return value.shiftRight(32).equals(BigInteger.valueOf(0xFFFFL));
    }

    private static String text(BigInteger value) {
        byte[] full = value.and(ALL_BITS).toByteArray();
        byte[] bytes = new byte[16];
        int length = Math.min(full.length, 16);
        System.arraycopy(full, full.length - length, bytes, 16 - length, length);
        try {
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (UnknownHostException e) {
            return value.toString();
        }
    }

    private void loadPersisted(Path file) {
        try {
            for (String raw : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (parseLine(line, true)) {
                    totalEntries++;
                }
            }
        } catch (IOException e) {
            logger.warn("Could not read ban list %s: %s", file, e.getMessage());
        }
    }

    /** Write the hand-made bans to the state file (atomic replace). */
    private synchronized boolean save() {
        if (persistFile == null) {
            return false;
        }
        List<String> lines;
        synchronized (manual) {
            lines = new ArrayList<>(manual);
        }
        try {
            Path absolute = persistFile.toAbsolutePath();
            Files.createDirectories(absolute.getParent());
            Path temp = Files.createTempFile(absolute.getParent(), "banlist", ".tmp");
            try {
                Files.write(temp, lines, StandardCharsets.ISO_8859_1);
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
                return true;
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            logger.warn("Could not save ban list to %s: %s", persistFile, e.getMessage());
            return false;
        }
    }

    /**
     * Get the number of banned entries.
     *
     * @return number of banned IPs and ranges
     */
    public int getBanCount() {
        rangeLock.readLock().lock();
        try {
            return singles.size() + ranges.size();
        } finally {
            rangeLock.readLock().unlock();
        }
    }

    /**
     * Get all individually banned IPs.
     *
     * @return list of banned IPs
     */
    public List<String> getBannedIPs() {
        return new ArrayList<>(singles.values());
    }

    /**
     * Clear all bans (and the saved list).
     */
    public void clear() {
        singles.clear();
        rangeLock.writeLock().lock();
        try {
            ranges.clear();
        } finally {
            rangeLock.writeLock().unlock();
        }
        synchronized (manual) {
            manual.clear();
        }
        totalEntries = 0;
        logger.info("Cleared all bans");
        save();
    }
}
