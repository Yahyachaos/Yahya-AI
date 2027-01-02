package de.yahya.ai;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.filament.Camera;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Locale;
import java.util.WeakHashMap;

/**
 * v45 turns the existing v44 room into a real in-app voice/video-call experience.
 * It deliberately reuses MainActivity's established AI, memory and TTS pipeline.
 * Speech recognition stays inside Yahya AI, so the conversation can loop:
 * listen -> think -> speak -> listen without opening Android's external speech UI.
 */
final class CelineVideoCallV45 {
    private static final WeakHashMap<Activity, Session> SESSIONS = new WeakHashMap<>();
    private static final int REQ_CALL_MIC = 145;
    private static final float CALL_ROOM_REFERENCE_ASPECT = 1280f / 1024f;

    private CelineVideoCallV45() {}

    static void install(Activity activity, View decor) {
        if (!(activity instanceof MainActivity) || decor == null) return;
        Session session;
        synchronized (SESSIONS) {
            session = SESSIONS.get(activity);
            if (session == null) {
                session = new Session((MainActivity) activity, decor);
                SESSIONS.put(activity, session);
            }
        }
        session.installEntryButton();
        session.resumeIfNeeded();
    }

    // Called on the UI thread by the optional Surface snapshot producer.
    // Do not admit additional optional captures while the actual CALL entry
    // is waiting for its required window cover or the overlay is being revealed.
    static boolean isEntryTransitionPending(Activity activity) {
        Session session;
        synchronized (SESSIONS) { session = SESSIONS.get(activity); }
        return session != null && session.callActive
                && (session.entryVisibilityPending || session.endingCall || session.overlay == null || session.transitionCover != null);
    }

    // V80 owns the terminal post-removal pixel result. This notification runs
    // on UI only; Session rechecks the exact view, frame and current CALL.
    static void onSurfaceTransitionTerminal(Activity activity, Celine3DView view, boolean success) {
        Session session;
        synchronized (SESSIONS) { session = SESSIONS.get(activity); }
        if (session != null) session.onSurfaceTransitionTerminal(view, success);
    }

    static void onPaused(Activity activity) {
        Session s;
        synchronized (SESSIONS) { s = SESSIONS.get(activity); }
        if (s != null) s.pauseListening();
    }

    static void onDestroyed(Activity activity) {
        Session s;
        synchronized (SESSIONS) { s = SESSIONS.remove(activity); }
        if (s != null) s.destroy();
    }

    private static final class Session implements RecognitionListener {
        final MainActivity activity;
        final View decor;
        final Handler main = new Handler(Looper.getMainLooper());
        final float density;

        SpeechRecognizer recognizer;
        boolean callActive;
        boolean entryPreparationPending;
        boolean endingCall;
        boolean muted;
        boolean listening;
        boolean awaitingReply;
        boolean sawSpeaking;
        boolean paused;
        long awaitingSince;
        long callStartedAt;
        long callGeneration;
        // Independent of the cover: the transition guard may clear its bitmap
        // while the required V45 visibility probe still owns its deadline.
        boolean entryVisibilityPending;
        boolean callTransitionReady;
        boolean callTransitionFailed;
        CelineFrameReadinessV85.Frame entrySurfaceFrame;
        long callTransitionReadyStartedAt;

        ViewGroup originalStageParent;
        int originalStageIndex = -1;
        ViewGroup.LayoutParams originalStageLayout;
        FrameLayout avatarStage;
        FrameLayout overlay;
        ImageView transitionCover;
        Bitmap transitionBitmap;
        TextView callStatus;
        TextView caption;
        TextView timer;
        Button micButton;

        final Runnable monitor = new Runnable() {
            @Override public void run() {
                if (!callActive) return;
                updateTimer();
                String state = mainStatusText();
                String lower = state.toLowerCase(Locale.GERMANY);

                if (lower.contains("spricht") || lower.contains("bereitet ihre stimme") || lower.contains("bereitet ihre lokale stimme")) {
                    sawSpeaking = true;
                    setCallStatus(lower.contains("bereitet") ? "Celin antwortet gleich …" : "Celin spricht …");
                    stopListeningOnly();
                } else if (lower.contains("denkt") || lower.contains("führt aus")) {
                    setCallStatus("Celin denkt …");
                    stopListeningOnly();
                } else if (awaitingReply && sawSpeaking && isReadyState(lower)) {
                    awaitingReply = false;
                    sawSpeaking = false;
                    setCallStatus("Celin hört zu …");
                    scheduleListen(420L);
                } else if (awaitingReply && (lower.contains("cloud-fehler") || lower.contains("stimmenfehler"))
                        && SystemClock.elapsedRealtime() - awaitingSince > 1200L) {
                    awaitingReply = false;
                    sawSpeaking = false;
                    setCallStatus("Ich höre weiter zu …");
                    scheduleListen(650L);
                } else if (awaitingReply && SystemClock.elapsedRealtime() - awaitingSince > 30000L) {
                    awaitingReply = false;
                    sawSpeaking = false;
                    setCallStatus("Celin hört wieder zu …");
                    scheduleListen(500L);
                }

                main.postDelayed(this, 120L);
            }
        };

        Session(MainActivity activity, View decor) {
            this.activity = activity;
            this.decor = decor;
            density = Math.max(1f, activity.getResources().getDisplayMetrics().density);
        }

