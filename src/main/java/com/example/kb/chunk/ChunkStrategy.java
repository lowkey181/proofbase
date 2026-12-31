package com.example.kb.chunk;

import com.example.kb.domain.ParsedDocument;
import java.util.List;

/** C-01 策略接口：新增策略不用改调用方，只需加一个 bean 并注册到 registry。 */
public interface ChunkStrategy {

    String name();

    List<ChunkDraft> chunk(ParsedDocument document, ChunkParams params);
}
