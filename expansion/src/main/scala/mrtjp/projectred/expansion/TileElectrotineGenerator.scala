/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.expansion

import mrtjp.projectred.core.UnlistedState
import codechicken.lib.colour.EnumColour
import codechicken.lib.data.{MCDataInput, MCDataOutput}
import codechicken.lib.gui.GuiDraw
import codechicken.lib.model.bakery.SimpleBlockRenderer
import codechicken.lib.vec.Rotation
import codechicken.lib.texture.TextureUtils
import codechicken.lib.vec.uv.{MultiIconTransformation, UVTransformation}
import mrtjp.core.gui.*
import mrtjp.core.inventory.{TInventory, TInventoryCapablilityTile}
import mrtjp.core.vec.Point
import mrtjp.core.world.WorldLib
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.{ProjectRedCore, ProjectRedExpansion}
import net.minecraft.client.renderer.texture.{TextureAtlasSprite, TextureMap}
import net.minecraft.client.resources.I18n
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.ResourceLocation
import net.minecraft.util.math.BlockPos
import net.minecraft.world.IBlockAccess
import net.minecraftforge.common.property.IExtendedBlockState
import net.minecraftforge.fml.relauncher.{Side, SideOnly}

class TileElectrotineGenerator extends TPoweredMachine with TGuiMachine with TInventory with TInventoryCapablilityTile
{
    var isBurning = false
    var isCharged = false
    var burnTimeRemaining = 0
    var powerStorage = 0
    private var refreshLegacyLight = true

    override def save(tag:NBTTagCompound): Unit =
    {
        super.save(tag)
        saveInv(tag)
        tag.setInteger("storage", powerStorage)
        tag.setShort("btime", burnTimeRemaining.toShort)
        tag.setInteger("stored",powerStorage)
        tag.setInteger("burnTime",burnTimeRemaining)
    }

    override def load(tag:NBTTagCompound): Unit =
    {
        super.load(tag)
        clear()
        loadInv(tag)
        powerStorage = if tag.hasKey("stored",99) then tag.getInteger("stored") else tag.getInteger("storage")
        burnTimeRemaining = if tag.hasKey("burnTime",99) then tag.getInteger("burnTime") else tag.getInteger("btime")
        isBurning = burnTimeRemaining > 0
        isCharged = cond.canWork
        ib = isBurning
        ic = isCharged
        refreshLegacyLight = true
    }

    override def writeDesc(out:MCDataOutput): Unit =
    {
        super.writeDesc(out)
        out.writeBoolean(isCharged)
        out.writeBoolean(isBurning)
    }

    override def readDesc(in:MCDataInput): Unit =
    {
        super.readDesc(in)
        isCharged = in.readBoolean()
        isBurning = in.readBoolean()
        markRender()
        markLight()
    }

    override def read(in:MCDataInput, key:Int) = key match
    {
        case 5 =>
            isCharged = in.readBoolean()
            isBurning = in.readBoolean()
            markRender()
            markLight()
        case _ => super.read(in, key)
    }

    def sendRenderUpdate(): Unit =
    {
        writeStream(5).writeBoolean(isCharged).writeBoolean(isBurning).sendToChunk(this)
    }

    override def getBlock = ProjectRedExpansion.machine1

    override def onBlockPlaced(clickedSide:Int,player:EntityPlayer,stack:ItemStack):Unit = {
        // Discover machines and power lines that were already touching this position.
        super.onBlockPlaced(clickedSide,player,stack)
        setSide(0)
        // Keep the old South-based renderer/NBT convention while matching the newer horizontal placement.
        setRotation((Rotation.rotationTo(0,player.getHorizontalFacing.getIndex)+2)&3)
    }

    override def openGui(player:EntityPlayer) =
        GuiElectrotineGenerator.open(player, createContainer(player), _.writePos(getPos))

    override def createContainer(player: EntityPlayer): ContainerElectrotineGenerator =
        new ContainerElectrotineGenerator(player, this)

    override protected val storage = Array.fill(1)(ItemStack.EMPTY)//new Array[ItemStack](1)
    override def getInventoryStackLimit = 64
    override def getName = "electrotine_generator"

    override def getDisplayName = super.getDisplayName
    override def isItemValidForSlot(slot:Int, stack:ItemStack) =
        !stack.isEmpty && stack.getItem == ProjectRedCore.itemPart &&
            stack.getItemDamage == PartDefs.ELECTROTINE.meta

    def getStorageScaled(i:Int) = math.min(i, i*powerStorage/getMaxStorage)
    def getBurnTimeScaled(i:Int) = math.min(i, i*burnTimeRemaining/getBurnTimePerDust)

    def getMaxStorage = 800
    def getBurnTimePerDust = 2750
    def getBurnTimeForDust(stack:ItemStack) = getBurnTimePerDust
    def getBurnUseOnCharge = 10
    def getBurnUseOnIdle = 1
    def getDrawSpeed = 100
    def getDrawFloor = 1200
    def getMaxBurnTime = 2750

