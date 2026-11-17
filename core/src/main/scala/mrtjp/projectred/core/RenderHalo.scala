package mrtjp.projectred.core

import codechicken.lib.render.{BlockRenderer, CCRenderState}
import codechicken.lib.vec.*
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GlStateManager.*
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.util.math.BlockPos
import net.minecraft.world.World
import net.minecraftforge.client.event.RenderWorldLastEvent
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import org.lwjgl.opengl.GL11.*

object RenderHalo
{
    private var renderList = Vector[LightCache]()
    private val renderEntityPos = new Vector3
    private val vec = new Vector3

    private class LightCache(val pos:BlockPos, val color:Int, val cube:Cuboid6,
        val rgba:Option[Int] = None, val alpha:Int = 160) extends Ordered[LightCache]
    {
        def this(x:Int, y:Int, z:Int, c:Int, cube:Cuboid6) = this(new BlockPos(x, y, z), c, cube)

        private def renderDist = vec.set(pos.getX, pos.getY, pos.getZ).subtract(renderEntityPos).magSquared

        override def compare(o:LightCache) =
        {
            val ra = renderDist
            val rb = o.renderDist
            if ra == rb then 0 else if ra < rb then 1 else -1
        }
    }

    def addLight(pos:BlockPos, color:Int, box:Cuboid6): Unit =
    {
        renderList :+= new LightCache(pos, color, box)
    }

    def addMultiLight(pos:BlockPos, box:Cuboid6, signal:Array[Byte]):Unit = {
        val colour = BundledLightColour.blend(signal)
        if colour != 0 then renderList :+= new LightCache(pos,0,box,Some(colour),160)
    }

    def renderInventoryMultiHalo(box:Cuboid6, signal:Array[Byte], transform:Transformation):Unit = {
        val colour = BundledLightColour.blend(signal,inventory=true)
        if colour != 0 then {
            prepareRenderState()
            try renderRgbaHalo(box,colour,160,transform)
            finally restoreRenderState()
        }
    }

    @SubscribeEvent
    def onRenderWorldLast(event:RenderWorldLastEvent): Unit =
    {
        if renderList.isEmpty then return
        val w = Minecraft.getMinecraft.world
        val entity = Minecraft.getMinecraft.getRenderViewEntity
        renderEntityPos.set(entity.posX, entity.posY+entity.getEyeHeight, entity.posZ)

        renderList = renderList.sorted

        pushMatrix()
        // Adjust translation for camera movement between frames (using camra coordinates for numeric stability).
        translate(
             entity.posX-(entity.posX-entity.lastTickPosX)*event.getPartialTicks-entity.lastTickPosX,
             entity.posY-(entity.posY-entity.lastTickPosY)*event.getPartialTicks-entity.lastTickPosY,
             entity.posZ-(entity.posZ-entity.lastTickPosZ)*event.getPartialTicks-entity.lastTickPosZ
        )
        prepareRenderState()

        val it = renderList.iterator
        val max = if Configurator.lightHaloMax < 0 then renderList.size else Configurator.lightHaloMax

        var i = 0
        while i < max && it.hasNext do {
            val cc = it.next()
            renderHalo(w, cc)
            i += 1
        }
        renderList = Vector()

        restoreRenderState()
        popMatrix()
    }

    def prepareRenderState(): Unit =
    {
        enableBlend()
        blendFunc(GL_SRC_ALPHA, GL_ONE)
        disableTexture2D()
        disableLighting()
        enableCull()
        depthMask(false)

        val rs = CCRenderState.instance()
        rs.reset()
        rs.startDrawing(GL_QUADS, DefaultVertexFormats.ITEM)
    }

    def restoreRenderState(): Unit =
    {
        CCRenderState.instance().draw()
        depthMask(true)
        color(1, 1, 1, 1)
        enableCull()
        enableLighting()
        enableTexture2D()
        blendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        disableBlend()
    }

    private def renderHalo(world:World, cc:LightCache): Unit =
    {
        CCRenderState.instance().setBrightness(world, cc.pos)
        // Make sure to use camera coordinates for the halo transformation.
        val entity = Minecraft.getMinecraft.getRenderViewEntity
        renderRgbaHalo(cc.cube,cc.rgba.getOrElse(BundledLightColour.baseColour(cc.color)),cc.alpha,
            new Translation(cc.pos.getX-entity.posX, cc.pos.getY-entity.posY, cc.pos.getZ-entity.posZ))
    }

    def renderHalo(cuboid:Cuboid6, colour:Int, t:Transformation): Unit =
        renderRgbaHalo(cuboid,BundledLightColour.baseColour(colour,inventory=true),160,t)

    private def renderRgbaHalo(cuboid:Cuboid6, colour:Int, alpha:Int, t:Transformation):Unit =
    {
        val rs = CCRenderState.instance()
        rs.reset()
        rs.setPipeline(t)
        rs.baseColour = colour
        rs.alphaOverride = alpha
        BlockRenderer.renderCuboid(rs, cuboid, 0)
    }
}
