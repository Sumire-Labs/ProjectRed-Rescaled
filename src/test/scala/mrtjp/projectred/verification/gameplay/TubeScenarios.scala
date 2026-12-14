package mrtjp.projectred.verification.gameplay

import codechicken.multipart.TileMultipart
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.expansion.{TActiveDevice, TileItemImporter}
import mrtjp.projectred.transportation.PipeDefs
import mrtjp.projectred.transportation.pneumatics.part.PneumaticTubePart
import net.minecraft.block.{Block, BlockHorizontal, BlockRedstoneRepeater}
import net.minecraft.init.{Blocks, Enchantments, Items}
import net.minecraft.inventory.IInventory
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.{EnumActionResult, EnumFacing, ResourceLocation}
import net.minecraft.util.math.BlockPos
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.items.CapabilityItemHandler.ITEM_HANDLER_CAPABILITY
import scala.collection.mutable.ArrayBuffer

/**
  * Item transport as players build it: a Transposer (Item Importer) pulsed by redstone, a run of
  * Pneumatic Tubes and something to receive the items.
  *
  * Facts these scenarios rely on, taken from the 1.21.1 reference and `docs/LEGACY_SAVE_MIGRATION.md`:
  *  - a Transposer takes one item per pulse through an item handler (chests, hoppers, drawers) and a
  *    whole stack from a sided inventory (shulker boxes, furnaces);
  *  - a tube only accepts an item when some ordinary destination can take it, so nothing ever leaves
  *    an open tube end: the item waits in the Transposer instead;
  *  - devices export to a tube or into the air, never straight into a neighbouring inventory;
  *  - a payload crosses one tube in about 22 ticks (speed 12 on a 0..255 scale).
  */
object TubeScenarios extends ScenarioSuite {
    private val Transposer = 1
    private val Breaker = 0
    private val Deployer = 2
    private val LegacyFilteredImporter = 3
    private val TicksPerTube = 22

    private def tubeItem:ItemStack = PipeDefs.PNEUMATICTUBE.makeStack
    private def tubes(n:Int):ItemStack = { val stack = tubeItem; stack.setCount(n); stack }
    private def name(item:Item):String = String.valueOf(item.getRegistryName)
    private def describe(stacks:Seq[ItemStack]):String =
        if stacks.isEmpty then "nothing" else stacks.map(st => s"${st.getCount}x${name(st.getItem)}${if st.hasTagCompound then st.getTagCompound.toString else ""}").mkString("[", ", ", "]")
    private def count(stacks:Seq[ItemStack], item:Item):Int = stacks.filter(_.getItem == item).map(_.getCount).sum

    // ---- inspection --------------------------------------------------------------------------

    private def tubeAt(s:Scene, pos:BlockPos):Option[PneumaticTubePart] = s.sync {
        s.world.getTileEntity(pos) match {
            case tile:TileMultipart => tile.partList.collectFirst { case tube:PneumaticTubePart => tube }
            case _ => None
        }
    }
    private def cargo(s:Scene, pos:BlockPos):Seq[ItemStack] = s.sync {
        tubeAt(s, pos).toSeq.flatMap(_.getPneumaticTransport.getPayloads.map(_.getItemStack.copy()))
    }
    private def inTubes(s:Scene, positions:Seq[BlockPos]):Seq[ItemStack] = s.sync(positions.flatMap(cargo(s, _)))
    private def connects(s:Scene, pos:BlockPos, side:EnumFacing):Boolean = s.sync(tubeAt(s, pos).exists(_.maskConnects(side.getIndex)))

    /** What a container holds. Vanilla tiles are read slot by slot, anything else through its item handler. */
    private def stacksIn(s:Scene, pos:BlockPos):Seq[ItemStack] = s.sync {
        def slots(inv:IInventory) = (0 until inv.getSizeInventory).map(inv.getStackInSlot)
        val found = s.world.getTileEntity(pos) match {
            case null => Nil
            case inv:IInventory if inv.getClass.getName.startsWith("net.minecraft.") => slots(inv)
            case tile =>
                val faces = Seq(EnumFacing.UP, null) ++ EnumFacing.VALUES.toSeq.filter(_ != EnumFacing.UP)
                faces.iterator.map(face => tile.getCapability(ITEM_HANDLER_CAPABILITY, face)).find(_ != null) match {
                    case Some(handler) => (0 until handler.getSlots).map(handler.getStackInSlot)
                    case None => tile match {
                        case inv:IInventory => slots(inv)
                        case _ => Nil
                    }
                }
        }
        found.filterNot(_.isEmpty).map(_.copy())
    }
    private def countIn(s:Scene, pos:BlockPos, item:Item):Int = count(stacksIn(s, pos), item)

    /** Items waiting inside a Transposer, Block Breaker or Deployer queue. */
    private def buffered(s:Scene, pos:BlockPos):Seq[ItemStack] = s.sync {
        s.world.getTileEntity(pos) match {
            case device:TActiveDevice =>
                val tag = new NBTTagCompound
                device.itemStorage.save(tag)
                val list = tag.getTagList("itemFlow", 10)
                (0 until list.tagCount).map(list.getCompoundTagAt).map { entry =>
                    val stack = new ItemStack(entry.getCompoundTag("Item"))
                    if entry.hasKey("stack_count", 99) then stack.setCount(entry.getInteger("stack_count"))
                    stack
                }.filterNot(_.isEmpty)
            case _ => Nil
        }
    }

    /** Every place an item of this build can be, for "nothing was lost or duplicated" checks. */
    private final class Rig(s:Scene, inventories:Seq[BlockPos], devices:Seq[BlockPos], tubePositions:Seq[BlockPos]) {
        def stored(item:Item):Int = s.sync(inventories.map(countIn(s, _, item)).sum)
        def flying(item:Item):Int = s.sync(count(inTubes(s, tubePositions), item))
        def queued(item:Item):Int = s.sync(devices.map(d => count(buffered(s, d), item)).sum)
        def idle:Boolean = s.sync(inTubes(s, tubePositions).isEmpty)
        def total(item:Item):Int = s.sync(stored(item)+flying(item)+queued(item)+s.dropCount(item)+s.count(item))
        def where(item:Item):String = s.sync {
            s"${stored(item)} in inventories, ${flying(item)} in tubes, ${queued(item)} in device queues, ${s.dropCount(item)} on the ground, ${s.count(item)} on the player"
        }
        def conserved(item:Item, expected:Int, when:String):Boolean =
            s.check(total(item) == expected, s"$when: expected $expected ${name(item)} to exist in total, found ${where(item)}")
    }

    // ---- building ----------------------------------------------------------------------------

    /** A container fixture with the given stacks in its first slots. */
    private def box(s:Scene, pos:BlockPos, block:Block, contents:ItemStack*):Unit = {
        s.set(pos, block)
        s.sync {
            s.world.getTileEntity(pos) match {
                case inv:IInventory => for (stack, slot) <- contents.zipWithIndex do inv.setInventorySlotContents(slot, stack.copy())
                case other => s.fail(s"harness: ${block.getRegistryName} at ${s.rel(pos)} has no inventory tile ($other)")
            }
        }
    }
    private def chest(s:Scene, pos:BlockPos, contents:ItemStack*):Unit = box(s, pos, Blocks.CHEST, contents*)
    private def setSlot(s:Scene, pos:BlockPos, slot:Int, stack:ItemStack):Unit =
        s.sync(s.world.getTileEntity(pos).asInstanceOf[IInventory].setInventorySlotContents(slot, stack.copy()))
    /** Makes a vanilla container full, replacing whatever it held. */
    private def fill(s:Scene, pos:BlockPos, filler:ItemStack = new ItemStack(Blocks.STONE, 64)):Unit = s.sync {
        val inv = s.world.getTileEntity(pos).asInstanceOf[IInventory]
        for slot <- 0 until inv.getSizeInventory do inv.setInventorySlotContents(slot, filler.copy())
    }

