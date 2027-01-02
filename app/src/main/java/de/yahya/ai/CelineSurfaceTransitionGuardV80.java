package de.yahya.ai;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Bounded Block-12 lifecycle guard for the existing SurfaceView-backed production renderer.
 *
 * A SurfaceView does not participate in a normal window PixelCopy composition. Reparenting the
 * existing avatar stage therefore creates a short surface recreation gap that cannot be hidden by
 * a window-only bitmap. This guard keeps a recent direct PixelCopy of the live Celine SurfaceView
 * and shows only those pixels above the bounded HOME/CALL transition while the same production
 * SurfaceView is recreated. It owns no camera, pose, room, model or renderer state.
 */
final class CelineSurfaceTransitionGuardV80 {
    private static final long SNAPSHOT_INTERVAL_MS = 320L;
    private static final long MIN_READY_MS = 620L;
    private static final int MAX_READY_ATTEMPTS = 48;
    private static final int RETIRED_SURFACE_UI_FRAMES = 2;
    private static final int POST_REMOVAL_UI_FRAMES = 2;
    private static final WeakHashMap<Celine3DView, Guard> GUARDS = new WeakHashMap<>();

    private CelineSurfaceTransitionGuardV80() {}

    static void ensure(Activity activity, Celine3DView view) {
        if (activity == null || view == null) return;
        synchronized (GUARDS) {
            if (GUARDS.containsKey(view)) return;
            try {
                Guard guard = new Guard(activity, view);
                GUARDS.put(view, guard);
                guard.install();
            } catch (Throwable error) {
                Celine3DDiagnostics.error(activity, "V80-519",
                        "CALL Surface-Transition-Guard FEHLER", error);
            }
        }
    }

    // Called only on UI. A V45 visibility sample or fade alone cannot grant
    // CALL readiness while the current V80 cover is retained or unverified.
    static CelineTransitionCompletionV85.Status callCompletion(Celine3DView view,
            CelineFrameReadinessV85.Frame frame) {
        Guard guard;
        synchronized (GUARDS) { guard = GUARDS.get(view); }
        if (guard == null || !guard.installed || guard.transitionFailed) {
            return CelineTransitionCompletionV85.Status.FAILED;
        }
        CelineTransitionCompletionV85.Status status =
                guard.completion.status(guard.transitionGeneration, frame);
        if (status == CelineTransitionCompletionV85.Status.READY
                && (!guard.frameCurrent(guard.transitionGeneration, frame, true)
                || guard.cover != null || guard.surfaceHeldInvisible || !guard.v45CoverAbsent())) {
            return CelineTransitionCompletionV85.Status.FAILED;
        }
        return status;
    }

    private static final class Guard implements View.OnAttachStateChangeListener {
        final Activity activity;
        final Celine3DView view;
        final SurfaceView surface;
        final Handler main = new Handler(Looper.getMainLooper());

        Bitmap lastFrame;
        Bitmap coverSourceFrame;
        ImageView cover;
        boolean snapshotInFlight;
        volatile boolean installed;
        boolean surfaceHeldInvisible;
        volatile boolean transitionFailed;
        int lastLeft;
        int lastTop;
        int lastWidth;
        int lastHeight;
        long transitionStartedAt;
        long optionalSnapshotNotBefore;
        volatile long transitionGeneration;
        final CelineTransitionCompletionV85 completion = new CelineTransitionCompletionV85();

        boolean generationCurrent(long generation) {
            return installed && !transitionFailed && transitionGeneration == generation;
        }

        void postGuarded(Runnable action, long delay) {
            final long generation = transitionGeneration;
            main.postDelayed(() -> { if (generationCurrent(generation)) action.run(); }, delay);
        }

        void postGuardedFrame(Runnable action) {
            final long generation = transitionGeneration;
            view.postOnAnimation(() -> { if (generationCurrent(generation)) action.run(); });
        }

        boolean frameCurrent(long generation, CelineFrameReadinessV85.Frame frame, boolean call) {
            return generationCurrent(generation) && frame != null && view.currentReadyFrame() == frame
                    && CelineCallUpperBodyPresenceV55.isCallStage(view) == call;
        }

        void resumeSnapshots() {
            main.removeCallbacks(snapshotLoop);
            main.post(snapshotLoop);
        }

        final Runnable snapshotLoop = new Runnable() {
            @Override public void run() {
                if (!installed || !view.isAttachedToWindow()) return;
                captureSurfaceFrame();
                main.postDelayed(this, SNAPSHOT_INTERVAL_MS);
            }
        };

