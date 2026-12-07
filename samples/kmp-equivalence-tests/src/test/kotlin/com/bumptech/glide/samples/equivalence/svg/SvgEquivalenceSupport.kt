package com.bumptech.glide.samples.equivalence.svg

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.samples.equivalence.EquivalenceGlide
import com.bumptech.glide.samples.equivalence.HttpFixtureResponse
import com.bumptech.glide.samples.kmpsvg.AndroidSvgPlatformContext
import com.bumptech.glide.samples.kmpsvg.SvgFixtures
import com.bumptech.glide.samples.kmpsvg.SvgRequestTracker
import com.bumptech.glide.samples.kmpsvg.createSvgGlideCore
import com.bumptech.glide.samples.svg.SvgModule
import io.ktor.http.HttpStatusCode
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.Collections
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory

/** Recorded offline SVG/image fetch handled by [LegacySvgUrlLoaderFactory]. */
internal data class LegacySvgFetchRecord(val url: String, val succeeded: Boolean)

/**
 * Deterministic offline `ModelLoader<GlideUrl, InputStream>` for legacy `:samples:svg` Glide loads.
 */
internal class LegacySvgUrlLoaderFactory(private val bytesByUrlOrPath: Map<String, ByteArray?>) :
    ModelLoaderFactory<GlideUrl, InputStream> {
    val records: MutableList<LegacySvgFetchRecord> = Collections.synchronizedList(ArrayList())

    override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> =
        object : ModelLoader<GlideUrl, InputStream> {
            override fun buildLoadData(
                model: GlideUrl,
                width: Int,
                height: Int,
                options: Options,
            ): ModelLoader.LoadData<InputStream> =
                ModelLoader.LoadData(
                    model,
                    OfflineSvgFetcher(model.toStringUrl(), bytesByUrlOrPath, records),
                )

            override fun handles(model: GlideUrl): Boolean = true
        }

    override fun teardown() = Unit

    private class OfflineSvgFetcher(
        private val urlString: String,
        private val bytesByUrlOrPath: Map<String, ByteArray?>,
        private val records: MutableList<LegacySvgFetchRecord>,
    ) : DataFetcher<InputStream> {
        private var stream: InputStream? = null

        override fun loadData(
            priority: Priority,
            callback: DataFetcher.DataCallback<in InputStream>,
        ) {
            val encodedPath = extractPath(urlString)
            val payload =
                if (urlString in bytesByUrlOrPath) {
                    bytesByUrlOrPath[urlString]
                } else {
                    bytesByUrlOrPath[encodedPath]
                }
            if (payload != null) {
                records.add(LegacySvgFetchRecord(url = urlString, succeeded = true))
                val opened = ByteArrayInputStream(payload)
                stream = opened
                callback.onDataReady(opened)
            } else {
                records.add(LegacySvgFetchRecord(url = urlString, succeeded = false))
                callback.onLoadFailed(IllegalStateException("Simulated HTTP 500 for $urlString"))
            }
        }

        override fun cleanup() {
            stream?.close()
            stream = null
        }

        override fun cancel() = Unit

        override fun getDataClass(): Class<InputStream> = InputStream::class.java

        override fun getDataSource(): DataSource = DataSource.REMOTE

        private fun extractPath(url: String): String {
            val schemeEnd = url.indexOf("://")
            val hostStart = if (schemeEnd >= 0) schemeEnd + SCHEME_PREFIX_LEN else 0
            val pathStart = url.indexOf('/', hostStart)
            return if (pathStart >= 0) url.substring(pathStart) else url
        }
    }

    private companion object {
        private const val SCHEME_PREFIX_LEN = 3
    }
}

internal fun initLegacySvgGlide(
    context: Context,
    urlLoaderFactory: LegacySvgUrlLoaderFactory,
): Glide {
    val module = SvgModule()
    val glide = EquivalenceGlide.initLegacyGlide(context)
    module.registerComponents(context, glide, glide.registry)
    glide.registry.replace(GlideUrl::class.java, InputStream::class.java, urlLoaderFactory)
    return glide
}

internal data class KmpSvgTestHarness(
    val core: GlideCore,
    val tracker: SvgRequestTracker,
    val cacheDirName: String,
)

