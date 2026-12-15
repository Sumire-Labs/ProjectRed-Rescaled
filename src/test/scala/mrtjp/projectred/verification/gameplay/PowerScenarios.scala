package mrtjp.projectred.verification.gameplay

import codechicken.multipart.BlockMultipart
import mrtjp.core.data.KeyTracking
import mrtjp.projectred.{ProjectRedCore, ProjectRedExpansion}
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.expansion.*
import mrtjp.projectred.transmission.{FramedLowLoadPowerLine, LowLoadPowerLine, WireDef}
import net.minecraft.block.BlockHopper
import net.minecraft.client.settings.KeyBinding
import net.minecraft.client.util.ITooltipFlag
import net.minecraft.entity.item.EntityItem
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.EntityEquipmentSlot
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.item.crafting.FurnaceRecipes
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.{TileEntity, TileEntityHopper}
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.BlockPos
import scala.jdk.CollectionConverters.*
import scala.reflect.ClassTag

/**
  * The electrotine power system as a player meets it: generator, power line, battery box, charging
  * bench, inductive furnace, solar panel, teleposer and the electric tools.
  *
  * Timings come from the shared conductor model (160 F machines, 16 F wires, 0.01 ohm): power creeps
  * along a line, so the waits below are several times the simulated nominal duration.
  */
object PowerScenarios extends ScenarioSuite {
    private def m1 = ProjectRedExpansion.machine1
    private def m2 = ProjectRedExpansion.machine2
    private def generatorItem = new ItemStack(m1, 1, 1)
    private def furnaceItem = new ItemStack(m1, 1, 0)
    private def boxItem = new ItemStack(m2, 1, 5)
    private def benchItem = new ItemStack(m2, 1, 6)
    private def teleposerItem = new ItemStack(m2, 1, 7)
    /** A battery box as it drops after being charged: the item carries the stored power. */
    private def chargedBox(stored:Int):ItemStack = {
        val stack = boxItem
        val tag = new NBTTagCompound
        tag.setInteger("storage", stored)
        tag.setInteger("rstorage", math.min(8, 8*stored/8000))
        stack.setTagCompound(tag)
        stack
    }
    private def dust(n:Int) = PartDefs.ELECTROTINE.makeStack(n)
    private def isDust(stack:ItemStack) = stack.getItem == ProjectRedCore.itemPart && stack.getItemDamage == PartDefs.ELECTROTINE.meta
    private def wire = WireDef.POWER_LOWLOAD.makeStack
    private def framedWire = WireDef.POWER_LOWLOAD.makeFramedStack
    private def emptyBattery = ProjectRedExpansion.itemEmptybattery
    private def battery = ProjectRedExpansion.itemBattery
    private def screwdriver = ProjectRedExpansion.itemScrewdriver
    private def jetpack = ProjectRedExpansion.itemJetpack
    private def is(item:Item)(stack:ItemStack) = stack.getItem == item
    private def isBlockItem(stack:ItemStack, block:net.minecraft.block.Block, meta:Int) =
        stack.getItem == Item.getItemFromBlock(block) && stack.getItemDamage == meta

    /** Places a machine on top of the block below `pos`, as a player clicking the floor. */
    private def machine(s:Scene, stack:ItemStack, pos:BlockPos):Unit = {
        val result = s.place(stack, pos.down(), EnumFacing.UP)
        s.must(s.world.getTileEntity(pos) != null && s.world.getBlockState(pos).getBlock == net.minecraft.block.Block.getBlockFromItem(stack.getItem),
            s"could not place ${stack.getDisplayName} at ${s.rel(pos)} (result $result, found ${s.world.getBlockState(pos)})")
    }
    private def lay(s:Scene, positions:Seq[BlockPos]):Unit =
        for pos <- positions do {
            val result = s.place(wire, pos.down(), EnumFacing.UP)
            s.check(result == EnumActionResult.SUCCESS && BlockMultipart.getPart(s.world, pos, 0).isInstanceOf[LowLoadPowerLine],
                s"could not lay power line at ${s.rel(pos)} (result $result)")
        }
    /** Opens the generator, shift-clicks `n` dust into it and walks away. */
    private def fuel(s:Scene, pos:BlockPos, n:Int):Unit = {
        s.open(pos)
        s.give(dust(n))
        s.shiftClick(s.playerSlot(isDust))
        s.check(s.count(isDust) == 0, s"shift-clicking $n electrotine dust left ${s.count(isDust)} in the player's inventory")
        s.close(); s.home()
    }
    private def gen(s:Scene, pos:BlockPos) = s.tile[TileElectrotineGenerator](pos)
    private def box(s:Scene, pos:BlockPos) = s.tile[TileBatteryBox](pos)
    private def bench(s:Scene, pos:BlockPos) = s.tile[TileChargingBench](pos)
    private def furnace(s:Scene, pos:BlockPos) = s.tile[TileInductiveFurnace](pos)

    /** Reads the client world's copy of a tile; None when the client has no such tile there. */
    private def clientTile[T <: TileEntity : ClassTag, R](s:Scene, pos:BlockPos)(read:T => R):Option[R] =
        s.client { mc =>
            if mc.world == null then None
            else mc.world.getTileEntity(pos) match {
                case t:T => Some(read(t))
                case _ => None
            }
        }
    /** Like `Scene.eventually`, but the condition runs on the scenario thread so it may ask the client. */
    private def clientEventually(s:Scene, max:Int, what: => String)(condition: => Boolean):Boolean = {
        val deadline = s.elapsed+max
        while !condition do {
            if s.elapsed >= deadline then { s.failures += s"timed out after $max ticks waiting for $what"; return false }
            Thread.sleep(25)
        }
        true
    }
    private def screenShows(s:Scene, gui:String):Unit =
        clientEventually(s, 60, s"the client to show $gui (showing '${s.clientScreen}')")(s.clientScreen.endsWith(gui))

    /** Saves the tile to NBT and puts a freshly loaded copy in its place, as a chunk reload does. */
    private def reload(s:Scene, pos:BlockPos):Unit = s.sync {
        val world = s.world
        val old = world.getTileEntity(pos)
        if old == null then s.fail(s"no tile to reload at ${s.rel(pos)}")
        val tag = old.writeToNBT(new NBTTagCompound)
        world.removeTileEntity(pos)
        val fresh = TileEntity.create(world, tag)
        if fresh == null then s.fail(s"tile at ${s.rel(pos)} could not be recreated from its own NBT $tag")
        world.setTileEntity(pos, fresh)
        val state = world.getBlockState(pos)
        world.notifyBlockUpdate(pos, state, state, 3)
    }

    /** Inputs a vanilla furnace smelts in this pack, with the vanilla result of one operation. */
    private def smeltables(s:Scene):Seq[(ItemStack, ItemStack)] = s.sync {
        Seq(new ItemStack(Blocks.IRON_ORE), new ItemStack(Blocks.SAND), new ItemStack(Blocks.COBBLESTONE), new ItemStack(Blocks.GOLD_ORE),
            new ItemStack(Blocks.NETHERRACK), new ItemStack(Items.CLAY_BALL), new ItemStack(Blocks.CACTUS))
            .map(in => in -> FurnaceRecipes.instance.getSmeltingResult(in).copy())
            .filter { case (in, out) => !out.isEmpty && in.getMaxStackSize >= 16 && out.getMaxStackSize >= 16 }
    }
    private def same(a:ItemStack, b:ItemStack) = a.getItem == b.getItem && a.getItemDamage == b.getItemDamage
    private def give(s:Scene, stack:ItemStack, n:Int):Unit = { val c = stack.copy(); c.setCount(n); s.give(c) }
    /** A furnace at `pos` with fully charged battery boxes against its west, east and north sides. */
    private def furnaceRig(s:Scene, pos:BlockPos, boxes:Seq[EnumFacing] = Seq(EnumFacing.WEST, EnumFacing.EAST, EnumFacing.NORTH)):Unit = {
        machine(s, furnaceItem, pos)
        for side <- boxes do machine(s, chargedBox(8000), pos.offset(side))
        s.eventually(900, s"the furnace next to ${boxes.size} charged battery boxes to be powered (charge ${furnace(s, pos).cond.charge})")(furnace(s, pos).cond.canWork)
    }
    private def dropPearl(s:Scene, pos:BlockPos):Unit = s.sync {
        val item = new EntityItem(s.world, pos.getX+.5, pos.getY+1.15, pos.getZ+.5, new ItemStack(Items.ENDER_PEARL))
        item.motionX = 0; item.motionY = 0; item.motionZ = 0
        item.setDefaultPickupDelay()
        s.world.spawnEntity(item)
    }
    private def chest(s:Scene):ItemStack = s.sync(s.player.getItemStackFromSlot(EntityEquipmentSlot.CHEST).copy())
    private def pressJump(s:Scene, down:Boolean):Unit = s.client(mc => KeyBinding.setKeyBindState(mc.gameSettings.keyBindJump.getKeyCode, down))

