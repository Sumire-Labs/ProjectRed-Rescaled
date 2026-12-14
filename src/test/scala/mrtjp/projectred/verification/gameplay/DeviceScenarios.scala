package mrtjp.projectred.verification.gameplay

import mrtjp.projectred.{ProjectRedCore, ProjectRedExpansion}
import mrtjp.projectred.expansion.{ItemPlan, TActiveDevice, TileAutoCrafter, TileBlockBreaker, TileBlockPlacer, TileFilteredImporter, TileFireStarter, TileItemImporter, TileMachine, TileProjectBench}
import net.minecraft.block.{Block, BlockCrops, BlockFarmland, BlockHopper}
import net.minecraft.client.Minecraft
import net.minecraft.entity.item.{EntityItem, EntityTNTPrimed}
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.{Container, IInventory, InventoryCrafting}
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.item.crafting.CraftingManager
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.BlockPos
import net.minecraftforge.common.ForgeHooks
import scala.jdk.CollectionConverters.*

/**
  * Expansion devices and crafting benches the way a player uses them: placed from the item, pulsed with
  * levers and redstone blocks, filled through their GUIs, rotated, broken and reloaded.
  *
  * Orientation reminder: a device's `side` points at the block it was placed against. Breaker, Deployer
  * and Fire Starter act on `side^1` (away from that block); the Transposer pulls from `side^1` and
  * pushes out through `side`.
  */
object DeviceScenarios extends ScenarioSuite {
    private val Breaker = 0
    private val Importer = 1
    private val Deployer = 2
    private val Filtered = 3
    private val FireStarter = 4
    private val BatteryBox = 5
    private val Bench = 10
    private val Crafter = 11
    private val DiamondBreaker = 12

    private val GuiDeployer = "mrtjp.projectred.expansion.GuiBlockPlacer"
    private val GuiBench = "mrtjp.projectred.expansion.GuiProjectBench"
    private val GuiCrafter = "mrtjp.projectred.expansion.GuiAutoCrafter"

    private type M = ItemStack => Boolean

    private def m2 = ProjectRedExpansion.machine2
    private def machine(meta:Int, n:Int = 1) = new ItemStack(m2, n, meta)
    private def is(item:Item, meta:Int = -1):M = st => !st.isEmpty && st.getItem == item && (meta < 0 || st.getItemDamage == meta)
    private def isBlock(b:Block):M = is(Item.getItemFromBlock(b))
    private def like(a:ItemStack):M = is(a.getItem, a.getItemDamage)
    private def machineItem(meta:Int):M = is(Item.getItemFromBlock(m2), meta)
    private val anyPlan:M = st => !st.isEmpty && st.getItem == ProjectRedExpansion.itemPlan
    private val writtenPlan:M = st => anyPlan(st) && ItemPlan.hasRecipeInside(st)
    private val blankPlan:M = st => anyPlan(st) && !ItemPlan.hasRecipeInside(st)
    private def show(st:ItemStack):String = if st.isEmpty then "nothing" else s"${st.getCount}x${st.getItem.getRegistryName}@${st.getItemDamage}"

    private def metaAt(s:Scene, pos:BlockPos):Int = s.sync {
        val st = s.world.getBlockState(pos)
        if st.getBlock eq m2 then m2.getMetaFromState(st) else -1
    }
    private def sideOf(s:Scene, pos:BlockPos):Int = s.sync {
        s.world.getTileEntity(pos) match { case t:TileMachine => t.side; case _ => -1 }
    }
    private def rotationOf(s:Scene, pos:BlockPos):Int = s.sync {
        s.world.getTileEntity(pos) match { case t:TileMachine => t.rotation; case _ => -1 }
    }
    private def activeAt(s:Scene, pos:BlockPos):Boolean = s.sync {
        s.world.getTileEntity(pos) match { case t:TActiveDevice => t.active; case _ => false }
    }

    /**
      * Places device `meta` at `pos` so that its working face points `forward`, by clicking the
      * `forward` face of the block behind it (a temporary brick when there is none).
      */
    private def placeFacing(s:Scene, meta:Int, pos:BlockPos, forward:EnumFacing, keepSupport:Boolean = false):Unit = {
        val behind = pos.offset(forward.getOpposite)
        val temp = s.isAir(behind)
        if temp then s.set(behind, Blocks.STONEBRICK)
        val result = s.place(machine(meta), behind, forward)
        s.must(metaAt(s, pos) == meta, s"could not place machine2|$meta at ${s.rel(pos)} against the ${forward} face of ${s.rel(behind)} (result $result, found ${s.block(pos).getRegistryName})")
        val side = sideOf(s, pos)
        s.check(side == (forward.ordinal ^ 1), s"machine2|$meta placed on the $forward face of a block has side $side, expected ${forward.ordinal ^ 1} (bottom against the clicked block)")
        if temp && !keepSupport then s.air(behind)
    }

    private def pulse(s:Scene, power:BlockPos, hold:Int = 4, rest:Int = 10):Unit = {
        s.redstoneBlock(power); s.ticks(hold); s.redstoneBlock(power, false); s.ticks(rest)
    }
    private def leverPulse(s:Scene, lever:BlockPos, hold:Int = 4, rest:Int = 10):Unit = {
        s.setLever(lever, true); s.ticks(hold); s.setLever(lever, false); s.ticks(rest)
    }

    private def invCount(s:Scene, pos:BlockPos, m:M, slots:Range = null):Int = s.sync {
        s.world.getTileEntity(pos) match {
            case i:IInventory => (if slots == null then 0 until i.getSizeInventory else slots).map(i.getStackInSlot).filter(m).map(_.getCount).sum
            case _ => 0
        }
    }
    private def setSlot(s:Scene, pos:BlockPos, slot:Int, stack:ItemStack):Unit = s.sync {
        s.world.getTileEntity(pos) match {
            case i:IInventory => i.setInventorySlotContents(slot, stack.copy())
            case other => s.fail(s"no inventory at ${s.rel(pos)}: $other")
        }
    }
    private def getSlot(s:Scene, pos:BlockPos, slot:Int):ItemStack = s.sync {
        s.world.getTileEntity(pos) match { case i:IInventory => i.getStackInSlot(slot).copy(); case _ => ItemStack.EMPTY }
    }
    private def dropCount(s:Scene, m:M):Int = s.drops.filter(m).map(_.getCount).sum
    /** Items the player has, cursor included. */
    private def carried(s:Scene, m:M):Int = s.count(m)+{ val c = s.cursor; if m(c) then c.getCount else 0 }

    /** Puts a stack into the player's main inventory (never the hotbar, which `hold` overwrites). */
    private def stash(s:Scene, stack:ItemStack):Unit = s.sync {
        val inv = s.player.inventory
        (9 until 36).find(i => inv.getStackInSlot(i).isEmpty) match {
            case Some(i) => inv.setInventorySlotContents(i, stack.copy())
            case None => s.fail("no free main-inventory slot for "+show(stack))
        }
        s.player.inventoryContainer.detectAndSendChanges()
        s.player.openContainer.detectAndSendChanges()
    }
    private def freePlayerSlot(s:Scene):Int = s.sync {
        s.player.openContainer.inventorySlots.asScala.indexWhere(sl => (sl.inventory eq s.player.inventory) && !sl.getHasStack) match {
            case -1 => s.fail("no free player slot in the open container")
            case i => i
        }
    }
    /** Picks up the first matching player stack and drops it (button 0: all, 1: a single item) on `target`. */
    private def moveTo(s:Scene, m:M, target:Int, button:Int = 0):Unit = {
        val from = s.playerSlot(m)
        s.click(from)
        s.click(target, button)
        if !s.cursor.isEmpty then s.click(from)
    }
    private def putCursorAway(s:Scene):Unit = if !s.cursor.isEmpty then s.click(freePlayerSlot(s))

    private def clientEventually(s:Scene, max:Int, what: => String)(cond:Minecraft => Boolean):Boolean = {
        val deadline = Runner.tick+max
        while !s.client(cond) do {
            if Runner.tick >= deadline then { s.failures += s"timed out after $max ticks waiting for the client: $what"; return false }
            Thread.sleep(25)
        }
        true
    }
    private def clientTile(mc:Minecraft, pos:BlockPos):TileEntity = if mc.world == null then null else mc.world.getTileEntity(pos)
    private def screenOpens(s:Scene, cls:String):Boolean =
        clientEventually(s, 60, s"screen $cls to open (client shows '${s.clientScreen}')")(mc => mc.currentScreen != null && mc.currentScreen.getClass.getName == cls)
    private def screenCloses(s:Scene):Boolean =
        clientEventually(s, 60, s"the GUI screen to close (client still shows '${s.clientScreen}')")(mc => mc.currentScreen == null)

    /** Saves the tile to NBT and replaces it with a fresh instance read back from that NBT, as a chunk reload does. */
    private def reload(s:Scene, pos:BlockPos):NBTTagCompound = s.sync {
        val world = s.world
        val old = world.getTileEntity(pos)
        if old == null then s.fail(s"no tile to reload at ${s.rel(pos)}")
        val tag = old.writeToNBT(new NBTTagCompound)
        world.removeTileEntity(pos)
        val fresh = TileEntity.create(world, tag.copy())
        if fresh == null then s.fail(s"tile at ${s.rel(pos)} could not be recreated from its own NBT: $tag")
        world.setTileEntity(pos, fresh)
        val state = world.getBlockState(pos)
        world.notifyBlockUpdate(pos, state, state, 3)
        tag
    }

    // ---- recipes: looked up in the running pack, which may have changed vanilla outputs ----------

