package com.bumptech.glide.annotation.ksp

import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Origin
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GlideSymbolProcessorRegressionTest {

    @Test
    fun process_appModuleWithDeferredLibraryModule_defersAppModuleUntilLibraryResolves() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val appModule = KspFixtures.appGlideModuleDeclaration("com.example.AppModule")
        var libResolved = false
        val deferredLib = deferredLibraryModule("com.example.DeferredLib") { libResolved }
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1 =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(appModule, deferredLib) })
            )
        assertThat(round1).containsExactly(deferredLib, appModule)
        assertThat(codeGenerator.files).isEmpty()

        libResolved = true
        val round2 =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(appModule, deferredLib) })
            )
        assertThat(round2).containsExactly(appModule)
        assertThat(codeGenerator.files).hasSize(1)

        val indexerDecl =
            kspIndexerDeclaration(codeGenerator.files.single().fileName, "com.example.DeferredLib")
        val round3 =
            processor.process(
                FakeResolver(
                    symbolsProvider = { sequenceOf(appModule) },
                    declarationsByPackage =
                        mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(indexerDecl)),
                )
            )
        assertThat(round3).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).hasSize(2)
        assertThat(codeGenerator.files[1].content).contains("DeferredLib().registerComponents")
    }

    @Test
    fun process_secondAppModuleAfterGenerated_logsSingleAppModuleErrorInsteadOfOverwriting() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val app1 = KspFixtures.appGlideModuleDeclaration("com.example.App1")
        val app2 = KspFixtures.appGlideModuleDeclaration("com.example.App2")
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred = processor.process(FakeResolver(symbolsProvider = { sequenceOf(app1) }))
        assertThat(round1Deferred).isEmpty()
        assertThat(codeGenerator.files).hasSize(1)

        val round2Deferred = processor.process(FakeResolver(symbolsProvider = { sequenceOf(app2) }))
        assertThat(round2Deferred).isEmpty()
        assertThat(codeGenerator.files).hasSize(1)
        assertThat(logger.errorMessages)
            .containsExactly(
                GlideSymbolProcessorConstants.SINGLE_APP_MODULE_ERROR.format(
                    "[com.example.App1, com.example.App2]"
                )
            )
    }

    @Test
    fun process_invalidLibraryModuleKindsAndModifiers_logsErrorAndWritesNoIndexer() {
        val invalidModules =
            listOf(
                KspFixtures.libraryGlideModuleDeclaration(
                    "com.example.ObjectLib",
                    classKind = ClassKind.OBJECT,
                ),
                KspFixtures.libraryGlideModuleDeclaration(
                    "com.example.AbstractLib",
                    modifiers = setOf(Modifier.ABSTRACT),
                ),
                KspFixtures.libraryGlideModuleDeclaration(
                    "com.example.SealedLib",
                    modifiers = setOf(Modifier.SEALED),
                ),
                KspFixtures.libraryGlideModuleDeclaration(
                    "com.example.InnerLib",
                    modifiers = setOf(Modifier.INNER),
                ),
                KspFixtures.libraryGlideModuleDeclaration(
                    "com.example.PrivateLib",
                    modifiers = setOf(Modifier.PRIVATE),
                ),
                KspFixtures.libraryGlideModuleDeclaration(
                    "com.example.JavaPkgPrivateLib",
                    origin = Origin.JAVA,
                ),
            )
        for (invalidModule in invalidModules) {
            val codeGenerator = FakeCodeGenerator()
            val logger = FakeKSPLogger()
            val processor =
                GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

            processor.process(FakeResolver(symbolsProvider = { sequenceOf(invalidModule) }))

            assertThat(codeGenerator.files).isEmpty()
            assertThat(logger.errorMessages).hasSize(1)
        }
    }

    @Test
    fun process_libraryModuleWithPrivateOrArgConstructor_logsErrorAndWritesNoIndexer() {
        val privateCtorLib =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.PrivateCtorLib",
                constructors = emptyList(),
            )
        privateCtorLib.declarationList =
            listOf(
                KspFixtures.noArgConstructor(privateCtorLib, modifiers = setOf(Modifier.PRIVATE))
            )

        val argCtorLib =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.ArgCtorLib",
                constructors = emptyList(),
            )
        argCtorLib.declarationList = listOf(KspFixtures.intConstructor(argCtorLib))

        for (invalidLib in listOf(privateCtorLib, argCtorLib)) {
            val codeGenerator = FakeCodeGenerator()
            val logger = FakeKSPLogger()
            val processor =
                GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

            processor.process(FakeResolver(symbolsProvider = { sequenceOf(invalidLib) }))

            assertThat(codeGenerator.files).isEmpty()
            assertThat(logger.errorMessages).hasSize(1)
            assertThat(logger.errorMessages.single()).contains("zero-argument constructor")
        }
    }

    @Test
    fun process_internalLibraryModuleWithoutAppModule_logsErrorAndWritesNoIndexer() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val internalLib =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.InternalLib",
                modifiers = setOf(Modifier.INTERNAL),
            )
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        processor.process(FakeResolver(symbolsProvider = { sequenceOf(internalLib) }))

        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single()).contains("internal")
    }

    @Test
    fun process_internalLibraryModuleWithDeferredAppModule_defersThenSucceeds() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val internalLib =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.InternalLib",
                modifiers = setOf(Modifier.INTERNAL),
            )
        var appResolved = false
        val deferredApp =
            FakeKSClassDeclaration(
                simpleName = "AppModule",
                qualifiedName = "com.example.AppModule",
                containingFile = FakeKSFile("AppModule.kt"),
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference {
                            if (appResolved) {
                                FakeKSType(KspFixtures.appGlideModuleClass, isError = false)
                            } else {
                                FakeKSType(
                                    FakeKSClassDeclaration("MissingAppBase", "MissingAppBase"),
                                    isError = true,
                                )
                            }
                        }
                    ),
                annotationList = listOf(KspFixtures.glideModuleAnnotation()),
            )
        deferredApp.declarationList = listOf(KspFixtures.noArgConstructor(deferredApp))
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(internalLib, deferredApp) })
            )
        assertThat(round1Deferred).containsExactly(deferredApp, internalLib)
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).isEmpty()

        appResolved = true
        val round2Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(internalLib, deferredApp) })
            )
        assertThat(round2Deferred).containsExactly(deferredApp)
        assertThat(codeGenerator.files).hasSize(1)
        assertThat(logger.errorMessages).isEmpty()
    }

    @Test
    fun process_pkgPrivateGlideJavaLibWithDeferredApp_defersThenSucceeds() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val pkgPrivateLib = pkgPrivateJavaLibraryModule("com.bumptech.glide.PkgPrivateLib")
        val pkgPrivateCtorLib =
            pkgPrivateJavaLibraryModule(
                "com.bumptech.glide.PkgPrivateCtorLib",
                classModifiers = setOf(Modifier.PUBLIC),
            )
        var appResolved = false
        val deferredApp = deferredAppModule("com.example.AppModule") { appResolved }
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred =
            processor.process(
                FakeResolver(
                    symbolsProvider = { sequenceOf(pkgPrivateLib, pkgPrivateCtorLib, deferredApp) }
                )
            )
        assertThat(round1Deferred).containsExactly(deferredApp, pkgPrivateCtorLib, pkgPrivateLib)
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).isEmpty()

        appResolved = true
        val round2Deferred =
            processor.process(
                FakeResolver(
                    symbolsProvider = { sequenceOf(pkgPrivateLib, pkgPrivateCtorLib, deferredApp) }
                )
            )
        assertThat(round2Deferred).containsExactly(deferredApp)
        assertThat(codeGenerator.files).hasSize(1)
        assertThat(logger.errorMessages).isEmpty()

        val indexerDecl =
            kspIndexerDeclaration(
                codeGenerator.files.single().fileName,
                "com.bumptech.glide.PkgPrivateCtorLib",
                "com.bumptech.glide.PkgPrivateLib",
            )
        val round3Deferred =
            processor.process(
                FakeResolver(
                    symbolsProvider = { sequenceOf(deferredApp) },
                    declarationsByPackage =
                        mapOf(GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(indexerDecl)),
                )
            )
        assertThat(round3Deferred).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).hasSize(2)
        val generated = codeGenerator.files[1].content
        assertThat(generated).contains("PkgPrivateCtorLib().registerComponents")
        assertThat(generated).contains("PkgPrivateLib().registerComponents")
    }

    @Test
    fun process_pkgPrivateGlideJavaLibWhenNoAppResolves_rejectsOnFinalRound() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val pkgPrivateLib = pkgPrivateJavaLibraryModule("com.bumptech.glide.PkgPrivateLib")
        var libResolved = false
        val deferredLib = deferredLibraryModule("com.example.DeferredLib") { libResolved }
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(pkgPrivateLib, deferredLib) })
            )
        assertThat(round1Deferred).containsExactly(deferredLib, pkgPrivateLib)
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).isEmpty()

        libResolved = true
        val round2Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(pkgPrivateLib, deferredLib) })
            )
        assertThat(round2Deferred).isEmpty()
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single()).contains("package-private")
    }

    @Test
    fun process_pkgPrivateCtorGlideJavaLibWhenNoAppResolves_rejectsOnFinalRound() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val pkgPrivateCtorLib =
            pkgPrivateJavaLibraryModule(
                "com.bumptech.glide.PkgPrivateCtorLib",
                classModifiers = setOf(Modifier.PUBLIC),
            )
        var libResolved = false
        val deferredLib = deferredLibraryModule("com.example.DeferredLib") { libResolved }
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(pkgPrivateCtorLib, deferredLib) })
            )
        assertThat(round1Deferred).containsExactly(deferredLib, pkgPrivateCtorLib)
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).isEmpty()

        libResolved = true
        val round2Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(pkgPrivateCtorLib, deferredLib) })
            )
        assertThat(round2Deferred).isEmpty()
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single()).contains("zero-argument constructor")
    }

    @Test
    fun process_pkgPrivateOtherPkgJavaLibWithDeferredApp_rejectsImmediately() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val otherPkgLib = pkgPrivateJavaLibraryModule("com.example.PkgPrivateLib")
        val deferredApp = deferredAppModule("com.example.AppModule") { false }
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred =
            processor.process(
                FakeResolver(symbolsProvider = { sequenceOf(otherPkgLib, deferredApp) })
            )

        assertThat(round1Deferred).containsExactly(deferredApp)
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single()).contains("package-private")
    }

    @Test
    fun process_nestedClassInsidePrivateEnclosingClass_logsError() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val privateOuter =
            FakeKSClassDeclaration(
                simpleName = "PrivateOuter",
                qualifiedName = "com.example.PrivateOuter",
                modifiers = setOf(Modifier.PRIVATE),
            )
        val nestedLib =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.PrivateOuter.NestedLib",
                parentDeclaration = privateOuter,
            )
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        processor.process(FakeResolver(symbolsProvider = { sequenceOf(nestedLib) }))

        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single()).contains("enclosing class")
    }

    private fun pkgPrivateJavaLibraryModule(
        qualifiedName: String,
        classModifiers: Set<Modifier> = emptySet(),
    ): FakeKSClassDeclaration {
        val decl =
            KspFixtures.libraryGlideModuleDeclaration(
                qualifiedName = qualifiedName,
                containingFile = FakeKSFile("${qualifiedName.substringAfterLast('.')}.java"),
                constructors = emptyList(),
                modifiers = classModifiers,
                origin = Origin.JAVA,
            )
        decl.declarationList = listOf(KspFixtures.noArgConstructor(decl, origin = Origin.JAVA))
        return decl
    }

    private fun deferredAppModule(
        qualifiedName: String,
        isResolved: () -> Boolean,
    ): FakeKSClassDeclaration {
        val decl =
            FakeKSClassDeclaration(
                simpleName = qualifiedName.substringAfterLast('.'),
                qualifiedName = qualifiedName,
                containingFile = FakeKSFile("${qualifiedName.substringAfterLast('.')}.kt"),
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference {
                            if (isResolved()) {
                                FakeKSType(KspFixtures.appGlideModuleClass, isError = false)
                            } else {
                                FakeKSType(
                                    FakeKSClassDeclaration("MissingAppBase", "MissingAppBase"),
                                    isError = true,
                                )
                            }
                        }
                    ),
                annotationList = listOf(KspFixtures.glideModuleAnnotation()),
            )
        decl.declarationList = listOf(KspFixtures.noArgConstructor(decl))
        return decl
    }

    private fun deferredLibraryModule(
        qualifiedName: String,
        isResolved: () -> Boolean,
    ): FakeKSClassDeclaration {
        val decl =
            FakeKSClassDeclaration(
                simpleName = qualifiedName.substringAfterLast('.'),
                qualifiedName = qualifiedName,
                containingFile = FakeKSFile("${qualifiedName.substringAfterLast('.')}.kt"),
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference {
                            if (isResolved()) {
                                FakeKSType(KspFixtures.libraryGlideModuleClass, isError = false)
                            } else {
                                FakeKSType(
                                    FakeKSClassDeclaration("GeneratedBase", "GeneratedBase"),
                                    isError = true,
                                )
                            }
                        }
                    ),
                annotationList = listOf(KspFixtures.glideModuleAnnotation()),
            )
        decl.declarationList = listOf(KspFixtures.noArgConstructor(decl))
        return decl
    }

    private fun kspIndexerDeclaration(
        indexerName: String,
        vararg moduleQualifiedNames: String,
    ): FakeKSDeclaration =
        FakeKSDeclaration(
            simpleName = indexerName,
            qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.$indexerName",
            containingFile = FakeKSFile("$indexerName.kt"),
            annotationsList =
                listOf(
                    KspFixtures.kspIndexAnnotation(
                        arguments =
                            listOf(
                                FakeKSValueArgument(
                                    IndexGenerator.INDEX_MODULES_NAME,
                                    moduleQualifiedNames.toList(),
                                )
                            )
                    )
                ),
        )
}
