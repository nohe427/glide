@file:OptIn(InternalResourceApi::class)

package com.bumptech.glide.compose.resources

import org.jetbrains.compose.resources.DensityQualifier
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.InternalResourceApi
import org.jetbrains.compose.resources.LanguageQualifier
import org.jetbrains.compose.resources.ResourceItem
import org.jetbrains.compose.resources.ThemeQualifier
import org.jetbrains.compose.resources.getResourceUri
import org.jetbrains.compose.resources.readResourceBytes

internal object TestRes {
    private const val ROOT = "composeResources/glide_test_resources/"

    suspend fun readBytes(path: String): ByteArray = readResourceBytes(ROOT + path)

    fun getUri(path: String): String = getResourceUri(ROOT + path)

    object drawable {
        val test_raster: DrawableResource by lazy {
            DrawableResource(
                id = "drawable:test_raster",
                items =
                    setOf(
                        ResourceItem(
                            qualifiers = setOf(ThemeQualifier.DARK),
                            path = "${ROOT}drawable-dark/test_raster.png",
                            offset = -1,
                            size = -1,
                        ),
                        ResourceItem(
                            qualifiers = setOf(LanguageQualifier("fr")),
                            path = "${ROOT}drawable-fr/test_raster.png",
                            offset = -1,
                            size = -1,
                        ),
                        ResourceItem(
                            qualifiers = emptySet(),
                            path = "${ROOT}drawable/test_raster.png",
                            offset = -1,
                            size = -1,
                        ),
                    ),
            )
        }

        val test_density_raster: DrawableResource by lazy {
            DrawableResource(
                id = "drawable:test_density_raster",
                items =
                    setOf(
                        ResourceItem(
                            qualifiers = setOf(DensityQualifier.MDPI),
                            path = "${ROOT}drawable-mdpi/test_density_raster.png",
                            offset = -1,
                            size = -1,
                        ),
                        ResourceItem(
                            qualifiers = setOf(DensityQualifier.XXHDPI),
                            path = "${ROOT}drawable-xxhdpi/test_density_raster.png",
                            offset = -1,
                            size = -1,
                        ),
                    ),
            )
        }

        val test_vector: DrawableResource by lazy {
            DrawableResource(
                id = "drawable:test_vector",
                items =
                    setOf(
                        ResourceItem(
                            qualifiers = emptySet(),
                            path = "${ROOT}drawable/test_vector.xml",
                            offset = -1,
                            size = -1,
                        )
                    ),
            )
        }
    }
}