        Guard(Activity activity, Celine3DView view) throws Exception {
            this.activity = activity;
            this.view = view;
            Field field = Celine3DView.class.getDeclaredField("surfaceView");
            field.setAccessible(true);
            surface = (SurfaceView) field.get(view);
            if (surface == null) throw new IllegalStateException("Celine SurfaceView fehlt");
        }

        void install() {
            if (installed) return;
            installed = true;
            view.addOnAttachStateChangeListener(this);
            main.removeCallbacks(snapshotLoop);
            resumeSnapshots();
            Celine3DDiagnostics.record(activity, "V80-510",
                    "CALL Surface-Transition-Guard aktiv",
                    "directSurfacePixelCopy=true cameraPoseRendererOwnership=false");
        }

        void captureSurfaceFrame() {
            if (transitionFailed || !view.hasInitialVisibilityConfirmation() || snapshotInFlight || cover != null
                    || surfaceHeldInvisible || !surface.isAttachedToWindow()) return;
            final boolean emulator = Celine3DView.usesSoftwareRenderThread();
            // The real entry click takes priority over new optional work. An already
            // admitted native copy still owns its ticket and bitmap until completion.
            if (emulator && (SystemClock.elapsedRealtime() < optionalSnapshotNotBefore
                    || CelineVideoCallV45.isEntryTransitionPending(activity))) return;
            int width = surface.getWidth();
            int height = surface.getHeight();
            if (width <= 1 || height <= 1) return;

            final Bitmap bitmap;
            try {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            } catch (Throwable error) {
                return;
            }
            final long generation = transitionGeneration;
            final CelineFrameReadinessV85.Frame frame = view.currentReadyFrame();
            final boolean call = CelineCallUpperBodyPresenceV55.isCallStage(view);
            if (frame == null) { bitmap.recycle(); return; }
            snapshotInFlight = true;
            final long requestAt = SystemClock.elapsedRealtime();
            try {
                if (!view.requestCurrentSurfaceCopy(frame, bitmap, main, "periodic",
                        requestAt, Long.MAX_VALUE,
                        () -> generationCurrent(generation), result -> {
                    snapshotInFlight = false;
                    if (emulator && generationCurrent(generation)) {
                        long now = SystemClock.elapsedRealtime();
                        long cooldown = CelineApi29PixelCopyDispatchV85.optionalCooldownMs(now - requestAt);
                        optionalSnapshotNotBefore = now + cooldown;
                        if (cooldown > SNAPSHOT_INTERVAL_MS) {
                            android.util.Log.i("Celine3D", "VIS-OPTIONAL-PACE elapsedMs="
                                    + (now - requestAt) + " cooldownMs=" + cooldown
                                    + " transitionGeneration=" + generation);
                        }
                    }
                    if (!frameCurrent(generation, frame, call) || cover != null || surfaceHeldInvisible
                            || result != PixelCopy.SUCCESS || bitmap.isRecycled()
                            || !hasVisibleCelinePixels(bitmap)) {
                        if (!bitmap.isRecycled()) bitmap.recycle();
                        return;
                    }
                    storeFrame(bitmap);
                })) {
                    snapshotInFlight = false;
                    bitmap.recycle();
                }
            } catch (Throwable error) {
                snapshotInFlight = false;
                bitmap.recycle();
            }
        }

        void storeFrame(Bitmap bitmap) {
            int[] contentLocation = new int[2];
            int[] surfaceLocation = new int[2];
            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null) {
                bitmap.recycle();
                return;
            }
            content.getLocationInWindow(contentLocation);
            surface.getLocationInWindow(surfaceLocation);
            Bitmap previous = lastFrame;
            lastFrame = bitmap;
            lastLeft = surfaceLocation[0] - contentLocation[0];
            lastTop = surfaceLocation[1] - contentLocation[1];
            lastWidth = bitmap.getWidth();
            lastHeight = bitmap.getHeight();
            if (cover == null && previous != null && previous != bitmap && !previous.isRecycled()) {
                previous.recycle();
            }
        }

        @Override public void onViewDetachedFromWindow(View v) {
            ++transitionGeneration;
            completion.begin(transitionGeneration);
            transitionFailed = false;
            main.removeCallbacks(snapshotLoop);
            if (!installed || lastFrame == null || lastFrame.isRecycled()
                    || lastWidth <= 1 || lastHeight <= 1) {
                Celine3DDiagnostics.record(activity, "V80-518",
                        "CALL Surface-Transition ohne Snapshot",
                        "failClosedCoverUnavailable=true");
                completion.fail(transitionGeneration);
                return;
            }
            installCover();
            if (cover != null) retireSurfaceLayerBeforeReparent();
        }

