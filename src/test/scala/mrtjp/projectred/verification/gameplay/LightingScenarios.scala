package mrtjp.projectred.verification.gameplay

import codechicken.microblock.{BlockMicroMaterial, FaceMicroFactory, ItemMicroPart, MicroMaterialRegistry}
import codechicken.microblock.handler.MicroblockProxy
import codechicken.multipart.{BlockMultipart, TMultiPart, TickScheduler, TileMultipart}
import mrtjp.projectred.ProjectRedIllumination
import mrtjp.projectred.core.TFaceConnectable
import mrtjp.projectred.illumination.*
import mrtjp.projectred.transmission.WireDef
import net.minecraft.block.BlockDirectional
import net.minecraft.client.Minecraft
import net.minecraft.init.{Blocks, Items}
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.{BlockPos, Vec3d}
import net.minecraft.world.{EnumSkyBlock, World}

/**
  * Lamps, multipart lights, Illumar buttons and the Smart Lamp, built and switched the way a player
  * decorates and wires a base.
  *
  * Every scene helper hops to the server thread and waits for the next tick, so values that are
  * already known are recorded with [[expect]] instead of `Scene.check`.
  */
object LightingScenarios extends ScenarioSuite {
    /** Block light next to a level-15 source is 14; these leave room for the pack's light engine. */
    private val Lit = 12
    private val Dark = 3

    private final case class Family(name:String, factory:LightFactory) {
        def stack(colour:Int, inverted:Boolean):ItemStack =
            if inverted then factory.makeInvStack(colour) else factory.makeStack(colour)
    }
    private def families = Seq(Family("lantern", LightFactoryLantern), Family("fixture", LightFactoryFixture),
        Family("fallout light", LightFactoryFallout), Family("cage light", LightFactoryCage))
    private def family(name:String) = families.find(_.name == name).get

    private def lampItem = ProjectRedIllumination.itemBlockLamp
    private def lampStack(meta:Int) = new ItemStack(lampItem, 1, meta)
    private def smartLampStack = new ItemStack(ProjectRedIllumination.itemBlockSmartLamp)
    private def redAlloy = WireDef.RED_ALLOY.makeStack
    private def insulated(colour:Int) = WireDef.INSULATED_WIRES(colour).makeStack
    private def bundled = WireDef.BUNDLED_N.makeStack

    // ---- small helpers -----------------------------------------------------------------------

    /** Records a failure for a value that was already read; no server hop. */
    private def expect(s:Scene, condition:Boolean, message: => String):Boolean = {
        if !condition then s.failures += message
        condition
    }
    private def desc(stack:ItemStack):String =
        if stack.isEmpty then "nothing" else s"${stack.getCount}x ${stack.getItem.getRegistryName}@${stack.getItemDamage}"
    private def word(on:Boolean) = if on then "lit" else "dark"

    /** Like `Scene.eventually`, but the condition is read on the client thread. */
    private def clientEventually(s:Scene, max:Int, what: => String)(condition:Minecraft => Boolean):Boolean = {
        val deadline = Runner.tick+max
        while !s.client(condition) do {
            if Runner.tick >= deadline then { s.failures += s"timed out after $max ticks waiting for the client: $what"; return false }
            Thread.sleep(10)
        }
        true
    }

    private def partsIn(world:World, pos:BlockPos):Seq[TMultiPart] =
        if world == null then Nil
        else world.getTileEntity(pos) match {
            case t:TileMultipart => t.partList.toSeq
            case _ => Nil
        }
    /** Lit state of whatever light lives at `pos`: lamp, smart lamp, or the first light part. */
    private def litAt(world:World, pos:BlockPos):Option[Boolean] =
        if world == null then None
        else world.getTileEntity(pos) match {
            case l:TileLamp => Some(l.isOn)
            case l:TileSmartLamp => Some(l.isOn)
            case t:TileMultipart => t.partList.collectFirst { case l:ILight => l.isOn }
            case _ => None
        }
    private def serverLit(s:Scene, pos:BlockPos):Option[Boolean] = s.sync(litAt(s.world, pos))
    private def clientLit(s:Scene, pos:BlockPos):Option[Boolean] = s.client(mc => litAt(mc.world, pos))

    /** Waits for the server's and then the client's copy of the light at `pos` to be on/off. */
    private def expectLit(s:Scene, what:String, pos:BlockPos, on:Boolean, max:Int = 40):Unit = {
        s.eventually(max, s"$what at ${s.rel(pos)} to be ${word(on)} on the server (is ${serverLit(s, pos)})")(litAt(s.world, pos).contains(on))
        clientEventually(s, max, s"$what at ${s.rel(pos)} to be ${word(on)} in the client world (is ${clientLit(s, pos)})")(mc => litAt(mc.world, pos).contains(on))
    }
    private def blockLight(world:World, pos:BlockPos):Int = if world == null then -1 else world.getLightFor(EnumSkyBlock.BLOCK, pos)
    /** Waits for the block light at `pos` to be bright/dark in the server world and in the client world. */
    private def expectLight(s:Scene, what:String, pos:BlockPos, bright:Boolean, max:Int = 100, background:Int = 0):Unit = {
        val dark = math.max(Dark, background)
        def ok(v:Int) = if bright then v >= Lit else v >= 0 && v <= dark
        val want = if bright then s">= $Lit" else s"<= $dark"
        s.eventually(max, s"server block light $what at ${s.rel(pos)} to be $want (is ${s.light(pos)})")(ok(blockLight(s.world, pos)))
        clientEventually(s, max, s"client block light $what at ${s.rel(pos)} to be $want (is ${s.client(mc => blockLight(mc.world, pos))})")(mc => ok(blockLight(mc.world, pos)))
    }

    /**
      * Block light at `pos` while the arena is still empty. Dark checks are made against this, because the arena is
      * not guaranteed to start dark; when it does not, the brightest cell is noted so the source can be found.
      */
    private def background(s:Scene, pos:BlockPos):Int = {
        s.ticks(4)
        val here = s.light(pos)
        if here > Dark then {
            val (level, where, block) = s.sync {
                val cells = for x <- -14 to 14; y <- -1 to 6; z <- -14 to 14 yield s.at(x, y, z)
                val top = cells.maxBy(c => blockLight(s.world, c))
                (blockLight(s.world, top), top, s.world.getBlockState(top).getBlock.getRegistryName)
            }
            s.note(s"the empty arena already has block light $here at ${s.rel(pos)}; brightest cell is $level at ${s.rel(where)} ($block)")
        }
        expect(s, here <= Lit-3, s"the empty arena has block light $here at ${s.rel(pos)}, too bright to tell a lit light from a dark one")
        here
    }

    private def placeOnFloor(s:Scene, stack:ItemStack, pos:BlockPos):EnumActionResult = s.place(stack, pos.down(), EnumFacing.UP)
    private def lampAt(s:Scene, pos:BlockPos):Option[(Int, Boolean, Boolean)] = s.sync {
        s.world.getTileEntity(pos) match {
            case l:TileLamp => Some((l.getColor, l.getInverted, l.isOn))
            case _ => None
        }
    }
    /** Places a lamp on the floor and reports anything but a correctly coloured lamp. */
    private def buildLamp(s:Scene, meta:Int, pos:BlockPos):Unit = {
        val result = placeOnFloor(s, lampStack(meta), pos)
        val found = lampAt(s, pos)
        expect(s, result == EnumActionResult.SUCCESS && found.map(l => (l._1, l._2)).contains((meta%16, meta > 15)),
            s"placing lamp meta $meta at ${s.rel(pos)} gave $result and (colour, inverted, lit) = $found")
    }

