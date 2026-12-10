package com.jumpdiary.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

record UpdateRelease(String versionName, long versionCode, long size, String sha256, URL url) {
    private static final String REPOSITORY = "kismet84/JumpDiary";
    private static final String LATEST = "https://api.github.com/repos/" + REPOSITORY + "/releases/latest";
    private static final String DOWNLOADS = "https://github.com/" + REPOSITORY + "/releases/download/";
    private static final int MAX_RELEASE_BYTES = 256 * 1024;
    private static final long MAX_APK_BYTES = 150L * 1024 * 1024;
    private static final Pattern TAG = Pattern.compile("v[0-9]{1,9}\\.[0-9]{1,9}\\.[0-9]{1,9}");
    private static final Pattern CODE = Pattern.compile("versionCode=[1-9][0-9]{0,9}");
    private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");

    static UpdateRelease latest(long installedCode) throws IOException {
        HttpsURLConnection connection = connect(new URL(LATEST), "application/vnd.github+json");
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        try {
            int status = connection.getResponseCode();
            if (status == 404) {
                throw new StatusException("GitHub 暂无可访问的更新版本，请稍后重试。");
            }
            if (status == 403 || status == 429) {
                throw new StatusException("GitHub 暂时限制了检查次数，请稍后重试。");
            }
            if (status != 200) {
                throw new IOException("Unexpected GitHub release status: " + status);
            }
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int length; (length = input.read(buffer)) != -1; ) {
                    checkInterrupted();
                    if (content.size() + length > MAX_RELEASE_BYTES) {
                        throw new IOException("Release data is too large");
                    }
                    content.write(buffer, 0, length);
                }
                return parse(new String(content.toByteArray(), StandardCharsets.UTF_8), installedCode);
            }
        } finally {
            connection.disconnect();
        }
    }

    static UpdateRelease parse(String json, long installedCode) throws IOException {
        try {
            JSONObject release = new JSONObject(json);
            String tag = release.getString("tag_name");
            if (release.getBoolean("draft") || release.getBoolean("prerelease") || !TAG.matcher(tag).matches()) {
                throw new JSONException("Expected a stable release");
            }
            String name = "JumpDiary-" + tag + ".apk";
            JSONObject apk = null;
            JSONArray assets = release.getJSONArray("assets");
            for (int index = 0; index < assets.length(); index++) {
                JSONObject asset = assets.getJSONObject(index);
                if (name.equals(asset.getString("name"))) {
                    if (apk != null) {
                        throw new JSONException("Duplicate update asset");
                    }
                    apk = asset;
                }
            }
            if (apk == null || !"uploaded".equals(apk.getString("state"))) {
                throw new JSONException("Update asset not uploaded");
            }
            String label = apk.getString("label");
            String digest = apk.getString("digest");
            long size = apk.getLong("size");
            String downloadUrl = DOWNLOADS + tag + "/" + name;
            if (!CODE.matcher(label).matches() || !DIGEST.matcher(digest).matches()
                    || size <= 0 || size > MAX_APK_BYTES || !downloadUrl.equals(apk.getString("browser_download_url"))) {
                throw new JSONException("Invalid update asset metadata");
            }
            long code = Long.parseLong(label.substring("versionCode=".length()));
            if (code > Integer.MAX_VALUE) {
                throw new JSONException("Unsupported version code");
            }
            return code > installedCode
                    ? new UpdateRelease(tag.substring(1), code, size, digest.substring("sha256:".length()),
                            new URL(downloadUrl))
                    : null;
        } catch (JSONException invalid) {
            throw new StatusException("GitHub 上的版本资料不完整，请稍后重试。", invalid);
        }
    }

    void download(File temporary) throws IOException {
        HttpsURLConnection connection = openAsset();
        try (InputStream input = connection.getInputStream(); FileOutputStream output = new FileOutputStream(temporary)) {
            MessageDigest digest = newDigest();
            long total = 0;
            byte[] buffer = new byte[64 * 1024];
            for (int length; (length = input.read(buffer)) != -1; ) {
                checkInterrupted();
                total += length;
                if (total > size) {
                    throw new IOException("APK exceeds its advertised size");
                }
                digest.update(buffer, 0, length);
                output.write(buffer, 0, length);
            }
            if (total != size || !sha256.equals(hex(digest.digest()))) {
                throw new StatusException("安装包下载不完整或校验失败，请重试。");
            }
        } finally {
            connection.disconnect();
        }
    }

    boolean matches(File cached) throws IOException {
        if (!cached.isFile() || cached.length() != size) {
            return false;
        }
        try (InputStream input = new FileInputStream(cached)) {
            MessageDigest digest = newDigest();
            byte[] buffer = new byte[64 * 1024];
            for (int length; (length = input.read(buffer)) != -1; ) {
                checkInterrupted();
                digest.update(buffer, 0, length);
            }
            return sha256.equals(hex(digest.digest()));
        }
    }

    private HttpsURLConnection openAsset() throws IOException {
        URL current = url;
        for (int redirects = 0; redirects <= 4; redirects++) {
            HttpsURLConnection connection = connect(current, "application/octet-stream");
            boolean keepOpen = false;
            try {
                int status = connection.getResponseCode();
                if (status == 200) {
                    keepOpen = true;
                    return connection;
                }
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                    throw new IOException("Unexpected GitHub download status: " + status);
                }
                current = assetRedirect(current, connection.getHeaderField("Location"));
            } finally {
                if (!keepOpen) {
                    connection.disconnect();
                }
            }
        }
        throw new IOException("Too many GitHub download redirects");
    }

    static URL assetRedirect(URL from, String location) throws IOException {
        if (location == null) {
            throw new IOException("Missing APK download redirect");
        }
        URL next = new URL(from, location);
        String host = next.getHost();
        if (!"https".equals(next.getProtocol()) || next.getUserInfo() != null
                || (next.getPort() != -1 && next.getPort() != 443)
                || (!"release-assets.githubusercontent.com".equalsIgnoreCase(host)
                        && !"objects.githubusercontent.com".equalsIgnoreCase(host))) {
            throw new IOException("Unexpected APK download host");
        }
        return next;
    }

    private static HttpsURLConnection connect(URL url, String accept) throws IOException {
        checkInterrupted();
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        connection.setConnectTimeout(12_000);
        connection.setReadTimeout(20_000);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", accept);
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("User-Agent", "JumpDiary-Android");
        return connection;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unsupported) {
            throw new IllegalStateException(unsupported);
        }
    }

    private static String hex(byte[] digest) {
        char[] characters = new char[digest.length * 2];
        String digits = "0123456789abcdef";
        for (int index = 0; index < digest.length; index++) {
            characters[index * 2] = digits.charAt((digest[index] & 0xff) >>> 4);
            characters[index * 2 + 1] = digits.charAt(digest[index] & 0x0f);
        }
        return new String(characters);
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Update cancelled");
        }
    }

    static final class StatusException extends IOException {
        StatusException(String message) {
            super(message);
        }

        StatusException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
