package mrtjp.projectred.verification

import com.mojang.authlib.GameProfile
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.expansion.{CraftingResultTestHelper, ItemPlan, TileAutoCrafter, TileProjectBench}
import net.minecraft.entity.item.EntityItem
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.{ClickType, InventoryCrafting}
import net.minecraft.item.{ItemMap, ItemStack}
import net.minecraft.item.crafting.IRecipe
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.NonNullList
import net.minecraft.util.math.{AxisAlignedBB, BlockPos}
import net.minecraft.world.{World, WorldServer}
import net.minecraftforge.common.ForgeHooks
import net.minecraftforge.common.util.FakePlayerFactory
import net.minecraftforge.registries.IForgeRegistryEntry
import scala.jdk.CollectionConverters.*

object CraftingRemainderChecks {
    private class Recipe(tool:Boolean) extends IForgeRegistryEntry.Impl[IRecipe] with IRecipe {
        def matches(inv:InventoryCrafting, world:World):Boolean =
            !inv.getStackInSlot(0).isEmpty && !inv.getStackInSlot(1).isEmpty &&
            inv.getStackInSlot(0).getItem == (if tool then Items.IRON_PICKAXE else Items.IRON_INGOT) &&
            inv.getStackInSlot(1).getItem == Items.IRON_INGOT
        def canFit(width:Int,height:Int):Boolean = width*height >= 2
        def getRecipeOutput:ItemStack = new ItemStack(Items.PAPER)
        def getCraftingResult(inv:InventoryCrafting):ItemStack = getRecipeOutput
        override def getRemainingItems(inv:InventoryCrafting):NonNullList[ItemStack] = {
            val remaining = NonNullList.withSize(9,ItemStack.EMPTY)
            if tool then {
                val used = inv.getStackInSlot(0).copy()
                used.setCount(1)
                used.setItemDamage(used.getItemDamage+1)
                remaining.set(0,used)
            }
            remaining
        }
    }
    private def inputs(first:ItemStack,second:ItemStack):Array[ItemStack] =
        Array(first,second) ++ Array.fill(7)(ItemStack.EMPTY)
    def run(world:World):Unit = {
        // Model upstream #1580 without depending on IC2: the plan and actual tool have different wear/NBT.
        val planTool = new ItemStack(Items.IRON_PICKAXE)
        planTool.setItemDamage(5)
        val realTool = new ItemStack(Items.IRON_PICKAXE)
        realTool.setItemDamage(37)
        val toolTag = new NBTTagCompound
        toolTag.setString("source","actual-storage")
        realTool.setTagCompound(toolTag)
        val helper = new CraftingResultTestHelper
        helper.setRecipe(new Recipe(true))
        helper.loadInputs(inputs(planTool,new ItemStack(Items.IRON_INGOT)))

        val prepared = helper.prepare(world, Array(realTool, new ItemStack(Items.IRON_INGOT)))
        assert(prepared.canCraft)
        assert(prepared.remaining.get(0).getItemDamage == 38, "Crafting remainder used the plan tool's durability")
        assert(prepared.remaining.get(0).getTagCompound == toolTag, "Crafting remainder lost the actual ingredient's NBT")
        assert(helper.invCrafting.getStackInSlot(0).getItemDamage == 5, "Ingredient matching changed the plan template")

        val incomplete = new CraftingResultTestHelper
        incomplete.setRecipe(new Recipe(false))
        incomplete.loadInputs(inputs(new ItemStack(Items.IRON_INGOT),new ItemStack(Items.IRON_INGOT)))
        val oneIngot = Array(new ItemStack(Items.IRON_INGOT))
        val missing = incomplete.prepare(world, oneIngot)
        assert(!missing.canCraft && missing.missing == 2 && oneIngot.head.getCount == 1)

        val blocked = Array(realTool, new ItemStack(Items.IRON_INGOT, 64))
        assert(!helper.prepare(world, blocked).storeResults(64), "Craft unexpectedly fit its output and tool remainder")
        assert(blocked(0).getItemDamage == 37 && blocked(1).getCount == 64,
            "Failed output insertion changed source ingredients")

        val first = helper.prepare(world, Array(realTool, new ItemStack(Items.IRON_INGOT, 2), ItemStack.EMPTY))
        assert(first.storeResults(64))
        val second = helper.prepare(world, first.storage)
        assert(second.storeResults(64))
        assert(second.storage.filter(_.getItem == Items.PAPER).map(_.getCount).sum == 2)
        val tool = second.storage.find(_.getItem == Items.IRON_PICKAXE).get
        assert(tool.getItemDamage == 39 && tool.getTagCompound == toolTag, "Repeated crafts reset tool wear or NBT")

        val server = world.asInstanceOf[WorldServer]
        val player = FakePlayerFactory.get(server, new GameProfile(java.util.UUID.randomUUID(), "PRCraftChecks"))
        val sentinel = new IllegalStateException("remainder failure")
        val throwing = new Recipe(true) {
            override def getRemainingItems(inv:InventoryCrafting):NonNullList[ItemStack] = {
                assert(ForgeHooks.getCraftingPlayer() eq player, "Crafting callback did not receive its player")
                throw sentinel
            }
        }
        helper.setRecipe(throwing)
        val aliased = Array(realTool.copy(), new ItemStack(Items.IRON_INGOT))
        try {
            helper.prepare(world, aliased, player)
            assert(false, "Recipe failure was ignored")
        } catch { case error:IllegalStateException => assert(error eq sentinel) }
        assert(ForgeHooks.getCraftingPlayer() == null && aliased.forall(_.getCount == 1))

        checkMachines(server, player, throwing, planTool, realTool)
    }

