/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.expansion

import mrtjp.projectred.core.UnlistedState
import codechicken.lib.colour.EnumColour
import codechicken.lib.data.MCDataInput
import codechicken.lib.gui.GuiDraw
import codechicken.lib.model.bakery.SimpleBlockRenderer
import codechicken.lib.texture.TextureUtils
import codechicken.lib.vec.Rotation
import codechicken.lib.vec.uv.{MultiIconTransformation, UVTransformation}
import mrtjp.core.gui.*
import mrtjp.core.inventory.{ArrayWrapInventory, InvWrapper, TInventory}
import mrtjp.core.item.ItemKey
import mrtjp.core.vec.{Point, Size}
import mrtjp.projectred.ProjectRedExpansion
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.{TextureAtlasSprite, TextureMap}
import net.minecraft.client.resources.I18n
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.inventory.*
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.{EnumFacing, ResourceLocation}
import net.minecraft.util.math.BlockPos
import net.minecraft.world.{IBlockAccess, World}
import net.minecraftforge.common.property.IExtendedBlockState
import net.minecraftforge.fml.relauncher.{Side, SideOnly}
import org.lwjgl.input.Keyboard

import scala.util.control.NonFatal
import scala.language.postfixOps

class TileProjectBench extends TileMachine with TInventory with TSidedMachineItemHandler with TGuiMachine
{
    val craftHelper = new CraftingResultTestHelper
    var isPlanRecipe = false
    private var missingMask = 0
    def missingIngredientMask: Int = missingMask

    private var recipeNeedsUpdate = true

    override def save(tag: NBTTagCompound): Unit = {
        super.save(tag)
        saveInv(tag)
    }

    override def load(tag: NBTTagCompound): Unit = {
        super.load(tag)
        clear()
        loadInv(tag)
        recipeNeedsUpdate = true
    }

    override def readFromClient(in:MCDataInput, key:Int, player:EntityPlayer):Unit =
        if mrtjp.projectred.core.TileActions.hasOpenInventory(this, player) then key match {
            case 1 => writePlan()
            case 2 =>
                val entityId = in.readInt()
                if entityId == player.getEntityId then clearGrid(player)
            case _ =>
        }

    def sendWriteButtonAction(): Unit = {
        writeStream(1).sendToServer()
    }

    def sendClearGridAction(id: Int): Unit = {
        writeStream(2).writeInt(id).sendToServer()
    }

    override def getBlock = ProjectRedExpansion.machine2

    override def doesRotate = false

    override def doesOrient = false

    override def onBlockPlaced(clickedSide:Int, player:EntityPlayer, stack:ItemStack): Unit = {
        setSide(0)
        setRotation(Rotation.rotationTo(0, player.getHorizontalFacing.getIndex))
    }

    //0-8 crafting, 9-26 ingredients, 27 plan, 28 result
    override protected val storage = Array.fill(28)(ItemStack.EMPTY)//new Array[ItemStack](28)

    override def getInventoryStackLimit = 64

    override def getName = "project_bench"

    override def getDisplayName = super.getDisplayName

    override def canExtractItem(slot: Int, item: ItemStack, side: EnumFacing) = 9 until 27 contains slot

    override def canInsertItem(slot: Int, item: ItemStack, side: EnumFacing) = 9 until 27 contains slot

    override def getSlotsForFace(side: EnumFacing) = 9 until 27 toArray

    override def updateServer(): Unit = {
        updateRecipeIfNeeded()
        transferExcessToStorage()
    }

    override def updateClient(): Unit = {
//        updateRecipeIfNeeded()
    }

    def updateRecipeIfNeeded(): Unit = {
        if !recipeNeedsUpdate then return
        recipeNeedsUpdate = false
        updateRecipe()
    }

