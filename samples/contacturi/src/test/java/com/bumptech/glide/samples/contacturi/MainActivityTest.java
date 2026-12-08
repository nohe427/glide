package com.bumptech.glide.samples.contacturi;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.ContactsContract;
import android.provider.ContactsContract.Contacts;
import android.provider.Settings;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ApplicationProvider;
import com.bumptech.glide.Glide;
import com.bumptech.glide.GlideBuilder;
import com.bumptech.glide.Priority;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.Options;
import com.bumptech.glide.load.data.DataFetcher;
import com.bumptech.glide.load.model.ModelLoader;
import com.bumptech.glide.load.model.ModelLoaderFactory;
import com.bumptech.glide.load.model.MultiModelLoaderFactory;
import com.bumptech.glide.signature.ObjectKey;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowToast;

/** Robolectric regression tests for {@link MainActivity} permission, picker, and query handling. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class MainActivityTest {
  private static final long WAIT_TIMEOUT_SECONDS = 5L;

  private Application app;
  private TestContactsProvider provider;
  private RecordingUriLoaderFactory recordingUriLoader;

  @Before
  public void setUp() {
    app = ApplicationProvider.getApplicationContext();
    ShadowToast.reset();
    Glide.tearDown();
    Glide.init(app, new GlideBuilder());
    recordingUriLoader = new RecordingUriLoaderFactory(createTinyPngBytes());
    Glide.get(app)
        .getRegistry()
        .replace(Uri.class, InputStream.class, recordingUriLoader)
        .replace(
            Uri.class,
            ParcelFileDescriptor.class,
            new NonHandlingUriLoaderFactory<ParcelFileDescriptor>())
        .replace(
            Uri.class,
            AssetFileDescriptor.class,
            new NonHandlingUriLoaderFactory<AssetFileDescriptor>());
    provider =
        Robolectric.setupContentProvider(TestContactsProvider.class, ContactsContract.AUTHORITY);
  }

  @After
  public void tearDown() {
    ShadowLooper.idleMainLooper();
    Glide.tearDown();
    ShadowToast.reset();
  }

  @Test
  public void onCreate_whenReadContactsNotGranted_requestsPermissionOnce() {
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    ShadowActivity.PermissionsRequest request = shadowOf(activity).getLastRequestedPermission();
    assertThat(request).isNotNull();
    assertThat(request.requestCode).isEqualTo(MainActivity.REQUEST_READ_CONTACTS);
    assertThat(Arrays.asList(request.requestedPermissions))
        .containsExactly(Manifest.permission.READ_CONTACTS);
  }

  @Test
  public void onCreate_whenReadContactsAlreadyGranted_doesNotRequestPermission() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);

    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    assertThat(shadowOf(activity).getLastRequestedPermission()).isNull();
  }

  @Test
  public void onRequestPermissionsResult_whenDeniedWithRationale_showsRationaleDialog() {
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    ShadowActivity.PermissionsRequest initialRequest =
        shadowOf(activity).getLastRequestedPermission();
    shadowOf(app.getPackageManager())
        .setShouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS, true);

    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_DENIED});

    assertThat(shadowOf(activity).getLastRequestedPermission()).isSameInstanceAs(initialRequest);
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    assertThat(dialog).isNotNull();
    assertThat(dialog.isShowing()).isTrue();
    assertThat(shadowOf(dialog).getMessage().toString())
        .isEqualTo(activity.getString(R.string.permission_contacts_rationale_message));

    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();

    ShadowActivity.PermissionsRequest reRequest = shadowOf(activity).getLastRequestedPermission();
    assertThat(reRequest).isNotNull();
    assertThat(reRequest).isNotSameInstanceAs(initialRequest);
    assertThat(Arrays.asList(reRequest.requestedPermissions))
        .containsExactly(Manifest.permission.READ_CONTACTS);
  }

  @Test
  public void onRequestPermissionsResult_whenPermanentlyDenied_showsSettingsDialog() {
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    shadowOf(app.getPackageManager())
        .setShouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS, false);

    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_DENIED});

    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    assertThat(dialog).isNotNull();
    assertThat(dialog.isShowing()).isTrue();
    assertThat(shadowOf(dialog).getMessage().toString())
        .isEqualTo(activity.getString(R.string.permission_contacts_settings_message));

    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();

    Intent launched = shadowOf(activity).getNextStartedActivity();
    assertThat(launched).isNotNull();
    assertThat(launched.getAction()).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
    assertThat(launched.getData()).isEqualTo(Uri.fromParts("package", app.getPackageName(), null));
  }

  @Test
  public void onRequestPermissionsResult_whenGrantResultsEmptyOrTruncated_handlesDenialSafely() {
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS, new String[0], new int[0]);

    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    assertThat(dialog).isNotNull();
    assertThat(dialog.isShowing()).isTrue();
  }

  @Test
  public void onRequestPermissionsResult_withUnrelatedRequestCode_ignoresResult() {
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS + 99,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_DENIED});

    assertThat(ShadowAlertDialog.getLatestAlertDialog()).isNull();
  }

  @Test
  public void pickContactClick_whenReadContactsDenied_doesNotLaunchPickerUntilGranted() {
    registerContactPickerActivity();
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    // Drain the initial ACTION_REQUEST_PERMISSIONS startActivityForResult from onCreate.
    shadowOf(activity).getNextStartedActivityForResult();
    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_DENIED});
    AlertDialog initialDialog = ShadowAlertDialog.getLatestAlertDialog();
    if (initialDialog != null && initialDialog.isShowing()) {
      initialDialog.dismiss();
    }

    Button pickButton = activity.findViewById(R.id.button_pick_contact);
    pickButton.performClick();

    assertThat(shadowOf(activity).getNextStartedActivityForResult()).isNull();

    // Grant permission and simulate callback: pending pick action launches picker.
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_GRANTED});

    ShadowActivity.IntentForResult started = shadowOf(activity).getNextStartedActivityForResult();
    assertThat(started).isNotNull();
    assertThat(started.requestCode).isEqualTo(MainActivity.REQUEST_CONTACT);
    assertThat(started.intent.getAction()).isEqualTo(Intent.ACTION_PICK);
    assertThat(started.intent.getData()).isEqualTo(Contacts.CONTENT_URI);
  }

  @Test
  public void findClick_whenReadContactsDenied_doesNotTriggerGlideLoadUntilGranted()
      throws InterruptedException {
    MainActivity activity =
        Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
    EditText numberEntry = activity.findViewById(R.id.number_entry);
    numberEntry.setText("555-0100");
    Button findButton = activity.findViewById(R.id.button_find);

    findButton.performClick();
    ShadowLooper.idleMainLooper();

    assertThat(recordingUriLoader.requestedUris).isEmpty();

    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    recordingUriLoader.setExpectedLoads(1);
    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_GRANTED});
    ShadowLooper.idleMainLooper();

    assertThat(recordingUriLoader.awaitLoads(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    ImageView lookupView = activity.findViewById(R.id.image_lookup);
    awaitDrawableLoaded(lookupView);
    Uri expectedPhoneUri =
        Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode("555-0100"));
    assertThat(recordingUriLoader.requestedUris).containsExactly(expectedPhoneUri);
  }

  @Test
  public void findClick_whenGranted_loadsPhoneLookupUri() throws InterruptedException {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity =
        Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
    EditText numberEntry = activity.findViewById(R.id.number_entry);
    numberEntry.setText("555-0100");
    recordingUriLoader.setExpectedLoads(1);

    activity.findViewById(R.id.button_find).performClick();
    ShadowLooper.idleMainLooper();

    assertThat(recordingUriLoader.awaitLoads(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    awaitDrawableLoaded((ImageView) activity.findViewById(R.id.image_lookup));
  }

  @Test
  public void onActivityResult_whenReadContactsDenied_doesNotQueryOrThrowSecurityException() {
    provider.throwSecurityException = true;
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/lookup/abc123/42");

    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));
    ShadowLooper.idleMainLooper();

    assertThat(provider.queryCount.get()).isEqualTo(0);
    assertThat(recordingUriLoader.requestedUris).isEmpty();
  }

  @Test
  public void onActivityResult_whenSecurityExceptionOccursDuringBackgroundQuery_handlesGracefully()
      throws Exception {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    provider.throwSecurityException = true;
    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/lookup/abc123/42");

    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));

    Future<?> future = activity.getLastLookupFutureForTest();
    assertThat(future).isNotNull();
    future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    ShadowLooper.idleMainLooper();

    assertThat(recordingUriLoader.requestedUris).isEmpty();
    assertThat(shadowOf(activity).getLastRequestedPermission()).isNotNull();
  }

  @Test
  public void pickContactClick_whenGrantedAndPickerResolves_launchesActionPick() {
    registerContactPickerActivity();
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    activity.findViewById(R.id.button_pick_contact).performClick();

    ShadowActivity.IntentForResult started = shadowOf(activity).getNextStartedActivityForResult();
    assertThat(started).isNotNull();
    assertThat(started.requestCode).isEqualTo(MainActivity.REQUEST_CONTACT);
    assertThat(started.intent.getAction()).isEqualTo(Intent.ACTION_PICK);
    assertThat(started.intent.getData()).isEqualTo(Contacts.CONTENT_URI);
  }

  @Test
  public void pickContactClick_whenStartActivityThrowsActivityNotFound_showsToastWithoutCrashing() {
    registerContactPickerActivity();
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    ThrowingPickerMainActivity activity =
        Robolectric.buildActivity(ThrowingPickerMainActivity.class).create().get();

    activity.findViewById(R.id.button_pick_contact).performClick();

    assertThat(ShadowToast.getTextOfLatestToast())
        .isEqualTo(activity.getString(R.string.error_no_contact_picker));
  }

  @Test
  public void pickContactClick_whenNoPickerActivityResolves_showsToastWithoutCrashing() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    activity.findViewById(R.id.button_pick_contact).performClick();

    assertThat(shadowOf(activity).getNextStartedActivityForResult()).isNull();
    assertThat(ShadowToast.getTextOfLatestToast())
        .isEqualTo(activity.getString(R.string.error_no_contact_picker));
  }

  @Test
  public void onActivityResult_whenIntentOrDataUriNull_returnsSafelyWithoutQuery() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();

    activity.onActivityResult(MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, null);
    activity.onActivityResult(MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent());
    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT,
        Activity.RESULT_CANCELED,
        new Intent().setData(Uri.parse("content://com.android.contacts/contacts/42")));
    ShadowLooper.idleMainLooper();

    assertThat(provider.queryCount.get()).isEqualTo(0);
    assertThat(recordingUriLoader.requestedUris).isEmpty();
  }

  @Test
  public void onActivityResult_whenCursorLacksIdColumn_closesCursorAndShowsError()
      throws Exception {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    provider.omitIdColumn = true;
    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/42");

    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));
    Future<?> future = activity.getLastLookupFutureForTest();
    assertThat(future).isNotNull();
    future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    ShadowLooper.idleMainLooper();

    assertThat(provider.lastCursorClosed.get()).isTrue();
    assertThat(recordingUriLoader.requestedUris).isEmpty();
    assertThat(ShadowToast.getTextOfLatestToast())
        .isEqualTo(activity.getString(R.string.error_contact_load_failed));
  }

  @Test
  public void onActivityResult_whenCursorEmpty_closesCursorAndShowsError() throws Exception {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    provider.returnEmptyCursor = true;
    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/42");

    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));
    Future<?> future = activity.getLastLookupFutureForTest();
    assertThat(future).isNotNull();
    future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    ShadowLooper.idleMainLooper();

    assertThat(provider.lastCursorClosed.get()).isTrue();
    assertThat(recordingUriLoader.requestedUris).isEmpty();
    assertThat(ShadowToast.getTextOfLatestToast())
        .isEqualTo(activity.getString(R.string.error_contact_load_failed));
  }

  @Test
  public void onActivityResult_whenActivityDestroyedBeforeCallback_ignoresResultSafely()
      throws Exception {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create().start().resume();
    MainActivity activity = controller.get();
    CountDownLatch queryEntered = new CountDownLatch(1);
    CountDownLatch releaseQuery = new CountDownLatch(1);
    provider.queryEnteredLatch = queryEntered;
    provider.releaseQueryLatch = releaseQuery;

    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/lookup/abc123/42");
    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));
    Future<?> future = activity.getLastLookupFutureForTest();
    assertThat(future).isNotNull();
    assertThat(queryEntered.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();

    controller.pause().stop().destroy();
    releaseQuery.countDown();
    try {
      future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (CancellationException expected) {
      // Expected when onDestroy cancels the in-flight lookup future.
    }
    ShadowLooper.idleMainLooper();

    assertThat(recordingUriLoader.requestedUris).isEmpty();
  }

  @Test
  public void onActivityResult_whenValidContact_queriesOffMainThreadOnceAndLoadsAllFourUris()
      throws Exception {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/lookup/abc123/42");

    recordingUriLoader.setExpectedLoads(4);
    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));

    Future<?> future = activity.getLastLookupFutureForTest();
    assertThat(future).isNotNull();
    future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    ShadowLooper.idleMainLooper();

    assertWithMessage(
            "requestedUris="
                + recordingUriLoader.requestedUris
                + " toast="
                + ShadowToast.getTextOfLatestToast())
        .that(recordingUriLoader.awaitLoads(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        .isTrue();
    ShadowLooper.idleMainLooper();

    assertThat(provider.queryCount.get()).isEqualTo(1);
    assertThat(provider.mainThreadQueryCount.get()).isEqualTo(0);
    assertThat(provider.lastProjection).isNotNull();
    assertThat(Arrays.asList(provider.lastProjection))
        .containsExactly(Contacts._ID, Contacts.LOOKUP_KEY)
        .inOrder();
    assertThat(provider.lastCursorClosed.get()).isTrue();

    Uri expectedContactUri = Uri.parse("content://com.android.contacts/contacts/42");
    Uri expectedLookupUri = Uri.parse("content://com.android.contacts/contacts/lookup/abc123/42");
    Uri expectedPhotoUri = Uri.parse("content://com.android.contacts/contacts/42/photo");
    Uri expectedDisplayPhotoUri =
        Uri.parse("content://com.android.contacts/contacts/42/display_photo");

    assertThat(recordingUriLoader.requestedUris)
        .containsExactly(
            expectedContactUri, expectedLookupUri, expectedPhotoUri, expectedDisplayPhotoUri);
    awaitDrawableLoaded(activity.findViewById(R.id.image_contact));
    awaitDrawableLoaded(activity.findViewById(R.id.image_lookup));
    awaitDrawableLoaded(activity.findViewById(R.id.image_photo));
    awaitDrawableLoaded(activity.findViewById(R.id.image_display_photo));
  }

  @Test
  public void onActivityResult_whenLookupKeyMissing_fallsBackSafelyAndClearsLookupView()
      throws Exception {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().start().resume().get();
    provider.omitLookupKey = true;
    Uri pickedUri = Uri.parse("content://com.android.contacts/contacts/42");

    recordingUriLoader.setExpectedLoads(3);
    activity.onActivityResult(
        MainActivity.REQUEST_CONTACT, Activity.RESULT_OK, new Intent().setData(pickedUri));

    Future<?> future = activity.getLastLookupFutureForTest();
    assertThat(future).isNotNull();
    future.get(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    ShadowLooper.idleMainLooper();

    assertWithMessage(
            "requestedUris="
                + recordingUriLoader.requestedUris
                + " toast="
                + ShadowToast.getTextOfLatestToast())
        .that(recordingUriLoader.awaitLoads(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        .isTrue();
    ShadowLooper.idleMainLooper();

    assertThat(provider.mainThreadQueryCount.get()).isEqualTo(0);
    assertThat(recordingUriLoader.requestedUris)
        .containsExactly(
            Uri.parse("content://com.android.contacts/contacts/42"),
            Uri.parse("content://com.android.contacts/contacts/42/photo"),
            Uri.parse("content://com.android.contacts/contacts/42/display_photo"));
    assertThat(((ImageView) activity.findViewById(R.id.image_lookup)).getDrawable()).isNull();
  }

  @Test
  public void onDestroy_whileDialogOpenOrLookupPending_cleansUpWithoutError() throws Exception {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create().start().resume();
    MainActivity activity = controller.get();
    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_DENIED});
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    assertThat(dialog).isNotNull();
    assertThat(dialog.isShowing()).isTrue();

    controller.pause().stop().destroy();

    assertThat(dialog.isShowing()).isFalse();
  }

  @Test
  public void onSaveInstanceState_preservesPermanentDenialAcrossRecreation() {
    ActivityController<MainActivity> controller =
        Robolectric.buildActivity(MainActivity.class).create().start().resume();
    MainActivity activity = controller.get();
    shadowOf(app.getPackageManager())
        .setShouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS, false);
    activity.onRequestPermissionsResult(
        MainActivity.REQUEST_READ_CONTACTS,
        new String[] {Manifest.permission.READ_CONTACTS},
        new int[] {android.content.pm.PackageManager.PERMISSION_DENIED});

    Bundle savedState = new Bundle();
    controller.saveInstanceState(savedState).pause().stop().destroy();

    ActivityController<MainActivity> recreated =
        Robolectric.buildActivity(MainActivity.class).create(savedState).start().resume();
    MainActivity recreatedActivity = recreated.get();
    shadowOf(app.getPackageManager())
        .setShouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS, false);
    ShadowActivity.PermissionsRequest requestBeforeClick =
        shadowOf(recreatedActivity).getLastRequestedPermission();

    recreatedActivity.findViewById(R.id.button_pick_contact).performClick();

    assertThat(shadowOf(recreatedActivity).getLastRequestedPermission())
        .isSameInstanceAs(requestBeforeClick);
    AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
    assertThat(dialog).isNotNull();
    assertThat(dialog.isShowing()).isTrue();
    assertThat(shadowOf(dialog).getMessage().toString())
        .isEqualTo(recreatedActivity.getString(R.string.permission_contacts_settings_message));
  }

  @Test
  public void findClick_whenGrantedAndEmptyNumber_showsMessageWithoutLoadingGlide() {
    shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS);
    MainActivity activity = Robolectric.buildActivity(MainActivity.class).create().get();
    EditText numberEntry = activity.findViewById(R.id.number_entry);
    numberEntry.setText("   ");

    activity.findViewById(R.id.button_find).performClick();
    ShadowLooper.idleMainLooper();

    assertThat(recordingUriLoader.requestedUris).isEmpty();
    assertThat(ShadowToast.getTextOfLatestToast())
        .isEqualTo(activity.getString(R.string.error_empty_phone_number));
  }

  private void registerContactPickerActivity() {
    ShadowPackageManager shadowPm = shadowOf(app.getPackageManager());
    ActivityInfo activityInfo = new ActivityInfo();
    activityInfo.packageName = "com.android.contacts";
    activityInfo.name = "PickerActivity";
    activityInfo.exported = true;
    android.content.pm.ResolveInfo resolveInfo = new android.content.pm.ResolveInfo();
    resolveInfo.activityInfo = activityInfo;
    shadowPm.addResolveInfoForIntent(
        new Intent(Intent.ACTION_PICK, Contacts.CONTENT_URI), resolveInfo);
  }

  private static void awaitDrawableLoaded(@NonNull ImageView imageView)
      throws InterruptedException {
    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_TIMEOUT_SECONDS);
    while (System.nanoTime() < deadlineNanos) {
      ShadowLooper.idleMainLooper();
      Drawable drawable = imageView.getDrawable();
      if (drawable != null) {
        return;
      }
      Thread.sleep(10L);
    }
    ShadowLooper.idleMainLooper();
    assertThat(imageView.getDrawable()).isNotNull();
  }

  private static byte[] createTinyPngBytes() {
    Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
    bitmap.recycle();
    return output.toByteArray();
  }

  /** Test content provider tracking query threads, projections, and cursor lifecycle. */
  public static final class TestContactsProvider extends ContentProvider {
    final AtomicInteger queryCount = new AtomicInteger();
    final AtomicInteger mainThreadQueryCount = new AtomicInteger();
    final AtomicBoolean lastCursorClosed = new AtomicBoolean();
    volatile boolean throwSecurityException;
    volatile boolean omitIdColumn;
    volatile boolean returnEmptyCursor;
    volatile boolean omitLookupKey;
    volatile String[] lastProjection;
    @Nullable volatile CountDownLatch queryEnteredLatch;
    @Nullable volatile CountDownLatch releaseQueryLatch;

    @Override
    public boolean onCreate() {
      return true;
    }

    @Nullable
    @Override
    public Cursor query(
        @NonNull Uri uri,
        @Nullable String[] projection,
        @Nullable String selection,
        @Nullable String[] selectionArgs,
        @Nullable String sortOrder) {
      queryCount.incrementAndGet();
      if (Looper.getMainLooper().isCurrentThread()) {
        mainThreadQueryCount.incrementAndGet();
      }
      lastProjection = projection;
      if (queryEnteredLatch != null) {
        queryEnteredLatch.countDown();
      }
      if (releaseQueryLatch != null) {
        try {
          releaseQueryLatch.await(WAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      if (throwSecurityException) {
        throw new SecurityException("Permission Denial: READ_CONTACTS missing");
      }
      if (omitIdColumn) {
        MatrixCursor cursor = new MatrixCursor(new String[] {Contacts.DISPLAY_NAME_PRIMARY}, 1);
        cursor.addRow(new Object[] {"Alice"});
        return trackClose(cursor);
      }
      if (returnEmptyCursor) {
        return trackClose(new MatrixCursor(new String[] {Contacts._ID, Contacts.LOOKUP_KEY}, 0));
      }
      if (omitLookupKey) {
        MatrixCursor cursor = new MatrixCursor(new String[] {Contacts._ID}, 1);
        if (uri.toString().endsWith("/42")) {
          cursor.addRow(new Object[] {42L});
        }
        return trackClose(cursor);
      }
      MatrixCursor cursor = new MatrixCursor(new String[] {Contacts._ID, Contacts.LOOKUP_KEY}, 1);
      cursor.addRow(new Object[] {42L, "abc123"});
      return trackClose(cursor);
    }

    private Cursor trackClose(MatrixCursor cursor) {
      lastCursorClosed.set(false);
      return new TrackingCursor(cursor, lastCursorClosed);
    }

    @Nullable
    @Override
    public String getType(@NonNull Uri uri) {
      return Contacts.CONTENT_TYPE;
    }

    @Nullable
    @Override
    public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
      return null;
    }

    @Override
    public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
      return 0;
    }

    @Override
    public int update(
        @NonNull Uri uri,
        @Nullable ContentValues values,
        @Nullable String selection,
        @Nullable String[] selectionArgs) {
      return 0;
    }

    private static final class TrackingCursor extends android.database.CursorWrapper {
      private final AtomicBoolean closedFlag;

      TrackingCursor(Cursor cursor, AtomicBoolean closedFlag) {
        super(cursor);
        this.closedFlag = closedFlag;
      }

      @Override
      public void close() {
        super.close();
        closedFlag.set(true);
      }
    }
  }

  private static final class RecordingUriLoaderFactory
      implements ModelLoaderFactory<Uri, InputStream> {
    final List<Uri> requestedUris = Collections.synchronizedList(new ArrayList<Uri>());
    private final byte[] pngBytes;
    private volatile CountDownLatch latch = new CountDownLatch(0);

    RecordingUriLoaderFactory(byte[] pngBytes) {
      this.pngBytes = pngBytes;
    }

    void setExpectedLoads(int count) {
      latch = new CountDownLatch(count);
    }

    boolean awaitLoads(long timeout, TimeUnit unit) throws InterruptedException {
      return latch.await(timeout, unit);
    }

    @NonNull
    @Override
    public ModelLoader<Uri, InputStream> build(@NonNull MultiModelLoaderFactory multiFactory) {
      return new ModelLoader<Uri, InputStream>() {
        @Override
        public LoadData<InputStream> buildLoadData(
            @NonNull final Uri model, int width, int height, @NonNull Options options) {
          return new LoadData<InputStream>(
              new ObjectKey(model),
              new DataFetcher<InputStream>() {
                @Override
                public void loadData(
                    @NonNull Priority priority,
                    @NonNull DataCallback<? super InputStream> callback) {
                  requestedUris.add(model);
                  latch.countDown();
                  callback.onDataReady(new ByteArrayInputStream(pngBytes));
                }

                @Override
                public void cleanup() {}

                @Override
                public void cancel() {}

                @NonNull
                @Override
                public Class<InputStream> getDataClass() {
                  return InputStream.class;
                }

                @NonNull
                @Override
                public DataSource getDataSource() {
                  return DataSource.LOCAL;
                }
              });
        }

        @Override
        public boolean handles(@NonNull Uri model) {
          return true;
        }
      };
    }

    @Override
    public void teardown() {}
  }

  private static final class NonHandlingUriLoaderFactory<Data>
      implements ModelLoaderFactory<Uri, Data> {
    @NonNull
    @Override
    public ModelLoader<Uri, Data> build(@NonNull MultiModelLoaderFactory multiFactory) {
      return new ModelLoader<Uri, Data>() {
        @Nullable
        @Override
        public LoadData<Data> buildLoadData(
            @NonNull Uri model, int width, int height, @NonNull Options options) {
          return null;
        }

        @Override
        public boolean handles(@NonNull Uri model) {
          return false;
        }
      };
    }

    @Override
    public void teardown() {}
  }

  /** Subclass simulating ActivityNotFoundException even when resolveActivity succeeds. */
  public static final class ThrowingPickerMainActivity extends MainActivity {
    @Override
    public void startActivityForResult(Intent intent, int requestCode) {
      throw new ActivityNotFoundException("Simulated missing picker");
    }
  }
}
