package com.example.kb.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;

/**
 * 从工作目录加载 dotenv 风格的 {@code .env} 文件，本地跑的时候配置可以直接放在项目里，
 * 不用在 shell 里导出环境变量。
 *
 * <p>支持的语法：{@code KEY=VALUE}、可选的 {@code export } 前缀、{@code #} 行注释、
 * 空白后的行内注释、单/双引号包裹的值及常见反斜杠转义、UTF-8 BOM 和 CRLF 换行。
 * 值按原文保存（不做 ${VAR} 展开）。</p>
 *
 * <p>优先级与 python-dotenv 一致：真实 OS 环境变量和系统属性高于 {@code .env}，
 * {@code .env} 高于 {@code application.yml}。当环境变量中不存在时，值也会写入 JVM 系统属性。
 * 文件位置可通过 {@code kb.dotenv.path} 属性或 {@code KB_DOTENV_PATH} 环境变量修改；
 * 文件不存在时静默忽略。</p>
 */
public class DotEnvEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String DOTENV_PATH_PROPERTY = "kb.dotenv.path";
    private static final String DEFAULT_PATH = ".env";
    private static final String APPLICATION_SOURCE_PREFIX = "Config resource";

    private final Log log;

    public DotEnvEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(DotEnvEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        // 在 application.yml / application-*.yml 作为属性源加载完之后执行。
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String configured = environment.getProperty(DOTENV_PATH_PROPERTY);
        String location = configured == null || configured.isBlank() ? DEFAULT_PATH : configured.trim();
        Path path = Paths.get(location).toAbsolutePath().normalize();
        if (!Files.isRegularFile(path)) {
            return;
        }
        Map<String, Object> values;
        try {
            values = parse(Files.readAllLines(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.warn("读取 .env 失败: " + path + " (" + e.getMessage() + ")");
            return;
        }
        if (values.isEmpty()) {
            return;
        }
        MapPropertySource source = new MapPropertySource("dotEnv [" + path.getFileName() + "]", values);
        MutablePropertySources sources = environment.getPropertySources();
        // 保持真实环境变量高于 .env，.env 高于 application.yml 的默认值。
        String anchor = null;
        for (PropertySource<?> ps : sources) {
            if (ps.getName().startsWith(APPLICATION_SOURCE_PREFIX)) {
                anchor = ps.getName();
                break;
            }
        }
        // 对齐 python-dotenv 对 os.environ 的处理，照顾读取系统属性或用 getProperty() 的代码；
        // 绝不覆盖真实的 OS 环境变量或显式传入的 -D 参数。
        for (Map.Entry<String, Object> e : values.entrySet()) {
            String key = e.getKey();
            if (System.getenv(key) == null && System.getProperty(key) == null) {
                System.setProperty(key, String.valueOf(e.getValue()));
            }
        }
        if (anchor != null) {
            sources.addBefore(anchor, source);
        } else {
            sources.addLast(source);
        }
        log.info("已加载 " + path.getFileName() + "（" + values.size() + " 项），"
                + "同名的真实环境变量与系统属性优先于 .env，.env 优先于 application.yml");
    }

    static Map<String, Object> parse(List<String> lines) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (i == 0 && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("export ") || trimmed.startsWith("export\t")) {
                trimmed = trimmed.substring("export".length()).trim();
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            if (key.isEmpty()) {
                continue;
            }
            String raw = trimmed.substring(eq + 1).trim();
            out.put(key, unquote(raw));
        }
        return out;
    }

    private static String unquote(String raw) {
        if (raw.isEmpty()) {
            return "";
        }
        char first = raw.charAt(0);
        if (first == '"' || first == '\'') {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == first) {
                    return sb.toString();
                }
                if (first == '"' && c == '\\' && i + 1 < raw.length()) {
                    char next = raw.charAt(++i);
                    switch (next) {
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        default -> sb.append('\\').append(next);
                    }
                } else {
                    sb.append(c);
                }
            }
            // 引号没有闭合：保留剩余文本，不让启动失败。
            return sb.toString();
        }
        int hash = -1;
        for (int i = 1; i < raw.length(); i++) {
            if (raw.charAt(i) == '#' && Character.isWhitespace(raw.charAt(i - 1))) {
                hash = i;
                break;
            }
        }
        String value = hash >= 0 ? raw.substring(0, hash) : raw;
        return value.trim();
    }
}
