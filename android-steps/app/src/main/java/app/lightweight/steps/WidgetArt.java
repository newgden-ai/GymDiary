package app.lightweight.steps;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

/** Рисует виджет целиком в картинку: 5 оформлений в стиле Light Weight. */
final class WidgetArt {
    private WidgetArt() {}

    static final String[] STYLES = {"ring", "logo", "streak", "week", "bar", "strip"};
    static final String[] NAMES = {"Кольцо", "Логотип наливается", "Серия и неделя", "Неделя", "Число и полоса", "Широкая полоса"};
    /** Фон: 0 — тёмный, 1 — полупрозрачный, 2 — прозрачный (только цифры и линии с тенью). */
    static final String[] BGS = {"Тёмный", "Полупрозрачный", "Прозрачный"};
    private static boolean clear;
    private static final int BG = 0xF20B0C10, LINE = 0xFF2A2A30, TEXT = 0xFFECECEE, DIM = 0xFF8E8C95, CHERRY = 0xFF650E15, RED = 0xFFE3262E;
    private static Bitmap logoCache;

    private static Bitmap logo(Context c) {
        if (logoCache == null) logoCache = BitmapFactory.decodeResource(c.getResources(), R.drawable.lw_logo);
        return logoCache;
    }

    private static Paint text(float size, int color, boolean bold) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setTypeface(Typeface.create(bold ? "sans-serif-condensed" : "sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        if (clear) p.setShadowLayer(Math.max(2f, size * 0.12f), 0, size * 0.04f, 0xCC000000);   // прозрачный фон: читается на любых обоях
        return p;
    }

    private static void drawLogo(Canvas cv, Context c, RectF box, float fill, boolean glow) {
        Bitmap lg = logo(c);
        if (lg == null) return;
        float k = Math.min(box.width() / lg.getWidth(), box.height() / lg.getHeight());
        float w = lg.getWidth() * k, h = lg.getHeight() * k, x = box.centerX() - w / 2, y = box.centerY() - h / 2;
        RectF dst = new RectF(x, y, x + w, y + h);
        if (fill < 1f) {
            Paint gray = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            gray.setColorFilter(new ColorMatrixColorFilter(cm));
            gray.setAlpha(60);
            cv.drawBitmap(lg, null, dst, gray);
        }
        if (fill > 0f) {
            cv.save();
            cv.clipRect(dst.left, dst.bottom - dst.height() * Math.min(1f, fill), dst.right, dst.bottom);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            if (glow) p.setShadowLayer(dst.height() * 0.12f, 0, 0, 0xCCE3262E);
            cv.drawBitmap(lg, null, dst, p);
            cv.restore();
        }
    }

    /** @param week шаги за 7 дней, последний — сегодня; @param trained дни с тренировкой (может быть null) */
    static Bitmap draw(Context c, String style, int w, int h, int steps, int goal, int[] week) { return draw(c, style, w, h, steps, goal, week, 0, 0); }

    static Bitmap draw(Context c, String style, int w, int h, int steps, int goal, int[] week, int bgMode, int streak) {
        Bitmap bmp = Bitmap.createBitmap(Math.max(w, 40), Math.max(h, 40), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        float W = bmp.getWidth(), H = bmp.getHeight(), u = Math.min(W, H) / 100f, r = 11 * u;
        goal = Math.max(1, goal);
        float pct = Math.min(1f, steps / (float) goal);
        boolean done = steps >= goal;
        clear = bgMode == 2;
        if (bgMode != 2) {
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(bgMode == 1 ? 0x8C0B0C10 : BG);
            cv.drawRoundRect(new RectF(0, 0, W, H), r, r, bg);
            // мягкое красное свечение снизу — «наливается» вместе с прогрессом
            Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
            glow.setShader(new android.graphics.RadialGradient(W / 2, H * 1.05f, Math.max(W, H) * 0.75f, (((int) (0x55 * Math.max(0.25f, pct))) << 24) | 0xE3262E, 0x00E3262E, Shader.TileMode.CLAMP));
            cv.drawRoundRect(new RectF(0, 0, W, H), r, r, glow);
            Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
            border.setStyle(Paint.Style.STROKE);
            border.setStrokeWidth(Math.max(1f, u * 0.6f));
            border.setColor(done ? 0x99E3262E : bgMode == 1 ? 0x40FFFFFF : LINE);
            cv.drawRoundRect(new RectF(1, 1, W - 1, H - 1), r, r, border);
        }
        String num = StepStore.fmt(steps), of = "из " + StepStore.fmt(goal);
        Paint grad = new Paint(Paint.ANTI_ALIAS_FLAG);

        switch (style) {
            case "bar": {
                drawLogo(cv, c, new RectF(9 * u, 8 * u, 30 * u, 22 * u), 1f, false);
                cv.drawText("шаги сегодня", 34 * u, 18 * u, text(8 * u, DIM, false));
                cv.drawText(num, 9 * u, 52 * u, text(24 * u, TEXT, true));
                cv.drawText(done ? "цель выполнена" : of + " · ещё " + StepStore.fmt(goal - steps), 9 * u, 66 * u, text(8 * u, DIM, false));
                bar(cv, 9 * u, 78 * u, W - 9 * u, 84 * u, pct);
                break;
            }
            case "week": {
                drawLogo(cv, c, new RectF(9 * u, 7 * u, 30 * u, 20 * u), 1f, false);
                Paint pc = text(8 * u, DIM, false);
                pc.setTextAlign(Paint.Align.RIGHT);
                cv.drawText(Math.round(pct * 100) + "%", W - 9 * u, 17 * u, pc);
                cv.drawText(num, 9 * u, 42 * u, text(20 * u, TEXT, true));
                int n = week == null ? 0 : week.length, mx = goal;
                for (int i = 0; i < n; i++) mx = Math.max(mx, week[i]);
                float left = 9 * u, right = W - 9 * u, top = 52 * u, bot = H - 14 * u, step = (right - left) / 7f, bw = step * 0.62f;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                String[] dn = weekdayLetters();
                Paint lp = text(6.5f * u, DIM, false);
                lp.setTextAlign(Paint.Align.CENTER);
                for (int i = 0; i < 7; i++) {
                    int v = i < n ? week[i] : 0;
                    float x = left + i * step + (step - bw) / 2, bh = Math.max(2 * u, (bot - top) * v / (float) mx);
                    p.setColor(i == 6 ? TEXT : v >= goal ? 0xFFB3202A : clear ? 0x55FFFFFF : 0xFF3A3A42);
                    cv.drawRoundRect(new RectF(x, bot - bh, x + bw, bot), 2.5f * u, 2.5f * u, p);
                    cv.drawText(dn[i], x + bw / 2, H - 5 * u, lp);
                }
                break;
            }
            case "streak": {
                // огонь серии + 7 точек недели + шаги сегодня
                drawLogo(cv, c, new RectF(9 * u, 7 * u, 30 * u, 20 * u), 1f, false);
                Paint pc = text(8 * u, done ? RED : DIM, done);
                pc.setTextAlign(Paint.Align.RIGHT);
                cv.drawText(done ? "цель ✓" : Math.round(pct * 100) + "%", W - 9 * u, 17 * u, pc);
                flame(cv, 9 * u, 27 * u, 22 * u, streak > 0);
                cv.drawText(String.valueOf(streak), 34 * u, 48 * u, text(26 * u, streak > 0 ? TEXT : DIM, true));
                Paint sl = text(7.5f * u, DIM, false);
                cv.drawText(streak == 1 ? "день подряд" : (streak % 10 >= 2 && streak % 10 <= 4 && (streak % 100 < 12 || streak % 100 > 14)) ? "дня подряд" : "дней подряд", 34 * u, 58 * u, sl);
                String[] dn = weekdayLetters();
                Paint lp = text(6.5f * u, DIM, false);
                lp.setTextAlign(Paint.Align.CENTER);
                float left = 9 * u, step = (W - 18 * u) / 7f, cy = H - 22 * u, rr = Math.min(step * 0.34f, 5.5f * u);
                Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
                for (int i = 0; i < 7; i++) {
                    int v = week != null && i < week.length ? week[i] : 0;
                    float cx = left + step * i + step / 2;
                    boolean met = v >= goal;
                    dot.setStyle(met ? Paint.Style.FILL : Paint.Style.STROKE);
                    dot.setStrokeWidth(1.2f * u);
                    dot.setColor(met ? RED : i == 6 ? TEXT : 0xFF4A4A52);
                    if (met) dot.setShadowLayer(rr * 0.8f, 0, 0, 0x88E3262E); else dot.clearShadowLayer();
                    cv.drawCircle(cx, cy, rr, dot);
                    if (!met && i == 6 && pct > 0) {   // сегодня: дуга прогресса
                        Paint a = new Paint(Paint.ANTI_ALIAS_FLAG);
                        a.setStyle(Paint.Style.STROKE); a.setStrokeWidth(1.6f * u); a.setColor(RED); a.setStrokeCap(Paint.Cap.ROUND);
                        cv.drawArc(new RectF(cx - rr, cy - rr, cx + rr, cy + rr), -90, 360 * pct, false, a);
                    }
                    cv.drawText(dn[i], cx, H - 7 * u, lp);
                }
                break;
            }
            case "strip": {
                float lh = H * 0.62f;
                drawLogo(cv, c, new RectF(5 * u, (H - lh) / 2, 5 * u + lh * 1.3f, (H + lh) / 2), 1f, false);
                float x0 = 5 * u + lh * 1.3f + 4 * u, xr = W - 6 * u;
                Paint big = text(H * 0.34f, TEXT, true);
                cv.drawText(num, x0, H * 0.48f, big);
                float nw = big.measureText(num);
                cv.drawText("/ " + StepStore.fmt(goal), x0 + nw + 2 * u, H * 0.48f, text(H * 0.13f, DIM, false));
                Paint pc = text(H * 0.13f, DIM, false);
                pc.setTextAlign(Paint.Align.RIGHT);
                cv.drawText(Math.round(pct * 100) + "%", xr, H * 0.48f, pc);
                bar(cv, x0, H * 0.62f, xr, H * 0.62f + H * 0.09f, pct);
                break;
            }
            case "logo": {
                drawLogo(cv, c, new RectF(10 * u, 10 * u, W - 10 * u, H * 0.68f), pct, done);
                Paint big = text(15 * u, TEXT, true);
                Paint sm = text(8 * u, done ? RED : DIM, !done ? false : true);
                String tail = done ? "  цель ✓" : " / " + StepStore.fmt(goal);
                float tw = big.measureText(num) + sm.measureText(tail);
                float x = (W - tw) / 2;
                cv.drawText(num, x, H - 12 * u, big);
                cv.drawText(tail, x + big.measureText(num), H - 12 * u, sm);
                break;
            }
            default: { // ring
                float cx = W / 2, cy = H / 2, rad = Math.min(W, H) / 2 - 12 * u, sw = 8.5f * u;
                Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
                track.setStyle(Paint.Style.STROKE);
                track.setStrokeWidth(sw);
                track.setColor(clear ? 0x40FFFFFF : LINE);
                RectF arc = new RectF(cx - rad, cy - rad, cx + rad, cy + rad);
                cv.drawArc(arc, 0, 360, false, track);
                grad.setStyle(Paint.Style.STROKE);
                grad.setStrokeWidth(sw);
                grad.setStrokeCap(Paint.Cap.ROUND);
                grad.setShader(new LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad, RED, CHERRY, Shader.TileMode.CLAMP));
                if (pct > 0) {
                    grad.setShadowLayer(sw * (done ? 1.1f : 0.6f), 0, 0, done ? 0xCCE3262E : 0x77E3262E);
                    cv.drawArc(arc, -90, 360 * pct, false, grad);
                    // светлая точка на конце дуги
                    double a = Math.toRadians(-90 + 360 * pct);
                    Paint tip = new Paint(Paint.ANTI_ALIAS_FLAG);
                    tip.setColor(0xFFFFE3E0);
                    cv.drawCircle(cx + (float) Math.cos(a) * rad, cy + (float) Math.sin(a) * rad, sw * 0.22f, tip);
                }
                drawLogo(cv, c, new RectF(cx - rad * 0.42f, cy - rad * 0.68f, cx + rad * 0.42f, cy - rad * 0.22f), 1f, false);
                Paint big = text(rad * 0.42f, TEXT, true);
                big.setTextAlign(Paint.Align.CENTER);
                cv.drawText(num, cx, cy + rad * 0.2f, big);
                Paint sm = text(rad * 0.17f, done ? RED : DIM, false);
                sm.setTextAlign(Paint.Align.CENTER);
                cv.drawText(done ? "цель ✓" : of, cx, cy + rad * 0.46f, sm);
            }
        }
        return bmp;
    }

    /** Панель «Неделя» на главном экране приложения: серия слева, 7 столбиков с линией цели справа. */
    static Bitmap weekPanel(Context c, int w, int h, int[] week, int goal, int streak) {
        clear = false;
        Bitmap bmp = Bitmap.createBitmap(Math.max(w, 40), Math.max(h, 40), Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        float W = bmp.getWidth(), H = bmp.getHeight(), u = H / 100f;
        goal = Math.max(1, goal);
        float fx = 0, fs = 34 * u;
        flame(cv, fx + 4 * u, 8 * u, fs, streak > 0);
        Paint big = text(30 * u, streak > 0 ? TEXT : DIM, true);
        cv.drawText(String.valueOf(streak), fx + fs + 10 * u, 36 * u, big);
        Paint sl = text(10 * u, DIM, false);
        cv.drawText("серия, дней", fx + 4 * u, 62 * u, sl);
        int met = 0; long sum = 0;
        for (int v : week) { if (v >= goal) met++; sum += v; }
        Paint mt = text(11 * u, met >= 5 ? RED : TEXT, true);
        cv.drawText(met + " из 7", fx + 4 * u, 80 * u, mt);
        cv.drawText("дней с целью", fx + 4 * u, 93 * u, sl);
        float left = W * 0.36f, right = W, top = 6 * u, bot = H - 16 * u;
        int mx = goal;
        for (int v : week) mx = Math.max(mx, v);
        mx = (int) (mx * 1.08f);
        float step = (right - left) / 7f, bw = step * 0.58f;
        // линия цели
        float gy = bot - (bot - top) * goal / (float) mx;
        Paint gl = new Paint(Paint.ANTI_ALIAS_FLAG);
        gl.setColor(0x66E3262E); gl.setStrokeWidth(Math.max(1f, u * 0.8f));
        gl.setPathEffect(new android.graphics.DashPathEffect(new float[]{3 * u, 3 * u}, 0));
        cv.drawLine(left, gy, right, gy, gl);
        String[] dn = weekdayLetters();
        Paint lp = text(9 * u, DIM, false);
        lp.setTextAlign(Paint.Align.CENTER);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        for (int i = 0; i < 7; i++) {
            int v = i < week.length ? week[i] : 0;
            float x = left + i * step + (step - bw) / 2, bh = Math.max(2 * u, (bot - top) * v / (float) mx);
            if (v >= goal) p.setShader(new LinearGradient(0, bot - bh, 0, bot, RED, CHERRY, Shader.TileMode.CLAMP));
            else { p.setShader(null); p.setColor(i == 6 ? 0xFF8E8C95 : 0xFF3A3A42); }
            cv.drawRoundRect(new RectF(x, bot - bh, x + bw, bot), 3 * u, 3 * u, p);
            lp.setColor(i == 6 ? TEXT : DIM);
            cv.drawText(dn[i], x + bw / 2, H - 3 * u, lp);
        }
        return bmp;
    }

    /** Огонёк серии (рисуем сами, без эмодзи — одинаково на всех телефонах). */
    private static void flame(Canvas cv, float x, float y, float s, boolean on) {
        android.graphics.Path f = new android.graphics.Path();
        f.moveTo(x + s * 0.5f, y);
        f.cubicTo(x + s * 0.62f, y + s * 0.28f, x + s * 0.95f, y + s * 0.42f, x + s * 0.92f, y + s * 0.7f);
        f.cubicTo(x + s * 0.9f, y + s * 0.92f, x + s * 0.72f, y + s, x + s * 0.5f, y + s);
        f.cubicTo(x + s * 0.24f, y + s, x + s * 0.08f, y + s * 0.88f, x + s * 0.08f, y + s * 0.66f);
        f.cubicTo(x + s * 0.08f, y + s * 0.46f, x + s * 0.22f, y + s * 0.36f, x + s * 0.3f, y + s * 0.22f);
        f.cubicTo(x + s * 0.34f, y + s * 0.36f, x + s * 0.4f, y + s * 0.42f, x + s * 0.46f, y + s * 0.44f);
        f.cubicTo(x + s * 0.44f, y + s * 0.28f, x + s * 0.46f, y + s * 0.12f, x + s * 0.5f, y);
        f.close();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (on) {
            p.setShader(new LinearGradient(x, y, x, y + s, 0xFFFF8A3D, RED, Shader.TileMode.CLAMP));
            p.setShadowLayer(s * 0.25f, 0, 0, 0x99E3262E);
        } else p.setColor(0xFF3A3A42);
        cv.drawPath(f, p);
        android.graphics.Path in = new android.graphics.Path();
        in.addOval(new RectF(x + s * 0.34f, y + s * 0.58f, x + s * 0.66f, y + s * 0.94f), android.graphics.Path.Direction.CW);
        Paint ip = new Paint(Paint.ANTI_ALIAS_FLAG);
        ip.setColor(on ? 0xFFFFD27A : 0xFF2A2A30);
        cv.drawPath(in, ip);
    }

    private static void bar(Canvas cv, float l, float t, float r, float b, float pct) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(clear ? 0x40FFFFFF : LINE);
        float rr = (b - t) / 2;
        cv.drawRoundRect(new RectF(l, t, r, b), rr, rr, p);
        if (pct <= 0) return;
        Paint g = new Paint(Paint.ANTI_ALIAS_FLAG);
        float x = l + (r - l) * pct;
        g.setShader(new LinearGradient(l, 0, Math.max(x, l + 1), 0, CHERRY, RED, Shader.TileMode.CLAMP));
        cv.drawRoundRect(new RectF(l, t, Math.max(x, l + (b - t)), b), rr, rr, g);
    }

    /** Буквы дней недели для последних 7 дней (последняя — сегодня). */
    private static String[] weekdayLetters() {
        String[] L = {"В", "П", "В", "С", "Ч", "П", "С"};   // Calendar.SUNDAY = 1
        java.util.Calendar cal = java.util.Calendar.getInstance();
        String[] out = new String[7];
        for (int i = 6; i >= 0; i--) {
            out[i] = L[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1];
            cal.add(java.util.Calendar.DAY_OF_MONTH, -1);
        }
        return out;
    }
}
