package com.bumptech.glide.annotation.compiler;

import static com.google.common.truth.Truth.assertThat;

import com.squareup.javapoet.ArrayTypeName;
import com.squareup.javapoet.ClassName;
import com.squareup.javapoet.ParameterizedTypeName;
import com.squareup.javapoet.TypeName;
import com.squareup.javapoet.TypeVariableName;
import com.squareup.javapoet.WildcardTypeName;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Name;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link ProcessorUtil#computeParameterName(VariableElement, TypeName)}. */
@RunWith(JUnit4.class)
public final class ProcessorUtilTest {

  @Test
  public void computeParameterName_withKeywordProducingTypes_usesValidParameterNameFallback() {
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("optInt"), ClassName.get(OptionalInt.class)))
        .isEqualTo("optInt");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("optLong"), ClassName.get(OptionalLong.class)))
        .isEqualTo("optLong");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("atomicLong"), ClassName.get(AtomicLong.class)))
        .isEqualTo("atomicLong");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("optDouble"), ClassName.get(OptionalDouble.class)))
        .isEqualTo("optDouble");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("atomicBoolean"), ClassName.get(AtomicBoolean.class)))
        .isEqualTo("atomicBoolean");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("scale"), ClassName.get("com.example", "ScaleEnum")))
        .isEqualTo("scale");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("callback"), ClassName.get("com.example", "CallbackInterface")))
        .isEqualTo("callback");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("fallback"), ClassName.get("com.example", "Config", "Default")))
        .isEqualTo("fallback");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("unused"), ClassName.get(Void.class)))
        .isEqualTo("unused");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("flag"), ClassName.get("com.example", "IsTrue")))
        .isEqualTo("flag");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("otherFlag"), ClassName.get("com.example", "IsFalse")))
        .isEqualTo("otherFlag");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("marker"), ClassName.get("com.example", "NonNull")))
        .isEqualTo("marker");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("action"), TypeVariableName.get("DO")))
        .isEqualTo("action");
  }

  @Test
  public void computeParameterName_withInvalidSimpleNameFallback_appendsParamOrUsesDefault() {
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("int"), ClassName.get(OptionalInt.class)))
        .isEqualTo("intParam");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("default"), ClassName.get("com.example", "Config", "Default")))
        .isEqualTo("defaultParam");
    assertThat(ProcessorUtil.computeParameterName(mockVariable("default"), TypeName.INT))
        .isEqualTo("defaultParam");
    assertThat(
            ProcessorUtil.computeParameterName(mockVariable("int"), ClassName.get(Integer.class)))
        .isEqualTo("intParam");
    assertThat(ProcessorUtil.computeParameterName(mockVariable("_"), TypeName.INT))
        .isEqualTo("_Param");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable(""), WildcardTypeName.subtypeOf(Object.class)))
        .isEqualTo("param");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("123"), WildcardTypeName.subtypeOf(Object.class)))
        .isEqualTo("param");
  }

  @Test
  public void computeParameterName_withSmartPrimitiveAnnotation_overridesKeywordSimpleName() {
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("default", "androidx.annotation.IntRange"), TypeName.INT))
        .isEqualTo("value");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("int", "androidx.annotation.StringRes"), TypeName.INT))
        .isEqualTo("id");
  }

  @Test
  public void computeParameterName_preservesExistingValidNames() {
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("arg0"),
                ParameterizedTypeName.get(
                    ClassName.get(Class.class), WildcardTypeName.subtypeOf(Object.class))))
        .isEqualTo("clazz");
    assertThat(ProcessorUtil.computeParameterName(mockVariable("arg0"), TypeName.OBJECT))
        .isEqualTo("o");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("arg0"),
                ClassName.get("com.bumptech.glide.load.engine", "DiskCacheStrategy")))
        .isEqualTo("strategy");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("arg0"), ArrayTypeName.of(TypeName.INT)))
        .isEqualTo("ints");
    assertThat(
            ProcessorUtil.computeParameterName(
                mockVariable("arg0"), ArrayTypeName.of(ClassName.get(OptionalInt.class))))
        .isEqualTo("ints");
  }

  @Test
  public void computeParameterName_allJavaKeywordsAndLiterals_alwaysReturnValidSourceName() {
    String[] keywordClassNames = {
      "Abstract", "Assert", "Boolean", "Break", "Byte", "Case", "Catch", "Char", "Const",
      "Continue", "Default", "Do", "Double", "Else", "Enum", "Extends", "False", "Final",
      "Finally", "Float", "For", "Goto", "If", "Implements", "Import", "Instanceof", "Int",
      "Interface", "Long", "Native", "New", "Null", "Package", "Private", "Protected", "Public",
      "Return", "Short", "Static", "Strictfp", "Super", "Switch", "Synchronized", "This",
      "Throw", "Throws", "Transient", "True", "Try", "Void", "Volatile", "While"
    };
    for (String simpleClassName : keywordClassNames) {
      String computed =
          ProcessorUtil.computeParameterName(
              mockVariable("arg1"), ClassName.get("com.example", simpleClassName));
      assertThat(SourceVersion.isIdentifier(computed)).isTrue();
      assertThat(SourceVersion.isName(computed)).isTrue();
      assertThat(computed).isEqualTo("arg1");

      String fallbackComputed =
          ProcessorUtil.computeParameterName(
              mockVariable(simpleClassName.toLowerCase(Locale.ROOT)),
              ClassName.get("com.example", simpleClassName));
      assertThat(SourceVersion.isIdentifier(fallbackComputed)).isTrue();
      assertThat(SourceVersion.isName(fallbackComputed)).isTrue();
    }
  }

  private static VariableElement mockVariable(String name, String... annotationNames) {
    List<AnnotationMirror> mirrors =
        annotationNames.length == 0
            ? Collections.emptyList()
            : Collections.singletonList(mockAnnotationMirror(annotationNames[0]));
    Name elementName = mockName(name);
    return (VariableElement)
        Proxy.newProxyInstance(
            ProcessorUtilTest.class.getClassLoader(),
            new Class<?>[] {VariableElement.class},
            new InvocationHandler() {
              @Override
              public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                  case "getSimpleName":
                    return elementName;
                  case "getAnnotationMirrors":
                    return mirrors;
                  default:
                    throw new UnsupportedOperationException("Unexpected call: " + method);
                }
              }
            });
  }

  private static AnnotationMirror mockAnnotationMirror(String qualifiedName) {
    TypeMirror typeMirror =
        (TypeMirror)
            Proxy.newProxyInstance(
                ProcessorUtilTest.class.getClassLoader(),
                new Class<?>[] {DeclaredType.class},
                new InvocationHandler() {
                  @Override
                  public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("toString".equals(method.getName())) {
                      return qualifiedName;
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method);
                  }
                });
    return (AnnotationMirror)
        Proxy.newProxyInstance(
            ProcessorUtilTest.class.getClassLoader(),
            new Class<?>[] {AnnotationMirror.class},
            new InvocationHandler() {
              @Override
              public Object invoke(Object proxy, Method method, Object[] args) {
                if ("getAnnotationType".equals(method.getName())) {
                  return typeMirror;
                }
                throw new UnsupportedOperationException("Unexpected call: " + method);
              }
            });
  }

  private static Name mockName(String value) {
    return (Name)
        Proxy.newProxyInstance(
            ProcessorUtilTest.class.getClassLoader(),
            new Class<?>[] {Name.class},
            new InvocationHandler() {
              @Override
              public Object invoke(Object proxy, Method method, Object[] args) {
                switch (method.getName()) {
                  case "toString":
                    return value;
                  case "length":
                    return value.length();
                  case "charAt":
                    return value.charAt((Integer) args[0]);
                  case "subSequence":
                    return value.subSequence((Integer) args[0], (Integer) args[1]);
                  case "contentEquals":
                    return value.contentEquals((CharSequence) args[0]);
                  default:
                    throw new UnsupportedOperationException("Unexpected call: " + method);
                }
              }
            });
  }
}
