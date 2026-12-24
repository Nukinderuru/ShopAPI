package com.nukinderuru

import com.nukinderuru.data.cache.ImageCache
import com.nukinderuru.data.repository.ImageRepository
import com.nukinderuru.domain.exception.NotFoundException
import com.nukinderuru.domain.service.ImageService
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ImageCacheServiceTest {
    private val imageId = UUID.fromString("550e8400-e29b-41d4-a716-446655440401")
    private val productId = UUID.fromString("550e8400-e29b-41d4-a716-446655440400")
    private val bytes = byteArrayOf(1, 2, 3)
    private val repository = RecordingImageRepository(imageId, productId, bytes)
    private val cache = RecordingImageCache(repository.operations)
    private val service = ImageService(repository, cache)

    @Test
    fun `get image by id caches database bytes and uses cache on next request`() = runTest {
        assertContentEquals(bytes, service.getImageById(imageId))
        repository.imageReads = 0

        assertContentEquals(bytes, service.getImageById(imageId))

        assertEquals(0, repository.imageReads)
        assertEquals(1, cache.putCalls)
    }

    @Test
    fun `get image by product verifies relationship before reading cache`() = runTest {
        cache.values[imageId] = bytes

        val result = service.getImageByProductId(productId)

        assertEquals(imageId, result.first)
        assertContentEquals(bytes, result.second)
        assertEquals(listOf("relationship", "cache:$imageId"), repository.operations)
    }

    @Test
    fun `get image by product does not read cache when relationship is absent`() = runTest {
        repository.relatedImageId = null

        assertFailsWith<NotFoundException> { service.getImageByProductId(productId) }

        assertEquals(0, cache.getCalls)
    }

    @Test
    fun `replacing image invalidates cached bytes`() = runTest {
        cache.values[imageId] = bytes

        service.replaceImage(imageId, byteArrayOf(4, 5))

        assertEquals(1, cache.deleteCalls)
        assertEquals(null, cache.values[imageId])
    }

    @Test
    fun `database remains available when cache read fails`() = runTest {
        cache.failReads = true

        assertContentEquals(bytes, service.getImageById(imageId))

        assertEquals(1, repository.imageReads)
    }

    @Test
    fun `deleting image invalidates cached bytes after repository deletion`() = runTest {
        cache.values[imageId] = bytes

        service.deleteImage(imageId)

        assertEquals(null, cache.values[imageId])
        assertEquals(1, cache.deleteCalls)
    }

    @Test
    fun `adding image invalidates replaced image cache entry`() = runTest {
        cache.values[imageId] = bytes

        service.addImage(productId, byteArrayOf(9))

        assertEquals(1, cache.deleteCalls)
        assertEquals(null, cache.values[imageId])
    }

    @Test
    fun `missing image is not inserted into cache`() = runTest {
        val unknownImageId = UUID.fromString("550e8400-e29b-41d4-a716-446655440499")

        assertFailsWith<NotFoundException> { service.getImageById(unknownImageId) }

        assertEquals(0, cache.putCalls)
    }
}

private class RecordingImageCache(private val operations: MutableList<String>) : ImageCache {
    val values = mutableMapOf<UUID, ByteArray>()
    var getCalls = 0
    var putCalls = 0
    var deleteCalls = 0
    var failReads = false

    override suspend fun get(imageId: UUID): ByteArray? {
        getCalls++
        operations += "cache:$imageId"
        check(!failReads) { "Redis unavailable" }
        return values[imageId]
    }

    override suspend fun put(imageId: UUID, imageBytes: ByteArray) {
        putCalls++
        values[imageId] = imageBytes
    }

    override suspend fun delete(imageId: UUID) {
        deleteCalls++
        values.remove(imageId)
    }
}

private class RecordingImageRepository(
    private val imageId: UUID,
    private val productId: UUID,
    private val imageBytes: ByteArray
) : ImageRepository {
    var relatedImageId: UUID? = imageId
    var imageReads = 0
    val operations = mutableListOf<String>()

    override suspend fun findById(imageId: UUID): ByteArray? {
        imageReads++
        operations += "image:$imageId"
        return imageBytes.takeIf { imageId == this.imageId }
    }

    override suspend fun findImageIdByProductId(productId: UUID): UUID? {
        operations += "relationship"
        return relatedImageId.takeIf { productId == this.productId }
    }

    override suspend fun createForProduct(productId: UUID, imageBytes: ByteArray): ImageRepository.CreatedImage? =
        ImageRepository.CreatedImage(imageId, relatedImageId).takeIf { productId == this.productId }

    override suspend fun replace(imageId: UUID, imageBytes: ByteArray): Boolean = imageId == this.imageId

    override suspend fun deleteById(imageId: UUID): Boolean = imageId == this.imageId
}
