package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.compiler.ProcessorUtil.nonNulls;

import com.bumptech.glide.annotation.GlideOption;
import com.bumptech.glide.annotation.GlideType;
import com.squareup.javapoet.ClassName;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.TypeParameterElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic.Kind;

/**
 * Validates that classes annotated with {@link com.bumptech.glide.annotation.GlideExtension}
 * contains methods with the expected format.
 *
 * <p>Validation is performed so that errors can be found when a library is compiled. Without
 * validation, an error written in to a library wouldn't be found until Glide tried to generate code
 * for an Application.
 */
final class GlideExtensionValidator {
  private final ProcessingEnvironment processingEnvironment;
  private final ProcessorUtil processorUtil;
  private final Elements elements;
  private final Types types;
  private final boolean useLegacyTypeComparison;
  @Nullable private Map<String, List<ExecutableElement>> baseRequestOptionsMethodsByName;
  @Nullable private TypeElement requestBuilderType;

  GlideExtensionValidator(
      ProcessingEnvironment processingEnvironment,
      ProcessorUtil processorUtil,
      boolean useLegacyTypeComparison) {
    this.processingEnvironment = processingEnvironment;
    this.processorUtil = processorUtil;
    this.elements = processingEnvironment.getElementUtils();
    this.types = processingEnvironment.getTypeUtils();
    this.useLegacyTypeComparison = useLegacyTypeComparison;
  }

  void validateExtension(TypeElement typeElement) {
    if (!typeElement.getModifiers().contains(Modifier.PUBLIC)) {
      throw new IllegalArgumentException(
          "RequestOptionsExtensions must be public, including: " + getName(typeElement));
    }
    for (Element element : typeElement.getEnclosedElements()) {
      if (element.getKind() == ElementKind.CONSTRUCTOR) {
        validateExtensionConstructor(element);
      } else if (element.getKind() == ElementKind.METHOD) {
        ExecutableElement executableElement = (ExecutableElement) element;
        if (executableElement.getAnnotation(GlideOption.class) != null) {
          validateGlideOption(executableElement);
        } else if (executableElement.getAnnotation(GlideType.class) != null) {
          validateGlideType(executableElement);
        }
      }
    }
  }

  private static String getQualifiedMethodName(ExecutableElement executableElement) {
    return getEnclosingClassName(executableElement) + "#" + getName(executableElement);
  }

  private static String getEnclosingClassName(Element element) {
    return element.getEnclosingElement().toString();
  }

  private static String getName(Element element) {
    return element.toString();
  }

  private static void validateExtensionConstructor(Element element) {
    if (!element.getModifiers().contains(Modifier.PRIVATE)) {
      throw new IllegalArgumentException(
          "RequestOptionsExtensions must be public, with private constructors and only static"
              + " methods. Found a non-private constructor in: "
              + getEnclosingClassName(element));
    }
    ExecutableElement executableElement = (ExecutableElement) element;
    if (!executableElement.getParameters().isEmpty()) {
      throw new IllegalArgumentException(
          "RequestOptionsExtensions must be public, with private constructors and only static"
              + " methods. Found parameters in the constructor of: "
              + getEnclosingClassName(element));
    }
  }

  private void validateGlideOption(ExecutableElement executableElement) {
    validateModifiers(executableElement, "GlideOption");
    validateGlideOptionAnnotations(executableElement);
    validateGlideOptionParameters(executableElement);
    TypeMirror returnType = executableElement.getReturnType();
    if (!isBaseRequestOptions(returnType)) {
      throw new IllegalArgumentException(
          "@GlideOption methods should return a"
              + " BaseRequestOptions<?> object, but "
              + getQualifiedMethodName(executableElement)
              + " returns "
              + returnType
              + ". If you're using old style @GlideOption methods, your"
              + " method may have a void return type, but doing so is deprecated and support will"
              + " be removed in a future version");
    }
    validateGlideOptionOverride(executableElement);
  }

