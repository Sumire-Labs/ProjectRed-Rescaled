/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.expansion

import mrtjp.projectred.core.UnlistedState
import codechicken.lib.model.bakery.SimpleBlockRenderer
import codechicken.lib.vec.uv.{MultiIconTransformation, UVTransformation}
import codechicken.multipart.IRedstoneConnector
import mrtjp.core.world.WorldLib
import mrtjp.projectred.ProjectRedExpansion
import net.minecraft.client.renderer.texture.{TextureAtlasSprite, TextureMap}
import net.minecraft.init.{Blocks, SoundEvents}
import net.minecraft.item.ItemStack
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.math.BlockPos
import net.minecraft.util.{EnumFacing, ResourceLocation, SoundCategory}
import net.minecraft.world.IBlockAccess
import net.minecraftforge.common.property.IExtendedBlockState

class TileFireStarter extends TileMachine with TActiveDevice with IRedstoneConnector
{
    override def getBlock = ProjectRedExpansion.machine2

    override def doesRotate = false
    override def doesOrient = true

    override def onActivate(): Unit =
    {
        val pos = getPos.offset(EnumFacing.VALUES(side^1))
        if world.isAirBlock(pos) && Blocks.FIRE.canPlaceBlockAt(world, pos) then
        {
            world.playSound(null, pos.getX + 0.5D, pos.getY + 0.5D, pos.getZ + 0.5D, SoundEvents.ITEM_FLINTANDSTEEL_USE, SoundCategory.BLOCKS, 1.0F, world.rand.nextFloat*0.4F+0.8F)
            world.setBlockState(pos, Blocks.FIRE.getDefaultState, 11)
        }
    }

    override def onDeactivate(): Unit =
    {
        val pos = getPos.offset(EnumFacing.VALUES(side^1))
        val s = world.getBlockState(pos)
        if s.getBlock == Blocks.FIRE || s.getBlock == Blocks.PORTAL then
            world.setBlockState(pos, Blocks.AIR.getDefaultState, 11)
    }

    override def isFireSource(s:Int) = active && s == (side ^ 1)

    override def getConnectionMask(side:Int) = if (side^1) == this.side then 0 else 0x1F
    override def weakPowerLevel(side:Int, mask:Int) = 0
}

object RenderFireStarter extends SimpleBlockRenderer
{
    import java.lang.{Boolean as JBool, Integer as JInt}

    import org.apache.commons.lang3.tuple.Triple
    import mrtjp.projectred.expansion.BlockProperties.*

    var bottom:TextureAtlasSprite = scala.compiletime.uninitialized
    var bottomActive:TextureAtlasSprite = scala.compiletime.uninitialized
    var side1A:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2A:TextureAtlasSprite = scala.compiletime.uninitialized
    var topA:TextureAtlasSprite = scala.compiletime.uninitialized
    var side1B:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2B:TextureAtlasSprite = scala.compiletime.uninitialized
    var topB:TextureAtlasSprite = scala.compiletime.uninitialized

    var iconT1: UVTransformation = scala.compiletime.uninitialized
    var iconT2: UVTransformation = scala.compiletime.uninitialized

    override def handleState(state: IExtendedBlockState, world: IBlockAccess, pos: BlockPos): IExtendedBlockState = world.getTileEntity(pos) match {
        case t:TActiveDevice => {
            var s = state
            s = s.withProperty(UNLISTED_SIDE_PROPERTY, t.side.asInstanceOf[JInt])
            s = s.withProperty(UNLISTED_ROTATION_PROPERTY, t.rotation.asInstanceOf[JInt])
            s = s.withProperty(UNLISTED_ACTIVE_PROPERTY, t.active.asInstanceOf[JBool])
            s.withProperty(UNLISTED_POWERED_PROPERTY, t.powered.asInstanceOf[JBool])
        }
        case _ => state
    }

    override def getWorldTransforms(state: IExtendedBlockState) = {
        val side = UnlistedState.value(state, UNLISTED_SIDE_PROPERTY)
        val rotation = UnlistedState.value(state, UNLISTED_ROTATION_PROPERTY)
        val active = UnlistedState.value(state, UNLISTED_ACTIVE_PROPERTY).asInstanceOf[Boolean]
        Triple.of(side, rotation, if active then iconT2 else iconT1)
    }

    override def getItemTransforms(stack:ItemStack) = Triple.of(0, 0, iconT1)

    override def shouldCull() = true
    override def getParticleTexture(state: IExtendedBlockState) =
        if java.lang.Boolean.TRUE == UnlistedState.value(state, UNLISTED_ACTIVE_PROPERTY) then side1B else side1A


    def getIcon(s:Int, meta:Int) = s match
    {
        case 0 => bottom
        case 1 => topA
        case 2 => side1A
        case 3 => side1A
        case 4 => side2A
        case 5 => side2A
        case _ => bottom
    }

    override def registerIcons(reg:TextureMap): Unit =
    {
        def register(s:String) = reg.registerSprite(new ResourceLocation(s"projectred:blocks/mechanical/fire/$s"))
        bottom = register("bottom")
        bottomActive = register("bottom_active")

        side1A = register("side1A")
        side2A = register("side2A")
        topA = register("topA")

        side1B = register("side1B")
        side2B = register("side2B")
        topB = register("topB")

        iconT1 = new MultiIconTransformation(bottom, topA, side1A, side1A, side2A, side2A)
        iconT2 = new MultiIconTransformation(bottomActive, topB, side1B, side1B, side2B, side2B)
    }
}
