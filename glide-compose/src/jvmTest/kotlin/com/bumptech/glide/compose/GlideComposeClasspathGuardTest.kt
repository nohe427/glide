package com.bumptech.glide.compose

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Pure-JVM classpath and bytecode isolation guardrails for `:glide-compose`.
 *
 * Runs without Robolectric to verify that `:library`, `:integration:compose`, `:integration:ktx`,
 * `:integration:recyclerview`, Android framework types, Android-only lifecycle classes, legacy
 * JetBrains lifecycle shims, and third-party drawable painter dependencies do not appear on
 * `:glide-compose`'s JVM runtime classpath, and that `:glide-compose`'s own compiled JVM bytecode
 * has zero references to `android.*`, `androidx.lifecycle.*`, `androidx.annotation.*`, or legacy
 * dependencies.
 *
 * Note: Compose Multiplatform 1.12.2 `ui-desktop` ships KMP
 * `androidx.lifecycle:lifecycle-common-jvm` for `ComposeContainer`, so
 * `androidx.lifecycle.Lifecycle` exists transitively on the Desktop UI runtime classpath; isolation
 * from `androidx.lifecycle.*` in `:glide-compose` itself is enforced via Konsist and
 * [compiledJvmBytecode_containsZeroReferencesToForbiddenPackages], while Android lifecycle
 * extensions (`ProcessLifecycleOwner`, `LifecycleService`) and legacy JetBrains lifecycle shims are
 * verified absent via `Class.forName`.
 */
class GlideComposeClasspathGuardTest {
    @Test
    fun forbiddenLibraryIntegrationAndroidAndLifecycleClasses_areAbsentFromJvmClasspath() {
        val classLoader = GlideComposeClasspathGuardTest::class.java.classLoader
        val legacyPainterClass =
            listOf("com", "google", "accompanist", "drawablepainter", "DrawablePainter")
                .joinToString(".")
        val legacyJetbrainsLifecycleClass =
            listOf("org", "jetbrains", "androidx", "lifecycle", "Lifecycle").joinToString(".")

        val forbiddenClasses =
            listOf(
                "com.bumptech.glide.Glide",
                "com.bumptech.glide.RequestBuilder",
                "com.bumptech.glide.RequestManager",
                "com.bumptech.glide.integration.compose.GlideImage",
                "com.bumptech.glide.integration.compose.GlideImageKt",
                "com.bumptech.glide.integration.ktx.FlowsKt",
                "com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader",
                legacyPainterClass,
                "android.app.Application",
                "androidx.lifecycle.ProcessLifecycleOwner",
                "androidx.lifecycle.LifecycleService",
                legacyJetbrainsLifecycleClass,
            )

        for (className in forbiddenClasses) {
            assertFailsWith<ClassNotFoundException>(
                "Forbidden class $className must be absent from :glide-compose JVM classpath"
            ) {
                Class.forName(className, false, classLoader)
            }
        }
    }

    @Test
    fun packageSeparationAndModuleNames_stayDistinctFromLegacyComposeIntegration() {
        assertEquals("com.bumptech.glide.compose", GlideRequestManager::class.java.packageName)
        assertEquals("com.bumptech.glide.compose", GlidePainter::class.java.packageName)
        assertNotEquals(
            "com.bumptech.glide.integration.compose",
            GlideRequestManager::class.java.packageName,
        )

        val classLoader = GlideComposeClasspathGuardTest::class.java.classLoader
        val legacyKotlinModule = classLoader.getResources("META-INF/compose.kotlin_module").toList()
        assertTrue(
            legacyKotlinModule.isEmpty(),
            "Legacy :integration:compose META-INF/compose.kotlin_module must not be present: " +
                "$legacyKotlinModule",
        )
    }

