package com.example.jtorrent.cli;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.DiagnosticReport;
import com.example.jtorrent.identity.IdentityCorruptedException;
import com.example.jtorrent.identity.IdentityStore;
import com.example.jtorrent.identity.NodeIdentity;
import com.example.jtorrent.logging.PerformanceMetrics;
import com.example.jtorrent.core.TorrentSession;
import com.example.jtorrent.share.FileChoice;
import com.example.jtorrent.logging.Logger;
import com.example.jtorrent.logging.LoggingSettings;
import com.example.jtorrent.metadata.TorrentCreator;
import com.example.jtorrent.parser.BencodeException;
import com.example.jtorrent.parser.FileEntry;
import com.example.jtorrent.parser.TorrentFile;
import com.example.jtorrent.tracker.AnnounceRequest;
import com.example.jtorrent.tracker.AnnounceResponse;
import com.example.jtorrent.tracker.TrackerClient;
import com.example.jtorrent.tracker.PeerEndpoint;
import com.example.jtorrent.tracker.TrackerException;
import com.example.jtorrent.util.BuildInfo;
import com.example.jtorrent.util.FormatUtils;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The command line: decides whether to start the server or one of the commands, and runs the commands.
 * Exit codes: 0 success, 1 the command failed, 2 the command line is wrong.
 */
public final class Cli {

    /** Starts one of the long-running modes with the arguments after the command word. */
    public interface Launcher {
        void launch(List<String> args) throws Exception;
    }

    private static final Set<String> SERVE_VALUE_OPTIONS = Set.of("--config", "-c", "--port", "--ws-port",
            "--stream-port", "--password", "--download-dir", "-o", "--output", "--max-upload", "--max-download", "--ui-dir",
            "--bind");
    private static final Set<String> RELAY_VALUE_OPTIONS = Set.of("--config", "-c", "--bind", "--tcp-port",
            "--udp-port", "--http-port", "--ws-port", "--tls-keystore");
    private static final Set<String> TRANSFER_VALUE_OPTIONS = Set.of("--config", "-c", "-o", "--output",
            "--max-upload", "--max-download", "--stream-port");
    private static final Set<String> PLAY_VALUE_OPTIONS = Set.of("--config", "-c", "-o", "--output", "--max-upload",
            "--max-download", "--stream-port", "--file");
    /** Same options as a transfer, kept as its own set so that --files is allowed for get only. */
    private static final Set<String> GET_VALUE_OPTIONS = new java.util.HashSet<>(TRANSFER_VALUE_OPTIONS);
    /** The options of share: its own instance, so that --private can be allowed for it alone. */
    private static final Set<String> SHARE_VALUE_OPTIONS = new java.util.HashSet<>(Set.of("--config", "-c"));
    private static final Set<String> BENCH_VALUE_OPTIONS = Set.of("--config", "-c", "-o", "--output", "--seconds",
            "--csv", "--timeline", "--max-upload", "--max-download", "--stream-port");
    private static final Set<String> ROOM_VALUE_OPTIONS = Set.of("--config", "-c", "--as", "--name", "--port", "--password");
    private static final Set<String> DOCTOR_VALUE_OPTIONS = Set.of("--config", "-c", "--report");
    private static final Set<String> CREATE_VALUE_OPTIONS = Set.of("--add-tracker", "--comment", "--piece-size");
    private static final Set<String> FLAGS = Set.of("--verbose", "-v", "--private", "-f", "--force",
            "--reset-identity", "--files", "--json", "--open");
    private static final Set<String> NUMERIC = Set.of("--max-upload", "--max-download", "--stream-port", "--port",
            "--ws-port", "--piece-size", "--tcp-port", "--udp-port", "--http-port", "--file");

    private final java.io.InputStream in;
    private final PrintStream out;
    private final PrintStream err;
    private final Launcher server;
    private Launcher relay;

    /**
     * Create the command line.
     *
     * @param out standard output
     * @param err standard error
     * @param server starts the server (what {@code serve} and a start with no command do)
     */
    public Cli(PrintStream out, PrintStream err, Launcher server) {
        this(out, err, server, System.in);
    }

    /**
     * Create the command line with its own standard input (for the commands that ask a question).
     *
     * @param out standard output
     * @param err standard error
     * @param server starts the server (what {@code serve} and a start with no command do)
     * @param in standard input
     */
    public Cli(PrintStream out, PrintStream err, Launcher server, java.io.InputStream in) {
        this.in = in;
        this.out = out;
        this.err = err;
        this.server = server;
        this.relay = args -> com.example.jtorrent.relay.RelayMain.run(args, System.getenv(), out, err);
    }

    /**
     * Replace what the relay command starts (the tests use this).
     *
     * @param launcher starts the relay with the arguments after the command word
     * @return this
     */
    public Cli withRelay(Launcher launcher) {
        this.relay = launcher;
        return this;
    }

    /** What a command line asks for, after checking. */
    private record Invocation(String command, List<String> positionals, List<String> options) {
    }

