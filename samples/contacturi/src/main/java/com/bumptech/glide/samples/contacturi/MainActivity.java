package com.bumptech.glide.samples.contacturi;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.ContactsContract.Contacts;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.bumptech.glide.request.target.Target;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;

/**
 * An activity that demonstrates loading photos using {@link
 * com.bumptech.glide.load.data.StreamLocalUriFetcher content uris} through Glide. It works by
 * making the user to choose a contact when presses a button, and after he chooses a contact with
 * photo, We try to load both a high res image and thumbnail image of that contact with various
 * Uris.
 */
public class MainActivity extends Activity {
  @VisibleForTesting static final int REQUEST_CONTACT = 1;
  @VisibleForTesting static final int REQUEST_READ_CONTACTS = 0;

  private static final int PENDING_ACTION_NONE = 0;
  private static final int PENDING_ACTION_PICK_CONTACT = 1;
  private static final int PENDING_ACTION_FIND_PHONE = 2;

  private static final String STATE_PERMISSION_DENIED = "permission_denied";
  private static final String STATE_PERMISSION_IN_FLIGHT = "permission_in_flight";
  private static final String STATE_PENDING_ACTION = "pending_action";

  private static final String[] CONTACT_PROJECTION = {
    Contacts._ID,
    Contacts.LOOKUP_KEY,
  };
  private static final String[] CONTACT_ID_PROJECTION = {
    Contacts._ID,
  };

  private final Handler mainHandler = new Handler(Looper.getMainLooper());

  private ImageView imageViewContact;
  private ImageView imageViewLookup;
  private ImageView imageViewPhoto;
  private ImageView imageViewDisplayPhoto;
  private EditText numberEntry;

  private boolean permissionDenied;
  private boolean permissionRequestInFlight;
  private int pendingAction = PENDING_ACTION_NONE;
  private int contactLoadGeneration;
  @Nullable private ExecutorService contactQueryExecutor;
  @Nullable private Future<?> lastLookupFuture;
  @Nullable private AlertDialog permissionDialog;
  @Nullable private Toast currentToast;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    setContentView(R.layout.activity_main);

    if (savedInstanceState != null) {
      permissionDenied = savedInstanceState.getBoolean(STATE_PERMISSION_DENIED, false);
      permissionRequestInFlight = savedInstanceState.getBoolean(STATE_PERMISSION_IN_FLIGHT, false);
      pendingAction = savedInstanceState.getInt(STATE_PENDING_ACTION, PENDING_ACTION_NONE);
    }

    imageViewContact = findViewById(R.id.image_contact);
    imageViewLookup = findViewById(R.id.image_lookup);
    imageViewPhoto = findViewById(R.id.image_photo);
    imageViewDisplayPhoto = findViewById(R.id.image_display_photo);
    numberEntry = findViewById(R.id.number_entry);

    if (savedInstanceState == null && !hasReadContactsPermission()) {
      requestReadContactsPermission();
    }

    findViewById(R.id.button_pick_contact)
        .setOnClickListener(
            new View.OnClickListener() {
              @Override
              public void onClick(View v) {
                pickContact();
              }
            });

