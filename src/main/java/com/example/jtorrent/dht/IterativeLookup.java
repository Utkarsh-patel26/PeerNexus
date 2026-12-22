package com.example.jtorrent.dht;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * Iterative Kademlia lookup (get_peers or find_node) with ALPHA queries in flight at once.
 *
 * <p>Whenever fewer than ALPHA queries are outstanding, the K closest candidates not asked yet are asked; the lookup
 * reacts to whichever answer arrives first (a node that never answers does not hold up the others), merges the nodes it
 * returns, and ends when all of the K closest live candidates have been asked and nothing is outstanding. Peers are
 * passed on the moment an answer carries them.
 */
final class IterativeLookup {

    static final int K = RoutingTable.K;
    static final int ALPHA = 6;
    private static final int MAX_QUERIES = 2000;
    private static final int MAX_CANDIDATES = 4096;
    private static final int MAX_PEERS = 4096;

    /** Sends one KRPC query. */
    @FunctionalInterface
    interface Querier {
        CompletableFuture<Map<String, Object>> query(InetSocketAddress to, String method,
                Map<String, Object> args);
    }

    /** What a lookup learned. */
    record Result(List<Contact> closest, Set<InetSocketAddress> peers,
            Map<InetSocketAddress, byte[]> tokens) {
    }

    private enum State { NEW, ASKED, ANSWERED, FAILED }

    private static final class Candidate {
        final Contact contact;
        State state = State.NEW;

        Candidate(Contact contact) {
            this.contact = contact;
        }
    }

    private IterativeLookup() {
    }

    /**
     * Run a lookup.
     *
     * @param ownId    our node id (never queried)
     * @param target   id or info hash to converge on
     * @param forPeers true for get_peers (collects peers and tokens), false for find_node
     * @param seeds    starting contacts
     * @param querier  sends the queries
     * @return the closest nodes that answered, the peers found, and the token of every answering node
     */
    static Result run(byte[] ownId, byte[] target, boolean forPeers, List<Contact> seeds,
            Querier querier) {
        return run(ownId, target, forPeers, seeds, querier, found -> {
        });
    }

