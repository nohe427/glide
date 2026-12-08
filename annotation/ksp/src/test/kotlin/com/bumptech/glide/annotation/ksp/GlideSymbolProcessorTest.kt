package com.bumptech.glide.annotation.ksp

import com.google.common.truth.Truth.assertThat
import com.google.devtools.ksp.symbol.KSAnnotated
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class GlideSymbolProcessorTest {

    @Test
    fun process_libraryGlideModules_writesIndexerWithAggregatingTrue() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val libFile1 = FakeKSFile("Lib1.kt")
        val libFile2 = FakeKSFile("Lib2.kt")
        val lib1 =
            KspFixtures.libraryGlideModuleDeclaration("com.example.Lib1", containingFile = libFile1)
        val lib2 =
            KspFixtures.libraryGlideModuleDeclaration("com.example.Lib2", containingFile = libFile2)
        val resolver =
            FakeResolver(
                symbolsProvider = { annotation ->
                    if (annotation == "com.bumptech.glide.annotation.GlideModule") {
                        sequenceOf(lib2, lib1)
                    } else {
                        emptySequence()
                    }
                }
            )
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val deferred = processor.process(resolver)

        assertThat(deferred).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).hasSize(1)
        val indexerFile = codeGenerator.files.single()
        assertThat(indexerFile.packageName).isEqualTo(GlideSymbolProcessorConstants.PACKAGE_NAME)
        assertThat(indexerFile.fileName).startsWith("GlideIndexer_GlideModule_")
        assertThat(indexerFile.dependencies.aggregating).isTrue()
        assertThat(indexerFile.dependencies.originatingFiles).containsExactly(libFile1, libFile2)
        assertThat(indexerFile.content).contains("com.example.Lib1")
        assertThat(indexerFile.content).contains("com.example.Lib2")
    }

    @Test
    fun process_appGlideModule_writesGeneratedAppGlideModuleImplWithAggregatingTrue() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val appFile = FakeKSFile("MyAppModule.kt")
        val appModule =
            KspFixtures.appGlideModuleDeclaration(
                "com.example.MyAppModule",
                containingFile = appFile,
            )
        val kspIndexerFile = FakeKSFile("GlideIndexer_Local.kt")
        val localKspIndexer =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_Local",
                qualifiedName = "${GlideSymbolProcessorConstants.PACKAGE_NAME}.GlideIndexer_Local",
                containingFile = kspIndexerFile,
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf("LibraryModule"),
                                    )
                                )
                        )
                    ),
            )
        // Classpath dependency indexer has containingFile == null
        val classpathJavaIndexer =
            FakeKSDeclaration(
                simpleName = "GlideIndexer_Classpath",
                qualifiedName =
                    "${GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME}.GlideIndexer_Classpath",
                containingFile = null,
                annotationsList =
                    listOf(
                        KspFixtures.javaIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        "com.bumptech.glide.integration.okhttp3.OkHttpLibraryGlideModule",
                                    )
                                )
                        )
                    ),
            )
        val resolver =
            FakeResolver(
                symbolsProvider = { sequenceOf(appModule) },
                declarationsByPackage =
                    mapOf(
                        GlideSymbolProcessorConstants.PACKAGE_NAME to listOf(localKspIndexer),
                        GlideSymbolProcessorConstants.JAVA_ANNOTATION_PACKAGE_NAME to
                            listOf(classpathJavaIndexer),
                    ),
            )
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val deferred = processor.process(resolver)

        assertThat(deferred).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).hasSize(1)
        val generatedApp = codeGenerator.files.single()
        assertThat(generatedApp.packageName).isEqualTo(AppGlideModuleConstants.GLIDE_PACKAGE_NAME)
        assertThat(generatedApp.fileName).isEqualTo("GeneratedAppGlideModuleImpl")
        assertThat(generatedApp.dependencies.aggregating).isTrue()
        assertThat(generatedApp.dependencies.originatingFiles)
            .containsExactly(kspIndexerFile, appFile)
        val libraryIdx = generatedApp.content.indexOf("LibraryModule().registerComponents")
        val okhttpIdx =
            generatedApp.content.indexOf("OkHttpLibraryGlideModule().registerComponents")
        assertThat(libraryIdx).isGreaterThan(-1)
        assertThat(okhttpIdx).isGreaterThan(libraryIdx)
    }

    @Test
    fun process_appAndLibraryModulesInSameRound_defersAppModuleAndGeneratesBothWithAggregatingTrue() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val libFile = FakeKSFile("LibModule.kt")
        val appFile = FakeKSFile("AppModule.kt")
        val libModule =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.LibModule",
                containingFile = libFile,
            )
        val appModule =
            KspFixtures.appGlideModuleDeclaration("com.example.AppModule", containingFile = appFile)

        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        // Round 1: both AppModule and LibModule are present -> writes indexer and defers AppModule
        val round1Deferred =
            processor.process(FakeResolver(symbolsProvider = { sequenceOf(appModule, libModule) }))

        assertThat(round1Deferred).containsExactly(appModule)
        assertThat(codeGenerator.files).hasSize(1)
        assertThat(codeGenerator.files[0].fileName).startsWith("GlideIndexer_GlideModule_")
        assertThat(codeGenerator.files[0].dependencies.aggregating).isTrue()

        // Round 2: indexer generated in round 1 is now visible in package; only deferred AppModule
        val generatedIndexerFile = FakeKSFile("${codeGenerator.files[0].fileName}.kt")
        val generatedIndexerDecl =
            FakeKSDeclaration(
                simpleName = codeGenerator.files[0].fileName,
                qualifiedName =
                    "${GlideSymbolProcessorConstants.PACKAGE_NAME}.${codeGenerator.files[0].fileName}",
                containingFile = generatedIndexerFile,
                annotationsList =
                    listOf(
                        KspFixtures.kspIndexAnnotation(
                            arguments =
                                listOf(
                                    FakeKSValueArgument(
                                        IndexGenerator.INDEX_MODULES_NAME,
                                        listOf("com.example.LibModule"),
                                    )
                                )
                        )
                    ),
            )
        val round2Deferred =
            processor.process(
                FakeResolver(
                    symbolsProvider = { sequenceOf(appModule) },
                    declarationsByPackage =
                        mapOf(
                            GlideSymbolProcessorConstants.PACKAGE_NAME to
                                listOf(generatedIndexerDecl)
                        ),
                )
            )

        assertThat(round2Deferred).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).hasSize(2)
        assertThat(codeGenerator.files[1].fileName).isEqualTo("GeneratedAppGlideModuleImpl")
        assertThat(codeGenerator.files[1].dependencies.aggregating).isTrue()
        assertThat(codeGenerator.files[1].content).contains("LibModule().registerComponents")
    }

    @Test
    fun process_libraryModuleInRoundAfterAppGlideModuleGenerated_logsError() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val appModule = KspFixtures.appGlideModuleDeclaration("com.example.AppModule")
        val lateLibraryModule = KspFixtures.libraryGlideModuleDeclaration("com.example.LateLib")

        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val round1Deferred =
            processor.process(FakeResolver(symbolsProvider = { sequenceOf(appModule) }))
        assertThat(round1Deferred).isEmpty()
        assertThat(codeGenerator.files).hasSize(1)
        assertThat(codeGenerator.files[0].fileName).isEqualTo("GeneratedAppGlideModuleImpl")
        assertThat(logger.errorMessages).isEmpty()

        // Round 2: a late LibraryGlideModule arrives after GeneratedAppGlideModuleImpl was written
        processor.process(FakeResolver(symbolsProvider = { sequenceOf(lateLibraryModule) }))

        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single())
            .contains("LibraryGlideModules after processing the AppGlideModule")
        // Should not have written an indexer after AppGlideModule
        assertThat(codeGenerator.files).hasSize(1)
    }

    @Test
    fun process_singleUseSequence_iteratesOnceAndDefersInvalidSymbolsUntilValidOnNextRound() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        var superTypeResolved = false
        val deferredLibModule =
            FakeKSClassDeclaration(
                simpleName = "GeneratedBaseLib",
                qualifiedName = "com.example.GeneratedBaseLib",
                containingFile = FakeKSFile("GeneratedBaseLib.kt"),
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference {
                            if (superTypeResolved) {
                                FakeKSType(KspFixtures.libraryGlideModuleClass, isError = false)
                            } else {
                                FakeKSType(
                                    FakeKSClassDeclaration("Unresolved", "Unresolved"),
                                    isError = true,
                                )
                            }
                        }
                    ),
                annotationList = listOf(KspFixtures.glideModuleAnnotation()),
            )
        deferredLibModule.declarationList = listOf(KspFixtures.noArgConstructor(deferredLibModule))
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        // Sequence backed by a single-use iterator (equivalent to constrainOnce())
        val round1Sequence = singlePassSequence(listOf<KSAnnotated>(deferredLibModule))
        val round1Deferred = processor.process(FakeResolver(symbolsProvider = { round1Sequence }))

        // Must NOT trigger INVALID_ANNOTATED_CLASS on round 1; must defer invalid symbol cleanly.
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).isEmpty()
        assertThat(round1Deferred).containsExactly(deferredLibModule)

        // Round 2: supertype is now resolved -> validation passes and indexer is generated.
        superTypeResolved = true
        val round2Sequence = singlePassSequence(listOf<KSAnnotated>(deferredLibModule))
        val round2Deferred = processor.process(FakeResolver(symbolsProvider = { round2Sequence }))

        assertThat(round2Deferred).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(codeGenerator.files).hasSize(1)
        assertThat(codeGenerator.files.single().fileName).startsWith("GlideIndexer_GlideModule_")
        assertThat(codeGenerator.files.single().dependencies.aggregating).isTrue()
    }

    @Test
    fun process_validNonModuleAnnotatedClassWithDeferredInvalidSymbol_logsErrorOnlyForValidNonModule() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val invalidDeferredSymbol =
            FakeKSClassDeclaration(
                simpleName = "DeferredModule",
                qualifiedName = "com.example.DeferredModule",
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference(
                            FakeKSType(
                                FakeKSClassDeclaration("MissingBase", "MissingBase"),
                                isError = true,
                            )
                        )
                    ),
            )
        val validNonModule =
            FakeKSClassDeclaration(
                simpleName = "NotAGlideModule",
                qualifiedName = "com.example.NotAGlideModule",
            )
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val singlePassSymbols =
            singlePassSequence(listOf<KSAnnotated>(invalidDeferredSymbol, validNonModule))
        val deferred = processor.process(FakeResolver(symbolsProvider = { singlePassSymbols }))

        assertThat(deferred).containsExactly(invalidDeferredSymbol)
        assertThat(logger.errorMessages).hasSize(1)
        val errorMessage = logger.errorMessages.single()
        assertThat(errorMessage)
            .contains(
                GlideSymbolProcessorConstants.INVALID_ANNOTATED_CLASS.format(
                    listOf(validNonModule.location.toString())
                )
            )
        assertThat(errorMessage).doesNotContain(invalidDeferredSymbol.location.toString())
    }

    @Test
    fun process_libraryGlideModuleWithNullQualifiedName_logsErrorInsteadOfThrowingNpe() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val unnamedLibModule = KspFixtures.libraryGlideModuleDeclaration(qualifiedName = null)
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val deferred =
            processor.process(FakeResolver(symbolsProvider = { sequenceOf(unnamedLibModule) }))

        assertThat(deferred).isEmpty()
        assertThat(codeGenerator.files).isEmpty()
        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single()).contains("must have a qualified name")
    }

    @Test
    fun process_duplicateLibraryGlideModules_warnsAndDeduplicatesInIndexer() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val file1 = FakeKSFile("Dup1.kt")
        val file2 = FakeKSFile("Dup2.kt")
        val dup1 =
            KspFixtures.libraryGlideModuleDeclaration("com.example.DupLib", containingFile = file1)
        val dup2 =
            KspFixtures.libraryGlideModuleDeclaration("com.example.DupLib", containingFile = file2)
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        val deferred = processor.process(FakeResolver(symbolsProvider = { sequenceOf(dup1, dup2) }))

        assertThat(deferred).isEmpty()
        assertThat(logger.errorMessages).isEmpty()
        assertThat(logger.warnMessages)
            .containsExactly(
                GlideSymbolProcessorConstants.DUPLICATE_LIBRARY_MODULE_ERROR.format(
                    listOf("com.example.DupLib")
                )
            )
        assertThat(codeGenerator.files).hasSize(1)
        val indexer = codeGenerator.files.single()
        assertThat(indexer.dependencies.aggregating).isTrue()
        assertThat(indexer.fileName).isEqualTo("GlideIndexer_GlideModule_com_example_DupLib")
    }

    @Test
    fun process_multipleAppGlideModulesInReversedOrder_logsSortedSingleAppModuleError() {
        val app1 = KspFixtures.appGlideModuleDeclaration("com.example.Module1")
        val app2 = KspFixtures.appGlideModuleDeclaration("com.example.Module2")
        val reversedLogger = FakeKSPLogger()
        val forwardLogger = FakeKSPLogger()
        val reversedCodeGen = FakeCodeGenerator()
        val forwardCodeGen = FakeCodeGenerator()

        val reversedDeferred =
            GlideSymbolProcessor(KspFixtures.createEnvironment(reversedCodeGen, reversedLogger))
                .process(FakeResolver(symbolsProvider = { sequenceOf(app2, app1) }))
        val forwardDeferred =
            GlideSymbolProcessor(KspFixtures.createEnvironment(forwardCodeGen, forwardLogger))
                .process(FakeResolver(symbolsProvider = { sequenceOf(app1, app2) }))

        assertThat(reversedDeferred).isEmpty()
        assertThat(forwardDeferred).isEmpty()
        assertThat(reversedCodeGen.files).isEmpty()
        assertThat(reversedLogger.errorMessages).hasSize(1)
        assertThat(reversedLogger.errorMessages).isEqualTo(forwardLogger.errorMessages)
        assertThat(reversedLogger.errorMessages.single())
            .isEqualTo(
                GlideSymbolProcessorConstants.SINGLE_APP_MODULE_ERROR.format(
                    "[com.example.Module1, com.example.Module2]"
                )
            )
    }

    @Test
    fun process_multipleInvalidAnnotatedClassesInReversedOrder_logsSortedError() {
        val invalid1 =
            FakeKSClassDeclaration(
                simpleName = "Invalid1",
                qualifiedName = "com.example.Invalid1",
                containingFile = FakeKSFile("Invalid1.kt"),
            )
        val invalid2 =
            FakeKSClassDeclaration(
                simpleName = "Invalid2",
                qualifiedName = "com.example.Invalid2",
                containingFile = FakeKSFile("Invalid2.kt"),
            )
        val logger = FakeKSPLogger()
        val processor =
            GlideSymbolProcessor(KspFixtures.createEnvironment(FakeCodeGenerator(), logger))
        val resolver = FakeResolver(symbolsProvider = { sequenceOf(invalid2, invalid1) })

        val deferred = processor.process(resolver)

        assertThat(deferred).isEmpty()
        assertThat(logger.errorMessages)
            .containsExactly(
                GlideSymbolProcessorConstants.INVALID_ANNOTATED_CLASS.format(
                    listOf(invalid1.location.toString(), invalid2.location.toString())
                )
            )
    }

    @Test
    fun process_lateLibraryModulesAfterAppModuleInReversedOrder_logsSortedLibraryModules() {
        val codeGenerator = FakeCodeGenerator()
        val logger = FakeKSPLogger()
        val appModule = KspFixtures.appGlideModuleDeclaration("com.example.AppModule")
        val lateLib1 = KspFixtures.libraryGlideModuleDeclaration("com.example.LateLib1")
        val lateLib2 = KspFixtures.libraryGlideModuleDeclaration("com.example.LateLib2")
        val processor = GlideSymbolProcessor(KspFixtures.createEnvironment(codeGenerator, logger))

        processor.process(FakeResolver(symbolsProvider = { sequenceOf(appModule) }))
        processor.process(FakeResolver(symbolsProvider = { sequenceOf(lateLib2, lateLib1) }))

        assertThat(logger.errorMessages).hasSize(1)
        assertThat(logger.errorMessages.single())
            .contains(
                "Found [com.example.LateLib1, com.example.LateLib2] " +
                    "LibraryGlideModules after processing the AppGlideModule"
            )
    }

    @Test
    fun process_duplicateLibraryGlideModulesInReversedOrder_producesIdenticalOutputs() {
        val file1 = FakeKSFile("Dup1.kt")
        val file2 = FakeKSFile("Dup2.kt")
        val dup1 =
            KspFixtures.libraryGlideModuleDeclaration("com.example.DupLib", containingFile = file1)
        val dup2 =
            KspFixtures.libraryGlideModuleDeclaration("com.example.DupLib", containingFile = file2)
        val reversedCodeGen = FakeCodeGenerator()
        val forwardCodeGen = FakeCodeGenerator()
        val reversedLogger = FakeKSPLogger()
        val forwardLogger = FakeKSPLogger()

        GlideSymbolProcessor(KspFixtures.createEnvironment(reversedCodeGen, reversedLogger))
            .process(FakeResolver(symbolsProvider = { sequenceOf(dup2, dup1) }))
        GlideSymbolProcessor(KspFixtures.createEnvironment(forwardCodeGen, forwardLogger))
            .process(FakeResolver(symbolsProvider = { sequenceOf(dup1, dup2) }))

        assertThat(reversedLogger.warnMessages).isEqualTo(forwardLogger.warnMessages)
        assertThat(reversedCodeGen.files.single().dependencies.originatingFiles)
            .containsExactlyElementsIn(forwardCodeGen.files.single().dependencies.originatingFiles)
            .inOrder()
        assertThat(reversedCodeGen.files.single().content)
            .isEqualTo(forwardCodeGen.files.single().content)
    }

    private fun <T> singlePassSequence(items: List<T>): Sequence<T> {
        var iterated = false
        return Sequence {
            if (iterated) {
                throw AssertionError("Sequence was iterated more than once")
            }
            iterated = true
            items.iterator()
        }
    }
}
