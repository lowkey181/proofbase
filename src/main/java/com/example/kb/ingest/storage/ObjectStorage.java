package com.example.kb.ingest.storage;

import java.io.IOException;

/** 存储抽象（默认本地文件系统，可替换为对象存储）。 */
public interface ObjectStorage {

    /** 把字节存到逻辑 key 下，返回要落库的 URI。 */
    String put(String key, byte[] content);

    byte[] get(String uri) throws IOException;

    boolean exists(String uri);

    void delete(String uri);
}
