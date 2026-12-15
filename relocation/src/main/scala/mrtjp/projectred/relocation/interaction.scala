/*
 * Collision and picking against blocks that are animating during a frame move.
 *
 * Moving blocks stay in their source cells until the move is finalized. The reference (1.21.1)
 * shifts their collision shapes by the movement offset with a BlockCollisions mixin and ray-traces
 * against them at their animated position with a BlockGetter mixin. This port has no mixins, so:
 *  - collision: Forge's GetCollisionBoxesEvent (posted on both sides from every block collision
 *    query) drops the boxes the moving blocks added at their source cells and adds the same boxes
 *    shifted by the current movement offset;
 *  - picking (client only; the server trusts the picked block position): the client's
 *    objectMouseOver is corrected right after each vanilla pick.
 */
package mrtjp.projectred.relocation

import java.util.{ArrayList as JAList, List as JList}

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.WorldClient
import net.minecraft.client.renderer.{GlStateManager, RenderGlobal}
import net.minecraft.client.tutorial.Tutorial
import net.minecraft.block.material.Material
import net.minecraft.entity.Entity
import net.minecraft.item.ItemStack
import net.minecraft.util.{EnumFacing, MouseHelper, MovementInput}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, RayTraceResult, Vec3d}
import net.minecraft.world.{GameType, World}
import net.minecraftforge.client.event.DrawBlockHighlightEvent
import net.minecraftforge.event.world.GetCollisionBoxesEvent
import net.minecraftforge.fml.relauncher.ReflectionHelper

import scala.jdk.CollectionConverters.*

object MovingCollision
{
    private val busy = new ThreadLocal[java.lang.Boolean] {
        override def initialValue():java.lang.Boolean = java.lang.Boolean.FALSE
    }

    /** Structures moving in `w` on the side of `w`, or null. Never creates bookkeeping. */
    def activeStructs(w:World):WorldStructs =
    {
        if w == null || w.provider == null then return null
        val ws = MovementManager.relocationMap(w.isRemote).getOrElse(w.provider.getDimension, null)
        if ws == null || ws.isEmpty then null else ws
    }

    def onGetCollisionBoxes(e:GetCollisionBoxesEvent):Unit =
    {
        val ws = activeStructs(e.getWorld)
        if ws == null || busy.get.booleanValue then return
        busy.set(java.lang.Boolean.TRUE)
        try for s <- ws.structs do adjust(e.getWorld, s, e.getAabb, e.getCollisionBoxesList, e.getEntity)
        finally busy.set(java.lang.Boolean.FALSE)
    }

    private def adjust(w:World, s:BlockStruct, query:AxisAlignedBB, list:JList[AxisAlignedBB], entity:Entity):Unit =
    {
        val bounds = s.movingBounds
        if bounds == null || s.rows.isEmpty then return
        val dir = s.moveDir.getDirectionVec
        val d = s.movedDistance
        val ox = dir.getX*d; val oy = dir.getY*d; val oz = dir.getZ*d

        // Blocks may add boxes up to half a block outside their cell (fences, walls), and the world
        // only queries cells within one block of the box, so both tests use a one block margin.
        val fromSource = bounds.grow(1).intersects(query)
        val shifted = query.offset(-ox, -oy, -oz)
        val toTarget = bounds.grow(1).intersects(shifted)
        if !fromSource && !toTarget then return

        def near(b:BlockPos, q:AxisAlignedBB) =
            q.minX < b.getX+2 && q.maxX > b.getX-1 &&
            q.minY < b.getY+2 && q.maxY > b.getY-1 &&
            q.minZ < b.getZ+2 && q.maxZ > b.getZ-1

        val tmp = new JAList[AxisAlignedBB]()
        for b <- s.preMoveBlocks do {
            val removeHere = fromSource && near(b, query)
            val addHere = toTarget && near(b, shifted)
            if removeHere || addHere then {
                val state = w.getBlockState(b)
                if state.getMaterial != Material.AIR then {
                    if removeHere then {
                        // Same arguments as the world's own pass, so the boxes compare equal.
                        tmp.clear()
                        state.addCollisionBoxToList(w, b, query, tmp, entity, false)
                        for bb <- tmp.asScala do list.remove(bb)
                    }
                    if addHere then {
                        tmp.clear()
                        state.addCollisionBoxToList(w, b, shifted, tmp, entity, false)
                        for bb <- tmp.asScala do list.add(bb.offset(ox, oy, oz))
                    }
                }
            }
        }
    }
}

