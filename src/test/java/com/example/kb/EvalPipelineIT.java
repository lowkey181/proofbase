package com.example.kb;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.kb.common.Json;
import com.example.kb.support.IntegrationTestBase;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * V-11 / E-07：基于共享 {@link IntegrationTestBase} Testcontainers
 * （PostgreSQL+pgvector、Elasticsearch、Neo4j、Redis）的端到端评测流水线。
 */
class EvalPipelineIT extends IntegrationTestBase {

    private static final List<String> SEED_FILES = List.of(
            "policy.md", "manual.pdf", "guide.html", "faq.txt", "metrics.csv", "sales.xlsx",
            "kpi_monthly.xlsx", "scan_lowres.pdf", "injection.md", "graph_entities.md", "graph_relations.md");

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Test
    void evaluationPipelineProducesReport() throws Exception {
        String kbId = createKb("it-eval-" + UUID.randomUUID().toString().substring(0, 8));
        Path seedDir = Path.of("samples", "seed");
        for (String file : SEED_FILES) {
            Map<String, Object> data = data(upload(kbId, seedDir.resolve(file)));
            assertThat(data.get("parseStatus")).as("parse status of " + file).isEqualTo("PARSED");
        }
        Map<String, Object> fake = upload(kbId, seedDir.resolve("fake.pdf"));
        assertThat(fake.get("code")).isEqualTo("INGEST_TYPE_MISMATCH");

        Map<String, Object> build = data(post("/api/builds", Map.of("kbId", kbId)));
        String taskId = String.valueOf(build.get("buildTaskId"));
        String snapshotId = String.valueOf(build.get("snapshotId"));
        Map<String, Object> task = awaitBuild(taskId);
        assertThat(task.get("status")).as("build status: " + task.get("errorMessage")).isEqualTo("SUCCEEDED");

        Map<String, Object> deployment = data(post("/api/deployments", Map.of("kbId", kbId, "snapshotId", snapshotId)));
        assertThat(deployment.get("status")).isEqualTo("ACTIVE");

        Map<String, Object> started = data(post("/api/eval/runs", Map.of("kbId", kbId, "snapshotId", snapshotId)));
        String runId = String.valueOf(started.get("runId"));
        Map<String, Object> run = awaitEvalRun(runId);
        assertThat(run.get("status")).as("eval status").isEqualTo("SUCCEEDED");

        Map<String, Object> report = data(get("/api/eval/runs/" + runId + "/report"));
        Map<String, Object> validation = Json.asMap(report.get("validation"));
        assertThat(validation.get("valid")).as("report template validation: " + validation.get("errors")).isEqualTo(true);
        Map<String, Object> current = Json.asMap(report.get("current"));
        Map<String, Object> gate = Json.asMap(current.get("gate"));
        assertThat(gate.get("passed")).as("eval gate: " + gate.get("reasons")).isEqualTo(true);
        if (Boolean.TRUE.equals(report.get("hasBaseline"))) {
            Map<String, Object> regressionGate = Json.asMap(report.get("regressionGate"));
            assertThat(regressionGate.get("passed")).as("regression gate: " + regressionGate.get("reasons")).isEqualTo(true);
        }

        String markdown = String.valueOf(report.get("markdown"));
        Path reportPath = Path.of(System.getenv().getOrDefault("KB_EVAL_REPORT", "docs/eval-report.md"));
        Path runPath = Path.of(System.getenv().getOrDefault("KB_EVAL_RUN_JSON", "docs/eval-run.json"));
        writeFile(reportPath, markdown);
        writeFile(runPath, Json.toJson(report));
        assertThat(reportPath).exists();
        assertThat(markdown).contains("评测报告").contains("改前").contains("误报条数")
                .contains("性能实测").contains("测试条件");
    }

    private String createKb(String name) throws Exception {
        Map<String, Object> data = data(post("/api/kbs", Map.of("name", name)));
        return String.valueOf(data.get("id"));
    }

    private Map<String, Object> awaitBuild(String taskId) throws Exception {
        long deadline = System.currentTimeMillis() + 180_000L;
        Map<String, Object> task = null;
        while (System.currentTimeMillis() < deadline) {
            task = data(get("/api/builds/" + taskId));
            Object status = task.get("status");
            if ("SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status)) {
                return task;
            }
            Thread.sleep(1000L);
        }
        return task == null ? Map.of() : task;
    }

    private Map<String, Object> awaitEvalRun(String runId) throws Exception {
        long deadline = System.currentTimeMillis() + 300_000L;
        Map<String, Object> run = null;
        while (System.currentTimeMillis() < deadline) {
            run = data(get("/api/eval/runs/" + runId));
            Object status = run.get("status");
            if (!"RUNNING".equals(status) && !"PENDING".equals(status)) {
                return run;
            }
            Thread.sleep(1500L);
        }
        return run == null ? Map.of() : run;
    }

    private Map<String, Object> post(String path, Object body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + path))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "application/json")
                .header("X-User-Id", "alice")
                .POST(HttpRequest.BodyPublishers.ofString(Json.toJson(body), StandardCharsets.UTF_8))
                .build();
        return send(request);
    }

    private Map<String, Object> get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + path))
                .timeout(Duration.ofSeconds(60))
                .header("X-User-Id", "alice")
                .GET()
                .build();
        return send(request);
    }

    private Map<String, Object> upload(String kbId, Path file) throws Exception {
        String boundary = "----kb-it-" + UUID.randomUUID().toString().replace("-", "");
        byte[] content = Files.readAllBytes(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"kbId\"\r\n\r\n" + kbId + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + file.getFileName() + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create(base() + "/api/documents"))
                .timeout(Duration.ofSeconds(120))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-User-Id", "alice")
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                .build();
        return send(request);
    }

    private Map<String, Object> send(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String body = response.body();
        if (body == null || body.isBlank()) {
            return Map.of("code", "HTTP_" + response.statusCode());
        }
        try {
            return Json.toMap(body);
        } catch (RuntimeException e) {
            return Map.of("code", "HTTP_" + response.statusCode(), "message", body);
        }
    }

    private static Map<String, Object> data(Map<String, Object> response) {
        assertThat(response.get("code")).as("response: " + response).isEqualTo("OK");
        return Json.asMap(response.get("data"));
    }

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    private static void writeFile(Path path, String content) throws Exception {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
