package com.nukinderuru.data.repository

import java.util.UUID

interface ImageRepository {
    suspend fun findById(imageId: UUID): ByteArray?

    suspend fun findImageIdByProductId(productId: UUID): UUID?

    suspend fun createForProduct(productId: UUID, imageBytes: ByteArray): CreatedImage?

    suspend fun replace(imageId: UUID, imageBytes: ByteArray): Boolean

    suspend fun deleteById(imageId: UUID): Boolean

    data class CreatedImage(val imageId: UUID, val replacedImageId: UUID?)
}