    /**
      * Places one tube from the item: against the previous tube of the run when it is adjacent, else on
      * the block below, else sneaking against any neighbour. Falls back to adding the part directly
      * (after recording the failure) so the rest of the scenario still runs.
      */
    private def placeTube(s:Scene, pos:BlockPos, previous:Option[BlockPos] = None):Boolean = {
        val anchors = s.sync {
            (previous.toSeq.filter(p => EnumFacing.VALUES.exists(f => p.offset(f) == pos)) ++ Seq(pos.down()) ++ EnumFacing.VALUES.toSeq.map(pos.offset))
                .filter(p => !s.world.isAirBlock(p))
        }
        val result = anchors.headOption.map { anchor =>
            val face = EnumFacing.VALUES.find(f => anchor.offset(f) == pos).get
            s.place(tubeItem, anchor, face, sneak = true)
        }
        val placed = tubeAt(s, pos).isDefined
        if !placed then {
            s.check(false, s"could not place a pneumatic tube at ${s.rel(pos)} against ${anchors.headOption.map(s.rel).getOrElse("nothing (no neighbour to click)")} (result ${result.orNull})")
            s.sync {
                val part = new PneumaticTubePart
                part.preparePlacement(0, PipeDefs.PNEUMATICTUBE.meta)
                TileMultipart.addPart(s.world, pos, part)
            }
        }
        placed
    }
    private def lay(s:Scene, positions:Seq[BlockPos]):Unit = {
        var previous = Option.empty[BlockPos]
        for pos <- positions do { placeTube(s, pos, previous); previous = Some(pos) }
        s.ticks(2)
    }

    /**
      * Places an Expansion device from its item so that its `side` (the tube/output face) points at
      * `out`. Devices take the face of the block the player clicks, so the click goes on whatever
      * stands in that direction; a stone block is lent for the click when there is nothing yet.
      */
    private def device(s:Scene, meta:Int, pos:BlockPos, out:EnumFacing):Unit = {
        val support = pos.offset(out)
        val lent = s.isAir(support)
        if lent then s.set(support, Blocks.STONE)
        val result = s.place(new ItemStack(ProjectRedExpansion.machine2, 1, meta), support, out.getOpposite, sneak = true)
        if lent then s.air(support)
        val side = s.sync(s.world.getTileEntity(pos) match { case d:TActiveDevice => d.side; case _ => -1 })
        if side < 0 then {
            s.check(false, s"placing device item meta $meta against ${s.rel(support)} left ${s.block(pos).getRegistryName} at ${s.rel(pos)} (result $result)")
            s.set(pos, ProjectRedExpansion.machine2.getStateFromMeta(meta))
        }
        if side != out.getIndex then {
            if side >= 0 then s.check(false, s"device meta $meta placed by clicking the ${out.getOpposite} face of the block to its $out has side $side, expected ${out.getIndex} (output towards the clicked block)")
            s.sync {
                s.world.getTileEntity(pos) match {
                    case d:TActiveDevice =>
                        d.setSide(out.getIndex)
                        s.world.notifyNeighborsOfStateChange(pos, ProjectRedExpansion.machine2, false)
                    case other => s.fail(s"harness: no device tile at ${s.rel(pos)}: $other")
                }
            }
        }
    }

    /** Source container, Transposer and tubes in a row running east; the caller decides what stands at `end`. */
    private case class Line(source:BlockPos, importer:BlockPos, tubes:Seq[BlockPos], end:BlockPos) {
        /** Where a redstone block is put to pulse the Transposer. */
        def power:BlockPos = importer.up()
    }
    private def line(s:Scene, start:BlockPos, length:Int, sourceBlock:Block, contents:ItemStack*):Line = {
        val built = Line(start, start.east(), (2 to length+1).map(start.east(_)), start.east(length+2))
        box(s, built.source, sourceBlock, contents*)
        device(s, Transposer, built.importer, EnumFacing.EAST)
        lay(s, built.tubes)
        built
    }

    // ---- redstone ----------------------------------------------------------------------------

    /** One redstone pulse long enough to register and followed by enough quiet for the device to reset. */
    private def pulse(s:Scene, powerPositions:BlockPos*):Unit = {
        powerPositions.foreach(p => s.redstoneBlock(p))
        s.ticks(3)
        powerPositions.foreach(p => s.redstoneBlock(p, false))
        s.ticks(8)
    }
    private def pulseLever(s:Scene, lever:BlockPos):Unit = {
        s.setLever(lever, true); s.ticks(3)
        s.setLever(lever, false); s.ticks(8)
    }
    private def repeater(s:Scene, pos:BlockPos, inputFrom:EnumFacing, delay:Int):Unit =
        s.set(pos, Blocks.UNPOWERED_REPEATER.getDefaultState
            .withProperty(BlockHorizontal.FACING, inputFrom)
            .withProperty(BlockRedstoneRepeater.DELAY, Integer.valueOf(delay)))

    private def poll(s:Scene, max:Int)(done: => Boolean):Boolean = {
        val end = s.elapsed+max
        var ok = done
        while !ok && s.elapsed < end do { s.ticks(1); ok = done }
        ok
    }

    // ---- persistence and client ----------------------------------------------------------------

    /** Saves the tile at `pos` to NBT and puts back a tile created from that NBT, as a chunk reload does. */
    private def reloadTile(s:Scene, pos:BlockPos):Unit = s.sync {
        val world = s.world
        val old = world.getTileEntity(pos)
        if old == null then s.fail(s"harness: no tile to reload at ${s.rel(pos)}")
        val tag = old.writeToNBT(new NBTTagCompound)
        world.removeTileEntity(pos)
        val fresh = TileEntity.create(world, tag)
        if fresh == null then s.fail(s"harness: could not recreate a tile from ${tag.getString("id")}")
        world.setTileEntity(pos, fresh)
    }

    /** Travelling items the client-side tube parts know about, i.e. what the renderer would draw. */
    private def clientCargo(s:Scene, positions:Seq[BlockPos]):Seq[ItemStack] = s.client { mc =>
        positions.flatMap { pos =>
            mc.world.getTileEntity(pos) match {
                case tile:TileMultipart => tile.partList.collect { case tube:PneumaticTubePart => tube }
                    .flatMap(_.getPneumaticTransport.getPayloads.map(_.getItemStack.copy()))
                case _ => Nil
            }
        }
    }

    // ---- pack inventories ----------------------------------------------------------------------

