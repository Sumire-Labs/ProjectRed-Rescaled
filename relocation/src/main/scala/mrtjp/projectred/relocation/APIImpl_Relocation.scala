/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.relocation

import java.util.{Set as JSet}

import mrtjp.projectred.api.*
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.World

import scala.jdk.CollectionConverters.*

object APIImpl_Relocation extends IRelocationAPI
{
    var isPreInit = true

    override def registerTileMover(name:String, desc:String, handler:ITileMover) =
    {
        assert(isPreInit)
        MovingTileRegistry.registerTileMover(name, desc, handler)
    }

    override def registerPreferredMover(key:String, value:String): Unit =
    {
        assert(isPreInit)
        MovingTileRegistry.preferredMovers :+= (key, value)
    }

    override def registerMandatoryMover(key:String, value:String): Unit =
    {
        assert(isPreInit)
        MovingTileRegistry.mandatoryMovers :+= (key, value)
    }

    override def registerFrameInteraction(interaction:IFrameInteraction): Unit =
    {
        StickRegistry.interactionList :+= interaction
    }

    /** Read on the client render thread; replaced as a whole so iteration never sees a partial update. */
    @volatile var tileRenderCallbacks:Vector[IMovingTileRenderCallback] = Vector.empty

    override def registerTileRenderCallback(callback:IMovingTileRenderCallback): Unit =
    {
        if callback != null then synchronized { tileRenderCallbacks :+= callback }
    }

    override def getRelocator = Relocator_Impl

    override def getStickResolver = StickResolver_Impl

    override def isMoving(world:World, pos:BlockPos) =
        MovementManager.isMoving(world, pos)
}

object StickResolver_Impl extends StickResolver
{
    override def getStructure(w:World, pos:BlockPos, ex:BlockPos*):JSet[BlockPos] =
    {
        val open = scala.collection.mutable.Queue(pos)
        val seen = scala.collection.mutable.Set(pos)
        val excluded=ex.toSet
        while open.nonEmpty do {
            val next=open.dequeue()
            for to<-resolveSticks(w,next) if !seen(to) && !excluded(to) do
                if !w.isAirBlock(to) && !ProjectRedAPI.relocationAPI.isMoving(w,to) then {
                    seen+=to
                    open.enqueue(to)
                }
        }
        seen.toSet.asJava
    }

    def resolveSticks(w:World, pos:BlockPos):Set[BlockPos] =
    {
        val f1 = StickRegistry.getFrame(w, pos)
        if f1 == null then
            return Set.empty[BlockPos]

        val b = Set.newBuilder[BlockPos]

        for s <- 0 until 6 do {
            val side = EnumFacing.values()(s)
            if f1.stickOut(w, pos, side) then {
                val p2 = pos.offset(side)
                val f2 = StickRegistry.getFrame(w, p2)
                if f2 == null || f2.stickIn(w, p2, side.getOpposite) then
                    b += p2
            }
        }

        for stick <- f1.getAdditionalSticks.asScala do
            b += stick

        b.result()
    }
}
