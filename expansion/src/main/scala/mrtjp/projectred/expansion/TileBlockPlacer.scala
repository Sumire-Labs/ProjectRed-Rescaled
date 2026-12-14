/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.expansion

import mrtjp.projectred.core.UnlistedState
import java.util.UUID

import codechicken.lib.colour.EnumColour
import codechicken.lib.data.MCDataInput
import codechicken.lib.gui.GuiDraw
import codechicken.lib.model.bakery.SimpleBlockRenderer
import mrtjp.core.world.WorldLib
import codechicken.lib.texture.TextureUtils
import codechicken.lib.vec.uv.{MultiIconTransformation, UVTransformation}
import mrtjp.core.item.ItemKey
import codechicken.multipart.IRedstoneConnector
import com.mojang.authlib.GameProfile
import mrtjp.core.block.TTileOrient
import mrtjp.core.gui.*
import mrtjp.core.inventory.{InvWrapper, TInventory, TInventoryCapablilityTile}
import mrtjp.core.vec.Point
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.api.{IFrame, IRelocationAPI}
import mrtjp.projectred.expansion.TileBlockPlacer.*
import net.minecraft.client.renderer.texture.{TextureAtlasSprite, TextureMap}
import net.minecraft.client.resources.I18n
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, Vec3d}
import net.minecraft.util.{EnumActionResult, EnumFacing, EnumHand, ResourceLocation}
import net.minecraft.world.{IBlockAccess, World, WorldServer}
import net.minecraftforge.common.ForgeHooks
import net.minecraftforge.common.capabilities.Capability
import net.minecraftforge.common.property.IExtendedBlockState
import net.minecraftforge.common.util.FakePlayer
import net.minecraftforge.event.ForgeEventFactory
import net.minecraftforge.fml.common.eventhandler.Event
import net.minecraftforge.fml.relauncher.{Side, SideOnly}


class TileBlockPlacer extends TileMachine with TActiveDevice with TInventory with TInventoryCapablilityTile with IRedstoneConnector with TNonStickableFrontFace
{
    override def save(tag:NBTTagCompound): Unit =
    {
        super.save(tag)
        saveInv(tag)
    }

    override def load(tag:NBTTagCompound): Unit =
    {
        super.load(tag)
        clear()
        loadInv(tag)
    }

    override def getDisplayName = super.getDisplayName
    override def getBlock = ProjectRedExpansion.machine2
    override def doesRotate = false
    override def doesOrient = false

    override protected val storage = Array.fill(9)(ItemStack.EMPTY)//new Array[ItemStack](9)

    override def getInventoryStackLimit = 64

    override def getName = "block_placer"

    private var deployerPlayer: DeployerPlayer = null
    private var deploying = false
    private var removedDuringDeployment = false

    override def onBlockRemoval(): Unit = {
        super.onBlockRemoval()
        if deploying then removedDuringDeployment = true
        else dropInvContents(world, getPos)
    }

    override def onBlockActivated(player:EntityPlayer, actside:Int):Boolean = {
        if super.onBlockActivated(player, actside) then return true
        if !world.isRemote then
            GuiBlockPlacer.open(player, createContainer(player), _.writePos(getPos))
        true
    }

    def createContainer(player:EntityPlayer) = new ContainerBlockPlacer(player, this)

    override def onActivate(): Unit = {
        val forward = EnumFacing.VALUES(side ^ 1)
        val target = getPos.offset(forward)
        if world.isRemote || deploying || !world.isBlockLoaded(target) then return

        if deployerPlayer == null || deployerPlayer.world != world then
            deployerPlayer = new DeployerPlayer(world.asInstanceOf[WorldServer])
        val player = deployerPlayer
        val inventory = player.inventory
        deploying = true
        try {
            inventory.clear()
            for slot <- 0 until 9 do inventory.setInventorySlotContents(slot, getStackInSlot(slot).copy())
            val eye = new Vec3d(getPos).add(0.5, 0.5, 0.5)
                .add(forward.getXOffset * 0.9, forward.getYOffset * 0.9, forward.getZOffset * 0.9)
            val (pitch, yaw) = lookAngles(forward.getIndex)
            player.setLocationAndAngles(eye.x, eye.y - player.getEyeHeight, eye.z, yaw, pitch)

            var used = false
            for slot <- 0 until 9 if !used && !removedDuringDeployment do {
                inventory.currentItem = slot
                if !player.getHeldItemMainhand.isEmpty then
                    used = interactWithEntity(player, target) || interactWithBlock(player, target, forward.getOpposite)
            }
        } catch {
            case scala.util.control.NonFatal(error) =>
                mrtjp.projectred.ProjectRedCore.log.warn(s"Deployer interaction at ${getPos} failed", error)
        } finally {
            try {
                // Preserve remainders even when a mod throws after changing the held stack.
                for slot <- 0 until 9 do {
                    val stack = inventory.getStackInSlot(slot)
                    if !ItemStack.areItemStacksEqual(getStackInSlot(slot), stack) then setInventorySlotContents(slot, stack)
                }
                lazy val storage = InvWrapper.wrapInternal(this)
                for slot <- 9 until inventory.getSizeInventory do {
                    val extra = inventory.getStackInSlot(slot)
                    if !extra.isEmpty then {
                        extra.shrink(storage.injectItem(ItemKey.get(extra), extra.getCount))
                        if !extra.isEmpty then WorldLib.dropItem(world, getPos, extra)
                    }
                }
            } finally {
                player.resetActiveHand()
                inventory.clear()
                deploying = false
                if removedDuringDeployment then {
                    removedDuringDeployment = false
                    dropInvContents(world, getPos)
                }
            }
        }
    }

