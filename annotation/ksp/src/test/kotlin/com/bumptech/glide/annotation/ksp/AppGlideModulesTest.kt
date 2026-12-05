package com.bumptech.glide.annotation.ksp

import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AppGlideModulesTest {

    @Test
    fun parseAppGlideModule_withNullQualifiedName_throwsInvalidGlideSourceException() {
        val appModule = KspFixtures.appGlideModuleDeclaration(qualifiedName = null)
        val parser =
            AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)

        assertFailsWith<InvalidGlideSourceException> { parser.parseAppGlideModule() }
    }

    @Test
    fun parseAppGlideModule_withInvalidConstructor_throwsInvalidGlideSourceException() {
        val appModule =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.AppModule",
                constructors = emptyList(),
            )
        appModule.declarationList = listOf(KspFixtures.intConstructor(appModule))
        val parser =
            AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)

        val exception =
            assertFailsWith<InvalidGlideSourceException> { parser.parseAppGlideModule() }
        assertThat(exception.userMessage).isEqualTo(AppGlideModuleConstants.INVALID_MODULE_MESSAGE)
    }

    @Test
    fun parseAppGlideModule_withContextConstructor_setsHasContextTrue() {
        val appModule =
            KspFixtures.appGlideModuleDeclaration(qualifiedName = "com.example.AppModule")
        appModule.declarationList = listOf(KspFixtures.contextConstructor(appModule))
        val parser =
            AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)

        val data = parser.parseAppGlideModule()

        assertThat(data.constructor.hasContext).isTrue()
    }

    @Test
    fun parseAppGlideModule_withIndexDefaultArgumentsFallback_parsesModules() {
        val kspIndexWithDefaultModules =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_FromDefault",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_FromDefault",
                containingFile = FakeKSFile("GlideIndexer_FromDefault.kt"),
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments = emptyList(),
                            defaultArguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf("com.example.DefaultModule"),
                                    )
                                ),
                        )
                    ),
            )
        val kspIndexExplicitOverridesDefault =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_Explicit",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_Explicit",
                containingFile = FakeKSFile("GlideIndexer_Explicit.kt"),
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf("com.example.ExplicitModule"),
                                    )
                                ),
                            defaultArguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf("com.example.IgnoredDefaultModule"),
                                    )
                                ),
                        )
                    ),
            )

        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(
                        GlideSymbolProcessorConstants.PACKAGE_NAME to
                            listOf(kspIndexWithDefaultModules, kspIndexExplicitOverridesDefault)
                    )
            )
        val appModule = KspFixtures.appGlideModuleDeclaration()

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, appModule)
                .parseAppGlideModule()

        assertThat(data.allowedLibraryGlideModuleNames)
            .containsExactly("com.example.DefaultModule", "com.example.ExplicitModule")
            .inOrder()
    }

    @Test
    fun parseAppGlideModule_withJavaIndexExtensionsOnly_andModulesInDefaultArguments_returnsEmptyAndIgnores() {
        val extensionIndex =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_GlideExtension_com_example_Ext",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_GlideExtension_com_example_Ext",
                annotationsList =
                    listOf(
                        KspFixtures.javaIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        AppGlideModuleConstants.INDEX_EXTENSIONS_NAME,
                                        listOf("com.example.Ext"),
                                    )
                                ),
                            defaultArguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        emptyList<String>(),
                                    )
                                ),
                        )
                    ),
            )

        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(
                        GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME to
                            listOf(extensionIndex)
                    )
            )
        val appModule = KspFixtures.appGlideModuleDeclaration()

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, appModule)
                .parseAppGlideModule()

        assertThat(data.allowedLibraryGlideModuleNames).isEmpty()
        assertThat(data.sources).isEmpty()
    }

    @Test
    fun parseAppGlideModule_withJavaIndexExtensionsOnly_andDefaultArgumentsOmitted_returnsEmptyAndIgnores() {
        val extensionIndexBytecodeView =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_GlideExtension_com_example_BytecodeExt",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_GlideExtension_com_example_BytecodeExt",
                annotationsList =
                    listOf(
                        KspFixtures.javaIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        AppGlideModuleConstants.INDEX_EXTENSIONS_NAME,
                                        "com.example.BytecodeExt",
                                    )
                                ),
                            defaultArguments = emptyList(),
                        )
                    ),
            )

        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(
                        GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME to
                            listOf(extensionIndexBytecodeView)
                    )
            )
        val appModule = KspFixtures.appGlideModuleDeclaration()

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, appModule)
                .parseAppGlideModule()

        assertThat(data.allowedLibraryGlideModuleNames).isEmpty()
        assertThat(data.sources).isEmpty()
    }

    @Test
    fun parseAppGlideModule_withSingleStringModulesValue_parsesModule() {
        val javaSingleStringIndex =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_JavaSingle",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_JavaSingle",
                annotationsList =
                    listOf(
                        KspFixtures.javaIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        "com.example.SingleJavaModule",
                                    )
                                )
                        )
                    ),
            )
        val kspSingleStringIndex =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_KspSingle",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_KspSingle",
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        "com.example.SingleKspModule",
                                    )
                                )
                        )
                    ),
            )

        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(
                        GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME to
                            listOf(javaSingleStringIndex),
                        GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(kspSingleStringIndex),
                    )
            )
        val appModule = KspFixtures.appGlideModuleDeclaration()

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, appModule)
                .parseAppGlideModule()

        assertThat(data.allowedLibraryGlideModuleNames)
            .containsExactly("com.example.SingleJavaModule", "com.example.SingleKspModule")
            .inOrder()
    }

    @Test
    fun parseAppGlideModule_withInvalidNonStringModulesValue_throwsInvalidGlideSourceException() {
        val invalidModulesValues: List<Any?> = listOf(123, listOf("com.example.Ok", 456), null)
        for (invalidValue in invalidModulesValues) {
            val badIndex =
                FakeKSDeclaration(
                    simpleName = "GlideIndexer_Bad",
                    qualifiedName =
                        "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_Bad",
                    annotationsList =
                        listOf(
                            KspFixtures.kspIndexAnnotation(
                                arguments =
                                    listOf(
                                        FakeKSValueArgument(
                                            IndexGenerator.INDEX_MODULES_NAME,
                                            invalidValue,
                                        )
                                    ),
                                defaultArguments =
                                    listOf(
                                        FakeKSValueArgument(
                                            IndexGenerator.INDEX_MODULES_NAME,
                                            emptyList<String>(),
                                        )
                                    ),
                            )
                        ),
                )
            val resolver =
                FakeResolver(
                    declarationsByPackage =
                        mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(badIndex))
                )
            val parser =
                AppGlideModuleParser(
                    KspFixtures.createEnvironment(),
                    resolver,
                    KspFixtures.appGlideModuleDeclaration(),
                )

            assertFailsWith<InvalidGlideSourceException> { parser.parseAppGlideModule() }
        }
    }

    @Test
    fun parseAppGlideModule_withKspIndexMissingModulesEvenWithExtensionsArg_throwsInvalidGlideSourceException() {
        val malformedKspIndex =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_BadKsp",
                qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_BadKsp",
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        AppGlideModuleConstants.INDEX_EXTENSIONS_NAME,
                                        listOf("com.example.Ext"),
                                    )
                                ),
                            defaultArguments = emptyList(),
                        )
                    ),
            )
        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(malformedKspIndex))
            )
        val parser =
            AppGlideModuleParser(
                KspFixtures.createEnvironment(),
                resolver,
                KspFixtures.appGlideModuleDeclaration(),
            )

        assertFailsWith<InvalidGlideSourceException> { parser.parseAppGlideModule() }
    }

    @Test
    fun parseAppGlideModule_withExcludesSingleValueListAndDefaultFallback_excludesExpectedModules() {
        val lib1 = KspFixtures.libraryGlideModuleDeclaration("com.example.Lib1")
        val lib2 = KspFixtures.libraryGlideModuleDeclaration("com.example.Lib2")
        val lib3 = KspFixtures.libraryGlideModuleDeclaration("com.example.Lib3")
        val kspIndex =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_All",
                qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_All",
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf(
                                            "com.example.Lib1",
                                            "com.example.Lib2",
                                            "com.example.Lib3",
                                        ),
                                    )
                                )
                        )
                    ),
            )
        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(kspIndex))
            )

        // Single KSType value in arguments
        val singleExcludeApp =
            KspFixtures.appGlideModuleDeclaration(
                annotations =
                    listOf(
                        KspFixtures.glideModuleAnnotation(),
                        KspFixtures.excludesAnnotation(
                            arguments = listOf(FakeKSValueArgument("value", FakeKSType(lib1)))
                        ),
                    )
            )
        val singleResult =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, singleExcludeApp)
                .parseAppGlideModule()
        assertThat(singleResult.allowedLibraryGlideModuleNames)
            .containsExactly("com.example.Lib2", "com.example.Lib3")
            .inOrder()

        // List<KSType> in arguments
        val listExcludeApp =
            KspFixtures.appGlideModuleDeclaration(
                annotations =
                    listOf(
                        KspFixtures.glideModuleAnnotation(),
                        KspFixtures.excludesAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        "value",
                                        listOf(FakeKSType(lib1), FakeKSType(lib3)),
                                    )
                                )
                        ),
                    )
            )
        val listResult =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, listExcludeApp)
                .parseAppGlideModule()
        assertThat(listResult.allowedLibraryGlideModuleNames).containsExactly("com.example.Lib2")

        // Fallback to defaultArguments when arguments is empty
        val defaultFallbackExcludeApp =
            KspFixtures.appGlideModuleDeclaration(
                annotations =
                    listOf(
                        KspFixtures.glideModuleAnnotation(),
                        KspFixtures.excludesAnnotation(
                            arguments = emptyList(),
                            defaultArguments =
                                listOf(FakeKSValueArgument("value", listOf(FakeKSType(lib2)))),
                        ),
                    )
            )
        val fallbackResult =
            AppGlideModuleParser(
                    KspFixtures.createEnvironment(),
                    resolver,
                    defaultFallbackExcludeApp,
                )
                .parseAppGlideModule()
        assertThat(fallbackResult.allowedLibraryGlideModuleNames)
            .containsExactly("com.example.Lib1", "com.example.Lib3")
            .inOrder()
    }

    @Test
    fun parseAppGlideModule_withEmptyOrInvalidExcludes_throwsInvalidGlideSourceException() {
        val emptyNoArgs =
            KspFixtures.excludesAnnotation(arguments = emptyList(), defaultArguments = emptyList())
        val emptyListArg =
            KspFixtures.excludesAnnotation(
                arguments = listOf(FakeKSValueArgument("value", emptyList<Any>()))
            )
        val nonLibraryModuleTarget =
            KspFixtures.excludesAnnotation(
                arguments =
                    listOf(
                        FakeKSValueArgument(
                            "value",
                            FakeKSType(
                                KspFixtures.appGlideModuleDeclaration("com.example.OtherApp")
                            ),
                        )
                    )
            )
        val invalidNonTypeArg =
            KspFixtures.excludesAnnotation(
                arguments = listOf(FakeKSValueArgument("value", "not-a-kstype"))
            )
        val extraArg =
            KspFixtures.excludesAnnotation(
                arguments =
                    listOf(
                        FakeKSValueArgument(
                            "value",
                            FakeKSType(KspFixtures.libraryGlideModuleDeclaration("com.example.Lib")),
                        ),
                        FakeKSValueArgument("other", "unexpected"),
                    )
            )

        for (badAnnotation in
            listOf(
                emptyNoArgs,
                emptyListArg,
                nonLibraryModuleTarget,
                invalidNonTypeArg,
                extraArg,
            )) {
            val appModule =
                KspFixtures.appGlideModuleDeclaration(
                    qualifiedName = "com.example.AppModule",
                    annotations = listOf(KspFixtures.glideModuleAnnotation(), badAnnotation),
                )
            val parser =
                AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)

            val exception =
                assertFailsWith<InvalidGlideSourceException> { parser.parseAppGlideModule() }
            assertThat(exception.userMessage)
                .isEqualTo(
                    AppGlideModuleConstants.INVALID_EXCLUDES_ANNOTATION_MESSAGE.format(
                        "com.example.AppModule"
                    )
                )
        }
    }

    @Test
    fun parseAppGlideModule_sortsGloballyInAsciiOrder_andDeduplicatesModulesAndSources() {
        val okhttp = "com.bumptech.glide.integration.okhttp3.OkHttpLibraryGlideModule"
        val defaultPkgLib = "LibraryModule"
        val zebraLib = "org.example.ZebraModule"
        val alphaLib = "com.alpha.AlphaModule"

        val javaIndexZ =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_Z",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_Z",
                containingFile = FakeKSFile("GlideIndexer_Z.java"),
                annotationsList =
                    listOf(
                        KspFixtures.javaIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf(okhttp, zebraLib),
                                    )
                                )
                        )
                    ),
            )
        val javaIndexDup =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_A",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_A",
                containingFile = FakeKSFile("GlideIndexer_A.java"),
                annotationsList =
                    listOf(
                        KspFixtures.javaIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf(alphaLib, okhttp),
                                    )
                                )
                        )
                    ),
            )
        val kspIndexB =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_B",
                qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_B",
                containingFile = FakeKSFile("GlideIndexer_B.kt"),
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf(defaultPkgLib, okhttp),
                                    )
                                )
                        )
                    ),
            )
        // Same qualifiedName returned twice from resolver to verify sources deduplication
        val kspIndexBDuplicate =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_B",
                qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_B",
                containingFile = FakeKSFile("GlideIndexer_B.kt"),
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf(defaultPkgLib),
                                    )
                                )
                        )
                    ),
            )

        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(
                        GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME to
                            listOf(javaIndexZ, javaIndexDup),
                        GlideSymbolProcessorConstants.PACKAGE_NAME to
                            listOf(kspIndexB, kspIndexBDuplicate),
                    )
            )
        val appModule = KspFixtures.appGlideModuleDeclaration()

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, appModule)
                .parseAppGlideModule()

        // ASCII order: 'L' (LibraryModule) < 'c' (com.alpha..., com.bumptech...) < 'o' (org...)
        assertThat(data.allowedLibraryGlideModuleNames)
            .containsExactly(defaultPkgLib, alphaLib, okhttp, zebraLib)
            .inOrder()

        // Sources are deduplicated and sorted deterministically by qualified name
        assertThat(data.sources.map { it.qualifiedName?.asString() })
            .containsExactly(
                "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_A",
                "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_Z",
                "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_B",
            )
            .inOrder()
    }
}
