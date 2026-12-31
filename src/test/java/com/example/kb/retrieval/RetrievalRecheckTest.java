package com.example.kb.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.kb.common.Actor;
import com.example.kb.config.KbProperties;
import com.example.kb.domain.Chunk;
import com.example.kb.domain.DocumentRecord;
import com.example.kb.domain.Kb;
import com.example.kb.domain.Snapshot;
import com.example.kb.index.SnapshotIndexer;
import com.example.kb.observability.MetricsService;
import com.example.kb.repository.BuildRepository;
import com.example.kb.repository.CatalogRepository;
import com.example.kb.repository.ContentRepository;
import com.example.kb.release.DeploymentService;
import com.example.kb.security.AclService;
import com.example.kb.security.FilterValueCoercer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import org.junit.jupiter.api.Test;

class RetrievalRecheckTest {

    private static Chunk chunk(String id, String revisionId) {
        return new Chunk(id, revisionId, "doc-1", "kb-1", 0, "content", 20, null, null, "FIXED_WINDOW", "v1",
                "v1", 1, null, List.of(), null, 1, Instant.now());
    }

    private static Candidate candidate(String chunkId, String revisionId) {
        return new Candidate(chunkId, "doc-1", revisionId, "kb-1", "content", null, null, null, "v1", "v1", 1,
                "dense", 0.9, 1, 0.0, null, null, false, null);
    }

    @Test
    void dropsRevokedDeletedAndStaleRevisionCandidates() {
        KbProperties props = new KbProperties();
        AclService acl = mock(AclService.class);
        CatalogRepository catalog = mock(CatalogRepository.class);
        ContentRepository content = mock(ContentRepository.class);
        BuildRepository builds = mock(BuildRepository.class);
        SnapshotIndexer snapshotIndexer = mock(SnapshotIndexer.class);
        RetrievalService service = new RetrievalService(props, acl, catalog, content,
                mock(DeploymentService.class), mock(QueryPreprocessor.class), mock(QueryRewriter.class),
                mock(QueryCache.class), mock(Bm25RecallPath.class), mock(DenseRecallPath.class),
                mock(GraphRecallPath.class), mock(RerankerService.class), mock(ContextAssembler.class),
                mock(FilterValueCoercer.class), mock(MetricsService.class), mock(TraceService.class), builds,
                snapshotIndexer, mock(ExecutorService.class));

        Instant now = Instant.now();
        Snapshot snapshot = new Snapshot("snap-1", "kb-1", "task-1", "VALIDATED", 1, 1, Map.of(), now, now);
        when(builds.findSnapshot("snap-1")).thenReturn(Optional.of(snapshot));
        when(snapshotIndexer.targetRevisions(snapshot)).thenReturn(Map.of("doc-1", "rev-1"));
        Kb kb = new Kb("kb-1", "KB", "alice", List.of(), null, null, null, now, now);
        when(catalog.findKb("kb-1")).thenReturn(Optional.of(kb));
        DocumentRecord doc = new DocumentRecord("doc-1", "kb-1", "title", "uri", "policy.md", "md", List.of(),
                List.of(), "rev-1", null, "alice", now, now, now, null, null, Map.of());
        when(catalog.findDocument("doc-1", false)).thenReturn(Optional.of(doc));
        Chunk current = chunk("c1", "rev-1");
        Chunk stale = chunk("c2", "rev-0");
        when(content.findChunk("c1")).thenReturn(Optional.of(current));
        when(content.findChunk("c2")).thenReturn(Optional.of(stale));
        Actor actor = new Actor("alice", Set.of("editor"));

        when(acl.canRead(eq(kb), eq(doc), any())).thenReturn(true);
        assertThat(service.recheckCandidates("kb-1", "snap-1",
                List.of(candidate("c1", "rev-1"), candidate("c2", "rev-0")), actor, Map.of()))
                .extracting(Candidate::chunkId)
                .containsExactly("c1");

        // 索引/outbox 同步后吊销 ACL：同一个已索引分块现在会被过滤掉。
        when(acl.canRead(eq(kb), eq(doc), any())).thenReturn(false);
        assertThat(service.recheckCandidates("kb-1", "snap-1", List.of(candidate("c1", "rev-1")), actor, Map.of()))
                .isEmpty();
    }
}
