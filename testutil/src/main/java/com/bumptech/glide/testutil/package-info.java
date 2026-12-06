/**
 * Shared Glide test utilities, split conceptually between pure-JVM safe helpers and Android-only
 * helpers.
 *
 * <h2>Pure-JVM safe helpers</h2>
 *
 * <p>These classes have zero {@code android.*} or non-annotation {@code androidx.*} dependencies
 * and do not trigger Android framework classes in static initializers. They are safe to use in
 * plain {@code @RunWith(JUnit4.class)} unit tests:
 *
 * <ul>
 *   <li>{@link com.bumptech.glide.testutil.FakeMainThreadDispatcherRule}
 *   <li>{@link com.bumptech.glide.testutil.GlideLoggerRule}
 *   <li>{@link com.bumptech.glide.testutil.TestResourceUtil}
 *   <li>{@link com.bumptech.glide.testutil.TestUtil}
 *   <li>{@link com.bumptech.glide.GlideExperimentsTestUtil} (in parent package)
 * </ul>
 *
 * <h2>Android / Robolectric-only helpers</h2>
 *
 * <p>These classes depend on Android framework classes, {@code ApplicationProvider}, or Robolectric
 * configuration and should only be used in Android instrumentation or Robolectric tests:
 *
 * <ul>
 *   <li>{@link com.bumptech.glide.testutil.BitmapSubject}
 *   <li>{@link com.bumptech.glide.testutil.ConcurrencyHelper}
 *   <li>{@link com.bumptech.glide.testutil.MockModelLoader}
 *   <li>{@link com.bumptech.glide.testutil.TearDownGlide}
 *   <li>{@link com.bumptech.glide.testutil.WaitModelLoader}
 *   <li>{@link com.bumptech.glide.testutil.WaitModelLoaderRule}
 *   <li>{@link com.bumptech.glide.RobolectricConstants} (in parent package)
 * </ul>
 */
package com.bumptech.glide.testutil;