    def updateRecipe(): Unit = {
        isPlanRecipe = false
        missingMask = 0
        craftHelper.clear()

        if (0 until 9).exists(!getStackInSlot(_).isEmpty) then {
            craftHelper.loadInputs((0 until 9).map(getStackInSlot).toArray)
            craftHelper.findRecipeFromInputs(world)
            if craftHelper.recipe != null then
                craftHelper.loadResultFromRecipe()
        }
        else ItemPlan.loadValidPlanInputs(getStackInSlot(27)).foreach { inputs =>
            craftHelper.loadInputs(inputs)
            craftHelper.findRecipeFromInputs(world)
            isPlanRecipe = true
            craftHelper.loadResultFromRecipe()
            if world.isRemote && !craftHelper.invResult.getStackInSlot(0).isEmpty then
                missingMask = craftHelper.prepare(world, (9 until 27).map(getStackInSlot).toArray,
                    includeRemainders = false).missing
        }
    }

    def writePlan(): Unit =
    {
        updateRecipeIfNeeded()

        if craftHelper.recipe != null && !isPlanRecipe then {
            val out = craftHelper.invResult.getStackInSlot(0)
            if !out.isEmpty then {
                val stack = getStackInSlot(27)
                if !stack.isEmpty && stack.getItem.isInstanceOf[ItemPlan] then {
                    val written = stack.copy()
                    ItemPlan.savePlan(written, (0 until 9).map(getStackInSlot).toArray, out)
                    setInventorySlotContents(27, written)
                }
            }
        }
    }

    def clearGrid(id: Int): Unit =
    {
        world.getEntityByID(id) match {
            case p: EntityPlayer => clearGrid(p)
            case _ =>
        }
    }

    def clearGrid(player:EntityPlayer):Unit = player.openContainer match {
        case container:ContainerProjectBench if container.bench eq this =>
            container.transferAllFromGrid()
            updateRecipeIfNeeded()
        case _ =>
    }

    def transferExcessToStorage(): Unit =
    {
        var w:InvWrapper = null
        for i <- 0 until 9 do {
            val s = getStackInSlot(i)
            if !s.isEmpty && s.getCount > 1 then {
                if w == null then
                    w = InvWrapper.wrapInternal(this, 9 until 27)

                val toMove = math.max(1, s.getCount/4)
                val ins = w.injectItem(ItemKey.get(s), toMove)
                if ins > 0 then {
                    s.shrink(ins)
                    setInventorySlotContents(i, s)
                }
            }
        }
    }

    override def markDirty(): Unit = {
        super.markDirty()
        recipeNeedsUpdate = true
    }

    override def onBlockRemoval(): Unit = {
        super.onBlockRemoval()
        dropInvContents(world, getPos)
    }

    override def openGui(player: EntityPlayer): Unit = {
        GuiProjectBench.open(player, createContainer(player), _.writePos(getPos))
    }

    override def createContainer(player: EntityPlayer): ContainerProjectBench = new ContainerProjectBench(player, this)
}

private[expansion] case class BenchCraft(attempt:MachineCraft, order:IndexedSeq[Int], fromPlan:Boolean)

