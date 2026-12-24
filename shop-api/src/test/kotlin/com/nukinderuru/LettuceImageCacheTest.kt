package com.nukinderuru

import com.nukinderuru.data.cache.LettuceImageCache
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisConnectionException
import io.lettuce.core.RedisURI
import kotlinx.coroutines.test.runTest
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import java.net.ServerSocket
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LettuceImageCacheTest {
    @Test
    fun `cache construction and close do not connect when redis is unavailable`() {
        val client = RedisClient.create(RedisURI.Builder.redis("127.0.0.1", 1).build())

        try {
            val cache = LettuceImageCache(client, 1)

            cache.close()
        } finally {
            client.shutdown()
        }
    }

    @Test
    fun `cache retries connection after redis becomes available`() = runTest {
        val port = ServerSocket(0).use { it.localPort }
        val client = RedisClient.create(RedisURI.Builder.redis("127.0.0.1", port).build())
        val cache = LettuceImageCache(client, 10)
        val imageId = UUID.fromString("550e8400-e29b-41d4-a716-446655440402")
        val redis = FixedPortRedisContainer(port)

        try {
            assertFailsWith<RedisConnectionException> { cache.get(imageId) }
            redis.start()

            cache.put(imageId, byteArrayOf(5, 6, 7))

            assertContentEquals(byteArrayOf(5, 6, 7), cache.get(imageId))
        } finally {
            cache.close()
            client.shutdown()
            if (redis.isRunning) redis.stop()
        }
    }

    @Test
    fun `redis stores binary image bytes and expires them`() = runTest {
        val redis = GenericContainer<Nothing>(DockerImageName.parse("redis:7-alpine"))
        redis.addExposedPort(6379)
        redis.start()
        val client = RedisClient.create(
            RedisURI.Builder.redis(redis.host, redis.getMappedPort(6379)).build(),
        )
        val cache = LettuceImageCache(client, 1)

        try {
            val imageId = UUID.fromString("550e8400-e29b-41d4-a716-446655440401")
            val imageBytes = byteArrayOf(0, 1, -1, 42)
            cache.put(imageId, imageBytes)

            assertContentEquals(imageBytes, cache.get(imageId))
            Thread.sleep(1_200)
            assertNull(cache.get(imageId))
        } finally {
            cache.close()
            client.shutdown()
            redis.stop()
        }
    }
}

private class FixedPortRedisContainer(hostPort: Int) : GenericContainer<Nothing>(DockerImageName.parse("redis:7-alpine")) {
    init {
        addFixedExposedPort(hostPort, 6379)
    }
}