    /**
      * Tube in through the top of another mod's inventory, Transposer out through its bottom.
      * `strict` inventories are plain storage and must take and return everything; for the others only
      * conservation is asserted and what happened is noted.
      */
    private def packInventory(label:String, id:String, meta:Int, strict:Boolean):Scenario =
        scenario(s"tubes: $label is filled by a tube from above and emptied by a transposer below") { s =>
            val block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id))
            if block == null || block == Blocks.AIR then s.note(s"skipped: $id not installed")
            else {
                val iron = Items.IRON_INGOT
                val target = s.at(0, 2, 0)
                // Placed from the item as it appears in the creative list: several mods (Thermal's
                // strongbox, Mekanism's bin) only size or configure their tile from the item's NBT.
                val item = Item.getItemFromBlock(block)
                val listed = s.sync {
                    val all = net.minecraft.util.NonNullList.create[ItemStack]()
                    try item.getSubItems(net.minecraft.creativetab.CreativeTabs.SEARCH, all) catch { case _:Throwable => }
                    val matching = (0 until all.size).map(all.get).filter(st => st.getItem == item)
                    matching.find(_.getMetadata == meta).orElse(if meta == 0 then matching.headOption else None).map(_.copy())
                }
                val support = target.down()
                s.set(support, Blocks.STONE)
                val placing = s.place(listed.getOrElse(new ItemStack(item, 1, meta)), support, EnumFacing.UP)
                if s.block(target) != block then {
                    s.note(s"$id could not be placed from its item (result $placing, ${s.block(target).getRegistryName} there); fell back to setting the block state")
                    s.set(target, block.getStateFromMeta(meta))
                }
                s.air(support)
                s.ticks(2)
                if s.tileOpt(target).isEmpty then s.note(s"skipped: $id meta $meta has no tile entity here")
                else {
                    // in: chest - transposer - two tubes, the second one sitting on top of the block
                    val source = s.at(-3, 3, 0); val feeder = s.at(-2, 3, 0)
                    val inTubesAt = Seq(s.at(-1, 3, 0), s.at(0, 3, 0))
                    chest(s, source, new ItemStack(iron, 5))
                    device(s, Transposer, feeder, EnumFacing.EAST)
                    lay(s, inTubesAt)
                    // out: transposer under the block pointing down - tube - tube - chest
                    val drain = s.at(0, 1, 0); val outTubesAt = Seq(s.at(0, 0, 0), s.at(1, 0, 0)); val sink = s.at(2, 0, 0)
                    device(s, Transposer, drain, EnumFacing.DOWN)
                    lay(s, outTubesAt)
                    chest(s, sink)
                    s.ticks(2)
                    val rig = new Rig(s, Seq(source, target, sink), Seq(feeder, drain), inTubesAt ++ outTubesAt)
                    val connected = connects(s, inTubesAt.last, EnumFacing.DOWN)
                    if strict then s.check(connected, s"tube above $label did not connect to its top face")
                    else s.note(s"tube above $label connects to its top face: $connected")

                    for _ <- 1 to 5 do pulse(s, feeder.up())
                    s.eventually(400, s"the feeding tubes above $label to empty")(rig.idle)
                    s.ticks(20)
                    val delivered = countIn(s, target, iron)
                    if strict then s.check(delivered == 5, s"$label received $delivered of 5 iron ingots: ${rig.where(iron)}; it holds ${describe(stacksIn(s, target))}")
                    else s.note(s"$label received $delivered of 5 iron ingots (${rig.where(iron)})")
                    rig.conserved(iron, 5, s"after feeding $label")

                    for _ <- 1 to 5 do pulse(s, s.at(1, 1, 0))
                    s.eventually(400, s"the tubes below $label to empty")(rig.idle)
                    s.ticks(20)
                    val returned = countIn(s, sink, iron)
                    if strict then s.check(returned == delivered, s"transposer under $label moved $returned of $delivered iron ingots on to the chest: ${rig.where(iron)}")
                    else s.note(s"transposer under $label moved $returned of $delivered iron ingots on (${rig.where(iron)})")
                    rig.conserved(iron, 5, s"after emptying $label")
                    s.check(s.drops.isEmpty, s"items were spilled around $label: ${describe(s.drops)}")
                }
            }
        }

    val scenarios:Seq[Scenario] = Seq(
        scenario("tubes: lever-pulsed transposer sends enchanted, renamed and damaged items round corners and up risers into a chest") { s =>
            val source = s.at(-5, 0, 0); val importer = s.at(-4, 0, 0); val lever = s.at(-4, 0, 1); val dest = s.at(1, 0, 2)
            val sword = new ItemStack(Items.DIAMOND_SWORD); sword.addEnchantment(Enchantments.SHARPNESS, 3)
            val pick = new ItemStack(Items.IRON_PICKAXE, 1, 37); pick.setStackDisplayName("Old Faithful")
            val gold = new ItemStack(Items.GOLD_INGOT, 2); gold.setStackDisplayName("Lucky")
            chest(s, source, sword, pick, gold)
            chest(s, dest)
            // east along the floor, up two, east, south, back down to the floor
            val path = Seq(s.at(-3, 0, 0), s.at(-2, 0, 0), s.at(-2, 1, 0), s.at(-2, 2, 0), s.at(-1, 2, 0), s.at(0, 2, 0),
                s.at(0, 2, 1), s.at(0, 2, 2), s.at(0, 1, 2), s.at(0, 0, 2))
            lay(s, path)
            // the player clicks the first tube with the transposer, which makes that tube its output
            device(s, Transposer, importer, EnumFacing.EAST)
            s.lever(lever)
            s.ticks(3)
            val sent = stacksIn(s, source)
            val rig = new Rig(s, Seq(source, dest), Seq(importer), path)
            s.check(connects(s, path.head, EnumFacing.WEST), "first tube did not connect to the transposer placed against it")
            s.check(connects(s, path.last, EnumFacing.EAST), "last tube did not connect to the destination chest")
            s.check(connects(s, path(2), EnumFacing.DOWN) && connects(s, path(2), EnumFacing.UP), "riser tube is not connected both down and up")
            s.check(!connects(s, path(1), EnumFacing.EAST), "corner tube shows a connection into thin air")

            for _ <- 1 to 4 do pulseLever(s, lever)
            s.check(stacksIn(s, source).isEmpty, s"four pulses left ${describe(stacksIn(s, source))} in the source chest (one item per pulse expected)")
            s.screenshot("in-flight")
            s.eventually(path.size*TicksPerTube*3+200, "all four items to arrive")(stacksIn(s, dest).map(_.getCount).sum == 4 && rig.idle)
            val arrived = stacksIn(s, dest)
            for original <- sent.take(2) do
                s.check(arrived.exists(ItemStack.areItemStacksEqual(_, original)), s"${describe(Seq(original))} did not arrive intact; chest holds ${describe(arrived)}")
            val luckies = arrived.filter(a => a.getItem == Items.GOLD_INGOT && ItemStack.areItemStackTagsEqual(a, sent.last))
            s.check(luckies.map(_.getCount).sum == 2, s"expected 2 renamed gold ingots, chest holds ${describe(arrived)}")
            s.check(arrived.map(_.getCount).sum == 4, s"chest holds ${arrived.map(_.getCount).sum} items, expected 4: ${describe(arrived)}")
            s.check(s.drops.isEmpty, s"items fell out along the way: ${describe(s.drops)}")
            s.check(buffered(s, importer).isEmpty, s"transposer kept ${describe(buffered(s, importer))}")
            rig.conserved(Items.GOLD_INGOT, 2, "after delivery")
            rig.conserved(Items.DIAMOND_SWORD, 1, "after delivery")
        },

        scenario("tubes: survival placement on floor, wall, tube end and tube top uses up tubes; refused spots use none; breaking returns them") { s =>
            for y <- 0 to 1 do s.set(s.at(0, y, 0), Blocks.STONEBRICK)
            s.set(s.at(1, 1, 0), Blocks.STONE)
            s.survival()
            s.hold(tubes(6))
            def step(what:String, target:BlockPos, clicked:BlockPos, face:EnumFacing, left:Int):Unit = {
                val result = s.use(clicked, face)
                s.check(result == EnumActionResult.SUCCESS && tubeAt(s, target).isDefined, s"placing a tube $what failed (result $result, ${s.block(target).getRegistryName} at ${s.rel(target)})")
                s.check(s.held.getCount == left, s"after placing a tube $what the player holds ${s.held.getCount} tubes, expected $left")
            }
            step("on the floor", s.at(-3, 0, 0), s.at(-3, -1, 0), EnumFacing.UP, 5)
            step("on the side of a wall, one block up", s.at(-1, 1, 0), s.at(0, 1, 0), EnumFacing.WEST, 4)
            step("on the open end of that tube, in mid-air", s.at(-2, 1, 0), s.at(-1, 1, 0), EnumFacing.WEST, 3)
            step("on top of a tube", s.at(-2, 2, 0), s.at(-2, 1, 0), EnumFacing.UP, 2)
            s.ticks(2)
            s.check(connects(s, s.at(-1, 1, 0), EnumFacing.WEST) && connects(s, s.at(-2, 1, 0), EnumFacing.EAST), "two tubes placed end to end did not join")
            s.check(connects(s, s.at(-2, 1, 0), EnumFacing.UP) && connects(s, s.at(-2, 2, 0), EnumFacing.DOWN), "a tube placed on top of another did not join it")
            s.check(!connects(s, s.at(-1, 1, 0), EnumFacing.EAST), "tube claims a connection to the plain stone wall it was placed on")

            val blocked = s.use(s.at(0, 1, 0), EnumFacing.EAST)
            s.check(blocked != EnumActionResult.SUCCESS && s.block(s.at(1, 1, 0)) == Blocks.STONE, s"placing a tube into a space taken by stone reported $blocked")
            val doubled = s.use(s.at(-3, -1, 0), EnumFacing.UP)
            s.check(doubled != EnumActionResult.SUCCESS, s"placing a second tube into the same block reported $doubled")
            s.check(s.held.getCount == 2, s"refused placements changed the stack to ${s.held.getCount}, expected 2")

            s.check(s.breakFromAbove(s.at(-3, 0, 0)), "breaking the floor tube reported failure")
            s.check(s.breakFromAbove(s.at(-2, 2, 0)), "breaking the top tube reported failure")
            s.ticks(3)
            s.check(s.isAir(s.at(-3, 0, 0)) && s.isAir(s.at(-2, 2, 0)), "broken tubes left something behind")
            s.check(s.dropCount(tubeItem.getItem) == 2, s"breaking two tubes in survival dropped ${describe(s.drops)}, expected 2 tubes")
            s.check(s.drops.forall(d => d.getItem != tubeItem.getItem || d.getItemDamage == tubeItem.getItemDamage), s"dropped tube has the wrong metadata: ${describe(s.drops)}")
            s.check(!connects(s, s.at(-2, 1, 0), EnumFacing.UP), "tube kept its upward connection after the tube above was broken")
        },

        scenario("tubes: breaking a tube with a stack inside drops the stack and the tube; a replaced tube carries on") { s =>
            val iron = Items.IRON_INGOT
            val l = line(s, s.at(-5, 0, 0), 6, Blocks.WHITE_SHULKER_BOX, new ItemStack(iron, 64))
            chest(s, l.end)
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            val cut = l.tubes(3)
            s.survival()
            s.hold(ItemStack.EMPTY)
            pulse(s, l.power)
            val sent = 64-countIn(s, l.source, iron)
            s.must(sent > 0, "one pulse took nothing out of the shulker box")
            s.check(sent == 64, s"a pulse took $sent items from a sided inventory, expected the whole stack of 64")
            s.await(400, "the stack to reach the fourth tube")(cargo(s, cut).nonEmpty)
            s.check(s.breakFromAbove(cut), "breaking the tube reported failure")
            s.ticks(3)
            s.check(tubeAt(s, cut).isEmpty && s.isAir(cut), "the broken tube is still there")
            s.check(s.dropCount(iron) == sent, s"breaking the tube that held $sent iron ingots dropped ${s.dropCount(iron)}: ${rig.where(iron)}")
            s.check(s.dropCount(tubeItem.getItem) == 1, s"breaking a tube in survival dropped ${s.dropCount(tubeItem.getItem)} tube items")
            s.ticks(60)
            rig.conserved(iron, 64, "a while after the tube was broken")
            s.check(countIn(s, l.end, iron) == 0, "cargo arrived although the line was cut before it")
            s.check(!connects(s, l.tubes(2), EnumFacing.EAST) && !connects(s, l.tubes(4), EnumFacing.WEST), "neighbouring tubes still show a connection into the gap")

            s.creative(); s.clearDrops()
            placeTube(s, cut, Some(l.tubes(2)))
            s.ticks(3)
            s.check(connects(s, cut, EnumFacing.WEST) && connects(s, cut, EnumFacing.EAST), "the replacement tube did not join both neighbours")
            setSlot(s, l.source, 0, new ItemStack(Items.GOLD_INGOT, 16))
            pulse(s, l.power)
            s.eventually(6*TicksPerTube*3+100, "16 gold ingots to arrive through the repaired line")(countIn(s, l.end, Items.GOLD_INGOT) == 16)
            s.check(s.drops.isEmpty, s"the repaired line spilled ${describe(s.drops)}")
        },

        scenario("tubes: a T-junction alternates between two equally distant chests and uses the other one when one is full") { s =>
            val iron = Items.IRON_INGOT
            val source = s.at(-4, 0, 0); val importer = s.at(-3, 0, 0)
            val junction = s.at(-1, 0, 0)
            val network = Seq(s.at(-2, 0, 0), junction, s.at(-1, 0, -1), s.at(-1, 0, 1))
            val north = s.at(-1, 0, -2); val south = s.at(-1, 0, 2)
            chest(s, source, new ItemStack(iron, 6)); chest(s, north); chest(s, south)
            device(s, Transposer, importer, EnumFacing.EAST)
            lay(s, network)
            val rig = new Rig(s, Seq(source, north, south), Seq(importer), network)
            s.check(Seq(EnumFacing.WEST, EnumFacing.NORTH, EnumFacing.SOUTH).forall(connects(s, junction, _)) && !connects(s, junction, EnumFacing.EAST),
                "junction tube is not connected west, north and south only")
            for _ <- 1 to 6 do pulse(s, importer.up())
            s.eventually(500, "six ingots to arrive")(countIn(s, north, iron)+countIn(s, south, iron) == 6 && rig.idle)
            s.check(countIn(s, north, iron) == 3 && countIn(s, south, iron) == 3,
                s"six single items split ${countIn(s, north, iron)} north / ${countIn(s, south, iron)} south, expected 3/3 (round-robin between equal exits)")
            rig.conserved(iron, 6, "after the split")
            s.screenshot()

            fill(s, north)
            setSlot(s, source, 0, new ItemStack(iron, 4))
            for _ <- 1 to 4 do pulse(s, importer.up())
            s.eventually(400, "four more ingots to arrive in the south chest")(countIn(s, south, iron) == 7 && rig.idle)
            s.check(countIn(s, north, iron) == 0 && countIn(s, south, iron) == 7,
                s"with the north chest full, expected all 4 new ingots in the south chest (7 there); north has ${countIn(s, north, iron)}, south ${countIn(s, south, iron)}, ${rig.where(iron)}")
            s.check(s.drops.isEmpty && buffered(s, importer).isEmpty, s"items left over: ground ${describe(s.drops)}, transposer ${describe(buffered(s, importer))}")
        },

        scenario("tubes: the nearer chest is preferred, the farther one takes over when it fills, and with both full the transposer waits") { s =>
            val iron = Items.IRON_INGOT
            val source = s.at(-5, 0, 0); val importer = s.at(-4, 0, 0)
            val network = Seq(s.at(-3, 0, 0), s.at(-2, 0, 0), s.at(-2, 0, -1), s.at(-2, 0, 1), s.at(-2, 0, 2), s.at(-2, 0, 3))
            val near = s.at(-2, 0, -2); val far = s.at(-2, 0, 4)
            chest(s, source, new ItemStack(iron, 8)); chest(s, near); chest(s, far)
            device(s, Transposer, importer, EnumFacing.EAST)
            lay(s, network)
            val rig = new Rig(s, Seq(source, near, far), Seq(importer), network)

            for _ <- 1 to 4 do pulse(s, importer.up())
            s.eventually(400, "four ingots to arrive")(countIn(s, near, iron)+countIn(s, far, iron) == 4 && rig.idle)
            s.check(countIn(s, near, iron) == 4, s"expected all 4 ingots in the chest one tube from the junction, got ${countIn(s, near, iron)} there and ${countIn(s, far, iron)} in the chest three tubes away")

            fill(s, near)
            for _ <- 1 to 2 do pulse(s, importer.up())
            s.eventually(500, "two ingots to reach the far chest")(countIn(s, far, iron) == 2 && rig.idle)
            s.check(countIn(s, near, iron) == 0, "an ingot got into the full near chest")

            val wiped = countIn(s, far, iron)
            fill(s, far)
            val before = countIn(s, source, iron)
            pulse(s, importer.up())
            s.ticks(40)
            s.check(countIn(s, source, iron) == before-1, s"the pulse took ${before-countIn(s, source, iron)} ingots from the source, expected 1")
            s.check(count(buffered(s, importer), iron) == 1 && rig.idle && s.dropCount(iron) == 0,
                s"with every destination full the ingot should wait inside the transposer: ${rig.where(iron)}")
            // free one slot in the near chest: the queued ingot is retried every 16 ticks
            setSlot(s, near, 5, ItemStack.EMPTY)
            s.eventually(200, "the waiting ingot to be delivered once a slot is free")(countIn(s, near, iron) == 1 && buffered(s, importer).isEmpty)
            s.check(s.dropCount(iron) == 0, s"${s.dropCount(iron)} ingots ended up on the ground")
            rig.conserved(iron, 8-4-wiped, "at the end (ingots removed by refilling the chests excluded)")
        },

        scenario("tubes: a chest that fills while a stack is in flight takes what fits; the rest returns to the transposer and is delivered later") { s =>
            val iron = Items.IRON_INGOT
            val l = line(s, s.at(-5, 0, 0), 5, Blocks.WHITE_SHULKER_BOX, new ItemStack(iron, 64))
            chest(s, l.end)
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            pulse(s, l.power)
            val sent = 64-countIn(s, l.source, iron)
            s.must(sent > 0 && inTubes(s, l.tubes).nonEmpty, s"nothing entered the tubes (sent $sent)")
            // room for exactly ten more ingots
            fill(s, l.end)
            setSlot(s, l.end, 0, new ItemStack(iron, 54))
            val fits = math.min(sent, 10)
            s.eventually(5*TicksPerTube*6+200, "the remainder to come back out of the tubes")(rig.idle && countIn(s, l.end, iron) == 54+fits)
            s.check(countIn(s, l.end, iron) == 54+fits, s"chest with room for 10 holds ${countIn(s, l.end, iron)} ingots, expected ${54+fits}")
            s.check(count(buffered(s, l.importer), iron) == sent-fits, s"expected ${sent-fits} ingots back in the transposer, found ${rig.where(iron)}")
            s.check(s.dropCount(iron) == 0, s"${s.dropCount(iron)} ingots were dropped instead of returned")
            rig.conserved(iron, 64+54, "after the bounce")
            s.ticks(40)
            rig.conserved(iron, 64+54, "after two retries against the full chest")

            setSlot(s, l.end, 1, ItemStack.EMPTY)
            s.eventually(5*TicksPerTube*3+200, "the returned ingots to be delivered after a slot was freed")(countIn(s, l.end, iron) == 54+sent && rig.idle)
            s.check(buffered(s, l.importer).isEmpty, s"transposer still holds ${describe(buffered(s, l.importer))}")
            rig.conserved(iron, 64+54, "at the end")
        },

        scenario("tubes: a run that leads nowhere takes nothing; the item waits in the transposer until a chest is attached") { s =>
            val iron = Items.IRON_INGOT
            val l = line(s, s.at(-4, 0, 0), 3, Blocks.CHEST, new ItemStack(iron, 2))
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            pulse(s, l.power)
            s.ticks(30)
            s.check(countIn(s, l.source, iron) == 1, s"source chest holds ${countIn(s, l.source, iron)} ingots after one pulse, expected 1")
            s.check(rig.idle, s"an item entered tubes that have no destination: ${describe(inTubes(s, l.tubes))}")
            s.check(s.dropCount(iron) == 0, s"${s.dropCount(iron)} ingots were spilled from the open tube end")
            s.check(count(buffered(s, l.importer), iron) == 1, s"expected the ingot to wait in the transposer: ${rig.where(iron)}")
            rig.conserved(iron, 2, "with an open-ended run")

            chest(s, l.end)
            s.eventually(3*TicksPerTube*3+200, "the waiting ingot to arrive after a chest was attached")(countIn(s, l.end, iron) == 1)
            s.check(buffered(s, l.importer).isEmpty && rig.idle, s"leftovers after delivery: ${rig.where(iron)}")
            rig.conserved(iron, 2, "after the chest was attached")
        },

        scenario("tubes: a transposer facing open air spits the item out; one pushed straight against a chest loses nothing") { s =>
            val iron = Items.IRON_INGOT
            val source = s.at(-2, 0, 0); val importer = s.at(-1, 0, 0); val front = s.at(0, 0, 0)
            chest(s, source, new ItemStack(iron, 3))
            device(s, Transposer, importer, EnumFacing.EAST)
            val rig = new Rig(s, Seq(source, front), Seq(importer), Nil)
            pulse(s, importer.up())
            s.ticks(5)
            s.check(s.dropCount(iron) == 1, s"expected one ingot ejected into the world, found ${rig.where(iron)}")
            s.check(buffered(s, importer).isEmpty, s"transposer kept ${describe(buffered(s, importer))} although its output is open air")
            rig.conserved(iron, 3, "after ejecting into the air")

            // docs: devices export to a tube or air only; a chest directly in front is not a destination
            s.clearDrops()
            chest(s, front)
            pulse(s, importer.up())
            s.ticks(40)
            s.note(s"transposer directly against a chest: ${countIn(s, front, iron)} ingot(s) in that chest, ${count(buffered(s, importer), iron)} waiting in the transposer, ${s.dropCount(iron)} on the ground")
            rig.conserved(iron, 2, "with a chest directly in front of the transposer")
            // breaking the transposer must hand back whatever it still holds
            val held = count(buffered(s, importer), iron)
            s.break(importer)
            s.ticks(3)
            s.check(s.dropCount(iron) == held, s"breaking a transposer holding $held ingot(s) dropped ${s.dropCount(iron)}")
        },

        scenario("tubes: hopper, dropper, dispenser, shulker box and the far half of a double chest all receive items") { s =>
            val iron = Items.IRON_INGOT
            val kinds = Seq("hopper" -> Blocks.HOPPER, "dropper" -> Blocks.DROPPER, "dispenser" -> Blocks.DISPENSER,
                "shulker box" -> Blocks.PURPLE_SHULKER_BOX, "double chest" -> Blocks.CHEST)
            val rows = kinds.zipWithIndex.map { case ((label, block), index) =>
                val l = line(s, s.at(-3, 0, -8+4*index), 2, Blocks.CHEST, new ItemStack(iron, 3))
                s.set(l.end, block)
                val target = if label == "double chest" then {
                    // the half touching the tube is full, so the items must go into the other half
                    s.set(l.end.south(), Blocks.CHEST)
                    fill(s, l.end)
                    l.end.south()
                } else l.end
                (label, l, target)
            }
            s.ticks(3)
            for (label, l, _) <- rows do s.check(connects(s, l.tubes.last, EnumFacing.EAST), s"tube did not connect to the $label")
            for _ <- 1 to 3 do pulse(s, rows.map(_._2.power)*)
            s.eventually(2*TicksPerTube*3+200, "every destination to receive its three ingots")(rows.forall(r => countIn(s, r._3, iron) == 3))
            for (label, l, target) <- rows do {
                val got = countIn(s, target, iron)
                s.check(got == 3, s"$label received $got of 3 ingots; source ${countIn(s, l.source, iron)}, tubes ${describe(inTubes(s, l.tubes))}, transposer ${describe(buffered(s, l.importer))}")
            }
            s.check(s.dropCount(iron) == 0, s"${s.dropCount(iron)} ingots lie on the ground")
            s.screenshot()
        },

        scenario("tubes: a furnace takes fuel from a tube at its side and ore from a tube on top, and refuses ore at the side") { s =>
            val furnace = s.at(0, 0, 0)
            s.set(furnace, Blocks.FURNACE)
            // top feed, one block up: chest - transposer - three tubes, the last one above the furnace
            val topSource = s.at(-4, 1, 0); val topImporter = s.at(-3, 1, 0)
            val topTubes = Seq(s.at(-2, 1, 0), s.at(-1, 1, 0), s.at(0, 1, 0))
            chest(s, topSource, new ItemStack(Blocks.COBBLESTONE, 3))
            device(s, Transposer, topImporter, EnumFacing.EAST)
            lay(s, topTubes)
            // side feed on the floor from the east
            val sideSource = s.at(4, 0, 0); val sideImporter = s.at(3, 0, 0)
            val sideTubes = Seq(s.at(2, 0, 0), s.at(1, 0, 0))
            chest(s, sideSource, new ItemStack(Items.COAL, 2))
            device(s, Transposer, sideImporter, EnumFacing.WEST)
            lay(s, sideTubes)
            def slot(index:Int):ItemStack = s.sync(s.world.getTileEntity(furnace).asInstanceOf[IInventory].getStackInSlot(index).copy())
            s.check(connects(s, topTubes.last, EnumFacing.DOWN), "tube above the furnace did not connect to its top")
            s.check(connects(s, sideTubes.last, EnumFacing.WEST), "tube beside the furnace did not connect to its side")

            for _ <- 1 to 2 do pulse(s, sideImporter.up())
            s.eventually(300, "two coal to reach the furnace's fuel slot")(slot(1).getItem == Items.COAL && slot(1).getCount == 2)
            s.check(slot(0).isEmpty, s"coal from the side went into the input slot: ${describe(Seq(slot(0)))}")

            for _ <- 1 to 3 do pulse(s, topImporter.up())
            def oreAndProduct = (if slot(0).getItem == Item.getItemFromBlock(Blocks.COBBLESTONE) then slot(0).getCount else 0)+slot(2).getCount
            s.eventually(400, "three cobblestone to reach the furnace's input slot")(oreAndProduct == 3)
            s.check(slot(1).isEmpty || slot(1).getItem == Items.COAL, s"fuel slot holds ${describe(Seq(slot(1)))}")

            // ore sent to the side face has no valid slot there and must not be lost
            val cobble = Item.getItemFromBlock(Blocks.COBBLESTONE)
            setSlot(s, sideSource, 0, new ItemStack(Blocks.COBBLESTONE, 1))
            pulse(s, sideImporter.up())
            s.eventually(300, "the side tubes to empty again")(inTubes(s, sideTubes).isEmpty)
            s.ticks(20)
            s.check(slot(1).getItem != cobble, "cobblestone was put into the furnace's fuel slot")
            s.check(count(buffered(s, sideImporter), cobble)+countIn(s, sideSource, cobble)+count(inTubes(s, sideTubes), cobble) == 1 && s.dropCount(cobble) == 0,
                s"the refused cobblestone should still be in the feeding line: source ${countIn(s, sideSource, cobble)}, transposer ${describe(buffered(s, sideImporter))}, tubes ${describe(inTubes(s, sideTubes))}, ground ${s.dropCount(cobble)}")
            s.note(s"furnace after feeding: input ${describe(Seq(slot(0)).filterNot(_.isEmpty))}, fuel ${describe(Seq(slot(1)).filterNot(_.isEmpty))}, output ${describe(Seq(slot(2)).filterNot(_.isEmpty))}")
        },

        scenario("tubes: a brewing stand takes its ingredient from a tube on top and blaze powder from a tube at its side") { s =>
            val stand = s.at(0, 0, 0)
            s.set(stand, Blocks.BREWING_STAND)
            val topSource = s.at(-4, 1, 0); val topImporter = s.at(-3, 1, 0)
            val topTubes = Seq(s.at(-2, 1, 0), s.at(-1, 1, 0), s.at(0, 1, 0))
            chest(s, topSource, new ItemStack(Items.NETHER_WART, 2))
            device(s, Transposer, topImporter, EnumFacing.EAST)
            lay(s, topTubes)
            val sideSource = s.at(4, 0, 0); val sideImporter = s.at(3, 0, 0)
            val sideTubes = Seq(s.at(2, 0, 0), s.at(1, 0, 0))
            chest(s, sideSource, new ItemStack(Items.BLAZE_POWDER, 2))
            device(s, Transposer, sideImporter, EnumFacing.WEST)
            lay(s, sideTubes)
            def inv:IInventory = s.world.getTileEntity(stand).asInstanceOf[IInventory]
            def slot(index:Int):ItemStack = s.sync(inv.getStackInSlot(index).copy())
            for _ <- 1 to 2 do pulse(s, topImporter.up(), sideImporter.up())
            s.eventually(400, "both feeding lines to empty")(inTubes(s, topTubes ++ sideTubes).isEmpty && countIn(s, topSource, Items.NETHER_WART) == 0 && countIn(s, sideSource, Items.BLAZE_POWDER) == 0)
            s.ticks(10)
            s.check(slot(3).getItem == Items.NETHER_WART && slot(3).getCount == 2, s"ingredient slot holds ${describe(Seq(slot(3)))}, expected 2 nether wart")
            // the stand burns one blaze powder into fuel as soon as it has any
            val fuel = s.sync(inv.getField(1))
            s.check(slot(4).getCount+(if fuel > 0 then 1 else 0) == 2 && (slot(4).isEmpty || slot(4).getItem == Items.BLAZE_POWDER),
                s"blaze powder slot holds ${describe(Seq(slot(4)))} with fuel level $fuel, expected 2 powder delivered")
            s.check((0 to 2).forall(i => slot(i).isEmpty), s"bottle slots received items: ${describe((0 to 2).map(slot).filterNot(_.isEmpty))}")
            s.check(s.drops.isEmpty && buffered(s, topImporter).isEmpty && buffered(s, sideImporter).isEmpty,
                s"leftovers: ground ${describe(s.drops)}, transposers ${describe(buffered(s, topImporter) ++ buffered(s, sideImporter))}")
        },

        scenario("tubes: a repeater clock runs two transposers for 200 ticks: eight stacks from a shulker box and single items from a chest, nothing jams or is lost") { s =>
            def p(x:Int, y:Int, z:Int):BlockPos = s.at(-6+x, y, z)
            val stackItems = Seq(Items.IRON_INGOT, Items.GOLD_INGOT, Items.DIAMOND, Items.EMERALD, Items.COAL, Items.BRICK, Items.PAPER, Items.FLINT)
            val stacks = stackItems.map(item => new ItemStack(item, new ItemStack(item).getMaxStackSize))
            val cobble = Item.getItemFromBlock(Blocks.COBBLESTONE)
            // The clock drives one stone block. Line A sits on top of it (chest source, one item per pulse),
            // line B beside it (shulker box source, one stack per pulse); both run north. Neither source
            // touches any redstone component.
            val hub = p(4, 0, 0)
            val chestSource = p(4, 1, 1); val importerA = p(4, 1, 0); val tubesA = (1 to 3).map(i => p(4, 1, -i)); val destA = p(4, 1, -4)
            val boxSource = p(5, 0, 1); val importerB = p(5, 0, 0); val tubesB = (1 to 3).map(i => p(5, 0, -i)); val destB = Seq(p(5, 0, -4), p(6, 0, -4))
            try {
                s.set(hub, Blocks.STONE)
                chest(s, chestSource, new ItemStack(cobble, 64))
                box(s, boxSource, Blocks.WHITE_SHULKER_BOX, stacks*)
                device(s, Transposer, importerA, EnumFacing.NORTH)
                device(s, Transposer, importerB, EnumFacing.NORTH)
                lay(s, tubesA); lay(s, tubesB)
                chest(s, destA); destB.foreach(chest(s, _))
                // two 4-tick repeaters chasing each other through dust, tapped by a third into the hub block
                for (x, z) <- Seq((0, 0), (2, 0), (2, 1), (0, 1)) do s.set(p(x, 0, z), Blocks.REDSTONE_WIRE)
                repeater(s, p(1, 0, 0), EnumFacing.WEST, 4)
                repeater(s, p(1, 0, 1), EnumFacing.EAST, 4)
                repeater(s, p(3, 0, 0), EnumFacing.WEST, 1)
                s.ticks(5)
                val rigA = new Rig(s, Seq(chestSource, destA), Seq(importerA), tubesA)
                val rigB = new Rig(s, Seq(boxSource) ++ destB, Seq(importerB), tubesB)
                s.check(connects(s, tubesA.head, EnumFacing.SOUTH) && connects(s, tubesB.head, EnumFacing.SOUTH), "a first tube did not connect to its transposer")
                s.check(!s.powered(importerA) && !s.powered(importerB), "a transposer is powered before the clock was started")
                s.sync { s.world.setBlockState(p(0, 0, -1), Blocks.REDSTONE_BLOCK.getDefaultState, 3); s.world.setBlockToAir(p(0, 0, -1)) }
                val levels = ArrayBuffer.empty[Boolean]
                poll(s, 50) { levels += s.sync(s.world.isBlockPowered(importerA) && s.world.isBlockPowered(importerB)); levels.contains(true) && levels.contains(false) && levels.size > 20 }
                if !(levels.contains(true) && levels.contains(false)) then s.fail(s"harness: the vanilla repeater clock did not oscillate (transposer power samples: ${levels.distinct.mkString(",")})")
                s.ticks(200)
                s.air(p(0, 0, 0))
                s.eventually(250, "the clock to stop and the tubes to empty")(rigA.idle && rigB.idle && !s.world.isBlockPowered(importerA) && buffered(s, importerA).isEmpty && buffered(s, importerB).isEmpty)
                s.ticks(10)

                val leftInBox = stacksIn(s, boxSource)
                s.check(leftInBox.isEmpty, s"at least 12 pulses left ${describe(leftInBox)} in the shulker box, expected all 8 stacks to be gone (one stack per pulse)")
                val inDouble = s.sync(destB.flatMap(stacksIn(s, _)))
                for stack <- stacks do {
                    val item = stack.getItem
                    val expected = stack.getCount-count(leftInBox, item)
                    s.check(count(inDouble, item) == expected, s"${name(item)}: $expected left the shulker box, ${count(inDouble, item)} arrived in the double chest (${rigB.where(item)})")
                }
                val moved = 64-countIn(s, chestSource, cobble)
                s.check(moved >= 8, s"200 ticks of a 16-tick clock moved only $moved single items out of the chest (about 12 expected)")
                s.check(countIn(s, destA, cobble) == moved, s"$moved cobblestone left the chest, ${countIn(s, destA, cobble)} arrived (${rigA.where(cobble)})")
                rigA.conserved(cobble, 64, "after the clocked run")
                s.check(s.drops.isEmpty, s"items were spilled during the run: ${describe(s.drops)}")
                s.note(s"clocked run moved $moved single items and ${stacks.size-leftInBox.size} of ${stacks.size} stacks")
            } finally {
                // Take the redstone and the shulker box down the ordinary way, so the arena wipe never
                // meets a shulker box whose tile it has already removed.
                try {
                    for (x, z) <- Seq((0, 0), (2, 0), (2, 1), (0, 1), (1, 0), (1, 1), (3, 0)) do s.air(p(x, 0, z))
                    s.sync { s.world.getTileEntity(boxSource) match { case inv:IInventory => inv.clear(); case _ => } }
                    s.air(boxSource)
                    s.clearDrops()
                } catch { case _:Throwable => }
            }
        },

        scenario("tubes: block breaker sends what it breaks down a tube, leaves obsidian alone and keeps the drop when the chest is full") { s =>
            val cobble = Item.getItemFromBlock(Blocks.COBBLESTONE)
            val target = s.at(-3, 0, 0); val breaker = s.at(-2, 0, 0); val lever = s.at(-2, 0, 1)
            val run = Seq(s.at(-1, 0, 0), s.at(0, 0, 0)); val dest = s.at(1, 0, 0)
            device(s, Breaker, breaker, EnumFacing.EAST)
            lay(s, run)
            chest(s, dest)
            s.lever(lever)
            s.set(target, Blocks.COBBLESTONE)
            s.ticks(3)
            s.check(connects(s, run.head, EnumFacing.WEST), "tube did not connect to the back of the block breaker")
            s.check(s.block(target) == Blocks.COBBLESTONE, "the breaker broke the block before it was powered")

            s.setLever(lever, true)
            s.eventually(40, "the cobblestone in front of the breaker to be broken")(s.isAir(target))
            s.eventually(2*TicksPerTube*3+100, "the cobblestone to arrive in the chest")(countIn(s, dest, cobble) == 1)
            s.check(s.dropCount(cobble) == 0, s"${s.dropCount(cobble)} cobblestone dropped on the ground although a tube was attached")
            s.setLever(lever, false); s.ticks(10)

            s.set(target, Blocks.OBSIDIAN)
            pulseLever(s, lever)
            s.ticks(10)
            s.check(s.block(target) == Blocks.OBSIDIAN, s"the iron-tier block breaker broke obsidian (now ${s.block(target).getRegistryName})")
            s.air(target)

            fill(s, dest)
            s.set(target, Blocks.COBBLESTONE)
            pulseLever(s, lever)
            s.ticks(30)
            s.check(s.isAir(target), "the breaker did not break the second cobblestone")
            s.check(count(buffered(s, breaker), cobble) == 1 && inTubes(s, run).isEmpty && s.dropCount(cobble) == 0,
                s"with the chest full the drop should wait in the breaker: queue ${describe(buffered(s, breaker))}, tubes ${describe(inTubes(s, run))}, ground ${s.dropCount(cobble)}")
            s.break(breaker)
            s.ticks(3)
            s.check(s.dropCount(cobble) == 1, s"breaking the breaker with one queued cobblestone dropped ${s.dropCount(cobble)}")
        },

        scenario("tubes: a deployer stocked through a tube places the delivered block when pulsed") { s =>
            val cobble = Item.getItemFromBlock(Blocks.COBBLESTONE)
            val l = line(s, s.at(-3, 0, 0), 3, Blocks.CHEST, new ItemStack(Blocks.COBBLESTONE, 3))
            val deployer = l.end; val lever = l.end.east(); val front = l.end.up()
            // clicked onto the floor, so it faces up
            device(s, Deployer, deployer, EnumFacing.DOWN)
            s.lever(lever)
            s.ticks(3)
            s.check(connects(s, l.tubes.last, EnumFacing.EAST), "tube did not connect to the side of the deployer")
            for _ <- 1 to 3 do pulse(s, l.power)
            s.eventually(3*TicksPerTube*3+200, "three cobblestone to arrive in the deployer")(countIn(s, deployer, cobble) == 3)
            s.check(s.isAir(front), "the deployer acted before it was powered")
            s.setLever(lever, true)
            s.eventually(40, "the deployer to place a cobblestone in front of it")(s.block(front) == Blocks.COBBLESTONE)
            s.check(countIn(s, deployer, cobble) == 2, s"deployer holds ${countIn(s, deployer, cobble)} cobblestone after placing one of three")
            s.check(s.dropCount(cobble) == 0, s"${s.dropCount(cobble)} cobblestone on the ground")
        },

        scenario("tubes: breaking the destination chest mid-flight loses nothing and a new chest gets the items") { s =>
            val iron = Items.IRON_INGOT
            val l = line(s, s.at(-5, 0, 0), 5, Blocks.WHITE_SHULKER_BOX, new ItemStack(iron, 32))
            chest(s, l.end)
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            pulse(s, l.power)
            val sent = 32-countIn(s, l.source, iron)
            s.must(sent > 0 && inTubes(s, l.tubes).nonEmpty, s"nothing entered the tubes (sent $sent)")
            s.check(s.break(l.end), "breaking the empty destination chest failed")
            s.ticks(2)
            s.check(!connects(s, l.tubes.last, EnumFacing.EAST), "last tube still shows a connection to the removed chest")
            rig.conserved(iron, 32, "right after the chest was broken")
            s.eventually(5*TicksPerTube*6+200, "the stranded items to leave the tubes")(rig.idle)
            rig.conserved(iron, 32, "after the items left the tubes")
            s.note(s"destination broken mid-flight: ${rig.where(iron)}")

            chest(s, l.end)
            s.eventually(5*TicksPerTube*3+300, "the transposer to resend what came back")(buffered(s, l.importer).isEmpty && rig.idle)
            s.check(countIn(s, l.end, iron)+s.dropCount(iron) == sent, s"of $sent ingots sent, ${countIn(s, l.end, iron)} are in the new chest and ${s.dropCount(iron)} on the ground")
            rig.conserved(iron, 32, "at the end")
        },

        scenario("tubes: breaking the transposer after its items have left does not stop them arriving") { s =>
            val iron = Items.IRON_INGOT
            val l = line(s, s.at(-5, 0, 0), 5, Blocks.CHEST, new ItemStack(iron, 2))
            chest(s, l.end)
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            for _ <- 1 to 2 do pulse(s, l.power)
            s.await(300, "both ingots to be past the first tube")(cargo(s, l.tubes.head).isEmpty && inTubes(s, l.tubes).map(_.getCount).sum+countIn(s, l.end, iron) == 2)
            s.check(s.break(l.importer), "breaking the transposer failed")
            s.ticks(2)
            s.check(!connects(s, l.tubes.head, EnumFacing.WEST), "first tube still shows a connection to the removed transposer")
            s.eventually(5*TicksPerTube*3+200, "both ingots to arrive")(countIn(s, l.end, iron) == 2)
            s.check(s.dropCount(iron) == 0, s"${s.dropCount(iron)} ingots were dropped")
            rig.conserved(iron, 2, "after the transposer was removed")
        },

        scenario("tubes: a tube saved and reloaded with a stack inside delivers it intact") { s =>
            val cargoStack = new ItemStack(Items.EMERALD, 20); cargoStack.setStackDisplayName("Saved in transit")
            val l = line(s, s.at(-5, 0, 0), 6, Blocks.WHITE_SHULKER_BOX, cargoStack)
            chest(s, l.end)
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            val saved = l.tubes(2)
            pulse(s, l.power)
            s.must(stacksIn(s, l.source).isEmpty, s"the pulse left ${describe(stacksIn(s, l.source))} in the shulker box")
            // reload the tube in the very tick the stack is seen inside it
            s.await(300, "the stack to reach the third tube")(cargo(s, saved).nonEmpty && { reloadTile(s, saved); true })
            s.ticks(4)
            s.must(tubeAt(s, saved).isDefined, s"harness: the tube did not come back from its own NBT (found ${s.tileOpt(saved)})")
            rig.conserved(Items.EMERALD, 20, "right after the reload")
            s.eventually(6*TicksPerTube*3+200, "the reloaded stack to arrive")(countIn(s, l.end, Items.EMERALD) == 20)
            val arrived = stacksIn(s, l.end)
            s.check(arrived.size == 1 && ItemStack.areItemStacksEqual(arrived.head, cargoStack), s"expected ${describe(Seq(cargoStack))} in the chest, found ${describe(arrived)}")
            s.check(s.drops.isEmpty && rig.idle, s"leftovers after the reload: ground ${describe(s.drops)}, tubes ${describe(inTubes(s, l.tubes))}")
            s.check(connects(s, saved, EnumFacing.WEST) && connects(s, saved, EnumFacing.EAST), "the reloaded tube lost a connection")
        },

        scenario("tubes: a transposer saved and reloaded while holding blocked items still delivers them") { s =>
            val diamond = Items.DIAMOND
            val marked = new ItemStack(diamond, 1); marked.setStackDisplayName("Queued")
            val l = line(s, s.at(-4, 0, 0), 3, Blocks.CHEST, marked, marked, marked)
            chest(s, l.end)
            fill(s, l.end)
            val rig = new Rig(s, Seq(l.source, l.end), Seq(l.importer), l.tubes)
            for _ <- 1 to 3 do pulse(s, l.power)
            val waiting = buffered(s, l.importer)
            s.check(waiting.nonEmpty && rig.idle, s"with the chest full the items should wait in the transposer: ${rig.where(diamond)}")
            rig.conserved(diamond, 3, "while blocked")
            reloadTile(s, l.importer)
            s.ticks(3)
            val after = buffered(s, l.importer)
            s.check(count(after, diamond) == count(waiting, diamond) && after.forall(ItemStack.areItemStackTagsEqual(_, marked)),
                s"the transposer held ${describe(waiting)} before the reload and ${describe(after)} after it")
            s.check(s.sync(s.world.getTileEntity(l.importer) match { case d:TActiveDevice => d.side == EnumFacing.EAST.getIndex; case _ => false }), "the reloaded transposer lost its orientation")
            setSlot(s, l.end, 0, ItemStack.EMPTY)
            s.eventually(3*TicksPerTube*3+300, "the queued diamonds to be delivered after the reload")(countIn(s, l.end, diamond) == count(waiting, diamond) && buffered(s, l.importer).isEmpty)
            s.check(stacksIn(s, l.end).filter(_.getItem == diamond).forall(ItemStack.areItemStackTagsEqual(_, marked)), s"delivered diamonds lost their name: ${describe(stacksIn(s, l.end).filter(_.getItem == diamond))}")
            rig.conserved(diamond, 3, "at the end")
        },

        scenario("tubes: the client sees the travelling stack with its name and count and keeps no ghost items after delivery or a bounce") { s =>
            val cargoStack = new ItemStack(Items.GOLD_INGOT, 9); cargoStack.setStackDisplayName("Visible")
            val l = line(s, s.at(-5, 0, 0), 6, Blocks.WHITE_SHULKER_BOX, cargoStack)
            chest(s, l.end)
            s.ticks(10)
            s.check(s.client(mc => l.tubes.forall(p => mc.world.getTileEntity(p).isInstanceOf[TileMultipart])), "the client world is missing some of the placed tubes")
            pulse(s, l.power)
            val seen = ArrayBuffer.empty[ItemStack]
            var most = 0
            poll(s, 6*TicksPerTube*3+200) {
                val now = clientCargo(s, l.tubes)
                seen ++= now; most = math.max(most, now.size)
                countIn(s, l.end, Items.GOLD_INGOT) == 9
            }
            s.screenshot()
            s.check(seen.nonEmpty, "the client never had a travelling item in any tube while the stack was in flight")
            s.check(seen.forall(ItemStack.areItemStacksEqual(_, cargoStack)), s"client-side travelling items differ from ${describe(Seq(cargoStack))}: ${describe(seen.toSeq.filterNot(ItemStack.areItemStacksEqual(_, cargoStack)).take(3))}")
            s.check(most <= 2, s"the client showed up to $most travelling items at once for a single stack")
            if !poll(s, 60)(clientCargo(s, l.tubes).isEmpty) then
                s.check(false, s"after delivery the client still shows ${describe(clientCargo(s, l.tubes))} in the tubes")

            // second stack bounces off the chest and returns to the transposer
            setSlot(s, l.source, 0, cargoStack)
            pulse(s, l.power)
            s.must(inTubes(s, l.tubes).nonEmpty, "the second stack did not enter the tubes")
            fill(s, l.end)
            s.eventually(6*TicksPerTube*6+200, "the bounced stack to return to the transposer")(inTubes(s, l.tubes).isEmpty)
            s.check(count(buffered(s, l.importer), Items.GOLD_INGOT) == 9, s"the bounced stack is not in the transposer: ${describe(buffered(s, l.importer))}, ground ${describe(s.drops)}")
            if !poll(s, 60)(clientCargo(s, l.tubes).isEmpty) then
                s.check(false, s"after the stack returned the client still shows ${describe(clientCargo(s, l.tubes))} in the tubes")
        },

        scenario("tubes: a Filtered Importer from an old world becomes a working transposer and hands back its filter item") { s =>
            val iron = Items.IRON_INGOT
            val source = s.at(-3, 0, 0); val pos = s.at(-2, 0, 0)
            chest(s, source, new ItemStack(iron, 2))
            s.sync {
                s.world.setBlockState(pos, ProjectRedExpansion.machine2.getStateFromMeta(LegacyFilteredImporter), 3)
                s.world.getTileEntity(pos) match {
                    case old:(TileItemImporter & IInventory) =>
                        old.setSide(EnumFacing.EAST.getIndex)
                        old.setInventorySlotContents(0, new ItemStack(Items.DIAMOND))
                    case other => s.fail(s"harness: machine2 meta 3 did not create a filtered importer: $other")
                }
            }
            s.eventually(40, "the old Filtered Importer to turn into an Item Importer")(s.world.getTileEntity(pos) match {
                case t:TileItemImporter => t.getClass == classOf[TileItemImporter]
                case _ => false
            })
            s.check(s.sync(s.world.getTileEntity(pos) match { case d:TActiveDevice => d.side == EnumFacing.EAST.getIndex; case _ => false }), "the converted importer lost its orientation")
            val run = Seq(s.at(-1, 0, 0), s.at(0, 0, 0)); val dest = s.at(1, 0, 0)
            lay(s, run)
            chest(s, dest)
            s.ticks(3)
            for _ <- 1 to 2 do pulse(s, pos.up())
            s.eventually(2*TicksPerTube*3+200, "the converted importer to move two ingots")(countIn(s, dest, iron) == 2)

            // docs: an empty hand collects the archive, right-clicking the archive returns the filter items
            s.clearInventory()
            s.hold(ItemStack.EMPTY)
            s.use(pos, EnumFacing.UP)
            s.ticks(2)
            val collected = s.sync((0 until s.player.inventory.getSizeInventory).map(s.player.inventory.getStackInSlot).filterNot(_.isEmpty).map(_.copy()))
            s.check(collected.nonEmpty, "an empty-handed click on the converted importer gave the player nothing")
            if s.count(Items.DIAMOND) == 0 && collected.nonEmpty then { s.useInAir(); s.ticks(2) }
            s.check(s.count(Items.DIAMOND) == 1, s"the filter's diamond was not recovered; the click gave ${describe(collected)}, the player now has ${s.count(Items.DIAMOND)} diamonds")
            s.check(s.dropCount(Items.DIAMOND) == 0, "the filter item was thrown on the ground during conversion")
        },

        packInventory("a Storage Drawers drawer", "storagedrawers:basicdrawers", 0, strict = true),
        packInventory("an Iron Chest", "ironchest:iron_chest", 0, strict = true),
        packInventory("a Mekanism Bin", "mekanism:basicblock", 6, strict = true),
        packInventory("an AE2 ME Interface", "appliedenergistics2:interface", 0, strict = false),
        packInventory("a Thermal Expansion Strongbox", "thermalexpansion:strongbox", 0, strict = false)
    )
}