class SlotProjectCrafting(player: EntityPlayer, tile: TileProjectBench, idx: Int, x: Int, y: Int)
    extends SlotCrafting(player, tile.craftHelper.invCrafting, tile.craftHelper.invResult, idx, x, y) with TSlot3 {

    private var pending:Option[BenchCraft] = None

    private[expansion] def prepareCraft(player:EntityPlayer):Option[BenchCraft] = {
        tile.updateRecipeIfNeeded()
        val displayed = getStack
        if displayed.isEmpty || !canRemoveDelegate() then return None
        val fromPlan = tile.isPlanRecipe
        val storageSlots = 9 until 27
        val order = if fromPlan then storageSlots else storageSlots ++ (0 until 9)
        try {
            val attempt = tile.craftHelper.prepare(player.world, order.map(tile.getStackInSlot).toArray, player)
            Option.when(attempt.canCraft && ItemStack.areItemStacksEqual(displayed, attempt.output) &&
                displayed.areCapsCompatible(attempt.output))(BenchCraft(attempt, order, fromPlan))
        } catch {
            case NonFatal(error) =>
                mrtjp.projectred.ProjectRedCore.log.warn(s"Project Bench recipe failed at ${tile.getPos}", error)
                None
        }
    }

    override def canTakeStack(player:EntityPlayer):Boolean = {
        pending = prepareCraft(player)
        pending.nonEmpty
    }

    override def onTake(player:EntityPlayer, stack:ItemStack):ItemStack = {
        val prepared = pending
        pending = None
        prepared.foreach(finishCraft(player, stack, _, shifted = false))
        stack
    }

    private[expansion] def finishCraft(player:EntityPlayer, stack:ItemStack, craft:BenchCraft,
                                      shifted:Boolean, deliver:() => Unit = () => ()):Unit = {
        val attempt = craft.attempt
        MachineCrafting.publish(tile, craft.order, attempt.storage)
        // SlotCrafting fires Forge's event with the selected inputs. It can
        // also change the result stack, for example when a map is enlarged.
        tile.craftHelper.loadInputs(Array.tabulate(9)(attempt.inputs.getStackInSlot))
        try {
            if shifted then onCrafting(stack, stack.getCount) else onCrafting(stack)
        } catch {
            case NonFatal(error) =>
                mrtjp.projectred.ProjectRedCore.log.warn(s"Project Bench crafting callback failed at ${tile.getPos}", error)
        }
        deliver()

        for slot <- 0 until 9 do {
            val remaining = attempt.remaining.get(slot)
            if !remaining.isEmpty then {
                if !craft.fromPlan && tile.getStackInSlot(slot).isEmpty then
                    tile.setInventorySlotContents(slot, remaining)
                else {
                    MachineCrafting.insert(tile, 26 to 9 by -1, remaining)
                    if !remaining.isEmpty then player.inventory.addItemStackToInventory(remaining)
                    if !remaining.isEmpty then player.dropItem(remaining, false)
                }
            }
        }

        tile.updateRecipe()
    }

    //Following 3 methods copy-pasted from TSlot3 for obfuscation issues
    override def getSlotStackLimit: Int = slotLimitCalculator()

    override def isItemValid(stack: ItemStack): Boolean = canPlaceDelegate(stack)

    override def onSlotChanged(): Unit = {
        super.onSlotChanged()
        slotChangeDelegate()
        slotChangeDelegate2()
    }
}

class ContainerProjectBench(player: EntityPlayer, private[expansion] val bench: TileProjectBench) extends mrtjp.projectred.core.TileContainer(bench) {
    private val tile = bench
    {
        for ((x, y), i) <- GuiLib.createSlotGrid(48, 18, 3, 3, 0, 0).zipWithIndex do
            addSlotToContainer(new Slot3(tile, i, x, y))

        for ((x, y), i) <- GuiLib.createSlotGrid(8, 76, 9, 2, 0, 0).zipWithIndex do
            addSlotToContainer(new Slot3(tile, i + 9, x, y))

        val plan = new Slot3(tile, 27, 17, 36)
        plan.canPlaceDelegate = {
            _.getItem.isInstanceOf[ItemPlan]
        }
        plan.slotLimitCalculator = { () => 1 }
        addSlotToContainer(plan)

        val output = new SlotProjectCrafting(player, tile, 28, 143, 36)
        output.canPlaceDelegate = { _ => false }
        addSlotToContainer(output)

        addMainInventoryFirst(player, 8, 126)
    }



    def transferAllFromGrid(): Unit = {
        for i <- 0 until 9 do if getSlot(i).getHasStack then
            transferStackInSlot(player, i)
        detectAndSendChanges()
    }

    override def canMergeSlot(stack:ItemStack, slot:Slot): Boolean =
        (slot.inventory ne tile.craftHelper.invResult) && super.canMergeSlot(stack, slot)