        @Override public void onViewAttachedToWindow(View v) {
            if (!installed) return;
            ++transitionGeneration;
            completion.begin(transitionGeneration);
            transitionFailed = false;
            optionalSnapshotNotBefore = 0L;
            main.removeCallbacks(snapshotLoop);
            if (surfaceHeldInvisible) {
                releaseReplacementSurfaceAfterRetirement(RETIRED_SURFACE_UI_FRAMES);
                return;
            }
            if (cover == null) {
                // No transition cover means no post-removal transition proof.
                // Keep ordinary snapshots alive, but do not grant CALL ready.
                completion.fail(transitionGeneration);
                resumeSnapshots();
                return;
            }
            transitionStartedAt = SystemClock.elapsedRealtime();
            postGuarded(() -> waitForReady(-1, -1, 0, 0), 140L);
        }

        /**
         * A Java detach plus SurfaceHolder destruction is not enough to guarantee that the retired
         * SurfaceControl layer has disappeared from the next window screenshot. Proof #122 showed a
         * stale CALL-sized surface still composited behind the recreated HOME surface, yielding a
         * room-inside-room duplicate even though there was only one Celine3DView constructor.
         *
         * Keep the real PixelCopy cover, but explicitly mark the child SurfaceView INVISIBLE while
         * detached. On reattach we allow two parent UI traversals with no SurfaceView layer before
         * making the replacement surface visible. This forces the retired compositor layer out of
         * the hierarchy before Android creates/presents the new HOME/CALL surface. No renderer,
         * camera, room or model state is changed.
         */
        void retireSurfaceLayerBeforeReparent() {
            try {
                surface.setVisibility(View.INVISIBLE);
                surfaceHeldInvisible = true;
                Celine3DDiagnostics.record(activity, "V80-514",
                        "Retired SurfaceView vor Reparent explizit ausgeblendet",
                        "surfaceVisibility=INVISIBLE compositorRetirementVerified=false");
            } catch (Throwable error) {
                surfaceHeldInvisible = false;
                Celine3DDiagnostics.error(activity, "V80-519",
                        "Retired SurfaceView Ausblendung FEHLER", error);
            }
        }

        void releaseReplacementSurfaceAfterRetirement(int uiFramesRemaining) {
            if (!installed || !surfaceHeldInvisible) return;
            if (!view.isAttachedToWindow()) {
                postGuarded(
                        () -> releaseReplacementSurfaceAfterRetirement(uiFramesRemaining), 70L);
                return;
            }
            if (uiFramesRemaining > 0) {
                postGuardedFrame(
                        () -> releaseReplacementSurfaceAfterRetirement(uiFramesRemaining - 1));
                return;
            }
            try {
                surface.setVisibility(View.VISIBLE);
                surfaceHeldInvisible = false;
                transitionStartedAt = SystemClock.elapsedRealtime();
                Celine3DDiagnostics.record(activity, "V80-515",
                        "Replacement SurfaceView nach UI-Traversals freigegeben",
                        "retiredUiFrames=" + RETIRED_SURFACE_UI_FRAMES
                                + " surfaceVisibility=VISIBLE compositorRetirementVerified=false");
                if (cover == null) {
                    postGuarded(this::resumeSnapshots, 140L);
                } else {
                    postGuarded(() -> waitForReady(-1, -1, 0, 0), 140L);
                }
            } catch (Throwable error) {
                surfaceHeldInvisible = false;
                try { surface.setVisibility(View.VISIBLE); } catch (Throwable ignored) {}
                Celine3DDiagnostics.error(activity, "V80-519",
                        "Replacement SurfaceView Freigabe FEHLER", error);
                if (cover != null) postGuarded(() -> waitForReady(-1, -1, 0, 0), 140L);
                else resumeSnapshots();
            }
        }

