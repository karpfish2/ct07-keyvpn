package io.github.keyvpn;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;

/** Главный экран: кнопка питания, состояние, выбранный сервер, время и трафик. */
final class MainView extends BaseView {
    int state = XrayService.OFF;
    String server, summary, error, delay;
    boolean delayBad;
    int index, count;
    long since, up, down;

    MainView(Context c) {
        super(c);
    }

    @Override
    void drawContent(Canvas c, int w, float bottom) {
        drawHeader(c, w, "KeyVPN", count > 0 ? (index + 1) + "/" + count : null);
        float top = headH();
        float avail = bottom - top;

        // кнопка питания
        float r = Math.min(w * 0.2f, avail * 0.17f);
        float cx = w / 2f, cy = top + r + 10 * d;
        boolean on = state == XrayService.ON, busy = state == XrayService.CONNECTING;
        fill.setColor(on ? t.primary : busy ? t.secondaryContainer : t.surfaceContainerHigh);
        c.drawCircle(cx, cy, r, fill);
        if (busy) { // бегущая дуга
            stroke.setColor(t.primary);
            stroke.setStrokeWidth(3 * d);
            float a = (SystemClock.uptimeMillis() % 1200) * 360f / 1200f;
            this.r.set(cx - r + 2 * d, cy - r + 2 * d, cx + r - 2 * d, cy + r - 2 * d);
            c.drawArc(this.r, a, 90, false, stroke);
            postInvalidateDelayed(50);
        }
        int glyph = on ? t.onPrimary : busy ? t.onSecondaryContainer : t.onSurfaceVariant;
        stroke.setColor(glyph);
        stroke.setStrokeWidth(Math.max(2 * d, r * 0.11f));
        float gr = r * 0.42f;
        this.r.set(cx - gr, cy - gr, cx + gr, cy + gr);
        c.drawArc(this.r, -60, 300, false, stroke);
        c.drawLine(cx, cy - gr * 1.25f, cx, cy - gr * 0.15f, stroke);

        float y = cy + r + 22 * d * fontScale;
        String st = on ? "Подключено" : busy ? "Подключение…" : "Отключено";
        set(medium, 19 * sp, on ? t.primary : t.onSurface);
        center(c, st, cx, y);

        if (count == 0) {
            y += 26 * sp;
            set(regular, 14 * sp, t.onSurfaceVariant);
            center(c, "Нет серверов", cx, y);
            y += 20 * sp;
            center(c, fit("Зелёная — сканировать QR", w - 16 * d), cx, y);
            return;
        }

        // карточка сервера
        float cardTop = y + 10 * d;
        float cardH = 15 * sp * 3.1f;
        this.r.set(10 * d, cardTop, w - 10 * d, cardTop + cardH);
        fill.setColor(t.surfaceContainer);
        c.drawRoundRect(this.r, 14 * d, 14 * d, fill);
        float inner = w - 20 * d - 36 * d;
        set(medium, 16 * sp, t.onSurface);
        center(c, fit(server == null ? "" : server, inner), cx, cardTop + cardH * 0.42f);
        set(regular, 13 * sp, t.onSurfaceVariant);
        center(c, fit(summary == null ? "" : summary, inner), cx, cardTop + cardH * 0.80f);
        if (count > 1) {
            set(medium, 18 * sp, t.primary);
            c.drawText("‹", 16 * d, mid(cardTop + cardH / 2), text);
            c.drawText("›", w - 16 * d - text.measureText("›"), mid(cardTop + cardH / 2), text);
        }

        y = cardTop + cardH + 20 * sp;
        if (on) {
            set(regular, 14 * sp, t.onSurface);
            String line = Store.duration(SystemClock.elapsedRealtime() - since)
                    + "   ↑ " + Store.bytes(up) + "   ↓ " + Store.bytes(down);
            center(c, fit(line, w - 12 * d), cx, y);
            if (delay != null) {
                y += 19 * sp;
                set(regular, 13 * sp, delayBad ? t.error : t.onSurfaceVariant);
                center(c, fit(delay, w - 12 * d), cx, y);
            }
        } else if (error != null && !busy) {
            set(regular, 13 * sp, t.error);
            text.setTextAlign(Paint.Align.LEFT);
            // ошибка ядра бывает длинной: до трёх строк
            String e = error;
            for (int line = 0; line < 3 && !e.isEmpty() && y < bottom - 4 * d; line++) {
                int n = text.breakText(e, true, w - 20 * d, null);
                String part = line == 2 && n < e.length() ? fit(e, w - 20 * d) : e.substring(0, n);
                center(c, part, cx, y);
                e = e.substring(Math.min(n, e.length())).trim();
                y += 17 * sp;
            }
        }
    }
}