    override def transferStackInSlot(player:EntityPlayer, i:Int):ItemStack = {
        if i != 28 then return super.transferStackInSlot(player, i)
        val slot = getSlot(i).asInstanceOf[SlotProjectCrafting]
        slot.prepareCraft(player) match {
            case Some(craft) =>
                val output = craft.attempt.output
                val left = output.copy()
                val playerOrder = (8 to 0 by -1) ++ (35 to 9 by -1)
                val carried = playerOrder.map(i => player.inventory.getStackInSlot(i).copy()).toArray
                val simulatedPlayer = new ArrayWrapInventory(carried, "", player.inventory.getInventoryStackLimit)
                MachineCrafting.insert(simulatedPlayer, carried.indices, left)
                val simulatedBench = new ArrayWrapInventory(craft.attempt.storage.take(18).map(_.copy()),
                    "", tile.getInventoryStackLimit)
                MachineCrafting.insert(simulatedBench, 17 to 0 by -1, left)
                if !left.isEmpty then return ItemStack.EMPTY

                slot.finishCraft(player, output, craft, shifted = true, deliver = () => {
                    val remainder = output.copy()
                    MachineCrafting.insert(player.inventory, playerOrder, remainder)
                    MachineCrafting.insert(tile, 26 to 9 by -1, remainder)
                    // A recipe callback can change the item or data after capacity was checked.
                    if !remainder.isEmpty then player.dropItem(remainder, false)
                })
                output
            case None => ItemStack.EMPTY
        }
    }

    override def doMerge(stack: ItemStack, from: Int): Boolean = {
        if 0 until 9 contains from then //crafting grid
        {
            if tryMergeItemStack(stack, 9, 27, false) then return true //merge to storage
            if tryMergeItemStack(stack, 29, 65, false) then return true //merge to inventory)
        }
        else if 9 until 27 contains from then //storage
        {
            if stack.getItem.isInstanceOf[ItemPlan] then {
                if getSlot(27).getHasStack then
                    transferStackInSlot(player, 27) //transfer existing stack

                if tryMergeItemStack(stack, 27, 28, false) then return true //merge to plan
            }
            if tryMergeItemStack(stack, 29, 65, false) then return true //merge to inventory
        }
        else if from == 27 then //plan slot
        {
            if tryMergeItemStack(stack, 9, 27, true) then return true //merge to storage
            if tryMergeItemStack(stack, 29, 65, false) then return true //merge to inventory)
        }
        else if 29 until 65 contains from then //player inventory
        {
            if stack.getItem.isInstanceOf[ItemPlan] then {
                if getSlot(27).getHasStack then
                    transferStackInSlot(player, 27) //transfer existing stack

                if tryMergeItemStack(stack, 27, 28, false) then return true //merge to plan
                if tryMergeItemStack(stack, 9, 27, false) then return true
            } else if from < 56 then {
                if tryMergeItemStack(stack, 9, 27, false) then return true
                return tryMergeItemStack(stack, 56, 65, false)
            } else {
                return tryMergeItemStack(stack, 29, 56, false)
            }
        }

        false
    }
}

class GuiProjectBench(tile: TileProjectBench, c: ContainerProjectBench) extends NodeGui(c, 176, 208) {
    {
        val write = new IconButtonNode {
            override def drawButton(mouseover: Boolean): Unit = {
                TextureUtils.changeTexture(GuiProjectBench.background)
                GuiDraw.drawTexturedModalRect(position.x, position.y, 176, 0, 14, 14)
            }
        }
        write.position = Point(18, 56)
        write.size = Size(14, 14)
        write.clickDelegate = { () => tile.sendWriteButtonAction() }
        addChild(write)

        val clear = new IconButtonNode {
            override def drawButton(mouseover: Boolean): Unit = {
                TextureUtils.changeTexture(GuiProjectBench.background)
                GuiDraw.drawTexturedModalRect(position.x, position.y, 176, 15, 8, 8)
            }
        }
        clear.position = Point(37, 17)
        clear.size = Size(8, 8)
        clear.clickDelegate = { () => tile.sendClearGridAction(Minecraft.getMinecraft.player.getEntityId) }
        addChild(clear)
    }

    override def update_Impl(): Unit =
    {
        tile.updateRecipeIfNeeded()
    }

