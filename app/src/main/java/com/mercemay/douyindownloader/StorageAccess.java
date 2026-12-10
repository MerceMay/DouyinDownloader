package com.mercemay.douyindownloader;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Saved files go to a plain folder, so the app needs file access: "All files access" on Android 11 and later. */
final class StorageAccess {
    private StorageAccess() {}

    static boolean granted(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    static void request(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            activity.requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 70);
            return;
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException unavailable) {
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
        }
    }

    /** Explains why file access is needed and opens the system switch; does nothing once it is granted. */
    static void offer(Activity activity) {
        if (granted(activity)) return;
        new MaterialAlertDialogBuilder(activity).setTitle("需要文件访问权限")
                .setMessage("下载的文件保存在一个固定文件夹里（默认 Download/Douyin），需要允许“所有文件访问”才能保存和打开。")
                .setPositiveButton("去允许", (dialog, which) -> request(activity))
                .setNegativeButton("以后再说", null).show();
    }
}
