package io.github.keyvpn;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Vibrator;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;

import java.util.List;

/**
 * Сканер QR задней камерой (старый android.hardware.Camera: на MT6737 надёжнее Camera2).
 * Сенсор VGA с автофокусом: превью 640×480, кадры распознаёт quirc в отдельном потоке.
 * Результат — extra "text".
 */
public final class ScanActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private static final int W = 640, H = 480;

    private SurfaceView surface;
    private Overlay overlay;
    private Camera cam;
    private int pw, ph;
    private boolean hasSurface, torch, autoFocusMode, done;
    private volatile boolean decoding;
    private HandlerThread worker;
    private Handler wh;
    private final Handler h = new Handler();
    private int downCode = -1;

    private final Runnable refocus = new Runnable() {
        @Override
        public void run() {
            focus();
            h.postDelayed(this, 2500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        Store st = new Store(this);
        FrameLayout root = new FrameLayout(this);
        surface = new SurfaceView(this);
        overlay = new Overlay(this, ThemeColors.from(ThemeColors.SEEDS[st.seed], true), Store.FONT[st.font]);
        overlay.setFocusable(false);
        root.addView(surface);
        root.addView(overlay);
        setContentView(root);
        surface.getHolder().addCallback(this);
        worker = new HandlerThread("qr");
        worker.start();
        wh = new Handler(worker.getLooper());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            return;
        }
        open();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) open();
        else {
            overlay.hint = "Нет доступа к камере";
            overlay.invalidate();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        close();
    }

    @Override
    protected void onDestroy() {
        wh.post(new Runnable() {
            @Override
            public void run() {
                Qr.release();
            }
        });
        worker.quitSafely();
        super.onDestroy();
    }

    private void open() {
        if (cam != null || done) return;
        try {
            cam = Camera.open(0);
        } catch (Exception e) {
            cam = null;
            overlay.hint = "Камера занята";
            overlay.invalidate();
            return;
        }
        Camera.Parameters p = cam.getParameters();
        Camera.Size best = null;
        for (Camera.Size s : p.getSupportedPreviewSizes()) {
            if (s.width == W && s.height == H) best = s;
        }
        if (best == null) best = p.getPreviewSize();
        pw = best.width;
        ph = best.height;
        p.setPreviewSize(pw, ph);
        List<String> fm = p.getSupportedFocusModes();
        autoFocusMode = false;
        if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
            p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
        } else if (fm != null && fm.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
            p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            autoFocusMode = true;
        }
        try {
            cam.setParameters(p);
        } catch (Exception ignored) {
        }
        cam.setDisplayOrientation(90);
        int size = pw * ph * 3 / 2;
        cam.addCallbackBuffer(new byte[size]);
        cam.addCallbackBuffer(new byte[size]);
        cam.setPreviewCallbackWithBuffer(this);
        if (hasSurface) startPreview();
    }

    private void startPreview() {
        if (cam == null) return;
        try {
            cam.setPreviewDisplay(surface.getHolder());
            cam.startPreview();
            if (autoFocusMode) h.postDelayed(refocus, 600);
        } catch (Exception e) {
            overlay.hint = "Не удалось включить камеру";
            overlay.invalidate();
        }
    }

    private void close() {
        h.removeCallbacks(refocus);
        if (cam == null) return;
        cam.setPreviewCallbackWithBuffer(null);
        try {
            cam.stopPreview();
        } catch (Exception ignored) {
        }
        cam.release();
        cam = null;
        torch = false;
    }

    private void focus() {
        if (cam == null) return;
        try {
            cam.cancelAutoFocus();
            cam.autoFocus(null);
        } catch (Exception ignored) {
        }
    }

    private void toggleTorch() {
        if (cam == null) return;
        try {
            Camera.Parameters p = cam.getParameters();
            List<String> m = p.getSupportedFlashModes();
            if (m == null || !m.contains(Camera.Parameters.FLASH_MODE_TORCH)) return;
            torch = !torch;
            p.setFlashMode(torch ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            cam.setParameters(p);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onPreviewFrame(final byte[] data, final Camera c) {
        if (decoding || done) {
            if (cam != null) cam.addCallbackBuffer(data);
            return;
        }
        decoding = true;
        final int w = pw, hh = ph;
        wh.post(new Runnable() {
            @Override
            public void run() {
                final String t = Qr.text(Qr.decode(data, w, hh)); // Y-плоскость NV21 — первые w*h байт
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        decoding = false;
                        if (t != null && !t.isEmpty() && !done) found(t);
                        else if (cam == c && cam != null) cam.addCallbackBuffer(data);
                    }
                });
            }
        });
    }

    private void found(String t) {
        done = true;
        try {
            ((Vibrator) getSystemService(VIBRATOR_SERVICE)).vibrate(60);
        } catch (Exception ignored) {
        }
        setResult(RESULT_OK, new Intent().putExtra("text", t));
        finish();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        hasSurface = true;
        startPreview();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        hasSurface = false;
    }

    // ---------------- клавиши ----------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        if (e.getRepeatCount() == 0) downCode = code;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_STAR:
            case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean act = code == downCode && !e.isCanceled();
        if (code == downCode) downCode = -1;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (act) {
                    setResult(RESULT_CANCELED);
                    finish();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_STAR:
                if (act) {
                    toggleTorch();
                    overlay.torch = torch;
                    overlay.invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (act) focus();
                return true;
            case KeyEvent.KEYCODE_CALL:
                return true;
        }
        return super.onKeyUp(code, e);
    }

    /** Видоискатель поверх превью: затемнение вокруг квадрата, уголки, подсказка, бар софт-клавиш. */
    static final class Overlay extends View {
        final ThemeColors t;
        final float d, sp;
        String hint = "Наведите на QR-код";
        boolean torch;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final Path path = new Path();

        Overlay(Context c, ThemeColors t, float scale) {
            super(c);
            this.t = t;
            d = c.getResources().getDisplayMetrics().density;
            sp = c.getResources().getDisplayMetrics().scaledDensity * scale;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float softH = Math.max(28 * d, 15 * sp * 1.9f);
            float side = Math.min(w - 24 * d, (h - softH) * 0.72f);
            float l = (w - side) / 2, top = (h - softH - side) / 2;
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x99000000);
            c.drawRect(0, 0, w, top, p);
            c.drawRect(0, top + side, w, h - softH, p);
            c.drawRect(0, top, l, top + side, p);
            c.drawRect(l + side, top, w, top + side, p);
            // уголки
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3 * d);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(t.primary);
            float k = side * 0.16f;
            path.reset();
            path.moveTo(l, top + k); path.lineTo(l, top); path.lineTo(l + k, top);
            path.moveTo(l + side - k, top); path.lineTo(l + side, top); path.lineTo(l + side, top + k);
            path.moveTo(l + side, top + side - k); path.lineTo(l + side, top + side); path.lineTo(l + side - k, top + side);
            path.moveTo(l + k, top + side); path.lineTo(l, top + side); path.lineTo(l, top + side - k);
            c.drawPath(path, p);
            // подсказка
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(15 * sp);
            p.setColor(0xFFFFFFFF);
            float tw = p.measureText(hint);
            c.drawText(hint, (w - tw) / 2, top / 2 + 5 * sp, p);
            // бар софт-клавиш
            p.setColor(t.surfaceContainer);
            c.drawRect(0, h - softH, w, h, p);
            p.setColor(t.onSurface);
            float base = h - softH / 2 + 5 * sp;
            String left = torch ? "Свет выкл" : "Свет", right = "Отмена", center = "Фокус";
            c.drawText(left, 10 * d, base, p);
            c.drawText(right, w - 10 * d - p.measureText(right), base, p);
            p.setColor(t.primary);
            c.drawText(center, (w - p.measureText(center)) / 2, base, p);
        }
    }
}