    /**
     * Run a command line.
     *
     * @param args the arguments
     * @return the exit code
     */
    public int run(String[] args) {
        try {
            return dispatch(args);
        } catch (Exception e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private int dispatch(String[] args) throws Exception {
        String link = InstanceHandoff.linkOf(List.of(args));
        if (link != null) {
            return com.example.jtorrent.web.ProfileLock.runWriter(ConfigStore.DEFAULT_FILE, true, link,
                    () -> download(new Invocation("get", List.of(link), List.of())));
        }
        if (args.length == 0) {
            server.launch(List.of());
            return 0;
        }
        String first = args[0];
        List<String> rest = List.of(args).subList(1, args.length);
        switch (first) {
            case "--help", "-h", "help" -> {
                out.println(usage());
                return 0;
            }
            case "--version", "version" -> {
                out.println("PeerNexus " + BuildInfo.version());
                return 0;
            }
            default -> {
                // fall through to the checks below
            }
        }
        Optional<String> problem = check(args);
        if (problem.isPresent()) {
            err.println(problem.get());
            err.println();
            err.println(usage());
            return 2;
        }
        switch (first) {
            case "serve", "headless" -> server.launch(rest);
            case "relay" -> relay.launch(rest);
            default -> {
                if (first.startsWith("-")) {
                    server.launch(List.of(args));
                } else {
                    return execute(parse(args));
                }
            }
        }
        return 0;
    }

    /**
     * Check a command line without running it.
     *
     * @param args the arguments
     * @return the problem, empty if the command line is valid
     */
    public Optional<String> check(String[] args) {
        if (args.length == 0) {
            return Optional.empty();
        }
        String first = args[0];
        List<String> rest = List.of(args).subList(1, args.length);
        return switch (first) {
            case "--help", "-h", "help", "--version", "version" -> Optional.empty();
            case "serve", "headless" -> checkOptions(rest, SERVE_VALUE_OPTIONS, 0, 0, first);
            case "relay" -> checkOptions(rest, RELAY_VALUE_OPTIONS, 0, 0, "relay");
            case "download" -> checkOptions(rest, TRANSFER_VALUE_OPTIONS, 1, 2, "download <torrent-file> [output-dir]");
            case "magnet" -> checkOptions(rest, TRANSFER_VALUE_OPTIONS, 1, 2, "magnet <magnet-uri> [output-dir]");
            case "get" -> checkOptions(rest, GET_VALUE_OPTIONS, 1, 2, "get <link> [output-dir] [--files]");
            case "play" -> checkOptions(rest, PLAY_VALUE_OPTIONS, 1, 1, "play <link|hash|file> [--file N]");
            case "bench" -> checkOptions(rest, BENCH_VALUE_OPTIONS, 1, 1,
                    "bench <torrent|magnet> [--seconds N] [--csv file] [--timeline file]");
            case "room" -> checkRoom(rest);
            case "create" -> checkOptions(rest, CREATE_VALUE_OPTIONS, 2, 3,
                    "create <source> <output.torrent> [announce-url]");
            case "validate-torrent", "validate" -> checkOptions(rest, Set.of(), 1, 1, "validate-torrent <torrent-file>");
            case "debug" -> checkDebug(rest);
            case "id" -> checkOptions(rest, Set.of("--config", "-c"), 0, 0, "id [--reset-identity]");
            case "password" -> rest.isEmpty() || !rest.get(0).equals("reset")
                    ? Optional.of("password needs reset: password reset [--config <file>]")
                    : checkOptions(rest.subList(1, rest.size()), Set.of("--config", "-c"), 0, 0,
                            "password reset [--config <file>]");
            case "share" -> checkOptions(rest, SHARE_VALUE_OPTIONS, 1, 1, "share [--private] <file-or-folder>");
            case "doctor" -> checkOptions(rest, DOCTOR_VALUE_OPTIONS, 0, 0, "doctor [--json] [--report <file.zip>]");
            case "shares" -> checkOptions(rest, Set.of("--config", "-c"), 0, 0, "shares [--json]");
            default -> first.startsWith("-") ? checkOptions(List.of(args), SERVE_VALUE_OPTIONS, 0, 0, "serve")
                    : Optional.of("Unknown command: " + first);
        };
    }

    private Optional<String> checkRoom(List<String> rest) {
        String usage = "room create [--name <room>] [--as <name>] | room join <link> [--as <name>] | "
                + "room say <link> <text> [--as <name>] | room leave <link|id> [--port <n>] [--password <text>]";
        if (rest.isEmpty() || !Set.of("create", "join", "say", "leave").contains(rest.get(0))) {
            return Optional.of("room needs create, join, say or leave: " + usage);
        }
        int arguments = switch (rest.get(0)) {
            case "create" -> 1;
            case "join", "leave" -> 2;
            default -> 3;
        };
        return checkOptions(rest, ROOM_VALUE_OPTIONS, arguments, arguments, usage);
    }

    private Optional<String> checkDebug(List<String> rest) {
        if (!rest.isEmpty() && rest.get(0).equals("dump")) {
            return checkOptions(rest.subList(1, rest.size()), TRANSFER_VALUE_OPTIONS, 0, 0,
                    "debug dump [--config <file>] [--output <dir>]");
        }
        if (rest.isEmpty() || !rest.get(0).equals("announce")) {
            return Optional.of("debug needs a diagnostic: debug announce <torrent-file> --tracker <uri> "
                    + "or debug dump [--output <dir>]");
        }
        return checkOptions(rest.subList(1, rest.size()), Set.of("--tracker"), 1, 1,
                "debug announce <torrent-file> --tracker <uri>");
    }

    private static Optional<String> checkOptions(List<String> args, Set<String> valueOptions, int minPositionals,
            int maxPositionals, String usage) {
        int positionals = 0;
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (valueOptions.contains(arg)) {
                if (i + 1 >= args.size()) {
                    return Optional.of(arg + " requires a value");
                }
                String value = args.get(++i);
                if (NUMERIC.contains(arg)) {
                    Optional<String> bad = checkNumber(arg, value);
                    if (bad.isPresent()) {
                        return bad;
                    }
                }
            } else if (FLAGS.contains(arg) && flagAllowed(arg, valueOptions)) {
                continue;
            } else if (arg.startsWith("-") && arg.length() > 1) {
                return Optional.of("Unknown option: " + arg);
            } else {
                positionals++;
            }
        }
        if (positionals < minPositionals || positionals > maxPositionals) {
            return Optional.of("Wrong number of arguments for " + usage);
        }
        return Optional.empty();
    }

    private static boolean flagAllowed(String flag, Set<String> valueOptions) {
        boolean creating = valueOptions.equals(CREATE_VALUE_OPTIONS);
        return switch (flag) {
            case "--private" -> creating || valueOptions == SHARE_VALUE_OPTIONS;
            case "-f", "--force" -> creating;
            case "--reset-identity" -> valueOptions.equals(Set.of("--config", "-c"));
            case "--files" -> valueOptions == GET_VALUE_OPTIONS;
            default -> true;
        };
    }

    private static Optional<String> checkNumber(String option, String value) {
        try {
            long number = Long.parseLong(value);
            long max = switch (option) {
                case "--stream-port", "--port", "--ws-port", "--tcp-port", "--udp-port", "--http-port" -> 65535;
                case "--piece-size" -> 16_777_216;
                default -> Long.MAX_VALUE / 1024;
            };
            long min = option.equals("--piece-size") ? 16_384 : 0;
            if (number < min || number > max) {
                return Optional.of(option + " must be between " + min + " and " + max);
            }
            return Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.of(option + " must be a whole number");
        }
    }

    private static Invocation parse(String[] args) {
        List<String> positionals = new ArrayList<>();
        List<String> options = new ArrayList<>();
        Set<String> valued = new java.util.HashSet<>();
        valued.addAll(TRANSFER_VALUE_OPTIONS);
        valued.addAll(CREATE_VALUE_OPTIONS);
        valued.add("--tracker");
        valued.addAll(PLAY_VALUE_OPTIONS);
        valued.addAll(ROOM_VALUE_OPTIONS);
        valued.addAll(BENCH_VALUE_OPTIONS);
        List<String> rest = List.of(args).subList(1, args.length);
        for (int i = 0; i < rest.size(); i++) {
            String arg = rest.get(i);
            if (valued.contains(arg)) {
                options.add(arg);
                options.add(rest.get(++i));
            } else if (arg.startsWith("-") && arg.length() > 1) {
                options.add(arg);
            } else {
                positionals.add(arg);
            }
        }
        return new Invocation(args[0], positionals, options);
    }

    private String option(Invocation invocation, String... names) {
        String found = null;
        List<String> options = invocation.options();
        for (int i = 0; i < options.size() - 1; i++) {
            for (String name : names) {
                if (options.get(i).equals(name)) {
                    found = options.get(i + 1);
                }
            }
        }
        return found;
    }

    private int execute(Invocation invocation) throws Exception {
        if (invocation.command().equals("download") && !new File(invocation.positionals().get(0)).isFile()) {
            err.println("Error: Torrent file not found: " + invocation.positionals().get(0));
            return 1;
        }
        if (invocation.command().equals("play") && option(invocation, "--file") != null
                && Integer.parseInt(option(invocation, "--file")) < 1) {
            err.println("Error: --file counts from 1");
            return 2;
        }
        return switch (invocation.command()) {
            case "password", "id", "download", "magnet", "get", "play", "bench" ->
                    com.example.jtorrent.web.ProfileLock.runWriter(LaunchOptions.configFile(invocation.options()),
                            !invocation.command().equals("password"), null, () -> executeOwned(invocation));
            default -> executeOwned(invocation);
        };
    }

    private int executeOwned(Invocation invocation) throws Exception {
        return switch (invocation.command()) {
            case "download", "magnet", "get" -> download(invocation);
            case "play" -> play(invocation);
            case "bench" -> bench(invocation);
            case "room" -> room(invocation);
            case "create" -> create(invocation);
            case "validate-torrent", "validate" -> validate(invocation.positionals().get(0));
            case "id" -> identity(invocation);
            case "password" -> resetPassword(invocation);
            case "share" -> share(invocation);
            case "doctor" -> doctor(invocation);
            case "shares" -> shares(invocation);
            case "debug" -> invocation.positionals().get(0).equals("dump") ? dump(invocation) : announce(invocation);
            default -> announce(invocation);
        };
    }

    private int download(Invocation invocation) throws Exception {
        String input = invocation.positionals().get(0);
        boolean get = invocation.command().equals("get");
        com.example.jtorrent.share.ShareLink link = null;
        if (get) {
            try {
                link = com.example.jtorrent.share.ShareLink.parse(input);
            } catch (com.example.jtorrent.share.ShareLinkException e) {
                err.println("Error: " + e.getMessage());
                return 1;
            }
        }
        boolean magnet = invocation.command().equals("magnet") || get;
        ConfigStore store = new ConfigStore(LaunchOptions.configFile(invocation.options()));
        Config config = store.load();
        LaunchOptions.apply(config, invocation.options());
        if (invocation.positionals().size() > 1) {
            config.setDownloadDirectory(invocation.positionals().get(1));
        }
        config.setSeedAfterComplete(false); // the command ends when the download does
        LoggingSettings.apply(config);
        Logger logger = Logger.getLogger("download");
        URI uri = get ? URI.create(com.example.jtorrent.share.ShareReceiver.magnetOf(link))
                : magnet ? URI.create(input) : new File(input).toURI();
        TorrentSession session = new TorrentSession(uri, Path.of(config.getDownloadDirectory()), config, logger);
        com.example.jtorrent.dht.DhtNode recordDht = recordDhtFor(get, config);
        if (get) {
            com.example.jtorrent.share.ShareReceiver.configure(session, link,
                    pathsTo(link, config, session, recordDht));
            com.example.jtorrent.events.EventBus.getInstance().subscribe(
                    com.example.jtorrent.events.PeerPathEvent.class,
                    event -> err.println("Connected to the sender via " + event.getPath().label()));
        }
        Thread hook = new Thread(session::stop, "Shutdown-Hook");
        Runtime.getRuntime().addShutdownHook(hook);
        boolean chooseFiles = get && invocation.options().contains("--files");
        if (chooseFiles) {
            session.holdForFileSelection(true);
        }
        try {
            if (chooseFiles) {
                startAfterChoosingFiles(session);
            } else {
                session.start();
            }
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException e) {
                // the JVM is already shutting down
            }
            if (recordDht != null) {
                recordDht.close();
            }
        }
        if (session.isComplete() && link != null && link.contentKey() != null) {
            Path downloaded = Path.of(config.getDownloadDirectory()).resolve(session.getName());
            Path stateFile = Path.of(config.getStateDirectory(), session.getTorrentFile().infoHashHex() + ".state");
            byte[] contentKey = link.contentKey();
            Decrypted result = decryptWithRepair(
                    () -> com.example.jtorrent.share.PrivateShareFiles.decrypt(downloaded, contentKey,
                            Path.of(config.getDownloadDirectory())),
                    failure -> com.example.jtorrent.share.ShareReceiver.scheduleRepair(session.getTorrentFile(),
                            downloaded, failure, stateFile, () -> { }),
                    () -> {
                        session.start(); // starts from the pieces that are still good
                        return session.isComplete();
                    }, err);
            if (result.downloadIncomplete()) {
                err.println("Download did not complete.");
                return 1;
            }
            com.example.jtorrent.share.ShareReceiver.Outcome outcome = result.outcome();
            if (outcome.error() != null) {
                err.println("Error: the download finished but could not be decrypted: " + outcome.error()
                        + ". Check that the whole link was copied.");
                return 1;
            }
            com.example.jtorrent.share.ShareReceiver.discard(Path.of(config.getDownloadDirectory())
                    .resolve(session.getName()));
            out.println("Download complete: " + outcome.path());
            return 0;
        }
        if (session.isComplete()) {
            out.println("Download complete: " + session.getName() + " -> " + config.getDownloadDirectory());
            return 0;
        }
        err.println("Download did not complete.");
        return 1;
    }