    /**
     * Run a lookup and pass on peers as answers arrive.
     *
     * @param onPeers receives the peers newly found by each answer, while the lookup is still going
     */
    static Result run(byte[] ownId, byte[] target, boolean forPeers, List<Contact> seeds,
            Querier querier, Consumer<Collection<InetSocketAddress>> onPeers) {
        NavigableMap<byte[], Candidate> candidates = new TreeMap<>((a, b) -> RoutingTable.compareDistance(a, b, target));
        for (Contact seed : seeds) {
            add(candidates, ownId, seed);
        }
        Set<InetSocketAddress> peers = new LinkedHashSet<>();
        Map<InetSocketAddress, byte[]> tokens = new HashMap<>();
        Map<String, Object> args = new HashMap<>();
        args.put(forPeers ? "info_hash" : "target", target);
        Map<Candidate, CompletableFuture<Map<String, Object>>> inFlight = new LinkedHashMap<>();

        String method = forPeers ? "get_peers" : "find_node";
        try {
            for (int asked = 0; !Thread.currentThread().isInterrupted();) {
                int eligible = 0;
                for (Candidate candidate : candidates.values()) {
                    if (inFlight.size() >= ALPHA || asked == MAX_QUERIES) {
                        break;
                    }
                    if (candidate.state == State.FAILED) {
                        continue;
                    }
                    if (++eligible > K) {
                        break;
                    }
                    if (candidate.state == State.NEW) {
                        candidate.state = State.ASKED;
                        asked++;
                        inFlight.put(candidate, querier.query(candidate.contact.address, method, args));
                    }
                }
                if (inFlight.isEmpty()) {
                    break;
                }
                awaitAnswer(inFlight);
                absorbAnswers(inFlight, candidates, ownId, peers, tokens, onPeers);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            inFlight.values().forEach(future -> future.cancel(false));
        }

        List<Contact> answered = candidates.values().stream()
                .filter(c -> c.state == State.ANSWERED).limit(K).map(c -> c.contact).toList();
        return new Result(answered, peers, tokens);
    }

    private static void awaitAnswer(Map<Candidate, CompletableFuture<Map<String, Object>>> inFlight)
            throws InterruptedException {
        try {
            CompletableFuture.anyOf(inFlight.values().toArray(CompletableFuture<?>[]::new)).get();
        } catch (CancellationException | ExecutionException ignored) {
            // Failed replies are part of lookup convergence.
        }
    }

    private static void absorbAnswers(Map<Candidate, CompletableFuture<Map<String, Object>>> inFlight,
            NavigableMap<byte[], Candidate> candidates, byte[] ownId, Set<InetSocketAddress> peers,
            Map<InetSocketAddress, byte[]> tokens, Consumer<Collection<InetSocketAddress>> onPeers) {
        var done = inFlight.entrySet().iterator();
        while (done.hasNext()) {
            var entry = done.next();
            var future = entry.getValue();
            if (!future.isDone()) {
                continue;
            }
            done.remove();
            Candidate candidate = entry.getKey();
            if (future.isCompletedExceptionally()) {
                candidate.state = State.FAILED;
                continue;
            }
            candidate.state = State.ANSWERED;
            absorb(future.join(), candidate, candidates, ownId, peers, tokens, onPeers);
        }
    }

    private static void absorb(Map<String, Object> reply, Candidate from, NavigableMap<byte[], Candidate> candidates,
            byte[] ownId, Set<InetSocketAddress> peers, Map<InetSocketAddress, byte[]> tokens,
            Consumer<Collection<InetSocketAddress>> onPeers) {
        if (reply.get("token") instanceof byte[] token) {
            tokens.put(from.contact.address, token);
        }
        if (reply.get("values") instanceof List<?> values) {
            List<InetSocketAddress> fresh = new ArrayList<>();
            for (Object value : values) {
                if (peers.size() >= MAX_PEERS) {
                    break;
                }
                InetSocketAddress peer = decodePeer(value);
                if (peer != null && peers.add(peer)) {
                    fresh.add(peer);
                }
            }
            if (!fresh.isEmpty()) {
                onPeers.accept(List.copyOf(fresh));
            }
        }
        if (reply.get("nodes") instanceof byte[] nodes) {
            CompactNodes.decode4(nodes).forEach(c -> add(candidates, ownId, c));
        }
        if (reply.get("nodes6") instanceof byte[] nodes6) {
            CompactNodes.decode6(nodes6).forEach(c -> add(candidates, ownId, c));
        }
    }

    private static InetSocketAddress decodePeer(Object value) {
        if (!(value instanceof byte[] compact) || (compact.length != 6 && compact.length != 18)) {
            return null;
        }
        int addressLength = compact.length - 2;
        int port = ((compact[addressLength] & 0xFF) << 8) | (compact[addressLength + 1] & 0xFF);
        if (port == 0) {
            return null;
        }
        try {
            return new InetSocketAddress(InetAddress.getByAddress(Arrays.copyOf(compact, addressLength)), port);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private static void add(NavigableMap<byte[], Candidate> candidates, byte[] ownId, Contact contact) {
        if (Arrays.equals(contact.id, ownId) || candidates.containsKey(contact.id)) {
            return;
        }
        if (candidates.size() >= MAX_CANDIDATES) {
            var furthest = candidates.descendingMap().entrySet().iterator();
            boolean replaced = false;
            while (furthest.hasNext()) {
                var entry = furthest.next();
                if (candidates.comparator().compare(contact.id, entry.getKey()) >= 0) {
                    return;
                }
                if (entry.getValue().state == State.NEW) {
                    furthest.remove();
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                return;
            }
        }
        candidates.put(contact.id, new Candidate(contact));
    }
}
