package com.bumptech.glide.samples.kmpsvg.svg

import com.bumptech.glide.core.CorePriority
import com.bumptech.glide.core.CoreRegistry
import com.bumptech.glide.core.GlideCore
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource
import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.load.data.CoreDataFetcher
import com.bumptech.glide.core.load.engine.cache.Sha256Digest
import com.bumptech.glide.core.load.model.CoreMultiModelLoaderFactory
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.BufferedSource

class SvgParserAndSizingTest {
    @Test
    fun parseAndroidToyHeaderCommentsAndSingleQuotedPaths() {
        val doc = SvgParser.parse(ANDROID_TOY_EXCERPT)

        assertEquals(640f, doc.intrinsicWidth)
        assertEquals(960f, doc.intrinsicHeight)
        assertNull(doc.viewBox)
        assertEquals(640, doc.renderWidth)
        assertEquals(960, doc.renderHeight)
        assertEquals(2, doc.elements.size)

        val firstPath = assertIs<SvgElement.Path>(doc.elements[0])
        assertEquals(SvgFillRule.EVEN_ODD, firstPath.style.fillRule)
        assertEquals(0xFF4E2A17.toInt(), firstPath.style.fillColor)
        assertEquals(0xFF4E2A17.toInt(), firstPath.style.strokeColor)
        assertEquals(0.5f, firstPath.style.strokeWidth)
        assertEquals(SvgLineCap.BUTT, firstPath.style.strokeLineCap)
        assertEquals(SvgLineJoin.MITER, firstPath.style.strokeLineJoin)
        assertEquals(1f, firstPath.style.opacity)
        assertEquals(1f, firstPath.style.strokeOpacity)
        assertTrue(firstPath.commands.any { it is SvgPathCommand.MoveTo })
        assertTrue(firstPath.commands.any { it is SvgPathCommand.LineTo })
        assertTrue(firstPath.commands.any { it is SvgPathCommand.QuadTo })
        assertTrue(firstPath.commands.any { it === SvgPathCommand.Close })
    }