    /** What decrypting a received private share, and fetching a bad piece again, came to. */
    record Decrypted(com.example.jtorrent.share.ShareReceiver.Outcome outcome, boolean downloadIncomplete) {
    }

    /** Decrypts the downloaded share. */
    interface Decryptor {
        Path decrypt() throws java.io.IOException;
    }

    /** Finds out whether a piece on this computer went bad and, if so, makes the session fetch it again. */
    interface Repairer {
        boolean schedule(com.example.jtorrent.share.PrivateCipher.AuthenticationException failure)
                throws java.io.IOException;
    }

    /** Runs the session again; true when the download is complete afterwards. */
    interface Refetch {
        boolean completes() throws Exception;
    }

    /**
     * Decrypt a downloaded private share. A chunk that will not decrypt may come from a piece that went bad on this
     * computer: it is fetched again and the decryption tried once more, at most MAX_REPAIRS times.
     */
    static Decrypted decryptWithRepair(Decryptor decryptor, Repairer repairer, Refetch refetch,
            java.io.PrintStream err) throws Exception {
        for (int repairs = 0;; repairs++) {
            try {
                return new Decrypted(new com.example.jtorrent.share.ShareReceiver.Outcome(decryptor.decrypt(), null),
                        false);
            } catch (com.example.jtorrent.share.PrivateCipher.AuthenticationException e) {
                if (repairs < com.example.jtorrent.share.ShareReceiver.MAX_REPAIRS && repairer.schedule(e)) {
                    err.println("A piece of the download went bad on this computer; fetching it again...");
                    if (!refetch.completes()) {
                        return new Decrypted(null, true);
                    }
                    continue;
                }
                return new Decrypted(new com.example.jtorrent.share.ShareReceiver.Outcome(null, e.getMessage()), false);
            } catch (java.io.IOException | RuntimeException e) {
                return new Decrypted(new com.example.jtorrent.share.ShareReceiver.Outcome(null, e.getMessage()), false);
            }
        }
    }

