package com.example.jtorrent.dht;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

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
            Querier querier, java.util.function.Consumer<java.util.Collection<InetSocketAddress>> onPeers) {
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        for (Contact seed : seeds) {
            add(candidates, ownId, seed);
        }
        Set<InetSocketAddress> peers = new HashSet<>();
        Map<InetSocketAddress, byte[]> tokens = new HashMap<>();
        Map<String, Object> args = new HashMap<>();
        args.put(forPeers ? "info_hash" : "target", target);
        Map<Candidate, CompletableFuture<Map<String, Object>>> inFlight = new LinkedHashMap<>();

        for (int asked = 0; asked < MAX_QUERIES;) {
            List<Candidate> closest = sorted(candidates, target).stream()
                    .filter(c -> c.state != State.FAILED).limit(K).toList();
            for (Candidate candidate : closest) {
                if (inFlight.size() >= ALPHA) {
                    break;
                }
                if (candidate.state == State.NEW) {
                    candidate.state = State.ASKED;
                    asked++;
                    inFlight.put(candidate, querier.query(candidate.contact.address,
                            forPeers ? "get_peers" : "find_node", args));
                }
            }
            if (inFlight.isEmpty()) {
                break;
            }
            // each future carries its own timeout, so this cannot wait forever
            CompletableFuture.anyOf(inFlight.values().toArray(new CompletableFuture<?>[0]))
                    .handle((v, t) -> null).join();

            var done = inFlight.entrySet().iterator();
            while (done.hasNext()) {
                var entry = done.next();
                CompletableFuture<Map<String, Object>> future = entry.getValue();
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
                int before = peers.size();
                Set<InetSocketAddress> seen = new HashSet<>(peers);
                absorb(future.join(), candidate, candidates, ownId, peers, tokens);
                if (peers.size() > before) {
                    List<InetSocketAddress> fresh = peers.stream().filter(p -> !seen.contains(p)).toList();
                    onPeers.accept(fresh);
                }
            }
        }

        List<Contact> answered = sorted(candidates, target).stream()
                .filter(c -> c.state == State.ANSWERED).limit(K).map(c -> c.contact).toList();
        return new Result(answered, peers, tokens);
    }

    private static void absorb(Map<String, Object> reply, Candidate from, Map<String, Candidate> candidates,
            byte[] ownId, Set<InetSocketAddress> peers, Map<InetSocketAddress, byte[]> tokens) {
        if (reply.get("token") instanceof byte[] token) {
            tokens.put(from.contact.address, token);
        }
        if (reply.get("values") instanceof List<?> values) {
            for (Object value : values) {
                if (value instanceof byte[] compact && compact.length == 6) {
                    try {
                        byte[] ip = Arrays.copyOfRange(compact, 0, 4);
                        int port = ((compact[4] & 0xFF) << 8) | (compact[5] & 0xFF);
                        peers.add(new InetSocketAddress(java.net.InetAddress.getByAddress(ip), port));
                    } catch (Exception e) {
                        // skip a malformed peer
                    }
                }
            }
        }
        if (reply.get("nodes") instanceof byte[] nodes) {
            CompactNodes.decode4(nodes).forEach(c -> add(candidates, ownId, c));
        }
        if (reply.get("nodes6") instanceof byte[] nodes6) {
            CompactNodes.decode6(nodes6).forEach(c -> add(candidates, ownId, c));
        }
    }

    private static void add(Map<String, Candidate> candidates, byte[] ownId, Contact contact) {
        if (Arrays.equals(contact.id, ownId)) {
            return;
        }
        candidates.putIfAbsent(java.util.HexFormat.of().formatHex(contact.id), new Candidate(contact));
    }

    private static List<Candidate> sorted(Map<String, Candidate> candidates, byte[] target) {
        List<Candidate> list = new ArrayList<>(candidates.values());
        list.sort((a, b) -> RoutingTable.compareDistance(a.contact.id, b.contact.id, target));
        return list;
    }
}
