package com.anxcye.anx_reader.device_desktop;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import androidx.annotation.Keep;
import java.lang.reflect.Method;

/** Explicit root-only entry point for this firmware's hidden per-app DPI API. */
@Keep
public final class AocDpiCommand {
    private static final String PACKAGE = "com.anxcye.anx_reader";

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0 || args.length != 2 ||
                    !android.os.Build.MODEL.equalsIgnoreCase("AOC-8R1")) {
                throw new SecurityException("Unsupported DPI invocation");
            }
            int previous = Integer.parseInt(args[0]);
            int next = Integer.parseInt(args[1]);
            for (int value : new int[]{previous, next}) {
                if (value != -1 && (value < 120 || value > 640)) {
                    throw new IllegalArgumentException("Invalid DPI");
                }
            }
            Looper.prepareMainLooper();
            Class<?> threadType = Class.forName("android.app.ActivityThread");
            Object thread = threadType.getMethod("systemMain").invoke(null);
            Context context = (Context) threadType.getMethod("getSystemContext").invoke(thread);
            Object pm = context.getPackageManager();
            Method setMap = pm.getClass().getMethod("setAppDpiToMap", String.class, int.class);
            setMap.invoke(pm, PACKAGE, next);
            pm.getClass().getMethod("setAppDpiToXML", String.class, int.class, int.class)
                    .invoke(pm, PACKAGE, previous, next);
            Object actual = pm.getClass().getMethod("getAppDpi", String.class).invoke(pm, PACKAGE);
            if (!Integer.valueOf(next).equals(actual)) {
                throw new IllegalStateException("DPI verification failed: " + actual);
            }
            context.sendBroadcast(new Intent("com.rockchip.eink.appcustom")
                    .putExtra("control_type", "dpi"));
            System.out.println("dpi=" + next);
            System.exit(0);
        } catch (Throwable error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            System.err.println(cause.getClass().getSimpleName() + ": " + cause.getMessage());
            System.exit(1);
        }
    }
}
