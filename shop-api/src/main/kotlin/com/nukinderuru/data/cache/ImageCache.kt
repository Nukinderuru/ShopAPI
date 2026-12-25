package com.nukinderuru.data.cache

import java.util.UUID

interface ImageCache {
    suspend fun get(imageId: UUID): ByteArray?

    suspend fun put(imageId: UUID, imageBytes: ByteArray)

    suspend fun delete(imageId: UUID)
}
