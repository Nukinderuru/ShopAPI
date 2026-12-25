package com.nukinderuru.data.cache

import io.lettuce.core.RedisClient
import io.lettuce.core.codec.RedisCodec
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.api.sync.RedisCommands
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID

class LettuceImageCache(
    private val redisClient: RedisClient,
    private val ttlSeconds: Long
) : ImageCache {
    private val connectionLock = Any()
    private var connection: StatefulRedisConnection<String, ByteArray>? = null
    private var closed = false

    override suspend fun get(imageId: UUID): ByteArray? = withContext(Dispatchers.IO) {
        commands().get(key(imageId))
    }

    override suspend fun put(imageId: UUID, imageBytes: ByteArray) {
        withContext(Dispatchers.IO) {
            commands().setex(key(imageId), ttlSeconds, imageBytes)
        }
    }

    override suspend fun delete(imageId: UUID) {
        withContext(Dispatchers.IO) {
            commands().del(key(imageId))
        }
    }

    fun close() {
        synchronized(connectionLock) {
            if (closed) return
            closed = true
            connection?.close()
            connection = null
        }
    }

    private fun commands(): RedisCommands<String, ByteArray> = synchronized(connectionLock) {
        check(!closed) { "Image cache is closed" }
        val activeConnection = connection
        if (activeConnection != null && activeConnection.isOpen) {
            activeConnection.sync()
        } else {
            activeConnection?.close()
            redisClient.connect(ImageRedisCodec).also { connection = it }.sync()
        }
    }

    private fun key(imageId: UUID): String = "shop:image:$imageId"

    private object ImageRedisCodec : RedisCodec<String, ByteArray> {
        override fun decodeKey(bytes: ByteBuffer): String = StandardCharsets.UTF_8.decode(bytes).toString()

        override fun decodeValue(bytes: ByteBuffer): ByteArray = ByteArray(bytes.remaining()).also(bytes::get)

        override fun encodeKey(key: String): ByteBuffer = StandardCharsets.UTF_8.encode(key)

        override fun encodeValue(value: ByteArray): ByteBuffer = ByteBuffer.wrap(value)
    }
}
