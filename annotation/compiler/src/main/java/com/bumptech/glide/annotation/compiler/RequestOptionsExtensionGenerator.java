package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.GlideOption.OVERRIDE_EXTEND;

import com.bumptech.glide.annotation.GlideOption;
import com.squareup.javapoet.AnnotationSpec;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.CodeBlock;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterSpec;
import com.squareup.javapoet.TypeName;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.TypeKind;

/**
 * Generates method overrides for classes that want to mix in {@link GlideOption} annotated methods
 * in Glide extensions.
 */
final class RequestOptionsExtensionGenerator {
  private final TypeName containingClassName;
  private final ProcessorUtil processorUtil;
  private final boolean allowSafeVarargs;

  RequestOptionsExtensionGenerator(TypeName containingClassName, ProcessorUtil processorUtil) {
    this(containingClassName, processorUtil, /* allowSafeVarargs= */ false);
  }

  RequestOptionsExtensionGenerator(
      TypeName containingClassName, ProcessorUtil processorUtil, boolean allowSafeVarargs) {
    this.containingClassName = containingClassName;
    this.processorUtil = processorUtil;
    this.allowSafeVarargs = allowSafeVarargs;
  }

  /**
   * Returns the set of {@link GlideOption} annotated methods in the classes that correspond to the
   * given extension class names.
   */
  List<ExecutableElement> getRequestOptionExtensionMethods(Set<String> glideExtensionClassNames) {
    return processorUtil.findAnnotatedElementsInClasses(
        glideExtensionClassNames, GlideOption.class);
  }

  /**
   * Returns a list containing an override {@link MethodSpec} for all {@link GlideOption} annotated
   * methods in the classes that correspond to the given extension class names.
   */
  List<MethodSpec> generateInstanceMethodsForExtensions(Set<String> glideExtensionClassNames) {
    return generateInstanceMethodsForExtensions(
        getRequestOptionExtensionMethods(glideExtensionClassNames));
  }

  List<MethodSpec> generateInstanceMethodsForExtensions(
      List<ExecutableElement> requestOptionExtensionMethods) {
    if (requestOptionExtensionMethods.isEmpty()) {
      return Collections.emptyList();
    }
    List<MethodSpec> result = new ArrayList<>(requestOptionExtensionMethods.size());
    for (ExecutableElement requestOptionsExtensionMethod : requestOptionExtensionMethods) {
      result.add(generateMethodsForRequestOptionsExtension(requestOptionsExtensionMethod));
    }

    return result;
  }

  private MethodSpec generateMethodsForRequestOptionsExtension(ExecutableElement element) {
    // Assert for legacy versions
    if (element.getReturnType().getKind() == TypeKind.VOID) {
      throw new IllegalArgumentException(
          "The "
              + element.getSimpleName()
              + " method annotated with @GlideOption in the "
              + element.getEnclosingElement().getSimpleName()
              + " @GlideExtension is using a legacy"
              + " format that is no longer supported. Please change your method definition so that"
              + " your @GlideModule annotated methods return BaseRequestOptions<?> objects instead"
              + " of null.");
    }

    int overrideType = processorUtil.getOverrideType(element);

    String methodName = element.getSimpleName().toString();
    MethodSpec.Builder builder =
        MethodSpec.methodBuilder(methodName)
            .addModifiers(Modifier.PUBLIC)
            .addJavadoc(processorUtil.generateSeeMethodJavadoc(element))
            .varargs(element.isVarArgs())
            .returns(containingClassName);
    ProcessorUtil.addTypeVariables(builder, element);

    AnnotationSpec.Builder suppressWarnings =
        AnnotationSpec.builder(SuppressWarnings.class).addMember("value", "$S", "unchecked");
    if (ProcessorUtil.needsVarargsSuppression(element)) {
      if (allowSafeVarargs) {
        builder.addModifiers(Modifier.FINAL).addAnnotation(SafeVarargs.class);
      }
      suppressWarnings.addMember("value", "$S", "varargs");
    }
    builder.addAnnotation(suppressWarnings.build());

    // The 0th element is expected to be a RequestOptions object.
    List<? extends VariableElement> paramElements =
        element.getParameters().subList(1, element.getParameters().size());
    List<ParameterSpec> parameters = processorUtil.getParameters(paramElements);
    builder.addParameters(parameters);

    String extensionRequestOptionsArgument;
    if (overrideType == OVERRIDE_EXTEND) {
      builder
          .addJavadoc(
              processorUtil.generateSeeMethodJavadoc(
                  containingClassName, methodName, paramElements))
          .addAnnotation(Override.class);

      List<Object> methodArgs = new ArrayList<>();
      methodArgs.add(element.getSimpleName().toString());
      StringBuilder methodLiterals = new StringBuilder();
      if (!parameters.isEmpty()) {
        for (ParameterSpec parameter : parameters) {
          methodLiterals.append("$L, ");
          methodArgs.add(parameter.name);
        }
        methodLiterals.setLength(methodLiterals.length() - 2);
      }
      extensionRequestOptionsArgument =
          CodeBlock.builder()
              .add("super.$N(" + methodLiterals + ")", methodArgs.toArray(new Object[0]))
              .build()
              .toString();
    } else {
      extensionRequestOptionsArgument = "this";
    }

    List<Object> args = new ArrayList<>();
    StringBuilder code = new StringBuilder("return ($T) $T.$L($L, ");
    args.add(containingClassName);
    args.add(ClassName.get(element.getEnclosingElement().asType()));
    args.add(element.getSimpleName().toString());
    args.add(extensionRequestOptionsArgument);
    if (!parameters.isEmpty()) {
      for (ParameterSpec parameter : parameters) {
        code.append("$L, ");
        args.add(parameter.name);
      }
    }
    code.setLength(code.length() - 2);
    code.append(")");
    builder.addStatement(code.toString(), args.toArray(new Object[0]));

    builder.addAnnotation(processorUtil.checkResult()).addAnnotation(processorUtil.nonNull());

    return builder.build();
  }
}
