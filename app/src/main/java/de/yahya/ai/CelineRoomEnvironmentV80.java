package de.yahya.ai;

import android.content.Context;
import android.opengl.Matrix;

import com.google.android.filament.Box;
import com.google.android.filament.Engine;
import com.google.android.filament.EntityManager;
import com.google.android.filament.LightManager;
import com.google.android.filament.RenderableManager;
import com.google.android.filament.Scene;
import com.google.android.filament.TransformManager;
import com.google.android.filament.gltfio.AssetLoader;
import com.google.android.filament.gltfio.FilamentAsset;
import com.google.android.filament.gltfio.ResourceLoader;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * v80 Block-3 Filament room environment.
 *
 * Owns only room geometry/material resources and world anchors. It never writes Celine's root,
 * bones, camera, speech, lip-sync or animation state. The legacy Canvas room remains available as
 * a fail-closed runtime fallback when this environment cannot be built.
 */
final class CelineRoomEnvironmentV80 {
    private static final String ROOM_PARTITION_BASE = "models/room/source-fidelity/";
    private static final String ROOM_SHELL_PATH = ROOM_PARTITION_BASE + "room_shell.glb";
    private static final String[] ROOM_PATHS = {
            ROOM_SHELL_PATH,
            ROOM_PARTITION_BASE + "room_bed.glb",
            ROOM_PARTITION_BASE + "room_dresser.glb",
            ROOM_PARTITION_BASE + "room_plant_large.glb",
            ROOM_PARTITION_BASE + "room_plant_small.glb",
            ROOM_PARTITION_BASE + "room_floor_lamp.glb",
            ROOM_PARTITION_BASE + "room_nightstand_rear.glb",
            ROOM_PARTITION_BASE + "room_nightstand_front.glb",
            ROOM_PARTITION_BASE + "room_lounge_chair.glb",
            ROOM_PARTITION_BASE + "room_rug.glb",
            ROOM_PARTITION_BASE + "room_foreground_table.glb",
            ROOM_PARTITION_BASE + "room_window_drapes.glb",
            ROOM_PARTITION_BASE + "room_wall_shelf_books.glb",
            ROOM_PARTITION_BASE + "room_round_mirror.glb"
    };
    // Exactly thirteen user-authored furniture instances, in the same index order
    // as ROOM_PATHS after the shell. "back" is the GLB filename "rear".
    private static final String[] S25_IDS = {
            "room_bed", "room_dresser", "room_plant_large", "room_plant_small",
            "room_floor_lamp", "room_nightstand_back", "room_nightstand_front",
            "room_lounge_chair", "room_rug", "room_foreground_table",
            "room_window_drapes", "room_wall_shelf_books", "room_round_mirror"
    };
    private static final String S25_LAYOUT_ASSET =
            "models/room/layouts/YahyaAI_Raumlayout_FINAL_2026-10-31.json";
    private static final String S25_LAYOUT_SHA256 =
            "471a0cbfd267299f878e74783d003dfc808a6fb2c3fc6449e1d62acc7ca7611f";
    private static final String FLOOR_LAMP_LIGHT_ID = "floor_lamp_light";
    private static final int ROOM_LIGHT_CHANNEL = 1;
    // Phase-A floor-raster #286 showed an underlit, featureless floor while the back
    // wall was already bright. Angle only the Room channel-1 key further downward:
    // measured source normals give ideal floor incidence 0.239 -> 0.500 and
    // back-wall incidence 0.966 -> 0.860 (not a Filament/IBL visual PASS).
    // Retain intensity, color, isolation, shadows and Celine's channel-0 lighting.
    private static final float ROOM_RECOVERY_NEUTRAL_KEY_INTENSITY = 14_000.0f;
    private static final float ROOM_RECOVERY_NEUTRAL_KEY_DIR_X = 0.10f;
    private static final float ROOM_RECOVERY_NEUTRAL_KEY_DIR_Y = -0.50f;
    private static final float ROOM_RECOVERY_NEUTRAL_KEY_DIR_Z = -0.86f;
    // C127 exact Android CALL #322: left/near bare wood remains much darker
    // than the same reference ROIs, while calibrated walls/ceiling are close.
    // A constrained downward, room-channel-only warm fill targets left/near floor;
    // do not retune the shared key or alter the 9R.5 user-toggle lamp.
    // S25 native shell and loaded furniture use the floor-centered XYZ frame.
    // Auxiliary Room light positions must not inherit the old shared 4R runtime
    // offsets. Preserve the source-local fill location and its light parameters.
    private static final float ROOM_WARM_FLOOR_FILL_X = -0.80f;
    private static final float ROOM_WARM_FLOOR_FILL_Y = 2.25f;
    private static final float ROOM_WARM_FLOOR_FILL_Z = 0.75f;
    private static final float ROOM_WARM_FLOOR_FILL_LUMENS = 38_000.0f;
    private static final float ROOM_WARM_FLOOR_FILL_FALLOFF_M = 2.85f;
    private static final float ROOM_WARM_FLOOR_FILL_CONE_INNER_RAD = 0.34f;
    private static final float ROOM_WARM_FLOOR_FILL_CONE_OUTER_RAD = 0.50f;
    // Legacy optional lamp spotlight: retain the pre-existing room-local bulb
    // candidate until actual S25 GLB bulb geometry and ON/OFF pixels are checked.
    // Only remove the obsolete WorldContract offset that placed this light well
    // outside the native 4.40 x 4.20 x 2.65 m shell. Never move the GLB itself.
    private static final float FLOOR_LAMP_LIGHT_X = -1.71406245f;
    private static final float FLOOR_LAMP_LIGHT_Y = 1.45f;
    private static final float FLOOR_LAMP_LIGHT_Z = -1.70734370f;
    private static final float FLOOR_LAMP_LIGHT_LUMENS = 60000.0f;
    // 9R.5 exact real ON/OFF proof #273 changed 0 static wall/floor pixels.
    // The former fitted-chair aim was behind this bulb toward the opaque back
    // wall (old dir z=-0.31021); its focused pool was outside the visible floor.
    // Aim from the unchanged derived physical lamp bulb (-1.71406245,1.45,
    // -1.70734370) at a nearby source-room floor patch (-1.45,0.0,-1.00),
    // beside/in front of the lounge chair and inside the locked 4.40x4.20 room.
    // Unit direction = normalize((0.26406245,-1.45,0.70734370)), length=1.6348m.
    // This is a bounded lamp-only geometric/raster experiment: preserve default
    // OFF and accepted 9R.5 ON/OFF, 60 klm, 3.4m falloff, cones and room channel.
    // Retain only if actual same-runtime Android ON/OFF ROOM pixels improve;
    // rollback on zero delta, clipping, blowout or new interaction regressions.
    private static final float FLOOR_LAMP_LIGHT_FALLOFF_M = 3.4f;
    private static final float FLOOR_LAMP_LIGHT_DIR_X = 0.16152605f;
    private static final float FLOOR_LAMP_LIGHT_DIR_Y = -0.88695980f;
    private static final float FLOOR_LAMP_LIGHT_DIR_Z = 0.43267961f;
    private static final float FLOOR_LAMP_SPOT_INNER_RAD = 0.41887902f; // 24 degrees
    private static final float FLOOR_LAMP_SPOT_OUTER_RAD = 0.69813170f; // 40 degrees
    private static final WeakHashMap<Celine3DView, State> STATES = new WeakHashMap<>();
    // Canonical Engine wrappers are borrowed from the view. Keep the Room
    // rebuild block across State replacement without retaining dead engines.
    private static final WeakHashMap<Engine, Boolean> UNCERTAIN_ROOM_CLEANUP = new WeakHashMap<>();

    private static boolean hasUncertainRoomCleanup(Engine engine) {
        synchronized (UNCERTAIN_ROOM_CLEANUP) {
            return UNCERTAIN_ROOM_CLEANUP.containsKey(engine);
        }
    }

    static final class CleanupReport {
        final ArrayList<Throwable> errors = new ArrayList<>();
        final ArrayList<String> steps = new ArrayList<>();
        Throwable primary;
        Throwable firstCleanupFailure;
        boolean uncertain;

        CleanupReport(Throwable primary) { this.primary = primary; }

        void record(String step, Throwable error, boolean cleanupFailure) {
            steps.add(step);
            errors.add(error);
            if (cleanupFailure) {
                uncertain = true;
                if (firstCleanupFailure == null) firstCleanupFailure = error;
            }
            if (primary == null) primary = error;
            else if (primary != error) primary.addSuppressed(error);
        }

        boolean attempt(String step, boolean cleanupFailure, Runnable action) {
            try {
                action.run();
                return true;
            } catch (Throwable error) {
                record(step, error, cleanupFailure);
                return false;
            }
        }
    }

    // The pinned layout blob is exactly 6077 bytes. Read no unbounded input
    // and do not let an InputStream close failure replace the read failure.
    static byte[] readExactLayoutBytes(InputStream in, CleanupReport report) throws Exception {
        Throwable primary = null;
        try {
            byte[] raw = new byte[6077];
            int offset = 0;
            while (offset < raw.length) {
                int count = in.read(raw, offset, raw.length - offset);
                if (count <= 0 || count > raw.length - offset) {
                    throw new java.io.IOException("Invalid S25 layout read at byte " + offset
                            + ": " + count);
                }
                offset += count;
            }
            if (in.read() != -1) {
                throw new java.io.IOException("S25 layout exceeds pinned byte length");
            }
            return raw;
        } catch (Exception | Error error) {
            primary = error;
            report.record("S25 layout read", error, false);
            throw error;
        } finally {
            try {
                in.close();
            } catch (Exception | Error closeError) {
                report.record("S25 layout close", closeError, false);
                if (primary == null) throw closeError;
            }
        }
    }

    // Runtime partition bytes, pinned from the audited APK and matching Git blobs.
    // These are not the library-original source_sha256 values in assembly.json.
    static final class RoomGlbSpec {
        final String id, path, sha256;
        final int length;
        RoomGlbSpec(String id, String path, int length, String sha256) {
            this.id = id;
            this.path = path;
            this.length = length;
            this.sha256 = sha256;
        }
    }

    private static final RoomGlbSpec[] ROOM_GLB_INPUTS = {
            new RoomGlbSpec("room_shell", ROOM_PARTITION_BASE + "room_shell.glb", 13944, "9362e817b0091eef27af3303de786fa2db78ed9e6a7e902725ba8b84f60fd8f0"),
            new RoomGlbSpec("room_bed", ROOM_PARTITION_BASE + "room_bed.glb", 17208076, "ca6e8c5518b8c269b178e2a6102b8f9ddf01634322dbf8a2ca7024f7630fd52a"),
            new RoomGlbSpec("room_dresser", ROOM_PARTITION_BASE + "room_dresser.glb", 14954896, "671f34534e651387457c151deadf9abd08e9cda19b5717cff2db8fb7cc831d21"),
            new RoomGlbSpec("room_plant_large", ROOM_PARTITION_BASE + "room_plant_large.glb", 17927900, "b2a8be9b2f3f7f09a60fea3ae8ad986610e0f532fa4cdadfa53a51a9463a3122"),
            new RoomGlbSpec("room_plant_small", ROOM_PARTITION_BASE + "room_plant_small.glb", 15309492, "f5393435477ab244016a9118e0fe18923554ec9dbd44c4dd9d2b869285881057"),
            new RoomGlbSpec("room_floor_lamp", ROOM_PARTITION_BASE + "room_floor_lamp.glb", 6236436, "137f59c16aaba031d077f68872f6782468c242465cd918b4c207321742b0b886"),
            new RoomGlbSpec("room_nightstand_back", ROOM_PARTITION_BASE + "room_nightstand_rear.glb", 8088312, "e3355f87acf17bcc002707712358a7812b39111be178d0be5d66be150e14e3a3"),
            new RoomGlbSpec("room_nightstand_front", ROOM_PARTITION_BASE + "room_nightstand_front.glb", 8088316, "336755863a9e59f0663fdc2852a9dc727476723906c0aa6a207f02dbefa8cfc4"),
            new RoomGlbSpec("room_lounge_chair", ROOM_PARTITION_BASE + "room_lounge_chair.glb", 11295512, "27f2f997cef31b7f96f91a88bb7feb81d8502fa75c33877e25f2699f23ece870"),
            new RoomGlbSpec("room_rug", ROOM_PARTITION_BASE + "room_rug.glb", 22772412, "e761844a6128d4323afdf2d0d15208e1f51ae72287b70a5835d554110a88b8c4"),
            new RoomGlbSpec("room_foreground_table", ROOM_PARTITION_BASE + "room_foreground_table.glb", 8546656, "9ef3da701e7696deb2547c6674b222d1f79ffdca04e506ec9bf6c4c767dc754d"),
            new RoomGlbSpec("room_window_drapes", ROOM_PARTITION_BASE + "room_window_drapes.glb", 18551108, "c070b36a8d25da6ed5295b327c01d9aa215ac4d7bdab3035225c0689bb6b6ac5"),
            new RoomGlbSpec("room_wall_shelf_books", ROOM_PARTITION_BASE + "room_wall_shelf_books.glb", 7271720, "6191aeb59176404b64068a48f121f132eae17e76852bfbf0e85c0c6a5d7113aa"),
            new RoomGlbSpec("room_round_mirror", ROOM_PARTITION_BASE + "room_round_mirror.glb", 6290528, "ea8d579bbdf2bdf9846b7ad542d380edbe5a77fba1f6281f93d7ec201ceea667")
    };

