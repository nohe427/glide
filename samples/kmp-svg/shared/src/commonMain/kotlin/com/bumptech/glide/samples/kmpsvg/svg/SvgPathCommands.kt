package com.bumptech.glide.samples.kmpsvg.svg

private const val REFLECT_FACTOR = 2f

@Suppress("CyclomaticComplexMethod")
internal fun dispatchPathCommand(
    cmd: Char,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    when (cmd) {
        'M',
        'm' -> handleMove(relative = cmd == 'm', allowLeadingComma, cursor, state)
        'L',
        'l' -> handleLine(relative = cmd == 'l', allowLeadingComma, cursor, state)
        'H',
        'h' -> handleAxisLine(horizontal = true, cmd == 'h', allowLeadingComma, cursor, state)
        'V',
        'v' -> handleAxisLine(horizontal = false, cmd == 'v', allowLeadingComma, cursor, state)
        'C',
        'c' -> handleCubic(relative = cmd == 'c', allowLeadingComma, cursor, state)
        'S',
        's' -> handleSmoothCubic(relative = cmd == 's', allowLeadingComma, cursor, state)
        'Q',
        'q' -> handleQuad(relative = cmd == 'q', allowLeadingComma, cursor, state)
        'T',
        't' -> handleSmoothQuad(relative = cmd == 't', allowLeadingComma, cursor, state)
        'A',
        'a' -> handleArc(relative = cmd == 'a', allowLeadingComma, cursor, state)
        'Z',
        'z' -> state.closeSubpath()
        else -> throw SvgParseException("Unsupported SVG path command '$cmd' in '${cursor.src}'")
    }
}

private fun readPathArg(
    cursor: SvgTokenCursor,
    allowComma: Boolean,
    base: Float = 0f,
    relative: Boolean = false,
): Float {
    cursor.consumeSeparator(allowComma = allowComma, fieldName = "path d")
    val value = cursor.readFloat("path d")
    return if (relative) base + value else value
}

private fun handleMove(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val rawX = readPathArg(cursor, allowLeadingComma)
    val rawY = readPathArg(cursor, allowComma = true)
    val x = if (relative && state.hasSeenMove) state.curX + rawX else rawX
    val y = if (relative && state.hasSeenMove) state.curY + rawY else rawY
    state.curX = x
    state.curY = y
    state.startX = x
    state.startY = y
    state.hasSeenMove = true
    state.resetCurveControls()
    state.commands.add(SvgPathCommand.MoveTo(x, y))
}

private fun handleLine(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val x = readPathArg(cursor, allowLeadingComma, state.curX, relative)
    val y = readPathArg(cursor, allowComma = true, state.curY, relative)
    state.curX = x
    state.curY = y
    state.resetCurveControls()
    state.commands.add(SvgPathCommand.LineTo(x, y))
}

private fun handleAxisLine(
    horizontal: Boolean,
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    if (horizontal) {
        state.curX = readPathArg(cursor, allowLeadingComma, state.curX, relative)
    } else {
        state.curY = readPathArg(cursor, allowLeadingComma, state.curY, relative)
    }
    state.resetCurveControls()
    state.commands.add(SvgPathCommand.LineTo(state.curX, state.curY))
}

private fun handleCubic(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val x1 = readPathArg(cursor, allowLeadingComma, state.curX, relative)
    val y1 = readPathArg(cursor, allowComma = true, state.curY, relative)
    val x2 = readPathArg(cursor, allowComma = true, state.curX, relative)
    val y2 = readPathArg(cursor, allowComma = true, state.curY, relative)
    val x = readPathArg(cursor, allowComma = true, state.curX, relative)
    val y = readPathArg(cursor, allowComma = true, state.curY, relative)
    state.recordCubic(x1, y1, x2, y2, x, y)
}

private fun handleSmoothCubic(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val x1 =
        if (state.hasLastCubic) REFLECT_FACTOR * state.curX - state.lastCubicCtrlX else state.curX
    val y1 =
        if (state.hasLastCubic) REFLECT_FACTOR * state.curY - state.lastCubicCtrlY else state.curY
    val x2 = readPathArg(cursor, allowLeadingComma, state.curX, relative)
    val y2 = readPathArg(cursor, allowComma = true, state.curY, relative)
    val x = readPathArg(cursor, allowComma = true, state.curX, relative)
    val y = readPathArg(cursor, allowComma = true, state.curY, relative)
    state.recordCubic(x1, y1, x2, y2, x, y)
}

private fun handleQuad(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val x1 = readPathArg(cursor, allowLeadingComma, state.curX, relative)
    val y1 = readPathArg(cursor, allowComma = true, state.curY, relative)
    val x = readPathArg(cursor, allowComma = true, state.curX, relative)
    val y = readPathArg(cursor, allowComma = true, state.curY, relative)
    state.recordQuad(x1, y1, x, y)
}

private fun handleSmoothQuad(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val x1 =
        if (state.hasLastQuad) REFLECT_FACTOR * state.curX - state.lastQuadCtrlX else state.curX
    val y1 =
        if (state.hasLastQuad) REFLECT_FACTOR * state.curY - state.lastQuadCtrlY else state.curY
    val x = readPathArg(cursor, allowLeadingComma, state.curX, relative)
    val y = readPathArg(cursor, allowComma = true, state.curY, relative)
    state.recordQuad(x1, y1, x, y)
}

private fun handleArc(
    relative: Boolean,
    allowLeadingComma: Boolean,
    cursor: SvgTokenCursor,
    state: SvgPathBuildState,
) {
    val rx = readPathArg(cursor, allowLeadingComma)
    val ry = readPathArg(cursor, allowComma = true)
    val xAxisRotation = readPathArg(cursor, allowComma = true)
    val largeArc = cursor.readFlag()
    val sweep = cursor.readFlag()
    val x = readPathArg(cursor, allowComma = true, state.curX, relative)
    val y = readPathArg(cursor, allowComma = true, state.curY, relative)
    appendEllipticalArcSegments(
        x0 = state.curX,
        y0 = state.curY,
        rxRaw = rx,
        ryRaw = ry,
        xAxisRotationDeg = xAxisRotation,
        largeArc = largeArc,
        sweep = sweep,
        x = x,
        y = y,
        out = state.commands,
    )
    state.curX = x
    state.curY = y
    state.resetCurveControls()
}