        void installEntryButton() {
            Button entry = findButtonByText(decor, "Mit Celin sprechen");
            if (entry == null) entry = findButtonByText(decor, "Mit Celin videochatten");
            if (entry == null) return;
            entry.setText("📞  Mit Celin videochatten");
            entry.setOnClickListener(v -> {
                traceCallInput("click active=" + callActive);
                if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    traceCallInput("permission-required");
                    activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_CALL_MIC);
                    Toast.makeText(activity, "Bitte Mikrofon erlauben und danach den Videochat erneut starten.", Toast.LENGTH_LONG).show();
                    return;
                }
                startCall();
            });
        }

        void traceCallInput(String detail) {
            if (Celine3DView.usesSoftwareRenderThread()) {
                android.util.Log.i("Celine3D", "CALL-INPUT " + detail
                        + " at=" + SystemClock.elapsedRealtime());
            }
        }

        void startCall() {
            if (callActive) {
                traceCallInput("already-active");
                return;
            }
            avatarStage = findAvatarStage(decor);
            traceCallInput("stage-found=" + (avatarStage != null));
            if (avatarStage == null) {
                Toast.makeText(activity, "Celines 3D-Ansicht ist noch nicht bereit.", Toast.LENGTH_SHORT).show();
                return;
            }

            callActive = true;
            callGeneration++;
            entryVisibilityPending = true;
            callTransitionReady = false;
            callTransitionFailed = false;
            entrySurfaceFrame = null;
            paused = false;
            muted = false;
            awaitingReply = false;
            sawSpeaking = false;
            callStartedAt = SystemClock.elapsedRealtime();
            captureTransitionCover(callGeneration, 3);
        }

        boolean currentCoverSource(ViewGroup content, View windowDecor) {
            return !activity.isFinishing() && !activity.isDestroyed() && !paused
                    && content != null && windowDecor != null
                    && activity.getWindow().peekDecorView() == windowDecor
                    && activity.findViewById(android.R.id.content) == content
                    && content.isAttachedToWindow() && windowDecor.isAttachedToWindow()
                    && content.isLaidOut() && windowDecor.isLaidOut()
                    && content.getWidth() > 1 && content.getHeight() > 1
                    && windowDecor.getWidth() > 1 && windowDecor.getHeight() > 1
                    && content.getWindowVisibility() == View.VISIBLE
                    && content.getWindowToken() != null
                    && content.getWindowToken().equals(windowDecor.getWindowToken())
                    && content.getRootView() == windowDecor.getRootView();
        }

        void retryTransitionCover(long generation, int remaining, String reason, boolean requestDraw) {
            if (!currentEntry(generation) || overlay != null) return;
            if (remaining <= 1 || paused) {
                abortCallBeforeOverlay(reason);
                return;
            }
            // Android's Window PixelCopy requires an actual backing surface.
            // If it is not ready, request a normal root draw; never synthesize
            // a cover or assume a submitted draw is a valid surface.
            View root = activity.getWindow().peekDecorView();
            if (requestDraw && root != null && root.isAttachedToWindow()) {
                root.postInvalidateOnAnimation();
            }
            if (!main.postDelayed(() -> captureTransitionCover(generation, remaining - 1), 90L)) {
                abortCallBeforeOverlay("transition retry rejected: " + reason);
            }
        }

        void captureTransitionCover(long generation, int remaining) {
            if (!currentEntry(generation) || overlay != null) return;
            final android.view.Window window = activity.getWindow();
            final View windowDecor = window.peekDecorView();
            final ViewGroup content = activity.findViewById(android.R.id.content);
            if (!currentCoverSource(content, windowDecor)) {
                retryTransitionCover(generation, remaining, "HOME window/content not ready", true);
                return;
            }

            // The previous Window path bypassed the process-wide native copy
            // ticket. #1961 API29 showed repeated direct copies plus root HWUI
            // dequeue failures before CALL. Serialize with those copies while
            // retaining the original three attempts and 90 ms retry interval.
            final boolean emulator = Celine3DView.usesSoftwareRenderThread();
            final CelineApi29PixelCopyDispatchV85.Ticket ticket = emulator
                    ? CelineApi29PixelCopyDispatchV85.tryAcquire() : null;
            if (emulator && ticket == null) {
                retryTransitionCover(generation, remaining, "HOME copy ticket busy", false);
                return;
            }
            int[] location = new int[2];
            content.getLocationInWindow(location);
            final Rect source = new Rect(location[0], location[1],
                    location[0] + content.getWidth(), location[1] + content.getHeight());
            final Bitmap bitmap;
            try {
                bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888);
            } catch (Throwable e) {
                if (ticket != null) ticket.abandonBeforeDispatch();
                abortCallBeforeOverlay("transition bitmap allocation failed: " + e.getClass().getSimpleName());
                return;
            }

            final String sourceState = " generation=" + generation + " rect=" + source.toShortString()
                    + " decor=" + windowDecor.getWidth() + "x" + windowDecor.getHeight()
                    + " attached=" + content.isAttachedToWindow() + "/" + windowDecor.isAttachedToWindow()
                    + " laidOut=" + content.isLaidOut() + "/" + windowDecor.isLaidOut()
                    + " focus=" + windowDecor.hasWindowFocus()
                    + " bitmapMutable=" + bitmap.isMutable() + " bitmapRecycled=" + bitmap.isRecycled();
            try {
                traceCallInput("window-copy request remaining=" + remaining + sourceState);
                PixelCopy.request(window, source, bitmap, result -> {
                    if (ticket != null && !ticket.claimCallback()) return;
                    try {
                        traceCallInput("window-copy callback result=" + result + " remaining=" + remaining
                                + " generation=" + generation);
                        if (!currentEntry(generation) || overlay != null) {
                            bitmap.recycle();
                            return;
                        }
                        if (result == PixelCopy.SUCCESS && currentCoverSource(content, windowDecor)) {
                            installTransitionCover(content, bitmap);
                            beginCallAfterTransitionCover();
                            return;
                        }
                        bitmap.recycle();
                        retryTransitionCover(generation, remaining,
                                "PixelCopy failed or source retired result=" + result, true);
                    } finally {
                        if (ticket != null) ticket.callbackFinished();
                    }
                }, main);
                traceCallInput("window-copy returned remaining=" + remaining);
            } catch (IllegalArgumentException invalidSource) {
                // AOSP validates destination, decor and backing Surface before
                // native copy admission. Keep the actual message/stack instead
                // of guessing whether the Window surface or another input failed.
                android.util.Log.w("Celine3D", "CALL-INPUT window-copy validation exception"
                        + sourceState, invalidSource);
                traceCallInput("window-copy exception=" + invalidSource.getClass().getSimpleName()
                        + " message=" + invalidSource.getMessage());
                if (ticket == null || ticket.claimCallback()) {
                    try { bitmap.recycle(); }
                    finally { if (ticket != null) ticket.callbackFinished(); }
                }
                // API29 #1972: ViewRoot's real Window surface was invalid,
                // despite attached/laid-out/focused views. Request an actual
                // root layout traversal, not another SurfaceView capture.
                // Keep the existing attempt count/90ms interval and require
                // a successful Window PixelCopy before installing any cover.
                if (emulator && android.os.Build.VERSION.SDK_INT == 29 && remaining > 1
                        && currentEntry(generation) && overlay == null
                        && currentCoverSource(content, windowDecor)
                        && "Window doesn't have a backing surface!".equals(invalidSource.getMessage())) {
                    windowDecor.requestLayout();
                    traceCallInput("root-window relayout requested generation=" + generation
                            + " remaining=" + remaining + " surfaceRecoveryVerified=false");
                }
                retryTransitionCover(generation, remaining,
                        "PixelCopy validation: " + invalidSource.getMessage(), true);
            } catch (Throwable uncertain) {
                // Unknown native submission state: do not recycle the bitmap
                // or release a pending callback's ownership prematurely.
                android.util.Log.w("Celine3D", "CALL-INPUT window-copy uncertain" + sourceState, uncertain);
                abortCallBeforeOverlay("PixelCopy request uncertain: " + uncertain.getClass().getSimpleName());
            } finally {
                if (ticket != null) ticket.requestReturned();
            }
        }

        void installTransitionCover(ViewGroup content, Bitmap bitmap) {
            clearTransitionCover();
            transitionBitmap = bitmap;
            transitionCover = new ImageView(activity);
            transitionCover.setScaleType(ImageView.ScaleType.FIT_XY);
            transitionCover.setImageBitmap(bitmap);
            transitionCover.setClickable(true);
            transitionCover.setFocusable(true);
            content.addView(transitionCover, new ViewGroup.LayoutParams(-1, -1));
            transitionCover.bringToFront();
            Celine3DDiagnostics.record(activity, "V45-120", "CALL Übergangsframe gesichert",
                    "content=" + content.getWidth() + "x" + content.getHeight() + " · PixelCopy window content");
        }

        void beginCallAfterTransitionCover() {
            final long generation = callGeneration;
            if (!currentEntry(generation) || entryPreparationPending) return;
            entryPreparationPending = true;
            prepareStageMove(() -> currentEntry(generation) && !paused && overlay == null
                            && !activity.isFinishing() && !activity.isDestroyed(),
                    () -> {
                        entryPreparationPending = false;
                        beginPreparedCall(generation);
                    },
                    () -> {
                        if (!currentEntry(generation)) return;
                        entryPreparationPending = false;
                        abortCallBeforeOverlay("old Surface retirement not confirmed before CALL", true);
                    });
        }

        void beginPreparedCall(long generation) {
            if (!currentEntry(generation)) return;
            buildOverlay();
            reparentStageIntoCall();
            if (transitionCover != null) transitionCover.bringToFront();
            ensureRecognizer();
            setAvatarState("LISTENING");
            setCallStatus("Celin hört zu …");
            Celine3DDiagnostics.record(activity, "V45-100", "Live-Videochat gestartet",
                    "inAppSpeechRecognizer=on · autoConversationLoop=on · v43 texture/unlit unchanged");

            main.removeCallbacks(monitor);
            main.post(monitor);
            main.postDelayed(() -> {
                if (!currentEntry(generation)) return;
                CelineVideoChatV44.ensure(activity, activity.getWindow().getDecorView());
                applyCallLens();
                callTransitionReadyStartedAt = SystemClock.elapsedRealtime();
                waitForStableCallStage(generation, -1, -1, 0, 0);
            }, 280L);
        }

        boolean currentEntry(long generation) {
            return callActive && !endingCall && !callTransitionFailed
                    && entryVisibilityPending && callGeneration == generation;
        }

        void waitForStableCallStage(long generation, int lastWidth, int lastHeight, int stablePasses, int attempts) {
            if (!currentEntry(generation)) return;
            Celine3DView threeD = find3D(avatarStage);
            if (threeD == null) {
                if (attempts >= 40) {
                    abortCallAfterOverlay("Celine3DView missing while waiting for CALL stage");
                } else {
                    main.postDelayed(() -> waitForStableCallStage(generation, lastWidth, lastHeight, 0, attempts + 1), 180L);
                }
                return;
            }

            int width = threeD.getWidth();
            int height = threeD.getHeight();
            int nextStable = width > 0 && height > 0 && width == lastWidth && height == lastHeight
                    ? stablePasses + 1 : 0;
            long elapsed = SystemClock.elapsedRealtime() - callTransitionReadyStartedAt;

            if (attempts >= 40) {
                abortCallAfterOverlay("CALL stage did not stabilize: " + width + "x" + height + " elapsed=" + elapsed);
                return;
            }
            if (elapsed < 2800L || nextStable < 4) {
                main.postDelayed(() -> waitForStableCallStage(generation, width, height, nextStable, attempts + 1), 180L);
                return;
            }

            applyCallLens();
            final int expectedWidth = width;
            final int expectedHeight = height;
            threeD.verifyVisibleFrame(main, visible -> {
                if (!currentEntry(generation)) return;
                final CelineFrameReadinessV85.Frame visibleFrame = threeD.currentReadyFrame();
                if (!visible || visibleFrame == null || find3D(avatarStage) != threeD) {
                    abortCallAfterOverlay("CALL production frame not visibly rendered");
                    return;
                }
                main.postDelayed(() -> {
                    if (!currentEntry(generation)) return;
                    int finalWidth = threeD.getWidth();
                    int finalHeight = threeD.getHeight();
                    if (finalWidth != expectedWidth || finalHeight != expectedHeight) {
                        waitForStableCallStage(generation, finalWidth, finalHeight, 0, attempts + 1);
                        return;
                    }
                    if (find3D(avatarStage) != threeD || threeD.currentReadyFrame() != visibleFrame
                            || !CelineCallUpperBodyPresenceV55.isCallStage(threeD)) {
                        abortCallAfterOverlay("CALL visibility generation retired before reveal");
                        return;
                    }
                    revealReadyCall(generation, visibleFrame);
                }, 220L);
            });
        }

        void revealReadyCall(long generation, CelineFrameReadinessV85.Frame frame) {
            if (!currentEntry(generation)) return;
            // Initial visibility is necessary, but not yet cover completion.
            Celine3DView threeD = find3D(avatarStage);
            if (threeD == null || CelineSurfaceTransitionGuardV80.callCompletion(threeD, frame)
                    == CelineTransitionCompletionV85.Status.FAILED) {
                rejectSurfaceTransition("V80 target failed before V45 reveal");
                return;
            }
            entrySurfaceFrame = frame;
            entryVisibilityPending = false;
            ImageView cover = transitionCover;
            if (cover == null) {
                finishReadyCall(generation, frame);
                return;
            }
            cover.animate().alpha(0f).setDuration(180L).withEndAction(() -> {
                if (!callActive || endingCall || callTransitionFailed
                        || callGeneration != generation || transitionCover != cover) return;
                clearTransitionCover();
                if (cover.getParent() == null) finishReadyCall(generation, frame);
            }).start();
        }

        void onSurfaceTransitionTerminal(Celine3DView view, boolean success) {
            if (!callActive || endingCall || callTransitionReady || callTransitionFailed
                    || find3D(avatarStage) != view
                    || !CelineCallUpperBodyPresenceV55.isCallStage(view)) return;
            if (!success) {
                rejectSurfaceTransition("V80 target/cover completion failed");
                return;
            }
            if (entrySurfaceFrame != null) finishReadyCall(callGeneration, entrySurfaceFrame);
        }

        void rejectSurfaceTransition(String reason) {
            if (callTransitionReady || callTransitionFailed) return;
            callTransitionFailed = true;
            entryVisibilityPending = false;
            entrySurfaceFrame = null;
            main.removeCallbacks(monitor);
            stopListeningOnly();
            // Do not remove a retained cover or force a new native move on
            // failure. Let the existing user exit path own any next transition.
            if (transitionCover != null) {
                transitionCover.setClickable(false);
                transitionCover.setFocusable(false);
            }
            setCallStatus("3D-Übergang nicht bestätigt. Bitte App neu starten.");
            Celine3DDiagnostics.record(activity, "V45-129", "CALL nicht freigegeben", reason);
        }

        void finishReadyCall(long generation, CelineFrameReadinessV85.Frame frame) {
            if (!callActive || endingCall || callTransitionReady || callTransitionFailed
                    || callGeneration != generation || entryVisibilityPending
                    || transitionCover != null || entrySurfaceFrame != frame) return;
            Celine3DView threeD = find3D(avatarStage);
            if (threeD == null || threeD.currentReadyFrame() != frame
                    || !CelineCallUpperBodyPresenceV55.isCallStage(threeD)) {
                rejectSurfaceTransition("CALL visibility retired during cover removal");
                return;
            }
            CelineTransitionCompletionV85.Status completion =
                    CelineSurfaceTransitionGuardV80.callCompletion(threeD, frame);
            if (completion == CelineTransitionCompletionV85.Status.WAITING) return;
            if (completion != CelineTransitionCompletionV85.Status.READY) {
                rejectSurfaceTransition("V80 target/cover completion not verified");
                return;
            }
            callTransitionReady = true;
            entrySurfaceFrame = null;
            Celine3DDiagnostics.record(activity, "V45-121", "CALL Übergang visuell bereit",
                    "stableStage=true · productionFrameVisible=true · cameraLayoutSettled=true"
                            + " callGeneration=" + generation + " surfaceGeneration=" + frame.surface
                            + " renderGeneration=" + frame.render
                            + " v45CoverRemoved=true v80PostRemovalVerified=true");
            if (Celine3DView.usesSoftwareRenderThread()) updateTimer();
            scheduleListen(300L);
        }

        void abortCallBeforeOverlay(String reason) {
            abortCallBeforeOverlay(reason, false);
        }

        void abortCallBeforeOverlay(String reason, boolean retainCover) {
            callActive = false;
            entryVisibilityPending = false;
            entryPreparationPending = false;
            callGeneration++;
            paused = false;
            Celine3DDiagnostics.record(activity, "V45-128", "CALL Start vor Overlay abgebrochen", reason);
            if (!retainCover) clearTransitionCover();
            Toast.makeText(activity, retainCover ? "3D-Übergang nicht bestätigt. Bitte App neu starten."
                    : "Videochat konnte nicht sauber starten. Bitte erneut versuchen.", Toast.LENGTH_SHORT).show();
        }

        void abortCallAfterOverlay(String reason) {
            Celine3DDiagnostics.record(activity, "V45-129", "CALL Übergang sicher abgebrochen", reason);
            Toast.makeText(activity, "Videochat wird sicher zurückgesetzt. Bitte erneut versuchen.", Toast.LENGTH_SHORT).show();
            endCall(() -> {
                final long endedGeneration = callGeneration;
                Celine3DView home = find3D(avatarStage);
                if (home != null) {
                    home.verifyVisibleFrame(main, visible -> {
                        if (visible && !callActive && callGeneration == endedGeneration) clearTransitionCover();
                    });
                }
            });
        }

        void clearTransitionCover() {
            if (transitionCover != null) {
                transitionCover.animate().cancel();
                transitionCover.setImageDrawable(null);
                if (transitionCover.getParent() instanceof ViewGroup) {
                    ((ViewGroup) transitionCover.getParent()).removeView(transitionCover);
                }
                transitionCover = null;
            }
            if (transitionBitmap != null) {
                if (!transitionBitmap.isRecycled()) transitionBitmap.recycle();
                transitionBitmap = null;
            }
        }

        void buildOverlay() {
            ViewGroup content = activity.findViewById(android.R.id.content);
            if (content == null) return;

            overlay = new FrameLayout(activity);
            overlay.setBackgroundColor(Color.rgb(8, 10, 15));
            overlay.setFocusableInTouchMode(true);
            overlay.setOnKeyListener((v, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    endCall();
                    return true;
                }
                return false;
            });

            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setPadding(dp(12), dp(10), dp(12), dp(14));
            overlay.addView(column, new FrameLayout.LayoutParams(-1, -1));

            LinearLayout top = new LinearLayout(activity);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView live = new TextView(activity);
            live.setText("●  Live mit Celin");
            live.setTextSize(19);
            live.setTextColor(Color.rgb(235, 236, 242));
            live.setTypeface(null, 1);
            top.addView(live, new LinearLayout.LayoutParams(0, dp(48), 1f));
            timer = new TextView(activity);
            timer.setText("00:00");
            timer.setTextSize(15);
            timer.setTextColor(Color.rgb(170, 174, 186));
            timer.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
            top.addView(timer, new LinearLayout.LayoutParams(dp(82), dp(48)));
            column.addView(top);

            callStatus = new TextView(activity);
            callStatus.setText("Verbinde mit Celin …");
            callStatus.setTextColor(Color.rgb(188, 192, 204));
            callStatus.setTextSize(14);
            callStatus.setGravity(Gravity.CENTER);
            callStatus.setPadding(dp(10), dp(7), dp(10), dp(7));
            column.addView(callStatus, new LinearLayout.LayoutParams(-1, dp(40)));

            caption = new TextView(activity);
            caption.setText("Sag einfach etwas – Celin hört dir zu.");
            caption.setTextColor(Color.WHITE);
            caption.setTextSize(15);
            caption.setGravity(Gravity.CENTER);
            caption.setPadding(dp(14), dp(9), dp(14), dp(9));
            caption.setBackground(round(Color.argb(190, 21, 24, 32), 18));

            LinearLayout controls = new LinearLayout(activity);
            controls.setGravity(Gravity.CENTER);
            controls.setPadding(0, dp(9), 0, 0);
            micButton = callButton("🎙  Mikrofon", Color.rgb(55, 59, 70));
            micButton.setOnClickListener(v -> toggleMute());
            Button endButton = callButton("✕  Auflegen", Color.rgb(190, 55, 66));
            endButton.setOnClickListener(v -> endCall());
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, dp(58), 1f);
            cp.setMargins(dp(5), 0, dp(5), 0);
            controls.addView(micButton, cp);
            LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(0, dp(58), 1f);
            ep.setMargins(dp(5), 0, dp(5), 0);
            controls.addView(endButton, ep);

            FrameLayout stageShell = new FrameLayout(activity);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1f);
            slp.setMargins(0, dp(5), 0, dp(7));
            column.addView(stageShell, slp);

            FrameLayout stageSlot = new FrameLayout(activity);
            stageSlot.setTag("v45-stage-slot");
            stageShell.addView(stageSlot, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            stageShell.post(() -> constrainCallStageToReferenceAspect(stageShell, stageSlot));

            column.addView(caption, new LinearLayout.LayoutParams(-1, dp(52)));
            column.addView(controls, new LinearLayout.LayoutParams(-1, dp(72)));

            content.addView(overlay, new ViewGroup.LayoutParams(-1, -1));
            overlay.requestFocus();
        }

        void constrainCallStageToReferenceAspect(FrameLayout stageShell, FrameLayout stageSlot) {
            if (!callActive || stageShell == null || stageSlot == null) return;
            int shellWidth = stageShell.getWidth();
            int shellHeight = stageShell.getHeight();
            if (shellWidth <= 1 || shellHeight <= 1) {
                main.postDelayed(() -> constrainCallStageToReferenceAspect(stageShell, stageSlot), 60L);
                return;
            }

            int targetWidth = shellWidth;
            int targetHeight = Math.round(targetWidth / CALL_ROOM_REFERENCE_ASPECT);
            if (targetHeight > shellHeight) {
                targetHeight = shellHeight;
                targetWidth = Math.round(targetHeight * CALL_ROOM_REFERENCE_ASPECT);
            }

            ViewGroup.LayoutParams raw = stageSlot.getLayoutParams();
            if (!(raw instanceof FrameLayout.LayoutParams)) return;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
            if (lp.width == targetWidth && lp.height == targetHeight && lp.gravity == Gravity.CENTER) return;
            lp.width = targetWidth;
            lp.height = targetHeight;
            lp.gravity = Gravity.CENTER;
            stageSlot.setLayoutParams(lp);
            Celine3DDiagnostics.record(activity, "V45-111", "CALL Raumformat an Referenz angepasst",
                    "shell=" + shellWidth + "x" + shellHeight
                            + " · stage=" + targetWidth + "x" + targetHeight
                            + " · aspect=" + CALL_ROOM_REFERENCE_ASPECT);
        }

        void reparentStageIntoCall() {
            if (avatarStage == null || overlay == null) return;
            View slot = findViewWithTag(overlay, "v45-stage-slot");
            if (!(slot instanceof FrameLayout)) return;
            FrameLayout target = (FrameLayout) slot;

            moveAvatarStage(() -> {
                if (avatarStage.getParent() instanceof ViewGroup) {
                    originalStageParent = (ViewGroup) avatarStage.getParent();
                    originalStageIndex = originalStageParent.indexOfChild(avatarStage);
                    originalStageLayout = avatarStage.getLayoutParams();
                    originalStageParent.removeView(avatarStage);
                }
                target.addView(avatarStage, new FrameLayout.LayoutParams(-1, -1));
            });
        }

        // Both directions prepare the live old Surface BEFORE the synchronous move.
        private void prepareStageMove(java.util.function.BooleanSupplier wanted,
                Runnable ready, Runnable failed) {
            Celine3DView threeD = find3D(avatarStage);
            if (threeD != null) {
                threeD.prepareStageReparent(wanted, ready, failed);
            } else if (Celine3DView.usesSoftwareRenderThread()) {
                failed.run();
            } else if (wanted.getAsBoolean()) {
                ready.run();
            } else {
                failed.run();
            }
        }

        // Both directions use the same synchronous UI-owned reparent bracket.
        private void moveAvatarStage(Runnable move) {
            Celine3DView threeD = find3D(avatarStage);
            if (threeD != null) threeD.runStageReparent(move);
            else move.run();
        }

        void applyCallLens() {
            // Never touch a worker-owned Filament Camera from MainActivity UI;
            // the renderer applies the software CALL snapshot/default lens.
            if (Celine3DView.usesSoftwareRenderThread()) return;
            try {
                Celine3DView threeD = find3D(avatarStage);
                if (threeD == null) return;
                Field f = Celine3DView.class.getDeclaredField("camera");
                f.setAccessible(true);
                Camera camera = (Camera) f.get(threeD);
                int w = Math.max(1, threeD.getWidth());
                int h = Math.max(1, threeD.getHeight());
                camera.setLensProjection(50.0, (double) w / (double) h, 0.05, 1000.0);
                Celine3DDiagnostics.record(activity, "V45-110", "Videochat-Nahkamera aktiv",
                        "lens=50mm · stage=" + w + "x" + h);
            } catch (Throwable e) {
                Celine3DDiagnostics.error(activity, "V45-119", "Videochat-Nahkamera FEHLER", e);
            }
        }

        void ensureRecognizer() {
            if (recognizer != null) return;
            if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
                setCallStatus("Spracherkennung ist auf diesem Gerät nicht verfügbar.");
                return;
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
            recognizer.setRecognitionListener(this);
        }

        Intent recognitionIntent() {
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "de-DE");
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "de-DE");
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 650L);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 420L);
            i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 450L);
            return i;
        }

        void scheduleListen(long delay) {
            if (!callActive || endingCall || !callTransitionReady || entryPreparationPending
                    || paused || muted || awaitingReply) return;
            main.postDelayed(this::startListeningNow, delay);
        }

        void startListeningNow() {
            if (!callActive || endingCall || !callTransitionReady || entryPreparationPending
                    || paused || muted || awaitingReply || listening) return;
            ensureRecognizer();
            if (recognizer == null) return;
            String state = mainStatusText().toLowerCase(Locale.GERMANY);
            if (state.contains("spricht") || state.contains("denkt") || state.contains("bereitet")) {
                scheduleListen(450L);
                return;
            }
            try {
                recognizer.startListening(recognitionIntent());
                listening = true;
                setAvatarState("LISTENING");
                setCallStatus("Celin hört zu …");
            } catch (Throwable e) {
                listening = false;
                setCallStatus("Mikrofon startet neu …");
                main.postDelayed(() -> scheduleListen(0L), 850L);
            }
        }

        void toggleMute() {
            muted = !muted;
            if (muted) {
                stopListeningOnly();
                setAvatarState("IDLE");
                setCallStatus("Mikrofon aus");
                if (micButton != null) micButton.setText("🔇  Mikrofon aus");
            } else {
                if (micButton != null) micButton.setText("🎙  Mikrofon");
                setCallStatus("Celin hört zu …");
                scheduleListen(200L);
            }
        }

        void pauseListening() {
            paused = true;
            stopListeningOnly();
        }

        void resumeIfNeeded() {
            if (!callActive || endingCall || entryPreparationPending) return;
            paused = false;
            main.postDelayed(() -> {
                CelineVideoChatV44.ensure(activity, activity.getWindow().getDecorView());
                applyCallLens();
                if (!muted && !awaitingReply) scheduleListen(400L);
            }, 350L);
        }

        void stopListeningOnly() {
            if (recognizer != null && listening) {
                try { recognizer.cancel(); } catch (Throwable ignored) {}
            }
            listening = false;
        }

        void endCall() { endCall(null); }

        void endCall(Runnable afterReturn) {
            if (!callActive || endingCall) return;
            if (overlay == null) {
                abortCallBeforeOverlay("CALL canceled before stage move", entryPreparationPending);
                return;
            }
            endingCall = true;
            entryVisibilityPending = false;
            callTransitionReady = false;
            entrySurfaceFrame = null;
            final long generation = ++callGeneration;
            paused = true;
            muted = false;
            awaitingReply = false;
            sawSpeaking = false;
            main.removeCallbacks(monitor);
            stopListeningOnly();
            stopCurrentSpeech();
            setAvatarState("IDLE");

            prepareStageMove(() -> callActive && endingCall && callGeneration == generation
                            && !activity.isFinishing() && !activity.isDestroyed(),
                    () -> finishEndCall(generation, afterReturn),
                    () -> {
                        if (!callActive || !endingCall || callGeneration != generation) return;
                        Celine3DDiagnostics.record(activity, "V45-129",
                                "HOME Übergang vor Reparent abgebrochen", "old CALL Surface retirement unconfirmed");
                        setCallStatus("3D-Übergang fehlgeschlagen. Bitte App neu starten.");
                        Toast.makeText(activity, "Bitte App neu starten.", Toast.LENGTH_SHORT).show();
                    });
        }

        void finishEndCall(long generation, Runnable afterReturn) {
            if (!callActive || !endingCall || callGeneration != generation) return;
            moveAvatarStage(() -> {
                if (avatarStage != null && avatarStage.getParent() instanceof ViewGroup) {
                    ((ViewGroup) avatarStage.getParent()).removeView(avatarStage);
                }
                if (originalStageParent != null && avatarStage != null) {
                    int index = Math.max(0, Math.min(originalStageIndex, originalStageParent.getChildCount()));
                    if (originalStageLayout != null) originalStageParent.addView(avatarStage, index, originalStageLayout);
                    else originalStageParent.addView(avatarStage, index);
                }
            });
            if (overlay != null && overlay.getParent() instanceof ViewGroup) {
                ((ViewGroup) overlay.getParent()).removeView(overlay);
            }
            overlay = null;
            callStatus = null;
            caption = null;
            timer = null;
            micButton = null;

            callActive = false;
            endingCall = false;
            paused = false;
            Celine3DDiagnostics.record(activity, "V45-190", "Live-Videochat beendet", "UI und Mikrofon sauber freigegeben");
            main.postDelayed(() -> {
                if (!callActive && callGeneration == generation) {
                    CelineVideoChatV44.ensure(activity, activity.getWindow().getDecorView());
                }
            }, 350L);
            if (afterReturn != null) afterReturn.run();
        }

        void destroy() {
            callActive = false;
            endingCall = false;
            entryPreparationPending = false;
            entryVisibilityPending = false;
            callGeneration++;
            main.removeCallbacks(monitor);
            stopListeningOnly();
            clearTransitionCover();
            if (recognizer != null) {
                try { recognizer.destroy(); } catch (Throwable ignored) {}
                recognizer = null;
            }
        }

        void submitRecognized(String text) {
            if (text == null) return;
            text = text.trim();
            if (text.isEmpty()) { scheduleListen(250L); return; }
            if (caption != null) caption.setText("Du: " + text);
            setCallStatus("Celin denkt …");
            setAvatarState("THINKING");
            awaitingReply = true;
            sawSpeaking = false;
            awaitingSince = SystemClock.elapsedRealtime();
            listening = false;
            try {
                Method submit = MainActivity.class.getDeclaredMethod("submit", String.class);
                submit.setAccessible(true);
                submit.invoke(activity, text);
                Celine3DDiagnostics.record(activity, "V45-130", "Gesprochener Satz an Celin übergeben",
                        "chars=" + text.length());
            } catch (Throwable e) {
                awaitingReply = false;
                setCallStatus("Gespräch konnte nicht übergeben werden.");
                Celine3DDiagnostics.error(activity, "V45-139", "Sprachsatz-Übergabe FEHLER", e);
                scheduleListen(900L);
            }
        }

        void stopCurrentSpeech() {
            try {
                Field f = MainActivity.class.getDeclaredField("tts");
                f.setAccessible(true);
                TextToSpeech tts = (TextToSpeech) f.get(activity);
                if (tts != null) tts.stop();
            } catch (Throwable ignored) {}
            try {
                Field f = MainActivity.class.getDeclaredField("neuralPlayer");
                f.setAccessible(true);
                MediaPlayer p = (MediaPlayer) f.get(activity);
                if (p != null) {
                    try { p.stop(); } catch (Throwable ignored) {}
                    try { p.release(); } catch (Throwable ignored) {}
                    f.set(activity, null);
                }
            } catch (Throwable ignored) {}
            try {
                Field f = MainActivity.class.getDeclaredField("localNeuralTts");
                f.setAccessible(true);
                Object local = f.get(activity);
                if (local instanceof LocalNeuralTtsEngine) ((LocalNeuralTtsEngine) local).release();
            } catch (Throwable ignored) {}
        }

        String mainStatusText() {
            try {
                Field f = MainActivity.class.getDeclaredField("status");
                f.setAccessible(true);
                Object v = f.get(activity);
                if (v instanceof TextView) {
                    CharSequence s = ((TextView) v).getText();
                    return s == null ? "" : s.toString();
                }
            } catch (Throwable ignored) {}
            return "";
        }

        void setAvatarState(String name) {
            try {
                Field f = MainActivity.class.getDeclaredField("avatarController");
                f.setAccessible(true);
                Object controller = f.get(activity);
                if (controller == null) return;
                Class<?> stateClass = Class.forName("de.yahya.ai.CelineAvatarController$State");
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object state = Enum.valueOf((Class<? extends Enum>) stateClass, name);
                Method m = controller.getClass().getDeclaredMethod("setState", stateClass);
                m.setAccessible(true);
                m.invoke(controller, state);
            } catch (Throwable ignored) {}
        }

        // #1959 API29: root-window HWUI dequeueBuffer timeout preceded cover
        // removal, while this 120 ms monitor repeatedly mutates identical text.
        // Avoid needless emulator relayout/redraw, without changing speech logic
        // or the visible elapsed-time value once the transition is revealed.
        void setCallStatus(String text) {
            if (callStatus != null && (!Celine3DView.usesSoftwareRenderThread()
                    || !text.contentEquals(callStatus.getText()))) callStatus.setText(text);
        }

        void updateTimer() {
            if (timer == null || callStartedAt <= 0) return;
            if (Celine3DView.usesSoftwareRenderThread() && !callTransitionReady) return;
            long seconds = Math.max(0L, (SystemClock.elapsedRealtime() - callStartedAt) / 1000L);
            String text = String.format(Locale.GERMANY, "%02d:%02d", seconds / 60L, seconds % 60L);
            if (!Celine3DView.usesSoftwareRenderThread() || !text.contentEquals(timer.getText())) timer.setText(text);
        }

        boolean isReadyState(String lower) {
            return lower.equals("bereit") || lower.contains("lokal bereit") || lower.contains("bereit ·");
        }

        @Override public void onReadyForSpeech(android.os.Bundle params) {
            listening = true;
            setCallStatus("Celin hört zu …");
        }
        @Override public void onBeginningOfSpeech() { setCallStatus("Ich höre dich …"); }
        @Override public void onRmsChanged(float rmsdB) {
            if (micButton != null && !muted) {
                float a = Math.max(0.72f, Math.min(1.0f, 0.78f + Math.max(0f, rmsdB) / 35f));
                micButton.setAlpha(a);
            }
        }
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {
            listening = false;
            setCallStatus("Einen Moment …");
        }
        @Override public void onError(int error) {
            listening = false;
            if (!callActive || paused || muted || awaitingReply) return;
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                setCallStatus("Mikrofon-Berechtigung fehlt.");
                return;
            }
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                setCallStatus("Mikrofon startet neu …");
                scheduleListen(850L);
                return;
            }
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    || error == SpeechRecognizer.ERROR_CLIENT) {
                setCallStatus("Celin hört zu …");
                scheduleListen(350L);
                return;
            }
            setCallStatus("Mikrofon verbindet neu …");
            scheduleListen(900L);
        }
        @Override public void onResults(android.os.Bundle results) {
            listening = false;
            ArrayList<String> list = results == null ? null : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (list == null || list.isEmpty()) { scheduleListen(300L); return; }
            submitRecognized(list.get(0));
        }
        @Override public void onPartialResults(android.os.Bundle partialResults) {
            ArrayList<String> list = partialResults == null ? null : partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (list != null && !list.isEmpty() && caption != null) caption.setText("Du: " + list.get(0));
        }
        @Override public void onEvent(int eventType, android.os.Bundle params) {}

        Button callButton(String text, int color) {
            Button b = new Button(activity);
            b.setText(text);
            b.setTextColor(Color.WHITE);
            b.setTextSize(15);
            b.setAllCaps(false);
            b.setBackground(round(color, 28));
            return b;
        }

        GradientDrawable round(int color, int radiusDp) {
            GradientDrawable g = new GradientDrawable();
            g.setColor(color);
            g.setCornerRadius(dp(radiusDp));
            return g;
        }

        int dp(float value) { return Math.round(value * density); }
    }

    private static FrameLayout findAvatarStage(View root) {
        Celine3DView threeD = find3D(root);
        if (threeD != null && threeD.getParent() instanceof FrameLayout) return (FrameLayout) threeD.getParent();
        return null;
    }

    private static Celine3DView find3D(View view) {
        if (view instanceof Celine3DView) return (Celine3DView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Celine3DView found = find3D(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static Button findButtonByText(View root, String contains) {
        if (root instanceof Button) {
            CharSequence t = ((Button) root).getText();
            if (t != null && t.toString().contains(contains)) return (Button) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                Button found = findButtonByText(g.getChildAt(i), contains);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findViewWithTag(View root, Object tag) {
        if (tag != null && tag.equals(root.getTag())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findViewWithTag(g.getChildAt(i), tag);
                if (found != null) return found;
            }
        }
        return null;
    }
}
