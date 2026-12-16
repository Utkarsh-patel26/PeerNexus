package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Every way of starting a server refuses to listen beyond this computer with no password. */
@Timeout(60)
class ServerNeedsPasswordTest {

    @TempDir
    Path dir;

    private static Config freePorts() {
        Config config = new Config();
        config.setWebPort(0);
        config.setWebSocketPort(0);
        config.setStreamPort(0);
        return config;
    }

    @Test
    void theWebServerWithNoPasswordRefusesToListenOnEveryAddress() {
        WebServer server = new WebServer(freePorts(), mock(RestRouter.class), new AuthManager(""));

        assertThatThrownBy(server::start).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without a password").hasMessageContaining("--bind 127.0.0.1");
    }

    @Test
    void itRefusesAnAddressOfTheNetworkToo() {
        WebServer server = new WebServer(freePorts(), mock(RestRouter.class), new AuthManager(""));
        server.setBindAddress("0.0.0.0");

        assertThatThrownBy(server::start).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void withNoPasswordItListensOnLoopbackOnly() throws Exception {
        WebServer server = new WebServer(freePorts(), mock(RestRouter.class), new AuthManager(""));
        server.setBindAddress("127.0.0.1");
        try {
            server.start();
            assertThat(server.getPort()).isPositive();
        } finally {
            server.stop();
        }
    }

    @Test
    void withAPasswordItMayListenOnEveryAddress() throws Exception {
        WebServer server = new WebServer(freePorts(), mock(RestRouter.class), new AuthManager("a password"));
        try {
            server.start();
            assertThat(server.getPort()).isPositive();
        } finally {
            server.stop();
        }
    }

    @Test
    void theHeadlessServerStartsNoServerWithoutOneEither() {
        HeadlessServer headless = new HeadlessServer(freePorts(), new ConfigStore(dir.resolve("config.json")));

        assertThatThrownBy(headless::start).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without a password");
        headless.stop();
    }

    @Test
    void theHeadlessServerStartsOnLoopbackWithNoPassword() throws Exception {
        HeadlessServer headless = new HeadlessServer(freePorts(), new ConfigStore(dir.resolve("config.json")), null,
                "127.0.0.1");
        Thread runner = Thread.ofVirtual().start(() -> {
            try {
                headless.start();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        try {
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(30))
                    .until(() -> headless.getWebServer().getPort() > 0);
        } finally {
            headless.stop();
            runner.join(10_000);
        }
    }
}
