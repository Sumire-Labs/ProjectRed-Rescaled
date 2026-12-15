/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.api;

/**
 * This is the interface of the object that is given to an {@link IMovementCallback} so
 * it may access movement information whenever it needs to during the movement.
 * <p>
 * Results of all methods is only valid during movement, undefined otherwise.  Use
 * isMoving() or {@link #getStatus()} to check before using any values from this.
 */
public interface IMovementDescriptor {

    /**
     * Lifecycle of a movement.
     */
    enum MovementStatus {
        /**
         * Movement pending start. Default state when first created.
         */
        PENDING_START,
        /**
         * Movement animation in progress while the blocks remain in their initial position.
         */
        MOVING,
        /**
         * Movement animation has completed but the blocks have not been relocated yet.
         * Blocks are still in their initial position.
         */
        PENDING_FINALIZATION,
        /**
         * Movement finished successfully and the blocks are in their final position.
         */
        FINISHED,
        /**
         * Movement cancelled before completion (chunk was unloaded, destination got
         * obstructed during the animation, etc).
         */
        CANCELLED,
        /**
         * Failed to begin movement (collision, unmovable block in structure, etc).
         */
        FAILED,
        /**
         * Unknown status.
         */
        UNKNOWN
    }

    /**
     * @return The current status of the movement. Unlike the other methods, the final
     * status ({@link MovementStatus#FINISHED} or {@link MovementStatus#CANCELLED}) stays
     * readable after the movement is over.
     */
    default MovementStatus getStatus() {
        return isMoving() ? MovementStatus.MOVING : MovementStatus.UNKNOWN;
    }

    /**
     * @return True if the structure is moving.
     */
    boolean isMoving();

    /**
     * @return The progress of the movement scaled between 0 and 1.
     */
    double getProgress();

    /**
     * @return The size of the moving structure, zero if it is no longer moving.
     */
    int getSize();
}
