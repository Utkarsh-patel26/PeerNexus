import com.example.jtorrent.dht.DhtNode;
import com.example.jtorrent.dht.DhtSettings;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;

/** Verifies normal DHT announce and lookup traffic over both loopback address families. */
class DhtDualStackCheck {
    public static void main(String[] args) throws Exception {
        verify("127.0.0.1", 43820);
        verify("::1", 43821);
    }

    private static DhtSettings localSettings() {
        return DhtSettings.onPort(0).fallbackBootstrap(List.of()).bootstrapBackoffMillis();
    }

    private static void verify(String host, int announced) throws Exception {
        InetAddress loopback = InetAddress.getByName(host);
        byte[] hash = new byte[20];
        hash[0] = (byte) announced;
        try (DhtNode holding = new DhtNode(localSettings());
             DhtNode seed = new DhtNode(localSettings());
             DhtNode finder = new DhtNode(localSettings())) {
            InetSocketAddress router = new InetSocketAddress(loopback, holding.getPort());
            if (!seed.bootstrap(List.of(router)) || !finder.bootstrap(List.of(router))) {
                throw new IllegalStateException("Bootstrap failed for " + host);
            }
            seed.announcePeer(hash, announced);
            InetSocketAddress expected = new InetSocketAddress(loopback, announced);
            List<InetSocketAddress> peers = finder.getPeers(hash);
            if (!peers.equals(List.of(expected))) {
                throw new IllegalStateException(host + " expected " + expected + " but found " + peers);
            }
            System.out.println("Verified DHT announce and peer response on " + host + " for " + expected);
        }
    }
}
