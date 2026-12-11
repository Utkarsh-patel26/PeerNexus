package com.example.jtorrent.network;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.network.PortMappingService.Endpoints;
import com.example.jtorrent.network.PortMappingService.Mapping;
import com.example.jtorrent.network.PortMappingService.MappingMethod;
import com.example.jtorrent.network.PortMappingService.MappingResult;
import com.example.jtorrent.network.PortMappingService.Protocol;
import com.example.jtorrent.support.FakeIgdGateway;
import com.example.jtorrent.support.FakePortMapServer;
import com.example.jtorrent.support.ManualPeriodic;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Automatic port mapping against fake gateways on loopback: UPnP IGD first, then NAT-PMP, then PCP, with renewal on the
 * injected runner and deletion on close.
 */
@Timeout(60)
class PortMappingServiceTest {

    private static final List<Mapping> PORTS = List.of(new Mapping(6881, Protocol.TCP),
            new Mapping(6882, Protocol.UDP));

    private final List<AutoCloseable> closeables = new ArrayList<>();
    private final ManualPeriodic runner = new ManualPeriodic();
    private FakeIgdGateway igd;
    private FakePortMapServer natPmp;
    private FakePortMapServer pcp;

    @BeforeEach
    void startGateways() throws Exception {
        igd = track(new FakeIgdGateway());
        natPmp = track(new FakePortMapServer(false));
        pcp = track(new FakePortMapServer(true));
    }

    @AfterEach
    void stop() throws Exception {
        for (int i = closeables.size() - 1; i >= 0; i--) {
            closeables.get(i).close();
        }
    }

    private <T extends AutoCloseable> T track(T closeable) {
        closeables.add(closeable);
        return closeable;
    }

    private static int unusedUdpPort() throws Exception {
        try (DatagramSocket socket = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private Endpoints endpoints(int ssdpPort) throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        return new Endpoints("127.0.0.1", ssdpPort, 300, 2000, () -> Optional.of(loopback), natPmp.port(),
                pcp.port(), 200);
    }

    private PortMappingService service(int ssdpPort) throws Exception {
        return track(new PortMappingService(endpoints(ssdpPort), runner, Duration.ofHours(1)));
    }

    @Test
    void upnpIsTriedFirstAndMapsTheTcpPortAndTheUdpPort() throws Exception {
        PortMappingService service = service(igd.ssdpPort());

        MappingResult result = service.start(PORTS);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.externalPort()).isEqualTo(6881);
        assertThat(igd.calls("AddPortMapping")).extracting(Object::toString).containsExactly(
                "AddPortMapping TCP ext=6881 int=6881 client=127.0.0.1 lease=3600",
                "AddPortMapping UDP ext=6882 int=6882 client=127.0.0.1 lease=3600");
        assertThat(service.getActiveMethod()).contains(MappingMethod.UPNP);
        assertThat(service.getExternalAddress()).contains(InetAddress.getByName("203.0.113.9"));
        assertThat(igd.searches()).hasSize(1);
        assertThat(natPmp.requests()).isEmpty();
        assertThat(pcp.requests()).isEmpty();
    }

    @Test
    void mappingsAreRenewedBeforeTheLeaseRunsOutAndDeletedOnClose() throws Exception {
        PortMappingService service = service(igd.ssdpPort());
        service.start(PORTS);
        assertThat(runner.periods()).as("renewal at half the lease").containsExactly(1_800_000L);

        runner.fire();

        assertThat(igd.calls("AddPortMapping")).extracting(Object::toString).containsExactly(
                "AddPortMapping TCP ext=6881 int=6881 client=127.0.0.1 lease=3600",
                "AddPortMapping UDP ext=6882 int=6882 client=127.0.0.1 lease=3600",
                "AddPortMapping TCP ext=6881 int=6881 client=127.0.0.1 lease=3600",
                "AddPortMapping UDP ext=6882 int=6882 client=127.0.0.1 lease=3600");

        service.close();

        assertThat(igd.calls("DeletePortMapping")).extracting(Object::toString).containsExactly(
                "DeletePortMapping TCP ext=6881 int=null client=null lease=null",
                "DeletePortMapping UDP ext=6882 int=null client=null lease=null");
        assertThat(runner.scheduledCount()).as("renewal cancelled").isZero();
        assertThat(service.getActiveMethod()).isEmpty();
    }