        void installCover() {
            ViewGroup rawContent = activity.findViewById(android.R.id.content);
            if (!(rawContent instanceof FrameLayout)) return;
            FrameLayout content = (FrameLayout) rawContent;
            removeCover(false);

            ImageView image = new ImageView(activity);
            image.setScaleType(ImageView.ScaleType.FIT_XY);
            image.setImageBitmap(lastFrame);
            coverSourceFrame = lastFrame;
            image.setClickable(false);
            image.setFocusable(false);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(lastWidth, lastHeight);
            lp.leftMargin = lastLeft;
            lp.topMargin = lastTop;
            content.addView(image, lp);
            image.setElevation(100000f);
            image.bringToFront();
            cover = image;
            transitionStartedAt = SystemClock.elapsedRealtime();
            Runnable raise = () -> { if (cover == image) image.bringToFront(); };
            main.post(raise);
            main.postDelayed(raise, 80L);
            main.postDelayed(raise, 220L);
            Celine3DDiagnostics.record(activity, "V80-511",
                    "Letzten echten Celine-Frame über Surface-Rebuild gehalten",
                    "rect=" + lastLeft + "," + lastTop + " " + lastWidth + "x" + lastHeight);
        }

        void waitForReady(int priorWidth, int priorHeight, int stablePasses, int attempts) {
            if (!installed || transitionFailed || cover == null) return;
            if (surfaceHeldInvisible || !view.isAttachedToWindow()) {
                if (attempts < MAX_READY_ATTEMPTS) {
                    postGuarded(() -> waitForReady(priorWidth, priorHeight, 0, attempts + 1), 140L);
                } else {
                    failTransition("V80-517", "Target Surface unavailable", attempts,
                            SystemClock.elapsedRealtime() - transitionStartedAt);
                }
                return;
            }
            int width = surface.getWidth();
            int height = surface.getHeight();
            int nextStable = width > 1 && height > 1 && width == priorWidth && height == priorHeight
                    ? stablePasses + 1 : 0;
            long elapsed = SystemClock.elapsedRealtime() - transitionStartedAt;
            if (attempts >= MAX_READY_ATTEMPTS) {
                // #1966: timeout used to remove the cover, then a later direct
                // copy emitted V80-512 although the actual display was black.
                failTransition("V80-517", "Target not verified before cover deadline", attempts, elapsed);
                return;
            }
            if (elapsed < MIN_READY_MS || nextStable < 3 || snapshotInFlight) {
                postGuarded(() -> waitForReady(width, height, nextStable, attempts + 1), 140L);
                return;
            }
            captureReadyTargetFrame(width, height, attempts);
        }