    val scenarios:Seq[Scenario] = Seq(
        scenario("power: an enchanted battery keeps its enchantment and name through charging and draining") { s =>
            val stack = new ItemStack(emptyBattery)
            stack.addEnchantment(net.minecraft.init.Enchantments.UNBREAKING, 1)
            stack.setStackDisplayName("Field Cell")
            val (charged, added) = emptyBattery.addPower(stack, 100)
            s.check(added > 0 && charged.getItem == battery, s"charging an empty battery gave $charged (added $added)")
            s.check(charged.isItemEnchanted && charged.getDisplayName == "Field Cell",
                s"charging lost the battery's enchantment or name: enchanted=${charged.isItemEnchanted}, name=${charged.getDisplayName}")
            val (drained, _) = battery.drawPower(charged, Int.MaxValue)
            s.check(drained.getItem == emptyBattery, s"fully draining a battery gave $drained")
            s.check(drained.isItemEnchanted && drained.getDisplayName == "Field Cell",
                s"draining lost the battery's enchantment or name: enchanted=${drained.isItemEnchanted}, name=${drained.getDisplayName}")
            s.check(new ItemStack(emptyBattery).getDisplayName != new ItemStack(battery).getDisplayName,
                s"empty and charged batteries share the name ${new ItemStack(battery).getDisplayName}")
        },

        scenario("power: generator takes electrotine dust through its GUI, burns it and builds up charge") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, generatorItem, pos)
            s.open(pos)
            screenShows(s, "GuiElectrotineGenerator")
            val fuelSlot = s.machineSlots.head
            s.check(s.machineSlots.size == 1, s"generator GUI has ${s.machineSlots.size} machine slots, expected one fuel slot")

            // Wrong item: neither a click nor a shift-click may put cobblestone into the fuel slot.
            s.give(new ItemStack(Blocks.COBBLESTONE, 8))
            val cobble = s.playerSlot(is(Item.getItemFromBlock(Blocks.COBBLESTONE)))
            s.click(cobble); s.click(fuelSlot)
            s.check(s.slot(fuelSlot).isEmpty && s.cursor.getCount == 8, s"cobblestone clicked onto the fuel slot: slot ${s.slot(fuelSlot)}, cursor ${s.cursor}")
            s.click(cobble)
            s.shiftClick(cobble)
            s.check(s.slot(fuelSlot).isEmpty && s.count(Item.getItemFromBlock(Blocks.COBBLESTONE)) == 8,
                s"shift-clicked cobblestone: fuel slot ${s.slot(fuelSlot)}, player keeps ${s.count(Item.getItemFromBlock(Blocks.COBBLESTONE))} of 8")

            // Dust by plain click, then more by shift-click.
            s.give(dust(8))
            s.click(s.playerSlot(isDust)); s.click(fuelSlot)
            s.check(s.cursor.isEmpty, s"clicking 8 dust onto the empty fuel slot left ${s.cursor} on the cursor")
            s.ticks(4)
            s.check(s.slot(fuelSlot).getCount == 7, s"fuel slot holds ${s.slot(fuelSlot)} a few ticks after 8 dust went in, expected 7 (one burning)")
            val burn = s.sync(gen(s, pos).burnTimeRemaining)
            s.check(burn > 2600 && burn <= 2750, s"burn time right after the first dust is $burn, expected just under 2750")
            s.give(dust(10))
            s.shiftClick(s.playerSlot(isDust))
            s.check(s.slot(fuelSlot).getCount == 17 && s.count(isDust) == 0, s"after shift-clicking 10 more dust the slot holds ${s.slot(fuelSlot)}, player ${s.count(isDust)}")

            // With the GUI open the client's bars follow the server.
            clientEventually(s, 60, "the client GUI to show burn time and storage")(
                clientTile[TileElectrotineGenerator, Boolean](s, pos)(t => t.burnTimeRemaining > 0).contains(true))
            clientEventually(s, 60, "the client block to show the burning texture")(
                clientTile[TileElectrotineGenerator, Boolean](s, pos)(_.isBurning).contains(true))

            // Shift-click out and back in.
            s.shiftClick(fuelSlot)
            s.check(s.slot(fuelSlot).isEmpty && s.count(isDust) == 17, s"shift-clicking the fuel out: slot ${s.slot(fuelSlot)}, player has ${s.count(isDust)} of 17")
            s.shiftClick(s.playerSlot(isDust))
            s.check(s.slot(fuelSlot).getCount == 17, s"shift-clicking the fuel back: slot ${s.slot(fuelSlot)}")