    private static final java.util.regex.Pattern HASH = java.util.regex.Pattern.compile("(?i)[0-9a-f]{40}");

    /** Download for a fixed time and print how it went: peers, rates, and what happened when. */
    private int bench(Invocation invocation) throws Exception {
        String seconds = option(invocation, "--seconds");
        int duration = seconds == null ? 120 : Integer.parseInt(seconds);
        if (duration < 5) {
            err.println("Error: --seconds is at least 5");
            return 2;
        }
        String input = invocation.positionals().get(0);
        ConfigStore store = new ConfigStore(LaunchOptions.configFile(invocation.options()));
        Config config = store.load();
        LaunchOptions.apply(config, invocation.options());
        config.setSeedAfterComplete(false);
        LoggingSettings.apply(config);
        String csv = option(invocation, "--csv");
        String timeline = option(invocation, "--timeline");
        return com.example.jtorrent.perf.Bench.run(config, input, duration, out, err,
                csv == null ? null : Path.of(csv), timeline == null ? null : Path.of(timeline));
    }

    /** Play a file: of a link, of a download this node has, or on this computer. */
    private int play(Invocation invocation) throws Exception {
        String input = invocation.positionals().get(0);
        String fileOption = option(invocation, "--file");
        int chosen = fileOption == null ? 0 : Integer.parseInt(fileOption);
        AppServices services = AppServices.open(LaunchOptions.configFile(invocation.options()), invocation.options());
        com.example.jtorrent.player.PlayerService player = services.player();
        try {
            LoggingSettings.apply(services.config());
            Path local = Path.of(input);
            if (Files.isRegularFile(local) && !input.toLowerCase(java.util.Locale.ROOT).endsWith(".torrent")) {
                player.playFile(local, 0);
            } else {
                String hash = playableHash(services, input);
                if (hash == null) {
                    return 1;
                }
                TorrentSession session = waitForMetadata(services, hash);
                if (session == null) {
                    return 1;
                }
                int index = playIndex(session, chosen);
                if (index < 0) {
                    return 1;
                }
                out.println("The download " + hash + " goes on while it plays; play it again later with: play " + hash);
                player.play(hash, index, 0);
            }
            Map<String, Object> first = player.snapshot();
            out.println("Playing " + first.get("file") + " with " + first.get("backend"));
            if (!java.util.Objects.toString(first.get("note"), "").isEmpty()) {
                err.println(first.get("note"));
            }
            return watchPlayback(player);
        } catch (com.example.jtorrent.player.PlayerException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        } finally {
            player.stop();
            services.shutdown();
        }
    }

    private int room(Invocation invocation) throws Exception {
        String action = invocation.positionals().get(0);
        if (action.equals("leave")) {
            return leaveRoom(invocation);
        }
        AppServices services = AppServices.open(LaunchOptions.configFile(invocation.options()), invocation.options());
        com.example.jtorrent.room.Room room = null;
        try {
            LoggingSettings.apply(services.config());
            com.example.jtorrent.room.RoomService rooms = services.rooms();
            String as = option(invocation, "--as");
            if (action.equals("create")) {
                room = rooms.create(option(invocation, "--name"), as);
                out.println("Room \"" + room.name() + "\" is open. Send one of these links to the people to invite:");
                out.println("  " + room.link().peerNexus());
                out.println("  " + room.link().https());
            } else {
                room = rooms.join(invocation.positionals().get(1), as);
                out.println("Joined \"" + room.name() + "\" with " + room.members().size() + " member(s).");
            }
            if (action.equals("say")) {
                room.say(invocation.positionals().get(2));
                return 0;
            }
            return chat(room);
        } catch (com.example.jtorrent.room.RoomException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        } finally {
            if (room != null) {
                room.leave();
            }
            services.shutdown();
        }
    }

