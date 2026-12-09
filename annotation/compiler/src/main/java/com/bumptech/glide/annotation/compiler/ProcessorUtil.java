package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.compiler.GlideAnnotationProcessor.DEBUG;

import com.bumptech.glide.annotation.GlideExtension;
import com.bumptech.glide.annotation.GlideOption;
import com.google.common.collect.ImmutableBiMap;
import com.google.common.collect.ImmutableSet;
import com.squareup.javapoet.AnnotationSpec;
import com.squareup.javapoet.ArrayTypeName;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.JavaFile;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterSpec;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeSpec;
import com.squareup.javapoet.TypeVariableName;
import com.squareup.javapoet.WildcardTypeName;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.annotation.Nullable;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.Name;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

/** Utilities for writing classes and logging. */
final class ProcessorUtil {
  private static final String GLIDE_MODULE_PACKAGE_NAME = "com.bumptech.glide.module";
  private static final String APP_GLIDE_MODULE_SIMPLE_NAME = "AppGlideModule";
  private static final String LIBRARY_GLIDE_MODULE_SIMPLE_NAME = "LibraryGlideModule";
  private static final String APP_GLIDE_MODULE_QUALIFIED_NAME =
      GLIDE_MODULE_PACKAGE_NAME + "." + APP_GLIDE_MODULE_SIMPLE_NAME;
  private static final String LIBRARY_GLIDE_MODULE_QUALIFIED_NAME =
      GLIDE_MODULE_PACKAGE_NAME + "." + LIBRARY_GLIDE_MODULE_SIMPLE_NAME;
  private static final String DEPRECATED_GLIDE_MODULE_QUALIFIED_NAME =
      GLIDE_MODULE_PACKAGE_NAME + ".GlideModule";
  private static final String COMPILER_PACKAGE_NAME =
      GlideAnnotationProcessor.class.getPackage().getName();
  private static final ClassName SUPPORT_NONNULL_ANNOTATION =
      ClassName.get("android.support.annotation", "NonNull");
  private static final ClassName JETBRAINS_NOTNULL_ANNOTATION =
      ClassName.get("org.jetbrains.annotations", "NotNull");
  private static final ClassName ANDROIDX_NONNULL_ANNOTATION =
      ClassName.get("androidx.annotation", "NonNull");
  private static final ClassName SUPPORT_CHECK_RESULT_ANNOTATION =
      ClassName.get("android.support.annotation", "CheckResult");
  private static final ClassName ANDROIDX_CHECK_RESULT_ANNOTATION =
      ClassName.get("androidx.annotation", "CheckResult");
  private static final ClassName SUPPORT_VISIBLE_FOR_TESTING =
      ClassName.get("android.support.annotation", "VisibleForTesting");
  private static final ClassName ANDROIDX_VISIBLE_FOR_TESTING =
      ClassName.get("androidx.annotation", "VisibleForTesting");
  private static final ImmutableSet<String> NON_NULL_QUALIFIED_NAMES =
      ImmutableSet.of(
          SUPPORT_NONNULL_ANNOTATION.reflectionName(),
          JETBRAINS_NOTNULL_ANNOTATION.reflectionName(),
          ANDROIDX_NONNULL_ANNOTATION.reflectionName());
  private static final ImmutableBiMap<ClassName, ClassName> SUPPORT_TO_ANDROIDX_ANNOTATIONS =
      ImmutableBiMap.of(
          SUPPORT_NONNULL_ANNOTATION, ANDROIDX_NONNULL_ANNOTATION,
          SUPPORT_CHECK_RESULT_ANNOTATION, ANDROIDX_CHECK_RESULT_ANNOTATION,
          SUPPORT_VISIBLE_FOR_TESTING, ANDROIDX_VISIBLE_FOR_TESTING);
  @Nullable private static final Modifier DEFAULT_MODIFIER = findDefaultModifier();

  private final ProcessingEnvironment processingEnv;
  @Nullable private final TypeElement appGlideModuleType;
  @Nullable private final TypeElement libraryGlideModuleType;
  @Nullable private final TypeElement deprecatedGlideModuleType;
  @Nullable private ClassName visibleForTestingAnnotation;
  @Nullable private ClassName nonNullAnnotation;
  @Nullable private ClassName checkResultAnnotation;
  private int round;

