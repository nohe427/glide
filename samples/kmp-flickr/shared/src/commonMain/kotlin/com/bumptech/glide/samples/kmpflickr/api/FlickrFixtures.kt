package com.bumptech.glide.samples.kmpflickr.api

/**
 * Metadata wrapper for a deterministic offline catalog photo entry, carrying searchable [tags] and
 * rendering parameters used by the offline `MockEngine`.
 */
data class FlickrPhotoFixture(
    val photo: FlickrPhoto,
    val tags: List<String>,
    val primaryRgb: Int,
    val secondaryRgb: Int,
    val isErrorFixture: Boolean = false,
)

/**
 * Deterministic offline Flickr catalog, `jsonFlickrApi(...)` JSON synthesizer, and resolution-aware
 * PNG payload factory used by [createOfflineFlickrMockEngine] so `:samples:kmp-flickr` and Compose
 * UI tests run deterministically with zero external network calls.
 */
@Suppress("MagicNumber")
object FlickrFixtures {
    const val DEFAULT_SEARCH_TERM: String = "airplane"
    const val SIMULATED_API_ERROR_QUERY: String = "api-error"
    const val ERROR_PHOTO_ID: String = "error-3"
    const val PRIMARY_AIRPLANE_PHOTO_ID: String = "5001001"
    const val SECOND_AIRPLANE_PHOTO_ID: String = "5001002"

    /** Marker pixel ARGB at `(0, 0)` for Flickr thumbnail size keys (`s`, `t`, `q`). */
    const val THUMBNAIL_MARKER_ARGB: Int = 0xFF00E5FF.toInt()

    /** Marker pixel ARGB at `(0, 0)` for Flickr medium size keys (`m`, `n`). */
    const val MEDIUM_MARKER_ARGB: Int = 0xFFFFC107.toInt()

    /** Marker pixel ARGB at `(0, 0)` for Flickr full-resolution size keys (`z`, `b`). */
    const val FULL_RES_MARKER_ARGB: Int = 0xFF22C55E.toInt()

    private const val THUMB_S_DIM_PX = 24
    private const val THUMB_T_DIM_PX = 32
    private const val THUMB_Q_DIM_PX = 48
    private const val MEDIUM_M_DIM_PX = 64
    private const val MEDIUM_N_DIM_PX = 80
    private const val FULL_Z_DIM_PX = 96
    private const val FULL_B_DIM_PX = 128

    private val SIZE_DIMENSIONS_BY_KEY: Map<String, Pair<Int, Int>> =
        mapOf(
            "s" to (THUMB_S_DIM_PX to THUMB_S_DIM_PX),
            "t" to (THUMB_T_DIM_PX to THUMB_T_DIM_PX),
            "q" to (THUMB_Q_DIM_PX to THUMB_Q_DIM_PX),
            "m" to (MEDIUM_M_DIM_PX to MEDIUM_M_DIM_PX),
            "n" to (MEDIUM_N_DIM_PX to MEDIUM_N_DIM_PX),
            "z" to (FULL_Z_DIM_PX to FULL_Z_DIM_PX),
            "b" to (FULL_B_DIM_PX to FULL_B_DIM_PX),
        )

