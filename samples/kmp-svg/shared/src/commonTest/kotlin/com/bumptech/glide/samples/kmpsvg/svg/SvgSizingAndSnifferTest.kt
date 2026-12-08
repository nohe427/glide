package com.bumptech.glide.samples.kmpsvg.svg

import com.bumptech.glide.core.load.CoreOptions
import com.bumptech.glide.core.request.target.CoreTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import okio.Buffer

class SvgSizingAndSnifferTest {
    @Test
    fun oversizedIntrinsicDimensionsDownsamplePreservingAspectRatioWithoutOverflow() {
        val squareHuge = SvgParser.parse("<svg width='50000' height='50000'/>")
        assertEquals(FIFTY_THOUSAND_F, squareHuge.intrinsicWidth)
        assertEquals(FIFTY_THOUSAND_F, squareHuge.intrinsicHeight)
        assertEquals(MAX_EDGE, squareHuge.renderWidth)
        assertEquals(MAX_EDGE, squareHuge.renderHeight)
        assertEquals(
            MAX_EDGE to MAX_EDGE,
            SvgSizing.resolveDimensions(
                squareHuge,
                CoreTarget.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL,
            ),
        )

        val inchesHuge = SvgParser.parse("<svg width='1000in' height='500in'/>")
        assertEquals(MAX_EDGE, inchesHuge.renderWidth)
        assertEquals(HALF_MAX_EDGE, inchesHuge.renderHeight)
        assertEquals(
            SMALL_OVERRIDE to HALF_SMALL_OVERRIDE,
            SvgSizing.resolveDimensions(inchesHuge, SMALL_OVERRIDE, SMALL_OVERRIDE),
        )

        val scientificHuge = SvgParser.parse("<svg width='1e20' height='5e19'/>")
        assertEquals(MAX_EDGE, scientificHuge.renderWidth)
        assertEquals(HALF_MAX_EDGE, scientificHuge.renderHeight)
        assertEquals(
            MAX_EDGE to HALF_MAX_EDGE,
            SvgSizing.resolveDimensions(
                scientificHuge,
                CoreTarget.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL,
            ),
        )
        assertEquals(
            SMALL_OVERRIDE to HALF_SMALL_OVERRIDE,
            SvgSizing.resolveDimensions(scientificHuge, SMALL_OVERRIDE, CoreTarget.SIZE_ORIGINAL),
        )
    }

    @Test
    fun extremeAspectRatioDownsamplesWithinBudgetWithoutOverflow() {
        val extremeRatio =
            SvgParser.parse(
                "<svg width='1' height='10000000'>" +
                    "<rect width='1' height='10000000' fill='red'/></svg>"
            )
        assertEquals(1, extremeRatio.renderWidth)
        assertEquals(MAX_EDGE, extremeRatio.renderHeight)
        assertEquals(
            1 to MAX_EDGE,
            SvgSizing.resolveDimensions(
                extremeRatio,
                CoreTarget.SIZE_ORIGINAL,
                CoreTarget.SIZE_ORIGINAL,
            ),
        )
        assertEquals(
            1 to MAX_EDGE,
            SvgSizing.resolveDimensions(extremeRatio, OVERRIDE_HUNDRED, CoreTarget.SIZE_ORIGINAL),
        )
    }

    @Test
    fun normalCrispDimensionsAndSingleAxisOverridesStayBounded() {
        val fourK = SvgParser.parse("<svg width='3840' height='2160'/>")
        assertEquals(FOUR_K_WIDTH, fourK.renderWidth)
        assertEquals(FOUR_K_HEIGHT, fourK.renderHeight)
        assertEquals(
            FOUR_K_WIDTH to FOUR_K_HEIGHT,
            SvgSizing.resolveDimensions(fourK, CoreTarget.SIZE_ORIGINAL, CoreTarget.SIZE_ORIGINAL),
        )

        val doc640x960 = SvgParser.parse("<svg width='640' height='960'/>")
        assertEquals(
            SCALED_2_TO_3_WIDTH to MAX_EDGE,
            SvgSizing.resolveDimensions(doc640x960, Int.MAX_VALUE, Int.MAX_VALUE),
        )
        assertEquals(
            SCALED_2_TO_3_WIDTH to MAX_EDGE,
            SvgSizing.resolveDimensions(doc640x960, TEN_THOUSAND, CoreTarget.SIZE_ORIGINAL),
        )
        assertEquals(
            SCALED_2_TO_3_WIDTH to MAX_EDGE,
            SvgSizing.resolveDimensions(doc640x960, CoreTarget.SIZE_ORIGINAL, TEN_THOUSAND),
        )

        val extremeFloatDoc =
            SvgDocument(intrinsicWidth = Float.MIN_VALUE, intrinsicHeight = Float.MAX_VALUE, null)
        assertEquals(1, extremeFloatDoc.renderWidth)
        assertEquals(MAX_EDGE, extremeFloatDoc.renderHeight)
        assertEquals(
            1 to MAX_EDGE,
            SvgSizing.resolveDimensions(extremeFloatDoc, Int.MAX_VALUE, CoreTarget.SIZE_ORIGINAL),
        )
    }

