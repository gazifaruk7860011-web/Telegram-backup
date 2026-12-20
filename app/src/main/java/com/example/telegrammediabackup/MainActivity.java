package com.example.telegrammediabackup;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int PERMISSION_REQUEST = 100;
    private Secrets secrets;
    private EditText deviceKeyInput;
    private EditText serverUrlInput;
    private CheckBox consentCheck;
    private TextView statusView;
    private ContentObserver mediaObserver;
    private final Handler statusHandler = new Handler();
    private final Runnable statusRefresh = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            statusHandler.postDelayed(this, 2500);
        }
    };
    private boolean pendingEnable;
    private boolean initializing = true;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        secrets = new Secrets(this);
        buildScreen();
        consentCheck.setChecked(secrets.isConsented());
        initializing = false;
        String savedServerUrl = secrets.getServerUrl();
        serverUrlInput.setText(savedServerUrl.isEmpty()
                ? getString(R.string.default_render_service_url) : savedServerUrl);
        refreshStatus();
        if (secrets.isConsented()) BackupWorker.enqueueNow(this);
    }

    private void buildScreen() {
        int pad = dp(20);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Telegram Media Backup");
        title.setTextSize(24);
        title.setTextColor(0xFF17324D);
        content.addView(title);

        TextView explanation = new TextView(this);
        explanation.setText("Your Telegram Bot Token and Channel ID stay in Render. Enter your deployed Render URL and its device access key here. Nothing uploads until you grant media access and explicitly enable consent.");
        explanation.setTextSize(15);
        explanation.setPadding(0, dp(10), 0, dp(18));
        content.addView(explanation);

        addLabel(content, "Render service URL");
        serverUrlInput = new EditText(this);
        serverUrlInput.setSingleLine(true);
        serverUrlInput.setHint("https://your-service.onrender.com");
        serverUrlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        content.addView(serverUrlInput, matchWrap());

        addLabel(content, "Device access key (from Render)");
        deviceKeyInput = new EditText(this);
        deviceKeyInput.setSingleLine(true);
        deviceKeyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        content.addView(deviceKeyInput, matchWrap());

        Button save = new Button(this);
        save.setText("Save Render settings");
        save.setOnClickListener(v -> saveCredentials());
        content.addView(save, matchWrap());

        consentCheck = new CheckBox(this);
        consentCheck.setText("I consent to automatically upload accessible photos and videos through my Render service to Telegram.");
        consentCheck.setPadding(0, dp(14), 0, dp(6));
        consentCheck.setOnCheckedChangeListener((button, checked) -> {
            if (!initializing) onConsentChanged(checked);
        });
        content.addView(consentCheck, matchWrap());

        TextView permissionNote = new TextView(this);
        permissionNote.setText("Only Android media permissions are requested; no all-files access is used. Backups run on a connected network (at least every 15 minutes when Android allows).");
        permissionNote.setTextSize(13);
        content.addView(permissionNote);

        Button backupNow = new Button(this);
        backupNow.setText("Back up now");
        backupNow.setOnClickListener(v -> {
            if (!secrets.isConsented()) {
                toast("Turn on backup consent first.");
            } else {
                BackupWorker.enqueueNow(this);
                toast("Backup queued.");
            }
        });
        content.addView(backupNow, matchWrap());

        Button retry = new Button(this);
        retry.setText("Retry failed items");
        retry.setOnClickListener(v -> {
            if (!secrets.isConsented()) {
                toast("Turn on backup consent first.");
                return;
            }
            BackupStore store = new BackupStore(this);
            store.retryFailed();
            store.close();
            BackupWorker.enqueueNow(this);
            refreshStatus();
        });
        content.addView(retry, matchWrap());

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setPadding(0, dp(14), 0, dp(10));
        content.addView(statusView, matchWrap());

        Button disable = new Button(this);
        disable.setText("Turn off backup and remove saved access key");
        disable.setOnClickListener(v -> confirmDisable());
        content.addView(disable, matchWrap());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(scroll);
    }

    private void saveCredentials() {
        if (!saveEnteredSettings()) {
            return;
        }
        deviceKeyInput.setText("");
        toast("Render settings saved securely on this device.");
    }

    private boolean saveEnteredSettings() {
        String deviceKey = deviceKeyInput.getText().toString().trim();
        String serverUrl = normalizeServerUrl(serverUrlInput.getText().toString());
        if (!validServerUrl(serverUrl)) {
            toast("Enter a valid HTTPS Render URL, for example https://your-service.onrender.com.");
            return false;
        }
        if (!deviceKey.isEmpty() && deviceKey.length() < 32) {
            toast("Device access key must contain at least 32 characters.");
            return false;
        }
        if (deviceKey.isEmpty()) {
            try {
                String saved = secrets.getDeviceKey();
                if (saved == null || saved.length() < 32) {
                    toast("Enter the DEVICE_API_KEY from Render (at least 32 characters).");
                    return false;
                }
            } catch (Exception e) {
                toast("Saved access key cannot be decrypted. Enter it again.");
                return false;
            }
        }
        try {
            secrets.saveServerUrl(serverUrl);
            if (!deviceKey.isEmpty()) secrets.saveDeviceKey(deviceKey);
            return true;
        } catch (Exception e) {
            toast("Could not save Render settings: " + safeMessage(e));
            return false;
        }
    }

    private boolean saveOrCheckCredentials() {
        String enteredKey = deviceKeyInput.getText().toString().trim();
        String serverUrl = normalizeServerUrl(serverUrlInput.getText().toString());
        if (!validServerUrl(serverUrl)) {
            toast("Enter the HTTPS Render service URL, for example https://your-service.onrender.com.");
            return false;
        }
        if (!enteredKey.isEmpty() && enteredKey.length() < 32) {
            toast("Device access key must contain at least 32 characters.");
            return false;
        }
        try {
            if (!enteredKey.isEmpty()) secrets.saveDeviceKey(enteredKey);
        } catch (Exception e) {
            toast("Could not save the device access key: " + safeMessage(e));
            return false;
        }
        if (enteredKey.isEmpty()) {
            try {
                String saved = secrets.getDeviceKey();
                if (saved == null || saved.length() < 32) {
                    toast("Enter the DEVICE_API_KEY from Render (at least 32 characters).");
                    return false;
                }
            } catch (Exception e) {
                toast("Saved access key cannot be decrypted. Enter it again.");
                return false;
            }
        }
        try {
            secrets.saveServerUrl(serverUrl);
            deviceKeyInput.setText("");
            toast("Render settings saved securely. Requesting media access.");
            return true;
        } catch (Exception e) {
            toast("Could not save Render settings: " + safeMessage(e));
            return false;
        }
    }

    private String normalizeServerUrl(String value) {
        String url = value.trim();
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    private boolean validServerUrl(String value) {
        return value.matches("^https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?$");
    }

    private void onConsentChanged(boolean checked) {
        if (checked) {
            if (!saveOrCheckCredentials()) {
                pendingEnable = false;
                consentCheck.setChecked(false);
                return;
            }
            pendingEnable = true;
            requestMediaPermissions();
        } else {
            pendingEnable = false;
            secrets.setConsented(false);
            BackupWorker.stop(this);
            refreshStatus();
        }
    }

    private void requestMediaPermissions() {
        String[] permissions;
        if (Build.VERSION.SDK_INT >= 34) {
            permissions = new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        } else if (Build.VERSION.SDK_INT >= 33) {
            permissions = new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO};
        } else {
            permissions = new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        }
        boolean allGranted = true;
        for (String permission : permissions) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) allGranted = false;
        }
        if (!allGranted) {
            requestPermissions(permissions, PERMISSION_REQUEST);
        } else {
            enableBackup();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == PERMISSION_REQUEST) {
            if (BackupWorkerPermission.hasAny(this)) {
                enableBackup();
            } else {
                pendingEnable = false;
                consentCheck.setChecked(false);
                toast("Media access was not granted; backup remains off.");
            }
        }
    }

    private void enableBackup() {
        if (!pendingEnable) return;
        pendingEnable = false;
        secrets.setConsented(true);
        BackupWorker.schedulePeriodic(this);
        BackupWorker.enqueueNow(this);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, PERMISSION_REQUEST + 1);
        }
        toast("Backup enabled. Accessible media will now upload to the configured channel.");
        refreshStatus();
    }

    private void confirmDisable() {
        new AlertDialog.Builder(this)
                .setTitle("Turn off backup?")
                .setMessage("This stops future uploads and deletes the saved device access key from this device. Existing Telegram uploads are not removed.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Turn off", (dialog, which) -> {
                    secrets.setConsented(false);
                    BackupWorker.stop(this);
                    secrets.clearDeviceKey();
                    deviceKeyInput.setText("");
                    consentCheck.setChecked(false);
                    refreshStatus();
                }).show();
    }

    private void refreshStatus() {
        if (statusView == null) return;
        BackupStore store = new BackupStore(this);
        statusView.setText((secrets.isConsented() ? "Automatic backup is ON.\n" : "Automatic backup is OFF.\n")
                + store.getSummary()
                + (secrets.getWorkerStatus().isEmpty() ? "" : "\n" + secrets.getWorkerStatus()));
        store.close();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        statusHandler.postDelayed(statusRefresh, 2500);
        if (mediaObserver == null) {
            mediaObserver = new ContentObserver(new Handler()) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    if (secrets != null && secrets.isConsented()) BackupWorker.enqueueNow(MainActivity.this);
                }
            };
        }
        ContentResolver resolver = getContentResolver();
        resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaObserver);
        resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaObserver);
    }

    @Override
    protected void onPause() {
        statusHandler.removeCallbacks(statusRefresh);
        if (mediaObserver != null) getContentResolver().unregisterContentObserver(mediaObserver);
        super.onPause();
    }

    private void addLabel(LinearLayout parent, String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(14);
        parent.addView(label);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private String safeMessage(Exception exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    private static final class BackupWorkerPermission {
        static boolean hasAny(Activity activity) {
            if (Build.VERSION.SDK_INT >= 33) {
                return activity.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                        || activity.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                        || (Build.VERSION.SDK_INT >= 34 && activity.checkSelfPermission(
                        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED);
            }
            return activity.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
        }
    }
}