    @Test
    void natPmpIsUsedWhenNoUpnpGatewayAnswers() throws Exception {
        PortMappingService service = service(unusedUdpPort());

        MappingResult result = service.start(PORTS);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(service.getActiveMethod()).contains(MappingMethod.NAT_PMP);
        assertThat(service.getExternalAddress()).contains(InetAddress.getByName("203.0.113.9"));
        assertThat(natPmp.requests()).containsExactly(
                new FakePortMapServer.Request("TCP", 6881, 6881, 3600),
                new FakePortMapServer.Request("UDP", 6882, 6882, 3600));
        assertThat(pcp.requests()).isEmpty();

        runner.fire();
        assertThat(natPmp.requests()).as("renewal repeats both requests").hasSize(4);
        assertThat(natPmp.requests().subList(2, 4)).containsExactly(
                new FakePortMapServer.Request("TCP", 6881, 6881, 3600),
                new FakePortMapServer.Request("UDP", 6882, 6882, 3600));

        service.close();
        assertThat(natPmp.requests().subList(4, natPmp.requests().size())).containsExactlyInAnyOrder(
                new FakePortMapServer.Request("TCP", 6881, 0, 0), new FakePortMapServer.Request("UDP", 6882, 0, 0));
    }

    @Test
    void pcpIsUsedWhenNeitherUpnpNorNatPmpAnswers() throws Exception {
        natPmp.goSilent();
        PortMappingService service = service(unusedUdpPort());

        MappingResult result = service.start(PORTS);

        assertThat(result.success()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.externalPort()).as("the port the server granted, read from the right bytes")
                .isEqualTo(6881);
        assertThat(service.getActiveMethod()).contains(MappingMethod.PCP);
        assertThat(natPmp.requests()).as("NAT-PMP was tried first").isNotEmpty();
        assertThat(pcp.requests()).containsExactly(
                new FakePortMapServer.Request("TCP", 6881, 6881, 3600),
                new FakePortMapServer.Request("UDP", 6882, 6882, 3600));

        service.close();
        assertThat(pcp.requests().subList(2, pcp.requests().size())).containsExactlyInAnyOrder(
                new FakePortMapServer.Request("TCP", 6881, 0, 0), new FakePortMapServer.Request("UDP", 6882, 0, 0));
    }

    @Test
    void aGatewayThatRefusesTheUpnpMappingFallsThroughToNatPmp() throws Exception {
        igd.refuseMappings();
        PortMappingService service = service(igd.ssdpPort());

        MappingResult result = service.start(PORTS);

        assertThat(result.success()).isTrue();
        assertThat(service.getActiveMethod()).contains(MappingMethod.NAT_PMP);
        assertThat(igd.calls("AddPortMapping")).as("UPnP was tried").isNotEmpty();
    }

    @Test
    void whenNothingAnswersTheResultSaysSoAndNothingIsScheduled() throws Exception {
        natPmp.goSilent();
        pcp.goSilent();
        PortMappingService service = service(unusedUdpPort());

        MappingResult result = service.start(PORTS);

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("No port mapping method answered (tried UPnP, NAT-PMP and PCP)");
        assertThat(service.getActiveMethod()).isEmpty();
        assertThat(runner.scheduledCount()).isZero();
        service.close();
        assertThat(igd.calls("DeletePortMapping")).isEmpty();
    }

    @Test
    void withoutAGatewayAddressOnlyUpnpCanBeTried() throws Exception {
        Endpoints noGateway = new Endpoints("127.0.0.1", unusedUdpPort(), 300, 2000, Optional::empty, natPmp.port(),
                pcp.port(), 200);
        PortMappingService service = track(new PortMappingService(noGateway, runner, Duration.ofHours(1)));

        MappingResult result = service.start(PORTS);

        assertThat(result.success()).isFalse();
        assertThat(natPmp.requests()).isEmpty();
        assertThat(pcp.requests()).isEmpty();
    }

    @Test
    void closingTwiceDeletesOnlyOnce() throws Exception {
        PortMappingService service = service(igd.ssdpPort());
        service.start(PORTS);

        service.close();
        service.close();

        assertThat(igd.calls("DeletePortMapping")).hasSize(2);
    }
}
