package mrtjp.projectred.verification.gameplay

import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.{ProjectRedCore, ProjectRedExpansion, ProjectRedIllumination, ProjectRedRelocation, RelocationConfig}
import mrtjp.projectred.core.{IRedwirePart, PartDefs}
import mrtjp.projectred.expansion.{TMotorTile, TileElectrotineGenerator}
import mrtjp.projectred.illumination.TileLamp
import mrtjp.projectred.integration.GateDefinition
import mrtjp.projectred.api.{IMovementCallback, IMovementDescriptor, ProjectRedAPI}
import mrtjp.projectred.relocation.{FramePart, MovementManager, StickResolver_Impl}
import mrtjp.projectred.transmission.WireDef
import mrtjp.projectred.transportation.PipeDefs
import net.minecraft.block.Block
import net.minecraft.block.state.IBlockState
import net.minecraft.client.Minecraft
import net.minecraft.entity.Entity
import net.minecraft.entity.item.{EntityArmorStand, EntityItem}
import net.minecraft.init.{Blocks, Enchantments, Items}
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.{TileEntity, TileEntityChest, TileEntityFurnace, TileEntityHopper}
import net.minecraft.util.{EnumActionResult, EnumFacing, ResourceLocation}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, ChunkPos, Vec3d}
import net.minecraft.world.World
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.items.{CapabilityItemHandler, IItemHandler, ItemHandlerHelper}
import scala.jdk.CollectionConverters.*

/**
  * Moving platforms the way players build them: a Frame Motor or Frame Actuator fed by an
  * Electrotine Generator, frames stuck to it, cargo stuck to the frames, a redstone pulse per step.
  *
  * Layout rules every scenario follows, because frames grab every touching block:
  * the mover stands on the arena floor with its front up, the generator replaces the floor block
  * below it, the trigger sits north of the mover, and frames start one block above the floor.
  */
object FrameScenarios extends ScenarioSuite {
    private val Motor = 8
    private val Actuator = 9
    private type Snap = Map[BlockPos, IBlockState]

    private def frame:IBlockState = ProjectRedRelocation.blockFrame.getDefaultState
    private def frameStack(n:Int = 1) = new ItemStack(ProjectRedRelocation.blockFrame, n)
    private def moverStack(meta:Int, n:Int = 1) = new ItemStack(ProjectRedExpansion.machine2, n, meta)
    private def dust(n:Int) = PartDefs.ELECTROTINE.makeStack(n)
    private def redAlloy = WireDef.RED_ALLOY.makeStack

    /** A mover with its power source and redstone trigger. `generator` is null when there is none. */
    private final case class Rig(mover:BlockPos, trigger:BlockPos, generator:BlockPos, front:EnumFacing, lever:Boolean)

    private def motor(s:Scene, rig:Rig):TMotorTile = s.tile[TMotorTile](rig.mover)
    private def volts(s:Scene, rig:Rig):Double = s.sync(motor(s, rig).cond.voltage())
    private def serverMoving(s:Scene):Boolean = s.sync(MovementManager.getWorldStructs(s.world).structs.nonEmpty)
    private def clientMoving(s:Scene):Boolean = s.client(mc => mc.world != null && MovementManager.getWorldStructs(mc.world).structs.nonEmpty)

    private def fill(s:Scene, positions:Iterable[BlockPos], state:IBlockState):Unit =
        s.sync { for p <- positions do s.world.setBlockState(p, state, 3) }

    /**
      * Sets up a mover the way a player ends up with it after placing and turning it with a screwdriver:
      * front towards `front`, a motor additionally sliding its load towards `moveDir`.
      * Power: an Electrotine Generator touching any face but the front, with dust in its slot. No wire needed.
      */
    private def buildMover(s:Scene, pos:BlockPos, meta:Int, front:EnumFacing, moveDir:EnumFacing,
                           generatorAt:BlockPos = null, withGenerator:Boolean = true, fuel:Boolean = true):Rig = {
        val generator = if !withGenerator then null else if generatorAt != null then generatorAt else pos.offset(front.getOpposite)
        val trigger = pos.north()
        s.sync {
            val w = s.world
            w.setBlockState(pos, ProjectRedExpansion.machine2.getStateFromMeta(meta), 3)
            val t = w.getTileEntity(pos) match {
                case m:TMotorTile => m
                case other => s.fail(s"machine2 meta $meta created $other instead of a frame mover")
            }
            t.setSide(front.getOpposite.ordinal)
            var r = 0
            while t.getMoveDir != moveDir.ordinal && r < 4 do { t.setRotation(r); r += 1 }
            if t.getMoveDir != moveDir.ordinal then
                s.fail(s"mover meta $meta with front $front cannot be turned to move $moveDir (moves ${EnumFacing.byIndex(t.getMoveDir)})")
            t.sendOrientUpdate()
            w.notifyNeighborsRespectDebug(pos, ProjectRedExpansion.machine2, false)
            t.onBlockRotated()
            if generator != null then {
                w.removeTileEntity(generator)
                w.setBlockState(generator, ProjectRedExpansion.machine1.getStateFromMeta(1), 3)
                val g = w.getTileEntity(generator).asInstanceOf[TileElectrotineGenerator]
                if fuel then g.setInventorySlotContents(0, dust(32))
                // setBlockState skips onBlockPlaced, where a player-placed generator works out its own connections.
                // The mover linked itself on its neighbour update, but the bit it sets on the generator's side is
                // not the one the generator reads (connectStraight shifts by s*4), so let the generator look itself.
                g.onNeighborBlockChange()
            }
        }
        val lever = s.sync(s.world.getBlockState(trigger.down()).isSideSolid(s.world, trigger.down(), EnumFacing.UP))
        if lever then s.lever(trigger)
        Rig(pos, trigger, generator, front, lever)
    }

    private def powerReport(s:Scene, rig:Rig):String = s.sync {
        val m = motor(s, rig)
        val gen = if rig.generator == null then "no generator" else s.world.getTileEntity(rig.generator) match {
            case g:TileElectrotineGenerator => s"generator burn=${g.burnTimeRemaining} stored=${g.powerStorage} charge=${g.cond.charge} connMap=${g.connMap.toHexString} fuel=${g.getStackInSlot(0)}"
            case other => s"generator position holds $other"
        }
        f"mover charge=${m.cond.charge} volts=${m.cond.Vloc}%.2f connMap=${m.connMap.toHexString}; $gen"
    }

    private def awaitCharge(s:Scene, rig:Rig, min:Int = 700):Unit =
        if !s.eventually(1500, s"the mover to charge above $min (trigger needs more than 600 = 60 V) from the touching Electrotine Generator")(motor(s, rig).cond.charge > min)
        then s.fail("mover never charged: "+powerReport(s, rig))

    /** One rising redstone edge on the mover. Returns whether a movement started. */
    private def pulse(s:Scene, rig:Rig):Boolean = {
        if rig.lever then { s.setLever(rig.trigger, false); s.ticks(2); s.flip(rig.trigger) }
        else { s.air(rig.trigger); s.ticks(2); s.set(rig.trigger, Blocks.REDSTONE_BLOCK) }
        serverMoving(s)
    }
    // pulse() waits for ticks, so it must never run inside check/must (those evaluate on the server thread).
    private def mustStart(s:Scene, rig:Rig, message: => String):Unit = { val started = pulse(s, rig); s.must(started, message) }
    private def checkStart(s:Scene, rig:Rig, expected:Boolean, message: => String):Boolean = { val started = pulse(s, rig); s.check(started == expected, message) }
    private def release(s:Scene, rig:Rig):Unit =
        if rig.lever then s.setLever(rig.trigger, false) else s.air(rig.trigger)

    private def settle(s:Scene):Unit = {
        s.eventually(120, "the movement to finish (16 ticks nominal)")(!serverMoving(s))
        s.ticks(4)
    }
    private def clientEventually(s:Scene, max:Int, what:String)(cond:Minecraft => Boolean):Boolean = {
        val deadline = Runner.tick+max
        while !s.client(cond) do {
            if Runner.tick >= deadline then { s.failures += s"timed out after $max ticks waiting for $what"; return false }
            Thread.sleep(5)
        }
        true
    }

    private def volume(s:Scene):Seq[BlockPos] =
        for y <- 0 to Arena.Height; x <- -Arena.Radius to Arena.Radius; z <- -Arena.Radius to Arena.Radius yield s.at(x, y, z)

    /** Every non-air block above the arena floor. */
    private def snapshot(s:Scene):Snap = s.sync {
        val b = Map.newBuilder[BlockPos, IBlockState]
        for p <- volume(s) do { val st = s.world.getBlockState(p); if st.getBlock != Blocks.AIR then b += p -> st }
        b.result()
    }
    private def describe(st:Option[IBlockState]):String =
        st.map(x => s"${x.getBlock.getRegistryName}@${x.getBlock.getMetaFromState(x)}").getOrElse("air")
    /** Everything a scenario built above the mover's own level: by construction, the moving structure. */
    private def above(s:Scene, snap:Snap):Set[BlockPos] = snap.keySet.filter(_.getY > s.origin.getY)

