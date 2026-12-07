@file:OptIn(ExperimentalWasmJsInterop::class)
@file:Suppress("MatchingDeclarationName")

package com.bumptech.glide.compose.test

import androidx.compose.runtime.Composable
import com.bumptech.glide.compose.GlideLifecycleStatus
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

internal actual fun assertGlideComposeTestFails(
    expectedMessage: String,
    runTestBlock: () -> TestResult,
    verifyAfterFailure: () -> Unit,
): TestResult {
    val promise: TestResult =
        try {
            runTestBlock()
        } catch (thrown: IllegalStateException) {
            assertEquals(expectedMessage, thrown.message)
            verifyAfterFailure()
            return runTest {}
        }
    return runTest {
        val rejectionMessage = awaitPromiseRejectionMessage(promise)
        if (rejectionMessage != null) {
            assertTrue(
                rejectionMessage.contains(expectedMessage),
                "Expected rejection message containing [$expectedMessage], got [$rejectionMessage]",
            )
        }
        verifyAfterFailure()
    }
}

private suspend fun awaitPromiseRejectionMessage(promise: TestResult): String? =
    suspendCancellableCoroutine { continuation ->
        promise.then(
            onFulfilled = {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        AssertionError("Expected TestResult promise to reject, but it fulfilled")
                    )
                }
            },
            onRejected = { err ->
                val message = jsExtractErrorMessage(err)
                if (continuation.isActive) {
                    continuation.resume(message.takeIf { it.isNotEmpty() })
                }
            },
        )
    }

private fun jsExtractErrorMessage(err: JsAny): String =
    js("(err && typeof err.message === 'string') ? err.message : ''")

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal actual class PlatformLifecycleTestDriver
actual constructor(initialStatus: GlideLifecycleStatus) {
    private var currentStatus: GlideLifecycleStatus = initialStatus
    private var tornDown: Boolean = false
    private var controller: JsAny? = null

    init {
        ensureInstalled()
    }

    actual val status: GlideLifecycleStatus
        get() = currentStatus

    actual fun setStatus(status: GlideLifecycleStatus) {
        if (tornDown) {
            return
        }
        currentStatus = status
        val handle = ensureInstalled() ?: return
        jsSetVisibilityAndDispatch(handle, status.toVisibilityString())
    }

    @Composable
    actual fun ProvideLifecycle(content: @Composable () -> Unit) {
        ensureInstalled()
        content()
    }

    actual fun tearDown() {
        if (tornDown) {
            return
        }
        tornDown = true
        val handle = controller ?: return
        controller = null
        jsRestoreDocumentVisibility(handle)
    }

    private fun ensureInstalled(): JsAny? {
        val resolved =
            when {
                tornDown -> null
                controller != null -> controller
                else ->
                    jsInstallDocumentVisibilityDriver(currentStatus.toVisibilityString())?.also {
                        controller = it
                    }
            }
        return resolved
    }

    private companion object {
        private fun GlideLifecycleStatus.toVisibilityString(): String =
            when (this) {
                GlideLifecycleStatus.STARTED -> "visible"
                GlideLifecycleStatus.STOPPED -> "hidden"
            }
    }
}

private fun jsInstallDocumentVisibilityDriver(initialVisibility: String): JsAny? {
    val ensured = jsEnsureDocumentObject(initialVisibility) ?: return null
    return jsPatchDocumentVisibility(ensured, initialVisibility)
}

private fun jsEnsureDocumentObject(initialVisibility: String): JsAny? =
    js(
        """{
            if (typeof globalThis === 'undefined') {
                return null;
            }
            const existing = typeof document !== 'undefined' ? document : globalThis.document;
            if (existing !== undefined && existing !== null) {
                return { doc: existing, createdDoc: false };
            }
            const created = {
                visibilityState: initialVisibility,
                activeElement: null,
                documentURI: 'http://localhost/',
                documentElement: {},
                addEventListener: () => {},
                removeEventListener: () => {},
            };
            globalThis.document = created;
            return { doc: created, createdDoc: true };
        }"""
    )

private fun jsPatchDocumentVisibility(docHolder: JsAny, initialVisibility: String): JsAny =
    js(
        """{
            const doc = docHolder.doc;
            const hadOwnVisibility = Object.prototype.hasOwnProperty.call(doc, 'visibilityState');
            const origVisibilityDesc = hadOwnVisibility
                ? Object.getOwnPropertyDescriptor(doc, 'visibilityState')
                : undefined;
            const hadOwnAdd = Object.prototype.hasOwnProperty.call(doc, 'addEventListener');
            const origAdd = doc.addEventListener;
            const hadOwnRemove = Object.prototype.hasOwnProperty.call(doc, 'removeEventListener');
            const origRemove = doc.removeEventListener;
            const state = {
                doc,
                createdDoc: docHolder.createdDoc,
                visibilityState: initialVisibility,
                listeners: [],
                hadOwnVisibility,
                origVisibilityDesc,
                hadOwnAdd,
                origAdd,
                hadOwnRemove,
                origRemove,
            };
            Object.defineProperty(doc, 'visibilityState', {
                configurable: true,
                enumerable: true,
                get: () => state.visibilityState,
                set: (value) => { state.visibilityState = value; },
            });
            doc.addEventListener = function(type, listener, options) {
                if (type === 'visibilitychange' &&
                    typeof listener === 'function' &&
                    !state.listeners.includes(listener)) {
                    state.listeners.push(listener);
                }
                if (typeof origAdd === 'function') {
                    origAdd.call(doc, type, listener, options);
                }
            };
            doc.removeEventListener = function(type, listener, options) {
                if (type === 'visibilitychange') {
                    const idx = state.listeners.indexOf(listener);
                    if (idx >= 0) {
                        state.listeners.splice(idx, 1);
                    }
                }
                if (typeof origRemove === 'function') {
                    origRemove.call(doc, type, listener, options);
                }
            };
            return state;
        }"""
    )

private fun jsSetVisibilityAndDispatch(state: JsAny, visibility: String): Unit =
    js(
        """{
            state.visibilityState = visibility;
            for (const fn of [...state.listeners]) {
                fn({ type: 'visibilitychange' });
            }
        }"""
    )

private fun jsRestoreDocumentVisibility(state: JsAny): Unit =
    js(
        """{
            state.listeners.length = 0;
            const doc = state.doc;
            if (state.createdDoc) {
                try {
                    delete globalThis.document;
                } catch (_e) {
                    globalThis.document = undefined;
                }
                return;
            }
            if (state.hadOwnVisibility && state.origVisibilityDesc !== undefined) {
                Object.defineProperty(doc, 'visibilityState', state.origVisibilityDesc);
            } else {
                delete doc.visibilityState;
            }
            if (state.hadOwnAdd) {
                doc.addEventListener = state.origAdd;
            } else {
                delete doc.addEventListener;
            }
            if (state.hadOwnRemove) {
                doc.removeEventListener = state.origRemove;
            } else {
                delete doc.removeEventListener;
            }
        }"""
    )