    @Test
    fun compiledJvmBytecode_containsZeroReferencesToForbiddenPackages() {
        val codeSourceUrl =
            GlideRequestManager::class.java.protectionDomain?.codeSource?.location
                ?: error("Unable to locate :glide-compose JVM classes directory")
        val classRoot = File(codeSourceUrl.toURI())
        assertTrue(classRoot.exists(), "Expected compiled JVM output at $classRoot")

        val forbiddenInternalPrefixes =
            listOf(
                "android/",
                "androidx/lifecycle/",
                "androidx/annotation/",
                listOf("org", "jetbrains", "androidx", "lifecycle").joinToString("/") + "/",
                listOf("com", "google", "accompanist").joinToString("/") + "/",
                "com/bumptech/glide/integration/",
                "com/bumptech/glide/Glide",
                "com/bumptech/glide/RequestBuilder",
                "com/bumptech/glide/RequestManager",
            )

        val classFiles =
            classRoot.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        assertTrue(classFiles.isNotEmpty(), "Expected compiled JVM .class files under $classRoot")

        val violations = mutableListOf<String>()
        for (classFile in classFiles) {
            val utf8Entries = readConstantPoolUtf8Entries(classFile.readBytes())
            for (entry in utf8Entries) {
                for (prefix in forbiddenInternalPrefixes) {
                    if (entry.startsWith(prefix) || entry.contains("L$prefix")) {
                        violations.add("${classFile.name} references '$entry'")
                    }
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Forbidden bytecode references in :glide-compose JVM classes:\n" +
                violations.joinToString("\n"),
        )
    }

    private fun readConstantPoolUtf8Entries(classBytes: ByteArray): List<String> {
        val stream = DataInputStream(ByteArrayInputStream(classBytes))
        check(stream.readInt() == CLASS_MAGIC) { "Invalid classfile header" }
        stream.readUnsignedShort() // minorVersion
        stream.readUnsignedShort() // majorVersion
        val constantPoolCount = stream.readUnsignedShort()
        val utf8 = mutableListOf<String>()
        var index = 1
        while (index < constantPoolCount) {
            val tag = stream.readUnsignedByte()
            when (tag) {
                CONSTANT_UTF8 -> utf8.add(stream.readUTF())
                CONSTANT_INTEGER,
                CONSTANT_FLOAT,
                CONSTANT_FIELDREF,
                CONSTANT_METHODREF,
                CONSTANT_INTERFACE_METHODREF,
                CONSTANT_NAME_AND_TYPE,
                CONSTANT_DYNAMIC,
                CONSTANT_INVOKE_DYNAMIC -> stream.skipBytes(FOUR_BYTES)
                CONSTANT_LONG,
                CONSTANT_DOUBLE -> {
                    stream.skipBytes(EIGHT_BYTES)
                    index++
                }
                CONSTANT_CLASS,
                CONSTANT_STRING,
                CONSTANT_METHOD_TYPE,
                CONSTANT_MODULE,
                CONSTANT_PACKAGE -> stream.skipBytes(TWO_BYTES)
                CONSTANT_METHOD_HANDLE -> stream.skipBytes(THREE_BYTES)
                else -> error("Unsupported constant pool tag: $tag")
            }
            index++
        }
        return utf8
    }

    private companion object {
        private const val CLASS_MAGIC = 0xCAFEBABE.toInt()
        private const val CONSTANT_UTF8 = 1
        private const val CONSTANT_INTEGER = 3
        private const val CONSTANT_FLOAT = 4
        private const val CONSTANT_LONG = 5
        private const val CONSTANT_DOUBLE = 6
        private const val CONSTANT_CLASS = 7
        private const val CONSTANT_STRING = 8
        private const val CONSTANT_FIELDREF = 9
        private const val CONSTANT_METHODREF = 10
        private const val CONSTANT_INTERFACE_METHODREF = 11
        private const val CONSTANT_NAME_AND_TYPE = 12
        private const val CONSTANT_METHOD_HANDLE = 15
        private const val CONSTANT_METHOD_TYPE = 16
        private const val CONSTANT_DYNAMIC = 17
        private const val CONSTANT_INVOKE_DYNAMIC = 18
        private const val CONSTANT_MODULE = 19
        private const val CONSTANT_PACKAGE = 20
        private const val TWO_BYTES = 2
        private const val THREE_BYTES = 3
        private const val FOUR_BYTES = 4
        private const val EIGHT_BYTES = 8
    }
}
