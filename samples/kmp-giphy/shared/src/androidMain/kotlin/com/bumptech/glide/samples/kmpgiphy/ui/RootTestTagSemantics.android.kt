package com.bumptech.glide.samples.kmpgiphy.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

internal actual fun Modifier.applyRootTestTagSemantics(): Modifier = semantics {
    testTagsAsResourceId = true
}
