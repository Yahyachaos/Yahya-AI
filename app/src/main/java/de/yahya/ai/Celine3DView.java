package de.yahya.ai;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.opengl.Matrix;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;

import com.google.android.filament.Box;
import com.google.android.filament.Camera;
import com.google.android.filament.Engine;
import com.google.android.filament.Fence;
import com.google.android.filament.EntityManager;
import com.google.android.filament.IndirectLight;
import com.google.android.filament.LightManager;
import com.google.android.filament.MaterialInstance;
import com.google.android.filament.RenderableManager;
import com.google.android.filament.Renderer;
import com.google.android.filament.Scene;
import com.google.android.filament.Skybox;
import com.google.android.filament.SwapChain;
import com.google.android.filament.TransformManager;
import com.google.android.filament.Viewport;
import com.google.android.filament.gltfio.AssetLoader;
import com.google.android.filament.gltfio.FilamentAsset;
import com.google.android.filament.gltfio.Gltfio;
import com.google.android.filament.gltfio.ResourceLoader;
import com.google.android.filament.gltfio.UbershaderProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/** v60 direct Filament renderer with bounded camera search controls and production-model diagnostics. */
public final class Celine3DView extends FrameLayout {
    private static final String MODEL_PATH = "models/celine.glb";
    private static final String IMPORT_DIR = "models";
    private static final String IMPORT_FILE = "celine.glb";
    private static final float MODEL_TARGET_SIZE = 3.15f;
    // Presentation only: canonical S25 origin, with the camera facing the actually open -Z side.
    static final float S25_PRESENTATION_Z = CelineRoomWorldContractV80.RUNTIME_OFFSET_Z;
    static final float S25_PRESENTATION_YAW_DEG = 180.0f;
    static final float S25_PRESENTATION_XZ_SIGN = -1.0f;
    private static final float CAMERA_TARGET_Z = S25_PRESENTATION_Z;
    private static final float S25_GENERIC_CENTER_Y = 1.55f;
    private static final float CAMERA_BASE_DISTANCE = 5.0f;
    private static final float CAMERA_PAN_X_MAX = 2.50f;
    private static final float CAMERA_PAN_Y_MAX = 2.00f;
    private static final float CAMERA_ZOOM_MIN = 0.55f;
    private static final float CAMERA_ZOOM_MAX = 4.60f;

    // S25 presentation: the former external -Z eye looked through the immutable
    // drapes (native HOME failure, run 52613468235). Place the eye on their interior
    // side and left of the bed, using actual source-fidelity GLB triangle visibility
    // with the native root matrices. Target the upper body just in front of the
    // avatar's central HOME root. A shorter lens accommodates the shorter sightline.
    // HOME/CALL zoom normalization, pan/orbit and the avatar/world basis stay intact.
    // The final pre-render writer and reset share this same basis.
    private static final double REFERENCE_FOCAL_LENGTH_MM = 7.5;
    private static final double REFERENCE_EYE_X = -0.45;
    private static final double REFERENCE_EYE_Y = 1.20;
    private static final double REFERENCE_EYE_Z = -0.77;
    private static final double REFERENCE_TARGET_X = -0.05;
    private static final double REFERENCE_TARGET_Y = 1.02;
    private static final double REFERENCE_TARGET_Z = -0.30;
    private static final float CALL_REFERENCE_BASE_ZOOM = 0.70f;

    static { Gltfio.init(); }

    public interface VisibilityCallback { void onResult(boolean visible); }

    private static final class BonePose {
        final int instance;
        final float[] base;
        BonePose(int instance, float[] base) {
            this.instance = instance;
            this.base = base;
        }
    }

    private final Context appContext;
    private final SurfaceView surfaceView;
    private final CelineStageReparentScopeV80 stageReparent = new CelineStageReparentScopeV80();
    // The Actions software GPU stalls SurfaceFlinger/system_server when a full
    // Filament frame is submitted on *every* UI vsync. Keep the native device
    // render path unchanged; give the Android emulator accessibility/IME and
    // the main looper breathing room after each completed Filament frame.
    private static final boolean SOFTWARE_EMULATOR =
            "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE);
    // API29 native trace #1951: endFrame preceded the first producer queue by 9.7 s.
    // Avoid competing HWUI readback before the native commit command has returned.
    // API35 #1959: 35 NO_DATA results after Java endFrame; native trace had
    // dequeueBuffer but no Filament queueBuffer before visibility failed.
    // Use the existing nonblocking command-stream acknowledgement on API35 too.
    // It is not presentation evidence; the original pixel deadline still applies.
    private static final boolean SOFTWARE_PRODUCER_FENCE = SOFTWARE_EMULATOR
            && (Build.VERSION.SDK_INT == 29 || Build.VERSION.SDK_INT == 35);
    // #1961 API35 also submitted another native frame 19 ms after the
    // required visibility copy began, while HWUI copySurfaceInto/driver link
    // and the UI frame stalled. Use the existing exact-frame hold on both
    // evidenced emulator APIs, never beyond the original sample deadline.
    private static final boolean SOFTWARE_STARTUP_HOLD = SOFTWARE_PRODUCER_FENCE;
    // Real v80->v83 Android #48: software ANGLE reports 31/55 GPU frames at
    // 4950 ms, 100% jank, and 12 null UiAutomator roots even though HOME
    // is visibly drawn. Avoid immediately re-queueing the next costly native
    // frame: bound emulator-only submissions while preserving the complete
    // real Filament scene and untouched physical-device vsync cadence.
    // A 4 s inter-frame breathing interval is below the measured 4.95 s
    // saturated GPU fence, letting system UI/accessibility service requests
    // run between submissions; it is NOT proof of an emulator/functional PASS.
    private static final long SOFTWARE_EMULATOR_FRAME_GAP_MS = CelineStartupPacingV85.NORMAL_GAP_MS;
    private final Choreographer choreographer;
    // The ranchu/goldfish renderer can block for nearly 5 seconds inside one
    // native frame. A delayed UI Choreographer callback still blocks input once
    // it enters beginFrame/render/endFrame. The emulator owns a serialized
    // Filament client queue on a dedicated thread; real devices keep v80 UI
    // vsync unchanged. No synchronous UI -> renderer wait is introduced.
    private final HandlerThread softwareRenderThread;
    private final Handler softwareRenderHandler;
    private volatile boolean softwareSurfaceValid;
    // Same bounded retirement wait as the existing 48 x 140ms guard; no proof deadline extension.
    private static final long SOFTWARE_RETIREMENT_BUDGET_MS = 6720L;
    private final CelineSurfaceRetirementV85 softwareRetirement = new CelineSurfaceRetirementV85();
    // Permanent controller rejection: close the admitted frame on its retained
    // Surface, retire the native SwapChain, and only then remove the UI child.
    private volatile boolean softwareRemovalRequested;
    private volatile boolean softwareWindowFocused = true;
    private volatile boolean softwareCallStage;
    private volatile int softwareSurfaceSerial;
    private volatile int softwareWidth;
    private volatile int softwareHeight;
    private volatile int softwareRenderSerial;
    private boolean softwareCallZoomHeld;
    private float softwarePreCallZoom;
    private CelineCameraProofV85.Request softwareCameraProofRequest;
    private CelineFrameReadinessV85.Frame softwareCameraProofEpoch;
    private int softwareCameraGuardRenderables;
    private int softwareFrameTraceCount;
    // Owner writes only after a current successful frame submission; UI reads
    // to avoid repeated OPTIONAL copies between slow emulator submissions.
    // Submission is not queued-buffer, presentation, or visibility evidence.
    private volatile long softwareSubmittedFrameSequence;
    private long lastOptionalCopySubmission = -1L;
    private final CelineStartupPacingV85 softwareStartupPacing = new CelineStartupPacingV85();
    // Only a prepared synchronous stage reattach can wake an idle first tick.
    private volatile int softwareStageAttachRender = -1;
    // Owner-thread only; one pending frame callback, including replacement wake.
    private Runnable softwarePendingFrame;
    // Visibility is distinct from a submitted frame. Only a fresh successful PixelCopy sets this.
    private volatile CelineFrameReadinessV85.Frame softwareVisibleFrame;
    // Owner-only diagnostic deduplication; never used as readiness evidence.
    private CelineFrameReadinessV85.Frame softwareHeldStartupFrame;
    // The UI's active initial visibility probe is published before its first tick.
    private volatile VisibilityProbe softwareStartupProbe;
    // Candidate-local: optional full-size captures must not compete with initial visibility.
    private volatile boolean initialVisibilityConfirmed;
    private final CelineNativeFrameTransactionV85 softwareNativeFrame =
            new CelineNativeFrameTransactionV85();
    private volatile Engine engine;
    private final CelineProducerFenceV85<Fence> producerFence = new CelineProducerFenceV85<>();
    // #1976: after the first epoch acknowledgement, several subsequent HOME
    // frames were submitted while native swaps were still outstanding. Bound
    // every accepted software frame, not just the first visibility epoch.
    private final CelineSoftwareFrameBackpressureV85<Fence> softwareFrameBackpressure =
            new CelineSoftwareFrameBackpressureV85<>();
    private long softwareCommandSubmissionSequence;
    private long softwareCommandSubmittedAt;
    // Separate fence: startup buffer admission must not overwrite retirement acknowledgement.
    private final CelineProducerFenceV85<Fence> retirementFence = new CelineProducerFenceV85<>();
    private final CelineProducerFenceV85.Driver<Fence> producerDriver =
            new CelineProducerFenceV85.Driver<Fence>() {
        @Override public Fence insert() { return engine.createFence(); }
        @Override public void flush() { engine.flush(); }
        @Override public CelineProducerFenceV85.Result poll(Fence fence) {
            switch (fence.wait(Fence.Mode.DONT_FLUSH, 0L)) {
                case CONDITION_SATISFIED: return CelineProducerFenceV85.Result.COMPLETE;
                case TIMEOUT_EXPIRED: return CelineProducerFenceV85.Result.WAITING;
                default: return CelineProducerFenceV85.Result.ERROR;
            }
        }
        @Override public void destroy(Fence fence) { engine.destroyFence(fence); }
    };
    private volatile Renderer renderer;
    private volatile Scene scene;
    private volatile com.google.android.filament.View filamentView;
    private volatile Camera camera;
    private int cameraEntity;
    private int lightEntity;
    private volatile UbershaderProvider materialProvider;
    private volatile AssetLoader assetLoader;
    private volatile ResourceLoader resourceLoader;
    private volatile FilamentAsset asset;
    private volatile Skybox skybox;
    private volatile IndirectLight indirectLight;
    private volatile TransformManager transformManager;
    private final GestureDetector gestureDetector;
    private final ScaleGestureDetector scaleGestureDetector;

    private BonePose headBone;
    private BonePose neckBone;
    private BonePose spineBone;
    private BonePose spine01Bone;
    private BonePose spine02Bone;

