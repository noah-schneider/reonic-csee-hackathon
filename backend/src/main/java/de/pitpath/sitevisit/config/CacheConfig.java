package de.pitpath.sitevisit.config;

import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

@Configuration
@ConditionalOnProperty(name = "spring.cache.type", havingValue = "redis", matchIfMissing = true)
public class CacheConfig {

    public static final String AI_STAGE_CACHE = "ai-stage-cache";
    public static final String CHECKLIST_TEMPLATES_CACHE = "checklist-templates";

    @Bean
    public CacheManager cacheManager(RedisConnectionFactory connectionFactory, PipelineProperties pipelineProperties,
                                     @Value("${app.pipeline.cache-scope:}") String cacheScope) {
        String prefix = cacheScope.isBlank() ? "sitevisit:v1::" : "sitevisit:v1::" + cacheScope + "::";
        RedisCacheConfiguration baseConfig = RedisCacheConfiguration.defaultCacheConfig()
                .prefixCacheNameWith(prefix)
                .entryTtl(Duration.ofMinutes(30))
                .disableCachingNullValues()
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()));

        Map<String, RedisCacheConfiguration> perCache = Map.of(
                AI_STAGE_CACHE, baseConfig.entryTtl(Duration.ofHours(pipelineProperties.cacheTtlHours())),
                CHECKLIST_TEMPLATES_CACHE, baseConfig.entryTtl(Duration.ofHours(1))
        );

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(baseConfig)
                .withInitialCacheConfigurations(perCache)
                .transactionAware()
                .build();
    }
}
