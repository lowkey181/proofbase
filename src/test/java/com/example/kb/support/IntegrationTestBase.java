package com.example.kb.support;

import com.example.kb.KbApplication;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * E-07 集成测试基类：共享 PostgreSQL+pgvector、Elasticsearch、Neo4j 和 Redis 的 Testcontainers，
 * 提供可复用的动态属性注册和存储清理。子类只写自己的测试方法。
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = KbApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTestBase {

    protected static final String STORAGE_ROOT = "target/it-storage";

    @Container
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg16"))
            .withDatabaseName("kb")
            .withUsername("kb")
            .withPassword("kb");

    @Container
    protected static final GenericContainer<?> ELASTICSEARCH = new GenericContainer<>(
            DockerImageName.parse("docker.elastic.co/elasticsearch/elasticsearch:8.17.0"))
            .withExposedPorts(9200)
            .withEnv("discovery.type", "single-node")
            .withEnv("xpack.security.enabled", "false")
            .withEnv("ES_JAVA_OPTS", "-Xms512m -Xmx512m")
            .waitingFor(Wait.forHttp("/_cluster/health").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(4)));

    @Container
    protected static final GenericContainer<?> NEO4J = new GenericContainer<>(DockerImageName.parse("neo4j:5"))
            .withExposedPorts(7687, 7474)
            .withEnv("NEO4J_AUTH", "neo4j/kbneo4j")
            .waitingFor(Wait.forListeningPorts(7687).withStartupTimeout(Duration.ofMinutes(4)));

    @Container
    protected static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7"))
            .withExposedPorts(6379)
            .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(2)));

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("kb.store.pg-url", POSTGRES::getJdbcUrl);
        registry.add("kb.store.pg-username", POSTGRES::getUsername);
        registry.add("kb.store.pg-password", POSTGRES::getPassword);
        registry.add("kb.store.es-url", () -> "http://" + ELASTICSEARCH.getHost() + ":" + ELASTICSEARCH.getMappedPort(9200));
        registry.add("kb.store.neo4j-uri", () -> "bolt://" + NEO4J.getHost() + ":" + NEO4J.getMappedPort(7687));
        registry.add("kb.store.neo4j-username", () -> "neo4j");
        registry.add("kb.store.neo4j-password", () -> "kbneo4j");
        registry.add("kb.store.redis-host", REDIS::getHost);
        registry.add("kb.store.redis-port", () -> REDIS.getMappedPort(6379));
        registry.add("kb.outbox.poll-interval-ms", () -> "200");
        registry.add("kb.storage.root", () -> STORAGE_ROOT);
        registry.add("kb.build.snapshot-cleanup-enabled", () -> "false");
    }

    /** 在每个集成测试类之间清理共享的测试存储目录。 */
    @AfterAll
    static void cleanupStorage() {
        Path root = Path.of(STORAGE_ROOT);
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 尽力清理
                }
            });
        } catch (IOException ignored) {
            // 尽力清理
        }
    }
}
