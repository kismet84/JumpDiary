package com.jumpdiary.app;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class AppUpdater implements AutoCloseable {
    private static final String APK_MIME = "application/vnd.android.package-archive";

    private final AppCompatActivity activity;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private UpdateRelease readyRelease;

    AppUpdater(AppCompatActivity activity) {
        this.activity = activity;
    }

    void check() {
        if (dialog != null && dialog.isShowing()) {
            return;
        }
        readyRelease = null;
        PackageInfo installed;
        try {
            installed = installedPackage();
        } catch (PackageManager.NameNotFoundException failure) {
            notice("无法读取当前版本。");
            return;
        }
        run("检查更新", "正在查看 GitHub 发布的版本…", () -> UpdateRelease.latest(installed.getLongVersionCode()),
                release -> {
                    if (release == null) {
                        notice("当前已是最新版本 v" + installed.versionName + "。");
                    } else {
                        offer(installed, release);
                    }
                }, "无法连接 GitHub，请检查网络后重试。");
    }

    private PackageInfo installedPackage() throws PackageManager.NameNotFoundException {
        return activity.getPackageManager().getPackageInfo(activity.getPackageName(),
                PackageManager.GET_SIGNING_CERTIFICATES);
    }

    void saveReadyUpdate(Bundle state) {
        if (readyRelease != null && dialog != null && dialog.isShowing()) {
            Bundle update = new Bundle();
            update.putString("name", readyRelease.versionName());
            update.putLong("code", readyRelease.versionCode());
            update.putLong("size", readyRelease.size());
            update.putString("sha256", readyRelease.sha256());
            state.putBundle("readyUpdate", update);
        }
    }

    void restoreReadyUpdate(Bundle state) {
        Bundle update = state == null ? null : state.getBundle("readyUpdate");
        if (update == null) {
            return;
        }
        String hash = update.getString("sha256", "");
        if (!hash.matches("[0-9a-f]{64}")) {
            return;
        }
        UpdateRelease release = new UpdateRelease(update.getString("name", ""), update.getLong("code"),
                update.getLong("size"), hash, null);
        run("安装更新", "正在核对下载的安装包…", () -> {
            PackageInfo installed = installedPackage();
            if (release.versionCode() <= installed.getLongVersionCode()) {
                return null;
            }
            File apk = cacheFile(release);
            if (!release.matches(apk)) {
                throw new IOException("Cached APK is missing or incomplete");
            }
            verifyPackage(installed, release, apk);
            return apk;
        }, file -> {
            if (file != null) {
                ready(release, file);
            }
        }, "找不到有效的安装包，请重新检查更新。");
    }

    private void offer(PackageInfo installed, UpdateRelease release) {
        String size = String.format(Locale.SIMPLIFIED_CHINESE, "%.1f MB", release.size() / 1_000_000.0);
        dialog = new AlertDialog.Builder(activity)
                .setTitle("发现新版本 v" + release.versionName())
                .setMessage("当前版本 v" + installed.versionName + "。安装包约 " + size + "。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("下载更新", (unused, which) -> run("下载更新", "正在下载并校验安装包…",
                        () -> prepare(installed, release), file -> ready(release, file),
                        "安装包下载失败，请检查网络和存储空间后重试。"))
                .show();
    }

    private File prepare(PackageInfo installed, UpdateRelease release) throws IOException {
        File verified = cacheFile(release);
        File directory = verified.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Unable to create APK cache");
        }
        if (release.matches(verified)) {
            verifyPackage(installed, release, verified);
            return verified;
        }
        File temporary = File.createTempFile("download-", ".apk", directory);
        try {
            release.download(temporary);
            verifyPackage(installed, release, temporary);
            Files.move(temporary.toPath(), verified.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return verified;
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private File cacheFile(UpdateRelease release) {
        return new File(activity.getCacheDir(), "updates/" + release.versionCode() + "-" + release.sha256() + ".apk");
    }

    private void verifyPackage(PackageInfo installed, UpdateRelease release, File file) throws IOException {
        PackageInfo candidate = activity.getPackageManager().getPackageArchiveInfo(file.getPath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (!isCompatible(installed, candidate, release)) {
            throw new UpdateRelease.StatusException("安装包的包名、版本或签名与本机应用不匹配。");
        }
    }

    static boolean isCompatible(PackageInfo installed, PackageInfo candidate, UpdateRelease release) {
        if (candidate == null || !installed.packageName.equals(candidate.packageName)
                || candidate.getLongVersionCode() != release.versionCode()
                || candidate.getLongVersionCode() <= installed.getLongVersionCode()
                || !release.versionName().equals(candidate.versionName)
                || installed.signingInfo == null || candidate.signingInfo == null) {
            return false;
        }
        Signature[] current = installed.signingInfo.getApkContentsSigners();
        Signature[] proposed = candidate.signingInfo.getApkContentsSigners();
        return current != null && current.length > 0 && proposed != null
                && new HashSet<>(Arrays.asList(current)).equals(new HashSet<>(Arrays.asList(proposed)));
    }

    private void ready(UpdateRelease release, File apk) {
        AlertDialog ready = new AlertDialog.Builder(activity)
                .setTitle("v" + release.versionName() + " 已下载")
                .setMessage("安装包已校验。点「安装更新」后，由 Android 显示安装确认。")
                .setNegativeButton("稍后", null)
                .setPositiveButton("安装更新", null)
                .show();
        ready.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> install(ready, apk));
        readyRelease = release;
        ready.setOnDismissListener(unused -> {
            if (dialog == ready) {
                readyRelease = null;
            }
        });
        dialog = ready;
    }

    private void install(AlertDialog ready, File apk) {
        PackageManager packages = activity.getPackageManager();
        try {
            if (!apk.isFile()) {
                ready.setMessage("安装包缓存已清理，请关闭后重新检查更新。");
                return;
            }
            if (!packages.canRequestPackageInstalls()) {
                ready.setMessage("Android 需要本应用的安装授权。可在系统设置中开启，返回后再点「安装更新」。");
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
                return;
            }
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".updates", apk);
            Intent install = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.setClipData(ClipData.newRawUri("JumpDiary APK", uri));
            List<ResolveInfo> handlers = packages.queryIntentActivities(install,
                    PackageManager.MATCH_SYSTEM_ONLY | PackageManager.MATCH_DEFAULT_ONLY);
            if (handlers.isEmpty()) {
                ready.setMessage("找不到系统安装器。可从 GitHub Releases 下载安装包后用系统打开。");
                return;
            }
            ResolveInfo handler = handlers.get(0);
            install.setComponent(new ComponentName(handler.activityInfo.packageName, handler.activityInfo.name));
            activity.startActivity(install);
            ready.dismiss();
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            ready.setMessage("系统未允许应用内安装。可从 GitHub Releases 下载安装包后用系统打开。");
        }
    }

    private <T> void run(String title, String message, Callable<T> task, Consumer<T> success, String failureMessage) {
        AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("取消", null)
                .show();
        dialog = progress;
        Future<?> request = worker.submit(() -> {
            try {
                T result = task.call();
                finish(progress, () -> success.accept(result));
            } catch (UpdateRelease.StatusException status) {
                finish(progress, () -> notice(status.getMessage()));
            } catch (Exception failure) {
                finish(progress, () -> notice(failureMessage));
            }
        });
        progress.setOnDismissListener(unused -> {
            request.cancel(true);
            if (dialog == progress) {
                dialog = null;
            }
        });
    }

    private void finish(AlertDialog progress, Runnable result) {
        activity.runOnUiThread(() -> {
            if (dialog == progress && progress.isShowing() && !activity.isFinishing() && !activity.isDestroyed()) {
                progress.dismiss();
                result.run();
            }
        });
    }

    private void notice(String message) {
        dialog = new AlertDialog.Builder(activity)
                .setTitle("检查更新")
                .setMessage(message)
                .setPositiveButton("知道了", null)
                .show();
    }

    @Override
    public void close() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        worker.shutdownNow();
    }
}