    static RoomGlbSpec requireRoomGlbSpec(int index, String path, String id) {
        if (index < 0 || index >= ROOM_GLB_INPUTS.length) {
            throw new IllegalStateException("Unknown room GLB partition index: " + index);
        }
        RoomGlbSpec spec = ROOM_GLB_INPUTS[index];
        if (!spec.path.equals(path) || !spec.id.equals(id)) {
            throw new IllegalStateException("Room GLB partition identity mismatch: " + index + " " + path + " " + id);
        }
        return spec;
    }

    static ByteBuffer readExactRoomGlb(InputStream in, RoomGlbSpec spec,
            CleanupReport report) throws Exception {
        Throwable primary = null;
        try {
            if (spec.length <= 0) throw new IllegalArgumentException("Invalid pinned GLB length");
            ByteBuffer buffer = ByteBuffer.allocateDirect(spec.length).order(ByteOrder.nativeOrder());
            byte[] chunk = new byte[Math.min(64 * 1024, spec.length)];
            while (buffer.hasRemaining()) {
                int requested = Math.min(chunk.length, buffer.remaining());
                int count = in.read(chunk, 0, requested);
                if (count <= 0 || count > requested) {
                    throw new java.io.IOException("Invalid room GLB read: " + spec.id
                            + " at byte " + buffer.position() + ": " + count);
                }
                buffer.put(chunk, 0, count);
            }
            if (in.read() != -1) throw new java.io.IOException("Room GLB exceeds pinned length: " + spec.id);
            buffer.flip();
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            hash.update(buffer.duplicate());
            StringBuilder digest = new StringBuilder(64);
            for (byte b : hash.digest()) {
                digest.append(Character.forDigit((b >>> 4) & 15, 16));
                digest.append(Character.forDigit(b & 15, 16));
            }
            if (!spec.sha256.contentEquals(digest)) {
                throw new java.io.IOException("Room GLB SHA-256 mismatch: " + spec.id);
            }
            // No alias escapes before createAsset; digesting the duplicate leaves position/limit intact.
            return buffer;
        } catch (Exception | Error error) {
            primary = error;
            report.record("room GLB read " + spec.id, error, false);
            throw error;
        } finally {
            try {
                in.close();
            } catch (Exception | Error closeError) {
                report.record("room GLB close " + spec.id, closeError, false);
                if (primary == null) throw closeError;
            }
        }
    }

    static void requireS25FloorCeilingPlanes(float[] floorBounds, float[] ceilingBounds,
            double toleranceM) {
        final double[][] expected = {
                {-2.20, -0.10, -2.10, 2.20, 0.0, 2.10},
                {-2.20, 2.65, -2.10, 2.20, 2.75, 2.10}
        };
        final float[][] observed = {floorBounds, ceilingBounds};
        for (int slab = 0; slab < expected.length; slab++) {
            for (int face = 0; face < 6; face++) {
                double coordinate = observed[slab][face];
                if (!Double.isFinite(coordinate)
                        || Math.abs(coordinate - expected[slab][face]) > toleranceM) {
                    throw new IllegalStateException("S25 " + (slab == 0 ? "floor" : "ceiling")
                            + " plane mismatch face=" + face + " actual=" + coordinate
                            + " expected=" + expected[slab][face]);
                }
            }
        }
    }

    static String requireS25ShellRelations(float[] shell, float[] floor, float[] ceiling,
            float[] back, float[] left, float[] right, double toleranceM) {
        StringBuilder measured = new StringBuilder();
        requireS25Distance(measured, "clearX", right[0], left[3], 4.40, toleranceM);
        requireS25Distance(measured, "clearY", ceiling[1], floor[4], 2.65, toleranceM);
        requireS25Distance(measured, "clearZ", back[2], shell[2], 4.20, toleranceM);
        float[][] walls = {back, left, right};
        String[] names = {"back", "left", "right"};
        double[][] spans = {{4.40, 2.65, 0.10}, {0.10, 2.65, 4.20}, {0.10, 2.65, 4.20}};
        for (int w = 0; w < walls.length; w++) {
            float[] wall = walls[w];
            String name = names[w];
            for (int axis = 0; axis < 3; axis++) {
                requireS25Distance(measured, name + "Span" + "XYZ".charAt(axis),
                        wall[axis + 3], wall[axis], spans[w][axis], toleranceM);
            }
            requireS25Distance(measured, name + "FloorJoint", wall[1], floor[4], 0, toleranceM);
            requireS25Distance(measured, name + "CeilingJoint", ceiling[1], wall[4], 0, toleranceM);
        }
        float[][] slabs = {floor, ceiling};
        String[] slabNames = {"floor", "ceiling"};
        for (int s = 0; s < slabs.length; s++) {
            float[] slab = slabs[s];
            String name = slabNames[s];
            requireS25Distance(measured, name + "Thickness", slab[4], slab[1], 0.10, toleranceM);
            requireS25Distance(measured, name + "LeftJoint", slab[0], left[3], 0, toleranceM);
            requireS25Distance(measured, name + "RightJoint", right[0], slab[3], 0, toleranceM);
            requireS25Distance(measured, name + "BackJoint", back[2], slab[5], 0, toleranceM);
        }
        requireS25Distance(measured, "backLeftJoint", back[0], left[3], 0, toleranceM);
        requireS25Distance(measured, "backRightJoint", right[0], back[3], 0, toleranceM);
        float[][] frontEdges = {floor, ceiling, left, right};
        String[] edgeNames = {"floor", "ceiling", "left", "right"};
        for (int e = 0; e < frontEdges.length; e++) {
            requireS25Distance(measured, edgeNames[e] + "FrontJoint", frontEdges[e][2],
                    shell[2], 0, toleranceM);
            requireS25Distance(measured, edgeNames[e] + "ClearDepth", back[2],
                    frontEdges[e][2], 4.20, toleranceM);
        }
        return measured.toString();
    }

    private static void requireS25Distance(StringBuilder measured, String name,
            float end, float start, double expected, double toleranceM) {
        // Promote the stored bounds before subtracting; do not round a span to float again.
        double actual = (double) end - (double) start;
        if (!Double.isFinite(actual) || Math.abs(actual - expected) > toleranceM) {
            throw new IllegalStateException("S25 shell relation mismatch " + name
                    + " actual=" + actual + " expected=" + expected);
        }
        measured.append(' ').append(name).append("_m=").append(actual);
    }

    // Retain the canonical target, not a tolerated initial readback error.
    static float[] expectedRoomWorld(float[] wrapper, float[] originalWorld) {
        float[] expected = new float[16];
        Matrix.multiplyMM(expected, 0, wrapper, 0, originalWorld, 0);
        return expected;
    }

    static float roomWorldMatrixDelta(float[] actual, float[] expected) {
        float worst = 0f;
        for (int i = 0; i < 16; i++) {
            if (!Float.isFinite(actual[i]) || !Float.isFinite(expected[i])) {
                throw new IllegalStateException("Nonfinite S25 attached GLB node");
            }
            worst = Math.max(worst, Math.abs(actual[i] - expected[i]));
        }
        return worst;
    }

    // Resolve the current mesh transform on the Filament owner for each read.
    // A nonzero handle is necessary, not a proof of native ownership or lifetime.
    static float[] readCheckedRoomMeshWorld(int entity, String id,
            java.util.function.IntUnaryOperator resolve,
            java.util.function.IntFunction<float[]> getter) {
        int instance = resolve.applyAsInt(entity);
        if (instance == 0) {
            throw new IllegalStateException("S25 renderable has no transform: " + id
                    + " entity=" + entity);
        }
        return getter.apply(instance);
    }

    // Resolve the current component on the owner immediately before its Box getter.
    // A nonzero instance is necessary, not a proof of native ownership or lifetime.
    static <B> B readCheckedRoomBox(int entity, int instance,
            java.util.function.IntFunction<B> getter) {
        if (instance == 0) {
            throw new IllegalStateException("Missing Room renderable instance: " + entity);
        }
        B box = getter.apply(instance);
        if (box == null) {
            throw new IllegalStateException("Missing Room local Box: " + entity);
        }
        return box;
    }

    static void requireRoomLocalBounds(int entity, float[] center, float[] extent) {
        if (center == null || extent == null || center.length != 3 || extent.length != 3) {
            throw new IllegalStateException("Malformed Room local Box: " + entity);
        }
        for (int axis = 0; axis < 3; axis++) {
            if (!Float.isFinite(center[axis]) || !Float.isFinite(extent[axis])
                    || extent[axis] < 0f) {
                throw new IllegalStateException("Invalid Room local Box: " + entity + " axis=" + axis);
            }
        }
    }

    static CleanupReport floorBindingFailure(Throwable floorError,
            java.util.function.Consumer<Throwable> diagnose) {
        CleanupReport report = new CleanupReport(floorError);
        report.attempt("ROOM-145", false, () -> diagnose.accept(floorError));
        return report;
    }

    static boolean recoverCachedRoom(CleanupReport report, Runnable invalidate,
            Runnable cleanup, Runnable quarantine, Runnable diagnoseCleanup,
            Runnable diagnosePrimary) {
        return recoverFailedRoom(report, "cached cleanup", invalidate, cleanup,
                quarantine, diagnoseCleanup, diagnosePrimary);
    }

    static boolean recoverFailedRoom(CleanupReport report, String cleanupStep,
            Runnable invalidate, Runnable cleanup, Runnable quarantine,
            Runnable diagnoseCleanup, Runnable diagnosePrimary) {
        invalidate.run();
        report.attempt(cleanupStep, true, cleanup);
        if (report.uncertain) {
            quarantine.run();
            report.attempt("ROOM-198", false, diagnoseCleanup);
        }
        report.attempt("ROOM-199", false, diagnosePrimary);
        return false;
    }

    // Both lists are owned by this import. The same Java asset can appear in both
    // during the handoff to roomAssets. Do not destroy that reference twice.
    static <A> ArrayList<A> collectCleanupAssets(List<A> published, List<A> pending) {
        ArrayList<A> result = new ArrayList<>(published.size() + pending.size());
        java.util.IdentityHashMap<A, Boolean> seen = new java.util.IdentityHashMap<>();
        for (List<A> source : java.util.Arrays.asList(published, pending)) {
            for (A asset : source) {
                if (seen.put(asset, Boolean.TRUE) == null) result.add(asset);
            }
        }
        return result;
    }

    // A failed membership query, detach or destroy leaves potentially dependent
    // assets unresolved. Do not blindly destroy this or later assets.
    static <A> void cleanupRoomAssets(CleanupReport report, List<A> assets,
            java.util.function.Function<A, int[]> membership,
            java.util.function.IntConsumer detach, java.util.function.Consumer<A> destroy) {
        for (A asset : assets) {
            int[] entities;
            try {
                entities = membership.apply(asset);
                if (entities == null) throw new IllegalStateException("Unknown Room asset membership");
            } catch (Throwable error) {
                report.record("asset membership", error, true);
                break;
            }
            boolean detached = true;
            for (int entity : entities) {
                if (!report.attempt("asset detach " + entity, true, () -> detach.accept(entity))) {
                    detached = false;
                }
            }
            if (!detached) break;
            if (!report.attempt("asset destroy", true, () -> destroy.accept(asset))) break;
        }
    }

    static final class SeatAnchor {
        final float centerX;
        final float centerY;
        final float centerZ;
        final float normalX;
        final float normalY;
        final float normalZ;
        final float forwardX;
        final float forwardY;
        final float forwardZ;
        final float width;
        final float depth;
        final float floorY;
        final float backrestX;
        final float backrestY;
        final float backrestZ;
        final int roomRootEntity;

        SeatAnchor(float centerX, float centerY, float centerZ,
                   float normalX, float normalY, float normalZ,
                   float forwardX, float forwardY, float forwardZ,
                   float width, float depth, float floorY,
                   float backrestX, float backrestY, float backrestZ,
                   int roomRootEntity) {
            this.centerX = centerX;
            this.centerY = centerY;
            this.centerZ = centerZ;
            this.normalX = normalX;
            this.normalY = normalY;
            this.normalZ = normalZ;
            this.forwardX = forwardX;
            this.forwardY = forwardY;
            this.forwardZ = forwardZ;
            this.width = width;
            this.depth = depth;
            this.floorY = floorY;
            this.backrestX = backrestX;
            this.backrestY = backrestY;
            this.backrestZ = backrestZ;
            this.roomRootEntity = roomRootEntity;
        }

        String diagnosticSummary() {
            return "seat=" + centerX + "," + centerY + "," + centerZ
                    + " size=" + width + "x" + depth
                    + " floorY=" + floorY
                    + " root=" + roomRootEntity;
        }
    }

    private CelineRoomEnvironmentV80() {}

