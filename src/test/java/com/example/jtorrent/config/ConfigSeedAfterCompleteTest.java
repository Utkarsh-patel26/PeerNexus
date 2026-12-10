package com.example.jtorrent.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ConfigSeedAfterCompleteTest {

    @Test
    void defaultsToTrue() {
        assertThat(new Config().isSeedAfterComplete()).isTrue();
        assertThat(Config.fromJson("{}").isSeedAfterComplete()).isTrue();
    }

    @Test
    void falseIsReadFromJsonAndWrittenBack() {
        Config config = Config.fromJson("{\"seedAfterComplete\": false}");

        assertThat(config.isSeedAfterComplete()).isFalse();
        assertThat(Config.fromJson(config.toJson()).isSeedAfterComplete()).isFalse();
    }

    @Test
    void copyKeepsTheSetting() {
        Config config = new Config();
        config.setSeedAfterComplete(false);

        assertThat(config.copy().isSeedAfterComplete()).isFalse();
    }
}
