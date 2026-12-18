package com.example.telegrammediabackup;

import android.content.ContentResolver;
import android.net.Uri;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class TelegramUploader {
    interface Progress {
        void onProgress(long sentBytes, long totalBytes) throws IOException;
    }

    static final class UploadException extends IOException {
        final boolean retryable;

        UploadException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }
    }

    private static final long TELEGRAM_BOT_API_LIMIT = 50L * 1024L * 1024L;

    static void upload(ContentResolver resolver, String token, String channelId,
                       BackupStore.Item item, Progress progress) throws IOException {
        if (item.size <= 0) throw new UploadException("File size is unavailable or empty.", false);
        if (item.size > TELEGRAM_BOT_API_LIMIT) {
            throw new UploadException("This file exceeds the Telegram Bot API 50 MiB upload limit.", false);
        }

        String boundary = "----MediaBackup" + Long.toHexString(System.nanoTime());
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL("https://api.telegram.org/bot" + token + "/sendDocument")
                    .openConnection();
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(90_000);
            connection.setDoOutput(true);
            connection.setChunkedStreamingMode(64 * 1024);
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

            try (OutputStream raw = new BufferedOutputStream(connection.getOutputStream())) {
                writeField(raw, boundary, "chat_id", channelId);
                String safeName = item.name.replaceAll("[\\r\\n\\\\\"]", "_");
                write(raw, "--" + boundary + "\r\n");
                write(raw, "Content-Disposition: form-data; name=\"document\"; filename=\"" + safeName + "\"\r\n");
                write(raw, "Content-Type: " + safeMime(item.mimeType) + "\r\n\r\n");
                Uri uri = Uri.parse(item.uri);
                try (InputStream input = resolver.openInputStream(uri)) {
                    if (input == null) throw new IOException("Android could not open this media item.");
                    byte[] buffer = new byte[64 * 1024];
                    long sent = 0;
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        raw.write(buffer, 0, count);
                        sent += count;
                        progress.onProgress(sent, item.size);
                    }
                    if (sent != item.size) {
                        throw new IOException("Media changed while uploading; run backup again to rescan it.");
                    }
                }
                write(raw, "\r\n--" + boundary + "--\r\n");
            }

            int status = connection.getResponseCode();
            InputStream responseStream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String body = readResponse(responseStream);
            JSONObject response = new JSONObject(body);
            if (status >= 200 && status < 300 && response.optBoolean("ok", false)) return;
            String detail = response.optString("description", "Telegram rejected the upload (HTTP " + status + ").");
            boolean retryable = status == 429 || status >= 500 || status == 408;
            throw new UploadException("Telegram: " + detail, retryable);
        } catch (org.json.JSONException e) {
            throw new UploadException("Telegram returned an unreadable response.", true);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static void writeField(OutputStream output, String boundary, String name, String value) throws IOException {
        write(output, "--" + boundary + "\r\n");
        write(output, "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
        write(output, value);
        write(output, "\r\n");
    }

    private static void write(OutputStream output, String value) throws IOException {
        output.write(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String safeMime(String mime) {
        return mime == null || !mime.matches("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")
                ? "application/octet-stream" : mime;
    }

    private static String readResponse(InputStream input) throws IOException {
        if (input == null) return "{}";
        try (InputStream in = new BufferedInputStream(input);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
}
