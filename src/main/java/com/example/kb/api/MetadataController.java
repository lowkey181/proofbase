package com.example.kb.api;

import com.example.kb.common.Actor;
import com.example.kb.common.ApiResponse;
import com.example.kb.common.TraceContext;
import com.example.kb.domain.BuildStage;
import com.example.kb.domain.DocumentType;
import com.example.kb.domain.Intent;
import com.example.kb.domain.RelationType;
import com.example.kb.domain.ReviewType;
import com.example.kb.security.Capabilities;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class MetadataController {

    @GetMapping("/dictionaries")
    public ApiResponse<Map<String, Object>> dictionaries() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("documentTypes", Arrays.stream(DocumentType.values()).map(Enum::name).toList());
        out.put("strategies", List.of("FIXED_WINDOW", "SEMANTIC", "STRUCTURAL_CLAUSE", "PARENT_CHILD",
                "RECURSIVE_SECTION", "ROW_RECORD"));
        out.put("intents", Arrays.stream(Intent.values()).map(Enum::name).toList());
        out.put("buildStages", Arrays.stream(BuildStage.values()).map(Enum::name).toList());
        out.put("buildStatuses", List.of("PENDING", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED"));
        out.put("snapshotStatuses", List.of("BUILDING", "VALIDATED", "REJECTED", "FAILED", "PUBLISHED", "ROLLED_BACK"));
        out.put("deploymentStatuses", List.of("GRAYING", "ACTIVE", "PAUSED", "SUPERSEDED", "ROLLED_BACK"));
        out.put("relationTypes", Arrays.stream(RelationType.values()).map(Enum::name).toList());
        out.put("reviewTypes", Arrays.stream(ReviewType.values()).map(Enum::name).toList());
        out.put("reviewStatuses", List.of("PENDING", "RESOLVED"));
        out.put("evalCategories", List.of("KEYWORD", "SEMANTIC", "RELATIONAL"));
        out.put("permissions", List.of("READ", "WRITE", "ADMIN"));
        out.put("principalTypes", List.of("USER", "ROLE"));
        return ApiResponse.ok(out);
    }

    @GetMapping("/capabilities")
    public ApiResponse<Map<String, Object>> capabilities() {
        Actor actor = TraceContext.requireActor();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userId", actor.userId());
        out.put("roles", actor.roles());
        out.put("capabilities", Capabilities.of(actor));
        return ApiResponse.ok(out);
    }
}
