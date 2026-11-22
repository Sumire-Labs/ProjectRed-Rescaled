package mrtjp.projectred.verification

import com.mojang.authlib.GameProfile
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.expansion.{ItemPlan, TileAutoCrafter, TileBatteryBox, TileBlockPlacer, TileChargingBench, TileFireStarter, TileProjectBench}
import net.minecraft.entity.item.EntityItem
import net.minecraft.entity.passive.EntitySheep
import net.minecraft.init.{Blocks, Items}
import net.minecraft.item.{EnumDyeColor, ItemStack}
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.{AxisAlignedBB, BlockPos}
import net.minecraft.world.{World, WorldServer}
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.common.util.FakePlayerFactory
import net.minecraftforge.event.entity.player.PlayerInteractEvent
import net.minecraftforge.fml.common.eventhandler.{Event, SubscribeEvent}
import net.minecraftforge.items.CapabilityItemHandler.ITEM_HANDLER_CAPABILITY
import scala.jdk.CollectionConverters.*

object ExpansionDeviceParityChecks {
    def run(world: WorldServer): Unit = {
        val clock: World = world
        val time = clock.getTotalWorldTime
        val pos = new BlockPos(40, 94, 40)
        val touched = Vector(pos) ++ EnumFacing.VALUES.map(pos.offset(_))
        val machine = ProjectRedExpansion.machine2
        val player = FakePlayerFactory.get(world, new GameProfile(java.util.UUID.randomUUID(), "PRDeviceChecks"))
        def reset(meta: Int): Unit = {
            touched.foreach(world.setBlockToAir)
            world.setBlockState(pos, machine.getStateFromMeta(meta), 2)
        }
        def at(tick: Long): Unit = clock.getWorldInfo.setWorldTotalTime(tick)
        def setPower(active: Boolean): Unit =
            world.setBlockState(pos.north(), if active then Blocks.REDSTONE_BLOCK.getDefaultState else Blocks.AIR.getDefaultState, 3)

        try {
            for face <- EnumFacing.VALUES do {
                reset(2)
                val deployer = world.getTileEntity(pos).asInstanceOf[TileBlockPlacer]
                val target = pos.offset(face)
                deployer.onBlockPlaced(face.getIndex, player, new ItemStack(machine, 1, 2))
                assert(deployer.side == face.getOpposite.getIndex && deployer.rotation == 0)
                deployer.setInventorySlotContents(0, new ItemStack(Blocks.STONE, 2))
                deployer.onActivate()
                assert(world.getBlockState(target).getBlock == Blocks.STONE && deployer.getStackInSlot(0).getCount == 1,
                    s"Deployer did not use its actual clicked face on $face")
            }

            reset(2)
            val deployer = world.getTileEntity(pos).asInstanceOf[TileBlockPlacer]
            deployer.onBlockPlaced(EnumFacing.EAST.getIndex, player, new ItemStack(machine, 1, 2))
            val target = pos.east()
            val sheep = new EntitySheep(world)
            sheep.setPosition(target.getX + 0.5, target.getY, target.getZ + 0.5)
            sheep.setFleeceColor(EnumDyeColor.WHITE)
            world.spawnEntity(sheep)
            val blockClicks = new java.util.concurrent.atomic.AtomicInteger()
            val denyItem = new java.util.concurrent.atomic.AtomicBoolean(false)
            val removeDeployer = new java.util.concurrent.atomic.AtomicBoolean(false)
            val hook = new Object {
                @SubscribeEvent def clicked(event: PlayerInteractEvent.RightClickBlock): Unit =
                    if event.getPos == target then {
                        blockClicks.incrementAndGet()
                        assert(event.getFace == EnumFacing.WEST, "Deployer reported the wrong face to Forge")
                        if denyItem.get() then event.setUseItem(Event.Result.DENY)
                        if removeDeployer.get() then {
                            event.getEntityPlayer.getHeldItemMainhand.shrink(1)
                            world.setBlockToAir(pos)
                            event.setCanceled(true)
                        }
                    }
            }
            MinecraftForge.EVENT_BUS.register(hook)
            try {
                deployer.setInventorySlotContents(0, new ItemStack(Items.DYE, 2, EnumDyeColor.RED.getDyeDamage))
                deployer.onActivate()
                assert(sheep.getFleeceColor == EnumDyeColor.RED && deployer.getStackInSlot(0).getCount == 1 && blockClicks.get() == 0,
                    "Deployer must try the entity in front before dispatching a block click")
                sheep.setDead()
                denyItem.set(true)
                deployer.setInventorySlotContents(0, new ItemStack(Blocks.STONE, 2))
                deployer.onActivate()
                assert(world.isAirBlock(target) && deployer.getStackInSlot(0).getCount == 2 && blockClicks.get() == 1,
                    "Deployer bypassed Forge's use-item denial")
                denyItem.set(false)
                removeDeployer.set(true)
                deployer.setInventorySlotContents(0, new ItemStack(Items.ARROW, 2))
                deployer.onActivate()
                val drops = world.getEntitiesWithinAABB(classOf[EntityItem], new AxisAlignedBB(pos).grow(1)).asScala
                    .filter(_.getItem.getItem == Items.ARROW)
                assert(world.isAirBlock(pos) && drops.map(_.getItem.getCount).sum == 1,
                    "A Deployer removed during item use dropped an outdated inventory")
                drops.foreach(_.setDead())
            } finally {
                sheep.setDead()
                MinecraftForge.EVENT_BUS.unregister(hook)
            }

            reset(4)
            val fire = world.getTileEntity(pos).asInstanceOf[TileFireStarter]
            fire.onBlockPlaced(EnumFacing.UP.getIndex, player, new ItemStack(machine, 1, 4))
            setPower(true)
            assert(fire.active && fire.isFireSource(EnumFacing.UP.getIndex) && world.getBlockState(pos.up()).getBlock == Blocks.FIRE,
                s"Fire Starter did not ignite above itself (active=${fire.active}, side=${fire.side}, target=${world.getBlockState(pos.up())})")
            setPower(false)
            at(time + 3)
            fire.update()
            assert(fire.active && world.getBlockState(pos.up()).getBlock == Blocks.FIRE)
            setPower(true)
            at(time + 4)
            fire.update()
            assert(fire.active, "Brief loss of power extinguished the starter after power returned")
            setPower(false)
            at(time + 8)
            fire.update()
            assert(!fire.active && world.isAirBlock(pos.up()))
            fire.onBlockPlaced(EnumFacing.EAST.getIndex, player, new ItemStack(machine, 1, 4))
            setPower(true)
            assert(fire.isFireSource(EnumFacing.EAST.getIndex) && !fire.isFireSource(EnumFacing.UP.getIndex))
            assert(world.isAirBlock(pos.east()), "Fire Starter ignited an unsupported side position")

            reset(10)
            val bench = world.getTileEntity(pos).asInstanceOf[TileProjectBench]
            player.setPosition(pos.getX + 0.5, pos.getY, pos.getZ + 0.5)
            player.rotationYaw = 90F
            bench.onBlockPlaced(EnumFacing.UP.getIndex, player, new ItemStack(machine, 1, 10))
            assert(bench.rotation == codechicken.lib.vec.Rotation.rotationTo(0, player.getHorizontalFacing.getIndex))
            bench.setInventorySlotContents(0, new ItemStack(Blocks.LOG, 16))
            val benchAutomation = bench.getCapability(ITEM_HANDLER_CAPABILITY, null)
            assert(benchAutomation.getSlots == 18 && benchAutomation.getStackInSlot(0).isEmpty)
            bench.transferExcessToStorage()
            assert(bench.getStackInSlot(0).getCount == 12 && bench.getStackInSlot(9).getCount == 4)
            bench.setInventorySlotContents(27, new ItemStack(ProjectRedExpansion.itemPlan))
            val emptyPlan = bench.getStackInSlot(27)
            bench.writePlan()
            assert((bench.getStackInSlot(27) ne emptyPlan) && ItemPlan.hasRecipeInside(bench.getStackInSlot(27)),
                "Writing a plan did not publish a slot change")
            bench.clear()
            bench.setInventorySlotContents(0, new ItemStack(Blocks.LOG))
            for slot <- 9 until 27 do bench.setInventorySlotContents(slot, new ItemStack(Blocks.STONE, 64))
            for slot <- 0 until 36 do player.inventory.setInventorySlotContents(slot, new ItemStack(Blocks.STONE, 64))
            player.inventory.setInventorySlotContents(0, new ItemStack(Blocks.PLANKS, 63))
            val menu = bench.createContainer(player)
            assert(menu.transferStackInSlot(player, 28).isEmpty && player.inventory.getStackInSlot(0).getCount == 63 &&
                bench.getStackInSlot(0).getCount == 1, "Blocked result transfer gave away a partial craft")
            bench.setInventorySlotContents(9, ItemStack.EMPTY)
            assert(!menu.transferStackInSlot(player, 28).isEmpty)
            assert(player.inventory.getStackInSlot(0).getCount == 64 &&
                (9 until 27).map(bench.getStackInSlot).filter(_.getItem == net.minecraft.item.Item.getItemFromBlock(Blocks.PLANKS))
                    .map(_.getCount).sum == 3 && bench.getStackInSlot(0).isEmpty,
                "Shift-click could not move the whole recipe result across player and storage")
            player.inventory.setInventorySlotContents(0, new ItemStack(Items.STICK))
            player.inventory.setInventorySlotContents(9, ItemStack.EMPTY)
            menu.transferStackInSlot(player, 56)
            assert(player.inventory.getStackInSlot(0).isEmpty && player.inventory.getStackInSlot(9).getItem == Items.STICK)

            for meta <- Seq(0, 1, 2, 4, 6, 8, 9, 10, 11) do {
                val state = machine.getStateFromMeta(meta)
                world.setBlockState(pos, state, 2)
                assert(state.getBlockHardness(world, pos) == 3.5F && machine.getExplosionResistance(world, pos, null, null) == 3.5F)
                assert(machine.getHarvestTool(state) == "pickaxe" && machine.getHarvestLevel(state) == 1)
            }

            reset(5)
            val batteryBox = world.getTileEntity(pos).asInstanceOf[TileBatteryBox]
            val woodState = world.getBlockState(pos)
            assert(woodState.getBlockHardness(world, pos) == 2.5F && woodState.getMaterial == net.minecraft.block.material.Material.WOOD)
            assert(machine.getExplosionResistance(world, pos, null, null) == 2.5F)
            val batteryMenu = batteryBox.createContainer(player)
            assert(batteryBox.getCapability(ITEM_HANDLER_CAPABILITY, null).getSlots == 1)
            player.inventory.clear()
            player.inventory.setInventorySlotContents(9, new ItemStack(ProjectRedExpansion.itemBattery))
            batteryBox.powerStored = batteryBox.getMaxStorage
            batteryMenu.transferStackInSlot(player, 2)
            assert(!batteryBox.getStackInSlot(0).isEmpty && batteryBox.getStackInSlot(1).isEmpty,
                "A full Battery Box put a battery into the discharge slot")
            batteryBox.clear()
            player.inventory.setInventorySlotContents(9, new ItemStack(ProjectRedExpansion.itemBattery))
            batteryBox.powerStored = 0
            batteryMenu.transferStackInSlot(player, 2)
            assert(batteryBox.getStackInSlot(0).isEmpty && !batteryBox.getStackInSlot(1).isEmpty)
            assert(!batteryBox.getCapability(ITEM_HANDLER_CAPABILITY, null).getStackInSlot(0).isEmpty &&
                batteryBox.getCapability(ITEM_HANDLER_CAPABILITY, EnumFacing.UP).getStackInSlot(0).isEmpty)

            reset(6)
            val chargingBench = world.getTileEntity(pos).asInstanceOf[TileChargingBench]
            val chargingMenu = chargingBench.createContainer(player)
            assert(chargingBench.getCapability(ITEM_HANDLER_CAPABILITY, null).getSlots == 8)
            player.inventory.clear()
            player.inventory.setInventorySlotContents(9, new ItemStack(Items.STICK))
            chargingMenu.transferStackInSlot(player, 16)
            assert(player.inventory.getStackInSlot(0).getItem == Items.STICK && chargingBench.isEmpty)

            reset(11)
            val crafter = world.getTileEntity(pos).asInstanceOf[TileAutoCrafter]
            val crafterMenu = crafter.createContainer(player)
            assert(crafter.getCapability(ITEM_HANDLER_CAPABILITY, null).getSlots == 18)
            player.inventory.clear()
            for slot <- 9 until 27 do crafter.setInventorySlotContents(slot, new ItemStack(Blocks.STONE, 64))
            player.inventory.setInventorySlotContents(9, new ItemStack(Items.STICK, 2))
            crafterMenu.transferStackInSlot(player, 27)
            assert(player.inventory.getStackInSlot(0).getCount == 2 && player.inventory.getStackInSlot(9).isEmpty,
                "Auto Crafter with full storage did not shift-click to the other player inventory range")
        } finally {
            touched.foreach(world.setBlockToAir)
            at(time)
        }
        println("PROJECTRED_EXPANSION_DEVICE_PARITY_PASS: Deployer, Fire Starter, Bench transactions, mining and machine shift-clicks")
    }
}
