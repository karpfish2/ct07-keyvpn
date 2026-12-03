package io.github.keyvpn;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.nio.charset.Charset;

/** Распознавание QR (quirc, libqr.so). Вызывать из одного потока. */
final class Qr {
    static {
        System.loadLibrary("qr");
    }

    private Qr() {}

    /** gray — яркость w×h (Y-плоскость NV21 подходит как есть). */
    static native byte[] decode(byte[] gray, int w, int h);

    static native void release();

    static String text(byte[] b) {
        if (b == null) return null;
        String s = new String(b, Charset.forName("UTF-8"));
        if (s.indexOf('�') >= 0) s = new String(b, Charset.forName("ISO-8859-1"));
        return s.trim();
    }

    /** Картинка с диска (для проверки без камеры): уменьшаем до ≤1024 по стороне и берём яркость. */
    static String decodeFile(String path) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > 1024) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap bm = BitmapFactory.decodeFile(path, o);
        if (bm == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, 0, 0, w, h);
        bm.recycle();
        byte[] g = new byte[w * h];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int a = c >>> 24;
            int y = (((c >> 16) & 0xFF) * 77 + ((c >> 8) & 0xFF) * 150 + (c & 0xFF) * 29) >> 8;
            g[i] = (byte) (a < 128 ? 255 : y); // прозрачное — белое поле
        }
        return text(decode(g, w, h));
    }
}
