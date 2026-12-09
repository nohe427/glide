package com.bumptech.glide.integration.cronet;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import android.content.Context;
import androidx.annotation.Nullable;
import com.google.common.base.Supplier;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.chromium.net.CronetEngine;
import org.chromium.net.UrlRequest;
import org.chromium.net.UrlResponseInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/**
 * Regression tests verifying Cronet integration exported public API types and {@code api}
 * dependency declarations (#408).
 */
@RunWith(JUnit4.class)
public final class CronetApiDependenciesTest {

  private static final String MODULE_REL_PATH = "integration/cronet";

  @Test
  public void cronetPublicApiSignatures_exposeCronetAndGuavaTypes() throws Exception {
    Method getSingletonMethod =
        CronetEngineSingleton.class.getMethod("getSingleton", Context.class);
    assertThat(Modifier.isPublic(getSingletonMethod.getModifiers())).isTrue();
    assertThat(getSingletonMethod.getReturnType()).isEqualTo(CronetEngine.class);

    Method newRequestMethod =
        CronetRequestFactory.class.getMethod(
            "newRequest", String.class, int.class, Map.class, UrlRequest.Callback.class);
    assertThat(newRequestMethod.getReturnType()).isEqualTo(UrlRequest.Builder.class);

    Constructor<CronetRequestFactoryImpl> factoryCtor =
        CronetRequestFactoryImpl.class.getConstructor(Supplier.class);
    Type supplierParamType = factoryCtor.getGenericParameterTypes()[0];
    assertThat(supplierParamType).isInstanceOf(ParameterizedType.class);
    ParameterizedType supplierPt = (ParameterizedType) supplierParamType;
    assertThat(supplierPt.getRawType()).isEqualTo(Supplier.class);
    assertThat(supplierPt.getActualTypeArguments()).asList().containsExactly(CronetEngine.class);

    Method logNetworkDataMethod =
        DataLogger.class.getMethod(
            "logNetworkData", UrlResponseInfo.class, long.class, long.class, long.class);
    assertThat(logNetworkDataMethod.getReturnType()).isEqualTo(void.class);
  }

  @Test
  public void cronetPublicApiTypes_canBeConstructedAndInvokedDirectly() {
    CronetEngine engine = mock(CronetEngine.class);
    UrlRequest.Builder requestBuilder = mock(UrlRequest.Builder.class);
    UrlRequest.Callback callback = mock(UrlRequest.Callback.class);
    when(engine.newUrlRequestBuilder(anyString(), any(UrlRequest.Callback.class), any(Executor.class)))
        .thenReturn(requestBuilder);

    Supplier<CronetEngine> supplier = () -> engine;
    CronetRequestFactory factory = new CronetRequestFactoryImpl(supplier);
    UrlRequest.Builder returnedBuilder =
        factory.newRequest(
            "https://example.com/image.png",
            UrlRequest.Builder.REQUEST_PRIORITY_LOW,
            Collections.emptyMap(),
            callback);
    assertThat(returnedBuilder).isSameInstanceAs(requestBuilder);

    DataLogger logger =
        new DataLogger() {
          @Override
          public void logNetworkData(
              @Nullable UrlResponseInfo httpUrlRequest,
              long startTimeMs,
              long responseStartTimeMs,
              long endTimeMs) {
            // Verified signature compatibility with @Nullable UrlResponseInfo.
          }
        };
    logger.logNetworkData(/* httpUrlRequest= */ null, 1L, 2L, 3L);
    verify(requestBuilder).setPriority(UrlRequest.Builder.REQUEST_PRIORITY_LOW);
  }

