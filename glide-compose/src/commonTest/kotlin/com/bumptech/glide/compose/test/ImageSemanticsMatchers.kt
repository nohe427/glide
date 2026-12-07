@file:Suppress("MatchingDeclarationName", "TooManyFunctions")

package com.bumptech.glide.compose.test

import androidx.compose.runtime.MutableState
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.printToString
import com.bumptech.glide.compose.DisplayedImageKey
import com.bumptech.glide.compose.GlideRequestStateKey
import com.bumptech.glide.compose.GlideSize
import com.bumptech.glide.compose.RequestState
import com.bumptech.glide.core.PlatformImage
import com.bumptech.glide.core.load.CoreDataSource

/** Shared test constants for Compose UI tests in `:glide-compose`. */
object Constants {
    const val DEFAULT_DESCRIPTION: String = "test"
}

/** Finds the single semantics node using [Constants.DEFAULT_DESCRIPTION]. */
fun SemanticsNodeInteractionsProvider.onNodeWithDefaultContentDescription(
    useUnmergedTree: Boolean = false
): SemanticsNodeInteraction =
    onNodeWithContentDescription(
        label = Constants.DEFAULT_DESCRIPTION,
        useUnmergedTree = useUnmergedTree,
    )

/**
 * Matches a semantics node whose [DisplayedImageKey] holds a non-null [PlatformImage] with exact
 * dimensions [width] x [height].
 */
fun expectDisplayedImageSize(width: Int, height: Int): SemanticsMatcher =
    SemanticsMatcher("${DisplayedImageKey.name} size = ${width}x$height") { node ->
        val image = node.displayedImageOrNull()
        image != null && image.width == width && image.height == height
    }

/**
 * Matches a semantics node whose [DisplayedImageKey] holds a non-null [PlatformImage] matching
 * [size].
 */
fun expectDisplayedImageSize(size: GlideSize): SemanticsMatcher =
    expectDisplayedImageSize(width = size.width, height = size.height)

/**
 * Matches a semantics node whose [GlideRequestStateKey] holds a [RequestState] matching [expected].
 */
fun expectRequestState(expected: RequestState): SemanticsMatcher =
    expectRequestState(
        predicate = { actual -> requestStatesMatch(actual, expected) },
        description = "${GlideRequestStateKey.name} = ${describeRequestState(expected)}",
    )

/**
 * Matches a semantics node whose [GlideRequestStateKey] holds a [RequestState] satisfying
 * [predicate].
 */
fun expectRequestState(
    predicate: (RequestState) -> Boolean,
    description: String,
): SemanticsMatcher =
    SemanticsMatcher(description) { node ->
        val state = node.requestStateOrNull()
        state != null && predicate(state)
    }

/** Matches a semantics node whose [GlideRequestStateKey] is [RequestState.Loading]. */
fun expectLoadingRequestState(): SemanticsMatcher = expectRequestState(RequestState.Loading)

/** Matches a semantics node whose [GlideRequestStateKey] is [RequestState.Success]. */
fun expectSuccessRequestState(): SemanticsMatcher =
    expectRequestState(
        predicate = { it is RequestState.Success },
        description = "${GlideRequestStateKey.name} is Success",
    )

/** Matches a semantics node whose [GlideRequestStateKey] is [RequestState.Failure]. */
fun expectFailureRequestState(): SemanticsMatcher =
    expectRequestState(
        predicate = { it is RequestState.Failure },
        description = "${GlideRequestStateKey.name} is Failure",
    )

/**
 * Matches a semantics node whose [GlideRequestStateKey] holds [RequestState.Success] with
 * [RequestState.Success.dataSource] equal to [dataSource].
 */
fun expectDataSource(dataSource: CoreDataSource): SemanticsMatcher =
    expectRequestState(
        predicate = { state -> state is RequestState.Success && state.dataSource == dataSource },
        description = "${GlideRequestStateKey.name}.dataSource = $dataSource",
    )

/** Matches a semantics node where [DisplayedImageKey] is absent or its `value` is `null`. */
fun expectNoImage(): SemanticsMatcher =
    SemanticsMatcher("${DisplayedImageKey.name} = null") { node ->
        node.displayedImageOrNull() == null
    }