            s.eventually(600, s"the generator's conductor to reach 100 V (charge ${gen(s, pos).cond.charge})")(gen(s, pos).cond.charge >= 1000)
            s.check(gen(s, pos).cond.charge <= 1210, s"generator charged its conductor to ${gen(s, pos).cond.charge}, target is 1200")
            clientEventually(s, 60, "the client GUI to show the conductor charge")(
                clientTile[TileElectrotineGenerator, Int](s, pos)(_.cond.charge).exists(_ >= 900))
            clientEventually(s, 60, "the client block to show the charged texture")(
                clientTile[TileElectrotineGenerator, Boolean](s, pos)(_.isCharged).contains(true))
            s.screenshot()
            s.close()
        },

        scenario("power: first setup - generator feeds a battery box and a charging bench over power line") { s =>
            val (benchPos, genPos, boxPos, lonely) = (s.at(-2, 0, 0), s.at(0, 0, 0), s.at(2, 0, 0), s.at(0, 0, 5))
            machine(s, generatorItem, genPos); machine(s, boxItem, boxPos); machine(s, benchItem, benchPos)
            machine(s, benchItem, lonely)
            lay(s, Seq(s.at(-1, 0, 0), s.at(1, 0, 0)))
            s.ticks(20)
            s.check(box(s, boxPos).powerStored == 0 && bench(s, benchPos).cond.charge == 0, "machines gained power before the generator had any fuel")
            fuel(s, genPos, 16)
            s.eventually(1500, s"the charging bench to start storing power (charge ${bench(s, benchPos).cond.charge}, stored ${bench(s, benchPos).powerStorage})")(
                bench(s, benchPos).powerStorage >= 20)
            clientEventually(s, 60, "the client charging bench to show its powered texture")(
                clientTile[TileChargingBench, Boolean](s, benchPos)(_.isCharged).contains(true))
            s.eventually(2200, s"the battery box to start filling (charge ${box(s, boxPos).cond.charge}, stored ${box(s, boxPos).powerStored})")(
                box(s, boxPos).powerStored >= 5)
            s.check(bench(s, lonely).cond.charge == 0 && bench(s, lonely).powerStorage == 0,
                s"a charging bench with no power line got charge ${bench(s, lonely).cond.charge}, stored ${bench(s, lonely).powerStorage}")
            s.check(gen(s, genPos).getStackInSlot(0).getCount < 16, "the generator ran without consuming any dust")
            s.screenshot()

            // An empty battery in the box's charge slot turns into a (partly) charged Battery.
            s.open(boxPos)
            s.give(new ItemStack(emptyBattery))
            s.click(s.playerSlot(is(emptyBattery))); s.click(s.machineSlots.head)
            s.eventually(300, s"the empty battery in the battery box to take charge (slot ${s.slot(s.machineSlots.head)}, box stored ${box(s, boxPos).powerStored})") {
                val st = s.slot(s.machineSlots.head); st.getItem == battery && st.getItemDamage < 1600
            }
            s.close(); s.home()

            s.open(benchPos)
            s.give(new ItemStack(emptyBattery))
            s.shiftClick(s.playerSlot(is(emptyBattery)))
            s.check(s.machineSlots.take(8).exists(i => !s.slot(i).isEmpty), "shift-clicking an empty battery did not put it into the bench's input slots")
            s.eventually(300, s"the empty battery in the charging bench to take charge (slots ${s.machineSlots.map(s.slot).filterNot(_.isEmpty)})")(
                s.machineSlots.exists { i => val st = s.slot(i); st.getItem == battery && st.getItemDamage < 1600 })
            s.close()
        },

        scenario("power: generator without fuel stays dark and produces nothing") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, generatorItem, pos)
            machine(s, boxItem, s.at(1, 0, 0))
            s.ticks(60)
            val g = gen(s, pos)
            s.check(g.cond.charge == 0 && g.powerStorage == 0 && g.burnTimeRemaining == 0,
                s"unfuelled generator has charge ${g.cond.charge}, storage ${g.powerStorage}, burn ${g.burnTimeRemaining}")
            s.check(box(s, s.at(1, 0, 0)).powerStored == 0, "battery box next to an unfuelled generator gained power")
            val client = clientTile[TileElectrotineGenerator, (Boolean, Boolean)](s, pos)(t => (t.isBurning, t.isCharged))
            s.check(client.contains((false, false)), s"client shows the unfuelled generator as (burning, charged) = $client")
        },

        scenario("power: one electrotine dust lasts about 275 ticks while the generator is charging") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, generatorItem, pos)
            fuel(s, pos, 2)
            s.await(60, "the first dust to start burning")(gen(s, pos).burnTimeRemaining > 0)
            val (t1, b1) = s.sync((Runner.tick, gen(s, pos).burnTimeRemaining))
            s.check(gen(s, pos).getStackInSlot(0).getCount == 1, s"two dust went in, one should be burning; slot holds ${gen(s, pos).getStackInSlot(0)}")
            s.ticks(100)
            val (t2, b2, left) = s.sync((Runner.tick, gen(s, pos).burnTimeRemaining, gen(s, pos).getStackInSlot(0).getCount))
            val rate = (b1-b2).toDouble/(t2-t1)
            s.check(rate >= 9.5 && rate <= 10.5, s"burn time fell from $b1 to $b2 in ${t2-t1} ticks ($rate per tick), expected 10 per tick while charging")
            s.check(left == 1, s"the second dust was taken after only ${t2-t1} ticks (slot count $left)")
            s.eventually(600, "the second dust to be taken once the first is spent")(gen(s, pos).getStackInSlot(0).isEmpty)
            val t3 = s.sync(Runner.tick)
            val first = (t3-t1)+(2750-b1)/10
            s.check(first >= 262 && first <= 290, s"the first dust lasted about $first ticks, expected about 275")
            s.eventually(900, s"the generator to burn out after its last dust (burn ${gen(s, pos).burnTimeRemaining})")(gen(s, pos).burnTimeRemaining == 0)
            s.note(s"two dust left the generator with storage ${s.sync(gen(s, pos).powerStorage)}/800 and conductor charge ${s.sync(gen(s, pos).cond.charge)}")
            clientEventually(s, 60, "the client generator to stop showing the burning texture")(
                clientTile[TileElectrotineGenerator, Boolean](s, pos)(_.isBurning).contains(false))
        },

        scenario("power: breaking a fuelled generator in survival drops the block and its remaining dust") { s =>
            val pos = s.at(0, 0, 0)
            s.survival()
            s.hold(new ItemStack(m1, 2, 1))
            s.use(pos.down(), EnumFacing.UP)
            s.check(s.held.getCount == 1, s"placing one generator in survival left ${s.held} in hand")
            s.must(s.world.getTileEntity(pos).isInstanceOf[TileElectrotineGenerator], "generator was not placed")
            s.open(pos)
            s.give(dust(6))
            s.shiftClick(s.playerSlot(isDust))
            s.ticks(4)
            s.close(); s.home()
            val left = s.sync(gen(s, pos).getStackInSlot(0).getCount)
            s.check(left == 5, s"generator holds $left dust after 6 went in, expected 5 (one burning)")
            s.hold(new ItemStack(Items.DIAMOND_PICKAXE))
            val canHarvest = s.sync(s.world.getBlockState(pos).getBlock.canHarvestBlock(s.world, pos, s.player))
            s.clearDrops()
            s.check(s.break(pos), "breaking the generator reported failure")
            s.ticks(3)
            s.check(s.isAir(pos), "the generator is still there after being broken")
            val drops = s.drops
            val dustDropped = drops.filter(isDust).map(_.getCount).sum
            s.check(dustDropped == left, s"breaking the generator dropped $dustDropped dust, it held $left: $drops")
            val blocks = drops.filter(isBlockItem(_, m1, 1)).map(_.getCount).sum
            if canHarvest then s.check(blocks == 1, s"breaking the generator with a diamond pickaxe dropped $blocks generators: $drops")
            else s.note(s"a diamond pickaxe cannot harvest the generator in this pack; it dropped $blocks generators")
        },

        scenario("power: cutting the power line stops the battery box filling, rejoining resumes it") { s =>
            val (genPos, boxPos, mid) = (s.at(-2, 0, 0), s.at(2, 0, 0), s.at(0, 0, 0))
            machine(s, generatorItem, genPos); machine(s, boxItem, boxPos)
            lay(s, Seq(s.at(-1, 0, 0), mid, s.at(1, 0, 0)))
            fuel(s, genPos, 32)
            s.eventually(2400, s"the battery box to start filling through three wires (charge ${box(s, boxPos).cond.charge})")(box(s, boxPos).powerStored >= 5)
            s.check(s.breakFromAbove(mid), "breaking the middle wire reported failure")
            s.ticks(80)
            val before = s.sync(box(s, boxPos).powerStored)
            s.ticks(120)
            val after = s.sync(box(s, boxPos).powerStored)
            s.check(after-before <= 2, s"battery box kept filling with the line cut: $before -> $after in 120 ticks")
            s.check(gen(s, genPos).cond.charge >= 900, s"generator side lost its charge after the cut: ${gen(s, genPos).cond.charge}")
            lay(s, Seq(mid))
            s.eventually(1200, s"the battery box to fill again after the wire was relaid (stored ${box(s, boxPos).powerStored}, was $after)")(
                box(s, boxPos).powerStored >= after+5)
        },

        scenario("power: a power line with corners carries power to a bench, an unconnected bench gets nothing") { s =>
            val genPos = s.at(-4, 0, -2)
            val path = (-3 to 0).map(s.at(_, 0, -2)) ++ Seq(s.at(0, 0, -1), s.at(0, 0, 0), s.at(1, 0, 0), s.at(2, 0, 0))
            val (benchPos, lonely) = (s.at(3, 0, 0), s.at(1, 0, 2))
            machine(s, generatorItem, genPos); machine(s, benchItem, benchPos); machine(s, benchItem, lonely)
            lay(s, path)
            fuel(s, genPos, 32)
            s.eventually(2600, s"the bench behind ${path.size} wires and two corners to be powered (charge ${bench(s, benchPos).cond.charge})")(
                bench(s, benchPos).cond.canWork)
            s.note(s"bench behind ${path.size} wires became powered after ${s.elapsed} ticks")
            s.eventually(600, "the bench to store power")(bench(s, benchPos).powerStorage >= 30)
            s.check(bench(s, lonely).cond.charge == 0, s"a bench two blocks away from the line has charge ${bench(s, lonely).cond.charge}")
            s.screenshot()
        },

        scenario("power: power line climbs a wall and feeds a machine on top") { s =>
            for x <- 0 to 1; y <- 0 to 1 do s.set(s.at(x, y, 0), Blocks.STONEBRICK)
            val (genPos, benchPos) = (s.at(-2, 0, 0), s.at(1, 2, 0))
            machine(s, generatorItem, genPos)
            lay(s, Seq(s.at(-1, 0, 0)))
            for y <- 0 to 1 do {
                val result = s.place(wire, s.at(0, y, 0), EnumFacing.WEST)
                s.check(result == EnumActionResult.SUCCESS && BlockMultipart.getPart(s.world, s.at(-1, y, 0), EnumFacing.EAST.getIndex).isInstanceOf[LowLoadPowerLine],
                    s"could not place power line on the wall at height $y ($result)")
            }
            val top = s.place(wire, s.at(0, 1, 0), EnumFacing.UP)
            s.check(top == EnumActionResult.SUCCESS && BlockMultipart.getPart(s.world, s.at(0, 2, 0), 0).isInstanceOf[LowLoadPowerLine], s"could not place power line on top of the wall ($top)")
            machine(s, benchItem, benchPos)
            fuel(s, genPos, 32)
            s.screenshot()
            s.eventually(2200, s"the bench on top of the wall to be powered (charge ${bench(s, benchPos).cond.charge})")(bench(s, benchPos).cond.canWork)
        },

        scenario("power: framed power line carries power through the air") { s =>
            s.set(s.at(-2, 0, 0), Blocks.STONEBRICK); s.set(s.at(2, 0, 0), Blocks.STONEBRICK)
            val (genPos, benchPos) = (s.at(-2, 1, 0), s.at(2, 1, 0))
            machine(s, generatorItem, genPos); machine(s, benchItem, benchPos)
            // Sneak-click the generator's side so the click places the wire instead of opening the GUI.
            val first = s.place(framedWire, genPos, EnumFacing.EAST, sneak = true)
            s.check(first == EnumActionResult.SUCCESS && !s.containerOpen, s"sneak-placing framed power line against the generator: $first, container open ${s.containerOpen}")
            for x <- -1 to 0 do s.place(framedWire, s.at(x, 1, 0), EnumFacing.EAST)
            for x <- -1 to 1 do {
                s.check(BlockMultipart.getPart(s.world, s.at(x, 1, 0), 6).isInstanceOf[FramedLowLoadPowerLine], s"no framed power line at ${s.rel(s.at(x, 1, 0))}")
                s.check(s.isAir(s.at(x, 0, 0)), "the framed line is supposed to hang in the air")
            }
            fuel(s, genPos, 32)
            s.screenshot()
            s.eventually(2000, s"the bench behind three framed wires to be powered (charge ${bench(s, benchPos).cond.charge})")(bench(s, benchPos).cond.canWork)
        },

        scenario("power: two generators on one line both burn and fill a battery box") { s =>
            val (g1, g2, boxPos) = (s.at(-3, 0, 0), s.at(3, 0, 0), s.at(0, 0, 0))
            machine(s, generatorItem, g1); machine(s, generatorItem, g2); machine(s, boxItem, boxPos)
            lay(s, Seq(-2, -1, 1, 2).map(s.at(_, 0, 0)))
            fuel(s, g1, 16); fuel(s, g2, 16)
            s.eventually(2000, s"the battery box between two generators to fill (charge ${box(s, boxPos).cond.charge}, stored ${box(s, boxPos).powerStored})")(
                box(s, boxPos).powerStored >= 20)
            for pos <- Seq(g1, g2) do
                s.check(gen(s, pos).getStackInSlot(0).getCount < 16 && (gen(s, pos).burnTimeRemaining > 0 || gen(s, pos).powerStorage > 0),
                    s"generator at ${s.rel(pos)} is not working: dust ${gen(s, pos).getStackInSlot(0).getCount}, burn ${gen(s, pos).burnTimeRemaining}")
            val a = s.sync(box(s, boxPos).powerStored); s.ticks(100); val b = s.sync(box(s, boxPos).powerStored)
            s.check(b > a, s"battery box stopped filling with both generators burning: $a -> $b")
            s.note(s"two generators through two wires each fill the box at ${(b-a)/100.0} units per tick")
        },

        scenario("power: battery box keeps its charge when broken and placed again") { s =>
            val pos = s.at(0, 0, 0)
            s.survival()
            s.hold(chargedBox(5000))
            val placed = s.sync { s.use(pos.down(), EnumFacing.UP); box(s, pos).powerStored }
            s.check(placed == 5000, s"a box item carrying 5000 was placed with $placed stored")
            s.check(s.held.isEmpty, s"placing the box in survival left ${s.held} in hand")
            s.eventually(300, s"the box to bring its own conductor up to 80 V (charge ${box(s, pos).cond.charge})")(box(s, pos).cond.charge >= 790)
            s.ticks(5)
            clientEventually(s, 60, "the client box to show the same fill level as the server")(
                clientTile[TileBatteryBox, Int](s, pos)(_.getStorageScaled(8)).contains(s.sync(box(s, pos).getStorageScaled(8))))
            val pick = s.sync(m2.getPickBlock(s.world.getBlockState(pos), null, s.world, pos, s.player))
            val pickStored = if pick.hasTagCompound then pick.getTagCompound.getInteger("storage") else 0
            s.check(pickStored == s.sync(box(s, pos).powerStored), s"pick-block of a charged box carries $pickStored, the box holds ${s.sync(box(s, pos).powerStored)}")

            s.hold(ItemStack.EMPTY); s.clearDrops()
            val stored = s.sync { val v = box(s, pos).powerStored; s.player.interactionManager.tryHarvestBlock(pos); v }
            s.ticks(3)
            s.check(stored >= 4500, s"the box spent ${5000-stored} of 5000 just sitting unconnected")
            val boxes = s.drops.filter(isBlockItem(_, m2, 5))
            s.must(boxes.size == 1 && boxes.head.getCount == 1, s"breaking the box by hand dropped ${s.drops}, expected one battery box")
            val drop = boxes.head
            val tag = Option(drop.getTagCompound).getOrElse(new NBTTagCompound)
            s.check(tag.getInteger("storage") == stored && tag.getInteger("rstorage") == 8*stored/8000,
                s"dropped box carries $tag, the box held $stored")
            val tooltip = s.client(mc => drop.getTooltip(mc.player, ITooltipFlag.TooltipFlags.NORMAL).asScala.toVector)
            s.check(tooltip.exists(_.contains(stored.toString)), s"the charged box's tooltip does not show its stored power ($stored): $tooltip")

            s.clearDrops()
            s.hold(drop)
            val again = s.sync { s.use(pos.down(), EnumFacing.UP); box(s, pos).powerStored }
            s.check(again == stored, s"re-placing the dropped box gave $again stored, the item carried $stored")

            // Boxes with different charges stay separate stacks; a never-charged box drops a plain item.
            s.clearInventory()
            s.give(chargedBox(1000)); s.give(chargedBox(2000)); s.give(chargedBox(1000))
            val stacks = s.sync(s.player.inventory.mainInventory.asScala.filter(isBlockItem(_, m2, 5)).map(st => st.getTagCompound.getInteger("storage") -> st.getCount).toVector.sorted)
            s.check(stacks == Vector(1000 -> 2, 2000 -> 1), s"boxes carrying 1000, 2000 and 1000 ended up as $stacks (storage -> count)")
            s.clearInventory()
            val plainPos = s.at(4, 0, 0)
            s.hold(boxItem); s.use(plainPos.down(), EnumFacing.UP)
            s.hold(ItemStack.EMPTY); s.clearDrops(); s.break(plainPos); s.ticks(3)
            val plain = s.drops.filter(isBlockItem(_, m2, 5))
            s.check(plain.size == 1 && !plain.head.hasTagCompound, s"an uncharged box dropped $plain (tags ${plain.map(_.getTagCompound)}), expected a plain stackable box")
        },

        scenario("power: battery box GUI charges an empty battery and takes the charge back") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, chargedBox(8000), pos)
            s.eventually(300, s"the box to settle its own conductor (charge ${box(s, pos).cond.charge})")(box(s, pos).cond.charge >= 790)
            s.ticks(5)
            val p0 = s.sync(box(s, pos).powerStored)
            s.open(pos)
            screenShows(s, "GuiBatteryBox")
            val Seq(chargeSlot, dischargeSlot) = s.machineSlots.take(2)
            clientEventually(s, 60, s"the client GUI to show the stored power $p0")(clientTile[TileBatteryBox, Int](s, pos)(_.powerStored).contains(p0))

            // Things that are not batteries stay out.
            s.give(new ItemStack(Blocks.COBBLESTONE))
            val cobble = s.playerSlot(is(Item.getItemFromBlock(Blocks.COBBLESTONE)))
            s.click(cobble); s.click(chargeSlot)
            s.check(s.slot(chargeSlot).isEmpty, s"cobblestone went into the battery slot: ${s.slot(chargeSlot)}")
            s.click(cobble)
            s.give(new ItemStack(screwdriver, 1, 100))
            s.shiftClick(s.playerSlot(is(screwdriver)))
            s.check(s.slot(chargeSlot).isEmpty && s.slot(dischargeSlot).isEmpty && s.count(screwdriver) == 1,
                s"an electric screwdriver was shift-clicked into the battery box: ${s.slot(chargeSlot)} / ${s.slot(dischargeSlot)}")
            s.clearInventory()

            // A stack of empties: the slot takes exactly one.
            s.give(new ItemStack(emptyBattery, 3))
            val empties = s.playerSlot(is(emptyBattery))
            s.click(empties); s.click(chargeSlot)
            s.check(s.slot(chargeSlot).getCount == 1 && s.cursor.getCount == 2, s"clicking 3 empty batteries on the charge slot: slot ${s.slot(chargeSlot)}, cursor ${s.cursor}")
            s.click(empties)
            s.eventually(400, s"the battery to be fully charged (slot ${s.slot(chargeSlot)})") { val st = s.slot(chargeSlot); st.getItem == battery && st.getItemDamage == 0 }
            val p1 = s.sync(box(s, pos).powerStored)
            s.check(p1 == p0-1600, s"charging one battery took ${p0-p1} from the box, a battery holds 1600")
            clientEventually(s, 60, s"the client GUI to follow the stored power down to $p1")(clientTile[TileBatteryBox, Int](s, pos)(_.powerStored).contains(p1))
            s.screenshot()

            s.shiftClick(chargeSlot)
            s.check(s.slot(chargeSlot).isEmpty && s.count(st => st.getItem == battery && st.getItemDamage == 0) == 1, "shift-clicking the charged battery out did not return it to the player")
            // A charged battery shift-clicked into a box with room goes to the discharge slot.
            s.shiftClick(s.playerSlot(is(battery)))
            s.check(!s.slot(dischargeSlot).isEmpty && s.slot(chargeSlot).isEmpty, s"a charged battery was routed to charge ${s.slot(chargeSlot)} / discharge ${s.slot(dischargeSlot)}")
            s.eventually(400, s"the battery to be drained back into the box (slot ${s.slot(dischargeSlot)})")(s.slot(dischargeSlot).getItem == emptyBattery)
            s.check(s.slot(dischargeSlot).getCount == 1, s"draining left ${s.slot(dischargeSlot)}")
            val p2 = s.sync(box(s, pos).powerStored)
            s.check(p2 == p0, s"box holds $p2 after charging and draining one battery, started with $p0")
            s.close()
        },

        scenario("power: charging bench charges batteries and an electric screwdriver, shift-click in and out") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, benchItem, pos)
            machine(s, chargedBox(8000), s.at(-1, 0, 0)); machine(s, chargedBox(8000), s.at(1, 0, 0))
            s.eventually(1200, s"the bench to build up a store (charge ${bench(s, pos).cond.charge}, stored ${bench(s, pos).powerStorage})")(bench(s, pos).powerStorage >= 300)
            clientEventually(s, 60, "the client bench to show its powered texture")(clientTile[TileChargingBench, Boolean](s, pos)(_.isCharged).contains(true))
            s.open(pos)
            screenShows(s, "GuiChargingBench")
            val inputs = s.machineSlots.take(8); val outputs = s.machineSlots.slice(8, 16)
            s.give(new ItemStack(emptyBattery, 2))
            s.shiftClick(s.playerSlot(is(emptyBattery)))
            s.check(inputs.count(i => s.slot(i).getCount == 1) == 2 && s.count(emptyBattery) == 0,
                s"shift-clicking a stack of 2 empty batteries: inputs ${inputs.map(s.slot).filterNot(_.isEmpty)}, player keeps ${s.count(emptyBattery)}")
            s.give(new ItemStack(battery, 1, 150))
            s.shiftClick(s.playerSlot(is(battery)))
            s.give(new ItemStack(screwdriver, 1, 90))
            s.shiftClick(s.playerSlot(is(screwdriver)))
            s.check(s.count(battery) == 0 && s.count(screwdriver) == 0, "a used battery or electric screwdriver was not accepted by shift-click")
            s.give(new ItemStack(Blocks.COBBLESTONE, 4))
            s.shiftClick(s.playerSlot(is(Item.getItemFromBlock(Blocks.COBBLESTONE))))
            s.check(s.machineSlots.forall(i => s.slot(i).getItem != Item.getItemFromBlock(Blocks.COBBLESTONE)) && s.count(Item.getItemFromBlock(Blocks.COBBLESTONE)) == 4,
                "cobblestone was shift-clicked into the charging bench")

            def inOutputs(item:Item) = outputs.exists { i => val st = s.slot(i); st.getItem == item && st.getItemDamage == 0 }
            s.eventually(700, s"the used battery to be topped up and moved to the output row (slots ${s.machineSlots.map(s.slot).filterNot(_.isEmpty)})")(inOutputs(battery))
            s.eventually(700, s"the electric screwdriver to be recharged and moved to the output row (slots ${s.machineSlots.map(s.slot).filterNot(_.isEmpty)})")(inOutputs(screwdriver))
            s.eventually(300, s"both empty batteries to start charging (inputs ${inputs.map(s.slot).filterNot(_.isEmpty)})")(
                inputs.count { i => val st = s.slot(i); st.getItem == battery && st.getItemDamage < 1600 } == 2)
            s.screenshot()
            outputs.filter(i => !s.slot(i).isEmpty).foreach(s.shiftClick)
            s.check(outputs.forall(i => s.slot(i).isEmpty) && s.count(st => st.getItem == battery && st.getItemDamage == 0) == 1 && s.count(st => st.getItem == screwdriver && st.getItemDamage == 0) == 1,
                s"shift-clicking the output row did not hand back a full battery and screwdriver (outputs ${outputs.map(s.slot).filterNot(_.isEmpty)})")
            val charging = inputs.find(i => !s.slot(i).isEmpty).get
            s.shiftClick(charging)
            s.check(s.slot(charging).isEmpty && s.count(st => st.getItem == battery && st.getItemDamage > 0) == 1, "a half-charged battery could not be shift-clicked out of the input row")
            s.close()
        },

        scenario("power: inductive furnace smelts ore through its GUI and shows progress on the client") { s =>
            val pos = s.at(0, 0, 0)
            val recipes = smeltables(s)
            s.must(recipes.nonEmpty, "no vanilla-smeltable test input exists in this pack")
            val (ore, ingot) = recipes.head
            furnaceRig(s, pos)
            clientEventually(s, 60, "the client furnace to show its powered texture")(clientTile[TileInductiveFurnace, Boolean](s, pos)(_.isCharged).contains(true))
            s.open(pos)
            screenShows(s, "GuiInductiveFurnace")
            val Seq(in, out) = s.machineSlots.take(2)
            give(s, ore, 3)
            val from = s.playerSlot(same(_, ore))
            s.click(from); s.click(out)
            s.check(s.slot(out).isEmpty && s.cursor.getCount == 3, s"the output slot accepted a manual insert: ${s.slot(out)}")
            s.click(in)
            val start = s.elapsed
            s.check(s.cursor.isEmpty, s"placing 3 ${ore.getDisplayName} in the input left ${s.cursor} on the cursor")
            s.eventually(60, s"the furnace to start working (charge ${furnace(s, pos).cond.charge})")(furnace(s, pos).isWorking)
            s.check(furnace(s, pos).workMax == 80, s"smelting ${ore.getDisplayName} takes ${furnace(s, pos).workMax} work ticks, expected 80")
            clientEventually(s, 60, "the client GUI to show smelting progress")(
                clientTile[TileInductiveFurnace, Boolean](s, pos)(t => t.workMax > 0 && t.workRemaining < t.workMax).contains(true))
            clientEventually(s, 60, "the client furnace to show its working texture")(clientTile[TileInductiveFurnace, Boolean](s, pos)(_.isWorking).contains(true))
            s.screenshot()
            s.eventually(1800, s"three ${ingot.getDisplayName} in the output (output ${s.slot(out)}, input ${s.slot(in)})")(s.slot(out).getCount >= 3*ingot.getCount)
            val took = s.elapsed-start
            s.check(same(s.slot(out), ingot) && s.slot(out).getCount == 3*ingot.getCount && s.slot(in).isEmpty,
                s"3 ${ore.getDisplayName} became ${s.slot(out)} with ${s.slot(in)} left, a vanilla furnace gives 3x $ingot")
            s.check(took >= 235, s"three 80-tick operations finished in $took ticks")
            s.note(s"three operations next to three full battery boxes took $took ticks (recipe time 240)")
            s.eventually(60, "the furnace to stop working when the input is used up")(!furnace(s, pos).isWorking)
            clientEventually(s, 60, "the client furnace to drop its working texture")(clientTile[TileInductiveFurnace, Boolean](s, pos)(_.isWorking).contains(false))
            s.shiftClick(out)
            s.check(s.slot(out).isEmpty && s.count(same(_, ingot)) == 3*ingot.getCount, s"shift-clicking the output gave the player ${s.count(same(_, ingot))} ${ingot.getDisplayName}")
            // Something no furnace smelts just sits there.
            s.give(new ItemStack(Blocks.BEDROCK))
            s.shiftClick(s.playerSlot(is(Item.getItemFromBlock(Blocks.BEDROCK))))
            s.ticks(30)
            s.check(!furnace(s, pos).isWorking && s.slot(out).isEmpty, "the furnace started working on bedrock")
            s.check(s.count(Item.getItemFromBlock(Blocks.BEDROCK))+(if s.slot(in).isEmpty then 0 else s.slot(in).getCount) == 1, "the unsmeltable item was lost")
            s.close()
        },

        scenario("power: inductive furnace waits on a blocked output and resets when the input is pulled mid-smelt") { s =>
            val pos = s.at(0, 0, 0)
            val recipes = smeltables(s)
            val pair = (for (a, ra) <- recipes; (b, rb) <- recipes if !same(ra, rb) yield ((a, ra), (b, rb))).headOption
            s.must(pair.isDefined, s"need two smeltables with different results, found $recipes")
            val ((a, ra), (b, rb)) = pair.get
            furnaceRig(s, pos)
            s.open(pos)
            val Seq(in, out) = s.machineSlots.take(2)
            give(s, a, 1)
            s.shiftClick(s.playerSlot(same(_, a)))
            s.eventually(900, s"one ${ra.getDisplayName} in the output")(same(s.slot(out), ra))
            give(s, b, 2)
            s.shiftClick(s.playerSlot(same(_, b)))
            s.check(s.slot(in).getCount == 2, s"shift-click did not put 2 ${b.getDisplayName} in the input: ${s.slot(in)}")
            s.ticks(40)
            s.check(!furnace(s, pos).isWorking && s.slot(in).getCount == 2 && same(s.slot(out), ra),
                s"with ${ra.getDisplayName} blocking the output the furnace shows working=${furnace(s, pos).isWorking}, input ${s.slot(in)}, output ${s.slot(out)}")
            s.shiftClick(out)
            s.eventually(60, "the furnace to start once the output was emptied")(furnace(s, pos).isWorking)
            s.eventually(300, s"the smelt to be under way (remaining ${furnace(s, pos).workRemaining})") { val r = furnace(s, pos).workRemaining; r >= 5 && r <= 60 }
            s.shiftClick(in)
            s.ticks(5)
            s.check(!furnace(s, pos).isWorking && furnace(s, pos).workRemaining == 0, s"pulling the input mid-smelt left working=${furnace(s, pos).isWorking}, remaining ${furnace(s, pos).workRemaining}")
            s.check(s.count(same(_, b)) == 2, s"the player got ${s.count(same(_, b))} of 2 ${b.getDisplayName} back")
            s.ticks(100)
            s.check(s.slot(out).isEmpty, s"an interrupted smelt still produced ${s.slot(out)}")
            s.shiftClick(s.playerSlot(same(_, b)))
            s.eventually(1500, s"both ${b.getDisplayName} to be smelted after being put back (output ${s.slot(out)})")(s.slot(out).getCount >= 2*rb.getCount)
            s.check(same(s.slot(out), rb) && s.slot(out).getCount == 2*rb.getCount && s.slot(in).isEmpty, s"output ${s.slot(out)}, input ${s.slot(in)}; expected 2x $rb")
            s.close()
        },

        scenario("power: inductive furnace pauses when power is lost and resumes when it returns") { s =>
            val (pos, boxPos) = (s.at(0, 0, 0), s.at(-1, 0, 0))
            val recipes = smeltables(s)
            s.must(recipes.nonEmpty, "no vanilla-smeltable test input exists in this pack")
            val (ore, ingot) = recipes.head
            furnaceRig(s, pos, Seq(EnumFacing.WEST))
            s.open(pos)
            give(s, ore, 4)
            s.shiftClick(s.playerSlot(same(_, ore)))
            s.close(); s.home()
            s.eventually(300, "the furnace to start working")(furnace(s, pos).isWorking)
            s.ticks(30)
            s.check(s.break(boxPos), "breaking the battery box reported failure")
            s.ticks(60)
            def snapshot = s.sync { val f = furnace(s, pos); (f.isWorking, f.workRemaining, f.getStackInSlot(0).getCount, f.getStackInSlot(1).getCount) }
            val first = snapshot
            s.check(!furnace(s, pos).cond.canWork, s"furnace still has working charge ${furnace(s, pos).cond.charge} 60 ticks after its only supply was removed")
            s.ticks(80)
            val second = snapshot
            s.check(first == second, s"unpowered furnace changed state (working, remaining, input, output): $first -> $second")
            s.check(first._3*ingot.getCount+first._4 == 4*ingot.getCount, s"items went missing while paused: input ${first._3}, output ${first._4} of 4")
            s.check(first._1 == (first._2 > 0), s"paused furnace reports working=${first._1} with ${first._2} work remaining")
            clientEventually(s, 80, "the client furnace to drop its powered texture")(clientTile[TileInductiveFurnace, Boolean](s, pos)(_.isCharged).contains(false))
            machine(s, chargedBox(8000), boxPos)
            s.eventually(1500, s"the furnace to produce again after power returned (charge ${furnace(s, pos).cond.charge}, output ${furnace(s, pos).getStackInSlot(1)})")(
                furnace(s, pos).getStackInSlot(1).getCount > first._4)
            s.check(same(s.sync(furnace(s, pos).getStackInSlot(1)), ingot), s"output is ${s.sync(furnace(s, pos).getStackInSlot(1))}, expected ${ingot.getDisplayName}")
        },

        scenario("power: hopper feeds the inductive furnace from above, not through its side") { s =>
            val pos = s.at(0, 0, 0)
            val recipes = smeltables(s)
            s.must(recipes.nonEmpty, "no vanilla-smeltable test input exists in this pack")
            val (ore, ingot) = recipes.head
            furnaceRig(s, pos)
            val (above, below, beside) = (pos.up(), pos.down(), pos.south())
            def hopper(at:BlockPos, facing:EnumFacing, content:ItemStack):Unit = {
                s.set(at, Blocks.HOPPER.getDefaultState.withProperty(BlockHopper.FACING, facing))
                if !content.isEmpty then s.sync(s.tile[TileEntityHopper](at).setInventorySlotContents(0, content.copy()))
            }
            def held(at:BlockPos, matches:ItemStack => Boolean):Int = s.sync {
                val h = s.tile[TileEntityHopper](at); (0 until h.getSizeInventory).map(h.getStackInSlot).filter(st => !st.isEmpty && matches(st)).map(_.getCount).sum
            }
            hopper(below, EnumFacing.DOWN, ItemStack.EMPTY)
            val three = ore.copy(); three.setCount(3)
            hopper(above, EnumFacing.DOWN, three)
            def produced = s.sync(furnace(s, pos).getStackInSlot(1).getCount)+held(below, same(_, ingot))
            s.eventually(1800, s"three ${ore.getDisplayName} from the hopper above to be smelted (hopper ${held(above, _ => true)}, input ${furnace(s, pos).getStackInSlot(0)}, produced $produced)")(
                produced >= 3*ingot.getCount)
            s.check(held(above, _ => true) == 0 && s.sync(furnace(s, pos).getStackInSlot(0).isEmpty), "ore was left in the hopper or the furnace input")
            s.ticks(40)
            s.note(s"a vanilla hopper under the furnace pulled ${held(below, same(_, ingot))} of ${3*ingot.getCount} results (the furnace exposes its output on the four sides only)")
            // A hopper pointing into the side must not push ore into the output slot.
            val two = ore.copy(); two.setCount(2)
            val before = s.sync(furnace(s, pos).getStackInSlot(1).copy())
            hopper(beside, EnumFacing.NORTH, two)
            s.ticks(40)
            val after = s.sync(furnace(s, pos).getStackInSlot(1).copy())
            s.check(held(beside, _ => true) == 2 && s.sync(furnace(s, pos).getStackInSlot(0).isEmpty) && ItemStack.areItemStacksEqual(before, after),
                s"a side hopper inserted into the furnace: hopper keeps ${held(beside, _ => true)} of 2, input ${s.sync(furnace(s, pos).getStackInSlot(0))}, output $before -> $after")
        },

        scenario("power: inductive furnace knows everything a vanilla furnace smelts") { s =>
            def id(st:ItemStack) = s"${st.getItem.getRegistryName}@${st.getItemDamage}"
            val (total, missing, different) = s.sync {
                val all = FurnaceRecipes.instance.getSmeltingList.asScala.toVector.filter { case (in, out) => in != null && out != null && !in.isEmpty && !out.isEmpty }
                val looked = all.flatMap { case (in, out) =>
                    try {
                        val probe = new ItemStack(in.getItem, 1, if in.getItemDamage == 32767 then 0 else in.getItemDamage)
                        if in.hasTagCompound then probe.setTagCompound(in.getTagCompound.copy())
                        // Only inputs the vanilla furnace itself resolves to this result are comparable.
                        if probe.isEmpty || !ItemStack.areItemsEqual(FurnaceRecipes.instance.getSmeltingResult(probe), out) then None
                        else Some((probe, out, InductiveFurnaceRecipeLib.getRecipeFor(probe)))
                    } catch { case _:Throwable => None }
                }
                (looked.size, looked.filter(_._3 == null).map(t => id(t._1)), looked.filter(t => t._3 != null && !ItemStack.areItemsEqual(t._3.createOutput, t._2)).map(t => s"${id(t._1)} -> ${id(t._3.createOutput)} (vanilla ${id(t._2)})"))
            }
            s.check(total > 0, "the vanilla smelting list is empty")
            s.check(missing.isEmpty, s"${missing.size} of $total vanilla smelting inputs have no Inductive Furnace recipe, e.g. ${missing.take(6).mkString(", ")}")
            if different.nonEmpty then s.note(s"${different.size} of $total inputs smelt to a different item than in a vanilla furnace, e.g. ${different.take(4).mkString(", ")}")
            // A vanilla furnace ignores item NBT; a renamed ore must still smelt.
            for (ore, ingot) <- smeltables(s).headOption do {
                val renamed = ore.copy(); renamed.setStackDisplayName("My ore")
                val recipe = s.sync(InductiveFurnaceRecipeLib.getRecipeFor(renamed))
                s.check(recipe != null && same(recipe.createOutput, ingot), s"a renamed ${ore.getDisplayName} has no Inductive Furnace recipe although a vanilla furnace smelts it into ${ingot.getDisplayName}")
            }
        },

        scenario("power: solar panel produces by day under open sky, not at night and not when covered") { s =>
            val day = s.sync(s.world.getWorldTime)
            try {
                s.sync(s.world.setWorldTime(18000))
                val (openPanel, openBench) = (s.at(-3, 0, 0), s.at(-5, 0, 0))
                val (coveredPanel, coveredBench) = (s.at(3, 0, 0), s.at(5, 0, 0))
                machine(s, benchItem, openBench); machine(s, benchItem, coveredBench)
                lay(s, Seq(s.at(-4, 0, 0), s.at(4, 0, 0)))
                for panel <- Seq(openPanel, coveredPanel) do {
                    val result = s.place(new ItemStack(ProjectRedExpansion.itemSolar), panel.down(), EnumFacing.UP)
                    s.must(BlockMultipart.getPart(s.world, panel, 0).isInstanceOf[SolarPanelPart], s"could not place a solar panel at ${s.rel(panel)} (result $result)")
                }
                s.set(coveredPanel.up(), Blocks.STONE)
                if !s.sync(s.world.canSeeSky(openPanel)) then s.note("the arena has no open sky above it; solar output was not checked")
                else {
                    s.ticks(100)
                    s.check(bench(s, openBench).cond.charge == 0, s"solar panel charged a bench to ${bench(s, openBench).cond.charge} at midnight")
                    s.sync(s.world.setWorldTime(6000))
                    s.eventually(2400, s"the bench wired to a solar panel at noon to be powered (charge ${bench(s, openBench).cond.charge})")(bench(s, openBench).cond.canWork)
                    s.eventually(400, "that bench to store power")(bench(s, openBench).powerStorage >= 10)
                    s.check(bench(s, openBench).cond.charge <= 1010, s"solar panel pushed the line to ${bench(s, openBench).cond.charge}, its ceiling is 100 V")
                    s.check(bench(s, coveredBench).cond.charge == 0, s"a solar panel under a stone block charged its bench to ${bench(s, coveredBench).cond.charge}")
                    s.screenshot()
                    s.air(coveredPanel.up())
                    s.eventually(600, "the uncovered panel to start charging its bench")(bench(s, coveredBench).cond.charge >= 50)
                }
            } finally s.sync(s.world.setWorldTime(day))
        },

        scenario("power: teleposer draws power and infuses an ender pearl once charged") { s =>
            val (pos, boxPos) = (s.at(0, 0, 0), s.at(-1, 0, 0))
            machine(s, teleposerItem, pos)
            def tele = s.tile[TileTeleposer](pos)
            def pearls = s.drops.filter(_.getItem == Items.ENDER_PEARL).map(_.getCount).sum
            def infused = s.drops.filter(_.getItem == ProjectRedExpansion.itemInfusedEnderPearl)
            dropPearl(s, pos)
            s.ticks(45)
            s.check(pearls == 1 && infused.isEmpty, s"an uncharged teleposer changed the pearl on it: ${s.drops}")
            machine(s, chargedBox(8000), boxPos)
            s.eventually(1200, s"the teleposer to draw power from the battery box (charge ${tele.cond.charge}, stored ${tele.storage})")(tele.storage >= 3)
            val (a, t0) = s.sync((tele.storage, Runner.tick)); s.ticks(100); val (b, t1) = s.sync((tele.storage, Runner.tick))
            s.note(s"teleposer next to a full battery box stores ${(b-a).toDouble/(t1-t0)} units per tick; it needs 8000 to work")
            s.check(pearls == 1 && infused.isEmpty, s"a teleposer holding only ${b} of 8000 already changed the pearl: ${s.drops}")
            // Filling 8000 units takes several minutes of real time, so the rest of the charge is granted here.
            s.sync { tele.storage = tele.getTransportDraw }
            s.eventually(120, s"the pearl on the charged teleposer to become an infused pearl (drops ${s.drops})")(infused.nonEmpty)
            s.check(infused.size == 1 && infused.head.getCount == 1 && pearls == 0, s"expected exactly one infused pearl and no plain pearl: ${s.drops}")
            for stack <- infused.headOption do
                s.check(ItemInfusedEnderPearl.hasLocation(stack) && ItemInfusedEnderPearl.getLocation(stack) == pos,
                    s"infused pearl is tied to ${if stack.hasTagCompound then stack.getTagCompound else "nothing"}, the teleposer is at $pos")
            val where = s.sync(s.entities[EntityItem].filter(_.getItem.getItem == ProjectRedExpansion.itemInfusedEnderPearl).map(e => (e.posX-pos.getX, e.posY-pos.getY, e.posZ-pos.getZ)))
            s.check(where.forall { case (x, y, z) => x >= 0 && x <= 1 && z >= 0 && z <= 1 && y >= .9 && y <= 2 }, s"the infused pearl is not held above the teleposer: relative position $where")
            clientEventually(s, 60, "the client teleposer to show its charged state")(clientTile[TileTeleposer, Boolean](s, pos)(_.isCharged).contains(true))
            s.screenshot()
        },

        scenario("power: jetpack charges in a charging bench and drains while flying") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, benchItem, pos)
            machine(s, chargedBox(8000), s.at(-1, 0, 0)); machine(s, chargedBox(8000), s.at(1, 0, 0))
            s.eventually(1200, s"the bench to build up a store (stored ${bench(s, pos).powerStorage})")(bench(s, pos).powerStorage >= 300)
            s.open(pos)
            s.give(new ItemStack(jetpack, 1, 3000))
            s.shiftClick(s.playerSlot(is(jetpack)))
            val slot = s.machineSlots.take(8).find(i => s.slot(i).getItem == jetpack)
            s.must(slot.isDefined, "a used jetpack was not accepted into the bench's input row by shift-click")
            s.eventually(500, s"the jetpack to gain charge (damage ${s.slot(slot.get).getItemDamage} of 6400, was 3000)")(s.slot(slot.get).getItemDamage <= 2910)
            s.shiftClick(slot.get)
            s.close(); s.home()
            val worn = s.sync(s.player.inventory.mainInventory.asScala.find(_.getItem == jetpack).map(_.copy()))
            s.must(worn.isDefined, "the jetpack did not come back from the bench by shift-click")
            s.clearInventory()
            s.survival()
            s.hold(worn.get)
            val equip = s.useInAir()
            if chest(s).getItem != jetpack then {
                s.failures += s"right-clicking with the jetpack did not equip it (result $equip, chest ${chest(s)})"
                s.sync(s.player.setItemStackToSlot(EntityEquipmentSlot.CHEST, worn.get.copy()))
            }
            s.ticks(20)
            val idle = chest(s).getItemDamage
            s.check(idle == worn.get.getItemDamage, s"a worn but unused jetpack went from damage ${worn.get.getItemDamage} to $idle")
            val tracker = SpacebarServerTracker
            try {
                // Hold the jump key on the client; the key tracker reports it to the server.
                var seen = false
                val deadline = s.elapsed+40
                while !seen && s.elapsed < deadline do { pressJump(s, true); Thread.sleep(40); seen = s.sync(tracker.isKeyDown(s.player)) }
                if !seen then {
                    s.note(s"holding the jump key on the client (screen '${s.clientScreen}') did not reach the server's key tracker; its state was set directly")
                    s.sync(KeyTracking.updatePlayerKey(tracker.id, s.player, true))
                }
                val until = s.elapsed+25
                while s.elapsed < until do { if seen then pressJump(s, true); Thread.sleep(40) }
                val flying = chest(s).getItemDamage
                s.check(flying-idle >= 160, s"25 ticks of jetpack flight used ${flying-idle} charge, expected about 16 per tick")
                s.check(ItemJetpack.isEntityUsing(s.player.getEntityId), "the server does not list the player as using a jetpack while the jump key is held")
            } finally {
                pressJump(s, false)
                s.sync(KeyTracking.updatePlayerKey(tracker.id, s.player, false))
            }
            s.ticks(15)
            val released = chest(s).getItemDamage
            s.ticks(20)
            s.check(chest(s).getItemDamage == released, s"the jetpack kept draining after the jump key was released: $released -> ${chest(s).getItemDamage}")
            s.creative(); s.clearInventory(); s.home()
        },

        scenario("power: electric screwdriver rotates a machine and uses charge, a flat one does nothing") { s =>
            val pos = s.at(0, 0, 0)
            machine(s, furnaceItem, pos)
            s.survival()
            def rotation = s.sync(furnace(s, pos).rotation)
            val r0 = rotation
            s.hold(new ItemStack(screwdriver))
            val result = s.use(pos, EnumFacing.NORTH)
            s.ticks(2)
            s.check(rotation == (r0+1)%4, s"electric screwdriver click: rotation $r0 -> $rotation (result $result), expected ${(r0+1)%4}")
            s.check(s.held.getItem == screwdriver && s.held.getItemDamage == 1, s"one use left the screwdriver as ${s.held} (damage ${s.held.getItemDamage}), expected 1 charge used")
            s.check(!s.containerOpen, "using the screwdriver opened the furnace GUI")
            clientEventually(s, 60, "the client furnace to show the new rotation")(clientTile[TileInductiveFurnace, Int](s, pos)(_.rotation).contains(rotation))
            s.use(pos, EnumFacing.NORTH, sneak = true)
            s.ticks(2)
            s.check(rotation == (r0+2)%4 && s.held.getItemDamage == 2, s"sneak-click with the screwdriver: rotation $rotation, damage ${s.held.getItemDamage}")
            s.hold(new ItemStack(screwdriver, 1, 400))
            val before = rotation
            s.use(pos, EnumFacing.NORTH)
            s.ticks(2)
            s.check(rotation == before, s"a flat electric screwdriver still rotated the furnace: $before -> $rotation")
            s.check(s.held.getItem == screwdriver && s.held.getItemDamage == 400, s"a flat electric screwdriver became ${s.held} (damage ${s.held.getItemDamage})")
            s.note(s"clicking a furnace with a flat electric screwdriver opened its GUI: ${s.containerOpen}")
            if s.containerOpen then s.close()
            s.creative()
        },

        scenario("power: generator mid-burn, battery box charge and furnace mid-smelt survive a save and reload") { s =>
            val (genPos, boxPos, furnacePos) = (s.at(-5, 0, 0), s.at(5, 0, 0), s.at(0, 0, 0))
            val recipes = smeltables(s)
            s.must(recipes.nonEmpty, "no vanilla-smeltable test input exists in this pack")
            val (ore, ingot) = recipes.head
            machine(s, generatorItem, genPos)
            machine(s, chargedBox(5000), boxPos)
            furnaceRig(s, furnacePos, Seq(EnumFacing.WEST, EnumFacing.EAST))
            fuel(s, genPos, 4)
            s.open(furnacePos)
            give(s, ore, 4)
            s.shiftClick(s.playerSlot(same(_, ore)))
            s.close(); s.home()
            s.eventually(300, "the lone battery box to settle")(box(s, boxPos).cond.charge >= 790)
            s.eventually(600, s"the furnace to be mid-smelt (remaining ${furnace(s, furnacePos).workRemaining})") {
                val f = furnace(s, furnacePos); f.isWorking && f.workRemaining >= 10 && f.workRemaining <= 65
            }
            def state = {
                val g = gen(s, genPos); val b = box(s, boxPos); val f = furnace(s, furnacePos)
                (Vector("generator burn" -> g.burnTimeRemaining, "generator storage" -> g.powerStorage, "generator dust" -> g.getStackInSlot(0).getCount, "generator charge" -> g.cond.charge,
                    "box stored" -> b.powerStored, "box charge" -> b.cond.charge,
                    "furnace working" -> (if f.isWorking then 1 else 0), "furnace remaining" -> f.workRemaining, "furnace max" -> f.workMax,
                    "furnace input" -> f.getStackInSlot(0).getCount, "furnace output" -> f.getStackInSlot(1).getCount, "furnace charge" -> f.cond.charge,
                    "furnace rotation" -> f.rotation), Seq[TileEntity](g, b, f))
            }
            val ((before, oldTiles), (after, newTiles)) = s.sync {
                val a = state
                for pos <- Seq(genPos, boxPos, furnacePos) do reload(s, pos)
                (a, state)
            }
            s.check(oldTiles.zip(newTiles).forall { case (o, n) => o ne n }, "the tiles were not replaced by reloaded copies")
            for ((name, was), (_, now)) <- before.zip(after) do s.check(was == now, s"$name was $was before saving and $now after loading")
            clientEventually(s, 60, "the client to show the reloaded generator as burning")(clientTile[TileElectrotineGenerator, Boolean](s, genPos)(_.isBurning).contains(true))
            s.ticks(40)
            val burnBefore = before.find(_._1 == "generator burn").get._2
            s.check(gen(s, genPos).burnTimeRemaining < burnBefore && gen(s, genPos).burnTimeRemaining > 0, s"reloaded generator burn went $burnBefore -> ${gen(s, genPos).burnTimeRemaining}, expected it to keep burning")
            s.check(box(s, boxPos).powerStored == before.find(_._1 == "box stored").get._2, s"reloaded lone battery box changed its store to ${box(s, boxPos).powerStored}")
            val outBefore = before.find(_._1 == "furnace output").get._2
            s.eventually(900, s"the reloaded furnace to finish the item it was smelting (output ${furnace(s, furnacePos).getStackInSlot(1)}, charge ${furnace(s, furnacePos).cond.charge})")(
                furnace(s, furnacePos).getStackInSlot(1).getCount > outBefore)
            s.eventually(2400, "the reloaded furnace to work through the whole stack")(furnace(s, furnacePos).getStackInSlot(1).getCount == 4*ingot.getCount)
        },

        scenario("power: power items and machines have proper names") { s =>
            val stacks = Seq(generatorItem, furnaceItem, boxItem, benchItem, teleposerItem, wire, framedWire, dust(1), new ItemStack(emptyBattery), new ItemStack(battery),
                new ItemStack(screwdriver), new ItemStack(jetpack), new ItemStack(ProjectRedExpansion.itemSolar), new ItemStack(ProjectRedExpansion.itemInfusedEnderPearl))
            for stack <- stacks do {
                val name = s.client(_ => stack.getDisplayName)
                s.check(!name.contains("projectred") && !name.endsWith(".name") && name.trim.nonEmpty, s"untranslated name for ${stack.getItem.getRegistryName}@${stack.getItemDamage}: '$name'")
            }
            val names = s.client(_ => (new ItemStack(emptyBattery).getDisplayName, new ItemStack(battery).getDisplayName))
            s.note(s"empty and charged battery are named '${names._1}' and '${names._2}'")
        }
    )
}
