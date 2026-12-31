package com.example.kb.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SourceChangePollerTest {

    @Test
    void blocksLoopbackPrivateAndLinkLocalTargets() {
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://localhost:8080/x")).isTrue();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://127.0.0.1/x")).isTrue();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://10.0.0.5/x")).isTrue();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://192.168.1.10/x")).isTrue();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://169.254.169.254/latest/meta-data")).isTrue();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://[::1]/x")).isTrue();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("http://user:pass@example.com/x")).isTrue();
    }

    @Test
    void allowsPublicHttpTargetsAndIgnoresNonHttpSources() {
        assertThat(SourceChangePoller.isUnsafeExternalUrl("https://8.8.8.8/doc.md")).isFalse();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("file:///tmp/doc.md")).isFalse();
        assertThat(SourceChangePoller.isUnsafeExternalUrl("D://docs//policy.md")).isFalse();
    }
}