    private def lightPart(world:World, pos:BlockPos):Option[BaseLightPart] = partsIn(world, pos).collectFirst { case l:BaseLightPart => l }
    /** (part type, colour, mount side, inverted, lit) of the light part at `pos`. */
    private def lightInfo(s:Scene, pos:BlockPos):Option[(String, Int, Int, Boolean, Boolean)] =
        s.sync(lightPart(s.world, pos).map(describe))
    private def describe(l:BaseLightPart) = (l.getType.toString, l.getColor, l.getSide, l.isInverted, l.isOn)
    /** Places a light against `face` of `support` and reports a missing or wrong part. */
    private def buildLight(s:Scene, family:Family, colour:Int, inverted:Boolean, support:BlockPos, face:EnumFacing):BlockPos = {
        val space = support.offset(face)
        val result = s.place(family.stack(colour, inverted), support, face)
        val found = lightInfo(s, space)
        expect(s, result == EnumActionResult.SUCCESS && found.map(l => (l._1, l._2, l._3, l._4)).contains((family.factory.getType.toString, colour, face.getOpposite.getIndex, inverted)),
            s"placing ${family.name} colour $colour inverted=$inverted on the ${face.getName} face of ${s.rel(support)} gave $result and part $found")
        space
    }

    private def button(world:World, pos:BlockPos):Option[LightButtonPart] = partsIn(world, pos).collectFirst { case b:LightButtonPart => b }
    /** (colour, inverted, pressed, lit) of the Illumar button at `pos`. */
    private def buttonInfo(s:Scene, pos:BlockPos):Option[(Int, Boolean, Boolean, Boolean)] =
        s.sync(button(s.world, pos).map(b => (b.getColor, b.inverted, b.pressed(), b.isOn)))

    private def centre(pos:BlockPos) = new Vec3d(pos.getX+.5, pos.getY+.5, pos.getZ+.5)
    private def towards(face:EnumFacing) = new Vec3d(face.getDirectionVec)
    /** Eye and target for looking at a part in `space` that is mounted on its `mount` side, from the open side. */
    private def view(space:BlockPos, mount:EnumFacing):(Vec3d, Vec3d) =
        (centre(space).add(towards(mount.getOpposite).scale(2.0)), centre(space).add(towards(mount).scale(.45)))
    private def breakPart(s:Scene, space:BlockPos, mount:EnumFacing):Boolean = {
        val (eye, target) = view(space, mount)
        s.breakLooking(eye, target)
    }
    /** Empty-handed right click on the part in `space`; true when the ray really hit that space. */
    private def clickPart(s:Scene, space:BlockPos, mount:EnumFacing, sneak:Boolean = false):Boolean = {
        s.hold(ItemStack.EMPTY)
        val (eye, target) = view(space, mount)
        val (hit, _) = s.useLooking(eye, target, sneak)
        expect(s, hit != null && hit.getBlockPos == space, s"looking at the part in ${s.rel(space)} hit ${if hit == null then "nothing" else s.rel(hit.getBlockPos)} instead")
    }

    /** Checks the item entities in the arena against `expected`, by item, damage and total count. */
    private def expectDrops(s:Scene, what:String, expected:Seq[ItemStack]):Unit = {
        val found = s.drops
        def tally(stacks:Seq[ItemStack]) = stacks.groupMapReduce(d => (d.getItem, d.getItemDamage))(_.getCount)(_+_)
        expect(s, tally(found) == tally(expected), s"$what: expected drops [${expected.map(desc).mkString(", ")}] but found [${found.map(desc).mkString(", ")}]")
    }

    /** The parts a multipart tile would have after being written to NBT and read back, detached from the world. */
    private def reloadedParts(s:Scene, pos:BlockPos):Seq[TMultiPart] = s.sync {
        s.world.getTileEntity(pos) match {
            case t:TileMultipart =>
                val fresh = TileMultipart.createFromNBT(t.writeToNBT(new NBTTagCompound))
                if fresh == null then Nil else fresh.partList.toSeq
            case _ => Nil
        }
    }

    /** The sixteen bundled channel levels a Smart Lamp holds; empty when there is no Smart Lamp. */
    private def channels(world:World, pos:BlockPos):Seq[Int] =
        if world == null then Nil
        else world.getTileEntity(pos) match {
            case l:TileSmartLamp => l.signal.toSeq.map(_ & 0xFF)
            case _ => Nil
        }
    /** True when exactly the channels in `on` carry a strong signal and all others are zero. */
    private def onlyChannels(levels:Seq[Int], on:Set[Int]):Boolean =
        levels.size == 16 && levels.zipWithIndex.forall { case (v, i) => if on(i) then v >= 230 else v == 0 }
    private def expectChannels(s:Scene, what:String, pos:BlockPos, on:Set[Int], max:Int = 40):Unit = {
        s.eventually(max, s"$what: Smart Lamp at ${s.rel(pos)} to carry only channels ${on.toSeq.sorted} (levels ${s.sync(channels(s.world, pos))})")(onlyChannels(channels(s.world, pos), on))
        clientEventually(s, max, s"$what: client Smart Lamp at ${s.rel(pos)} to carry only channels ${on.toSeq.sorted} (levels ${s.client(mc => channels(mc.world, pos))})")(mc => onlyChannels(channels(mc.world, pos), on))
    }
    /** Lays a wire against `face` of `support`, as a player clicking that face. */
    private def wireOn(s:Scene, stack:ItemStack, support:BlockPos, face:EnumFacing):BlockPos = {
        val space = support.offset(face)
        val result = s.place(stack, support, face)
        s.check(result == EnumActionResult.SUCCESS && BlockMultipart.getPart(s.world, space, face.getOpposite.getIndex) != null,
            s"could not place ${stack.getDisplayName} on the ${face.getName} face of ${s.rel(support)} (result $result)")
        space
    }