/**
 * Matches a semantics node whose [GlideRequestStateKey] holds [RequestState.Success] whose
 * [RequestState.Success.painter] is referentially identical (`===`) to [expected].
 */
fun expectSamePainterInstance(expected: Painter): SemanticsMatcher =
    expectRequestState(
        predicate = { state -> state is RequestState.Success && state.painter === expected },
        description = "${GlideRequestStateKey.name}.painter === $expected",
    )

/**
 * Asserts that this node's [DisplayedImageKey] holds a non-null [PlatformImage] with dimensions
 * [width] x [height], failing with a clear [AssertionError] if the key is missing, `null`, or
 * dimensions differ.
 */
fun SemanticsNodeInteraction.assertDisplaysImageSize(
    width: Int,
    height: Int,
): SemanticsNodeInteraction =
    assertNode(expectDisplayedImageSize(width, height)) { node ->
        displayedImageSizeFailureReason(node, width, height)
    }

/**
 * Asserts that this node's [DisplayedImageKey] holds a non-null [PlatformImage] matching [size].
 */
fun SemanticsNodeInteraction.assertDisplaysImageSize(size: GlideSize): SemanticsNodeInteraction =
    assertDisplaysImageSize(width = size.width, height = size.height)

/** Asserts that this node's [GlideRequestStateKey] matches [expected]. */
fun SemanticsNodeInteraction.assertRequestState(expected: RequestState): SemanticsNodeInteraction =
    assertNode(expectRequestState(expected)) { node ->
        requestStateFailureReason(node, describeRequestState(expected))
    }

/** Asserts that this node's [GlideRequestStateKey] satisfies [predicate]. */
fun SemanticsNodeInteraction.assertRequestState(
    predicate: (RequestState) -> Boolean,
    description: String,
): SemanticsNodeInteraction =
    assertNode(expectRequestState(predicate, description)) { node ->
        requestStateFailureReason(node, description)
    }

/** Asserts that this node's [GlideRequestStateKey] is [RequestState.Loading]. */
fun SemanticsNodeInteraction.assertLoadingRequestState(): SemanticsNodeInteraction =
    assertRequestState(RequestState.Loading)

/** Asserts that this node's [GlideRequestStateKey] is [RequestState.Success]. */
fun SemanticsNodeInteraction.assertSuccessRequestState(): SemanticsNodeInteraction =
    assertNode(expectSuccessRequestState()) { node -> requestStateFailureReason(node, "Success") }

/** Asserts that this node's [GlideRequestStateKey] is [RequestState.Failure]. */
fun SemanticsNodeInteraction.assertFailureRequestState(): SemanticsNodeInteraction =
    assertNode(expectFailureRequestState()) { node -> requestStateFailureReason(node, "Failure") }

/**
 * Asserts that this node's [GlideRequestStateKey] holds [RequestState.Success] with
 * [RequestState.Success.dataSource] equal to [dataSource].
 */
fun SemanticsNodeInteraction.assertDataSource(
    dataSource: CoreDataSource
): SemanticsNodeInteraction =
    assertNode(expectDataSource(dataSource)) { node -> dataSourceFailureReason(node, dataSource) }

/** Asserts that this node's [DisplayedImageKey] is absent or its `value` is `null`. */
fun SemanticsNodeInteraction.assertNoImage(): SemanticsNodeInteraction =
    assertNode(expectNoImage()) { node -> noImageFailureReason(node) }

/**
 * Asserts that this node's [GlideRequestStateKey] holds [RequestState.Success] whose `painter` is
 * referentially identical (`===`) to [expected].
 */
fun SemanticsNodeInteraction.assertDisplaysSamePainterInstance(
    expected: Painter
): SemanticsNodeInteraction =
    assertNode(expectSamePainterInstance(expected)) { node ->
        samePainterInstanceFailureReason(node, expected)
    }

/** Asserts that this node has semantics role [Role.Image]. */
fun SemanticsNodeInteraction.assertHasImageRole(): SemanticsNodeInteraction =
    assertNode(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image)) { node ->
        imageRoleFailureReason(node)
    }

