package mrtjp.projectred.exploration

import java.util.{Collections, List as JList}
import codechicken.lib.model.bakery.generation.ISimpleBlockBakery
import codechicken.lib.render.{CCModel, CCRenderState}
import codechicken.lib.render.buffer.BakingVertexBuffer
import codechicken.lib.texture.TextureUtils.IIconRegister
import codechicken.lib.vec.{Cuboid6, Vector3}
import codechicken.lib.vec.uv.IconTransformation
import net.minecraft.block.BlockWall
import net.minecraft.block.state.IBlockState
import net.minecraft.client.renderer.{GlStateManager, Tessellator}
import net.minecraft.client.renderer.block.model.BakedQuad
import net.minecraft.client.renderer.texture.{TextureAtlasSprite, TextureMap}
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.entity.Entity
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.ItemStack
import net.minecraft.util.{EnumFacing, ResourceLocation, SoundCategory, SoundEvent}
import net.minecraft.util.EnumFacing.{DOWN, UP}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, RayTraceResult}
import net.minecraft.world.{IBlockAccess, IWorldEventListener, World}
import net.minecraftforge.client.event.DrawBlockHighlightEvent
import net.minecraftforge.common.property.IExtendedBlockState
import net.minecraftforge.event.world.WorldEvent
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import org.lwjgl.opengl.GL11

