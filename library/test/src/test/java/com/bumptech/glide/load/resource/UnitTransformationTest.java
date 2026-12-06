package com.bumptech.glide.load.resource;

import static com.bumptech.glide.tests.Util.mockResource;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import android.content.Context;
import com.bumptech.glide.load.ContextFreeTransformations;
import com.bumptech.glide.load.TransformServices;
import com.bumptech.glide.load.Transformation;
import com.bumptech.glide.load.engine.Resource;
import com.bumptech.glide.tests.KeyTester;
import com.bumptech.glide.tests.Util;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class UnitTransformationTest {
  @Rule public final KeyTester keyTester = new KeyTester();

  private Context context;

  @Before
  public void setUp() {
    context = mock(Context.class);
  }

  @Test
  public void returnsGivenResource() {
    Resource<Object> resource = mockResource();
    UnitTransformation<Object> transformation = UnitTransformation.get();
    assertEquals(resource, transformation.transform(context, resource, 10, 10));
  }

  @Test
  public void returnsGivenResourceWithTransformServices() {
    Resource<Object> resource = mockResource();
    UnitTransformation<Object> transformation = UnitTransformation.get();
    assertEquals(
        resource, transformation.transform(TransformServices.empty(), resource, 10, 10));
    assertEquals(
        resource,
        ContextFreeTransformations.transform(
            transformation, TransformServices.empty(), resource, 10, 10));
  }

  @Test
  public void equalsHashCodeDigest() throws NoSuchAlgorithmException {
    @SuppressWarnings("unchecked")
    Transformation<Object> other = mock(Transformation.class);
    doAnswer(new Util.WriteDigest("other"))
        .when(other)
        .updateDiskCacheKey(any(MessageDigest.class));

    keyTester
        .addEquivalenceGroup(UnitTransformation.get(), UnitTransformation.get())
        .addEquivalenceGroup(other)
        .addEmptyDigestRegressionTest(UnitTransformation.get())
        .test();
  }
}
