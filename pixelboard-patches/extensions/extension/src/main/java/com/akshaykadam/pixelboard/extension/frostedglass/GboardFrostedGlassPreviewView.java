package com.akshaykadam.pixelboard.extension.frostedglass;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * BOS 1.5.27: live miniature of the frosted keyboard panel for the
 * Frosted Glass settings screen. The settings page is full-screen, so
 * the real keyboard is not visible while dragging the sliders; this
 * preview redraws on every slider movement with the same formulas as
 * the runtime chrome: flat fill density from blur strength, the
 * approved bottom density gradient to the measured navigation-bar
 * colour (light 237,237,247 / dark 23,26,31, held from the spacebar
 * row), the Blur lift frost veil (plateau, then smoothstep dissolve),
 * custom panel transparency over a sample chat backdrop, and custom
 * key transparency on the keycaps. It is a miniature, not the real
 * compositor blur: backdrop softness is simulated by fading the
 * sample content as blur strength rises.
 */
public final class GboardFrostedGlassPreviewView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int blurStrength = GboardFrostedGlassSettings.DEFAULT_BLUR_STRENGTH;
    private int blurLift = GboardFrostedGlassSettings.DEFAULT_BLUR_LIFT;
    /** Panel transparency 0-100, or -1 when the theme drives it. */
    private int transparency = -1;
    /** Key transparency 0-100, or -1 when the theme drives it. */
    private int keyTransparency = -1;

    public GboardFrostedGlassPreviewView(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        setMinimumHeight(Math.round(196f * density));
        textPaint.setTextAlign(Paint.Align.CENTER);
    }

    public void setBlurStrength(int value) {
        blurStrength = clamp(value);
        invalidate();
    }

    public void setBlurLift(int value) {
        blurLift = clamp(value);
        invalidate();
    }

    public void setTransparency(int value) {
        transparency = value < 0 ? -1 : clamp(value);
        invalidate();
    }

    public void setKeyTransparency(int value) {
        keyTransparency = value < 0 ? -1 : clamp(value);
        invalidate();
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(100, value));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        float density = getResources().getDisplayMetrics().density;
        int height = Math.round(196f * density);
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        boolean dark = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        float radius = 18f * density;
        rect.set(0, 0, width, height);
        int saved = canvas.save();
        try {
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW);
            canvas.clipPath(clip);
            drawBackdrop(canvas, width, height, density, dark);
            drawPanel(canvas, width, height, density, dark);
            drawKeys(canvas, width, height, density, dark);
        } finally {
            canvas.restoreToCount(saved);
        }
        // Thin frame so the miniature reads as one window.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, density));
        paint.setShader(null);
        paint.setColor(dark ? Color.argb(70, 255, 255, 255)
                : Color.argb(50, 30, 40, 60));
        rect.inset(density / 2f, density / 2f);
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Sample chat behind the glass; fades as blur strength rises. */
    private void drawBackdrop(Canvas canvas, int width, int height,
            float density, boolean dark) {
        paint.setShader(new LinearGradient(0, 0, width, height,
                dark ? new int[]{Color.rgb(24, 34, 44), Color.rgb(16, 24, 34)}
                     : new int[]{Color.rgb(196, 222, 205), Color.rgb(168, 205, 190)},
                null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, width, height, paint);
        paint.setShader(null);
        // Backdrop detail: chat bubbles and text lines. Stronger blur
        // washes them out toward the base colour.
        int detailAlpha = Math.round(230f * (1f - blurStrength / 100f * 0.82f));
        float bubbleW = width * 0.52f;
        float bubbleH = 26f * density;
        for (int i = 0; i < 5; i++) {
            float top = (10f + i * 38f) * density;
            float left = i % 2 == 0 ? 12f * density : width - bubbleW - 12f * density;
            paint.setColor(dark ? Color.argb(detailAlpha, 52, 72, 92)
                    : Color.argb(detailAlpha, 255, 255, 255));
            rect.set(left, top, left + bubbleW, top + bubbleH);
            canvas.drawRoundRect(rect, 10f * density, 10f * density, paint);
            paint.setColor(dark ? Color.argb(detailAlpha, 170, 190, 210)
                    : Color.argb(detailAlpha, 90, 120, 105));
            for (int line = 0; line < 2; line++) {
                float y = top + (9f + line * 9f) * density;
                rect.set(left + 10f * density, y,
                        left + bubbleW * (line == 0 ? 0.82f : 0.58f),
                        y + 4f * density);
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint);
            }
        }
    }

    /** Panel fill: custom alpha base, chrome gradient, Blur lift veil. */
    private void drawPanel(Canvas canvas, int width, int height,
            float density, boolean dark) {
        float panelTop = height * 0.16f;
        // Root layer at the combined custom alpha (panelAlpha in the
        // runtime); theme mode approximates a mostly opaque panel.
        int customAlpha = transparency < 0 ? 210
                : Math.round((100 - transparency) * 255f / 100f);
        int rootAlpha = 255 - Math.round((255 - customAlpha) * (255 - customAlpha) / 255f);
        paint.setShader(null);
        paint.setColor(dark ? Color.argb(rootAlpha, 30, 36, 44)
                : Color.argb(rootAlpha, 242, 244, 248));
        canvas.drawRect(0, panelTop, width, height, paint);

        // Chrome flat gradient, same anchors/colours as the runtime:
        // flat density to the F-row middle (52%), smoothstep to full
        // measured bar colour at the spacebar row (93%), held below.
        int fillAlpha = (dark ? 64 : 84) + Math.round(blurStrength * 0.55f);
        int topR = dark ? 34 : 246, topG = dark ? 48 : 249, topB = dark ? 64 : 252;
        int botR = dark ? 23 : 237, botG = dark ? 26 : 237, botB = dark ? 31 : 247;
        int samples = 24;
        int[] colors = new int[samples + 2];
        float[] stops = new float[samples + 2];
        colors[0] = Color.argb(fillAlpha, topR, topG, topB);
        stops[0] = 0f;
        for (int i = 0; i < samples; i++) {
            float t = i / (float) (samples - 1);
            float s = t * t * (3f - 2f * t);
            colors[i + 1] = Color.argb(
                    Math.round(fillAlpha + (255 - fillAlpha) * s),
                    Math.round(topR + (botR - topR) * s),
                    Math.round(topG + (botG - topG) * s),
                    Math.round(topB + (botB - topB) * s));
            stops[i + 1] = 0.52f + (0.93f - 0.52f) * t;
        }
        colors[samples + 1] = Color.argb(255, botR, botG, botB);
        stops[samples + 1] = 1f;
        paint.setShader(new LinearGradient(0, panelTop, 0, height,
                colors, stops, Shader.TileMode.CLAMP));
        canvas.drawRect(0, panelTop, width, height, paint);
        paint.setShader(null);

        // Blur lift veil: same plateau/dissolve as the runtime. 0 = none.
        if (blurLift > 0) {
            int topAlpha = Math.round(blurLift * 0.72f);
            if (topAlpha > 0) {
                float liftFraction = blurLift / 100f;
                float plateau = 0.30f + 0.18f * liftFraction;
                float dissolveEnd = plateau + 0.37f;
                float panelHeight = height - panelTop;
                float veilBottom = panelTop + panelHeight * dissolveEnd;
                // BOS 1.5.28: frost front rises bottom-up with the
                // slider (same as runtime drawBlurLiftVeil).
                float front = plateau * (1f - liftFraction);
                float veilTop = panelTop + panelHeight * front;
                int r = dark ? 58 : 255, g = dark ? 76 : 255, b = dark ? 96 : 255;
                int[] veilColors = new int[samples];
                float[] veilStops = new float[samples];
                for (int i = 0; i < samples; i++) {
                    float t = i / (float) (samples - 1);
                    float y = front + t * (dissolveEnd - front);
                    float a = 1f;
                    if (y < front + 0.08f) {
                        float u = Math.max(0f, (y - front) / 0.08f);
                        a = u * u * (3f - 2f * u);
                    }
                    if (y > plateau) {
                        float u = (y - plateau) / (dissolveEnd - plateau);
                        a *= 1f - u * u * (3f - 2f * u);
                    }
                    veilColors[i] = Color.argb(Math.round(topAlpha * a), r, g, b);
                    veilStops[i] = t;
                }
                paint.setShader(new LinearGradient(0, veilTop, 0, veilBottom,
                        veilColors, veilStops, Shader.TileMode.CLAMP));
                canvas.drawRect(0, veilTop, width, veilBottom, paint);
                paint.setShader(null);
            }
        }
    }

    private void drawKeys(Canvas canvas, int width, int height,
            float density, boolean dark) {
        float panelTop = height * 0.16f;
        float panelHeight = height - panelTop;
        int keyAlpha = keyTransparency < 0 ? 255
                : Math.round((100 - keyTransparency) * 255f / 100f);
        // Toolbar strip dots above the first row.
        paint.setShader(null);
        paint.setColor(dark ? Color.argb(200, 220, 228, 238)
                : Color.argb(200, 70, 82, 96));
        for (int i = 0; i < 5; i++) {
            float cx = width * (0.10f + i * 0.20f);
            canvas.drawCircle(cx, panelTop + panelHeight * 0.07f,
                    3.2f * density, paint);
        }
        String[] rows = {"QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"};
        float rowTop = panelTop + panelHeight * 0.14f;
        float rowHeight = panelHeight * 0.185f;
        float gap = 4f * density;
        textPaint.setTextSize(11f * density);
        for (int row = 0; row < rows.length; row++) {
            String letters = rows[row];
            float inset = row == 1 ? width * 0.045f : row == 2 ? width * 0.13f : gap;
            float keyWidth = (width - inset * 2 - gap * (letters.length() - 1))
                    / letters.length();
            float top = rowTop + row * (rowHeight + gap);
            for (int i = 0; i < letters.length(); i++) {
                float left = inset + i * (keyWidth + gap);
                paint.setColor(dark ? Color.argb(keyAlpha, 58, 66, 78)
                        : Color.argb(keyAlpha, 255, 255, 255));
                rect.set(left, top, left + keyWidth, top + rowHeight);
                canvas.drawRoundRect(rect, 6f * density, 6f * density, paint);
                textPaint.setColor(dark ? Color.argb(235, 235, 240, 246)
                        : Color.argb(235, 40, 48, 58));
                canvas.drawText(String.valueOf(letters.charAt(i)),
                        left + keyWidth / 2f,
                        top + rowHeight / 2f + 4f * density, textPaint);
            }
        }
        // Spacebar row.
        float top = rowTop + 3 * (rowHeight + gap);
        paint.setColor(dark ? Color.argb(keyAlpha, 58, 66, 78)
                : Color.argb(keyAlpha, 255, 255, 255));
        rect.set(width * 0.24f, top, width * 0.76f, top + rowHeight);
        canvas.drawRoundRect(rect, 6f * density, 6f * density, paint);
        textPaint.setColor(dark ? Color.argb(200, 220, 228, 238)
                : Color.argb(200, 90, 100, 112));
        canvas.drawText("English", width / 2f,
                top + rowHeight / 2f + 4f * density, textPaint);
    }
}