    private def lookup(s:Scene, grid:Seq[ItemStack]):Option[(ItemStack, Seq[ItemStack])] = s.sync {
        val inv = new InventoryCrafting(new Container { override def canInteractWith(p:EntityPlayer):Boolean = false }, 3, 3)
        for (st, i) <- grid.zipWithIndex if !st.isEmpty do inv.setInventorySlotContents(i, st.copy())
        val recipe = CraftingManager.findMatchingRecipe(inv, s.world)
        if recipe == null then None else {
            val out = recipe.getCraftingResult(inv).copy()
            if out.isEmpty then None
            else Some((out, recipe.getRemainingItems(inv).asScala.filter(!_.isEmpty).map(_.copy()).toVector))
        }
    }
    /** One-ingredient recipes (input, output) that exist in this pack, with pairwise unrelated items. */
    private def simple(s:Scene):Seq[(ItemStack, ItemStack)] = {
        val candidates = Seq(new ItemStack(Blocks.LOG), new ItemStack(Items.REEDS), new ItemStack(Blocks.IRON_BLOCK),
            new ItemStack(Blocks.GOLD_BLOCK), new ItemStack(Items.BONE), new ItemStack(Blocks.HAY_BLOCK),
            new ItemStack(Blocks.REDSTONE_BLOCK), new ItemStack(Blocks.COAL_BLOCK), new ItemStack(Items.MELON), new ItemStack(Blocks.PUMPKIN))
        val found = candidates.flatMap(in => lookup(s, Seq(in)).collect {
            case (out, rest) if rest.isEmpty && out.getItem != in.getItem && out.getCount*8 <= out.getMaxStackSize => (in, out)
        })
        found.foldLeft(Vector.empty[(ItemStack, ItemStack)]) { (acc, r) =>
            val used = acc.flatMap(p => Seq(p._1.getItem, p._2.getItem))
            if used.contains(r._1.getItem) || used.contains(r._2.getItem) then acc else acc :+ r
        }
    }
    private def withRecipes(s:Scene, n:Int)(body:Seq[(ItemStack, ItemStack)] => Unit):Unit = {
        val rs = simple(s)
        if rs.size < n then s.note(s"skipped: only ${rs.size} of $n needed one-ingredient crafting recipes exist in this pack")
        else body(rs)
    }
    private def planFor(in:ItemStack, out:ItemStack):ItemStack = {
        val inputs = Array.fill(9)(ItemStack.EMPTY)
        inputs(0) = new ItemStack(in.getItem, 1, in.getItemDamage)
        val plan = new ItemStack(ProjectRedExpansion.itemPlan)
        ItemPlan.savePlan(plan, inputs, out.copy())
        plan
    }
    private def times(in:ItemStack, n:Int) = new ItemStack(in.getItem, n, in.getItemDamage)

    // ---- Auto Crafter fixtures --------------------------------------------------------------

    private def crafter(s:Scene, pos:BlockPos):TileAutoCrafter = s.tile[TileAutoCrafter](pos)
    /** Fixture power: fills the bench's own conductor, as the existing parity checks do. */
    private def charge(s:Scene, pos:BlockPos):Unit = s.sync {
        s.world.getTileEntity(pos) match { case t:TileAutoCrafter => t.cond.Vloc = 200.0; case _ => }
    }
    private def unpower(s:Scene, pos:BlockPos):Unit = s.sync {
        s.world.getTileEntity(pos) match { case t:TileAutoCrafter => t.cond.Vloc = 0.0; t.cond.Vflow = 0.0; t.cond.Iflow = 0.0; case _ => }
    }
    private def whileCharged(s:Scene, pos:BlockPos, max:Int, what: => String)(cond: => Boolean):Boolean =
        s.eventually(max, what) { charge(s, pos); cond }
    private def placeOnFloor(s:Scene, meta:Int, pos:BlockPos):Unit = {
        val result = s.place(machine(meta), pos.down(), EnumFacing.UP)
        s.must(metaAt(s, pos) == meta, s"could not place machine2|$meta at ${s.rel(pos)} (result $result)")
    }
    private def storage = 9 until 27

