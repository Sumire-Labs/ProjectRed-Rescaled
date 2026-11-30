package mrtjp.projectred.verification

import com.mojang.authlib.GameProfile
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.expansion.{ItemPlan, TileAutoCrafter, TileProjectBench}
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.{ClickType, Container, InventoryCrafting}
import net.minecraft.item.ItemStack
import net.minecraft.item.crafting.CraftingManager
import net.minecraft.util.ResourceLocation
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.common.util.FakePlayerFactory
import net.minecraftforge.energy.CapabilityEnergy.ENERGY
import net.minecraftforge.fluids.{FluidRegistry, FluidStack, FluidUtil}
import net.minecraftforge.fml.common.Loader
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import net.minecraftforge.fml.common.gameevent.PlayerEvent.ItemCraftedEvent
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.oredict.OreDictionary

import java.util.UUID
import scala.jdk.CollectionConverters.*

object ExternalRecipeChecks {
    private def stack(id:String):ItemStack = {
        val item = ForgeRegistries.ITEMS.getValue(new ResourceLocation(id))
        assert(item != null && item != Items.AIR,s"Unknown recipe ingredient $id")
        new ItemStack(item)
    }

    private def ore(name:String):ItemStack = {
        val example = OreDictionary.getOres(name).asScala.find(stack => !stack.isEmpty && stack.getMetadata != OreDictionary.WILDCARD_VALUE)
        assert(example.nonEmpty,s"No concrete ingredient for $name")
        example.get.copy()
    }

    private def count(stack:ItemStack,n:Int):ItemStack = {
        val copy = stack.copy()
        copy.setCount(n)
        copy
    }

    private def fluid(stack:ItemStack):Int =
        Option(FluidUtil.getFluidContained(stack)).map(_.amount).getOrElse(0)

    private def recipeOutput(world:WorldServer,id:String,ingredients:Array[ItemStack]):ItemStack = {
        val grid = new InventoryCrafting(new Container {
            override def canInteractWith(player:EntityPlayer):Boolean = false
        },3,3)
        for i <- ingredients.indices do grid.setInventorySlotContents(i,ingredients(i).copy())
        val recipe = CraftingManager.findMatchingRecipe(grid,world)
        assert(recipe != null && recipe.getRegistryName.toString == id,s"The native grid did not match $id")
        recipe.getCraftingResult(grid).copy()
    }

