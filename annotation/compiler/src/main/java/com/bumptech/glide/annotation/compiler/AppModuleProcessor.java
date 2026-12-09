package com.bumptech.glide.annotation.compiler;

import com.bumptech.glide.annotation.Excludes;
import com.bumptech.glide.annotation.GlideModule;
import com.squareup.javapoet.TypeSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import javax.annotation.Nullable;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.PackageElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Elements;
import javax.tools.Diagnostic;

/**
 * Runs the final steps of Glide's annotation process and generates the combined {@code
 * AppGlideModule}, {@code com.bumptech.glide.Glide}, {@code com.bumptech.glide.RequestManager}, and
 * {@code com.bumptech.glide.request.RequestOptions} classes.
 */
final class AppModuleProcessor {
  private static final String COMPILER_PACKAGE_NAME =
      GlideAnnotationProcessor.class.getPackage().getName();
  private static final String KSP_PACKAGE_NAME = "com.bumptech.glide.annotation.ksp";
  private static final String KSP_INDEX_ANNOTATION_NAME = KSP_PACKAGE_NAME + ".Index";
  private static final String KSP_INDEX_MODULES_MEMBER_NAME = "modules";

  private final ProcessingEnvironment processingEnv;
  private final ProcessorUtil processorUtil;
  private final List<TypeElement> appGlideModules = new ArrayList<>();
  private final RequestOptionsGenerator requestOptionsGenerator;
  private final RequestManagerGenerator requestManagerGenerator;
  private final AppModuleGenerator appModuleGenerator;
  private final RequestBuilderGenerator requestBuilderGenerator;
  private final RequestManagerFactoryGenerator requestManagerFactoryGenerator;
  private final GlideGenerator glideGenerator;

  AppModuleProcessor(ProcessingEnvironment processingEnv, ProcessorUtil processorUtil) {
    this.processingEnv = processingEnv;
    this.processorUtil = processorUtil;

    appModuleGenerator = new AppModuleGenerator(processingEnv, processorUtil);
    requestOptionsGenerator = new RequestOptionsGenerator(processingEnv, processorUtil);
    requestManagerGenerator = new RequestManagerGenerator(processingEnv, processorUtil);
    requestManagerFactoryGenerator =
        new RequestManagerFactoryGenerator(processingEnv, processorUtil);
    glideGenerator = new GlideGenerator(processingEnv, processorUtil);
    requestBuilderGenerator = new RequestBuilderGenerator(processingEnv, processorUtil);
  }

  void processModules(Set<? extends TypeElement> set, RoundEnvironment env) {
    for (TypeElement element : processorUtil.getElementsFor(GlideModule.class, env)) {
      if (processorUtil.isAppGlideModule(element)) {
        appGlideModules.add(element);
      }
    }

    processorUtil.debugLog("got app modules: " + appGlideModules);

    if (appGlideModules.size() > 1) {
      throw new IllegalStateException(
          "You cannot have more than one AppGlideModule, found: " + appGlideModules);
    }
  }

  boolean maybeWriteAppModule() {
    // appGlideModules is added to in order to catch errors where multiple AppGlideModules may be
    // present for a single application or library. Because we only add to appGlideModules, we use
    // isGeneratedAppGlideModuleWritten to make sure the GeneratedAppGlideModule is written at
    // most once.
    if (appGlideModules.isEmpty()) {
      return false;
    }
    TypeElement appModule = appGlideModules.get(0);
    processorUtil.debugLog("Processing app module: " + appModule);

    Elements elementUtils = processingEnv.getElementUtils();
    // Write all generated code to the package containing the AppGlideModule. Doing so fixes
    // classpath collisions if more than one Application containing a AppGlideModule is included
    // in a project.
    PackageElement appModulePackage = elementUtils.getPackageOf(appModule);
    String generatedCodePackageName =
        appModulePackage != null ? appModulePackage.getQualifiedName().toString() : "";
    if (generatedCodePackageName.isEmpty()) {
      processingEnv
          .getMessager()
          .printMessage(
              Diagnostic.Kind.ERROR,
              "AppGlideModule "
                  + appModule.getQualifiedName()
                  + " must be declared in a named package.",
              appModule);
      // Mark handled so GlideAnnotationProcessor does not re-run maybeWriteAppModule() and emit a
      // duplicate error during the final processingOver() round.
      return true;
    }

    SortedSet<String> excludedGlideModuleClassNames = extractAndValidateExcludedModules(appModule);
    if (excludedGlideModuleClassNames == null) {
      // Mark handled so GlideAnnotationProcessor does not re-run maybeWriteAppModule() and emit a
      // duplicate error during the final processingOver() round.
      return true;
    }

    FoundIndexedClassNames indexedClassNames = getIndexedClassNames(elementUtils);

    TypeSpec generatedRequestOptions =
        requestOptionsGenerator.generate(generatedCodePackageName, indexedClassNames.extensions);
    writeRequestOptions(generatedCodePackageName, generatedRequestOptions);

    TypeSpec generatedRequestBuilder =
        requestBuilderGenerator.generate(
            generatedCodePackageName, indexedClassNames.extensions, generatedRequestOptions);
    writeRequestBuilder(generatedCodePackageName, generatedRequestBuilder);

    TypeSpec requestManager =
        requestManagerGenerator.generate(
            generatedCodePackageName,
            generatedRequestOptions,
            generatedRequestBuilder,
            indexedClassNames.extensions);
    writeRequestManager(generatedCodePackageName, requestManager);

    TypeSpec requestManagerFactory =
        requestManagerFactoryGenerator.generate(generatedCodePackageName, requestManager);
    writeRequestManagerFactory(requestManagerFactory);

    TypeSpec glide =
        glideGenerator.generate(generatedCodePackageName, getGlideName(appModule), requestManager);
    writeGlide(generatedCodePackageName, glide);

    TypeSpec generatedAppGlideModule =
        appModuleGenerator.generate(
            appModule, indexedClassNames.glideModules, excludedGlideModuleClassNames);
    writeAppModule(generatedAppGlideModule);

    processorUtil.infoLog("Wrote GeneratedAppGlideModule with: " + indexedClassNames.glideModules);

    return true;
  }