    @Test
    fun withRenderSizeDocumentConstructorAndRasterizerEnforceBudget() {
        val doc =
            SvgParser.parse("<svg width='10' height='10'><rect width='10' height='10'/></svg>")
        val maxSquare = doc.withRenderSize(MAX_EDGE, MAX_EDGE)
        assertEquals(MAX_EDGE, maxSquare.renderWidth)
        assertEquals(MAX_EDGE, maxSquare.renderHeight)

        val invalidPairs =
            listOf(
                0 to OVERRIDE_HUNDRED,
                OVERRIDE_HUNDRED to 0,
                -1 to OVERRIDE_HUNDRED,
                (MAX_EDGE + 1) to 1,
                1 to (MAX_EDGE + 1),
                FIFTY_THOUSAND to FIFTY_THOUSAND,
            )
        for ((w, h) in invalidPairs) {
            assertFailsWith<IllegalArgumentException>("Expected withRenderSize($w, $h) to fail") {
                doc.withRenderSize(w, h)
            }
            assertFailsWith<IllegalArgumentException>("Expected SvgDocument(..., $w, $h) to fail") {
                SvgDocument(
                    intrinsicWidth = TEN_F,
                    intrinsicHeight = TEN_F,
                    viewBox = null,
                    renderWidth = w,
                    renderHeight = h,
                )
            }
            assertFailsWith<IllegalArgumentException>(
                "Expected rasterizeSvgToPlatformImage(..., $w, $h) to fail"
            ) {
                rasterizeSvgToPlatformImage(doc, w, h)
            }
        }
    }

    @Test
    fun decodersRejectOversizedXmlPayloadsBeforeReadingUnboundedUtf8() {
        val options = CoreOptions()
        val bufferedDecoder = SvgBufferedSourceDecoder()
        val byteDecoder = SvgByteArrayDecoder()

        val header = "<svg width='10' height='10'><!-- "
        val footer = " --></svg>"
        val oversizedPayload =
            buildString(MAX_SVG_XML_BYTES + EXTRA_PAYLOAD_BYTES) {
                append(header)
                repeat(MAX_SVG_XML_BYTES - header.length - footer.length + 1) { append('a') }
                append(footer)
            }
        val oversizedBytes = oversizedPayload.encodeToByteArray()
        assertTrue(oversizedBytes.size > MAX_SVG_XML_BYTES)

        val oversizedBuffer = Buffer().write(oversizedBytes)
        assertFailsWith<SvgParseException> {
            bufferedDecoder.decode(oversizedBuffer, OVERRIDE_HUNDRED, OVERRIDE_HUNDRED, options)
        }
        assertFailsWith<SvgParseException> {
            byteDecoder.decode(oversizedBytes, OVERRIDE_HUNDRED, OVERRIDE_HUNDRED, options)
        }
    }

