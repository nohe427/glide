package com.bumptech.glide.annotation.compiler;

import static com.bumptech.glide.annotation.compiler.RequestOptionsGenerator.BASE_REQUEST_OPTIONS_QUALIFIED_NAME;

import com.squareup.javapoet.AnnotationSpec;
import com.squareup.javapoet.MethodSpec;
import com.squareup.javapoet.ParameterSpec;
import com.squareup.javapoet.TypeName;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;

/**
 * Generates overrides for BaseRequestOptions methods so that subclasses' methods return the
 * subclass type, not just BaseRequestOptions.
 */
final class RequestOptionsOverrideGenerator {

  private final TypeElement baseRequestOptionsType;
  private final ProcessorUtil processorUtil;

  RequestOptionsOverrideGenerator(
      ProcessingEnvironment processingEnv, ProcessorUtil processorUtil) {

    this.processorUtil = processorUtil;
    baseRequestOptionsType =
        processingEnv.getElementUtils().getTypeElement(BASE_REQUEST_OPTIONS_QUALIFIED_NAME);
  }

  List<MethodSpec> generateInstanceMethodOverridesForRequestOptions(TypeName typeToOverrideIn) {
    return generateInstanceMethodOverridesForRequestOptions(
        typeToOverrideIn, Collections.<String>emptySet());
  }

  List<MethodSpec> generateInstanceMethodOverridesForRequestOptions(
      final TypeName typeToOverrideIn, final Set<String> excludedMethods) {
    List<ExecutableElement> methods =
        processorUtil.findInstanceMethodsReturning(baseRequestOptionsType, baseRequestOptionsType);
    List<MethodSpec> result = new ArrayList<>(methods.size());
    for (ExecutableElement method : methods) {
      if (!excludedMethods.contains(method.getSimpleName().toString())) {
        result.add(generateRequestOptionOverride(typeToOverrideIn, method));
      }
    }
    return result;
  }

  private MethodSpec generateRequestOptionOverride(
      TypeName typeToOverrideIn, ExecutableElement methodToOverride) {
    List<ParameterSpec> parameters = processorUtil.getParameters(methodToOverride);
    MethodSpec.Builder result =
        processorUtil.overriding(methodToOverride, parameters).returns(typeToOverrideIn);
    result.addCode(
        ProcessorUtil.generateCastingSuperCall(
            typeToOverrideIn, methodToOverride.getSimpleName().toString(), parameters, ", "));

    if (methodToOverride.getSimpleName().toString().contains("transform")
        && methodToOverride.isVarArgs()) {
      result
          .addModifiers(Modifier.FINAL)
          .addAnnotation(SafeVarargs.class)
          .addAnnotation(
              AnnotationSpec.builder(SuppressWarnings.class)
                  .addMember("value", "$S", "varargs")
                  .build());
    }

    for (AnnotationMirror mirror : methodToOverride.getAnnotationMirrors()) {
      result.addAnnotation(AnnotationSpec.get(mirror));
    }

    return result.build();
  }
}
