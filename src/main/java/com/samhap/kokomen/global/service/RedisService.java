package com.samhap.kokomen.global.service;

import com.samhap.kokomen.global.annotation.ExecutionTimer;
import com.samhap.kokomen.global.annotation.RedisExceptionWrapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import java.util.Collections;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RBucket;
import org.redisson.api.RBuckets;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.api.options.KeysScanOptions;
import org.redisson.api.options.OptionalOptions;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Service;

@Slf4j
@RedisExceptionWrapper
@ExecutionTimer
@RequiredArgsConstructor
@Service
public class RedisService {

    // 값이 같을 때만 지운다. 다른 요청이 다시 잡은 락은 지우지 않는다.
    private static final String RELEASE_LOCK_SCRIPT = "if redis.call('get', KEYS[1]) == ARGV[1] then "
            + "return redis.call('del', KEYS[1]) "
            + "else return 0 end";
    // 값이 기대한 값일 때만 새 값과 만료 시간(밀리초)으로 바꾼다. 이미 새 값이면 바꾼 것으로 본다. Redisson은 응답을 잃은 EVAL을 다시
    // 보내므로, 첫 실행이 바꾼 뒤 다시 보낸 실행이 0을 돌려주지 않게 한다.
    private static final String COMPARE_AND_SET_SCRIPT = "local current = redis.call('get', KEYS[1]) "
            + "if current == ARGV[1] then redis.call('set', KEYS[1], ARGV[2], 'PX', ARGV[3]) return 1 end "
            + "if current == ARGV[2] then return 1 end "
            + "return 0";

    // 락 키(KEYS[1])의 값이 기대한 값일 때만 다른 키(KEYS[2])에 값과 만료 시간(밀리초)을 쓴다. 키 두 개를 한 스크립트에서 다루므로
    // 단일 서버(RedissonConfig)를 전제한다. 클러스터로 바꾸면 두 키의 슬롯이 달라 CROSSSLOT으로 실패한다.
    private static final String SET_IF_LOCK_HELD_SCRIPT = "if redis.call('get', KEYS[1]) == ARGV[1] then "
            + "redis.call('set', KEYS[2], ARGV[2], 'PX', ARGV[3]) return 1 end "
            + "return 0";

    private final RedissonClient redissonClient;

    public boolean acquireLock(String lockKey, Duration ttl) {
        return setIfAbsent(lockKey, "1", ttl);
    }

    public boolean acquireLockWithValue(String lockKey, String lockValue, Duration ttl) {
        return setIfAbsent(lockKey, lockValue, ttl);
    }

    public void releaseLockSafely(String lockKey, String expectedValue) {
        RScript rScript = redissonClient.getScript(StringCodec.INSTANCE);
        rScript.eval(
                RScript.Mode.READ_WRITE, RELEASE_LOCK_SCRIPT, RScript.ReturnType.INTEGER,
                Collections.singletonList(lockKey), expectedValue
        );
    }

    /**
     * {@link #releaseLockSafely}와 같지만 응답을 기다리는 요청 스레드에서 쓰도록 다시 보내지 않고 timeout 안에서 한 번만 보낸다.
     * 기본 설정(시도마다 3초, 다시 보내기 4번)이면 Redis가 멈췄을 때 해제 하나가 20초 가까이 걸린다.
     */
    public void releaseLockSafelyWithin(String lockKey, String expectedValue, Duration timeout) {
        RScript rScript = redissonClient.getScript(OptionalOptions.defaults()
                .codec(StringCodec.INSTANCE)
                .timeout(timeout)
                .retryAttempts(0));
        rScript.eval(
                RScript.Mode.READ_WRITE, RELEASE_LOCK_SCRIPT, RScript.ReturnType.INTEGER,
                Collections.singletonList(lockKey), expectedValue
        );
    }

    /**
     * 값이 expectedValue일 때만 newValue와 ttl로 바꾼다. 다른 요청이 바꿔 둔 값은 덮지 않는다.
     *
     * @return 바꿨거나 이미 newValue이면 true. 값이 다르거나 키가 없으면 false
     */
    public boolean compareAndSet(String key, String expectedValue, String newValue, Duration ttl) {
        RScript rScript = redissonClient.getScript(StringCodec.INSTANCE);
        Long result = rScript.eval(
                RScript.Mode.READ_WRITE, COMPARE_AND_SET_SCRIPT, RScript.ReturnType.INTEGER,
                Collections.singletonList(key), expectedValue, newValue, String.valueOf(ttl.toMillis())
        );
        return Long.valueOf(1).equals(result);
    }