object MovingPick
{
    private def mc = Minecraft.getMinecraft

    /** Offset the moving blocks are drawn at, matching [[MovingRenderer.renderOffset]] clamped like the renderer. */
    def drawOffset(s:BlockStruct, partial:Float):Vec3d =
    {
        val v = MovingRenderer.renderOffset(s, partial)
        def c(x:Double) = math.max(-1D, math.min(1D, x))
        new Vec3d(c(v.x), c(v.y), c(v.z))
    }

    /** The structure and offset of a block that is moving at `pos`, if any. */
    private def movingAt(ws:WorldStructs, pos:BlockPos):BlockStruct =
        ws.structs.find(_.preMoveBlocks.contains(pos)).orNull

    /**
      * Re-targets the client's mouse-over so moving blocks are picked where they are drawn
      * rather than in their source cells. Cheap no-op when nothing moves.
      */
    def fixPick(partial:Float):Unit =
    {
        val world = mc.world
        val ws = MovingCollision.activeStructs(world)
        if ws == null then return
        val viewer = mc.getRenderViewEntity
        if viewer == null || mc.playerController == null then return

        val reach = mc.playerController.getBlockReachDistance.toDouble
        val eye = viewer.getPositionEyes(partial)
        val look = viewer.getLook(partial)
        val end = eye.add(look.x*reach, look.y*reach, look.z*reach)

        val current = mc.objectMouseOver
        // A vanilla hit on a moving block's source cell is not where that block is drawn: trace on past it.
        val base =
            if current != null && current.typeOfHit == RayTraceResult.Type.BLOCK && ws.contains(current.getBlockPos)
            then traceIgnoringMoving(world, ws, eye, end)
            else current

        var bestDist =
            if base != null && base.typeOfHit != RayTraceResult.Type.MISS && base.hitVec != null
            then base.hitVec.squareDistanceTo(eye) else Double.MaxValue
        var best:RayTraceResult = null

        for s <- ws.structs if s.movingBounds != null do {
            val off = drawOffset(s, partial)
            val from = eye.subtract(off)
            val to = end.subtract(off)
            val reachable = s.movingBounds.grow(1)
            if reachable.contains(from) || reachable.calculateIntercept(from, to) != null then
                for b <- s.preMoveBlocks do {
                    val state = world.getBlockState(b)
                    if state.getMaterial != Material.AIR && state.getBlock.canCollideCheck(state, false) then {
                        val hit = state.collisionRayTrace(world, b, from, to)
                        if hit != null && hit.typeOfHit == RayTraceResult.Type.BLOCK then {
                            val dist = hit.hitVec.squareDistanceTo(from)
                            if dist < bestDist then {
                                bestDist = dist
                                // hitVec stays relative to the block's real cell so hit coordinates
                                // sent with a use-item packet are the ones the block expects.
                                best = new RayTraceResult(hit.hitVec, hit.sideHit, b)
                            }
                        }
                    }
                }
        }

        if best != null then {
            mc.objectMouseOver = best
            mc.pointedEntity = null
        } else if base ne current then {
            mc.objectMouseOver =
                if base != null then base
                else new RayTraceResult(RayTraceResult.Type.MISS, end, EnumFacing.getFacingFromVector(look.x.toFloat, look.y.toFloat, look.z.toFloat), new BlockPos(end))
        }
    }

    /** World ray trace (as the vanilla pick does it) that passes through blocks which are moving. */
    private def traceIgnoringMoving(world:World, ws:WorldStructs, eye:Vec3d, end:Vec3d):RayTraceResult =
    {
        val dir = end.subtract(eye).normalize()
        var start = eye
        var i = 0
        while i < 32 do {
            val hit = world.rayTraceBlocks(start, end, false, false, true)
            if hit == null || hit.typeOfHit != RayTraceResult.Type.BLOCK || !ws.contains(hit.getBlockPos) then return hit
            // Leave the moving block's cell and continue from just beyond its far side.
            val exit = new AxisAlignedBB(hit.getBlockPos).calculateIntercept(end, start)
            if exit == null then return null
            start = exit.hitVec.add(dir.x*1e-4, dir.y*1e-4, dir.z*1e-4)
            i += 1
        }
        null
    }

