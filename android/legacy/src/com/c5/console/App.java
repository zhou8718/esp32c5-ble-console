package com.c5.console;

import android.app.Application;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Installs the crash recorder before any activity is created. */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String text = sw.toString();
                SharedPreferences p = getSharedPreferences("c5", MODE_PRIVATE);
                p.edit().putString("crash", text).commit();
                File dir = getExternalFilesDir(null);
                if (dir != null) {
                    FileWriter fw = new FileWriter(new File(dir, "crash.txt"), false);
                    fw.write(text);
                    fw.close();
                }
                dumpToDownloads(text);
            } catch (Throwable ignored) {
            }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }

    /** Also drop the trace into Downloads so it is reachable without adb. */
    private void dumpToDownloads(String text) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "c5-crash.txt");
                cv.put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain");
                android.net.Uri u = getContentResolver().insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (u != null) {
                    java.io.OutputStream os = getContentResolver().openOutputStream(u);
                    if (os != null) {
                        os.write(text.getBytes("UTF-8"));
                        os.close();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