  @Nullable
  private SortedSet<String> extractAndValidateExcludedModules(TypeElement appModule) {
    AnnotationMirror excludesMirror = processorUtil.findAnnotationMirror(appModule, Excludes.class);
    if (excludesMirror == null) {
      return Collections.emptySortedSet();
    }

    var entries = excludesMirror.getElementValues().entrySet();
    AnnotationValue valueAnnotation = null;
    if (entries.size() == 1) {
      var entry = entries.iterator().next();
      if (entry.getKey().getSimpleName().contentEquals("value")) {
        valueAnnotation = entry.getValue();
      }
    }
    if (valueAnnotation == null) {
      processingEnv
          .getMessager()
          .printMessage(
              Diagnostic.Kind.ERROR,
              "@Excludes on "
                  + appModule.getQualifiedName()
                  + " must specify at least one LibraryGlideModule or deprecated"
                  + " com.bumptech.glide.module.GlideModule class.",
              appModule,
              excludesMirror);
      return null;
    }

    Object rawValue = valueAnnotation.getValue();
    List<?> rawList =
        rawValue instanceof List<?> list ? list : Collections.singletonList(valueAnnotation);
    if (rawList.isEmpty()) {
      processingEnv
          .getMessager()
          .printMessage(
              Diagnostic.Kind.ERROR,
              "@Excludes on "
                  + appModule.getQualifiedName()
                  + " must not be empty; remove @Excludes or specify at least one"
                  + " LibraryGlideModule or deprecated com.bumptech.glide.module.GlideModule"
                  + " class.",
              appModule,
              excludesMirror,
              valueAnnotation);
      return null;
    }

    SortedSet<String> excludedClassNames = new TreeSet<>();
    List<String> invalidTargets = null;
    for (Object item : rawList) {
      AnnotationValue itemAnnotation =
          item instanceof AnnotationValue ? (AnnotationValue) item : null;
      Object itemValue = itemAnnotation != null ? itemAnnotation.getValue() : item;
      String validClassName = validateAndExtractExcludedTarget(itemValue);
      if (validClassName != null) {
        excludedClassNames.add(validClassName);
      } else {
        if (invalidTargets == null) {
          invalidTargets = new ArrayList<>();
        }
        invalidTargets.add(describeInvalidExcludedTarget(itemValue));
      }
    }
    if (invalidTargets != null) {
      printInvalidExcludesTargetError(appModule, excludesMirror, valueAnnotation, invalidTargets);
      return null;
    }
    return excludedClassNames;
  }

  @Nullable
  private String validateAndExtractExcludedTarget(@Nullable Object itemValue) {
    if (!(itemValue instanceof TypeMirror targetType)) {
      throw new IllegalArgumentException("Unresolved class type in annotation: " + itemValue);
    }
    if (targetType.getKind() == TypeKind.ERROR) {
      throw new IllegalArgumentException("Unresolved class type in annotation: " + targetType);
    }
    if (targetType.getKind() != TypeKind.DECLARED) {
      return null;
    }
    if (!processorUtil.isValidExcludedModuleType(targetType)) {
      return null;
    }
    Element element = ((DeclaredType) targetType).asElement();
    if (!(element instanceof TypeElement typeElement)) {
      return null;
    }
    return typeElement.getQualifiedName().toString();
  }

  private String describeInvalidExcludedTarget(@Nullable Object itemValue) {
    if (itemValue instanceof TypeMirror targetType) {
      if (processorUtil.isAppGlideModule(targetType)) {
        return targetType + " (AppGlideModule cannot be excluded)";
      }
      return targetType.toString();
    }
    return String.valueOf(itemValue);
  }