  private static void validateModifiers(
      ExecutableElement executableElement, String annotationName) {
    Set<Modifier> modifiers = executableElement.getModifiers();
    boolean isPublic = modifiers.contains(Modifier.PUBLIC);
    boolean isStatic = modifiers.contains(Modifier.STATIC);
    if (!isPublic && !isStatic) {
      throw new IllegalArgumentException(
          "@"
              + annotationName
              + " methods must be public and static, including: "
              + getQualifiedMethodName(executableElement));
    } else if (!isPublic) {
      throw new IllegalArgumentException(
          "@"
              + annotationName
              + " methods must be public, including: "
              + getQualifiedMethodName(executableElement));
    } else if (!isStatic) {
      throw new IllegalArgumentException(
          "@"
              + annotationName
              + " methods must be static, including: "
              + getQualifiedMethodName(executableElement));
    }
  }

  private void validateGlideOptionAnnotations(ExecutableElement executableElement) {
    validateAnnotatedNonNull(executableElement);
  }

  private void validateGlideOptionParameters(ExecutableElement executableElement) {
    if (executableElement.getParameters().isEmpty()) {
      throw new IllegalArgumentException(
          "@GlideOption methods must take a "
              + "BaseRequestOptions<?> object as their first parameter, but "
              + getQualifiedMethodName(executableElement)
              + " has none");
    }
    VariableElement first = executableElement.getParameters().get(0);
    TypeMirror expected = first.asType();
    if (!isBaseRequestOptions(expected)) {
      throw new IllegalArgumentException(
          "@GlideOption methods must take a"
              + " BaseRequestOptions<?> object as their first parameter, but the first parameter"
              + " in "
              + getQualifiedMethodName(executableElement)
              + " is "
              + expected);
    }
  }

  private boolean isBaseRequestOptions(TypeMirror typeMirror) {
    if (useLegacyTypeComparison) {
      return typeMirror.toString().equals("com.bumptech.glide.request.BaseRequestOptions<?>");
    }
    return typeMirror instanceof DeclaredType declaredType
        && declaredType.asElement() instanceof TypeElement typeElement
        && typeElement
            .getQualifiedName()
            .contentEquals(RequestOptionsGenerator.BASE_REQUEST_OPTIONS_QUALIFIED_NAME);
  }

  private void validateGlideOptionOverride(ExecutableElement element) {
    int overrideType = processorUtil.getOverrideType(element);
    if (overrideType == GlideOption.OVERRIDE_NONE) {
      if (matchesMethodInBaseRequestOptions(element, /* allowErasedCollision= */ true)) {
        throw new IllegalArgumentException(
            "Accidentally attempting to override a method in"
                + " BaseRequestOptions. Add an 'override' value in the @GlideOption annotation"
                + " if this is intentional. Offending method: "
                + getQualifiedMethodName(element));
      }
    } else if (!matchesMethodInBaseRequestOptions(element, /* allowErasedCollision= */ false)) {
      throw new IllegalArgumentException(
          "Requested to override an existing method in"
              + " BaseRequestOptions, but no such method was found. Offending method: "
              + getQualifiedMethodName(element));
    }
  }

  private Map<String, List<ExecutableElement>> getBaseRequestOptionsMethods() {
    if (baseRequestOptionsMethodsByName == null) {
      TypeElement requestOptionsType =
          elements.getTypeElement(RequestOptionsGenerator.BASE_REQUEST_OPTIONS_QUALIFIED_NAME);
      if (requestOptionsType == null) {
        baseRequestOptionsMethodsByName = Collections.emptyMap();
      } else {
        Map<String, List<ExecutableElement>> byName = new HashMap<>();
        for (Element element : requestOptionsType.getEnclosedElements()) {
          if (element.getKind() != ElementKind.METHOD) {
            continue;
          }
          Set<Modifier> modifiers = element.getModifiers();
          if (modifiers.contains(Modifier.PRIVATE) || modifiers.contains(Modifier.STATIC)) {
            continue;
          }
          ExecutableElement method = (ExecutableElement) element;
          byName
              .computeIfAbsent(method.getSimpleName().toString(), ignored -> new ArrayList<>(2))
              .add(method);
        }
        baseRequestOptionsMethodsByName = byName;
      }
    }
    return baseRequestOptionsMethodsByName;
  }

