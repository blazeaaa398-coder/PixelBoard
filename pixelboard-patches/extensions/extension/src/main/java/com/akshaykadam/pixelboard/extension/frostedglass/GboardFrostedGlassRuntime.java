package com.akshaykadam.pixelboard.extension.frostedglass;

import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.NinePatchDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.StateListDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.util.Log;
import android.util.DisplayMetrics;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.IdentityHashMap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.akshaykadam.pixelboard.extension.flagsettings.GboardFlagRuntimeContext;

/**
 * Blurs what is behind the keyboard surface. The input method window itself is left as the
 * host configured it: its size, gravity and containers are never changed here.
 */
public final class GboardFrostedGlassRuntime {
    private static final String TAG = "GboardPatchesBlur";
    private static final String KEYBOARD_ROOT_TAG = ".keyboard-base-area.keyboard-outline";
    // Floating mode uses the same semantic root without the docked outline suffix.
    private static final String FLOATING_KEYBOARD_ROOT_TAG = ".keyboard-base-area";
    // A decor layout callback fires for every layout pass (e.g. each candidate update),
    // not only for geometry changes. Settings are refreshed on show/configure and at most
    // this often from layout, so a change made while the keyboard stays open still lands.
    private static final long SETTINGS_REFRESH_MS = 2000L;
    private static final long FIRST_FALLBACK_MS = 48L;
    private static final long SECOND_FALLBACK_MS = 144L;
    // Since Android 11 the IME gets onWindowHidden when its hide animation starts, so the
    // window keeps drawing while it slides out. Keep the glass until that animation ends.
    private static final long HIDE_RESTORE_MS = 500L;
    private static final int TARGET_SURFACE = 1;
    private static final int TARGET_KEY = 2;
    private static final int TARGET_ACTION_KEY = 4;
    // One-handed mode narrows this untagged holder inside the full-width root. The root blur
    // already covers the margin beside it; only the body tint the holder carries is missing.
    private static final int TARGET_HOLDER = 8;
    // A key whose selected state is an accent fill (expression footer tabs): only the other
    // states follow the key opacity, so the selected tab stays as visible as the theme draws it.
    private static final int TARGET_IDLE_FILL = 16;
    private static final String KEYBOARD_HOLDER_CLASS =
            "com.google.android.libraries.inputmethod.widgets.KeyboardHolder";
    // Gboard paints its own strip in InputView from this SDK; below it the strip is the
    // system-drawn Window navigation color (ewx.ak and rra.f share this gate).
    private static final int STOCK_STRIP_SDK = 36;
    private static final int OPAQUE = 255;
    private static final Map<Window, State> STATES = new WeakHashMap<>();
    private static final Map<Window, Boolean> CONFIGURED_EXCLUSIONS = new WeakHashMap<>();
    private static final AtomicBoolean HIDDEN_API_READY = new AtomicBoolean();
    // BOS 1.5.42: process-wide local-blur negative cache, keyed to the
    // cross-window-blur state it failed under (-1 unknown, 0 off, 1 on).
    // Per-root/per-window caching retried the failing ColorOS reflection
    // (exception + Log.w stack trace, chrome torn off and re-added) on
    // every reinflate: theme switch, rotation, app change. Toggling
    // cross-window blur in system settings changes the key and admits
    // one fresh attempt; otherwise opacity chrome is the panel.
    private static volatile int localBlurUnavailableCrossBlur = -1;
    private static volatile WeakReference<InputMethodService> activeService =
            new WeakReference<>(null);
    // A failed draw ends that keyboard session. Only a backend that keeps failing is abandoned
    // for the rest of this process, so one transient failure cannot end the glass for good.
    private static final int MAX_BLUR_DRAW_FAILURES = 3;
    private static final AtomicInteger BLUR_DRAW_FAILURES = new AtomicInteger();
    /** The keyboard root whose theme corners {@link #keepThemeCorners} keeps; main thread only. */
    private static WeakReference<View> themeCornerRoot;
    private static GboardFrostedGlassShape themeCorners;

    private GboardFrostedGlassRuntime() {
    }

    public static void onConfigureWindow(Object receiver, boolean fullscreen,
            boolean candidatesOnly) {
        try {
            if (!(receiver instanceof InputMethodService service)) {
                return;
            }
            activeService = new WeakReference<>(service);
            if (!isUserUnlocked(service)) {
                return;
            }
            Window window = windowOf(service);
            if (window == null) {
                return;
            }
            synchronized (STATES) {
                CONFIGURED_EXCLUSIONS.put(window, fullscreen || candidatesOnly);
            }
            if (!GboardFrostedGlassSettingsRuntime.isEnabled()
                    || fullscreen || candidatesOnly) {
                disable(window);
                return;
            }
            ensureHiddenApiAccess();
            if (canUseBackgroundBlur(service)) scheduleApply(window, service);
            else prepareBeforeDraw(window, service);
        } catch (Throwable ignored) {
            // Lifecycle entry points must fail closed and never crash the IME.
        }
    }

    public static void afterConfigureWindow(Window window, boolean fullscreen,
            boolean candidatesOnly) {
        try {
            if (window == null) {
                return;
            }
            InputMethodService service = activeService.get();
            Context context = service != null ? service : contextOf(window);
            if (!isUserUnlocked(context)) {
                return;
            }
            synchronized (STATES) {
                CONFIGURED_EXCLUSIONS.put(window, fullscreen || candidatesOnly);
            }
            if (!GboardFrostedGlassSettingsRuntime.isEnabled()
                    || fullscreen || candidatesOnly || context == null) {
                disable(window);
                return;
            }
            ensureHiddenApiAccess();
            if (canUseBackgroundBlur(context)) scheduleApply(window, context);
            else prepareBeforeDraw(window, context);
        } catch (Throwable ignored) {
            // Lifecycle entry points must fail closed and never crash the IME.
        }
    }

    public static void onWindowShown(Object receiver) {
        try {
            if (!(receiver instanceof InputMethodService service)) {
                return;
            }
            activeService = new WeakReference<>(service);
            if (!isUserUnlocked(service)) {
                return;
            }
            Window window = windowOf(service);
            if (window == null) {
                return;
            }
            if (!GboardFrostedGlassSettingsRuntime.isEnabled()
                    || isSurfaceExcluded(window, service)) {
                disable(window);
                return;
            }
            ensureHiddenApiAccess();
            if (canUseBackgroundBlur(service)) scheduleApply(window, service);
            else prepareBeforeDraw(window, service);
        } catch (Throwable ignored) {
            // Lifecycle entry points must fail closed and never crash the IME.
        }
    }

    public static void onWindowHidden(Object receiver) {
        try {
            if (!(receiver instanceof InputMethodService service)) {
                activeService = new WeakReference<>(null);
                return;
            }
            if (!isUserUnlocked(service)) {
                activeService = new WeakReference<>(null);
                return;
            }
            Window window = windowOf(service);
            if (window != null) {
                hideAfterAnimation(window);
            }
            activeService = new WeakReference<>(null);
        } catch (Throwable ignored) {
            activeService = new WeakReference<>(null);
        }
    }

    /**
     * Stops all per-frame work at once, but restores the stock theme only after the hide
     * animation; restoring now would flash the opaque theme while the keyboard slides out.
     */
    private static void hideAfterAnimation(Window window) {
        State state;
        synchronized (STATES) {
            state = STATES.get(window);
        }
        View decor = window.getDecorView();
        long delay = hideRestoreDelayMs(window.getContext());
        if (state == null || decor == null || delay <= 0L) {
            disable(window);
            return;
        }
        ++state.layoutGeneration;
        state.hiding = true;
        if (state.blurCommitRedraw != null) {
            state.blurCommitPending = true;
        }
        cleanupStep(() -> cancelBlurCommitRedraw(state));
        cleanupStep(() -> cancelFallback(state));
        cleanupStep(() -> detachObservers(state));
        cancelHideRestore(state);
        Runnable restore = () -> cleanupStep(() -> {
            state.hideRestore = null;
            if (state.hiding && isCurrent(window, state)) disable(window);
        });
        state.hideRestore = restore;
        state.hideRestoreHost = decor;
        decor.postDelayed(restore, delay);
    }

    private static long hideRestoreDelayMs(Context context) {
        float scale = 1f;
        try {
            scale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    ? android.animation.ValueAnimator.getDurationScale()
                    : android.provider.Settings.Global.getFloat(context.getContentResolver(),
                            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        } catch (Throwable ignored) {
            // Use the unscaled duration.
        }
        return scale <= 0f ? 0L : Math.round(HIDE_RESTORE_MS * scale);
    }

    private static void cancelHideRestore(State state) {
        if (state.hideRestore != null && state.hideRestoreHost != null) {
            state.hideRestoreHost.removeCallbacks(state.hideRestore);
        }
        state.hideRestore = null;
    }

    /** A show during the hide animation keeps the existing glass; no restore/reapply flash. */
    private static void resumeFromHide(State state) {
        if (!state.hiding) return;
        cancelHideRestore(state);
        state.hiding = false;
        state.structureDirty = true;
    }

    private static void detachObservers(State state) {
        if (state.preDrawTree != null && state.preDrawTree.isAlive())
            state.preDrawTree.removeOnPreDrawListener(state.preDrawObserver);
        if (state.observedDecor != null && state.preDrawObserver != null) {
            ViewTreeObserver currentTree = state.observedDecor.getViewTreeObserver();
            if (currentTree.isAlive()) currentTree.removeOnPreDrawListener(state.preDrawObserver);
        }
        if (state.decorLayoutObserverInstalled && state.observedDecor != null)
            state.observedDecor.removeOnLayoutChangeListener(state.decorLayoutObserver);
        state.preDrawTree = null;
        state.preDrawObserver = null;
        state.decorLayoutObserverInstalled = false;
        state.decorLayoutObserver = null;
    }

    static boolean isUserUnlocked(Context context) {
        return GboardFlagRuntimeContext.isUserUnlocked(context);
    }

    private static void reapplyAfterLayout(Window window, Context context,
            State state, long layoutGeneration) {
        if (!isCurrent(window, state) || state.layoutGeneration != layoutGeneration
                || !isUserUnlocked(context)) {
            return;
        }
        try {
            verifyAndApply(window, context, state);
        } catch (Throwable ignored) {
            // Delayed theme reapplication must remain fail closed.
        }
    }

    /** One coalesced fallback per state, only while the keyboard is not prepared yet. */
    private static void scheduleFallback(View host, Window window, Context context,
            State state, long generation) {
        cancelFallback(state);
        Runnable second = () -> cleanupStep(() -> {
            state.fallback = null;
            if (!state.ready) reapplyAfterLayout(window, context, state, generation);
        });
        Runnable first = () -> cleanupStep(() -> {
            state.fallback = null;
            if (state.ready) return;
            reapplyAfterLayout(window, context, state, generation);
            if (!state.ready && isCurrent(window, state) && state.layoutGeneration == generation) {
                state.fallback = second;
                host.postDelayed(second, SECOND_FALLBACK_MS - FIRST_FALLBACK_MS);
            }
        });
        state.fallback = first;
        state.fallbackHost = host;
        host.postDelayed(first, FIRST_FALLBACK_MS);
    }

    private static void cancelFallback(State state) {
        if (state.fallback != null && state.fallbackHost != null) {
            state.fallbackHost.removeCallbacks(state.fallback);
        }
        state.fallback = null;
    }

    /**
     * A BackgroundBlurDrawable created during dispatchOnPreDraw registers the framework's
     * blur pre-draw listener into a copy-on-write list after the current snapshot has started,
     * and its first RenderNode position arrives after that draw. Schedule one next-frame redraw
     * so the framework listener runs and commits the blur region even if the keyboard stays idle.
     */
    private static void scheduleBlurCommitRedraw(Window window, View decor, State state) {
        cancelBlurCommitRedraw(state);
        if (decor == null || !isCurrent(window, state) || state.hiding) return;
        Runnable[] slot = new Runnable[1];
        Runnable redraw = () -> cleanupStep(() -> {
            if (state.blurCommitRedraw != slot[0]) return;
            state.blurCommitRedraw = null;
            state.blurCommitRedrawHost = null;
            if (!isCurrent(window, state) || state.hiding) return;
            View blurView = state.localBlurView;
            if (blurView != null && blurView.isAttachedToWindow()) {
                blurView.invalidate();
            }
            View navInput = state.navigation.input;
            if (navInput != null && navInput.isAttachedToWindow()) {
                navInput.invalidate();
            }
            if (decor.isAttachedToWindow()) {
                decor.invalidate();
            }
        });
        slot[0] = redraw;
        state.blurCommitRedraw = redraw;
        state.blurCommitRedrawHost = decor;
        try {
            decor.postOnAnimation(redraw);
        } catch (Throwable ignored) {
            state.blurCommitRedraw = null;
            state.blurCommitRedrawHost = null;
        }
    }

    private static void cancelBlurCommitRedraw(State state) {
        Runnable pending = state.blurCommitRedraw;
        View host = state.blurCommitRedrawHost;
        state.blurCommitRedraw = null;
        state.blurCommitRedrawHost = null;
        if (pending != null && host != null) {
            cleanupStep(() -> host.removeCallbacks(pending));
        }
    }

    private static void installDecorLayoutObserver(Window window,
            Context context, View decor, State state) {
        installPreDrawObserver(window, context, decor, state);
        if (state.decorLayoutObserverInstalled) {
            return;
        }
        View.OnLayoutChangeListener listener = (view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            try {
                if (!isCurrent(window, state) || state.hiding || !isUserUnlocked(context)) {
                    return;
                }
                long generation = ++state.layoutGeneration;
                // Any view added or shown is laid out before it can draw, so this is the
                // structure signal. The pre-draw of this same traversal applies the result.
                state.structureDirty = true;
                if (SystemClock.uptimeMillis() - state.settingsLoadedAt >= SETTINGS_REFRESH_MS) {
                    state.settingsLoaded = false;
                }
                // An observer obtained before attach dies when merged; keep pre-draw alive.
                if (state.preDrawTree != view.getViewTreeObserver()) {
                    installPreDrawObserver(window, context, view, state);
                }
                if (!state.ready) scheduleFallback(view, window, context, state, generation);
            } catch (Throwable ignored) {
                // OEM/old-platform observer failures must not escape a layout traversal.
                cleanupStep(() -> disable(window));
            }
        };
        decor.addOnLayoutChangeListener(listener);
        state.observedDecor = decor;
        state.decorLayoutObserverInstalled = true;
        state.decorLayoutObserver = listener;
    }

    private static boolean isSurfaceExcluded(Window window, Context context) {
        synchronized (STATES) {
            return Boolean.TRUE.equals(CONFIGURED_EXCLUSIONS.get(window)) || (context instanceof InputMethodService service && service.isFullscreenMode());
        }
    }

    private static void installPreDrawObserver(Window window, Context context,
            View decor, State state) {
        ViewTreeObserver tree = decor.getViewTreeObserver();
        if (state.preDrawTree == tree) return;
        if (state.preDrawTree != null && state.preDrawTree.isAlive()) {
            state.preDrawTree.removeOnPreDrawListener(state.preDrawObserver);
        }
        // An observer obtained before attach is merged into the attached tree and dies.
        // Remove its transferred listener before registering on that new tree.
        if (state.preDrawObserver != null) tree.removeOnPreDrawListener(state.preDrawObserver);
        ViewTreeObserver.OnPreDrawListener listener = () -> {
            try {
                // The single per-frame unlock query; a locked frame skips without disposing.
                if (isCurrent(window, state) && !state.hiding && isUserUnlocked(context)) {
                    applyUnlocked(window, context, state);
                    if (state.blurCommitPending && isCurrent(window, state) && !state.hiding) {
                        state.blurCommitPending = false;
                        scheduleBlurCommitRedraw(window, decor, state);
                    }
                }
            } catch (Throwable ignored) {
                cleanupStep(() -> disable(window));
            }
            // Never delay showing a keyboard while waiting for an OEM compositor.
            return true;
        };
        tree.addOnPreDrawListener(listener);
        state.preDrawTree = tree;
        state.preDrawObserver = listener;
    }

    // BOS 1.5.28: queried several times per pre-draw pass before; the
    // answer changes at most when the user toggles an OEM setting, so
    // cache it briefly instead of hitting WindowManager every frame.
    private static volatile long crossWindowBlurCheckedAt;
    private static volatile boolean crossWindowBlurCached;

    private static boolean canUseBackgroundBlur(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context == null) {
            return false;
        }
        long now = SystemClock.uptimeMillis();
        if (now - crossWindowBlurCheckedAt < 5000L) return crossWindowBlurCached;
        boolean result;
        try {
            WindowManager manager = context.getSystemService(WindowManager.class);
            result = manager != null && manager.isCrossWindowBlurEnabled();
        } catch (Throwable ignored) {
            result = false;
        }
        crossWindowBlurCached = result;
        crossWindowBlurCheckedAt = now;
        return result;
    }

