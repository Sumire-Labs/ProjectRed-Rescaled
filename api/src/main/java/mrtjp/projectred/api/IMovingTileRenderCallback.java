package mrtjp.projectred.api;

/**
 * Callbacks for when moving tile entities are rendered. While the offset for the tile entity
 * itself is already applied to the x/y/z coordinates given to its
 * {@code TileEntitySpecialRenderer}, this gives you the ability to apply the same offset to
 * external rendering utilities that do not use those coordinates.
 * <p>
 * Called on the client render thread only.
 * <p>
 * Register via {@link IRelocationAPI#registerTileRenderCallback(IMovingTileRenderCallback)}
 */
public interface IMovingTileRenderCallback {

    /**
     * Called before a moving tile entity is rendered, with the offset (in blocks) from its
     * real position to the position it is drawn at.
     */
    void onMovingPreRender(double offsetX, double offsetY, double offsetZ);

    /**
     * Called after the moving tile entity is rendered.
     */
    void onMovingPostRender();
}