  private boolean matchesMethodInBaseRequestOptions(
      ExecutableElement toFind, boolean allowErasedCollision) {
    // toFind is a method in a GlideExtension whose first argument is a BaseRequestOptions<?> type.
    // Since we're comparing against methods in BaseRequestOptions itself, we need to drop that
    // first type.
    List<ExecutableElement> candidates =
        getBaseRequestOptionsMethods().get(toFind.getSimpleName().toString());
    if (candidates == null) {
      return false;
    }
    List<? extends VariableElement> toFindParams = toFind.getParameters();
    int expectedParamCount = toFindParams.size() - 1;
    for (ExecutableElement inBase : candidates) {
      List<? extends VariableElement> baseParams = inBase.getParameters();
      if (baseParams.size() != expectedParamCount) {
        continue;
      }
      if (useLegacyTypeComparison) {
        if (matchesLegacyParameterStrings(baseParams, toFindParams)) {
          return true;
        }
      } else if (allowErasedCollision
          ? areParametersErasedEqual(baseParams, toFindParams)
          : areParametersUnifiedEqual(inBase, toFind)) {
        return true;
      }
    }
    return false;
  }

  private static boolean matchesLegacyParameterStrings(
      List<? extends VariableElement> baseParams, List<? extends VariableElement> toFindParams) {
    for (int i = 0; i < baseParams.size(); i++) {
      if (!baseParams.get(i).asType().toString().equals(toFindParams.get(i + 1).asType().toString())) {
        return false;
      }
    }
    return true;
  }

  private boolean areParametersErasedEqual(
      List<? extends VariableElement> baseParams, List<? extends VariableElement> toFindParams) {
    for (int i = 0; i < baseParams.size(); i++) {
      if (!types.isSameType(
          types.erasure(baseParams.get(i).asType()),
          types.erasure(toFindParams.get(i + 1).asType()))) {
        return false;
      }
    }
    return true;
  }

  private boolean areParametersUnifiedEqual(
      ExecutableElement inBase, ExecutableElement toFind) {
    List<? extends TypeParameterElement> baseTypeParams = inBase.getTypeParameters();
    List<? extends TypeParameterElement> findTypeParams = toFind.getTypeParameters();
    if (baseTypeParams.size() != findTypeParams.size()) {
      return false;
    }
    Map<TypeParameterElement, TypeParameterElement> mapping;
    if (baseTypeParams.isEmpty()) {
      mapping = Collections.emptyMap();
    } else {
      mapping = new HashMap<>(baseTypeParams.size() * 2);
      for (int i = 0; i < baseTypeParams.size(); i++) {
        mapping.put(baseTypeParams.get(i), findTypeParams.get(i));
      }
      for (int i = 0; i < baseTypeParams.size(); i++) {
        List<? extends TypeMirror> baseBounds = baseTypeParams.get(i).getBounds();
        List<? extends TypeMirror> findBounds = findTypeParams.get(i).getBounds();
        if (baseBounds.size() != findBounds.size()) {
          return false;
        }
        for (int j = 0; j < baseBounds.size(); j++) {
          if (!isSameTypeWithMapping(baseBounds.get(j), findBounds.get(j), mapping)) {
            return false;
          }
        }
      }
    }
    List<? extends VariableElement> baseParams = inBase.getParameters();
    List<? extends VariableElement> findParams = toFind.getParameters();
    for (int i = 0; i < baseParams.size(); i++) {
      if (!isSameTypeWithMapping(
          baseParams.get(i).asType(), findParams.get(i + 1).asType(), mapping)) {
        return false;
      }
    }
    return true;
  }