    /**
     * 락(lockKey)이 아직 lockValue일 때만 key에 value를 ttl로 쓴다. 락을 잡은 요청이 아니면 쓰지 않으므로, 락이 TTL로 풀린 뒤 다른 요청이
     * 다시 잡았거나 락이 비었으면 그 값을 덮지 않는다. Redisson은 응답을 잃은 EVAL을 다시 보내는데, 락이 그대로면 같은 값을 다시 쓸 뿐이다.
     *
     * @return 이번 실행이 썼으면 true. 락이 없거나 다른 값이면 false다. 응답을 잃은 첫 실행이 쓴 뒤 다시 보내기 전에 락이 풀렸으면 썼어도
     *         false일 수 있다
     */
    public boolean setValueIfLockHeld(String lockKey, String lockValue, String key, String value, Duration ttl) {
        RScript rScript = redissonClient.getScript(StringCodec.INSTANCE);
        Long result = rScript.eval(
                RScript.Mode.READ_WRITE, SET_IF_LOCK_HELD_SCRIPT, RScript.ReturnType.INTEGER,
                List.<Object>of(lockKey, key), lockValue, value, String.valueOf(ttl.toMillis())
        );
        return Long.valueOf(1).equals(result);
    }

    /**
     * 값이 expectedValue일 때만 지운다(락 해제와 같은 스크립트).
     *
     * @return 지웠으면 true
     */
    public boolean compareAndDelete(String key, String expectedValue) {
        RScript rScript = redissonClient.getScript(StringCodec.INSTANCE);
        Long result = rScript.eval(
                RScript.Mode.READ_WRITE, RELEASE_LOCK_SCRIPT, RScript.ReturnType.INTEGER,
                Collections.singletonList(key), expectedValue
        );
        return Long.valueOf(1).equals(result);
    }

    public boolean setIfAbsent(String key, String value, Duration ttl) {
        RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
        return bucket.setIfAbsent(value, ttl);
    }

    public void setValue(String key, Object value, Duration ttl) {
        RBucket<Object> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
        bucket.set(value, ttl);
    }

    public Long incrementKey(String key) {
        RAtomicLong atomicLong = redissonClient.getAtomicLong(key);
        return atomicLong.incrementAndGet();
    }

    public boolean expireKey(String key, Duration ttl) {
        return redissonClient.getBucket(key).expire(ttl);
    }

    /**
     * TTL이 아직 없을 때만 만료 시각을 설정한다(Redis EXPIRE ... NX). 매 호출마다 불러도 기존 만료 시각을
     * 밀지 않으므로 고정 시간창 카운터를 만들 수 있고, INCR 직후 프로세스가 죽어 TTL 없이 남은 키도
     * 다음 호출에서 스스로 회복한다.
     */
    public boolean expireKeyIfNotSet(String key, Duration ttl) {
        return redissonClient.getBucket(key).expireIfNotSet(ttl);
    }

    public Iterable<String> scanKeys(String pattern, int scanCount) {
        return redissonClient.getKeys().getKeys(KeysScanOptions.defaults().pattern(pattern).chunkSize(scanCount));
    }

    @SuppressWarnings("unchecked")
    public <T> Optional<T> get(String key, Class<T> type) {
        RBucket<Object> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
        Object value = bucket.get();
        return Optional.ofNullable(value)
                .map(type::cast);
    }

    public Map<String, Object> multiGet(List<String> keys) {
        RBuckets buckets = redissonClient.getBuckets(StringCodec.INSTANCE);
        return buckets.get(keys.toArray(new String[0]));
    }

    public void releaseLock(String lockKey) {
        redissonClient.getKeys().delete(lockKey);
    }

    public void deleteKey(String key) {
        redissonClient.getKeys().delete(key);
    }

    // 여러 키를 명령 하나(DEL)로 지운다.
    public void deleteKeys(String... keys) {
        redissonClient.getKeys().delete(keys);
    }
}
