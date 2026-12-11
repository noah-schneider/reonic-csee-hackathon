package de.pitpath.sitevisit.storage;

import de.pitpath.sitevisit.config.ContentStorageProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Local filesystem fallback used in tests or zero-Docker CLI evaluation runs (CONTENT_STORAGE_MODE=local).
 */
@Service
@ConditionalOnProperty(name = "app.content-storage.mode", havingValue = "local")
public class LocalContentStorageService implements ContentStorageService {

    private final Path root;

    public LocalContentStorageService(ContentStorageProperties properties) {
        this.root = Path.of(properties.localDir()).toAbsolutePath().normalize();
    }

    private Path resolve(String key) {
        Path resolved = root.resolve(key).normalize();
        if (!resolved.startsWith(root)) {
            throw new IllegalArgumentException("Invalid storage key: " + key);
        }
        return resolved;
    }

    @Override
    public void put(String key, byte[] content, String contentType) {
        try {
            Path target = resolve(key);
            Files.createDirectories(target.getParent());
            Files.write(target, content);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write local object " + key, e);
        }
    }

    @Override
    public byte[] get(String key) {
        try {
            return Files.readAllBytes(resolve(key));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read local object " + key, e);
        }
    }

    @Override
    public boolean exists(String key) {
        return Files.exists(resolve(key));
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException ignored) {
        }
    }
}
