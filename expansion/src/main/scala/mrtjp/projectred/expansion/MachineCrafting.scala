package mrtjp.projectred.expansion

import mrtjp.core.inventory.ArrayWrapInventory
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.inventory.{Container, IInventory, InventoryCrafting, InventoryCraftResult}
import net.minecraft.item.ItemStack
import net.minecraft.item.crafting.{CraftingManager, IRecipe}
import net.minecraft.util.NonNullList
import net.minecraft.world.World
import net.minecraftforge.common.ForgeHooks
import net.minecraftforge.items.ItemHandlerHelper
import scala.jdk.CollectionConverters.*

/**
 * In single player the client screen and the server tile match recipes at the same time against
 * the same recipe objects, whose lazily built ingredient lists are not thread-safe. Machines take
 * this lock so they never race each other.
 */
private[projectred] object RecipeMatchLock

private[projectred] case class MachineCraft(output:ItemStack, inputs:InventoryCrafting,
    storage:Array[ItemStack], remaining:NonNullList[ItemStack], missing:Int) {
    def canCraft:Boolean = !output.isEmpty && missing == 0

    def storeResults(slotLimit:Int):Boolean = {
        if !canCraft then return false
        val inventory = new ArrayWrapInventory(storage, "", slotLimit)
        val slots = storage.indices.reverse
        val results = Iterator.single(output) ++ remaining.iterator().asScala
        results.forall { result =>
            val stack = result.copy()
            MachineCrafting.insert(inventory, slots, stack)
            stack.isEmpty
        }
    }
}

private[expansion] object MachineCrafting {
    /** Merge first and fill empty slots second, preserving the original stack data and capabilities. */
    def insert(inventory:IInventory, order:IndexedSeq[Int], stack:ItemStack):Unit = {
        val limit = math.min(inventory.getInventoryStackLimit, stack.getMaxStackSize)
        for slot <- order if !stack.isEmpty && inventory.isItemValidForSlot(slot, stack) do {
            val present = inventory.getStackInSlot(slot)
            if !present.isEmpty && ItemHandlerHelper.canItemStacksStack(present, stack) then {
                val amount = math.min(limit - present.getCount, stack.getCount)
                if amount > 0 then {
                    val combined = present.copy()
                    combined.grow(amount)
                    stack.shrink(amount)
                    inventory.setInventorySlotContents(slot, combined)
                }
            }
        }
        for slot <- order if !stack.isEmpty && inventory.getStackInSlot(slot).isEmpty &&
            inventory.isItemValidForSlot(slot, stack) do {
            inventory.setInventorySlotContents(slot, stack.splitStack(limit))
        }
    }

    def publish(inventory:IInventory, order:IndexedSeq[Int], stacks:Array[ItemStack]):Unit =
        for (slot, index) <- order.zipWithIndex do {
            val current = inventory.getStackInSlot(slot)
            val next = stacks(index)
            if !ItemStack.areItemStacksEqual(current, next) || !current.areCapsCompatible(next) then
                inventory.setInventorySlotContents(slot, next)
        }
}

class CraftingResultTestHelper {
    var recipe:IRecipe = null
    val invCrafting:InventoryCrafting = newMatrix()
    val invResult = new InventoryCraftResult

    private def newMatrix() = new InventoryCrafting(new Container {
        override def canInteractWith(player:EntityPlayer):Boolean = false
    }, 3, 3)

    private def copyMatrix(source:InventoryCrafting):InventoryCrafting = {
        val copy = newMatrix()
        for slot <- 0 until source.getSizeInventory do
            copy.setInventorySlotContents(slot,source.getStackInSlot(slot).copy())
        copy
    }

    def clear():Unit = {
        recipe = null
        invCrafting.clear()
        invResult.clear()
    }

    def setRecipe(value:IRecipe):Unit = recipe = value

    def findRecipeFromInputs(world:World):Unit = RecipeMatchLock.synchronized {
        recipe = CraftingManager.findMatchingRecipe(invCrafting, world)
    }

    def loadResultFromRecipe():Unit =
        invResult.setInventorySlotContents(0, if recipe == null then ItemStack.EMPTY
            else recipe.getCraftingResult(invCrafting).copy())

    def loadInputs(inputs:Array[ItemStack]):Unit =
        for slot <- inputs.indices do invCrafting.setInventorySlotContents(slot, inputs(slot).copy())

    private[projectred] def prepare(world:World, inventory:Array[ItemStack], player:EntityPlayer = null,
                                   includeRemainders:Boolean = true):MachineCraft =
        RecipeMatchLock.synchronized { prepareLocked(world, inventory, player, includeRemainders) }

    private def prepareLocked(world:World, inventory:Array[ItemStack], player:EntityPlayer,
                              includeRemainders:Boolean):MachineCraft = {
        val working = copyMatrix(invCrafting)
        val storage = inventory.map(_.copy())
        val empty = NonNullList.withSize(9, ItemStack.EMPTY)
        val currentRecipe = recipe
        if currentRecipe == null then return MachineCraft(ItemStack.EMPTY, working, storage, empty, 0)

        val previousPlayer = ForgeHooks.getCraftingPlayer()
        ForgeHooks.setCraftingPlayer(player)
        try {
            if !currentRecipe.matches(working, world) then return MachineCraft(ItemStack.EMPTY, working, storage, empty, 0)
            val output = currentRecipe.getCraftingResult(working).copy()
            if output.isEmpty then return MachineCraft(ItemStack.EMPTY, working, storage, empty, 0)

            var missing = 0
            for slot <- 0 until 9 do {
                val template = invCrafting.getStackInSlot(slot)
                if !template.isEmpty then {
                    val index = storage.indices.find { i =>
                        val candidate = storage(i)
                        if candidate.isEmpty || candidate.getItem != template.getItem ||
                            (template.getHasSubtypes && candidate.getMetadata != template.getMetadata) then false
                        else {
                            working.setInventorySlotContents(slot, candidate.copy())
                            val candidateOutput = if currentRecipe.matches(working, world) then
                                currentRecipe.getCraftingResult(working) else ItemStack.EMPTY
                            // Accept a substitute only when the visible result is still the exact result.
                            val matches = ItemStack.areItemStacksEqual(candidateOutput, output) &&
                                candidateOutput.areCapsCompatible(output)
                            if !matches then working.setInventorySlotContents(slot, template.copy())
                            matches
                        }
                    }
                    index match {
                        case Some(i) => storage(i).shrink(1)
                        case None => missing |= 1 << slot
                    }
                }
            }

            if missing == 0 && includeRemainders then {
                // Fluid recipes can drain their input stacks in place. Keep the
                // selected inputs intact for SlotCrafting and Forge's crafted event.
                val remainders = currentRecipe.getRemainingItems(copyMatrix(working))
                for slot <- 0 until math.min(remainders.size(), 9) do empty.set(slot, remainders.get(slot).copy())
            }
            MachineCraft(output, working, storage, empty, missing)
        } finally ForgeHooks.setCraftingPlayer(previousPlayer)
    }
}