    @Test
    fun snifferAndDecodersAcceptNamespacePrefixedSvg() {
        val validTags =
            listOf(
                "<svg width='10' height='10'/>",
                "<svg:svg xmlns:svg='http://www.w3.org/2000/svg' width='64' height='64'/>",
                "<ns:svg xmlns:ns='http://www.w3.org/2000/svg' width='32' height='32'/>",
                "<ns_1.2-a:svg/>",
                "<svg:svg>",
                "<svg:svg",
                "<ns:svg",
            )
        val bufferedDecoder = SvgBufferedSourceDecoder()
        val byteDecoder = SvgByteArrayDecoder()
        val options = CoreOptions()

        for (tag in validTags) {
            assertTrue(SvgParser.looksLikeSvg(tag), "Expected looksLikeSvg true for: $tag")
            val buf = Buffer().writeUtf8(tag)
            val sizeBefore = buf.size
            assertTrue(
                bufferedDecoder.handles(buf, options),
                "Expected BufferedSourceDecoder.handles true for: $tag",
            )
            assertEquals(sizeBefore, buf.size)
            assertTrue(
                byteDecoder.handles(tag.encodeToByteArray(), options),
                "Expected ByteArrayDecoder.handles true for: $tag",
            )
        }

        val namespacedDoc =
            SvgParser.parse(
                "<svg:svg xmlns:svg='http://www.w3.org/2000/svg' width='32' height='24'>" +
                    "<svg:rect width='32' height='24' fill='#ff0000'/></svg:svg>"
            )
        assertEquals(THIRTY_TWO_F, namespacedDoc.intrinsicWidth)
        assertEquals(TWENTY_FOUR_F, namespacedDoc.intrinsicHeight)
        assertIs<SvgElement.Rect>(namespacedDoc.elements.single())
    }

    @Test
    fun snifferAndDecodersRejectMalformedSvgRootTagNames() {
        val bufferedDecoder = SvgBufferedSourceDecoder()
        val byteDecoder = SvgByteArrayDecoder()
        val options = CoreOptions()
        val invalidTags =
            listOf(
                "<:svg/>",
                "<svg:/>",
                "<svg:>",
                "<svg:svg2/>",
                "<svg2/>",
                "<svg-extra/>",
                "<svg.extra/>",
                "<a:b:svg/>",
                "<1ns:svg/>",
                "<svg:sv",
                "<SVG/>",
                "<svg!/>",
            )
        for (bad in invalidTags) {
            assertFalse(SvgParser.looksLikeSvg(bad), "Expected looksLikeSvg false for: $bad")
            val buf = Buffer().writeUtf8(bad)
            val sizeBefore = buf.size
            assertFalse(
                bufferedDecoder.handles(buf, options),
                "Expected BufferedSourceDecoder.handles false for: $bad",
            )
            assertEquals(sizeBefore, buf.size)
            assertFalse(
                byteDecoder.handles(bad.encodeToByteArray(), options),
                "Expected ByteArrayDecoder.handles false for: $bad",
            )
        }
    }

    @Test
    fun snifferHandlesLeadingWhitespaceAndBomBeyond64BytesWithin8192Window() {
        val bufferedDecoder = SvgBufferedSourceDecoder()
        val byteDecoder = SvgByteArrayDecoder()
        val options = CoreOptions()

        val validPayloads =
            listOf(
                " ".repeat(SIXTY_FOUR) + "<svg width='10' height='10'/>",
                " \n\t\r".repeat(FIFTY) +
                    "<svg:svg xmlns:svg='http://www.w3.org/2000/svg' width='16' height='16'/>",
                "\uFEFF" + " ".repeat(FIVE_HUNDRED) + "<svg width='12' height='12'/>",
                "<!-- " + "x".repeat(FIVE_HUNDRED) + " -->\n<svg width='10' height='10'/>",
                " ".repeat(EIGHT_THOUSAND) + "<svg width='10' height='10'/>",
            )
        for (payload in validPayloads) {
            val buf = Buffer().writeUtf8(payload)
            val sizeBefore = buf.size
            assertTrue(bufferedDecoder.handles(buf, options))
            assertEquals(sizeBefore, buf.size)
            assertTrue(byteDecoder.handles(payload.encodeToByteArray(), options))
        }

        val tooMuchWhitespace = " ".repeat(PEEK_WINDOW_BYTES) + "<svg width='10' height='10'/>"
        assertFalse(bufferedDecoder.handles(Buffer().writeUtf8(tooMuchWhitespace), options))
        assertFalse(byteDecoder.handles(tooMuchWhitespace.encodeToByteArray(), options))

        val htmlAfterWhitespace = " ".repeat(TWO_HUNDRED) + "<html><body>hi</body></html>"
        assertFalse(bufferedDecoder.handles(Buffer().writeUtf8(htmlAfterWhitespace), options))
        assertFalse(byteDecoder.handles(htmlAfterWhitespace.encodeToByteArray(), options))

        val partialBom = byteArrayOf(UTF8_BOM_0, UTF8_BOM_1)
        assertFalse(bufferedDecoder.handles(Buffer().write(partialBom), options))
        assertFalse(byteDecoder.handles(partialBom, options))
    }