    override def drawBack_Impl(mouse: Point, rframe: Float): Unit = {
        TextureUtils.changeTexture(GuiProjectBench.background)
        GuiDraw.drawTexturedModalRect(0, 0, 0, 0, size.width, size.height)

        val plan = tile.getStackInSlot(27)
        if tile.isPlanRecipe && !plan.isEmpty then {
            val inputs = ItemPlan.loadPlanInputs(plan)
            for ((x, y), i) <- GuiLib.createSlotGrid(48, 18, 3, 3, 0, 0).zipWithIndex do {
                val stack = inputs(i)
                if !stack.isEmpty then {
                    val colour = if (tile.missingIngredientMask & (1 << i)) != 0 then EnumColour.RED else EnumColour.GRAY
                    GuiDraw.drawRect(x, y, 16, 16, (colour.argb & 0xFFFFFF) | 0x77000000)
                    ItemDisplayNode.renderItem(Point(x, y), Size(16, 16), zPosition, false, stack)
                }
            }
        }

        GuiDraw.drawString(I18n.format("tile.projectred.expansion.machine2|10.name"), 8, 6, EnumColour.GRAY.argb, false)
        GuiDraw.drawString(I18n.format("container.inventory"), 8, 116, EnumColour.GRAY.argb, false)
    }

    override def drawFront_Impl(mouse: Point, rframe: Float): Unit = {
        if net.minecraft.client.gui.GuiScreen.isShiftKeyDown then
            GuiProjectBench.drawPlanOutputOverlay(c.slots)
    }
}

object GuiProjectBench extends TGuiFactory {
    val background = new ResourceLocation("projectred", "textures/gui/project_bench.png")

    override def getID = ExpansionProxy.projectbenchGui

    @SideOnly(Side.CLIENT)
    override def buildGui(player: EntityPlayer, data: MCDataInput) = {
        player.world.getTileEntity(data.readPos) match {
            case t: TileProjectBench => new GuiProjectBench(t, t.createContainer(player))
            case _ => null
        }
    }

    def drawPlanOutputOverlay(slots:Iterable[TSlot3]): Unit = {
        for slot <- slots do if slot.getHasStack then {
            val stack = slot.getStack
            if ItemPlan.hasRecipeInside(stack) then {
                val output = ItemPlan.loadPlanOutput(stack)
                GuiDraw.drawRect(slot.xPos, slot.yPos, 16, 16, EnumColour.LIGHT_BLUE.argb(0xCC))
                ItemDisplayNode.renderItem(Point(slot.xPos + 1, slot.yPos + 1), Size(14, 14), 0, true, output)
            }
        }
    }
}

object RenderProjectBench extends SimpleBlockRenderer
{
    import org.apache.commons.lang3.tuple.Triple
    import BlockProperties.UNLISTED_ROTATION_PROPERTY

    var bottom: TextureAtlasSprite = scala.compiletime.uninitialized
    var top: TextureAtlasSprite = scala.compiletime.uninitialized
    var side1: TextureAtlasSprite = scala.compiletime.uninitialized
    var side2: TextureAtlasSprite = scala.compiletime.uninitialized

    var iconT: UVTransformation = scala.compiletime.uninitialized

    override def handleState(state:IExtendedBlockState, world:IBlockAccess, pos:BlockPos): IExtendedBlockState =
        world.getTileEntity(pos) match {
            case bench:TileProjectBench => state.withProperty(UNLISTED_ROTATION_PROPERTY, Integer.valueOf(bench.rotation))
            case _ => state
        }

    override def getWorldTransforms(state: IExtendedBlockState) =
        Triple.of(0, Option(UnlistedState.value(state, UNLISTED_ROTATION_PROPERTY)).fold(0)(_.intValue()), iconT)
    override def getItemTransforms(stack: ItemStack) = Triple.of(0, 0, iconT)
    override def shouldCull() = true
    override def getParticleTexture(state: IExtendedBlockState) = side1


    override def registerIcons(map: TextureMap): Unit = {
        bottom = map.registerSprite(new ResourceLocation("projectred:blocks/mechanical/projectbench/bottom"))
        top = map.registerSprite(new ResourceLocation("projectred:blocks/mechanical/projectbench/top"))
        side1 = map.registerSprite(new ResourceLocation("projectred:blocks/mechanical/projectbench/side1"))
        side2 = map.registerSprite(new ResourceLocation("projectred:blocks/mechanical/projectbench/side2"))

        iconT = new MultiIconTransformation(bottom, top, side1, side1, side2, side2)
    }
}