    /** Ask the running program (over its REST API on this computer) to leave a room. */
    private int leaveRoom(Invocation invocation) throws Exception {
        String given = invocation.positionals().get(1);
        String id;
        try {
            id = com.example.jtorrent.room.RoomLink.parse(given).idText();
        } catch (RuntimeException notALink) {
            id = given.strip();
        }
        com.example.jtorrent.config.Config config = new com.example.jtorrent.config.ConfigStore(
                LaunchOptions.configFile(invocation.options())).load();
        LaunchOptions.apply(config, invocation.options());
        String password = config.getWebPassword() != null ? config.getWebPassword() : System.getenv("PEERNEXUS_PASSWORD");
        if (password == null) {
            err.println("Error: the program asks for its web password: give --password <text> or set PEERNEXUS_PASSWORD");
            return 1;
        }
        int port = config.getWebPort();
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                        "http://127.0.0.1:" + port + "/api/rooms/" + java.net.URLEncoder.encode(id,
                                java.nio.charset.StandardCharsets.UTF_8)))
                .header("Authorization", "Basic " + java.util.Base64.getEncoder().encodeToString(
                        ("admin:" + password).getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .timeout(java.time.Duration.ofSeconds(10)).DELETE().build();
        try {
            java.net.http.HttpResponse<String> response = java.net.http.HttpClient.newHttpClient()
                    .send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 == 2) {
                out.println("Left the room " + id);
                return 0;
            }
            if (response.statusCode() == 401) {
                err.println("Error: the program refused the web password");
            } else if (response.statusCode() == 404) {
                err.println("Error: You are not in that room");
            } else {
                err.println("Error: the program answered " + response.statusCode());
            }
            return 1;
        } catch (java.io.IOException e) {
            err.println("Error: No running PeerNexus answered on port " + port + " (start it with: serve)");
            return 1;
        }
    }

    /** Show what happens in a room and send each line typed; /leave or the end of the input leaves. */
    int chat(com.example.jtorrent.room.Room room) throws java.io.IOException {
        java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
        room.addListener(event -> {
            switch (event) {
                case com.example.jtorrent.room.RoomEvent.Chat chat ->
                    out.println("[" + chat.from().name() + "] " + chat.text());
                case com.example.jtorrent.room.RoomEvent.Reaction reaction ->
                    out.println("* " + reaction.from().name() + " reacts " + reaction.emoji());
                case com.example.jtorrent.room.RoomEvent.MemberJoined joined ->
                    out.println("* " + joined.member().name() + " joined");
                case com.example.jtorrent.room.RoomEvent.MemberLeft left ->
                    out.println("* " + left.member().name() + " left (" + left.reason() + ")");
                case com.example.jtorrent.room.RoomEvent.PresenceChanged changed ->
                    out.println("* " + changed.member().name() + (changed.member().present() ? " is back" : " went away"));
                case com.example.jtorrent.room.RoomEvent.HostChanged changed ->
                    out.println("* " + changed.host().name() + " is the host now");
                case com.example.jtorrent.room.RoomEvent.HostOffer offer -> {
                    if (offer.state().equals("offered")) {
                        out.println("* the host asks you to take over the room: /accept or /decline");
                    } else {
                        out.println("* the handover to " + offer.member().name() + " was " + offer.state()
                                + (offer.text() == null ? "" : ": " + offer.text()));
                    }
                }
                case com.example.jtorrent.room.RoomEvent.LockChanged changed ->
                    out.println(changed.locked() ? "* the host locked the room" : "* the room is open again");
                case com.example.jtorrent.room.RoomEvent.Reconnecting reconnecting ->
                    out.println("* connection to the host lost, trying again");
                case com.example.jtorrent.room.RoomEvent.Reconnected reconnected -> out.println("* connected");
                case com.example.jtorrent.room.RoomEvent.Notice notice -> err.println("! " + notice.text());
                case com.example.jtorrent.room.RoomEvent.Closed ended -> closed.countDown();
                case com.example.jtorrent.room.RoomEvent.CallMoved moved -> {
                    // the command line takes no part in calls
                }
                case com.example.jtorrent.room.RoomEvent.Message other -> {
                    // messages of other features are shown by those features
                }
            }
        });
        out.println("Type a message and press Enter. /react <emoji>, /members, /link, /leave (or Ctrl+D) to leave.");
        java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
        String line;
        while (!room.isClosed() && (line = reader.readLine()) != null) {
            line = line.strip();
            if (line.isEmpty()) {
                continue;
            }
            try {
                if (line.equals("/leave")) {
                    break;
                } else if (line.startsWith("/react ")) {
                    room.react(line.substring("/react ".length()));
                } else if (line.equals("/members")) {
                    for (com.example.jtorrent.room.RoomMember member : room.members()) {
                        out.println("  " + member.name() + (member.host() ? " (host)" : "") + (member.present() ? "" : " (away)"));
                    }
                } else if (line.equals("/accept") || line.equals("/decline")) {
                    room.answerOffer(line.equals("/accept"));
                } else if (line.equals("/link")) {
                    out.println(room.link().peerNexus());
                } else {
                    room.say(line);
                }
            } catch (com.example.jtorrent.room.RoomException e) {
                err.println("! " + e.getMessage());
            }
        }
        return 0;
    }

    /** Add what the user named (a link, a magnet, a torrent file) or find the download with that hash. */
    private String playableHash(AppServices services, String input) throws Exception {
        com.example.jtorrent.core.TorrentSessionManager sessions = services.sessions();
        String hash;
        if (HASH.matcher(input).matches()) {
            hash = input.toLowerCase(java.util.Locale.ROOT);
            if (sessions.getSession(hash) == null) {
                err.println("Error: this node has no download " + hash + " (in " + services.config().getStateDirectory()
                        + "). Give a link or a .torrent file to play it.");
                return null;
            }
        } else if (input.toLowerCase(java.util.Locale.ROOT).endsWith(".torrent")) {
            if (!Files.isRegularFile(Path.of(input))) {
                err.println("Error: Torrent file not found: " + input);
                return null;
            }
            hash = sessions.addTorrent(input, services.config().getDownloadDirectory());
        } else {
            try {
                hash = new com.example.jtorrent.share.ShareReceiver(sessions).add(input,
                        Path.of(services.config().getDownloadDirectory()), false);
            } catch (com.example.jtorrent.share.ShareLinkException e) {
                err.println("Error: " + e.getMessage() + ". Give a peernexus:// link, a magnet link, a download's hash, "
                        + "a .torrent file or a file on this computer.");
                return null;
            }
        }
        if (!sessions.getSession(hash).isRunning()) {
            sessions.startTorrent(hash);
        }
        return hash;
    }

    private TorrentSession waitForMetadata(AppServices services, String hash) throws InterruptedException {
        TorrentSession session = services.sessions().getSession(hash);
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(180);
        boolean told = false;
        while (session.getTorrentFile() == null) {
            if (System.nanoTime() > deadline) {
                err.println("Error: the file list did not arrive in 3 minutes: no one is sharing this, or no one can be reached");
                return null;
            }
            if (!told) {
                out.println("Fetching the file list...");
                told = true;
            }
            Thread.sleep(250);
        }
        return session;
    }

    /** The file to play: the one asked for, or the biggest video or audio file (the first file of a private share). */
    int playIndex(TorrentSession session, int chosen) {
        List<com.example.jtorrent.parser.FileEntry> files = session.getTorrentFile().files();
        if (session.shareKey() != null) {
            return chosen == 0 ? 1 : chosen; // a private share's files are numbered from 1
        }
        int count = Math.max(1, files.size());
        if (chosen > 0) {
            if (chosen > count) {
                err.println("Error: this download has " + count + " files");
                return -1;
            }
            return chosen - 1;
        }
        int best = -1;
        for (int i = 0; i < files.size(); i++) {
            String path = String.join("/", files.get(i).pathComponents());
            if (com.example.jtorrent.player.PlayableFiles.isPlayable(path)
                    && (best < 0 || files.get(i).length() > files.get(best).length())) {
                best = i;
            }
        }
        if (files.isEmpty()) {
            return 0;
        }
        if (best < 0) {
            err.println("Error: there is no video or audio file in this download. Its files:");
            for (int i = 0; i < files.size(); i++) {
                err.println("  " + (i + 1) + "  " + String.join("/", files.get(i).pathComponents()));
            }
            return -1;
        }
        return best;
    }

    /** Print what the player does until the file ends, the player is closed or the person presses Ctrl+C. */
    int watchPlayback(com.example.jtorrent.player.PlayerService player) throws InterruptedException {
        boolean wasBuffering = false;
        while (true) {
            Map<String, Object> snapshot = player.snapshot();
            String state = String.valueOf(snapshot.get("state"));
            boolean buffering = Boolean.TRUE.equals(snapshot.get("buffering"));
            if (buffering && !wasBuffering) {
                out.println("Buffering " + snapshot.get("bufferPercent") + "%");
            } else if (!buffering && wasBuffering) {
                out.println("Playing again");
            }
            wasBuffering = buffering;
            if (state.equals("ended")) {
                out.println("The end of the file.");
                return 0;
            }
            if (state.equals("failed") || state.equals("idle")) {
                String error = java.util.Objects.toString(snapshot.get("error"), "");
                if (error.isBlank() || error.startsWith("mpv stopped") || error.startsWith("mpv closed")) {
                    return 0; // the person closed the player
                }
                err.println("Error: " + error);
                return 1;
            }
            Thread.sleep(500);
        }
    }

    /** List the shares this node has made. */
    private int shares(Invocation invocation) throws Exception {
        AppServices services = AppServices.open(LaunchOptions.configFile(invocation.options()),
                invocation.options());
        try {
            LoggingSettings.apply(services.config());
            com.example.jtorrent.share.ShareService shares = services.shares();
            java.util.List<Object> all = new java.util.ArrayList<>();
            for (com.example.jtorrent.share.Share share : shares.shares()) {
                all.add(shares.info(share.infoHash()).toJson());
            }
            if (invocation.options().contains("--json")) {
                out.println(com.example.jtorrent.util.Json.write(all));
            } else if (all.isEmpty()) {
                out.println("Nothing is shared. Share a file or folder with: share <file-or-folder>");
            } else {
                for (com.example.jtorrent.share.Share share : shares.shares()) {
                    com.example.jtorrent.share.ShareInfo info = shares.info(share.infoHash());
                    out.println(info.name() + "  " + info.status() + "  " + info.totalBytes() + " bytes  "
                            + info.finishedCount() + " finished"
                            + (info.terms().expiresAt() == null ? "" : "  until " + info.terms().expiresAt())
                            + (info.terms().maxCopies() == 0 ? "" : "  at most " + info.terms().maxCopies() + " copies"));
                    out.println("  " + info.path());
                }
            }
            return 0;
        } finally {
            services.shutdown();
        }
    }

    /** Check how this computer is connected and print what to expect. */
    private int doctor(Invocation invocation) throws Exception {
        AppServices services = AppServices.open(LaunchOptions.configFile(invocation.options()),
                invocation.options());
        try {
            LoggingSettings.apply(services.config());
            com.example.jtorrent.net.NetworkReport report = services.networkReport(true);
            if (invocation.options().contains("--json")) {
                out.println(com.example.jtorrent.util.Json.write(report.toJson()));
            } else {
                out.print(report.toText());
            }
            String target = option(invocation, "--report");
            if (target != null) {
                Path file = Path.of(target);
                com.example.jtorrent.net.DoctorBundle.write(file, report, services.config(),
                        services.config().getLogFile() == null || services.config().getLogFile().isBlank() ? null
                                : Path.of(services.config().getLogFile()), System.getProperty("user.home"));
                err.println("Report written to " + file.toAbsolutePath()
                        + " (links, keys, passwords, address ends, node ids and your home folder are removed)");
            }
            return 0;
        } finally {
            services.shutdown();
        }
    }

    /** Share a file or folder and serve it until interrupted. */
    private int share(Invocation invocation) throws Exception {
        Path path = Path.of(invocation.positionals().get(0));
        if (!Files.exists(path)) {
            err.println("Error: Nothing to share at " + path);
            return 1;
        }
        AppServices services = AppServices.open(LaunchOptions.configFile(invocation.options()),
                invocation.options());
        try {
            LoggingSettings.apply(services.config());
            com.example.jtorrent.share.ShareService shares = services.shares();
            com.example.jtorrent.share.ShareJob job = shares.createShare(path,
                    invocation.options().contains("--private") ? com.example.jtorrent.share.ShareOptions.encrypted()
                            : com.example.jtorrent.share.ShareOptions.defaults(), null);
            com.example.jtorrent.share.Share share;
            try {
                share = job.result().get();
            } catch (java.util.concurrent.ExecutionException e) {
                err.println("Error: " + (e.getCause() == null ? e.getMessage() : e.getCause().getMessage()));
                return 1;
            }
            com.example.jtorrent.identity.NodeIdentity me = new com.example.jtorrent.identity.IdentityStore(
                    Path.of(services.config().getStateDirectory())).loadOrCreate();
            com.example.jtorrent.share.ShareService.Links links = shares.linksFor(share, me, services.linkRelays(),
                    services.linkAddresses());
            out.println("Sharing " + path.getFileName() + " (" + share.totalBytes() + " bytes)");
            out.println("Link: " + links.peerNexus());
            if (links.https() != null) {
                out.println("Web link: " + links.https());
            }
            services.relayAdvice().ifPresent(out::println);
            out.println("Keep this running while the other side downloads. Press Ctrl+C to stop.");
            out.flush();
            java.util.concurrent.CountDownLatch stop = new java.util.concurrent.CountDownLatch(1);
            Thread hook = new Thread(stop::countDown, "share-stop");
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                stop.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException e) {
                    // the JVM is already shutting down
                }
            }
            return 0;
        } finally {
            services.shutdown();
        }
    }

    /**
     * The relay and punched paths to a link's sender. The link's relays are tried first and, when they are gone, the
     * sender's record in the DHT names the relays it is at now. None when the link names no relay and there is no DHT
     * to ask (the link's addresses are tried).
     */
    /** The DHT node that looks up a sender's record: only {@code get} needs one, and only when the DHT is on. */
    static com.example.jtorrent.dht.DhtNode recordDhtFor(boolean get, Config config) {
        return get ? com.example.jtorrent.share.RecordLookup.open(config) : null;
    }

    static com.example.jtorrent.share.SenderPaths pathsTo(com.example.jtorrent.share.ShareLink link,
            Config config, TorrentSession session, com.example.jtorrent.dht.DhtNode recordDht)
            throws java.io.IOException {
        java.util.List<com.example.jtorrent.relay.RelayEndpoint> relays =
                com.example.jtorrent.share.ShareReceiver.relaysOf(link);
        if (relays.isEmpty() && recordDht == null) {
            return null;
        }
        com.example.jtorrent.identity.NodeIdentity me = new com.example.jtorrent.identity.IdentityStore(
                Path.of(config.getStateDirectory())).loadOrCreate();
        com.example.jtorrent.share.SenderLocator locator = new com.example.jtorrent.share.SenderLocator(recordDht,
                java.time.Duration.ofSeconds(15));
        java.util.concurrent.atomic.AtomicReference<com.example.jtorrent.holepunch.PunchService> punch =
                new java.util.concurrent.atomic.AtomicReference<>();
        return com.example.jtorrent.share.SenderPaths.through(link.nodeId(), relays, locator, () -> punch.updateAndGet(
                current -> current != null ? current : com.example.jtorrent.holepunch.PunchServices.create(
                        config.getTransport(), session::sharedUdpPort,
                        () -> config.getPort() > 0 ? config.getPort() : 6881, relays,
                        com.example.jtorrent.holepunch.CandidateGatherer::interfaceAddresses)));
    }

    /** Run the session, show the file list once it is known, read the choice and let the download go on. */
    private void startAfterChoosingFiles(TorrentSession session) throws Exception {
        java.util.concurrent.atomic.AtomicReference<Exception> failure = new java.util.concurrent.atomic.AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                session.start();
            } catch (Exception e) {
                failure.set(e);
            }
        }, "get-session");
        worker.start();
        while (worker.isAlive() && !session.isAwaitingFileSelection()) {
            Thread.sleep(50);
        }
        if (session.isAwaitingFileSelection()) {
            List<String> paths = new java.util.ArrayList<>();
            List<Long> sizes = new java.util.ArrayList<>();
            List<Integer> indexes = new java.util.ArrayList<>();
            List<com.example.jtorrent.parser.FileEntry> files = session.getTorrentFile().files();
            for (int i = 0; i < files.size(); i++) {
                if (!files.get(i).isPadding()) {
                    paths.add(files.get(i).path());
                    sizes.add(files.get(i).length());
                    indexes.add(i);
                }
            }
            out.println(session.getTorrentFile().name() + ":");
            FileChoice.describe(paths, sizes).forEach(out::println);
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            while (true) {
                out.print("Files to download (for example 1,3-4; Enter for all): ");
                out.flush();
                String line = reader.readLine();
                if (line == null) {
                    session.stop();
                    worker.join();
                    throw new IllegalStateException(
                            "No choice was given on standard input; run without --files to get every file");
                }
                try {
                    java.util.BitSet chosen = FileChoice.parse(line, paths.size());
                    for (int i = 0; i < paths.size(); i++) {
                        if (!chosen.get(i)) {
                            session.setFilePriority(indexes.get(i), com.example.jtorrent.storage.FilePriority.SKIP);
                        }
                    }
                    session.confirmFileSelection();
                    break;
                } catch (IllegalArgumentException e) {
                    out.println(e.getMessage());
                }
            }
        }
        worker.join();
        if (failure.get() != null) {
            throw failure.get();
        }
    }

    private int create(Invocation invocation) {
        File source = new File(invocation.positionals().get(0));
        File output = new File(invocation.positionals().get(1));
        if (!source.exists()) {
            err.println("Error: Source does not exist: " + source);
            return 1;
        }
        boolean force = invocation.options().contains("-f") || invocation.options().contains("--force");
        if (output.exists() && !force) {
            err.println("Error: Output file already exists: " + output + " (use -f to overwrite)");
            return 1;
        }
        TorrentCreator.Builder builder = new TorrentCreator.Builder();
        if (invocation.positionals().size() > 2) {
            builder.addTracker(invocation.positionals().get(2));
        }
        List<String> options = invocation.options();
        for (int i = 0; i < options.size() - 1; i++) {
            if (options.get(i).equals("--add-tracker")) {
                builder.addTracker(options.get(i + 1));
            }
        }
        String comment = option(invocation, "--comment");
        if (comment != null) {
            builder.setComment(comment);
        }
        String pieceSize = option(invocation, "--piece-size");
        if (pieceSize != null) {
            builder.setPieceSize(Integer.parseInt(pieceSize));
        }
        if (options.contains("--private")) {
            builder.setPrivate(true);
        }
        try {
            builder.build().createTorrent(source.toPath(), output.toPath(), null);
            byte[] infoHash = TorrentCreator.calculateInfoHash(output.toPath());
            out.println("Torrent created: " + output.getAbsolutePath());
            out.println("Info Hash: " + FormatUtils.bytesToHex(infoHash).toUpperCase());
            return 0;
        } catch (IOException e) {
            err.println("Failed to create torrent: " + e.getMessage());
            return 1;
        }
    }

    /** Make a new web password, show it once, keep only its hash. Needs the settings file, so it is local only. */
    private int resetPassword(Invocation invocation) throws Exception {
        ConfigStore store = new ConfigStore(LaunchOptions.configFile(invocation.options()));
        Config config;
        try {
            config = store.load();
        } catch (java.io.IOException e) {
            err.println("Error: the settings file cannot be read, so it was left alone: " + e.getMessage());
            return 1;
        }
        String password = com.example.jtorrent.web.WebCredentials.generatePassword();
        config.setWebPassword(null);
        config.setWebPasswordHash(com.example.jtorrent.web.WebCredentials.hash(password));
        store.save(config);
        out.println("The new web password (the user name is admin). It is shown only now; only a hash is kept:");
        out.println();
        out.println("    " + password);
        out.println();
        out.println("Restart the program for it to take effect.");
        return 0;
    }

    private int identity(Invocation invocation) throws Exception {
        Config config = new ConfigStore(LaunchOptions.configFile(invocation.options())).load();
        IdentityStore store = new IdentityStore(Path.of(config.getStateDirectory()));
        try {
            NodeIdentity identity = invocation.options().contains("--reset-identity") ? store.reset()
                    : store.loadOrCreate();
            out.println(identity.nodeIdText());
            return 0;
        } catch (IdentityCorruptedException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
    }

    private int validate(String path) {
        File file = new File(path);
        if (!file.isFile()) {
            err.println("Error: File not found: " + path);
            return 1;
        }
        try {
            TorrentFile torrent = TorrentFile.parse(file);
            out.println("Info Hash: " + torrent.infoHashHex());
            out.println("Name: " + torrent.name());
            out.println("Total Size: " + FormatUtils.formatSize(torrent.totalLength()));
            out.println("Piece Length: " + FormatUtils.formatSize(torrent.pieceLength()));
            out.println("Piece Count: " + torrent.pieceCount());
            out.println("Type: " + (torrent.isSingleFile() ? "Single File" : "Multi-File"));
            out.println("Private: " + (torrent.isPrivate() ? "yes" : "no"));
            if (torrent.primaryAnnounce() != null) {
                out.println("Tracker: " + torrent.primaryAnnounce());
            }
            for (URI uri : torrent.announceList()) {
                out.println("Tracker: " + uri);
            }
            for (FileEntry entry : torrent.files()) {
                if (entry.isPadding()) {
                    continue;
                }
                out.println("File: " + entry.path() + " (" + FormatUtils.formatSize(entry.length()) + ")");
            }
            out.println("Validation: OK");
            return 0;
        } catch (IOException | BencodeException e) {
            err.println("Invalid torrent: " + e.getMessage());
            return 1;
        }
    }

    private int dump(Invocation invocation) throws Exception {
        Config config = new ConfigStore(LaunchOptions.configFile(invocation.options())).load();
        String dir = option(invocation, "--output", "-o");
        Path file = DiagnosticReport.write(Path.of(dir == null ? "diagnostics" : dir), "cli", null, config,
                PerformanceMetrics.shared(), config.getLogFile() == null || config.getLogFile().isBlank() ? null
                        : Path.of(config.getLogFile()));
        out.println("Diagnostic dump written to " + file);
        return 0;
    }

    private int announce(Invocation invocation) throws Exception {
        List<String> positionals = invocation.positionals();
        File file = new File(positionals.get(positionals.size() - 1));
        String tracker = option(invocation, "--tracker");
        if (tracker == null) {
            err.println("Error: debug announce requires --tracker <uri>");
            return 2;
        }
        TorrentFile torrent = TorrentFile.parse(file);
        AnnounceRequest request = new AnnounceRequest(torrent.infoHash(), FormatUtils.generatePeerId(), 6881, 0, 0,
                torrent.totalLength(), AnnounceRequest.Event.STARTED);
        try (TrackerClient client = TrackerClient.create(URI.create(tracker))) {
            AnnounceResponse response = client.announce(request);
            if (response.isFailure()) {
                err.println("Tracker returned failure: " + response.failureReason());
                return 1;
            }
            out.println("Interval: " + response.interval() + " seconds");
            out.println("Seeders: " + response.seeders());
            out.println("Leechers: " + response.leechers());
            out.println("Peers: " + response.peers().size());
            for (PeerEndpoint peer : response.peers()) {
                out.println("  " + peer);
            }
            return 0;
        } catch (TrackerException e) {
            err.println("Tracker error: " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException invalid) {
            err.println("Invalid tracker address. Use an HTTP, HTTPS or UDP tracker");
            return 1;
        }
    }

    /**
     * The usage text.
     *
     * @return usage
     */
    public static String usage() {
        return String.join("\n",
                "Usage: java -jar peernexus.jar [command] [options]",
                "",
                "Commands:",
                "  (none), serve, headless          Start the server: REST API, WebSocket, streaming and the browser interface",
                "  relay [options]                  Run a relay for other nodes to be reached through (see below)",
                "  download <torrent> [output-dir]  Download a .torrent file and exit when it is complete",
                "  magnet <uri> [output-dir]        Download from a magnet link",
                "  get <link> [output-dir] [--files] Download a share link (peernexus://, https:// or magnet:);",
                "                                   --files lists the files first and asks which to get",
                "  bench <torrent|magnet> [--seconds N] [--csv file] [--timeline file]",
                "                                   Download for a fixed time and print peers, rates and a timeline",
                "  play <link|hash|file> [--file N] Play a video or audio file while it downloads (a link, the hash of a",
                "                                   download this node has, a .torrent file, or a file on this computer);",
                "                                   needs mpv for most formats; --file N picks the Nth file (1 is the first)",
                "  room create [--name <room>] [--as <name>]",
                "                                   Open a watch-party room: prints the links to invite people with, then",
                "                                   shows the chat; type to talk, /react <emoji>, /members, /leave",
                "  room join <link> [--as <name>]   Join a room by its peernexus://room/ or https://<relay>/r/ link",
                "  password reset [--config <file>] Make a new random web password: shown once, only its hash is kept",
                "  room say <link> <text>           Join a room, say one thing and leave",
                "  room leave <link|id> [--port <n>] [--password <text>]",
                "                                   Make the running program (serve) leave a room; the password may also",
                "                                   be in PEERNEXUS_PASSWORD",
                "  create <source> <out.torrent> [announce-url]",
                "                                   Create a torrent (--add-tracker, --comment, --piece-size,",
                "                                   --private, -f to overwrite)",
                "  validate-torrent <torrent>       Check a torrent file and print what it contains",
                "  share [--private] <file-or-folder>",
                "                                   Share a file or folder: prints the link to give the recipient and",
                "                                   keeps sharing until you press Ctrl+C; --private shares an encrypted",
                "                                   copy that only someone holding the whole link can read",
                "  doctor [--json] [--report <file.zip>]",
                "                                   Check how this computer can be reached: NAT, addresses, relay,",
                "                                   and whether direct connections or the relay are to be expected;",
                "                                   --report also writes a redacted bundle to attach to a bug report",
                "  shares [--json]                  List what this node shares, with status, limits and recipients",
                "  id [--reset-identity]            Print this node's id (made on first run); --reset-identity",
                "                                   replaces a damaged identity file with a new one",
                "  debug announce <torrent> --tracker <uri>",
                "                                   Send one announce to a tracker and print the answer",
                "  debug dump [--output <dir>]      Write a diagnostic dump (system, config, log tail; no password)",
                "  help, --help, -h                 Show this text",
                "  --version                        Show the version",
                "",
                "Options (serve, download, magnet):",
                "  -c, --config <file>              Config file (default: config.json)",
                "  -o, --output <dir>               Download directory",
                "  --max-upload <KB/s>              Upload limit, 0 = unlimited",
                "  --max-download <KB/s>            Download limit, 0 = unlimited",
                "  --stream-port <port>             Port of the media stream server",
                "  -v, --verbose                    Debug logging",
                "",
                "Options (relay): settings come from a JSON file, then PEERNEXUS_RELAY_* variables, then these:",
                "  -c, --config <file>              Relay settings file (JSON)",
                "  --bind <address>                 Address to listen on (default 0.0.0.0)",
                "  --tcp-port, --udp-port, --http-port <port>",
                "                                   Node connections, address discovery, /healthz and /metrics",
                "                                   (defaults 7700, 7700, 7701)",
                "  --ws-port <port>                 Also serve WebSocket (443 for wss://); off by default",
                "  --tls-keystore <file>            PKCS12 certificate for --ws-port; password in",
                "                                   PEERNEXUS_RELAY_TLS_KEYSTORE_PASSWORD. Without it the port speaks",
                "                                   plain ws:// for a web server in front of it such as Caddy",
                "",
                "Options (serve only):",
                "  --port <port>                    REST API port (default 8080)",
                "  --ws-port <port>                 WebSocket port (default 8081)",
                "  --password <text>                Web password",
                "  --ui-dir <dir>                   Also serve the browser interface from this folder at /",
                "  --bind <address>                 Listen on this address only (127.0.0.1: this computer only)",
                "  --open                           Open the interface in the default browser once it is up",
                "  --download-dir <dir>             Same as --output");
    }
}
