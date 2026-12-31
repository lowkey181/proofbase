package com.example.kb.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.logging.DeferredLog;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.env.MockEnvironment;

class DotEnvEnvironmentPostProcessorTest {

    private static final DeferredLogFactory LOGS = supplier -> new DeferredLog();

    @Test
    void parsesDotenvSyntax() {
        List<String> lines = List.of(
                "\uFEFF# comment line",
                "",
                "KB_PG_URL=jdbc:postgresql://db:5432/kb",
                "export KB_PG_USER = kb",
                "KB_PG_PASSWORD='p@ss word'",
                "KB_GEN_API_KEY=\"sk-abc\\\"def\"  # trailing comment",
                "KB_PLain=value # inline comment",
                "KB_HASH=abc#def",
                "KB_EMPTY=",
                "KB_EQ=a=b=c",
                "  IRC=dotenv",
                "# KB_SKIPPED=1",
                "NO_EQUALS_LINE");

        Map<String, Object> parsed = DotEnvEnvironmentPostProcessor.parse(lines);

        assertThat(parsed)
                .containsEntry("KB_PG_URL", "jdbc:postgresql://db:5432/kb")
                .containsEntry("KB_PG_USER", "kb")
                .containsEntry("KB_PG_PASSWORD", "p@ss word")
                .containsEntry("KB_GEN_API_KEY", "sk-abc\"def")
                .containsEntry("KB_PLain", "value")
                .containsEntry("KB_HASH", "abc#def")
                .containsEntry("KB_EMPTY", "")
                .containsEntry("KB_EQ", "a=b=c")
                .containsEntry("IRC", "dotenv")
                .doesNotContainKeys("KB_SKIPPED", "NO_EQUALS_LINE");
    }

    @Test
    void loadsDotEnvBelowRealEnvAndAboveApplicationYml(@TempDir Path dir) throws Exception {
        Path envFile = dir.resolve("test.env");
        Files.writeString(envFile, String.join("\n",
                "KB_TEST_URL=jdbc:postgresql://from-dotenv/kb",
                "KB_TEST_CONFLICT=dotenv",
                "kb.test.level=from-dotenv",
                "export KB_TEST_EXPORTED=yes"));

        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(
                new MapPropertySource("testRealEnv", Map.of("KB_TEST_CONFLICT", "real-env")));
        environment.getPropertySources().addLast(
                new MapPropertySource("Config resource 'class path resource [application.yml]'", Map.of(
                        "kb.store.pg-url", "${KB_TEST_URL:default-url}",
                        "KB_TEST_CONFLICT", "from-yml",
                        "kb.test.level", "from-yml",
                        "kb.test.onlyYml", "yml-value")));
        environment.setProperty("kb.dotenv.path", envFile.toString());

        new DotEnvEnvironmentPostProcessor(LOGS).postProcessEnvironment(environment, new SpringApplication());

        // application.yml 里的占位符从 .env 解析
        assertThat(environment.getProperty("kb.store.pg-url")).isEqualTo("jdbc:postgresql://from-dotenv/kb");
        // 真实环境变量优先于 .env
        assertThat(environment.getProperty("KB_TEST_CONFLICT")).isEqualTo("real-env");
        // .env 优先于 application.yml 默认值
        assertThat(environment.getProperty("kb.test.level")).isEqualTo("from-dotenv");
        // 仅 yml 的属性保持不变，export 前缀和 dotenv 的 key 原样加载
        assertThat(environment.getProperty("kb.test.onlyYml")).isEqualTo("yml-value");
        assertThat(environment.getProperty("KB_TEST_EXPORTED")).isEqualTo("yes");
        // 普通的 KEY=VALUE 条目可以直接从 Environment 读取
        assertThat(environment.getProperty("KB_TEST_URL")).isEqualTo("jdbc:postgresql://from-dotenv/kb");
        // 同时镜像为 JVM 系统属性，供 getProperty() 直接读取（已有同名属性时跳过）
        assertThat(System.getProperty("KB_TEST_EXPORTED")).isEqualTo("yes");
        System.clearProperty("KB_TEST_EXPORTED");
        System.clearProperty("KB_TEST_URL");
        System.clearProperty("KB_TEST_CONFLICT");
        System.clearProperty("kb.test.level");
    }

    @Test
    void missingFileIsIgnored(@TempDir Path dir) {
        MockEnvironment environment = new MockEnvironment();
        environment.setProperty("kb.dotenv.path", dir.resolve("does-not-exist.env").toString());
        environment.setProperty("kb.test.value", "yml");

        new DotEnvEnvironmentPostProcessor(LOGS).postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty("kb.test.value")).isEqualTo("yml");
    }
}