  private boolean isSameTypeWithMapping(
      TypeMirror baseType,
      TypeMirror findType,
      Map<TypeParameterElement, TypeParameterElement> mapping) {
    if (mapping.isEmpty()) {
      return types.isSameType(baseType, findType);
    }
    if (baseType.getKind() == TypeKind.TYPEVAR) {
      Element baseElement = ((TypeVariable) baseType).asElement();
      if (baseElement instanceof TypeParameterElement baseTp && mapping.containsKey(baseTp)) {
        return findType.getKind() == TypeKind.TYPEVAR
            && mapping.get(baseTp).equals(((TypeVariable) findType).asElement());
      }
      return types.isSameType(baseType, findType);
    }
    if (baseType.getKind() != findType.getKind()) {
      return false;
    }
    switch (baseType.getKind()) {
      case DECLARED:
        DeclaredType baseDeclared = (DeclaredType) baseType;
        DeclaredType findDeclared = (DeclaredType) findType;
        if (!baseDeclared.asElement().equals(findDeclared.asElement())) {
          return false;
        }
        boolean hasBaseEnclosing = baseDeclared.getEnclosingType().getKind() != TypeKind.NONE;
        boolean hasFindEnclosing = findDeclared.getEnclosingType().getKind() != TypeKind.NONE;
        if (hasBaseEnclosing != hasFindEnclosing) {
          return false;
        }
        if (hasBaseEnclosing
            && !isSameTypeWithMapping(
                baseDeclared.getEnclosingType(), findDeclared.getEnclosingType(), mapping)) {
          return false;
        }
        List<? extends TypeMirror> baseArgs = baseDeclared.getTypeArguments();
        List<? extends TypeMirror> findArgs = findDeclared.getTypeArguments();
        if (baseArgs.size() != findArgs.size()) {
          return false;
        }
        for (int i = 0; i < baseArgs.size(); i++) {
          if (!isSameTypeWithMapping(baseArgs.get(i), findArgs.get(i), mapping)) {
            return false;
          }
        }
        return true;
      case ARRAY:
        return isSameTypeWithMapping(
            ((ArrayType) baseType).getComponentType(),
            ((ArrayType) findType).getComponentType(),
            mapping);
      case WILDCARD:
        WildcardType baseWild = (WildcardType) baseType;
        WildcardType findWild = (WildcardType) findType;
        return isNullableSameTypeWithMapping(
                baseWild.getExtendsBound(), findWild.getExtendsBound(), mapping)
            && isNullableSameTypeWithMapping(
                baseWild.getSuperBound(), findWild.getSuperBound(), mapping);
      default:
        return types.isSameType(baseType, findType);
    }
  }

  private boolean isNullableSameTypeWithMapping(
      @Nullable TypeMirror a,
      @Nullable TypeMirror b,
      Map<TypeParameterElement, TypeParameterElement> mapping) {
    if (a == null || b == null) {
      return a == null && b == null;
    }
    return isSameTypeWithMapping(a, b, mapping);
  }

  private void validateGlideType(ExecutableElement executableElement) {
    validateModifiers(executableElement, "GlideType");
    TypeMirror returnType = executableElement.getReturnType();
    validateGlideTypeAnnotations(executableElement);
    String expectedClassName = getGlideTypeValue(executableElement);
    TypeMirror expectedRequestBuilderType =
        useLegacyTypeComparison ? null : getExpectedRequestBuilderType(expectedClassName);
    if (!isRequestBuilder(returnType)
        || !typeMatchesExpected(returnType, expectedClassName, expectedRequestBuilderType)) {
      throw new IllegalArgumentException(
          "@GlideType methods should return a RequestBuilder<"
              + expectedClassName
              + "> object, but "
              + getQualifiedMethodName(executableElement)
              + " returns: "
              + returnType
              + ". If you're using old style @GlideType methods, your"
              + " method may have a void return type, but doing so is deprecated and support will"
              + " be removed in a future version");
    }
    validateGlideTypeParameters(executableElement, expectedClassName, expectedRequestBuilderType);
  }

  private String getGlideTypeValue(ExecutableElement executableElement) {
    return processorUtil
        .findClassValuesFromAnnotationOnClassAsNames(executableElement, GlideType.class)
        .iterator()
        .next();
  }

  @Nullable
  private TypeElement getRequestBuilderType() {
    if (requestBuilderType == null) {
      requestBuilderType =
          elements.getTypeElement(RequestBuilderGenerator.REQUEST_BUILDER_QUALIFIED_NAME);
    }
    return requestBuilderType;
  }