    private def checkMachines(world:WorldServer, player:net.minecraft.entity.player.EntityPlayer,
                              throwing:IRecipe, planTool:ItemStack, realTool:ItemStack):Unit = {
        val pos = new BlockPos(42, 89, 28)
        val machine = ProjectRedExpansion.machine2
        def plan(input:Array[ItemStack], result:ItemStack):ItemStack = {
            val plan = new ItemStack(ProjectRedExpansion.itemPlan)
            ItemPlan.savePlan(plan, input, result)
            plan
        }
        try {
            world.setBlockState(pos, machine.getStateFromMeta(10), 3)
            val bench = world.getTileEntity(pos).asInstanceOf[TileProjectBench]
            val menu = bench.createContainer(player)
            def take():ItemStack = {
                player.inventory.setItemStack(ItemStack.EMPTY)
                bench.updateRecipeIfNeeded()
                menu.slotClick(28, 0, ClickType.PICKUP, player)
                player.inventory.getItemStack
            }
            val cake = Array(Items.MILK_BUCKET, Items.MILK_BUCKET, Items.MILK_BUCKET,
                Items.SUGAR, Items.EGG, Items.SUGAR, Items.WHEAT, Items.WHEAT, Items.WHEAT).map(item => new ItemStack(item))
            cake.indices.foreach(i => bench.setInventorySlotContents(i, cake(i).copy()))
            bench.setInventorySlotContents(9, new ItemStack(Items.MILK_BUCKET))
            assert(take().getItem == Items.CAKE)
            assert(bench.getStackInSlot(0).getItem == Items.BUCKET &&
                bench.getStackInSlot(1).getItem == Items.BUCKET && bench.getStackInSlot(2).getItem == Items.MILK_BUCKET &&
                bench.getStackInSlot(26).getItem == Items.BUCKET,
                "Bench did not return milk buckets to the empty grid slots and reverse storage order")

            bench.clear()
            bench.setInventorySlotContents(27, plan(cake, new ItemStack(Items.CAKE)))
            cake.indices.foreach(i => bench.setInventorySlotContents(9 + i, cake(i).copy()))
            assert(take().getItem == Items.CAKE)
            assert((0 until 9).forall(bench.getStackInSlot(_).isEmpty) &&
                bench.getStackInSlot(26).getCount == 3 && bench.getStackInSlot(26).getItem == Items.BUCKET,
                "Plan remainders leaked into the manual grid")

            bench.clear()
            val sticks = Array.fill(9)(ItemStack.EMPTY)
            sticks(0) = new ItemStack(Blocks.PLANKS)
            sticks(3) = new ItemStack(Blocks.PLANKS)
            bench.setInventorySlotContents(27, plan(sticks, new ItemStack(Items.STICK, 4)))
            bench.setInventorySlotContents(9, new ItemStack(Blocks.PLANKS, 2, 2))
            assert(take().isEmpty && bench.getStackInSlot(9).getCount == 2,
                "Plan used birch planks for the pinned oak ingredient")
            val malformed = bench.getStackInSlot(27).copy()
            malformed.getTagCompound.getTagList("recipe", 10).removeTag(9)
            bench.setInventorySlotContents(27, malformed)
            bench.setInventorySlotContents(9, new ItemStack(Blocks.PLANKS, 2))
            assert(take().isEmpty && bench.craftHelper.invResult.getStackInSlot(0).isEmpty)

            bench.clear()
            val map = new ItemStack(Items.FILLED_MAP, 1, 42)
            val mapInputs = inputs(map, new ItemStack(Items.MAP))
            bench.setInventorySlotContents(27, plan(mapInputs, new ItemStack(Items.FILLED_MAP, 2, 42)))
            bench.setInventorySlotContents(9, new ItemStack(Items.FILLED_MAP, 1, 43))
            bench.setInventorySlotContents(10, new ItemStack(Items.MAP))
            assert(take().isEmpty && bench.getStackInSlot(9).getMetadata == 43)
            bench.setInventorySlotContents(11, map.copy())
            val copy = take()
            assert(copy.getItem == Items.FILLED_MAP && copy.getMetadata == 42 && copy.getCount == 2 &&
                bench.getStackInSlot(9).getMetadata == 43)

            bench.clear()
            player.inventory.clear()
            player.inventory.setItemStack(ItemStack.EMPTY)
            val originalMap = ItemMap.setupNewMap(world, 0, 0, 0.toByte, false, false)
            for slot <- 0 until 9 do bench.setInventorySlotContents(slot,
                if slot == 4 then originalMap else new ItemStack(Items.PAPER))
            val enlarged = menu.transferStackInSlot(player, 28)
            val delivered = player.inventory.getStackInSlot(8)
            assert(enlarged.getItem == Items.FILLED_MAP && enlarged.getMetadata != originalMap.getMetadata &&
                ItemStack.areItemStacksEqual(delivered, enlarged) && Items.FILLED_MAP.getMapData(delivered, world).scale == 1,
                "Shift-click did not deliver the enlarged map produced by onCreated")

            bench.clear()
            val logs = Array.fill(9)(ItemStack.EMPTY)
            logs(0) = new ItemStack(Blocks.LOG)
            bench.setInventorySlotContents(27, plan(logs, new ItemStack(Blocks.PLANKS, 4)))
            for slot <- 9 until 27 do bench.setInventorySlotContents(slot, new ItemStack(Blocks.STONE, 64))
            bench.setInventorySlotContents(9, new ItemStack(Blocks.LOG))
            for slot <- 0 until 36 do player.inventory.setInventorySlotContents(slot, new ItemStack(Blocks.STONE, 64))
            player.inventory.setItemStack(ItemStack.EMPTY)
            assert(menu.transferStackInSlot(player, 28).getCount == 4 && bench.getStackInSlot(9).getItem == new ItemStack(Blocks.PLANKS).getItem,
                "Shift-click did not use the storage slot freed by crafting")

            bench.clear()
            bench.setInventorySlotContents(0, realTool.copy())
            bench.setInventorySlotContents(1, new ItemStack(Items.IRON_INGOT))
            bench.updateRecipeIfNeeded()
            bench.craftHelper.setRecipe(throwing)
            bench.craftHelper.loadInputs(inputs(planTool, new ItemStack(Items.IRON_INGOT)))
            bench.craftHelper.loadResultFromRecipe()
            assert(take().isEmpty && bench.getStackInSlot(0).getItemDamage == 37 &&
                bench.getStackInSlot(1).getCount == 1, "A failed remainder callback still dispensed the result")
            assert(menu.transferStackInSlot(player, 28).isEmpty && ForgeHooks.getCraftingPlayer() == null)

            bench.clear()
            player.setPosition(pos.getX + .5, pos.getY + 1, pos.getZ + .5)
            player.inventory.setInventorySlotContents(0, new ItemStack(Items.BUCKET, 15))
            val area = new AxisAlignedBB(pos).grow(3)
            def entities = world.getEntitiesWithinAABB(classOf[EntityItem], area).asScala.filterNot(_.isDead).toVector
            val previous = entities.toSet
            val synthetic = inputs(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.IRON_INGOT))
            bench.setInventorySlotContents(27, plan(synthetic, new ItemStack(Items.PAPER)))
            for slot <- 9 until 27 do bench.setInventorySlotContents(slot, new ItemStack(Items.IRON_INGOT, 64))
            bench.updateRecipeIfNeeded()
            bench.craftHelper.setRecipe(new Recipe(false) {
                override def getRemainingItems(inv:InventoryCrafting):NonNullList[ItemStack] = {
                    assert(ForgeHooks.getCraftingPlayer() eq player)
                    val remaining = NonNullList.withSize(9, ItemStack.EMPTY)
                    remaining.set(0, new ItemStack(Items.BUCKET, 2))
                    remaining
                }
            })
            bench.craftHelper.loadResultFromRecipe()
            assert(take().getItem == Items.PAPER && player.inventory.getStackInSlot(0).getCount == 16)
            val droppedBuckets = entities.filter(e => !previous.contains(e) && e.getItem.getItem == Items.BUCKET)
            assert(droppedBuckets.map(_.getItem.getCount).sum == 1, "A partial player insertion lost the leftover bucket")
            droppedBuckets.foreach(_.setDead())

            world.setBlockToAir(pos)
            world.setBlockState(pos, machine.getStateFromMeta(11), 3)
            val crafter = world.getTileEntity(pos).asInstanceOf[TileAutoCrafter]
            crafter.setInventorySlotContents(0, plan(cake, new ItemStack(Items.CAKE)))
            cake.indices.foreach(i => crafter.setInventorySlotContents(9 + i, cake(i).copy()))
            assert(crafter.tryCraft() && crafter.getStackInSlot(26).getItem == Items.CAKE &&
                crafter.getStackInSlot(25).getItem == Items.BUCKET && crafter.getStackInSlot(25).getCount == 3,
                "Auto Crafter did not store the output and all returned containers")
            println("PROJECTRED_MACHINE_CRAFTING_PASS: real menus, buckets, map copying, variants, guarded shift-click and automatic storage")
        } finally {
            player.inventory.clear()
            player.inventory.setItemStack(ItemStack.EMPTY)
            world.setBlockToAir(pos)
        }
    }
}