  @Test
  public void publicApiSurface_exportsCronetGuavaAndAnnotationsViaApiConfiguration()
      throws Exception {
    File repoRoot = findRepoRoot();
    File mainJavaDir = new File(repoRoot, MODULE_REL_PATH + "/src/main/java");
    assertWithMessage("Missing main Java source directory: %s", mainJavaDir)
        .that(mainJavaDir.isDirectory())
        .isTrue();

    Set<Class<?>> externalPublicApiTypes = collectExternalPublicApiTypes(mainJavaDir);
    assertThat(externalPublicApiTypes)
        .containsAtLeast(
            CronetEngine.class,
            UrlRequest.Builder.class,
            UrlRequest.Callback.class,
            UrlResponseInfo.class,
            Supplier.class);

    Map<String, String> packagePrefixToCatalogAlias = new LinkedHashMap<>();
    packagePrefixToCatalogAlias.put("org.chromium.net.", "cronet");
    packagePrefixToCatalogAlias.put("com.google.common.", "guava");
    packagePrefixToCatalogAlias.put("androidx.annotation.", "androidx.annotation");
    packagePrefixToCatalogAlias.put("com.google.errorprone.annotations.", "errorprone.annotations");

    Set<String> requiredCatalogAliases = new LinkedHashSet<>();
    for (Class<?> externalType : externalPublicApiTypes) {
      String alias = mapPackageToCatalogAlias(externalType.getName(), packagePrefixToCatalogAlias);
      assertWithMessage(
              "Unexpected external third-party type in public API without mapped api alias: %s",
              externalType.getName())
          .that(alias)
          .isNotNull();
      requiredCatalogAliases.add(alias);
    }
    // Include CLASS-retention annotation libraries referenced in DataLogger, CronetLibraryGlideModule,
    // and ChromiumUrlLoader public API declarations.
    requiredCatalogAliases.add("androidx.annotation");
    requiredCatalogAliases.add("errorprone.annotations");

    File buildFile = new File(repoRoot, MODULE_REL_PATH + "/build.gradle.kts");
    assertWithMessage("Missing build.gradle.kts: %s", buildFile)
        .that(buildFile.isFile())
        .isTrue();
    Map<String, List<String>> dependenciesByTarget = parseDependenciesBlock(readUtf8(buildFile));

    for (String alias : requiredCatalogAliases) {
      String catalogToken = "libs." + alias;
      assertWithMessage(
              "%s must declare %s using api(...) so consumers receive it on compile classpath",
              buildFile.getPath(), catalogToken)
          .that(dependenciesByTarget.getOrDefault(catalogToken, Collections.emptyList()))
          .containsExactly("api");
    }

    File tomlFile = new File(repoRoot, "gradle/libs.versions.toml");
    assertWithMessage("Missing version catalog: %s", tomlFile).that(tomlFile.isFile()).isTrue();
    String tomlText = readUtf8(tomlFile);
    assertThat(tomlText)
        .containsMatch(
            "(?m)^cronet\\s*=\\s*\\{[^\\n]*group\\s*=\\s*\"com\\.google\\.android\\.gms\"[^\\n]*name\\s*=\\s*\"play-services-cronet\"");
    assertThat(tomlText)
        .containsMatch(
            "(?m)^guava\\s*=\\s*\\{[^\\n]*group\\s*=\\s*\"com\\.google\\.guava\"[^\\n]*name\\s*=\\s*\"guava\"");
  }

  private static File findRepoRoot() {
    File current = new File(System.getProperty("user.dir", ".")).getAbsoluteFile();
    while (current != null) {
      if (new File(current, "settings.gradle.kts").isFile()) {
        return current;
      }
      current = current.getParentFile();
    }
    throw new AssertionError("Unable to locate Glide repository root containing settings.gradle.kts");
  }

  private static String readUtf8(File file) throws IOException {
    return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
  }

