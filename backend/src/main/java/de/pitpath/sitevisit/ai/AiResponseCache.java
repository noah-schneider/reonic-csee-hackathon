package de.pitpath.sitevisit.ai;

import de.pitpath.sitevisit.config.CacheConfig;
import de.pitpath.sitevisit.config.PipelineProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

/**
 * SHA-256 keyed cache for deterministic AI stage outputs (backed by Redis in prod/dev, SimpleCache in tests).
 * Gracefully degrades to cache miss if Redis is unreachable so the pipeline never crashes on cache failure.
 */
@Service
public class AiResponseCache {

    private static final Logger log = LoggerFactory.getLogger(AiResponseCache.class);

    private final CacheManager cacheManager;
    private final PipelineProperties pipelineProperties;

    public AiResponseCache(CacheManager cacheManager, PipelineProperties pipelineProperties) {
        this.cacheManager = cacheManager;
        this.pipelineProperties = pipelineProperties;
    }

    public String computeKey(String namespace, String... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(namespace.getBytes(StandardCharsets.UTF_8));
            for (String p : parts) {
                md.update((byte) '|');
                if (p != null) {
                    md.update(p.getBytes(StandardCharsets.UTF_8));
                }
            }
            return namespace + ":" + HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public Optional<String> get(String key) {
        if (!pipelineProperties.cacheAiResponses() || key == null) {
            return Optional.empty();
        }
        try {
            Cache cache = cacheManager.getCache(CacheConfig.AI_STAGE_CACHE);
            if (cache == null) return Optional.empty();
            String value = cache.get(key, String.class);
            return Optional.ofNullable(value);
        } catch (Exception e) {
            log.debug("AI response cache GET failed for {}: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String key, String jsonValue) {
        if (!pipelineProperties.cacheAiResponses() || key == null || jsonValue == null) {
            return;
        }
        try {
            Cache cache = cacheManager.getCache(CacheConfig.AI_STAGE_CACHE);
            if (cache != null) {
                cache.put(key, jsonValue);
            }
        } catch (Exception e) {
            log.debug("AI response cache PUT failed for {}: {}", key, e.getMessage());
        }
    }
}