    /**
     * Explicit DEBUG-only, synchronous proof bracket for an unobstructed
     * overhead image. BUILD/Proof owns the caller, camera and native capture.
     * Only the real source ceiling renderable is transiently removed here:
     * every furniture world matrix and the actual 4.40 x 4.20 x 2.65m shell
     * must pass the normal cached guards both before and after the callback.
     *
     * A callback must encompass the actual frame/capture transaction. This
     * method does not enable a permanent ceiling-off state, bypass shell
     * verification, or claim that any Android pixels have been measured.
     */
    static void withNativeS25CeilingHiddenForDiagnosticTopview(
            Celine3DView view, Runnable synchronousFrameAndCapture) {
        if (view == null || synchronousFrameAndCapture == null
                || !view.isFilamentOwnerThread()) {
            throw new IllegalStateException("S25 diagnostic topview requires Filament owner and frame");
        }
        if ((view.getContext().getApplicationInfo().flags
                & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            throw new IllegalStateException("S25 diagnostic ceiling removal forbidden outside DEBUG");
        }
        State state;
        synchronized (STATES) { state = STATES.get(view); }
        if (state == null || !state.isBuilt() || state.roomShellAsset == null) {
            throw new IllegalStateException("S25 diagnostic topview requires the fully built Room");
        }
        state.verifyCachedS25WorldMatrices();
        int ceiling = state.roomShellAsset.getFirstEntityByName("room_shell_ceiling");
        if (ceiling == 0 || !state.engine.getRenderableManager().hasComponent(ceiling)
                || !state.scene.hasEntity(ceiling)) {
            throw new IllegalStateException("Real S25 ceiling absent before diagnostic topview");
        }
        CelineRoomProofCeilingScopeV80.runPreservingFailure(() -> {
            CelineRoomProofCeilingScopeV80.run(
                    new CelineRoomProofCeilingScopeV80.CeilingScene() {
                        @Override public boolean isAttached() {
                            return state.scene.hasEntity(ceiling);
                        }
                        @Override public void detach() {
                            state.scene.removeEntity(ceiling);
                        }
                        @Override public void restore() {
                            state.scene.addEntity(ceiling);
                        }
                    }, synchronousFrameAndCapture);
        }, () -> {
            // A failed roof restore/post-frame matrix or shell check must
            // invalidate this Room immediately. Otherwise isActive() could
            // remain true and suppress the fallback Canvas while roofless.
            CelineRoomProofCeilingScopeV80.verifyOrFailClosed(
                    state::verifyCachedS25WorldMatrices,
                    () -> {
                        try { state.destroyRoom(); }
                        finally {
                            // The GLB teardown runs on the Filament owner;
                            // invalidate the sibling Canvas only on UI thread.
                            view.post(() -> {
                                android.view.ViewParent parent = view.getParent();
                                if (!(parent instanceof android.view.ViewGroup)) return;
                                android.view.ViewGroup group =
                                        (android.view.ViewGroup) parent;
                                for (int i = 0; i < group.getChildCount(); i++) {
                                    android.view.View child = group.getChildAt(i);
                                    if (child instanceof CelineRoomBackdropView) {
                                        child.invalidate();
                                    }
                                }
                            });
                        }
                    });
        });
        Celine3DDiagnostics.record(state.context, "ROOM-S25-DIAG-CEILING",
                "Synchronous DEBUG topview bracket completed; original ceiling restored",
                "ceilingRestored=true 13FurnitureUnchanged=true"
                        + " AndroidPixels=UNVERIFIED G2.3=PAUSED");
    }

    // State construction stays serialized; failure diagnostics must not hold
    // the same monitor that Canvas uses for its current Room lookup.
    static <K, S> S getOrCreateRoomState(Map<K, S> states, K key,
            java.util.concurrent.Callable<S> factory,
            java.util.function.Consumer<CleanupReport> diagnose) {
        Throwable failure;
        synchronized (states) {
            S state = states.get(key);
            if (state != null) return state;
            try {
                state = factory.call();
                states.put(key, state);
                return state;
            } catch (Throwable error) {
                failure = error;
            }
        }
        CleanupReport report = new CleanupReport(failure);
        report.attempt("ROOM-199", false, () -> diagnose.accept(report));
        return null;
    }

    // Both Room activation entry points are synchronous on the Filament owner.
    // Never queue a second import without the Backdrop request/attachment guard.
    static boolean runOwnerRoomEntry(boolean owner, java.util.function.BooleanSupplier activation) {
        return owner && activation.getAsBoolean();
    }

    static boolean ensure(Context context, Celine3DView view) {
        if (context == null || view == null) return false;
        return runOwnerRoomEntry(view.isFilamentOwnerThread(),
                () -> ensureOnOwner(context, view));
    }

    private static boolean ensureOnOwner(Context context, Celine3DView view) {
        State state = getOrCreateRoomState(STATES, view,
                () -> new State(context.getApplicationContext(), view),
                report -> Celine3DDiagnostics.error(context, "ROOM-199",
                        "Filament-Raum Initialisierung FEHLER", report.primary));
        return state != null && state.ensureBuilt();
    }

    static void release(Celine3DView view) {
        if (view == null) return;
        // Detach may arrive from both the backdrop and avatar. This serial
        // cleanup is idempotent and runs after any already-queued room import.
        view.dispatchFilamentWork(() -> {
            State state;
            synchronized (STATES) { state = STATES.remove(view); }
            if (state != null) state.destroyRoom();
        });
    }

    static boolean isActive(Celine3DView view) {
        if (view == null) return false;
        synchronized (STATES) {
            State state = STATES.get(view);
            return state != null && state.isBuilt();
        }
    }

    static SeatAnchor getSeatAnchor(Celine3DView view) {
        if (view == null) return null;
        synchronized (STATES) {
            State state = STATES.get(view);
            return state == null ? null : state.seatAnchor;
        }
    }

    static CelineRoomWorldContractV80 getWorldContract(Celine3DView view) {
        if (view == null) return null;
        synchronized (STATES) {
            State state = STATES.get(view);
            return state == null ? null : state.worldContract;
        }
    }

    static CelineRoomWorldContractV80.Anchor getWorldAnchor(
            Celine3DView view, String anchorId) {
        CelineRoomWorldContractV80 contract = getWorldContract(view);
        return contract == null ? null : contract.anchor(anchorId);
    }

    /**
     * 9R.5 Lamp owns one real localized Filament focused spot light, not an emissive-material fake.
     * The app exposes only one active room, so a bounded Lamp interaction may toggle the currently
     * built room state without taking transform ownership from CelineProductionPresenceV80.
     */
    static boolean toggleActiveFloorLamp() {
        State target = null;
        synchronized (STATES) {
            for (State state : STATES.values()) {
                if (state != null && state.isBuilt()) { target = state; break; }
            }
        }
        if (target == null) return false;
        final State active = target;
        // A successful enqueue is an accepted interaction, not proof of a
        // synchronous GPU effect; the light JNI always runs on Engine owner.
        active.view.dispatchFilamentWork(() -> {
            synchronized (STATES) {
                if (STATES.get(active.view) != active) return;
            }
            active.toggleFloorLamp();
        });
        return true;
    }

    private static final class State {
        final Context context;
        final Celine3DView view;
        final Engine engine;
        final Scene scene;
        final TransformManager transforms;
        final AssetLoader assetLoader;
        final ResourceLoader resourceLoader;

        final ArrayList<FilamentAsset> roomAssets = new ArrayList<>();
        FilamentAsset roomShellAsset;
        volatile SeatAnchor seatAnchor;
        volatile CelineRoomWorldContractV80 worldContract;
        int recoveryRoomKeyLightEntity;
        int warmFloorFillLightEntity;
        int floorLampLightEntity;
        boolean floorLampLightEnabled;
        boolean failureLogged;
        private boolean cleanupUncertain;
        private CleanupReport lastCleanupReport;
        // Read by Android Canvas/UI while gltfio imports run on the Filament owner.
        // Do not lock a multi-second native ResourceLoader transaction from onDraw.
        // Publish true only after the entire Room (including lights/materials) is ready.
        private volatile boolean roomBuilt;
        // Exact post-build Filament world matrices, never a replacement for the
        // pinned S25 JSON. A cached READY must retain all 13 original transforms
        // as well as Scene membership after HOME/CALL reactivation.
        private final Map<Integer, float[]> builtS25RootWorlds = new LinkedHashMap<>();
        private final Map<Integer, float[]> builtS25MeshWorlds = new LinkedHashMap<>();

        State(Context context, Celine3DView view) throws Exception {
            this.context = context;
            this.view = view;
            engine = (Engine) field(view, "engine");
            scene = (Scene) field(view, "scene");
            transforms = engine.getTransformManager();
            assetLoader = (AssetLoader) field(view, "assetLoader");
            resourceLoader = (ResourceLoader) field(view, "resourceLoader");
        }

        boolean isBuilt() {
            return roomBuilt;
        }

        // Called ONLY on the Filament owner by ensureBuilt(). Scene membership
        // alone cannot detect a relocated or rescaled yet still attached GLB.
        // On cached activation compare every root and descendant mesh against
        // the canonical targets verified during the original import, not rebased observations.
        // Fail closed; do not rewrite a user's transform to silence the error.
        private void verifyCachedS25WorldMatrices() {
            if (builtS25RootWorlds.size() != S25_IDS.length
                    || builtS25MeshWorlds.size() < S25_IDS.length) {
                throw new IllegalStateException("Incomplete S25 cached 13/13 matrix snapshot");
            }
            RenderableManager renderables = engine.getRenderableManager();
            float maxRootDelta = 0f;
            float maxMeshDelta = 0f;
            for (Map.Entry<Integer, float[]> entry : builtS25RootWorlds.entrySet()) {
                int instance = transforms.getInstance(entry.getKey());
                if (instance == 0) {
                    throw new IllegalStateException("Missing cached S25 furniture root " + entry.getKey());
                }
                float[] actual = transforms.getWorldTransform(instance, new float[16]);
                float[] expected = entry.getValue();
                for (int i = 0; i < 16; i++) {
                    if (!Float.isFinite(actual[i]) || !Float.isFinite(expected[i])) {
                        throw new IllegalStateException("Nonfinite cached S25 furniture root");
                    }
                    maxRootDelta = Math.max(maxRootDelta, Math.abs(actual[i] - expected[i]));
                }
            }
            for (Map.Entry<Integer, float[]> entry : builtS25MeshWorlds.entrySet()) {
                int entity = entry.getKey();
                int instance = transforms.getInstance(entity);
                if (instance == 0 || !scene.hasEntity(entity)
                        || !renderables.hasComponent(entity)) {
                    throw new IllegalStateException("Missing cached S25 furniture mesh " + entity);
                }
                float[] actual = transforms.getWorldTransform(instance, new float[16]);
                float[] expected = entry.getValue();
                for (int i = 0; i < 16; i++) {
                    if (!Float.isFinite(actual[i]) || !Float.isFinite(expected[i])) {
                        throw new IllegalStateException("Nonfinite cached S25 furniture mesh");
                    }
                    maxMeshDelta = Math.max(maxMeshDelta, Math.abs(actual[i] - expected[i]));
                }
            }
            if (maxRootDelta > 0.0001f || maxMeshDelta > 0.0001f) {
                throw new IllegalStateException("Cached S25 furniture matrix drift; root="
                        + maxRootDelta + " mesh=" + maxMeshDelta);
            }
            // A cached 13/13 furniture PASS alone is insufficient: HOME/CALL
            // may detach or displace the genuine floor, ceiling, walls or
            // window while leaving all furniture world matrices unchanged.
            // Reuse the original native shell geometry/Scene guard. Never
            // reapply or auto-adjust the user's furniture transforms.
            if (roomShellAsset == null) {
                throw new IllegalStateException("Missing cached S25 native shell");
            }
            int hiddenFrontWall = roomShellAsset.getFirstEntityByName("room_shell_front");
            if (hiddenFrontWall == 0) {
                throw new IllegalStateException("Missing cached S25 front-wall anchor");
            }
            verifyNativeS25ShellAfterAttach(roomShellAsset, hiddenFrontWall);
            Celine3DDiagnostics.record(context, "ROOM-S25-CACHED-13",
                    "Reactivated 13 source GLB furniture transforms verified",
                    "rootCount=" + builtS25RootWorlds.size()
                            + " meshCount=" + builtS25MeshWorlds.size()
                            + " maxRootDelta=" + maxRootDelta
                            + " maxMeshDelta=" + maxMeshDelta
                            + " visual=UNVERIFIED G2.3=PAUSED");
        }

        synchronized boolean ensureBuilt() {
            if (hasUncertainRoomCleanup(engine)) {
                roomBuilt = false;
                return false;
            }
            if (isBuilt()) {
                try {
                    verifyCachedS25WorldMatrices();
                    return true;
                } catch (Throwable cachedError) {
                    roomBuilt = false;
                    CleanupReport report = new CleanupReport(cachedError);
                    lastCleanupReport = report;
                    return recoverCachedRoom(report, () -> roomBuilt = false,
                            () -> destroyRoom(report), this::quarantineRoomCleanup,
                            () -> Celine3DDiagnostics.error(context, "ROOM-198",
                                    "S25 cached room cleanup after transform drift failed",
                                    report.firstCleanupFailure),
                            () -> Celine3DDiagnostics.error(context, "ROOM-199",
                                    "S25 cached shell or furniture changed after original import; Canvas fallback",
                                    cachedError));
                }
            }
            ArrayList<FilamentAsset> candidates = new ArrayList<>(ROOM_PATHS.length);
            CleanupReport floorReport = null;
            CleanupReport layoutReadReport = new CleanupReport(null);
            CleanupReport glbReadReport = new CleanupReport(null);
            try {
                CelineRoomWorldContractV80 contract = CelineRoomWorldContractV80.load(context);
                Map<String, JSONObject> exactLayout = readExactS25Layout(layoutReadReport);
                int exactApplied = 0;
                int verifiedFurnitureMeshNodes = 0;
                // Canonical world targets computed from the authored wrapper and original GLB nodes.
                Map<Integer, float[]> expectedS25Roots = new LinkedHashMap<>();
                Map<Integer, float[]> expectedS25Meshes = new LinkedHashMap<>();
                Map<Integer, String> expectedS25RootIds = new LinkedHashMap<>();
                Map<Integer, String> expectedS25MeshIds = new LinkedHashMap<>();
                FilamentAsset shell = null;
                int renderables = 0;
                for (int partitionIndex = 0; partitionIndex < ROOM_PATHS.length; partitionIndex++) {
                    final String roomPath = ROOM_PATHS[partitionIndex];
                    String authoredId = partitionIndex == 0 ? "room_shell" : S25_IDS[partitionIndex - 1];
                    ByteBuffer source = readAsset(context, partitionIndex, roomPath, authoredId, glbReadReport);
                    FilamentAsset part = assetLoader.createAsset(source);
                    if (part == null) {
                        throw new IllegalStateException("gltfio konnte Raum-Partition nicht laden: " + roomPath);
                    }
                    // Track ownership immediately, including failures before resource load completes.
                    candidates.add(part);
                    resourceLoader.loadResources(part);
                    part.releaseSourceData();
                    int partRenderables = countRenderables(part);
                    if (partRenderables <= 0) {
                        throw new IllegalStateException("Raum-Partition ohne Renderables: " + roomPath);
                    }
                    if (partitionIndex == 0) {
                        // Native S25 shell and 13 furniture GLBs share the
                        // floor-centered XYZ frame. No legacy 180-degree yaw or
                        // WorldContract offset is allowed on the shell alone.
                        verifyNativeS25ShellFrame(part);
                    } else {
                        verifiedFurnitureMeshNodes += applyExactS25Furniture(
                                part, authoredId, exactLayout.get(authoredId),
                                expectedS25Roots, expectedS25Meshes, expectedS25RootIds,
                                expectedS25MeshIds);
                        exactApplied++;
                    }
                    // Preserve original S25 GLB material/UV/texture without image-derived tint.
                    renderables += partRenderables;
                    if (ROOM_SHELL_PATH.equals(roomPath)) shell = part;
                }
                if (shell == null || exactApplied != 13 || verifiedFurnitureMeshNodes < 13) {
                    throw new IllegalStateException("S25 layout requires shell plus exactly 13 GLB instances: " + exactApplied);
                }
                validateWorldEntities(candidates, contract);

                for (FilamentAsset part : candidates) scene.addEntities(part.getEntities());
                int frontWallEntity = shell.getFirstEntityByName("room_shell_front");
                // Removing an empty GLB anchor is not equivalent to hiding a
                // wall renderable: its mesh children could remain in the Scene.
                // The original source uses a directly renderable front-wall node.
                // Fail closed if that invariant is no longer true; never hide
                // arbitrary descendants or alter the authored shell geometry.
                if (frontWallEntity == 0 || !scene.hasEntity(frontWallEntity)
                        || !engine.getRenderableManager().hasComponent(frontWallEntity)) {
                    throw new IllegalStateException("S25 front-wall renderable not attached");
                }
                // The final CALL scene explicitly hides its front wall. Measure
                // the scene *after* that removal, not a pre-removal shell that
                // would incorrectly count a hidden wall as a visible renderable.
                scene.removeEntity(frontWallEntity);
                verifyNativeS25ShellAfterAttach(shell, frontWallEntity);
                // Verify the same thirteen authored GLB hierarchies after Scene attachment.
                // A pre-attachment root readback alone must not count as running scene proof.
                verifyS25WorldNodesAfterAttach(expectedS25Roots, expectedS25Meshes,
                        exactApplied, verifiedFurnitureMeshNodes);
                roomAssets.addAll(candidates);
                candidates.clear();
                roomShellAsset = shell;
                worldContract = contract;
                // Historical seat geometry lies outside the authored S25 room bounds.
                // Fail closed until S25 GLB chair/bed contact is calibrated and proved.
                // Do not derive a seat position from the reference photo or legacy offsets.
                seatAnchor = null;
                configureRoomLightChannels();
                createRecoveryRoomKeyLight();
                createWarmFloorFillLight();
                createFloorLampLight();
                // Real-source shell's top-face UVs are meter-remapped; keep furniture/walls as-is.
                // Texture failure is reported, never misrepresented as floor visual acceptance.
                try {
                    CelineRoomSurfaceTextureV80.applyFloor(view, shell, engine);
                } catch (Throwable floorError) {
                    roomBuilt = false;
                    // A partial material mutation may already have occurred.
                    // Preserve the original failure and any diagnostic failure
                    // in the same report used by the outer import cleanup.
                    floorReport = floorBindingFailure(floorError,
                            failure -> Celine3DDiagnostics.error(context, "ROOM-145",
                                    "Holzboden-Bindung FEHLER; Room nicht READY", failure));
                    throw floorError;
                }
                // S25 scene is the shell plus thirteen user-authored furniture GLBs:
                // reject reference-photo artwork, extra laptop and candle geometry.
                Celine3DDiagnostics.record(context, "ROOM-100",
                        "Source-PBR Filament-Raum aktiv",
                        "partitions=" + roomAssets.size() + " renderables=" + renderables
                                + " strategy=4M_partitioned_source_fidelity");
                Celine3DDiagnostics.record(context, "ROOM-105",
                        "4R Weltvertrag aktiv", contract.diagnosticSummary());
                Celine3DDiagnostics.record(context, "ROOM-110",
                        "S25 Sitzkontakt nicht freigegeben",
                        "seatAnchor=null legacySeatOutsideS25=true contactGeometry=UNVERIFIED");
                Celine3DDiagnostics.record(context, "ROOM-116",
                        "Recovery-Geometrie aktiv",
                        "sourceGlbsImmutable=true roomPartitions14=true authoredFurnitureInstances13=true extraReferenceGeometry=false furnitureOrientationOverride=false furnitureSharedRootYawDeg=0 shellNativeS25Frame=true sharedWorldContractS25Dimensions=true contactCalibrated=false frontWallHidden=true originalDrapeMaterial=true sharedCelineKeyMutated=false roomLightChannel=1 neutralKeyIntensity="
                                + ROOM_RECOVERY_NEUTRAL_KEY_INTENSITY);
                Celine3DDiagnostics.record(context, "ROOM-120",
                        "9R.5 Lampenlicht bereit",
                        "entity=" + FLOOR_LAMP_LIGHT_ID
                                + " type=FOCUSED_SPOT enabled=false lumens="
                                + FLOOR_LAMP_LIGHT_LUMENS + " falloff="
                                + FLOOR_LAMP_LIGHT_FALLOFF_M + "m position="
                                + FLOOR_LAMP_LIGHT_X + "," + FLOOR_LAMP_LIGHT_Y + ","
                                + FLOOR_LAMP_LIGHT_Z + " direction="
                                + FLOOR_LAMP_LIGHT_DIR_X + "," + FLOOR_LAMP_LIGHT_DIR_Y + ","
                                + FLOOR_LAMP_LIGHT_DIR_Z + " coneRad="
                                + FLOOR_LAMP_SPOT_INNER_RAD + "/" + FLOOR_LAMP_SPOT_OUTER_RAD
                                + " materialEmission=false");
                // Capture machine-readable per-furniture *live* Filament world matrices
                // after resources, light channels and optional floor setup have settled.
                // This checks numerical runtime state, never Android raster appearance.
                recordReadyS25WorldMatrices(expectedS25RootIds,
                        expectedS25Roots, expectedS25Meshes, expectedS25MeshIds);
                // Publish immutable copies only after full attached-scene 13/13
                // measurement; these are used to detect later transform drift.
                builtS25RootWorlds.clear();
                for (Map.Entry<Integer, float[]> entry : expectedS25Roots.entrySet()) {
                    builtS25RootWorlds.put(entry.getKey(), entry.getValue().clone());
                }
                builtS25MeshWorlds.clear();
                for (Map.Entry<Integer, float[]> entry : expectedS25Meshes.entrySet()) {
                    builtS25MeshWorlds.put(entry.getKey(), entry.getValue().clone());
                }
                failureLogged = false;
                roomBuilt = true;
                // Emit whole-scene 13/13 evidence only after scene attachment and
                // all resource/light setup succeeds; partial imports must never
                // produce a misleading completed-room diagnostic.
                Celine3DDiagnostics.record(context, "ROOM-S25-13",
                        "13/13 S25 GLB roots and descendant nodes verified after Room build",
                        "verifiedFurniture=" + exactApplied
                                + " verifiedMeshNodes=" + verifiedFurnitureMeshNodes
                                + " postAttachRootNodes=" + expectedS25Roots.size()
                                + " postAttachMeshNodes=" + expectedS25Meshes.size()
                                + " sourceSHA256=" + S25_LAYOUT_SHA256
                                + " room=4.4x4.2x2.65"
                                + " shellAndWorldContract=UNVERIFIED visual=UNVERIFIED G2.3=PAUSED");
                return true;
            } catch (Throwable error) {
                roomBuilt = false;
                CleanupReport report = floorReport != null && floorReport.primary == error
                        ? floorReport : (layoutReadReport.primary == error
                                ? layoutReadReport : (glbReadReport.primary == error
                                        ? glbReadReport : new CleanupReport(error)));
                lastCleanupReport = report;
                // Auxiliary setup happens after transfer to roomAssets. Preserve
                // the existing ownership boundary on failures before that phase.
                boolean releaseAuxiliary = !roomAssets.isEmpty() || recoveryRoomKeyLightEntity != 0
                        || warmFloorFillLightEntity != 0 || floorLampLightEntity != 0;
                return recoverFailedRoom(report, "initial cleanup", () -> roomBuilt = false,
                        () -> destroyRoom(report, candidates, releaseAuxiliary), this::quarantineRoomCleanup,
                        () -> Celine3DDiagnostics.error(context, "ROOM-198",
                                "S25 initial room cleanup failed", report.firstCleanupFailure),
                        () -> {
                            if (!failureLogged) {
                                failureLogged = true;
                                Celine3DDiagnostics.error(context, "ROOM-199",
                                        "Filament-Raum FEHLER - Canvas-Fallback bleibt aktiv", error);
                            }
                        });
            }
        }


        /**
         * Fail-closed source read. Never rewrite, clamp or normalize the S25 export.
         * The legacy yaw/scale and locked flags remain independent JSON metadata.
         */
        private Map<String, JSONObject> readExactS25Layout(CleanupReport report) throws Exception {
            byte[] raw = readExactLayoutBytes(context.getAssets().open(S25_LAYOUT_ASSET), report);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(raw);
            StringBuilder digest = new StringBuilder(64);
            for (byte b : hash) {
                digest.append(Character.forDigit((b >>> 4) & 15, 16));
                digest.append(Character.forDigit(b & 15, 16));
            }
            if (!S25_LAYOUT_SHA256.equals(digest.toString())) {
                throw new IllegalStateException("Canonical S25 source bytes changed: " + digest);
            }
            JSONObject json = new JSONObject(new String(raw, StandardCharsets.UTF_8));
            if (!"yahya-room-layout-editor/v1".equals(json.getString("schema"))) {
                throw new IllegalStateException("Unexpected S25 layout schema");
            }
            JSONObject room = json.getJSONObject("room");
            JSONObject originalRoom = json.getJSONObject("original_room_m");
            for (JSONObject dimensions : new JSONObject[] { room, originalRoom }) {
                if (dimensions.getDouble("width") != 4.4
                        || dimensions.getDouble("depth") != 4.2
                        || dimensions.getDouble("height") != 2.65) {
                    throw new IllegalStateException("S25 room shell dimensions are not 4.4x4.2x2.65m");
                }
            }
            JSONArray objects = json.getJSONArray("objects");
            if (objects.length() != S25_IDS.length) {
                throw new IllegalStateException("S25 requires exactly 13 author objects");
            }
            Map<String, JSONObject> byId = new LinkedHashMap<>();
            Set<String> expected = new HashSet<>();
            for (String id : S25_IDS) expected.add(id);
            for (int i = 0; i < objects.length(); i++) {
                JSONObject item = objects.getJSONObject(i);
                String id = item.getString("id");
                if (!expected.contains(id) || byId.put(id, item) != null) {
                    throw new IllegalStateException("Unexpected or duplicate S25 furniture ID: " + id);
                }
                requireFiniteTriple(item, "translation_m", false);
                requireFiniteTriple(item, "rotation_euler_deg", false);
                requireFiniteTriple(item, "scale_xyz", true);
                if (!Double.isFinite(item.getDouble("rotation_y_deg"))
                        || !Double.isFinite(item.getDouble("uniform_scale"))) {
                    throw new IllegalStateException("Invalid independent S25 metadata: " + id);
                }
                item.getBoolean("locked");
            }
            if (byId.size() != S25_IDS.length) {
                throw new IllegalStateException("Missing S25 furniture IDs");
            }
            return byId;
        }

        private double[] requireFiniteTriple(JSONObject object, String field, boolean positive)
                throws Exception {
            JSONArray a = object.getJSONArray(field);
            if (a.length() != 3) throw new IllegalStateException("Invalid S25 " + field);
            double[] values = new double[3];
            for (int i = 0; i < 3; i++) {
                values[i] = a.getDouble(i);
                if (!Double.isFinite(values[i]) || (positive && values[i] <= 0)) {
                    throw new IllegalStateException("Invalid S25 " + field + " axis " + i);
                }
            }
            return values;
        }

        /**
         * THREE editor: wrapper T(position)*RZ*RY*RX*S(scale_xyz);
         * GLTFLoader scene offset T(-Box3.setFromObject(model).getCenter()).
         * gltfio already owns the identical unmodified GLB hierarchy; therefore
         * set ROOT to wrapper*T(-source-bounds-center)*original-root. Never
         * apply the legacy 180deg root yaw or image-fitted drape/dresser offsets.
         */
        private int applyExactS25Furniture(FilamentAsset part, String id, JSONObject item,
                Map<Integer, float[]> expectedS25Roots,
                Map<Integer, float[]> expectedS25Meshes,
                Map<Integer, String> expectedS25RootIds,
                Map<Integer, String> expectedS25MeshIds) throws Exception {
            if (item == null) throw new IllegalStateException("Missing S25 transform " + id);
            // Verify that the *loaded partition* owns this furniture anchor, not
            // merely that the combined scene contains an anchor with this name.
            // The user id "back" intentionally maps to the GLB's "rear" anchor.
            String sourceAnchor = ("room_nightstand_back".equals(id)
                    ? "room_nightstand_rear" : id) + "__anchor";
            int anchorEntity = part.getFirstEntityByName(sourceAnchor);
            if (anchorEntity == 0 || transforms.getInstance(anchorEntity) == 0) {
                throw new IllegalStateException("Wrong or unanchored S25 GLB partition "
                        + id + " expected=" + sourceAnchor);
            }
            double[] pos = requireFiniteTriple(item, "translation_m", false);
            double[] euler = requireFiniteTriple(item, "rotation_euler_deg", false);
            double[] scale = requireFiniteTriple(item, "scale_xyz", true);
            int root = transforms.getInstance(part.getRoot());
            if (root == 0) throw new IllegalStateException("Missing GLB root: " + id);
            float[] originalRoot = transforms.getTransform(root, new float[16]);
            float[] originalRootWorld = transforms.getWorldTransform(root, new float[16]);
            float[] center = originalGeometryCenter(part);
            // Snapshot the REAL loaded GLB renderable nodes before changing their
            // common gltfio root. Root readback alone cannot prove descendant motion.
            RenderableManager meshManager = engine.getRenderableManager();
            Map<Integer, float[]> originalMeshWorlds = new LinkedHashMap<>();
            for (int entity : part.getEntities()) {
                if (!meshManager.hasComponent(entity)) continue;
                originalMeshWorlds.put(entity, readCheckedRoomMeshWorld(entity, id,
                        transforms::getInstance,
                        handle -> transforms.getWorldTransform(handle, new float[16])));
            }
            if (originalMeshWorlds.isEmpty()) {
                throw new IllegalStateException("S25 furniture GLB has no renderables: " + id);
            }
            float[] wrapper = new float[16];
            float[] target = new float[16];
            Matrix.setIdentityM(wrapper, 0);
            Matrix.translateM(wrapper, 0, (float) pos[0], (float) pos[1], (float) pos[2]);
            Matrix.rotateM(wrapper, 0, (float) euler[2], 0, 0, 1);
            Matrix.rotateM(wrapper, 0, (float) euler[1], 0, 1, 0);
            Matrix.rotateM(wrapper, 0, (float) euler[0], 1, 0, 0);
            Matrix.scaleM(wrapper, 0, (float) scale[0], (float) scale[1], (float) scale[2]);
            Matrix.translateM(wrapper, 0, -center[0], -center[1], -center[2]);
            Matrix.multiplyMM(target, 0, wrapper, 0, originalRoot, 0);
            transforms.setTransform(root, target);

            // Actual Filament root readback: measured float matrix vs serialized
            // target. The untouched JSON doubles retain exact user precision.
            float[] observed = transforms.getTransform(root, new float[16]);
            float worst = 0f;
            for (int i = 0; i < 16; i++) {
                if (!Float.isFinite(observed[i])) {
                    throw new IllegalStateException("Nonfinite Filament S25 root: " + id);
                }
                worst = Math.max(worst, Math.abs(observed[i] - target[i]));
            }
            if (worst > 0.00002f) {
                throw new IllegalStateException("Filament S25 root readback mismatch " + id
                        + " worst=" + worst);
            }
            // Independent center-to-authored-XYZ assertion on the REAL imported root:
            // observedWorld * inverse(sourceWorld) must carry the pre-imported GLB
            // geometry center to translation_m, including the exact user Y height.
            // Root-vs-expected matrix equality alone cannot prove this semantics.
            float[] inverseSourceWorld = new float[16];
            if (!Matrix.invertM(inverseSourceWorld, 0, originalRootWorld, 0)) {
                throw new IllegalStateException("Noninvertible source GLB root: " + id);
            }
            float[] observedWorld = transforms.getWorldTransform(root, new float[16]);
            float[] effectiveWorldWrapper = new float[16];
            Matrix.multiplyMM(effectiveWorldWrapper, 0, observedWorld, 0,
                    inverseSourceWorld, 0);
            float[] centeredWorld = new float[4];
            Matrix.multiplyMV(centeredWorld, 0, effectiveWorldWrapper, 0,
                    new float[] { center[0], center[1], center[2], 1f }, 0);
            float authoredXYZError = 0f;
            for (int axis = 0; axis < 3; axis++) {
                if (!Float.isFinite(centeredWorld[axis])) {
                    throw new IllegalStateException("Nonfinite GLB center readback " + id);
                }
                authoredXYZError = Math.max(authoredXYZError,
                        Math.abs(centeredWorld[axis] - (float) pos[axis]));
            }
            if (!Float.isFinite(centeredWorld[3])
                    || Math.abs(centeredWorld[3] - 1f) > 0.0002f
                    || authoredXYZError > 0.0002f) {
                throw new IllegalStateException("S25 real GLB center XYZ/height mismatch "
                        + id + " deltaMeters=" + authoredXYZError);
            }
            if (expectedS25Roots.put(part.getRoot(),
                    expectedRoomWorld(wrapper, originalRootWorld)) != null) {
                throw new IllegalStateException("Duplicate Filament furniture root entity: " + id);
            }
            if (expectedS25RootIds.put(part.getRoot(), id) != null) {
                throw new IllegalStateException("Duplicate authored S25 root identity: " + id);
            }
            // With the unmodified GLB hierarchy, each descendant must move as
            // authoredWrapper * originalWorld. Detect lost/doubled node transforms,
            // not just a successfully written but visually unused root matrix.
            float meshWorst = 0f;
            for (Map.Entry<Integer, float[]> mesh : originalMeshWorlds.entrySet()) {
                float[] observedMeshWorld = readCheckedRoomMeshWorld(mesh.getKey(), id,
                        transforms::getInstance,
                        handle -> transforms.getWorldTransform(handle, new float[16]));
                float[] expectedMeshWorld = expectedRoomWorld(wrapper, mesh.getValue());
                for (int axis = 0; axis < 16; axis++) {
                    if (!Float.isFinite(observedMeshWorld[axis])
                            || !Float.isFinite(expectedMeshWorld[axis])) {
                        throw new IllegalStateException("Nonfinite S25 GLB node matrix: " + id);
                    }
                    meshWorst = Math.max(meshWorst,
                            Math.abs(observedMeshWorld[axis] - expectedMeshWorld[axis]));
                }
                if (expectedS25Meshes.put(mesh.getKey(), expectedMeshWorld) != null
                        || expectedS25MeshIds.put(mesh.getKey(), id) != null) {
                    throw new IllegalStateException("Duplicate S25 renderable entity: " + id);
                }
            }
            if (meshWorst > 0.0001f) {
                throw new IllegalStateException("S25 GLB node world readback mismatch " + id
                        + " worst=" + meshWorst);
            }
            Celine3DDiagnostics.record(context, "ROOM-S25-READBACK",
                    "Verified authored furniture root and " + originalMeshWorlds.size()
                            + " GLB renderable nodes " + id,
                    "translation_m=" + pos[0] + "," + pos[1] + "," + pos[2]
                            + " euler_xyz_deg=" + euler[0] + "," + euler[1] + "," + euler[2]
                            + " scale_xyz=" + scale[0] + "," + scale[1] + "," + scale[2]
                            + " rotation_y_deg_legacy=" + item.getDouble("rotation_y_deg")
                            + " uniform_scale_legacy=" + item.getDouble("uniform_scale")
                            + " locked=" + item.getBoolean("locked")
                            + " originalCenter=" + center[0] + "," + center[1] + "," + center[2]
                            + " rootMatrixMaxError=" + worst
                            + " authoredXYZCenterErrorMeters=" + authoredXYZError
                            + " meshWorldMatrixMaxError=" + meshWorst
                            + " meshNodesChecked=" + originalMeshWorlds.size());
            return originalMeshWorlds.size();
        }

        /**
         * The first 13/13 checks run while gltfio assets are imported. Re-read the
         * actual loaded root and renderable world matrices AFTER Scene.addEntities,
         * without reapplying any transform or modifying the user's JSON values.
         * This is structural proof only, not evidence of a visible Android frame.
         */
        private void verifyS25WorldNodesAfterAttach(
                Map<Integer, float[]> rootWorlds, Map<Integer, float[]> meshWorlds,
                int expectedFurniture, int expectedMeshNodes) {
            if (rootWorlds.size() != expectedFurniture || expectedFurniture != S25_IDS.length
                    || meshWorlds.size() != expectedMeshNodes || expectedMeshNodes < S25_IDS.length) {
                throw new IllegalStateException("Incomplete post-attach S25 scene readback");
            }
            // World matrices alone can be valid even for a renderable absent from
            // the actual Filament Scene. Verify genuine post-attachment membership.
            RenderableManager sceneRenderables = engine.getRenderableManager();
            for (Integer meshEntity : meshWorlds.keySet()) {
                if (!scene.hasEntity(meshEntity)
                        || !sceneRenderables.hasComponent(meshEntity)) {
                    throw new IllegalStateException(
                            "S25 furniture mesh missing from Filament Scene: " + meshEntity);
                }
            }
            Map<Integer, float[]> all = new LinkedHashMap<>(rootWorlds);
            for (Map.Entry<Integer, float[]> node : meshWorlds.entrySet()) {
                if (all.put(node.getKey(), node.getValue()) != null) {
                    throw new IllegalStateException("S25 root/renderable entity collision");
                }
            }
            float worst = 0f;
            for (Map.Entry<Integer, float[]> node : all.entrySet()) {
                int instance = transforms.getInstance(node.getKey());
                if (instance == 0) {
                    throw new IllegalStateException("Detached S25 scene node " + node.getKey());
                }
                float[] actual = transforms.getWorldTransform(instance, new float[16]);
                worst = Math.max(worst, roomWorldMatrixDelta(actual, node.getValue()));
            }
            if (worst > 0.0001f) {
                throw new IllegalStateException("S25 post-attach node movement mismatch: " + worst);
            }
            Celine3DDiagnostics.record(context, "ROOM-S25-ATTACH",
                    "13/13 GLB scene roots and real descendant renderables unchanged after Scene.addEntities",
                    "rootNodes=" + rootWorlds.size() + " meshNodes=" + meshWorlds.size()
                            + " maxMatrixError=" + worst
                            + " AndroidVisibleFrame=UNVERIFIED shell=UNVERIFIED");
        }

        /**
         * Last-stage numerical proof source: actual Filament matrices when the whole
         * 13-furniture Room is ready, not just authored JSON or pre-attach nodes.
         * All descendants must still be live Scene renderables. This intentionally
         * does NOT classify a visible Android frame as PASS.
         */
        private void recordReadyS25WorldMatrices(
                Map<Integer, String> rootIds, Map<Integer, float[]> originalRoots,
                Map<Integer, float[]> originalMeshes, Map<Integer, String> meshIds) {
            if (rootIds.size() != S25_IDS.length || originalRoots.size() != S25_IDS.length
                    || originalMeshes.size() < S25_IDS.length
                    || meshIds.size() != originalMeshes.size()) {
                throw new IllegalStateException("S25 ready-scene numeric proof incomplete");
            }
            float rootWorst = 0f;
            float meshWorst = 0f;
            Map<String, float[]> liveRoots = new LinkedHashMap<>();
            for (Map.Entry<Integer, String> entry : rootIds.entrySet()) {
                int instance = transforms.getInstance(entry.getKey());
                float[] expected = originalRoots.get(entry.getKey());
                if (instance == 0 || expected == null) {
                    throw new IllegalStateException("Missing ready S25 root " + entry.getValue());
                }
                float[] actual = transforms.getWorldTransform(instance, new float[16]);
                for (int axis = 0; axis < 16; axis++) {
                    if (!Float.isFinite(actual[axis]) || !Float.isFinite(expected[axis])) {
                        throw new IllegalStateException("Nonfinite ready S25 root " + entry.getValue());
                    }
                    rootWorst = Math.max(rootWorst, Math.abs(actual[axis] - expected[axis]));
                }
                if (liveRoots.put(entry.getValue(), actual) != null) {
                    throw new IllegalStateException("Duplicate ready S25 ID " + entry.getValue());
                }
            }
            RenderableManager renderables = engine.getRenderableManager();
            Map<Integer, float[]> liveMeshes = new LinkedHashMap<>();
            // The sixteen matrix floats alone do not reveal whether the real
            // GLB geometry is on-screen or beyond the authored room shell.
            // Aggregate the native renderable AABBs per original user furniture ID;
            // NEVER clamp, move, rescale or infer user placement from these bounds.
            Map<String, float[]> perFurnitureWorldBounds = new LinkedHashMap<>();
            for (String id : S25_IDS) {
                perFurnitureWorldBounds.put(id, new float[] {
                        Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                        Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY
                });
            }
            for (Map.Entry<Integer, float[]> entry : originalMeshes.entrySet()) {
                int entity = entry.getKey();
                if (!liveRoots.containsKey(meshIds.get(entity))) {
                    throw new IllegalStateException("Unowned ready S25 mesh " + entity);
                }
                int instance = transforms.getInstance(entity);
                if (instance == 0 || !scene.hasEntity(entity)
                        || !renderables.hasComponent(entity)) {
                    throw new IllegalStateException("Missing ready S25 renderable " + entity);
                }
                float[] actual = transforms.getWorldTransform(instance, new float[16]);
                float[] expected = entry.getValue();
                for (int axis = 0; axis < 16; axis++) {
                    if (!Float.isFinite(actual[axis]) || !Float.isFinite(expected[axis])) {
                        throw new IllegalStateException("Nonfinite ready S25 mesh " + entity);
                    }
                    meshWorst = Math.max(meshWorst, Math.abs(actual[axis] - expected[axis]));
                }
                liveMeshes.put(entity, actual);
                // Filament's Box is mesh-local; transform all eight corners by
                // this *observed* post-attachment GLB mesh world matrix.
                Box box = readCheckedRoomBox(entity, renderables.getInstance(entity),
                        handle -> renderables.getAxisAlignedBoundingBox(handle, new Box()));
                float[] center = box.getCenter();
                float[] extent = box.getHalfExtent();
                requireRoomLocalBounds(entity, center, extent);
                float[] furnitureBounds = perFurnitureWorldBounds.get(meshIds.get(entity));
                for (int corner = 0; corner < 8; corner++) {
                    float x = center[0] + ((corner & 1) == 0 ? -extent[0] : extent[0]);
                    float y = center[1] + ((corner & 2) == 0 ? -extent[1] : extent[1]);
                    float z = center[2] + ((corner & 4) == 0 ? -extent[2] : extent[2]);
                    float[] world = {
                            actual[0] * x + actual[4] * y + actual[8] * z + actual[12],
                            actual[1] * x + actual[5] * y + actual[9] * z + actual[13],
                            actual[2] * x + actual[6] * y + actual[10] * z + actual[14]
                    };
                    for (int axis = 0; axis < 3; axis++) {
                        if (!Float.isFinite(world[axis])) {
                            throw new IllegalStateException("Nonfinite ready S25 geometry bounds "
                                    + meshIds.get(entity));
                        }
                        furnitureBounds[axis] = Math.min(furnitureBounds[axis], world[axis]);
                        furnitureBounds[axis + 3] = Math.max(furnitureBounds[axis + 3], world[axis]);
                    }
                }
            }
            if (rootWorst > 0.0001f || meshWorst > 0.0001f) {
                throw new IllegalStateException("S25 ready-scene transform drift roots="
                        + rootWorst + " meshes=" + meshWorst);
            }
            // Emit thirteen computed 3D geometry envelopes, not guesswork from
            // the original anchor XYZ. Bounds beyond the room remain legitimate
            // user-authored input, never grounds for an automatic placement fix.
            for (Map.Entry<String, float[]> entry : perFurnitureWorldBounds.entrySet()) {
                float[] bounds = entry.getValue();
                int nonDegenerateAxes = 0;
                for (int axis = 0; axis < 3; axis++) {
                    float span = bounds[axis + 3] - bounds[axis];
                    if (!Float.isFinite(bounds[axis])
                            || !Float.isFinite(bounds[axis + 3])
                            || !Float.isFinite(span) || span < 0f) {
                        throw new IllegalStateException(
                                "Missing actual S25 geometry AABB " + entry.getKey());
                    }
                    // A valid flat rug or drape can have zero thickness on ONE axis;
                    // a point or line is not drawable furniture geometry. Reject
                    // collapsed GLB renderables without adjusting authored XYZ/scale.
                    if (span > 0.001f) nonDegenerateAxes++;
                }
                if (nonDegenerateAxes < 2) {
                    throw new IllegalStateException(
                            "Degenerate attached S25 furniture geometry " + entry.getKey());
                }
                Celine3DDiagnostics.record(context, "ROOM-S25-READY-BOUNDS",
                        "Ready actual GLB geometry envelope " + entry.getKey(),
                        "id=" + entry.getKey()
                                + " worldMinXYZ=" + bounds[0] + "," + bounds[1] + "," + bounds[2]
                                + " worldMaxXYZ=" + bounds[3] + "," + bounds[4] + "," + bounds[5]
                                + " userPositionsUnchanged=true AndroidFrame=UNVERIFIED");
            }
            // Emit a separately keyed 16-float row for every real attached GLB root.
            // Build/Proof owner can compare these with the canonical authored XYZ,
            // Euler and scale while capturing actual Android/emulator frames.
            for (Map.Entry<String, float[]> entry : liveRoots.entrySet()) {
                StringBuilder csv = new StringBuilder(240);
                for (float value : entry.getValue()) {
                    if (csv.length() != 0) csv.append(',');
                    csv.append(value);
                }
                Celine3DDiagnostics.record(context, "ROOM-S25-READY-MATRIX",
                        "Ready Filament root readback " + entry.getKey(),
                        "id=" + entry.getKey() + " matrix16=" + csv
                                + " runtimeScene=true AndroidFrame=UNVERIFIED");
            }
            // Preserve each real mesh's furniture identity in the final numeric readback.
            // This is GLB geometry-node state, not a visual pass or authored-value rewrite.
            for (Map.Entry<Integer, float[]> mesh : liveMeshes.entrySet()) {
                StringBuilder csv = new StringBuilder(240);
                for (float value : mesh.getValue()) {
                    if (csv.length() != 0) csv.append(',');
                    csv.append(value);
                }
                Celine3DDiagnostics.record(context, "ROOM-S25-READY-MESH",
                        "Ready Filament geometry-node readback " + meshIds.get(mesh.getKey()),
                        "id=" + meshIds.get(mesh.getKey()) + " entity=" + mesh.getKey()
                                + " matrix16=" + csv + " runtimeScene=true AndroidFrame=UNVERIFIED");
            }
            Celine3DDiagnostics.record(context, "ROOM-S25-READY-13",
                    "Thirteen authored GLB roots and all meshes remain live after full Room setup",
                    "rootCount=" + liveRoots.size()
                            + " descendantMeshCount=" + originalMeshes.size()
                            + " maxRootDelta=" + rootWorst
                            + " maxMeshDelta=" + meshWorst
                            + " sourceSHA256=" + S25_LAYOUT_SHA256
                            + " AndroidFrame=UNVERIFIED G2.3=PAUSED");
        }

        /**
         * Recheck the REAL source shell in the final scene, after the front
         * wall was intentionally detached. A gltfio asset can own valid root
         * transforms even if its meshes were not added to the Filament Scene.
         * Only the single deliberately hidden front entity may be absent.
         * This structural check cannot establish Android raster visibility.
         */
        private void verifyNativeS25ShellAfterAttach(FilamentAsset shell, int hiddenFrontWall) {
            int authoredRoot = shell.getFirstEntityByName("room_world_root");
            if (authoredRoot == 0) {
                throw new IllegalStateException("Attached S25 shell source root missing");
            }
            for (int entity : new int[] { shell.getRoot(), authoredRoot }) {
                int instance = transforms.getInstance(entity);
                if (instance == 0) {
                    throw new IllegalStateException("Attached S25 shell transform missing");
                }
                float[] world = transforms.getWorldTransform(instance, new float[16]);
                for (int i = 0; i < 16; i++) {
                    float identity = (i % 5 == 0 ? 1.0f : 0.0f);
                    if (!Float.isFinite(world[i])
                            || Math.abs(world[i] - identity) > 0.00002f) {
                        throw new IllegalStateException(
                                "Attached S25 shell displaced from native XYZ frame: "
                                        + entity + " component=" + i);
                    }
                }
            }
            RenderableManager renderables = engine.getRenderableManager();
            int attachedMeshes = 0;
            // Identity roots are not proof that the imported shell GLB has the
            // correct physical envelope. Measure its REAL attached mesh geometry;
            // wall thickness may exceed interior dimensions, so do not rescale
            // or reject bounds merely for lying outside the authored room.
            int floorEntity = shell.getFirstEntityByName("room_shell_floor");
            int ceilingEntity = shell.getFirstEntityByName("room_shell_ceiling");
            // The native shell also requires three real enclosing wall meshes.
            // A correct floor/ceiling alone is not a usable Room shell.
            final String[] wallNames = {
                    "room_shell_back", "room_shell_left", "room_shell_right"
            };
            int[] wallEntities = new int[wallNames.length];
            for (int wi = 0; wi < wallNames.length; wi++) {
                wallEntities[wi] = shell.getFirstEntityByName(wallNames[wi]);
            }
            float[] shellBounds = { Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY,
                    Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY };
            float[] floorBounds = shellBounds.clone();
            float[] ceilingBounds = shellBounds.clone();
            float[][] wallBounds = {
                    shellBounds.clone(), shellBounds.clone(), shellBounds.clone()
            };
            // The floor anchor's name alone does not prove the native GLB floor
            // mesh survived scene attachment. The original floor texture binder
            // also requires this exact named entity to be a renderable. Fail closed
            // instead of emitting floorRenderable=false as a successful Room check.
            if (floorEntity == 0 || floorEntity == hiddenFrontWall
                    || !renderables.hasComponent(floorEntity)
                    || !scene.hasEntity(floorEntity)) {
                throw new IllegalStateException("S25 source floor renderable missing from Scene");
            }
            if (ceilingEntity == 0 || ceilingEntity == hiddenFrontWall
                    || !renderables.hasComponent(ceilingEntity)
                    || !scene.hasEntity(ceilingEntity)) {
                throw new IllegalStateException("S25 source ceiling renderable missing from Scene");
            }
            for (int wi = 0; wi < wallEntities.length; wi++) {
                int entity = wallEntities[wi];
                if (entity == 0 || entity == hiddenFrontWall
                        || !renderables.hasComponent(entity)
                        || !scene.hasEntity(entity)) {
                    throw new IllegalStateException(
                            "S25 native wall renderable missing: " + wallNames[wi]);
                }
            }
            if (scene.hasEntity(hiddenFrontWall)) {
                throw new IllegalStateException("S25 front wall not detached");
            }
            for (int entity : shell.getEntities()) {
                if (entity == hiddenFrontWall) continue;
                if (!renderables.hasComponent(entity)) continue;
                if (!scene.hasEntity(entity)) {
                    throw new IllegalStateException(
                            "S25 shell renderable absent from Filament Scene: " + entity);
                }
                int instance = transforms.getInstance(entity);
                if (instance == 0) {
                    throw new IllegalStateException("S25 shell renderable lacks transform");
                }
                float[] world = transforms.getWorldTransform(instance, new float[16]);
                for (float value : world) {
                    if (!Float.isFinite(value)) {
                        throw new IllegalStateException("Nonfinite attached S25 shell mesh");
                    }
                }
                Box box = readCheckedRoomBox(entity, renderables.getInstance(entity),
                        handle -> renderables.getAxisAlignedBoundingBox(handle, new Box()));
                float[] center = box.getCenter();
                float[] extent = box.getHalfExtent();
                requireRoomLocalBounds(entity, center, extent);
                for (int corner = 0; corner < 8; corner++) {
                    float x = center[0] + ((corner & 1) == 0 ? -extent[0] : extent[0]);
                    float y = center[1] + ((corner & 2) == 0 ? -extent[1] : extent[1]);
                    float z = center[2] + ((corner & 4) == 0 ? -extent[2] : extent[2]);
                    float[] p = {
                            world[0] * x + world[4] * y + world[8] * z + world[12],
                            world[1] * x + world[5] * y + world[9] * z + world[13],
                            world[2] * x + world[6] * y + world[10] * z + world[14]
                    };
                    for (int axis = 0; axis < 3; axis++) {
                        if (!Float.isFinite(p[axis])) {
                            throw new IllegalStateException("Nonfinite S25 shell geometry");
                        }
                        shellBounds[axis] = Math.min(shellBounds[axis], p[axis]);
                        shellBounds[axis + 3] = Math.max(shellBounds[axis + 3], p[axis]);
                        if (entity == floorEntity) {
                            floorBounds[axis] = Math.min(floorBounds[axis], p[axis]);
                            floorBounds[axis + 3] = Math.max(floorBounds[axis + 3], p[axis]);
                        }
                        if (entity == ceilingEntity) {
                            ceilingBounds[axis] = Math.min(ceilingBounds[axis], p[axis]);
                            ceilingBounds[axis + 3] = Math.max(ceilingBounds[axis + 3], p[axis]);
                        }
                        for (int wi = 0; wi < wallEntities.length; wi++) {
                            if (entity != wallEntities[wi]) continue;
                            wallBounds[wi][axis] = Math.min(wallBounds[wi][axis], p[axis]);
                            wallBounds[wi][axis + 3] = Math.max(
                                    wallBounds[wi][axis + 3], p[axis]);
                        }
                    }
                }
                attachedMeshes++;
            }
            if (attachedMeshes == 0 || !Float.isFinite(floorBounds[0])
                    || !Float.isFinite(floorBounds[1]) || !Float.isFinite(floorBounds[2])
                    || !Float.isFinite(floorBounds[3]) || !Float.isFinite(floorBounds[4])
                    || !Float.isFinite(floorBounds[5])) {
                throw new IllegalStateException("Attached S25 shell or floor bounds missing");
            }
            // Source room_shell.glb uses a floor-top origin at Y=0 and a
            // ceiling underside at Y=2.65m. Verify REAL attached mesh geometry,
            // not merely identity roots or a string claiming the target size.
            // Floor thickness and outer wall extents are deliberately NOT
            // mistaken for the authored 4.40 x 4.20 x 2.65m clear interior.
            final float dimensionToleranceM = 0.002f;
            float floorWidthM = floorBounds[3] - floorBounds[0];
            float floorDepthM = floorBounds[5] - floorBounds[2];
            float floorCenterX = (floorBounds[0] + floorBounds[3]) * 0.5f;
            float floorCenterZ = (floorBounds[2] + floorBounds[5]) * 0.5f;
            // The genuine ceiling GLB must have the right horizontal footprint.
            // Fail closed without changing any user-authored transform.
            float ceilingWidthM = ceilingBounds[3] - ceilingBounds[0];
            float ceilingDepthM = ceilingBounds[5] - ceilingBounds[2];
            float ceilingCenterX = (ceilingBounds[0] + ceilingBounds[3]) * 0.5f;
            float ceilingCenterZ = (ceilingBounds[2] + ceilingBounds[5]) * 0.5f;
            if (!Float.isFinite(ceilingBounds[1])
                    || !Float.isFinite(floorWidthM) || !Float.isFinite(floorDepthM)
                    || Math.abs(floorWidthM - 4.40f) > dimensionToleranceM
                    || Math.abs(floorDepthM - 4.20f) > dimensionToleranceM
                    || Math.abs(floorCenterX) > dimensionToleranceM
                    || Math.abs(floorCenterZ) > dimensionToleranceM
                    || Math.abs(floorBounds[4]) > dimensionToleranceM
                    || !Float.isFinite(ceilingWidthM) || !Float.isFinite(ceilingDepthM)
                    || Math.abs(ceilingWidthM - 4.40f) > dimensionToleranceM
                    || Math.abs(ceilingDepthM - 4.20f) > dimensionToleranceM
                    || Math.abs(ceilingCenterX) > dimensionToleranceM
                    || Math.abs(ceilingCenterZ) > dimensionToleranceM
                    || Math.abs(ceilingBounds[1] - 2.65f) > dimensionToleranceM) {
                throw new IllegalStateException(
                        "Native attached S25 floor/ceiling interior geometry mismatch");
            }
            // Check each original plane independently: centre/span checks can mask edge drift.
            requireS25FloorCeilingPlanes(floorBounds, ceilingBounds, dimensionToleranceM);
            // Inspect the actual post-attachment native back/left/right wall
            // planes, not only their named GLB nodes. In source room_shell.glb
            // the inner faces are back Z=+2.10, left X=-2.20, right X=+2.20.
            // Their height is Y=[0,2.65] and their spans match the clear
            // 4.40 x 4.20 room. Check the original 10cm OUTER wall planes separately;
             // those must never be folded into the clear interior. Never move any authored mesh.
            for (int wi = 0; wi < wallBounds.length; wi++) {
                for (float value : wallBounds[wi]) {
                    if (!Float.isFinite(value)) {
                        throw new IllegalStateException(
                                "Missing S25 native wall geometry bounds: " + wallNames[wi]);
                    }
                }
            }
            float[] backWall = wallBounds[0];
            float[] leftWall = wallBounds[1];
            float[] rightWall = wallBounds[2];
            if (Math.abs(backWall[0] + 2.20f) > dimensionToleranceM
                    || Math.abs(backWall[3] - 2.20f) > dimensionToleranceM
                    || Math.abs(backWall[1]) > dimensionToleranceM
                    || Math.abs(backWall[4] - 2.65f) > dimensionToleranceM
                    || Math.abs(backWall[2] - 2.10f) > dimensionToleranceM
                    || Math.abs(backWall[5] - 2.20f) > dimensionToleranceM
                    || Math.abs(leftWall[0] + 2.30f) > dimensionToleranceM
                    || Math.abs(leftWall[3] + 2.20f) > dimensionToleranceM
                    || Math.abs(leftWall[1]) > dimensionToleranceM
                    || Math.abs(leftWall[4] - 2.65f) > dimensionToleranceM
                    || Math.abs(leftWall[2] + 2.10f) > dimensionToleranceM
                    || Math.abs(leftWall[5] - 2.10f) > dimensionToleranceM
                    || Math.abs(rightWall[0] - 2.20f) > dimensionToleranceM
                    || Math.abs(rightWall[3] - 2.30f) > dimensionToleranceM
                    || Math.abs(rightWall[1]) > dimensionToleranceM
                    || Math.abs(rightWall[4] - 2.65f) > dimensionToleranceM
                    || Math.abs(rightWall[2] + 2.10f) > dimensionToleranceM
                    || Math.abs(rightWall[5] - 2.10f) > dimensionToleranceM) {
                throw new IllegalStateException(
                        "Native attached S25 enclosing-wall interior geometry mismatch");
            }
            // In the original room_shell.glb the hidden front wall spans
            // Z=-2.20..-2.10m, while the surviving floor/side walls start
            // exactly at Z=-2.10m. A child or duplicate renderable can remain
            // after removeEntity(frontWallEntity); checking only the named
            // node's Scene membership would then falsely accept a closed front.
            // Check the FINAL, actually attached renderable geometry without
            // touching any authored furniture or shell transform.
            if (!Float.isFinite(shellBounds[2])
                    || Math.abs(shellBounds[2] + 2.10f) > dimensionToleranceM) {
                throw new IllegalStateException(
                        "S25 front-wall geometry remains after Scene detachment");
            }
            String shellRelations = requireS25ShellRelations(shellBounds, floorBounds, ceilingBounds,
                    backWall, leftWall, rightWall, dimensionToleranceM);
            Celine3DDiagnostics.record(context, "ROOM-S25-SHELL-BOUNDS",
                    "Final attached visible-shell and floor AABBs (NOT raster acceptance)",
                    "shellWorldMinXYZ=" + shellBounds[0] + "," + shellBounds[1] + "," + shellBounds[2]
                            + " shellWorldMaxXYZ=" + shellBounds[3] + "," + shellBounds[4] + "," + shellBounds[5]
                            + " floorRenderable=true"
                            + " floorWorldMinXYZ=" + floorBounds[0] + "," + floorBounds[1] + "," + floorBounds[2]
                            + " floorWorldMaxXYZ=" + floorBounds[3] + "," + floorBounds[4] + "," + floorBounds[5]
                            + " ceilingWorldMinXYZ=" + ceilingBounds[0] + "," + ceilingBounds[1] + "," + ceilingBounds[2]
                            + " ceilingWorldMaxXYZ=" + ceilingBounds[3] + "," + ceilingBounds[4] + "," + ceilingBounds[5]
                            + " frontWallDetached=true interiorTarget_m=4.4,4.2,2.65"
                            + " measuredFloorWidthDepth_m=" + floorWidthM + "," + floorDepthM
                            + " measuredCeilingWidthDepth_m=" + ceilingWidthM + "," + ceilingDepthM
                            + " measuredCeilingCenterXZ_m=" + ceilingCenterX + "," + ceilingCenterZ
                            + " measuredCeilingUndersideY_m=" + ceilingBounds[1]
                            + " observedInnerWallPlanes_m=backZ:" + backWall[2]
                            + ",leftX:" + leftWall[3] + ",rightX:" + rightWall[0]
                            + " observedOuterWallPlanes_m=backZ:" + backWall[5]
                            + ",leftX:" + leftWall[0] + ",rightX:" + rightWall[3]
                            + shellRelations
                            + " nativeFloorCeilingAndWallsVerified=true AndroidFrame=UNVERIFIED");
            Celine3DDiagnostics.record(context, "ROOM-S25-SHELL-ATTACH",
                    "Native shell root and final visible renderables checked",
                    "sourceRoom_m=4.40x4.20x2.65"
                            + " frontWallDetached=true rootWorld=IDENTITY attachedMeshes=" + attachedMeshes
                            + " sharedWorldContract=UNVERIFIED AndroidVisibleFrame=UNVERIFIED");
        }

        /**
         * Mirrors Three.js Box3.setFromObject BEFORE model.position.sub(center).
         * Includes GLB anchor/mesh baked transforms (rather than assuming the
         * authoring anchor's origin is the visible geometry's center).
         */
        private float[] originalGeometryCenter(FilamentAsset part) {
            RenderableManager manager = engine.getRenderableManager();
            float[] low = { Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY };
            float[] high = { Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY };
            int seen = 0;
            for (int entity : part.getEntities()) {
                if (!manager.hasComponent(entity)) continue;
                int renderInstance = manager.getInstance(entity);
                int transformInstance = transforms.getInstance(entity);
                if (renderInstance == 0 || transformInstance == 0) {
                    throw new IllegalStateException("Renderable missing GLB transform: " + entity);
                }
                // Filament 1.72.0 exposes an explicit Box out-argument and
                // float[3] getters (not the newer getCenterX() accessors).
                Box b = readCheckedRoomBox(entity, renderInstance,
                        handle -> manager.getAxisAlignedBoundingBox(handle, new Box()));
                float[] matrix = transforms.getWorldTransform(transformInstance, new float[16]);
                float[] c = b.getCenter();
                float[] r = b.getHalfExtent();
                requireRoomLocalBounds(entity, c, r);
                for (int corner = 0; corner < 8; corner++) {
                    float x = c[0] + ((corner & 1) == 0 ? -r[0] : r[0]);
                    float y = c[1] + ((corner & 2) == 0 ? -r[1] : r[1]);
                    float z = c[2] + ((corner & 4) == 0 ? -r[2] : r[2]);
                    float[] v = {
                            matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12],
                            matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13],
                            matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14]
                    };
                    for (int a = 0; a < 3; a++) {
                        low[a] = Math.min(low[a], v[a]);
                        high[a] = Math.max(high[a], v[a]);
                    }
                }
                seen++;
            }
            if (seen == 0) throw new IllegalStateException("No renderable AABBs to center");
            float[] center = new float[3];
            for (int i = 0; i < 3; i++) {
                center[i] = (low[i] + high[i]) * 0.5f;
                if (!Float.isFinite(center[i])) {
                    throw new IllegalStateException("Invalid source GLB geometry center");
                }
            }
            return center;
        }

        private int countRenderables(FilamentAsset asset) {
            RenderableManager manager = engine.getRenderableManager();
            int count = 0;
            for (int entity : asset.getEntities()) {
                if (manager.hasComponent(entity)) count++;
            }
            return count;
        }

        /**
         * The original room_shell.glb defines a 4.40 x 4.20 x 2.65 m
         * floor-centered user XYZ space, exactly like the S25 furniture JSON.
         * The old shell-only 180-degree rotation and runtime offset separated
         * the shell from all thirteen authored furniture instances.
         * Validate both imported GLB roots instead of changing the source.
         * Shared WorldContract, camera and 9R data remain BUILD-owned.
         */
        private void verifyNativeS25ShellFrame(FilamentAsset asset) {
            int authoredRoot = asset.getFirstEntityByName("room_world_root");
            if (authoredRoot == 0) {
                throw new IllegalStateException("S25 shell missing source room_world_root");
            }
            for (int entity : new int[] { asset.getRoot(), authoredRoot }) {
                int instance = transforms.getInstance(entity);
                if (instance == 0) {
                    throw new IllegalStateException("S25 shell root transform missing");
                }
                float[] actual = transforms.getTransform(instance, new float[16]);
                for (int i = 0; i < 16; i++) {
                    float identity = i % 5 == 0 ? 1.0f : 0.0f;
                    if (!Float.isFinite(actual[i])
                            || Math.abs(actual[i] - identity) > 0.00002f) {
                        throw new IllegalStateException(
                                "S25 shell already transformed (no silent yaw/offset): "
                                        + entity + " component=" + i);
                    }
                }
            }
            Celine3DDiagnostics.record(context, "ROOM-S25-SHELL",
                    "Native floor-centered source shell retained without legacy yaw or offset",
                    "interior_m=4.4,4.2,2.65 shellRoot=IDENTITY"
                            + " oldRuntimeOffsetApplied=false"
                            + " sharedWorldContractAndCamera=UNVERIFIED");
        }

        // The obsolete photo-derived adjustment helpers are intentionally removed.
        // Only the byte-verified S25 authoring layout may transform furniture nodes.

        private void validateWorldEntities(
                List<FilamentAsset> assets, CelineRoomWorldContractV80 contract) {
            requireEntity(assets, "room_world_root");
            requireEntity(assets, "room_shell_floor");
            requireEntity(assets, "room_bed__anchor");
            requireEntity(assets, "room_dresser__anchor");
            requireEntity(assets, "room_lounge_chair__anchor");
            requireEntity(assets, "room_foreground_table__anchor");
            requireEntity(assets, "room_floor_lamp__anchor");
            requireEntity(assets, "room_nightstand_rear__anchor");
            requireEntity(assets, "room_nightstand_front__anchor");
            requireEntity(assets, "room_window_drapes__anchor");
            if (contract.anchors.isEmpty()) {
                throw new IllegalStateException("4R anchor metadata missing");
            }
        }

        private void requireEntity(List<FilamentAsset> assets, String name) {
            for (FilamentAsset asset : assets) {
                if (asset != null && asset.getFirstEntityByName(name) != 0) return;
            }
            throw new IllegalStateException("Recovery room entity missing: " + name);
        }

        private void configureRoomLightChannels() {
            RenderableManager renderables = engine.getRenderableManager();
            int isolated = 0;
            for (FilamentAsset asset : roomAssets) {
                if (asset == null) continue;
                for (int entity : asset.getEntities()) {
                    if (!renderables.hasComponent(entity)) continue;
                    int instance = renderables.getInstance(entity);
                    if (instance == 0) continue;
                    renderables.setLightChannel(instance, 0, false);
                    renderables.setLightChannel(instance, ROOM_LIGHT_CHANNEL, true);
                    isolated++;
                }
            }
            if (isolated <= 0) {
                throw new IllegalStateException("Recovery Room light-channel isolation found no renderables");
            }
            Celine3DDiagnostics.record(context, "ROOM-118",
                    "Source-PBR Room-Licht isoliert",
                    "renderables=" + isolated + " roomChannel=" + ROOM_LIGHT_CHANNEL
                            + " sharedCelineKeyMutated=false sourceMaterialsMutated=false");
        }

        private void createRecoveryRoomKeyLight() {
            int entity = EntityManager.get().create();
            try {
                new LightManager.Builder(LightManager.Type.DIRECTIONAL)
                        .color(1.0f, 0.98f, 0.96f)
                        .intensity(ROOM_RECOVERY_NEUTRAL_KEY_INTENSITY)
                        .direction(ROOM_RECOVERY_NEUTRAL_KEY_DIR_X,
                                ROOM_RECOVERY_NEUTRAL_KEY_DIR_Y,
                                ROOM_RECOVERY_NEUTRAL_KEY_DIR_Z)
                        .castShadows(false)
                        .lightChannel(0, false)
                        .lightChannel(ROOM_LIGHT_CHANNEL, true)
                        .build(engine, entity);
                scene.addEntity(entity);
                recoveryRoomKeyLightEntity = entity;
                Celine3DDiagnostics.record(context, "ROOM-119",
                        "Neutraler Source-PBR Room-Key aktiv",
                        "channel=" + ROOM_LIGHT_CHANNEL
                                + " intensity=" + ROOM_RECOVERY_NEUTRAL_KEY_INTENSITY
                                + " direction=" + ROOM_RECOVERY_NEUTRAL_KEY_DIR_X + ","
                                + ROOM_RECOVERY_NEUTRAL_KEY_DIR_Y + ","
                                + ROOM_RECOVERY_NEUTRAL_KEY_DIR_Z
                                + " shadows=false cameraFurnitureCelineUnchanged=true");
            } catch (Throwable error) {
                try { engine.getLightManager().destroy(entity); } catch (Throwable ignored) {}
                try { EntityManager.get().destroy(entity); } catch (Throwable ignored) {}
                throw error;
            }
        }

        private void createWarmFloorFillLight() {
            int entity = EntityManager.get().create();
            try {
                // Center of the beam reaches approximately (-1.24, 0, +0.80)
                // in 4.40x4.20 room-local coordinates. The narrow cone minimizes
                // light on already tuned back/side walls and the ceiling underside.
                new LightManager.Builder(LightManager.Type.FOCUSED_SPOT)
                        .position(ROOM_WARM_FLOOR_FILL_X,
                                ROOM_WARM_FLOOR_FILL_Y, ROOM_WARM_FLOOR_FILL_Z)
                        .direction(-0.19f, -0.98f, 0.02f)
                        .spotLightCone(ROOM_WARM_FLOOR_FILL_CONE_INNER_RAD,
                                ROOM_WARM_FLOOR_FILL_CONE_OUTER_RAD)
                        .color(1.0f, 0.78f, 0.60f)
                        .intensity(ROOM_WARM_FLOOR_FILL_LUMENS)
                        .falloff(ROOM_WARM_FLOOR_FILL_FALLOFF_M)
                        .castShadows(false)
                        .lightChannel(0, false)
                        .lightChannel(ROOM_LIGHT_CHANNEL, true)
                        .build(engine, entity);
                scene.addEntity(entity);
                warmFloorFillLightEntity = entity;
                Celine3DDiagnostics.record(context, "ROOM-146",
                        "Begrenztes warmes Bodenfuelllicht aktiv",
                        "channel=" + ROOM_LIGHT_CHANNEL
                                + " lumens=" + ROOM_WARM_FLOOR_FILL_LUMENS
                                + " falloff=" + ROOM_WARM_FLOOR_FILL_FALLOFF_M
                                + "m shadows=false furnitureCameraCelineUnchanged=true");
            } catch (Throwable error) {
                try { engine.getLightManager().destroy(entity); } catch (Throwable ignored) {}
                try { EntityManager.get().destroy(entity); } catch (Throwable ignored) {}
                throw error;
            }
        }

        private void createFloorLampLight() {
            int entity = EntityManager.get().create();
            try {
                new LightManager.Builder(LightManager.Type.FOCUSED_SPOT)
                        .position(FLOOR_LAMP_LIGHT_X, FLOOR_LAMP_LIGHT_Y, FLOOR_LAMP_LIGHT_Z)
                        .direction(FLOOR_LAMP_LIGHT_DIR_X,
                                FLOOR_LAMP_LIGHT_DIR_Y, FLOOR_LAMP_LIGHT_DIR_Z)
                        .spotLightCone(FLOOR_LAMP_SPOT_INNER_RAD, FLOOR_LAMP_SPOT_OUTER_RAD)
                        .color(1.0f, 0.55f, 0.30f)
                        .intensity(FLOOR_LAMP_LIGHT_LUMENS)
                        .falloff(FLOOR_LAMP_LIGHT_FALLOFF_M)
                        .castShadows(false)
                        .lightChannel(0, false)
                        .lightChannel(ROOM_LIGHT_CHANNEL, false)
                        .build(engine, entity);
                scene.addEntity(entity);
                floorLampLightEntity = entity;
                floorLampLightEnabled = false;
            } catch (Throwable error) {
                try { engine.getLightManager().destroy(entity); } catch (Throwable ignored) {}
                try { EntityManager.get().destroy(entity); } catch (Throwable ignored) {}
                throw error;
            }
        }

        synchronized boolean toggleFloorLamp() {
            if (!isBuilt() || floorLampLightEntity == 0) return false;
            LightManager lights = engine.getLightManager();
            int instance = lights.getInstance(floorLampLightEntity);
            if (instance == 0) return false;
            boolean next = !floorLampLightEnabled;
            lights.setLightChannel(instance, ROOM_LIGHT_CHANNEL, next);
            floorLampLightEnabled = next;
            Celine3DDiagnostics.record(context, "V80-484",
                    "9R.5 Lampenstatus gewechselt",
                    "enabled=" + next + " lightEntity=" + FLOOR_LAMP_LIGHT_ID
                            + " type=FOCUSED_SPOT lumens=" + FLOOR_LAMP_LIGHT_LUMENS
                            + " handContact=false switchTarget=false cameraFixed=true");
            return true;
        }

        private void quarantineRoomCleanup() {
            roomBuilt = false;
            cleanupUncertain = true;
            synchronized (UNCERTAIN_ROOM_CLEANUP) {
                UNCERTAIN_ROOM_CLEANUP.put(engine, Boolean.TRUE);
            }
        }

        synchronized void destroyRoom() {
            roomBuilt = false;
            if (cleanupUncertain) return; // No blind retry on this failed State.
            CleanupReport report = new CleanupReport(null);
            lastCleanupReport = report;
            report.attempt("room cleanup", true, () -> destroyRoom(report));
            if (report.uncertain) {
                quarantineRoomCleanup();
                report.attempt("ROOM-198", false,
                        () -> Celine3DDiagnostics.error(context, "ROOM-198",
                                "Filament-Raum Cleanup FEHLER", report.firstCleanupFailure));
            }
        }

        private void cleanupLight(int entity, CleanupReport report) {
            if (entity == 0) return;
            if (!report.attempt("light detach " + entity, true, () -> {
                scene.removeEntity(entity);
                if (scene.hasEntity(entity)) throw new IllegalStateException("Room light still attached");
            })) return;
            if (!report.attempt("light component " + entity, true,
                    () -> engine.getLightManager().destroy(entity))) return;
            report.attempt("light entity " + entity, true, () -> EntityManager.get().destroy(entity));
        }

        private void destroyRoom(CleanupReport report) {
            destroyRoom(report, java.util.Collections.emptyList(), true);
        }

        private void destroyRoom(CleanupReport report, List<FilamentAsset> pending,
                boolean releaseAuxiliary) {
            // Stop Canvas/interaction readers before releasing owner-thread Filament state.
            roomBuilt = false;
            ArrayList<FilamentAsset> current = collectCleanupAssets(roomAssets, pending);
            int roomKeyLight = recoveryRoomKeyLightEntity;
            int floorFillLight = warmFloorFillLightEntity;
            int lampLight = floorLampLightEntity;
            roomAssets.clear();
            builtS25RootWorlds.clear();
            builtS25MeshWorlds.clear();
            roomShellAsset = null;
            seatAnchor = null;
            worldContract = null;
            recoveryRoomKeyLightEntity = 0;
            warmFloorFillLightEntity = 0;
            floorLampLightEntity = 0;
            floorLampLightEnabled = false;
            // Retain every directly observed failure, even when the primary
            // Throwable has suppression disabled. Legacy helper-internal failures
            // are not observable through their existing void APIs.
            if (releaseAuxiliary) {
                report.attempt("candle release", true, () -> CelineRoomForegroundPlantV80.releaseCandleOnly(view));
                report.attempt("laptop release", true, () -> CelineRoomForegroundLaptopV80.release(view));
                report.attempt("left artwork release", true, () -> CelineRoomReferenceLeftArtworkV80.release(view, engine));
                report.attempt("artwork release", true, () -> CelineRoomReferenceArtworkV80.release(view, engine));
                report.attempt("window texture release", true, () -> CelineRoomWindowTextureV80.release(view, engine));
                report.attempt("surface texture release", true, () -> CelineRoomSurfaceTextureV80.release(view, engine));
            }
            if (current.isEmpty() && roomKeyLight == 0 && floorFillLight == 0 && lampLight == 0) return;
            cleanupLight(roomKeyLight, report);
            cleanupLight(floorFillLight, report);
            cleanupLight(lampLight, report);
            cleanupRoomAssets(report, current, FilamentAsset::getEntities, entity -> {
                if (scene.hasEntity(entity)) scene.removeEntity(entity);
                if (scene.hasEntity(entity)) throw new IllegalStateException("Room entity still attached");
            }, assetLoader::destroyAsset);
            if (!report.uncertain) {
                report.attempt("ROOM-130", false, () -> Celine3DDiagnostics.record(context, "ROOM-130",
                        "Filament-Raum freigegeben", "detach lifecycle cleanup partitions=" + current.size()));
            }
        }
    }

    private static ByteBuffer readAsset(Context context, int index, String path, String id,
            CleanupReport report) throws Exception {
        RoomGlbSpec spec = requireRoomGlbSpec(index, path, id);
        return readExactRoomGlb(context.getAssets().open(spec.path), spec, report);
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
