package com.bumptech.glide.samples.kmpsvg.svg

import kotlin.math.hypot
import kotlin.math.sqrt

private const val VIEWBOX_COMPONENT_COUNT = 4
private const val VIEWBOX_IDX_WIDTH = 2
private const val VIEWBOX_IDX_HEIGHT = 3
private const val MAX_NESTING_DEPTH = 256
private const val DIAGONAL_VARIANCE_DIVISOR = 2.0

private val SKIPPED_SUBTREE_TAGS =
    setOf(
        "defs",
        "title",
        "desc",
        "metadata",
        "style",
        "clipPath",
        "mask",
        "linearGradient",
        "radialGradient",
        "pattern",
        "symbol",
    )

/** Pure-KMP SVG XML parser producing an immutable [SvgDocument] AST. */
object SvgParser {
    /**
     * Parses [svgXml] into an [SvgDocument].
     *
     * @throws SvgParseException on empty input, non-`<svg>` root, malformed XML, invalid
     *   attribute/style/path syntax, or non-positive effective viewport dimensions.
     */
    fun parse(svgXml: String): SvgDocument {
        if (svgXml.isBlank()) {
            throw SvgParseException("SVG input is empty")
        }
        val reader = SvgXmlReader(svgXml)
        reader.skipBomAndProlog()
        val rootTag = reader.readOpenTag()
        if (localXmlName(rootTag.name) != "svg") {
            throw SvgParseException("Expected <svg> root element, found <${rootTag.name}>")
        }
        val viewport = resolveRootViewport(rootTag.attributes)
        val rootStyle =
            resolveElementStyle(
                parentInherited = SvgStyle(),
                attributes = rootTag.attributes,
                parentDisplayVisible = true,
                percentDiagonal = viewport.lengthBasis.diagonal,
            )
        val elements =
            if (rootTag.selfClosing) {
                emptyList()
            } else {
                parseChildElements(
                    reader = reader,
                    parentTagName = rootTag.name,
                    parentStyle = rootStyle,
                    lengthBasis = viewport.lengthBasis,
                    depth = 1,
                )
            }
        reader.skipTrailingMisc()
        val visibleElements = if (rootStyle.displayVisible) elements else emptyList()
        return SvgDocument(
            intrinsicWidth = viewport.width,
            intrinsicHeight = viewport.height,
            viewBox = viewport.viewBox,
            elements = visibleElements,
        )
    }

    /**
     * Returns `true` when [prefix] begins with an SVG prolog (optional BOM, whitespace, XML
     * declaration, comments, DOCTYPE) followed by an `<svg` root element token.
     */
    fun looksLikeSvg(prefix: String): Boolean = checkLooksLikeSvgPrefix(prefix)
}

private class RootViewport(
    val width: Float,
    val height: Float,
    val viewBox: SvgViewBox?,
    val lengthBasis: SvgLengthBasis,
)

private fun resolveRootViewport(attrs: Map<String, String>): RootViewport {
    val viewBox = attrs["viewBox"]?.let(::parseViewBox)
    val rawWidth =
        attrs["width"]?.let {
            parseSvgLength(
                raw = it,
                fieldName = "svg.width",
                allowPercent = viewBox != null,
                percentBase = viewBox?.width ?: 0f,
            )
        }
    val rawHeight =
        attrs["height"]?.let {
            parseSvgLength(
                raw = it,
                fieldName = "svg.height",
                allowPercent = viewBox != null,
                percentBase = viewBox?.height ?: 0f,
            )
        }
    val width = rawWidth ?: resolveMissingDimension(rawHeight, viewBox?.width, viewBox?.height)
    val height = rawHeight ?: resolveMissingDimension(rawWidth, viewBox?.height, viewBox?.width)
    if (!isPositiveFinite(width) || !isPositiveFinite(height)) {
        throw SvgParseException(
            "SVG root must have positive effective viewport, got ${width}x$height"
        )
    }
    val resolvedWidth = checkNotNull(width)
    val resolvedHeight = checkNotNull(height)
    val basisWidth = viewBox?.width ?: resolvedWidth
    val basisHeight = viewBox?.height ?: resolvedHeight
    val diagonal =
        (hypot(basisWidth.toDouble(), basisHeight.toDouble()) / sqrt(DIAGONAL_VARIANCE_DIVISOR))
            .toFloat()
    if (!diagonal.isFinite()) {
        throw SvgParseException("Non-finite SVG viewport diagonal for ${basisWidth}x$basisHeight")
    }
    return RootViewport(
        width = resolvedWidth,
        height = resolvedHeight,
        viewBox = viewBox,
        lengthBasis = SvgLengthBasis(width = basisWidth, height = basisHeight, diagonal = diagonal),
    )
}