    private def interactWithEntity(player: DeployerPlayer, pos: BlockPos): Boolean = {
        val hit = new Vec3d(pos).add(0.5, 0.5, 0.5)
        val hand = EnumHand.MAIN_HAND
        val entities = world.getEntitiesWithinAABBExcludingEntity(player, new AxisAlignedBB(pos)).iterator()
        while entities.hasNext do {
            val entity = entities.next()
            if player.interactOn(entity, hand) == EnumActionResult.SUCCESS then return true
            val relative = hit.subtract(entity.posX, entity.posY, entity.posZ)
            val eventResult = ForgeHooks.onInteractEntityAt(player, entity, relative, hand)
            if eventResult != null then return eventResult == EnumActionResult.SUCCESS
            if entity.applyPlayerInteraction(player, relative, hand) == EnumActionResult.SUCCESS then return true
        }
        false
    }

    private def interactWithBlock(player: DeployerPlayer, pos: BlockPos, face: EnumFacing): Boolean = {
        import EnumActionResult.*
        val hand = EnumHand.MAIN_HAND
        val hit = new Vec3d(pos).add(0.5, 0.5, 0.5)
        val event = ForgeHooks.onRightClickBlock(player, hand, pos, face, hit)
        if event.isCanceled then return event.getCancellationResult == SUCCESS

        val itemAllowed = event.getUseItem != Event.Result.DENY
        if itemAllowed then {
            val first = player.getHeldItemMainhand.onItemUseFirst(player, world, pos, hand, face, 0.5F, 0.5F, 0.5F)
            if first != PASS then return first == SUCCESS
        }

        val state = world.getBlockState(pos)
        if event.getUseBlock != Event.Result.DENY &&
            state.getBlock.onBlockActivated(world, pos, state, player, hand, face, 0.5F, 0.5F, 0.5F) then return true
        if !itemAllowed then return false

        val held = player.getHeldItemMainhand
        val before = held.copy()
        if held.onItemUse(player, world, pos, hand, face, 0.5F, 0.5F, 0.5F) == SUCCESS then {
            if !before.isEmpty && held.isEmpty then ForgeEventFactory.onPlayerDestroyItem(player, before, hand)
            return true
        }
        // The newer Deployer plants into the open block in front of it. Seeds of this
        // version only accept a click on the top of the soil below that block.
        if !held.isEmpty && held.getItem.isInstanceOf[net.minecraftforge.common.IPlantable] && face != EnumFacing.DOWN &&
            world.getBlockState(pos).getBlock.isReplaceable(world, pos) &&
            held.onItemUse(player, world, pos.down(), hand, EnumFacing.UP, 0.5F, 1.0F, 0.5F) == SUCCESS then {
            if held.isEmpty then ForgeEventFactory.onPlayerDestroyItem(player, before, hand)
            return true
        }
        val itemEvent = ForgeHooks.onItemRightClick(player, hand)
        if itemEvent != null then return itemEvent == SUCCESS
        if held.isEmpty then return false

        val result = held.useItemRightClick(world, player, hand)
        if result.getType == SUCCESS then {
            player.setHeldItem(hand, result.getResult)
            if !before.isEmpty && result.getResult.isEmpty then ForgeEventFactory.onPlayerDestroyItem(player, before, hand)
            player.releaseUse()
            true
        } else false
    }
    override def getConnectionMask(side:Int) = if (side^1) == this.side then 0 else 0x1F
    override def weakPowerLevel(side:Int, mask:Int) = 0

    override def hasCapability(capability: Capability[?], facing: EnumFacing): Boolean = {
        if capability == IRelocationAPI.FRAME_CAPABILITY then return true
        super.hasCapability(capability, facing)
    }