    /** Draws the block outline of a picked moving block where the block is drawn. */
    def onDrawHighlight(e:DrawBlockHighlightEvent):Unit =
    {
        val target = e.getTarget
        if target == null || target.typeOfHit != RayTraceResult.Type.BLOCK || e.getSubID != 0 then return
        val player = e.getPlayer
        if player == null then return
        val world = player.world
        val ws = MovingCollision.activeStructs(world)
        if ws == null then return
        val pos = target.getBlockPos
        val s = movingAt(ws, pos)
        if s == null then return

        e.setCanceled(true)
        val state = world.getBlockState(pos)
        if state.getMaterial == Material.AIR || !world.getWorldBorder.contains(pos) then return

        val partial = e.getPartialTicks
        val off = drawOffset(s, partial)
        val dx = player.lastTickPosX+(player.posX-player.lastTickPosX)*partial
        val dy = player.lastTickPosY+(player.posY-player.lastTickPosY)*partial
        val dz = player.lastTickPosZ+(player.posZ-player.lastTickPosZ)*partial

        GlStateManager.enableBlend()
        GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
            GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO)
        GlStateManager.glLineWidth(2.0F)
        GlStateManager.disableTexture2D()
        GlStateManager.depthMask(false)
        RenderGlobal.drawSelectionBoundingBox(state.getSelectedBoundingBox(world, pos).grow(0.002)
            .offset(off.x-dx, off.y-dy, off.z-dz), 0, 0, 0, 0.4F)
        GlStateManager.depthMask(true)
        GlStateManager.enableTexture2D()
        GlStateManager.disableBlend()
    }

    private var tutorialHookInstalled = false

    def isTutorialHookInstalled:Boolean = tutorialHookInstalled

    /**
      * Minecraft#runTick refreshes objectMouseOver and immediately hands it to Tutorial#onMouseHover
      * before processing clicks, with no Forge event in between. Wrapping the tutorial is the only
      * mixin-free place to correct that pick before it is used for attacking, mining or using.
      */
    def installTutorialHook():Unit =
    {
        if tutorialHookInstalled then return
        try {
            val field = ReflectionHelper.findField(classOf[Minecraft], "tutorial", "field_193035_aW")
            field.get(mc) match {
                case _:PickingTutorial => tutorialHookInstalled = true
                case parent:Tutorial =>
                    field.set(mc, new PickingTutorial(mc, parent))
                    tutorialHookInstalled = true
                case _ =>
            }
        } catch {
            case t:Throwable =>
                org.apache.logging.log4j.LogManager.getLogger("projectred-relocation").warn("Could not hook block picking for moving frames; clicks on moving blocks fall back to mouse-event correction", t)
        }
    }
}

/** Delegates everything to the game's own tutorial; corrects the pick before the tick uses it. */
class PickingTutorial(mc:Minecraft, val parent:Tutorial) extends Tutorial(mc)
{
    override def handleMovement(input:MovementInput):Unit = parent.handleMovement(input)
    override def handleMouse(mouse:MouseHelper):Unit = parent.handleMouse(mouse)
    override def onMouseHover(world:WorldClient, result:RayTraceResult):Unit =
    {
        try MovingPick.fixPick(1.0F)
        catch { case _:RuntimeException => }
        parent.onMouseHover(world, mc.objectMouseOver)
    }
    override def onHitBlock(world:WorldClient, pos:BlockPos, state:net.minecraft.block.state.IBlockState, progress:Float):Unit =
        parent.onHitBlock(world, pos, state, progress)
    override def openInventory():Unit = parent.openInventory()
    override def handleSetSlot(stack:ItemStack):Unit = parent.handleSetSlot(stack)
    override def stop():Unit = parent.stop()
    override def reload():Unit = parent.reload()
    override def update():Unit = parent.update()
    override def setStep(step:net.minecraft.client.tutorial.TutorialSteps):Unit = parent.setStep(step)
    override def getMinecraft:Minecraft = parent.getMinecraft
    override def getGameType:GameType = parent.getGameType
}
