package com.example.jtorrent.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.config.Config;
import com.example.jtorrent.config.ConfigStore;
import com.example.jtorrent.core.AppServices;
import com.example.jtorrent.util.Json;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** {@code GET /api/network} answers with the report in the usual envelope. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class NetworkEndpointTest {

    @TempDir
    Path tempDir;

    @Test
    @SuppressWarnings("unchecked")
    void theEndpointReturnsTheReportAndTheSecondCallWithinAMinuteIsTheSameAnswer() throws Exception {
        Config config = new Config();
        config.setStateDirectory(tempDir.resolve("state").toString());
        config.setPort(com.example.jtorrent.support.TorrentFixture.freePort());
        config.setDhtEnabled(false);
        config.setUpnpEnabled(false);
        AppServices services = AppServices.create(new ConfigStore(tempDir.resolve("config.json")), config);
        try {
            ManagementController controller = new ManagementController(services);

            Map<String, Object> first = (Map<String, Object>) Json.parse(controller.network(false));
            Map<String, Object> again = (Map<String, Object>) Json.parse(controller.network(false));

            assertThat(first).containsEntry("success", true);
            Map<String, Object> data = (Map<String, Object>) first.get("data");
            assertThat(data).containsKeys("ipv4", "ipv6", "nat", "outcome", "relay", "advice");
            assertThat(data.get("relay")).as("none configured").isNull();
            assertThat(again).isEqualTo(first);
        } finally {
            services.shutdown();
        }
    }
}
