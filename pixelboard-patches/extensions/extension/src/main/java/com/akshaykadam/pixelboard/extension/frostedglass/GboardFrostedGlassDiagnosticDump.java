package com.akshaykadam.pixelboard.extension.frostedglass;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * TEMPORARY DIAGNOSTIC (BOS 1.5.22, diagnostic build): dumps the keyboard view
 * hierarchy and drawable styling to Downloads/pixelboard-dump-<time>.txt so
 * the Proton Pass autofill icon sitting off-centre on the power-key
 * sunburst star can be identified from data instead of blind fixes. The
 * 1.5.19 dump contained no autofill icon (overwritten by a later show).
 * Structure and styling only: no input text, no
 * suggestion/emoji text, no content descriptions, no key presses. View tags
 * are included only when they look like semantic paths (contain a dot).
 * Remove this class and its call site once the icon view is identified.
 */
final class GboardFrostedGlassDiagnosticDump {
    private static final String TAG = "PixelBoardDiagDump";
    private static final String FILE_PREFIX = "pixelboard-dump-";
    private static final int MAX_VIEWS = 4000;
    private static final int MAX_DEPTH = 40;
    private static final int MAX_DRAWABLE_DEPTH = 8;

    private GboardFrostedGlassDiagnosticDump() {
    }

    /**
     * Schedules three dumps after the keyboard opens (700 ms for the settled
     * first layout, 2.5 s and 5 s for late inline-autofill icons), then stays
     * quiet until the next show. Each show writes its own timestamped file so
     * a later keyboard show without autofill cannot overwrite the dump that
     * captured the icon (that is what happened to the 1.5.19 dump). Called
     * only in custom-transparency mode.
     */
    static void schedule(Window window, Context context, View root, String headerInfo,
            Map<String, Object> namedObjects) {
        try {
            View decor = window.getDecorView();
            if (decor == null) return;
            String fileName = FILE_PREFIX + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                    .format(new Date()) + ".txt";
            decor.postDelayed(() -> dump(window, context, root, headerInfo, namedObjects, 1, fileName), 700L);
            decor.postDelayed(() -> dump(window, context, root, headerInfo, namedObjects, 2, fileName), 2500L);
            decor.postDelayed(() -> dump(window, context, root, headerInfo, namedObjects, 3, fileName), 5000L);
        } catch (Throwable ignored) {
            // Diagnostics must never break the keyboard.
        }
    }

    private static void dump(Window window, Context context, View root, String headerInfo,
            Map<String, Object> namedObjects, int pass, String fileName) {
        try {
            if (root == null || !root.isAttachedToWindow() || !root.isShown()) return;
            String text = build(window, context, root, headerInfo, namedObjects, pass);
            // File IO off the main thread; the tree was already read above.
            new Thread(() -> write(context, text, fileName), "pixelboard-diag-dump").start();
        } catch (Throwable failure) {
            Log.w(TAG, "diagnostic dump failed", failure);
        }
    }