  private static Set<Class<?>> collectExternalPublicApiTypes(File mainJavaDir) throws Exception {
    List<File> javaFiles = new ArrayList<>();
    collectJavaFiles(mainJavaDir, javaFiles);
    assertWithMessage("No Java source files found under %s", mainJavaDir)
        .that(javaFiles)
        .isNotEmpty();

    ClassLoader classLoader = CronetApiDependenciesTest.class.getClassLoader();
    Set<Class<?>> publicClasses = new LinkedHashSet<>();
    for (File javaFile : javaFiles) {
      String relPath = mainJavaDir.toPath().relativize(javaFile.toPath()).toString();
      String className =
          relPath.replace(File.separatorChar, '.').replace('/', '.').replaceAll("\\.java$", "");
      Class<?> cls = Class.forName(className, /* initialize= */ false, classLoader);
      if (Modifier.isPublic(cls.getModifiers())) {
        collectPublicNestedClasses(cls, publicClasses);
      }
    }
    assertThat(publicClasses)
        .containsAtLeast(
            CronetEngineSingleton.class,
            CronetRequestFactory.class,
            CronetRequestFactoryImpl.class,
            DataLogger.class);

    Set<Class<?>> externalTypes = new LinkedHashSet<>();
    Set<Type> visitedTypes = new HashSet<>();
    for (Class<?> cls : publicClasses) {
      collectReferencedClasses(cls.getGenericSuperclass(), visitedTypes, externalTypes);
      for (Type iface : cls.getGenericInterfaces()) {
        collectReferencedClasses(iface, visitedTypes, externalTypes);
      }
      for (Constructor<?> ctor : cls.getDeclaredConstructors()) {
        if (isPublicOrProtected(ctor.getModifiers())) {
          for (Type paramType : ctor.getGenericParameterTypes()) {
            collectReferencedClasses(paramType, visitedTypes, externalTypes);
          }
          for (Type exceptionType : ctor.getGenericExceptionTypes()) {
            collectReferencedClasses(exceptionType, visitedTypes, externalTypes);
          }
        }
      }
      for (Method method : cls.getDeclaredMethods()) {
        if (!method.isSynthetic() && isPublicOrProtected(method.getModifiers())) {
          collectReferencedClasses(method.getGenericReturnType(), visitedTypes, externalTypes);
          for (Type paramType : method.getGenericParameterTypes()) {
            collectReferencedClasses(paramType, visitedTypes, externalTypes);
          }
          for (Type exceptionType : method.getGenericExceptionTypes()) {
            collectReferencedClasses(exceptionType, visitedTypes, externalTypes);
          }
        }
      }
      for (Field field : cls.getDeclaredFields()) {
        if (!field.isSynthetic() && isPublicOrProtected(field.getModifiers())) {
          collectReferencedClasses(field.getGenericType(), visitedTypes, externalTypes);
        }
      }
    }
    return externalTypes;
  }

  private static void collectJavaFiles(File dir, List<File> out) {
    File[] children = dir.listFiles();
    if (children == null) {
      return;
    }
    for (File child : children) {
      if (child.isDirectory()) {
        collectJavaFiles(child, out);
      } else if (child.isFile() && child.getName().endsWith(".java")) {
        out.add(child);
      }
    }
  }

  private static void collectPublicNestedClasses(Class<?> cls, Set<Class<?>> out) {
    out.add(cls);
    for (Class<?> nested : cls.getDeclaredClasses()) {
      if (!nested.isSynthetic() && isPublicOrProtected(nested.getModifiers())) {
        collectPublicNestedClasses(nested, out);
      }
    }
  }

  private static boolean isPublicOrProtected(int modifiers) {
    return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
  }

  private static void collectReferencedClasses(
      Type type, Set<Type> visitedTypes, Set<Class<?>> externalTypes) {
    if (type == null || !visitedTypes.add(type)) {
      return;
    }
    if (type instanceof Class<?>) {
      Class<?> cls = (Class<?>) type;
      while (cls.isArray()) {
        cls = cls.getComponentType();
      }
      if (!cls.isPrimitive() && isExternalThirdPartyType(cls.getName())) {
        externalTypes.add(cls);
      }
    } else if (type instanceof ParameterizedType) {
      ParameterizedType pt = (ParameterizedType) type;
      collectReferencedClasses(pt.getRawType(), visitedTypes, externalTypes);
      collectReferencedClasses(pt.getOwnerType(), visitedTypes, externalTypes);
      for (Type arg : pt.getActualTypeArguments()) {
        collectReferencedClasses(arg, visitedTypes, externalTypes);
      }
    } else if (type instanceof WildcardType) {
      WildcardType wt = (WildcardType) type;
      for (Type upper : wt.getUpperBounds()) {
        collectReferencedClasses(upper, visitedTypes, externalTypes);
      }
      for (Type lower : wt.getLowerBounds()) {
        collectReferencedClasses(lower, visitedTypes, externalTypes);
      }
    } else if (type instanceof GenericArrayType) {
      collectReferencedClasses(
          ((GenericArrayType) type).getGenericComponentType(), visitedTypes, externalTypes);
    } else if (type instanceof TypeVariable<?>) {
      for (Type bound : ((TypeVariable<?>) type).getBounds()) {
        collectReferencedClasses(bound, visitedTypes, externalTypes);
      }
    }
  }

