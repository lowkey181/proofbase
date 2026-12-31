package com.example.kb.ingest.storage;

import com.example.kb.common.ErrorCode;
import com.example.kb.common.KbException;
import com.example.kb.config.KbProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import org.springframework.stereotype.Component;

@Component
public class LocalFileSystemStorage implements ObjectStorage {

    private final Path root;

    public LocalFileSystemStorage(KbProperties props) {
        this.root = Paths.get(props.getStorage().getRoot()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("cannot create storage root " + root, e);
        }
    }

    @Override
    public String put(String key, byte[] content) {
        Path target = resolveInsideRoot(key);
        try {
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(tmp, content);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return target.toUri().toString();
        } catch (IOException e) {
            throw new KbException(ErrorCode.STORAGE_UNAVAILABLE, "无法写入存储: " + e.getMessage(), e);
        }
    }

    @Override
    public byte[] get(String uri) throws IOException {
        if (uri == null) {
            return null;
        }
        Path path = uri.startsWith("file:") ? Paths.get(java.net.URI.create(uri)) : Paths.get(uri);
        if (!Files.exists(path)) {
            return null;
        }
        return Files.readAllBytes(path);
    }

    @Override
    public boolean exists(String uri) {
        if (uri == null) {
            return false;
        }
        Path path = uri.startsWith("file:") ? Paths.get(java.net.URI.create(uri)) : Paths.get(uri);
        return Files.exists(path);
    }

    @Override
    public void delete(String uri) {
        if (uri == null) {
            return;
        }
        try {
            Path path = uri.startsWith("file:") ? Paths.get(java.net.URI.create(uri)) : Paths.get(uri);
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // 尽力而为
        }
    }

    private Path resolveInsideRoot(String key) {
        Path p = root.resolve(key).normalize();
        if (!p.startsWith(root)) {
            throw new KbException(ErrorCode.INGEST_PATH_TRAVERSAL, "存储路径越界");
        }
        return p;
    }
}