    private static String build(Window window, Context context, View root, String headerInfo,
            Map<String, Object> namedObjects, int pass) {
        StringBuilder out = new StringBuilder(256 * 1024);
        out.append("PixelBoard DIAGNOSTIC hierarchy dump (temporary, BOS 1.5.22, autofill star)\n");
        out.append("pass=").append(pass).append(" time=")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()))
                .append('\n');
        out.append("device=").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" sdk=").append(Build.VERSION.SDK_INT)
                .append(" package=").append(context.getPackageName()).append('\n');
        try {
            android.util.DisplayMetrics dm = context.getResources().getDisplayMetrics();
            int uiMode = context.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            out.append("display=").append(dm.widthPixels).append('x').append(dm.heightPixels)
                    .append(" density=").append(dm.density)
                    .append(" night=").append(uiMode
                            == android.content.res.Configuration.UI_MODE_NIGHT_YES)
                    .append('\n');
        } catch (Throwable ignored) {
        }
        out.append(headerInfo).append('\n');

        out.append("\n=== WINDOW ===\n");
        try {
            WindowManager.LayoutParams a = window.getAttributes();
            if (a != null) {
                out.append("attrs x=").append(a.x).append(" y=").append(a.y)
                        .append(" w=").append(a.width).append(" h=").append(a.height)
                        .append(" gravity=").append(a.gravity)
                        .append(" flags=0x").append(Integer.toHexString(a.flags))
                        .append(" alpha=").append(a.alpha)
                        .append(" dim=").append(a.dimAmount)
                        .append(" format=").append(a.format)
                        .append(" type=").append(a.type)
                        .append(" softInputMode=0x").append(Integer.toHexString(a.softInputMode))
                        .append('\n');
            }
            out.append("navigationBarColor=").append(color(window.getNavigationBarColor()))
                    .append(" statusBarColor=").append(color(window.getStatusBarColor()))
                    .append('\n');
            if (Build.VERSION.SDK_INT >= 31) {
                out.append("backgroundBlurRadius=").append(window.getAttributes() == null ? -1
                        : reflectInt(window.getAttributes(), "mBlurBehindRadius")).append('\n');
            }
        } catch (Throwable failure) {
            out.append("window read failed: ").append(failure).append('\n');
        }
        // Window background drawable (PhoneWindow field; may be blocked).
        Object windowBg = reflectField(window, "mBackgroundDrawable");
        out.append("windowBackground: ");
        describeDrawable(out, windowBg instanceof Drawable d ? d : null, 0);
        out.append('\n');
        Object windowFallback = reflectField(window, "mBackgroundFallbackDrawable");
        if (windowFallback instanceof Drawable d) {
            out.append("windowBackgroundFallback: ");
            describeDrawable(out, d, 0);
            out.append('\n');
        }

        out.append("\n=== OUR LAYERS / STATE OBJECTS ===\n");
        if (namedObjects != null) {
            for (Map.Entry<String, Object> e : namedObjects.entrySet()) {
                out.append(e.getKey()).append(": ");
                describeObject(out, e.getValue(), 0);
                out.append('\n');
            }
        }

        // Tree first into a buffer so suspects can be printed before it.
        StringBuilder tree = new StringBuilder(256 * 1024);
        List<String> suspects = new ArrayList<>();
        int[] rootLoc = new int[2];
        root.getLocationOnScreen(rootLoc);
        Rect rootScreen = new Rect(rootLoc[0], rootLoc[1],
                rootLoc[0] + root.getWidth(), rootLoc[1] + root.getHeight());
        int[] count = {0};
        View decor = window.getDecorView();
        dumpView(tree, decor != null ? decor : root, 0, rootScreen, suspects, count);

        out.append("\n=== SUSPECTS (wide strips / inset rectangles vs keyboard root ")
                .append(rootScreen).append(") ===\n");
        if (suspects.isEmpty()) out.append("(none)\n");
        for (String s : suspects) out.append(s).append('\n');

        out.append("\n=== VIEW TREE (").append(count[0]).append(" views) ===\n");
        out.append(tree);
        if (out.length() > 2_000_000) {
            out.setLength(2_000_000);
            out.append("\n[truncated]\n");
        }
        return out.toString();
    }

    private static void dumpView(StringBuilder out, View view, int depth, Rect rootScreen,
            List<String> suspects, int[] count) {
        if (view == null || depth > MAX_DEPTH || count[0] >= MAX_VIEWS) return;
        count[0]++;
        String indent = "  ".repeat(depth);
        int[] loc = new int[2];
        try {
            view.getLocationOnScreen(loc);
        } catch (Throwable ignored) {
        }
        Rect screen = new Rect(loc[0], loc[1], loc[0] + view.getWidth(), loc[1] + view.getHeight());
        out.append(indent).append(view.getClass().getName());
        String idName = resourceName(view);
        if (idName != null) out.append(" id=").append(idName);
        String tag = semanticTag(view);
        if (tag != null) out.append(" tag=").append(tag);
        out.append(" screen=").append(screen)
                .append(" size=").append(view.getWidth()).append('x').append(view.getHeight())
                .append(" relRoot=[").append(screen.left - rootScreen.left).append(',')
                .append(screen.top - rootScreen.top).append("..")
                .append(screen.right - rootScreen.left).append(',')
                .append(screen.bottom - rootScreen.top).append(']')
                .append(" vis=").append(visibility(view.getVisibility()))
                .append(" shown=").append(view.isShown())
                .append(" alpha=").append(view.getAlpha())
                .append(" elev=").append(view.getElevation())
                .append(" transZ=").append(view.getTranslationZ())
                .append(" transXY=").append(view.getTranslationX()).append(',')
                .append(view.getTranslationY())
                .append(" scale=").append(view.getScaleX()).append(',').append(view.getScaleY())
                .append(" pad=[").append(view.getPaddingLeft()).append(',')
                .append(view.getPaddingTop()).append(',').append(view.getPaddingRight())
                .append(',').append(view.getPaddingBottom()).append(']')
                .append(" clipOutline=").append(view.getClipToOutline())
                .append(" outlineProvider=").append(view.getOutlineProvider() == null ? "null"
                        : view.getOutlineProvider().getClass().getName())
                .append(" layerType=").append(view.getLayerType())
                .append(" scroll=").append(view.getScrollX()).append(',').append(view.getScrollY());
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                out.append(" shadowAmb=").append(color(view.getOutlineAmbientShadowColor()))
                        .append(" shadowSpot=").append(color(view.getOutlineSpotShadowColor()));
            } catch (Throwable ignored) {
            }
        }
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null) {
            out.append(" lp=").append(lp.width).append('x').append(lp.height);
            if (lp instanceof ViewGroup.MarginLayoutParams m) {
                out.append(" margins=[").append(m.leftMargin).append(',').append(m.topMargin)
                        .append(',').append(m.rightMargin).append(',').append(m.bottomMargin)
                        .append(']');
            }
        }
        if (view instanceof ViewGroup group) {
            out.append(" children=").append(group.getChildCount())
                    .append(" clipChildren=").append(group.getClipChildren())
                    .append(" clipToPadding=").append(group.getClipToPadding());
        }
        if (view instanceof TextView text) {
            // Styling only; never the text itself.
            out.append(" textSize=").append(text.getTextSize())
                    .append(" textColor=").append(text.getTextColors() == null ? "null"
                            : color(text.getTextColors().getDefaultColor()));
        }
        if (view instanceof ImageView image) {
            out.append(" scaleType=").append(image.getScaleType())
                    .append(" imageTint=").append(image.getImageTintList() == null ? "null"
                            : color(image.getImageTintList().getDefaultColor()))
                    .append(" adjustViewBounds=").append(image.getAdjustViewBounds())
                    .append(" cropToPadding=").append(image.getCropToPadding())
                    .append(" pivot=").append(view.getPivotX()).append(',')
                    .append(view.getPivotY());
            try {
                float[] matrix = new float[9];
                image.getImageMatrix().getValues(matrix);
                out.append(" imageMatrix=[");
                for (int i = 0; i < matrix.length; i++) {
                    if (i > 0) out.append(',');
                    out.append(matrix[i]);
                }
                out.append(']');
            } catch (Throwable ignored) {
            }
        }
        out.append('\n');

        Drawable bg = null;
        Drawable fg = null;
        try {
            bg = view.getBackground();
        } catch (Throwable ignored) {
        }
        try {
            fg = view.getForeground();
        } catch (Throwable ignored) {
        }
        if (bg != null) {
            out.append(indent).append("  bg: ");
            describeDrawable(out, bg, 0);
            out.append('\n');
        }
        if (fg != null) {
            out.append(indent).append("  fg: ");
            describeDrawable(out, fg, 0);
            out.append('\n');
        }
        if (view instanceof ImageView image && image.getDrawable() != null) {
            out.append(indent).append("  image: ");
            describeDrawable(out, image.getDrawable(), 0);
            out.append('\n');
        }
        try {
            if (view.getBackgroundTintList() != null) {
                out.append(indent).append("  bgTint=")
                        .append(color(view.getBackgroundTintList().getDefaultColor()))
                        .append(" mode=").append(view.getBackgroundTintMode()).append('\n');
            }
            if (view.getForegroundTintList() != null) {
                out.append(indent).append("  fgTint=")
                        .append(color(view.getForegroundTintList().getDefaultColor()))
                        .append(" mode=").append(view.getForegroundTintMode()).append('\n');
            }
        } catch (Throwable ignored) {
        }
        // Outline the view would cast/clip with.
        try {
            if (view.getClipToOutline() || view.getElevation() > 0) {
                Outline outline = new Outline();
                if (view.getOutlineProvider() != null) {
                    view.getOutlineProvider().getOutline(view, outline);
                }
                Rect or = new Rect();
                boolean hasRect = outline.getRect(or);
                out.append(indent).append("  outline rect=")
                        .append(hasRect ? or.toString() : "none")
                        .append(" radius=").append(outline.getRadius())
                        .append(" alpha=").append(outline.getAlpha())
                        .append(" empty=").append(outline.isEmpty()).append('\n');
            }
        } catch (Throwable ignored) {
        }

        // Suspect heuristics: wide horizontal strip, or a rectangle inset
        // from the root's sides (the reported contour geometry).
        if (view.isShown() && (bg != null || fg != null) && rootScreen.width() > 0) {
            int w = screen.width();
            int h = screen.height();
            boolean wideStrip = w >= rootScreen.width() * 0.7f && h > 0
                    && h <= rootScreen.height() * 0.5f;
            int insetL = screen.left - rootScreen.left;
            int insetR = rootScreen.right - screen.right;
            boolean insetRect = w >= rootScreen.width() * 0.5f
                    && ((insetL >= 1 && insetL <= 200) || (insetR >= 1 && insetR <= 200))
                    && screen.top >= rootScreen.top && screen.bottom <= rootScreen.bottom + 1;
            if (wideStrip || insetRect) {
                StringBuilder s = new StringBuilder();
                s.append(view.getClass().getName());
                if (idName != null) s.append(" id=").append(idName);
                if (tag != null) s.append(" tag=").append(tag);
                s.append(" screen=").append(screen)
                        .append(" relRoot=[").append(insetL).append(',')
                        .append(screen.top - rootScreen.top).append("..")
                        .append(screen.right - rootScreen.left).append(',')
                        .append(screen.bottom - rootScreen.top).append(']')
                        .append(" vis=").append(visibility(view.getVisibility()))
                        .append(" alpha=").append(view.getAlpha())
                        .append(" elev=").append(view.getElevation());
                if (bg != null) {
                    s.append("\n    bg: ");
                    describeDrawable(s, bg, 0);
                }
                if (fg != null) {
                    s.append("\n    fg: ");
                    describeDrawable(s, fg, 0);
                }
                suspects.add(s.toString());
            }
        }

        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                dumpView(out, group.getChildAt(i), depth + 1, rootScreen, suspects, count);
            }
        }
    }

    private static void describeObject(StringBuilder out, Object value, int depth) {
        if (value == null) {
            out.append("null");
            return;
        }
        if (value instanceof Drawable d) {
            describeDrawable(out, d, depth);
            return;
        }
        if (value instanceof View v) {
            int[] loc = new int[2];
            try {
                v.getLocationOnScreen(loc);
            } catch (Throwable ignored) {
            }
            out.append(v.getClass().getName()).append(" screen=[")
                    .append(loc[0]).append(',').append(loc[1]).append("..")
                    .append(loc[0] + v.getWidth()).append(',')
                    .append(loc[1] + v.getHeight()).append(']')
                    .append(" vis=").append(visibility(v.getVisibility()))
                    .append(" alpha=").append(v.getAlpha());
            return;
        }
        out.append(value.getClass().getName()).append(" {");
        reflectFields(out, value, depth);
        out.append('}');
    }

    private static void describeDrawable(StringBuilder out, Drawable d, int depth) {
        if (d == null) {
            out.append("null");
            return;
        }
        if (depth > MAX_DRAWABLE_DEPTH) {
            out.append(d.getClass().getName()).append(" [depth cap]");
            return;
        }
        out.append(d.getClass().getName())
                .append(" bounds=").append(d.getBounds())
                .append(" alpha=").append(d.getAlpha())
                .append(" opacity=").append(d.getOpacity())
                .append(" intrinsic=").append(d.getIntrinsicWidth()).append('x')
                .append(d.getIntrinsicHeight())
                .append(" visible=").append(d.isVisible())
                .append(" level=").append(d.getLevel());
        try {
            Rect pad = new Rect();
            if (d.getPadding(pad)) out.append(" padding=").append(pad);
        } catch (Throwable ignored) {
        }
        try {
            Object tintList = invokeNoArg(d, "getTintList");
            if (tintList instanceof android.content.res.ColorStateList csl) {
                out.append(" tint=").append(color(csl.getDefaultColor()))
                        .append(" tintMode=").append(invokeNoArg(d, "getTintMode"));
            }
            if (d.getColorFilter() != null) {
                out.append(" colorFilter=").append(d.getColorFilter().getClass().getName());
                reflectFields(out, d.getColorFilter(), depth);
            }
        } catch (Throwable ignored) {
        }
        try {
            Outline outline = new Outline();
            d.getOutline(outline);
            Rect or = new Rect();
            boolean hasRect = outline.getRect(or);
            out.append(" outline=").append(hasRect ? or.toString() : "none")
                    .append(" oRadius=").append(outline.getRadius())
                    .append(" oAlpha=").append(outline.getAlpha());
        } catch (Throwable ignored) {
        }
        if (d instanceof ColorDrawable cd) {
            out.append(" color=").append(color(cd.getColor()));
        } else if (d instanceof GradientDrawable gd) {
            out.append(" shape=").append(gd.getShape())
                    .append(" gradientType=").append(gd.getGradientType())
                    .append(" orientation=").append(gd.getOrientation())
                    .append(" cornerRadius=").append(gd.getCornerRadius());
            try {
                float[] radii = gd.getCornerRadii();
                if (radii != null) out.append(" cornerRadii=").append(Arrays.toString(radii));
            } catch (Throwable ignored) {
            }
            try {
                if (gd.getColor() != null) {
                    out.append(" solid=").append(color(gd.getColor().getDefaultColor()))
                            .append(" solidStateful=").append(gd.getColor().isStateful());
                }
            } catch (Throwable ignored) {
            }
            // Stroke width/colour and gradient colours have no public getters.
            Object state = reflectField(gd, "mGradientState");
            if (state != null) {
                out.append(" gradientState{");
                reflectFields(out, state, depth);
                out.append('}');
            }
        } else if (d instanceof BitmapDrawable bd) {
            try {
                out.append(" bitmap=").append(bd.getBitmap() == null ? "null"
                        : bd.getBitmap().getWidth() + "x" + bd.getBitmap().getHeight());
            } catch (Throwable ignored) {
            }
        } else if (d instanceof ShapeDrawable sd) {
            out.append(" shapeClass=").append(sd.getShape() == null ? "null"
                    : sd.getShape().getClass().getName());
            try {
                Paint p = sd.getPaint();
                out.append(" paintColor=").append(color(p.getColor()))
                        .append(" paintAlpha=").append(p.getAlpha())
                        .append(" paintStyle=").append(p.getStyle())
                        .append(" shader=").append(p.getShader() == null ? "null"
                                : p.getShader().getClass().getName());
            } catch (Throwable ignored) {
            }
        }
        // Our own drawables (chrome/theme stack) and hidden blur drawables:
        // reflect primitive/Rect/colour fields so bounds, alpha, flat mode,
        // gradient anchors and blur radius are visible.
        String cls = d.getClass().getName();
        if (cls.startsWith("com.akshaykadam.") || cls.contains("Blur")) {
            out.append(" fields{");
            reflectFields(out, d, depth);
            out.append('}');
        }
        if (d instanceof LayerDrawable layer) {
            int n = layer.getNumberOfLayers();
            out.append(" layers=").append(n);
            for (int i = 0; i < n; i++) {
                out.append("\n").append("    ".repeat(depth + 1)).append('[').append(i).append("] ");
                try {
                    out.append("insets=[").append(layer.getLayerInsetLeft(i)).append(',')
                            .append(layer.getLayerInsetTop(i)).append(',')
                            .append(layer.getLayerInsetRight(i)).append(',')
                            .append(layer.getLayerInsetBottom(i)).append("] ");
                } catch (Throwable ignored) {
                }
                describeDrawable(out, layer.getDrawable(i), depth + 1);
            }
            if (d instanceof RippleDrawable) {
                Object effect = reflectField(d, "mState");
                if (effect != null) {
                    out.append(" rippleState{");
                    reflectFields(out, effect, depth);
                    out.append('}');
                }
            }
        } else if (d instanceof InsetDrawable inset) {
            out.append(" insetChild: ");
            describeDrawable(out, inset.getDrawable(), depth + 1);
        } else if (d instanceof DrawableWrapper wrapper) {
            out.append(" wrapped: ");
            describeDrawable(out, wrapper.getDrawable(), depth + 1);
        } else if (d instanceof StateListDrawable stateList) {
            describeStateList(out, stateList, depth);
        }
    }

    private static void describeStateList(StringBuilder out, StateListDrawable d, int depth) {
        try {
            Method count = d.getClass().getMethod("getStateCount");
            Method stateSet = d.getClass().getMethod("getStateSet", int.class);
            Method stateDrawable = d.getClass().getMethod("getStateDrawable", int.class);
            int n = (Integer) count.invoke(d);
            out.append(" states=").append(n);
            for (int i = 0; i < Math.min(n, 12); i++) {
                int[] set = (int[]) stateSet.invoke(d, i);
                out.append("\n").append("    ".repeat(depth + 1))
                        .append("state").append(Arrays.toString(set)).append(": ");
                Object child = stateDrawable.invoke(d, i);
                describeDrawable(out, child instanceof Drawable cd ? cd : null, depth + 1);
            }
        } catch (Throwable failure) {
            out.append(" states=unreadable(").append(failure.getClass().getSimpleName()).append(')');
        }
    }

    /** Primitive/Rect/colour/array fields only; drawables recursed, rest named. */
    private static void reflectFields(StringBuilder out, Object target, int depth) {
        if (target == null || depth > MAX_DRAWABLE_DEPTH) return;
        Class<?> cls = target.getClass();
        boolean first = true;
        while (cls != null && cls != Object.class) {
            for (Field f : cls.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Object v;
                try {
                    f.setAccessible(true);
                    v = f.get(target);
                } catch (Throwable ignored) {
                    continue;
                }
                if (!first) out.append(' ');
                first = false;
                out.append(f.getName()).append('=');
                if (v == null) {
                    out.append("null");
                } else if (v instanceof Number || v instanceof Boolean || v instanceof Enum<?>) {
                    out.append(v);
                } else if (v instanceof String s) {
                    // Only short identifier-like strings (class/mode names).
                    out.append(s.length() <= 80 && s.matches("[A-Za-z0-9_./\\-]+") ? s : "<str>");
                } else if (v instanceof Rect || v instanceof RectF) {
                    out.append(v);
                } else if (v instanceof int[] a) {
                    out.append(Arrays.toString(a));
                } else if (v instanceof float[] a) {
                    out.append(Arrays.toString(a));
                } else if (v instanceof android.content.res.ColorStateList csl) {
                    out.append(color(csl.getDefaultColor()))
                            .append(csl.isStateful() ? "(stateful)" : "");
                } else if (v instanceof Drawable dr) {
                    out.append('[');
                    describeDrawable(out, dr, depth + 1);
                    out.append(']');
                } else if (v instanceof Paint p) {
                    out.append("Paint(color=").append(color(p.getColor()))
                            .append(" alpha=").append(p.getAlpha())
                            .append(" style=").append(p.getStyle())
                            .append(" shader=").append(p.getShader() == null ? "null"
                                    : p.getShader().getClass().getName()).append(')');
                } else if (v.getClass().getName().startsWith("com.akshaykadam.")) {
                    out.append(v.getClass().getSimpleName()).append('{');
                    reflectFields(out, v, depth + 1);
                    out.append('}');
                } else {
                    out.append(v.getClass().getSimpleName());
                }
            }
            cls = cls.getSuperclass();
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object reflectField(Object target, String name) {
        Class<?> cls = target.getClass();
        while (cls != null) {
            try {
                Field f = cls.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (Throwable ignored) {
                cls = cls.getSuperclass();
            }
        }
        return null;
    }

    private static int reflectInt(Object target, String name) {
        Object v = reflectField(target, name);
        return v instanceof Number n ? n.intValue() : -1;
    }

    private static String resourceName(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return null;
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "0x" + Integer.toHexString(id);
        }
    }

    /** Semantic path tags only (contain a dot); never arbitrary text. */
    private static String semanticTag(View view) {
        try {
            Object tag = view.getTag();
            if (tag instanceof String s && s.length() <= 120 && s.contains(".")
                    && s.matches("[A-Za-z0-9_.\\-/]+")) {
                return s;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String visibility(int v) {
        return v == View.VISIBLE ? "VISIBLE" : v == View.INVISIBLE ? "INVISIBLE" : "GONE";
    }

    private static String color(int c) {
        return String.format(Locale.US, "#%08X(argb %d,%d,%d,%d)", c,
                Color.alpha(c), Color.red(c), Color.green(c), Color.blue(c));
    }

    private static void write(Context context, String text, String fileName) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (Build.VERSION.SDK_INT >= 29 && writeMediaStore(context, bytes, fileName)) {
            Log.i(TAG, "diagnostic dump written to Downloads/" + fileName);
            return;
        }
        try {
            File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = context.getFilesDir();
            File file = new File(dir, fileName);
            try (OutputStream os = new FileOutputStream(file, false)) {
                os.write(bytes);
            }
            Log.i(TAG, "diagnostic dump written to " + file.getAbsolutePath());
        } catch (Throwable failure) {
            Log.w(TAG, "diagnostic dump write failed", failure);
        }
    }

    /** Overwrites our previous Downloads entry; no storage permission needed. */
    private static boolean writeMediaStore(Context context, byte[] bytes, String fileName) {
        try {
            ContentResolver resolver = context.getContentResolver();
            Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            // Remove our earlier copies so exactly one current file remains.
            try (Cursor cursor = resolver.query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=?",
                    new String[]{fileName}, null)) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        Uri old = Uri.withAppendedPath(collection,
                                String.valueOf(cursor.getLong(0)));
                        try {
                            resolver.delete(old, null, null);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(collection, values);
            if (uri == null) return false;
            try (OutputStream os = resolver.openOutputStream(uri, "wt")) {
                if (os == null) return false;
                os.write(bytes);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return true;
        } catch (Throwable failure) {
            Log.w(TAG, "MediaStore dump failed, falling back", failure);
            return false;
        }
    }
}
