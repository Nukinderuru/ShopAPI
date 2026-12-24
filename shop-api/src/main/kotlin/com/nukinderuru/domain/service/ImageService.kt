package com.nukinderuru.domain.service

import com.nukinderuru.api.dtos.response.CreatedImageResponse
import com.nukinderuru.common.constants.ValidationConstants
import com.nukinderuru.data.cache.ImageCache
import com.nukinderuru.data.repository.ImageRepository
import com.nukinderuru.domain.exception.NotFoundException
import com.nukinderuru.domain.exception.ValidationException
import kotlinx.coroutines.CancellationException
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.util.UUID

class ImageService(
    private val imageRepository: ImageRepository,
    private val imageCache: ImageCache
) {
    suspend fun getImageById(imageId: UUID): ByteArray {
        cachedImage(imageId)?.let { return it }
        val imageBytes = imageRepository.findById(imageId)
            ?: throw NotFoundException(ValidationConstants.imageNotFound(imageId))
        cachePut(imageId, imageBytes)
        return imageBytes
    }

    suspend fun getImageByProductId(productId: UUID): Pair<UUID, ByteArray> {
        val imageId = imageRepository.findImageIdByProductId(productId)
            ?: throw NotFoundException(ValidationConstants.imageForProductNotFound(productId))
        return imageId to getImageById(imageId)
    }

    suspend fun addImage(productId: UUID, imageBytes: ByteArray): CreatedImageResponse {
        validateImageBytes(imageBytes)
        val createdImage = imageRepository.createForProduct(productId, imageBytes)
            ?: throw NotFoundException(ValidationConstants.productNotFound(productId))
        createdImage.replacedImageId?.let { cacheDelete(it) }
        return CreatedImageResponse(createdImage.imageId)
    }

    suspend fun replaceImage(imageId: UUID, imageBytes: ByteArray) {
        validateImageBytes(imageBytes)
        if (!imageRepository.replace(imageId, imageBytes)) {
            throw NotFoundException(ValidationConstants.imageNotFound(imageId))
        }
        cacheDelete(imageId)
    }

    suspend fun deleteImage(imageId: UUID) {
        if (!imageRepository.deleteById(imageId)) {
            throw NotFoundException(ValidationConstants.imageNotFound(imageId))
        }
        cacheDelete(imageId)
    }

    private suspend fun cachedImage(imageId: UUID): ByteArray? = cacheOperation("read", imageId) {
        imageCache.get(imageId)
    }

    private suspend fun cachePut(imageId: UUID, imageBytes: ByteArray) {
        cacheOperation("write", imageId) { imageCache.put(imageId, imageBytes) }
    }

    private suspend fun cacheDelete(imageId: UUID) {
        cacheOperation("invalidate", imageId) { imageCache.delete(imageId) }
    }

    private suspend fun <T> cacheOperation(operation: String, imageId: UUID, block: suspend () -> T): T? =
        try {
            block()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            logger.warn("Image cache {} failed for image {}", operation, imageId, exception)
            null
        }

    private fun validateImageBytes(imageBytes: ByteArray) {
        if (imageBytes.isEmpty()) {
            throw ValidationException(ValidationConstants.imageMustNotBeEmpty())
        }
    }

    private companion object {
        val logger: Logger = LoggerFactory.getLogger(ImageService::class.java)
    }
}