    private static void scheduleApply(Window window, Context context) {
        try {
            // The window's size, gravity and containers stay the host's. The floating toolbar
            // for a hardware keyboard or a stylus is laid out in this same full-screen window,
            // so shrinking it to the keyboard leaves that toolbar no room and no touch region.
            // Clearing a flag always dispatches an attribute change, so only do it when set.
            WindowManager.LayoutParams attributes = window.getAttributes();
            if (attributes != null
                    && (attributes.flags & WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            }
            if (window.getDecorView() == null) {
                disable(window);
                return;
            }
            prepareBeforeDraw(window, context);
        } catch (Throwable ignored) {
            disable(window);
        }
    }

    private static void prepareBeforeDraw(Window window, Context context) {
        View decor = window.getDecorView();
        if (decor == null) return;
        State state = stateFor(window);
        resumeFromHide(state);
        state.settingsLoaded = false;
        state.structureDirty = true;
        // BOS 1.5.41: do NOT reset the local-blur negative cache
        // here. Resetting it on every configure/show retried the
        // failing compositor blur each time (restoreGlassChrome +
        // create attempt + fail), and a blur drawable that did get
        // created then failed to draw disable()d the session to the
        // opaque stock panel - Bos 2026-12-18 21:14: correct look
        // for a few seconds while scrolling, then full frost again,
        // constantly updating/failing. Once unavailable/failed in
        // this process, the opacity chrome below is the panel.
        installDecorLayoutObserver(window, context, decor, state);
        verifyAndApply(window, context, state);
    }

    private static void verifyAndApply(Window window, Context context, State state) {
        if (!isCurrent(window, state)) return;
        if (!isUserUnlocked(context)) {
            disable(window);
            return;
        }
        applyUnlocked(window, context, state);
    }

    /** Caller has just checked {@link #isUserUnlocked}; this avoids a second query per frame. */
    private static void applyUnlocked(Window window, Context context, State state) {
        try {
            if (!isCurrent(window, state) || state.hiding) return;
            if (isSurfaceExcluded(window, context)) {
                disable(window);
                return;
            }
            // A draw callback never reloads CE/remote preferences. Show/configure and a
            // throttled layout refresh invalidate this snapshot; an unavailable setting
            // disables only this session.
            if (!state.settingsLoaded) {
                if (!GboardFrostedGlassSettingsRuntime.isEnabled()
                        && GboardFrostedGlassSettingsRuntime.settingsAvailable()) {
                    disable(window);
                    return;
                }
                // BOS 1.5.41: prefs transiently unavailable on a
                // settings refresh (layout, every 2s) read as
                // DEFAULT_ENABLED=false and disable()d a running
                // glass session to stock. Unavailable prefs keep
                // the last loaded values; a real user toggle-off
                // has readable prefs and still disables.
                state.blurStrength = GboardFrostedGlassSettingsRuntime.blurStrength();
                state.zonedFrost = GboardFrostedGlassSettingsRuntime.zonedFrost();
                state.frostStyle = GboardFrostedGlassSettingsRuntime.frostStyle();
                state.radiusPx = GboardFrostedGlassSettingsRuntime.blurRadiusPx();
                state.customOpacity = GboardFrostedGlassSettingsRuntime.customOpacityPercent();
                state.customKeyOpacity = GboardFrostedGlassSettingsRuntime.customKeyOpacity();
                state.navigationEnabled = GboardFrostedGlassSettingsRuntime.isSeamlessNavBarEnabled();
                state.voiceStripEnabled = GboardFrostedGlassSettingsRuntime.voiceStripFrameless();
                state.settingsLoaded = true;
                state.settingsLoadedAt = SystemClock.uptimeMillis();
            }
            state.ready = false;
            ++state.pass;
            int radiusPx = state.radiusPx;
            int customOpacity = state.customOpacity;
            View decor = window.getDecorView();
            // The first window layout can precede InputView inflation. Keep the observer
            // alive until the semantic root arrives instead of disposing this session.
            View root = resolveKeyboardRoot(decor, state);
            if (root == null || !root.isAttachedToWindow()) return;
            // BOS 1.5.42: stable-frame skip (Bos 2026-12-18 21:33:
            // frame/layers suspected, panel constantly throttles and
            // jumps). In opacity mode a frame with no layout/configure
            // change, the same root at the same size, our chrome still
            // installed and the theme alpha untouched needs no apply
            // work at all: previously every IME animation frame re-ran
            // the targets loop, chrome sync and (every 250ms) the
            // whole-tree signature walk on the IME main thread while
            // content scrolled behind the translucent panel. Layout,
            // configure, show, a root/size/background/alpha change or
            // a settings reload all take the full path below, exactly
            // as before; blur mode is never skipped.
            // BOS 1.5.50: frameless voice strip (dumps removed).
            // Checked before the stable-frame skip so the strip is
            // wrapped/restored the frame dictation starts or ends.
            maybeVoiceStrip(root, state);
            Drawable themeTarget = state.chromeOriginal == null ? null
                    : opacityTarget(state.chromeOriginal);
            if (state.applied && state.settingsLoaded && !state.structureDirty
                    && state.localBlurUnavailable && state.localBlurDrawable == null
                    && !state.windowBackgroundChanged
                    && Boolean.FALSE.equals(state.seamlessGlass)
                    && state.chromeDrawable != null && root == state.chromeView
                    && root.getBackground() == state.chromeCombined
                    && root.getWidth() == state.chromeRootW
                    && root.getHeight() == state.chromeRootH
                    && (state.customOpacity < 0 || themeTarget == null
                        || themeTarget.getAlpha()
                                == panelAlpha(state.customOpacity))) {
                state.skippedStableFrames++;
                state.ready = true;
                return;
            }
            if (state.windowBackgroundChanged && state.windowBlurRoot == root) {
                GboardFrostedGlassShape shape = GboardFrostedGlassShape.resolve(root, root.getBackground());
                if (canUseBackgroundBlur(context) && isBoundedSurface(window)
                        && canUseWindowShape(window, root, shape, state.location)) {
                    applyWindowBlur(window, root, shape, radiusPx, customOpacity, state);
                    reconcileWindowStrip(window, root, customOpacity, state);
                    state.ready = true;
                    return;
                }
                window.setBackgroundBlurRadius(0);
                state.windowBlurApplied = false;
                window.setBackgroundDrawable(state.originalWindowBackground);
                state.windowBackgroundChanged = false;
            }
            // Prefer the keyboard-local compositor surface even for bounded windows: a
            // Window outline cannot express asymmetric corners or exclude the nav area.
            if (applyMiuiLocalBlur(window, decor, root, radiusPx, customOpacity, state)) {
                state.ready = true;
                return;
            }
            // BOS 1.5.27: resolving the shape allocates and reads the
            // outline; skip it entirely when window blur cannot apply
            // (cross-window blur off), the common per-frame path here.
            GboardFrostedGlassShape shape = canUseBackgroundBlur(context)
                    ? GboardFrostedGlassShape.resolve(root, root.getBackground()) : null;
            if (!canUseBackgroundBlur(context)
                    || state.localBlurDrawable != null || state.localRenderNode != null
                    || !isBoundedSurface(window) || !canUseWindowShape(window, root, shape, state.location)) {
                // BOS: compositor blur unavailable (OEM cross-window blur off
                // or reflection blocked) must not silently restore the opaque
                // stock panel when the user asked for transparency. Keep the
                // opacity-only glass: translucent surfaces/keys over the app,
                // restored by disable() on hide like every other effect.
                // iPhone volume/chrome must show even over an opaque theme and
                // at blur strength 0 (clear glass), not only with custom alpha.
                applyThemeOpacity(decor, root, customOpacity, state);
                ensureGlassChrome(root, state);
                state.applied = true;
                state.ready = true;
                return;
            }
            applyWindowBlur(window, root, shape, radiusPx, customOpacity, state);
            reconcileWindowStrip(window, root, customOpacity, state);
            state.ready = true;
        } catch (Throwable ignored) {
            disable(window);
        }
    }


    private static void applyWindowBlur(Window window, View root, GboardFrostedGlassShape shape,
            int radiusPx, int customOpacity, State state) {
        if (!state.windowBackgroundChanged) {
            state.originalWindowBackground = window.getDecorView().getBackground();
        }
        applyThemeOpacity(window.getDecorView(), root, customOpacity, state);
        ensureGlassChrome(root, state);
        if (!state.windowBackgroundChanged || !shape.sameGeometry(state.windowShape)) {
            window.setBackgroundDrawable(transparentBackground(shape));
        }
        if (!state.windowBackgroundChanged || state.windowRadiusPx != radiusPx) {
            window.setBackgroundBlurRadius(radiusPx);
        }
        state.windowBackgroundChanged = true;
        state.windowBlurApplied = true;
        state.windowBlurRoot = root;
        state.windowShape = shape;
        state.windowRadiusPx = radiusPx;
        state.applied = true;
    }

    static boolean isBoundedSurface(int surfaceHeight, int displayHeight) {
        return surfaceHeight > 0 && displayHeight > 0
                && surfaceHeight < Math.round(displayHeight * 0.80f);
    }

    private static boolean isBoundedSurface(Window window) {
        View decor = window.getDecorView();
        if (decor == null || decor.getHeight() <= 0) {
            return false;
        }
        DisplayMetrics metrics = new DisplayMetrics();
        try {
            window.getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        } catch (Throwable ignored) {
            metrics.heightPixels = decor.getRootView().getHeight();
        }
        return isBoundedSurface(decor.getHeight(), metrics.heightPixels);
    }

    private static State stateFor(Window window) {
        synchronized (STATES) {
            State state = STATES.get(window);
            if (state == null) {
                state = new State();
                STATES.put(window, state);
            }
            return state;
        }
    }

    /** Host-test entry: resolves the root itself, then runs one normal apply pass. */
    private static boolean applyMiuiLocalBlur(Window window, View decor, int radiusPx,
            int customOpacity, State state) {
        ++state.pass;
        return applyMiuiLocalBlur(window, decor, resolveKeyboardRoot(decor, state),
                radiusPx, customOpacity, state);
    }

    private static boolean applyMiuiLocalBlur(Window window, View decor, View root, int radiusPx,
            int customOpacity, State state) {
        boolean applied = applyKeyboardLocalBlur(window, decor, root, radiusPx, customOpacity, state);
        boolean navigationApplied = false;
        if (applied && state.navigationEnabled) {
            Drawable theme = state.localBlurDrawable != null
                    ? state.localOriginalBackground : root == null ? null : root.getBackground();
            resolveNavigation(root, theme, state);
            if (state.navigation.blurFailureListener == null) {
                state.navigation.blurFailureListener = blurFailureListener(window, state);
            }
            Object previousNavBlur = state.navigation.blur;
            navigationApplied = state.navigation.update(root, state.navInput, state.navTint, radiusPx);
            if (navigationApplied && state.navigation.blur != null
                    && state.navigation.blur != previousNavBlur) {
                state.blurCommitPending = true;
            }
            if (!navigationApplied && state.navInput != null && NavigationSurface.supportsTint(state.navTint)
                    && !"strip backdrop unavailable".equals(state.navReason)) {
                state.navReason = "strip backdrop unavailable";
                Log.i(TAG, "navigation kept stock: " + state.navReason);
            }
        } else {
            state.navigation.clear();
            if (applied && !"disabled by setting".equals(state.navReason)) {
                state.navReason = "disabled by setting";
                Log.i(TAG, "navigation kept stock: disabled by setting");
            }
        }
        // Only join contours after the navigation backdrop actually exists. Reconfigure
        // on ownership transitions, including clone/backend failure after an earlier join.
        if (state.navigationJoined != navigationApplied) {
            state.navigationJoined = navigationApplied;
            if (applied) {
                applied = applyKeyboardLocalBlur(window, decor, root, radiusPx, customOpacity, state);
                if (!applied) {
                    state.navigationJoined = navigationApplied = false;
                    state.navigation.clear();
                }
            }
        }
        if (state.settingsLoaded) {
            boolean wantGlass = applied && navigationApplied && root != null
                    && KEYBOARD_ROOT_TAG.equals(root.getTag());
            // Window navigation styling is owned per transition. Gboard's own nav-color
            // refresh is re-styled by the rra.f hook; layouts (configuration/inset changes)
            // re-assert it here. A stable frame performs no Window reads or writes.
            if (wantGlass) {
                if (!Boolean.TRUE.equals(state.seamlessGlass) || state.seamlessWindowAlpha >= 0
                        || state.structurePass == state.pass) {
                    state.seamlessWindowAlpha = -1;
                    if (!GboardSeamlessNavBarRuntime.onFrostedSurfaceApplied(window)) {
                        // Keep the panel blur, but do not retry an unsupported Window every draw.
                        // A later show/configure/layout refresh may admit navigation again.
                        state.navigationEnabled = state.navigationJoined = false;
                        state.navigation.clear();
                        state.seamlessGlass = Boolean.FALSE;
                        GboardSeamlessNavBarRuntime.restore(window);
                        return applyKeyboardLocalBlur(window, decor, root, radiusPx, customOpacity, state);
                    }
                    state.seamlessGlass = Boolean.TRUE;
                }
            } else if (applied) {
                reconcileWindowStrip(window, root, customOpacity, state);
            } else {
                releaseWindowNavigation(window, state);
            }
        }
        return applied;
    }

    /**
     * Below {@link #STOCK_STRIP_SDK} a docked keyboard usually has no InputView padding to take
     * over, so the opaque strip is the Window color. Follow the panel's alpha there; a system-drawn
     * strip keeps its color but has no local blur. A stable frame performs no Window writes.
     */
    private static void reconcileWindowStrip(Window window, View root, int customOpacity, State state) {
        int alpha = state.navigationEnabled ? windowStripAlpha(root, customOpacity, state) : -1;
        if (alpha < 0) {
            releaseWindowNavigation(window, state);
            return;
        }
        if (Boolean.TRUE.equals(state.seamlessGlass) && state.seamlessWindowAlpha == alpha
                && state.structurePass != state.pass) {
            return;
        }
        if (GboardSeamlessNavBarRuntime.onWindowStripApplied(window, alpha)) {
            state.seamlessGlass = Boolean.TRUE;
            state.seamlessWindowAlpha = alpha;
            return;
        }
        // Keep the panel, but do not retry an unsupported Window on every draw.
        state.navigationEnabled = false;
        releaseWindowNavigation(window, state);
    }

    private static void releaseWindowNavigation(Window window, State state) {
        state.seamlessWindowAlpha = -1;
        if (Boolean.FALSE.equals(state.seamlessGlass)) return;
        GboardSeamlessNavBarRuntime.restore(window);
        state.seamlessGlass = Boolean.FALSE;
    }

    /** The alpha the Window strip should take, or -1 when stock should keep it. */
    private static int windowStripAlpha(View root, int customOpacity, State state) {
        if (!NavigationSurface.usesWindowStrip(root)) return -1;
        Drawable theme = state.localBlurDrawable != null
                ? state.localOriginalBackground : root.getBackground();
        // BOS 1.5.12: the panel bottom is now full density (density
        // gradient), so the strip under it is full density too and the
        // two merge with no boundary; stock colour is kept.
        int alpha = customOpacity >= 0 ? OPAQUE
                : effectiveAlpha(navigationTint(root, theme, state));
        return alpha >= 0 ? alpha : -1;
    }

    private static int effectiveAlpha(Drawable drawable) {
        if (drawable == null) return -1;
        int alpha = drawable.getAlpha();
        if (drawable instanceof GradientDrawable gradient && gradient.getColor() != null) {
            int color = gradient.getColor().getColorForState(gradient.getState(),
                    gradient.getColor().getDefaultColor());
            return Math.round(alpha * Color.alpha(color) / (float) OPAQUE);
        }
        return alpha;
    }

    /** Holds the Window weakly: a State is the value of a WeakHashMap keyed by it. */
    private static Consumer<Throwable> blurFailureListener(Window window, State state) {
        WeakReference<Window> reference = new WeakReference<>(window);
        return failure -> {
            // The panel and the strip can both fail in one frame; that is one failed session.
            if (!state.blurDrawFailureCounted) {
                state.blurDrawFailureCounted = true;
                BLUR_DRAW_FAILURES.incrementAndGet();
            }
            Window current = reference.get();
            View decor = current == null ? null : current.getDecorView();
            // Called from draw: leave restoring the View tree to the next message.
            // BOS 1.5.41: a blur draw failure must not disable() the
            // session to the opaque stock panel (the full-frost
            // relapse Bos reported). Mark local blur unavailable for
            // this process, drop the blur layer, and let the next
            // pre-draw paint the opacity chrome panel instead.
            if (decor != null) {
                decor.post(() -> cleanupStep(() -> {
                    if (!isCurrent(current, state)) return;
                    state.localBlurUnavailable = true;
                    state.localBlurUnavailableRoot = state.localBlurView;
                    state.localBlurFailedOnce = true;
                    localBlurUnavailableCrossBlur =
                            canUseBackgroundBlur(current.getContext()) ? 1 : 0;
                    restoreLocalBackground(state);
                    state.structureDirty = true;
                    decor.invalidate();
                }));
            }
            Log.w(TAG, "blur drawable failed to draw; opacity chrome for this process",
                    failure);
        };
    }

    /** Resolves the navigation admission and tint once per apply pass. */
    private static void resolveNavigation(View root, Drawable original, State state) {
        if (state.navPass == state.pass && state.navRoot == root && state.navOriginal == original) return;
        state.navPass = state.pass;
        state.navRoot = root;
        state.navOriginal = original;
        state.navInput = state.navigationEnabled
                ? NavigationSurface.navigationInput(root, state.location, state.inputLocation) : null;
        state.navTint = state.navInput == null ? null : navigationTint(root, original, state);
        String reason = !state.navigationEnabled ? "disabled by setting"
                : state.navInput == null ? NavigationSurface.rejectReason
                : !NavigationSurface.supportsTint(state.navTint) ? "unsupported tint " + describe(state.navTint)
                : null;
        if (!java.util.Objects.equals(reason, state.navReason)) {
            state.navReason = reason;
            Log.i(TAG, reason == null ? "navigation admitted" : "navigation kept stock: " + reason);
        }
    }

    private static String describe(Drawable drawable) {
        if (drawable == null) return "null";
        if (drawable instanceof GradientDrawable gradient) {
            return "GradientDrawable shape=" + gradient.getShape() + " color="
                    + (gradient.getColor() != null) + " state=" + (drawable.getConstantState() != null);
        }
        return drawable.getClass().getName();
    }

    private static Drawable navigationTheme(View root, State state) {
        // Same answer as a depth-first search of root for the first visible body area with a
        // background, served from the discovered surface targets (kept in DFS order).
        if (root == null || root.getVisibility() != View.VISIBLE) return null;
        for (int i = 0; i < state.targets.size(); i++) {
            Target target = state.targets.get(i);
            if ((target.kinds & TARGET_SURFACE) == 0
                    || !target.tag.contains(".keyboard-body-area")) continue;
            View view = target.view.get();
            if (view == null || view.getBackground() == null) continue;
            if (visibleWithin(view, root)) return view.getBackground();
        }
        return null;
    }

    private static boolean visibleWithin(View view, View root) {
        View current = view;
        while (current != null) {
            if (current.getVisibility() != View.VISIBLE) return false;
            if (current == root) return true;
            current = current.getParent() instanceof View parent ? parent : null;
        }
        return false;
    }

    private static Drawable navigationTint(View root, Drawable theme, State state) {
        // BOS 1.5.10: in custom-transparency mode the root alone paints the
        // panel (see applySurfaceOpacity), so the strip continues the root
        // tint/alpha, not the now-transparent body surface.
        if (state.customOpacity >= 0 && state.rootOnlyPanel) {
            return opacityTarget(theme);
        }
        // Official color themes may intentionally give the outline/header a different
        // shade. Continue the key area's actual palette and its live color filter.
        Drawable body = navigationTheme(root, state);
        return opacityTarget(body != null ? body : theme);
    }

    private static boolean applyKeyboardLocalBlur(Window window, View decor, View keyboardRoot,
            int radiusPx, int customOpacity, State state) {
        // BOS 1.5.28: known-unavailable local blur (ColorOS) must not
        // re-run reflection/exception/logging on every pre-draw. The
        // opacity-only fallback in applyUnlocked paints the panel.
        if (state.localBlurFailedOnce
                || (state.localBlurUnavailable
                && state.localBlurUnavailableRoot == keyboardRoot)
                || (localBlurUnavailableCrossBlur >= 0
                && localBlurUnavailableCrossBlur
                        == (canUseBackgroundBlur(window.getContext()) ? 1 : 0))) {
            state.localBlurUnavailable = true;
            return false;
        }
        try {
            if (keyboardRoot == null) return false;
            // Surface targets (and the navigation body tint) come from one discovery.
            ensureTargets(decor, keyboardRoot, state);
            // A theme can replace the background on the same View. Never use our own
            // composite as a new theme source or stack another blur layer on it.
            if (state.localBlurDrawable != null
                    && (state.localBlurView != keyboardRoot
                    || keyboardRoot.getBackground() != state.localCombinedBackground
                    || movedToAnotherWindow(keyboardRoot, state.localBlurWindowToken))) {
                restoreLocalBackground(state);
            }
            if (state.chromeView == keyboardRoot
                    && keyboardRoot.getBackground() == state.chromeCombined) {
                restoreGlassChrome(state);
            }
            Drawable original = state.localBlurView == keyboardRoot
                    && state.localBlurDrawable != null
                    ? state.localOriginalBackground : keyboardRoot.getBackground();
            // BOS 1.5.27: reuse the resolved shape on stable frames
            // instead of allocating/reading the outline every pre-draw.
            GboardFrostedGlassShape shape;
            if (!state.structureDirty && state.cachedShape != null
                    && state.cachedShapeSource == original
                    && state.cachedShapeW == keyboardRoot.getWidth()
                    && state.cachedShapeH == keyboardRoot.getHeight()) {
                shape = state.cachedShape;
            } else {
                shape = GboardFrostedGlassShape.resolve(keyboardRoot, original);
                state.cachedShape = shape;
                state.cachedShapeSource = original;
                state.cachedShapeW = keyboardRoot.getWidth();
                state.cachedShapeH = keyboardRoot.getHeight();
            }
            if (shape == null) return false;
            GboardFrostedGlassShape themed = keepThemeCorners(keyboardRoot, original, shape, state);
            boolean keptCorners = themed != shape;
            shape = themed;
            // The lower edge is internal when the glass continues into the nav area.
            // Use a session-owned shape; never rewrite the theme or its saved radii.
            boolean joined = false;
            if (state.navigationEnabled && state.navigationJoined) {
                resolveNavigation(keyboardRoot, original, state);
                joined = state.navInput != null && NavigationSurface.supportsTint(state.navTint)
                        && keyboardRoot.getWidth() == state.navInput.getWidth()
                        && shape.bounds.left == 0 && shape.bounds.top == 0
                        && shape.bounds.right == keyboardRoot.getWidth()
                        && shape.bounds.bottom == keyboardRoot.getHeight()
                        && (shape.bottomLeft > 0 || shape.bottomRight > 0);
            }
            if (joined) shape = shape.withoutBottomCorners();
            applyThemeOpacity(decor, keyboardRoot, customOpacity, state);
            if (state.localRenderNode != null && state.localRenderRoot == keyboardRoot
                    && state.localRadiusPx == radiusPx && shape.sameGeometry(state.localShape)) {
                return state.applied;
            }
            if (state.localBlurView == keyboardRoot && state.localBlurDrawable != null) {
                if (state.localCombinedBackground instanceof ThemeBlurBackground bg) {
                    bg.setFlatPanel(customOpacity >= 0);
                    bg.setBlurStrength(state.blurStrength);
                    bg.setZonedFrost(state.zonedFrost);
                    bg.setFrostStyle(state.frostStyle);
                    bg.setPanelAlpha(state.customOpacity);
                }
                if (state.localRadiusPx != radiusPx || !shape.sameGeometry(state.localShape)) {
                    configureBlurDrawable(state.localBlurDrawable, radiusPx, shape, customOpacity >= 0);
                    ((ThemeBlurBackground) state.localCombinedBackground).updateBounds(
                            shape, keyboardRoot.getWidth(), keyboardRoot.getHeight(),
                            joined || keptCorners, state.blurStrength, state.zonedFrost);
                    state.localRadiusPx = radiusPx;
                    state.localShape = shape;
                    keyboardRoot.invalidate();
                    keyboardRoot.invalidateOutline();
                }
                return true;
            }
            Object blurDrawable = null;
            state.localBlurAttempts++;
            try {
                blurDrawable = createBackgroundBlurDrawable(keyboardRoot, radiusPx, shape, customOpacity >= 0);
            } catch (ReflectiveOperationException unavailable) {
                // OEM RenderNode is a separate fallback, not a reason to invent geometry.
            }
            if (blurDrawable != null) {
                // A previous backend may have covered a larger surface. Do not leave it
                // underneath a newly available keyboard-local drawable.
                if (state.localRenderNode != null || state.windowBackgroundChanged) {
                    clearRenderNode(state);
                    window.setBackgroundBlurRadius(0);
                    state.windowBlurApplied = false;
                    if (state.windowBackgroundChanged) {
                        window.setBackgroundDrawable(state.originalWindowBackground);
                        state.windowBackgroundChanged = false;
                    }
                }
                ThemeBlurBackground combined = new ThemeBlurBackground(original, (Drawable) blurDrawable,
                        state.blurStrength, state.zonedFrost);
                combined.updateBounds(shape, keyboardRoot.getWidth(), keyboardRoot.getHeight(),
                        joined || keptCorners, state.blurStrength, state.zonedFrost);
                combined.setFrostStyle(state.frostStyle);
                combined.setPanelAlpha(customOpacity);
                combined.setFlatPanel(customOpacity >= 0);
                combined.setBlurFailureListener(blurFailureListener(window, state));
                keyboardRoot.setBackground(combined);
                keyboardRoot.invalidate();
                state.localBlurView = keyboardRoot;
                state.localBlurWindowToken = keyboardRoot.getWindowToken();
                state.localBlurDrawable = blurDrawable;
                state.localOriginalBackground = original;
                state.localCombinedBackground = combined;
                state.localRadiusPx = radiusPx;
                state.localShape = shape;
                state.blurCommitPending = true;
                state.applied = true;
                // The opacity pass above ran before this background existed.
                applyMarginTint(keyboardRoot, state);
                Log.i(TAG, "applied local radius=" + radiusPx + " corners="
                        + shape.topLeft + "," + shape.topRight + ","
                        + shape.bottomLeft + "," + shape.bottomRight);
                return true;
            }
            View rootDecor = keyboardRoot.getRootView();
            if (rootDecor == null) {
                return false;
            }
            Field renderNodeField = View.class.getDeclaredField("mRenderNode");
            renderNodeField.setAccessible(true);
            Object renderNode = renderNodeField.get(rootDecor);
            if (renderNode == null) {
                return false;
            }
            Class<?> renderNodeClass = renderNode.getClass();
            Method setMode = renderNodeClass.getDeclaredMethod(
                    "setBackgroundBlurMode", int.class);
            Method setRadius = renderNodeClass.getDeclaredMethod(
                    "setBackgroundBlurRadius", int.class);
            Method setScale = renderNodeClass.getDeclaredMethod(
                    "setBackgroundBlurScaleRatio", float.class);
            Method setPath = renderNodeClass.getDeclaredMethod(
                    "setMiBackgroundBlurPath", Path.class);
            setMode.setAccessible(true);
            setRadius.setAccessible(true);
            setScale.setAccessible(true);
            setPath.setAccessible(true);
            int[] keyboardLocation = new int[2];
            int[] decorLocation = new int[2];
            keyboardRoot.getLocationInWindow(keyboardLocation);
            rootDecor.getLocationInWindow(decorLocation);
            float left = keyboardLocation[0] - decorLocation[0];
            float top = keyboardLocation[1] - decorLocation[1];
            Path blurPath = shape.path(left, top);
            // Save before the first mutation so even a partially failing OEM call is cleaned up.
            state.localBlurView = rootDecor;
            state.localRenderNode = renderNode;
            boolean modeApplied = Boolean.TRUE.equals(setMode.invoke(renderNode, 1));
            boolean radiusApplied = Boolean.TRUE.equals(setRadius.invoke(renderNode, radiusPx));
            setScale.invoke(renderNode, 0.5f);
            setPath.invoke(renderNode, blurPath);
            try {
                Method enhance = renderNodeClass.getDeclaredMethod(
                        "setMiBackgroundBlurEnhanceFlag", int.class);
                enhance.setAccessible(true);
                enhance.invoke(renderNode, 1);
            } catch (Throwable ignored) {
                // Enhancement is optional; mode + radius own the effect.
            }
            // Xiaomi's RenderNode path only becomes a backdrop sample when the Window
            // compositor blur is enabled as well. The path above clips it to the keyboard root.
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            window.setBackgroundBlurRadius(radiusPx);
            state.windowBlurApplied = true;
            rootDecor.invalidate();
            state.localBlurView = rootDecor;
            state.localRenderNode = renderNode;
            state.applied = modeApplied || radiusApplied;
            if (state.applied) {
                state.localRenderRoot = keyboardRoot;
                state.localRadiusPx = radiusPx;
                state.localShape = shape;
            }
            if (!state.applied) {
                state.localBlurUnavailable = true;
                state.localBlurUnavailableRoot = keyboardRoot;
                localBlurUnavailableCrossBlur =
                        canUseBackgroundBlur(window.getContext()) ? 1 : 0;
            }
            return state.applied;
        } catch (Throwable throwable) {
            // BOS 1.5.28: log once per opening, not per frame.
            if (!state.localBlurUnavailable) {
                Log.w(TAG, "clipped blur unavailable: "
                        + throwable.getClass().getSimpleName(), throwable);
            }
            state.localBlurUnavailable = true;
            state.localBlurUnavailableRoot = keyboardRoot;
            localBlurUnavailableCrossBlur =
                    canUseBackgroundBlur(window.getContext()) ? 1 : 0;
            return false;
        }
    }

    private static Object createBackgroundBlurDrawable(View target, int radiusPx,
            GboardFrostedGlassShape shape, boolean flatPanel)
            throws ReflectiveOperationException {
        if (BLUR_DRAW_FAILURES.get() >= MAX_BLUR_DRAW_FAILURES) return null;
        Method getViewRoot = View.class.getDeclaredMethod("getViewRootImpl");
        getViewRoot.setAccessible(true);
        Object viewRoot = getViewRoot.invoke(target);
        if (viewRoot == null) {
            return null;
        }
        Method create = viewRoot.getClass().getDeclaredMethod("createBackgroundBlurDrawable");
        create.setAccessible(true);
        Object drawable = create.invoke(viewRoot);
        if (!(drawable instanceof Drawable)) {
            return null;
        }
        configureBlurDrawable(drawable, radiusPx, shape, flatPanel);
        Method setVisible = drawable.getClass().getDeclaredMethod(
                "setVisible", boolean.class, boolean.class);
        setVisible.setAccessible(true);
        setVisible.invoke(drawable, true, false);
        return drawable;
    }

    /**
     * A blur drawable reports to the ViewRootImpl that created it, and the Window token is unique
     * per ViewRootImpl. A root re-added to a new one must get a new drawable; a momentarily
     * detached root has no token and keeps what it has.
     */
    private static boolean movedToAnotherWindow(View view, Object token) {
        Object current = view.getWindowToken();
        return current != null && current != token;
    }

    private static void configureBlurDrawable(Object drawable, int radiusPx,
            GboardFrostedGlassShape shape, boolean flatPanel)
            throws ReflectiveOperationException {
        Method setRadius = drawable.getClass().getDeclaredMethod("setBlurRadius", int.class);
        setRadius.setAccessible(true);
        setRadius.invoke(drawable, radiusPx);
        try {
            Method setCorners = drawable.getClass().getDeclaredMethod("setCornerRadius",
                    float.class, float.class, float.class, float.class);
            setCorners.setAccessible(true);
            setCorners.invoke(drawable, shape.topLeft, shape.topRight,
                    flatPanel ? 0f : shape.bottomLeft,
                    flatPanel ? 0f : shape.bottomRight);
        } catch (NoSuchMethodException unavailable) {
            if (!shape.isUniform()) throw unavailable;
            Method setCorner = drawable.getClass().getDeclaredMethod("setCornerRadius", float.class);
            setCorner.setAccessible(true);
            setCorner.invoke(drawable, shape.topLeft);
        }
    }

    private static View findKeyboardRoot(View decor) {
        View root = findUsableViewWithTag(decor, KEYBOARD_ROOT_TAG);
        return root != null ? root : findUsableViewWithTag(decor, FLOATING_KEYBOARD_ROOT_TAG);
    }

    /**
     * Reuses the last root while the structure is unchanged. A docked/floating switch,
     * reinflate or new root is laid out (structureDirty) or detaches the old root; a tag
     * that appears later without layout is still found because a miss searches every pass.
     */
    private static View resolveKeyboardRoot(View decor, State state) {
        View cached = state.rootCache;
        if (!state.structureDirty && cached != null && state.rootCacheTag != null
                && state.rootCacheTag.equals(cached.getTag())
                && cached.isAttachedToWindow() && isUsableRoot(cached)
                && cached.getRootView() == decor) {
            return cached;
        }
        View root = findKeyboardRoot(decor);
        state.rootCache = root;
        state.rootCacheTag = root == null ? null : root.getTag();
        return root;
    }

    private static boolean canUseWindowShape(Window window, View root,
            GboardFrostedGlassShape shape) {
        return canUseWindowShape(window, root, shape, new int[2]);
    }

    private static boolean canUseWindowShape(Window window, View root,
            GboardFrostedGlassShape shape, int[] location) {
        if (root == null || shape == null || !shape.isUniform()) return false;
        View decor = window.getDecorView();
        root.getLocationInWindow(location);
        return location[0] == 0 && location[1] == 0
                && shape.bounds.left == 0 && shape.bounds.top == 0
                && shape.bounds.right == decor.getWidth() && shape.bounds.bottom == decor.getHeight();
    }

    /**
     * Preserve the theme outline, except at a validated internal navigation join or where the
     * theme's corners were kept over a plain color ({@link #keepThemeCorners}).
     */
    private static final class ThemeBlurBackground extends GboardFrostedGlassLayerDrawable {
        private final Drawable theme;
        private Path joinedPath;
        private Path shapePath;
        private Drawable marginTint;
        private final Rect marginHole = new Rect();
        // BOS 1.5.17: flat (custom-transparency) mode expands the blur
        // and chrome to the full panel bounds (see TelegramGlassChrome).
        private boolean flatPanel;
        private Drawable themeColorSource;
        private int themeColorValue = -1;
        private GboardFrostedGlassShape lastShape;
        private int lastWidth;
        private int lastHeight;

        ThemeBlurBackground(Drawable theme, Drawable blur, int blurStrength, boolean zonedFrost) {
            super(theme == null ? new Drawable[]{blur, new TelegramGlassChrome(blurStrength, zonedFrost)}
                    : new Drawable[]{theme, blur, new TelegramGlassChrome(blurStrength, zonedFrost)}, blur);
            this.theme = theme;
        }

        /** {@code ownOutline}: the outline follows {@code shape}, not the theme layer. */
        void updateBounds(GboardFrostedGlassShape shape, int width, int height, boolean ownOutline,
                int blurStrength, boolean zonedFrost) {
            lastShape = shape;
            lastWidth = width;
            lastHeight = height;
            // BOS 1.5.18: flat panel outline is the full panel, top
            // corners rounded, bottom square so it merges into the bar.
            shapePath = flatPanel ? flatPath(shape, width, height) : shape.path(0, 0);
            joinedPath = ownOutline || flatPanel ? shapePath : null;
            // Blur is the layer before the glass chrome (last layer).
            // BOS 1.5.17: in flat mode the blur covers the full panel,
            // not only the inset shape rectangle: Bos screenshots
            // 2026-12-18 measured the inset rectangle (x 64..879 of
            // 939, from under the emoji strip down) at RGB 244,245,250
            // against 238,239,244 outside it - the white square. The
            // glass stack existed only inside shape.bounds, so its
            // edges drew the contour no container suppression could
            // remove. Full-bounds blur+chrome makes one uniform panel.
            applyLayerInsets(shape, width, height);
            Drawable last = getDrawable(getNumberOfLayers() - 1);
            if (last instanceof TelegramGlassChrome glass) {
                glass.setShape(shape);
                glass.setBlurStrength(blurStrength);
                glass.setZonedFrost(zonedFrost);
                // BOS 1.5.47: theme colour follows the selected theme.
                if (theme != null && themeColorSource != theme) {
                    themeColorSource = theme;
                    themeColorValue = sampleThemeColorStandalone(theme);
                }
                glass.setThemeColor(themeColorValue);
            }
        }

        void setBlurStrength(int blurStrength) {
            Drawable last = getDrawable(getNumberOfLayers() - 1);
            if (last instanceof TelegramGlassChrome glass) glass.setBlurStrength(blurStrength);
        }

        void setZonedFrost(boolean zonedFrost) {
            Drawable last = getDrawable(getNumberOfLayers() - 1);
            if (last instanceof TelegramGlassChrome glass) glass.setZonedFrost(zonedFrost);
        }

        void setFrostStyle(int frostStyle) {
            Drawable last = getDrawable(getNumberOfLayers() - 1);
            if (last instanceof TelegramGlassChrome glass) glass.setFrostStyle(frostStyle);
        }

        void setPanelAlpha(int panelAlpha) {
            Drawable last = getDrawable(getNumberOfLayers() - 1);
            if (last instanceof TelegramGlassChrome glass) glass.setPanelAlpha(panelAlpha);
        }

        /** BOS 1.5.11: custom-transparency panels get the flat, edge-free chrome. */
        void setFlatPanel(boolean flat) {
            // BOS 1.5.27: this runs on every pre-draw pass; an unchanged
            // mode must not invalidate, or the keyboard redraws forever
            // and scrolling content behind the glass stutters.
            if (flat == flatPanel && lastShape != null) return;
            flatPanel = flat;
            Drawable last = getDrawable(getNumberOfLayers() - 1);
            if (last instanceof TelegramGlassChrome glass) glass.setFlatPanel(flat);
            // Re-apply the layer insets for the new mode (BOS 1.5.17/1.5.18).
            if (lastShape != null && lastWidth > 0 && lastHeight > 0) {
                shapePath = flat ? flatPath(lastShape, lastWidth, lastHeight)
                        : lastShape.path(0, 0);
                if (flat) joinedPath = shapePath;
                applyLayerInsets(lastShape, lastWidth, lastHeight);
            }
            invalidateSelf();
        }


        /**
         * BOS 1.5.18: Bos screenshot after 1.5.17 still showed the
         * outline (measured 224,225,230 in the side margins against
         * 226,227,232 inside the shape) and new rounded bottom
         * corners. Cause: blur+chrome were expanded to the full panel
         * in 1.5.17, but the theme layer under them still painted
         * only inside the inset shape rectangle, so the inside kept
         * one extra fill layer; and the chrome fill was clipped by
         * the shape's rounded radii at the full bounds, rounding the
         * bottom corners against the bar. Fix: in flat mode expand
         * the theme layer by the shape margins (negative insets) so
         * it fills the whole panel like blur+chrome, and clip the
         * chrome/blur/outline with square bottom corners. The
         * approved bottom gradient and bar colour are unchanged.
         */
        private void applyLayerInsets(GboardFrostedGlassShape shape, int width, int height) {
            if (flatPanel) {
                setLayerInset(getNumberOfLayers() - 2, 0, 0, 0, 0);
                if (theme != null) {
                    setLayerInset(0, -shape.bounds.left, -shape.bounds.top,
                            -(width - shape.bounds.right),
                            -(height - shape.bounds.bottom));
                }
            } else {
                setLayerInset(getNumberOfLayers() - 2, shape.bounds.left, shape.bounds.top,
                        width - shape.bounds.right, height - shape.bounds.bottom);
                if (theme != null) setLayerInset(0, 0, 0, 0, 0);
            }
        }

        /** Full-panel path: shape top corners, square bottom (BOS 1.5.18). */
        private static Path flatPath(GboardFrostedGlassShape shape, int width, int height) {
            Path path = new Path();
            path.addRoundRect(new RectF(0, 0, width, height),
                    new float[]{shape.topLeft, shape.topLeft,
                            shape.topRight, shape.topRight, 0f, 0f, 0f, 0f},
                    Path.Direction.CW);
            return path;
        }

        /** Sets or clears ({@code tint == null}) the margin fill; true when it changed. */
        boolean setMargin(Drawable tint, Rect hole) {
            if (tint == null) {
                boolean had = marginTint != null;
                marginTint = null;
                return had;
            }
            boolean changed = marginTint != tint || !marginHole.equals(hole);
            marginTint = tint;
            marginHole.set(hole);
            return changed;
        }

        @Override public void draw(Canvas canvas) {
            super.draw(canvas);
            Drawable tint = marginTint;
            if (tint == null) return;
            int saved = canvas.save();
            try {
                // After the blur layer, like the keyboard's own body surface.
                if (shapePath != null) canvas.clipPath(shapePath);
                canvas.clipOutRect(marginHole);
                tint.setBounds(getBounds());
                tint.draw(canvas);
            } catch (Throwable ignored) {
                // Runs during the View traversal, outside every lifecycle boundary.
            } finally {
                canvas.restoreToCount(saved);
            }
        }

        @Override public void getOutline(Outline outline) {
            try {
                if (joinedPath != null) outline.setPath(joinedPath);
                else if (theme != null) theme.getOutline(outline);
                else outline.setEmpty();
            } catch (Throwable ignored) {
                // Runs during the View traversal, outside every lifecycle boundary.
                outline.setEmpty();
            }
        }
    }


    /**
     * Telegram bottom-bar glass chrome, drawn over the blurred/translucent
     * panel and under the keys: a tinted frosted fill (deep blue-grey in the
     * dark theme, milky white in the light theme, like Telegram's floating
     * tab bar), a soft top sheen, a thin lit rim and depth at the bottom
     * edge. Keys stay flat stock, no overlay. Pure local rendering.
     */
    static final class TelegramGlassChrome extends Drawable {
        private GboardFrostedGlassShape shape;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int alpha = OPAQUE;
        private int blurStrength;
        // BOS 1.5.11: in custom-transparency mode the panel is one flat
        // layer (1.5.10); the chrome's sheen, rim and bevel drew a faint
        // rectangle outline over it and whitened the top strip (Bos
        // screenshot 2026-12-18). Flat mode keeps only the frosted fill,
        // at the same density, with no gradient and no edge strokes.
        // BOS 1.5.12 (Bos spec 2026-12-18): flat mode gains a density
        // gradient in the lower panel only. From the middle of the F row
        // (second key row, ~52% of panel height) upward the fill is
        // exactly the 1.5.11 flat density. Below that it deepens along a
        // smoothstep curve (zero slope at both ends, sampled into many
        // stops so there is no kink or banding) to full density in the
        // measured navigation-bar colour at the lower edge of the
        // spacebar row (~93%, BOS 1.5.13), and stays full from
        // there to the bottom edge, so the panel bottom merges into the
        // bottom bar with no visible boundary. Same in light and dark.
        private boolean flatPanel;
        // BOS 1.5.30 zoned frost (Bos spec 2026-12-18): toggle between
        // frost by zones (full bar colour at the bottom, softer through
        // the Z row, barely visible up to the A row, then the previous
        // flat look above) and the previous look. The Blur lift veil
        // experiments (1.5.25-1.5.29) are removed.
        private boolean zonedFrost;
        // BOS 1.5.44: 0 fade after ASD, 1 fade at toolbar.
        private int frostStyle;
        // BOS 1.5.47: sampled colour of the selected Gboard theme
        // background (-1 = unknown, measured stock colours used).
        // Bos 2026-12-18 22:00: changing the keyboard theme broke
        // the merge with the bottom bar, because the gradient
        // bottom was hardcoded to the System Auto colours. The
        // bottom now is the theme colour itself and dark/light
        // follows its luminance, so Default Dark on a light
        // system and colour themes merge too.
        private int themeColor = -1;
        private LinearGradient flatGradient;
        // BOS 1.5.34: Custom transparency alpha (0-255, -1 = theme),
        // kept in sync for diagnostics; the approved panel stack
        // (theme layer + this chrome) carries the density again.
        private int panelAlpha = -1;
        private float flatGradientTop;
        private float flatGradientBottom;
        private int flatGradientKey;
        // BOS 1.5.27: draw geometry is cached per bounds/shape/flat mode.
        // Allocating Path/RectF/radii and re-clipping fresh paths on every
        // draw made each keyboard frame pay stencil setup again.
        private final RectF drawRect = new RectF();
        private final RectF drawFillRect = new RectF();
        private final Path drawPath = new Path();
        private final Path rimPath = new Path();
        private final Path bevelPath = new Path();
        private long drawPathKey;
        private boolean drawPathReady;
        // BOS 1.5.42: outline shaders cached per bounds/theme/alpha
        // (two fresh LinearGradients per draw before), and a draw
        // counter for the diagnostic dump.
        private LinearGradient outlineGradient;
        private LinearGradient bevelGradient;
        private long outlineGradientKey;
        int drawCount;

        TelegramGlassChrome(int blurStrength, boolean zonedFrost) {
            this.blurStrength = Math.max(0, Math.min(100, blurStrength));
            this.zonedFrost = zonedFrost;
        }

        void setZonedFrost(boolean zonedFrost) {
            if (zonedFrost != this.zonedFrost) {
                this.zonedFrost = zonedFrost;
                invalidateSelf();
            }
        }

        void setFrostStyle(int frostStyle) {
            int next = frostStyle == 1 ? 1 : 0;
            if (next != this.frostStyle) {
                this.frostStyle = next;
                invalidateSelf();
            }
        }

        void setThemeColor(int themeColor) {
            if (themeColor != this.themeColor) {
                this.themeColor = themeColor;
                flatGradient = null;
                outlineGradient = null;
                invalidateSelf();
            }
        }

        void setPanelAlpha(int panelAlpha) {
            if (panelAlpha != this.panelAlpha) {
                this.panelAlpha = panelAlpha;
                invalidateSelf();
            }
        }

        void setBlurStrength(int blurStrength) {
            int next = Math.max(0, Math.min(100, blurStrength));
            if (next != this.blurStrength) {
                this.blurStrength = next;
                invalidateSelf();
            }
        }

        void setShape(GboardFrostedGlassShape shape) {
            // BOS 1.5.27: ensureGlassChrome re-resolves the shape on every
            // pre-draw pass. Invalidating for an identical shape kept the
            // IME in a perpetual redraw loop (glass stutter while the app
            // behind it scrolls), so only a real geometry change redraws.
            if (this.shape != null && this.shape.sameGeometry(shape)) return;
            this.shape = shape;
            drawPathReady = false;
            invalidateSelf();
        }

        void setFlatPanel(boolean flat) {
            if (flat == flatPanel) return;
            flatPanel = flat;
            drawPathReady = false;
            invalidateSelf();
        }

        @Override public void draw(Canvas canvas) {
            drawCount++;
            GboardFrostedGlassShape current = shape;
            Rect bounds = getBounds();
            if (current == null || bounds.isEmpty()) return;
            try {
                float density = Math.max(1f, bounds.width() / 360f);
                RectF rect = drawRect;
                rect.set(current.bounds);
                rect.offset(bounds.left, bounds.top);
                float[] radii = current.pathRadii();
                // BOS 1.5.18: flat fill reaches the panel bottom, so
                // its bottom corners stay square and merge into the
                // bar; the shape radii rounded them (Bos screenshot).
                if (flatPanel) radii[4] = radii[5] = radii[6] = radii[7] = 0f;
                // A docked keyboard is square at the bottom; the tile look lives on the
                // top edge, so give square top corners a small radius for the rim only.
                if (radii[0] == 0 && radii[2] == 0) {
                    float r = 26f * density;
                    radii[0] = radii[1] = radii[2] = radii[3] = r;
                }
                // BOS 1.5.17: in flat mode the fill covers the full
                // panel bounds, not only the inset shape rectangle
                // whose edges drew Bos's white-square contour
                // (measured 244,245,250 inside vs 238,239,244
                // outside, 2026-12-18). The gradient shader stays
                // anchored to the shape rect, so the approved bottom
                // density gradient and bar colour are unchanged; the
                // area above/around the shape simply continues the
                // flat top density to the panel edges.
                RectF fillRect = flatPanel ? drawFillRect : rect;
                if (flatPanel) fillRect.set(bounds);
                long pathKey = ((long) bounds.left << 48) ^ ((long) bounds.top << 32)
                        ^ ((long) bounds.right << 16) ^ bounds.bottom
                        ^ (flatPanel ? 0x5eedL : 0L)
                        ^ Float.floatToIntBits(radii[0]) * 31L
                        ^ Float.floatToIntBits(radii[2]) * 131L;
                if (!drawPathReady || drawPathKey != pathKey) {
                    drawPath.reset();
                    drawPath.addRoundRect(fillRect, radii, Path.Direction.CW);
                    float inset = 0.4f * density;
                    // BOS 1.5.34: the panel outline (obvodka) follows
                    // the flat fill rect, i.e. the full panel edge,
                    // never the inset shape rectangle.
                    RectF rim = new RectF(flatPanel ? fillRect : rect);
                    rim.inset(inset, inset);
                    rimPath.reset();
                    rimPath.addRoundRect(rim, radii, Path.Direction.CW);
                    RectF bevel = new RectF(flatPanel ? fillRect : rect);
                    bevel.inset(1.6f * density, 1.6f * density);
                    bevelPath.reset();
                    bevelPath.addRoundRect(bevel, radii, Path.Direction.CW);
                    drawPathKey = pathKey;
                    drawPathReady = true;
                }
                Path path = drawPath;
                int saved = canvas.save();
                try {
                    // BOS 1.5.42: flat mode fills the path itself (see
                    // below); only the non-flat chrome still clips.
                    if (!flatPanel) canvas.clipPath(path);
                    boolean dark = themeColor >= 0
                            ? luminance(themeColor) < 0.5f
                            : (android.content.res.Resources.getSystem()
                                    .getConfiguration().uiMode
                                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
                    paint.setStyle(Paint.Style.FILL);
                    // Tinted frosted fill like Telegram's bar: deep blue-grey
                    // in dark, milky white in light; stronger with blur.
                    int fillAlpha = scale((dark ? 64 : 84) + Math.round(blurStrength * 0.55f));
                    // BOS 1.5.37 (Bos 2026-12-18 20:41, dumps all
                    // identical: customOpacityAlpha=87,
                    // rootThemeAlpha=144, chromeTopAlpha=121,
                    // windowBlurApplied=false): the panel alphas do
                    // not change per app/screen - the look did,
                    // because at that slider value the approved top
                    // is only ~197 effective alpha, so a green chat
                    // wallpaper tints it frosted, scrolling text
                    // shows through as a static layer, and a white
                    // contacts search makes it look fully
                    // transparent. With Raised frost on, floor the
                    // chrome top alpha (light 155, dark 135) so the
                    // top effective alpha stays ~209 at Bos's
                    // slider value in every app: same approved
                    // frosted look everywhere, never transparent,
                    // still adjustable upward by the sliders.
                    // Reference screenshot 20:43: text still faintly
                    // shows through the top, denser below - the
                    // floor keeps that show-through, just bounded.
                    // Toggle off keeps the exact approved top.
                    // BOS 1.5.40 (Bos 2026-12-18 21:10, dumps
                    // 21:08-21:09: blur 68, rootThemeAlpha=144,
                    // chromeTopAlpha=155): the 1.5.37 light floor
                    // overshot - effective light alpha 211 at the
                    // top, 215 mid-Q, 222 home-row top, 235
                    // mid-Phi/A over a near-white background read
                    // as uniform frost to the end, only the
                    // toolbar looking slightly transparent. The
                    // 20:43 reference top was the natural chrome
                    // value 121 (effective ~197, chat text faintly
                    // through). Light floor removed, back to the
                    // natural slider value; dark floor 135 stays
                    // exactly as device-approved. Zones unchanged:
                    // matte dissipating to mid-Phi/A (235), solid
                    // bar colour to mid-spacebar, no strip.
                    // BOS 1.5.42: dark floor 135 -> 190. Bos X
                    // screenshot 2026-12-18 21:34 (dump dark=true,
                    // rootThemeAlpha=144, chromeTopAlpha=135, same
                    // as Telegram): the photo behind the panel was
                    // sharp through the whole top/mid panel - at
                    // effective top alpha ~203 the ~20% unblurred
                    // background reads as fully transparent over
                    // high-contrast content, while over Telegram's
                    // near-black wallpaper the same alpha looks
                    // solid. Floor 190 lifts effective top to ~227 at the
                    // old sliders and ~241 at Bos's raised sliders
                    // 21:35 (blur 75, customOpacity 138, root 201,
                    // YouTube Music dark: white text still sharp
                    // through the panel at effective ~230), background
                    // ~11%/~6%, mid-A matte ~240 so the
                    // material reads the same in every app; zones,
                    // solid bar-colour bottom and the light 20:43
                    // reference top (121, no light floor) unchanged.
                    if (flatPanel && zonedFrost && dark) {
                        fillAlpha = Math.max(fillAlpha, scale(190));
                    }
                    if (flatPanel) {
                        // BOS 1.5.12 density gradient (see flatPanel): the
                        // upper panel keeps the exact 1.5.11 flat density,
                        // the lower panel deepens smoothly to a full,
                        // saturated bottom that merges with the bottom bar.
                        // BOS 1.5.34 (Bos verdict on 1.5.33): the
                        // picture-frost replacement made the whole
                        // panel and its outline transparent - keys
                        // floated over the app at any slider value.
                        // Back to the approved stack exactly as it
                        // was: theme layer under this chrome fill,
                        // top density from the sliders, panel edge
                        // always present. The toggle only raises
                        // the frost level from the bottom up to the
                        // middle of the A row (flatGradient anchors);
                        // the top stays exactly as approved and
                        // still adjusts with Custom transparency,
                        // but the chrome fill plus outline mean it
                        // can never go fully transparent.
                        paint.setShader(flatGradient(rect, dark, fillAlpha));
                        // BOS 1.5.42: fill the cached rounded path
                        // directly instead of clipPath + full rect.
                        // A stencil clip over the whole panel on every
                        // keyboard frame was the frame/layer cost Bos
                        // suspected; the path fill paints the identical
                        // geometry and gradient with no clip state.
                        canvas.drawPath(path, paint);
                        paint.setShader(null);
                        drawPanelOutline(canvas, density, dark);
                        return;
                    }
                    paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                            dark ? new int[]{Color.argb(fillAlpha, 46, 64, 82),
                                    Color.argb(fillAlpha, 34, 48, 64),
                                    Color.argb(fillAlpha, 26, 38, 52)}
                                 : new int[]{Color.argb(fillAlpha, 255, 255, 255),
                                    Color.argb(fillAlpha, 246, 249, 252),
                                    Color.argb(fillAlpha, 233, 239, 245)},
                            new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                    canvas.drawRect(rect, paint);
                    // Soft sheen under the top edge, light catching the bar.
                    paint.setShader(new LinearGradient(0, rect.top, 0,
                            rect.top + rect.height() * 0.14f,
                            Color.argb(scale(dark ? 42 : 80), 255, 255, 255),
                            Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP));
                    canvas.drawRect(rect.left, rect.top, rect.right,
                            rect.top + rect.height() * 0.14f, paint);
                    // Depth at the bottom edge.
                    paint.setShader(new LinearGradient(0,
                            rect.bottom - rect.height() * 0.18f, 0, rect.bottom,
                            Color.argb(0, 0, 0, 0),
                            Color.argb(scale(dark ? 36 : 20), 10, 18, 28),
                            Shader.TileMode.CLAMP));
                    canvas.drawRect(rect.left, rect.bottom - rect.height() * 0.18f,
                            rect.right, rect.bottom, paint);
                    paint.setShader(null);
                } finally {
                    canvas.restoreToCount(saved);
                }
                // Rim light: brightest on top, present down the sides, lit at the bottom.
                // (rimPath/bevelPath are the cached paths built above.)
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(0.8f * density);
                paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        new int[]{Color.argb(scale(150), 255, 255, 255),
                                Color.argb(scale(64), 255, 255, 255),
                                Color.argb(scale(52), 255, 255, 255),
                                Color.argb(scale(88), 255, 255, 255)},
                        new float[]{0f, 0.22f, 0.72f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawPath(rimPath, paint);
                // Inner bevel, a second faint edge inside the rim.
                paint.setStrokeWidth(0.6f * density);
                paint.setShader(new LinearGradient(0, rect.top, 0, rect.bottom,
                        Color.argb(scale(46), 255, 255, 255),
                        Color.argb(scale(10), 255, 255, 255), Shader.TileMode.CLAMP));
                canvas.drawPath(bevelPath, paint);
                paint.setShader(null);
            } catch (Throwable ignored) {
                // Chrome is decoration; it must never break a keyboard frame.
            }
        }

        /**
         * BOS 1.5.12: vertical density gradient for flat (custom
         * transparency) mode. Stops: flat 1.5.11 density from the top to
         * the middle of the F row (52% of panel height), then a smoothstep
         * deepening of alpha and colour to full density at the lower
         * edge of the spacebar row (93%, Bos 2026-12-18: bar colour
         * held to the spacebar's lower edge, dissipation above it),
         * held full to the bottom edge.
         * Smoothstep has zero slope at both ends and is sampled into 24
         * stops, so the transition has no kink and no visible banding
         * (under one alpha step per pixel on a typical panel). The top
         * density still follows blur strength and, through the root layer
         * under it, the user's Custom transparency; the bottom is always
         * full so it merges with the bottom bar. Cached per geometry.
         */
        /**
         * BOS 1.5.34: panel outline (obvodka), always drawn in flat
         * mode on the full panel edge (rimPath/bevelPath follow the
         * fill rect). Alpha is independent of the transparency
         * slider, so the outline never disappears; light theme uses
         * a soft grey edge (white would vanish on light apps), dark
         * theme the usual rim light. One static stroke, no
         * per-frame work beyond the cached paths.
         */
        private void drawPanelOutline(Canvas canvas, float density, boolean dark) {
            Rect bounds = getBounds();
            // BOS 1.5.36 (Bos 2026-12-18 20:38): no bottom segment.
            // The always-drawn outline added in 1.5.34 stroked the
            // full panel rect, so its bottom edge drew a horizontal
            // strip line between the keyboard and the bottom bar,
            // breaking the smooth merge into the bar colour. Clip
            // the outline strokes off above the bottom edge: top and
            // sides keep the obvodka, the bottom melts into the bar
            // exactly as in the approved look.
            int saved = canvas.save();
            canvas.clipRect(bounds.left, bounds.top, bounds.right,
                    bounds.bottom - 1.4f * density);
            try {
            // BOS 1.5.42: identical outline, shaders cached per
            // bounds/theme/alpha instead of allocated per draw.
            long key = ((long) bounds.top << 32) ^ bounds.bottom
                    ^ (dark ? 0xda7cL : 0L) ^ ((long) alpha << 8);
            if (outlineGradient == null || outlineGradientKey != key) {
                // BOS 1.5.45: dark rim fades out after the top bend
                // and merges into the screen edge, exactly as the
                // light rim reads (Bos 2026-12-18 21:43); before, dark
                // rim alpha stayed 52-88 to the bottom and the white
                // outline ran the full side height. Light unchanged.
                outlineGradient = new LinearGradient(0, bounds.top, 0, bounds.bottom,
                        dark ? new int[]{Color.argb(scale(150), 255, 255, 255),
                                Color.argb(scale(64), 255, 255, 255),
                                Color.argb(0, 255, 255, 255),
                                Color.argb(0, 255, 255, 255)}
                             : new int[]{Color.argb(scale(115), 118, 128, 142),
                                Color.argb(scale(80), 118, 128, 142),
                                Color.argb(scale(65), 118, 128, 142),
                                Color.argb(scale(45), 118, 128, 142)},
                        dark ? new float[]{0f, 0.22f, 0.42f, 1f}
                             : new float[]{0f, 0.22f, 0.72f, 1f},
                        Shader.TileMode.CLAMP);
                bevelGradient = dark
                        ? new LinearGradient(0, bounds.top, 0, bounds.bottom,
                                new int[]{Color.argb(scale(46), 255, 255, 255),
                                        Color.argb(scale(18), 255, 255, 255),
                                        Color.argb(0, 255, 255, 255),
                                        Color.argb(0, 255, 255, 255)},
                                new float[]{0f, 0.22f, 0.42f, 1f},
                                Shader.TileMode.CLAMP)
                        : new LinearGradient(0, bounds.top, 0, bounds.bottom,
                                Color.argb(scale(70), 255, 255, 255),
                                Color.argb(scale(10), 255, 255, 255),
                                Shader.TileMode.CLAMP);
                outlineGradientKey = key;
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.8f * density);
            paint.setShader(outlineGradient);
            canvas.drawPath(rimPath, paint);
            paint.setStrokeWidth(0.6f * density);
            paint.setShader(bevelGradient);
            canvas.drawPath(bevelPath, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            } finally {
                canvas.restoreToCount(saved);
            }
        }

        private LinearGradient flatGradient(RectF rect, boolean dark, int fillAlpha) {
            int key = ((dark ? 1 : 0) << 20) | (fillAlpha << 4)
                    | ((zonedFrost ? 1 : 0) << 2) | frostStyle
                    ^ themeColor;
            if (flatGradient != null && flatGradientKey == key
                    && flatGradientTop == rect.top && flatGradientBottom == rect.bottom) {
                return flatGradient;
            }
            int topR = dark ? 34 : 246, topG = dark ? 48 : 249, topB = dark ? 64 : 252;
            if (themeColor >= 0) {
                // Top stays a lightened tint of the theme colour,
                // close to the approved stock top for System Auto.
                int liftR = dark ? 70 : 255, liftG = dark ? 95 : 255,
                        liftB = dark ? 125 : 255;
                float lift = dark ? 0.25f : 0.45f;
                topR = Math.round(Color.red(themeColor)
                        + (liftR - Color.red(themeColor)) * lift);
                topG = Math.round(Color.green(themeColor)
                        + (liftG - Color.green(themeColor)) * lift);
                topB = Math.round(Color.blue(themeColor)
                        + (liftB - Color.blue(themeColor)) * lift);
            }
            // BOS 1.5.13: bottom colour measured from Bos screenshots
            // 2026-12-18 against the actual navigation bar strip under
            // the keyboard (light 237,237,247; dark 23,26,31). The
            // 1.5.12 saturated guess (238,243,248 / 26,38,52) was
            // visibly greener/bluer than the bar. Note the strip is
            // system/Gboard coloured and can differ per app theme;
            // these are the measured stock values.
            int botR = dark ? 23 : 237, botG = dark ? 26 : 237, botB = dark ? 31 : 247;
            if (themeColor >= 0) {
                botR = Color.red(themeColor);
                botG = Color.green(themeColor);
                botB = Color.blue(themeColor);
            }
            // BOS 1.5.34 raised frost anchors (fraction of panel
            // height, fraction of the way from the approved flat
            // density to full bar colour): above the A-row top
            // (0.42, dump geometry) exactly the approved flat look,
            // untouched. Frost is raised up to the middle of the A
            // letter (0.515, A row y331-482 of 789 in Bos's dump),
            // already clearly frosted there, then deepens in one
            // smooth transition through the Z and spacebar rows to
            // solid measured bar colour at the spacebar lower edge
            // (0.93), held full to the bottom so it is one piece
            // with the bottom bar. Smoothstep between anchors,
            // sampled densely: no stripe, no rectangle. Toggle off
            // = exact approved gradient (flat to 0.52, smoothstep
            // to full at 0.93).
            // BOS 1.5.39 FINAL zones (Bos 2026-12-18 20:53,
            // replaces the 1.5.38 rise-to-F curve; reference
            // screenshot 20:43): (1) from the bottom bar up to
            // the middle of the spacebar (0.902 of panel height,
            // spacebar row y634-789 of 789 in Bos's dumps) the
            // panel is exactly the solid measured bar colour at
            // full alpha - one whole piece with the bottom bar,
            // no strip line (outline has no bottom segment since
            // 1.5.36); (2) above that, matte frosted glass
            // dissipating gradually upward to the middle of the
            // Phi (Russian) / A (English) letter (home row,
            // 0.515): s=0.98 at the spacebar-row top, 0.92 at
            // mid-Z row, 0.78 at the home-row bottom, 0.55 at
            // mid-Phi/A (effective alpha ~235 at Bos's slider
            // values rootThemeAlpha=144/chrome floored 155 -
            // clearly matte, background only ~8%); (3) above
            // that row the reference top exactly as in the
            // screenshot: s eases 0.25 at the home-row top,
            // 0.08 mid-Q row, 0 at the top (effective ~211,
            // chat text faintly shows through, bounded by the
            // 1.5.37 floor so it never looks transparent on
            // white contacts/search). One static cached
            // smoothstep gradient sampled at 48 stops: no
            // animation, no per-frame work, nothing flickers or
            // shifts while scrolling/typing, identical alphas on
            // every screen/app (identical dumps 20:41 proved
            // only the background behind the translucent top
            // changed the look; opacity-only, no real blur on
            // ColorOS). Toggle off = exact approved gradient.
            // BOS 1.5.43 anchors (Bos 2026-12-18 21:38, YouTube
            // Music dark): frost to the end of the ASD row,
            // dissipating stronger above it into the transparent
            // reference top; below ASD exact solid bar colour to
            // the bottom bar (s=1 from 0.611), so the lower panel
            // and bottom strip are one piece and no content shows
            // through the Z/space rows. Matte ASD (0.82 top, 0.96
            // mid), dissipation through Q (0.38 mid-Q, 0.04 toolbar
            // bottom, 0 at top). Toggle off unchanged.
            // BOS 1.5.44 style 1 (toolbar fade, Bos 2026-12-18
            // 21:41): frost held through the QWE/digit row, only the
            // header above it gradually transparent - s 0 at the top
            // edge, 0.45 mid-toolbar (mic/settings panel), 0.82 at
            // the toolbar bottom, 0.96 mid-Q, solid from the ASD top.
            float[] anchorY = !zonedFrost
                    ? new float[]{0f, 0.52f, 0.93f, 1f}
                    : frostStyle == 1
                    ? new float[]{0f, 0.06f, 0.12f, 0.20f, 0.32f, 0.42f, 1f}
                    : new float[]{0f, 0.20f, 0.32f, 0.42f, 0.515f, 0.611f, 1f};
            // BOS 1.5.35: 1.5.34 s=0.35 at mid-A was invisible in
            // Bos's dumps/screenshots 2026-12-18 20:35-20:36
            // (raisedFrost=true, blur 68, chromeTopAlpha=121 over
            // rootThemeAlpha 241/214/144): effective alpha at mid-A
            // was only ~250/241/217 vs ~248/233/197 at the approved
            // top, because the near-opaque theme layer saturates the
            // chrome gradient. s=0.88 at mid-A lifts effective alpha
            // to ~254/253/248 - background text behind the A row is
            // washed out by mid-letter at any slider value, while
            // above 0.42 (A-row top) the approved flat look, the
            // outline and the slider behaviour are untouched and the
            // top never goes fully transparent. One smoothstep
            // transition, static gradient, no stripe/rectangle.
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
                        float t = span <= 0f ? 1f : (y - anchorY[a - 1]) / span;
                        float smooth = t * t * (3f - 2f * t);
                        s = anchorS[a - 1] + (anchorS[a] - anchorS[a - 1]) * smooth;
                        break;
                    }
                    s = anchorS[a];
                }
                int alpha = Math.round(fillAlpha + (OPAQUE - fillAlpha) * s);
                colors[i] = Color.argb(alpha,
                        Math.round(topR + (botR - topR) * s),
                        Math.round(topG + (botG - topG) * s),
                        Math.round(topB + (botB - topB) * s));
                stops[i] = y;
            }
            flatGradient = new LinearGradient(0, rect.top, 0, rect.bottom,
                    colors, stops, Shader.TileMode.CLAMP);
            flatGradientTop = rect.top;
            flatGradientBottom = rect.bottom;
            flatGradientKey = key;
            return flatGradient;
        }

        private static float luminance(int color) {
            return (0.299f * Color.red(color) + 0.587f * Color.green(color)
                    + 0.114f * Color.blue(color)) / 255f;
        }

        private int scale(int value) {
            return Math.round(value * alpha / (float) OPAQUE);
        }

        @Override public void setAlpha(int alpha) {
            int next = Math.max(0, Math.min(OPAQUE, alpha));
            if (next == this.alpha) return;
            this.alpha = next;
            invalidateSelf();
        }

        @Override public int getAlpha() {
            return alpha;
        }

        @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Wraps the root theme background with the glass chrome for the paths that have no
     * local blur drawable (opacity-only fallback and window blur), so the tile look is
     * present even when ColorOS keeps cross-window blur off. Restored by
     * {@link #restoreGlassChrome} on disable; a theme swap is adopted, never stacked.
     */
    /**
     * BOS 1.5.47: average colour of a theme background drawable,
     * rendered offscreen at 16x16. Works for any theme drawable
     * (solid, gradient, image theme average); -1 when it paints
     * nothing. Cached by drawable identity in State.
     */
    private static int sampleThemeColor(Drawable source, State state) {
        if (source == null) return -1;
        if (state.chromeThemeSource == source) return state.chromeThemeColor;
        int result = -1;
        try {
            Drawable copy = source.getConstantState() != null
                    ? source.getConstantState().newDrawable().mutate() : source;
            android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                    16, 16, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(bitmap);
            Rect oldBounds = new Rect(copy.getBounds());
            copy.setBounds(0, 0, 16, 16);
            copy.setAlpha(OPAQUE);
            copy.draw(canvas);
            copy.setBounds(oldBounds);
            long r = 0, g = 0, b = 0, a = 0;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    int pixel = bitmap.getPixel(x, y);
                    int alpha = Color.alpha(pixel);
                    if (alpha == 0) continue;
                    r += (long) Color.red(pixel) * alpha;
                    g += (long) Color.green(pixel) * alpha;
                    b += (long) Color.blue(pixel) * alpha;
                    a += alpha;
                }
            }
            bitmap.recycle();
            if (a > 0) {
                result = Color.rgb((int) (r / a), (int) (g / a), (int) (b / a));
            }
        } catch (Throwable ignored) {
            result = -1;
        }
        state.chromeThemeSource = source;
        state.chromeThemeColor = result;
        return result;
    }

    private static int sampleThemeColorStandalone(Drawable source) {
        State scratch = new State();
        return sampleThemeColor(source, scratch);
    }

    private static void ensureGlassChrome(View root, State state) {
        try {
            if (root == null) return;
            if (state.chromeView == root && root.getBackground() == state.chromeCombined) {
                // BOS 1.5.27: a stable frame (same root size, no layout
                // change) must not re-resolve the shape or touch the
                // drawable at all; only the guarded slider values sync.
                if (!state.structureDirty && state.chromeRootW == root.getWidth()
                        && state.chromeRootH == root.getHeight()) {
                    if (state.chromeDrawable != null) {
                        state.chromeDrawable.setBlurStrength(state.blurStrength);
                        state.chromeDrawable.setZonedFrost(state.zonedFrost);
                        state.chromeDrawable.setFrostStyle(state.frostStyle);
                        state.chromeDrawable.setPanelAlpha(state.customOpacity);
                        state.chromeDrawable.setFlatPanel(state.customOpacity >= 0);
                        state.chromeDrawable.setThemeColor(
                                sampleThemeColor(state.chromeOriginal, state));
                    }
                    return;
                }
                GboardFrostedGlassShape shape =
                        GboardFrostedGlassShape.resolve(root, state.chromeOriginal);
                if (shape != null && state.chromeDrawable != null) {
                    state.chromeDrawable.setShape(shape);
                    state.chromeDrawable.setBlurStrength(state.blurStrength);
                    state.chromeDrawable.setZonedFrost(state.zonedFrost);
                    state.chromeDrawable.setFrostStyle(state.frostStyle);
                    state.chromeDrawable.setPanelAlpha(state.customOpacity);
                    state.chromeDrawable.setFlatPanel(state.customOpacity >= 0);
                    state.chromeDrawable.setThemeColor(
                            sampleThemeColor(state.chromeOriginal, state));
                    state.chromeRootW = root.getWidth();
                    state.chromeRootH = root.getHeight();
                }
                return;
            }
            Drawable original = root.getBackground();
            if (original instanceof ThemeBlurBackground) return;
            restoreGlassChrome(state);
            GboardFrostedGlassShape shape = GboardFrostedGlassShape.resolve(root, original);
            if (shape == null) return;
            TelegramGlassChrome chrome = new TelegramGlassChrome(state.blurStrength, state.zonedFrost);
            chrome.setFrostStyle(state.frostStyle);
            chrome.setShape(shape);
            chrome.setPanelAlpha(state.customOpacity);
            chrome.setFlatPanel(state.customOpacity >= 0);
            chrome.setThemeColor(sampleThemeColor(original, state));
            LayerDrawable combined = original == null
                    ? new LayerDrawable(new Drawable[]{chrome})
                    : new LayerDrawable(new Drawable[]{original, chrome});
            state.chromeView = root;
            state.chromeRootW = root.getWidth();
            state.chromeRootH = root.getHeight();
            state.chromeOriginal = original;
            state.chromeCombined = combined;
            state.chromeDrawable = chrome;
            root.setBackground(combined);
            root.invalidate();
        } catch (Throwable ignored) {
            // Decoration only; stock rendering stays.
        }
    }

    private static void restoreGlassChrome(State state) {
        View view = state.chromeView;
        Drawable combined = state.chromeCombined;
        Drawable original = state.chromeOriginal;
        state.chromeView = null;
        state.chromeCombined = null;
        state.chromeOriginal = null;
        state.chromeDrawable = null;
        if (view != null && combined != null) {
            cleanupStep(() -> {
                if (view.getBackground() == combined) view.setBackground(original);
                view.invalidate();
            });
        }
    }

    /**
     * One-handed mode paints the keyboard root with {@code setBackgroundColor}, replacing the
     * theme's rounded background with a plain color that stays after returning to full width.
     * Keep the corners last seen on this root's theme background for a full-width keyboard; the
     * one-handed frame stays square, as Gboard draws it. Returns {@code shape} when nothing is kept.
     */
    private static GboardFrostedGlassShape keepThemeCorners(View root, Drawable original,
            GboardFrostedGlassShape shape, State state) {
        Drawable source = original;
        for (int depth = 0; depth < 16 && source instanceof DrawableWrapper wrapper; depth++) {
            source = wrapper.getDrawable();
        }
        if (source instanceof GradientDrawable) {
            if (themeCornerRoot == null || themeCornerRoot.get() != root) {
                themeCornerRoot = new WeakReference<>(root);
            }
            themeCorners = shape;
            return shape;
        }
        GboardFrostedGlassShape corners = themeCorners;
        if (!(source instanceof ColorDrawable) || corners == null || corners.isSquare()
                || themeCornerRoot.get() != root || !shape.isSquare()) {
            return shape;
        }
        View holder = state.holder == null ? null : state.holder.get();
        if (holder != null && holder.getVisibility() == View.VISIBLE
                && holderRect(holder, root, state.holderRect)
                && (state.holderRect.left > 0 || state.holderRect.right < root.getWidth())) {
            return shape;
        }
        return shape.withCorners(corners);
    }

    private static View findUsableViewWithTag(View view, String expectedTag) {
        if (view == null) {
            return null;
        }
        Object tag = view.getTag();
        if (expectedTag.equals(tag) && isUsableRoot(view)) {
            return view;
        }
        if (view instanceof android.view.ViewGroup group) {
            for (int index = 0; index < group.getChildCount(); index++) {
                View match = findUsableViewWithTag(group.getChildAt(index), expectedTag);
                if (match != null) {
                    return match;
                }
            }
        }
        return null;
    }

    private static boolean isUsableRoot(View view) {
        return view.getVisibility() == View.VISIBLE
                && view.getWidth() > 0
                && view.getHeight() > 0
                && view.isShown();
    }

    /** Host-test entry: one pass over {@code scope}, which is both search scope and root. */
    private static void applyThemeOpacity(View scope, int customOpacity, State state) {
        ++state.pass;
        applyThemeOpacity(scope, scope, customOpacity, state);
    }

    /**
     * Applies the theme/key opacity to the discovered targets only. Full discovery runs
     * when the structure may have changed; a draw-only frame touches O(targets) views.
     */
    private static void applyThemeOpacity(View decor, View root, int customOpacity, State state) {
        if (decor == null) return;
        ensureTargets(decor, root, state);
        state.rootOnlyPanel = customOpacity >= 0 && rootSurfaceHasFill(state);
        // BOS 1.5.48 production (Bos 2026-12-18 22:17): frosted
        // keycaps removed, he saw no difference; keys use the
        // previous key opacity behaviour again.
        if (state.customKeyOpacity < 0) restoreKeyOpacity(state);
        for (int i = 0; i < state.targets.size(); i++) {
            Target target = state.targets.get(i);
            View view = target.view.get();
            if (view == null || !java.util.Objects.equals(target.tag, view.getTag())
                    || (view != decor && view.getParent() == null)) {
                // Removed or re-tagged without a layout pass: rediscover once in this pass.
                if (state.structurePass != state.pass) {
                    discoverTargets(decor, root, state);
                    i = -1;
                }
                continue;
            }
            if ((target.kinds & TARGET_KEY) != 0 && state.customKeyOpacity >= 0) {
                if ((target.kinds & TARGET_IDLE_FILL) != 0) {
                    applyIdleFillOpacity(view, view.getBackground(), state);
                } else {
                    applyKeyOpacity(view, view.getBackground(), state);
                }
            }
            // The action-key fill can be an image separate from its foreground icon.
            if ((target.kinds & TARGET_ACTION_KEY) != 0 && state.customKeyOpacity >= 0) {
                applyKeyOpacity(view, view.getBackground(), state);
                if (view instanceof android.widget.ImageView image)
                    applyKeyOpacity(view, image.getDrawable(), state);
            }
            if ((target.kinds & TARGET_SURFACE) != 0) {
                applySurfaceOpacity(view, target.tag, customOpacity, state);
            }
        }
        // BOS 1.5.14: untagged full-width strip backgrounds (emoji strip,
        // candidate strip, dividers) painted white rectangles with sharp
        // straight edges over the single glass panel (Bos screenshot
        // 2026-12-18). In root-only custom mode the root is the only
        // panel layer, so those strip fills go transparent too and the
        // panel reads as one glass with no straight rectangle edges.
        // BOS 1.5.27: strip suppression and icon centring walk the whole
        // tree (the power-key scan resolves a resource name per view).
        // Running them on every pre-draw pass kept the IME main thread
        // busy each frame and the glass stuttered over scrolling
        // content. They now run only when a cheap tree signature
        // (ids, geometry, visibility, wide-container backgrounds) or
        // the settings actually changed; a stable frame is a no-op.
        // BOS 1.5.28: treeSignature walks every view; computing it on
        // every pre-draw was itself per-frame work. A stable keyboard
        // re-checks at most 4x/s; structure changes check immediately.
        // BOS 1.5.42: no periodic 250ms tree-signature walk. Strip
        // suppression and icon centring only need to run when the
        // structure changed (layout/configure/show set structureDirty,
        // discovery stamps structurePass); walking all 167 views 4x/s
        // during IME animation frames was pure main-thread cost while
        // scrolling. A background swap without layout is picked up at
        // the next layout, as candidate/strip updates always layout.
        boolean heavyDue = !state.heavyDone
                || state.structurePass == state.pass;
        long signature = heavyDue ? treeSignature(root, state) : state.heavySignature;
        if (!state.heavyDone || signature != state.heavySignature
                || state.structurePass == state.pass) {
            state.heavyPasses++;
            if (state.rootOnlyPanel) {
                suppressStripRectangles(decor, root, state);
            } else if (!state.stripSuppressions.isEmpty()
                    || !state.stripElevations.isEmpty()
                    || !state.stripAlphas.isEmpty()) {
                restoreStripSuppressions(state);
            }
            centerAccessPointIcons(root, state);
            state.heavySignature = treeSignature(root, state);
            state.heavyDone = true;
        }
        // After the loop: the body surface is discovered after the holder in DFS order.
        applyMarginTint(root, state);
    }

    /**
     * BOS 1.5.14/1.5.15: removes the rectangular contour of the nested
     * keyboard containers in root-only custom mode. Bos screenshots
     * 2026-12-18 (light theme): a solid divider line under the emoji
     * strip (3 px, ~RGB 177,178,183 on a ~244,245,250 panel, identical
     * over different app backgrounds) and a straight-edged outline
     * around the strip/key area on the top, left and right. 1.5.14 only
     * set alpha 0 on Gradient/Color backgrounds of strips up to 40% of
     * the panel height, which left three sources untouched:
     * (1) the stroke/border of the header/body/candidate container
     * backgrounds - alpha does not reliably clear a GradientDrawable
     * stroke, so the perimeter and the strip's bottom border stayed;
     * (2) large nested containers taller than 40% of the panel (the
     * body/holder area), whose fill step against the root margin drew
     * the side boundaries; (3) elevation/outline shadows of those
     * containers, plus foreground/layer/inset/ripple-background
     * drawables the old type check skipped.
     * Fix: for every theme surface, every descendant or ancestor
     * container spanning at least 92% of the root width (any height)
     * and every thin divider, swap its plain background/foreground for
     * a clone neutralised to alpha 0 with its stroke removed, and zero
     * its elevation/shadow. The original drawable is kept untouched
     * and swapped back when custom mode ends, so theme mode, keys,
     * chips and the approved bottom gradient are unchanged. In the
     * dark theme the same contour is removed; nothing else changes.
     */
    private static void suppressStripRectangles(View decor, View root, State state) {
        if (root == null || root.getWidth() <= 0) return;
        // BOS 1.5.20: the diagnostic dump (1.5.19, Bos device) showed no
        // view matching the white-square contour: every strip/container
        // background was already alpha 0. The only layer with the
        // contour geometry is the root itself
        // (.keyboard-base-area.keyboard-outline): elevation 24, clip to
        // an outline of radius 84px, and suppressContainer explicitly
        // skipped it. Its outline shadow shows through the translucent
        // flat panel as a darker band one radius wide along the top
        // and sides (measured 238,239,244 in the band against
        // 244,245,250 inside, straight inner edge 84px from the panel
        // edges, identical over different app backgrounds) - the
        // rectangle Bos kept seeing. Zero the root elevation/shadow in
        // root-only custom mode like every other container; the
        // original is restored by restoreStripSuppressions. The root
        // background (theme + chrome gradient) is untouched.
        suppressElevation(root, state);
        // Ancestors between the root and the decor are nested containers
        // too; their border/fill/shadow is the same perimeter contour.
        android.view.ViewParent parent = root.getParent();
        while (parent instanceof View ancestor && ancestor != decor) {
            if (ancestor.getWidth() >= root.getWidth() * 0.80f) {
                suppressContainer(ancestor, state);
            }
            parent = ancestor.getParent();
        }
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) stack.push(group.getChildAt(i));
        }
        while (!stack.isEmpty()) {
            View view = stack.pop();
            if (view instanceof android.view.ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) stack.push(group.getChildAt(i));
            }
            if (view.getVisibility() != View.VISIBLE) continue;
            int w = view.getWidth(), h = view.getHeight();
            if (w <= 0 || h <= 0) continue;
            Object rawTag = view.getTag();
            String tag = rawTag instanceof String text ? text : null;
            if (tag != null && (targetKinds(tag) & (TARGET_KEY | TARGET_ACTION_KEY)) != 0) {
                continue;
            }
            boolean themeSurface = tag != null && isThemeSurfaceTag(tag)
                    && !isRootSurfaceTag(tag);
            boolean container = w >= root.getWidth() * 0.80f; // BOS 1.5.17: body area is ~87% wide
            boolean divider = w >= root.getWidth() * 0.50f && h <= 16;
            if (!themeSurface && !container && !divider) continue;
            suppressContainer(view, state);
        }
    }

    /** Zeroes one container's shadow and neutralises its plain drawables. */
    private static void suppressContainer(View view, State state) {
        if (view == state.localBlurView || view == state.chromeView) return;
        suppressElevation(view, state);
        suppressDrawable(view, false, state);
        suppressDrawable(view, true, state);
    }

    private static void suppressDrawable(View view, boolean foreground, State state) {
        Drawable current = foreground ? view.getForeground() : view.getBackground();
        if (current == null || current instanceof ThemeBlurBackground
                || current instanceof TelegramGlassChrome) {
            return;
        }
        for (StripSuppression record : state.stripSuppressions) {
            if (record.view.get() == view && record.foreground == foreground) {
                if (record.replacement == current) {
                    if (current.getAlpha() != 0) current.setAlpha(0);
                    return;
                }
                break;
            }
        }
        if (!isPlainSurfaceDrawable(current, foreground, 0)) return;
        Drawable clone = null;
        try {
            Drawable.ConstantState constant = current.getConstantState();
            if (constant != null) clone = constant.newDrawable().mutate();
        } catch (Throwable ignored) {
            clone = null;
        }
        if (clone == null || clone == current) {
            // No clone available: fall back to alpha 0 on the original and
            // clear any stroke directly (restoring the alpha is exact;
            // a cleared stroke on this rare path is not restored).
            Drawable target = opacityTarget(current);
            if (target == null) return;
            if (!state.stripAlphas.containsKey(target)) {
                state.stripAlphas.put(target, new SurfaceAlpha(target.getAlpha()));
            }
            neutralizeDrawable(target, 0);
            view.invalidate();
            return;
        }
        neutralizeDrawable(clone, 0);
        state.stripSuppressions.removeIf(record ->
                record.view.get() == view && record.foreground == foreground);
        state.stripSuppressions.add(
                new StripSuppression(view, foreground, current, clone));
        if (foreground) view.setForeground(clone);
        else view.setBackground(clone);
        view.invalidate();
    }

    /** True for drawables that only paint a fill/border, never content. */
    private static boolean isPlainSurfaceDrawable(Drawable drawable, boolean foreground,
            int depth) {
        if (drawable == null || depth > 4) return false;
        if (drawable instanceof GradientDrawable || drawable instanceof ColorDrawable
                || drawable instanceof ShapeDrawable
                || drawable instanceof NinePatchDrawable
                || drawable.getClass().getName().endsWith("MaterialShapeDrawable")) {
            return true;
        }
        if (drawable instanceof LayerDrawable layers) {
            if (layers.getNumberOfLayers() == 0) return false;
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                if (!isPlainSurfaceDrawable(layers.getDrawable(i), foreground, depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        if (drawable instanceof RippleDrawable ripple) {
            // A foreground ripple is the press feedback; keep it. A
            // background ripple's fill layer is part of the contour.
            if (foreground) return false;
            Drawable background = ripple.findDrawableByLayerId(android.R.id.background);
            return background != null
                    && isPlainSurfaceDrawable(background, foreground, depth + 1);
        }
        if (drawable instanceof StateListDrawable states) {
            return isPlainSurfaceDrawable(states.getCurrent(), foreground, depth + 1);
        }
        if (drawable instanceof DrawableWrapper wrapper) {
            return isPlainSurfaceDrawable(wrapper.getDrawable(), foreground, depth + 1);
        }
        return false;
    }

    /** Alpha 0 plus stroke removal, recursively for layered drawables. */
    private static void neutralizeDrawable(Drawable drawable, int depth) {
        if (drawable == null || depth > 4) return;
        try {
            if (drawable instanceof GradientDrawable gradient) {
                gradient.setStroke(0, Color.TRANSPARENT);
            } else if (drawable instanceof ShapeDrawable shape) {
                shape.getPaint().setAlpha(0);
            } else if (drawable.getClass().getName().endsWith("MaterialShapeDrawable")) {
                try {
                    drawable.getClass().getMethod("setStrokeWidth", float.class)
                            .invoke(drawable, 0f);
                    drawable.getClass().getMethod("setStrokeColor",
                            android.content.res.ColorStateList.class)
                            .invoke(drawable, (Object) null);
                    drawable.getClass().getMethod("setFillColor",
                            android.content.res.ColorStateList.class)
                            .invoke(drawable, (Object) null);
                } catch (Throwable ignored) {
                    // Alpha 0 below still applies.
                }
            }
            if (drawable instanceof LayerDrawable layers) {
                for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                    neutralizeDrawable(layers.getDrawable(i), depth + 1);
                }
            } else if (drawable instanceof RippleDrawable ripple) {
                neutralizeDrawable(
                        ripple.findDrawableByLayerId(android.R.id.background), depth + 1);
            } else if (drawable instanceof StateListDrawable states) {
                neutralizeDrawable(states.getCurrent(), depth + 1);
            } else if (drawable instanceof DrawableWrapper wrapper) {
                neutralizeDrawable(wrapper.getDrawable(), depth + 1);
            }
            drawable.setAlpha(0);
        } catch (Throwable ignored) {
            // Decoration only; a stubborn drawable keeps its stock look.
        }
    }

    private static void suppressElevation(View view, State state) {
        for (ElevationRecord record : state.stripElevations) {
            if (record.view.get() == view) {
                if (view.getElevation() != 0f) view.setElevation(0f);
                if (view.getTranslationZ() != 0f) view.setTranslationZ(0f);
                return;
            }
        }
        int ambient = Build.VERSION.SDK_INT >= 28
                ? view.getOutlineAmbientShadowColor() : 0;
        int spot = Build.VERSION.SDK_INT >= 28
                ? view.getOutlineSpotShadowColor() : 0;
        if (view.getElevation() == 0f && view.getTranslationZ() == 0f
                && Color.alpha(ambient) == 0 && Color.alpha(spot) == 0) {
            return;
        }
        state.stripElevations.add(new ElevationRecord(
                view, view.getElevation(), view.getTranslationZ(), ambient, spot));
        view.setElevation(0f);
        view.setTranslationZ(0f);
        if (Build.VERSION.SDK_INT >= 28) {
            view.setOutlineAmbientShadowColor(Color.TRANSPARENT);
            view.setOutlineSpotShadowColor(Color.TRANSPARENT);
        }
        view.invalidate();
    }

    /** Swaps every suppressed original back and restores shadows. */
    private static void restoreStripSuppressions(State state) {
        for (StripSuppression record : state.stripSuppressions) {
            View view = record.view.get();
            if (view == null) continue;
            try {
                Drawable current = record.foreground
                        ? view.getForeground() : view.getBackground();
                if (current == record.replacement) {
                    if (record.foreground) view.setForeground(record.original);
                    else view.setBackground(record.original);
                    view.invalidate();
                }
            } catch (Throwable ignored) {
                // A detached view must not block restoring the rest.
            }
        }
        state.stripSuppressions.clear();
        for (ElevationRecord record : state.stripElevations) {
            View view = record.view.get();
            if (view == null) continue;
            try {
                if (view.getElevation() == 0f && view.getTranslationZ() == 0f) {
                    view.setElevation(record.elevation);
                    view.setTranslationZ(record.translationZ);
                    if (Build.VERSION.SDK_INT >= 28) {
                        view.setOutlineAmbientShadowColor(record.ambient);
                        view.setOutlineSpotShadowColor(record.spot);
                    }
                    view.invalidate();
                }
            } catch (Throwable ignored) {
                // A detached view must not block restoring the rest.
            }
        }
        state.stripElevations.clear();
        restoreAlphas(state.stripAlphas);
    }

    /**
     * BOS 1.5.16: centres the icon sitting on a scalloped (star) access
     * point background. Bos screenshot 2026-12-18: the Proton Pass
     * autofill icon in the candidate strip sat off-centre on its star,
     * unlike the toolbar grid/mic icons. For each visible
     * .access-point-item-background view, find the overlapping icon
     * ImageView (child, sibling, or nested one level) and translate it
     * so its layout centre matches the star centre. Already-centred
     * icons are untouched (1.5 px threshold), large offsets are left
     * alone as intentional layout, and original translations are
     * restored when the glass session ends.
     */
    private static void centerAccessPointIcons(View root, State state) {
        if (root == null || root.getWidth() <= 0) return;
        centerPowerKeyInlineIcon(root, state);
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) stack.push(group.getChildAt(i));
        }
        while (!stack.isEmpty()) {
            View view = stack.pop();
            if (view instanceof android.view.ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) stack.push(group.getChildAt(i));
            }
            if (view.getVisibility() != View.VISIBLE) continue;
            Object rawTag = view.getTag();
            if (!(rawTag instanceof String tag)
                    || !hasSelectorToken(tag, ".access-point-item-background")) {
                continue;
            }
            int w = view.getWidth(), h = view.getHeight();
            if (w < 24 || h < 24 || w > root.getWidth() * 0.25f) continue;
            float aspect = w / (float) h;
            if (aspect < 0.6f || aspect > 1.6f) continue;
            centerIconOnStar(root, view, state);
        }
    }


    /**
     * BOS 1.5.23: centres the inline autofill chip on the power-key
     * sunburst star. Bos diagnostic dump 2026-12-18 (1.5.22): the star
     * is the SunburstRipple background of key_pos_header_power_key
     * (912..1038, centre 975); key_pos_header_action_holder and its
     * InlineContentView are already centred in the key (924..1026,
     * centre 975), but the provider renders its icon-only chip
     * left-aligned inside that 102px holder - measured on Bos
     * screenshot the white chip spans ~926..995 (centre ~960), 15px
     * left of the star centre, vertically centred. The chip content
     * is remote (SurfaceControl), so the only lever is translating
     * the holder and its sibling action surface right by half the
     * slack: (holderWidth - 24dp chip) / 2 = 15px at density 3.
     * Original translations are recorded and restored with the other
     * icon centres when the glass session ends.
     */
    private static void centerPowerKeyInlineIcon(View root, State state) {
        try {
            java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
            stack.push(root);
            View holder = null;
            View surface = null;
            int visited = 0;
            while (!stack.isEmpty() && visited++ < 512) {
                View view = stack.pop();
                if (view instanceof android.view.ViewGroup group) {
                    for (int i = 0; i < group.getChildCount(); i++) {
                        stack.push(group.getChildAt(i));
                    }
                }
                if (view.getVisibility() != View.VISIBLE || view.getId() == View.NO_ID) {
                    continue;
                }
                String name;
                try {
                    name = view.getResources().getResourceEntryName(view.getId());
                } catch (Throwable ignored) {
                    continue;
                }
                if ("key_pos_header_action_holder".equals(name)) holder = view;
                else if ("key_pos_header_action_surface".equals(name)) surface = view;
            }
            if (holder == null || holder.getWidth() <= 0) return;
            boolean hasInline = false;
            if (holder instanceof android.view.ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (group.getChildAt(i).getClass().getName()
                            .contains("InlineContentView")) {
                        hasInline = true;
                        break;
                    }
                }
            }
            if (!hasInline) return;
            float density = holder.getResources().getDisplayMetrics().density;
            float chipWidth = 24f * density;
            float shift = (holder.getWidth() - chipWidth) / 2f;
            if (shift < 2f || shift > 12f * density) return;
            translateRecorded(holder, shift, state);
            if (surface != null && surface.getVisibility() == View.VISIBLE) {
                translateRecorded(surface, shift, state);
            }
        } catch (Throwable ignored) {
            // Decoration alignment must never break the keyboard.
        }
    }

    private static void translateRecorded(View view, float shiftX, State state) {
        if (Math.abs(view.getTranslationX() - shiftX) <= 0.5f) return;
        boolean recorded = false;
        for (IconCenterRecord record : state.iconCenters) {
            if (record.view.get() == view) { recorded = true; break; }
        }
        if (!recorded) {
            state.iconCenters.add(new IconCenterRecord(
                    view, view.getTranslationX(), view.getTranslationY()));
        }
        view.setTranslationX(shiftX);
        view.invalidate();
    }

    private static void centerIconOnStar(View root, View star, State state) {
        float[] starCenter = centerInRoot(star, root);
        if (starCenter == null) return;
        android.widget.ImageView best = null;
        float bestDistance = Float.MAX_VALUE;
        float[] bestCenter = null;
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        if (star instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) stack.push(group.getChildAt(i));
        }
        if (star.getParent() instanceof android.view.ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View sibling = parent.getChildAt(i);
                if (sibling != star) stack.push(sibling);
            }
        }
        int visited = 0;
        while (!stack.isEmpty() && visited++ < 64) {
            View view = stack.pop();
            if (view.getVisibility() != View.VISIBLE) continue;
            if (view instanceof android.widget.ImageView icon
                    && icon.getDrawable() != null
                    && icon.getWidth() > 0 && icon.getWidth() <= star.getWidth() * 1.2f
                    && icon.getHeight() > 0 && icon.getHeight() <= star.getHeight() * 1.2f) {
                float[] center = centerInRoot(icon, root);
                if (center != null) {
                    float dx = center[0] - starCenter[0];
                    float dy = center[1] - starCenter[1];
                    float distance = dx * dx + dy * dy;
                    if (distance < bestDistance
                            && Math.abs(dx) < star.getWidth() * 0.6f
                            && Math.abs(dy) < star.getHeight() * 0.6f) {
                        best = icon;
                        bestDistance = distance;
                        bestCenter = center;
                    }
                }
            }
            if (view instanceof android.view.ViewGroup group && view != star) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    stack.push(group.getChildAt(i));
                }
            }
        }
        if (best == null || bestCenter == null) return;
        float desiredX = starCenter[0] - bestCenter[0];
        float desiredY = starCenter[1] - bestCenter[1];
        if (Math.abs(desiredX) > star.getWidth() * 0.35f
                || Math.abs(desiredY) > star.getHeight() * 0.35f) {
            return;
        }
        if (Math.abs(desiredX - best.getTranslationX()) <= 1.5f
                && Math.abs(desiredY - best.getTranslationY()) <= 1.5f) {
            return;
        }
        boolean recorded = false;
        for (IconCenterRecord record : state.iconCenters) {
            if (record.view.get() == best) { recorded = true; break; }
        }
        if (!recorded) {
            state.iconCenters.add(new IconCenterRecord(
                    best, best.getTranslationX(), best.getTranslationY()));
        }
        best.setTranslationX(desiredX);
        best.setTranslationY(desiredY);
        best.invalidate();
    }

    /** Layout centre of {@code view} in root coordinates, ignoring translation. */
    private static float[] centerInRoot(View view, View root) {
        float x = view.getWidth() / 2f;
        float y = view.getHeight() / 2f;
        View current = view;
        while (current != root) {
            x += current.getLeft();
            y += current.getTop();
            if (!(current.getParent() instanceof View parent)) return null;
            x -= parent.getScrollX();
            y -= parent.getScrollY();
            current = parent;
        }
        return new float[]{x, y};
    }

    private static void restoreIconCenters(State state) {
        for (IconCenterRecord record : state.iconCenters) {
            View view = record.view.get();
            if (view == null) continue;
            try {
                view.setTranslationX(record.translationX);
                view.setTranslationY(record.translationY);
                view.invalidate();
            } catch (Throwable ignored) {
                // A detached view must not block restoring the rest.
            }
        }
        state.iconCenters.clear();
    }

    private static final class IconCenterRecord {
        final WeakReference<View> view;
        final float translationX;
        final float translationY;

        IconCenterRecord(View view, float translationX, float translationY) {
            this.view = new WeakReference<>(view);
            this.translationX = translationX;
            this.translationY = translationY;
        }
    }

    private static final class StripSuppression {
        final WeakReference<View> view;
        final boolean foreground;
        final Drawable original;
        final Drawable replacement;

        StripSuppression(View view, boolean foreground, Drawable original,
                Drawable replacement) {
            this.view = new WeakReference<>(view);
            this.foreground = foreground;
            this.original = original;
            this.replacement = replacement;
        }
    }

    private static final class ElevationRecord {
        final WeakReference<View> view;
        final float elevation;
        final float translationZ;
        final int ambient;
        final int spot;

        ElevationRecord(View view, float elevation, float translationZ,
                int ambient, int spot) {
            this.view = new WeakReference<>(view);
            this.elevation = elevation;
            this.translationZ = translationZ;
            this.ambient = ambient;
            this.spot = spot;
        }
    }

    /** Cheap change detector for the heavy tree passes; arithmetic only. */
    private static long treeSignature(View root, State state) {
        long hash = 1469598103934665603L;
        hash = hash * 31 + state.customOpacity;
        hash = hash * 31 + state.customKeyOpacity;
        hash = hash * 31 + state.blurStrength;
        hash = hash * 31 + (state.zonedFrost ? 1 : 0);
        hash = hash * 31 + state.frostStyle;
        hash = hash * 31 + (state.rootOnlyPanel ? 1 : 0);
        return treeSignature(root, root == null ? 0 : root.getWidth(), hash, 0);
    }

    private static long treeSignature(View view, int rootWidth, long hash, int depth) {
        if (view == null || depth > 24) return hash;
        hash = hash * 31 + view.getId();
        hash = hash * 31 + view.getVisibility();
        hash = hash * 31 + view.getLeft();
        hash = hash * 31 + view.getTop();
        hash = hash * 31 + view.getWidth();
        hash = hash * 31 + view.getHeight();
        // Only wide containers matter to strip suppression; key/candidate
        // background swaps while typing must not retrigger the heavy pass.
        if (rootWidth > 0 && view.getWidth() >= rootWidth * 0.5f) {
            hash = hash * 31 + System.identityHashCode(view.getBackground());
            hash = hash * 31 + System.identityHashCode(view.getForeground());
            hash = hash * 31 + Float.floatToIntBits(view.getElevation());
        }
        if (view instanceof ViewGroup group) {
            hash = hash * 31 + group.getChildCount();
            for (int i = 0; i < group.getChildCount(); i++) {
                hash = treeSignature(group.getChildAt(i), rootWidth, hash, depth + 1);
            }
        }
        return hash;
    }

    /**
     * Paints the body tint in the root outside a narrowed keyboard holder (one-handed mode),
     * so the margin stacks the same layers as the keyboard. It is drawn by the root's existing
     * background after its blur layer; no blur region is added. Full-width keyboards are untouched.
     */
    private static void applyMarginTint(View root, State state) {
        // BOS 1.5.10: the root already paints the margin at panel alpha;
        // an extra margin tint would stack a second layer there.
        if (state.rootOnlyPanel) {
            state.margin = null;
            if (state.localCombinedBackground instanceof ThemeBlurBackground bg
                    && bg.setMargin(null, null)) root.invalidate();
            return;
        }
        if (!(state.localCombinedBackground instanceof ThemeBlurBackground background)
                || state.localBlurView != root) {
            state.margin = null;
            return;
        }
        View holder = state.holder == null ? null : state.holder.get();
        Drawable theme = null;
        if (holder != null && holder.getVisibility() == View.VISIBLE
                && holderRect(holder, root, state.holderRect)
                && (state.holderRect.left > 0 || state.holderRect.right < root.getWidth())) {
            theme = navigationTint(root, state.localOriginalBackground, state);
            if (!NavigationSurface.supportsTint(theme)) theme = null;
        }
        if (theme == null) {
            state.margin = null;
            if (background.setMargin(null, null)) root.invalidate();
            return;
        }
        MarginTint margin = state.margin;
        boolean changed = false;
        if (margin == null || margin.source != theme) {
            margin = new MarginTint(theme);
            state.margin = margin;
            changed = true;
        }
        changed |= margin.sync(theme);
        changed |= background.setMargin(margin.tint, state.holderRect);
        if (changed) root.invalidate();
    }

    /** The holder's bounds in the root's coordinates; false when it is not inside the root. */
    private static boolean holderRect(View holder, View root, Rect out) {
        int left = 0;
        int top = 0;
        View current = holder;
        while (current != root) {
            left += current.getLeft();
            top += current.getTop();
            if (!(current.getParent() instanceof View parent)) return false;
            left -= parent.getScrollX();
            top -= parent.getScrollY();
            current = parent;
        }
        out.set(left, top, left + holder.getWidth(), top + holder.getHeight());
        return holder.getWidth() > 0 && holder.getHeight() > 0;
    }

    private static boolean isDescendant(View view, View ancestor) {
        if (ancestor == null) return false;
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View current) {
            if (current == ancestor) return true;
            parent = current.getParent();
        }
        return false;
    }

    /** A rectangle copy of the body tint that follows its live color, alpha and filter. */
    private static final class MarginTint {
        final Drawable source;
        final Drawable tint;

        MarginTint(Drawable source) {
            this.source = source;
            tint = source.getConstantState().newDrawable().mutate();
            if (tint instanceof GradientDrawable g) {
                g.setCornerRadii(null);
                g.setCornerRadius(0);
                // The body's border belongs around the body, not around the whole root.
                g.setStroke(0, Color.TRANSPARENT);
            }
        }

        /** True when anything changed. */
        boolean sync(Drawable theme) {
            boolean changed = false;
            if (theme instanceof GradientDrawable g && tint instanceof GradientDrawable t
                    && !java.util.Objects.equals(t.getColor(), g.getColor())) {
                t.setColor(g.getColor());
                changed = true;
            } else if (theme instanceof ColorDrawable c && tint instanceof ColorDrawable t
                    && t.getColor() != c.getColor()) {
                t.setColor(c.getColor());
                changed = true;
            }
            if (tint.getAlpha() != theme.getAlpha()) {
                setSurfaceAlpha(tint, theme.getAlpha());
                changed = true;
            }
            if (tint.getColorFilter() != theme.getColorFilter()) {
                tint.setColorFilter(theme.getColorFilter());
                changed = true;
            }
            return changed;
        }
    }


    /** Combined alpha of two stacked layers at {@code alpha} each. */
    static int panelAlpha(int alpha) {
        int a = Math.max(0, Math.min(OPAQUE, alpha));
        return OPAQUE - Math.round((OPAQUE - a) * (OPAQUE - a) / (float) OPAQUE);
    }

    private static boolean isRootSurfaceTag(String tag) {
        return KEYBOARD_ROOT_TAG.equals(tag) || FLOATING_KEYBOARD_ROOT_TAG.equals(tag);
    }

    /** True when the discovered root surface actually paints a fill. */
    private static boolean rootSurfaceHasFill(State state) {
        for (int i = 0; i < state.targets.size(); i++) {
            Target target = state.targets.get(i);
            if ((target.kinds & TARGET_SURFACE) == 0 || !isRootSurfaceTag(target.tag)) continue;
            View view = target.view.get();
            if (view == null) continue;
            Drawable background = view == state.localBlurView && state.localBlurDrawable != null
                    && view.getBackground() == state.localCombinedBackground
                    ? state.localOriginalBackground
                    : view == state.chromeView && view.getBackground() == state.chromeCombined
                    ? state.chromeOriginal : view.getBackground();
            return drawableHasFill(opacityTarget(background), 0);
        }
        return false;
    }

    private static boolean drawableHasFill(Drawable drawable, int depth) {
        if (drawable == null || depth > 4) return false;
        if (drawable instanceof GradientDrawable gradient) {
            if (gradient.getColors() != null) return true;
            return gradient.getColor() != null
                    && Color.alpha(gradient.getColor().getDefaultColor()) > 0;
        }
        if (drawable instanceof ColorDrawable color) {
            return Color.alpha(color.getColor()) > 0;
        }
        if (drawable instanceof LayerDrawable layers) {
            for (int i = 0; i < layers.getNumberOfLayers(); i++) {
                if (drawableHasFill(opacityTarget(layers.getDrawable(i)), depth + 1)) return true;
            }
            return false;
        }
        // Unknown drawable kinds (bitmap, vector, ...) paint something.
        return true;
    }

    private static void applySurfaceOpacity(View view, String tag, int customOpacity,
            State state) {
        Drawable background = view == state.localBlurView && state.localBlurDrawable != null
                && view.getBackground() == state.localCombinedBackground
                ? state.localOriginalBackground
                : view == state.chromeView && view.getBackground() == state.chromeCombined
                ? state.chromeOriginal : view.getBackground();
        background = opacityTarget(background);
        if (background == null) return;
        SurfaceAlpha saved = state.originalSurfaceAlphas.get(background);
        if (saved == null) {
            saved = new SurfaceAlpha(background.getAlpha());
            state.originalSurfaceAlphas.put(background, saved);
        }
        // BOS 1.5.10: the inset body/header surfaces stack a second layer
        // over the root, so equal alphas still left a visible rectangle
        // edge against the root-only margin (Bos screenshot 2026-12-18).
        // Paint the panel once, on the root, at the combined alpha the
        // header/body stack had before; inset surfaces go transparent.
        // One layer, no inset edge, same density as the old header, and
        // Custom transparency still drives the whole panel evenly.
        int alpha;
        if (customOpacity < 0) {
            alpha = saved.original;
        } else if (state.rootOnlyPanel) {
            // BOS 1.5.34: theme layer stays at panelAlpha under the
            // chrome, toggle on or off - the approved stack. The
            // 1.5.32/1.5.33 picture replacement zeroed it and the
            // whole panel plus outline went transparent (Bos video
            // 2026-12-18 19:56, dumps rootThemeAlpha=0).
            alpha = isRootSurfaceTag(tag) ? panelAlpha(customOpacity) : 0;
        } else {
            alpha = customOpacity;
        }
        int current = background.getAlpha();
        if (saved.requested != alpha || saved.observed != current) {
            if (current != alpha) setSurfaceAlpha(background, alpha);
            saved.requested = alpha;
            saved.observed = background.getAlpha();
            if (saved.observed != current) view.invalidate();
        }
    }

    /** Runs discovery at most once per pass, and only when the structure may have changed. */
    private static void ensureTargets(View decor, View root, State state) {
        if (state.targetsPass == state.pass) return;
        if (state.structureDirty || state.targetsRoot != root
                || (root instanceof android.view.ViewGroup group
                        && group.getChildCount() != state.targetsRootChildCount)
                || (state.customKeyOpacity >= 0 && hasScrollContainerChanged(decor, state))) {
            discoverTargets(decor, root, state);
        }
        state.targetsPass = state.pass;
    }

    private static void discoverTargets(View decor, View root, State state) {
        state.targets.clear();
        state.scrollContainers.clear();
        collectTargets(decor, true, state.targets, state.scrollContainers);
        state.holder = null;
        for (int i = 0; i < state.targets.size(); i++) {
            if ((state.targets.get(i).kinds & TARGET_HOLDER) != 0) {
                View holder = state.targets.get(i).view.get();
                if (holder != null && isDescendant(holder, root)) {
                    state.holder = new WeakReference<>(holder);
                    break;
                }
            }
        }
        state.targetsRoot = root;
        state.targetsRootChildCount = root instanceof android.view.ViewGroup group
                ? group.getChildCount() : -1;
        state.structureDirty = false;
        state.targetsPass = state.pass;
        state.structurePass = state.pass;
        pruneKeyAlphas(state);
    }

    private static void collectTargets(View view, boolean parentVisible, List<Target> out,
            List<ScrollContainer> scrollContainers) {
        if (view == null) return;
        boolean visible = parentVisible && view.getVisibility() == View.VISIBLE;
        Object rawTag = view.getTag();
        if (rawTag instanceof String tag) {
            int kinds = targetKinds(tag);
            if (kinds != 0) out.add(new Target(view, tag, kinds));
        } else if (rawTag == null && KEYBOARD_HOLDER_CLASS.equals(view.getClass().getName())) {
            out.add(new Target(view, null, TARGET_HOLDER));
        }
        if (view instanceof android.view.ViewGroup group) {
            int targetsBefore = out.size();
            for (int index = 0; index < group.getChildCount(); index++) {
                collectTargets(group.getChildAt(index), visible, out, scrollContainers);
            }
            if (visible && hasKeyTargetsSince(out, targetsBefore) && isScrollableContainer(group)) {
                scrollContainers.add(new ScrollContainer(group));
            }
        }
    }

    private static boolean hasKeyTargetsSince(List<Target> targets, int startIndex) {
        for (int i = startIndex; i < targets.size(); i++) {
            if ((targets.get(i).kinds & (TARGET_KEY | TARGET_ACTION_KEY)) != 0) return true;
        }
        return false;
    }

    private static boolean hasScrollContainerChanged(View decor, State state) {
        for (int i = 0; i < state.scrollContainers.size(); i++) {
            if (state.scrollContainers.get(i).hasChanged(decor)) return true;
        }
        return false;
    }

    private static boolean isScrollableContainer(android.view.ViewGroup group) {
        try {
            return group.canScrollVertically(1) || group.canScrollVertically(-1)
                    || group.canScrollHorizontally(1) || group.canScrollHorizontally(-1);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static int targetKinds(String tag) {
        if (tag == null) return 0;
        // Candidate fills belong to the theme, including their transparent released state.
        // Tracking a pressed fill here can make that released state visible again.
        if (hasSelectorToken(tag, ".for-candidate-key")) return 0;
        int kinds = 0;
        if (tag.equals(".keytop") || tag.startsWith(".keytop.")
                || tag.equals(".space_bar") || tag.startsWith(".space_bar.")
                || tag.equals(".background-icon.for-mic")
                || tag.startsWith(".background-icon.for-mic.")
                || tag.equals(".access-point-menu-icon")
                || tag.startsWith(".access-point-menu-icon.")
                || hasSelectorToken(tag, ".access-point-item-background")
                || hasSelectorToken(tag, ".bg-chip-item-suggestion")
                || hasSelectorToken(tag, ".bg-chip-item-suggestion-widget")
                || hasSelectorToken(tag, ".keyboard-clipboard-item")
                // One-handed mode's side buttons (full width, switch side, resize) are keycaps too.
                || hasSelectorToken(tag, ".side-frame-button")
                // Expression pages: the search pill and the circular back button.
                || tag.equals(".expression-search-box")
                || tag.startsWith(".expression-search-box.")
                || tag.equals(".nav_back_key") || tag.startsWith(".nav_back_key.")) {
            kinds |= TARGET_KEY;
        }
        // Expression footer tabs: the theme draws the selected tab with an accent fill.
        if (tag.equals(".scrollable-expression-tab")
                || tag.startsWith(".scrollable-expression-tab.")) {
            kinds |= TARGET_KEY | TARGET_IDLE_FILL;
        }
        if (tag.equals(".background-icon.for-action-key")
                || tag.startsWith(".background-icon.for-action-key.")) {
            kinds |= TARGET_ACTION_KEY;
        }
        if (isThemeSurfaceTag(tag)) kinds |= TARGET_SURFACE;
        return kinds;
    }

    private static boolean hasSelectorToken(String tag, String token) {
        return tag.endsWith(token) || tag.contains(token + ".");
    }

    /** Restores key fills whose views were replaced, so the session map does not grow. */
    private static void pruneKeyAlphas(State state) {
        if (state.originalKeyAlphas.isEmpty()) return;
        Map<Drawable, Boolean> live = new IdentityHashMap<>();
        for (Target target : state.targets) {
            if ((target.kinds & (TARGET_KEY | TARGET_ACTION_KEY)) == 0) continue;
            View view = target.view.get();
            if (view == null) continue;
            Drawable background = opacityTarget(view.getBackground());
            if (background != null) live.put(background, Boolean.TRUE);
            if ((target.kinds & TARGET_IDLE_FILL) != 0) {
                for (Drawable fill : idleFills(background)) live.put(fill, Boolean.TRUE);
            }
            if (view instanceof android.widget.ImageView image) {
                Drawable drawable = opacityTarget(image.getDrawable());
                if (drawable != null) live.put(drawable, Boolean.TRUE);
            }
        }
        var entries = state.originalKeyAlphas.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Drawable, SurfaceAlpha> entry = entries.next();
            if (live.containsKey(entry.getKey())) continue;
            try { setSurfaceAlpha(entry.getKey(), entry.getValue().original); }
            catch (Throwable ignored) { /* A detached drawable must not block pruning. */ }
            entries.remove();
        }
    }

    private static final class Target {
        final WeakReference<View> view;
        final String tag;
        final int kinds;

        Target(View view, String tag, int kinds) {
            this.view = new WeakReference<>(view);
            this.tag = tag;
            this.kinds = kinds;
        }
    }

    /**
     * Tracks visible scrollable containers (such as RecyclerViews) whose scroll-time child
     * recycling intercepts requestLayout and bypasses the decor layout listener.
     */
    private static final class ScrollContainer {
        final WeakReference<android.view.ViewGroup> container;
        final int childCount;
        final int childrenSignature;

        ScrollContainer(android.view.ViewGroup group) {
            container = new WeakReference<>(group);
            childCount = group.getChildCount();
            childrenSignature = childrenSignature(group, childCount);
        }

        boolean hasChanged(View decor) {
            try {
                android.view.ViewGroup group = container.get();
                if (group == null || (group != decor && group.getParent() == null)) return true;
                int count = group.getChildCount();
                return count != childCount || childrenSignature(group, count) != childrenSignature;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private static int childrenSignature(android.view.ViewGroup group, int count) {
            int hash = 1;
            for (int i = 0; i < count; i++) {
                hash = 31 * hash + System.identityHashCode(group.getChildAt(i));
            }
            return hash;
        }
    }


    private static void applyKeyOpacity(View view, Drawable source, State state) {
        Drawable target = opacityTarget(source);
        if (target == null) return;
        SurfaceAlpha saved = state.originalKeyAlphas.get(target);
        int current = target.getAlpha();
        if (saved == null) {
            // Transparent placeholders are not visible keycaps; do not create a fill.
            if (current == 0) return;
            target.mutate();
            saved = new SurfaceAlpha(current);
            state.originalKeyAlphas.put(target, saved);
        } else if (current == 0 && saved.observed != 0) {
            // Theme state transition returned to a transparent idle/released fill.
            state.originalKeyAlphas.remove(target);
            return;
        }
        int alpha = state.customKeyOpacity;
        if (saved.requested != alpha || saved.observed != current) {
            if (current != alpha) setSurfaceAlpha(target, alpha);
            saved.requested = alpha;
            saved.observed = target.getAlpha();
            if (saved.observed != current) view.invalidate();
        }
    }

    /**
     * Fades every state fill except the selected one. Child alphas are set directly: the
     * container's own alpha is never set, so a state change does not copy it onto the
     * selected fill. Without a state list, the whole fill follows the key opacity.
     */
    private static void applyIdleFillOpacity(View view, Drawable source, State state) {
        Drawable target = opacityTarget(source);
        List<Drawable> fills = idleFills(target);
        if (fills.isEmpty()) {
            if (!(target instanceof android.graphics.drawable.StateListDrawable)) {
                applyKeyOpacity(view, source, state);
            }
            return;
        }
        for (int i = 0; i < fills.size(); i++) applyKeyOpacity(view, fills.get(i), state);
    }

    /** State fills of a state list that are not drawn for the selected state. */
    private static List<Drawable> idleFills(Drawable drawable) {
        List<Drawable> fills = new ArrayList<>();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                || !(drawable instanceof android.graphics.drawable.StateListDrawable states)) {
            return fills;
        }
        int count = states.getStateCount();
        List<Drawable> selected = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (hasState(states.getStateSet(i), android.R.attr.state_selected)) {
                selected.add(states.getStateDrawable(i));
            }
        }
        for (int i = 0; i < count; i++) {
            if (hasState(states.getStateSet(i), android.R.attr.state_selected)) continue;
            Drawable fill = states.getStateDrawable(i);
            // A fill shared with the selected state keeps the theme color too.
            if (fill != null && !fills.contains(fill) && !selected.contains(fill)) fills.add(fill);
        }
        return fills;
    }

    private static boolean hasState(int[] stateSet, int state) {
        if (stateSet == null) return false;
        for (int value : stateSet) if (value == state) return true;
        return false;
    }

    private static void restoreKeyOpacity(State state) {
        restoreAlphas(state.originalKeyAlphas);
    }

    private static void restoreAlphas(Map<Drawable, SurfaceAlpha> alphas) {
        if (alphas.isEmpty()) return;
        for (Map.Entry<Drawable, SurfaceAlpha> entry : alphas.entrySet()) {
            try { setSurfaceAlpha(entry.getKey(), entry.getValue().original); }
            catch (Throwable ignored) { /* A bad theme drawable must not strand the other surfaces. */ }
        }
        alphas.clear();
    }

    private static Drawable opacityTarget(Drawable drawable) {
        // Some stock wrappers intentionally reject setAlpha; their public child still
        // supports it. Keep the wrapper installed so its outline/state/shape remain stock.
        // For RippleDrawable (e.g. header access-point pills), fade only the background
        // fill layer so the ripple mask and press highlight remain untouched.
        for (int depth = 0; depth < 16; depth++) {
            if (drawable instanceof DrawableWrapper wrapper) {
                drawable = wrapper.getDrawable();
            } else if (drawable instanceof android.graphics.drawable.RippleDrawable ripple) {
                Drawable background = ripple.findDrawableByLayerId(android.R.id.background);
                if (background == null || background == drawable) return null;
                drawable = background;
            } else {
                break;
            }
        }
        return drawable;
    }

    private static void setSurfaceAlpha(Drawable drawable, int alpha) {
        if (drawable instanceof ColorDrawable color) {
            // ColorDrawable.setAlpha multiplies its base color alpha and can read back
            // 76 for an opaque color requested at 77. Override only the alpha channel;
            // this also makes restoring a translucent original exact, without RGB drift.
            color.setColor((color.getColor() & 0x00ffffff) | (alpha << 24));
        } else {
            drawable.setAlpha(alpha);
        }
    }

    private static final class SurfaceAlpha {
        final int original;
        int requested = -1;
        int observed;

        SurfaceAlpha(int original) {
            this.original = original;
            observed = original;
        }
    }

    private static boolean isThemeSurfaceTag(String tag) {
        return tag.equals(".keyboard-base-area")
                || tag.equals(".keyboard-base-area.keyboard-outline")
                || tag.contains(".keyboard-header-area")
                || tag.contains(".keyboard-body-area")
                || tag.startsWith(".candidates-area")
                || tag.contains(".keyboard-footer-area")
                || tag.contains(".expression-area")
                || tag.contains(".emoji-area")
                // Bottom navigation bar of the emoji / GIF / sticker pages.
                || tag.equals(".navbar.for-expression-footer")
                || tag.startsWith(".navbar.for-expression-footer.");
    }

    private static void restoreLocalBackground(State state) {
        restoreGlassChrome(state);
        restoreKeyOpacity(state);
        state.margin = null;
        state.navigation.clear();
        state.navigationJoined = false;
        restoreAlphas(state.originalSurfaceAlphas);
        restoreStripSuppressions(state);
        restoreIconCenters(state);
        restoreVoiceStrip(state);
        if (state.localBlurView != null && state.localBlurDrawable != null) {
            cleanupStep(() -> {
                if (state.localBlurView.getBackground() == state.localCombinedBackground)
                    state.localBlurView.setBackground(state.localOriginalBackground);
            });
            cleanupStep(() -> state.localBlurView.invalidate());
            // Drop the compositor region now instead of waiting for positionLost on a later frame.
            Object blur = state.localBlurDrawable;
            if (blur instanceof Drawable drawable) cleanupStep(() -> drawable.setVisible(false, false));
        }
        state.localBlurView = null;
        state.localBlurWindowToken = null;
        state.localBlurDrawable = null;
        state.localOriginalBackground = null;
        state.localCombinedBackground = null;
        state.localShape = null;
    }

    private static Drawable transparentBackground(GboardFrostedGlassShape shape) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.TRANSPARENT);
        background.setCornerRadius(shape.topLeft);
        return background;
    }

    private static boolean isCurrent(Window window, State state) {
        synchronized (STATES) {
            return STATES.get(window) == state;
        }
    }

    private static void clearRenderNode(State state) throws ReflectiveOperationException {
        if (state.localRenderNode == null) return;
        Class<?> type = state.localRenderNode.getClass();
        Method radius = type.getDeclaredMethod("setBackgroundBlurRadius", int.class);
        Method mode = type.getDeclaredMethod("setBackgroundBlurMode", int.class);
        radius.setAccessible(true);
        mode.setAccessible(true);
        radius.invoke(state.localRenderNode, 0);
        mode.invoke(state.localRenderNode, 0);
        state.localRenderNode = null;
        state.localRenderRoot = null;
        if (state.localBlurView != null) state.localBlurView.invalidate();
    }

    private static void disable(Window window) {
        State state;
        synchronized (STATES) {
            state = STATES.remove(window);
        }
        if (state == null) {
            cleanupStep(() -> GboardSeamlessNavBarRuntime.restore(window));
            return;
        }
        ++state.layoutGeneration;
        state.hiding = false;
        state.blurCommitPending = false;
        cleanupStep(() -> cancelBlurCommitRedraw(state));
        cleanupStep(() -> cancelHideRestore(state));
        cleanupStep(() -> cancelFallback(state));
        cleanupStep(() -> detachObservers(state));
        clearBlurEffects(window, state);
        cleanupStep(() -> GboardSeamlessNavBarRuntime.restore(window));
        Log.i(TAG, "cleared");
    }

    private static void clearBlurEffects(Window window, State state) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && state.windowBlurApplied) {
            cleanupStep(() -> window.setBackgroundBlurRadius(0));
            state.windowBlurApplied = false;
        }
        if (state.localRenderNode != null) {
            cleanupStep(() -> {
                try {
                    clearRenderNode(state);
                } catch (ReflectiveOperationException unavailable) {
                    throw new IllegalStateException(unavailable);
                }
            });
            state.localRenderNode = null;
            state.localRenderRoot = null;
        }
        cleanupStep(() -> restoreLocalBackground(state));
        if (state.windowBackgroundChanged) {
            cleanupStep(() -> {
                window.setBackgroundDrawable(state.originalWindowBackground);
                View decor = window.getDecorView();
                if (decor != null) decor.setBackground(state.originalWindowBackground);
            });
            state.windowBackgroundChanged = false;
        }
        state.applied = false;
    }

    private static void cleanupStep(Runnable step) {
        try { step.run(); }
        catch (Throwable ignored) { /* Cleanup must not escape a draw or lifecycle callback. */ }
    }

    private static void ensureHiddenApiAccess() {
        if (HIDDEN_API_READY.get()) {
            return;
        }
        try {
            // BOS: no third-party HiddenApiBypass library in a keyboard.
            // Narrow in-tree exemption for the blur reflection targets only
            // (android.view View/ViewRootImpl/BackgroundBlurDrawable and
            // android.graphics RenderNode). Direct reflection on VMRuntime is
            // itself blocked by hidden-API enforcement on modern Android
            // (device-verified failure: exemption never landed, blur silently
            // fell back to stock), so resolve it through meta-reflection:
            // the reflective lookups are performed by Class.forName /
            // Class.getDeclaredMethod in the boot classpath, which the
            // enforcement does not block. Same technique as the upstream
            // library, kept narrow instead of exempting everything.
            java.lang.reflect.Method forName = Class.class.getDeclaredMethod(
                    "forName", String.class);
            java.lang.reflect.Method getDeclaredMethod = Class.class.getDeclaredMethod(
                    "getDeclaredMethod", String.class, Class[].class);
            Class<?> vmRuntime = (Class<?>) forName.invoke(null, "dalvik.system.VMRuntime");
            java.lang.reflect.Method getRuntime = (java.lang.reflect.Method)
                    getDeclaredMethod.invoke(vmRuntime, "getRuntime", null);
            java.lang.reflect.Method setExemptions = (java.lang.reflect.Method)
                    getDeclaredMethod.invoke(vmRuntime, "setHiddenApiExemptions",
                            new Class[] {String[].class});
            Object runtime = getRuntime.invoke(null);
            setExemptions.invoke(runtime, (Object) new String[] {
                    "Landroid/view/", "Landroid/graphics/"});
            // Prove the exemption landed; otherwise keep retrying next show
            // instead of caching a silent failure for the process lifetime.
            View.class.getDeclaredMethod("getViewRootImpl");
            HIDDEN_API_READY.set(true);
            Log.i(TAG, "hidden API access enabled");
        } catch (Throwable failure) {
            Log.w(TAG, "hidden API access unavailable: "
                    + failure.getClass().getSimpleName());
        }
    }

    private static Context contextOf(Window window) {
        try {
            Context context = window.getContext();
            while (context instanceof ContextWrapper wrapper && context != wrapper.getBaseContext()) {
                if (context instanceof InputMethodService) {
                    return context;
                }
                context = wrapper.getBaseContext();
            }
            return context;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Window windowOf(InputMethodService service) {
        try {
            Dialog dialog = service.getWindow();
            return dialog == null ? null : dialog.getWindow();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** InputView.onDraw in the admitted target paints only its nav padding. */
    private static final class NavigationSurface {
        private View input;
        private boolean originalWillNotDraw;
        private Drawable source;
        private Drawable tint;
        private Drawable blur;
        private LayerDrawable surface;
        private Object windowToken;
        Consumer<Throwable> blurFailureListener;
        private final Rect bounds = new Rect();
        private final Rect nextBounds = new Rect();
        private int radius;
        private android.content.res.ColorStateList color;
        private int[] drawableState;

        static boolean supportsTint(Drawable theme) {
            return theme != null && theme.getConstantState() != null
                    && (theme instanceof ColorDrawable || theme instanceof GradientDrawable gradient
                    && gradient.getShape() == GradientDrawable.RECTANGLE && gradient.getColor() != null);
        }

        /** {@code target} is this pass's {@link #navigationInput} result for {@code root}. */
        boolean update(View root, View target, Drawable theme, int radiusPx) {
            try {
                if (target == null || !supportsTint(theme)) {
                    clear();
                    return false;
                }
                android.content.res.ColorStateList nextColor = theme instanceof GradientDrawable g
                        ? g.getColor() : null;
                nextBounds.set(0, target.getHeight() - target.getPaddingBottom(),
                        target.getWidth(), target.getHeight());
                if (input != target || source != theme || movedToAnotherWindow(target, windowToken)) {
                    clear();
                    Drawable nextTint = theme.getConstantState().newDrawable().mutate();
                    if (nextTint instanceof GradientDrawable g) {
                        g.setCornerRadii(null);
                        g.setCornerRadius(0);
                    }
                    Drawable nextBlur = (Drawable) createBackgroundBlurDrawable(target,
                            radiusPx, GboardFrostedGlassShape.rectangle(nextBounds), true);
                    if (nextBlur == null) return false;
                    input = target;
                    windowToken = target.getWindowToken();
                    originalWillNotDraw = target.willNotDraw();
                    source = theme;
                    tint = nextTint;
                    blur = nextBlur;
                    // BackgroundBlurDrawable cuts a transparent hole for the compositor.
                    // Draw the tint after that hole, as the keyboard's child surfaces do.
                    GboardFrostedGlassLayerDrawable layers = new GboardFrostedGlassLayerDrawable(
                            new Drawable[]{blur, tint}, blur);
                    layers.setBlurFailureListener(blurFailureListener);
                    surface = layers;
                    surface.setBounds(nextBounds);
                    bounds.set(nextBounds);
                    radius = radiusPx;
                    target.getOverlay().add(surface);
                }
                // InputView.a() can re-enable its stock opaque nav paint after a
                // palette/inset refresh. Reassert ownership before each glass draw.
                if (!target.willNotDraw()) target.setWillNotDraw(true);
                if (theme instanceof GradientDrawable && !java.util.Objects.equals(color, nextColor)) {
                    ((GradientDrawable) tint).setColor(nextColor);
                    color = nextColor;
                } else if (theme instanceof ColorDrawable c
                        && ((ColorDrawable) tint).getColor() != c.getColor()) {
                    ((ColorDrawable) tint).setColor(c.getColor());
                }
                if (tint.getAlpha() != theme.getAlpha()) setSurfaceAlpha(tint, theme.getAlpha());
                // ConstantState does not retain the live filter applied by Gboard's
                // theme renderer; base RGB alone can differ from the visible panel.
                if (tint.getColorFilter() != theme.getColorFilter()) tint.setColorFilter(theme.getColorFilter());
                if (tint.isStateful()) {
                    // View returns the same array until its drawable state is refreshed.
                    int[] nextState = root.getDrawableState();
                    if (nextState != drawableState) {
                        tint.setState(nextState);
                        drawableState = nextState;
                    }
                }
                if (!bounds.equals(nextBounds)) {
                    surface.setBounds(nextBounds);
                    bounds.set(nextBounds);
                }
                if (radius != radiusPx) {
                    configureBlurDrawable(blur, radiusPx,
                            GboardFrostedGlassShape.rectangle(nextBounds), true);
                    radius = radiusPx;
                }
                return true;
            } catch (Throwable ignored) {
                // If this backend cannot blur a separate strip, leave stock navigation intact.
                clear();
                return false;
            }
        }

        /** Why the last {@link #navigationInput} call returned null (UI thread only). */
        static String rejectReason;

        private static View navigationInput(View root, int[] rootLocation, int[] inputLocation) {
            View input = navigationInputOrNull(root, rootLocation, inputLocation);
            if (input != null) rejectReason = null;
            return input;
        }

        private static View navigationInputOrNull(View root, int[] rootLocation, int[] inputLocation) {
            if (root == null || !KEYBOARD_ROOT_TAG.equals(root.getTag())) {
                rejectReason = "not the docked keyboard root";
                return null;
            }
            android.view.ViewParent parent = root.getParent();
            while (parent instanceof View view) {
                if (view.getClass().getName().equals(
                        "com.google.android.libraries.inputmethod.inputview.InputView")) {
                    int padding = view.getPaddingBottom();
                    if (padding <= 0 || padding >= view.getHeight() || view.getBackground() != null) {
                        rejectReason = "InputView padding=" + padding + " height=" + view.getHeight()
                                + " background=" + (view.getBackground() != null);
                        return null;
                    }
                    root.getLocationInWindow(rootLocation);
                    view.getLocationInWindow(inputLocation);
                    // One-handed and other narrow panels sit inside the full-width strip.
                    int left = rootLocation[0] - inputLocation[0];
                    if (left < 0 || left + root.getWidth() > view.getWidth()) {
                        rejectReason = "root outside InputView: left=" + left
                                + " width=" + root.getWidth() + "/" + view.getWidth();
                        return null;
                    }
                    if (rootLocation[1] - inputLocation[1] + root.getHeight()
                            != view.getHeight() - padding) {
                        rejectReason = "root not adjacent: rootY=" + rootLocation[1]
                                + " inputY=" + inputLocation[1] + " rootH=" + root.getHeight()
                                + " inputH=" + view.getHeight() + " padding=" + padding;
                        return null;
                    }
                    // Do not place an overlay over OEM navigation controls inside this View.
                    android.view.ViewGroup group = (android.view.ViewGroup) view;
                    for (int i = 0; i < group.getChildCount(); i++) {
                        View child = group.getChildAt(i);
                        if (child.getVisibility() == View.VISIBLE && child.getHeight() > 0
                                && child.getBottom() > view.getHeight() - padding) {
                            rejectReason = "child in nav padding: " + child.getClass().getName()
                                    + " bottom=" + child.getBottom();
                            return null;
                        }
                    }
                    return view;
                }
                parent = view.getParent();
            }
            rejectReason = "no InputView ancestor";
            return null;
        }

        /** True when a docked keyboard's strip is the system-drawn Window navigation color. */
        static boolean usesWindowStrip(View root) {
            if (Build.VERSION.SDK_INT >= STOCK_STRIP_SDK || root == null
                    || !KEYBOARD_ROOT_TAG.equals(root.getTag())) {
                return false;
            }
            android.view.ViewParent parent = root.getParent();
            while (parent instanceof View view) {
                if (view.getClass().getName().equals(
                        "com.google.android.libraries.inputmethod.inputview.InputView")) {
                    return view.getPaddingBottom() == 0;
                }
                parent = view.getParent();
            }
            return false;
        }

        void clear() {
            View target = input;
            LayerDrawable oldSurface = surface;
            Drawable oldBlur = blur;
            boolean restoreWillNotDraw = originalWillNotDraw;
            input = null;
            windowToken = null;
            source = null;
            tint = null;
            blur = null;
            surface = null;
            color = null;
            drawableState = null;
            if (target != null) {
                cleanupStep(() -> {
                    if (oldSurface != null) target.getOverlay().remove(oldSurface);
                });
                cleanupStep(() -> target.setWillNotDraw(restoreWillNotDraw));
                cleanupStep(target::invalidate);
            }
            if (oldBlur != null) cleanupStep(() -> oldBlur.setVisible(false, false));
        }
    }


    /**
     * BOS 1.5.50 frameless voice strip (Bos 2026-12-18 23:05, voice
     * dumps + screenshots of the 1.5.49 diagnostic): remove the
     * voice-input strip frame completely, dissipate it at the sides
     * from edge to edge and across the buttons, keep the sound
     * animation exactly as stock, separate Frosted Glass toggle whose
     * off position restores the stock strip.
     *
     * What the dumps proved: during dictation Gboard sets one
     * obfuscated drawable (class "flw", alpha 255) as the background
     * of ScaledKeyboardViewInner (x=36, w=1008 of the 1080 root,
     * y=24, h=132); in every non-voice dump that background is null.
     * That drawable alone paints the pill fill, its frame border and
     * the sound-reactive glow line. The X / chevron / check buttons
     * are children above it, so wrapping only this background cannot
     * break dictation, touches or the icons.
     *
     * The wrapper draws the original drawable unchanged (same frame,
     * same sound animation, callback forwarded so its invalidations
     * still redraw the view), stretched to the full panel width, then
     * multiplies it by two alpha masks: horizontal, fading to zero at
     * both panel edges across the button zones, and vertical, fading
     * in from the top edge (killing the top frame line and corners)
     * and out at the very bottom. No hard rectangle survives: fill,
     * border and glow all dissipate. Ancestors up to the root get
     * clipChildren/clipToPadding off while wrapped so the glow can
     * actually reach the panel edges; the root outline still clips
     * it to the approved panel shape. Original clip flags, and the
     * exact stock drawable on toggle-off / session end, are restored.
     * If Gboard replaces the background itself (dictation ends), the
     * record is dropped without touching its new background.
     */
    private static void maybeVoiceStrip(View root, State state) {
        try {
            View wrapped = state.voiceStripView == null
                    ? null : state.voiceStripView.get();
            if (state.voiceStripWrapper != null) {
                if (wrapped != null
                        && wrapped.getBackground() == state.voiceStripWrapper) {
                    if (!state.voiceStripEnabled) {
                        restoreVoiceStrip(state);
                        return;
                    }
                    // BOS 1.5.51: View.setBackground() cleared the
                    // original drawable's callback when the wrapper
                    // was installed (see below); keep it re-attached
                    // so every animation frame invalidates the view.
                    if (state.voiceStripOriginal != null
                            && state.voiceStripOriginal.getCallback()
                                    != state.voiceStripWrapper) {
                        state.voiceStripOriginal.setCallback(
                                state.voiceStripWrapper);
                    }
                    updateVoiceStripGeometry(root, wrapped, state);
                    return;
                }
                // Gboard swapped the background itself: dictation ended
                // or a new strip arrived. Drop our record, restore the
                // clip flags, never overwrite Gboard's new background.
                clearVoiceStripRecord(state);
            }
            if (!state.voiceStripEnabled || root == null
                    || root.getWidth() <= 0) return;
            View candidate = state.voiceStripCandidate == null
                    ? null : state.voiceStripCandidate.get();
            if (candidate == null || !candidate.isAttachedToWindow()
                    || !isDescendant(candidate, root)) {
                long now = SystemClock.uptimeMillis();
                if (now - state.voiceStripLastSearchAt < 250L) return;
                state.voiceStripLastSearchAt = now;
                candidate = findVoiceStripCandidate(root);
                state.voiceStripCandidate = candidate == null
                        ? null : new WeakReference<>(candidate);
                if (candidate == null) return;
            }
            Drawable background = candidate.getBackground();
            if (!isVoiceStripDrawable(background, candidate)) return;
            VoiceStripDrawable wrapper = new VoiceStripDrawable(background);
            state.voiceStripView = new WeakReference<>(candidate);
            state.voiceStripOriginal = background;
            state.voiceStripWrapper = wrapper;
            installVoiceStripClips(root, candidate, state);
            updateVoiceStripGeometry(root, candidate, state);
            boolean wasRunning = wrapper.isRunning();
            candidate.setBackground(wrapper);
            // BOS 1.5.51 freeze fix (Bos 2026-12-18 23:45: animation
            // freezes, not like before): View.setBackground() treats
            // the strip drawable as the outgoing background and calls
            // setCallback(null) + unscheduleDrawable() on it, wiping
            // the callback the wrapper constructor had just installed.
            // The sound animation kept running inside the drawable but
            // its invalidateSelf() reached nobody, so the strip only
            // redrew when something else invalidated the keyboard.
            // Re-attach the callback after the swap and resume the
            // animation if the swap stopped it.
            background.setCallback(wrapper);
            if (wasRunning && !wrapper.isRunning()) wrapper.start();
            candidate.invalidate();
        } catch (Throwable ignored) {
            // Decoration only; a failure leaves the stock strip.
        }
    }

    /** Topmost wide ScaledKeyboardViewInner: the header strip host. */
    private static View findVoiceStripCandidate(View root) {
        View best = null;
        int bestTop = Integer.MAX_VALUE;
        int[] rootLocation = new int[2];
        int[] location = new int[2];
        root.getLocationInWindow(rootLocation);
        java.util.ArrayDeque<View> stack = new java.util.ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            View view = stack.pop();
            if (view instanceof ViewGroup group) {
                for (int i = 0; i < group.getChildCount(); i++) {
                    stack.push(group.getChildAt(i));
                }
            }
            if (view == root || view.getVisibility() != View.VISIBLE
                    || !"com.google.android.libraries.inputmethod.widgets"
                            .concat(".scaledkeyboard.ScaledKeyboardViewInner")
                            .equals(view.getClass().getName())
                    || view.getWidth() < root.getWidth() * 0.80f
                    || view.getHeight() <= 0) {
                continue;
            }
            view.getLocationInWindow(location);
            int top = location[1] - rootLocation[1];
            if (top < bestTop) {
                bestTop = top;
                best = view;
            }
        }
        return best;
    }

    /**
     * Only Gboard's own obfuscated strip drawable qualifies: a short
     * default-package class name ("flw" in the dumps), never an
     * android.* drawable, never one of ours, spanning the strip host.
     */
    private static boolean isVoiceStripDrawable(Drawable drawable, View host) {
        if (drawable == null || drawable instanceof VoiceStripDrawable) {
            return false;
        }
        String name = drawable.getClass().getName();
        if (name.length() > 5 || name.contains(".")) return false;
        Rect bounds = drawable.getBounds();
        return bounds.width() >= host.getWidth() * 0.80f
                && bounds.height() > 0;
    }

    private static void updateVoiceStripGeometry(View root, View view,
            State state) {
        if (state.voiceStripWrapper == null) return;
        int[] rootLocation = new int[2];
        int[] location = new int[2];
        root.getLocationInWindow(rootLocation);
        view.getLocationInWindow(location);
        int leftInset = location[0] - rootLocation[0];
        // Edge to edge of the panel; a floating/one-handed geometry
        // that makes no sense falls back to the strip's own width.
        if (leftInset < 0 || leftInset > root.getWidth() / 4) {
            state.voiceStripWrapper.setExpanded(0, view.getWidth());
        } else {
            state.voiceStripWrapper.setExpanded(-leftInset,
                    root.getWidth() - leftInset);
        }
    }

    private static void installVoiceStripClips(View root, View view,
            State state) {
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof ViewGroup group && group != root) {
            state.voiceStripClips.add(new ClipRecord(group,
                    group.getClipChildren(), group.getClipToPadding()));
            group.setClipChildren(false);
            group.setClipToPadding(false);
            parent = group.getParent();
        }
    }

    private static void restoreVoiceStripClips(State state) {
        for (ClipRecord record : state.voiceStripClips) {
            ViewGroup group = record.view.get();
            if (group == null) continue;
            try {
                if (!group.getClipChildren()) {
                    group.setClipChildren(record.clipChildren);
                }
                if (!group.getClipToPadding()) {
                    group.setClipToPadding(record.clipToPadding);
                }
            } catch (Throwable ignored) {
                // A detached ancestor must not block the rest.
            }
        }
        state.voiceStripClips.clear();
    }

    /** Toggle off / session end: exact stock drawable back in place. */
    private static void restoreVoiceStrip(State state) {
        View view = state.voiceStripView == null
                ? null : state.voiceStripView.get();
        if (view != null && state.voiceStripWrapper != null
                && view.getBackground() == state.voiceStripWrapper) {
            try {
                boolean wasRunning = state.voiceStripWrapper.isRunning();
                view.setBackground(state.voiceStripOriginal);
                if (wasRunning && state.voiceStripOriginal
                        instanceof android.graphics.drawable.Animatable a
                        && !a.isRunning()) {
                    a.start();
                }
                view.invalidate();
            } catch (Throwable ignored) {
                // The next Gboard background swap clears it anyway.
            }
        }
        clearVoiceStripRecord(state);
    }

    private static void clearVoiceStripRecord(State state) {
        restoreVoiceStripClips(state);
        state.voiceStripView = null;
        state.voiceStripOriginal = null;
        state.voiceStripWrapper = null;
    }

    private static final class ClipRecord {
        final WeakReference<ViewGroup> view;
        final boolean clipChildren;
        final boolean clipToPadding;

        ClipRecord(ViewGroup view, boolean clipChildren,
                boolean clipToPadding) {
            this.view = new WeakReference<>(view);
            this.clipChildren = clipChildren;
            this.clipToPadding = clipToPadding;
        }
    }

    /**
     * Draws Gboard's voice-strip drawable full panel width, masked so
     * the frame dissipates: horizontal fade across both button zones
     * to zero at the panel edges, vertical fade in from the top frame
     * line and out at the bottom. The original drawable, its sound
     * animation and its callback are untouched apart from bounds.
     */
    private static final class VoiceStripDrawable extends Drawable
            implements Drawable.Callback,
            android.graphics.drawable.Animatable2 {
        private static final int[] SIDE_COLORS = {0x00000000, 0x46000000,
                0xaa000000, 0xff000000, 0xff000000, 0xaa000000,
                0x46000000, 0x00000000};
        private static final float[] SIDE_STOPS = {0f, 0.08f, 0.16f,
                0.27f, 0.73f, 0.84f, 0.92f, 1f};
        private static final int[] VERTICAL_COLORS = {0x00000000,
                0x5a000000, 0xc8000000, 0xff000000, 0xff000000,
                0x00000000};
        private static final float[] VERTICAL_STOPS = {0f, 0.14f, 0.28f,
                0.42f, 0.94f, 1f};

        private final Drawable original;
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF expanded = new RectF();
        private final RectF drawRect = new RectF();
        private final Rect desiredBounds = new Rect();
        private Shader sideMask;
        private Shader verticalMask;
        private final RectF maskRect = new RectF();
        private int alpha = 255;

        VoiceStripDrawable(Drawable original) {
            this.original = original;
            maskPaint.setXfermode(
                    new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            original.setCallback(this);
        }

        void setExpanded(int left, int right) {
            if (expanded.left == left && expanded.right == right) return;
            expanded.left = left;
            expanded.right = right;
            sideMask = null;
            verticalMask = null;
            invalidateSelf();
        }

        @Override public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            float left = expanded.right > expanded.left
                    ? expanded.left : bounds.left;
            float right = expanded.right > expanded.left
                    ? expanded.right : bounds.right;
            float top = bounds.top;
            float bottom = bounds.bottom;
            drawRect.set(left, top, right, bottom);
            if (sideMask == null || verticalMask == null
                    || !maskRect.equals(drawRect)) {
                maskRect.set(drawRect);
                // Sides: full strength only in the middle, dissipating
                // across the X/chevron and check button zones to
                // nothing at the panel edges. Top frame line and
                // corners fade in; the glow at the bottom keeps full
                // strength and only the last sliver (the bottom frame
                // edge) fades out. Cached per geometry: rebuilding
                // these every animation frame was pure churn.
                sideMask = new LinearGradient(left, top, right, top,
                        SIDE_COLORS, SIDE_STOPS, Shader.TileMode.CLAMP);
                verticalMask = new LinearGradient(left, top, left, bottom,
                        VERTICAL_COLORS, VERTICAL_STOPS,
                        Shader.TileMode.CLAMP);
            }
            desiredBounds.set(Math.round(left), Math.round(top),
                    Math.round(right), Math.round(bottom));
            if (!desiredBounds.equals(original.getBounds())) {
                original.setBounds(desiredBounds);
            }
            // Wrapper alpha rides on the layer; the original drawable's
            // own alpha is never touched, so its animation state and
            // invalidation behaviour stay exactly stock.
            int layer = canvas.saveLayerAlpha(drawRect, alpha);
            original.draw(canvas);
            maskPaint.setShader(sideMask);
            canvas.drawRect(drawRect, maskPaint);
            maskPaint.setShader(verticalMask);
            canvas.drawRect(drawRect, maskPaint);
            maskPaint.setShader(null);
            canvas.restoreToCount(layer);
        }

        // If Gboard drives the strip animation through the view
        // background, it must still find an Animatable there.
        @Override public void start() {
            if (original instanceof android.graphics.drawable.Animatable a) {
                a.start();
            }
        }

        @Override public void stop() {
            if (original instanceof android.graphics.drawable.Animatable a) {
                a.stop();
            }
        }

        @Override public boolean isRunning() {
            return original instanceof android.graphics.drawable.Animatable a
                    && a.isRunning();
        }

        @Override public void registerAnimationCallback(
                AnimationCallback callback) {
            if (original
                    instanceof android.graphics.drawable.Animatable2 a) {
                a.registerAnimationCallback(callback);
            }
        }

        @Override public boolean unregisterAnimationCallback(
                AnimationCallback callback) {
            return original
                    instanceof android.graphics.drawable.Animatable2 a
                    && a.unregisterAnimationCallback(callback);
        }

        @Override public void clearAnimationCallbacks() {
            if (original
                    instanceof android.graphics.drawable.Animatable2 a) {
                a.clearAnimationCallbacks();
            }
        }

        @Override public void jumpToCurrentState() {
            original.jumpToCurrentState();
        }

        @Override public void invalidateDrawable(Drawable who) {
            invalidateSelf();
        }

        @Override public void scheduleDrawable(Drawable who,
                Runnable what, long when) {
            Drawable.Callback callback = getCallback();
            if (callback != null) callback.scheduleDrawable(this, what, when);
        }

        @Override public void unscheduleDrawable(Drawable who,
                Runnable what) {
            Drawable.Callback callback = getCallback();
            if (callback != null) callback.unscheduleDrawable(this, what);
        }

        @Override public void setAlpha(int alpha) {
            if (this.alpha == alpha) return;
            this.alpha = alpha;
            invalidateSelf();
        }

        @Override public int getAlpha() {
            return alpha;
        }

        @Override public void setColorFilter(
                android.graphics.ColorFilter colorFilter) {
            original.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override public android.graphics.ColorFilter getColorFilter() {
            return original.getColorFilter();
        }

        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }

        @Override public boolean setState(int[] state) {
            boolean changed = original.setState(state);
            if (changed) invalidateSelf();
            return changed;
        }

        @Override public int[] getState() {
            return original.getState();
        }

        @Override public boolean isStateful() {
            return original.isStateful();
        }

        @Override protected boolean onLevelChange(int level) {
            original.setLevel(level);
            invalidateSelf();
            return true;
        }

        @Override public boolean setVisible(boolean visible, boolean restart) {
            boolean wasRunning = isRunning();
            boolean changed = super.setVisible(visible, restart);
            original.setVisible(visible, restart);
            if (visible && wasRunning && !isRunning()) start();
            return changed;
        }

        @Override public boolean getPadding(Rect padding) {
            return original.getPadding(padding);
        }

        @Override public int getIntrinsicWidth() {
            return original.getIntrinsicWidth();
        }

        @Override public int getIntrinsicHeight() {
            return original.getIntrinsicHeight();
        }
    }

    private static final class State {
        final NavigationSurface navigation = new NavigationSurface();
        boolean applied;
        boolean settingsLoaded;
        boolean navigationEnabled = true;
        boolean navigationJoined;
        int radiusPx;
        int customOpacity;
        boolean rootOnlyPanel;
        int customKeyOpacity = -1;
        int blurStrength;
        boolean zonedFrost;
        int frostStyle;
        int localRadiusPx;
        GboardFrostedGlassShape localShape;
        GboardFrostedGlassShape windowShape;
        View windowBlurRoot;
        int windowRadiusPx;
        View localRenderRoot;
        ViewTreeObserver preDrawTree;
        ViewTreeObserver.OnPreDrawListener preDrawObserver;
        View localBlurView;
        Object localRenderNode;
        Object localBlurDrawable;
        Object localBlurWindowToken;
        Drawable localOriginalBackground;
        Drawable localCombinedBackground;
        View chromeView;
        Drawable chromeOriginal;
        Drawable chromeCombined;
        TelegramGlassChrome chromeDrawable;
        Drawable chromeThemeSource;
        int chromeThemeColor = -1;
        boolean windowBackgroundChanged;
        boolean windowBlurApplied;
        Drawable originalWindowBackground;
        View observedDecor;
        final Map<Drawable, SurfaceAlpha> originalSurfaceAlphas = new IdentityHashMap<>();
        final Map<Drawable, SurfaceAlpha> originalKeyAlphas = new IdentityHashMap<>();
        final Map<Drawable, SurfaceAlpha> stripAlphas = new IdentityHashMap<>();
        final List<StripSuppression> stripSuppressions = new ArrayList<>();
        final List<ElevationRecord> stripElevations = new ArrayList<>();
        final List<IconCenterRecord> iconCenters = new ArrayList<>();
        WeakReference<View> holder;
        MarginTint margin;
        final Rect holderRect = new Rect();
        long layoutGeneration;
        boolean decorLayoutObserverInstalled;
        View.OnLayoutChangeListener decorLayoutObserver;
        long settingsLoadedAt;
        // Set by the last apply pass; a layout schedules fallbacks only while not ready.
        boolean ready;
        Runnable fallback;
        View fallbackHost;
        boolean blurCommitPending;
        Runnable blurCommitRedraw;
        View blurCommitRedrawHost;
        // Apply-pass bookkeeping: each pre-draw/show/layout fallback is one pass.
        long pass;
        boolean structureDirty = true;
        long structurePass = -1;
        long targetsPass = -1;
        final List<Target> targets = new ArrayList<>();
        final List<ScrollContainer> scrollContainers = new ArrayList<>();
        View targetsRoot;
        int targetsRootChildCount = -1;
        View rootCache;
        Object rootCacheTag;
        long navPass = -1;
        View navRoot;
        Drawable navOriginal;
        View navInput;
        Drawable navTint;
        // null: not yet reconciled with the Window navigation styling in this session.
        Boolean seamlessGlass;
        // >= 0: the Window navigation color carries this alpha instead of an overlay strip.
        int seamlessWindowAlpha = -1;
        boolean blurDrawFailureCounted;
        // BOS 1.5.27: heavy-pass signature and chrome geometry cache.
        long heavySignature;
        boolean heavyDone;
        GboardFrostedGlassShape cachedShape;
        Drawable cachedShapeSource;
        int cachedShapeW = -1;
        int cachedShapeH = -1;
        int chromeRootW = -1;
        int chromeRootH = -1;
        // BOS 1.5.28: negative cache for the local-blur backends. On
        // ColorOS both reflection paths fail; retrying them on every
        // pre-draw (reflection + exception + Log.w stack trace) kept
        // the IME thread busy and the glass stuttered over scrolling
        // content even after the 1.5.27 redraw-loop fix. Try once per
        // keyboard opening, then go straight to opacity-only glass.
        boolean localBlurUnavailable;
        boolean localBlurFailedOnce;
        View localBlurUnavailableRoot;
        int localBlurAttempts;
        int heavyPasses;
        long skippedStableFrames;
        long lastHeavyCheckAt;
        String navReason = "";
        boolean hiding;
        boolean voiceStripEnabled = true;
        WeakReference<View> voiceStripCandidate;
        WeakReference<View> voiceStripView;
        Drawable voiceStripOriginal;
        VoiceStripDrawable voiceStripWrapper;
        final List<ClipRecord> voiceStripClips = new ArrayList<>();
        long voiceStripLastSearchAt;
        Runnable hideRestore;
        View hideRestoreHost;
        final int[] location = new int[2];
        final int[] inputLocation = new int[2];
    }
}
