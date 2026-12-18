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
 * row), the zoned frost profile,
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
    private boolean zonedFrost = GboardFrostedGlassSettings.DEFAULT_ZONED_FROST;
    private int frostStyle;
    /** Panel transparency 0-100, or -1 when the theme drives it. */
    private int transparency = -1;
    /** Key transparency 0-100, or -1 when the theme drives it. */
    private int keyTransparency = -1;
    private boolean frostedKeys = GboardFrostedGlassSettings.DEFAULT_FROSTED_KEYS;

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

    public void setZonedFrost(boolean value) {
        zonedFrost = value;
        invalidate();
    }

    public void setFrostStyle(int value) {
        frostStyle = value == 1 ? 1 : 0;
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

    public void setFrostedKeys(boolean value) {
        frostedKeys = value;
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

    /** Panel fill: custom alpha base, chrome gradient, zoned frost. */
    private void drawPanel(Canvas canvas, int width, int height,
            float density, boolean dark) {
        float panelTop = height * 0.16f;
        // Root layer at the combined custom alpha (panelAlpha in the
        // runtime); theme mode approximates a mostly opaque panel.
        int customAlpha = transparency < 0 ? 210
                : Math.round((100 - transparency) * 255f / 100f);
        int rootAlpha = 255 - Math.round((255 - customAlpha) * (255 - customAlpha) / 255f);
        // BOS 1.5.34: approved stack restored - theme layer under
        // the chrome fill, toggle on or off (runtime does the same).
        paint.setShader(null);
        paint.setColor(dark ? Color.argb(rootAlpha, 30, 36, 44)
                : Color.argb(rootAlpha, 242, 244, 248));
        canvas.drawRect(0, panelTop, width, height, paint);

        // Chrome flat gradient, same anchors/colours as the runtime:
        // flat density to the F-row middle (52%), smoothstep to full
        // measured bar colour at the spacebar row (93%), held below.
        int fillAlpha = (dark ? 64 : 84) + Math.round(blurStrength * 0.55f);
        // BOS 1.5.42: dark-only Raised-frost top floor 190, as runtime
        // (light floor removed - it frosted the light panel to the
        // end; reference top is the natural slider value).
        if (zonedFrost && dark) fillAlpha = Math.max(fillAlpha, 190);
        int topR = dark ? 34 : 246, topG = dark ? 48 : 249, topB = dark ? 64 : 252;
        int botR = dark ? 23 : 237, botG = dark ? 26 : 237, botB = dark ? 31 : 247;
        // BOS 1.5.34 raised frost: approved flat top down to the
        // A-row top (42%), frost raised to the middle of the A
        // letter (51.5%), then one smooth transition to solid bar
        // colour at 93%. Toggle off = approved gradient anchors.
        // BOS 1.5.39: same final-zone anchors as runtime
        // (solid bar colour to mid-spacebar 0.902, matte glass
        // dissipating to mid-Phi/A 0.515, reference top above).
        float[] anchorY = !zonedFrost
                ? new float[]{0f, 0.52f, 0.93f, 1f}
                : frostStyle == 1
                ? new float[]{0f, 0.06f, 0.12f, 0.20f, 0.32f, 0.42f, 1f}
                : new float[]{0f, 0.20f, 0.32f, 0.42f, 0.515f, 0.611f, 1f};
        // BOS 1.5.35: same strengthened anchors as runtime
        // (s=0.88 at mid-A; 0.35 was invisible over the theme layer).
        float[] anchorS = !zonedFrost
                ? new float[]{0f, 0f, 1f, 1f}
                : frostStyle == 1
                ? new float[]{0f, 0.10f, 0.45f, 0.82f, 0.96f, 1f, 1f}
                : new float[]{0f, 0.04f, 0.38f, 0.82f, 0.96f, 1f, 1f};
        int samples = 48;
        int[] colors = new int[samples];
        float[] stops = new float[samples];
        for (int i = 0; i < samples; i++) {
            float y = i / (float) (samples - 1);
            float s = 0f;
            for (int a = 1; a < anchorY.length; a++) {
                if (y <= anchorY[a]) {
                    float span = anchorY[a] - anchorY[a - 1];
                    float tt = span <= 0f ? 1f : (y - anchorY[a - 1]) / span;
                    float smooth = tt * tt * (3f - 2f * tt);
                    s = anchorS[a - 1] + (anchorS[a] - anchorS[a - 1]) * smooth;
                    break;
                }
                s = anchorS[a];
            }
            float baseAlpha = fillAlpha;
            colors[i] = Color.argb(
                    Math.round(baseAlpha + (255 - baseAlpha) * s),
                    Math.round(topR + (botR - topR) * s),
                    Math.round(topG + (botG - topG) * s),
                    Math.round(topB + (botB - topB) * s));
            stops[i] = y;
        }
        paint.setShader(new LinearGradient(0, panelTop, 0, height,
                colors, stops, Shader.TileMode.CLAMP));
        canvas.drawRect(0, panelTop, width, height, paint);
        paint.setShader(null);
        // BOS 1.5.34: panel outline always present, as in runtime.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(0.8f * density);
        // BOS 1.5.45: dark preview outline fades after the bend, as runtime.
        if (dark) {
            paint.setShader(new LinearGradient(0, panelTop, 0, height,
                    new int[]{Color.argb(120, 255, 255, 255),
                            Color.argb(50, 255, 255, 255),
                            Color.argb(0, 255, 255, 255),
                            Color.argb(0, 255, 255, 255)},
                    new float[]{0f, 0.22f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        } else {
            paint.setColor(Color.argb(100, 118, 128, 142));
        }
        // BOS 1.5.36: outline without the bottom segment (runtime
        // clips it too) - no strip line above the bottom bar.
        android.graphics.Path outline = new android.graphics.Path();
        outline.moveTo(0.4f * density, height);
        outline.lineTo(0.4f * density, panelTop + 0.4f * density);
        outline.lineTo(width - 0.4f * density, panelTop + 0.4f * density);
        outline.lineTo(width - 0.4f * density, height);
        canvas.drawPath(outline, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
    }

    private void drawKeys(Canvas canvas, int width, int height,
            float density, boolean dark) {
        float panelTop = height * 0.16f;
        float panelHeight = height - panelTop;
        int keyAlpha = frostedKeys ? (dark ? 138 : 148)
                : keyTransparency < 0 ? 255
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
