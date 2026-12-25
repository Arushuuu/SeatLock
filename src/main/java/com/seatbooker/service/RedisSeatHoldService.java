package com.seatbooker.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Fast-path distributed TTL hold in Redis.
 * PostgreSQL remains the source of truth: if Redis is unavailable,
 * operations degrade gracefully to PostgreSQL locks.
 */
@Service
public class RedisSeatHoldService {

    private static final Logger log = LoggerFactory.getLogger(RedisSeatHoldService.class);

    private final StringRedisTemplate redisTemplate;
    private final Duration redisTtl;

    public RedisSeatHoldService(
            StringRedisTemplate redisTemplate,
            @Value("${seatbooker.hold.redis-ttl-seconds:570}") long redisTtlSeconds) {
        this.redisTemplate = redisTemplate;
        this.redisTtl = Duration.ofSeconds(redisTtlSeconds);
    }

    public boolean tryAcquireHolds(Long eventId, List<Long> seatIds, UUID holdToken) {
        List<String> acquiredKeys = new ArrayList<>();
        try {
            for (Long seatId : seatIds) {
                String key = holdKey(eventId, seatId);
                Boolean ok = redisTemplate.opsForValue().setIfAbsent(key, holdToken.toString(), redisTtl);
                if (!Boolean.TRUE.equals(ok)) {
                    releaseKeys(acquiredKeys);
                    return false;
                }
                acquiredKeys.add(key);
            }
            return true;
        } catch (Exception ex) {
            log.warn("Redis unavailable during hold acquisition; falling back to PostgreSQL lock: {}", ex.getMessage());
            return true; // Graceful fallback: PostgreSQL lock enforces truth
        }
    }

    public void releaseHolds(Long eventId, List<Long> seatIds) {
        try {
            List<String> keys = seatIds.stream().map(id -> holdKey(eventId, id)).toList();
            redisTemplate.delete(keys);
        } catch (Exception ex) {
            log.warn("Redis unavailable during hold release: {}", ex.getMessage());
        }
    }

    public long getTtlSeconds(Long eventId, Long seatId) {
        try {
            Long ttl = redisTemplate.getExpire(holdKey(eventId, seatId));
            return ttl != null && ttl > 0 ? ttl : -1L;
        } catch (Exception ex) {
            return -1L;
        }
    }

    public boolean isRedisAvailable() {
        try {
            String pong = redisTemplate.getConnectionFactory().getConnection().ping();
            return "PONG".equalsIgnoreCase(pong);
        } catch (Exception ex) {
            return false;
        }
    }

    public long getConfiguredRedisTtlSeconds() {
        return redisTtl.toSeconds();
    }

    private void releaseKeys(List<String> keys) {
        if (!keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    private String holdKey(Long eventId, Long seatId) {
        return "seat:hold:" + eventId + ":" + seatId;
    }
}