    override def updateServer(): Unit =
    {
        super.updateServer()
        if refreshLegacyLight then {
            refreshLegacyLight = !world.checkLight(getPos)
        }
        val previousBurn=burnTimeRemaining
        val previousStorage=powerStorage

        tryBurnDust()
        tryChargeStorage()
        tryChargeConductor()
        if previousBurn!=burnTimeRemaining || previousStorage!=powerStorage then markDirty()

        if world.getTotalWorldTime%10 == 0 then updateRenderIfNeeded()
    }

    def tryBurnDust(): Unit =
    {
        if powerStorage < getMaxStorage && burnTimeRemaining < getBurnUseOnCharge then
        {
            val inslot = getStackInSlot(0)
            if isItemValidForSlot(0,inslot) then
            {
                val fuel=inslot.splitStack(1)
                burnTimeRemaining = math.min(getMaxBurnTime,burnTimeRemaining+getBurnTimeForDust(fuel))
                if inslot.isEmpty then setInventorySlotContents(0, ItemStack.EMPTY)
                else setInventorySlotContents(0, inslot)
            }
        }
    }

    def tryChargeStorage(): Unit =
    {
        if burnTimeRemaining != 0 then
        {
            if powerStorage < getMaxStorage && burnTimeRemaining >= getBurnUseOnCharge then
            {
                powerStorage += 1
                burnTimeRemaining -= getBurnUseOnCharge
            }
            else
            {
                burnTimeRemaining -= math.min(burnTimeRemaining,getBurnUseOnIdle)
            }
        }
    }

    def tryChargeConductor(): Unit =
    {
        if cond.charge < getDrawFloor && powerStorage > 0 then
        {
            var n = math.min(getDrawFloor-cond.charge, getDrawSpeed)/10
            n = math.min(n, powerStorage)
            cond.applyPower(n*1000)
            powerStorage -= n
        }
    }

    private var ib = false
    private var ic = false
    def updateRenderIfNeeded(): Unit =
    {
        isCharged = cond.canWork
        isBurning = burnTimeRemaining > 0
        if ib != isBurning || ic != isCharged then sendRenderUpdate()
        ib = isBurning
        ic = isCharged
    }

    override def getLightValue = 0

    override def onBlockRemoval(): Unit =
    {
        super.onBlockRemoval()
        dropInvContents(world, getPos)
    }
}

class ContainerElectrotineGenerator(p:EntityPlayer, tile:TileElectrotineGenerator) extends ContainerPoweredMachine(tile)
{
    {
        addSlotToContainer(new Slot3(tile, 0, 134, 42))
        addPlayerInv(p, 8, 89)
    }

    private var st = -1
    private var bt = -1
    override def detectAndSendChanges(): Unit =
    {
        super.detectAndSendChanges()
        import scala.jdk.CollectionConverters.*
        for i <- listeners.asScala do
        {
            if st != tile.powerStorage then i
                    .sendWindowProperty(this, 3, tile.powerStorage)
            if bt != tile.burnTimeRemaining then i
                    .sendWindowProperty(this, 4, tile.burnTimeRemaining)
        }
        st = tile.powerStorage
        bt = tile.burnTimeRemaining
    }

    override def updateProgressBar(id:Int, bar:Int) = id match
    {
        case 3 => tile.powerStorage = bar
        case 4 => tile.burnTimeRemaining = bar
        case _ => super.updateProgressBar(id, bar)
    }

    override def doMerge(stack:ItemStack,from:Int):Boolean = {
        if from==0 then {
            val count=stack.getCount
            tryMergeItemStack(stack,10,37,false)
            if !stack.isEmpty then tryMergeItemStack(stack,1,10,false)
            stack.getCount!=count
        } else if tile.isItemValidForSlot(0,stack) then tryMergeItemStack(stack,0,1,false)
        else if from>=10 then tryMergeItemStack(stack,1,10,false)
        else tryMergeItemStack(stack,10,37,false)
    }
}

