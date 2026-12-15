/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.relocation

import net.minecraftforge.client.event.{DrawBlockHighlightEvent, EntityViewRenderEvent, MouseEvent, RenderWorldLastEvent}
import net.minecraftforge.event.world.{ChunkEvent,ChunkWatchEvent, GetCollisionBoxesEvent, WorldEvent}
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import net.minecraftforge.fml.common.gameevent.TickEvent
import net.minecraftforge.fml.relauncher.{Side, SideOnly}

object RelocationEventHandler
{
    @SubscribeEvent
    def chunkUnload(event:ChunkEvent.Unload):Unit =
        MovementManager.onChunkUnload(event.getWorld,event.getChunk.getPos)
    @SubscribeEvent
    def worldUnload(event:WorldEvent.Unload): Unit =
    {
        RelocationSPH.onWorldUnload(event.getWorld)
        MovementManager.onWorldUnload(event.getWorld)
    }

    @SubscribeEvent
    def chunkWatch(event:ChunkWatchEvent.Watch): Unit =
    {
        RelocationSPH.onChunkWatch(event.getPlayer, event.getChunk)
    }

    @SubscribeEvent
    def chunkUnwatch(event:ChunkWatchEvent.UnWatch): Unit =
    {
        RelocationSPH.onChunkUnWatch(event.getPlayer, event.getChunk)
    }

    @SubscribeEvent
    def serverTick(event:TickEvent.ServerTickEvent): Unit =
    {
        if event.phase == TickEvent.Phase.END then {
            RelocationSPH.onTickEnd()
        }
    }

    @SubscribeEvent
    def worldTick(event:TickEvent.WorldTickEvent): Unit =
    {
        if !event.world.isRemote && event.phase==TickEvent.Phase.END then
            MovementManager.onWorldTick(event.world)
    }

    /** Both sides: moving blocks collide where they are animated, not in their source cells. */
    @SubscribeEvent
    def collisionBoxes(event:GetCollisionBoxesEvent): Unit =
        MovingCollision.onGetCollisionBoxes(event)
}

object RelocationClientEventHandler
{
    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def worldUnload(event:WorldEvent.Unload):Unit =
        if event.getWorld.isRemote then MovingRenderer.onWorldUnload(event.getWorld)

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def onRenderTick(e:TickEvent.RenderTickEvent): Unit =
    {
        //    if (e.phase == TickEvent.Phase.START)
        //      MovingRenderer.onPreRenderTick(e.renderTickTime)
        //    else MovingRenderer.onPostRenderTick()
    }

    /** Runs every frame right after EntityRenderer#renderWorld refreshed the pick, before the outline is drawn. */
    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def onCameraSetup(e:EntityViewRenderEvent.CameraSetup): Unit =
        MovingPick.fixPick(e.getRenderPartialTicks.toFloat)

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def onDrawHighlight(e:DrawBlockHighlightEvent): Unit =
        MovingPick.onDrawHighlight(e)

    /** Fallback when the tick-time pick hook could not be installed: clicks still post a mouse event first. */
    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def onMouse(e:MouseEvent): Unit =
        if !MovingPick.isTutorialHookInstalled then MovingPick.fixPick(1.0F)

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def onRenderWorld(e:RenderWorldLastEvent): Unit =
    {
        MovingRenderer.onPreRenderTick(e.getPartialTicks)
        MovingRenderer.onRenderWorldEvent()
        MovingRenderer.onPostRenderTick()
    }

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def clientTick(event:TickEvent.ClientTickEvent): Unit =
    {
        val mc=net.minecraft.client.Minecraft.getMinecraft
        if event.phase == TickEvent.Phase.END && mc.world!=null && !mc.isGamePaused then
            MovementManager.onWorldTick(mc.world)
    }

    @SubscribeEvent
    @SideOnly(Side.CLIENT)
    def worldTick(event:TickEvent.WorldTickEvent): Unit =
    {
        //    if (event.phase == TickEvent.Phase.END)
        //      MovementManager2.onTick(true)
    }
}
