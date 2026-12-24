package com.nukinderuru

import com.nukinderuru.data.cache.LettuceImageCache
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisURI
import kotlinx.coroutines.test.runTest
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class LettuceImageCacheTest {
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
