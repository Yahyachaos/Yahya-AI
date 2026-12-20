package de.yahya.ai;

/** Host regression of the production mesh read helper, not a native Filament test. */
public final class CelineRoomMeshTransformV80Test {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static Throwable failure(Runnable action) {
        try { action.run(); } catch (Throwable error) { return error; }
        throw new AssertionError("Expected failure");
    }

    private static final class Mesh {
        int handle = 7, resolves, reads, lastHandle;
        RuntimeException resolveError, getterError;
        final float[] matrix = new float[16];

        int resolve(int entity) {
            check(entity == 42, "original mesh entity");
            resolves++;
            if (resolveError != null) throw resolveError;
            return handle;
        }

        float[] get(int instance) {
            reads++;
            lastHandle = instance;
            if (getterError != null) throw getterError;
            return matrix; // Stub deliberately also returns for handle zero.
        }

        float[] read() {
            return CelineRoomEnvironmentV80.readCheckedRoomMeshWorld(42, "room_bed",
                    this::resolve, this::get);
        }
    }

    public static void main(String[] args) {
        Mesh healthy = new Mesh();
        check(healthy.read() == healthy.matrix && healthy.lastHandle == 7, "initial read");
        healthy.handle = 9;
        check(healthy.read() == healthy.matrix && healthy.lastHandle == 9
                && healthy.resolves == 2 && healthy.reads == 2, "fresh handle, no cached handle");

        Mesh absent = new Mesh();
        absent.handle = 0;
        check(failure(absent::read) instanceof IllegalStateException && absent.reads == 0,
                "initial missing transform must not reach getter");

        Mesh lost = new Mesh();
        lost.read();
        lost.handle = 0;
        Throwable error = failure(lost::read);
        check(error instanceof IllegalStateException && error.getMessage().contains("room_bed")
                && error.getMessage().contains("42") && lost.reads == 1,
                "post-mutation component loss must not reach getter");
        check(failure(lost::read) instanceof IllegalStateException && lost.reads == 1
                && lost.resolves == 3, "persistent loss also rejected");

        Mesh resolver = new Mesh();
        resolver.resolveError = new RuntimeException("resolve");
        check(failure(resolver::read) == resolver.resolveError && resolver.reads == 0,
                "resolve failure identity preserved");

        Mesh getter = new Mesh();
        getter.getterError = new RuntimeException("getter");
        check(failure(getter::read) == getter.getterError && getter.reads == 1,
                "getter failure identity preserved");

        Mesh old = new Mesh();
        old.handle = 0;
        check(old.get(old.resolve(42)) == old.matrix && old.lastHandle == 0,
                "old unguarded sequence reaches zero getter in stub");
        System.out.println("6/6 ROOM mesh transform read cases PASS; old zero-handle sequence reproduced in stub");
    }
}