    /**
      * Asserts that the arena equals `before` with exactly the `moved` cells shifted `steps` blocks towards `dir`:
      * nothing lost, nothing duplicated, nothing else disturbed.
      */
    private def expectShifted(s:Scene, before:Snap, moved:Set[BlockPos], dir:EnumFacing, steps:Int, what:String, ignore:Set[BlockPos]):Boolean = {
        val expected = before.filterNot((p, _) => moved(p)) ++ before.collect { case (p, st) if moved(p) => p.offset(dir, steps) -> st }
        val after = snapshot(s)
        val diffs = (expected.keySet ++ after.keySet).toSeq.filterNot(ignore).filter(p => expected.get(p) != after.get(p))
            .sortBy(p => (p.getY, p.getX, p.getZ))
        s.check(diffs.isEmpty, s"$what: ${diffs.size} cells differ from 'the structure exactly $steps step(s) $dir, everything else untouched': "+
            diffs.take(8).map(p => s"${s.rel(p)} expected ${describe(expected.get(p))} found ${describe(after.get(p))}").mkString("; "))
    }
    private def expectUnchanged(s:Scene, before:Snap, what:String, ignore:Set[BlockPos]):Boolean =
        expectShifted(s, before, Set.empty, EnumFacing.UP, 0, what, ignore)

    private def view(w:World, cells:Seq[BlockPos]):Map[BlockPos, (Int, Boolean)] = {
        val b = Map.newBuilder[BlockPos, (Int, Boolean)]
        for p <- cells do {
            val st = w.getBlockState(p)
            if st.getBlock != Blocks.AIR then b += p -> (Block.getStateId(st), w.getTileEntity(p) != null)
        }
        b.result()
    }
    /** The client world must equal the server world block for block (state and tile presence). */
    private def clientMatches(s:Scene, what:String, extra:Seq[BlockPos] = Nil):Boolean = {
        val cells = volume(s) ++ extra
        def name(v:Option[(Int, Boolean)]) = v.map((id, te) => describe(Some(Block.getStateById(id)))+(if te then "+tile" else "")).getOrElse("air")
        var diffs = Seq.empty[String]
        var tries = 0
        while {
            val server = s.sync(view(s.world, cells))
            val client = s.client(mc => view(mc.world, cells))
            diffs = (server.keySet ++ client.keySet).toSeq.filter(p => server.get(p) != client.get(p)).sortBy(p => (p.getY, p.getX, p.getZ))
                .map(p => s"${s.rel(p)} server ${name(server.get(p))} client ${name(client.get(p))}")
            diffs.nonEmpty && tries < 8
        } do { s.ticks(5); tries += 1 }
        val moving = clientMoving(s)
        s.check(!moving, s"$what: the client still holds a moving structure after the server finished")
        s.check(diffs.isEmpty, s"$what: client world differs from the server in ${diffs.size} cells (ghost or invisible blocks): ${diffs.take(8).mkString("; ")}")
    }

    private def resolve(s:Scene, rig:Rig):Set[BlockPos] =
        s.sync(StickResolver_Impl.getStructure(s.world, rig.mover.offset(rig.front), rig.mover).asScala.toSet)
    private def expectStructure(s:Scene, rig:Rig, built:Set[BlockPos]):Unit = {
        val resolved = resolve(s, rig)
        val missing = built -- resolved; val extra = resolved -- built
        s.check(missing.isEmpty && extra.isEmpty, s"frames resolved a different structure than was built: not grabbed ${missing.map(s.rel).mkString(",")}; unexpectedly grabbed ${extra.map(s.rel).mkString(",")}")
    }

    private def parts(w:World, pos:BlockPos):Seq[String] = w.getTileEntity(pos) match {
        case t:TileMultipart => t.partList.map(_.getType.toString).sorted.toSeq
        case _ => Nil
    }
    private def wireSignal(s:Scene, pos:BlockPos):Int = s.sync {
        s.world.getTileEntity(pos) match {
            case t:TileMultipart => t.partList.collectFirst { case w:IRedwirePart => w.getRedwireSignal(0) }.getOrElse(-1)
            case _ => -1
        }
    }
    private def chestContents(s:Scene, pos:BlockPos):Seq[ItemStack] = s.sync {
        val chest = s.tile[TileEntityChest](pos)
        (0 until chest.getSizeInventory).map(i => chest.getStackInSlot(i).copy())
    }
    private def sameStacks(a:Seq[ItemStack], b:Seq[ItemStack]):Boolean =
        a.size == b.size && a.zip(b).forall((x, y) => ItemStack.areItemStacksEqual(x, y))
    /** Saves the tile to NBT and loads a fresh instance from it, as a chunk reload does. */
    private def reloadTile(s:Scene, pos:BlockPos):Unit = s.sync {
        val w = s.world
        val tag = w.getTileEntity(pos).writeToNBT(new NBTTagCompound)
        w.removeTileEntity(pos)
        w.setTileEntity(pos, TileEntity.create(w, tag))
    }
    private def stockChest(s:Scene, pos:BlockPos):Seq[ItemStack] = {
        s.set(pos, Blocks.CHEST)
        s.sync {
            val chest = s.tile[TileEntityChest](pos)
            val named = new ItemStack(Items.DIAMOND, 7); named.setStackDisplayName("Frame cargo")
            val sword = new ItemStack(Items.DIAMOND_SWORD); sword.addEnchantment(Enchantments.SHARPNESS, 3); sword.setItemDamage(11)
            chest.setInventorySlotContents(0, sword)
            chest.setInventorySlotContents(3, named)
            chest.setInventorySlotContents(26, new ItemStack(Blocks.COBBLESTONE, 64))
        }
        chestContents(s, pos)
    }
    private def spawn[E <: Entity](s:Scene, make:World => E):E = s.sync { val e = make(s.world); s.world.spawnEntity(e); e }
    private def restingItem(s:Scene, x:Double, y:Double, z:Double):EntityItem = spawn(s, w => {
        val e = new EntityItem(w, x, y, z, new ItemStack(Items.GOLD_INGOT, 3))
        e.motionX = 0; e.motionY = 0; e.motionZ = 0
        e.setInfinitePickupDelay(); e.setNoDespawn()
        e
    })
    private def bar(s:Scene, from:Int, to:Int, y:Int = 1, z:Int = 0):Seq[BlockPos] = (from to to).map(s.at(_, y, z))