    @Test
    fun doctypeCommentsAndProcessingInstructionsWithQuotesSniffAndParseCleanly() {
        val bufferedDecoder = SvgBufferedSourceDecoder()
        val byteDecoder = SvgByteArrayDecoder()
        val options = CoreOptions()

        val simpleDoctypeSvg =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE svg [
                <!-- W3C's SVG DTD comment with unmatched ' and " and [brackets] > -->
            ]>
            <svg width="20" height="20"><rect width="10" height="10" fill="#00ff00"/></svg>
            """
                .trimIndent()

        assertTrue(SvgParser.looksLikeSvg(simpleDoctypeSvg))
        assertTrue(bufferedDecoder.handles(Buffer().writeUtf8(simpleDoctypeSvg), options))
        assertTrue(byteDecoder.handles(simpleDoctypeSvg.encodeToByteArray(), options))
        val simpleDoc = SvgParser.parse(simpleDoctypeSvg)
        assertEquals(TWENTY_F, simpleDoc.intrinsicWidth)
        assertIs<SvgElement.Rect>(simpleDoc.elements.single())

        val complexDoctypeSvg =
            """
            <!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN"
                "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd" [
                <!-- Don't break on 'apostrophes', "quotes", or > inside comments -->
                <?dtd-pi instruction="still's ok > [not end]" ?>
                <!ENTITY copyright "W3C's <!-- literal inside quotes -->">
            ]>
            <svg:svg xmlns:svg="http://www.w3.org/2000/svg" width="24" height="24">
                <svg:circle cx="12" cy="12" r="8" fill="#123456"/>
            </svg:svg>
            """
                .trimIndent()

        assertTrue(SvgParser.looksLikeSvg(complexDoctypeSvg))
        assertTrue(bufferedDecoder.handles(Buffer().writeUtf8(complexDoctypeSvg), options))
        assertTrue(byteDecoder.handles(complexDoctypeSvg.encodeToByteArray(), options))
        val complexDoc = SvgParser.parse(complexDoctypeSvg)
        assertEquals(TWENTY_FOUR_F, complexDoc.intrinsicWidth)
        assertIs<SvgElement.Circle>(complexDoc.elements.single())

        val unclosedCommentInDoctype = "<!DOCTYPE svg [ <!-- W3C's unclosed comment ]><svg/>"
        assertFalse(SvgParser.looksLikeSvg(unclosedCommentInDoctype))
        assertFailsWith<SvgParseException> { SvgParser.parse(unclosedCommentInDoctype) }

        val unclosedPiInDoctype = "<!DOCTYPE svg [ <?pi attr='1' ]><svg/>"
        assertFalse(SvgParser.looksLikeSvg(unclosedPiInDoctype))
        assertFailsWith<SvgParseException> { SvgParser.parse(unclosedPiInDoctype) }
    }

    private companion object {
        private const val MAX_EDGE = SvgSizing.MAX_RENDER_EDGE_PX
        private const val HALF_MAX_EDGE = MAX_EDGE / 2
        private const val SMALL_OVERRIDE = 300
        private const val HALF_SMALL_OVERRIDE = 150
        private const val OVERRIDE_HUNDRED = 100
        private const val FOUR_K_WIDTH = 3840
        private const val FOUR_K_HEIGHT = 2160
        private const val SCALED_2_TO_3_WIDTH = 2731
        private const val TEN_THOUSAND = 10_000
        private const val FIFTY_THOUSAND = 50_000
        private const val FIFTY_THOUSAND_F = 50_000f
        private const val TEN_F = 10f
        private const val TWENTY_F = 20f
        private const val TWENTY_FOUR_F = 24f
        private const val THIRTY_TWO_F = 32f
        private const val EXTRA_PAYLOAD_BYTES = 16
        private const val SIXTY_FOUR = 64
        private const val FIFTY = 50
        private const val TWO_HUNDRED = 200
        private const val FIVE_HUNDRED = 500
        private const val EIGHT_THOUSAND = 8000
        private const val PEEK_WINDOW_BYTES = 8192
        private const val UTF8_BOM_0 = 0xEF.toByte()
        private const val UTF8_BOM_1 = 0xBB.toByte()
    }
}
