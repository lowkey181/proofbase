package com.example.kb.evaluation;

import com.example.kb.common.Json;
import com.example.kb.domain.EvalQuestion;
import com.example.kb.repository.EvalRepository;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** 从 eval/questions-{version}.jsonl 加载带版本号的评测问题（先找文件系统，再找 classpath）。 */
@Component
public class EvalQuestionSeeder {

    private static final Logger log = LoggerFactory.getLogger(EvalQuestionSeeder.class);

    private final EvalRepository evalRepo;

    public EvalQuestionSeeder(EvalRepository evalRepo) {
        this.evalRepo = evalRepo;
    }

    public int seedIfEmpty(String version) {
        if (evalRepo.countGlobalQuestions(version) > 0) {
            return 0;
        }
        List<EvalQuestion> questions = loadFromFile(version);
        for (EvalQuestion q : questions) {
            evalRepo.insertQuestion(q);
        }
        if (!questions.isEmpty()) {
            log.info("seeded {} evaluation questions for version {}", questions.size(), version);
        }
        return questions.size();
    }

    public List<EvalQuestion> loadFromFile(String version) {
        List<EvalQuestion> out = new ArrayList<>();
        String resource = "eval/questions-" + version + ".jsonl";
        Path path = Paths.get(resource);
        try {
            if (Files.exists(path)) {
                try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    out.addAll(parseLines(reader, version));
                }
                return out;
            }
            ClassPathResource cp = new ClassPathResource(resource);
            if (cp.exists()) {
                try (BufferedReader reader = new BufferedReader(new java.io.InputStreamReader(cp.getInputStream(), StandardCharsets.UTF_8))) {
                    out.addAll(parseLines(reader, version));
                }
            }
        } catch (Exception e) {
            log.warn("failed to load evaluation questions from {}: {}", resource, e.getMessage());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public List<EvalQuestion> parseLines(BufferedReader reader, String version) throws Exception {
        List<EvalQuestion> out = new ArrayList<>();
        String line;
        int lineNo = 0;
        while ((line = reader.readLine()) != null) {
            lineNo++;
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            try {
                Map<String, Object> m = Json.toMap(trimmed);
                String id = m.get("id") == null ? null : String.valueOf(m.get("id"));
                String query = String.valueOf(m.get("query"));
                List<String> expectedDocIds = toStringList(m.get("expected_doc_ids"));
                List<String> expectedChunkIds = toStringList(m.get("expected_chunk_ids"));
                String snippet = m.get("expected_snippet") == null ? null : String.valueOf(m.get("expected_snippet"));
                String category = m.get("category") == null ? "SEMANTIC" : String.valueOf(m.get("category")).toUpperCase();
                String note = m.get("note") == null ? null : String.valueOf(m.get("note"));
                String qVersion = m.get("version") == null ? version : String.valueOf(m.get("version"));
                out.add(new EvalQuestion(id, qVersion, query, expectedChunkIds, expectedDocIds, snippet, category, note));
            } catch (Exception e) {
                log.warn("invalid eval question at line {}: {}", lineNo, e.getMessage());
            }
        }
        return out;
    }

    private List<String> toStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                out.add(String.valueOf(o));
            }
        }
        return out;
    }
}