    override def getCapability[T](capability: Capability[T], facing: EnumFacing): T = {
        if capability == IRelocationAPI.FRAME_CAPABILITY then return this.asInstanceOf[T]
        super.getCapability(capability, facing)
    }
}

trait TNonStickableFrontFace extends TTileOrient with IFrame
{
    override def stickOut(w:World, pos:BlockPos, side:EnumFacing) = false
    override def stickIn(w:World, pos:BlockPos, side:EnumFacing) = (this.side^1) != side.getIndex
}

object TileBlockPlacer {
    private val profile = new GameProfile(UUID.fromString("6140461b-e5b4-41ba-beb1-dce616e6abc0"), "[ProjectRed]")

    private val lookAngles = Seq((90F, 0F), (-90F, 0F), (0F, 180F), (0F, 0F), (0F, 90F), (0F, 270F))

    private class DeployerPlayer(world: WorldServer) extends FakePlayer(world, profile) {
        def releaseUse(): Unit = if isHandActive then {
            activeItemStackUseCount = 0
            stopActiveHand()
        }
    }
}
class ContainerBlockPlacer(p:EntityPlayer, tile:TileBlockPlacer) extends mrtjp.projectred.core.TileContainer(tile)
{
    {
        var s = 0
        for (x, y) <- GuiLib.createSlotGrid(62, 18, 3, 3, 0, 0) do
        {
            addSlotToContainer(new Slot3(tile, s, x, y))
            s += 1
        }
        addMainInventoryFirst(p, 8, 86)
    }

    override def doMerge(stack:ItemStack, from:Int): Boolean =
        if from < 9 then tryMergeItemStack(stack, 9, 45, true)
        else tryMergeItemStack(stack, 0, 9, false)
}

class GuiBlockPlacer(c:ContainerBlockPlacer) extends NodeGui(c, 176, 168)
{
    override def drawBack_Impl(mouse:Point, frame:Float): Unit =
    {
        TextureUtils.changeTexture(GuiBlockPlacer.background)
        GuiDraw.drawTexturedModalRect(0, 0, 0, 0, 176, 168)
        GuiDraw.drawString(I18n.format("tile.projectred.expansion.machine2|2.name"), 8, 6, EnumColour.GRAY.argb, false)
        GuiDraw.drawString(I18n.format("container.inventory"), 8, 75, EnumColour.GRAY.argb, false)
    }
}

object GuiBlockPlacer extends TGuiFactory
{
    val background = new ResourceLocation("projectred", "textures/gui/placer.png")

    override def getID = ExpansionProxy.blockPlacerGui

    @SideOnly(Side.CLIENT)
    override def buildGui(player:EntityPlayer, data:MCDataInput) =
    {
        val t = player.world.getTileEntity(data.readPos()) match {
            case tile:TileBlockPlacer => tile
            case _ => null
        }
        if t != null then new GuiBlockPlacer(t.createContainer(player))
        else null
    }
}

object RenderBlockPlacer extends SimpleBlockRenderer
{
    import java.lang.{Boolean as JBool, Integer as JInt}

    import mrtjp.projectred.expansion.BlockProperties.*
    import org.apache.commons.lang3.tuple.Triple

    var bottom:TextureAtlasSprite = scala.compiletime.uninitialized
    var bottomActive:TextureAtlasSprite = scala.compiletime.uninitialized
    var side1A:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2A:TextureAtlasSprite = scala.compiletime.uninitialized
    var topA:TextureAtlasSprite = scala.compiletime.uninitialized
    var side1B:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2B:TextureAtlasSprite = scala.compiletime.uninitialized
    var topB:TextureAtlasSprite = scala.compiletime.uninitialized

    var iconT1:UVTransformation = scala.compiletime.uninitialized
    var iconT2:UVTransformation = scala.compiletime.uninitialized

    override def handleState(state: IExtendedBlockState, world:IBlockAccess, pos: BlockPos): IExtendedBlockState = world.getTileEntity(pos) match {
        case t: TActiveDevice => {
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

    override def getItemTransforms(stack: ItemStack) = Triple.of(0, 0, iconT1)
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
        def register(s:String) = reg.registerSprite(new ResourceLocation(s"projectred:blocks/mechanical/placer/$s"))
        bottom = register("bottom")
        bottomActive = register("bottom_active")

        side1A = register("side1a")
        side2A = register("side2a")
        topA = register("topa")

        side1B = register("side1b")
        side2B = register("side2b")
        topB = register("topb")

        iconT1 = new MultiIconTransformation(bottom, topA, side1A, side1A, side2A, side2A)
        iconT2 = new MultiIconTransformation(bottomActive, topB, side1B, side1B, side2B, side2B)
    }
}