    val scenarios:Seq[Scenario] = Seq(
        // ================= placement, drops, orientation =================

        scenario("devices: every device is used up when placed in survival and comes back when mined with a pickaxe") { s =>
            s.survival()
            for (meta, i) <- Seq(Breaker, Importer, Deployer, FireStarter, Bench, Crafter, DiamondBreaker).zipWithIndex do {
                val pos = s.at(-6+i*2, 0, 0)
                s.hold(machine(meta, 2))
                val result = s.use(pos.down(), EnumFacing.UP)
                s.check(result == EnumActionResult.SUCCESS && metaAt(s, pos) == meta, s"survival placement of machine2|$meta failed (result $result, block ${s.block(pos).getRegistryName})")
                s.check(s.held.getCount == 1, s"placing one machine2|$meta from a stack of 2 left ${show(s.held)} in hand")
                s.ticks(2)
                s.clearDrops()
                s.hold(new ItemStack(Items.IRON_PICKAXE))
                val harvestable = s.sync(ForgeHooks.canHarvestBlock(m2, s.player, s.world, pos))
                if !harvestable then s.note(s"an iron pickaxe cannot harvest machine2|$meta in this pack; drop check skipped")
                s.check(s.break(pos), s"mining machine2|$meta reported failure")
                s.ticks(2)
                s.check(s.isAir(pos), s"machine2|$meta was still there after mining it")
                if harvestable then {
                    val drops = s.drops
                    s.check(dropCount(s, machineItem(meta)) == 1 && drops.map(_.getCount).sum == 1,
                        s"mining an empty machine2|$meta dropped ${drops.map(show).mkString(", ")}; expected exactly itself")
                }
                s.clearDrops()
            }
        },

        scenario("devices: inventories spill their contents exactly once when a device is mined") { s =>
            s.survival()
            val filler = Seq(new ItemStack(Items.REDSTONE, 40), new ItemStack(Items.GOLD_INGOT, 7), new ItemStack(Items.DIAMOND_PICKAXE))
            for ((meta, slots), i) <- Seq(Deployer -> Seq(0, 4, 8), Bench -> Seq(2, 15, 26), Crafter -> Seq(9, 17, 26)).zipWithIndex do {
                val pos = s.at(-4+i*4, 0, 0)
                placeOnFloor(s, meta, pos)
                for (slot, stack) <- slots.zip(filler) do setSlot(s, pos, slot, stack)
                if meta == Bench then setSlot(s, pos, 27, new ItemStack(ProjectRedExpansion.itemPlan))
                if meta == Crafter then setSlot(s, pos, 3, planFor(new ItemStack(Blocks.LOG), new ItemStack(Blocks.PLANKS, 4)))
                s.ticks(3)
                s.clearDrops()
                s.hold(new ItemStack(Items.IRON_PICKAXE))
                s.check(s.break(pos), s"mining machine2|$meta reported failure")
                s.ticks(3)
                val expectedPlans = if meta == Deployer then 0 else 1
                s.check(dropCount(s, is(Items.REDSTONE)) == 40 && dropCount(s, is(Items.GOLD_INGOT)) == 7 && dropCount(s, is(Items.DIAMOND_PICKAXE)) == 1 &&
                    dropCount(s, anyPlan) == expectedPlans,
                    s"mining a filled machine2|$meta spilled ${s.drops.map(show).mkString(", ")}; expected 40 redstone, 7 gold, 1 diamond pickaxe and $expectedPlans plan")
                s.check(dropCount(s, machineItem(meta)) <= 1, s"mining machine2|$meta dropped ${dropCount(s, machineItem(meta))} copies of itself")
                s.clearDrops()
            }
        },

        scenario("devices: a Block Breaker faces away from the face it was placed on and breaks what is in front, all six ways") { s =>
            val centre = s.at(0, 4, 0)
            for face <- EnumFacing.VALUES do {
                s.set(centre, Blocks.STONEBRICK)
                val pos = centre.offset(face)
                val result = s.place(machine(Breaker), centre, face)
                s.must(metaAt(s, pos) == Breaker, s"Block Breaker could not be placed on the $face face (result $result)")
                val side = sideOf(s, pos)
                s.check(side == (face.ordinal ^ 1), s"Block Breaker placed on the $face face has side $side, expected ${face.ordinal ^ 1}")
                val target = pos.offset(face)
                s.set(target, Blocks.COBBLESTONE)
                val power = pos.offset(if face.getAxis == EnumFacing.Axis.Y then EnumFacing.NORTH else EnumFacing.UP)
                s.redstoneBlock(power)
                s.eventually(20, s"the Block Breaker placed on the $face face to break the block in front of it at ${s.rel(target)}")(s.world.isAirBlock(target))
                clientEventually(s, 60, s"Block Breaker placed on the $face face to show side ${face.ordinal ^ 1} and its active texture") { mc =>
                    clientTile(mc, pos) match { case t:TileBlockBreaker => t.side == (face.ordinal ^ 1) && t.active; case _ => false }
                }
                s.redstoneBlock(power, false)
                s.ticks(6)
                s.check(dropCount(s, isBlock(Blocks.COBBLESTONE)) == 0, s"cobblestone appeared in the world although the breaker's back ($face side inverted) is a solid block")
                s.clearDrops()
                // The drop could not leave through the solid block behind; breaking the breaker must release it.
                s.break(pos)
                s.ticks(2)
                s.check(dropCount(s, isBlock(Blocks.COBBLESTONE)) == 1, s"breaking the jammed Block Breaker ($face) released ${s.drops.map(show).mkString(", ")}; expected its 1 held cobblestone")
                s.air(centre)
                s.clearDrops()
            }
        },

        scenario("devices: a screwdriver turns Block Breaker, Transposer and Fire Starter through all six facings, and the Deployer opens instead") { s =>
            def screwdriver = new ItemStack(ProjectRedCore.itemScrewdriver)
            for (meta, i) <- Seq(Breaker, Importer, FireStarter, DiamondBreaker).zipWithIndex do {
                val pos = s.at(-6+i*4, 0, -4)
                placeFacing(s, meta, pos, EnumFacing.UP)
                s.hold(screwdriver)
                for n <- 1 to 6 do {
                    val result = s.use(pos, EnumFacing.NORTH)
                    val side = sideOf(s, pos)
                    s.check(side == n%6, s"screwdriver click $n on machine2|$meta gave side $side, expected ${n%6} (result $result)")
                    if n == 3 then clientEventually(s, 60, s"machine2|$meta to show side 3 after three screwdriver clicks") { mc =>
                        clientTile(mc, pos) match { case t:TileMachine => t.side == 3; case _ => false }
                    }
                }
                s.check(!s.containerOpen, s"screwdriver on machine2|$meta opened a container")
                s.check(metaAt(s, pos) == meta, s"machine2|$meta changed type while being rotated")
            }
            // A turned breaker works in its new direction.
            val breaker = s.at(-6, 0, -4)
            s.hold(screwdriver)
            for _ <- 1 to 4 do s.use(breaker, EnumFacing.NORTH)
            s.must(sideOf(s, breaker) == 4, s"breaker side is ${sideOf(s, breaker)} after four more clicks, expected 4")
            s.set(breaker.east(), Blocks.COBBLESTONE)
            s.set(breaker.up(), Blocks.COBBLESTONE)
            s.redstoneBlock(breaker.south())
            s.eventually(20, "the breaker turned to face east to break the block east of it")(s.world.isAirBlock(breaker.east()))
            s.check(s.block(breaker.up()) == Blocks.COBBLESTONE, "the breaker turned to face east still broke the block above it")
            s.redstoneBlock(breaker.south(), false)

            // Survival: the screwdriver wears.
            s.survival()
            s.hold(screwdriver)
            s.use(s.at(-2, 0, -4), EnumFacing.NORTH)
            s.note(s"screwdriver damage after one survival rotation: ${s.held.getItemDamage} (held ${show(s.held)})")
            s.creative()

            // The reference Deployer has no screwdriver rotation: any right click opens it.
            val deployer = s.at(6, 0, 4)
            placeFacing(s, Deployer, deployer, EnumFacing.UP)
            s.standNear(deployer)
            s.hold(screwdriver)
            s.use(deployer, EnumFacing.NORTH)
            s.ticks(2)
            s.check(s.containerOpen, "right-clicking a Deployer with a screwdriver did not open its GUI")
            s.check(sideOf(s, deployer) == 0, s"screwdriver changed the Deployer's side to ${sideOf(s, deployer)}")
            s.close()
        },

        // ================= Block Breaker =================

        scenario("devices: Block Breaker holds drops while its back is blocked, ejects them once free, and works pulse after pulse") { s =>
            val pos = s.at(0, 0, 0); val back = s.at(-1, 0, 0); val front = s.at(1, 0, 0); val lever = s.at(0, 0, 1)
            val cobble = isBlock(Blocks.COBBLESTONE)
            placeFacing(s, Breaker, pos, EnumFacing.EAST, keepSupport = true)
            s.lever(lever)
            s.set(front, Blocks.COBBLESTONE)
            s.flip(lever)
            s.eventually(20, "the cobblestone in front of the powered Block Breaker to be broken")(s.world.isAirBlock(front))
            clientEventually(s, 60, "the Block Breaker to look active on the client while powered") { mc =>
                clientTile(mc, pos) match { case t:TileBlockBreaker => t.active && t.powered; case _ => false }
            }
            s.ticks(10)
            s.check(dropCount(s, cobble) == 0, s"drop left the breaker although a solid block is behind it: ${s.drops.map(show)}")
            s.setLever(lever, false)
            s.ticks(30)
            s.check(dropCount(s, cobble) == 0, "held drop appeared in the world while the back was still blocked")
            s.check(activeAt(s, pos), "Block Breaker went inactive while still holding a drop it cannot eject")
            s.air(back)
            s.eventually(60, "the held cobblestone to be ejected once the block behind the breaker was removed")(dropCount(s, cobble) == 1)
            s.ticks(14)
            s.check(!activeAt(s, pos), "Block Breaker stayed active after it emptied its buffer with no signal")
            clientEventually(s, 60, "the Block Breaker to look idle on the client again") { mc =>
                clientTile(mc, pos) match { case t:TileBlockBreaker => !t.active && !t.powered; case _ => false }
            }
            for n <- 2 to 4 do {
                s.set(front, Blocks.COBBLESTONE)
                s.setLever(lever, true)
                s.eventually(20, s"pulse $n to break the new block in front")(s.world.isAirBlock(front))
                s.setLever(lever, false)
                s.ticks(10)
                s.check(dropCount(s, cobble) == n, s"after $n pulses ${dropCount(s, cobble)} cobblestone lie behind the breaker, expected $n")
            }
            leverPulse(s, lever)
            s.check(dropCount(s, cobble) == 4, s"a pulse with nothing in front changed the drops to ${dropCount(s, cobble)}")
            // A signal that never drops must not keep breaking.
            s.setLever(lever, true)
            s.ticks(6)
            s.set(front, Blocks.COBBLESTONE)
            s.ticks(30)
            s.check(s.block(front) == Blocks.COBBLESTONE, "a Block Breaker under constant power broke a block without a new pulse")
        },

        scenario("devices: Block Breaker leaves bedrock and obsidian alone, the Diamond Block Breaker mines obsidian") { s =>
            val iron = s.at(0, 0, -3); val diamond = s.at(0, 0, 3)
            placeFacing(s, Breaker, iron, EnumFacing.EAST)
            placeFacing(s, DiamondBreaker, diamond, EnumFacing.EAST)
            s.check(s.sync(s.world.getTileEntity(diamond).getClass.getSimpleName) == "TileDiamondBlockBreaker", "machine2|12 is not a Diamond Block Breaker tile")
            for (pos, name, minesObsidian) <- Seq((iron, "Block Breaker", false), (diamond, "Diamond Block Breaker", true)) do {
                val front = pos.east()
                s.set(front, Blocks.BEDROCK)
                pulse(s, pos.up())
                s.check(s.block(front) == Blocks.BEDROCK, s"$name broke bedrock")
                s.set(front, Blocks.OBSIDIAN)
                pulse(s, pos.up())
                s.ticks(4)
                val gone = s.isAir(front)
                s.check(gone == minesObsidian, s"$name ${if gone then "broke" else "did not break"} obsidian (harvest level ${s.sync(Blocks.OBSIDIAN.getHarvestLevel(Blocks.OBSIDIAN.getDefaultState))})")
                s.check(dropCount(s, isBlock(Blocks.OBSIDIAN)) == (if minesObsidian then 1 else 0), s"$name left ${dropCount(s, isBlock(Blocks.OBSIDIAN))} obsidian drops")
                s.set(front, Blocks.COBBLESTONE)
                pulse(s, pos.up())
                s.check(s.isAir(front), s"$name no longer breaks cobblestone after meeting bedrock and obsidian")
                s.clearDrops()
            }
        },

        scenario("devices: Block Breaker breaking a full chest loses nothing, with a chest standing behind it") { s =>
            val pos = s.at(0, 0, 0); val back = s.at(-1, 0, 0); val front = s.at(1, 0, 0)
            placeFacing(s, Breaker, pos, EnumFacing.EAST)
            s.set(back, Blocks.CHEST)
            s.set(front, Blocks.CHEST)
            setSlot(s, front, 0, new ItemStack(Items.DIAMOND, 3))
            setSlot(s, front, 13, new ItemStack(Items.QUARTZ, 16))
            pulse(s, pos.up())
            s.check(s.isAir(front), s"the chest in front was not broken (found ${s.block(front).getRegistryName})")
            s.ticks(30)
            val chest = isBlock(Blocks.CHEST)
            s.note(s"chest behind a Block Breaker received ${invCount(s, back, chest)} chest item(s); ${dropCount(s, chest)} lie in the world (the reference only exports to tubes or open air)")
            s.check(s.block(back) == Blocks.CHEST, "the chest behind the breaker disappeared")
            s.break(pos)
            s.ticks(3)
            def everywhere(m:M) = dropCount(s, m)+invCount(s, back, m)
            s.check(everywhere(is(Items.DIAMOND)) == 3 && everywhere(is(Items.QUARTZ)) == 16,
                s"chest contents after the break: ${everywhere(is(Items.DIAMOND))} diamonds and ${everywhere(is(Items.QUARTZ))} quartz, expected 3 and 16")
            s.check(everywhere(chest) == 1, s"breaking one chest yielded ${everywhere(chest)} chest items in total")
        },

        // ================= Deployer =================

        scenario("devices: Deployer is filled through its GUI and places one block per pulse") { s =>
            val pos = s.at(0, 0, 0); val lever = s.at(1, 0, 0); val front = pos.up()
            val cobble = isBlock(Blocks.COBBLESTONE); val planks = isBlock(Blocks.PLANKS)
            placeFacing(s, Deployer, pos, EnumFacing.UP)
            s.lever(lever)
            // An empty Deployer does nothing.
            leverPulse(s, lever)
            s.check(s.isAir(front), s"an empty Deployer put ${s.block(front).getRegistryName} in front of itself")
            s.check(!activeAt(s, pos), "an empty Deployer stayed active after its pulse")

            s.open(pos, EnumFacing.NORTH)
            screenOpens(s, GuiDeployer)
            s.check(s.machineSlots == (0 until 9), s"Deployer container exposes machine slots ${s.machineSlots}, expected 0-8")
            stash(s, new ItemStack(Blocks.COBBLESTONE, 10))
            stash(s, new ItemStack(Blocks.PLANKS, 5))
            s.shiftClick(s.playerSlot(cobble))
            s.check(invCount(s, pos, cobble) == 10 && s.count(cobble) == 0, s"shift-click moved ${invCount(s, pos, cobble)} of 10 cobblestone into the Deployer, player keeps ${s.count(cobble)}")
            s.click(s.playerSlot(planks))
            s.check(s.cursor.getCount == 5, s"picking up 5 planks left ${show(s.cursor)} on the cursor")
            s.click(4)
            s.check(planks(s.slot(4)) && s.slot(4).getCount == 5 && s.cursor.isEmpty, s"dropping planks on Deployer slot 4 gave ${show(s.slot(4))}, cursor ${show(s.cursor)}")
            s.click(4, 1)
            s.check(s.cursor.getCount == 3 && s.slot(4).getCount == 2, s"right-click on 5 planks split into cursor ${show(s.cursor)} / slot ${show(s.slot(4))}, expected 3 / 2")
            s.click(4)
            s.shiftClick(4)
            s.check(s.slot(4).isEmpty && s.count(planks) == 5, s"shift-click out of the Deployer left ${show(s.slot(4))} in the slot and ${s.count(planks)} planks with the player")
            s.close()
            screenCloses(s)

            s.flip(lever)
            s.eventually(20, "the Deployer to place cobblestone in front of itself")(s.world.getBlockState(front).getBlock == Blocks.COBBLESTONE)
            s.check(invCount(s, pos, cobble) == 9, s"placing one block left ${invCount(s, pos, cobble)} cobblestone, expected 9")
            clientEventually(s, 60, "the Deployer to look active on the client while powered") { mc =>
                clientTile(mc, pos) match { case t:TileBlockPlacer => t.active; case _ => false }
            }
            s.setLever(lever, false); s.ticks(10)
            leverPulse(s, lever)
            s.check(invCount(s, pos, cobble) == 9, s"a pulse against an occupied block changed the Deployer's stock to ${invCount(s, pos, cobble)}")
            s.check(dropCount(s, cobble) == 0, "a pulse against an occupied block threw cobblestone into the world")
            s.air(front)
            s.setLever(lever, true)
            s.eventually(20, "the Deployer to place again once the space is free")(s.world.getBlockState(front).getBlock == Blocks.COBBLESTONE)
            s.check(invCount(s, pos, cobble) == 8, s"second placement left ${invCount(s, pos, cobble)} cobblestone, expected 8")
        },

        scenario("devices: Deployer empties a water bucket onto the ground, keeps the bucket and scoops the water back up") { s =>
            val pos = s.at(0, 1, 0); val front = s.at(0, 0, 0)
            placeFacing(s, Deployer, pos, EnumFacing.DOWN)
            setSlot(s, pos, 0, new ItemStack(Items.WATER_BUCKET))
            pulse(s, pos.up())
            val placed = s.sync(s.world.getBlockState(front).getMaterial == net.minecraft.block.material.Material.WATER)
            s.check(placed, s"Deployer with a water bucket facing down placed no water (front is ${s.block(front).getRegistryName}, slot holds ${show(getSlot(s, pos, 0))})")
            s.check(invCount(s, pos, is(Items.BUCKET)) == (if placed then 1 else 0) && invCount(s, pos, is(Items.WATER_BUCKET)) == (if placed then 0 else 1),
                s"after the pulse the Deployer holds ${(0 until 9).map(getSlot(s, pos, _)).filterNot(_.isEmpty).map(show).mkString(", ")}")
            s.check(dropCount(s, _ => true) == 0, s"the Deployer threw items out while using a bucket: ${s.drops.map(show)}")
            if placed then {
                pulse(s, pos.up())
                s.check(invCount(s, pos, is(Items.WATER_BUCKET)) == 1 && invCount(s, pos, is(Items.BUCKET)) == 0,
                    s"second pulse with the empty bucket over the source left ${(0 until 9).map(getSlot(s, pos, _)).filterNot(_.isEmpty).map(show).mkString(", ")}; expected the water bucket back")
                s.check(s.sync { val st = s.world.getBlockState(front); !(st.getMaterial == net.minecraft.block.material.Material.WATER && st.getValue(net.minecraft.block.BlockLiquid.LEVEL).intValue == 0) },
                    "the water source was still there after the Deployer scooped it up")
            }
            s.air(front)
        },

        scenario("devices: Deployer plants seeds on the farmland in front of it and bonemeals the crop") { s =>
            val pos = s.at(0, 1, 0); val front = s.at(1, 1, 0); val soil = s.at(1, 0, 0)
            s.set(s.at(0, 0, 0), Blocks.STONEBRICK)
            s.set(soil, Blocks.FARMLAND.getDefaultState.withProperty(BlockFarmland.MOISTURE, Integer.valueOf(7)))
            placeFacing(s, Deployer, pos, EnumFacing.EAST)
            setSlot(s, pos, 0, new ItemStack(Items.WHEAT_SEEDS, 4))
            pulse(s, pos.up())
            val planted = s.block(front) == Blocks.WHEAT
            s.check(planted, s"Deployer holding wheat seeds, facing the air block above farmland, planted nothing (front is ${s.block(front).getRegistryName}, " +
                s"${invCount(s, pos, is(Items.WHEAT_SEEDS))} seeds left); the 1.21.1 Deployer plants a crop there")
            if planted then s.check(invCount(s, pos, is(Items.WHEAT_SEEDS)) == 3, s"planting one crop left ${invCount(s, pos, is(Items.WHEAT_SEEDS))} seeds, expected 3")
            else s.set(front, Blocks.WHEAT)
            s.check(s.block(soil) == Blocks.FARMLAND, s"the farmland turned into ${s.block(soil).getRegistryName}")
            setSlot(s, pos, 0, new ItemStack(Items.DYE, 4, 15))
            pulse(s, pos.up())
            val grown = s.sync { val st = s.world.getBlockState(front); if st.getBlock == Blocks.WHEAT then st.getValue(BlockCrops.AGE).intValue else -1 }
            s.check(grown > 0, s"Deployer with bonemeal facing a fresh wheat crop left it at age $grown")
            s.check(invCount(s, pos, is(Items.DYE, 15)) == 3, s"one bonemeal use left ${invCount(s, pos, is(Items.DYE, 15))} bonemeal, expected 3")
        },

        scenario("devices: Deployer lights TNT with flint and steel at the cost of one use") { s =>
            val pos = s.at(0, 0, 0); val front = pos.up(); val power = s.at(1, 0, 0)
            placeFacing(s, Deployer, pos, EnumFacing.UP)
            setSlot(s, pos, 0, new ItemStack(Items.FLINT_AND_STEEL))
            s.set(front, Blocks.TNT)
            s.redstoneBlock(power)
            val primed = s.eventually(20, "the TNT in front of the Deployer to be primed")(s.entities[EntityTNTPrimed].nonEmpty)
            s.sync(s.entities[EntityTNTPrimed].foreach(_.setDead()))
            if primed then s.check(s.isAir(front), s"the TNT block is still ${s.block(front).getRegistryName} after being primed")
            s.check(getSlot(s, pos, 0).getItem == Items.FLINT_AND_STEEL && getSlot(s, pos, 0).getItemDamage == (if primed then 1 else 0),
                s"flint and steel after the pulse: ${show(getSlot(s, pos, 0))}")
            s.redstoneBlock(power, false)
            s.set(front, Blocks.AIR)
            s.ticks(10)
            val before = getSlot(s, pos, 0).getItemDamage
            pulse(s, power)
            s.note(s"flint and steel used by a Deployer on open air: front is ${s.block(front).getRegistryName}, wear went $before -> ${getSlot(s, pos, 0).getItemDamage} " +
                "(the 1.21.1 item fails without wear when it cannot place fire)")
            s.sync(s.entities[EntityTNTPrimed].foreach(_.setDead()))
            s.air(front)
        },

        scenario("devices: destroying a Deployer while its GUI is open closes the screen and spills the contents once") { s =>
            val pos = s.at(0, 0, 0)
            val cobble = isBlock(Blocks.COBBLESTONE)
            placeFacing(s, Deployer, pos, EnumFacing.UP)
            s.open(pos, EnumFacing.NORTH)
            screenOpens(s, GuiDeployer)
            stash(s, new ItemStack(Blocks.COBBLESTONE, 20))
            s.shiftClick(s.playerSlot(cobble))
            s.click(0, 1)
            s.check(s.cursor.getCount == 10 && s.slot(0).getCount == 10, s"splitting 20 cobblestone gave cursor ${show(s.cursor)} / slot ${show(s.slot(0))}")
            s.sync(s.world.destroyBlock(pos, false))
            s.eventually(40, "the Deployer container to close after the block was destroyed")(!s.containerOpen)
            screenCloses(s)
            s.ticks(5)
            val total = dropCount(s, cobble)+carried(s, cobble)
            s.check(total == 20, s"20 cobblestone were in play, ${dropCount(s, cobble)} lie in the world and the player has ${carried(s, cobble)}")
        },

        // ================= Fire Starter =================

        scenario("devices: Fire Starter keeps a fire burning on top of itself while powered and puts it out when the signal ends") { s =>
            val pos = s.at(0, 0, 0); val lever = s.at(1, 0, 0); val front = pos.up()
            placeFacing(s, FireStarter, pos, EnumFacing.UP)
            s.lever(lever)
            s.flip(lever)
            s.eventually(20, "fire to appear on the powered Fire Starter")(s.world.getBlockState(front).getBlock == Blocks.FIRE)
            clientEventually(s, 60, "the Fire Starter to look active on the client") { mc =>
                clientTile(mc, pos) match { case t:TileFireStarter => t.active; case _ => false }
            }
            s.ticks(100)
            s.check(s.block(front) == Blocks.FIRE, s"the fire on a powered Fire Starter burned out within 100 ticks (found ${s.block(front).getRegistryName})")
            s.setLever(lever, false)
            s.eventually(30, "the fire to be removed after the signal ended")(s.world.isAirBlock(front))
            s.ticks(6)
            s.setLever(lever, true)
            s.eventually(20, "a second pulse to light the fire again")(s.world.getBlockState(front).getBlock == Blocks.FIRE)
            s.setLever(lever, false)
            s.eventually(30, "the second fire to be removed")(s.world.isAirBlock(front))
            s.ticks(6)
            s.set(front, Blocks.GLASS)
            s.setLever(lever, true)
            s.ticks(6)
            s.check(s.block(front) == Blocks.GLASS, s"Fire Starter replaced the block in front of it with ${s.block(front).getRegistryName}")
            s.setLever(lever, false)
            s.ticks(12)
            s.check(s.block(front) == Blocks.GLASS, s"Fire Starter switching off removed a block that is not fire (now ${s.block(front).getRegistryName})")
        },

        scenario("devices: Fire Starter lights netherrack in front of it, cannot light thin air, and clears the fire on signal loss") { s =>
            val pos = s.at(0, 1, 0); val front = s.at(1, 1, 0); val under = s.at(1, 0, 0); val power = pos.up()
            placeFacing(s, FireStarter, pos, EnumFacing.EAST)
            pulse(s, power, hold = 8)
            s.check(s.isAir(front), s"Fire Starter lit ${s.block(front).getRegistryName} in mid-air with nothing to burn on")
            s.set(under, Blocks.NETHERRACK)
            s.redstoneBlock(power)
            s.eventually(20, "fire to appear above the netherrack in front of the Fire Starter")(s.world.getBlockState(front).getBlock == Blocks.FIRE)
            s.ticks(100)
            s.check(s.block(front) == Blocks.FIRE, s"fire on netherrack went out while the Fire Starter was powered (found ${s.block(front).getRegistryName})")
            s.redstoneBlock(power, false)
            s.eventually(30, "the fire on netherrack to be put out when the signal ended (reference behaviour)")(s.world.isAirBlock(front))
            s.check(s.block(under) == Blocks.NETHERRACK, "the netherrack was changed")
        },

        // ================= Transposer / Item Importer =================

        scenario("devices: Transposer pulls one item per pulse from the chest behind it and ejects it forward") { s =>
            val pos = s.at(0, 0, 0); val src = s.at(-1, 0, 0); val lever = s.at(0, 0, 1)
            val dust = is(Items.REDSTONE)
            placeFacing(s, Importer, pos, EnumFacing.WEST)
            s.check(sideOf(s, pos) == EnumFacing.EAST.ordinal, s"Transposer output side is ${sideOf(s, pos)}, expected east (5)")
            s.set(src, Blocks.CHEST)
            s.lever(lever)
            leverPulse(s, lever)
            s.check(s.drops.isEmpty, s"a pulse with an empty chest produced ${s.drops.map(show)}")
            setSlot(s, src, 3, new ItemStack(Items.REDSTONE, 64))
            for n <- 1 to 3 do {
                s.setLever(lever, true)
                s.eventually(20, s"pulse $n to eject one redstone east of the Transposer")(dropCount(s, dust) == n)
                if n == 1 then clientEventually(s, 60, "the Transposer to look active on the client") { mc =>
                    clientTile(mc, pos) match { case t:TileItemImporter => t.active; case _ => false }
                }
                s.check(invCount(s, src, dust) == 64-n, s"after $n pulses the chest holds ${invCount(s, src, dust)} redstone, expected ${64-n}")
                s.setLever(lever, false)
                s.ticks(10)
            }
            s.check(s.sync(s.entities[EntityItem].forall(_.posX > pos.getX+1)), "an ejected item did not leave through the east face")
            s.ticks(30)
            s.check(invCount(s, src, dust)+dropCount(s, dust) == 64, s"redstone total changed to ${invCount(s, src, dust)+dropCount(s, dust)}")

            // Loose items at the intake: the pinned reference has no suction, so only record what happens.
            s.clearDrops()
            s.air(src)
            s.sync {
                val item = new EntityItem(s.world, src.getX+.5, src.getY+.2, src.getZ+.5, new ItemStack(Items.GOLD_INGOT, 5))
                item.motionX = 0; item.motionY = 0; item.motionZ = 0
                s.world.spawnEntity(item)
            }
            s.ticks(10)
            leverPulse(s, lever, hold = 10, rest = 20)
            val stillThere = s.sync(s.entities[EntityItem].filter(e => e.getItem.getItem == Items.GOLD_INGOT && e.posX < pos.getX).map(_.getItem.getCount).sum)
            s.note(s"5 gold ingots lying at a Transposer's intake during a pulse: $stillThere stayed, ${dropCount(s, is(Items.GOLD_INGOT))-stillThere} came out the other side")
            s.check(dropCount(s, is(Items.GOLD_INGOT)) == 5 || activeAt(s, pos), s"gold ingots vanished: ${dropCount(s, is(Items.GOLD_INGOT))} of 5 remain")
        },

        scenario("devices: Transposer under a furnace takes the smelted stack and leaves the fuel") { s =>
            val pos = s.at(0, 1, 0); val furnace = s.at(0, 2, 0)
            placeFacing(s, Importer, pos, EnumFacing.UP)
            s.set(furnace, Blocks.FURNACE)
            setSlot(s, furnace, 1, new ItemStack(Items.COAL, 8))
            setSlot(s, furnace, 2, new ItemStack(Items.IRON_INGOT, 12))
            s.redstoneBlock(pos.north())
            s.eventually(20, "the furnace's 12 smelted ingots to be dropped below the Transposer")(dropCount(s, is(Items.IRON_INGOT)) == 12)
            s.check(getSlot(s, furnace, 2).isEmpty, s"furnace output still holds ${show(getSlot(s, furnace, 2))}")
            s.redstoneBlock(pos.north(), false)
            s.ticks(10)
            pulse(s, pos.north())
            s.check(invCount(s, furnace, is(Items.COAL)) == 8 && dropCount(s, is(Items.COAL)) == 0,
                s"the Transposer below a furnace took fuel: ${invCount(s, furnace, is(Items.COAL))} coal left in the furnace, ${dropCount(s, is(Items.COAL))} dropped")
            s.check(dropCount(s, is(Items.IRON_INGOT)) == 12, s"ingot count changed to ${dropCount(s, is(Items.IRON_INGOT))}")
        },

        scenario("devices: a jammed Transposer holds exactly one item through a reload and releases it when freed") { s =>
            val pos = s.at(0, 0, 0); val src = s.at(-1, 0, 0); val out = s.at(1, 0, 0); val lever = s.at(0, 0, 1)
            val gem = is(Items.EMERALD)
            placeFacing(s, Importer, pos, EnumFacing.WEST, keepSupport = true)
            s.set(src, Blocks.CHEST)
            setSlot(s, src, 0, new ItemStack(Items.EMERALD, 10))
            s.lever(lever)
            for _ <- 1 to 3 do leverPulse(s, lever)
            s.check(invCount(s, src, gem) == 9, s"three pulses into a blocked exit took ${10-invCount(s, src, gem)} emeralds from the chest, expected 1")
            s.check(dropCount(s, gem) == 0, s"emeralds left a Transposer whose exit is a solid block: ${s.drops.map(show)}")
            s.check(activeAt(s, pos), "the jammed Transposer does not show as active")
            reload(s, pos)
            s.ticks(30)
            s.check(sideOf(s, pos) == EnumFacing.EAST.ordinal, s"reload changed the Transposer's side to ${sideOf(s, pos)}")
            s.check(dropCount(s, gem) == 0 && invCount(s, src, gem) == 9, s"reload changed the item count: chest ${invCount(s, src, gem)}, world ${dropCount(s, gem)}")
            clientEventually(s, 60, "the reloaded Transposer to show east output and its active texture on the client") { mc =>
                clientTile(mc, pos) match { case t:TileItemImporter => t.side == EnumFacing.EAST.ordinal && t.active; case _ => false }
            }
            s.air(out)
            s.eventually(60, "the held emerald to be ejected after the exit was cleared")(dropCount(s, gem) == 1)
            s.ticks(30)
            s.check(dropCount(s, gem) == 1, s"the held emerald came out ${dropCount(s, gem)} times")
            s.check(!activeAt(s, pos), "the Transposer stayed active after emptying its buffer")
            s.setLever(lever, true)
            s.eventually(20, "the freed Transposer to pull the next emerald")(dropCount(s, gem) == 2)
            s.check(invCount(s, src, gem) == 8, s"chest holds ${invCount(s, src, gem)} emeralds, expected 8")
        },

        scenario("devices: Transposer between two chests never loses the item it pulled") { s =>
            val pos = s.at(0, 0, 0); val src = s.at(-1, 0, 0); val dest = s.at(1, 0, 0)
            val quartz = is(Items.QUARTZ)
            placeFacing(s, Importer, pos, EnumFacing.WEST)
            s.set(src, Blocks.CHEST)
            s.set(dest, Blocks.CHEST)
            setSlot(s, src, 0, new ItemStack(Items.QUARTZ, 5))
            pulse(s, pos.up())
            pulse(s, pos.up())
            s.ticks(20)
            s.note(s"Transposer facing a chest after two pulses: source ${invCount(s, src, quartz)}, destination ${invCount(s, dest, quartz)}, world ${dropCount(s, quartz)} " +
                "(the reference only exports into tubes or open air)")
            s.break(pos)
            s.ticks(3)
            val total = invCount(s, src, quartz)+invCount(s, dest, quartz)+dropCount(s, quartz)
            s.check(total == 5, s"5 quartz went in; source ${invCount(s, src, quartz)} + destination ${invCount(s, dest, quartz)} + world ${dropCount(s, quartz)} = $total")
        },

        scenario("devices: a leftover Filtered Importer item places as a working Item Importer") { s =>
            val pos = s.at(0, 0, 0); val src = s.at(-1, 0, 0); val out = s.at(1, 0, 0)
            s.set(out, Blocks.STONEBRICK)
            val result = s.place(machine(Filtered), out, EnumFacing.WEST)
            s.must(s.block(pos) eq m2, s"the Filtered Importer item could not be placed (result $result)")
            s.air(out)
            s.eventually(40, "the placed Filtered Importer to become an ordinary Item Importer") {
                metaAt(s, pos) == Importer && (s.world.getTileEntity(pos) match { case _:TileFilteredImporter => false; case _:TileItemImporter => true; case _ => false })
            }
            s.check(sideOf(s, pos) == EnumFacing.EAST.ordinal, s"the converted importer has side ${sideOf(s, pos)}, expected east (5)")
            s.set(src, Blocks.CHEST)
            setSlot(s, src, 0, new ItemStack(Items.REDSTONE, 4))
            s.redstoneBlock(pos.up())
            s.eventually(20, "the converted importer to move an item on a pulse")(dropCount(s, is(Items.REDSTONE)) == 1)
            s.redstoneBlock(pos.up(), false)
            s.ticks(10)
            s.clearDrops()
            s.survival()
            s.hold(new ItemStack(Items.IRON_PICKAXE))
            val harvestable = s.sync(ForgeHooks.canHarvestBlock(m2, s.player, s.world, pos))
            s.break(pos)
            s.ticks(3)
            if harvestable then s.check(dropCount(s, machineItem(Importer)) == 1 && dropCount(s, machineItem(Filtered)) == 0,
                s"mining the converted importer dropped ${s.drops.map(show).mkString(", ")}; expected one Item Importer and no Filtered Importer")
            s.note(s"drops of a converted Filtered Importer: ${s.drops.map(show).mkString(", ")}")
        },

        // ================= Project Bench =================

        scenario("devices: Project Bench crafts from a hand-laid grid, feeds it from storage, and shift-click crafts everything") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val isIn = like(in); val isOut = like(out)
                val pos = s.at(0, 0, 0)
                placeOnFloor(s, Bench, pos)
                s.open(pos, EnumFacing.NORTH)
                screenOpens(s, GuiBench)
                s.check(s.machineSlots == (0 until 29), s"Project Bench container exposes machine slots ${s.machineSlots}, expected 0-28")
                stash(s, times(in, 3))
                stash(s, times(in, 4))
                s.shiftClick(s.playerSlot(st => isIn(st) && st.getCount == 3))
                s.check(invCount(s, pos, isIn, storage) == 3, s"shift-clicking 3 ${show(in)} from the main inventory put ${invCount(s, pos, isIn, storage)} into bench storage")
                moveTo(s, isIn, 0)
                s.eventually(40, "the grid stack to drain down to one item, the surplus going to storage") {
                    s.slot(0).getCount == 1 && invCount(s, pos, isIn, storage) == 6
                }
                s.eventually(20, s"the result slot to offer ${show(out)} (shows ${show(s.slot(28))})")(isOut(s.slot(28)) && s.slot(28).getCount == out.getCount)
                s.click(28)
                s.check(isOut(s.cursor) && s.cursor.getCount == out.getCount, s"taking the result put ${show(s.cursor)} on the cursor, expected ${show(out)}")
                s.check(invCount(s, pos, isIn, storage) == 5 && s.slot(0).getCount == 1,
                    s"one craft left ${invCount(s, pos, isIn, storage)} in storage and ${show(s.slot(0))} in the grid; storage should be used first (5 and 1)")
                s.click(28)
                val crafts = s.cursor.getCount/out.getCount
                s.check(crafts == 2, s"a second click on the result with the same item on the cursor left ${show(s.cursor)}")
                s.check(invCount(s, pos, isIn, storage) == 6-crafts, s"after $crafts crafts storage holds ${invCount(s, pos, isIn, storage)} ${show(in)}")
                putCursorAway(s)
                s.ticks(2)
                s.shiftClick(28)
                s.ticks(3)
                s.check(invCount(s, pos, isIn) == 0, s"shift-clicking the result left ${invCount(s, pos, isIn)} ${show(in)} in the bench; it should craft until everything is used")
                val made = carried(s, isOut)+invCount(s, pos, isOut, storage)
                s.check(made == 7*out.getCount, s"7 ${show(in)} became $made of ${out.getItem.getRegistryName}, expected ${7*out.getCount}")
                s.check(s.slot(28).isEmpty, s"the result slot still shows ${show(s.slot(28))} with an empty grid and no plan")
                s.click(28)
                s.check(s.cursor.isEmpty, s"clicking the empty result slot produced ${show(s.cursor)}")
                putCursorAway(s)
            }
        },

        scenario("devices: Project Bench returns empty buckets when a recipe uses milk") { s =>
            val milk = new ItemStack(Items.MILK_BUCKET); val sugar = new ItemStack(Items.SUGAR); val egg = new ItemStack(Items.EGG); val wheat = new ItemStack(Items.WHEAT)
            val grid = Seq(milk, milk, milk, sugar, egg, sugar, wheat, wheat, wheat)
            lookup(s, grid) match {
                case None => s.note("skipped: the cake recipe does not exist in this pack")
                case Some((out, rest)) =>
                    val pos = s.at(0, 0, 0)
                    placeOnFloor(s, Bench, pos)
                    s.open(pos, EnumFacing.NORTH)
                    for _ <- 1 to 3 do stash(s, milk)
                    stash(s, new ItemStack(Items.SUGAR, 2)); stash(s, egg); stash(s, new ItemStack(Items.WHEAT, 3))
                    for slot <- 0 to 2 do moveTo(s, is(Items.MILK_BUCKET), slot)
                    moveTo(s, is(Items.SUGAR), 3, 1); moveTo(s, is(Items.SUGAR), 5, 1)
                    moveTo(s, is(Items.EGG), 4)
                    for slot <- 6 to 8 do moveTo(s, is(Items.WHEAT), slot, 1)
                    s.check((0 until 9).forall(i => s.slot(i).getItem == grid(i).getItem && s.slot(i).getCount == 1),
                        s"the grid was laid as ${(0 until 9).map(i => show(s.slot(i))).mkString(", ")}")
                    s.eventually(20, s"the result slot to offer ${show(out)} (shows ${show(s.slot(28))})")(like(out)(s.slot(28)))
                    s.click(28)
                    s.check(like(out)(s.cursor) && s.cursor.getCount == out.getCount, s"taking the result put ${show(s.cursor)} on the cursor, expected ${show(out)}")
                    s.ticks(2)
                    val expected = rest.filter(_.getItem == Items.BUCKET).map(_.getCount).sum
                    val buckets = invCount(s, pos, is(Items.BUCKET))+carried(s, is(Items.BUCKET))+dropCount(s, is(Items.BUCKET))
                    s.check(buckets == expected, s"the recipe returns $expected empty buckets; $buckets were found (bench ${invCount(s, pos, is(Items.BUCKET))}, player ${carried(s, is(Items.BUCKET))}, world ${dropCount(s, is(Items.BUCKET))})")
                    if expected == 3 then s.check((0 to 2).forall(i => s.slot(i).getItem == Items.BUCKET),
                        s"empty buckets should stay in the grid cells the milk was in; grid is ${(0 until 9).map(i => show(s.slot(i))).mkString(", ")}")
                    val leftovers = Seq(Items.MILK_BUCKET, Items.SUGAR, Items.EGG, Items.WHEAT).map(i => i.getRegistryName.toString -> (invCount(s, pos, is(i))+carried(s, is(i)))).filter(_._2 > 0)
                    s.check(leftovers.isEmpty, s"ingredients survived the craft: $leftovers")
                    s.check(s.slot(28).isEmpty || !like(out)(s.slot(28)), s"the result slot still offers ${show(s.slot(28))} with only buckets in the grid")
                    putCursorAway(s)
            }
        },

        scenario("devices: a Recipe Plan written in the Project Bench crafts from storage and then runs in the Auto Crafting Bench") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val isIn = like(in); val isOut = like(out)
                val bench = s.at(0, 0, 0); val auto = s.at(4, 0, 0)
                placeOnFloor(s, Bench, bench)
                placeOnFloor(s, Crafter, auto)
                s.open(bench, EnumFacing.NORTH)
                stash(s, new ItemStack(ProjectRedExpansion.itemPlan, 2))
                stash(s, times(in, 3))
                s.shiftClick(s.playerSlot(anyPlan))
                // A shift-clicked plan first sends the plan already in the slot to storage (as the reference does),
                // so the second plan of the stack displaces the first: one in the slot, the other in storage.
                s.check(s.slot(27).getCount == 1, s"shift-clicking 2 blank plans put ${show(s.slot(27))} in the plan slot; the slot holds one")
                s.check(s.slot(27).getCount+invCount(s, bench, anyPlan, storage)+s.count(anyPlan) == 2,
                    s"2 blank plans became ${show(s.slot(27))} in the plan slot, ${invCount(s, bench, anyPlan, storage)} in bench storage and ${s.count(anyPlan)} with the player")
                moveTo(s, isIn, 4)
                s.eventually(40, s"the result slot to offer ${show(out)}")(isOut(s.slot(28)))
                s.client { mc => clientTile(mc, bench) match { case b:TileProjectBench => b.sendWriteButtonAction(); case _ => } }
                val written = s.eventually(40, "the Write button to store the recipe on the plan")(ItemPlan.hasRecipeInside(s.slot(27)))
                if written then {
                    val planned = s.sync(ItemPlan.loadPlanOutput(s.player.openContainer.getSlot(27).getStack).copy())
                    s.check(isOut(planned) && planned.getCount == out.getCount, s"the plan records ${show(planned)} as output, expected ${show(out)}")
                }
                s.client { mc => clientTile(mc, bench) match { case b:TileProjectBench => b.sendClearGridAction(mc.player.getEntityId); case _ => } }
                s.eventually(40, "the Clear button to empty the grid")((0 until 9).forall(i => s.slot(i).isEmpty))
                s.check(invCount(s, bench, isIn, storage) == 3, s"clearing the grid left ${invCount(s, bench, isIn, storage)} of 3 ${show(in)} in storage (player has ${s.count(isIn)})")
                s.eventually(20, s"the plan to offer ${show(out)} with an empty grid (shows ${show(s.slot(28))})")(isOut(s.slot(28)))
                s.click(28)
                s.check(isOut(s.cursor) && s.cursor.getCount == out.getCount, s"crafting from the plan put ${show(s.cursor)} on the cursor")
                s.check(invCount(s, bench, isIn, storage) == 2 && (0 until 9).forall(i => s.slot(i).isEmpty), s"plan crafting left ${invCount(s, bench, isIn, storage)} in storage, expected 2 and an empty grid")
                putCursorAway(s)
                s.shiftClick(28)
                s.ticks(2)
                s.check(invCount(s, bench, isIn) == 0 && carried(s, isOut)+invCount(s, bench, isOut) == 3*out.getCount,
                    s"shift-click on the plan result: ${invCount(s, bench, isIn)} inputs left, ${carried(s, isOut)+invCount(s, bench, isOut)} outputs, expected 0 and ${3*out.getCount}")
                // With nothing left to craft from, the plan result cannot be taken.
                s.click(28)
                s.check(s.cursor.isEmpty, s"the plan result was handed out without ingredients: ${show(s.cursor)}")
                putCursorAway(s)
                s.click(27)
                s.check(writtenPlan(s.cursor), s"picking up the plan gave ${show(s.cursor)}")
                putCursorAway(s)
                s.close()

                s.open(auto, EnumFacing.NORTH)
                screenOpens(s, GuiCrafter)
                s.check(s.machineSlots == (0 until 27), s"Auto Crafting Bench container exposes machine slots ${s.machineSlots}, expected 0-26")
                stash(s, new ItemStack(ProjectRedExpansion.itemPlan))
                s.shiftClick(s.playerSlot(blankPlan))
                s.check((0 until 9).forall(i => s.slot(i).isEmpty), s"a blank plan was accepted into a plan slot: ${(0 until 9).map(i => show(s.slot(i)))}")
                if written then {
                    s.shiftClick(s.playerSlot(writtenPlan))
                    s.check((0 until 9).count(i => writtenPlan(s.slot(i))) == 1 && s.count(writtenPlan) == 0, s"shift-clicking the written plan left plan slots ${(0 until 9).map(i => show(s.slot(i)))}")
                    stash(s, times(in, 2))
                    s.shiftClick(s.playerSlot(isIn))
                    s.check(invCount(s, auto, isIn, storage) == 2, s"shift-click put ${invCount(s, auto, isIn, storage)} of 2 ${show(in)} into the Auto Crafting Bench storage")
                    charge(s, auto)
                    whileCharged(s, auto, 80, "the powered Auto Crafting Bench to start working")(crafter(s, auto).isWorking)
                    charge(s, auto)
                    clientEventually(s, 100, "the client to see the Auto Crafting Bench working with progress under way") { mc =>
                        clientTile(mc, auto) match { case t:TileAutoCrafter => t.isWorking && t.workMax == 100 && t.workRemaining < 100; case _ => false }
                    }
                    s.check(invCount(s, auto, isOut) == 0, "output appeared before the 100-tick job finished")
                    whileCharged(s, auto, 900, s"both ${show(in)} to be crafted (storage holds ${invCount(s, auto, isIn)} in, ${invCount(s, auto, isOut)} out)") {
                        invCount(s, auto, isIn) == 0 && invCount(s, auto, isOut, storage) == 2*out.getCount
                    }
                    s.check(writtenPlan(s.slot((0 until 9).find(i => !s.slot(i).isEmpty).getOrElse(0))), "the plan was consumed by crafting")
                }
                s.close()
            }
        },

        scenario("devices: Deployer and Project Bench keep contents and facing through a save and reload") { s =>
            val deployer = s.at(-2, 0, 0); val bench = s.at(3, 0, 0)
            placeFacing(s, Deployer, deployer, EnumFacing.EAST)
            setSlot(s, deployer, 3, new ItemStack(Blocks.COBBLESTONE, 7))
            s.teleport(bench.getX+.5, bench.getY.toDouble, bench.getZ+2.5, 180, 30)
            placeOnFloor(s, Bench, bench)
            setSlot(s, bench, 4, new ItemStack(Items.GOLD_INGOT))
            setSlot(s, bench, 12, new ItemStack(Items.REDSTONE, 33))
            setSlot(s, bench, 27, new ItemStack(ProjectRedExpansion.itemPlan))
            s.ticks(3)
            val rot = rotationOf(s, bench)
            reload(s, deployer); reload(s, bench)
            s.ticks(5)
            s.check(sideOf(s, deployer) == EnumFacing.WEST.ordinal && invCount(s, deployer, isBlock(Blocks.COBBLESTONE)) == 7 && getSlot(s, deployer, 3).getCount == 7,
                s"reloaded Deployer: side ${sideOf(s, deployer)} (expected 4), slot 3 ${show(getSlot(s, deployer, 3))} (expected 7 cobblestone)")
            s.check(rotationOf(s, bench) == rot && getSlot(s, bench, 4).getItem == Items.GOLD_INGOT && getSlot(s, bench, 12).getCount == 33 && anyPlan(getSlot(s, bench, 27)),
                s"reloaded Project Bench: rotation ${rotationOf(s, bench)} (was $rot), grid ${show(getSlot(s, bench, 4))}, storage ${show(getSlot(s, bench, 12))}, plan ${show(getSlot(s, bench, 27))}")
            clientEventually(s, 60, "the reloaded Deployer to face east on the client") { mc =>
                clientTile(mc, deployer) match { case t:TileBlockPlacer => t.side == EnumFacing.WEST.ordinal; case _ => false }
            }
            pulse(s, deployer.up())
            s.check(s.block(deployer.east()) == Blocks.COBBLESTONE && invCount(s, deployer, isBlock(Blocks.COBBLESTONE)) == 6,
                s"the reloaded Deployer placed ${s.block(deployer.east()).getRegistryName} to its east and holds ${invCount(s, deployer, isBlock(Blocks.COBBLESTONE))} cobblestone")
            s.open(bench, EnumFacing.UP)
            s.check(s.slot(4).getItem == Items.GOLD_INGOT && s.slot(12).getCount == 33, s"the reloaded bench GUI shows grid ${show(s.slot(4))} and storage ${show(s.slot(12))}")
            s.close()
        },

        // ================= Auto Crafter =================

        scenario("devices: Auto Crafting Bench runs off a charged Battery Box placed next to it") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val pos = s.at(0, 0, 0)
                placeOnFloor(s, Crafter, pos)
                setSlot(s, pos, 0, planFor(in, out))
                setSlot(s, pos, 9, times(in, 2))
                s.ticks(20)
                s.check(invCount(s, pos, like(out)) == 0, "an unpowered Auto Crafting Bench produced output")
                s.check(crafter(s, pos).workRemaining == 0 || crafter(s, pos).workRemaining == 100, s"an unpowered bench advanced its job to ${crafter(s, pos).workRemaining}")
                val battery = machine(BatteryBox)
                val tag = new NBTTagCompound
                tag.setInteger("storage", 8000); tag.setInteger("rstorage", 8)
                battery.setTagCompound(tag)
                val result = s.place(battery, s.at(1, -1, 0), EnumFacing.UP)
                s.must(metaAt(s, s.at(1, 0, 0)) == BatteryBox, s"the charged Battery Box could not be placed (result $result)")
                val t0 = s.elapsed
                val charged = s.eventually(200, s"the bench to reach working charge from the adjacent Battery Box (charge ${crafter(s, pos).cond.charge}, needs more than 600)")(crafter(s, pos).cond.canWork)
                if charged then {
                    s.note(s"bench reached working charge ${s.elapsed-t0} ticks after the Battery Box was placed")
                    val t1 = s.elapsed
                    val crafted = s.eventually(1000, s"the first craft on Battery Box power (work remaining ${crafter(s, pos).workRemaining}, charge ${crafter(s, pos).cond.charge})") {
                        invCount(s, pos, like(out)) >= out.getCount
                    }
                    if crafted then s.note(s"one 100-tick craft on Battery Box power took ${s.elapsed-t1} ticks")
                }
            }
        },

        scenario("devices: Auto Crafting Bench pauses without power, keeps its progress through a reload and finishes exactly") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val isIn = like(in); val isOut = like(out)
                val pos = s.at(0, 0, 0)
                placeOnFloor(s, Crafter, pos)
                s.hold(new ItemStack(ProjectRedCore.itemScrewdriver))
                s.use(pos, EnumFacing.NORTH)
                val rot = rotationOf(s, pos)
                setSlot(s, pos, 4, planFor(in, out))
                setSlot(s, pos, 20, times(in, 2))
                whileCharged(s, pos, 100, "the bench to find the plan in the middle slot and start working") { val t = crafter(s, pos); t.isWorking && t.planSlot == 4 }
                whileCharged(s, pos, 300, s"the job to get past its first 30 ticks (remaining ${crafter(s, pos).workRemaining})") { val w = crafter(s, pos).workRemaining; w > 0 && w <= 70 }
                val paused = s.sync { unpower(s, pos); crafter(s, pos).workRemaining }
                s.ticks(40)
                val after = s.sync { val t = crafter(s, pos); (t.workRemaining, t.isWorking, t.isCharged) }
                s.check(after._1 == paused && after._2, s"without power for 40 ticks the job went from $paused to ${after._1} remaining (working=${after._2}); it should pause in place")
                s.check(!after._3, "the bench still reports itself charged with an empty conductor")
                s.check(invCount(s, pos, isOut) == 0 && invCount(s, pos, isIn) == 2, s"the paused bench holds ${invCount(s, pos, isIn)} in / ${invCount(s, pos, isOut)} out, expected 2 / 0")
                clientEventually(s, 60, "the client to see the bench as uncharged") { mc =>
                    clientTile(mc, pos) match { case t:TileAutoCrafter => !t.isCharged; case _ => false }
                }
                val reloaded = s.sync { reload(s, pos); val t = crafter(s, pos); (t.workRemaining, t.isWorking, t.planSlot, t.rotation) }
                s.check(reloaded == (paused, true, 4, rot), s"after save and reload the bench has (remaining, working, plan slot, rotation) = $reloaded, expected ${(paused, true, 4, rot)}")
                s.check(writtenPlan(getSlot(s, pos, 4)) && getSlot(s, pos, 20).getCount == 2, s"reload changed the contents: plan ${show(getSlot(s, pos, 4))}, storage ${show(getSlot(s, pos, 20))}")
                s.ticks(10)
                s.check(crafter(s, pos).workRemaining == paused, s"the reloaded, unpowered bench moved its job from $paused to ${crafter(s, pos).workRemaining}")
                val t0 = s.elapsed
                whileCharged(s, pos, 400, "the first craft to finish after power returned")(invCount(s, pos, isOut) >= out.getCount)
                s.check(s.elapsed-t0 <= paused+60, s"finishing the remaining $paused work ticks took ${s.elapsed-t0} ticks; the saved progress seems to have been lost")
                whileCharged(s, pos, 600, s"both inputs to be crafted (${invCount(s, pos, isIn)} in, ${invCount(s, pos, isOut)} out)") {
                    invCount(s, pos, isIn) == 0 && invCount(s, pos, isOut) == 2*out.getCount
                }
                for _ <- 1 to 4 do { charge(s, pos); s.ticks(10) }
                val idle = s.sync { val t = crafter(s, pos); (t.isWorking, t.workRemaining) }
                s.check(idle == (false, 0), s"with no ingredients left the bench reports (working, remaining) = $idle")
                s.check(invCount(s, pos, isOut) == 2*out.getCount && writtenPlan(getSlot(s, pos, 4)), s"idle bench holds ${invCount(s, pos, isOut)} outputs and plan ${show(getSlot(s, pos, 4))}")
            }
        },

        scenario("devices: Auto Crafting Bench alternates between two plans, stops when ingredients run out and resumes when they return") { s =>
            withRecipes(s, 2) { rs =>
                val (inA, outA) = rs(0); val (inB, outB) = rs(1)
                val pos = s.at(0, 0, 0)
                placeOnFloor(s, Crafter, pos)
                setSlot(s, pos, 0, planFor(inA, outA))
                setSlot(s, pos, 1, planFor(inB, outB))
                setSlot(s, pos, 9, times(inA, 2))
                setSlot(s, pos, 10, times(inB, 2))
                def craftsA = invCount(s, pos, like(outA))/outA.getCount
                def craftsB = invCount(s, pos, like(outB))/outB.getCount
                whileCharged(s, pos, 700, s"two crafts to finish (A $craftsA, B $craftsB)")(craftsA+craftsB >= 2)
                s.check(s.sync(craftsA == 1 && craftsB == 1), s"after two crafts the bench made A x$craftsA and B x$craftsB; it should switch plan after every craft")
                whileCharged(s, pos, 900, s"all four crafts to finish (A $craftsA, B $craftsB)")(craftsA == 2 && craftsB == 2)
                s.check(invCount(s, pos, like(inA)) == 0 && invCount(s, pos, like(inB)) == 0, s"inputs left: ${invCount(s, pos, like(inA))} A, ${invCount(s, pos, like(inB))} B")
                for _ <- 1 to 6 do { charge(s, pos); s.ticks(10) }
                val idle = s.sync { val t = crafter(s, pos); (t.isWorking, t.workRemaining) }
                s.check(idle == (false, 0), s"with nothing to craft the bench reports (working, remaining) = $idle")
                s.check(s.sync(craftsA == 2 && craftsB == 2), s"output changed while idle: A x$craftsA, B x$craftsB")
                setSlot(s, pos, 9, times(inB, 1))
                whileCharged(s, pos, 500, s"the bench to resume with plan B when its ingredient returned (B x$craftsB)")(craftsB == 3)
                s.check(s.sync(craftsA == 2), s"plan A produced output without ingredients: A x$craftsA")
            }
        },

        scenario("devices: Auto Crafting Bench with no room for the result waits without consuming, then crafts when a slot is freed") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val isIn = like(in); val isOut = like(out)
                val pos = s.at(0, 0, 0)
                placeOnFloor(s, Crafter, pos)
                setSlot(s, pos, 0, planFor(in, out))
                setSlot(s, pos, 9, times(in, 2))
                for slot <- 10 until 27 do setSlot(s, pos, slot, new ItemStack(Blocks.BEDROCK, 64))
                for _ <- 1 to 8 do { charge(s, pos); s.ticks(20) }
                s.check(invCount(s, pos, isIn) == 2 && invCount(s, pos, isOut) == 0, s"a full bench holds ${invCount(s, pos, isIn)} in / ${invCount(s, pos, isOut)} out after 160 powered ticks, expected 2 / 0")
                s.check(!crafter(s, pos).isWorking, "a bench with no room for the result reports itself working")
                s.open(pos, EnumFacing.NORTH)
                s.shiftClick(26)
                s.check(s.slot(26).isEmpty, s"shift-clicking a storage stack out left ${show(s.slot(26))}")
                s.close()
                whileCharged(s, pos, 900, s"both crafts once a slot was free (${invCount(s, pos, isIn)} in, ${invCount(s, pos, isOut)} out)") {
                    invCount(s, pos, isIn) == 0 && invCount(s, pos, isOut) == 2*out.getCount
                }
                s.check(invCount(s, pos, isBlock(Blocks.BEDROCK)) == 16*64, s"filler stacks changed: ${invCount(s, pos, isBlock(Blocks.BEDROCK))} left of ${16*64}")
            }
        },

        scenario("devices: hoppers feed and drain only the Auto Crafting Bench's storage, never its plans") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val isIn = like(in); val isOut = like(out)
                val pos = s.at(0, 2, 0); val top = s.at(0, 3, 0); val bottom = s.at(0, 1, 0); val chest = s.at(0, 0, 0); val lock = s.at(1, 1, 0)
                val down = Blocks.HOPPER.getDefaultState.withProperty(BlockHopper.FACING, EnumFacing.DOWN)
                s.set(chest, Blocks.CHEST)
                // Clicking a hopper would open it, so the bench goes on a brick that is then swapped for the hopper.
                s.set(bottom, Blocks.STONEBRICK)
                placeFacing(s, Crafter, pos, EnumFacing.UP, keepSupport = true)
                s.set(bottom, down)
                s.set(top, down)
                setSlot(s, pos, 0, planFor(in, out))
                // Unpowered: everything fed in from above falls through storage into the chest.
                setSlot(s, top, 0, planFor(in, out))
                setSlot(s, top, 1, times(in, 4))
                s.eventually(700, s"hopper-fed items to pass through the bench into the chest (top ${invCount(s, top, _ => true)}, bench storage ${invCount(s, pos, _ => true, storage)}, chest ${invCount(s, chest, _ => true)})") {
                    invCount(s, top, _ => true) == 0 && invCount(s, pos, _ => true, storage) == 0 && invCount(s, bottom, _ => true) == 0
                }
                s.check(invCount(s, pos, writtenPlan, 0 until 9) == 1 && writtenPlan(getSlot(s, pos, 0)),
                    s"plan slots after hopper traffic: ${(0 until 9).map(getSlot(s, pos, _)).map(show)}; the hopper must neither add to nor take from them")
                s.check(invCount(s, chest, isIn) == 4 && invCount(s, chest, writtenPlan) == 1, s"the chest received ${invCount(s, chest, isIn)} of 4 inputs and ${invCount(s, chest, writtenPlan)} of 1 plan")
                // Powered, with the lower hopper locked while the bench works.
                s.redstoneBlock(lock)
                setSlot(s, top, 0, times(in, 3))
                whileCharged(s, pos, 1200, s"three hopper-fed inputs to be crafted (top ${invCount(s, top, isIn)}, bench ${invCount(s, pos, isIn)} in / ${invCount(s, pos, isOut)} out)") {
                    invCount(s, top, isIn) == 0 && invCount(s, pos, isIn) == 0 && invCount(s, pos, isOut, storage) == 3*out.getCount
                }
                s.redstoneBlock(lock, false)
                s.eventually(60+out.getCount*3*20, s"the outputs to be pulled into the chest (chest ${invCount(s, chest, isOut)}, bench ${invCount(s, pos, isOut)})") {
                    invCount(s, chest, isOut) == 3*out.getCount && invCount(s, pos, _ => true, storage) == 0
                }
                s.check(writtenPlan(getSlot(s, pos, 0)) && invCount(s, chest, writtenPlan) == 1, "the active plan left its slot")
                s.check(invCount(s, chest, isIn) == 4, s"chest input count changed to ${invCount(s, chest, isIn)}")
            }
        },

        scenario("devices: Auto Crafting Bench plan slots take one written plan each, and the bench turns with the player and the screwdriver") { s =>
            withRecipes(s, 1) { rs =>
                val (in, out) = rs.head
                val pos = s.at(0, 0, 0)
                placeOnFloor(s, Crafter, pos)
                s.open(pos, EnumFacing.NORTH)
                stash(s, { val p = planFor(in, out); p.setCount(3); p })
                s.shiftClick(s.playerSlot(writtenPlan))
                val plans = (0 until 9).map(i => s.slot(i).getCount)
                s.check(plans.sum+s.count(writtenPlan)+invCount(s, pos, writtenPlan, storage) == 3, s"3 plans became ${plans.sum} in plan slots, ${invCount(s, pos, writtenPlan, storage)} in storage, ${s.count(writtenPlan)} with the player")
                s.check(plans.forall(_ <= 1), s"plan slots hold stacks $plans after shift-clicking 3 identical plans; the reference plan slot holds one plan")
                stash(s, new ItemStack(ProjectRedExpansion.itemPlan))
                s.click(s.playerSlot(blankPlan))
                s.click(8)
                s.check(blankPlan(s.cursor) && !blankPlan(s.slot(8)), s"a blank plan could be clicked into a plan slot (slot ${show(s.slot(8))}, cursor ${show(s.cursor)})")
                putCursorAway(s)
                stash(s, new ItemStack(Items.STICK, 5))
                s.click(s.playerSlot(is(Items.STICK)))
                s.click(7)
                s.check(is(Items.STICK)(s.cursor) && s.slot(7).getItem != Items.STICK, s"sticks could be clicked into a plan slot (slot ${show(s.slot(7))})")
                s.click(18)
                s.check(is(Items.STICK)(s.slot(18)) && s.slot(18).getCount == 5, s"sticks clicked into storage slot 18 gave ${show(s.slot(18))}")
                s.close()
                s.sync(s.world.destroyBlock(pos, false))
                s.clearDrops()
            }

            // Placement: the reference picks the rotation from the player's horizontal facing only.
            val spot = s.at(0, 0, 6)
            val seen = for dir <- EnumFacing.HORIZONTALS.toSeq yield {
                s.teleport(spot.getX+.5-dir.getXOffset*2, spot.getY.toDouble, spot.getZ+.5-dir.getZOffset*2, dir.getHorizontalAngle, 30)
                placeOnFloor(s, Crafter, spot)
                val onFloor = rotationOf(s, spot)
                s.air(spot)
                val wall = spot.offset(dir)
                s.set(wall, Blocks.STONEBRICK)
                val result = s.place(machine(Crafter), wall, dir.getOpposite)
                s.must(metaAt(s, spot) == Crafter, s"could not place the bench against a wall while facing $dir (result $result)")
                val onWall = rotationOf(s, spot)
                s.check(onWall == onFloor, s"facing $dir: bench placed on the floor has rotation $onFloor, placed against the wall in front it has $onWall; both should follow the player's facing")
                s.air(spot); s.air(wall)
                onFloor
            }
            s.check(seen.distinct.size == 4, s"placing the bench while facing south, west, north, east gave rotations $seen; expected four different ones")

            s.home()
            placeOnFloor(s, Crafter, spot)
            val start = rotationOf(s, spot)
            s.hold(new ItemStack(ProjectRedCore.itemScrewdriver))
            for n <- 1 to 4 do {
                s.use(spot, EnumFacing.UP)
                s.check(rotationOf(s, spot) == (start+n)%4, s"screwdriver click $n gave rotation ${rotationOf(s, spot)}, expected ${(start+n)%4}")
                if n == 2 then clientEventually(s, 60, "the client to show the bench's new rotation") { mc =>
                    clientTile(mc, spot) match { case t:TileAutoCrafter => t.rotation == (start+2)%4; case _ => false }
                }
            }
            s.check(!s.containerOpen, "the screwdriver opened the Auto Crafting Bench GUI instead of only rotating it")
        }
    )
}