class GuiElectrotineGenerator(tile:TileElectrotineGenerator, c:ContainerElectrotineGenerator) extends NodeGui(c, 176, 171)
{
    override def drawBack_Impl(mouse:Point, frame:Float): Unit =
    {
        TextureUtils.changeTexture(GuiElectrotineGenerator.background)
        GuiDraw.drawTexturedModalRect(0, 0, 0, 0, size.width, size.height)

        if tile.cond.canWork then
            GuiDraw.drawTexturedModalRect(22, 16, 176, 1, 7, 9)
        GuiLib.drawVerticalTank(22, 26, 176, 10, 7, 48, tile.cond.getChargeScaled(48))

        if tile.powerStorage == tile.getMaxStorage then
            GuiDraw.drawTexturedModalRect(54, 16, 184, 1, 14, 9)
        GuiLib.drawVerticalTank(54, 26, 184, 10, 14, 48, tile.getStorageScaled(48))

        if tile.burnTimeRemaining > 0 then
            GuiDraw.drawTexturedModalRect(93, 16, 199, 1, 7, 9)
        GuiLib.drawVerticalTank(93, 26, 199, 10, 7, 48, tile.getBurnTimeScaled(48))

        if tile.cond.charge < tile.getDrawFloor && (tile.powerStorage > 0 || tile.burnTimeRemaining > tile.getBurnUseOnCharge) then
            GuiDraw.drawTexturedModalRect(30, 46, 211, 0, 23, 9)

        if tile.burnTimeRemaining > tile.getBurnUseOnCharge && tile.powerStorage < tile.getMaxStorage then
            GuiDraw.drawTexturedModalRect(69, 45, 211, 10, 23, 9)

        GuiDraw.drawString(I18n.format("tile.projectred.expansion.machine1|1.name"), 8, 6, EnumColour.GRAY.argb, false)
        GuiDraw.drawString(I18n.format("container.inventory"), 8, 79, EnumColour.GRAY.argb, false)
    }
}

object GuiElectrotineGenerator extends TGuiFactory
{
    val background = new ResourceLocation("projectred", "textures/gui/electrotine_generator.png")
    override def getID = ExpansionProxy.generatorGui

    @SideOnly(Side.CLIENT)
    override def buildGui(player:EntityPlayer, data:MCDataInput) =
    {
        player.world.getTileEntity(data.readPos()) match
        {
            case t:TileElectrotineGenerator => new GuiElectrotineGenerator(t, t.createContainer(player))
            case _ => null
        }
    }
}

object RenderElectrotineGenerator extends SimpleBlockRenderer
{
    import org.apache.commons.lang3.tuple.Triple
    import mrtjp.projectred.expansion.BlockProperties.*
    import java.lang.{Boolean as JBool, Integer as JInt}

    var bottom:TextureAtlasSprite = scala.compiletime.uninitialized
    var top:TextureAtlasSprite = scala.compiletime.uninitialized
    var side1:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2a:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2b:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2c:TextureAtlasSprite = scala.compiletime.uninitialized
    var side2d:TextureAtlasSprite = scala.compiletime.uninitialized

    var iconT1:UVTransformation = scala.compiletime.uninitialized
    var iconT2:UVTransformation = scala.compiletime.uninitialized
    var iconT3:UVTransformation = scala.compiletime.uninitialized
    var iconT4:UVTransformation = scala.compiletime.uninitialized


    override def handleState(state: IExtendedBlockState, world:IBlockAccess, pos:BlockPos): IExtendedBlockState = world.getTileEntity(pos) match {
        case t:TileElectrotineGenerator => {
            var s = state
            s = s.withProperty(UNLISTED_CHARGED_PROPERTY, t.isCharged.asInstanceOf[JBool])
            s = s.withProperty(UNLISTED_BURNING_PROPERTY, t.isBurning.asInstanceOf[JBool])
            s = s.withProperty(UNLISTED_SIDE_PROPERTY, t.side.asInstanceOf[JInt])
            s.withProperty(UNLISTED_ROTATION_PROPERTY, t.rotation.asInstanceOf[JInt])
        }
        case _ => state
    }

    override def getWorldTransforms(state: IExtendedBlockState) = {
        val isCharged = UnlistedState.value(state, UNLISTED_CHARGED_PROPERTY).asInstanceOf[Boolean]
        val isBurning = UnlistedState.value(state, UNLISTED_BURNING_PROPERTY).asInstanceOf[Boolean]
        val side = UnlistedState.value(state, UNLISTED_SIDE_PROPERTY)
        val rotation = UnlistedState.value(state, UNLISTED_ROTATION_PROPERTY)

        val iconT = (isCharged, isBurning) match
        {
            case (false, false) => iconT1
            case (true, false)  => iconT2
            case (false, true)  => iconT3
            case (true, true)   => iconT4
        }
        Triple.of(side, rotation, iconT)
    }

    override def getItemTransforms(stack: ItemStack) = Triple.of(0, 2, iconT1)

    override def shouldCull() = true
    override def getParticleTexture(state: IExtendedBlockState) = bottom


    override def registerIcons(reg:TextureMap): Unit =
    {
        bottom = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/bottom"))
        top = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/top"))
        side1 = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/side1"))
        side2a = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/side2a"))
        side2b = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/side2b"))
        side2c = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/side2c"))
        side2d = reg.registerSprite(new ResourceLocation("projectred:blocks/mechanical/elecgen/side2d"))

        iconT1 = new MultiIconTransformation(bottom, top, side1, side2a, side1, side1)
        iconT2 = new MultiIconTransformation(bottom, top, side1, side2b, side1, side1)
        iconT3 = new MultiIconTransformation(bottom, top, side1, side2c, side1, side1)
        iconT4 = new MultiIconTransformation(bottom, top, side1, side2d, side1, side1)
    }
}