        void captureReadyTargetFrame(int width, int height, int attempts) {
            if (cover == null || surfaceHeldInvisible || snapshotInFlight
                    || !surface.isAttachedToWindow()) {
                postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 140L);
                return;
            }
            final boolean call = CelineCallUpperBodyPresenceV55.isCallStage(view);
            // V45 owns its entry cover and visibility confirmation. Do not copy
            // against its active fade or cancel its pending completion callback.
            if (call && (CelineVideoCallV45.isEntryTransitionPending(activity) || !v45CoverAbsent())) {
                postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 140L);
                return;
            }
            final Bitmap bitmap;
            try {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            } catch (Throwable error) {
                postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 160L);
                return;
            }
            final long generation = transitionGeneration;
            final CelineFrameReadinessV85.Frame frame = view.currentReadyFrame();
            final ImageView expectedCover = cover;
            if (frame == null) {
                bitmap.recycle();
                postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 140L);
                return;
            }
            snapshotInFlight = true;
            try {
                if (!view.requestCurrentSurfaceCopy(frame, bitmap, main, "transition-target",
                        SystemClock.elapsedRealtime(), Long.MAX_VALUE,
                        () -> generationCurrent(generation), result -> {
                    snapshotInFlight = false;
                    if (!generationCurrent(generation) || cover != expectedCover || cover == null) {
                        bitmap.recycle();
                        return;
                    }
                    if (!frameCurrent(generation, frame, call) || result != PixelCopy.SUCCESS
                            || !hasVisibleCelinePixels(bitmap)
                            || !(call ? v45CoverAbsent() : clearV45TransitionCover())) {
                        bitmap.recycle();
                        postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 140L);
                        return;
                    }
                    storeFrame(bitmap);
                    ImageView current = cover;
                    if (current == null) return;
                    current.setImageBitmap(lastFrame);
                    moveCoverToCurrentSurface();
                    current.animate().alpha(0f).setDuration(130L).withEndAction(() -> {
                        if (!generationCurrent(generation) || cover != expectedCover) return;
                        removeCover(true);
                        waitForCoverFreeDirectFrame(POST_REMOVAL_UI_FRAMES, 0);
                    }).start();
                })) {
                    snapshotInFlight = false;
                    bitmap.recycle();
                    postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 140L);
                }
            } catch (Throwable error) {
                snapshotInFlight = false;
                bitmap.recycle();
                postGuarded(() -> waitForReady(width, height, 0, attempts + 1), 160L);
            }
        }

        /**
         * V80-512 is a proof/readiness marker, so Java-side removeView() alone is not sufficient.
         * Proof #1074 captured a stale transition bitmap composited over the returned HOME roughly
         * 200 ms after removeView while the UI thread was skipping frames. Wait for two actual UI
         * traversal opportunities after cover removal, then require a fresh direct SurfaceView
         * PixelCopy before announcing that the cover-free target frame is visible.
         */
        void waitForCoverFreeDirectFrame(int uiFramesRemaining, int attempts) {
            if (!installed || cover != null) return;
            if (surfaceHeldInvisible || !view.isAttachedToWindow() || !surface.isAttachedToWindow()
                    || surface.getWidth() <= 1 || surface.getHeight() <= 1 || snapshotInFlight) {
                retryCoverFreeDirectFrame(uiFramesRemaining, attempts);
                return;
            }
            if (uiFramesRemaining > 0) {
                postGuardedFrame(() -> waitForCoverFreeDirectFrame(uiFramesRemaining - 1, attempts));
                return;
            }

            int width = surface.getWidth();
            int height = surface.getHeight();
            final Bitmap bitmap;
            try {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            } catch (Throwable error) {
                retryCoverFreeDirectFrame(0, attempts);
                return;
            }
            final long generation = transitionGeneration;
            final CelineFrameReadinessV85.Frame frame = view.currentReadyFrame();
            final boolean call = CelineCallUpperBodyPresenceV55.isCallStage(view);
            if (frame == null || !v45CoverAbsent()) {
                bitmap.recycle();
                retryCoverFreeDirectFrame(0, attempts);
                return;
            }
            snapshotInFlight = true;
            try {
                if (!view.requestCurrentSurfaceCopy(frame, bitmap, main, "post-removal",
                        SystemClock.elapsedRealtime(), Long.MAX_VALUE,
                        () -> generationCurrent(generation), result -> {
                    snapshotInFlight = false;
                    if (!generationCurrent(generation)) { bitmap.recycle(); return; }
                    if (!frameCurrent(generation, frame, call) || !v45CoverAbsent()
                            || cover != null || surfaceHeldInvisible
                            || !view.isAttachedToWindow() || !surface.isAttachedToWindow()
                            || result != PixelCopy.SUCCESS || bitmap.isRecycled()
                            || !hasVisibleCelinePixels(bitmap)) {
                        if (!bitmap.isRecycled()) bitmap.recycle();
                        retryCoverFreeDirectFrame(0, attempts);
                        return;
                    }
                    storeFrame(bitmap);
                    if (bitmap.isRecycled()) { retryCoverFreeDirectFrame(0, attempts); return; }
                    if (!completion.complete(generation, frame)) return;
                    resumeSnapshots();
                    Celine3DDiagnostics.record(activity, "V80-512",
                            "Surface-Rebuild auf direkten echten Zielframe freigegeben",
                            "directSurfaceFrameVisible=true stableStage=true v45CoverCleared=true"
                                    + " retiredSurfaceUiFrames=" + RETIRED_SURFACE_UI_FRAMES
                                    + " coverFreeUiFrames=" + POST_REMOVAL_UI_FRAMES
                                    + " postRemovalPixelCopy=true target=" + (call ? "CALL" : "HOME")
                                    + " transitionGeneration=" + generation
                                    + " surfaceGeneration=" + frame.surface
                                    + " renderGeneration=" + frame.render
                                    + " composedDisplayVerified=false");
                    if (call) CelineVideoCallV45.onSurfaceTransitionTerminal(activity, view, true);
                })) {
                    snapshotInFlight = false;
                    bitmap.recycle();
                    retryCoverFreeDirectFrame(0, attempts);
                }
            } catch (Throwable error) {
                snapshotInFlight = false;
                bitmap.recycle();
                retryCoverFreeDirectFrame(0, attempts);
            }
        }

        void retryCoverFreeDirectFrame(int uiFramesRemaining, int attempts) {
            if (!installed || cover != null) return;
            if (attempts >= MAX_READY_ATTEMPTS) {
                failTransition("V80-516", "Post-removal direct frame unverified", attempts,
                        SystemClock.elapsedRealtime() - transitionStartedAt);
                return;
            }
            postGuarded(
                    () -> waitForCoverFreeDirectFrame(uiFramesRemaining, attempts + 1), 140L);
        }

        void failTransition(String code, String reason, int attempts, long elapsed) {
            if (transitionFailed) return;
            transitionFailed = true;
            completion.fail(transitionGeneration);
            main.removeCallbacks(snapshotLoop);
            Celine3DDiagnostics.record(activity, code, "Surface-Transition nicht freigegeben",
                    reason + " coverRetained=" + (cover != null) + " attempts=" + attempts
                            + " elapsed=" + elapsed + " v80ReadyMarkerSuppressed=true");
            if (CelineCallUpperBodyPresenceV55.isCallStage(view)) {
                CelineVideoCallV45.onSurfaceTransitionTerminal(activity, view, false);
            }
            // Keep the last genuine cover if available, visibly report failure,
            // and let a new user transition invalidate it; never label it READY.
            android.widget.Toast.makeText(activity,
                    "3D-Übergang konnte nicht bestätigt werden. Bitte erneut versuchen.",
                    android.widget.Toast.LENGTH_SHORT).show();
        }

        boolean hasVisibleCelinePixels(Bitmap bitmap) {
            if (bitmap == null || bitmap.isRecycled()) return false;
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            if (width <= 1 || height <= 1) return false;
            int stride = Math.max(1, Math.min(width, height) / 180);
            int sampled = 0;
            int visible = 0;
            for (int y = 0; y < height; y += stride) {
                for (int x = 0; x < width; x += stride) {
                    int pixel = bitmap.getPixel(x, y);
                    sampled++;
                    int alpha = (pixel >>> 24) & 0xff;
                    int red = (pixel >>> 16) & 0xff;
                    int green = (pixel >>> 8) & 0xff;
                    int blue = pixel & 0xff;
                    if (alpha > 20 && red + green + blue > 75) visible++;
                }
            }
            return visible >= Math.max(16, sampled / 500);
        }

        void moveCoverToCurrentSurface() {
            if (cover == null) return;
            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null) return;
            int[] contentLocation = new int[2];
            int[] surfaceLocation = new int[2];
            content.getLocationInWindow(contentLocation);
            surface.getLocationInWindow(surfaceLocation);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Math.max(1, surface.getWidth()), Math.max(1, surface.getHeight()));
            lp.leftMargin = surfaceLocation[0] - contentLocation[0];
            lp.topMargin = surfaceLocation[1] - contentLocation[1];
            cover.setLayoutParams(lp);
            cover.bringToFront();
        }

        Object v45Session() {
            try {
                Field sessionsField = CelineVideoCallV45.class.getDeclaredField("SESSIONS");
                sessionsField.setAccessible(true);
                Object raw = sessionsField.get(null);
                if (!(raw instanceof Map)) return null;
                return ((Map<?, ?>) raw).get(activity);
            } catch (Throwable ignored) {
                return null;
            }
        }

        boolean v45CoverAbsent() {
            Object session = v45Session();
            if (session == null) return false;
            try {
                Field field = session.getClass().getDeclaredField("transitionCover");
                field.setAccessible(true);
                return field.get(session) == null;
            } catch (Throwable error) {
                return false;
            }
        }

        boolean clearV45TransitionCover() {
            Object session = v45Session();
            if (session == null) return false;
            try {
                Field field = session.getClass().getDeclaredField("transitionCover");
                field.setAccessible(true);
                Object old = field.get(session);
                Method method = session.getClass().getDeclaredMethod("clearTransitionCover");
                method.setAccessible(true);
                method.invoke(session);
                return field.get(session) == null
                        && (!(old instanceof View) || ((View) old).getParent() == null);
            } catch (Throwable error) {
                Celine3DDiagnostics.error(activity, "V80-519", "V45 Cover-Freigabe FEHLER", error);
                return false;
            }
        }

        void removeCover(boolean keepFrame) {
            ImageView current = cover;
            Bitmap staleCoverFrame = coverSourceFrame;
            cover = null;
            coverSourceFrame = null;
            if (current != null) {
                current.animate().cancel();
                current.setImageDrawable(null);
                if (current.getParent() instanceof ViewGroup) {
                    ((ViewGroup) current.getParent()).removeView(current);
                }
            }
            if (staleCoverFrame != null && staleCoverFrame != lastFrame && !staleCoverFrame.isRecycled()) {
                staleCoverFrame.recycle();
            }
            if (!keepFrame && lastFrame != null && lastFrame.isRecycled()) lastFrame = null;
        }
    }
}
