package com.example.telegrammediabackup;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class BackupWorker extends Worker {
    static final String PERIODIC_NAME = "media-backup-periodic";
    static final String IMMEDIATE_NAME = "media-backup-now";
    private static final String CHANNEL = "media_backup";
    private static final int NOTIFICATION_ID = 4217;

    public BackupWorker(Context context, WorkerParameters parameters) {
        super(context, parameters);
    }

    static void schedulePeriodic(Context context) {
        PeriodicWorkRequest request = new PeriodicWorkRequest.Builder(BackupWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build();
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.UPDATE, request);
    }

    static void enqueueNow(Context context) {
        androidx.work.OneTimeWorkRequest request =
                new androidx.work.OneTimeWorkRequest.Builder(BackupWorker.class)
                        .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .build();
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_NAME,
                androidx.work.ExistingWorkPolicy.KEEP, request);
    }

    static void stop(Context context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_NAME);
        WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE_NAME);
    }

    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        Secrets secrets = new Secrets(context);
        if (!secrets.isConsented()) return Result.success();
        if (!hasMediaPermission(context)) {
            secrets.setWorkerStatus("Media access is unavailable. Re-enable permission in Android Settings.");
            return Result.success();
        }

        try {
            setForegroundAsync(foreground(context, "Checking accessible media", 0)).get();
            String token = secrets.getToken();
            String channelId = secrets.getChannelId();
            if (token == null || token.isEmpty() || channelId.isEmpty()) {
                secrets.setWorkerStatus("Credentials are missing. Save a bot token and channel ID in the app.");
                return Result.failure();
            }

            BackupStore store = new BackupStore(context);
            try {
                store.resetInterrupted();
                scan(context, store);
                int pendingCount = store.getPendingItems().size();
                int index = 0;
                for (BackupStore.Item item : store.getPendingItems()) {
                    if (isStopped()) return Result.retry();
                    if (!store.claimPending(item.key)) continue;
                    if (!secrets.isConsented()) {
                        store.setState(item.key, BackupStore.PENDING, "", false);
                        return Result.success();
                    }
                    try {
                        TelegramUploader.upload(context.getContentResolver(), token, channelId, item,
                                (sent, total) -> {
                                    if (isStopped() || !secrets.isConsented()) {
                                        throw new java.io.IOException("Backup was stopped because consent was turned off.");
                                    }
                                    int filePercent = (int) Math.min(100, sent * 100 / Math.max(1, total));
                                    updateNotification("Uploading " + item.name + " (" + filePercent + "%)", filePercent);
                                });
                        store.setState(item.key, BackupStore.BACKED_UP, "", true);
                    } catch (TelegramUploader.UploadException e) {
                                if (isStopped() || !secrets.isConsented()) {
                                    store.setState(item.key, BackupStore.FAILED,
                                            "Upload was interrupted. Check the Telegram channel before retrying.", false);
                                    return Result.success();
                                }
                        boolean retry = e.retryable && item.attempts < 2;
                        store.setState(item.key, retry ? BackupStore.PENDING : BackupStore.FAILED,
                                e.getMessage(), true);
                        if (retry) {
                            return Result.retry();
                        }
                    } catch (Exception e) {
                        if (isStopped() || !secrets.isConsented()) {
                            store.setState(item.key, BackupStore.FAILED,
                                    "Upload was interrupted. Check the Telegram channel before retrying.", false);
                            return Result.success();
                        }
                        String detail = e.getMessage() == null ? "Upload failed." : e.getMessage();
                        boolean retry = item.attempts < 2;
                        store.setState(item.key, retry ? BackupStore.PENDING : BackupStore.FAILED,
                                detail, true);
                        if (retry) {
                            return Result.retry();
                        }
                    }
                    index++;
                    updateNotification("Processed " + index + " of " + pendingCount, 0);
                }
            } finally {
                store.close();
            }
            secrets.setWorkerStatus("Last backup check completed.");
            return Result.success();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.retry();
        } catch (ExecutionException e) {
            secrets.setWorkerStatus("Could not start background upload: " + safeMessage(e));
            return Result.retry();
        } catch (Exception e) {
            secrets.setWorkerStatus("Backup stopped: " + safeMessage(e));
            return Result.failure();
        }
    }

    private void scan(Context context, BackupStore store) {
        scanCollection(context, store, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.MIME_TYPE, "image");
        scanCollection(context, store, MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.MIME_TYPE, "video");
    }

    private void scanCollection(Context context, BackupStore store, Uri collection,
                                String idColumn, String nameColumn, String sizeColumn,
                                String modifiedColumn, String mimeColumn, String kind) {
        String[] columns = {idColumn, nameColumn, sizeColumn, modifiedColumn, mimeColumn};
        try (Cursor cursor = context.getContentResolver().query(collection, columns,
                null, null, modifiedColumn + " DESC")) {
            if (cursor == null) throw new IllegalStateException("Android could not list accessible media.");
            int idIndex = cursor.getColumnIndexOrThrow(idColumn);
            int nameIndex = cursor.getColumnIndexOrThrow(nameColumn);
            int sizeIndex = cursor.getColumnIndexOrThrow(sizeColumn);
            int modifiedIndex = cursor.getColumnIndexOrThrow(modifiedColumn);
            int mimeIndex = cursor.getColumnIndexOrThrow(mimeColumn);
            while (cursor.moveToNext()) {
                long id = cursor.getLong(idIndex);
                long size = cursor.getLong(sizeIndex);
                long modified = cursor.getLong(modifiedIndex);
                String name = cursor.getString(nameIndex);
                String mime = cursor.getString(mimeIndex);
                Uri uri = Uri.withAppendedPath(collection, Long.toString(id));
                String key = kind + ":" + id + ":" + size + ":" + modified;
                store.addIfMissing(new BackupStore.Item(key, uri.toString(),
                        name == null || name.isEmpty() ? kind + "-" + id : name,
                        mime == null ? "application/octet-stream" : mime, size, 0));
            }
        }
    }

    private static boolean hasMediaPermission(Context context) {
        if (Build.VERSION.SDK_INT >= 33) {
            return context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
                    || context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
                    || (Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED);
        }
        return context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private ForegroundInfo foreground(Context context, String text, int progress) {
        createChannel(context);
        Notification notification = makeNotification(context, text, progress);
        if (Build.VERSION.SDK_INT >= 29) {
            return new ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        }
        return new ForegroundInfo(NOTIFICATION_ID, notification);
    }

    private void updateNotification(String text, int progress) {
        NotificationManager manager = (NotificationManager) getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, makeNotification(getApplicationContext(), text, progress));
    }

    private Notification makeNotification(Context context, String text, int progress) {
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        builder.setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle("Telegram Media Backup")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, progress, progress == 0);
        return builder.build();
    }

    private static String safeMessage(Exception exception) {
        return exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
    }

    private void createChannel(Context context) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Media backup",
                    NotificationManager.IMPORTANCE_LOW));
        }
    }
}