    findViewById(R.id.button_find)
        .setOnClickListener(
            new View.OnClickListener() {
              @Override
              public void onClick(View v) {
                findContactByPhone();
              }
            });
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (hasReadContactsPermission()) {
      permissionDenied = false;
      permissionRequestInFlight = false;
      dismissPermissionDialog();
    }
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    outState.putBoolean(STATE_PERMISSION_DENIED, permissionDenied);
    outState.putBoolean(STATE_PERMISSION_IN_FLIGHT, permissionRequestInFlight);
    outState.putInt(STATE_PENDING_ACTION, pendingAction);
  }

  @Override
  protected void onDestroy() {
    dismissPermissionDialog();
    if (currentToast != null) {
      currentToast.cancel();
      currentToast = null;
    }
    mainHandler.removeCallbacksAndMessages(null);
    if (lastLookupFuture != null) {
      lastLookupFuture.cancel(true);
      lastLookupFuture = null;
    }
    if (contactQueryExecutor != null) {
      contactQueryExecutor.shutdownNow();
      contactQueryExecutor = null;
    }
    super.onDestroy();
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    if (requestCode != REQUEST_READ_CONTACTS) {
      return;
    }
    permissionRequestInFlight = false;
    if (isReadContactsGranted(permissions, grantResults)) {
      permissionDenied = false;
      dismissPermissionDialog();
      int actionToRun = pendingAction;
      pendingAction = PENDING_ACTION_NONE;
      if (actionToRun == PENDING_ACTION_PICK_CONTACT) {
        pickContact();
      } else if (actionToRun == PENDING_ACTION_FIND_PHONE) {
        findContactByPhone();
      }
      return;
    }

    permissionDenied = true;
    pendingAction = PENDING_ACTION_NONE;
    if (ActivityCompat.shouldShowRequestPermissionRationale(
        this, Manifest.permission.READ_CONTACTS)) {
      showRationaleDialog();
    } else {
      showAppSettingsDialog();
    }
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    if (requestCode != REQUEST_CONTACT) {
      super.onActivityResult(requestCode, resultCode, data);
      return;
    }
    if (resultCode != RESULT_OK || data == null) {
      return;
    }
    final Uri pickedUri = data.getData();
    if (pickedUri == null) {
      return;
    }
    if (!hasReadContactsPermission()) {
      handleMissingReadContactsPermission(PENDING_ACTION_NONE);
      return;
    }
    loadPickedContactAsync(pickedUri);
  }

  private void pickContact() {
    if (!hasReadContactsPermission()) {
      handleMissingReadContactsPermission(PENDING_ACTION_PICK_CONTACT);
      return;
    }
    Intent intent = new Intent(Intent.ACTION_PICK, Contacts.CONTENT_URI);
    if (intent.resolveActivity(getPackageManager()) == null) {
      showMessage(R.string.error_no_contact_picker);
      return;
    }
    try {
      startActivityForResult(intent, REQUEST_CONTACT);
    } catch (ActivityNotFoundException e) {
      showMessage(R.string.error_no_contact_picker);
    }
  }

  private void findContactByPhone() {
    if (!hasReadContactsPermission()) {
      handleMissingReadContactsPermission(PENDING_ACTION_FIND_PHONE);
      return;
    }
    String phoneNumber = numberEntry.getText().toString().trim();
    if (phoneNumber.isEmpty()) {
      showMessage(R.string.error_empty_phone_number);
      return;
    }
    Uri uri =
        Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(phoneNumber));
    GlideApp.with(this).load(uri).override(Target.SIZE_ORIGINAL).into(imageViewLookup);
  }

  private void loadPickedContactAsync(@NonNull final Uri pickedUri) {
    final int generation = ++contactLoadGeneration;
    if (lastLookupFuture != null) {
      lastLookupFuture.cancel(false);
    }
    final ContentResolver resolver = getContentResolver();
    lastLookupFuture =
        getOrCreateContactQueryExecutor()
            .submit(
                new Runnable() {
                  @Override
                  public void run() {
                    resolveAndPostContact(resolver, pickedUri, generation);
                  }
                });
  }

  private void resolveAndPostContact(
      @NonNull ContentResolver resolver, @NonNull Uri pickedUri, final int generation) {
    boolean hasContactId = false;
    long contactId = 0L;
    String lookupKey = null;
    try {
      try (Cursor cursor = queryContactCursor(resolver, pickedUri)) {
        if (cursor != null && cursor.moveToFirst()) {
          int idColumnIndex = cursor.getColumnIndex(Contacts._ID);
          if (idColumnIndex >= 0 && !cursor.isNull(idColumnIndex)) {
            hasContactId = true;
            contactId = cursor.getLong(idColumnIndex);
            int lookupColumnIndex = cursor.getColumnIndex(Contacts.LOOKUP_KEY);
            if (lookupColumnIndex >= 0 && !cursor.isNull(lookupColumnIndex)) {
              lookupKey = cursor.getString(lookupColumnIndex);
            }
          }
        }
      }
      if (!hasContactId) {
        postFailureMessage(generation, R.string.error_contact_load_failed);
        return;
      }
      final long resolvedContactId = contactId;
      final Uri lookupUri = resolveLookupUri(resolver, resolvedContactId, lookupKey);
      mainHandler.post(
          new Runnable() {
            @Override
            public void run() {
              if (isFinishing()
                  || isDestroyed()
                  || generation != contactLoadGeneration
                  || !hasReadContactsPermission()) {
                return;
              }
              showContact(resolvedContactId, lookupUri);
            }
          });
    } catch (SecurityException e) {
      mainHandler.post(
          new Runnable() {
            @Override
            public void run() {
              if (isFinishing() || isDestroyed() || generation != contactLoadGeneration) {
                return;
              }
              handleMissingReadContactsPermission(PENDING_ACTION_NONE);
            }
          });
    }
  }

  private void postFailureMessage(final int generation, @StringRes final int messageResId) {
    mainHandler.post(
        new Runnable() {
          @Override
          public void run() {
            if (isFinishing() || isDestroyed() || generation != contactLoadGeneration) {
              return;
            }
            showMessage(messageResId);
          }
        });
  }

  @Nullable
  private static Cursor queryContactCursor(
      @NonNull ContentResolver resolver, @NonNull Uri pickedUri) {
    try {
      return resolver.query(pickedUri, CONTACT_PROJECTION, null, null, null);
    } catch (IllegalArgumentException e) {
      // Fall back to _ID-only projection if a provider rejects LOOKUP_KEY.
      return resolver.query(pickedUri, CONTACT_ID_PROJECTION, null, null, null);
    }
  }

  @Nullable
  private static Uri resolveLookupUri(
      @NonNull ContentResolver resolver, long contactId, @Nullable String lookupKey) {
    if (!TextUtils.isEmpty(lookupKey)) {
      return Contacts.getLookupUri(contactId, lookupKey);
    }
    Uri contactUri = ContentUris.withAppendedId(Contacts.CONTENT_URI, contactId);
    try (Cursor cursor = resolver.query(contactUri, CONTACT_PROJECTION, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int lookupColumnIndex = cursor.getColumnIndex(Contacts.LOOKUP_KEY);
        if (lookupColumnIndex >= 0 && !cursor.isNull(lookupColumnIndex)) {
          String fallbackKey = cursor.getString(lookupColumnIndex);
          if (!TextUtils.isEmpty(fallbackKey)) {
            return Contacts.getLookupUri(contactId, fallbackKey);
          }
        }
      }
    } catch (IllegalArgumentException e) {
      return null;
    }
    return null;
  }

  private void showContact(long id, @Nullable Uri lookupUri) {
    if (!hasReadContactsPermission()) {
      return;
    }
    GlideRequests glideRequests = GlideApp.with(this);

    Uri contactUri = ContentUris.withAppendedId(Contacts.CONTENT_URI, id);
    glideRequests.load(contactUri).override(Target.SIZE_ORIGINAL).into(imageViewContact);

    if (lookupUri != null) {
      glideRequests.load(lookupUri).override(Target.SIZE_ORIGINAL).into(imageViewLookup);
    } else {
      glideRequests.clear(imageViewLookup);
    }

    Uri photoUri = Uri.withAppendedPath(contactUri, Contacts.Photo.CONTENT_DIRECTORY);
    glideRequests.load(photoUri).override(Target.SIZE_ORIGINAL).into(imageViewPhoto);

    Uri displayPhotoUri = Uri.withAppendedPath(contactUri, Contacts.Photo.DISPLAY_PHOTO);
    glideRequests.load(displayPhotoUri).override(Target.SIZE_ORIGINAL).into(imageViewDisplayPhoto);
  }

  private boolean hasReadContactsPermission() {
    return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS)
        == PackageManager.PERMISSION_GRANTED;
  }

  private void requestReadContactsPermission() {
    if (permissionRequestInFlight) {
      return;
    }
    permissionRequestInFlight = true;
    ActivityCompat.requestPermissions(
        this, new String[] {Manifest.permission.READ_CONTACTS}, REQUEST_READ_CONTACTS);
  }

  private void handleMissingReadContactsPermission(int actionToResume) {
    pendingAction = actionToResume;
    if (permissionRequestInFlight) {
      return;
    }
    if (ActivityCompat.shouldShowRequestPermissionRationale(
        this, Manifest.permission.READ_CONTACTS)) {
      showRationaleDialog();
    } else if (permissionDenied) {
      showAppSettingsDialog();
    } else {
      requestReadContactsPermission();
    }
  }

  private void showRationaleDialog() {
    showPermissionDialog(
        R.string.permission_contacts_rationale_message,
        R.string.permission_grant,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            requestReadContactsPermission();
          }
        });
  }

  private void showAppSettingsDialog() {
    showPermissionDialog(
        R.string.permission_contacts_settings_message,
        R.string.permission_open_settings,
        new DialogInterface.OnClickListener() {
          @Override
          public void onClick(DialogInterface dialog, int which) {
            pendingAction = PENDING_ACTION_NONE;
            openAppSettings();
          }
        });
  }

  private void showPermissionDialog(
      @StringRes int messageResId,
      @StringRes int positiveLabelResId,
      @NonNull DialogInterface.OnClickListener positiveAction) {
    if (isFinishing() || isDestroyed()) {
      return;
    }
    dismissPermissionDialog();
    permissionDialog =
        new AlertDialog.Builder(this)
            .setTitle(R.string.permission_contacts_rationale_title)
            .setMessage(messageResId)
            .setPositiveButton(positiveLabelResId, positiveAction)
            .setNegativeButton(
                android.R.string.cancel,
                new DialogInterface.OnClickListener() {
                  @Override
                  public void onClick(DialogInterface dialog, int which) {
                    pendingAction = PENDING_ACTION_NONE;
                  }
                })
            .setOnCancelListener(
                new DialogInterface.OnCancelListener() {
                  @Override
                  public void onCancel(DialogInterface dialog) {
                    pendingAction = PENDING_ACTION_NONE;
                  }
                })
            .show();
  }

  private void dismissPermissionDialog() {
    if (permissionDialog != null) {
      if (permissionDialog.isShowing()) {
        permissionDialog.dismiss();
      }
      permissionDialog = null;
    }
  }

  private void openAppSettings() {
    Intent settingsIntent =
        new Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", getPackageName(), null));
    try {
      startActivity(settingsIntent);
    } catch (ActivityNotFoundException e) {
      showMessage(R.string.permission_settings_unavailable);
    }
  }

  private void showMessage(@StringRes int messageResId) {
    if (currentToast != null) {
      currentToast.cancel();
    }
    currentToast = Toast.makeText(this, messageResId, Toast.LENGTH_SHORT);
    currentToast.show();
  }

  private ExecutorService getOrCreateContactQueryExecutor() {
    if (contactQueryExecutor == null || contactQueryExecutor.isShutdown()) {
      contactQueryExecutor =
          Executors.newSingleThreadExecutor(
              new ThreadFactory() {
                @Override
                public Thread newThread(@NonNull Runnable runnable) {
                  Thread thread = new Thread(runnable, "contact-uri-query");
                  thread.setDaemon(true);
                  return thread;
                }
              });
    }
    return contactQueryExecutor;
  }

  private static boolean isReadContactsGranted(
      @NonNull String[] permissions, @NonNull int[] grantResults) {
    int count = Math.min(permissions.length, grantResults.length);
    for (int i = 0; i < count; i++) {
      if (Manifest.permission.READ_CONTACTS.equals(permissions[i])) {
        return grantResults[i] == PackageManager.PERMISSION_GRANTED;
      }
    }
    return false;
  }

  @VisibleForTesting
  @Nullable
  Future<?> getLastLookupFutureForTest() {
    return lastLookupFuture;
  }
}