    private def otherModRide(id:String, meta:Int = 0):Scenario =
        scenario(s"frames: $id@$meta from another mod survives the ride with its contents") { s =>
            val pos = s.at(-1, 2, 0)
            val found = Seq(id).find { id =>
                s.sync {
                    val block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id))
                    block != null && block != Blocks.AIR && {
                        s.world.setBlockState(pos, block.getStateFromMeta(meta), 3)
                        val ok = s.world.getBlockState(pos).getBlock == block && s.world.getTileEntity(pos) != null
                        if !ok then { s.world.removeTileEntity(pos); s.world.setBlockToAir(pos) }
                        ok
                    }
                }
            }
            if found.isEmpty then s.note(s"skipped: $id@$meta is not installed or has no tile entity")
            else {
                val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
                fill(s, bar(s, -2, 0), frame)
                def handler(p:BlockPos):IItemHandler = s.world.getTileEntity(p) match {
                    case null => null
                    case te => te.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, null)
                }
                def stored(p:BlockPos):Int = s.sync {
                    val h = handler(p)
                    if h == null then -1 else (0 until h.getSlots).map(h.getStackInSlot).filter(_.getItem == Items.EMERALD).map(_.getCount).sum
                }
                s.sync { val h = handler(pos); if h != null then ItemHandlerHelper.insertItem(h, new ItemStack(Items.EMERALD, 5), false) }
                awaitCharge(s, rig)
                val storedBefore = stored(pos)
                val (teClass, tagBefore) = s.sync { val te = s.world.getTileEntity(pos); (te.getClass.getName, te.writeToNBT(new NBTTagCompound)) }
                s.note(s"moving ${found.get} ($teClass), emeralds stored through its item handler: $storedBefore")
                val before = snapshot(s)
                val built = above(s, before)
                mustStart(s, rig, s"motor refused to move a structure carrying ${found.get} (${powerReport(s, rig)})")
                settle(s)
                val now = pos.east()
                expectShifted(s, before, built, EnumFacing.EAST, 1, s"after moving ${found.get}", Set(rig.trigger))
                val te = s.tileOpt(now)
                s.check(te.exists(_.getClass.getName == teClass), s"${found.get} arrived with tile ${te.map(_.getClass.getName)}, expected $teClass")
                s.check(te.exists(t => !t.isInvalid && t.getPos == now && (t.getWorld eq s.world)), s"moved tile is invalid or thinks it is elsewhere: ${te.map(t => s"invalid=${t.isInvalid} pos=${s.rel(t.getPos)}")}")
                s.check(s.tileOpt(pos).isEmpty, s"a tile entity of ${found.get} stayed behind at the origin")
                s.check(stored(now) == storedBefore, s"${found.get} held $storedBefore emeralds before and ${stored(now)} after the move")
                te.foreach { t =>
                    val tagAfter = s.sync(t.writeToNBT(new NBTTagCompound))
                    for key <- Seq("x", "y", "z") do { tagBefore.removeTag(key); tagAfter.removeTag(key) }
                    if tagBefore != tagAfter then s.note(s"NBT of ${found.get} differs after the move (may be its own ticking): before $tagBefore after $tagAfter")
                }
                clientMatches(s, s"after moving ${found.get}")
            }
        }

    val scenarios:Seq[Scenario] = Seq(
        scenario("frames: a motor carries a framed platform five blocks east and back again") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -5, 0), frame)
            s.set(s.at(-5, 2, 0), Blocks.STONEBRICK)
            s.set(s.at(-3, 2, 0), Blocks.PLANKS)
            s.set(s.at(-4, 1, 1), Blocks.WOOL)
            s.set(s.at(-1, 1, -1), Blocks.GLASS)
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = above(s, before)
            expectStructure(s, rig, built)
            val ignore = Set(rig.trigger)
            for k <- 1 to 5 do {
                mustStart(s, rig, s"step $k east: a charged motor did not start moving on a redstone pulse (${powerReport(s, rig)})")
                if k == 1 then {
                    s.check(motor(s, rig).isMoving, "motor does not report working while its structure moves")
                    clientEventually(s, 14, "the client to receive the moving structure")(mc => MovementManager.isMoving(mc.world, s.at(-5, 1, 0)))
                    expectUnchanged(s, before, "during the animation the blocks stay at their source", ignore)
                    s.screenshot("moving")
                }
                settle(s)
                if !expectShifted(s, before, built, EnumFacing.EAST, k, s"after step $k east", ignore) then s.fail(s"stopping after a broken step $k")
            }
            s.check(!motor(s, rig).isMoving, "motor still reports working after the last step")
            clientMatches(s, "after five steps east")
            // Turn the motor around with a screwdriver, as a player would, and drive home.
            s.hold(new ItemStack(ProjectRedCore.itemScrewdriver))
            var clicks = 0
            while s.sync(motor(s, rig).getMoveDir) != EnumFacing.WEST.ordinal && clicks < 4 do { s.use(rig.mover, EnumFacing.SOUTH, sneak = true); clicks += 1 }
            s.must(motor(s, rig).getMoveDir == EnumFacing.WEST.ordinal,
                s"$clicks sneak-clicks with the screwdriver did not turn the motor west (moves ${EnumFacing.byIndex(s.sync(motor(s, rig).getMoveDir))})")
            s.check(!serverMoving(s), "turning the motor with the lever still on started a move without a new pulse")
            for k <- 1 to 5 do {
                mustStart(s, rig, s"step $k back west: the turned motor did not start moving (${powerReport(s, rig)})")
                settle(s)
                if !expectShifted(s, before, built, EnumFacing.EAST, 5-k, s"after step $k back west", ignore) then s.fail(s"stopping after a broken return step $k")
            }
            clientMatches(s, "after the round trip")
            s.check(s.drops.isEmpty, s"moving plain blocks dropped items: ${s.drops}")
        },

        scenario("frames: chest, hopper and a smelting furnace ride the platform with contents and progress intact") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -3, 0), frame)
            val chestAt = s.at(-3, 2, 0); val hopperAt = s.at(-2, 2, 0); val furnaceAt = s.at(-1, 2, 0)
            val stocked = stockChest(s, chestAt)
            s.set(hopperAt, Blocks.HOPPER.getDefaultState.withProperty(net.minecraft.block.BlockHopper.FACING, EnumFacing.WEST))
            s.set(furnaceAt, Blocks.FURNACE)
            s.sync {
                val furnace = s.tile[TileEntityFurnace](furnaceAt)
                furnace.setInventorySlotContents(0, new ItemStack(Blocks.IRON_ORE, 16))
                furnace.setInventorySlotContents(1, new ItemStack(Items.COAL, 8))
            }
            awaitCharge(s, rig)
            s.await(400, "the furnace to start smelting")(s.tile[TileEntityFurnace](furnaceAt).isBurning && s.tile[TileEntityFurnace](furnaceAt).getField(2) > 20)
            val before = snapshot(s)
            val built = above(s, before)
            expectStructure(s, rig, built)
            val ignore = Set(rig.trigger)
            val smeltedBefore = s.sync(s.tile[TileEntityFurnace](furnaceAt).getStackInSlot(2).getCount)
            val cookBefore = s.sync(s.tile[TileEntityFurnace](furnaceAt).getField(2))
            for k <- 1 to 3 do {
                mustStart(s, rig, s"step $k: motor did not start (${powerReport(s, rig)})")
                settle(s)
                val east = EnumFacing.EAST
                // The furnace block changes between lit and unlit on its own; compare it by tile below.
                expectShifted(s, before - furnaceAt, built - furnaceAt, east, k, s"after step $k", ignore + furnaceAt.offset(east, k))
                val chestNow = chestAt.offset(east, k)
                s.check(s.world.getTileEntity(chestNow).isInstanceOf[TileEntityChest], s"step $k: no chest tile at ${s.rel(chestNow)}")
                if k == 1 then {
                    val now = chestContents(s, chestNow)
                    s.check(sameStacks(stocked, now), s"chest contents changed by the move: before ${stocked.filterNot(_.isEmpty)} after ${now.filterNot(_.isEmpty)}")
                    val sword = now.head
                    s.check(sword.isItemEnchanted && sword.getItemDamage == 11, s"enchanted, damaged sword lost its NBT/damage: $sword ${sword.getTagCompound}")
                    s.check(now(3).getDisplayName == "Frame cargo", s"renamed stack lost its name: ${now(3).getDisplayName}")
                    val furnaceNow = furnaceAt.offset(east)
                    val (burning, cook, smelted) = s.sync { val f = s.tile[TileEntityFurnace](furnaceNow); (f.isBurning, f.getField(2), f.getStackInSlot(2).getCount) }
                    s.check(burning, "furnace stopped burning when it was moved")
                    s.check(smelted > smeltedBefore || cook >= cookBefore, s"furnace lost smelting progress: cook time $cookBefore -> $cook, output $smeltedBefore -> $smelted")
                    s.check(s.block(furnaceNow) == Blocks.LIT_FURNACE, s"moved burning furnace is ${s.block(furnaceNow).getRegistryName}, expected lit_furnace")
                    // The moved hopper must still feed the moved chest.
                    s.sync(s.tile[TileEntityHopper](hopperAt.offset(east)).setInventorySlotContents(0, new ItemStack(Items.REDSTONE, 6)))
                    s.eventually(240, "the moved hopper to push six redstone into the moved chest") {
                        chestContents(s, chestNow).filter(_.getItem == Items.REDSTONE).map(_.getCount).sum == 6
                    }
                }
            }
            val chestEnd = chestAt.offset(EnumFacing.EAST, 3); val furnaceEnd = furnaceAt.offset(EnumFacing.EAST, 3)
            val expectedEnd = stocked.filterNot(_.isEmpty).map(_.getCount).sum+6
            def total = chestContents(s, chestEnd).map(_.getCount).sum
            s.check(total == expectedEnd, s"chest holds $total items after three steps, expected $expectedEnd")
            reloadTile(s, chestEnd)
            s.check(total == expectedEnd, s"chest holds $total items after a save/reload at its new position, expected $expectedEnd")
            s.check(s.isAir(chestAt) && s.tileOpt(chestAt).isEmpty, "the chest's origin cell is not empty")
            s.eventually(700, "the moved furnace to finish smelting an item") {
                s.tile[TileEntityFurnace](furnaceEnd).getStackInSlot(2).getCount > smeltedBefore
            }
            s.ticks(5)
            clientMatches(s, "after moving chest, hopper and furnace")
            s.check(s.drops.isEmpty, s"moving containers dropped items: ${s.drops}")
        },

        scenario("frames: levers, wire, repeater and lamps keep working after riding the platform") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            // Two stacked frame rows in the middle, plank shelves either side, circuits on the shelves.
            fill(s, bar(s, -4, 0, 1) ++ bar(s, -4, 0, 2), frame)
            fill(s, bar(s, -4, 0, 1, 1) ++ bar(s, -4, 0, 1, -1), Blocks.PLANKS.getDefaultState)
            // South shelf: vanilla lever -> red alloy wire -> repeater -> vanilla lamp, plus a pneumatic tube.
            s.lever(s.at(-3, 2, 1))
            s.check(s.place(redAlloy, s.at(-2, 1, 1), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not lay red alloy wire on the south shelf")
            s.set(s.at(-1, 2, 1), Blocks.UNPOWERED_REPEATER.getDefaultState.withProperty(net.minecraft.block.BlockHorizontal.FACING, EnumFacing.WEST))
            s.vanillaLamp(s.at(0, 2, 1))
            s.check(s.place(PipeDefs.PNEUMATICTUBE.makeStack, s.at(-4, 1, 1), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not place a pneumatic tube on the south shelf")
            // North shelf: NOT gate (passenger), lever -> two wires -> ProjectRed lamp.
            s.check(s.place(GateDefinition.NOT.makeStack, s.at(-4, 1, -1), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not place a NOT gate on the north shelf")
            s.lever(s.at(-3, 2, -1))
            for x <- Seq(-2, -1) do
                s.check(s.place(redAlloy, s.at(x, 1, -1), EnumFacing.UP) == EnumActionResult.SUCCESS, s"could not lay red alloy wire at x=$x on the north shelf")
            s.check(s.place(new ItemStack(ProjectRedIllumination.itemBlockLamp, 1, 0), s.at(0, 1, -1), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not place a ProjectRed lamp")
            s.must(s.world.getTileEntity(s.at(0, 2, -1)).isInstanceOf[TileLamp], "no ProjectRed lamp tile where the lamp was placed")
            s.flip(s.at(-3, 2, 1)); s.flip(s.at(-3, 2, -1))
            s.eventually(40, "the vanilla lamp on the platform to light before the move")(s.vanillaLampLit(s.at(0, 2, 1)))
            s.eventually(40, "the ProjectRed lamp on the platform to light before the move")(s.tile[TileLamp](s.at(0, 2, -1)).isOn)
            awaitCharge(s, rig)
            s.ticks(10)
            val before = snapshot(s)
            val built = above(s, before)
            expectStructure(s, rig, built)
            val multiparts = built.toSeq.filter(p => s.sync(s.world.getTileEntity(p).isInstanceOf[TileMultipart]))
            val partsBefore = s.sync(multiparts.map(p => p -> parts(s.world, p)).toMap)
            val signalsBefore = Seq(s.at(-2, 2, -1), s.at(-1, 2, -1), s.at(-2, 2, 1)).map(p => p -> wireSignal(s, p)).toMap
            s.check(signalsBefore.values.forall(_ > 0), s"wires next to switched-on levers carry no signal before the move: ${signalsBefore.map((p, v) => s.rel(p)+"="+v).mkString(" ")}")

            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            settle(s)
            release(s, rig)
            s.ticks(6)
            val east = EnumFacing.EAST
            expectShifted(s, before, built, east, 1, "after moving the circuits", Set(rig.trigger))
            for p <- multiparts do {
                val now = s.sync(parts(s.world, p.offset(east)))
                s.check(now == partsBefore(p), s"multipart at ${s.rel(p)} was ${partsBefore(p).mkString("+")} and arrived as ${now.mkString("+")}")
            }
            for (p, v) <- signalsBefore do {
                val now = wireSignal(s, p.offset(east))
                s.check(now == v, s"wire moved from ${s.rel(p)} carried $v before and $now after the move with its lever still on")
            }
            s.check(s.leverOn(s.at(-2, 2, 1)) && s.leverOn(s.at(-2, 2, -1)), "a switched-on lever arrived switched off")
            s.check(s.vanillaLampLit(s.at(1, 2, 1)), "vanilla lamp went dark although its moved lever is still on")
            s.check(s.tile[TileLamp](s.at(1, 2, -1)).isOn, "ProjectRed lamp went dark although its moved lever is still on")
            clientEventually(s, 40, "the client's copy of the moved ProjectRed lamp to be lit")(mc => mc.world.getTileEntity(s.at(1, 2, -1)) match {
                case lamp:TileLamp => lamp.isOn
                case _ => false
            })
            val clientParts = s.client(mc => multiparts.map(p => p -> parts(mc.world, p.offset(east))).toMap)
            for p <- multiparts do
                s.check(clientParts(p) == partsBefore(p), s"client multipart moved from ${s.rel(p)} holds ${clientParts(p).mkString("+")}, server had ${partsBefore(p).mkString("+")}")
            clientMatches(s, "after moving the circuits")
            // The moved circuits must still switch.
            s.flip(s.at(-2, 2, 1)); s.flip(s.at(-2, 2, -1))
            s.eventually(60, "the moved vanilla lamp to go dark after its moved lever was switched off")(!s.vanillaLampLit(s.at(1, 2, 1)))
            s.eventually(60, "the moved ProjectRed lamp to go dark after its moved lever was switched off")(!s.tile[TileLamp](s.at(1, 2, -1)).isOn)
            s.check(wireSignal(s, s.at(-1, 2, -1)) == 0 && wireSignal(s, s.at(0, 2, -1)) == 0, "moved wires kept a signal with the lever off")
            s.flip(s.at(-2, 2, 1)); s.flip(s.at(-2, 2, -1))
            s.eventually(60, "the moved vanilla lamp to relight")(s.vanillaLampLit(s.at(1, 2, 1)))
            s.eventually(60, "the moved ProjectRed lamp to relight")(s.tile[TileLamp](s.at(1, 2, -1)).isOn)
            s.check(s.drops.isEmpty, s"moving circuits popped parts off as items: ${s.drops}")
        },

        scenario("frames: a framed wire inside a frame moves with it and keeps its signal") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            val framed = WireDef.RED_ALLOY.makeFramedStack
            s.must(!framed.isEmpty, "red alloy wire has no framed item")
            val wired = Seq(s.at(-2, 1, 0), s.at(-1, 1, 0))
            for p <- wired do {
                // Clicking slightly inside the top face puts the wire into the frame's own block space.
                val result = s.place(framed, p, EnumFacing.UP, new Vec3d(.5, .9, .5))
                val inside = s.sync(parts(s.world, p))
                s.must(inside.size == 2 && inside.contains(FramePart.partType.toString),
                    s"framed wire did not join the frame at ${s.rel(p)} (result $result, parts ${inside.mkString("+")}, block above ${s.block(p.up()).getRegistryName})")
            }
            s.set(s.at(-3, 1, 0), Blocks.REDSTONE_BLOCK)
            awaitCharge(s, rig)
            s.eventually(20, "framed wires next to a redstone block to carry a signal")(wired.forall(p => wireSignal(s, p) > 0))
            val signals = wired.map(p => wireSignal(s, p))
            val before = snapshot(s)
            val built = above(s, before)
            expectStructure(s, rig, built)
            val partsBefore = s.sync(wired.map(p => parts(s.world, p)))
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            settle(s)
            val east = EnumFacing.EAST
            expectShifted(s, before, built, east, 1, "after moving framed wires", Set(rig.trigger))
            for (p, i) <- wired.zipWithIndex do {
                val now = s.sync(parts(s.world, p.offset(east)))
                s.check(now == partsBefore(i), s"frame+wire at ${s.rel(p)} arrived as ${now.mkString("+")}, was ${partsBefore(i).mkString("+")}")
                s.check(wireSignal(s, p.offset(east)) == signals(i), s"framed wire from ${s.rel(p)} carried ${signals(i)} before and ${wireSignal(s, p.offset(east))} after the move")
            }
            val clientCounts = s.client(mc => wired.map(p => parts(mc.world, p.offset(east)).size))
            s.check(clientCounts.forall(_ == 2), s"client frame+wire multiparts hold $clientCounts parts after the move, expected 2 each")
            clientMatches(s, "after moving framed wires")
            s.check(s.break(s.at(-2, 1, 0)), "could not break the moved redstone block")
            s.eventually(30, "the moved framed wires to lose their signal once the moved redstone block is gone")(wired.forall(p => wireSignal(s, p.offset(east)) == 0))
        },

        otherModRide("ironchest:iron_chest"),
        otherModRide("storagedrawers:basicdrawers"),
        otherModRide("mekanism:machineblock", 0),
        otherModRide("mekanism:basicblock", 6),
        otherModRide("mekanism:energycube"),
        otherModRide("thermalexpansion:machine", 0),
        otherModRide("thermalexpansion:device", 0),
        otherModRide("appliedenergistics2:chest"),
        otherModRide("appliedenergistics2:drive"),
        otherModRide("appliedenergistics2:interface"),
        otherModRide("opencomputers:case1"),
        otherModRide("opencomputers:redstone"),
        otherModRide("thermaldynamics:duct_32", 0),
        otherModRide("buildcraftfactory:tank"),
        otherModRide("extrautils2:trashcan"),
        otherModRide("quark:custom_chest"),

        scenario("frames: an obstruction in the way stops the whole move and nothing shifts") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            s.set(s.at(1, 1, 0), Blocks.STONEBRICK)      // cargo on the leading frame
            s.set(s.at(-2, 2, 0), Blocks.PLANKS)         // second row whose own path is free
            val wall = s.at(2, 1, 0)                     // touches cargo only, so it is not part of the structure
            s.set(wall, Blocks.OBSIDIAN)
            awaitCharge(s, rig)
            val ignore = Set(rig.trigger)
            val built = bar(s, -2, 0).toSet + s.at(1, 1, 0) + s.at(-2, 2, 0)
            expectStructure(s, rig, built)
            val blocked = snapshot(s)
            checkStart(s, rig, false, "a move started although obsidian blocks the leading cargo block")
            s.ticks(24)
            expectUnchanged(s, blocked, "blocked by obsidian", ignore)
            s.check(!motor(s, rig).isMoving, "motor reports working after a refused move")
            val ghost = clientMoving(s)
            s.check(!ghost, "client holds a moving structure after a refused move")
            // A container in the way is neither replaced nor emptied.
            s.air(wall)
            val stocked = stockChest(s, wall)
            val blockedByChest = snapshot(s)
            checkStart(s, rig, false, "a move started although a chest blocks the leading cargo block")
            s.ticks(24)
            expectUnchanged(s, blockedByChest, "blocked by a chest", ignore)
            s.check(sameStacks(stocked, chestContents(s, wall)), "the obstructing chest lost or gained items")
            // Clearing the way lets the very next pulse through.
            s.sync { s.tile[TileEntityChest](wall).clear() }
            s.check(s.break(wall), "could not break the obstructing chest")
            s.ticks(2); s.clearDrops()
            val free = snapshot(s)
            checkStart(s, rig, true, s"motor stayed stuck after the obstruction was removed (${powerReport(s, rig)})")
            settle(s)
            expectShifted(s, free, built, EnumFacing.EAST, 1, "after the obstruction was removed", ignore)
            clientMatches(s, "after an obstructed and then a free move")
        },

        scenario("frames: tall grass and water in the path are run over instead of blocking") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            s.set(s.at(1, 1, 0), Blocks.STONEBRICK)
            s.set(s.at(2, 0, 0), Blocks.DIRT)
            s.set(s.at(2, 1, 0), Blocks.TALLGRASS.getStateFromMeta(1))
            awaitCharge(s, rig)
            s.must(s.block(s.at(2, 1, 0)) == Blocks.TALLGRASS, "fixture: tall grass did not stay on its dirt block")
            checkStart(s, rig, true, "tall grass in the path blocked the move; replaceable plants must be run over")
            settle(s)
            s.check(s.block(s.at(2, 1, 0)) == Blocks.STONEBRICK, s"cargo did not take the tall grass cell: ${s.block(s.at(2, 1, 0)).getRegistryName}")
            s.check((-1 to 1).forall(x => s.block(s.at(x, 1, 0)) == ProjectRedRelocation.blockFrame) && s.isAir(s.at(-2, 1, 0)), "frames are not one step east after running over grass")
            if s.drops.nonEmpty then s.note(s"running over tall grass dropped ${s.drops}")
            s.clearDrops()
            // A water source in a glass cup directly in front of the cargo.
            val water = s.at(3, 1, 0)
            for p <- Seq(s.at(4, 1, 0), s.at(3, 1, 1), s.at(3, 1, -1), s.at(3, 0, 0)) do s.set(p, Blocks.GLASS)
            s.set(water, Blocks.WATER)
            s.ticks(10)
            s.must(s.sync(s.world.getBlockState(water).getMaterial.isLiquid), "fixture: the water source did not stay in its cup")
            checkStart(s, rig, true, "a water source in the path blocked the move; liquids are replaceable")
            settle(s)
            s.check(s.block(water) == Blocks.STONEBRICK, s"cargo did not take the water cell: ${s.block(water).getRegistryName}")
            val leftover = snapshot(s).filter((_, st) => st.getMaterial.isLiquid).keys.map(s.rel)
            s.check(leftover.isEmpty, s"water was displaced instead of replaced: liquid now at ${leftover.mkString(",")}")
            clientMatches(s, "after running over grass and water")
        },

        scenario("frames: bedrock and obsidian stuck to a frame move all-or-nothing with it") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            s.set(s.at(-2, 2, 0), Blocks.BEDROCK)
            s.set(s.at(-1, 2, 0), Blocks.OBSIDIAN)
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = above(s, before)
            val started = pulse(s, rig)
            settle(s)
            // The mover registry has no unmovable entry by default (same as the reference): record which way it went.
            if started then {
                expectShifted(s, before, built, EnumFacing.EAST, 1, "bedrock/obsidian cargo moved", Set(rig.trigger))
                s.note("bedrock and obsidian stuck to a frame are carried along (no block is unmovable by default)")
            } else {
                expectUnchanged(s, before, "bedrock/obsidian cargo refused", Set(rig.trigger))
                s.note("bedrock/obsidian stuck to a frame block the whole move")
            }
            clientMatches(s, "after trying to move bedrock and obsidian")
        },

        scenario("frames: only blocks touching a frame are taken, everything else stays where it is") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            s.set(s.at(-2, 2, 0), Blocks.PLANKS)        // cargo: touches a frame
            s.set(s.at(-2, 3, 0), Blocks.STONEBRICK)    // touches only the cargo: stays
            s.set(s.at(-4, 1, 0), frame)                // a frame one gap away: stays
            s.set(s.at(-1, 1, 2), Blocks.GLASS)         // two cells off to the side: stays
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = bar(s, -2, 0).toSet + s.at(-2, 2, 0)
            expectStructure(s, rig, built)
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            settle(s)
            expectShifted(s, before, built, EnumFacing.EAST, 1, "after moving past bystander blocks", Set(rig.trigger))
            clientMatches(s, "after moving past bystander blocks")
        },

        scenario("frames: a cover on a frame face stops it sticking to the block behind it") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            val covered = s.at(-1, 1, 0)
            s.set(covered.north(), Blocks.STONEBRICK)   // behind the cover: must stay
            s.set(covered.south(), Blocks.PLANKS)       // open face: must come along
            // Covers are placed through the multipart API here; clicking them on needs the microblock placement grid.
            val added = s.sync {
                try {
                    val material = codechicken.microblock.MicroMaterialRegistry.materialID("minecraft:iron_block")
                    val cover = codechicken.microblock.FaceMicroFactory.create(false, material)
                    cover.setShape(1, EnumFacing.NORTH.ordinal)
                    TileMultipart.getOrConvertTile(s.world, covered) != null && TileMultipart.canPlacePart(s.world, covered, cover) && {
                        TileMultipart.addPart(s.world, covered, cover); true
                    }
                } catch { case e:Throwable => s.note(s"could not create an iron cover: $e"); false }
            }
            if !added then s.note("skipped: no cover could be added to the frame")
            else {
                s.check(s.sync(parts(s.world, covered)).contains(FramePart.partType.toString), s"frame did not survive getting a cover: ${s.sync(parts(s.world, covered))}")
                awaitCharge(s, rig)
                val before = snapshot(s)
                val built = bar(s, -2, 0).toSet + covered.south()
                expectStructure(s, rig, built)
                mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
                settle(s)
                expectShifted(s, before, built, EnumFacing.EAST, 1, "after moving a covered frame", Set(rig.trigger))
                s.check(s.sync(parts(s.world, covered.east())).size == 2, s"covered frame arrived as ${s.sync(parts(s.world, covered.east())).mkString("+")}")
                clientMatches(s, "after moving a covered frame")
            }
        },

        scenario("frames: an actuator lifts a platform one block with the player and an item on it") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Actuator, EnumFacing.UP, EnumFacing.UP)
            val platform = for x <- 0 to 1; z <- 0 to 1 yield s.at(x, 1, z)
            fill(s, platform, frame)
            awaitCharge(s, rig)
            val item = restingItem(s, s.origin.getX+1.5, s.origin.getY+2.02, s.origin.getZ+1.5)
            try {
                s.teleport(s.origin.getX+.5, s.origin.getY+2.0, s.origin.getZ+.5)
                s.sync { s.player.capabilities.isFlying = false; s.player.sendPlayerAbilities() }
                s.ticks(15)
                val floorY = s.origin.getY+2.0
                val (px, py, pz) = s.sync((s.player.posX, s.player.posY, s.player.posZ))
                s.must(math.abs(py-floorY) < .05, f"fixture: player is not standing on the platform (y=$py%.2f, platform top $floorY%.2f)")
                val before = snapshot(s)
                mustStart(s, rig, s"actuator did not start (${powerReport(s, rig)})")
                settle(s)
                expectShifted(s, before, platform.toSet, EnumFacing.UP, 1, "after the actuator pushed the platform up", Set(rig.trigger))
                s.eventually(60, "the player to end up standing on the raised platform") {
                    s.player.posY >= floorY+.95 && s.player.posY <= floorY+1.3
                }
                val (qx, qy, qz) = s.sync((s.player.posX, s.player.posY, s.player.posZ))
                s.check(math.abs(qx-px) < .4 && math.abs(qz-pz) < .4, f"player slid sideways on a rising platform: ($px%.2f,$pz%.2f) -> ($qx%.2f,$qz%.2f)")
                s.check(!s.player.isEntityInsideOpaqueBlock, f"player is stuck inside a block after the lift (y=$qy%.2f)")
                s.check(!item.isDead && item.posY >= floorY+.95, f"item on the platform was not lifted: dead=${item.isDead} y=${item.posY}%.2f, platform top ${floorY+1}%.2f")
                clientMatches(s, "after the lift")
                // The actuator stays behind: with nothing in front of it a second pulse does nothing.
                val lifted = snapshot(s)
                checkStart(s, rig, false, "actuator started a move with only air in front of it")
                s.ticks(20)
                expectUnchanged(s, lifted, "second pulse with air in front of the actuator", Set(rig.trigger))
            } finally { s.creative(); s.home() }
        },

        scenario("frames: an actuator pushes a frame into the top world layer but never past the height limit") { s =>
            val top = 255-s.origin.getY
            val column = (top-3 to top).map(s.at(0, _, 0)) :+ s.at(0, top-2, -1)
            try {
                val rig = buildMover(s, s.at(0, top-2, 0), Actuator, EnumFacing.UP, EnumFacing.UP)
                s.set(s.at(0, top-1, 0), frame)
                awaitCharge(s, rig)
                checkStart(s, rig, true, s"actuator refused to push a frame from y=254 to y=255 (${powerReport(s, rig)})")
                settle(s)
                s.check(s.block(s.at(0, top, 0)) == ProjectRedRelocation.blockFrame && s.isAir(s.at(0, top-1, 0)), "frame did not arrive in the top world layer")
                s.set(s.at(0, top-1, 0), frame)
                s.ticks(2)
                checkStart(s, rig, false, "a move started that would push a frame above the world height limit")
                s.ticks(24)
                s.check(s.block(s.at(0, top, 0)) == ProjectRedRelocation.blockFrame && s.block(s.at(0, top-1, 0)) == ProjectRedRelocation.blockFrame,
                    s"frames changed after a refused move at the height limit: y=255 ${s.block(s.at(0, top, 0)).getRegistryName}, y=254 ${s.block(s.at(0, top-1, 0)).getRegistryName}")
                s.check(!motor(s, rig).isMoving && !serverMoving(s), "a movement is left running at the height limit")
                val cells = column
                val server = s.sync(view(s.world, cells)); val client = s.client(mc => view(mc.world, cells))
                s.check(server == client, s"client differs from server at the height limit: server ${server.map((p, v) => s.rel(p)+"="+v)} client ${client.map((p, v) => s.rel(p)+"="+v)}")
            } finally s.sync { for p <- column.reverse do { s.world.removeTileEntity(p); s.world.setBlockToAir(p) } }
        },

        scenario("frames: riders on a moving platform travel exactly one block with it") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -3, 0, 1, 0) ++ bar(s, -3, 0, 1, 1), frame)
            awaitCharge(s, rig)
            val ox = s.origin.getX; val oy = s.origin.getY; val oz = s.origin.getZ
            val item = restingItem(s, ox-1.5, oy+2.02, oz+.5)
            val centred = spawn(s, w => new EntityArmorStand(w, ox-.5, oy+2.0, oz+1.5))
            val onSeam = spawn(s, w => new EntityArmorStand(w, ox-2.5, oy+2.0, oz+1.0))
            s.ticks(15)
            val riders = Seq("item on one frame row" -> item, "armor stand on one frame row" -> centred, "armor stand on the seam between two frame rows" -> onSeam)
            val start = s.sync(riders.map((_, e) => (e.posX, e.posY)))
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            settle(s)
            s.ticks(6)
            val end = s.sync(riders.map((_, e) => (e.posX, e.posY, e.isDead)))
            for (((label, _), (x0, y0)), (x1, y1, dead)) <- riders.zip(start).zip(end) do {
                s.check(!dead, s"$label was lost during the move")
                s.check(x1-x0 > .8 && x1-x0 < 1.25, f"$label travelled ${x1-x0}%.2f blocks while the platform moved exactly 1")
                s.check(y1 > oy+1.9, f"$label fell off or into the platform: y $y0%.2f -> $y1%.2f")
            }
        },

        scenario("frames: an uncharged motor ignores redstone and a charged one needs a fresh pulse") { s =>
            // Generator beside the motor this time, fuelled through its GUI.
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST, generatorAt = s.at(0, 0, 1), fuel = false)
            fill(s, bar(s, -2, 0), frame)
            val before = snapshot(s)
            val built = above(s, before)
            s.ticks(10)
            checkStart(s, rig, false, s"an unpowered motor started moving (${powerReport(s, rig)})")
            s.ticks(20)
            expectUnchanged(s, before, "unpowered motor", Set(rig.trigger))
            s.check(!motor(s, rig).isCharged, "motor shows as charged without any power source")
            // Lever stays on while the generator is fuelled and the motor charges.
            // open() empties the held slot, so the dust is picked up once the GUI is open.
            s.open(rig.generator, EnumFacing.SOUTH)
            s.give(dust(16))
            s.shiftClick(s.playerSlot(st => st.getItem == dust(1).getItem && st.getItemDamage == dust(1).getItemDamage))
            s.close()
            val fuelled = s.sync { val g = s.tile[TileElectrotineGenerator](rig.generator); g.getStackInSlot(0).getCount+(if g.burnTimeRemaining > 0 then 1 else 0) }
            if !s.check(fuelled > 0, "shift-clicking electrotine dust in the generator GUI put no fuel into the generator") then
                s.sync(s.tile[TileElectrotineGenerator](rig.generator).setInventorySlotContents(0, dust(16)))
            s.home()
            awaitCharge(s, rig)
            s.ticks(20)
            s.check(s.leverOn(rig.trigger), "fixture: trigger lever is no longer on")
            expectUnchanged(s, before, "motor that became charged while its redstone input stayed on (only a rising edge may trigger)", Set(rig.trigger))
            s.check(motor(s, rig).isCharged, "charged motor does not show as charged on the server")
            clientEventually(s, 40, "the client's motor to show as charged")(mc => mc.world.getTileEntity(rig.mover) match {
                case m:TMotorTile => m.isCharged
                case _ => false
            })
            checkStart(s, rig, true, s"charged motor ignored a fresh pulse (${powerReport(s, rig)})")
            settle(s)
            expectShifted(s, before, built, EnumFacing.EAST, 1, "after the first powered pulse", Set(rig.trigger))
        },

        scenario("frames: each move costs charge and a bigger structure costs more") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            s.set(s.at(0, 1, 0), frame)
            awaitCharge(s, rig, 850)
            // Take the generator away so the motor's own charge is all there is.
            s.air(rig.generator)
            s.ticks(10)
            val idle0 = volts(s, rig); s.ticks(10); val idle1 = volts(s, rig)
            if math.abs(idle1-idle0) > .05 then s.note(f"an isolated, idle motor changed voltage by ${idle1-idle0}%.3f V in 10 ticks")
            def moveCost(label:String, cells:Int):Double = {
                val v0 = volts(s, rig)
                mustStart(s, rig, s"$label: motor did not start (${powerReport(s, rig)})")
                settle(s)
                val drop = v0-volts(s, rig)
                // 100 W + 10 W per descriptor cell each tick of a 16-tick move; one draw lowers the conductor by sqrt(P)/40 V.
                val perTick = math.sqrt(100+10*cells)/40
                s.check(drop > 12.5*perTick && drop < 17.5*perTick,
                    f"$label: move lowered the motor by $drop%.2f V, expected about ${16*perTick}%.2f V (16 ticks at ${100+10*cells} W)")
                drop
            }
            val small = moveCost("one frame (2 cells with its destination)", 2)
            s.air(s.at(1, 1, 0))
            fill(s, bar(s, -5, 0), frame)
            fill(s, bar(s, -5, 0, 2), Blocks.STONEBRICK.getDefaultState)
            s.ticks(4)
            val large = moveCost("six frames carrying six blocks (14 cells with destinations)", 14)
            s.check(large > small, f"a 12-block structure cost $large%.2f V, a single frame $small%.2f V")
        },

        scenario("frames: a motor that runs out of charge mid-move still finishes, then refuses the next pulse") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST, withGenerator = false)
            fill(s, bar(s, -2, 0), frame)
            // No way to drain a conductor quickly in play, so the last bit of charge is set directly.
            s.sync { motor(s, rig).cond.Vloc = 60.25 }
            s.ticks(3)
            val before = snapshot(s)
            val built = above(s, before)
            mustStart(s, rig, s"motor just above the 60 V threshold did not start (${powerReport(s, rig)})")
            settle(s)
            expectShifted(s, before, built, EnumFacing.EAST, 1, "move that ran out of charge", Set(rig.trigger))
            val v = volts(s, rig)
            s.check(v < 60.05, f"a move starting at 60.25 V left the motor at $v%.2f V; it did not pay for the move")
            val after = snapshot(s)
            checkStart(s, rig, false, f"motor at $v%.2f V (below the 60 V threshold) started another move")
            s.ticks(20)
            expectUnchanged(s, after, "pulse below the voltage threshold", Set(rig.trigger))
            clientMatches(s, "after a move that ran out of charge")
        },

        scenario("frames: breaking the motor mid-move leaves the structure in one consistent place") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -3, 0), frame)
            val chestAt = s.at(-2, 2, 0)
            val stocked = stockChest(s, chestAt)
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = above(s, before)
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            s.ticks(5)
            s.check(serverMoving(s), "fixture: the move was already over after five ticks")
            s.check(s.break(rig.mover), "could not break the motor during the move")
            settle(s)
            s.check(s.isAir(rig.mover), "the broken motor is still there")
            // Nothing cancels a running movement when its mover goes away, so the step completes.
            expectShifted(s, before - rig.mover, built, EnumFacing.EAST, 1, "after the motor was broken mid-move", Set(rig.trigger))
            s.check(sameStacks(stocked, chestContents(s, chestAt.east())), "chest contents changed when the motor was broken mid-move")
            s.check(s.dropCount(frameStack().getItem) == 0, s"frames were dropped when the motor was broken: ${s.drops}")
            clientMatches(s, "after the motor was broken mid-move")
        },

        scenario("frames: breaking a moving frame mid-move drops it once and leaves no ghost block") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -3, 0), frame)
            s.set(s.at(-1, 2, 0), Blocks.PLANKS)
            awaitCharge(s, rig)
            s.survival()
            val before = snapshot(s)
            val tail = s.at(-3, 1, 0)
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            s.ticks(5)
            s.check(serverMoving(s), "fixture: the move was already over after five ticks")
            s.hold(ItemStack.EMPTY)
            s.check(s.break(tail), "could not break a frame while it was moving")
            settle(s)
            val survivors = above(s, before) - tail
            expectShifted(s, before - tail, survivors, EnumFacing.EAST, 1, "after the tail frame was broken mid-move", Set(rig.trigger))
            val dropped = s.dropCount(frameStack().getItem)
            val standing = snapshot(s).values.count(_.getBlock == ProjectRedRelocation.blockFrame)
            s.check(dropped == 1, s"breaking one moving frame dropped $dropped frame items: ${s.drops}")
            s.check(standing+dropped == 4, s"four frames went in, $standing standing + $dropped dropped came out")
            clientMatches(s, "after a frame was broken mid-move")
        },

        scenario("frames: cutting the power mid-move lets the step finish cleanly") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST, generatorAt = s.at(0, 0, 1))
            fill(s, bar(s, -2, 0), frame)
            s.set(s.at(-2, 2, 0), Blocks.PLANKS)
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = above(s, before)
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            s.ticks(4)
            s.sync { s.tile[TileElectrotineGenerator](rig.generator).clear() }
            s.check(s.break(rig.generator), "could not break the generator during the move")
            settle(s)
            expectShifted(s, before - rig.generator, built, EnumFacing.EAST, 1, "after the generator was broken mid-move", Set(rig.trigger))
            s.check(!motor(s, rig).isMoving, "motor still reports working after the move")
            clientMatches(s, "after the generator was broken mid-move")
        },

        scenario("frames: a block placed in the way during the move cancels it without a trace") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = above(s, before)
            val destination = s.at(1, 1, 0)
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            s.ticks(5)
            // Clicking the east face of the leading frame puts a block exactly where that frame is heading.
            val placed = s.place(new ItemStack(Blocks.STONEBRICK), s.at(0, 1, 0), EnumFacing.EAST)
            if s.block(destination) != Blocks.STONEBRICK then {
                s.note(s"the player could not place a block into the destination of a moving frame (result $placed); nothing to cancel")
                settle(s)
                expectShifted(s, before, built, EnumFacing.EAST, 1, "move with an unplaceable destination", Set(rig.trigger))
            } else {
                settle(s)
                expectUnchanged(s, before + (destination -> Blocks.STONEBRICK.getDefaultState), "after a block was placed into the destination mid-move", Set(rig.trigger))
                s.check(!motor(s, rig).isMoving, "motor still reports working after its move was cancelled")
                clientEventually(s, 40, "the client to drop the cancelled moving structure")(mc => MovementManager.getWorldStructs(mc.world).structs.isEmpty)
                clientMatches(s, "after a cancelled move")
                // The placed block now touches the leading frame, so the next pulse takes it along.
                val stuck = snapshot(s)
                checkStart(s, rig, true, s"motor stayed stuck after a cancelled move (${powerReport(s, rig)})")
                settle(s)
                expectShifted(s, stuck, built + destination, EnumFacing.EAST, 1, "pulse after a cancelled move", Set(rig.trigger))
            }
        },

        scenario("frames: a chunk unload cancels the move and the reloaded motor moves it again") { s =>
            val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
            fill(s, bar(s, -2, 0), frame)
            val chestAt = s.at(-1, 2, 0)
            val stocked = stockChest(s, chestAt)
            awaitCharge(s, rig)
            val before = snapshot(s)
            val built = above(s, before)
            mustStart(s, rig, s"motor did not start (${powerReport(s, rig)})")
            s.ticks(5)
            // The unload handler itself; really unloading the chunk under the player cannot be driven reliably.
            s.sync { for chunk <- built.map(p => new ChunkPos(p)) do MovementManager.onChunkUnload(s.world, chunk) }
            s.check(!serverMoving(s), "a movement survived the unload of its chunk")
            s.ticks(4)
            expectUnchanged(s, before, "after the move was cancelled by a chunk unload", Set(rig.trigger))
            s.check(!motor(s, rig).isMoving, "motor still reports working after its move was cancelled")
            s.check(sameStacks(stocked, chestContents(s, chestAt)), "chest contents changed by a cancelled move")
            clientEventually(s, 40, "the client to drop the cancelled moving structure")(mc => MovementManager.getWorldStructs(mc.world).structs.isEmpty)
            clientMatches(s, "after a move cancelled by a chunk unload")
            // What a reload leaves behind: the motor restored from NBT with its lever still on.
            val voltsBefore = volts(s, rig)
            reloadTile(s, rig.mover)
            s.ticks(10)
            s.check(volts(s, rig) > voltsBefore-5, f"motor lost its charge over a save/reload: $voltsBefore%.1f V -> ${volts(s, rig)}%.1f V")
            s.check(!serverMoving(s), "a reloaded motor with its redstone input still on started moving by itself")
            checkStart(s, rig, true, s"reloaded motor ignored a fresh pulse (${powerReport(s, rig)})")
            settle(s)
            expectShifted(s, before, built, EnumFacing.EAST, 1, "pulse after cancel and reload", Set(rig.trigger))
            s.check(sameStacks(stocked, chestContents(s, chestAt.east())), "chest contents changed by the move after the reload")
            clientMatches(s, "after cancel, reload and a completed move")
        },

        scenario("frames: one block over the move limit does not move, exactly the limit does") { s =>
            val limit = s.sync(RelocationConfig.moveLimit)
            val stem = s.at(0, 1, 0)
            val seed = s.at(0, 2, 0)
            val box = (for y <- 2 to 5; x <- -Arena.Radius to Arena.Radius-2; z <- -Arena.Radius to Arena.Radius yield s.at(x, y, z))
                .sortBy(p => (math.abs(p.getX-seed.getX)+math.abs(p.getY-seed.getY)+math.abs(p.getZ-seed.getZ), p.getY, p.getX, p.getZ))
            if limit < 2 || limit > box.size then s.note(s"skipped: configured move limit $limit does not fit the arena (${box.size} cells)")
            else {
                val rig = buildMover(s, s.at(0, 0, 0), Motor, EnumFacing.UP, EnumFacing.EAST)
                // Stem plus `limit` slab frames: one block too many. Any prefix of the distance-sorted box is connected.
                val slab = box.take(limit)
                s.sync { s.world.setBlockState(stem, frame, 2); for p <- slab do s.world.setBlockState(p, frame, 2) }
                awaitCharge(s, rig, 900)
                val tooMany = resolve(s, rig).size
                s.must(tooMany == limit+1, s"fixture: built ${limit+1} connected frames, the frames resolve $tooMany")
                val before = snapshot(s)
                checkStart(s, rig, false, s"a structure of ${limit+1} blocks moved although the limit is $limit")
                s.ticks(24)
                expectUnchanged(s, before, s"${limit+1} blocks with a limit of $limit", Set(rig.trigger))
                val ghost = clientMoving(s)
                s.check(!motor(s, rig).isMoving && !ghost, "a refused oversize move left moving state behind")
                s.air(slab.last)
                s.ticks(2)
                val atLimit = snapshot(s)
                val built = above(s, atLimit)
                s.must(built.size == limit, s"fixture: ${built.size} blocks left after removing one, expected $limit")
                checkStart(s, rig, true, s"a structure of exactly $limit blocks (the limit) did not move (${powerReport(s, rig)})")
                settle(s)
                expectShifted(s, atLimit, built, EnumFacing.EAST, 1, s"after moving exactly $limit blocks", Set(rig.trigger))
                clientMatches(s, s"after moving exactly $limit blocks")
            }
        },

        scenario("frames: survival placement consumes frames and movers, breaking returns them, a screwdriver turns the motor") { s =>
            s.survival()
            val spots = Seq(s.at(3, 0, 0), s.at(4, 0, 0), s.at(5, 0, 0))
            s.hold(frameStack(3))
            for p <- spots do s.check(s.use(p.down(), EnumFacing.UP) == EnumActionResult.SUCCESS, s"could not place a frame at ${s.rel(p)}")
            s.check(s.held.isEmpty, s"three frame placements left ${s.held} in hand")
            s.check(spots.forall(p => s.block(p) == ProjectRedRelocation.blockFrame), "not all three frames were placed")
            s.hold(ItemStack.EMPTY)
            s.check(s.break(spots(1)), "breaking a frame by hand reported failure")
            s.ticks(2)
            s.check(s.isAir(spots(1)), "the broken frame is still there")
            s.check(s.dropCount(frameStack().getItem) == 1, s"breaking one frame dropped ${s.drops}")
            s.clearDrops()
            // A frame added around an existing framed wire shares its block space.
            val shared = s.at(7, 0, 0)
            s.creative()
            s.check(s.place(WireDef.RED_ALLOY.makeFramedStack, shared.down(), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not place a framed wire on the floor")
            s.survival()
            s.hold(frameStack(2))
            val joined = s.use(shared, EnumFacing.UP, new Vec3d(.5, .9, .5))
            val sharedParts = s.sync(parts(s.world, shared))
            s.check(sharedParts.size == 2 && sharedParts.contains(FramePart.partType.toString), s"frame did not join the framed wire's block space (result $joined, parts ${sharedParts.mkString("+")})")
            s.check(s.held.getCount == 1 || sharedParts.size != 2, s"adding a frame to a framed wire left ${s.held} of 2 frames in hand")

            // Movers: placed from above, the front points up at the player.
            val motorAt = s.at(0, 0, 0)
            // A survival player does not hover, so stand on a block beside the target: still "above" for the facing rule.
            s.set(motorAt.east(), Blocks.STONEBRICK)
            s.teleport(motorAt.getX+1.5, motorAt.getY+1.0, motorAt.getZ+.5, 90, 60)
            s.hold(moverStack(Motor, 2))
            s.check(s.use(motorAt.down(), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not place a frame motor on the floor")
            s.check(s.held.getCount == 1, s"placing one motor left ${s.held} of 2 in hand")
            val m = s.tile[TMotorTile](motorAt)
            s.check(m.side == 0, s"a motor placed from above has its front on side ${m.side^1}, expected up (1)")
            s.hold(new ItemStack(ProjectRedCore.itemScrewdriver))
            val first = s.sync(m.getMoveDir)
            val turns = for _ <- 1 to 4 yield { s.use(motorAt, EnumFacing.SOUTH, sneak = true); s.sync(m.getMoveDir) }
            s.check(turns.distinct.size == 4 && turns.last == first && turns.forall(d => d != m.side && d != (m.side^1)),
                s"four sneak-clicks with a screwdriver cycled the motor's direction through $turns starting at $first; expected the four directions around its front, ending where it began")
            val sideBefore = s.sync(m.side)
            s.use(motorAt, EnumFacing.SOUTH)
            s.check(m.side != sideBefore, s"a plain screwdriver click did not turn the motor's front (side stays $sideBefore)")
            val actuatorAt = s.at(0, 0, 3)
            s.set(actuatorAt.east(), Blocks.STONEBRICK)
            s.teleport(actuatorAt.getX+1.5, actuatorAt.getY+1.0, actuatorAt.getZ+.5, 90, 60)
            s.hold(moverStack(Actuator, 1))
            s.check(s.use(actuatorAt.down(), EnumFacing.UP) == EnumActionResult.SUCCESS, "could not place a frame actuator on the floor")
            s.check(s.held.isEmpty, s"placing the only actuator left ${s.held} in hand")
            val a = s.tile[TMotorTile](actuatorAt)
            s.check(a.getMoveDir == (a.side^1) && a.side == 0, s"an actuator placed from above pushes towards ${EnumFacing.byIndex(a.getMoveDir)}, expected up")
            s.home()
            // Stone machines need a pickaxe to drop; only assert the drop when the pack lets this pickaxe harvest it.
            s.hold(new ItemStack(Items.DIAMOND_PICKAXE))
            for (pos, meta, label) <- Seq((motorAt, Motor, "motor"), (actuatorAt, Actuator, "actuator")) do {
                val harvestable = s.sync(net.minecraftforge.common.ForgeHooks.canHarvestBlock(ProjectRedExpansion.machine2, s.player, s.world, pos))
                s.clearDrops()
                s.check(s.break(pos), s"breaking the $label reported failure")
                s.ticks(2)
                val dropped = s.drops.filter(d => d.getItem == moverStack(meta).getItem && d.getItemDamage == meta).map(_.getCount).sum
                if harvestable then s.check(dropped == 1, s"breaking the $label with a diamond pickaxe dropped $dropped of it: ${s.drops}")
                else s.note(s"a diamond pickaxe cannot harvest the $label in this pack; it dropped $dropped")
            }
        },

        scenario("frames: frame, motor and actuator recipes and names resolve") { s =>
            val wanted = Seq(
                ("projectred-relocation:frame", frameStack(8)),
                ("projectred-expansion:device/frame_motor", moverStack(Motor)),
                ("projectred-expansion:device/frame_actuator", moverStack(Actuator)))
            for (id, output) <- wanted do {
                val recipe = s.sync(ForgeRegistries.RECIPES.getValue(new ResourceLocation(id)))
                if s.check(recipe != null, s"recipe $id is not registered (or was removed by a pack script)") then {
                    val result = recipe.getRecipeOutput
                    s.check(result.getItem == output.getItem && result.getItemDamage == output.getItemDamage && result.getCount == output.getCount,
                        s"recipe $id makes $result, expected $output")
                    val empty = recipe.getIngredients.asScala.zipWithIndex.collect {
                        case (ing, i) if ing != net.minecraft.item.crafting.Ingredient.EMPTY && ing.getMatchingStacks.isEmpty => i
                    }
                    s.check(empty.isEmpty, s"recipe $id has ingredients that match no item at slots ${empty.mkString(",")}")
                }
                val name = output.getDisplayName
                s.check(!name.contains("projectred") && !name.endsWith(".name") && !name.startsWith("tile."), s"untranslated name for $output: $name")
            }
            val names = wanted.map(_._2.getDisplayName)
            s.check(names.distinct.size == names.size, s"frame, motor and actuator do not have distinct names: $names")
        },

        scenario("frames: a block mid-move collides where it is drawn and its descriptor reports each status") { s =>
            val cell = s.at(0, 1, 0)
            s.set(cell, Blocks.STONE)
            val received = new java.util.concurrent.atomic.AtomicReference[IMovementDescriptor]()
            // The relocator keeps callbacks weakly; this local keeps it alive for the whole scenario.
            val callback = new IMovementCallback {
                override def setDescriptor(d:IMovementDescriptor):Unit = received.set(d)
                override def onMovementStarted():Unit = ()
                override def onMovementFinished():Unit = ()
            }
            val started = s.sync {
                val r = ProjectRedAPI.relocationAPI.getRelocator
                r.push()
                try {
                    r.setWorld(s.world); r.setDirection(EnumFacing.UP.ordinal); r.setSpeed(1/40D)
                    r.setCallback(callback); r.addBlock(cell)
                    r.execute()
                } finally r.pop()
            }
            s.must(started, "the relocator refused to lift a lone stone block one block up")
            val desc = received.get
            s.must(desc != null, "the movement callback never received a descriptor")
            s.check(s.sync(desc.getStatus) == IMovementDescriptor.MovementStatus.MOVING, s"a running move reports ${desc.getStatus}, expected MOVING")
            s.eventually(80, "the lift to pass the half-way mark")(desc.getProgress >= .4)

            val probe = new AxisAlignedBB(cell.getX-.5, cell.getY-.5, cell.getZ-.5, cell.getX+1.5, cell.getY+2.5, cell.getZ+1.5)
            def near(a:Double, b:Double) = math.abs(a-b) < 1e-6
            def judge(side:String, progress:Option[Double], boxes:Seq[AxisAlignedBB]):Unit = progress match {
                case None => s.check(false, s"$side has no moving structure half-way through the lift")
                case Some(p) =>
                    val y = cell.getY.toDouble
                    s.check(boxes.exists(b => near(b.minY, y+p) && near(b.maxY, y+1+p)),
                        f"$side: no collision box at the block's animated height ${p}%.3f; boxes ${boxes.map(b => f"${b.minY-y}%.3f..${b.maxY-y}%.3f").mkString(", ")}")
                    s.check(p < 1e-6 || !boxes.exists(b => near(b.minY, y) && near(b.maxY, y+1)),
                        f"$side: the moving block still collides in its source cell at progress ${p}%.3f")
            }
            val (sp, sboxes) = s.sync {
                (MovementManager.getWorldStructs(s.world).structs.headOption.map(_.progress), s.world.getCollisionBoxes(null, probe).asScala.toSeq)
            }
            judge("server", sp, sboxes)
            val (cp, cboxes) = s.client { mc =>
                val structs = MovementManager.getWorldStructs(mc.world).structs
                (structs.headOption.map(_.progress), mc.world.getCollisionBoxes(null, probe).asScala.toSeq)
            }
            judge("client", cp, cboxes)

            settle(s)
            s.check(s.block(cell.up()) == Blocks.STONE && s.isAir(cell), "the stone did not end up one block higher")
            s.check(s.sync(desc.getStatus) == IMovementDescriptor.MovementStatus.FINISHED, s"a completed move reports ${desc.getStatus}, expected FINISHED")
            s.check(!s.sync(desc.isMoving), "a completed move still reports isMoving")
            val after = s.sync(s.world.getCollisionBoxes(null, probe).asScala.toSeq)
            s.check(after.exists(b => near(b.minY, cell.getY+1D) && near(b.maxY, cell.getY+2D)) && !after.exists(b => near(b.minY, cell.getY.toDouble)),
                s"collision after the move does not match the block's new cell: ${after.map(b => b.minY-cell.getY).mkString(", ")}")
            s.sync { s.world.setBlockToAir(cell.up()) }
        }
    )
}