  private void printInvalidExcludesTargetError(
      TypeElement appModule,
      AnnotationMirror excludesMirror,
      AnnotationValue valueAnnotation,
      List<String> invalidTargets) {
    processingEnv
        .getMessager()
        .printMessage(
            Diagnostic.Kind.ERROR,
            "@Excludes on "
                + appModule.getQualifiedName()
                + " contains invalid target(s): "
                + String.join(", ", invalidTargets)
                + ". Excluded classes must extend LibraryGlideModule or implement deprecated"
                + " com.bumptech.glide.module.GlideModule (and must not extend AppGlideModule).",
            appModule,
            excludesMirror,
            valueAnnotation);
  }

  private String getGlideName(TypeElement appModule) {
    return appModule.getAnnotation(GlideModule.class).glideName();
  }

  private FoundIndexedClassNames getIndexedClassNames(Elements elementUtils) {
    SortedSet<String> glideModules = new TreeSet<>();
    SortedSet<String> extensions = new TreeSet<>();

    PackageElement compilerGenPackage = elementUtils.getPackageElement(COMPILER_PACKAGE_NAME);
    if (compilerGenPackage != null) {
      collectCompilerIndexes(compilerGenPackage, glideModules, extensions);
    }

    PackageElement kspGenPackage = elementUtils.getPackageElement(KSP_PACKAGE_NAME);
    if (kspGenPackage != null) {
      collectKspIndexes(kspGenPackage, glideModules);
    }

    processorUtil.debugLog("Found GlideModules: " + glideModules);
    return new FoundIndexedClassNames(glideModules, extensions);
  }

  private static void collectCompilerIndexes(
      PackageElement compilerGenPackage, Set<String> glideModules, Set<String> extensions) {
    for (Element indexer : compilerGenPackage.getEnclosedElements()) {
      Index annotation = indexer.getAnnotation(Index.class);
      // If the annotation is null, it means we've come across another class in the same package
      // that we can safely ignore.
      if (annotation != null) {
        Collections.addAll(glideModules, annotation.modules());
        Collections.addAll(extensions, annotation.extensions());
      }
    }
  }

  private static void collectKspIndexes(PackageElement kspGenPackage, Set<String> glideModules) {
    for (Element indexer : kspGenPackage.getEnclosedElements()) {
      for (AnnotationMirror mirror : indexer.getAnnotationMirrors()) {
        if (isKspIndexAnnotation(mirror)) {
          addKspIndexModules(mirror, glideModules);
          break;
        }
      }
    }
  }

  private static boolean isKspIndexAnnotation(AnnotationMirror mirror) {
    Element annotationElement = mirror.getAnnotationType().asElement();
    return annotationElement instanceof TypeElement
        && ((TypeElement) annotationElement)
            .getQualifiedName()
            .contentEquals(KSP_INDEX_ANNOTATION_NAME);
  }

  private static void addKspIndexModules(AnnotationMirror mirror, Set<String> glideModules) {
    var entries = mirror.getElementValues().entrySet();
    for (Map.Entry<? extends ExecutableElement, ? extends AnnotationValue> entry : entries) {
      if (!entry.getKey().getSimpleName().contentEquals(KSP_INDEX_MODULES_MEMBER_NAME)) {
        continue;
      }
      Object value = entry.getValue().getValue();
      if (value instanceof List<?>) {
        for (Object item : (List<?>) value) {
          if (item instanceof AnnotationValue) {
            Object moduleValue = ((AnnotationValue) item).getValue();
            if (moduleValue instanceof String) {
              glideModules.add((String) moduleValue);
            }
          } else if (item instanceof String) {
            glideModules.add((String) item);
          }
        }
      } else if (value instanceof String) {
        glideModules.add((String) value);
      }
    }
  }

  private void writeGlide(String packageName, TypeSpec glide) {
    processorUtil.writeClass(packageName, glide);
  }

  private void writeRequestManager(String packageName, TypeSpec requestManager) {
    processorUtil.writeClass(packageName, requestManager);
  }

  // We dont' care about collisions in IDEs since this class isn't an API class.
  private void writeRequestManagerFactory(TypeSpec requestManagerFactory) {
    processorUtil.writeClass(
        AppModuleGenerator.GENERATED_ROOT_MODULE_PACKAGE_NAME, requestManagerFactory);
  }

  // The app module we generate subclasses a package private class. We don't care about classpath
  // collisions in IDEs since this class isn't an API class.
  private void writeAppModule(TypeSpec appModule) {
    processorUtil.writeClass(AppModuleGenerator.GENERATED_ROOT_MODULE_PACKAGE_NAME, appModule);
  }

  private void writeRequestOptions(String packageName, TypeSpec requestOptions) {
    processorUtil.writeClass(packageName, requestOptions);
  }

  private void writeRequestBuilder(String packageName, TypeSpec requestBuilder) {
    processorUtil.writeClass(packageName, requestBuilder);
  }

  private static final class FoundIndexedClassNames {
    private final SortedSet<String> glideModules;
    private final SortedSet<String> extensions;

    private FoundIndexedClassNames(SortedSet<String> glideModules, SortedSet<String> extensions) {
      this.glideModules = glideModules;
      this.extensions = extensions;
    }
  }
}