  @Nullable
  private TypeMirror getExpectedRequestBuilderType(String glideTypeValue) {
    TypeElement glideTypeElement = elements.getTypeElement(glideTypeValue);
    if (glideTypeElement == null) {
      return null;
    }
    TypeElement requestBuilderElement = getRequestBuilderType();
    if (requestBuilderElement == null) {
      return null;
    }
    return types.getDeclaredType(requestBuilderElement, types.erasure(glideTypeElement.asType()));
  }

  private boolean typeMatchesExpected(
      TypeMirror typeMirror,
      String expectedClassName,
      @Nullable TypeMirror expectedRequestBuilderType) {
    if (!(typeMirror instanceof DeclaredType declaredType)) {
      return false;
    }
    if (useLegacyTypeComparison) {
      List<? extends TypeMirror> typeArguments = declaredType.getTypeArguments();
      if (typeArguments.size() != 1) {
        return false;
      }
      TypeMirror argument = typeArguments.get(0);
      return argument.toString().equals(expectedClassName);
    }
    if (expectedRequestBuilderType == null) {
      return false;
    }
    return types.isSameType(typeMirror, expectedRequestBuilderType);
  }

  private boolean isRequestBuilder(TypeMirror typeMirror) {
    if (useLegacyTypeComparison) {
      TypeMirror toCompare = types.erasure(typeMirror);
      return toCompare.toString().equals(RequestBuilderGenerator.REQUEST_BUILDER_QUALIFIED_NAME);
    }
    TypeMirror toCompare = types.erasure(typeMirror);
    return Objects.equals(types.asElement(toCompare), getRequestBuilderType());
  }

  private void validateGlideTypeParameters(
      ExecutableElement executableElement,
      String expectedClassName,
      @Nullable TypeMirror expectedRequestBuilderType) {
    if (executableElement.getParameters().size() != 1) {
      throw new IllegalArgumentException(
          "@GlideType methods must take a"
              + " RequestBuilder object as their first and only parameter, but given multiple for: "
              + getQualifiedMethodName(executableElement));
    }

    VariableElement first = executableElement.getParameters().get(0);
    TypeMirror argumentType = first.asType();
    boolean isValidRequestBuilder =
        useLegacyTypeComparison
            ? argumentType
                .toString()
                .startsWith(RequestBuilderGenerator.REQUEST_BUILDER_QUALIFIED_NAME)
            : isRequestBuilder(argumentType);
    if (!isValidRequestBuilder) {
      throw new IllegalArgumentException(
          "@GlideType methods must take a"
              + " RequestBuilder object as their first and only parameter, but given: "
              + argumentType
              + " for: "
              + getQualifiedMethodName(executableElement));
    }
    if (!typeMatchesExpected(argumentType, expectedClassName, expectedRequestBuilderType)) {
      throw new IllegalArgumentException(
          "@GlideType methods must take a"
              + " RequestBuilder object as their first and only parameter, expected RequestBuilder<"
              + expectedClassName
              + ">, but given: "
              + argumentType
              + " for: "
              + getQualifiedMethodName(executableElement));
    }
  }

  private void validateGlideTypeAnnotations(ExecutableElement executableElement) {
    validateAnnotatedNonNull(executableElement);
  }

  private void validateAnnotatedNonNull(ExecutableElement executableElement) {
    for (AnnotationMirror annotationMirror : executableElement.getAnnotationMirrors()) {
      String annotationName = annotationMirror.getAnnotationType().asElement().toString();
      for (ClassName nonNull : nonNulls()) {
        if (annotationName.equals(nonNull.reflectionName())) {
          return;
        }
      }
    }
    processingEnvironment
        .getMessager()
        .printMessage(
            Kind.WARNING,
            getQualifiedMethodName(executableElement)
                + " is missing the "
                + processorUtil.nonNull().reflectionName()
                + " annotation,"
                + " please add it to ensure that your extension methods are always returning"
                + " non-null values");
  }
}