    def run(world:WorldServer):Unit = {
        for mod <- Seq("thermalfoundation","thermalexpansion","mekanism") do
            assert(Loader.isModLoaded(mod),s"Missing external recipe test mod: $mod")
        val pos = new BlockPos(20,86,20)
        val autoPos = pos.east()
        val machine = ProjectRedExpansion.machine2
        world.setBlockState(pos,machine.getStateFromMeta(10),3)
        world.setBlockState(autoPos,machine.getStateFromMeta(11),3)
        val bench = world.getTileEntity(pos).asInstanceOf[TileProjectBench]
        val crafter = world.getTileEntity(autoPos).asInstanceOf[TileAutoCrafter]
        val player = FakePlayerFactory.get(world,new GameProfile(UUID.randomUUID(),"PRExternalCraft"))
        player.setPosition(pos.getX+.5,pos.getY+1,pos.getZ+.5)
        val menu = bench.createContainer(player)

        def plan(in:Array[ItemStack],out:ItemStack):ItemStack = {
            val item = new ItemStack(ProjectRedExpansion.itemPlan)
            ItemPlan.savePlan(item,in,out)
            item
        }

        def craftBench(in:Array[ItemStack],out:ItemStack,usePlan:Boolean = false):Unit = {
            bench.clear()
            bench.markDirty()
            if usePlan then bench.setInventorySlotContents(27,plan(in,out))
            for slot <- in.indices do bench.setInventorySlotContents(slot + (if usePlan then 9 else 0),in(slot).copy())
            player.inventory.setItemStack(ItemStack.EMPTY)
            bench.updateRecipeIfNeeded()
            assert(ItemStack.areItemStacksEqual(menu.getSlot(28).getStack,out),"Project Bench did not preview the external recipe")
            menu.slotClick(28,0,ClickType.PICKUP,player)
            assert(ItemStack.areItemStacksEqual(player.inventory.getItemStack,out),
                s"Project Bench crafted ${player.inventory.getItemStack} instead of $out")
        }

        def prepareAuto(in:Array[ItemStack],out:ItemStack):Unit = {
            crafter.clear()
            crafter.setInventorySlotContents(0,plan(in,out))
            for slot <- in.indices do crafter.setInventorySlotContents(9+slot,in(slot).copy())
        }

        def craftAuto():Seq[ItemStack] = {
            assert(crafter.tryCraft(),"Auto Crafter did not craft the plan")
            (9 until 27).map(crafter.getStackInSlot).filterNot(_.isEmpty)
        }

        try {
            val tank = FluidUtil.getFluidHandler(stack("thermalexpansion:reservoir"))
            assert(tank != null && tank.fill(new FluidStack(FluidRegistry.WATER,3000),true) == 3000)
            val full = tank.getContainer.copy()
            val clay = Array(ore("crystalSlag"),ore("crystalSlag"),new ItemStack(Blocks.DIRT),full) ++ Array.fill(5)(ItemStack.EMPTY)
            val clayOut = recipeOutput(world,"thermalfoundation:clay_ball",clay)
            assert(clayOut.getItem == Items.CLAY_BALL && clayOut.getCount == 4 && fluid(full) == 3000)

            class CraftEventProbe {
                var water = -1
                @SubscribeEvent def crafted(event:ItemCraftedEvent):Unit =
                    if (event.player eq player) && event.crafting.getItem == Items.CLAY_BALL then
                        water = fluid(event.craftMatrix.getStackInSlot(3))
            }
            val probe = new CraftEventProbe
            MinecraftForge.EVENT_BUS.register(probe)
            try craftBench(clay,clayOut)
            finally MinecraftForge.EVENT_BUS.unregister(probe)
            assert(fluid(bench.getStackInSlot(3)) == 2000,"Project Bench returned the wrong amount of water in the reservoir")
            assert(probe.water == 3000,s"Crafting event saw ${probe.water} mB instead of the original 3000 mB")
            craftBench(clay,clayOut,usePlan=true)
            assert(bench.getStackInSlot(3).isEmpty && fluid(bench.getStackInSlot(26)) == 2000)

            prepareAuto(clay,clayOut)
            val fluidResult = craftAuto()
            assert(fluidResult.size == 2 && fluidResult.exists(ItemStack.areItemStacksEqual(_,clayOut)) &&
                fluidResult.count(item => fluid(item) == 2000) == 1,"Auto Crafter lost the partially drained reservoir")

            prepareAuto(clay,clayOut)
            crafter.setInventorySlotContents(9,count(clay(0),4))
            crafter.setInventorySlotContents(10,count(clay(1),4))
            crafter.setInventorySlotContents(11,count(clay(2),2))
            for slot <- 13 until 27 do crafter.setInventorySlotContents(slot,new ItemStack(Blocks.STONE,64))
            val before = (9 until 27).map(crafter.getStackInSlot(_).copy())
            assert(!crafter.tryCraft() && (9 until 27).zip(before).forall((slot,item) =>
                ItemStack.areItemStacksEqual(crafter.getStackInSlot(slot),item)) && fluid(crafter.getStackInSlot(12)) == 3000,
                "A blocked remainder consumed crafting ingredients or drained the reservoir")
            println("PROJECTRED_THERMAL_RECIPE_PASS: fluid ingredient, reservoir remainder, crafting event and atomic failure")

            val upgrade = Array.fill(9)(ItemStack.EMPTY)
            upgrade(1) = new ItemStack(Blocks.GLASS)
            upgrade(3) = new ItemStack(Items.WATER_BUCKET)
            upgrade(4) = stack("mekanism:enrichedalloy")
            upgrade(5) = new ItemStack(Items.LAVA_BUCKET)
            upgrade(7) = new ItemStack(Blocks.GLASS)
            val upgradeOut = recipeOutput(world,"mekanism:stonegeneratorupgrade",upgrade)
            craftBench(upgrade,upgradeOut)
            assert(Seq(3,5).forall(slot => bench.getStackInSlot(slot).getItem == Items.BUCKET))
            prepareAuto(upgrade,upgradeOut)
            val buckets = craftAuto()
            assert(buckets.size == 2 && buckets.exists(ItemStack.areItemStacksEqual(_,upgradeOut)) &&
                buckets.filter(_.getItem == Items.BUCKET).map(_.getCount).sum == 2)

            val cube = stack("mekanism:energycube")
            cube.getOrCreateSubCompound("projectred_test").setBoolean("marker",true)
            cube.getTagCompound.setInteger("tier",0)
            val energy = cube.getCapability(ENERGY,null)
            assert(energy != null && energy.receiveEnergy(500,false) > 0,"Could not charge the basic energy cube")
            val advanced = Array(ore("alloyAdvanced"),stack("mekanism:energytablet"),ore("alloyAdvanced"),
                ore("ingotOsmium"),cube,ore("ingotOsmium"),
                ore("alloyAdvanced"),stack("mekanism:energytablet"),ore("alloyAdvanced"))
            val advancedOut = recipeOutput(world,"mekanism:energycube_0_1",advanced)
            assert(advancedOut.getTagCompound.getInteger("tier") == 1 &&
                advancedOut.getCapability(ENERGY,null).getEnergyStored > 0,"Native recipe did not preserve energy")
            craftBench(advanced,advancedOut,usePlan=true)
            prepareAuto(advanced,advancedOut)
            val charged = craftAuto()
            assert(charged.size == 1 && ItemStack.areItemStacksEqual(charged.head,advancedOut) &&
                charged.head.getCapability(ENERGY,null).getEnergyStored == advancedOut.getCapability(ENERGY,null).getEnergyStored)
            println("PROJECTRED_MEKANISM_RECIPE_PASS: two bucket remainders and a charged energy-cube upgrade")
        } finally {
            player.inventory.setItemStack(ItemStack.EMPTY)
            world.setBlockToAir(pos)
            world.setBlockToAir(autoPos)
        }
    }
}