    private val DEFAULT_CATALOG: List<FlickrPhotoFixture> =
        listOf(
            fixture(
                id = "5001001",
                owner = "glide-aviation",
                title = "Airplane Over Pacific Coast",
                server = "65535",
                farm = "66",
                secret = "a1b2c3",
                tags = listOf("airplane", "ocean", "sky"),
                primaryRgb = 0x1D4ED8,
                secondaryRgb = 0x0EA5E9,
            ),
            fixture(
                id = "5001002",
                owner = "glide-aviation",
                title = "Vintage Biplane Airplane",
                server = "65535",
                farm = "66",
                secret = "d4e5f6",
                tags = listOf("airplane", "vintage", "commons"),
                primaryRgb = 0x92400E,
                secondaryRgb = 0xF59E0B,
            ),
            fixture(
                id = "5001003",
                owner = "glide-aviation",
                title = "Airplane Wing at Sunset",
                server = "65534",
                farm = "66",
                secret = "b2c3d4",
                tags = listOf("airplane", "sunset", "clouds"),
                primaryRgb = 0xBE123C,
                secondaryRgb = 0xFB923C,
            ),
            FlickrPhotoFixture(
                photo =
                    FlickrPhoto(
                        id = ERROR_PHOTO_ID,
                        owner = "glide-sample",
                        title = "Hangar Sensor Error (HTTP 500)",
                        server = "error",
                        farm = "99",
                        secret = "error",
                    ),
                tags = listOf("airplane", "error", "hangar"),
                primaryRgb = 0x7F1D1D,
                secondaryRgb = 0xEF4444,
                isErrorFixture = true,
            ),
            fixture(
                id = "5001004",
                owner = "glide-aviation",
                title = "Cargo Airplane on Runway",
                server = "65533",
                farm = "66",
                secret = "c3d4e5",
                tags = listOf("airplane", "runway", "airport"),
                primaryRgb = 0x334155,
                secondaryRgb = 0x64748B,
            ),
            fixture(
                id = "5001005",
                owner = "glide-aviation",
                title = "Seaplane Airplane Bay Landing",
                server = "65532",
                farm = "66",
                secret = "e5f6a7",
                tags = listOf("airplane", "seaplane", "ocean"),
                primaryRgb = 0x0369A1,
                secondaryRgb = 0x38BDF8,
            ),
            fixture(
                id = "5001006",
                owner = "glide-aviation",
                title = "Mountain Pass Airplane View",
                server = "65531",
                farm = "66",
                secret = "f6a7b8",
                tags = listOf("airplane", "mountain", "alpine"),
                primaryRgb = 0x3730A3,
                secondaryRgb = 0x818CF8,
            ),
            fixture(
                id = "5001007",
                owner = "glide-aviation",
                title = "Night Flight Airplane Beacon",
                server = "65530",
                farm = "66",
                secret = "a7b8c9",
                tags = listOf("airplane", "night", "city"),
                primaryRgb = 0x1E1B4B,
                secondaryRgb = 0x6366F1,
            ),
            fixture(
                id = "5001008",
                owner = "glide-aviation",
                title = "Glider Airplane Ridge Soaring",
                server = "65529",
                farm = "66",
                secret = "b8c9d0",
                tags = listOf("airplane", "mountain", "glider"),
                primaryRgb = 0x0F766E,
                secondaryRgb = 0x2DD4BF,
            ),
            fixture(
                id = "5001009",
                owner = "glide-aviation",
                title = "Propeller Airplane Hangar Dawn",
                server = "65528",
                farm = "66",
                secret = "c9d0e1",
                tags = listOf("airplane", "dawn", "vintage"),
                primaryRgb = 0x7C2D12,
                secondaryRgb = 0xFB7185,
            ),
            fixture(
                id = "5001010",
                owner = "glide-aviation",
                title = "Jetliner Airplane Contrail",
                server = "65527",
                farm = "66",
                secret = "d0e1f2",
                tags = listOf("airplane", "sky", "jet"),
                primaryRgb = 0x1E40AF,
                secondaryRgb = 0x93C5FD,
            ),
            fixture(
                id = "5001011",
                owner = "glide-aviation",
                title = "Desert Airfield Airplane Taxi",
                server = "65526",
                farm = "66",
                secret = "e1f2a3",
                tags = listOf("airplane", "desert", "sunset"),
                primaryRgb = 0xB45309,
                secondaryRgb = 0xFBBF24,
            ),
            fixture(
                id = "5001012",
                owner = "glide-aviation",
                title = "Arctic Supply Airplane",
                server = "65525",
                farm = "66",
                secret = "f2a3b4",
                tags = listOf("airplane", "snow", "mountain"),
                primaryRgb = 0x0E7490,
                secondaryRgb = 0xE0F2FE,
            ),
            fixture(
                id = "5001013",
                owner = "glide-aviation",
                title = "Twin Engine Airplane Climb",
                server = "65524",
                farm = "66",
                secret = "a3b4c5",
                tags = listOf("airplane", "clouds"),
                primaryRgb = 0x4338CA,
                secondaryRgb = 0xA5B4FC,
            ),
            fixture(
                id = "5001014",
                owner = "glide-aviation",
                title = "Historic Mail Airplane",
                server = "65523",
                farm = "66",
                secret = "b4c5d6",
                tags = listOf("airplane", "commons", "history"),
                primaryRgb = 0x713F12,
                secondaryRgb = 0xD97706,
            ),
            fixture(
                id = "5001015",
                owner = "glide-aviation",
                title = "Coastal Patrol Airplane",
                server = "65522",
                farm = "66",
                secret = "c5d6e7",
                tags = listOf("airplane", "ocean", "coast"),
                primaryRgb = 0x155E75,
                secondaryRgb = 0x22D3EE,
            ),
            fixture(
                id = "5001016",
                owner = "glide-aviation",
                title = "Tarmac Refuel Airplane",
                server = "65521",
                farm = "66",
                secret = "d6e7f8",
                tags = listOf("airplane", "airport"),
                primaryRgb = 0x475569,
                secondaryRgb = 0x94A3B8,
            ),
            fixture(
                id = "5001017",
                owner = "glide-aviation",
                title = "Cloud Deck Airplane Horizon",
                server = "65520",
                farm = "66",
                secret = "e7f8a9",
                tags = listOf("airplane", "sunset", "horizon"),
                primaryRgb = 0x9D174D,
                secondaryRgb = 0xF472B6,
            ),
            fixture(
                id = "5002001",
                owner = "glide-nature",
                title = "Golden Sunset Over Cliffs",
                server = "65519",
                farm = "66",
                secret = "11aa22",
                tags = listOf("sunset", "ocean", "cliffs"),
                primaryRgb = 0x9F1239,
                secondaryRgb = 0xFDBA74,
            ),
            fixture(
                id = "5002002",
                owner = "glide-nature",
                title = "Misty Pine Forest Trail",
                server = "65518",
                farm = "66",
                secret = "22bb33",
                tags = listOf("forest", "mountain", "nature"),
                primaryRgb = 0x14532D,
                secondaryRgb = 0x4ADE80,
            ),
            fixture(
                id = "5002003",
                owner = "glide-nature",
                title = "Emerald Alpine Lake Reflection",
                server = "65517",
                farm = "66",
                secret = "33cc44",
                tags = listOf("mountain", "lake", "nature"),
                primaryRgb = 0x065F46,
                secondaryRgb = 0x34D399,
            ),
            fixture(
                id = "5002004",
                owner = "glide-urban",
                title = "Suspension Bridge at Sunset",
                server = "65516",
                farm = "66",
                secret = "44dd55",
                tags = listOf("bridge", "city", "sunset"),
                primaryRgb = 0x7E22CE,
                secondaryRgb = 0xF43F5E,
            ),
            fixture(
                id = "5002005",
                owner = "glide-urban",
                title = "Express Train Coastal Viaduct",
                server = "65515",
                farm = "66",
                secret = "55ee66",
                tags = listOf("train", "bridge", "ocean"),
                primaryRgb = 0x1E3A8A,
                secondaryRgb = 0x38BDF8,
            ),
            fixture(
                id = "5002006",
                owner = "glide-urban",
                title = "Downtown Tramway Sunset",
                server = "65514",
                farm = "66",
                secret = "66ff77",
                tags = listOf("city", "sunset", "tram"),
                primaryRgb = 0x86198F,
                secondaryRgb = 0xFB923C,
            ),
        )

