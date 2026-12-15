package com.example.jtorrent.watchparty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A world of watch-party members that has no real time in it: one virtual clock, a queue of things that happen at a time,
 * a network that delays messages by a random time from a fixed seed, and a clock of each member that is wrong by a fixed
 * amount. A test moves the clock; nothing else does.
 */
final class SimWorld {

    private record Event(long at, long order, Runnable task) {
    }

    private long now;
    private long order;
    private final PriorityQueue<Event> queue = new PriorityQueue<>((a, b) -> a.at != b.at ? Long.compare(a.at, b.at)
            : Long.compare(a.order, b.order));
    private final Random random;
    private final long minDelay;
    private final long maxDelay;
    private final Map<String, Long> lastDelivery = new HashMap<>();
    final List<Node> nodes = new ArrayList<>();
    Node host;

    SimWorld(long seed, long minDelayMillis, long maxDelayMillis) {
        this.random = new Random(seed);
        this.minDelay = minDelayMillis;
        this.maxDelay = maxDelayMillis;
    }

    long now() {
        return now;
    }

    void at(long time, Runnable task) {
        queue.add(new Event(Math.max(time, now), order++, task));
    }

    /** Let the world run for this long. */
    void run(long millis) {
        long end = now + millis;
        while (!queue.isEmpty() && queue.peek().at <= end) {
            Event event = queue.poll();
            now = event.at;
            event.task.run();
        }
        now = end;
    }

    private long delay() {
        return minDelay + (maxDelay > minDelay ? random.nextInt((int) (maxDelay - minDelay + 1)) : 0);
    }

    /** One member: a clock that is off by a fixed amount, a player, a channel, and the party logic. */
    final class Node implements PartyChannel, Scheduler {
        final String name;
        final byte[] id;
        final long skew;
        final FakePlayer player;
        WatchParty party;
        private Receiver receiver;
        private boolean isHost;
        private byte[] hostId;
        final List<String> opened = new ArrayList<>();

        Node(String name, int number, long skew, double playerRateError, boolean host) {
            this.name = name;
            this.id = new byte[32];
            this.id[0] = (byte) number;
            this.skew = skew;
            this.player = new FakePlayer(SimWorld.this::now, playerRateError);
            this.isHost = host;
            nodes.add(this);
            if (host) {
                SimWorld.this.host = this;
            }
        }

        void start(WatchParty.Options options) {
            party = new WatchParty(this, () -> opened.isEmpty() ? null : player, (locator, file) -> {
                opened.add(locator + "#" + file);
            }, this, options.opener(Runnable::run)); // opening is instant here, and happens where the world is
        }

        void makeHost() {
            for (Node node : nodes) {
                node.isHost = node == this;
            }
            SimWorld.this.host = this;
        }

        void announceHost() {
            if (receiver != null) {
                receiver.hostChanged(isHost);
            }
        }

        /** Tell this node that another member is there (the host does this when somebody joins). */
        void announceMember(Node other) {
            if (receiver != null) {
                receiver.memberReady(other.id);
            }
        }

        // ---- the network ----

        private void deliver(Node to, int type, byte[] body, boolean direct) {
            String pair = name + ">" + to.name;
            long arrival = Math.max(now + delay(), lastDelivery.getOrDefault(pair, 0L)); // in order, as on a connection
            lastDelivery.put(pair, arrival);
            SimWorld.this.at(arrival, () -> {
                if (to.receiver != null) {
                    to.receiver.message(id, type, body.clone(), direct);
                }
            });
        }

        @Override
        public boolean isHost() {
            return isHost;
        }

        @Override
        public byte[] myNodeId() {
            return id;
        }

        @Override
        public byte[] hostNodeId() {
            return SimWorld.this.host.id;
        }

        @Override
        public void toAll(int type, byte[] body) {
            for (Node node : nodes) {
                if (node != this) {
                    deliver(node, type, body, false);
                }
            }
        }

        @Override
        public void toHost(int type, byte[] body) {
            deliver(SimWorld.this.host, type, body, true);
        }

        @Override
        public boolean toMember(byte[] nodeId, int type, byte[] body) {
            for (Node node : nodes) {
                if (java.util.Arrays.equals(node.id, nodeId)) {
                    deliver(node, type, body, true);
                    return true;
                }
            }
            return false;
        }

        @Override
        public void setReceiver(Receiver receiver) {
            this.receiver = receiver;
        }

        // ---- the clock ----

        @Override
        public long nowMillis() {
            return now + skew;
        }

        @Override
        public Runnable at(long atMillis, Runnable task) {
            boolean[] cancelled = {false};
            SimWorld.this.at(atMillis - skew, () -> {
                if (!cancelled[0]) {
                    task.run();
                }
            });
            return () -> cancelled[0] = true;
        }

        @Override
        public Runnable every(long periodMillis, Runnable task) {
            boolean[] cancelled = {false};
            Runnable[] next = new Runnable[1];
            next[0] = () -> {
                if (cancelled[0]) {
                    return;
                }
                task.run();
                SimWorld.this.at(now + periodMillis, next[0]);
            };
            SimWorld.this.at(now + periodMillis, next[0]);
            return () -> cancelled[0] = true;
        }
    }

    /** The largest difference between the positions of the players that are open. */
    long spreadMillis() {
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (Node node : nodes) {
            long position = node.player.positionMillis();
            min = Math.min(min, position);
            max = Math.max(max, position);
        }
        return max - min;
    }
}