private fun SemanticsNodeInteraction.assertNode(
    matcher: SemanticsMatcher,
    describeFailure: (SemanticsNode) -> String,
): SemanticsNodeInteraction {
    val errorMessageOnFail = "Failed to assert the following: (${matcher.description})"
    val node = fetchSemanticsNode(errorMessageOnFail)
    if (!matcher.matches(node)) {
        throw AssertionError(
            "$errorMessageOnFail: ${describeFailure(node)}\n" +
                "Semantics of the node:\n${printToString()}"
        )
    }
    return this
}

private fun SemanticsNode.displayedImageStateOrNull(): MutableState<PlatformImage?>? =
    config.getOrElseNullable(DisplayedImageKey) { null }

private fun SemanticsNode.displayedImageOrNull(): PlatformImage? =
    displayedImageStateOrNull()?.value

private fun SemanticsNode.requestStateStateOrNull(): MutableState<RequestState>? =
    config.getOrElseNullable(GlideRequestStateKey) { null }

private fun SemanticsNode.requestStateOrNull(): RequestState? = requestStateStateOrNull()?.value

private fun requestStatesMatch(actual: RequestState, expected: RequestState): Boolean =
    when (expected) {
        is RequestState.Loading -> actual is RequestState.Loading
        is RequestState.Failure ->
            actual is RequestState.Failure && actual.throwable == expected.throwable
        is RequestState.Success ->
            actual is RequestState.Success &&
                actual.dataSource == expected.dataSource &&
                (actual.painter === expected.painter || actual.painter == expected.painter)
    }

private fun describeRequestState(state: RequestState): String =
    when (state) {
        is RequestState.Loading -> "Loading"
        is RequestState.Success ->
            "Success(dataSource=${state.dataSource}, painter=${state.painter})"
        is RequestState.Failure -> "Failure(throwable=${state.throwable})"
    }

private fun displayedImageSizeFailureReason(node: SemanticsNode, width: Int, height: Int): String {
    val holder = node.displayedImageStateOrNull()
    val image = holder?.value
    return when {
        holder == null -> "${DisplayedImageKey.name} key was missing from node semantics"
        image == null -> "${DisplayedImageKey.name} value was null (expected ${width}x$height)"
        else ->
            "actual displayed image size was ${image.width}x${image.height} " +
                "(expected ${width}x$height)"
    }
}

private fun requestStateFailureReason(node: SemanticsNode, expectedDescription: String): String {
    val holder = node.requestStateStateOrNull()
    return if (holder == null) {
        "${GlideRequestStateKey.name} key was missing from node semantics"
    } else {
        "actual ${GlideRequestStateKey.name} was ${describeRequestState(holder.value)} " +
            "(expected $expectedDescription)"
    }
}

private fun dataSourceFailureReason(node: SemanticsNode, expected: CoreDataSource): String {
    val holder = node.requestStateStateOrNull()
    val actual = holder?.value
    return when {
        holder == null -> "${GlideRequestStateKey.name} key was missing from node semantics"
        actual is RequestState.Success ->
            "actual dataSource was ${actual.dataSource} (expected $expected)"
        else ->
            "actual ${GlideRequestStateKey.name} was " +
                "${actual?.let(::describeRequestState)} (expected Success with dataSource=$expected)"
    }
}

private fun noImageFailureReason(node: SemanticsNode): String {
    val image = node.displayedImageOrNull()
    return "expected no displayed image, but found ${image?.width}x${image?.height} ($image)"
}

private fun samePainterInstanceFailureReason(node: SemanticsNode, expected: Painter): String {
    val holder = node.requestStateStateOrNull()
    val actual = holder?.value
    return when {
        holder == null -> "${GlideRequestStateKey.name} key was missing from node semantics"
        actual is RequestState.Success ->
            "actual painter (${actual.painter}) !== expected painter ($expected)"
        else ->
            "actual ${GlideRequestStateKey.name} was " +
                "${actual?.let(::describeRequestState)} (expected Success with painter === $expected)"
    }
}

private fun imageRoleFailureReason(node: SemanticsNode): String {
    val actualRole = node.config.getOrElseNullable(SemanticsProperties.Role) { null }
    return "actual Role was $actualRole (expected ${Role.Image})"
}