    /** Canonical primary airplane fixture photo (first entry in [defaultCatalog]). */
    val PRIMARY_PHOTO: FlickrPhoto = DEFAULT_CATALOG.first().photo

    /** Intentional failure fixture photo (index 3 in [defaultCatalog]). */
    val ERROR_PHOTO: FlickrPhoto = DEFAULT_CATALOG.first { it.isErrorFixture }.photo

    /** Returns the full deterministic offline photo fixture catalog. */
    fun defaultCatalog(): List<FlickrPhotoFixture> = DEFAULT_CATALOG

    /** Returns all [FlickrPhoto] models in [defaultCatalog]. */
    fun defaultPhotos(): List<FlickrPhoto> = DEFAULT_CATALOG.map { it.photo }

    /**
     * Deterministically filters [catalog] by [queryText] (case-insensitive substring match against
     * photo title, tags, owner, and id). Blank queries return an empty list.
     */
    fun filterCatalog(
        queryText: String,
        catalog: List<FlickrPhotoFixture> = DEFAULT_CATALOG,
    ): List<FlickrPhotoFixture> {
        val trimmed = queryText.trim()
        if (trimmed.isEmpty()) {
            return emptyList()
        }
        val tokens = trimmed.lowercase().split(' ').filter { it.isNotEmpty() }
        return catalog.filter { entry ->
            tokens.all { token ->
                entry.photo.title.lowercase().contains(token) ||
                    entry.photo.owner.lowercase().contains(token) ||
                    entry.photo.id.lowercase().contains(token) ||
                    entry.tags.any { tag -> tag.lowercase().contains(token) }
            }
        }
    }

