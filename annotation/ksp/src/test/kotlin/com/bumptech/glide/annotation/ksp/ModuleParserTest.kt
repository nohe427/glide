package com.bumptech.glide.annotation.ksp

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class ModuleParserTest {

    @Test
    fun extractGlideModules_withDirectAppAndLibraryModules_separatesCorrectly() {
        // AppGlideModule itself extends LibraryGlideModule in Glide, so we include an intermediate
        // AppGlideModule node that extends LibraryGlideModule to verify AppGlideModule takes
        // precedence over LibraryGlideModule.
        val appBase =
            FakeKSClassDeclaration(
                simpleName = "AppGlideModule",
                qualifiedName = "com.bumptech.glide.module.AppGlideModule",
                superTypeRefs =
                    listOf(FakeKSTypeReference(FakeKSType(KspFixtures.libraryGlideModuleClass))),
            )
        val appModule =
            FakeKSClassDeclaration(
                simpleName = "MyAppModule",
                qualifiedName = "com.example.MyAppModule",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(appBase))),
            )
        val libraryModule = KspFixtures.libraryGlideModuleDeclaration("com.example.MyLibraryModule")
        val unrelated =
            FakeKSClassDeclaration(
                simpleName = "Unrelated",
                qualifiedName = "com.example.Unrelated",
            )

        val result = ModuleParser.extractGlideModules(listOf(appModule, libraryModule, unrelated))

        assertThat(result.appModules).containsExactly(appModule)
        assertThat(result.libraryModules).containsExactly(libraryModule)
    }

    @Test
    fun extractGlideModules_withTransitiveSuperTypes_extractsAppAndLibraryModules() {
        val baseApp =
            FakeKSClassDeclaration(
                simpleName = "BaseApp",
                qualifiedName = "com.example.BaseApp",
                superTypeRefs =
                    listOf(FakeKSTypeReference(FakeKSType(KspFixtures.appGlideModuleClass))),
            )
        val childApp =
            FakeKSClassDeclaration(
                simpleName = "ChildApp",
                qualifiedName = "com.example.ChildApp",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(baseApp))),
            )

        val baseLib =
            FakeKSClassDeclaration(
                simpleName = "BaseLib",
                qualifiedName = "com.example.BaseLib",
                superTypeRefs =
                    listOf(FakeKSTypeReference(FakeKSType(KspFixtures.libraryGlideModuleClass))),
            )
        val midLib =
            FakeKSClassDeclaration(
                simpleName = "MidLib",
                qualifiedName = "com.example.MidLib",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(baseLib))),
            )
        val childLib =
            FakeKSClassDeclaration(
                simpleName = "ChildLib",
                qualifiedName = "com.example.ChildLib",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(midLib))),
            )

        val result = ModuleParser.extractGlideModules(listOf(childApp, childLib))

        assertThat(result.appModules).containsExactly(childApp)
        assertThat(result.libraryModules).containsExactly(childLib)
    }

    @Test
    fun extractGlideModules_withNullQualifiedNameOnSuperTypes_doesNotThrowNpe() {
        val unnamedClassSuper =
            FakeKSClassDeclaration(simpleName = "LocalSuper", qualifiedName = null)
        val unnamedNonClassSuper =
            FakeKSDeclaration(simpleName = "ErrorTypeParam", qualifiedName = null)

        val unrelatedWithNullSupers =
            FakeKSClassDeclaration(
                simpleName = "Unrelated",
                qualifiedName = "com.example.Unrelated",
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference(FakeKSType(unnamedClassSuper)),
                        FakeKSTypeReference(FakeKSType(unnamedNonClassSuper)),
                    ),
            )
        val libraryWithNullAndValidSuper =
            FakeKSClassDeclaration(
                simpleName = "ValidLib",
                qualifiedName = "com.example.ValidLib",
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference(FakeKSType(unnamedClassSuper)),
                        FakeKSTypeReference(FakeKSType(unnamedNonClassSuper)),
                        FakeKSTypeReference(FakeKSType(KspFixtures.libraryGlideModuleClass)),
                    ),
            )

        val result =
            ModuleParser.extractGlideModules(
                listOf(unrelatedWithNullSupers, libraryWithNullAndValidSuper)
            )

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).containsExactly(libraryWithNullAndValidSuper)
    }

    @Test
    fun extractGlideModules_withNullQualifiedNameOnAnnotatedDeclaration_doesNotThrowNpe() {
        val unnamedParent =
            FakeKSClassDeclaration(
                simpleName = "UnnamedParent",
                qualifiedName = null,
                superTypeRefs =
                    listOf(FakeKSTypeReference(FakeKSType(KspFixtures.libraryGlideModuleClass))),
            )
        val unnamedLibraryModule =
            FakeKSClassDeclaration(
                simpleName = "UnnamedLib",
                qualifiedName = null,
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(unnamedParent))),
            )
        val unnamedUnrelated =
            FakeKSClassDeclaration(simpleName = "UnnamedOther", qualifiedName = null)

        val result =
            ModuleParser.extractGlideModules(listOf(unnamedLibraryModule, unnamedUnrelated))

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).containsExactly(unnamedLibraryModule)
    }

    @Test
    fun extractGlideModules_withNamedSelfCycleSuperType_returnsWithoutStackOverflow() {
        val selfCyclic =
            FakeKSClassDeclaration(simpleName = "SelfCyclic", qualifiedName = "com.example.Self")
        selfCyclic.superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(selfCyclic)))

        val result = ModuleParser.extractGlideModules(listOf(selfCyclic))

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).isEmpty()
    }

    @Test
    fun extractGlideModules_withNamedMutualCycleSuperTypes_returnsWithoutStackOverflow() {
        val nodeA =
            FakeKSClassDeclaration(simpleName = "NodeA", qualifiedName = "com.example.NodeA")
        val nodeB =
            FakeKSClassDeclaration(simpleName = "NodeB", qualifiedName = "com.example.NodeB")
        nodeA.superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(nodeB)))
        nodeB.superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(nodeA)))

        val cyclicBranchPlusValid =
            FakeKSClassDeclaration(
                simpleName = "Mixed",
                qualifiedName = "com.example.Mixed",
                superTypeRefs =
                    listOf(
                        FakeKSTypeReference(FakeKSType(nodeA)),
                        FakeKSTypeReference(FakeKSType(KspFixtures.libraryGlideModuleClass)),
                    ),
            )

        val result = ModuleParser.extractGlideModules(listOf(nodeA, cyclicBranchPlusValid))

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).containsExactly(cyclicBranchPlusValid)
    }

    @Test
    fun extractGlideModules_withUnnamedCycleSuperTypes_returnsWithoutStackOverflow() {
        val unnamedSelf = FakeKSClassDeclaration(simpleName = "Self", qualifiedName = null)
        unnamedSelf.superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(unnamedSelf)))

        val unnamedA = FakeKSClassDeclaration(simpleName = "UnnamedA", qualifiedName = null)
        val unnamedB = FakeKSClassDeclaration(simpleName = "UnnamedB", qualifiedName = null)
        unnamedA.superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(unnamedB)))
        unnamedB.superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(unnamedA)))

        val result = ModuleParser.extractGlideModules(listOf(unnamedSelf, unnamedA))

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).isEmpty()
    }

    @Test
    fun extractGlideModules_ignoresNonClassNodes() {
        val nonClassNode = FakeKSAnnotated()

        val result = ModuleParser.extractGlideModules(listOf(nonClassNode))

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).isEmpty()
    }

    @Test
    fun extractGlideModules_withReversedOrderAppAndLibraryModules_sortsDeterministically() {
        val app1 = KspFixtures.appGlideModuleDeclaration("com.example.Module1")
        val app2 = KspFixtures.appGlideModuleDeclaration("com.example.Module2")
        val lib1 = KspFixtures.libraryGlideModuleDeclaration("com.example.Lib1")
        val lib2 = KspFixtures.libraryGlideModuleDeclaration("com.example.Lib2")

        val result = ModuleParser.extractGlideModules(listOf(app2, lib2, app1, lib1))

        assertThat(result.appModules).containsExactly(app1, app2).inOrder()
        assertThat(result.libraryModules).containsExactly(lib1, lib2).inOrder()
    }

    @Test
    fun extractGlideModules_withNullQualifiedNameAndDuplicateModules_sortsDeterministically() {
        val unnamedZ =
            KspFixtures.appGlideModuleDeclaration(qualifiedName = null, simpleName = "Zeta")
        val unnamedA =
            KspFixtures.appGlideModuleDeclaration(qualifiedName = null, simpleName = "Alpha")
        val namedApp = KspFixtures.appGlideModuleDeclaration("com.example.AppModule")
        val dupFileB = FakeKSFile("DupB.kt")
        val dupFileA = FakeKSFile("DupA.kt")
        val dupLibB =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.DupLib",
                containingFile = dupFileB,
            )
        val dupLibA =
            KspFixtures.libraryGlideModuleDeclaration(
                "com.example.DupLib",
                containingFile = dupFileA,
            )

        val result =
            ModuleParser.extractGlideModules(listOf(namedApp, unnamedZ, unnamedA, dupLibB, dupLibA))

        // 'A' (Alpha) < 'Z' (Zeta) < 'c' (com.example.AppModule) in ASCII order.
        assertThat(result.appModules).containsExactly(unnamedA, unnamedZ, namedApp).inOrder()
        assertThat(result.libraryModules).containsExactly(dupLibA, dupLibB).inOrder()
    }

    @Test
    fun extractGlideModules_withChainedTypeAliasSuperTypes_resolvesAppAndLibraryModules() {
        val libBaseType = FakeKSType(KspFixtures.libraryGlideModuleClass)
        val libAlias1 =
            FakeKSTypeAlias(
                simpleName = "LibAlias1",
                qualifiedName = "com.example.LibAlias1",
                targetTypeRef = FakeKSTypeReference(libBaseType),
            )
        val libAlias2 =
            FakeKSTypeAlias(
                simpleName = "LibAlias2",
                qualifiedName = "com.example.LibAlias2",
                targetTypeRef = FakeKSTypeReference(FakeKSType(libAlias1)),
            )
        val libViaAlias =
            FakeKSClassDeclaration(
                simpleName = "LibViaAlias",
                qualifiedName = "com.example.LibViaAlias",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(libAlias2))),
            )

        val appAlias =
            FakeKSTypeAlias(
                simpleName = "AppAlias",
                qualifiedName = "com.example.AppAlias",
                targetTypeRef = FakeKSTypeReference(FakeKSType(KspFixtures.appGlideModuleClass)),
            )
        val appViaAlias =
            FakeKSClassDeclaration(
                simpleName = "AppViaAlias",
                qualifiedName = "com.example.AppViaAlias",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(appAlias))),
            )

        val result = ModuleParser.extractGlideModules(listOf(libViaAlias, appViaAlias))

        assertThat(result.appModules).containsExactly(appViaAlias)
        assertThat(result.libraryModules).containsExactly(libViaAlias)
    }

    @Test
    fun extractGlideModules_withCyclicTypeAlias_returnsWithoutStackOverflow() {
        val dummyRef = FakeKSTypeReference(FakeKSType(KspFixtures.libraryGlideModuleClass))
        val aliasA =
            FakeKSTypeAlias(
                simpleName = "AliasA",
                qualifiedName = "com.example.AliasA",
                targetTypeRef = dummyRef,
            )
        val aliasB =
            FakeKSTypeAlias(
                simpleName = "AliasB",
                qualifiedName = "com.example.AliasB",
                targetTypeRef = FakeKSTypeReference(FakeKSType(aliasA)),
            )
        aliasA.targetTypeRef = FakeKSTypeReference(FakeKSType(aliasB))

        val classWithCyclicAlias =
            FakeKSClassDeclaration(
                simpleName = "BrokenAliasModule",
                qualifiedName = "com.example.BrokenAliasModule",
                superTypeRefs = listOf(FakeKSTypeReference(FakeKSType(aliasA))),
            )

        val result = ModuleParser.extractGlideModules(listOf(classWithCyclicAlias))

        assertThat(result.appModules).isEmpty()
        assertThat(result.libraryModules).isEmpty()
    }
}