  ProcessorUtil(ProcessingEnvironment processingEnv) {
    this.processingEnv = processingEnv;

    Elements elementUtils = processingEnv.getElementUtils();
    appGlideModuleType = elementUtils.getTypeElement(APP_GLIDE_MODULE_QUALIFIED_NAME);
    libraryGlideModuleType = elementUtils.getTypeElement(LIBRARY_GLIDE_MODULE_QUALIFIED_NAME);
    deprecatedGlideModuleType =
        elementUtils.getTypeElement(DEPRECATED_GLIDE_MODULE_QUALIFIED_NAME);
  }

  @Nullable
  private static Modifier findDefaultModifier() {
    // Modifier.DEFAULT doesn't exist until Java 8.
    try {
      return Modifier.valueOf("DEFAULT");
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  void process() {
    round++;
  }

  boolean isAppGlideModule(TypeElement element) {
    return isAppGlideModule(element.asType());
  }

  boolean isAppGlideModule(TypeMirror type) {
    return appGlideModuleType != null
        && processingEnv.getTypeUtils().isAssignable(type, appGlideModuleType.asType());
  }

  boolean isLibraryGlideModule(TypeElement element) {
    return libraryGlideModuleType != null
        && processingEnv
            .getTypeUtils()
            .isAssignable(element.asType(), libraryGlideModuleType.asType());
  }

  boolean isValidExcludedModuleType(TypeMirror type) {
    if (isAppGlideModule(type)) {
      return false;
    }
    Types types = processingEnv.getTypeUtils();
    return libraryGlideModuleType != null
            && types.isAssignable(type, libraryGlideModuleType.asType())
        || deprecatedGlideModuleType != null
            && types.isAssignable(type, deprecatedGlideModuleType.asType());
  }

  boolean isExtension(TypeElement element) {
    return element.getAnnotation(GlideExtension.class) != null;
  }

  int getOverrideType(ExecutableElement element) {
    GlideOption glideOption = element.getAnnotation(GlideOption.class);
    return glideOption.override();
  }

  void writeIndexer(TypeSpec indexer) {
    writeClass(COMPILER_PACKAGE_NAME, indexer);
  }

  void writeClass(String packageName, TypeSpec clazz) {
    try {
      debugLog("Writing class:\n" + clazz);
      JavaFile.builder(packageName, clazz)
          .skipJavaLangImports(true)
          .build()
          .writeTo(processingEnv.getFiler());
    } catch (Throwable e) {
      throw new RuntimeException(e);
    }
  }

  List<ExecutableElement> findAnnotatedElementsInClasses(
      Set<String> classNames, Class<? extends Annotation> annotationClass) {
    if (classNames.isEmpty()) {
      return Collections.emptyList();
    }
    Elements elementUtils = processingEnv.getElementUtils();
    List<ExecutableElement> result = new ArrayList<>();
    for (String glideExtensionClassName : classNames) {
      TypeElement glideExtension = elementUtils.getTypeElement(glideExtensionClassName);
      for (Element element : glideExtension.getEnclosedElements()) {
        if (element.getAnnotation(annotationClass) != null) {
          result.add((ExecutableElement) element);
        }
      }
    }
    return result;
  }

  List<TypeElement> getElementsFor(Class<? extends Annotation> clazz, RoundEnvironment env) {
    Collection<? extends Element> annotatedElements = env.getElementsAnnotatedWith(clazz);
    return ElementFilter.typesIn(annotatedElements);
  }

  /**
   * Generates a Javadoc code block for generated methods that delegate to methods in {@link
   * GlideExtension}s.
   *
   * <p>The generated block looks something like this:
   *
   * <pre>
   * <code>
   *   {@literal @see} com.extension.package.name.ExtensionClassName#extensionMethod(arg1, argN)
   * </code>
   * </pre>
   *
   * @param method The method from the {@link GlideExtension} annotated class that the generated
   *     method this Javadoc will be attached to delegates to.
   */
  CodeBlock generateSeeMethodJavadoc(ExecutableElement method) {
    // Use the simple name of the containing type instead of just the containing type's TypeMirror
    // so that we avoid appending <CHILD> or other type arguments to the class and breaking
    // Javadoc's linking.
    // With this we get @see RequestOptions#methodName().
    // With just ClassName.get(element.getEnclosingElement().asType()), we get:
    // @see RequestOptions<CHILD>#methodName().
    return generateSeeMethodJavadoc(
        getJavadocSafeName(method.getEnclosingElement()),
        method.getSimpleName().toString(),
        method.getParameters());
  }

  /**
   * Generates a Javadoc block for generated methods that delegate to other methods.
   *
   * <p>The generated block looks something like this:
   *
   * <pre>
   * <code>
   *     {@literal @see} com.package.ClassContainingMethod.methodSimpleName(
   *         methodParam1, methodParamN)
   * </code>
   * </pre>
   *
   * @param nameOfClassContainingMethod The simple class name of the class containing the method
   *     without any generic types like {@literal <T>}.
   * @param methodSimpleName The name of the method.
   * @param methodParameters A maybe empty list of all the parameters for the method in question.
   */
  CodeBlock generateSeeMethodJavadoc(
      TypeName nameOfClassContainingMethod,
      String methodSimpleName,
      List<? extends VariableElement> methodParameters) {
    int paramCount = methodParameters.size();
    StringBuilder javadocString = new StringBuilder("@see $T#$L(");
    Object[] javadocArgs = new Object[2 + paramCount];
    javadocArgs[0] = nameOfClassContainingMethod;
    javadocArgs[1] = methodSimpleName;
    for (int i = 0; i < paramCount; i++) {
      javadocString.append(i == 0 ? "$T" : ", $T");
      javadocArgs[2 + i] = getJavadocSafeName(methodParameters.get(i));
    }
    javadocString.append(")\n");
    return CodeBlock.of(javadocString.toString(), javadocArgs);
  }

  CodeBlock generateSeeMethodJavadoc(TypeName nameOfClassContainingMethod, MethodSpec methodSpec) {
    int paramCount = methodSpec.parameters.size();
    StringBuilder javadocString = new StringBuilder("@see $T#$L(");
    Object[] javadocArgs = new Object[2 + paramCount];
    javadocArgs[0] = nameOfClassContainingMethod;
    javadocArgs[1] = methodSpec.name;
    for (int i = 0; i < paramCount; i++) {
      javadocString.append(i == 0 ? "$T" : ", $T");
      javadocArgs[2 + i] = methodSpec.parameters.get(i).type;
    }
    javadocString.append(")\n");
    return CodeBlock.of(javadocString.toString(), javadocArgs);
  }

  /**
   * Returns a safe String to use in a Javadoc that will function in a link.
   *
   * <p>This method exists because by Javadoc doesn't handle type parameters({@literal <T>} in
   * {@literal RequestOptions<T>} for example).
   */
  private TypeName getJavadocSafeName(Element element) {
    Types typeUtils = processingEnv.getTypeUtils();
    TypeMirror type = element.asType();
    if (typeUtils.asElement(type) == null) {
      // If there is no Element, it's a primitive and can't have additional types, so we're done.
      return ClassName.get(element.asType());
    }
    Name simpleName = typeUtils.asElement(type).getSimpleName();
    return ClassName.bestGuess(simpleName.toString());
  }

  void debugLog(String toLog) {
    if (DEBUG) {
      infoLog(toLog);
    }
  }

  void infoLog(String toLog) {
    processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE, "[" + round + "] " + toLog);
  }

  static CodeBlock generateCastingSuperCall(
      TypeName toReturn, String methodName, List<ParameterSpec> parameters) {
    return generateCastingSuperCall(toReturn, methodName, parameters, ",");
  }

  static CodeBlock generateCastingSuperCall(
      TypeName toReturn, String methodName, List<ParameterSpec> parameters, String separator) {
    CodeBlock.Builder builder =
        CodeBlock.builder().add("return ($T) super.$N(", toReturn, methodName);
    for (int i = 0; i < parameters.size(); i++) {
      if (i > 0) {
        builder.add(separator);
      }
      builder.add("$L", parameters.get(i).name);
    }
    return builder.add(");\n").build();
  }

  MethodSpec.Builder overriding(ExecutableElement method) {
    return overriding(method, getParameters(method));
  }

  MethodSpec.Builder overriding(ExecutableElement method, List<ParameterSpec> parameters) {
    String methodName = method.getSimpleName().toString();

    MethodSpec.Builder builder = MethodSpec.methodBuilder(methodName).addAnnotation(Override.class);

    Set<Modifier> modifiers = method.getModifiers();
    if (modifiers.contains(Modifier.ABSTRACT)
        || DEFAULT_MODIFIER != null && modifiers.contains(DEFAULT_MODIFIER)) {
      modifiers = new LinkedHashSet<>(modifiers);
      modifiers.remove(Modifier.ABSTRACT);
      if (DEFAULT_MODIFIER != null) {
        modifiers.remove(DEFAULT_MODIFIER);
      }
    }

    builder = builder.addModifiers(modifiers);

    addTypeVariables(builder, method);

    builder =
        builder
            .returns(TypeName.get(method.getReturnType()))
            .addParameters(parameters)
            .varargs(method.isVarArgs());

    for (TypeMirror thrownType : method.getThrownTypes()) {
      builder = builder.addException(TypeName.get(thrownType));
    }

    return builder;
  }

  List<ParameterSpec> getParameters(ExecutableElement method) {
    return getParameters(method.getParameters());
  }

  List<ParameterSpec> getParameters(List<? extends VariableElement> parameters) {
    if (parameters.isEmpty()) {
      return Collections.emptyList();
    }
    List<ParameterSpec> result = new ArrayList<>(parameters.size());
    for (VariableElement parameter : parameters) {
      result.add(getParameter(parameter));
    }
    return dedupedParameters(result);
  }

  private static List<ParameterSpec> dedupedParameters(List<ParameterSpec> parameters) {
    int size = parameters.size();
    if (size <= 1) {
      return parameters;
    }
    if (size == 2 && !parameters.get(0).name.equals(parameters.get(1).name)) {
      return parameters;
    }
    boolean hasDupes = false;
    Set<String> names = new HashSet<>(size * 2);
    for (ParameterSpec parameter : parameters) {
      if (!names.add(parameter.name)) {
        hasDupes = true;
        break;
      }
    }

    if (hasDupes) {
      List<ParameterSpec> copy = parameters;
      parameters = new ArrayList<>(size);
      for (int i = 0; i < size; i++) {
        ParameterSpec parameter = copy.get(i);
        parameters.add(
            ParameterSpec.builder(parameter.type, parameter.name + i)
                .addModifiers(parameter.modifiers)
                .addAnnotations(parameter.annotations)
                .build());
      }
    }

    return parameters;
  }

  private ParameterSpec getParameter(VariableElement parameter) {
    TypeName type = TypeName.get(parameter.asType());
    return ParameterSpec.builder(type, computeParameterName(parameter, type))
        .addModifiers(parameter.getModifiers())
        .addAnnotations(getAnnotations(parameter))
        .build();
  }

  static String computeParameterName(VariableElement parameter, TypeName type) {
    String rawClassName = type.withoutAnnotations().toString();

    String name;

    if (type.isPrimitive() || type.isBoxedPrimitive()) {
      name = getSmartPrimitiveParameterName(parameter);
    } else {
      int firstGeneric = rawClassName.indexOf('<');
      if (firstGeneric >= 0) {
        int lastGeneric = rawClassName.lastIndexOf('>');
        if (lastGeneric > firstGeneric) {
          String preGeneric = rawClassName.substring(0, firstGeneric);
          String postGeneric = rawClassName.substring(lastGeneric + 1);
          rawClassName = postGeneric.isEmpty() ? preGeneric : preGeneric + postGeneric;
        }
      }

      int lastDot = rawClassName.lastIndexOf('.');
      if (lastDot >= 0 && lastDot + 1 < rawClassName.length()) {
        rawClassName = rawClassName.substring(lastDot + 1);
      }

      rawClassName = applySmartParameterNameReplacements(rawClassName);

      boolean allCaps = true;
      int indexOfLastWordStart = 0;
      int len = rawClassName.length();
      for (int i = 0; i < len; i++) {
        char c = rawClassName.charAt(i);
        if (Character.isLowerCase(c)) {
          allCaps = false;
        } else if (Character.isUpperCase(c)) {
          indexOfLastWordStart = i;
        }
      }
      if (allCaps || len == 0) {
        name = rawClassName.toLowerCase(Locale.ROOT);
      } else {
        name =
            Character.toLowerCase(rawClassName.charAt(indexOfLastWordStart))
                + rawClassName.substring(indexOfLastWordStart + 1);
      }
    }

    return ensureValidParameterName(name, parameter);
  }

  private static String ensureValidParameterName(String name, VariableElement parameter) {
    if (isValidParameterName(name)) {
      return name;
    }
    String parameterName = parameter.getSimpleName().toString();
    if (isValidParameterName(parameterName)) {
      return parameterName;
    }
    String suffixedName = name + "Param";
    if (isValidParameterName(suffixedName)) {
      return suffixedName;
    }
    return "param";
  }

  private static boolean isValidParameterName(String name) {
    return SourceVersion.isIdentifier(name) && SourceVersion.isName(name);
  }

  private static String getSmartPrimitiveParameterName(VariableElement parameter) {
    for (AnnotationMirror annotation : parameter.getAnnotationMirrors()) {
      String annotationName = annotation.getAnnotationType().toString().toUpperCase(Locale.ROOT);
      if (annotationName.endsWith("RES")) {
        // Catch annotations like StringRes
        return "id";
      } else if (annotationName.endsWith("RANGE")) {
        // Catch annotations like IntRange
        return "value";
      }
    }

    return parameter.getSimpleName().toString();
  }

  private static String applySmartParameterNameReplacements(String name) {
    name = name.replace("[]", "s");
    name = name.replace(Class.class.getSimpleName(), "clazz");
    name = name.replace(Object.class.getSimpleName(), "o");
    return name;
  }

  private List<AnnotationSpec> getAnnotations(VariableElement element) {
    List<? extends AnnotationMirror> mirrors = element.getAnnotationMirrors();
    if (mirrors.isEmpty()) {
      return Collections.emptyList();
    }
    List<AnnotationSpec> result = new ArrayList<>(mirrors.size());
    for (AnnotationMirror mirror : mirrors) {
      result.add(maybeConvertSupportLibraryAnnotation(mirror));
    }
    return result;
  }

  private AnnotationSpec maybeConvertSupportLibraryAnnotation(AnnotationMirror mirror) {
    Element annotationElement = mirror.getAnnotationType().asElement();
    String annotationName = annotationElement.toString();
    boolean preferAndroidX = visibleForTesting().equals(ANDROIDX_VISIBLE_FOR_TESTING);

    ClassName remapped = null;
    if (preferAndroidX && annotationName.startsWith("android.support.annotation")) {
      remapped = ClassName.get((TypeElement) annotationElement);
    } else if (!preferAndroidX && annotationName.startsWith("androidx.annotation")) {
      remapped = ClassName.get((TypeElement) annotationElement);
    }
    if (remapped != null) {
      ClassName replacement = SUPPORT_TO_ANDROIDX_ANNOTATIONS.get(remapped);
      if (replacement != null) {
        return AnnotationSpec.builder(replacement).build();
      }
    }
    return AnnotationSpec.get(mirror);
  }

  ClassName visibleForTesting() {
    if (visibleForTestingAnnotation == null) {
      visibleForTestingAnnotation =
          findAnnotationClassName(ANDROIDX_VISIBLE_FOR_TESTING, SUPPORT_VISIBLE_FOR_TESTING);
    }
    return visibleForTestingAnnotation;
  }

  ClassName nonNull() {
    if (nonNullAnnotation == null) {
      nonNullAnnotation =
          findAnnotationClassName(ANDROIDX_NONNULL_ANNOTATION, SUPPORT_NONNULL_ANNOTATION);
    }
    return nonNullAnnotation;
  }

  ClassName checkResult() {
    if (checkResultAnnotation == null) {
      checkResultAnnotation =
          findAnnotationClassName(
              ANDROIDX_CHECK_RESULT_ANNOTATION, SUPPORT_CHECK_RESULT_ANNOTATION);
    }
    return checkResultAnnotation;
  }

  static boolean isNonNullAnnotation(String qualifiedName) {
    return NON_NULL_QUALIFIED_NAMES.contains(qualifiedName);
  }

  private ClassName findAnnotationClassName(ClassName androidxName, ClassName supportName) {
    Elements elements = processingEnv.getElementUtils();
    TypeElement visibleForTestingTypeElement =
        elements.getTypeElement(androidxName.reflectionName());
    if (visibleForTestingTypeElement != null) {
      return androidxName;
    }

    return supportName;
  }

  List<ExecutableElement> findInstanceMethodsReturning(TypeElement clazz, TypeMirror returnType) {
    return findPublicMethods(clazz, returnType, MethodType.INSTANCE);
  }

  List<ExecutableElement> findInstanceMethodsReturning(TypeElement clazz, TypeElement returnType) {
    return findPublicMethods(clazz, returnType.asType(), MethodType.INSTANCE);
  }

  List<ExecutableElement> findStaticMethodsReturning(TypeElement clazz, TypeElement returnType) {
    return findPublicMethods(clazz, returnType.asType(), MethodType.STATIC);
  }

  List<ExecutableElement> findStaticMethods(TypeElement clazz) {
    return findPublicMethods(clazz, /* returnType= */ null, MethodType.STATIC);
  }

  private List<ExecutableElement> findPublicMethods(
      TypeElement clazz, @Nullable TypeMirror returnType, MethodType methodType) {
    List<ExecutableElement> result = new ArrayList<>();
    for (Element element : clazz.getEnclosedElements()) {
      if (element.getKind() != ElementKind.METHOD || !element.getModifiers().contains(Modifier.PUBLIC)) {
        continue;
      }
      boolean isStatic = element.getModifiers().contains(Modifier.STATIC);
      if ((methodType == MethodType.STATIC) != isStatic) {
        continue;
      }
      ExecutableElement method = (ExecutableElement) element;
      if (returnType == null || isReturnValueTypeMatching(method, returnType)) {
        result.add(method);
      }
    }
    return result;
  }

  @Nullable
  AnnotationMirror findAnnotationMirror(
      Element element, Class<? extends Annotation> annotationClass) {
    String annotationClassName = annotationClass.getCanonicalName();
    if (annotationClassName == null) {
      annotationClassName = annotationClass.getName();
    }
    for (AnnotationMirror annotationMirror : element.getAnnotationMirrors()) {
      Element annotationElement = annotationMirror.getAnnotationType().asElement();
      if (annotationElement instanceof TypeElement typeElement
          && typeElement.getQualifiedName().contentEquals(annotationClassName)) {
        return annotationMirror;
      }
    }
    return null;
  }

  ImmutableSet<String> findClassValuesFromAnnotationOnClassAsNames(
      Element clazz, Class<? extends Annotation> annotationClass) {
    AnnotationMirror annotationMirror = findAnnotationMirror(clazz, annotationClass);
    if (annotationMirror == null) {
      return ImmutableSet.of();
    }

    var entries = annotationMirror.getElementValues().entrySet();
    if (entries.size() != 1) {
      throw new IllegalArgumentException("Expected single value, but found: " + entries);
    }
    AnnotationValue excludedModuleAnnotationValue = entries.iterator().next().getValue();
    if (excludedModuleAnnotationValue == null) {
      throw new IllegalArgumentException(
          "Failed to find value for: "
              + annotationClass
              + " from mirrors: "
              + clazz.getAnnotationMirrors());
    }

    Object value = excludedModuleAnnotationValue.getValue();
    if (value instanceof List<?> list) {
      if (list.isEmpty()) {
        return ImmutableSet.of();
      }
      if (list.size() == 1) {
        AnnotationValue av = (AnnotationValue) list.get(0);
        return ImmutableSet.of(qualifiedNameFromTypeMirror((TypeMirror) av.getValue()));
      }
      LinkedHashSet<String> out = new LinkedHashSet<>(list.size() * 2);
      for (Object o : list) {
        AnnotationValue av = (AnnotationValue) o;
        out.add(qualifiedNameFromTypeMirror((TypeMirror) av.getValue()));
      }
      return ImmutableSet.copyOf(out);
    } else {
      return ImmutableSet.of(qualifiedNameFromTypeMirror((TypeMirror) value));
    }
  }

  static String qualifiedNameFromTypeMirror(TypeMirror type) {
    if (type.getKind() == TypeKind.ERROR) {
      throw new IllegalArgumentException("Unresolved class type in annotation: " + type);
    }
    if (type.getKind() == TypeKind.DECLARED) {
      DeclaredType dt = (DeclaredType) type;
      TypeElement te = (TypeElement) dt.asElement();
      return te.getQualifiedName().toString();
    }
    return type.toString();
  }

  private enum MethodType {
    STATIC,
    INSTANCE
  }

  boolean isReturnValueTypeMatching(ExecutableElement method, TypeElement expectedReturnType) {
    return isReturnValueTypeMatching(method, expectedReturnType.asType());
  }

  private boolean isReturnValueTypeMatching(
      ExecutableElement method, TypeMirror expectedReturnType) {
    return processingEnv.getTypeUtils().isAssignable(method.getReturnType(), expectedReturnType);
  }

  static void addTypeVariables(MethodSpec.Builder builder, ExecutableElement method) {
    for (TypeParameterElement typeParameterElement : method.getTypeParameters()) {
      TypeVariable var = (TypeVariable) typeParameterElement.asType();
      builder.addTypeVariable(TypeVariableName.get(var));
    }
  }

  static boolean needsVarargsSuppression(ExecutableElement method) {
    if (!method.isVarArgs()) {
      return false;
    }
    if (method.getAnnotation(SafeVarargs.class) != null) {
      return true;
    }
    List<? extends VariableElement> parameters = method.getParameters();
    if (parameters.isEmpty()) {
      return false;
    }
    TypeMirror lastParamType = parameters.get(parameters.size() - 1).asType();
    if (lastParamType.getKind() != TypeKind.ARRAY) {
      return false;
    }
    return !isReifiable(((ArrayType) lastParamType).getComponentType());
  }

  private static boolean isReifiable(TypeMirror type) {
    switch (type.getKind()) {
      case TYPEVAR:
        return false;
      case ARRAY:
        return isReifiable(((ArrayType) type).getComponentType());
      case WILDCARD:
        WildcardType wildcard = (WildcardType) type;
        return wildcard.getExtendsBound() == null && wildcard.getSuperBound() == null;
      case DECLARED:
        DeclaredType declared = (DeclaredType) type;
        if (declared.getEnclosingType().getKind() != TypeKind.NONE
            && !isReifiable(declared.getEnclosingType())) {
          return false;
        }
        for (TypeMirror typeArg : declared.getTypeArguments()) {
          if (typeArg.getKind() != TypeKind.WILDCARD || !isReifiable(typeArg)) {
            return false;
          }
        }
        return true;
      default:
        return true;
    }
  }

  static List<TypeName> erasedParameterTypes(List<ParameterSpec> parameters) {
    if (parameters.isEmpty()) {
      return Collections.emptyList();
    }
    List<TypeName> result = new ArrayList<>(parameters.size());
    for (ParameterSpec parameter : parameters) {
      result.add(erase(parameter.type));
    }
    return result;
  }

  static TypeName erase(TypeName typeName) {
    return erase(typeName, null);
  }

  private static TypeName erase(TypeName typeName, @Nullable Set<String> visitedTypeVars) {
    if (typeName instanceof ParameterizedTypeName) {
      return ((ParameterizedTypeName) typeName).rawType.withoutAnnotations();
    }
    if (typeName instanceof ArrayTypeName) {
      return ArrayTypeName.of(erase(((ArrayTypeName) typeName).componentType, visitedTypeVars));
    }
    if (typeName instanceof TypeVariableName) {
      TypeVariableName typeVariable = (TypeVariableName) typeName;
      if (typeVariable.bounds.isEmpty()) {
        return TypeName.OBJECT;
      }
      if (visitedTypeVars == null) {
        visitedTypeVars = new HashSet<>(2);
      }
      if (!visitedTypeVars.add(typeVariable.name)) {
        return TypeName.OBJECT;
      }
      return erase(typeVariable.bounds.get(0), visitedTypeVars);
    }
    if (typeName instanceof WildcardTypeName) {
      WildcardTypeName wildcard = (WildcardTypeName) typeName;
      return wildcard.upperBounds.isEmpty()
          ? TypeName.OBJECT
          : erase(wildcard.upperBounds.get(0), visitedTypeVars);
    }
    return typeName.withoutAnnotations();
  }
}