private fun isPositiveFinite(value: Float?): Boolean =
    value != null && value > 0f && value.isFinite()

private fun resolveMissingDimension(otherDim: Float?, vbTarget: Float?, vbOther: Float?): Float? =
    when {
        vbTarget == null || vbOther == null -> null
        otherDim != null ->
            (otherDim.toDouble() * (vbTarget.toDouble() / vbOther.toDouble())).toFloat()
        else -> vbTarget
    }

private fun parseViewBox(raw: String): SvgViewBox {
    val numbers = parseSvgNumberList(raw, "svg.viewBox")
    if (numbers.size != VIEWBOX_COMPONENT_COUNT) {
        throw SvgParseException("viewBox must contain 4 numbers, got '${raw.trim()}'")
    }
    val vb =
        SvgViewBox(
            minX = numbers[0],
            minY = numbers[1],
            width = numbers[VIEWBOX_IDX_WIDTH],
            height = numbers[VIEWBOX_IDX_HEIGHT],
        )
    if (vb.width <= 0f || vb.height <= 0f) {
        throw SvgParseException("viewBox width and height must be positive: $vb")
    }
    return vb
}

private fun parseChildElements(
    reader: SvgXmlReader,
    parentTagName: String,
    parentStyle: ResolvedStyleResult,
    lengthBasis: SvgLengthBasis,
    depth: Int,
): List<SvgElement> {
    if (depth > MAX_NESTING_DEPTH) {
        throw SvgParseException("Maximum SVG nesting depth exceeded")
    }
    val elements = ArrayList<SvgElement>()
    while (true) {
        val closeName = reader.nextChildOrCloseTag(parentTagName)
        if (closeName != null) {
            reader.verifyClosingTag(expected = parentTagName, actual = closeName)
            return elements
        }
        val tag = reader.readOpenTag()
        val parsed = parseElementNode(reader, tag, parentStyle, lengthBasis, depth)
        if (parsed != null) {
            elements.add(parsed)
        }
    }
}

private fun parseElementNode(
    reader: SvgXmlReader,
    tag: XmlOpenTag,
    parentStyle: ResolvedStyleResult,
    lengthBasis: SvgLengthBasis,
    depth: Int,
): SvgElement? {
    val local = localXmlName(tag.name)
    if (local in SKIPPED_SUBTREE_TAGS) {
        if (!tag.selfClosing) {
            reader.skipSubtree(tag.name, depth + 1)
        }
        return null
    }
    val resolved =
        resolveElementStyle(
            parentInherited = parentStyle.style,
            attributes = tag.attributes,
            parentDisplayVisible = parentStyle.displayVisible,
            percentDiagonal = lengthBasis.diagonal,
        )
    val transform = tag.attributes["transform"]?.let(::parseSvgTransform) ?: SvgMatrix.IDENTITY
    return if (local == "g") {
        val children =
            if (tag.selfClosing) {
                emptyList()
            } else {
                parseChildElements(reader, tag.name, resolved, lengthBasis, depth + 1)
            }
        SvgElement.Group(
            transform = transform,
            opacity = resolved.style.opacity,
            visible = resolved.displayVisible,
            children = children,
        )
    } else {
        if (!tag.selfClosing) {
            reader.skipSubtree(tag.name, depth + 1)
        }
        if (!resolved.displayVisible) {
            null
        } else {
            buildSvgShapeElement(local, tag.attributes, resolved.style, transform, lengthBasis)
        }
    }
}

private fun localXmlName(name: String): String {
    val colon = name.indexOf(':')
    return if (colon >= 0) name.substring(colon + 1) else name
}
