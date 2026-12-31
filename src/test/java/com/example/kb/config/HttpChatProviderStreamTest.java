package com.example.kb.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class HttpChatProviderStreamTest {

    @Test
    void streamsSseContentDeltasIncrementally() throws Exception {
        List<String> deltas = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (!requestBody.contains("\"stream\":true")) {
                byte[] error = "{\"error\":\"expected stream\"}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(400, error.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(error);
                }
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write("data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"answer\\\":\\\"你好\"}}]}\n\n"
                        .getBytes(StandardCharsets.UTF_8));
                os.flush();
                os.write("data: {\"choices\":[{\"delta\":{\"content\":\"世界\\\"}\"}}]}\n\n"
                        .getBytes(StandardCharsets.UTF_8));
                os.flush();
                os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        });
        server.start();
        try {
            KbProperties.ModelProps props = new KbProperties.ModelProps();
            props.setProvider("remote");
            props.setName("test-model");
            props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            props.setTimeout(Duration.ofSeconds(5));
            HttpChatProvider provider = new HttpChatProvider(props, new HttpModelClient(Duration.ofSeconds(2)));
            provider.stream(new GenerationProvider.Request("sys", "user", 0.1), deltas::add, () -> false);
            assertThat(String.join("", deltas)).isEqualTo("{\"answer\":\"你好世界\"}");
            assertThat(deltas.size()).isGreaterThanOrEqualTo(2);
        } finally {
            server.stop(0);
        }
    }
}