    private volatile SwapChain swapChain;
    private volatile boolean running;
    private boolean firstFrameLogged;
    // UI publishes generations; the Engine owner publishes only an actually submitted,
    // fully initialized frame for the applied viewport in that generation.
    private volatile int appliedSurfaceSerial = -1;
    private volatile boolean initializationComplete;
    private volatile CelineFrameReadinessV85.Frame presentedFrame;
    private volatile Throwable renderError;
    private volatile float speechEnergy;
    private volatile float lookX;
    private volatile float lookY;
    private volatile boolean lookActive;
    private volatile float cameraPanX;
    private volatile boolean v85MeasuredModel;
    private volatile boolean v85StandingPresentation;
    private volatile float cameraPanY;
    private volatile float cameraZoom = 1.0f;
    private volatile boolean diagnosticCameraOrbitEnabled;
    private volatile float diagnosticCameraOrbitYawDeg;
    private volatile CelineAvatarController.State avatarState = CelineAvatarController.State.IDLE;

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!running) return;
            try {
                // Actual combined v83 #47 (2026-10-27): while an Android
                // Settings dialog took focus, the software-GPU emulator
                // reported a genuine app ANR and an *unsignaled surface
                // buffer fence*. Its 63/63 UI frames were janky (median
                // 4950 ms). Do not submit new Filament work behind a focused
                // dialog on that renderer. A preserved last SurfaceView frame
                // remains visible; real device rendering is unchanged.
                // The finally block still re-arms, so HOME/CALL resumes on
                // actual window focus without a lifecycle reset.
                if (SOFTWARE_EMULATOR && !hasWindowFocus()) return;
                if (swapChain == null || !isSurfaceReady()) return;
                updateLivePose(frameTimeNanos);
                updateCameraPresence(frameTimeNanos);
                CelineFrameReadinessV85.Frame ready = readyFrameCandidate();
                if (renderer.beginFrame(swapChain, frameTimeNanos)) {
                    renderer.render(filamentView);
                    renderer.endFrame();
                    publishCompletedFrame(ready);
                    if (!firstFrameLogged) {
                        firstFrameLogged = true;
                        Celine3DDiagnostics.record(appContext, "REN-331", "Erster Filament-Frame gerendert",
                                "Surface=" + getWidth() + "x" + getHeight());
                    }
                }
            } catch (Throwable e) {
                renderError = e;
                Celine3DDiagnostics.error(appContext, "REN-399", "Filament Frame FEHLER", e);
                running = false;
                choreographer.removeFrameCallback(this);
            } finally {
                // Re-arm *after* renderer.endFrame(): re-arming first makes
                // the next callback immediately due after a multi-second
                // software-GPU fence and can starve UiAutomator/system UI.
                if (running && renderError == null) {
                    if (SOFTWARE_EMULATOR) {
                        choreographer.postFrameCallbackDelayed(this, SOFTWARE_EMULATOR_FRAME_GAP_MS);
                    } else {
                        choreographer.postFrameCallback(this);
                    }
                }
            }
        }
    };

    // Only the software emulator uses this queue. Its single native client owns
    // the complete frame transaction AND swapchain/viewport operations; the
    // main thread only snapshots view state and posts nonblocking work.
    private boolean softwareFrameCurrent(int serial, int surfaceSerial, SwapChain chain) {
        return running && !softwareRemovalRequested && renderError == null
                && serial == softwareRenderSerial && softwareSurfaceValid && softwareRetirement.ready()
                && surfaceSerial == softwareSurfaceSerial && appliedSurfaceSerial == surfaceSerial
                && chain != null && chain == swapChain;
    }

    // API29 #1956 and API35 #1961: redundant native submissions overlapped
    // the first required copy. Isolate that competing admission,
    // not the first producer or its fence, and never wait on the owner/UI.
    private boolean holdSoftwareStartupSubmission() {
        if (!SOFTWARE_STARTUP_HOLD) return false;
        CelineFrameReadinessV85.Frame frame = presentedFrame;
        if (!frameEpochCurrent(frame)) return false;
        final long now = SystemClock.elapsedRealtime();
        final VisibilityProbe probe = softwareStartupProbe;
        // #1964 API29: the next begin was already in flight before the copy ticket.
        // Hold the submitted initial epoch while the first real copy is being
        // admitted (including producer acknowledgement), not just after admission.
        final CelineFrameReadinessV85.Frame bound = probe == null ? null : probe.state.frame;
        final int probeRender = probe == null ? -1 : probe.attachedRender;
        final boolean beforeFirstRequest = probe != null && softwareVisibleFrame != frame
                && (probeRender == -1 || probeRender == frame.render)
                && (bound == null || bound == frame)
                && probe.state.holdsBeforeFirstRequest(now);
        if (!beforeFirstRequest && !CelineApi29PixelCopyDispatchV85.holdsStartupFrame(frame, now)) {
            return false;
        }
        if (softwareHeldStartupFrame != frame) {
            softwareHeldStartupFrame = frame;
            android.util.Log.i("Celine3D", "VIS-OWNER-HOLD surface=" + frame.surface
                    + " render=" + frame.render + " at=" + now
                    + " beforeFirstRequest=" + beforeFirstRequest);
        }
        return true;
    }

    // Replace, rather than add to, the idle 4s callback. Only the Filament
    // owner can touch this callback slot. A stale queued callback is inert.
    private void scheduleSoftwareFrame(final int serial, long delayMs) {
        if (!running || softwareRemovalRequested || renderError != null
                || serial != softwareRenderSerial) return;
        if (softwarePendingFrame != null) softwareRenderHandler.removeCallbacks(softwarePendingFrame);
        final Runnable task = new Runnable() {
            @Override public void run() {
                if (softwarePendingFrame != this) return;
                softwarePendingFrame = null;
                renderSoftwareFrame(serial);
            }
        };
        softwarePendingFrame = task;
        if (!softwareRenderHandler.postDelayed(task, delayMs)) {
            softwarePendingFrame = null;
            recordSoftwareRetirementFailure(new IllegalStateException("Owner rejected software frame scheduling"));
        }
    }

    private void wakeStageAttachFrame(int surface) {
        final int render = softwareRenderSerial;
        if (render != softwareStageAttachRender || !softwareStartupPacing.takeSurfaceWake(render,
                softwareWindowFocused && softwareFrameCurrent(render, surface, swapChain))) return;
        android.util.Log.i("Celine3D", "REN-STAGE-WAKE render=" + render + " surface=" + surface
                + " at=" + SystemClock.elapsedRealtime() + " replacesIdleTick=true");
        scheduleSoftwareFrame(render, 0L);
    }

    private void renderSoftwareFrame(final int serial) {
        if (!running || softwareRemovalRequested || serial != softwareRenderSerial) return;
        long nextGapMs = SOFTWARE_EMULATOR_FRAME_GAP_MS;
        try {
            // #1972 API35: attach 42.078, viewport 42.165, first submission
            // 46.092. No native attempt had occurred when the initial tick
            // found the missing holder; it must not impose steady pacing.
            if (serial == softwareStageAttachRender && softwareWindowFocused
                    && !softwareFrameCurrent(serial, softwareSurfaceSerial, swapChain)) {
                softwareStartupPacing.waitingForSurface(serial);
            }
            if (softwareWindowFocused && softwareSurfaceValid && swapChain != null) {
                final int surfaceSerial = softwareSurfaceSerial;
                final SwapChain frameChain = swapChain;
                if (!softwareFrameCurrent(serial, surfaceSerial, frameChain)) return;
                // Do not enqueue more pose/camera/render work behind an
                // unacknowledged frame. Poll on the owner, never the UI.
                // The normal gap still follows each successful submission.
                if (!softwareFrameCommandsDrained()) {
                    nextGapMs = 100L;
                    return;
                }
                if (holdSoftwareStartupSubmission()) {
                    nextGapMs = 100L;
                    return;
                }
                long frameNanos = System.nanoTime();
                final boolean trace = softwareFrameTraceCount < 6;
                final int attempt = trace ? ++softwareFrameTraceCount : 0;
                final long started = SystemClock.elapsedRealtime();
                if (trace) traceSoftwareFrame(attempt, "start", started, serial);
                updateLivePose(frameNanos);
                CelineFrameReadinessV85.Frame ready = readyFrameCandidate();
                prepareSoftwareCameraProof(ready);
                String cameraProof = updateCameraPresence(frameNanos);
                // Pose/camera work can outlive a UI generation. Never admit a
                // new native frame for that expired generation.
                if (!softwareFrameCurrent(serial, surfaceSerial, frameChain)) return;
                if (holdSoftwareStartupSubmission()) {
                    nextGapMs = 100L;
                    return;
                }
                // Enter before the native call: even a throwing beginFrame is uncertain.
                softwareStartupPacing.nativeAttempt(serial);
                softwareNativeFrame.enterFrame(frameChain, surfaceSerial, serial);
                final long beginStarted = SystemClock.elapsedRealtime();
                final boolean accepted = renderer.beginFrame(frameChain, frameNanos);
                final long beginReturned = SystemClock.elapsedRealtime();
                if (trace) {
                    try {
                        android.util.Log.i("Celine3D", "REN-SW-BEGIN attempt=" + attempt
                                + " prepareMs=" + (beginStarted - started)
                                + " beginMs=" + (beginReturned - beginStarted)
                                + " accepted=" + accepted);
                    } catch (RuntimeException ignored) { /* timing only */ }
                }
                if (accepted) {
                    final boolean eligibleAfterBegin = softwareFrameCurrent(serial, surfaceSerial, frameChain);
                    if (trace) traceSoftwareFrame(attempt, eligibleAfterBegin ? "begin" : "begin-retired", started, serial);
                    // A true beginFrame must be closed. The controller's voluntary
                    // removal retains the Surface until this owner transaction and
                    // native retirement finish. OS-driven destruction is a separate
                    // lifetime problem; do not claim readiness for its stale frame.
                    renderer.render(filamentView);
                    if (trace) traceSoftwareFrame(attempt, "render-return", started, serial);
                    renderer.endFrame();
                    softwareNativeFrame.closeFrame(frameChain, surfaceSerial, serial);
                    // Even an accepted frame invalidated during beginFrame was
                    // actually submitted; its commands must not be forgotten.
                    if (SOFTWARE_PRODUCER_FENCE) {
                        softwareFrameBackpressure.submitted(producerDriver);
                        softwareCommandSubmittedAt = SystemClock.elapsedRealtime();
                        android.util.Log.i("Celine3D", "REN-SW-COMMAND submitted="
                                + (++softwareCommandSubmissionSequence) + " surface=" + surfaceSerial
                                + " render=" + serial + " at=" + softwareCommandSubmittedAt);
                    }
                    if (trace) traceSoftwareFrame(attempt, "submitted-not-presented", started, serial);
                    if (eligibleAfterBegin && softwareFrameCurrent(serial, surfaceSerial, frameChain)) {
                        publishCompletedFrame(ready);
                        if (ready != null && presentedFrame == ready && frameEpochCurrent(ready)) {
                            ++softwareSubmittedFrameSequence;
                        }
                        armSoftwareProducerFence(ready);
                        publishSoftwareCameraProof(ready, cameraProof);
                        if (!firstFrameLogged) {
                            firstFrameLogged = true;
                            Celine3DDiagnostics.record(appContext, "REN-331",
                                    "Erster Filament-Frame gerendert",
                                    "Surface=" + softwareWidth + "x" + softwareHeight);
                        }
                    }
                } else {
                    softwareNativeFrame.closeFrame(frameChain, surfaceSerial, serial);
                    if (trace) traceSoftwareFrame(attempt, "begin-skipped", started, serial);
                    // #1939: two API29 skips and one API35 skip each consumed a
                    // full 4 s gap despite no frame submission. Only before the
                    // first verified pixels of this generation, allow at most
                    // two bounded 1 s follow-ups. Never accelerate submitted
                    // frames, inactive focus, retired generations or faults.
                    if (softwareWindowFocused && softwareFrameCurrent(serial, surfaceSerial, frameChain)) {
                        nextGapMs = softwareStartupPacing.afterSkip(serial, surfaceSerial,
                                ready != null && ready != softwareVisibleFrame);
                    }
                }
            }
        } catch (Throwable error) {
            renderError = error;
            running = false;
            Celine3DDiagnostics.error(appContext, "REN-399",
                    "Filament Software-Renderthread FEHLER", error);
        } finally {
            if (running && !softwareRemovalRequested && renderError == null && serial == softwareRenderSerial) {
                scheduleSoftwareFrame(serial, nextGapMs);
            }
        }
    }

    // Bounded owner-side timing/allocation evidence only. A successful
    // submission is not proof of a queued/displayed Surface buffer.
    private void traceSoftwareFrame(int attempt, String phase, long started, int serial) {
        try {
            Runtime heap = Runtime.getRuntime();
            android.util.Log.i("Celine3D", "REN-SW-TRACE attempt=" + attempt
                    + " phase=" + phase + " elapsedMs=" + (SystemClock.elapsedRealtime() - started)
                    + " render=" + serial + " surface=" + appliedSurfaceSerial
                    + " viewport=" + softwareWidth + "x" + softwareHeight
                    + " nativeHeapBytes=" + android.os.Debug.getNativeHeapAllocatedSize()
                    + " javaUsedBytes=" + (heap.totalMemory() - heap.freeMemory())
                    + " javaMaxBytes=" + heap.maxMemory());
        } catch (RuntimeException ignored) {
            // Diagnostics may not change readiness or render behavior.
        }
    }

    // Filament's native client / gltfio calls must stay on the Engine creator's
    // adopted thread. Software emulator room work shares one queue with
    // initialization, frames, surfaces and teardown. Hardware keeps UI ownership.
    boolean isFilamentOwnerThread() {
        return SOFTWARE_EMULATOR
                ? android.os.Looper.myLooper() == softwareRenderThread.getLooper()
                : android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
    }

    void dispatchFilamentWork(Runnable operation) {
        if (operation == null) return;
        if (isFilamentOwnerThread()) {
            runFilamentWorkOnOwner(operation);
        } else if (SOFTWARE_EMULATOR) {
            if (!softwareRenderHandler.post(() -> runFilamentWorkOnOwner(operation))) {
                presentedFrame = null;
                recordSoftwareRetirementFailure(new IllegalStateException("Filament owner rejected native work"));
            }
        } else {
            post(operation);
        }
    }

    private void runFilamentWorkOnOwner(Runnable operation) {
        if (!SOFTWARE_EMULATOR) {
            operation.run();
            return;
        }
        // Both Backdrop and Avatar detach call Room.release through this entry.
        // Check at actual execution, not at enqueue: a previous native frame
        // or retirement can have failed on the owner while this work waited.
        // The entire Room operation (including STATES.remove) must be excluded
        // on uncertainty. Retain the state/handles and the original failure.
        softwareNativeFrame.runIdleOperation(operation, error -> {
            presentedFrame = null;
            recordSoftwareRetirementFailure(error);
        });
    }

    static boolean usesSoftwareRenderThread() { return SOFTWARE_EMULATOR; }
    boolean softwareCallStage() { return softwareCallStage; }
    boolean hasV85MeasuredModel() { return v85MeasuredModel; }
    void enableV85StandingPresentation() {
        if (v85StandingPresentation) return;
        // Exact SHA-bound production rig only. gltfio imports POSITION accessor
        // bounds before skinning. The source char1 mesh sits under Armature scale
        // .01, but its joint matrices produce ~170 mesh-local units of height
        // (not 1.7). The tiny imported box is wholly below the CALL frustum
        // at raw zoom 1.20 (#1928). Do not disable culling or modify transforms.
        // Original indexed vertices, inverse binds, fixed bone translations,
        // upper/lower bone rotation envelopes and all 15 morph deltas at
        // weights in [0,1] give a conservative radius 126.656 mesh-local units
        // about Hips (0.732519,97.690727,4.610474). Round outward to 130.
        // This is a conservative AABB, not the visible model geometry.
        if (!v85MeasuredModel || asset == null || engine == null) {
            throw new IllegalStateException("Measured v85 bounds require exact loaded rig");
        }
        RenderableManager manager = engine.getRenderableManager();
        int mesh = asset.getFirstEntityByName("char1");
        if (mesh == 0 || !manager.hasComponent(mesh) || countRenderables(asset) != 1) {
            throw new IllegalStateException("Measured v85 char1 renderable identity mismatch");
        }
        int instance = manager.getInstance(mesh);
        if (instance == 0) throw new IllegalStateException("Measured v85 renderable missing");
        Box previous = manager.getAxisAlignedBoundingBox(instance, new Box());
        float[] c = previous.getCenter();
        float[] h = previous.getHalfExtent();
        float[] center = {0.732519f, 97.690727f, 4.610474f};
        float[] half = {130f, 130f, 130f};
        // Preserve any larger valid native bounds rather than shrinking them.
        for (int i = 0; i < 3; i++) {
            if (!Float.isFinite(c[i]) || !Float.isFinite(h[i]) || h[i] < 0f) {
                throw new IllegalStateException("Invalid measured v85 imported bounds");
            }
            half[i] = Math.max(half[i], Math.abs(c[i] - center[i]) + h[i]);
            if (!Float.isFinite(half[i])) throw new IllegalStateException("Invalid v85 envelope");
        }
        manager.setAxisAlignedBoundingBox(instance, new Box(center, half));
        Box applied = manager.getAxisAlignedBoundingBox(instance, new Box());
        float[] ac = applied.getCenter();
        float[] ah = applied.getHalfExtent();
        for (int i = 0; i < 3; i++) {
            if (!Float.isFinite(ac[i]) || !Float.isFinite(ah[i])
                    || Math.abs(ac[i] - center[i]) > 0.001f || ah[i] < half[i] - 0.001f) {
                throw new IllegalStateException("Measured v85 native bounds readback mismatch");
            }
        }
        android.util.Log.i("Celine3D", "V85-AVATAR-BOUNDS source=" + CelineMeasuredPresentationV85.MEASURED_SHA256
                + " entity=" + mesh + " previousCenter=" + java.util.Arrays.toString(c)
                + " previousHalf=" + java.util.Arrays.toString(h)
                + " appliedCenter=" + java.util.Arrays.toString(ac)
                + " appliedHalf=" + java.util.Arrays.toString(ah));
        v85StandingPresentation = true;
    }
    boolean hasV85SharedDirectional() {
        return scene != null && lightEntity != 0 && scene.hasEntity(lightEntity);
    }

    public Celine3DView(Context context) throws Exception { this(context, true); }

    public Celine3DView(Context context, boolean ignoredRendererChoice) throws Exception {
        super(context);
        appContext = context.getApplicationContext();
        Celine3DDiagnostics.record(appContext, "REN-300", "Celine3DView Konstruktor", Celine3DDiagnostics.modelSnapshot(appContext));
        setClipChildren(false);
        setClipToPadding(false);

        choreographer = Choreographer.getInstance();
        surfaceView = new SurfaceView(context);
        addView(surfaceView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        Celine3DDiagnostics.record(appContext, "REN-301", "SurfaceView erstellt", "OK");

        scaleGestureDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float before = cameraZoom;
                cameraZoom = clamp(cameraZoom * detector.getScaleFactor(), CAMERA_ZOOM_MIN, CAMERA_ZOOM_MAX);
                if (Math.abs(cameraZoom - before) > 0.001f) {
                    Celine3DDiagnostics.record(appContext, "V60-121", "Kamera Zoom geändert",
                            "zoom=" + cameraZoom + " bounds=" + CAMERA_ZOOM_MIN + ".." + CAMERA_ZOOM_MAX);
                }
                return true;
            }
        });
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (scaleGestureDetector.isInProgress()) return false;
                float width = Math.max(1.0f, getWidth());
                float height = Math.max(1.0f, getHeight());
                cameraPanX = clamp(cameraPanX + (distanceX / width) * 4.2f, -CAMERA_PAN_X_MAX, CAMERA_PAN_X_MAX);
                cameraPanY = clamp(cameraPanY - (distanceY / height) * 3.4f, -CAMERA_PAN_Y_MAX, CAMERA_PAN_Y_MAX);
                Celine3DDiagnostics.record(appContext, "V60-120", "Kamera Suchposition geändert",
                        "pan=" + cameraPanX + "," + cameraPanY + " zoom=" + cameraZoom);
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                resetCameraSearch();
                return true;
            }
        });
        surfaceView.setOnTouchListener((view, event) -> {
            boolean scaled = scaleGestureDetector.onTouchEvent(event);
            boolean gestured = gestureDetector.onTouchEvent(event);
            return scaled || gestured || event.getActionMasked() == MotionEvent.ACTION_MOVE;
        });
        Celine3DDiagnostics.record(appContext, "V60-119", "Bounded Kamera-Suche aktiv",
                "1 Finger Pan/Orbit · Pinch Zoom · Doppeltipp Reset");

        // Filament's JobSystem adopts the thread that creates Engine. The
        // native #58 tombstone proved that Renderer.render on a later, unadopted
        // HandlerThread aborts in JobSystem::getState. Create *all* Filament
        // resources on the same serialized thread that owns frames, swapchains,
        // and viewport changes. The UI only posts work and copies view state.
        if (SOFTWARE_EMULATOR) {
            softwareRenderThread = new HandlerThread("Celine-Filament-Render");
            softwareRenderThread.start();
            softwareRenderHandler = new Handler(softwareRenderThread.getLooper());
            softwareRenderHandler.post(() -> {
                try {
                    initializeFilament(context);
                } catch (Throwable error) {
                    renderError = error;
                    running = false;
                    Celine3DDiagnostics.error(appContext, "REN-398",
                            "Filament worker initialization FEHLER", error);
                }
            });
        } else {
            // Preserve the existing real-device UI/vsync Engine owner.
            softwareRenderThread = null;
            softwareRenderHandler = null;
            initializeFilament(context);
        }

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                Celine3DDiagnostics.record(appContext, "REN-320", "Surface created", "valid=" + isSurfaceReady());
                final int serial = ++softwareSurfaceSerial;
                if (SOFTWARE_EMULATOR) {
                    if (softwareRetirement.preparingMove()) {
                        softwareSurfaceValid = false;
                        recordSoftwareRetirementFailure(new IllegalStateException("Surface recreated during prepared move"));
                        return;
                    }
                    softwareRetirement.created();
                    softwareSurfaceValid = true;
                    queueSoftwareSurfaceWork(serial, () -> {
                        try { createSwapChain(holder); }
                        catch (Throwable error) {
                            renderError = error;
                            Celine3DDiagnostics.error(appContext, "REN-397",
                                    "Software SwapChain create FEHLER", error);
                        }
                    });
                    return;
                }
                try { createSwapChain(holder); }
                catch (Throwable error) {
                    renderError = error;
                    Celine3DDiagnostics.error(appContext, "REN-397", "SwapChain bei surfaceCreated FEHLER", error);
                }
            }

            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                Celine3DDiagnostics.record(appContext, "REN-322", "Surface changed",
                        width + "x" + height + " format=" + format);
                // A resize of the old holder is not a fresh Surface after detach.
                if (SOFTWARE_EMULATOR && !softwareRetirement.allowsChange()) {
                    android.util.Log.i("Celine3D", "REN-RETIRE ignored change before fresh create");
                    return;
                }
                final int serial = ++softwareSurfaceSerial;
                if (SOFTWARE_EMULATOR) {
                    softwareWidth = width;
                    softwareHeight = height;
                    softwareSurfaceValid = true;
                    queueSoftwareSurfaceWork(serial, () -> {
                        try {
                            if (swapChain == null) createSwapChain(holder);
                            if (swapChain == null || renderError != null) return;
                            resizeViewport(width, height);
                            if (width > 0 && height > 0 && swapChain != null && renderError == null) {
                                appliedSurfaceSerial = serial;
                                wakeStageAttachFrame(serial);
                            }
                        } catch (Throwable error) {
                            renderError = error;
                            Celine3DDiagnostics.error(appContext, "REN-396",
                                    "Software SwapChain/Viewport FEHLER", error);
                        }
                    });
                    return;
                }
                try {
                    if (swapChain == null) createSwapChain(holder);
                    resizeViewport(width, height);
                    if (width > 0 && height > 0 && swapChain != null && renderError == null) {
                        appliedSurfaceSerial = serial;
                    }
                } catch (Throwable error) {
                    renderError = error;
                    Celine3DDiagnostics.error(appContext, "REN-396", "Viewport/SwapChain FEHLER", error);
                }
            }

            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                Celine3DDiagnostics.record(appContext, "REN-323", "Surface destroyed", "stop/destroy swapchain");
                final int retired = ++softwareSurfaceSerial;
                if (SOFTWARE_EMULATOR) {
                    softwareSurfaceValid = false;
                    presentedFrame = null;
                    if (softwareRemovalRequested) return; // permanent retirement already owns teardown
                    if (softwareRetirement.consumePreparedDestruction()) {
                        android.util.Log.i("Celine3D", "REN-RETIRE prepared destruction consumed surface=" + retired);
                        return; // this exact old chain was already retired while its Surface was live
                    }
                    if (softwareRetirement.preparingMove()) {
                        recordSoftwareRetirementFailure(new IllegalStateException("Surface destroyed before prepared retirement acknowledgement"));
                        return;
                    }
                    final CelineSurfaceRetirementV85.Request request = softwareRetirement.request(
                            retired, SystemClock.elapsedRealtime() + SOFTWARE_RETIREMENT_BUDGET_MS);
                    if (!softwareRenderHandler.post(() -> retireSoftwareSurface(request))) {
                        recordSoftwareRetirementFailure(new IllegalStateException("Owner rejected Surface retirement"));
                    }
                    return;
                }
                destroySwapChain();
            }
        });
        Celine3DDiagnostics.record(appContext, "REN-319", "3D-Konstruktor abgeschlossen", "warte auf Surface/Frames");
    }

    /** Initialize Engine, Renderer, glTF resources and initial scene on ONE adopted client thread.
     * The software Handler queue guarantees initialization precedes all posted surface/frame work.
     * Never block the Android UI while waiting for the emulator GPU.
     */
    private void initializeFilament(Context context) throws Exception {
        if (SOFTWARE_EMULATOR && android.os.Looper.myLooper() != softwareRenderThread.getLooper()) {
            throw new IllegalStateException("Filament Engine must be created on its render owner thread");
        }
        engine = Engine.create();
        Celine3DDiagnostics.record(appContext, "REN-302", "Filament Engine erstellt", String.valueOf(engine != null));
        renderer = engine.createRenderer();
        scene = engine.createScene();
        filamentView = engine.createView();
        if (SOFTWARE_EMULATOR) {
            // V49 used to mutate this native View from UI while the worker was importing assets.
            // Apply the same existing emulator-only FXAA bypass on the adopted Engine owner.
            filamentView.setPostProcessingEnabled(false);
            Celine3DDiagnostics.record(appContext, "V49-080", "Emulator-Renderguard aktiv",
                    "postProcessing=OFF · owner=FilamentWorker · productionDevice=unchanged");
        }
        transformManager = engine.getTransformManager();
        Celine3DDiagnostics.record(appContext, "REN-303", "Renderer/Scene/View erstellt", "OK");

        cameraEntity = EntityManager.get().create();
        camera = engine.createCamera(cameraEntity);
        camera.setExposure(8.0f, 1.0f / 125.0f, 100.0f);
        filamentView.setScene(scene);
        filamentView.setCamera(camera);

        skybox = new Skybox.Builder()
                .color(0.018f, 0.022f, 0.030f, 1.0f)
                .build(engine);
        scene.setSkybox(skybox);

        // Filament selects only one strongest directional globally before
        // testing renderable light channels. Share this key with Room channel 1;
        // Room-specific punctual lights remain isolated. Candidate, not visual PASS.
        indirectLight = new IndirectLight.Builder()
                .irradiance(1, new float[]{1.0f, 0.98f, 0.96f})
                .intensity(7000.0f)
                .build(engine);
        scene.setIndirectLight(indirectLight);

        lightEntity = EntityManager.get().create();
        new LightManager.Builder(LightManager.Type.DIRECTIONAL)
                .color(1.0f, 0.98f, 0.96f)
                .intensity(14000.0f)
                .direction(-0.28f, -0.55f, -1.0f)
                .castShadows(false)
                .lightChannel(0, true)
                .lightChannel(1, true)
                .build(engine, lightEntity);
        scene.addEntity(lightEntity);
        Celine3DDiagnostics.record(appContext, "REN-304", "Licht/Kamera eingerichtet", "OK");

        materialProvider = new UbershaderProvider(engine);
        assetLoader = new AssetLoader(engine, materialProvider, EntityManager.get());
        resourceLoader = new ResourceLoader(engine, true);
        ByteBuffer modelBuffer = readModel(context);
        String modelSha = CelineMeasuredPresentationV85.sha256(modelBuffer);
        v85MeasuredModel = CelineMeasuredPresentationV85.MEASURED_SHA256.equals(modelSha);
        Celine3DDiagnostics.record(appContext, "V85-100", "Geladene GLB-Identität",
                "sha256=" + modelSha + " measuredRig=" + v85MeasuredModel);
        Celine3DDiagnostics.record(appContext, "REN-310", "GLB ByteBuffer bereit", modelBuffer.remaining() + " Bytes");
        asset = assetLoader.createAsset(modelBuffer);
        if (asset == null) {
            Celine3DDiagnostics.record(appContext, "REN-398", "gltfio createAsset FEHLER", "asset == null");
            throw new IllegalStateException("gltfio konnte die importierte GLB-Datei nicht laden.");
        }
        int renderableCount = countRenderables(asset);
        Celine3DDiagnostics.record(appContext, "REN-311", "gltfio Asset erstellt",
                "entities=" + asset.getEntities().length + " renderables=" + renderableCount);
        Celine3DDiagnostics.record(appContext, renderableCount > 0 ? "V60-110" : "V60-199",
                renderableCount > 0 ? "Produktionsmodell enthält Renderables" : "Produktionsmodell OHNE Renderables",
                "entities=" + asset.getEntities().length + " renderables=" + renderableCount);

        resourceLoader.loadResources(asset);
        if (SOFTWARE_EMULATOR) {
            // Isolate #1926's startup regression: the previously visible
            // measured v85 software path used normal frustum culling. Keep
            // that policy explicitly for the measured model; legacy private
            // multiview variants retain their existing no-culling guard.
            // No room renderable or asset byte is changed.
            RenderableManager manager = engine.getRenderableManager();
            for (int entity : asset.getEntities()) {
                if (!manager.hasComponent(entity)) continue;
                int instance = manager.getInstance(entity);
                if (instance == 0) continue;
                manager.setCulling(instance, v85MeasuredModel);
                softwareCameraGuardRenderables++;
            }
            if (softwareCameraGuardRenderables <= 0) {
                throw new IllegalStateException("Software camera guard has no avatar renderables");
            }
            android.util.Log.i("Celine3D", "REN-SW-CULLING configured="
                    + softwareCameraGuardRenderables + " enabled=" + v85MeasuredModel);
        }
        Celine3DDiagnostics.record(appContext, "REN-312", "GLB Ressourcen geladen", "loadResources OK");
        if (v85MeasuredModel) {
            Celine3DDiagnostics.record(appContext, "V85-101", "Gemessene GLB-Quellmaterialien erhalten",
                    "litSource=true authoredFactors=true authoredSamplers=true");
        } else {
            tameMeshyMaterials();
            Celine3DDiagnostics.record(appContext, "REN-313", "Runtime-Materialwerte gesetzt",
                    "legacy v79 PBR-Normalisierung angewendet");
        }
        asset.releaseSourceData();

        normalizeAsset(asset);
        captureLiveBones();
        scene.addEntities(asset.getEntities());
        Celine3DDiagnostics.record(appContext, "REN-316", "Entities zur Scene hinzugefügt",
                "entities=" + asset.getEntities().length + " renderables=" + renderableCount);
        Celine3DDiagnostics.record(appContext, "V60-111", "Produktionsmodell zur Scene hinzugefügt",
                "root=" + asset.getRoot() + " entities=" + asset.getEntities().length + " renderables=" + renderableCount);

        resetCameraSearch();

        Celine3DDiagnostics.record(appContext, "REN-317", "Filament client thread owner",
                SOFTWARE_EMULATOR ? "Celine-Filament-Render: adopted Engine + all frames" : "Android UI");
        initializationComplete = true;
    }

    private int countRenderables(FilamentAsset loadedAsset) {
        try {
            RenderableManager manager = engine.getRenderableManager();
            int count = 0;
            for (int entity : loadedAsset.getEntities()) {
                if (manager.hasComponent(entity)) count++;
            }
            return count;
        } catch (Throwable e) {
            Celine3DDiagnostics.error(appContext, "V60-198", "Renderable-Zählung fehlgeschlagen", e);
            return -1;
        }
    }

    private void tameMeshyMaterials() {
        try {
            MaterialInstance[] instances = asset.getInstance().getMaterialInstances();
            for (MaterialInstance material : instances) {
                try { material.setParameter("metallicFactor", 0.0f); } catch (Throwable ignored) {}
                try { material.setParameter("roughnessFactor", 0.75f); } catch (Throwable ignored) {}
                try { material.setParameter("baseColorFactor", 1.0f, 1.0f, 1.0f, 1.0f); } catch (Throwable ignored) {}
                try { material.setParameter("emissiveFactor", 0.0f, 0.0f, 0.0f); } catch (Throwable ignored) {}
                try { material.setParameter("emissiveStrength", 0.0f); } catch (Throwable ignored) {}
                try { material.setParameter("specularFactor", 0.3f); } catch (Throwable ignored) {}
                try { material.setParameter("specularColorFactor", 1.0f, 1.0f, 1.0f); } catch (Throwable ignored) {}
                try { material.setParameter("reflectance", 0.5f); } catch (Throwable ignored) {}
            }
        } catch (Throwable e) {
            Celine3DDiagnostics.error(appContext, "REN-395", "Material-Reparatur Exception", e);
        }
    }

    private void captureLiveBones() {
        headBone = captureBone("Head");
        neckBone = captureBone("neck");
        spineBone = captureBone("Spine");
        spine01Bone = captureBone("Spine01");
        spine02Bone = captureBone("Spine02");
        int count = 0;
        if (headBone != null) count++;
        if (neckBone != null) count++;
        if (spineBone != null) count++;
        if (spine01Bone != null) count++;
        if (spine02Bone != null) count++;
        Celine3DDiagnostics.record(appContext, "REN-315", "Live-Bones erfasst",
                count + "/5 · Head=" + (headBone != null) + " neck=" + (neckBone != null) +
                        " Spine=" + (spineBone != null) + " Spine01=" + (spine01Bone != null) +
                        " Spine02=" + (spine02Bone != null));
    }

    private BonePose captureBone(String name) {
        try {
            int entity = asset.getFirstEntityByName(name);
            if (entity == 0) return null;
            int instance = transformManager.getInstance(entity);
            if (instance == 0) return null;
            return new BonePose(instance, transformManager.getTransform(instance, new float[16]));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // The test request is consumed only by the actual software Filament owner,
    // with an initialized current generation. Its acknowledgement is emitted
    // only after that generation's render/endFrame returns; screenshots remain
    // independently required, not inferred from the acknowledgement.
    private void prepareSoftwareCameraProof(CelineFrameReadinessV85.Frame ready) {
        if (!SOFTWARE_EMULATOR || !isFilamentOwnerThread()
                || (appContext.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return;
        if (softwareCameraProofEpoch != null && !frameEpochCurrent(softwareCameraProofEpoch)) {
            softwareCameraProofEpoch = null;
            softwareCameraProofRequest = null;
        }
        if (ready == null || !frameEpochCurrent(ready) || softwareCameraProofRequest != null) return;
        try {
            CelineCameraProofV85.Request request = CelineCameraProofV85.claim(appContext.getFilesDir());
            if (request == null) return;
            if (request.call != softwareCallStage || !Float.isFinite(cameraZoom)) {
                throw new IllegalStateException("camera request stage or zoom invalid");
            }
            cameraZoom = request.apply(cameraZoom, CAMERA_ZOOM_MIN, CAMERA_ZOOM_MAX);
            softwareCameraProofRequest = request;
            softwareCameraProofEpoch = ready;
        } catch (Exception error) {
            android.util.Log.e("CelineCameraProof", "V85-CAMERA-ERROR request rejected", error);
        }
    }

    private String cameraProofDetails(boolean callStage, boolean measured, float rawZoom,
            float normalizedZoom, double focal, double eyeX, double eyeY, double eyeZ,
            double targetX, double targetY, double targetZ, double panX, double panY,
            int width, int height, boolean orbit) {
        CelineCameraProofV85.Request request = softwareCameraProofRequest;
        if (request == null || request.call != callStage || softwareCameraProofEpoch == null) return null;
        return "V85-CAMERA-FRAME nonce=" + request.nonce + " stage=" + (callStage ? "CALL" : "HOME")
                + " requested=" + request.requested + " applied=" + rawZoom
                + " normalized=" + normalizedZoom + " focal=" + focal
                + " eye=" + eyeX + "," + eyeY + "," + eyeZ
                + " target=" + targetX + "," + targetY + "," + targetZ
                + " pan=" + panX + "," + panY + " viewport=" + width + "," + height
                + " surface=" + softwareCameraProofEpoch.surface + " render=" + softwareCameraProofEpoch.render
                + " view=" + Integer.toUnsignedString(System.identityHashCode(this))
                + " culling=" + softwareCameraGuardRenderables + " cullingEnabled=" + v85MeasuredModel
                + " measured=" + measured + " orbit=" + orbit;
    }

    private void publishSoftwareCameraProof(CelineFrameReadinessV85.Frame ready, String detail) {
        if (detail == null || ready == null || softwareCameraProofEpoch == null
                || !frameEpochCurrent(ready) || !frameEpochCurrent(softwareCameraProofEpoch)
                || softwareCameraProofRequest == null
                || softwareCameraProofRequest.call != softwareCallStage) return;
        android.util.Log.i("CelineCameraProof", detail);
        softwareCameraProofRequest = null;
        softwareCameraProofEpoch = null;
    }

    private String updateCameraPresence(long frameTimeNanos) {
        int width = Math.max(1, SOFTWARE_EMULATOR ? softwareWidth : getWidth());
        int height = Math.max(1, SOFTWARE_EMULATOR ? softwareHeight : getHeight());
        boolean callStage = SOFTWARE_EMULATOR ? softwareCallStage
                : CelineCallUpperBodyPresenceV55.isCallStage(this);
        double aspect = (double) width / (double) height;
        boolean measured = v85StandingPresentation;
        float rawZoom = cameraZoom;
        double focal = measured ? CelineMeasuredPresentationV85.focalLength(callStage, aspect, rawZoom)
                : REFERENCE_FOCAL_LENGTH_MM;
        double refEyeX = measured ? CelineMeasuredPresentationV85.EYE_X : REFERENCE_EYE_X;
        double refEyeY = measured ? CelineMeasuredPresentationV85.EYE_Y : REFERENCE_EYE_Y;
        double refEyeZ = measured ? CelineMeasuredPresentationV85.EYE_Z : REFERENCE_EYE_Z;
        double refTargetX = measured ? CelineMeasuredPresentationV85.ROOT_X : REFERENCE_TARGET_X;
        double refTargetY = measured
                ? CelineMeasuredPresentationV85.targetHeight(callStage, rawZoom) : REFERENCE_TARGET_Y;
        double refTargetZ = measured ? CelineMeasuredPresentationV85.ROOT_Z : REFERENCE_TARGET_Z;
        camera.setLensProjection(focal, aspect, 0.05, 1000.0);
        float baseZoom = callStage ? CALL_REFERENCE_BASE_ZOOM : 1.0f;
        float normalizedZoom = Math.max(0.10f, rawZoom / baseZoom);
        double inverseZoom = 1.0 / normalizedZoom;
        double panX = S25_PRESENTATION_XZ_SIGN * cameraPanX * 0.28;
        double panY = cameraPanY * 0.28;

        if (diagnosticCameraOrbitEnabled) {
            double dx = refEyeX - refTargetX;
            double dz = refEyeZ - refTargetZ;
            double radius = Math.sqrt(dx * dx + dz * dz) * inverseZoom;
            double yawRad = Math.toRadians(diagnosticCameraOrbitYawDeg + (measured ? CelineMeasuredPresentationV85.YAW_DEG : S25_PRESENTATION_YAW_DEG));
            double targetX = refTargetX + panX;
            double targetY = refTargetY + panY;
            double targetZ = refTargetZ;
            double eyeX = targetX + Math.sin(yawRad) * radius;
            double eyeY = targetY + (refEyeY - refTargetY) * inverseZoom;
            double eyeZ = targetZ + Math.cos(yawRad) * radius;
            camera.lookAt(eyeX, eyeY, eyeZ, targetX, targetY, targetZ, 0.0, 1.0, 0.0);
            return cameraProofDetails(callStage, measured, rawZoom, normalizedZoom, focal,
                    eyeX, eyeY, eyeZ, targetX, targetY, targetZ, panX, panY, width, height, true);
        }

        double targetX = refTargetX + panX;
        double targetY = refTargetY + panY;
        double targetZ = refTargetZ;
        double eyeX = targetX + (refEyeX - refTargetX) * inverseZoom;
        double eyeY = targetY + (refEyeY - refTargetY) * inverseZoom;
        double eyeZ = targetZ + (refEyeZ - refTargetZ) * inverseZoom;
        camera.lookAt(eyeX, eyeY, eyeZ, targetX, targetY, targetZ, 0.0, 1.0, 0.0);
        return cameraProofDetails(callStage, measured, rawZoom, normalizedZoom, focal,
                eyeX, eyeY, eyeZ, targetX, targetY, targetZ, panX, panY, width, height, false);
    }

    void v79SetDiagnosticCameraOrbit(float yawDeg) {
        diagnosticCameraOrbitYawDeg = clamp(yawDeg, -180.0f, 180.0f);
        diagnosticCameraOrbitEnabled = true;
        cameraPanX = 0.0f;
        Celine3DDiagnostics.record(appContext, "V79-540", "Avatar Lab echter Kamera-Orbit aktiv",
                "yaw=" + diagnosticCameraOrbitYawDeg + " target=" + REFERENCE_TARGET_X + "," +
                        REFERENCE_TARGET_Y + "," + REFERENCE_TARGET_Z + " rootScaleChanged=false");
    }

    void v79ClearDiagnosticCameraOrbit() {
        diagnosticCameraOrbitEnabled = false;
        diagnosticCameraOrbitYawDeg = 0.0f;
    }

    private void resetCameraSearch() {
        cameraPanX = 0.0f;
        cameraPanY = 0.0f;
        cameraZoom = 1.0f;
        diagnosticCameraOrbitEnabled = false;
        diagnosticCameraOrbitYawDeg = 0.0f;
        // In the worker-render path the next queued frame is the sole camera
        // writer. Constructor-time setup occurs before that worker starts.
        if (!SOFTWARE_EMULATOR || softwareRenderHandler == null) {
            if (v85StandingPresentation) {
                updateCameraPresence(0L);
            } else {
                camera.lookAt(REFERENCE_EYE_X, REFERENCE_EYE_Y, REFERENCE_EYE_Z,
                        REFERENCE_TARGET_X, REFERENCE_TARGET_Y, REFERENCE_TARGET_Z,
                        0.0, 1.0, 0.0);
            }
        }
        Celine3DDiagnostics.record(appContext, "V60-122", "Kamera auf Referenz-Default zurückgesetzt",
                "pan=0,0 zoom=1 measuredStanding=" + v85StandingPresentation);
    }

    private void updateLivePose(long frameTimeNanos) {
        CelineProductionPresenceV80.onFrame(this, frameTimeNanos);
        if (v85MeasuredModel && getContext() instanceof MainActivity && !v85StandingPresentation) {
            throw new IllegalStateException("Measured v85 rig normalization/presence unavailable");
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    // The old holder's destruction callback may arrive AFTER the parent is reattached
    // (#1966 API29: old surface=7/render=5 submitted before REN-323). Neither a
    // Java detach nor two UI traversals acknowledges native command retirement.
    private void queueSoftwareSurfaceWork(int serial, Runnable operation) {
        if (!softwareRenderHandler.post(() -> runSoftwareSurfaceWork(serial, operation))) {
            recordSoftwareRetirementFailure(new IllegalStateException("Owner rejected Surface work"));
        }
    }

    private void runSoftwareSurfaceWork(int serial, Runnable operation) {
        if (softwareRemovalRequested || serial != softwareSurfaceSerial || renderError != null
                || !softwareSurfaceValid || !softwareRetirement.allowsChange()) return;
        CelineSurfaceRetirementV85.Request pending = softwareRetirement.pending();
        if (pending != null) {
            if (pending.expired(SystemClock.elapsedRealtime())) {
                recordSoftwareRetirementFailure(new IllegalStateException("Surface retirement deadline expired"));
            } else if (!softwareRenderHandler.postDelayed(
                    () -> runSoftwareSurfaceWork(serial, operation), 70L)) {
                recordSoftwareRetirementFailure(new IllegalStateException("Owner rejected retirement wait"));
            }
            return;
        }
        if (softwareRetirement.ready() && serial == softwareSurfaceSerial
                && softwareSurfaceValid && renderError == null) operation.run();
    }

    // Independent of the startup producer/visibility fence and the required
    // post-destroy retirement fence. CPU command completion is not GPU pixels.
    private boolean softwareFrameCommandsDrained() {
        if (!SOFTWARE_PRODUCER_FENCE || !softwareFrameBackpressure.pending()) return true;
        softwareNativeFrame.requireIdle();
        if (!softwareFrameBackpressure.drained(producerDriver)) return false;
        long now = SystemClock.elapsedRealtime();
        android.util.Log.i("Celine3D", "REN-SW-COMMAND completed=" + softwareCommandSubmissionSequence
                + " at=" + now + " elapsedMs=" + (now - softwareCommandSubmittedAt)
                + " composedDisplayVerified=false");
        return true;
    }

    private void retireSoftwareSurface(CelineSurfaceRetirementV85.Request request) {
        if (softwareRemovalRequested || !softwareRetirement.isCurrent(request) || renderError != null) return;
        try {
            if (request.expired(SystemClock.elapsedRealtime())) {
                throw new IllegalStateException("Surface retirement deadline expired before native mutation");
            }
            if (softwareRetirement.isPreparedMove(request)) {
                if (!softwareSurfaceValid || softwareSurfaceSerial != request.surface
                        || engine == null || swapChain == null) {
                    throw new IllegalStateException("Prepared old Surface no longer current");
                }
                // Do not race a previously admitted HWUI copy. The generation gate
                // already excludes new frames and copies; both native request return
                // and callback completion must precede owner retirement.
                if (!CelineApi29PixelCopyDispatchV85.isIdle()) {
                    if (!softwareRenderHandler.postDelayed(() -> retireSoftwareSurface(request), 70L)) {
                        throw new IllegalStateException("Owner rejected prepared copy drain");
                    }
                    return;
                }
                softwareNativeFrame.requireIdle();
                // Retain the old Surface while the last admitted frame drains.
                // The request deadline was fixed by the UI before posting;
                // each retry rechecks it and never grants another budget.
                if (!softwareFrameCommandsDrained()) {
                    traceRetirementPhase(request, "frameCommandDrain.waiting");
                    if (!softwareRenderHandler.postDelayed(() -> retireSoftwareSurface(request), 70L)) {
                        throw new IllegalStateException("Owner rejected prepared frame command drain");
                    }
                    return;
                }
                traceRetirementPhase(request, "frameCommandDrain.complete");
                android.util.Log.i("Celine3D", "REN-RETIRE pre-move native start surface="
                        + request.surface + " at=" + SystemClock.elapsedRealtime()
                        + " deadline=" + request.deadline + " copyIdle=true");
            }
            traceRetirementPhase(request, "destroySwapChain.begin");
            destroySwapChain(request);
            traceRetirementPhase(request, "destroySwapChain.end");
            if (renderError != null || !softwareRetirement.isCurrent(request)) return;
            if (engine == null) {
                if (swapChain != null) throw new IllegalStateException("Surface chain without Engine");
                acknowledgeSoftwareRetirement(request);
                return;
            }
            traceRetirementPhase(request, "retirementFence.arm.begin");
            boolean armed = retirementFence.arm(request, producerDriver);
            traceRetirementPhase(request, "retirementFence.arm.end armed=" + armed);
            if (!armed) throw new IllegalStateException("Missing retirement fence");
            pollSoftwareRetirement(request);
        } catch (Throwable error) {
            recordSoftwareRetirementFailure(error);
        }
    }

    private void pollSoftwareRetirement(CelineSurfaceRetirementV85.Request request) {
        if (softwareRemovalRequested || renderError != null) return;
        try {
            if (!softwareRetirement.isCurrent(request)) {
                if (retirementFence.awaiting(request)) retirementFence.retire(producerDriver);
                return;
            }
            if (request.expired(SystemClock.elapsedRealtime())) {
                throw new IllegalStateException("Surface retirement fence deadline expired");
            }
            if (softwareRetirement.isPreparedMove(request)
                    && (!softwareSurfaceValid || softwareSurfaceSerial != request.surface)) {
                throw new IllegalStateException("Prepared Surface invalidated before fence acknowledgement");
            }
            traceRetirementPhase(request, "retirementFence.poll.begin");
            boolean waiting = retirementFence.poll(request, true, producerDriver);
            traceRetirementPhase(request, "retirementFence.poll.end waiting=" + waiting);
            if (waiting) {
                if (!softwareRenderHandler.postDelayed(() -> pollSoftwareRetirement(request), 70L)) {
                    throw new IllegalStateException("Owner rejected retirement fence poll");
                }
                return;
            }
            if (!retirementFence.canCopy(request)) {
                throw new IllegalStateException("Surface retirement fence incomplete");
            }
            acknowledgeSoftwareRetirement(request);
        } catch (Throwable error) {
            recordSoftwareRetirementFailure(error);
        }
    }

    private void acknowledgeSoftwareRetirement(CelineSurfaceRetirementV85.Request request) {
        if (softwareRetirement.acknowledge(request, SystemClock.elapsedRealtime())) {
            android.util.Log.i("Celine3D", "REN-RETIRE acknowledged surface=" + request.surface
                    + " nativeCommandsRetired=true composedDisplayVerified=false");
        } else if (softwareRetirement.isCurrent(request)) {
            recordSoftwareRetirementFailure(new IllegalStateException("Surface retirement acknowledgement late"));
        }
    }

    private void createSwapChain(SurfaceHolder holder) {
        if (SOFTWARE_EMULATOR && (renderError != null || !softwareNativeFrame.isIdle())) return;
        if (holder == null || holder.getSurface() == null || !holder.getSurface().isValid()) {
            Celine3DDiagnostics.record(appContext, "REN-321", "SwapChain übersprungen", "Surface ungültig");
            return;
        }
        destroySwapChain();
        if (SOFTWARE_EMULATOR && (renderError != null || !softwareNativeFrame.isIdle())) return;
        swapChain = engine.createSwapChain(holder.getSurface());
        Celine3DDiagnostics.record(appContext, "REN-321", "SwapChain erstellt", "swapChain=" + (swapChain != null));
    }

    // Owner-thread evidence for the #1970 stall: separate command enqueue,
    // fence retirement, native destroy, flush, and acknowledgement polling.
    // These are timestamps, never a readiness or GPU-presentation claim.
    private void traceRetirementPhase(CelineSurfaceRetirementV85.Request request, String phase) {
        if (request == null) return;
        long now = SystemClock.elapsedRealtime();
        android.util.Log.i("Celine3D", "REN-RETIRE phase=" + phase
                + " surface=" + request.surface + " at=" + now
                + " deadline=" + request.deadline + " remainingMs=" + (request.deadline - now));
    }

    private void destroySwapChain() { destroySwapChain(null); }

    private void destroySwapChain(CelineSurfaceRetirementV85.Request request) {
        try {
            if (SOFTWARE_EMULATOR) softwareNativeFrame.requireIdle();
            if (SOFTWARE_PRODUCER_FENCE) {
                // OS-driven destruction cannot retain a Surface as a prepared
                // move can. Discard its pacing ticket, NOT the retirement proof.
                softwareFrameBackpressure.discardForRetirement(producerDriver);
                traceRetirementPhase(request, "producerFence.retire.begin");
                producerFence.retire(producerDriver);
                traceRetirementPhase(request, "producerFence.retire.end");
            }
            if (swapChain != null) {
                if (SOFTWARE_EMULATOR) softwareNativeFrame.beginRetirementMutation();
                traceRetirementPhase(request, "engine.destroySwapChain.begin");
                engine.destroySwapChain(swapChain);
                traceRetirementPhase(request, "engine.destroySwapChain.end");
                // Real production v83 emulator #54 (run 40555928281) recorded
                // am_anr while BACK returned from CALL; its software GPU
                // reports ~4950ms fences on every native frame. Never wait for
                // a full native GPU drain on the UI thread while SurfaceView
                // detaches/reparents during HOME/CALL/HOME on ranchu/goldfish.
                // Filament commands remain ordered on this Engine; flush()
                // submits deferred swapchain destruction without synchronously
                // waiting for the virtual GPU. Physical devices retain the
                // prior synchronous surface teardown until separately tested.
                if (SOFTWARE_EMULATOR) {
                    traceRetirementPhase(request, "engine.flush.begin");
                    engine.flush();
                    traceRetirementPhase(request, "engine.flush.end");
                    softwareNativeFrame.finishRetirementMutation();
                } else engine.flushAndWait();
                swapChain = null;
            }
        } catch (Throwable e) {
            if (SOFTWARE_EMULATOR) {
                // Quarantine an uncertain native transaction. Never retry a destroy
                // or clear its identity merely because a Java exception was caught.
                recordSoftwareRetirementFailure(e);
            } else {
                renderError = e;
                swapChain = null;
                Celine3DDiagnostics.error(appContext, "REN-394", "SwapChain destroy FEHLER", e);
            }
        }
    }

    private void resizeViewport(int width, int height) {
        if (width <= 0 || height <= 0) return;
        filamentView.setViewport(new Viewport(0, 0, width, height));
        camera.setLensProjection(REFERENCE_FOCAL_LENGTH_MM,
                (double) width / (double) height, 0.05, 1000.0);
        updateCameraPresence(System.nanoTime());
        Celine3DDiagnostics.record(appContext, "REN-324", "Viewport gesetzt",
                width + "x" + height + " · Proof#63 Referenzkamera lens=" + REFERENCE_FOCAL_LENGTH_MM);
    }

    private boolean isSurfaceReady() {
        try {
            return surfaceView.getHolder() != null &&
                    surfaceView.getHolder().getSurface() != null &&
                    surfaceView.getHolder().getSurface().isValid();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void normalizeAsset(FilamentAsset loadedAsset) {
        Box box = loadedAsset.getBoundingBox();
        float[] center = box.getCenter();
        float[] half = box.getHalfExtent();
        float maxExtent = 2.0f * Math.max(half[0], Math.max(half[1], half[2]));
        if (!(maxExtent > 0.000001f) || Float.isNaN(maxExtent) || Float.isInfinite(maxExtent)) {
            throw new IllegalStateException("Ungültige 3D-Modellgröße: " + maxExtent);
        }
        float scale = MODEL_TARGET_SIZE / maxExtent;

        float[] moveToOrigin = new float[16];
        float[] scaleMatrix = new float[16];
        float[] centerAtTarget = new float[16];
        float[] temp = new float[16];
        float[] transform = new float[16];
        Matrix.setIdentityM(moveToOrigin, 0);
        Matrix.translateM(moveToOrigin, 0, -center[0], -center[1], -center[2]);
        Matrix.setIdentityM(scaleMatrix, 0);
        Matrix.scaleM(scaleMatrix, 0, scale, scale, scale);
        Matrix.setIdentityM(centerAtTarget, 0);
        Matrix.translateM(centerAtTarget, 0, 0.0f, S25_GENERIC_CENTER_Y, CAMERA_TARGET_Z);
        Matrix.rotateM(centerAtTarget, 0, S25_PRESENTATION_YAW_DEG, 0.0f, 1.0f, 0.0f);
        Matrix.multiplyMM(temp, 0, scaleMatrix, 0, moveToOrigin, 0);
        Matrix.multiplyMM(transform, 0, centerAtTarget, 0, temp, 0);

        int instance = transformManager.getInstance(loadedAsset.getRoot());
        if (instance == 0) throw new IllegalStateException("3D-Root-Transform fehlt.");
        transformManager.setTransform(instance, transform);
        Celine3DDiagnostics.record(appContext, "REN-314", "Modell normalisiert",
                "maxExtent=" + maxExtent + " scale=" + scale + " center=" + center[0] + "," + center[1] + "," + center[2]);
        Celine3DDiagnostics.record(appContext, "V60-112", "Produktions-Bounds für Kamera-Suche",
                "center=" + center[0] + "," + center[1] + "," + center[2] +
                        " half=" + half[0] + "," + half[1] + "," + half[2] +
                        " maxExtent=" + maxExtent + " scale=" + scale + " targetZ=" + CAMERA_TARGET_Z);
    }

    public static File importedModelFile(Context context) {
        File dir = new File(context.getFilesDir(), IMPORT_DIR);
        return new File(dir, IMPORT_FILE);
    }

    public static boolean hasModel(Context context) {
        File imported = importedModelFile(context);
        if (imported.isFile() && imported.length() > 32) {
            Celine3DDiagnostics.record(context, "MOD-101", "Privates 3D-Modell gefunden", imported.length() + " Bytes");
            return true;
        }
        try (InputStream in = context.getAssets().open(MODEL_PATH)) {
            int available = in.available();
            boolean ok = available > 32;
            Celine3DDiagnostics.record(context, ok ? "MOD-102" : "MOD-199", "APK-3D-Asset geprüft",
                    "available=" + available + " · ok=" + ok);
            return ok;
        } catch (Exception e) {
            Celine3DDiagnostics.record(context, "MOD-199", "KEIN 3D-Modell gefunden",
                    "private=" + (imported.isFile() ? imported.length() : 0L) + " Bytes · asset fehlt · " + e.getClass().getSimpleName());
            return false;
        }
    }

    public String getRendererName() { return "Direct SurfaceView · Filament 1.72 · v60 bounded camera diagnostics"; }

    public String getRenderFailureReason() {
        Throwable e = renderError;
        if (e == null) return null;
        String m = e.getMessage();
        return m == null || m.trim().isEmpty() ? e.getClass().getSimpleName() : m;
    }

    // For the measured production candidate, a valid Surface alone is not
    // sufficient: the exact room and the measured rig must both be attached.
    // Other model/lab paths retain their existing non-room behavior.
    private Object readyRoomIdentity() {
        if (!initializationComplete) return null;
        if (v85MeasuredModel && getContext() instanceof MainActivity) {
            if (!v85StandingPresentation || !CelineRoomEnvironmentV80.isActive(this)) return null;
            return CelineRoomEnvironmentV80.getWorldContract(this);
        }
        return this;
    }

    private boolean frameEpochCurrent(CelineFrameReadinessV85.Frame frame) {
        return frame != null && running && renderError == null && swapChain != null
                && (!SOFTWARE_EMULATOR || (softwareSurfaceValid && softwareRetirement.ready()))
                && appliedSurfaceSerial == softwareSurfaceSerial
                && frame.matches(softwareSurfaceSerial, softwareRenderSerial, readyRoomIdentity());
    }

    // Both native paths invoke this on their adopted owner before beginFrame.
    private CelineFrameReadinessV85.Frame readyFrameCandidate() {
        if (!isFilamentOwnerThread() || !running || renderError != null || swapChain == null) return null;
        int surface = softwareSurfaceSerial;
        int render = softwareRenderSerial;
        if (appliedSurfaceSerial != surface) return null;
        Object room = readyRoomIdentity();
        if (room == null) return null;
        CelineFrameReadinessV85.Frame previous = presentedFrame;
        if (previous != null && previous.matches(surface, render, room)) return previous;
        return new CelineFrameReadinessV85.Frame(surface, render, room);
    }

    // endFrame is only evidence that this epoch submitted a frame, NOT pixel
    // visibility. PixelCopy must still succeed with the original threshold.
    private void publishCompletedFrame(CelineFrameReadinessV85.Frame frame) {
        if (frame == null || !frameEpochCurrent(frame) || presentedFrame == frame) return;
        presentedFrame = frame;
        Celine3DDiagnostics.record(appContext, "VIS-402", "Initialisierter Filament-Frame eingereicht",
                "surfaceGeneration=" + frame.surface + " renderGeneration=" + frame.render);
    }

    // Filament 1.72 FFence is a CPU command-stream signal, not a GPU fence.
    // Insert after endFrame (which enqueues commit), flush without waiting and
    // poll only on the owner. Never move the original visibility deadline.
    private void armSoftwareProducerFence(CelineFrameReadinessV85.Frame frame) {
        if (!SOFTWARE_PRODUCER_FENCE || frame == null || presentedFrame != frame
                || !frameEpochCurrent(frame)) return;
        if (producerFence.arm(frame, producerDriver)) {
            if (!softwareRenderHandler.post(() -> pollSoftwareProducerFence(frame))) {
                producerFence.retire(producerDriver);
                throw new IllegalStateException("Producer fence poll rejected");
            }
        }
    }

    private void pollSoftwareProducerFence(CelineFrameReadinessV85.Frame frame) {
        if (!producerFence.awaiting(frame)) return;
        try {
            softwareNativeFrame.requireIdle();
            boolean current = !softwareRemovalRequested && presentedFrame == frame && frameEpochCurrent(frame);
            if (producerFence.poll(frame, current, producerDriver)) {
                if (!softwareRenderHandler.postDelayed(() -> pollSoftwareProducerFence(frame), 100L)) {
                    producerFence.retire(producerDriver);
                    throw new IllegalStateException("Producer fence follow-up rejected");
                }
            } else if (current && producerFence.canCopy(frame)) {
                android.util.Log.i("Celine3D", "VIS-PRODUCER commandStreamPastCommit=true surface="
                        + frame.surface + " render=" + frame.render
                        + " at=" + SystemClock.elapsedRealtime() + " composedDisplayVerified=false");
            }
        } catch (Throwable error) {
            recordSoftwareRetirementFailure(error);
        }
    }

    private boolean producerCopyAdmitted(CelineFrameReadinessV85.Frame frame) {
        return (!SOFTWARE_EMULATOR || softwareRetirement.ready())
                && (!SOFTWARE_PRODUCER_FENCE || producerFence.canCopy(frame));
    }

    // UI transition guard uses the same generation identity as visibility probes.
    CelineFrameReadinessV85.Frame currentReadyFrame() {
        CelineFrameReadinessV85.Frame frame = presentedFrame;
        if (!isAttachedToWindow() || getWidth() <= 0 || getHeight() <= 0
                || !isSurfaceReady() || !frameEpochCurrent(frame)) return null;
        // The owner has applied the viewport for this serial, but the UI may
        // already be laying out the next size before surfaceChanged arrives.
        // Reject that gap before any PixelCopy is admitted. Holder dimensions
        // are not themselves a presented-buffer proof; real copy still gates.
        if (SOFTWARE_EMULATOR) {
            android.graphics.Rect holderFrame = surfaceView.getHolder().getSurfaceFrame();
            if (holderFrame == null || softwareWidth <= 0 || softwareHeight <= 0
                    || holderFrame.width() != softwareWidth || holderFrame.height() != softwareHeight
                    || surfaceView.getWidth() != softwareWidth || surfaceView.getHeight() != softwareHeight
                    || getWidth() != softwareWidth || getHeight() != softwareHeight
                    || !frameEpochCurrent(frame)) return null;
        }
        return frame;
    }

    public void verifyVisibleFrame(Handler handler, VisibilityCallback callback) {
        if (callback == null) return;
        Celine3DDiagnostics.record(appContext, "VIS-400", "PixelCopy-Sichtbarkeitstest gestartet",
                "initMs=" + CelineFrameReadinessV85.INIT_MS + " samplingMs="
                        + CelineFrameReadinessV85.SAMPLE_MS + " actualSamplesMax="
                        + CelineFrameReadinessV85.MAX_SAMPLES);
        final VisibilityProbe probe = new VisibilityProbe(handler, callback);
        if (SOFTWARE_STARTUP_HOLD) softwareStartupProbe = probe;
        probe.run();
    }

    // UI-handler-owned state, no synchronous wait on the native render owner.
    // Watchdog ticks continue even while PixelCopy owns a bitmap; a timed-out
    // request never recycles that bitmap before the actual copy callback.
    private final class VisibilityProbe implements Runnable {
        final Handler handler;
        final VisibilityCallback callback;
        final CelineFrameReadinessV85.Probe state =
                new CelineFrameReadinessV85.Probe(SystemClock.elapsedRealtime());
        volatile int attachedRender = -1;
        boolean inFlight;
        volatile boolean cancelled;

        VisibilityProbe(Handler handler, VisibilityCallback callback) {
            this.handler = handler;
            this.callback = callback;
        }

        private boolean invalidAttachment() {
            return renderError != null || (attachedRender != -1 &&
                    (!isAttachedToWindow() || !running || attachedRender != softwareRenderSerial));
        }

        private void finish(boolean visible, String reason) {
            if (!state.finish()) return;
            cancelled = true;
            if (softwareStartupProbe == this) softwareStartupProbe = null;
            if (visible) {
                initialVisibilityConfirmed = true;
                if (SOFTWARE_EMULATOR) softwareVisibleFrame = state.frame;
            }
            handler.removeCallbacks(this);
            try {
                Celine3DDiagnostics.record(appContext, visible ? "VIS-450" : "VIS-499",
                        visible ? "3D-Pixel erkannt" : "Sichtbarkeitstest beendet",
                        reason + " remaining=" + state.remaining);
            } finally {
                callback.onResult(visible);
            }
        }

        @Override public void run() {
            if (state.terminal) return;
            long now = SystemClock.elapsedRealtime();
            if (invalidAttachment()) {
                finish(false, "fatal/stale/detached");
                return;
            }
            if (attachedRender == -1 && isAttachedToWindow() && running) {
                attachedRender = softwareRenderSerial;
            }
            if (state.expired(now)) {
                finish(false, state.frame == null ? "initialization deadline" : "pixel deadline");
                return;
            }
            CelineFrameReadinessV85.Frame current = currentReadyFrame();
            if (state.frame == null && state.bind(current, now)) {
                Celine3DDiagnostics.record(appContext, "VIS-401", "Pixelphase nach vollständigem Frame",
                        "surfaceGeneration=" + current.surface + " renderGeneration=" + current.render);
            }
            if (state.frame != null) {
                if (current != state.frame) {
                    finish(false, "surface/room generation changed");
                    return;
                }
                if (!inFlight && producerCopyAdmitted(state.frame)) {
                    if (!state.takeSample(now)) {
                        finish(false, "pixel attempts exhausted");
                        return;
                    }
                    requestSample();
                }
            }
            if (!state.terminal && !handler.postDelayed(this, 250L)) {
                finish(false, "visibility watchdog rejected");
            }
        }

        private void requestSample() {
            final Bitmap sample;
            try {
                sample = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
            } catch (Throwable error) {
                finish(false, "pixel allocation failed: " + error.getClass().getSimpleName());
                return;
            }
            inFlight = true;
            final long requestStarted = SystemClock.elapsedRealtime();
            PixelCopy.OnPixelCopyFinishedListener copied = result -> {
                    inFlight = false;
                    boolean visible = false;
                    String detail = "pixelCopy=" + result;
                    try {
                        int[] stats = modelPixelStats(sample);
                        visible = result == PixelCopy.SUCCESS && stats[0] >= stats[1];
                        detail += " bright=" + stats[0] + " required=" + stats[1];
                    } catch (Throwable error) {
                        finish(false, "pixel evaluation failed: " + error.getClass().getSimpleName());
                        return;
                    } finally {
                        sample.recycle();
                    }
                    final long callbackAt = SystemClock.elapsedRealtime();
                    if (state.terminal || invalidAttachment() || !state.canAccept(currentReadyFrame(), callbackAt)) {
                        // Retain actual result and latency even when rejected. No late acceptance.
                        Celine3DDiagnostics.record(appContext, "VIS-496", "PixelCopy result rejected",
                                detail + " requestAt=" + requestStarted + " callbackAt=" + callbackAt
                                        + " elapsedMs=" + (callbackAt - requestStarted)
                                        + " deadline=" + state.sampleDeadline + " terminal=" + state.terminal);
                        finish(false, "stale/fatal/late pixel callback");
                    } else if (visible) {
                        finish(true, detail);
                    } else {
                        Celine3DDiagnostics.record(appContext, "VIS-498",
                                "PixelCopy ohne bestätigte 3D-Pixel",
                                detail + " remaining=" + state.remaining);
                        if (state.remaining <= 0) finish(false, detail);
                    }
            };
            if (!requestCurrentSurfaceCopy(state.frame, sample, handler, "visibility", requestStarted,
                    state.sampleDeadline, () -> !cancelled, copied)) {
                inFlight = false;
                sample.recycle();
                if (state.remaining <= 0) finish(false, "pixel request attempts exhausted");
            } else {
                // Ticket ownership has already been acquired. The existing
                // exact-frame ticket hold now takes over until the native copy
                // returns and its callback completes (or the absolute deadline).
                state.firstRequestAdmitted();
            }
        }
    }

    boolean hasInitialVisibilityConfirmation() {
        return initialVisibilityConfirmed;
    }

    // All four Celine copy producers share one process-wide ticket, held until
    // both the native request returns and its callback finishes. A submitted
    // frame is still NOT proof of a queued/displayed buffer; only a successful,
    // current, on-time pixel result can confirm startup. No optional full-size
    // snapshot is allowed before that first confirmation.
    boolean requestCurrentSurfaceCopy(CelineFrameReadinessV85.Frame expected, Bitmap bitmap,
                                      Handler handler, String purpose, long requestAt, long deadline,
                                      BooleanSupplier stillWanted,
                                      PixelCopy.OnPixelCopyFinishedListener copied) {
        if (expected == null || currentReadyFrame() != expected || !producerCopyAdmitted(expected)
                || !stillWanted.getAsBoolean() || SystemClock.elapsedRealtime() >= deadline) return false;
        final boolean optional = SOFTWARE_EMULATOR && "periodic".equals(purpose);
        final long submitted = softwareSubmittedFrameSequence;
        if (optional && !CelineApi29PixelCopyDispatchV85.isFreshOptionalSubmission(
                submitted, lastOptionalCopySubmission)) return false;
        final Surface source;
        try {
            source = surfaceView.getHolder().getSurface();
            if (source == null || !source.isValid()) return false;
        } catch (RuntimeException error) {
            return false;
        }
        final boolean startupCopy = SOFTWARE_STARTUP_HOLD && "visibility".equals(purpose)
                && softwareVisibleFrame != expected;
        final CelineApi29PixelCopyDispatchV85.Ticket ticket = startupCopy
                ? CelineApi29PixelCopyDispatchV85.tryAcquire(expected, deadline)
                : CelineApi29PixelCopyDispatchV85.tryAcquire();
        if (ticket == null) return false;
        final int width = bitmap.getWidth(), height = bitmap.getHeight();
        final PixelCopy.OnPixelCopyFinishedListener completed = result -> {
            if (!ticket.claimCallback()) return;
            try {
                traceSurfaceCopy(purpose, "callback", expected, width, height, requestAt, result);
                copied.onPixelCopyFinished(result);
            } finally {
                ticket.callbackFinished();
            }
        };
        final Runnable request = () -> {
            try {
                // Capture View-owned values on UI above. The off-caller request
                // checks only volatile epoch/renderer state, never View or JNI scene state.
                if (!stillWanted.getAsBoolean() || SystemClock.elapsedRealtime() >= deadline
                        || !producerCopyAdmitted(expected) || presentedFrame != expected || expected.surface != softwareSurfaceSerial
                        || expected.render != softwareRenderSerial || appliedSurfaceSerial != expected.surface
                        || !running || softwareRemovalRequested || renderError != null
                        || (SOFTWARE_EMULATOR && !softwareSurfaceValid) || !source.isValid()) {
                    postSurfaceCopyFailure(handler, completed, ticket, bitmap);
                    return;
                }
                traceSurfaceCopy(purpose, "request", expected, width, height, requestAt, -1);
                PixelCopy.request(source, bitmap, completed, handler);
                traceSurfaceCopy(purpose, "return", expected, width, height, requestAt, -1);
                long returnedAt = SystemClock.elapsedRealtime();
                if ("visibility".equals(purpose) && returnedAt - requestAt >= 250L) {
                    Celine3DDiagnostics.record(appContext, "VIS-495", "PixelCopy request returned",
                            "requestAt=" + requestAt + " returnedAt=" + returnedAt
                                    + " elapsedMs=" + (returnedAt - requestAt));
                }
            } catch (Throwable error) {
                try {
                    Celine3DDiagnostics.error(appContext, "VIS-497", "PixelCopy Exception", error);
                } finally {
                    postSurfaceCopyFailure(handler, completed, ticket, bitmap);
                }
            } finally {
                ticket.requestReturned();
            }
        };
        if (SOFTWARE_EMULATOR) {
            // Both tested Android APIs share HWUI; no queue of waiting copies.
            // Off-caller dispatch alone does NOT prove RenderThread is unblocked.
            final boolean dispatched;
            try {
                dispatched = CelineApi29PixelCopyDispatchV85.submit(request);
            } catch (Throwable uncertainDispatch) {
                // Unknown executor failure: do not recycle or release uncertain ownership.
                Celine3DDiagnostics.error(appContext, "VIS-497", "PixelCopy dispatch uncertain", uncertainDispatch);
                return true;
            }
            if (!dispatched) {
                ticket.abandonBeforeDispatch();
                return false;
            }
            if (optional) lastOptionalCopySubmission = submitted;
        } else {
            // Keep the existing physical-device caller path; share admission.
            request.run();
        }
        return true;
    }

    private static void postSurfaceCopyFailure(Handler handler,
            PixelCopy.OnPixelCopyFinishedListener completed,
            CelineApi29PixelCopyDispatchV85.Ticket ticket, Bitmap bitmap) {
        boolean posted = false;
        try {
            posted = handler.post(() -> completed.onPixelCopyFinished(PixelCopy.ERROR_UNKNOWN));
        } finally {
            // This path is used only before native submission or when request throws.
            // Never recycle a normally admitted bitmap on a watchdog timeout.
            if (!posted && ticket.claimCallback()) {
                try { bitmap.recycle(); } finally { ticket.callbackFinished(); }
            }
        }
    }

    private static void traceSurfaceCopy(String purpose, String phase,
            CelineFrameReadinessV85.Frame frame, int width, int height,
            long requestAt, int result) {
        try {
            android.util.Log.i("Celine3D", "VIS-COPY purpose=" + purpose + " phase=" + phase
                    + " surfaceGeneration=" + frame.surface + " renderGeneration=" + frame.render
                    + " dimensions=" + width + "x" + height + " requestAt=" + requestAt
                    + " at=" + SystemClock.elapsedRealtime() + " result=" + result
                    + " outstanding=1");
        } catch (RuntimeException ignored) { /* diagnostics only */ }
    }

    private static int[] modelPixelStats(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        int modelPixels = 0;
        int required = Math.max(24, pixels.length / 250);
        for (int c : pixels) {
            int r = Color.red(c), g = Color.green(c), b = Color.blue(c);
            if (Math.max(r, Math.max(g, b)) > 32 && r + g + b > 95) modelPixels++;
        }
        return new int[]{modelPixels, required};
    }

    public void startRendering() {
        if (!running && !softwareRemovalRequested && renderError == null) {
            running = true;
            Celine3DDiagnostics.record(appContext, "REN-330", "Rendering gestartet",
                    SOFTWARE_EMULATOR ? "serialized Filament worker" : "Choreographer callback aktiv");
            final int serial = ++softwareRenderSerial;
            if (SOFTWARE_EMULATOR) {
                if (!softwareRenderHandler.post(() -> renderSoftwareFrame(serial))) {
                    running = false;
                    renderError = new IllegalStateException("Filament owner rejected frame start");
                }
            } else {
                choreographer.postFrameCallback(frameCallback);
            }
        }
    }

    public void stopRendering() {
        running = false;
        ++softwareRenderSerial;
        if (!SOFTWARE_EMULATOR) choreographer.removeFrameCallback(frameCallback);
    }

    private void recordSoftwareRetirementFailure(Throwable error) {
        running = false;
        if (renderError == null) renderError = error;
        // Preserve the original render failure; record this failure separately.
        Celine3DDiagnostics.error(appContext, "REN-394", "Software native retirement unresolved; restart required", error);
    }

    // Only the controller's permanent rejection uses this asynchronous retirement.
    // No GPU drain or owner wait occurs on the UI. A rejected drain cannot be
    // reported as a clean removal. An OS-driven detach is not covered by this path.
    void retireRejectedCandidate(Runnable removeOnUi) {
        if (!SOFTWARE_EMULATOR) {
            stopRendering();
            removeOnUi.run();
            return;
        }
        if (softwareRemovalRequested) return;
        softwareRemovalRequested = true;
        stopRendering();
        final Handler ui = new Handler(android.os.Looper.getMainLooper());
        if (!softwareRenderHandler.post(() -> {
            try {
                // A flush cannot prove that a throwing begin/render/end closed a frame.
                // Quarantine the owner/chain instead of a blind retry or UI wait.
                softwareNativeFrame.beginRetirementMutation();
                if (SOFTWARE_PRODUCER_FENCE) {
                    softwareFrameBackpressure.discardForRetirement(producerDriver);
                    producerFence.retire(producerDriver);
                }
                retirementFence.retire(producerDriver);
                if (swapChain != null) {
                    engine.destroySwapChain(swapChain);
                    swapChain = null;
                }
                if (engine != null && !engine.flushAndWait(com.google.android.filament.Fence.WAIT_FOR_EVER)) {
                    throw new IllegalStateException("Rejected candidate native retirement not confirmed");
                }
                softwareNativeFrame.finishRetirementMutation();
                if (!ui.post(removeOnUi)) {
                    throw new IllegalStateException("UI rejected retired candidate removal");
                }
            } catch (Throwable error) {
                recordSoftwareRetirementFailure(error);
            }
        })) {
            recordSoftwareRetirementFailure(new IllegalStateException("Filament owner rejected candidate retirement"));
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (SOFTWARE_EMULATOR) softwareWindowFocused = hasFocus;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (SOFTWARE_EMULATOR) {
            // HOME/CALL reparenting is UI-owned. Snapshot the stage BEFORE
            // the renderer thread reads it. Preserve interactive camera zoom.
            boolean enteringCall = CelineCallUpperBodyPresenceV55.isCallStage(this);
            softwareCallStage = enteringCall;
            if (enteringCall && !softwareCallZoomHeld) {
                softwarePreCallZoom = cameraZoom;
                cameraZoom = CALL_REFERENCE_BASE_ZOOM;
                softwareCallZoomHeld = true;
            } else if (!enteringCall && softwareCallZoomHeld) {
                cameraZoom = softwarePreCallZoom;
                softwareCallZoomHeld = false;
            }
        }
        Celine3DDiagnostics.record(appContext, "REN-325",
                "Celine3DView attached", getWidth() + "x" + getHeight());
        if (SOFTWARE_EMULATOR && isStageReparenting() && !running) {
            softwareStageAttachRender = softwareRenderSerial + 1;
        }
        startRendering();
    }

    @Override protected void onDetachedFromWindow() {
        if (SOFTWARE_EMULATOR) {
            // A spontaneous detach is not permission to complete a pending UI move.
            if (softwareRetirement.preparingMove()) {
                recordSoftwareRetirementFailure(new IllegalStateException("Detached before prepared move authorization"));
            }
            // Invalidate immediately, even when SurfaceHolder destruction is deferred.
            softwareRetirement.invalidateAttachment();
            softwareSurfaceValid = false;
            presentedFrame = null;
            ++softwareSurfaceSerial;
            android.util.Log.i("Celine3D", "REN-RETIRE detach invalidated surface=" + softwareSurfaceSerial);
        }
        Celine3DDiagnostics.record(appContext, "REN-326",
                "Celine3DView detached", "stop renderer");
        stopRendering();
        // A synchronous HOME/CALL move keeps this Engine and Scene. SurfaceHolder
        // still retires its old swapchain independently when the surface is destroyed.
        if (!isStageReparenting()) releaseDetachedResources();
        super.onDetachedFromWindow();
    }

    boolean isStageReparenting() { return stageReparent.isActive(); }

    // V45 invokes this while the old parent and Surface are still live. The
    // existing 6720ms budget starts here, not after Android destroys the Surface.
    // No UI wait, no GPU-presentation claim, no second native retirement on detach.
    void prepareStageReparent(BooleanSupplier stillWanted, Runnable ready, Runnable failed) {
        if (!SOFTWARE_EMULATOR) {
            if (stillWanted.getAsBoolean()) ready.run();
            else failed.run();
            return;
        }
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("Stage preparation must run on UI thread");
        }
        if (!stillWanted.getAsBoolean() || !isAttachedToWindow() || !isSurfaceReady()
                || !softwareSurfaceValid || swapChain == null || renderError != null
                || softwareRemovalRequested) {
            failed.run();
            return;
        }
        final CelineSurfaceRetirementV85.Request request = softwareRetirement.prepareMove(
                softwareSurfaceSerial, SystemClock.elapsedRealtime() + SOFTWARE_RETIREMENT_BUDGET_MS);
        if (request == null) {
            failed.run();
            return;
        }
        final Handler ui = new Handler(android.os.Looper.getMainLooper());
        android.util.Log.i("Celine3D", "REN-RETIRE pre-move requested surface=" + request.surface
                + " deadline=" + request.deadline);
        if (!softwareRenderHandler.post(() -> retireSoftwareSurface(request))) {
            recordSoftwareRetirementFailure(new IllegalStateException("Owner rejected pre-move retirement"));
            failed.run();
            return;
        }
        watchPreparedStageMove(request, stillWanted, ready, failed, ui);
    }

    private void watchPreparedStageMove(CelineSurfaceRetirementV85.Request request,
            BooleanSupplier stillWanted, Runnable ready, Runnable failed, Handler ui) {
        final long now = SystemClock.elapsedRealtime();
        if (!softwareRetirement.isPreparedMove(request) || !stillWanted.getAsBoolean()
                || renderError != null || softwareRemovalRequested || request.expired(now)
                || !isAttachedToWindow() || !isSurfaceReady() || !softwareSurfaceValid
                || softwareSurfaceSerial != request.surface) {
            if (softwareRetirement.isPreparedMove(request) && renderError == null) {
                recordSoftwareRetirementFailure(new IllegalStateException("Prepared stage move canceled or deadline expired"));
            }
            failed.run();
            return;
        }
        if (swapChain == null && softwareRetirement.authorizeMove(request, now)) {
            android.util.Log.i("Celine3D", "REN-RETIRE pre-move authorized surface="
                    + request.surface + " at=" + now + " nativeCommandsRetired=true");
            ready.run();
            return;
        }
        if (!ui.postDelayed(() -> watchPreparedStageMove(request, stillWanted, ready, failed, ui), 70L)) {
            recordSoftwareRetirementFailure(new IllegalStateException("UI rejected prepared move observation"));
            failed.run();
        }
    }

    void runStageReparent(Runnable move) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("Stage reparent must run on UI thread");
        }
        if (!isAttachedToWindow()) {
            move.run();
            return;
        }
        stageReparent.run(move, this::isAttachedToWindow, this::releaseDetachedResources);
    }

    private void releaseDetachedResources() {
        // Never invoke Room gltfio teardown on Android's unadopted UI thread.
        // The owner queue orders this after any pending Room creation.
        CelineRoomEnvironmentV80.release(this);
        if (SOFTWARE_EMULATOR) {
            softwareSurfaceValid = false;
            softwareRenderHandler.post(() -> destroySwapChain());
        } else {
            destroySwapChain();
        }
    }

    public void setAvatarState(CelineAvatarController.State next) {
        avatarState = next == null ? CelineAvatarController.State.IDLE : next;
    }

    public void setSpeechEnergy(float level) {
        speechEnergy = clamp(level, 0.0f, 1.0f);
    }

    public void setLook(float x, float y) {
        lookX = clamp(x, -1.0f, 1.0f);
        lookY = clamp(y, -1.0f, 1.0f);
        lookActive = true;
    }

    public void releaseLook() {
        lookActive = false;
    }

    public void setViseme(SpeechVisemeAnalyzer.Cue cue) {}

    private static ByteBuffer readModel(Context context) throws Exception {
        File imported = importedModelFile(context);
        if (imported.isFile() && imported.length() > 32) {
            Celine3DDiagnostics.record(context, "REN-305", "Modellquelle gewählt", "PRIVATE celine.glb · " + imported.length() + " Bytes");
            Celine3DDiagnostics.record(context, "V60-101", "Produktionsmodellquelle PRIVATE", imported.getAbsolutePath() + " · " + imported.length() + " Bytes");
            try (InputStream in = new FileInputStream(imported)) { return readAll(in); }
        }
        try (InputStream in = context.getAssets().open(MODEL_PATH)) {
            int available = in.available();
            Celine3DDiagnostics.record(context, "REN-306", "Modellquelle gewählt", "APK ASSET models/celine.glb · available=" + available);
            Celine3DDiagnostics.record(context, "V60-102", "Produktionsmodellquelle APK", MODEL_PATH + " · available=" + available);
            return readAll(in);
        }
    }

    private static ByteBuffer readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
        byte[] bytes = out.toByteArray();
        ByteBuffer direct = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
        direct.put(bytes);
        direct.rewind();
        return direct;
    }
}
