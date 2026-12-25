package org.wwz.ai.infrastructure.hotspot.cache;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionPO;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class HotspotResponseCacheTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void changedVersionOnFirstPollAfterRestartDoesNotRestoreOldSnapshot() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotCacheVersionMapper firstMapper = mapper(version("lists", 4));
        HotspotSnapshotStore firstSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties,
                firstSnapshots);
        HotspotCacheVersionPoller firstPoller = new HotspotCacheVersionPoller(firstMapper,
                new HotspotReadCache(properties), firstCache);
        firstPoller.poll();
        firstCache.put(response("lists", "published-at-version-4"));

        HotspotCacheVersionMapper restartedMapper = mapper(version("lists", 5));
        HotspotSnapshotStore restartedSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                restartedSnapshots);
        HotspotCacheVersionPoller restartedPoller = new HotspotCacheVersionPoller(
                restartedMapper, new HotspotReadCache(properties), restartedCache);
        restartedPoller.poll();

        Assert.assertTrue("旧 L0 快照不应在版本变化后复活",
                restartedCache.get("site:meta", Instant.now()).isEmpty());
    }

    @Test
    public void sameVersionOnFirstPollAfterRestartKeepsWarmSnapshot() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotSnapshotStore firstSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties, firstSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 4)),
                new HotspotReadCache(properties), firstCache).poll();
        firstCache.put(response("lists", "site:meta", "warm"));

        HotspotSnapshotStore restartedSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                restartedSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 4)),
                new HotspotReadCache(properties), restartedCache).poll();

        Assert.assertEquals("warm", new String(restartedCache
                .get("site:meta", Instant.now()).orElseThrow().body(), StandardCharsets.UTF_8));
    }

    @Test
    public void changedScopeInvalidatesMatchingAndAllSnapshotsOnly() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotSnapshotStore firstSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties, firstSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 4), version("stories", 8)),
                new HotspotReadCache(properties), firstCache).poll();
        firstCache.put(response("lists", "list-key", "old-list"));
        firstCache.put(response("stories", "story-key", "keep-story"));
        firstCache.put(response("all", "all-key", "old-all"));

        HotspotSnapshotStore restartedSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                restartedSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 5), version("stories", 8)),
                new HotspotReadCache(properties), restartedCache).poll();

        Assert.assertTrue(restartedCache.get("list-key", Instant.now()).isEmpty());
        Assert.assertTrue(restartedCache.get("all-key", Instant.now()).isEmpty());
        Assert.assertEquals("keep-story", new String(restartedCache.get("story-key", Instant.now())
                .orElseThrow().body(), StandardCharsets.UTF_8));
    }

    @Test
    public void firstPollValidatesSnapshotAlreadyRestoredIntoMemory() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotSnapshotStore firstSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties, firstSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 4)),
                new HotspotReadCache(properties), firstCache).poll();
        firstCache.put(response("lists", "restored-key", "old"));

        HotspotSnapshotStore restartedSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                restartedSnapshots);
        Assert.assertTrue(restartedCache.get("restored-key", Instant.now()).isPresent());
        new HotspotCacheVersionPoller(mapper(version("lists", 5)),
                new HotspotReadCache(properties), restartedCache).poll();

        Assert.assertTrue(restartedCache.get("restored-key", Instant.now()).isEmpty());
    }

    @Test
    public void legacySnapshotWithoutVersionStampIsRejectedAtFirstPoll() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotResponseCache cache = new HotspotResponseCache(properties,
                new HotspotSnapshotStore(properties));
        cache.put(response("lists", "legacy-key", "legacy"));
        new HotspotCacheVersionPoller(mapper(version("lists", 1)),
                new HotspotReadCache(properties), cache).poll();

        Assert.assertTrue(cache.get("legacy-key", Instant.now()).isEmpty());
        Assert.assertTrue(cache.getStale("legacy-key", Instant.now()).isEmpty());
    }

    @Test
    public void allVersionChangeInvalidatesScopedSnapshot() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotSnapshotStore firstSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties, firstSnapshots);
        new HotspotCacheVersionPoller(mapper(version("all", 1), version("lists", 4)),
                new HotspotReadCache(properties), firstCache).poll();
        firstCache.put(response("lists", "all-version-key", "old"));

        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                new HotspotSnapshotStore(properties));
        new HotspotCacheVersionPoller(mapper(version("all", 2), version("lists", 4)),
                new HotspotReadCache(properties), restartedCache).poll();

        Assert.assertTrue(restartedCache.get("all-version-key", Instant.now()).isEmpty());
    }

    @Test
    public void malformedVersionStampFailsClosed() throws Exception {
        Path directory = temporaryFolder.newFolder().toPath();
        HotspotProperties properties = properties(directory.toString());
        String key = "bad-version-key";
        String filename = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(key.getBytes(StandardCharsets.UTF_8))) + ".json";
        String body = "{\"scope\":\"lists\",\"contentType\":\"application/json\","
                + "\"etag\":\"etag\",\"expiresAt\":\"" + Instant.now().plusSeconds(60)
                + "\",\"body\":\"YmFk\",\"versions\":{\"lists\":\"broken\"}}";
        Files.writeString(directory.resolve(filename), body, StandardCharsets.UTF_8);
        HotspotResponseCache cache = new HotspotResponseCache(properties,
                new HotspotSnapshotStore(properties));
        new HotspotCacheVersionPoller(mapper(version("lists", 1)),
                new HotspotReadCache(properties), cache).poll();

        Assert.assertTrue(cache.get(key, Instant.now()).isEmpty());
        Assert.assertTrue(cache.getStale(key, Instant.now()).isEmpty());
    }

    @Test
    public void expiredSnapshotRemainsAvailableDuringStaleGraceAfterRestart() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        HotspotSnapshotStore firstSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties, firstSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 4)),
                new HotspotReadCache(properties), firstCache).poll();
        firstCache.put(new HotspotResponseCachePort.CachedResponse("stale-key", "lists",
                "stale".getBytes(StandardCharsets.UTF_8), "application/json", "etag",
                Instant.now().plusMillis(500)));
        Thread.sleep(600);

        HotspotSnapshotStore restartedSnapshots = new HotspotSnapshotStore(properties);
        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                restartedSnapshots);
        new HotspotCacheVersionPoller(mapper(version("lists", 4)),
                new HotspotReadCache(properties), restartedCache).poll();

        Assert.assertTrue(restartedCache.get("stale-key", Instant.now()).isEmpty());
        Assert.assertTrue(restartedCache.getStale("stale-key", Instant.now()).isPresent());
    }

    @Test
    public void disabledL0DoesNotRestoreAcrossInstances() throws Exception {
        String directory = temporaryFolder.newFolder().getAbsolutePath();
        HotspotProperties properties = properties(directory);
        properties.getCache().setL0Enabled(false);
        HotspotResponseCache firstCache = new HotspotResponseCache(properties,
                new HotspotSnapshotStore(properties));
        firstCache.put(response("lists", "disabled-l0-key", "memory-only"));

        HotspotResponseCache restartedCache = new HotspotResponseCache(properties,
                new HotspotSnapshotStore(properties));

        Assert.assertTrue(restartedCache.get("disabled-l0-key", Instant.now()).isEmpty());
    }

    private static HotspotProperties properties(String directory) {
        HotspotProperties properties = new HotspotProperties();
        properties.getCache().setL0Enabled(true);
        properties.getCache().setL0Dir(directory);
        return properties;
    }

    private static HotspotCacheVersionMapper mapper(HotspotCacheVersionPO... versions) {
        HotspotCacheVersionMapper mapper = mock(HotspotCacheVersionMapper.class);
        when(mapper.selectAllVersions()).thenReturn(List.of(versions));
        return mapper;
    }

    private static HotspotCacheVersionPO version(String scope, long version) {
        HotspotCacheVersionPO row = new HotspotCacheVersionPO();
        row.setScope(scope);
        row.setVersion(version);
        return row;
    }

    private static HotspotResponseCachePort.CachedResponse response(String scope, String body) {
        return response(scope, "site:meta", body);
    }

    private static HotspotResponseCachePort.CachedResponse response(String scope, String key,
                                                                     String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new HotspotResponseCachePort.CachedResponse(key, scope, bytes,
                "application/json", "\"test-etag\"", Instant.now().plusSeconds(60));
    }
}