    @Test
    fun parseAllElementsGroupInheritanceAndDefsSkipping() {
        val svg =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- leading comment -->
            <svg xmlns="http://www.w3.org/2000/svg"
                 width="100pt" height="50px" viewBox="0 0 200 100">
                <defs>
                    <linearGradient id="ignored"><stop offset="0%"/></linearGradient>
                    <rect id="defRect" x="0" y="0" width="99" height="99"/>
                </defs>
                <g opacity="0.5" fill="#ff0000" stroke="#00ff00" stroke-width="2"
                   transform="translate(10, 20) scale(2)">
                    <rect x="1" y="2" width="30" height="20" rx="4"/>
                    <circle cx="50" cy="50" r="15" style="fill:blue;fill-opacity:0.4"/>
                    <ellipse cx="80" cy="40" rx="12" ry="6"/>
                    <line x1="0" y1="0" x2="10" y2="10"
                          stroke-linecap="round" stroke-linejoin="bevel"/>
                    <polygon points="0,0 10,0 10,10"/>
                    <polyline points="0 0, 5 5, 10 0" fill="none" stroke-linejoin="round"/>
                </g>
            </svg>
            """
                .trimIndent()

        val doc = SvgParser.parse(svg)
        assertEquals(100f * (96f / 72f), doc.intrinsicWidth, 0.01f)
        assertEquals(50f, doc.intrinsicHeight, 0.01f)
        assertEquals(SvgViewBox(0f, 0f, 200f, 100f), doc.viewBox)
        assertEquals(1, doc.elements.size)

        val group = assertIs<SvgElement.Group>(doc.elements[0])
        assertEquals(0.5f, group.opacity)
        assertEquals(6, group.children.size)
        assertEquals(SvgMatrix(a = 2f, d = 2f, e = 10f, f = 20f), group.transform)

        val rect = assertIs<SvgElement.Rect>(group.children[0])
        assertEquals(4f, rect.rx)
        assertEquals(4f, rect.ry)
        assertEquals(0xFFFF0000.toInt(), rect.style.fillColor)
        assertEquals(0xFF00FF00.toInt(), rect.style.strokeColor)
        assertEquals(2f, rect.style.strokeWidth)

        val circle = assertIs<SvgElement.Circle>(group.children[1])
        assertEquals(0xFF0000FF.toInt(), circle.style.fillColor)
        assertEquals(0.4f, circle.style.fillOpacity)

        assertIs<SvgElement.Ellipse>(group.children[2])

        val line = assertIs<SvgElement.Line>(group.children[3])
        assertEquals(SvgLineCap.ROUND, line.style.strokeLineCap)
        assertEquals(SvgLineJoin.BEVEL, line.style.strokeLineJoin)

        val polygon = assertIs<SvgElement.Polyline>(group.children[4])
        assertTrue(polygon.closed)
        assertEquals(6, polygon.points.size)

        val polyline = assertIs<SvgElement.Polyline>(group.children[5])
        assertFalse(polyline.closed)
        assertNull(polyline.style.fillColor)
        assertEquals(SvgLineJoin.ROUND, polyline.style.strokeLineJoin)
    }

    @Test
    fun parseColorsVisibilityAndUnits() {
        val svg =
            """
            <svg width="2in" height="2.54cm">
                <rect width="10" height="10" fill="#abc"/>
                <rect width="10" height="10" fill="#f008"/>
                <rect width="10" height="10" fill="#11223344"/>
                <rect width="10" height="10" fill="rgba(255, 0, 128, 0.5)"/>
                <rect width="10" height="10" display="none"/>
                <g visibility="hidden">
                    <rect width="10" height="10"/>
                    <rect width="10" height="10" visibility="visible"/>
                </g>
            </svg>
            """
                .trimIndent()

        val doc = SvgParser.parse(svg)
        assertEquals(192f, doc.intrinsicWidth, 0.01f)
        assertEquals(96f, doc.intrinsicHeight, 0.01f)
        assertEquals(5, doc.elements.size)

        assertEquals(0xFFAABBCC.toInt(), assertIs<SvgElement.Rect>(doc.elements[0]).style.fillColor)
        assertEquals(0x88FF0000.toInt(), assertIs<SvgElement.Rect>(doc.elements[1]).style.fillColor)
        assertEquals(0x44112233, assertIs<SvgElement.Rect>(doc.elements[2]).style.fillColor)
        assertEquals(0x80FF0080.toInt(), assertIs<SvgElement.Rect>(doc.elements[3]).style.fillColor)

        val hiddenGroup = assertIs<SvgElement.Group>(doc.elements[4])
        assertFalse(assertIs<SvgElement.Rect>(hiddenGroup.children[0]).style.visible)
        assertTrue(assertIs<SvgElement.Rect>(hiddenGroup.children[1]).style.visible)
    }

    @Test
    fun parseAllPathCommandsAndCompactNumberTokens() {
        val d =
            "M.5.5 10.5 20.5 m5-5 5,5 H50 h10 V80 v-10 " +
                "C10 20 30 40 50 60 s10 10 20 0 Q10 10 20 20 t20 0 " +
                "A30 30 0 0190 50 a10 20 45 1,0 10,10 z"
        val svg = """<svg viewBox="0 0 200 200"><path d="$d"/></svg>"""

        val doc = SvgParser.parse(svg)
        val path = assertIs<SvgElement.Path>(doc.elements.single())
        val cmds = path.commands

        assertEquals(SvgPathCommand.MoveTo(0.5f, 0.5f), cmds[0])
        assertEquals(SvgPathCommand.LineTo(10.5f, 20.5f), cmds[1])
        assertEquals(SvgPathCommand.MoveTo(15.5f, 15.5f), cmds[2])
        assertEquals(SvgPathCommand.LineTo(20.5f, 20.5f), cmds[3])
        assertEquals(SvgPathCommand.LineTo(50f, 20.5f), cmds[4])
        assertEquals(SvgPathCommand.LineTo(60f, 20.5f), cmds[5])
        assertEquals(SvgPathCommand.LineTo(60f, 80f), cmds[6])
        assertEquals(SvgPathCommand.LineTo(60f, 70f), cmds[7])
        assertEquals(SvgPathCommand.CubicTo(10f, 20f, 30f, 40f, 50f, 60f), cmds[8])
        assertEquals(SvgPathCommand.CubicTo(70f, 80f, 60f, 70f, 70f, 60f), cmds[9])
        assertEquals(SvgPathCommand.QuadTo(10f, 10f, 20f, 20f), cmds[10])
        assertEquals(SvgPathCommand.QuadTo(30f, 30f, 40f, 20f), cmds[11])
        assertTrue(cmds.count { it is SvgPathCommand.CubicTo } > 2)
        assertEquals(SvgPathCommand.Close, cmds.last())
    }

    @Test
    fun parseTransformsRotateSkewAndMatrix() {
        val svg =
            """
            <svg width="100" height="100">
                <rect width="10" height="10" transform="rotate(90, 50, 50)"/>
                <rect width="10" height="10" transform="skewX(45) skewY(0)"/>
                <rect width="10" height="10" transform="matrix(1 0 0 1 12 -8)"/>
            </svg>
            """
                .trimIndent()

        val doc = SvgParser.parse(svg)
        assertEquals(3, doc.elements.size)

        val rotated = assertIs<SvgElement.Rect>(doc.elements[0])
        assertEquals(0f, rotated.transform.a, 0.001f)
        assertEquals(1f, rotated.transform.b, 0.001f)
        assertEquals(-1f, rotated.transform.c, 0.001f)
        assertEquals(0f, rotated.transform.d, 0.001f)
        assertEquals(100f, rotated.transform.e, 0.001f)
        assertEquals(0f, rotated.transform.f, 0.001f)

        val skewed = assertIs<SvgElement.Rect>(doc.elements[1])
        assertEquals(1f, skewed.transform.c, 0.001f)
        assertEquals(0f, skewed.transform.b, 0.001f)

        val matrixRect = assertIs<SvgElement.Rect>(doc.elements[2])
        assertEquals(SvgMatrix(1f, 0f, 0f, 1f, 12f, -8f), matrixRect.transform)
    }

    @Test
    fun resolveDimensionsPreservesAspectRatio() {
        val doc = SvgParser.parse(ANDROID_TOY_EXCERPT)

        assertEquals(
            640 to 960,
            SvgSizing.resolveDimensions(doc, CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
        )
        assertEquals(200 to 300, SvgSizing.resolveDimensions(doc, 300, 300))
        assertEquals(320 to 480, SvgSizing.resolveDimensions(doc, 320, 480))
        assertEquals(320 to 480, SvgSizing.resolveDimensions(doc, 320, CoreTarget.SIZE_ORIGINAL))
        assertEquals(200 to 300, SvgSizing.resolveDimensions(doc, CoreTarget.SIZE_ORIGINAL, 300))

        val resized = doc.withRenderSize(200, 300)
        assertEquals(200, resized.renderWidth)
        assertEquals(300, resized.renderHeight)
        assertFailsWith<IllegalArgumentException> { doc.withRenderSize(0, 100) }
    }

    @Test
    fun looksLikeSvgAndDecodersHandleStreamsWithoutConsumingNonSvg() {
        assertTrue(SvgParser.looksLikeSvg("<svg width='10' height='10'/>"))
        assertTrue(SvgParser.looksLikeSvg("<?xml version=\"1.0\"?><svg viewBox='0 0 10 10'/>"))
        assertTrue(SvgParser.looksLikeSvg(ANDROID_TOY_EXCERPT.take(256)))

        assertFalse(SvgParser.looksLikeSvg(""))
        assertFalse(SvgParser.looksLikeSvg("<html><body>hi</body></html>"))
        assertFalse(SvgParser.looksLikeSvg("<?xml version=\"1.0\"?><vector/>"))
        assertFalse(SvgParser.looksLikeSvg("\u0089PNG\r\n\u001a\n"))

        val decoder = SvgBufferedSourceDecoder()
        val options = CoreOptions()
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val pngBuffer = Buffer().write(pngBytes)
        assertFalse(decoder.handles(pngBuffer, options))
        assertEquals(6L, pngBuffer.size)

        val svgBuffer = Buffer().writeUtf8(ANDROID_TOY_EXCERPT)
        assertTrue(decoder.handles(svgBuffer, options))
        assertEquals(ANDROID_TOY_EXCERPT.encodeToByteArray().size.toLong(), svgBuffer.size)

        val decoded = decoder.decode(svgBuffer, 300, 300, options)
        assertEquals(200, decoded.get().renderWidth)
        assertEquals(300, decoded.get().renderHeight)

        val byteDecoder = SvgByteArrayDecoder()
        assertFalse(byteDecoder.handles(pngBytes, options))
        val svgBytes = ANDROID_TOY_EXCERPT.encodeToByteArray()
        assertTrue(byteDecoder.handles(svgBytes, options))
        val decodedBytes = byteDecoder.decode(svgBytes, 320, 480, options)
        assertEquals(320, decodedBytes.get().renderWidth)
        assertEquals(480, decodedBytes.get().renderHeight)
    }

    @Test
    fun localSvgModelLoaderAndGlideModuleRegisterSvgComponents() {
        val smallSvg = "<svg width='10' height='10'><rect width='10' height='10'/></svg>"
        val model = LocalSvgModel("toy", "Toy", smallSvg)
        val loader = LocalSvgModelLoader.Factory().build(CoreMultiModelLoaderFactory())
        assertTrue(loader.handles(model))

        val loadData = assertNotNull(loader.buildLoadData(model, 10, 10, CoreOptions()))
        assertEquals(CoreDataSource.LOCAL, loadData.fetcher.dataSource)

        val digest1 = Sha256Digest()
        val digest2 = Sha256Digest()
        loadData.sourceKey.updateDiskCacheKey(digest1)
        LocalSvgKey("toy", "<svg width='20' height='20'/>").updateDiskCacheKey(digest2)
        assertFalse(digest1.digest().contentEquals(digest2.digest()))
        assertNotEquals(loadData.sourceKey, LocalSvgKey("toy", "<svg width='20' height='20'/>"))

        var loadedSource: BufferedSource? = null
        loadData.fetcher.loadData(
            CorePriority.NORMAL,
            object : CoreDataFetcher.DataCallback<BufferedSource> {
                override fun onDataReady(data: BufferedSource?) {
                    loadedSource = data
                }

                override fun onLoadFailed(e: Exception) {
                    throw AssertionError("Unexpected failure", e)
                }
            },
        )
        assertEquals(model.svgContent, loadedSource?.readUtf8())
        loadData.fetcher.cleanup()

        val core = GlideCore.builder().registerModule(SvgGlideModule).build()
        try {
            val registry: CoreRegistry = core.registry
            assertNotNull(
                registry.getLoadPath(
                    BufferedSource::class,
                    SvgDocument::class,
                    PlatformImage::class,
                )
            )
            assertNotNull(
                registry.getLoadPath(ByteArray::class, SvgDocument::class, PlatformImage::class)
            )
        } finally {
            core.shutdown()
        }
    }

    @Test
    fun malformedSvgInputsThrowSvgParseException() {
        val invalidInputs =
            listOf(
                "",
                "   \n\t  ",
                "<html><body>not svg</body></html>",
                "<svg width='100' height='100'><g></svg>",
                "<svg width='100' height='100'><rect width=100/></svg>",
                "<svg width='0' height='100'/>",
                "<svg width='100' height='-5'/>",
                "<svg/>",
                "<svg viewBox='0 0 0 100'/>",
                "<svg viewBox='0 0 100 100'><path d='M 0 0 INVALID_CMD'/></svg>",
                "<svg viewBox='0 0 100 100'><path d='L 10 10'/></svg>",
                "<svg viewBox='0 0 100 100'><polygon points='0 10 20'/></svg>",
                "<svg viewBox='0 0 100 100'><rect width='10' height='10' fill='notacolor'/></svg>",
                "<svg viewBox='0 0 100 100'>" +
                    "<rect width='10' height='10' transform='bad(1)'/></svg>",
            )
        for (bad in invalidInputs) {
            assertFailsWith<SvgParseException>("Expected SvgParseException for: $bad") {
                SvgParser.parse(bad)
            }
        }
    }

    @Test
    fun parseCssColor4SlashAlphaAndCommaRgbColors() {
        val svg =
            """
            <svg width="10" height="10">
                <rect width="1" height="1" fill="rgb(255 0 128)"/>
                <rect width="1" height="1" fill="rgba(255 0 128)"/>
                <rect width="1" height="1" fill="rgb(255 0 128 / 0.5)"/>
                <rect width="1" height="1" fill="rgba(255 0 128 / 0.5)"/>
                <rect width="1" height="1" fill="rgb(255 0 128/0.5)"/>
                <rect width="1" height="1" fill="rgb(255 0 128 / 50%)"/>
                <rect width="1" height="1" fill="rgba(100% 0% 50% / 25%)"/>
                <rect width="1" height="1" fill="RGB(100% 50% 0%)"/>
                <rect width="1" height="1" fill="rgb(255, 0, 128)"/>
                <rect width="1" height="1" fill="rgb(255, 0, 128, 50%)"/>
                <rect width="1" height="1" fill="rgba(100%, 0%, 50%, 0.5)"/>
            </svg>
            """
                .trimIndent()

        val doc = SvgParser.parse(svg)
        val expectedColors =
            listOf(
                0xFFFF0080.toInt(),
                0xFFFF0080.toInt(),
                0x80FF0080.toInt(),
                0x80FF0080.toInt(),
                0x80FF0080.toInt(),
                0x80FF0080.toInt(),
                0x40FF0080,
                0xFFFF8000.toInt(),
                0xFFFF0080.toInt(),
                0x80FF0080.toInt(),
                0x80FF0080.toInt(),
            )
        assertEquals(expectedColors.size, doc.elements.size)
        for ((index, expected) in expectedColors.withIndex()) {
            val rect = assertIs<SvgElement.Rect>(doc.elements[index])
            assertEquals(expected, rect.style.fillColor, "Color mismatch at index $index")
        }
    }

    @Test
    fun rejectInvalidMixedRgbAndSignedHexColors() {
        val invalidColors =
            listOf(
                "#",
                "#12",
                "#12345",
                "#-12",
                "#-1234",
                "#-12345",
                "#+123",
                "#+123456",
                "#12g",
                "# 123",
                "rgb()",
                "rgb(   )",
                "rgb(255, 0)",
                "rgb(255, 0, 128,)",
                "rgb(255, 0, 128, 0.5, 1)",
                "rgb(255, 0 128)",
                "rgb(255, 0 128, 64)",
                "rgba(255, 0, 128 0.5)",
                "rgb(255, 0, 128 / 0.5)",
                "rgba(255, 0, 128 / 0.5)",
                "rgb(255 0 128 /)",
                "rgba(255 0 128 /   )",
                "rgb(255 0 128 / 0.5 / 0.5)",
                "rgb(255 0 128 0.5)",
                "rgb(255 0 / 0.5)",
                "rgb(255 0 128 64 / 0.5)",
                "rgb(/ 0.5)",
                "rgb(255 0 128 / 0.5 0.2)",
                "rgb(100 % 0% 0%)",
                "rgb(255 0 128 / 50 %)",
            )
        for (badColor in invalidColors) {
            assertFailsWith<SvgParseException>("Expected SvgParseException for: $badColor") {
                SvgParser.parse("<svg width='10' height='10'><rect fill='$badColor'/></svg>")
            }
        }
    }

    @Test
    fun styleInheritResolvesFromParentAndNotOwnMutatedPresentationAttributes() {
        val svg =
            """
            <svg width="100" height="100">
                <g opacity="0.5" fill="#ff0000" fill-opacity="0.7" fill-rule="evenodd"
                   stroke="#00ff00" stroke-width="4" stroke-opacity="0.6"
                   stroke-linecap="round" stroke-linejoin="bevel" stroke-miterlimit="8"
                   visibility="hidden">
                    <rect opacity="0.2" fill="#0000ff" fill-opacity="0.1" fill-rule="nonzero"
                          stroke="#ffff00" stroke-width="9" stroke-opacity="0.2"
                          stroke-linecap="square" stroke-linejoin="round" stroke-miterlimit="2"
                          visibility="visible"
                          style="opacity:inherit;fill:inherit;fill-opacity:inherit;
                                 fill-rule:inherit;stroke:inherit;stroke-width:inherit;
                                 stroke-opacity:inherit;stroke-linecap:inherit;
                                 stroke-linejoin:inherit;stroke-miterlimit:inherit;
                                 visibility:inherit"/>
                    <rect/>
                    <g>
                        <rect opacity="0.2" style="opacity:inherit"/>
                    </g>
                </g>
            </svg>
            """
                .trimIndent()

        val doc = SvgParser.parse(svg)
        val outerGroup = assertIs<SvgElement.Group>(doc.elements.single())
        val inheritedRect = assertIs<SvgElement.Rect>(outerGroup.children[0])
        assertEquals(0.5f, inheritedRect.style.opacity)
        assertEquals(0xFFFF0000.toInt(), inheritedRect.style.fillColor)
        assertEquals(0.7f, inheritedRect.style.fillOpacity)
        assertEquals(SvgFillRule.EVEN_ODD, inheritedRect.style.fillRule)
        assertEquals(0xFF00FF00.toInt(), inheritedRect.style.strokeColor)
        assertEquals(4f, inheritedRect.style.strokeWidth)
        assertEquals(0.6f, inheritedRect.style.strokeOpacity)
        assertEquals(SvgLineCap.ROUND, inheritedRect.style.strokeLineCap)
        assertEquals(SvgLineJoin.BEVEL, inheritedRect.style.strokeLineJoin)
        assertEquals(8f, inheritedRect.style.strokeMiterLimit)
        assertFalse(inheritedRect.style.visible)

        assertEquals(1f, assertIs<SvgElement.Rect>(outerGroup.children[1]).style.opacity)
        val nestedGroup = assertIs<SvgElement.Group>(outerGroup.children[2])
        assertEquals(1f, assertIs<SvgElement.Rect>(nestedGroup.children[0]).style.opacity)
    }

    @Test
    fun styleInheritHandlesDisplayAndDeclarationOrder() {
        val svg =
            """
            <svg width="100" height="100">
                <rect display="none" style="display:inherit"/>
                <g display="none">
                    <rect display="inline" style="display:inherit"/>
                </g>
                <g fill="#ff0000">
                    <rect style="fill:#0000ff;fill:inherit"/>
                    <rect style="fill:inherit;fill:#0000ff"/>
                </g>
            </svg>
            """
                .trimIndent()

        val doc = SvgParser.parse(svg)
        assertEquals(3, doc.elements.size)
        assertIs<SvgElement.Rect>(doc.elements[0])

        val hiddenParentGroup = assertIs<SvgElement.Group>(doc.elements[1])
        assertFalse(hiddenParentGroup.visible)
        assertTrue(hiddenParentGroup.children.isEmpty())

        val cascadeGroup = assertIs<SvgElement.Group>(doc.elements[2])
        assertEquals(
            0xFFFF0000.toInt(),
            assertIs<SvgElement.Rect>(cascadeGroup.children[0]).style.fillColor,
        )
        assertEquals(
            0xFF0000FF.toInt(),
            assertIs<SvgElement.Rect>(cascadeGroup.children[1]).style.fillColor,
        )
    }

    @Test
    fun nonFiniteLengthOverflowAndMissingDimensionOverflowThrowSvgParseException() {
        val overflowSvgs =
            listOf(
                "<svg width='1e38in' height='10'/>",
                "<svg width='10' height='1e38pc'/>",
                "<svg width='100' height='100'><rect width='1e38in' height='10'/></svg>",
                "<svg width='100' height='100'><rect width='1e38cm' height='10'/></svg>",
                "<svg width='100' height='100'><rect width='1e38mm' height='10'/></svg>",
                "<svg width='100' height='100'><rect width='3e38pt' height='10'/></svg>",
                "<svg width='100' height='100'><rect x='-1e38in' width='10' height='10'/></svg>",
                "<svg width='100' height='100'>" +
                    "<rect width='10' height='10' stroke-width='1e38in'/></svg>",
                "<svg width='200' height='200'><rect width='2e38%' height='10'/></svg>",
                "<svg width='500' height='500'><rect width='1e38%' height='10'/></svg>",
                "<svg viewBox='0 0 1e38 1e38' width='500%' height='100%'/>",
                "<svg width='1e38' viewBox='0 0 1 100'/>",
            )
        for (badSvg in overflowSvgs) {
            assertFailsWith<SvgParseException>("Expected SvgParseException for: $badSvg") {
                SvgParser.parse(badSvg)
            }
        }
    }

    @Test
    fun percentageChildShapeLengthsResolveAgainstViewBoxAndStrokeDiagonal() {
        val viewBoxSvg =
            """
            <svg width="400" height="200" viewBox="0 0 200 100">
                <rect x="10%" y="20%" width="50%" height="80%" rx="5%" ry="10%"
                      stroke-width="10%"/>
                <circle cx="50%" cy="50%" r="40%"/>
                <ellipse cx="25%" cy="75%" rx="10%" ry="20%"/>
                <line x1="10%" y1="20%" x2="90%" y2="80%"/>
                <g stroke-width="20%">
                    <rect width="10%" height="10%"/>
                </g>
                <rect x="-10%" width="10%" height="10%"/>
            </svg>
            """
                .trimIndent()

        val vbDoc = SvgParser.parse(viewBoxSvg)
        val expectedDiagonal = (hypot(200.0, 100.0) / sqrt(2.0)).toFloat()

        val rect = assertIs<SvgElement.Rect>(vbDoc.elements[0])
        assertEquals(20f, rect.x, 0.001f)
        assertEquals(20f, rect.y, 0.001f)
        assertEquals(100f, rect.width, 0.001f)
        assertEquals(80f, rect.height, 0.001f)
        assertEquals(10f, rect.rx, 0.001f)
        assertEquals(10f, rect.ry, 0.001f)
        assertEquals(0.1f * expectedDiagonal, rect.style.strokeWidth, 0.001f)

        val circle = assertIs<SvgElement.Circle>(vbDoc.elements[1])
        assertEquals(100f, circle.cx, 0.001f)
        assertEquals(50f, circle.cy, 0.001f)
        assertEquals(0.4f * expectedDiagonal, circle.r, 0.001f)

        val ellipse = assertIs<SvgElement.Ellipse>(vbDoc.elements[2])
        assertEquals(50f, ellipse.cx, 0.001f)
        assertEquals(75f, ellipse.cy, 0.001f)
        assertEquals(20f, ellipse.rx, 0.001f)
        assertEquals(20f, ellipse.ry, 0.001f)

        val line = assertIs<SvgElement.Line>(vbDoc.elements[3])
        assertEquals(20f, line.x1, 0.001f)
        assertEquals(20f, line.y1, 0.001f)
        assertEquals(180f, line.x2, 0.001f)
        assertEquals(80f, line.y2, 0.001f)

        val group = assertIs<SvgElement.Group>(vbDoc.elements[4])
        val groupRect = assertIs<SvgElement.Rect>(group.children[0])
        assertEquals(0.2f * expectedDiagonal, groupRect.style.strokeWidth, 0.001f)
        assertEquals(20f, groupRect.width, 0.001f)
        assertEquals(10f, groupRect.height, 0.001f)
        assertEquals(-20f, assertIs<SvgElement.Rect>(vbDoc.elements[5]).x, 0.001f)
    }

    @Test
    fun percentageChildLengthsResolveAgainstViewportAndRejectInvalidPercents() {
        val noViewBoxSvg =
            """
            <svg width="2in" height="100px">
                <rect width="100%" height="100%"/>
            </svg>
            """
                .trimIndent()
        val viewportDoc = SvgParser.parse(noViewBoxSvg)
        val fullRect = assertIs<SvgElement.Rect>(viewportDoc.elements.single())
        assertEquals(192f, fullRect.width, 0.001f)
        assertEquals(100f, fullRect.height, 0.001f)

        val squareViewportDoc =
            SvgParser.parse(
                "<svg width='100' height='100'>" +
                    "<circle cx='50%' cy='50%' r='40%' stroke-width='10%'/></svg>"
            )
        val squareCircle = assertIs<SvgElement.Circle>(squareViewportDoc.elements.single())
        assertEquals(50f, squareCircle.cx, 0.001f)
        assertEquals(50f, squareCircle.cy, 0.001f)
        assertEquals(40f, squareCircle.r, 0.001f)
        assertEquals(10f, squareCircle.style.strokeWidth, 0.001f)

        val invalidPercents =
            listOf(
                "<svg width='50%' height='50%'/>",
                "<svg width='100' height='100'><rect width='-10%' height='10'/></svg>",
                "<svg width='100' height='100'><circle r='-5%'/></svg>",
                "<svg width='100' height='100'>" +
                    "<rect width='10' height='10' stroke-width='-10%'/></svg>",
            )
        for (badPercent in invalidPercents) {
            assertFailsWith<SvgParseException>("Expected SvgParseException for: $badPercent") {
                SvgParser.parse(badPercent)
            }
        }
    }

    private companion object {
        private const val ANDROID_TOY_EXCERPT =
            """<!-- Created with clker.com Auto tracing tool http://www.clker.com) -->
<!-- from: http://www.clker.com/clipart-android-toy-h.html -->
<svg
   xmlns='http://www.w3.org/2000/svg'
   width='640.000000'
   height='960.000000'>
<path style='opacity:1;fill:#4E2A17;fill-rule:evenodd;stroke:#4E2A17;
stroke-width:0.5px;stroke-linecap:butt;stroke-linejoin:miter;stroke-opacity:1;'
d='M 379.0 721.0 L 381.0 721.5 Q 397.0 732.5 403.0 731.0 z
M 152.2 831.2 Q 152.5 831.0 152.8 831.2 Q 153.0 831.5 152.5 831.5 z
'/>
<path style='opacity:1;fill:#86AC4C;fill-rule:evenodd;stroke:#86AC4C;
stroke-width:0.5px;stroke-linecap:butt;stroke-linejoin:miter;stroke-opacity:1;'
d='M 437.8 270.0 L 438.0 270.0 L 438.8 271.0 z'/>
</svg>
"""
    }
}