private[exploration] object RenderDecorativeWall extends ISimpleBlockBakery with IIconRegister {
    import DecorativeWallShape.*

    private var sprites = Vector.empty[TextureAtlasSprite]

    // Visual arms end at the center. Selection and collision reach farther in.
    private val post = new Piece(box(4, 4, 12, 12, 16), Set(DOWN, UP), Set.empty)
    private val sides = directions.map { direction =>
        val inner = Set(direction.getOpposite)
        direction -> (
            new Piece(armBox(direction, 5, 8, 14), Set(DOWN, direction), inner),
            new Piece(armBox(direction, 5, 8, 16), Set(DOWN, UP, direction), inner))
    }.toMap

    private class Piece(bounds:AxisAlignedBB, culled:Set[EnumFacing], omitted:Set[EnumFacing]) {
        private val cuboid = new Cuboid6(new Vector3(bounds.minX, bounds.minY, bounds.minZ),
            new Vector3(bounds.maxX, bounds.maxY, bounds.maxZ))
        val faces = EnumFacing.VALUES.iterator.filterNot(omitted).map { face =>
            val model = CCModel.quadModel(4).generateBlock(0, cuboid, ~(1 << face.getIndex))
            model.computeNormals().shrinkUVs(.0005)
            (if culled(face) then face else null, model)
        }.toVector
    }

    override def handleState(state:IExtendedBlockState, access:IBlockAccess, pos:BlockPos):IExtendedBlockState =
        state.withProperty(ShapeProperty, Integer.valueOf(at(access, pos).key))

    private def shape(state:IExtendedBlockState):DecorativeWallShape =
        fromKey(Option(state.getValue(ShapeProperty)).fold(1)(_.intValue()))

    def modelKey(state:IExtendedBlockState):String =
        s"projectred:stone_wall,${state.getBlock.getMetaFromState(state)},${shape(state).key}"

    override def registerIcons(map:TextureMap):Unit =
        sprites = DecorativeStoneDefs.values.map { variant =>
            map.registerSprite(new ResourceLocation("projectred", "blocks/world/" + variant.getVariantName))
        }.toVector

    override def getParticleTexture(state:IExtendedBlockState):TextureAtlasSprite =
        sprites(state.getBlock.getMetaFromState(state))

    override def bakeItemQuads(face:EnumFacing, stack:ItemStack):JList[BakedQuad] =
        Collections.emptyList[BakedQuad]() // The wall item keeps its atlas model.

    override def bakeQuads(face:EnumFacing, state:IExtendedBlockState):JList[BakedQuad] = {
        val wall = shape(state)
        val geometry = (if wall.post then Vector(post) else Vector.empty) ++ directions.flatMap { direction =>
            wall.side(direction) match {
                case WallSide.Low => Some(sides(direction)._1)
                case WallSide.Tall => Some(sides(direction)._2)
                case WallSide.None => None
            }
        }
        val buffer = BakingVertexBuffer.create()
        val ccrs = CCRenderState.instance()
        val icon = new IconTransformation(getParticleTexture(state))
        ccrs.reset()
        ccrs.startDrawing(GL11.GL_QUADS, DefaultVertexFormats.ITEM, buffer)
        for piece <- geometry; (side, model) <- piece.faces if side == face do model.render(ccrs, icon)
        buffer.finishDrawing()
        buffer.bake()
    }

    @SubscribeEvent
    def watchWorld(event:WorldEvent.Load):Unit =
        if event.getWorld.isRemote then event.getWorld.addEventListener(new WallRenderListener)

    // A changed cap can change the post of every wall below it. Vanilla 1.12
    // marks only nearby render sections dirty for a single block update.
    private class WallRenderListener extends IWorldEventListener {
        override def notifyBlockUpdate(world:World, pos:BlockPos, previous:IBlockState, next:IBlockState, flags:Int):Unit = {
            for column <- pos +: directions.map(pos.offset(_)) if world.isBlockLoaded(column) do {
                var cursor = if world.getBlockState(column).getBlock.isInstanceOf[BlockWall] then column else column.down()
                var lowest:BlockPos = null
                while cursor.getY >= 0 && world.getBlockState(cursor).getBlock.isInstanceOf[BlockWall] do {
                    if world.getBlockState(cursor).getBlock.isInstanceOf[BlockDecorativeWall] then lowest = cursor
                    cursor = cursor.down()
                }
                if lowest != null && lowest.getY < pos.getY - 1 then world.markBlockRangeForRenderUpdate(lowest, column)
            }
        }

        override def notifyLightSet(pos:BlockPos):Unit = ()
        override def markBlockRangeForRenderUpdate(x1:Int, y1:Int, z1:Int, x2:Int, y2:Int, z2:Int):Unit = ()
        override def playSoundToAllNearExcept(player:EntityPlayer, sound:SoundEvent, category:SoundCategory,
                                              x:Double, y:Double, z:Double, volume:Float, pitch:Float):Unit = ()
        override def playRecord(sound:SoundEvent, pos:BlockPos):Unit = ()
        override def spawnParticle(id:Int, ignoreRange:Boolean, x:Double, y:Double, z:Double,
                                   vx:Double, vy:Double, vz:Double, params:Int*):Unit = ()
        override def spawnParticle(id:Int, ignoreRange:Boolean, important:Boolean, x:Double, y:Double, z:Double,
                                   vx:Double, vy:Double, vz:Double, params:Int*):Unit = ()
        override def onEntityAdded(entity:Entity):Unit = ()
        override def onEntityRemoved(entity:Entity):Unit = ()
        override def broadcastSound(id:Int, pos:BlockPos, data:Int):Unit = ()
        override def playEvent(player:EntityPlayer, id:Int, pos:BlockPos, data:Int):Unit = ()
        override def sendBlockBreakProgress(breaker:Int, pos:BlockPos, progress:Int):Unit = ()
    }

    @SubscribeEvent
    def drawOutline(event:DrawBlockHighlightEvent):Unit = {
        val hit = event.getTarget
        if hit == null || hit.typeOfHit != RayTraceResult.Type.BLOCK then return
        val pos = hit.getBlockPos
        val player = event.getPlayer
        val world = player.world
        if !world.getWorldBorder.contains(pos) then return
        world.getBlockState(pos).getBlock match {
            case wall:BlockDecorativeWall =>
                val frame = event.getPartialTicks
                val x = pos.getX - (player.lastTickPosX + (player.posX - player.lastTickPosX) * frame)
                val y = pos.getY - (player.lastTickPosY + (player.posY - player.lastTickPosY) * frame)
                val z = pos.getZ - (player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * frame)
                val tessellator = Tessellator.getInstance()
                val buffer = tessellator.getBuffer
                GlStateManager.enableBlend()
                GlStateManager.tryBlendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO)
                GlStateManager.glLineWidth(2F)
                GlStateManager.disableTexture2D()
                GlStateManager.depthMask(false)
                try {
                    buffer.begin(GL11.GL_LINES, DefaultVertexFormats.POSITION_COLOR)
                    for (a, b) <- wall.shapeAt(world, pos).outlineEdges do {
                        buffer.pos(x + a.x, y + a.y, z + a.z).color(0F, 0F, 0F, .4F).endVertex()
                        buffer.pos(x + b.x, y + b.y, z + b.z).color(0F, 0F, 0F, .4F).endVertex()
                    }
                    tessellator.draw()
                    event.setCanceled(true)
                } finally {
                    GlStateManager.depthMask(true)
                    GlStateManager.enableTexture2D()
                    GlStateManager.disableBlend()
                }
            case _ =>
        }
    }
}