internal fun createKmpSvgTestHarness(
    context: Context,
    extraRoutes: Map<String, HttpFixtureResponse> = emptyMap(),
    toySvgBytes: ByteArray = SvgFixtures.ANDROID_TOY_SVG.encodeToByteArray(),
): KmpSvgTestHarness {
    val tracker = SvgRequestTracker()
    val baseRoutes =
        mutableMapOf(
            SvgFixtures.REMOTE_VALID_URL to
                HttpFixtureResponse(bytes = toySvgBytes, contentType = SVG_MIME_TYPE),
            SvgFixtures.REMOTE_GEOMETRIC_URL to
                HttpFixtureResponse(
                    bytes = SvgFixtures.GEOMETRIC_SVG.encodeToByteArray(),
                    contentType = SVG_MIME_TYPE,
                ),
            SvgFixtures.REMOTE_MALFORMED_URL to
                HttpFixtureResponse(
                    bytes = SvgFixtures.MALFORMED_SVG.encodeToByteArray(),
                    contentType = SVG_MIME_TYPE,
                ),
            SvgFixtures.REMOTE_HTTP_ERROR_URL to
                HttpFixtureResponse(
                    bytes = "Simulated HTTP 500".encodeToByteArray(),
                    status = HttpStatusCode.InternalServerError,
                    contentType = "text/plain",
                ),
        )
    baseRoutes.putAll(extraRoutes)

    val httpClient =
        EquivalenceGlide.createKmpHttpClient(
            routes = baseRoutes,
            onRequest = { url ->
                val match = baseRoutes[url]
                val ok = match != null && match.status == HttpStatusCode.OK
                tracker.record(url = url, succeeded = ok)
            },
        )
    val cacheDirName = "kmp_svg_equiv_${System.nanoTime()}"
    val platformContext = AndroidSvgPlatformContext(context, diskCacheDirectoryName = cacheDirName)
    val core =
        createSvgGlideCore(
            platformContext = platformContext,
            httpClient = httpClient,
            closeClientOnShutdown = true,
        )
    return KmpSvgTestHarness(core = core, tracker = tracker, cacheDirName = cacheDirName)
}

internal fun cleanupKmpSvgCache(context: Context, cacheDirName: String) {
    val baseContext = context.applicationContext ?: context
    File(baseContext.cacheDir, cacheDirName).deleteRecursively()
}

/**
 * Namespace-aware [SAXParserFactory] matching Android's runtime `ExpatSAXParserFactory` default.
 *
 * `androidsvg:1.2.1` calls `SAXParserFactory.newInstance()` without calling
 * `setNamespaceAware(true)`; on Android devices Expat defaults to namespace-aware so `localName` is
 * populated, whereas OpenJDK defaults `isNamespaceAware = false` and leaves `localName = ""`.
 */
class NamespaceAwareSaxParserFactory : SAXParserFactory() {
    private val delegate: SAXParserFactory =
        newInstance(defaultFactoryClassName ?: DEFAULT_JDK_SAX_FACTORY, null).apply {
            isNamespaceAware = true
        }

    init {
        isNamespaceAware = true
    }

    override fun newSAXParser(): SAXParser = delegate.newSAXParser()

    override fun setFeature(name: String, value: Boolean) {
        delegate.setFeature(name, value)
    }

    override fun getFeature(name: String): Boolean = delegate.getFeature(name)

    companion object {
        private const val DEFAULT_JDK_SAX_FACTORY =
            "com.sun.org.apache.xerces.internal.jaxp.SAXParserFactoryImpl"
        @Volatile var defaultFactoryClassName: String? = null
    }
}

internal fun installNamespaceAwareSaxFactory(): String? {
    val previous = System.getProperty(SAX_FACTORY_PROPERTY)
    if (previous != NamespaceAwareSaxParserFactory::class.java.name) {
        NamespaceAwareSaxParserFactory.defaultFactoryClassName =
            SAXParserFactory.newInstance().javaClass.name
    }
    System.setProperty(SAX_FACTORY_PROPERTY, NamespaceAwareSaxParserFactory::class.java.name)
    return previous
}

internal fun restoreSaxFactory(previous: String?) {
    if (previous == null) {
        System.clearProperty(SAX_FACTORY_PROPERTY)
    } else {
        System.setProperty(SAX_FACTORY_PROPERTY, previous)
    }
}

private const val SAX_FACTORY_PROPERTY = "javax.xml.parsers.SAXParserFactory"
private const val SVG_MIME_TYPE = "image/svg+xml"
