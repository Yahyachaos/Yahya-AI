package de.yahya.ai;

/** A submitted renderer frame or a missing error is not proof of visible 3D. */
final class CelineAvatarVisibilityGate {
    private CelineAvatarVisibilityGate() {}

    static boolean accepts(boolean visible, String rendererError, boolean attached) {
        return visible && rendererError == null && attached;
    }
}
