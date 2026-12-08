package com.bumptech.glide.annotation.ksp

import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Origin
import kotlin.test.assertFailsWith
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class AppGlideModulesValidationTest {

    @Test
    fun parseAppGlideModule_withContextTypeAliasConstructor_setsHasContextTrue() {
        val contextAlias1 =
            FakeKSTypeAlias(
                simpleName = "ContextAlias1",
                qualifiedName = "com.example.ContextAlias1",
                targetTypeRef = FakeKSTypeReference(FakeKSType(KspFixtures.contextClass)),
            )
        val contextAlias2 =
            FakeKSTypeAlias(
                simpleName = "ContextAlias2",
                qualifiedName = "com.example.ContextAlias2",
                targetTypeRef = FakeKSTypeReference(FakeKSType(contextAlias1)),
            )
        val appModule =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.AppModule",
                constructors = emptyList(),
            )
        appModule.declarationList =
            listOf(
                FakeKSFunctionDeclaration(
                    parameters =
                        listOf(
                            FakeKSValueParameter(
                                paramName = "context",
                                type = FakeKSTypeReference(FakeKSType(contextAlias2)),
                            )
                        ),
                    parentDeclaration = appModule,
                )
            )

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)
                .parseAppGlideModule()

        assertThat(data.constructor.hasContext).isTrue()
    }

    @Test
    fun parseAppGlideModule_withCyclicTypeAliasConstructor_throwsWithoutStackOverflow() {
        val dummyRef = FakeKSTypeReference(FakeKSType(KspFixtures.contextClass))
        val aliasA = FakeKSTypeAlias("AliasA", "com.example.AliasA", targetTypeRef = dummyRef)
        val aliasB =
            FakeKSTypeAlias(
                "AliasB",
                "com.example.AliasB",
                targetTypeRef = FakeKSTypeReference(FakeKSType(aliasA)),
            )
        aliasA.targetTypeRef = FakeKSTypeReference(FakeKSType(aliasB))

        val appModule =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.AppModule",
                constructors = emptyList(),
            )
        appModule.declarationList =
            listOf(
                FakeKSFunctionDeclaration(
                    parameters =
                        listOf(
                            FakeKSValueParameter(
                                paramName = "context",
                                type = FakeKSTypeReference(FakeKSType(aliasA)),
                            )
                        ),
                    parentDeclaration = appModule,
                )
            )

        val exception =
            assertFailsWith<InvalidGlideSourceException> {
                AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)
                    .parseAppGlideModule()
            }
        assertThat(exception.userMessage).isEqualTo(AppGlideModuleConstants.INVALID_MODULE_MESSAGE)
    }

    @Test
    fun parseAppGlideModule_withOnlyPrivateConstructor_throwsAccessibleConstructorError() {
        val privateEmptyApp =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.PrivateEmptyApp",
                constructors = emptyList(),
            )
        privateEmptyApp.declarationList =
            listOf(
                KspFixtures.noArgConstructor(privateEmptyApp, modifiers = setOf(Modifier.PRIVATE))
            )

        val error =
            assertFailsWith<InvalidGlideSourceException> {
                AppGlideModuleParser(
                        KspFixtures.createEnvironment(),
                        FakeResolver(),
                        privateEmptyApp,
                    )
                    .parseAppGlideModule()
            }
        assertThat(error.userMessage).contains("accessible")
    }

    @Test
    fun parseAppGlideModule_withMixedVisibilityConstructors_prefersAccessibleValidCtor() {
        val privateEmptyPublicContextApp =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.MixedApp",
                constructors = emptyList(),
            )
        privateEmptyPublicContextApp.declarationList =
            listOf(
                KspFixtures.noArgConstructor(
                    privateEmptyPublicContextApp,
                    modifiers = setOf(Modifier.PRIVATE),
                ),
                KspFixtures.contextConstructor(privateEmptyPublicContextApp),
            )
        val contextData =
            AppGlideModuleParser(
                    KspFixtures.createEnvironment(),
                    FakeResolver(),
                    privateEmptyPublicContextApp,
                )
                .parseAppGlideModule()
        assertThat(contextData.constructor.hasContext).isTrue()

        val privateContextPublicEmptyApp =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.MixedApp2",
                constructors = emptyList(),
            )
        privateContextPublicEmptyApp.declarationList =
            listOf(
                KspFixtures.contextConstructor(
                    privateContextPublicEmptyApp,
                    modifiers = setOf(Modifier.PRIVATE),
                ),
                KspFixtures.noArgConstructor(privateContextPublicEmptyApp),
            )
        val emptyData =
            AppGlideModuleParser(
                    KspFixtures.createEnvironment(),
                    FakeResolver(),
                    privateContextPublicEmptyApp,
                )
                .parseAppGlideModule()
        assertThat(emptyData.constructor.hasContext).isFalse()
    }

    @Test
    fun parseAppGlideModule_withInternalAppModule_succeeds() {
        val appModule =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.InternalApp",
                modifiers = setOf(Modifier.INTERNAL),
                constructors = emptyList(),
            )
        appModule.declarationList =
            listOf(KspFixtures.noArgConstructor(appModule, modifiers = setOf(Modifier.INTERNAL)))

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), appModule)
                .parseAppGlideModule()

        assertThat(data.name.canonicalName).isEqualTo("com.example.InternalApp")
    }

    @Test
    fun parseAppGlideModule_withInvalidClassKindOrPrivateAppModule_throws() {
        val objectApp =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.ObjectApp",
                classKind = ClassKind.OBJECT,
            )
        val privateApp =
            KspFixtures.appGlideModuleDeclaration(
                qualifiedName = "com.example.PrivateApp",
                modifiers = setOf(Modifier.PRIVATE),
            )

        for (invalidApp in listOf(objectApp, privateApp)) {
            assertFailsWith<InvalidGlideSourceException> {
                AppGlideModuleParser(KspFixtures.createEnvironment(), FakeResolver(), invalidApp)
                    .parseAppGlideModule()
            }
        }
    }

    @Test
    fun parseAppGlideModule_withExcludesTypeAlias_excludesUnderlyingLibraryModule() {
        val targetLib = KspFixtures.libraryGlideModuleDeclaration("com.example.TargetLib")
        val keptLib = KspFixtures.libraryGlideModuleDeclaration("com.example.KeptLib")
        val targetAlias =
            FakeKSTypeAlias(
                simpleName = "TargetLibAlias",
                qualifiedName = "com.aliases.TargetLibAlias",
                targetTypeRef = FakeKSTypeReference(FakeKSType(targetLib)),
            )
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
                                        listOf("com.example.TargetLib", "com.example.KeptLib"),
                                    )
                                )
                        )
                    ),
            )
        val appModule =
            KspFixtures.appGlideModuleDeclaration(
                annotations =
                    listOf(
                        KspFixtures.glideModuleAnnotation(),
                        KspFixtures.excludesAnnotation(
                            arguments =
                                listOf(FakeKSValueArgument("value", FakeKSType(targetAlias)))
                        ),
                    )
            )
        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(kspIndex)),
                classDeclarationsByName = mapOf("com.example.KeptLib" to keptLib),
            )

        val data =
            AppGlideModuleParser(KspFixtures.createEnvironment(), resolver, appModule)
                .parseAppGlideModule()

        assertThat(data.allowedLibraryGlideModuleNames).containsExactly("com.example.KeptLib")
    }

    @Test
    fun parseAppGlideModule_withCrossModuleInternalLibraryInIndexer_throws() {
        val crossModuleInternalLib =
            KspFixtures.libraryGlideModuleDeclaration(
                qualifiedName = "com.dep.InternalLib",
                containingFile = null,
                modifiers = setOf(Modifier.INTERNAL),
                origin = Origin.KOTLIN_LIB,
            )
        val kspIndex =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_Dep",
                qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_Dep",
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf("com.dep.InternalLib"),
                                    )
                                )
                        )
                    ),
            )
        val resolver =
            FakeResolver(
                declarationsByPackage =
                    mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(kspIndex)),
                classDeclarationsByName = mapOf("com.dep.InternalLib" to crossModuleInternalLib),
            )

        val exception =
            assertFailsWith<InvalidGlideSourceException> {
                AppGlideModuleParser(
                        KspFixtures.createEnvironment(),
                        resolver,
                        KspFixtures.appGlideModuleDeclaration(),
                    )
                    .parseAppGlideModule()
            }
        assertThat(exception.userMessage).contains("internal")
    }
}
