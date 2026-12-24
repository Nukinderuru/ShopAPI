package com.nukinderuru

import com.nukinderuru.api.dtos.request.CreateProductRequest
import com.nukinderuru.api.routes.imageRoutes
import com.nukinderuru.common.config.configureSerialization
import com.nukinderuru.common.config.configureStatusPages
import com.nukinderuru.data.cache.LettuceImageCache
import com.nukinderuru.data.db.dao.AddressTable
import com.nukinderuru.data.db.dao.ImageTable
import com.nukinderuru.data.db.dao.ProductTable
import com.nukinderuru.data.db.dao.SupplierTable
import com.nukinderuru.data.repository.ExposedImageRepository
import com.nukinderuru.data.repository.ExposedProductRepository
import com.nukinderuru.domain.service.ImageService
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisURI
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.math.BigDecimal
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ImageRoutesRedisUnavailableIntegrationTest {
    @Test
    fun `image route serves postgres bytes when redis is unavailable at api startup`() = testApplication {
        val postgres = PostgreSQLContainer<Nothing>(DockerImageName.parse("postgres:16-alpine"))
        postgres.start()
        val redisClient = RedisClient.create(RedisURI.Builder.redis("127.0.0.1", 1).build())
        try {
            val database = Database.connect(
                url = postgres.jdbcUrl,
                driver = postgres.driverClassName,
                user = postgres.username,
                password = postgres.password
            )
            transaction(database) {
                SchemaUtils.create(AddressTable, SupplierTable, ImageTable, ProductTable)
            }
            val imageRepository = ExposedImageRepository(database)
            val productRepository = ExposedProductRepository(database)
            val productId = productRepository.create(
                CreateProductRequest(
                    name = "Toaster",
                    category = "Kitchen",
                    price = BigDecimal("99.99"),
                    availableStock = 5,
                    lastUpdateDate = LocalDate.of(2024, 1, 1),
                    supplierId = null,
                    imageId = null
                )
            )
            val imageId = requireNotNull(imageRepository.createForProduct(productId, byteArrayOf(3, 1, 4))).imageId
            val imageService = ImageService(imageRepository, LettuceImageCache(redisClient, 600))

            environment { config = MapApplicationConfig() }
            application {
                configureSerialization()
                configureStatusPages()
                install(Koin) { modules(module { single { imageService } }) }
                routing {
                    route("/api/v1") { imageRoutes() }
                }
            }

            val response = client.get("/api/v1/images/$imageId")
            val productImageResponse = client.get("/api/v1/products/$productId/image")

            assertEquals(HttpStatusCode.OK, response.status)
            assertContentEquals(byteArrayOf(3, 1, 4), response.readRawBytes())
            assertEquals(HttpStatusCode.OK, productImageResponse.status)
            assertContentEquals(byteArrayOf(3, 1, 4), productImageResponse.readRawBytes())
        } finally {
            redisClient.shutdown()
            postgres.stop()
        }
    }
}
