package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.config.KbProperties;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.security.InjectionGuard;
import java.util.List;
import org.junit.jupiter.api.Test;

class ContextAssemblerTest {

    private static Candidate candidate(String id, String section, int ordinal) {
        return new Candidate(id, "doc-1", "rev-1", "kb-1", "content-" + id, section, 1, null, "v1", "e1",
                ordinal, "bm25", 1.0, ordinal, 1.0 / ordinal, null, null, false, "文档");
    }

    @Test
    void capsChunksPerSectionWhileKeepingOtherSections() {
        KbProperties props = new KbProperties();
        ContentRepository content = mock(ContentRepository.class);
        CatalogRepository catalog = mock(CatalogRepository.class);
        InjectionGuard guard = mock(InjectionGuard.class);
        QueryCache cache = mock(QueryCache.class);
        when(guard.sanitize(anyString())).thenAnswer(inv -> inv.getArgument(0));
        ContextAssembler assembler = new ContextAssembler(content, catalog, guard, cache, props);

        List<Candidate> ranked = List.of(
                candidate("c1", "Q6 缓存穿透/击穿", 1),
                candidate("c2", "Q6 缓存穿透/击穿", 2),
                candidate("c3", "Q6 缓存穿透/击穿", 3),
                candidate("c4", "Q14 RDB/AOF", 4));
        ContextAssembler.AssemblyResult result = assembler.assemble("kb-1", ranked, 5, 10_000);

        assertThat(result.items()).extracting(ContextAssembler.AssembledItem::chunkId)
                .containsExactly("c1", "c2", "c4");
        assertThat(result.dropped()).extracting(m -> m.get("reason")).containsExactly("section_limit");
    }
}
