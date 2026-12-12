package com.project.ragchat.service;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory Token-Bucket rate limiter powered by Bucket4j.
 * Limits the number of chat queries per minute per user to protect LLM quota.
 */
@Service
@Slf4j
public class RateLimitingService {

    @Value("${rate-limit.chat-per-minute:10}")
    private int requestsPerMinute;

    private final Map<UUID, Bucket> userBuckets = new ConcurrentHashMap<>();

    public boolean tryConsume(UUID userId) {
        Bucket bucket = userBuckets.computeIfAbsent(userId, this::createNewBucket);
        return bucket.tryConsume(1);
    }

    private Bucket createNewBucket(UUID userId) {
        log.debug("Creating new rate limiting bucket for user: {} with capacity {}", userId, requestsPerMinute);
        Bandwidth limit = Bandwidth.classic(
                requestsPerMinute,
                Refill.greedy(requestsPerMinute, Duration.ofMinutes(1))
        );
        return Bucket.builder().addLimit(limit).build();
    }
}
