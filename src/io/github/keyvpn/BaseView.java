package io.github.keyvpn;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.DisplayMetrics;
import android.view.View;

/**
 * Общая отрисовка для экранов KeyVPN: шапка, бар софт-клавиш, выдвижная панель-список,
 * всплывашка и полоса прокрутки. Наследники рисуют только содержимое.
 */
abstract class BaseView extends View {

    /** Выдвижная панель-список (меню, подтверждение, сведения). */
    static final class Sheet {
        String title;
        String[] main = new String[0], value;
        boolean[] adjust;
        int[] ids;
        int sel, top, kind;
        boolean info; // только просмотр: без подсветки строки

        int size() {
            return main.length;
        }
    }

    ThemeColors t;
    String softLeft = "", softCenter = "", softRight = "";
    Sheet sheet;

    final float d, baseSp;
    float sp, fontScale = 1f;
    private String snack;

    final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    final Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
    final Typeface medium = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    final RectF r = new RectF();
    final Path path = new Path();

    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snack = null;
            invalidate();
        }
    };

    BaseView(Context c) {
        super(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        d = dm.density;
        baseSp = dm.scaledDensity;
        sp = baseSp;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
    }

    void setFontScale(float s) {
        fontScale = s;
        sp = baseSp * s;
        invalidate();
    }

    void showSnack(String s) {
        snack = s;
        removeCallbacks(hideSnack);
        postDelayed(hideSnack, 2500);
        invalidate();
    }

    float softH() {
        return Math.max(28 * d, 15 * sp * 1.9f);
    }

    float headH() {
        return Math.max(34 * d, 17 * sp * 2.1f);
    }

    float mid(float cy) {
        return cy - (text.ascent() + text.descent()) / 2;
    }

    void set(Typeface tf, float size, int color) {
        text.setTypeface(tf);
        text.setTextSize(size);
        text.setColor(color);
    }

    void center(Canvas c, String s, float cx, float base) {
        c.drawText(s, cx - text.measureText(s) / 2, base, text);
    }

    String fit(String s, float maxW) {
        if (text.measureText(s) <= maxW) return s;
        while (s.length() > 1 && text.measureText(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    /** Обрезка с начала: «…/DCIM/Camera». */
    String fitStart(String s, float maxW) {
        if (text.measureText(s) <= maxW) return s;
        while (s.length() > 1 && text.measureText("…" + s) > maxW) s = s.substring(1);
        return "…" + s;
    }

    @Override
    protected final void onDraw(Canvas c) {
        if (t == null) return;
        int w = getWidth(), h = getHeight();
        c.drawColor(t.surface);
        drawContent(c, w, h - softH());
        drawOverlay(c, w, h);
        if (sheet != null) {
            fill.setColor(t.scrim);
            c.drawRect(0, 0, w, h, fill);
            drawSheet(c, w, h);
        }
        drawSoftBar(c, w, h);
        if (snack != null) drawSnack(c, w, h);
    }

    abstract void drawContent(Canvas c, int w, float bottom);

    /** Поверх содержимого, но под панелью (прогресс, ввод). */
    void drawOverlay(Canvas c, int w, int h) {
    }

    void drawHeader(Canvas c, int w, String head, String right) {
        float hh = headH();
        float rightW = 0;
        if (right != null && !right.isEmpty()) {
            set(medium, 12 * sp, t.onSecondaryContainer);
            float tw = text.measureText(right);
            float ch = 12 * sp * 2f;
            r.set(w - 10 * d - tw - 20 * d, hh / 2 - ch / 2, w - 10 * d, hh / 2 + ch / 2);
            fill.setColor(t.secondaryContainer);
            c.drawRoundRect(r, ch / 2, ch / 2, fill);
            c.drawText(right, r.left + 10 * d, mid(hh / 2), text);
            rightW = r.width() + 8 * d;
        }
        set(medium, 17 * sp, t.onSurface);
        c.drawText(fit(head, w - 22 * d - rightW), 12 * d, mid(hh / 2), text);
    }

    void drawScrollbar(Canvas c, int w, float top, float bottom, int first, int vis, int n) {
        if (n <= vis) return;
        float trackH = bottom - top - 8 * d;
        float th = Math.max(12 * d, trackH * vis / n);
        float ty = top + 4 * d + (trackH - th) * first / Math.max(1, n - vis);
        fill.setColor(t.outline);
        r.set(w - 4 * d, ty, w - 2 * d, ty + th);
        c.drawRoundRect(r, d, d, fill);
    }

    private void drawSoftBar(Canvas c, int w, int h) {
        float softH = softH(), top = h - softH;
        fill.setColor(sheet != null ? t.surfaceContainerHigh : t.surfaceContainer);
        c.drawRect(0, top, w, h, fill);
        String left = softLeft, center = softCenter, right = softRight;
        if (sheet != null) {
            left = "";
            center = sheet.info ? "OK" : sheet.size() > 0 ? "Выбрать" : "";
            right = "Назад";
        }
        set(medium, 15 * sp, t.onSurface);
        float base = mid(top + softH / 2);
        float side = (w - 20 * d) * 0.36f;
        left = fit(left, side);
        right = fit(right, side);
        c.drawText(left, 10 * d, base, text);
        c.drawText(right, w - 10 * d - text.measureText(right), base, text);
        text.setColor(t.primary);
        center = fit(center, w - 2 * Math.max(text.measureText(left), text.measureText(right)) - 40 * d);
        c.drawText(center, (w - text.measureText(center)) / 2, base, text);
    }

    private void drawSheet(Canvas c, int w, int h) {
        Sheet s = sheet;
        float rowH = 34 * sp / baseSp * d;
        float titleH = 40 * d * fontScale;
        float bottom = h - softH();
        float maxList = h * 0.82f - softH() - titleH;
        int visible = Math.max(1, (int) (maxList / rowH));
        int rows = Math.min(visible, Math.max(1, s.size()));
        if (!s.info) { // в информационной панели листают сам top (↑/↓), выделения нет
            if (s.sel < s.top) s.top = s.sel;
            if (s.sel >= s.top + visible) s.top = s.sel - visible + 1;
        }
        if (s.info) s.top = Math.max(0, Math.min(s.top, s.size() - visible));
        float top = bottom - titleH - rows * rowH - 8 * d;
        float rad = 24 * d;

        fill.setColor(t.surfaceContainerHigh);
        r.set(0, top, w, bottom + rad);
        c.drawRoundRect(r, rad, rad, fill);

        float tb = mid(top + titleH / 2) + 2 * d;
        String pos = s.size() > visible ? ((s.info ? s.top : s.sel) + 1) + "/" + s.size() : null;
        float posW = 0;
        if (pos != null) {
            set(regular, 13 * sp, t.onSurfaceVariant);
            posW = text.measureText(pos) + 8 * d;
            c.drawText(pos, w - 20 * d - text.measureText(pos), tb, text);
        }
        set(medium, 17 * sp, t.onSurface);
        c.drawText(fit(s.title, w - 40 * d - posW), 20 * d, tb, text);
        float y = top + titleH;
        for (int k = s.top; k < Math.min(s.size(), s.top + visible); k++, y += rowH) {
            boolean sel = k == s.sel && !s.info;
            if (sel) {
                fill.setColor(t.primaryContainer);
                r.set(8 * d, y + 2 * d, w - 8 * d, y + rowH - 2 * d);
                c.drawRoundRect(r, (rowH - 4 * d) / 2, (rowH - 4 * d) / 2, fill);
            }
            float left = 20 * d, right = w - 20 * d;
            String val = s.value != null ? s.value[k] : null;
            if (val != null) {
                if (sel && s.adjust != null && s.adjust[k]) val = "‹ " + val + " ›";
                set(regular, 15 * sp, sel ? t.onPrimaryContainer : t.onSurfaceVariant);
                val = s.info ? fitStart(val, (right - left) * 0.62f) : fit(val, (right - left) * 0.62f);
                float vw = text.measureText(val);
                c.drawText(val, right - vw, mid(y + rowH / 2), text);
                right -= vw + 8 * d;
            }
            set(sel ? medium : regular, 16 * sp, sel ? t.onPrimaryContainer : t.onSurface);
            c.drawText(fit(s.main[k], right - left), left, mid(y + rowH / 2), text);
        }
    }

    private void drawSnack(Canvas c, int w, int h) {
        set(regular, 14 * sp, t.surface);
        String s = fit(snack, w - 48 * d);
        float tw = text.measureText(s);
        float ch = 14 * sp * 2.2f;
        float bottom = h - softH() - 8 * d;
        r.set((w - tw) / 2 - 16 * d, bottom - ch, (w + tw) / 2 + 16 * d, bottom);
        fill.setColor(t.onSurface);
        c.drawRoundRect(r, ch / 2, ch / 2, fill);
        c.drawText(s, (w - tw) / 2, mid(r.centerY()), text);
    }
}