  private static boolean isExternalThirdPartyType(String className) {
    return !className.startsWith("java.")
        && !className.startsWith("javax.")
        && !className.startsWith("android.")
        && !className.startsWith("dalvik.")
        && !className.startsWith("com.bumptech.glide.");
  }

  private static String mapPackageToCatalogAlias(
      String className, Map<String, String> packagePrefixToCatalogAlias) {
    for (Map.Entry<String, String> entry : packagePrefixToCatalogAlias.entrySet()) {
      if (className.startsWith(entry.getKey())) {
        return entry.getValue();
      }
    }
    return null;
  }

  private static Map<String, List<String>> parseDependenciesBlock(String buildScript) {
    String code = stripComments(buildScript);
    Matcher blockStart = Pattern.compile("\\bdependencies\\s*\\{").matcher(code);
    assertWithMessage("Missing dependencies {} block in build.gradle.kts")
        .that(blockStart.find())
        .isTrue();

    int openBraceIdx = blockStart.end() - 1;
    int closeBraceIdx = findMatchingBrace(code, openBraceIdx);
    String body = code.substring(openBraceIdx + 1, closeBraceIdx);

    Map<String, List<String>> result = new HashMap<>();
    Matcher callMatcher =
        Pattern.compile("\\b(api|implementation|compileOnly|runtimeOnly)\\s*\\(").matcher(body);
    while (callMatcher.find()) {
      String config = callMatcher.group(1);
      int openParenIdx = callMatcher.end() - 1;
      int closeParenIdx = findMatchingParen(body, openParenIdx);
      String target = body.substring(openParenIdx + 1, closeParenIdx).replaceAll("\\s+", "");
      result.computeIfAbsent(target, k -> new ArrayList<>()).add(config);
    }
    return result;
  }

  private static String stripComments(String source) {
    StringBuilder out = new StringBuilder(source.length());
    int n = source.length();
    for (int i = 0; i < n; i++) {
      char c = source.charAt(i);
      if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
        i += 2;
        while (i < n && source.charAt(i) != '\n') {
          i++;
        }
        if (i < n) {
          out.append('\n');
        }
      } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
        i += 2;
        while (i + 1 < n && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/')) {
          if (source.charAt(i) == '\n') {
            out.append('\n');
          }
          i++;
        }
        i++;
      } else if (c == '"') {
        out.append(c);
        i++;
        while (i < n) {
          char sc = source.charAt(i);
          out.append(sc);
          if (sc == '\\' && i + 1 < n) {
            i++;
            out.append(source.charAt(i));
          } else if (sc == '"') {
            break;
          }
          i++;
        }
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }

  private static int findMatchingBrace(String text, int openBraceIdx) {
    return findMatchingDelimiter(text, openBraceIdx, '{', '}');
  }

  private static int findMatchingParen(String text, int openParenIdx) {
    return findMatchingDelimiter(text, openParenIdx, '(', ')');
  }

  private static int findMatchingDelimiter(
      String text, int openIdx, char openChar, char closeChar) {
    int depth = 0;
    for (int i = openIdx; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '"') {
        i++;
        while (i < text.length()) {
          char sc = text.charAt(i);
          if (sc == '\\' && i + 1 < text.length()) {
            i++;
          } else if (sc == '"') {
            break;
          }
          i++;
        }
      } else if (c == openChar) {
        depth++;
      } else if (c == closeChar) {
        depth--;
        if (depth == 0) {
          return i;
        }
      }
    }
    throw new AssertionError("Unclosed '" + openChar + "' in build.gradle.kts");
  }
}