    /** Formats [photos] as a realistic `jsonFlickrApi({...})` JSONP payload. */
    fun toJsonFlickrApiResponse(
        photos: List<FlickrPhoto>,
        page: Int = 1,
        perPage: Int = FlickrApi.MAX_ITEMS_PER_PAGE,
    ): String {
        val sb = StringBuilder()
        sb.append("""jsonFlickrApi({"photos":{"page":""")
        sb.append(page)
        sb.append(""","pages":1,"perpage":""")
        sb.append(perPage)
        sb.append(""","total":""")
        sb.append(photos.size)
        sb.append(""","photo":[""")
        for ((index, photo) in photos.withIndex()) {
            if (index > 0) {
                sb.append(',')
            }
            sb.append("""{"id":"""")
            appendJsonEscaped(sb, photo.id)
            sb.append("""","owner":"""")
            appendJsonEscaped(sb, photo.owner)
            sb.append("""","secret":"""")
            appendJsonEscaped(sb, photo.secret)
            sb.append("""","server":"""")
            appendJsonEscaped(sb, photo.server)
            sb.append("""","farm":""")
            val numericFarm = photo.farm.toIntOrNull()
            if (numericFarm != null) {
                sb.append(numericFarm)
            } else {
                sb.append('"')
                appendJsonEscaped(sb, photo.farm)
                sb.append('"')
            }
            sb.append(""","title":"""")
            appendJsonEscaped(sb, photo.title)
            sb.append("""","ispublic":1,"isfriend":0,"isfamily":0}""")
        }
        sb.append("""]},"stat":"ok"})""")
        return sb.toString()
    }

    /** Returns the deterministic PNG pixel `(width, height)` generated for [sizeKey]. */
    fun dimensionsForSizeKey(sizeKey: String): Pair<Int, Int> =
        SIZE_DIMENSIONS_BY_KEY[sizeKey] ?: (FULL_B_DIM_PX to FULL_B_DIM_PX)

    /** Returns the deterministic marker pixel ARGB color for [sizeKey]. */
    fun markerArgbForSizeKey(sizeKey: String): Int =
        when (sizeKey) {
            "s",
            "t",
            "q" -> THUMBNAIL_MARKER_ARGB
            "m",
            "n" -> MEDIUM_MARKER_ARGB
            else -> FULL_RES_MARKER_ARGB
        }

    /** Returns `true` when [sizeKey] corresponds to a thumbnail resolution (`s`, `t`, `q`). */
    fun isThumbnailSizeKey(sizeKey: String): Boolean =
        sizeKey == "s" || sizeKey == "t" || sizeKey == "q"

    /** Returns `true` when [sizeKey] corresponds to a full/high resolution (`z`, `b`). */
    fun isFullResSizeKey(sizeKey: String): Boolean = sizeKey == "z" || sizeKey == "b"

    /**
     * Generates valid encoded RGBA PNG bytes for a Flickr static image [encodedPath], or returns
     * `null` when [encodedPath] targets an error fixture or is unrecognized.
     */
    fun imageBytesForPath(
        encodedPath: String,
        catalog: List<FlickrPhotoFixture> = DEFAULT_CATALOG,
    ): ByteArray? {
        val parsed = parsePhotoPath(encodedPath)
        val matchedFixture = parsed?.let { p -> catalog.firstOrNull { it.photo.id == p.photoId } }
        val shouldFail =
            parsed == null || matchedFixture?.isErrorFixture == true || isErrorPath(encodedPath)
        return if (shouldFail) {
            null
        } else {
            val (width, height) = dimensionsForSizeKey(parsed.sizeKey)
            val primaryRgb = matchedFixture?.primaryRgb ?: fallbackPrimaryRgb(parsed.photoId)
            val secondaryRgb = matchedFixture?.secondaryRgb ?: fallbackSecondaryRgb(parsed.photoId)
            OfflinePngEncoder.renderPhotoPng(
                width = width,
                height = height,
                primaryRgb = primaryRgb,
                secondaryRgb = secondaryRgb,
                tierMarkerArgb = markerArgbForSizeKey(parsed.sizeKey),
                seed = parsed.photoId.hashCode(),
            )
        }
    }

    /** Extracts the Flickr size key (e.g. `"s"`, `"m"`, `"b"`) from a photo URL [encodedPath]. */
    fun extractSizeKey(encodedPath: String): String? = parsePhotoPath(encodedPath)?.sizeKey

    /** Checks whether [encodedPath] corresponds to a simulated error fixture URL. */
    fun isErrorPath(encodedPath: String): Boolean {
        val normalized = encodedPath.lowercase()
        return normalized.contains("/error/") ||
            normalized.contains("error-") ||
            normalized.contains("_error_")
    }
}

private data class ParsedPhotoPath(val photoId: String, val sizeKey: String)

private const val JPG_EXT_LEN = 4
private const val MIN_PHOTO_STEM_PARTS = 3

private fun parsePhotoPath(encodedPath: String): ParsedPhotoPath? {
    val fileName = encodedPath.substringAfterLast('/')
    var result: ParsedPhotoPath? = null
    if (fileName.endsWith(".jpg", ignoreCase = true)) {
        val parts = fileName.dropLast(JPG_EXT_LEN).split('_')
        if (parts.size >= MIN_PHOTO_STEM_PARTS) {
            val sizeKey = parts.last()
            val photoId = parts.dropLast(2).joinToString("_")
            if (photoId.isNotEmpty() && sizeKey.isNotEmpty()) {
                result = ParsedPhotoPath(photoId = photoId, sizeKey = sizeKey)
            }
        }
    }
    return result
}

@Suppress("MagicNumber")
private fun fallbackPrimaryRgb(photoId: String): Int {
    val hash = photoId.hashCode()
    val r = 0x30 + ((hash ushr 16) and 0x7F)
    val g = 0x40 + ((hash ushr 8) and 0x7F)
    val b = 0x60 + (hash and 0x7F)
    return (r shl 16) or (g shl 8) or b
}

@Suppress("MagicNumber")
private fun fallbackSecondaryRgb(photoId: String): Int {
    val hash = photoId.hashCode() * 31
    val r = 0x60 + ((hash ushr 16) and 0x7F)
    val g = 0x30 + ((hash ushr 8) and 0x7F)
    val b = 0x40 + (hash and 0x7F)
    return (r shl 16) or (g shl 8) or b
}

private fun appendJsonEscaped(sb: StringBuilder, text: String) {
    for (ch in text) {
        when (ch) {
            '"' -> sb.append("""\"""")
            '\\' -> sb.append("""\\""")
            '\b' -> sb.append("""\b""")
            '\u000C' -> sb.append("""\f""")
            '\n' -> sb.append("""\n""")
            '\r' -> sb.append("""\r""")
            '\t' -> sb.append("""\t""")
            else -> sb.append(ch)
        }
    }
}

@Suppress("LongParameterList")
private fun fixture(
    id: String,
    owner: String,
    title: String,
    server: String,
    farm: String,
    secret: String,
    tags: List<String>,
    primaryRgb: Int,
    secondaryRgb: Int,
): FlickrPhotoFixture =
    FlickrPhotoFixture(
        photo =
            FlickrPhoto(
                id = id,
                owner = owner,
                title = title,
                server = server,
                farm = farm,
                secret = secret,
            ),
        tags = tags,
        primaryRgb = primaryRgb,
        secondaryRgb = secondaryRgb,
    )