    val scenarios:Seq[Scenario] = Seq(
        // ---- Illumar lamps -------------------------------------------------------------------

        scenario("lighting: all 32 Illumar lamps place from their item in survival and break back into the same item") { s =>
            val spots = for meta <- 0 until 32 yield (meta, s.at(-8+meta%16, 0, if meta < 16 then -2 else 2))
            s.survival()
            for (meta, pos) <- spots do {
                val result = placeOnFloor(s, lampStack(meta), pos)
                val (held, isLamp, found) = s.sync((s.player.getHeldItemMainhand.copy(), s.world.getBlockState(pos).getBlock == ProjectRedIllumination.blockLamp, lampAt(s, pos)))
                expect(s, result == EnumActionResult.SUCCESS && isLamp, s"lamp meta $meta: placement returned $result, lamp block present: $isLamp")
                expect(s, held.isEmpty, s"lamp meta $meta: survival placement left ${desc(held)} in hand")
                // Neighbouring lamps give no power, so a normal lamp starts dark and an inverted one lit.
                expect(s, found.contains((meta%16, meta > 15, meta > 15)),
                    s"lamp meta $meta: expected (colour, inverted, lit) = ${(meta%16, meta > 15, meta > 15)}, found $found")
            }
            s.ticks(4)
            for (meta, pos) <- spots do {
                // Lamps need no tool: bare hands and a shovel must both return the item.
                val tool = if meta%2 == 0 then ItemStack.EMPTY else new ItemStack(Items.WOODEN_SHOVEL)
                s.clearDrops()
                s.hold(tool)
                val broke = s.break(pos)
                val (gone, drops) = s.sync((s.world.isAirBlock(pos), s.drops))
                expect(s, broke && gone, s"lamp meta $meta: breaking with ${desc(tool)} returned $broke, block removed: $gone")
                expect(s, drops.size == 1 && drops.head.getItem == lampItem && drops.head.getItemDamage == meta && drops.head.getCount == 1,
                    s"lamp meta $meta broken with ${desc(tool)}: expected one ${desc(lampStack(meta))}, dropped [${drops.map(desc).mkString(", ")}]")
            }
        },

        scenario("lighting: lamps and inverted lamps follow a lever, redstone block, vanilla dust, red alloy wire and a powered block") { s =>
            final case class Rig(name:String, normal:BlockPos, inverted:BlockPos, power:Boolean => Unit)
            def leverRig(name:String, z:Int, lever:BlockPos, arm:Int)(build: => Unit):Rig = {
                buildLamp(s, 1, s.at(arm, 0, z)); buildLamp(s, 16+10, s.at(-arm, 0, z))
                build
                Rig(name, s.at(arm, 0, z), s.at(-arm, 0, z), on => s.setLever(lever, on))
            }
            val rigs = Seq(
                leverRig("lever beside the lamp", -8, s.at(0, 0, -8), 1) { s.lever(s.at(0, 0, -8)) },
                {
                    buildLamp(s, 4, s.at(1, 0, -4)); buildLamp(s, 16+14, s.at(-1, 0, -4))
                    Rig("redstone block beside the lamp", s.at(1, 0, -4), s.at(-1, 0, -4), on => s.redstoneBlock(s.at(0, 0, -4), on))
                },
                leverRig("vanilla dust running into the lamp", 0, s.at(0, 0, 0), 3) {
                    s.lever(s.at(0, 0, 0))
                    for x <- Seq(-2, -1, 1, 2) do s.set(s.at(x, 0, 0), Blocks.REDSTONE_WIRE)
                },
                leverRig("red alloy wire running into the lamp", 4, s.at(0, 0, 4), 3) {
                    s.lever(s.at(0, 0, 4))
                    for x <- Seq(-2, -1, 1, 2) do {
                        val result = placeOnFloor(s, redAlloy, s.at(x, 0, 4))
                        expect(s, result == EnumActionResult.SUCCESS, s"could not lay red alloy wire at ${s.rel(s.at(x, 0, 4))} ($result)")
                    }
                },
                leverRig("lever on a block next to the lamp", 8, s.at(0, 1, 8), 1) {
                    s.set(s.at(0, 0, 8), Blocks.STONE)
                    s.lever(s.at(0, 1, 8))
                }
            )
            s.ticks(6)
            for rig <- rigs do {
                expectLit(s, s"${rig.name}: unpowered normal lamp", rig.normal, false)
                expectLit(s, s"${rig.name}: unpowered inverted lamp", rig.inverted, true)
            }
            for rig <- rigs do {
                rig.power(true)
                expectLit(s, s"${rig.name}: powered normal lamp", rig.normal, true)
                expectLit(s, s"${rig.name}: powered inverted lamp", rig.inverted, false)
            }
            s.screenshot("powered")
            for rig <- rigs do {
                rig.power(false)
                expectLit(s, s"${rig.name}: normal lamp after power was removed", rig.normal, false)
                expectLit(s, s"${rig.name}: inverted lamp after power was removed", rig.inverted, true)
            }
        },

        scenario("lighting: a lit lamp brightens the room and leaves no light behind when switched off or broken") { s =>
            val lamp = s.at(0, 0, 0); val above = lamp.up(); val lever = s.at(1, 0, 0)
            val inverted = s.at(0, 0, 5); val aboveInverted = inverted.up(); val lever2 = s.at(1, 0, 5)
            val base = background(s, above); val baseInverted = background(s, aboveInverted)
            buildLamp(s, 4, lamp)
            s.lever(lever)
            expectLight(s, "above an unpowered lamp", above, false, background = base)
            s.flip(lever)
            expectLit(s, "lamp", lamp, true)
            expectLight(s, "above the lit lamp", above, true)
            s.note(s"lit lamp: block light ${s.light(lamp)} at the lamp, ${s.light(above)} above it, ${s.light(lamp.up(3))} three blocks up")
            s.flip(lever)
            expectLight(s, "above the lamp after the lever was released", above, false, background = base)
            s.flip(lever)
            expectLight(s, "above the relit lamp", above, true)
            s.check(s.break(lamp), "breaking the lit lamp reported failure")
            expectLight(s, "where a lit lamp was broken", above, false, background = base)
            s.setLever(lever, false)

            // An inverted lamp shines from the moment it is placed.
            buildLamp(s, 16+11, inverted)
            expectLight(s, "above a freshly placed inverted lamp", aboveInverted, true)
            s.lever(lever2)
            s.flip(lever2)
            expectLit(s, "powered inverted lamp", inverted, false)
            expectLight(s, "above the powered inverted lamp", aboveInverted, false, background = baseInverted)
            s.flip(lever2)
            expectLight(s, "above the inverted lamp once power is gone", aboveInverted, true)
        },

        scenario("lighting: lamps keep colour and lit state through save and load and still switch afterwards") { s =>
            // (meta, x, powered) -> lit normal, lit inverted, dark inverted, dark normal
            val cases = Seq((2, -6, true), (16+9, -2, false), (16+13, 2, true), (0, 6, false))
            for (meta, x, powered) <- cases do {
                buildLamp(s, meta, s.at(x, 0, 0))
                if powered then s.redstoneBlock(s.at(x, 0, 1))
            }
            for (meta, x, powered) <- cases do expectLit(s, s"lamp meta $meta", s.at(x, 0, 0), powered != (meta > 15))
            for (meta, x, powered) <- cases do {
                val pos = s.at(x, 0, 0)
                val live = lampAt(s, pos)
                // What a chunk reload does: write the tile, build a new one from the tag, put it in the world.
                val loaded = s.sync {
                    val tag = s.world.getTileEntity(pos).writeToNBT(new NBTTagCompound)
                    TileEntity.create(s.world, tag) match {
                        case fresh:TileLamp =>
                            val state = (fresh.getColor, fresh.getInverted, fresh.isOn)
                            s.world.setTileEntity(pos, fresh)
                            Some(state)
                        case _ => None
                    }
                }
                expect(s, live.isDefined && loaded == live, s"lamp meta $meta: (colour, inverted, lit) was $live before saving and $loaded after loading")
            }
            s.ticks(10)
            for (meta, x, powered) <- cases do {
                val pos = s.at(x, 0, 0)
                expect(s, lampAt(s, pos).contains((meta%16, meta > 15, powered != (meta > 15))),
                    s"lamp meta $meta changed a few ticks after loading: ${lampAt(s, pos)}")
            }
            // The reloaded lamps must still follow their inputs.
            for (meta, x, powered) <- cases do s.redstoneBlock(s.at(x, 0, 1), !powered)
            for (meta, x, powered) <- cases do expectLit(s, s"reloaded lamp meta $meta after its input flipped", s.at(x, 0, 0), powered == (meta > 15))
        },

        scenario("lighting: a piston pushing against a lamp leaves exactly one lamp in a consistent state") { s =>
            // (z, meta): an inverted lamp that is lit, and a normal lamp lit by a lever beside its starting spot.
            val rigs = Seq((-3, 16+5), (3, 2))
            for (z, meta) <- rigs do {
                buildLamp(s, meta, s.at(1, 0, z))
                s.set(s.at(0, 0, z), Blocks.PISTON.getDefaultState.withProperty(BlockDirectional.FACING, EnumFacing.EAST))
            }
            s.lever(s.at(1, 0, 4)); s.flip(s.at(1, 0, 4))
            for (z, meta) <- rigs do expectLit(s, s"lamp meta $meta before the push", s.at(1, 0, z), true)
            s.clearDrops()
            for (z, _) <- rigs do s.redstoneBlock(s.at(-1, 0, z))
            s.ticks(20)
            for (z, meta) <- rigs do {
                val candidates = (1 to 3).map(s.at(_, 0, z))
                val (blocks, tiles) = s.sync {
                    (candidates.filter(p => s.world.getBlockState(p).getBlock == ProjectRedIllumination.blockLamp),
                        candidates.flatMap(p => s.world.getTileEntity(p) match {
                            case l:TileLamp => Some((p, l.getColor, l.getInverted))
                            case _ => None
                        }))
                }
                val dropped = s.drops.filter(d => d.getItem == lampItem && d.getItemDamage == meta).map(_.getCount).sum
                s.note(s"lamp meta $meta after the piston fired: lamp blocks at ${blocks.map(s.rel)}, dropped items $dropped, piston extended: ${s.sync(s.world.getBlockState(s.at(0, 0, z)).getValue(net.minecraft.block.BlockPistonBase.EXTENDED))}")
                expect(s, blocks.size+dropped == 1, s"lamp meta $meta: expected exactly one lamp (placed or dropped) after the push, found blocks at ${blocks.map(s.rel)} and $dropped dropped")
                expect(s, tiles.map(_._1) == blocks && tiles.forall(t => t._2 == meta%16 && t._3 == (meta > 15)),
                    s"lamp meta $meta: lamp blocks at ${blocks.map(s.rel)} but lamp tiles ${tiles.map(t => (s.rel(t._1), t._2, t._3))} (position, colour, inverted)")
                for pos <- blocks do {
                    s.eventually(40, s"lamp meta $meta at ${s.rel(pos)} to match its redstone input after the push (lit ${serverLit(s, pos)}, powered ${s.powered(pos)})") {
                        litAt(s.world, pos).contains((meta > 15) != s.world.isBlockPowered(pos))
                    }
                    val server = serverLit(s, pos)
                    clientEventually(s, 40, s"client lamp meta $meta at ${s.rel(pos)} to agree with the server ($server) after the push (client ${clientLit(s, pos)})")(mc => litAt(mc.world, pos) == server)
                }
            }
        },

        // ---- multipart lights ----------------------------------------------------------------

        scenario("lighting: every light family mounts on all six faces in survival and breaks back into its own item") { s =>
            s.survival()
            for (fam, i) <- families.zipWithIndex do {
                val support = s.at(-9+6*i, 3, 0)
                s.set(support, Blocks.STONE)
                val mounts = for f <- EnumFacing.VALUES.toSeq yield (f, (i*5+f.getIndex*3)%16, (f.getIndex+i)%2 == 1)
                for (face, colour, inverted) <- mounts do {
                    val what = s"${fam.name} colour $colour inverted=$inverted on the ${face.getName} face"
                    val space = support.offset(face)
                    val result = s.place(fam.stack(colour, inverted), support, face)
                    val (held, found) = s.sync((s.player.getHeldItemMainhand.copy(), lightPart(s.world, space).map(describe)))
                    expect(s, result == EnumActionResult.SUCCESS, s"$what: placement returned $result")
                    expect(s, held.isEmpty, s"$what: survival placement left ${desc(held)} in hand")
                    val wanted = (fam.factory.getType.toString, colour, face.getOpposite.getIndex, inverted, inverted)
                    expect(s, found.contains(wanted), s"$what: expected part $wanted (type, colour, side, inverted, lit) at ${s.rel(space)}, found $found")
                }
                s.ticks(2)
                s.hold(ItemStack.EMPTY)
                for (face, colour, inverted) <- mounts do {
                    val what = s"${fam.name} colour $colour inverted=$inverted on the ${face.getName} face"
                    val space = support.offset(face)
                    s.clearDrops()
                    breakPart(s, space, face.getOpposite)
                    val (gone, drops) = s.sync((lightPart(s.world, space).isEmpty && s.world.isAirBlock(space), s.drops))
                    expect(s, gone, s"$what: the light was still there after breaking it")
                    val item = fam.factory.getItem(inverted)
                    expect(s, drops.size == 1 && drops.head.getItem == item && drops.head.getItemDamage == colour && drops.head.getCount == 1,
                        s"$what: expected one ${desc(fam.stack(colour, inverted))}, dropped [${drops.map(desc).mkString(", ")}]")
                }
            }
        },

        scenario("lighting: lights on the six faces of one block react to redstone independently, client included") { s =>
            // (family, colour, inverted): two normal and two inverted families.
            val rigs = Seq(("lantern", 1, false), ("fixture", 10, true), ("cage light", 14, false), ("fallout light", 6, true))
            for ((name, colour, inverted), i) <- rigs.zipWithIndex do {
                val fam = family(name)
                val support = s.at(-9+6*i, 4, 0)
                s.set(support, Blocks.STONE)
                for face <- EnumFacing.VALUES do buildLight(s, fam, colour, inverted, support, face)
                def states(world:World) = EnumFacing.VALUES.toSeq.map(f => f.getName -> litAt(world, support.offset(f))).toMap
                def await(what:String, powered:Set[EnumFacing]):Unit = {
                    val wanted = EnumFacing.VALUES.toSeq.map(f => f.getName -> Some(inverted != powered(f))).toMap[String, Option[Boolean]]
                    s.eventually(40, s"$name rig, $what: expected lit states $wanted, server has ${s.sync(states(s.world))}")(states(s.world) == wanted)
                    clientEventually(s, 40, s"$name rig, $what: expected lit states $wanted, client has ${s.client(mc => states(mc.world))}")(mc => mc.world != null && states(mc.world) == wanted)
                }
                await("no power", Set.empty)
                for face <- EnumFacing.VALUES do {
                    // A redstone block diagonal to the support touches exactly two of the six lights.
                    val other = if face.getAxis == EnumFacing.Axis.Y then EnumFacing.EAST else EnumFacing.UP
                    val source = support.offset(face).offset(other)
                    s.redstoneBlock(source)
                    await(s"redstone block beside the ${face.getName} and ${other.getName} lights", Set(face, other))
                    s.redstoneBlock(source, false)
                    await(s"redstone block beside the ${face.getName} light removed", Set.empty)
                }
            }
            s.screenshot()
        },

        scenario("lighting: floor lights of every family follow a lever, redstone block, vanilla dust and red alloy wire") { s =>
            final case class Rig(name:String, normal:BlockPos, inverted:BlockPos, power:Boolean => Unit)
            def rig(name:String, z:Int, arm:Int, normalFamily:String, invertedFamily:String, power:Boolean => Unit)(build: => Unit):Rig = {
                buildLight(s, family(normalFamily), (z+16)%16, false, s.at(arm, -1, z), EnumFacing.UP)
                buildLight(s, family(invertedFamily), (z+21)%16, true, s.at(-arm, -1, z), EnumFacing.UP)
                build
                Rig(s"$name ($normalFamily / inverted $invertedFamily)", s.at(arm, 0, z), s.at(-arm, 0, z), power)
            }
            val rigs = Seq(
                rig("lever beside the light", -6, 1, "lantern", "fixture", on => s.setLever(s.at(0, 0, -6), on)) { s.lever(s.at(0, 0, -6)) },
                rig("redstone block beside the light", -2, 1, "fallout light", "cage light", on => s.redstoneBlock(s.at(0, 0, -2), on)) {},
                rig("vanilla dust running up to the light", 2, 3, "cage light", "fallout light", on => s.setLever(s.at(0, 0, 2), on)) {
                    s.lever(s.at(0, 0, 2))
                    for x <- Seq(-2, -1, 1, 2) do s.set(s.at(x, 0, 2), Blocks.REDSTONE_WIRE)
                },
                rig("red alloy wire running up to the light", 6, 3, "fixture", "lantern", on => s.setLever(s.at(0, 0, 6), on)) {
                    s.lever(s.at(0, 0, 6))
                    for x <- Seq(-2, -1, 1, 2) do {
                        val result = placeOnFloor(s, redAlloy, s.at(x, 0, 6))
                        expect(s, result == EnumActionResult.SUCCESS, s"could not lay red alloy wire at ${s.rel(s.at(x, 0, 6))} ($result)")
                    }
                }
            )
            s.ticks(6)
            for r <- rigs do {
                expectLit(s, s"${r.name}: unpowered normal light", r.normal, false)
                expectLit(s, s"${r.name}: unpowered inverted light", r.inverted, true)
            }
            for r <- rigs do {
                r.power(true)
                expectLit(s, s"${r.name}: powered normal light", r.normal, true)
                expectLit(s, s"${r.name}: powered inverted light", r.inverted, false)
            }
            s.screenshot("powered")
            for r <- rigs do {
                r.power(false)
                expectLit(s, s"${r.name}: normal light after power was removed", r.normal, false)
                expectLit(s, s"${r.name}: inverted light after power was removed", r.inverted, true)
            }
        },

        scenario("lighting: a lantern brightens the room, goes dark with its lever and leaves no glow when broken while lit") { s =>
            val space = s.at(0, 0, 0); val above = space.up(); val lever = s.at(1, 0, 0)
            val base = background(s, above); val baseFixture = background(s, s.at(0, 1, 5))
            buildLight(s, family("lantern"), 0, false, space.down(), EnumFacing.UP)
            s.lever(lever)
            expectLight(s, "above an unpowered lantern", above, false, background = base)
            s.flip(lever)
            expectLit(s, "lantern", space, true)
            expectLight(s, "above the lit lantern", above, true)
            s.note(s"lit lantern: block light ${s.light(space)} in its own space, ${s.light(above)} above it")
            s.flip(lever)
            expectLight(s, "above the lantern after the lever was released", above, false, background = base)
            s.flip(lever)
            expectLight(s, "above the relit lantern", above, true)
            s.hold(ItemStack.EMPTY)
            s.breakFromAbove(space)
            s.check(lightPart(s.world, space).isEmpty, "the lit lantern was still there after breaking it")
            expectLight(s, "where a lit lantern was broken", above, false, background = base)
            s.setLever(lever, false)

            // An inverted fixture on a wall shines from the moment it is placed.
            val wall = s.at(0, 1, 6)
            s.set(wall, Blocks.STONE)
            val fixture = buildLight(s, family("fixture"), 13, true, wall, EnumFacing.NORTH)
            expectLight(s, "in front of a freshly placed inverted fixture", fixture.north(), true)
            s.redstoneBlock(fixture.up())
            expectLit(s, "powered inverted fixture", fixture, false)
            expectLight(s, "in front of the powered inverted fixture", fixture.north(), false, background = baseFixture)
        },

        scenario("lighting: lights pop off as their own item when the supporting block is removed") { s =>
            for (fam, i) <- families.zipWithIndex do {
                val support = s.at(-9+6*i, 0, 0)
                s.set(support, Blocks.PLANKS)
                // top (normal), north wall (inverted), south wall (normal)
                val mounts = Seq((EnumFacing.UP, 2+i, false), (EnumFacing.NORTH, 8+i, true), (EnumFacing.SOUTH, 12+i, false))
                val spaces = for (face, colour, inverted) <- mounts yield buildLight(s, fam, colour, inverted, support, face)
                s.ticks(2)
                s.clearDrops()
                s.air(support)
                s.ticks(4)
                val left = s.sync(spaces.filter(p => lightPart(s.world, p).isDefined).map(s.rel))
                expect(s, left.isEmpty, s"${fam.name}: lights kept floating at $left after their support was removed")
                expectDrops(s, s"${fam.name} lights losing their support", mounts.map((_, colour, inverted) => fam.stack(colour, inverted)))
            }
        },

        scenario("lighting: light placement rules - glass, fences, lamp blocks, an occupied space and stacking") { s =>
            s.survival()
            val lantern = family("lantern"); val fixture = family("fixture")
            /** Tries to place one of two held lights; returns the result and how many were used up. */
            def attempt(stack:ItemStack, target:BlockPos, face:EnumFacing, hit:Vec3d = null):(EnumActionResult, Int) = {
                val two = stack.copy(); two.setCount(2)
                val result = s.place(two, target, face, hit)
                (result, 2-s.held.getCount)
            }
            def allowed(what:String, stack:ItemStack, target:BlockPos, face:EnumFacing):Unit = {
                val (result, used) = attempt(stack, target, face)
                val found = lightInfo(s, target.offset(face))
                expect(s, result == EnumActionResult.SUCCESS && used == 1 && found.isDefined, s"$what should work: result $result, items used $used, part $found")
            }
            def refused(what:String, stack:ItemStack, target:BlockPos, face:EnumFacing):Unit = {
                val (result, used) = attempt(stack, target, face)
                val found = lightInfo(s, target.offset(face))
                expect(s, result != EnumActionResult.SUCCESS && used == 0 && found.isEmpty, s"$what should be refused: result $result, items used $used, part $found")
            }
            // Torch rules: the top of glass and of a fence hold a light, their sides do not.
            s.set(s.at(-8, 0, 0), Blocks.GLASS)
            allowed("a lantern on top of glass", lantern.stack(3, false), s.at(-8, 0, 0), EnumFacing.UP)
            refused("a lantern on the side of glass", lantern.stack(3, false), s.at(-8, 0, 0), EnumFacing.NORTH)
            s.set(s.at(-4, 0, 0), Blocks.OAK_FENCE)
            allowed("a fixture on top of a fence", fixture.stack(5, true), s.at(-4, 0, 0), EnumFacing.UP)
            refused("a fixture on the side of a fence", fixture.stack(5, true), s.at(-4, 0, 0), EnumFacing.NORTH)
            // An Illumar lamp is a solid block and carries lights on its faces.
            buildLamp(s, 6, s.at(0, 0, 0))
            allowed("a cage light on top of an Illumar lamp", family("cage light").stack(6, false), s.at(0, 0, 0), EnumFacing.UP)
            allowed("a fallout light on the side of an Illumar lamp", family("fallout light").stack(6, false), s.at(0, 0, 0), EnumFacing.SOUTH)

            // A light takes the centre of its block space; a second light aimed at the same space must be
            // refused without eating the item or disturbing the first one (same as the 1.21.1 part).
            val shared = s.at(4, 0, 0)
            allowed("a fixture on the floor", fixture.stack(3, false), shared.down(), EnumFacing.UP)
            s.set(shared.east(), Blocks.STONE)
            val (result, used) = attempt(fixture.stack(7, false), shared.east(), EnumFacing.WEST)
            val lights = s.sync(partsIn(s.world, shared).collect { case l:BaseLightPart => (l.getColor, l.getSide) })
            s.note(s"second light aimed at an occupied space: result $result, items used $used, lights now in the space (colour, side): $lights")
            expect(s, lights.size == used+1 && lights.contains((3, 0)),
                s"second light into an occupied space: $used item(s) used but the space holds $lights (colour, side); the first light must stay and every used item must be a placed light")
            expect(s, used == 0 && result != EnumActionResult.SUCCESS,
                s"second light into an occupied space should be refused (one light per block space): result $result, items used $used, lights $lights")

            // Clicking a lantern with another lantern must not stack one on top of it.
            val base = s.at(8, 0, 0)
            allowed("a lantern on the floor", lantern.stack(9, false), base.down(), EnumFacing.UP)
            val (stackResult, stackUsed) = attempt(lantern.stack(9, false), base, EnumFacing.UP, new Vec3d(.5, .75, .5))
            val (below, above) = s.sync((partsIn(s.world, base).size, lightPart(s.world, base.up()).map(describe)))
            expect(s, stackUsed == 0 && above.isEmpty && below == 1,
                s"clicking a lantern with a lantern: result $stackResult, items used $stackUsed, parts in the lantern's space $below, light above it $above")
        },

        scenario("lighting: light parts keep type, colour, side and lit state through save and load") { s =>
            s.set(s.at(8, 1, 0), Blocks.STONE)
            val lights = Seq(
                ("lit lantern", buildLight(s, family("lantern"), 12, false, s.at(-4, -1, 0), EnumFacing.UP), true),
                ("lit inverted fixture", buildLight(s, family("fixture"), 7, true, s.at(0, -1, 0), EnumFacing.UP), true),
                ("dark inverted cage light", buildLight(s, family("cage light"), 2, true, s.at(4, -1, 0), EnumFacing.UP), false),
                ("dark fallout light on a wall", buildLight(s, family("fallout light"), 9, false, s.at(8, 1, 0), EnumFacing.WEST), false)
            )
            s.redstoneBlock(s.at(-4, 0, 1)); s.redstoneBlock(s.at(4, 0, 1))
            for (name, pos, lit) <- lights do expectLit(s, name, pos, lit)
            for (name, pos, lit) <- lights do {
                val live = lightInfo(s, pos)
                val loaded = reloadedParts(s, pos).collectFirst { case l:BaseLightPart => describe(l) }
                expect(s, live.isDefined && loaded == live, s"$name: (type, colour, side, inverted, lit) was $live before saving and $loaded after loading")
            }
        },

        // ---- Illumar buttons -----------------------------------------------------------------

        scenario("lighting: Illumar buttons place on wall, floor and ceiling, a press pulses redstone for about a second, breaking returns the colour") { s =>
            val support = s.at(0, 3, 0)
            s.set(support, Blocks.STONE)
            val item = ProjectRedIllumination.itemPartIllumarButton
            val mounts = Seq((EnumFacing.NORTH, 14), (EnumFacing.UP, 4), (EnumFacing.DOWN, 11))
            s.survival()
            for (face, colour) <- mounts do {
                val space = support.offset(face)
                val result = s.place(new ItemStack(item, 1, colour), support, face)
                val (held, found, side) = s.sync((s.player.getHeldItemMainhand.copy(), button(s.world, space).map(b => (b.getColor, b.inverted, b.pressed(), b.isOn)), button(s.world, space).map(_.getSideFromState)))
                expect(s, result == EnumActionResult.SUCCESS && held.isEmpty, s"button colour $colour on the ${face.getName} face: placement returned $result and left ${desc(held)} in hand")
                expect(s, found.contains((colour, false, false, false)) && side.contains(face.getOpposite.getIndex),
                    s"button colour $colour on the ${face.getName} face: expected (colour, inverted, pressed, lit) = ${(colour, false, false, false)} attached to side ${face.getOpposite.getIndex}, found $found on side $side")
            }
            s.creative()
            val wall = support.north()
            val behind = support.south(); val beside = wall.west()
            s.vanillaLamp(behind); s.vanillaLamp(beside)
            s.ticks(4)
            s.check(!s.vanillaLampLit(behind) && !s.vanillaLampLit(beside), "a sensor lamp was lit before the button was pressed")

            // The button releases on the multipart scheduler's clock, so check that clock against server ticks first.
            def schedulerTime = s.sync(TickScheduler.getSchedulerTime(s.world))
            val (clock0, tick0) = (schedulerTime, Runner.tick)
            s.ticks(20)
            val (clockRan, ticksRan) = (schedulerTime-clock0, Runner.tick-tick0)
            expect(s, math.abs(clockRan-ticksRan) <= 2, s"the multipart tick scheduler advanced $clockRan in $ticksRan server ticks; scheduled part ticks (button release) run at the wrong speed")

            val pressedAt = Runner.tick; val pressedClock = schedulerTime
            clickPart(s, wall, EnumFacing.SOUTH)
            s.eventually(10, s"the wall button to be pressed and lit (colour, inverted, pressed, lit = ${buttonInfo(s, wall)})")(button(s.world, wall).exists(b => b.pressed() && b.isOn))
            s.eventually(20, "the lamp beside the pressed button to light")(s.vanillaLampLit(beside))
            s.eventually(20, "the lamp behind the button's block to light (strong power through the block)")(s.vanillaLampLit(behind))
            clientEventually(s, 20, s"the pressed button to glow in the client world (client lit ${clientLit(s, wall)})")(mc => litAt(mc.world, wall).contains(true))
            s.eventually(40, s"block light in the pressed button's space to reach 5 (is ${s.light(wall)})")(blockLight(s.world, wall) >= 4)
            for (face, colour) <- mounts if face != EnumFacing.NORTH do
                s.check(button(s.world, support.offset(face)).exists(!_.pressed()), s"pressing the wall button also pressed the button on the ${face.getName} face")
            val released = s.eventually(80, s"the button to pop back out (colour, inverted, pressed, lit = ${buttonInfo(s, wall)})")(button(s.world, wall).exists(b => !b.pressed() && !b.isOn))
            val heldFor = Runner.tick-pressedAt; val heldClock = schedulerTime-pressedClock
            // A stone button schedules its release 20 scheduler ticks ahead; the measurement adds a few on top.
            expect(s, !released || (heldClock >= 18 && heldClock <= 34),
                s"the button stayed in for about $heldClock scheduler ticks ($heldFor server ticks), expected about 20")
            s.eventually(30, "both sensor lamps to go dark after the button released")(!s.vanillaLampLit(behind) && !s.vanillaLampLit(beside))
            clientEventually(s, 30, s"the released button to stop glowing in the client world (client lit ${clientLit(s, wall)})")(mc => litAt(mc.world, wall).contains(false))

            s.survival()
            s.hold(ItemStack.EMPTY)
            for (face, colour) <- mounts do {
                val space = support.offset(face)
                s.clearDrops()
                breakPart(s, space, face.getOpposite)
                val (gone, drops) = s.sync((button(s.world, space).isEmpty, s.drops))
                expect(s, gone, s"button colour $colour on the ${face.getName} face was still there after breaking it")
                expect(s, drops.size == 1 && drops.head.getItem == item && drops.head.getItemDamage == colour && drops.head.getCount == 1,
                    s"button colour $colour on the ${face.getName} face: expected one ${desc(new ItemStack(item, 1, colour))}, dropped [${drops.map(desc).mkString(", ")}]")
            }
        },

        scenario("lighting: sneak-clicking an Illumar button inverts its glow, the state survives saving, and it pops off in its colour") { s =>
            val support = s.at(0, 1, 0); val wall = support.north(); val sensor = wall.west()
            s.set(support, Blocks.STONE)
            val item = ProjectRedIllumination.itemPartIllumarButton
            val result = s.place(new ItemStack(item, 1, 9), support, EnumFacing.NORTH)
            s.must(result == EnumActionResult.SUCCESS && button(s.world, wall).isDefined, s"could not place the button ($result)")
            s.vanillaLamp(sensor)

            clickPart(s, wall, EnumFacing.SOUTH, sneak = true)
            s.eventually(10, s"a sneak-click to switch the button to inverted, glowing while released (colour, inverted, pressed, lit = ${buttonInfo(s, wall)})") {
                button(s.world, wall).exists(b => b.inverted && !b.pressed() && b.isOn)
            }
            clientEventually(s, 20, s"the inverted button to glow in the client world (client lit ${clientLit(s, wall)})")(mc => litAt(mc.world, wall).contains(true))
            s.ticks(4)
            s.check(!s.vanillaLampLit(sensor), "sneak-clicking the button sent a redstone pulse")
            s.eventually(40, s"block light in the glowing inverted button's space to reach 5 (is ${s.light(wall)})")(blockLight(s.world, wall) >= 4)

            clickPart(s, wall, EnumFacing.SOUTH)
            s.eventually(10, s"the inverted button to go dark while pressed (colour, inverted, pressed, lit = ${buttonInfo(s, wall)})")(button(s.world, wall).exists(b => b.pressed() && !b.isOn))
            s.eventually(20, "the lamp beside the pressed inverted button to light")(s.vanillaLampLit(sensor))
            val live = buttonInfo(s, wall)
            val loaded = reloadedParts(s, wall).collectFirst { case b:LightButtonPart => (b.getColor, b.inverted, b.pressed(), b.isOn) }
            expect(s, live.contains((9, true, true, false)) && loaded == live,
                s"pressed inverted button: (colour, inverted, pressed, lit) was $live before saving and $loaded after loading")
            s.eventually(80, s"the inverted button to release and glow again (colour, inverted, pressed, lit = ${buttonInfo(s, wall)})")(button(s.world, wall).exists(b => !b.pressed() && b.isOn))
            clientEventually(s, 30, s"the released inverted button to glow in the client world (client lit ${clientLit(s, wall)})")(mc => litAt(mc.world, wall).contains(true))

            clickPart(s, wall, EnumFacing.SOUTH, sneak = true)
            s.eventually(10, s"a second sneak-click to switch the button back to normal (colour, inverted, pressed, lit = ${buttonInfo(s, wall)})")(button(s.world, wall).exists(b => !b.inverted && !b.isOn))
            clientEventually(s, 20, s"the button to stop glowing in the client world (client lit ${clientLit(s, wall)})")(mc => litAt(mc.world, wall).contains(false))

            s.clearDrops()
            s.air(support)
            s.ticks(4)
            s.check(button(s.world, wall).isEmpty, "the button kept floating after its block was removed")
            expectDrops(s, "button losing its support", Seq(new ItemStack(item, 1, 9)))
        },

        scenario("lighting: feedback button glows from an outside signal, still pulses when pressed, does not latch, and remembers its glow after loading") { s =>
            val support = s.at(0, 1, 0); val wall = support.north(); val sensor = wall.west()
            s.set(support, Blocks.STONE)
            val item = ProjectRedIllumination.itemPartIllumarFButton
            def info = s.sync(partsIn(s.world, wall).collectFirst { case b:FLightButtonPart => (b.getColor, b.inverted, b.pressed(), b.powered, b.isOn) })
            s.survival()
            val result = s.place(new ItemStack(item, 1, 5), support, EnumFacing.NORTH)
            expect(s, result == EnumActionResult.SUCCESS && s.held.isEmpty, s"feedback button: placement returned $result and left ${desc(s.held)} in hand")
            s.creative()
            s.must(info.isDefined, "no feedback button part was placed")
            expect(s, info.contains((5, false, false, false, false)), s"fresh feedback button: expected (colour, inverted, pressed, powered, lit) = ${(5, false, false, false, false)}, found $info")
            s.vanillaLamp(sensor)

            // Signal next to the button.
            s.redstoneBlock(wall.up())
            expectLit(s, "feedback button next to a redstone block", wall, true)
            s.ticks(4)
            s.check(!s.vanillaLampLit(sensor), "a glowing feedback button powered the lamp beside it without being pressed")
            val live = info
            val loaded = reloadedParts(s, wall).collectFirst { case b:FLightButtonPart => (b.getColor, b.inverted, b.pressed(), b.powered, b.isOn) }
            expect(s, live.isDefined && loaded == live, s"glowing feedback button: (colour, inverted, pressed, powered, lit) was $live before saving and $loaded after loading")
            s.redstoneBlock(wall.up(), false)
            expectLit(s, "feedback button after the redstone block was removed", wall, false)

            // Signal through the block the button sits on.
            val lever = support.up()
            s.lever(lever); s.flip(lever)
            expectLit(s, "feedback button on a block powered by a lever", wall, true)
            s.flip(lever)
            expectLit(s, "feedback button after the lever was switched off", wall, false)
            s.air(lever)

            // It is still a button.
            clickPart(s, wall, EnumFacing.SOUTH)
            s.eventually(10, s"the feedback button to be pressed ($info)")(button(s.world, wall).exists(_.pressed()))
            s.eventually(20, "the lamp beside the pressed feedback button to light")(s.vanillaLampLit(sensor))
            s.note(s"feedback button while pressed, no outside signal: (colour, inverted, pressed, powered, lit) = $info")
            s.eventually(80, s"the feedback button to pop back out ($info)")(button(s.world, wall).exists(!_.pressed()))
            s.eventually(30, "the sensor lamp to go dark after the feedback button released")(!s.vanillaLampLit(sensor))
            expectLit(s, "released feedback button with no outside signal (must not latch on its own pulse)", wall, false)

            s.survival()
            s.clearDrops()
            s.hold(ItemStack.EMPTY)
            breakPart(s, wall, EnumFacing.SOUTH)
            s.check(button(s.world, wall).isEmpty, "the feedback button was still there after breaking it")
            expectDrops(s, "breaking the feedback button", Seq(new ItemStack(item, 1, 5)))
        },

        // ---- Smart Lamp ----------------------------------------------------------------------

        scenario("lighting: Smart Lamp on the floor follows its bundled channels - brightness, colour mix, client copy, save and load, drop") { s =>
            val lamp = s.at(0, 0, 0); val above = lamp.up()
            val white = s.at(-6, 0, -1); val red = s.at(-6, 0, 1)
            val base = background(s, above)
            s.survival()
            val result = placeOnFloor(s, smartLampStack, lamp)
            def tile = s.sync(s.world.getTileEntity(lamp) match { case l:TileSmartLamp => Some(l); case _ => None })
            expect(s, result == EnumActionResult.SUCCESS && s.held.isEmpty, s"Smart Lamp: survival placement returned $result and left ${desc(s.held)} in hand")
            s.must(tile.isDefined, s"no Smart Lamp tile at ${s.rel(lamp)} after placing it")
            expect(s, tile.exists(_.side == 0), s"Smart Lamp placed on the floor has its base on side ${tile.map(_.side)}, expected 0 (down)")
            s.creative()
            // white and red insulated feeds -> bundled trunk on the floor -> lamp
            s.lever(white); s.lever(red)
            for x <- Seq(-5, -4) do { wireOn(s, insulated(0), s.at(x, -1, -1), EnumFacing.UP); wireOn(s, insulated(14), s.at(x, -1, 1), EnumFacing.UP) }
            for x <- -4 to -1 do wireOn(s, bundled, s.at(x, -1, 0), EnumFacing.UP)
            s.ticks(6)
            expectChannels(s, "no lever pulled", lamp, Set.empty)
            s.check(tile.exists(l => !l.isOn && l.getLightValue == 0), s"Smart Lamp without a signal reports lit=${tile.map(_.isOn)} light=${tile.map(_.getLightValue)}")
            expectLight(s, "above the dark Smart Lamp", above, false, background = base)

            s.flip(white)
            expectChannels(s, "white lever pulled", lamp, Set(0))
            val whiteLevel = s.sync(channels(s.world, lamp)).headOption.getOrElse(0)
            s.check(tile.exists(l => l.isOn && l.getLightValue == whiteLevel/17), s"Smart Lamp with white at $whiteLevel emits light ${tile.map(_.getLightValue)}, expected ${whiteLevel/17} (strongest channel / 17)")
            expectLight(s, "above the white Smart Lamp", above, true)
            val whiteColour = s.sync(tile.map(_.getRgbColour).getOrElse(0))
            s.check(whiteColour != 0, "a Smart Lamp driven by the white channel reports colour 0")
            s.screenshot("white")

            // Same brightness, different colour: must still reach the client.
            s.flip(red)
            expectChannels(s, "white and red levers pulled", lamp, Set(0, 14))
            val mixed = s.sync(tile.map(_.getRgbColour).getOrElse(0))
            s.check(mixed != whiteColour, f"adding the red channel left the Smart Lamp colour at 0x$mixed%06X")

            val before = s.sync(tile.map(l => (l.side, l.signal.toSeq, l.getRgbColour)))
            val loaded = s.sync {
                TileEntity.create(s.world, s.world.getTileEntity(lamp).writeToNBT(new NBTTagCompound)) match {
                    case l:TileSmartLamp => Some((l.side, l.signal.toSeq, l.getRgbColour))
                    case _ => None
                }
            }
            expect(s, before.isDefined && loaded == before, s"Smart Lamp (side, channels, colour) was $before before saving and $loaded after loading")

            s.flip(white)
            expectChannels(s, "only the red lever pulled", lamp, Set(14))
            s.check(tile.exists(_.isOn), "the Smart Lamp went dark although the red channel is still on")
            s.flip(red)
            expectChannels(s, "both levers released", lamp, Set.empty)
            s.check(tile.exists(l => !l.isOn && l.getRgbColour == 0), s"Smart Lamp after the signal ended reports lit=${tile.map(_.isOn)} colour=${tile.map(_.getRgbColour)}")
            expectLight(s, "above the Smart Lamp after the signal ended", above, false, background = base)

            s.survival()
            s.clearDrops()
            s.hold(ItemStack.EMPTY)
            s.check(s.break(lamp) && s.isAir(lamp), "breaking the Smart Lamp did not remove it")
            expectDrops(s, "breaking the Smart Lamp", Seq(smartLampStack))
        },

        scenario("lighting: Smart Lamp works in all six orientations from a bundled cable on its base plane") { s =>
            for b <- 0 until 6 do {
                val base = EnumFacing.VALUES(b)
                val click = base.getOpposite
                val run = if base.getAxis == EnumFacing.Axis.Y then EnumFacing.SOUTH else EnumFacing.UP
                val lamp = s.at(-10+4*b, 5, 0)
                val supports = (0 to 2).map(k => lamp.offset(run, k).offset(base))
                supports.foreach(s.set(_, Blocks.STONE))
                val source = lamp.offset(run, 3)
                val what = s"Smart Lamp with its base ${base.getName}"
                def placeLamp():Unit = {
                    val result = s.place(smartLampStack, supports(0), click)
                    val side = s.sync(s.world.getTileEntity(lamp) match { case l:TileSmartLamp => Some(l.side); case _ => None })
                    expect(s, result == EnumActionResult.SUCCESS && side.contains(b), s"$what: clicking the ${click.getName} face gave $result and a lamp with base side $side, expected $b")
                }
                def layCable():Unit = {
                    wireOn(s, bundled, supports(1), click)
                    wireOn(s, insulated(0), supports(2), click)
                }
                if b%2 == 0 then {
                    // Lamp first, cable afterwards, then the signal.
                    placeLamp(); layCable()
                    s.ticks(4)
                    expectChannels(s, s"$what, before the signal", lamp, Set.empty)
                    s.redstoneBlock(source)
                } else {
                    // Live cable first: the lamp must light the moment it is placed.
                    layCable()
                    s.redstoneBlock(source)
                    s.ticks(6)
                    placeLamp()
                }
                expectChannels(s, s"$what, white channel on", lamp, Set(0))
                expectLit(s, s"$what, white channel on", lamp, true)
                s.redstoneBlock(source, false)
                expectChannels(s, s"$what, signal removed", lamp, Set.empty)
                expectLit(s, s"$what, signal removed", lamp, false)
            }
            s.screenshot()
        },

        scenario("lighting: a wall-mounted Smart Lamp ignores a cable that is not on its base plane and leaves no stale connection on it") { s =>
            // lever -> red insulated -> bundled cable on the floor, ending next to where the lamp will go
            val lever = s.at(4, 0, 0)
            s.lever(lever)
            for x <- Seq(3, 2) do wireOn(s, insulated(14), s.at(x, -1, 0), EnumFacing.UP)
            val cable = wireOn(s, bundled, s.at(1, -1, 0), EnumFacing.UP)
            s.flip(lever)
            s.ticks(6)
            // The lamp hangs on a wall (base north), so the floor cable to its east is not on its base plane.
            val wall = s.at(0, 0, -1); val lamp = s.at(0, 0, 0)
            s.set(wall, Blocks.STONE)
            val result = s.place(smartLampStack, wall, EnumFacing.SOUTH)
            val side = s.sync(s.world.getTileEntity(lamp) match { case l:TileSmartLamp => Some(l.side); case _ => None })
            s.must(result == EnumActionResult.SUCCESS && side.isDefined, s"could not place the Smart Lamp on the wall ($result)")
            expect(s, side.contains(EnumFacing.NORTH.getIndex), s"Smart Lamp placed on the south face of a wall has base side $side, expected ${EnumFacing.NORTH.getIndex}")
            s.ticks(10)
            s.check(onlyChannels(channels(s.world, lamp), Set.empty), s"the wall-mounted Smart Lamp took a signal from a floor cable beside it: ${channels(s.world, lamp)}")
            def connected = s.sync {
                BlockMultipart.getPart(s.world, cable, 0) match {
                    case c:TFaceConnectable => Some(c.maskConnectsStraight(c.absoluteRot(EnumFacing.WEST.getIndex)))
                    case _ => None
                }
            }
            val stale = connected
            expect(s, stale.contains(false), s"the floor cable shows a connection into the side of the wall-mounted Smart Lamp, which does not accept it there (connected: $stale)")
            // Control: the same live cable does drive a lamp that stands on the floor next to it.
            val floorLamp = s.at(1, 0, 1)
            val second = placeOnFloor(s, smartLampStack, floorLamp)
            expect(s, second == EnumActionResult.SUCCESS, s"could not place the second Smart Lamp on the floor ($second)")
            expectChannels(s, "floor Smart Lamp beside the live cable", floorLamp, Set(14))
            s.note(s"cable still connected towards the wall-mounted lamp after a neighbour update: $connected")
        },

        // ---- lamp microblocks and names ------------------------------------------------------

        scenario("lighting: a cover cut from an Illumar lamp glows and breaks back into the cover") { s =>
            val key = BlockMicroMaterial.materialKey(ProjectRedIllumination.blockLamp.getDefaultState)+"[colour:3]"
            s.must(MicroMaterialRegistry.getMaterial(key) != null, s"no microblock material registered for the light blue lamp ($key)")
            val cover = ItemMicroPart.create(FaceMicroFactory.getFactoryID, 1, key)
            s.note(s"lamp cover item name: ${cover.getDisplayName}")
            val space = s.at(0, 0, 0)
            s.survival()
            s.hold(cover)
            // Look at the middle of the floor block's top from the side: a player standing in the target space blocks the cover.
            val (_, result) = s.useLooking(new Vec3d(space.getX+.5, space.getY+1.5, space.getZ-1.5), new Vec3d(space.getX+.5, space.getY.toDouble, space.getZ+.5))
            def glowing(world:World) = partsIn(world, space).exists(_.isInstanceOf[LightMicroblock])
            expect(s, result == EnumActionResult.SUCCESS && s.held.isEmpty, s"placing the lamp cover returned $result and left ${desc(s.held)} in hand")
            s.must(glowing(s.world), s"no glowing lamp cover at ${s.rel(space)}; parts: ${s.sync(partsIn(s.world, space).map(_.getType))}")
            val emitted = s.sync(s.world.getTileEntity(space).asInstanceOf[TileMultipart].getLightValue)
            expect(s, emitted >= 10, s"a lamp cover emits light level $emitted, expected at least 10")
            s.eventually(100, s"block light above the lamp cover to reach 9 (is ${s.light(space.up())})")(blockLight(s.world, space.up()) >= 9)
            clientEventually(s, 40, "the client's copy of the cover to be a glowing lamp cover")(mc => glowing(mc.world))
            s.clearDrops()
            s.hold(ItemStack.EMPTY)
            s.breakFromAbove(space)
            val (gone, drops) = s.sync((partsIn(s.world, space).isEmpty, s.drops))
            expect(s, gone, "the lamp cover was still there after breaking it")
            expect(s, drops.size == 1 && drops.head.getItem == MicroblockProxy.itemMicro && drops.head.getItemDamage == cover.getItemDamage && drops.head.getCount == 1 &&
                drops.head.hasTagCompound && drops.head.getTagCompound.getString("mat") == key,
                s"breaking the lamp cover: expected one cover of $key, dropped [${drops.map(d => desc(d)+" "+d.getTagCompound).mkString(", ")}]")
        },

        scenario("lighting: every lamp, light, button and Smart Lamp item has a translated name") { s =>
            val stacks = (0 until 32).map(lampStack) ++
                (for fam <- families; inverted <- Seq(false, true); colour <- 0 until 16 yield fam.stack(colour, inverted)) ++
                (for item <- Seq(ProjectRedIllumination.itemPartIllumarButton, ProjectRedIllumination.itemPartIllumarFButton); colour <- 0 until 16 yield new ItemStack(item, 1, colour)) :+
                smartLampStack
            val names = s.client(_ => stacks.map(st => (desc(st), st.getDisplayName)))
            val raw = names.filter { case (_, name) =>
                name == null || name.trim.isEmpty || name.contains("projectred") || name.endsWith(".name") || name.startsWith("tile.") || name.startsWith("item.")
            }
            expect(s, raw.isEmpty, s"${raw.size} of ${names.size} light items show a raw translation key: ${raw.take(12).mkString("; ")}")
            val language = s.client(mc => mc.getLanguageManager.getCurrentLanguage.getLanguageCode)
            val repeated = names.groupBy(_._2).filter(_._2.size > 1)
            s.note(s"language $language: ${names.size} light item names checked, ${repeated.size} names used by more than one item${if repeated.isEmpty then "" else ": "+repeated.take(6).map((name, items) => s"'$name' x${items.size}").mkString(", ")}")
        }
    )
}
