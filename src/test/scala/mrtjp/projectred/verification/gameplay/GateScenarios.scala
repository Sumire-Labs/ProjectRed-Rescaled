package mrtjp.projectred.verification.gameplay

import codechicken.lib.colour.EnumColour
import codechicken.lib.packet.PacketCustom
import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.ProjectRedCore
import mrtjp.projectred.core.{Configurator, IRedwirePart}
import mrtjp.projectred.{integration as gi}
import mrtjp.projectred.integration.{GateDefinition as G, GatePart}
import mrtjp.projectred.transmission.{BundledCablePart, BundledCommons, WireDef}
import net.minecraft.block.{BlockHorizontal, BlockRedstoneWire}
import net.minecraft.client.Minecraft
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.Container
import net.minecraft.item.{EnumDyeColor, ItemStack}
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntityChest
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.{BlockPos, Vec3d}
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import net.minecraftforge.fml.common.gameevent.TickEvent
import scala.collection.mutable.ArrayBuffer

/**
  * Samples a value at the end of every server tick, so pulse widths, delays and periods are
  * measured in game ticks rather than guessed from a polling scenario thread.
  */
final class GateTickProbe(clock:() => Long, sample:() => Int) {
    val times = ArrayBuffer.empty[Long]
    val values = ArrayBuffer.empty[Int]
    @volatile var error:Throwable = null

    @SubscribeEvent def serverTick(event:TickEvent.ServerTickEvent):Unit = {
        if event.phase != TickEvent.Phase.END then return
        try { val v = sample(); times += clock(); values += v }
        catch { case e:Throwable => if error == null then error = e }
    }
}

/**
  * Logic gates as a player uses them: placed from the item, fed by levers and redstone blocks,
  * read with lamps, turned and configured with the screwdriver, set through their GUIs.
  *
  * Gate pins are numbered as in the gate code: 0 is the front (main output), 2 the back and 1/3
  * the two sides. Fixtures are put wherever the placed gate's pins really point, so a scenario
  * does not depend on which way the gate happened to be turned on placement.
  */
object GateScenarios extends ScenarioSuite {
    private type GateDef = G.GateDef

    private def redAlloy = WireDef.RED_ALLOY.makeStack
    private def insulated(colour:Int) = WireDef.INSULATED_WIRES(colour).makeStack
    private def bundledCable = WireDef.BUNDLED_N.makeStack
    private def screwdriver = new ItemStack(ProjectRedCore.itemScrewdriver)

    private val catalogue:Seq[(String, GateDef)] = Seq(
        "OR gate" -> G.OR, "NOR gate" -> G.NOR, "NOT gate" -> G.NOT, "AND gate" -> G.AND, "NAND gate" -> G.NAND,
        "XOR gate" -> G.XOR, "XNOR gate" -> G.XNOR, "buffer gate" -> G.Buffer, "multiplexer" -> G.Multiplexer,
        "pulse former" -> G.Pulse, "repeater" -> G.Repeater, "randomizer" -> G.Randomizer, "RS latch" -> G.SRLatch,
        "toggle latch" -> G.ToggleLatch, "transparent latch" -> G.TransparentLatch, "light sensor" -> G.LightSensor,
        "rain sensor" -> G.RainSensor, "timer" -> G.Timer, "sequencer" -> G.Sequencer, "counter" -> G.Counter,
        "state cell" -> G.StateCell, "synchronizer" -> G.Synchronizer, "bus transceiver" -> G.BusTransceiver,
        "null cell" -> G.NullCell, "invert cell" -> G.InvertCell, "buffer cell" -> G.BufferCell,
        "comparator" -> G.Comparator, "AND cell" -> G.ANDCell, "bus randomizer" -> G.BusRandomizer,
        "bus converter" -> G.BusConverter, "bus input panel" -> G.BusInputPanel, "stacking latch" -> G.StackingLatch,
        "segment display" -> G.SegmentDisplay, "decoding randomizer" -> G.DecRandomizer
    )

    // ---- small helpers -----------------------------------------------------------------------

    /** Soft assertion on values already read; avoids a server hop per check. */
    private def expect(s:Scene, ok:Boolean, message: => String):Boolean = { if !ok then s.failures += message; ok }

    private def gateOpt(s:Scene, pos:BlockPos):Option[GatePart] = s.sync {
        val tile = BlockMultipart.getTile(s.world, pos)
        if tile == null then None else tile.partList.collectFirst { case g:GatePart => g }
    }
    private def hasGate(s:Scene, pos:BlockPos):Boolean = gateOpt(s, pos).isDefined
    private def gateAt(s:Scene, pos:BlockPos):GatePart = s.sync {
        gateOpt(s, pos).getOrElse(s.fail(s"no gate at ${s.rel(pos)} (block there: ${s.world.getBlockState(pos).getBlock.getRegistryName})"))
    }
    private def clientGate(mc:Minecraft, pos:BlockPos):GatePart = {
        val tile = BlockMultipart.getTile(mc.world, pos)
        if tile == null then null else tile.partList.collectFirst { case g:GatePart => g }.orNull
    }
    private def isStack(stack:ItemStack, d:GateDef):Boolean =
        !stack.isEmpty && stack.getItem == d.makeStack.getItem && stack.getItemDamage == d.meta

    /** Places a gate on the floor at `pos` by clicking the top of the block below. */
    private def put(s:Scene, d:GateDef, pos:BlockPos):GatePart = {
        val result = s.place(d.makeStack, pos.down(), EnumFacing.UP)
        if result != EnumActionResult.SUCCESS || !hasGate(s, pos) then
            s.fail(s"could not place gate #${d.meta} on the floor at ${s.rel(pos)} (result $result)")
        gateAt(s, pos)
    }

    /** World direction internal pin `r` of the gate at `pos` points to. */
    private def pin(s:Scene, pos:BlockPos, r:Int):EnumFacing = s.sync {
        val g = gateAt(s, pos)
        EnumFacing.byIndex(g.absoluteDir(g.toAbsolute(r)))
    }
    private def pinPos(s:Scene, pos:BlockPos, r:Int, distance:Int = 1):BlockPos = pos.offset(pin(s, pos, r), distance)
    /** Redstone level the gate's block presents to its neighbour on pin `r`, as any vanilla block would read it. */
    private def emits(s:Scene, pos:BlockPos, r:Int):Int = s.sync { s.world.getRedstonePower(pos, pin(s, pos, r).getOpposite) }
    private def emitMask(s:Scene, pos:BlockPos, pins:Seq[Int]):Int = s.sync { pins.filter(emits(s, pos, _) > 0).map(1 << _).sum }
    private def pinNames(mask:Int):String = {
        val names = Seq("front", "side1", "back", "side3")
        val set = (0 until 4).filter(r => (mask&1<<r) != 0).map(names)
        if set.isEmpty then "nothing" else set.mkString("+")
    }

    private def lever(s:Scene, pos:BlockPos, on:Boolean):Unit = s.sync { s.setLever(pos, on) }
    private def pulse(s:Scene, pos:BlockPos, hold:Int = 4, rest:Int = 8):Unit = {
        lever(s, pos, true); s.ticks(hold); lever(s, pos, false); s.ticks(rest)
    }
    private def now(s:Scene):Long = s.sync(s.world.getTotalWorldTime)

    /** Eye and target for looking squarely at the gate mounted at `pos`, whatever face it sits on. */
    private def aim(s:Scene, pos:BlockPos):(Vec3d, Vec3d) = {
        val support = EnumFacing.byIndex(s.sync(gateAt(s, pos).side))
        val n = support.getOpposite.getDirectionVec
        val c = new Vec3d(pos.getX+.5, pos.getY+.5, pos.getZ+.5)
        (c.add(n.getX*2.0, n.getY*2.0, n.getZ*2.0), c.subtract(n.getX*.5, n.getY*.5, n.getZ*.5))
    }
    /** Right-clicks the gate itself while looking at it; activation re-traces the player's view. */
    private def clickGate(s:Scene, pos:BlockPos, held:ItemStack, sneak:Boolean = false):EnumActionResult = {
        val (eye, target) = aim(s, pos)
        s.sync { s.hold(held); s.useLooking(eye, target, sneak)._2 }
    }
    private def breakGate(s:Scene, pos:BlockPos):Boolean = { val (eye, target) = aim(s, pos); s.breakLooking(eye, target) }

    private def lay(s:Scene, stack:ItemStack, positions:Seq[BlockPos]):Unit =
        for pos <- positions do {
            val result = s.place(stack, pos.down(), EnumFacing.UP)
            s.check(result == EnumActionResult.SUCCESS && BlockMultipart.getPart(s.world, pos, 0) != null,
                s"could not place ${stack.getDisplayName} at ${s.rel(pos)} (result $result)")
        }
    private def wireSignal(s:Scene, pos:BlockPos):Int = s.sync {
        BlockMultipart.getPart(s.world, pos, 0) match {
            case wire:IRedwirePart => wire.getRedwireSignal(0)
            case other => s.fail(s"no red wire on the floor at ${s.rel(pos)}: $other")
        }
    }
    /** Colours (bit per colour) currently high on the bundled cable lying at `pos`. */
    private def bundle(s:Scene, pos:BlockPos):Int = s.sync {
        BlockMultipart.getPart(s.world, pos, 0) match {
            case cable:BundledCablePart => BundledCommons.packDigital(cable.signal)
            case other => s.fail(s"no bundled cable on the floor at ${s.rel(pos)}: $other")
        }
    }
    /** A vanilla repeater at `pos` passing the signal on in direction `flow` into a lamp. */
    private def repeaterLamp(s:Scene, pos:BlockPos, flow:EnumFacing):BlockPos = {
        s.set(pos, Blocks.UNPOWERED_REPEATER.getDefaultState.withProperty(BlockHorizontal.FACING, flow.getOpposite))
        s.vanillaLamp(pos.offset(flow))
        pos.offset(flow)
    }

    // ---- per-tick recording ------------------------------------------------------------------

    private final case class Trace(times:Vector[Long], values:Vector[Int]) {
        private def edges(bit:Int, toHigh:Boolean):Vector[Long] =
            (1 until values.size).collect {
                case i if ((values(i)&bit) != 0) == toHigh && ((values(i-1)&bit) != 0) != toHigh => times(i)
            }.toVector
        def rising(bit:Int):Vector[Long] = edges(bit, true)
        def falling(bit:Int):Vector[Long] = edges(bit, false)
        def high(bit:Int):Int = values.count(v => (v&bit) != 0)
        def gaps(bit:Int):Vector[Long] = { val r = rising(bit); r.zip(r.drop(1)).map((a, b) => b-a) }
        def skip(n:Int):Trace = Trace(times.drop(n), values.drop(n))
        def after(t:Long):Trace = { val i = times.indexWhere(_ > t); if i < 0 then Trace(Vector.empty, Vector.empty) else skip(i) }
        /** Run-length rendering for failure messages: value x ticks. */
        def runs:String = {
            val out = ArrayBuffer.empty[String]
            var i = 0
            while i < values.size do {
                var j = i
                while j < values.size && values(j) == values(i) do j += 1
                out += s"${values(i)}x${j-i}"
                i = j
            }
            if out.size > 40 then out.take(40).mkString(" ")+" ..." else out.mkString(" ")
        }
    }

    /** Records `sample` at the end of every server tick while `body` runs. */
    private def trace(s:Scene)(sample: => Int)(body: => Unit):Trace = {
        val probe = new GateTickProbe(() => s.world.getTotalWorldTime, () => sample)
        s.sync(MinecraftForge.EVENT_BUS.register(probe))
        try body finally s.sync(MinecraftForge.EVENT_BUS.unregister(probe))
        if probe.error != null then s.fail(s"sampling a gate every tick threw ${probe.error}")
        Trace(probe.times.toVector, probe.values.toVector)
    }

    // ---- GUI plumbing ------------------------------------------------------------------------

    /** Sends what a Timer/Counter GUI button sends: same packet, built on the client from the client's part. */
    private def guiButton(s:Scene, pos:BlockPos, kind:Int)(body:PacketCustom => Unit):Unit = s.client { mc =>
        val part = clientGate(mc, pos)
        if part == null then throw new ScenarioFailure(s"the client has no gate at ${s.rel(pos)} to address a GUI packet to")
        val packet = new PacketCustom(gi.IntegrationCPH.channel, kind)
        gi.IntegrationCPH.writePartIndex(packet, part)
        body(packet)
        packet.sendToServer()
    }
    private def timerButton(s:Scene, pos:BlockPos, delta:Int):Unit = guiButton(s, pos, 1) { p => p.writeShort(delta); () }
    private def counterButton(s:Scene, pos:BlockPos, row:Int, delta:Int):Unit =
        guiButton(s, pos, 2) { p => p.writeByte(row); p.writeShort(delta); () }

    private def awaitClient(s:Scene, max:Int, what:String)(condition:Minecraft => Boolean):Boolean = {
        var waited = 0
        while !s.client(condition) do {
            if waited >= max then { s.failures += s"timed out after $max ticks waiting for $what"; return false }
            s.ticks(1); waited += 1
        }
        true
    }
    private def awaitScreen(s:Scene, suffix:String):Boolean = {
        var waited = 0
        while !s.clientScreen.endsWith(suffix) do {
            if waited >= 40 then {
                s.failures += s"right-clicking the gate with an empty hand did not open $suffix on the client (screen: '${s.clientScreen}')"
                return false
            }
            s.ticks(1); waited += 1
        }
        true
    }
    private def closeScreen(s:Scene):Unit = {
        s.client { mc => if mc.currentScreen != null then mc.player.closeScreen() }
        s.ticks(3)
    }

    // ---- persistence -------------------------------------------------------------------------

    /**
      * Saves the multipart tile at `pos` and loads the saved data back in its place, following the
      * steps CBMultipart takes for a chunk load: build from NBT, validate, install, onChunkLoad.
      */
    private def reload(s:Scene, pos:BlockPos):Unit = s.sync {
        val world = s.world
        val old = BlockMultipart.getTile(world, pos)
        if old == null then s.fail(s"nothing to save at ${s.rel(pos)}")
        val tag = old.writeToNBT(new NBTTagCompound)
        val fresh = TileMultipart.createFromNBT(tag)
        if fresh == null then s.fail(s"the saved multipart at ${s.rel(pos)} loaded as nothing: $tag")
        fresh.setWorld(world)
        fresh.validate()
        world.setTileEntity(pos, fresh)
        fresh.onChunkLoad()
    }

    // ---- truth tables ------------------------------------------------------------------------

    /**
      * Places `d`, puts a lever on every input pin and a lamp on every output pin, then walks all
      * lever combinations. `expected` maps the mask of powered pins to the mask of high output pins.
      */
    private def truthTable(s:Scene, name:String, d:GateDef, pos:BlockPos, ins:Seq[Int], outs:Seq[Int])(expected:Int => Int):Unit = {
        put(s, d, pos)
        val levers = ins.map(r => r -> pinPos(s, pos, r)).toMap
        val lamps = outs.map(r => r -> pinPos(s, pos, r)).toMap
        s.sync { levers.values.foreach(s.lever); lamps.values.foreach(s.vanillaLamp) }
        val outMask = outs.map(1 << _).sum
        for combo <- 0 until (1 << ins.size) do {
            val inMask = ins.zipWithIndex.collect { case (r, i) if (combo>>i&1) != 0 => 1<<r }.sum
            s.sync { for (r, i) <- ins.zipWithIndex do s.setLever(levers(r), (combo>>i&1) != 0) }
            s.ticks(10)
            val (out, lit) = s.sync {
                (emitMask(s, pos, outs), outs.filter(r => s.vanillaLampLit(lamps(r))).map(1 << _).sum)
            }
            val want = expected(inMask)&outMask
            expect(s, out == want, s"$name with ${pinNames(inMask)} powered drives ${pinNames(out)}, expected ${pinNames(want)}")
            expect(s, lit == want, s"$name with ${pinNames(inMask)} powered lights the lamps at ${pinNames(lit)}, expected ${pinNames(want)}")
        }
    }

    private def bit(on:Boolean, value:Int):Int = if on then value else 0

    val scenarios:Seq[Scenario] = Seq(
        scenario("gates: every gate type is placed from its item in survival and breaks back into that one item") { s =>
            val spots = for z <- -6 to 6 by 3; x <- -9 to 9 by 3 yield s.at(x, 0, z)
            val placed = catalogue.zip(spots)
            expect(s, catalogue.map(_._2).toSet == G.values.filter(d => d.implemented && !d.hidden).toSet,
                s"the scenario's gate list is out of date with GateDefinition (${G.values.size} definitions)")
            s.survival()
            for ((name, d), pos) <- placed do {
                val problems = s.sync {
                    val found = ArrayBuffer.empty[String]
                    val stack = d.makeStack(2)
                    if stack.getDisplayName.endsWith(".name") || stack.getDisplayName.contains("projectred") then
                        found += s"$name item has an untranslated name '${stack.getDisplayName}'"
                    s.hold(stack)
                    val result = s.use(pos.down(), EnumFacing.UP)
                    val left = s.player.getHeldItemMainhand
                    if result != EnumActionResult.SUCCESS then found += s"placing a $name on the floor returned $result"
                    if !isStack(left, d) || left.getCount != 1 then found += s"placing one $name from a stack of 2 left $left in hand"
                    val tile = BlockMultipart.getTile(s.world, pos)
                    if tile == null then found += s"no multipart appeared at ${s.rel(pos)} for the $name"
                    else tile.partList match {
                        case Seq(g:GatePart) =>
                            if g.subID != d.meta then found += s"the $name item placed gate #${g.subID}, expected #${d.meta}"
                            if g.getType != d.partname then found += s"the $name is a ${g.getType} part, expected ${d.partname}"
                            if g.side != 0 then found += s"the $name placed on a floor is mounted on side ${g.side}"
                            if !isStack(g.pickItem(null), d) then found += s"pick-block on the $name gives ${g.pickItem(null)}"
                        case other => found += s"placing a $name produced parts $other"
                    }
                    found.toVector
                }
                s.failures ++= problems
            }
            s.ticks(10)
            val unseen = s.client { mc =>
                placed.collect { case ((name, d), pos) if { val g = clientGate(mc, pos); g == null || g.subID != d.meta } => name }
            }
            expect(s, unseen.isEmpty, s"the client does not show these placed gates: ${unseen.mkString(", ")}")
            s.screenshot("all-placed")
            for ((name, d), pos) <- placed if hasGate(s, pos) do {
                val problems = s.sync {
                    val found = ArrayBuffer.empty[String]
                    s.clearInventory()
                    s.clearDrops()
                    val broke = s.breakFromAbove(pos)
                    if !broke then found += s"breaking the $name reported failure"
                    if !s.world.isAirBlock(pos) then found += s"the $name left ${s.world.getBlockState(pos).getBlock.getRegistryName} behind when broken"
                    val lying = s.drops
                    val returned = lying.filter(isStack(_, d)).map(_.getCount).sum+s.count(isStack(_, d))
                    val foreign = lying.filterNot(isStack(_, d))
                    if returned != 1 then found += s"breaking one $name in survival returned $returned of its item (drops $lying)"
                    if foreign.nonEmpty then found += s"breaking the $name also dropped $foreign"
                    s.clearDrops()
                    found.toVector
                }
                s.failures ++= problems
            }
        },

        scenario("gates: gates on a wall and under a ceiling compute, turn with the screwdriver and drop their item") { s =>
            s.survival()
            // An OR gate on the east face of a floating block.
            val wall = s.at(0, 2, 0)
            s.set(wall, Blocks.STONEBRICK)
            s.hold(G.OR.makeStack(2))
            val wallResult = s.use(wall, EnumFacing.EAST)
            val wg = wall.east()
            s.must(hasGate(s, wg), s"an OR gate did not attach to the side of a block (result $wallResult)")
            expect(s, s.held.getCount == 1, s"placing a gate on a wall left ${s.held} of a stack of 2")
            expect(s, s.sync(gateAt(s, wg).side) == EnumFacing.WEST.getIndex, s"wall gate is mounted on side ${s.sync(gateAt(s, wg).side)}, expected west (4)")
            val front = pin(s, wg, 0)
            expect(s, front.getAxis != EnumFacing.Axis.X, s"wall gate's output points $front, out of the wall plane")
            val wallLamp = pinPos(s, wg, 0)
            s.vanillaLamp(wallLamp)
            s.ticks(6)
            expect(s, !s.vanillaLampLit(wallLamp), "wall OR gate lit its lamp without any input")
            s.redstoneBlock(pinPos(s, wg, 2))
            s.eventually(20, "the wall OR gate to light its lamp from a redstone block behind it")(s.vanillaLampLit(wallLamp))
            val turned = clickGate(s, wg, screwdriver)
            s.ticks(10)
            val front2 = pin(s, wg, 0)
            expect(s, turned == EnumActionResult.SUCCESS && front2 != front && front2.getAxis != EnumFacing.Axis.X,
                s"screwdriver on the wall gate ($turned) moved the output from $front to $front2")
            expect(s, emits(s, wg, 0) > 0, "turned wall OR gate stopped driving its output although a side input is still powered")
            s.eventually(20, "the lamp at the old output to go dark after the wall gate was turned")(!s.vanillaLampLit(wallLamp))
            s.sync { s.clearInventory(); s.clearDrops() }
            expect(s, breakGate(s, wg), "breaking the wall gate reported failure")
            expect(s, s.isAir(wg), "the wall gate's space was not cleared")
            val wallDrops = s.drops
            expect(s, wallDrops.size == 1 && isStack(wallDrops.head, G.OR) && wallDrops.head.getCount == 1, s"breaking the wall OR gate dropped $wallDrops")

            // A NOT gate hanging under a block.
            val roof = s.at(-5, 3, 0)
            s.set(roof, Blocks.STONEBRICK)
            s.hold(G.NOT.makeStack(2))
            val roofResult = s.use(roof, EnumFacing.DOWN)
            val cg = roof.down()
            s.must(hasGate(s, cg), s"a NOT gate did not attach to the underside of a block (result $roofResult)")
            expect(s, s.held.getCount == 1, s"placing a gate on a ceiling left ${s.held} of a stack of 2")
            expect(s, s.sync(gateAt(s, cg).side) == EnumFacing.UP.getIndex, s"ceiling gate is mounted on side ${s.sync(gateAt(s, cg).side)}, expected up (1)")
            val roofLamp = pinPos(s, cg, 0)
            s.vanillaLamp(roofLamp)
            s.eventually(20, "the ceiling NOT gate to light its lamp while unpowered")(s.vanillaLampLit(roofLamp))
            s.redstoneBlock(pinPos(s, cg, 2))
            s.eventually(20, "the ceiling NOT gate to switch its lamp off when powered")(!s.vanillaLampLit(roofLamp))
            s.sync { s.clearInventory(); s.clearDrops() }
            expect(s, breakGate(s, cg), "breaking the ceiling gate reported failure")
            val roofDrops = s.drops
            expect(s, roofDrops.size == 1 && isStack(roofDrops.head, G.NOT) && roofDrops.head.getCount == 1, s"breaking the ceiling NOT gate dropped $roofDrops")
        },

        scenario("gates: placement faces the player's view, works on glass and is refused where it cannot hold") { s =>
            // Output away from the player, like a vanilla repeater.
            for (look, i) <- Seq(EnumFacing.EAST, EnumFacing.NORTH, EnumFacing.WEST, EnumFacing.SOUTH).zipWithIndex do {
                val pos = s.at(-8+i*2, 0, -6)
                val floor = pos.down()
                val top = new Vec3d(floor.getX+.5, floor.getY+1.0, floor.getZ+.5)
                val eye = top.add(-look.getXOffset*2.0, 1.5, -look.getZOffset*2.0)
                s.hold(G.OR.makeStack)
                val (hit, result) = s.useLooking(eye, top)
                if expect(s, result == EnumActionResult.SUCCESS && hasGate(s, pos), s"placing an OR gate while looking $look failed ($result, hit $hit)") then
                    expect(s, pin(s, pos, 0) == look, s"a gate placed while looking $look has its output pointing ${pin(s, pos, 0)}; it should point away from the player")
            }

            s.survival()
            // Glass holds gates (it does not hold wires).
            s.set(s.at(0, 0, 0), Blocks.GLASS)
            s.hold(G.AND.makeStack(3))
            val onGlass = s.use(s.at(0, 0, 0), EnumFacing.UP)
            expect(s, onGlass == EnumActionResult.SUCCESS && hasGate(s, s.at(0, 1, 0)), s"an AND gate could not be placed on glass ($onGlass)")
            expect(s, s.held.getCount == 2, s"placing on glass left ${s.held} of 3")

            // The top of a bottom slab is not a surface a gate can sit on.
            s.set(s.at(3, 0, 0), Blocks.STONE_SLAB)
            val onSlab = s.use(s.at(3, 0, 0), EnumFacing.UP)
            expect(s, !hasGate(s, s.at(3, 0, 0)) && !hasGate(s, s.at(3, 1, 0)), s"a gate was placed on the top of a bottom slab ($onSlab)")
            expect(s, s.held.getCount == 2, s"a refused placement on a slab changed the stack to ${s.held}")

            // A gate on top of a gate, or a second gate in an occupied face.
            val (_, stacked) = s.useFromAbove(s.at(0, 1, 0))
            expect(s, s.isAir(s.at(0, 2, 0)) && s.sync(BlockMultipart.getTile(s.world, s.at(0, 1, 0)).partList.size) == 1,
                s"clicking a gate with another gate placed a second one ($stacked)")
            expect(s, s.held.getCount == 2, s"clicking a gate with a gate item changed the stack to ${s.held}")

            // An item with a damage value no gate uses (old worlds, /give) must not take the server down.
            val bogus = new ItemStack(G.OR.makeStack.getItem, 1, G.values.size+40)
            s.hold(bogus)
            try {
                val result = s.use(s.at(6, -1, 0), EnumFacing.UP)
                expect(s, !hasGate(s, s.at(6, 0, 0)), s"a gate item with unknown damage ${bogus.getItemDamage} placed something ($result)")
                expect(s, s.held.getCount == 1, s"a gate item with unknown damage was consumed: ${s.held}")
            } catch { case e:ScenarioFailure => throw e; case e:Throwable =>
                s.failures += s"right-clicking with a gate item of unknown damage ${bogus.getItemDamage} threw $e @ ${e.getStackTrace.take(3).mkString(" <- ")}"
            }
        },

        scenario("gates: OR, NOR, NOT and buffer gates follow their truth tables with levers and lamps") { s =>
            truthTable(s, "OR gate", G.OR, s.at(-9, 0, 0), Seq(1, 2, 3), Seq(0))(in => bit(in != 0, 1))
            truthTable(s, "NOR gate", G.NOR, s.at(-3, 0, 0), Seq(1, 2, 3), Seq(0))(in => bit(in == 0, 1))
            truthTable(s, "NOT gate", G.NOT, s.at(3, 0, 0), Seq(2), Seq(0, 1, 3))(in => bit(in == 0, 0xB))
            truthTable(s, "buffer gate", G.Buffer, s.at(9, 0, 0), Seq(2), Seq(0, 1, 3))(in => bit(in != 0, 0xB))
            s.screenshot()
        },

        scenario("gates: AND, NAND, XOR, XNOR and multiplexer follow their truth tables with levers and lamps") { s =>
            truthTable(s, "AND gate", G.AND, s.at(-9, 0, -4), Seq(1, 2, 3), Seq(0))(in => bit(in == 0xE, 1))
            truthTable(s, "NAND gate", G.NAND, s.at(-3, 0, -4), Seq(1, 2, 3), Seq(0))(in => bit(in != 0xE, 1))
            truthTable(s, "XOR gate", G.XOR, s.at(3, 0, -4), Seq(1, 3), Seq(0))(in => bit(((in&2) != 0) != ((in&8) != 0), 1))
            truthTable(s, "XNOR gate", G.XNOR, s.at(9, 0, -4), Seq(1, 3), Seq(0))(in => bit(((in&2) != 0) == ((in&8) != 0), 1))
            // Back pin selects: low passes side 1, high passes side 3.
            truthTable(s, "multiplexer", G.Multiplexer, s.at(0, 0, 4), Seq(1, 2, 3), Seq(0)) { in =>
                bit(if (in&4) != 0 then (in&8) != 0 else (in&2) != 0, 1)
            }
        },

        scenario("gates: a NOT gate between red alloy wires inverts a lever and feeds vanilla dust") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.NOT, c)
            val back = pin(s, c, 2); val front = pin(s, c, 0)
            val leverPos = c.offset(back, 3); val lamp = c.offset(front, 3)
            s.lever(leverPos)
            lay(s, redAlloy, Seq(c.offset(back, 2), c.offset(back, 1), c.offset(front, 1), c.offset(front, 2)))
            s.vanillaLamp(lamp)
            val dust = pinPos(s, c, 1)
            s.set(dust, Blocks.REDSTONE_WIRE)
            s.eventually(20, "the lamp behind lever(off) -> wire -> NOT -> wire to light")(s.vanillaLampLit(lamp))
            expect(s, wireSignal(s, c.offset(front, 1)) >= 200, s"red alloy wire at the NOT gate's output carries ${wireSignal(s, c.offset(front, 1))}, expected a full signal")
            expect(s, s.sync(s.world.getBlockState(dust).getValue(BlockRedstoneWire.POWER).intValue) == 15,
                s"vanilla dust at the NOT gate's side output has power ${s.sync(s.world.getBlockState(dust).getValue(BlockRedstoneWire.POWER))}, expected 15")
            s.flip(leverPos)
            s.eventually(20, "the lamp to go dark when the lever powers the NOT gate through wire")(!s.vanillaLampLit(lamp))
            s.ticks(4)
            expect(s, wireSignal(s, c.offset(front, 1)) == 0, s"output wire still carries ${wireSignal(s, c.offset(front, 1))} with the NOT gate powered")
            expect(s, s.sync(s.world.getBlockState(dust).getValue(BlockRedstoneWire.POWER).intValue) == 0, "vanilla dust at the side output stayed powered")
            // Cutting the input wire releases the gate again.
            s.breakFromAbove(c.offset(back, 1))
            s.eventually(20, "the lamp to relight after the input wire was cut")(s.vanillaLampLit(lamp))
        },

        scenario("gates: the screwdriver turns an OR gate a quarter per click and the lit lamp follows") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.OR, c)
            val dirs = (0 until 4).map(pin(s, c, _))
            val source = c.offset(dirs(2))
            s.redstoneBlock(source)
            val lamps = Seq(0, 1, 3).map(r => c.offset(dirs(r)))
            lamps.foreach(s.vanillaLamp)
            s.survival()
            val driver = screwdriver
            s.hold(driver)
            val fronts = ArrayBuffer.empty[EnumFacing]
            for turn <- 0 to 4 do {
                s.ticks(12)
                val front = pin(s, c, 0)
                fronts += front
                val lit = lamps.filter(s.vanillaLampLit)
                val want = if c.offset(front) == source then Seq.empty[BlockPos] else Seq(c.offset(front))
                expect(s, lit == want, s"after $turn turns the OR gate faces $front; lit lamps at ${lit.map(s.rel)}, expected ${want.map(s.rel)}")
                val clientRotation = s.client { mc => Option(clientGate(mc, c)).map(_.rotation).getOrElse(-1) }
                expect(s, clientRotation == s.sync(gateAt(s, c).rotation), s"after $turn turns the client shows rotation $clientRotation, server ${s.sync(gateAt(s, c).rotation)}")
                if turn < 4 then {
                    val (eye, target) = aim(s, c)
                    val result = s.useLooking(eye, target)._2
                    expect(s, result == EnumActionResult.SUCCESS, s"screwdriver click $turn on the gate returned $result")
                }
            }
            expect(s, fronts.take(4).distinct.size == 4 && fronts(4) == fronts(0), s"four screwdriver clicks should visit all four directions and return; saw $fronts")
            val wear = s.held
            if Configurator.unbreakableScrewdriver then expect(s, wear.getItemDamage == 0, s"unbreakable screwdriver took damage: $wear")
            else expect(s, !wear.isEmpty && wear.getItemDamage == 4, s"four turns in survival should wear the screwdriver by 4, it is ${if wear.isEmpty then "gone" else wear.getItemDamage.toString}")
        },

        scenario("gates: sneak-clicking with the screwdriver disables OR and AND inputs one shape at a time") { s =>
            // OR gate with only side 1 powered: the lamp tells whether that input is currently enabled.
            val c = s.at(-4, 0, 0)
            put(s, G.OR, c)
            val lamp = pinPos(s, c, 0)
            s.vanillaLamp(lamp)
            s.redstoneBlock(pinPos(s, c, 1))
            s.eventually(20, "the OR gate to light from its side input")(s.vanillaLampLit(lamp))
            for (shape, click) <- Seq(1, 2, 4, 5, 6, 3, 0).zipWithIndex do {
                val result = clickGate(s, c, screwdriver, sneak = true)
                s.ticks(12)
                val seen = s.sync(gateAt(s, c).shape)
                val enabled = (shape&1) == 0
                expect(s, result == EnumActionResult.SUCCESS && seen == shape, s"sneak-click ${click+1} on the OR gate ($result) gave shape $seen, expected $shape")
                expect(s, s.vanillaLampLit(lamp) == enabled, s"OR gate in shape $seen: lamp ${if s.vanillaLampLit(lamp) then "lit" else "dark"}, but side 1 is ${if enabled then "enabled" else "disabled"}")
                val clientShape = s.client { mc => Option(clientGate(mc, c)).map(_.shape).getOrElse(-1) }
                expect(s, clientShape == seen, s"client shows OR gate shape $clientShape, server $seen")
            }
            // A plain screwdriver click must not change the shape, a sneak click must not rotate.
            val before = s.sync { val g = gateAt(s, c); (g.shape, g.rotation) }
            clickGate(s, c, screwdriver, sneak = true)
            val mid = s.sync { val g = gateAt(s, c); (g.shape, g.rotation) }
            expect(s, mid._2 == before._2 && mid._1 != before._1, s"sneak-click changed (shape, rotation) from $before to $mid")

            // AND gate with two of three inputs powered only fires once the third input is disabled.
            val a = s.at(4, 0, 0)
            put(s, G.AND, a)
            val andLamp = pinPos(s, a, 0)
            s.vanillaLamp(andLamp)
            s.redstoneBlock(pinPos(s, a, 1)); s.redstoneBlock(pinPos(s, a, 2))
            s.ticks(12)
            expect(s, !s.vanillaLampLit(andLamp), "a three-input AND gate fired with only two inputs powered")
            for _ <- 1 to 3 do clickGate(s, a, screwdriver, sneak = true)
            expect(s, s.sync(gateAt(s, a).shape) == 4, s"three sneak-clicks put the AND gate in shape ${s.sync(gateAt(s, a).shape)}, expected 4 (side 3 disabled)")
            s.eventually(20, "the AND gate to fire once its unpowered third input is disabled")(s.vanillaLampLit(andLamp))
        },

        scenario("gates: pulse former gives one short pulse per rising edge") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.Pulse, c)
            val lamp = pinPos(s, c, 0); val in = pinPos(s, c, 2)
            s.vanillaLamp(lamp); s.lever(in)
            s.ticks(6)
            def sample = bit(emits(s, c, 0) > 0, 1)|bit(s.vanillaLampLit(lamp), 2)
            val rise = trace(s)(sample) { s.ticks(2); lever(s, in, true); s.ticks(30) }
            expect(s, rise.rising(1).size == 1, s"a rising edge should give exactly one pulse; output per tick: ${rise.runs}")
            expect(s, rise.high(1) >= 1 && rise.high(1) <= 3, s"the pulse should last about 2 ticks, it was high for ${rise.high(1)} sampled ticks: ${rise.runs}")
            expect(s, rise.high(2) > 0, s"the lamp at the pulse former's output never flashed: ${rise.runs}")
            expect(s, rise.values.nonEmpty && rise.values.last == 0, s"with the lever still on the output or lamp stayed on: ${rise.runs}")
            val fall = trace(s)(sample) { s.ticks(2); lever(s, in, false); s.ticks(20) }
            expect(s, fall.high(1) == 0, s"releasing the lever produced a pulse: ${fall.runs}")
            val again = trace(s)(sample) { s.ticks(2); lever(s, in, true); s.ticks(20) }
            expect(s, again.rising(1).size == 1, s"the second rising edge should pulse once more: ${again.runs}")
        },

        scenario("gates: repeater delay steps 2, 4, 6, 8, 16 ticks by hand clicks and wraps after nine") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.Repeater, c)
            val lamp = pinPos(s, c, 0); val in = pinPos(s, c, 2)
            s.vanillaLamp(lamp); s.lever(in)
            s.ticks(6)
            def measure(on:Boolean, wait:Int):(Option[Long], Trace) = {
                var t0 = 0L
                val t = trace(s)(bit(emits(s, c, 0) > 0, 1)) {
                    s.ticks(2)
                    t0 = s.sync { s.setLever(in, on); s.world.getTotalWorldTime }
                    s.ticks(wait)
                }
                ((if on then t.rising(1) else t.falling(1)).find(_ > t0).map(_-t0), t)
            }
            def checkDelay(expected:Int, label:String):Unit = {
                val (up, upTrace) = measure(true, expected+8)
                expect(s, up.exists(d => d >= expected-1 && d <= expected+1), s"repeater $label: output rose ${up.getOrElse("never")} ticks after the lever, expected $expected (${upTrace.runs})")
                val (down, downTrace) = measure(false, expected+8)
                expect(s, down.exists(d => d >= expected-1 && d <= expected+1), s"repeater $label: output fell ${down.getOrElse("never")} ticks after the lever, expected $expected (${downTrace.runs})")
            }
            checkDelay(2, "as placed")
            s.eventually(10, "the lamp to be dark before the repeater is reconfigured")(!s.vanillaLampLit(lamp))
            for (delay, step) <- Seq(4, 6, 8, 16).zipWithIndex do {
                val result = clickGate(s, c, ItemStack.EMPTY)
                // An empty-handed right click always returns PASS from the server's handler; only the effect counts.
                expect(s, s.sync(gateAt(s, c).shape) == step+1,
                    s"empty-hand click ${step+1} on the repeater ($result) gave shape ${s.sync(gateAt(s, c).shape)}, expected ${step+1}")
                checkDelay(delay, s"after ${step+1} clicks")
            }
            // A lamp really follows: on with the lever, off after it.
            lever(s, in, true)
            s.eventually(40, "the repeater's lamp to light")(s.vanillaLampLit(lamp))
            lever(s, in, false)
            s.eventually(40, "the repeater's lamp to go dark")(!s.vanillaLampLit(lamp))
            for _ <- 1 to 5 do clickGate(s, c, ItemStack.EMPTY)
            expect(s, s.sync(gateAt(s, c).shape) == 0, s"nine clicks should wrap the repeater back to its shortest delay, shape is ${s.sync(gateAt(s, c).shape)}")
            checkDelay(2, "after wrapping around")
        },

        scenario("gates: timer flashes every 2 s, is held by a back signal and follows the interval set in its GUI") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.Timer, c)
            val lamp = pinPos(s, c, 0); val hold = pinPos(s, c, 2)
            s.vanillaLamp(lamp); s.lever(hold)
            def sample = bit(emits(s, c, 0) > 0, 1)|bit(s.vanillaLampLit(lamp), 2)|bit(emits(s, c, 1) > 0, 4)|bit(emits(s, c, 3) > 0, 8)
            def interval = s.sync(gateAt(s, c).getLogic[gi.ITimerGuiLogic].getTimerMax)

            val free = trace(s)(sample) { s.ticks(130) }
            expect(s, free.rising(1).size >= 2, s"a fresh timer should pulse about every 40 ticks; front output per tick: ${free.runs}")
            expect(s, free.gaps(1).forall(g => g >= 39 && g <= 41), s"timer pulses came ${free.gaps(1)} ticks apart, expected 40")
            expect(s, free.high(2) > 0, "the lamp at the timer's output never flashed")
            expect(s, free.high(4) > 0 && free.high(8) > 0, s"the timer should pulse on both sides as well as the front: ${free.runs}")

            lever(s, hold, true)
            val held = trace(s)(sample) { s.ticks(100) }.skip(4)
            expect(s, held.high(1) == 0, s"the timer kept pulsing while its back input was powered: ${held.runs}")
            var released = 0L
            val resumed = trace(s)(sample) { released = s.sync { s.setLever(hold, false); s.world.getTotalWorldTime }; s.ticks(60) }
            val first = resumed.rising(1).find(_ > released).map(_-released)
            expect(s, first.exists(d => d >= 36 && d <= 41), s"after release the timer should restart its count and pulse ~38 ticks later; it pulsed after ${first.getOrElse("never")} (${resumed.runs})")

            clickGate(s, c, ItemStack.EMPTY)
            awaitScreen(s, "GuiTimer")
            expect(s, interval == 40, s"a fresh timer reports an interval of $interval ticks, expected 40")
            timerButton(s, c, 20)
            s.eventually(40, "the +1s button to raise the server's timer interval to 60 ticks")(interval == 60)
            awaitClient(s, 40, "the client's timer to show 60 ticks (GUI label)")(mc => clientGate(mc, c).getLogic[gi.ITimerGuiLogic].getTimerMax == 60)
            closeScreen(s)
            expect(s, s.clientScreen == "", s"the timer GUI did not close: ${s.clientScreen}")
            val slow = trace(s)(sample) { s.ticks(200) }
            expect(s, slow.rising(1).size >= 2 && slow.gaps(1).forall(g => g >= 59 && g <= 61), s"after +1s the timer pulses ${slow.gaps(1)} ticks apart, expected 60 (${slow.runs})")

            val floor = math.max(4, Configurator.minTimerTicks)
            timerButton(s, c, -200)
            s.eventually(40, s"-10s to clamp the interval at the minimum of $floor ticks")(interval == floor)
            timerButton(s, c, 200)
            s.eventually(40, s"+10s from the minimum to give ${floor+200} ticks")(interval == floor+200)
        },

        scenario("gates: counter counts lever pulses between zero and the maximum set in its GUI") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.Counter, c)
            val full = pinPos(s, c, 0); val empty = pinPos(s, c, 2)
            val up = pinPos(s, c, 1); val down = pinPos(s, c, 3)
            s.sync { s.vanillaLamp(full); s.vanillaLamp(empty); s.lever(up); s.lever(down) }
            def logic = gateAt(s, c).getLogic[gi.ICounterGuiLogic]
            def value = s.sync(logic.getCounterValue)
            def lamps = s.sync((s.vanillaLampLit(full), s.vanillaLampLit(empty)))
            def settle():Unit = s.ticks(10)

            s.eventually(20, "a fresh counter (value 0) to light the lamp behind it")(s.vanillaLampLit(empty))
            expect(s, !s.vanillaLampLit(full), "a fresh counter lit its 'maximum reached' lamp")

            clickGate(s, c, ItemStack.EMPTY)
            awaitScreen(s, "GuiCounter")
            expect(s, s.sync((logic.getCounterMax, logic.getCounterIncr, logic.getCounterDecr)) == (10, 1, 1), s"fresh counter settings are ${s.sync((logic.getCounterMax, logic.getCounterIncr, logic.getCounterDecr))}, expected (10,1,1)")
            counterButton(s, c, 0, -5); counterButton(s, c, 0, -1); counterButton(s, c, 0, -1)
            s.eventually(40, "the maximum buttons (-5, -1, -1) to lower the counter's maximum to 3")(logic.getCounterMax == 3)
            awaitClient(s, 40, "the client's counter to show maximum 3")(mc => clientGate(mc, c).getLogic[gi.ICounterGuiLogic].getCounterMax == 3)
            closeScreen(s)

            pulse(s, up); settle()
            expect(s, value == 1, s"one pulse on the increment side gives value $value, expected 1")
            expect(s, lamps == (false, false), s"at 1 of 3 neither lamp should be lit; (max, zero) lamps are $lamps")
            pulse(s, up); pulse(s, up); settle()
            expect(s, value == 3 && lamps == (true, false), s"after three pulses: value $value, (max, zero) lamps $lamps; expected 3 and (true,false)")
            pulse(s, up); settle()
            expect(s, value == 3, s"a pulse beyond the maximum changed the value to $value")
            awaitClient(s, 40, "the client's counter to show value 3")(mc => clientGate(mc, c).getLogic[gi.ICounterGuiLogic].getCounterValue == 3)
            pulse(s, down); settle()
            expect(s, value == 2 && lamps == (false, false), s"one decrement from 3: value $value, lamps $lamps; expected 2 and both dark")
            pulse(s, down); pulse(s, down); pulse(s, down); settle()
            expect(s, value == 0 && lamps == (false, true), s"decrementing past zero: value $value, lamps $lamps; expected 0 and (false,true)")

            // Increment of 2: 0 -> 2 -> 3 (clamped).
            counterButton(s, c, 1, 1)
            s.eventually(40, "the increment button (+1) to raise the step to 2")(logic.getCounterIncr == 2)
            pulse(s, up); settle()
            expect(s, value == 2, s"with an increment of 2 one pulse gives $value, expected 2")
            pulse(s, up); settle()
            expect(s, value == 3 && lamps == (true, false), s"a second +2 should clamp at the maximum 3; value $value, lamps $lamps")

            // Raising the maximum above the value releases the 'maximum' output.
            counterButton(s, c, 0, 5)
            s.eventually(40, "the maximum to rise to 8")(logic.getCounterMax == 8)
            s.eventually(30, "the 'maximum reached' lamp to go dark after the maximum was raised above the value")(!s.vanillaLampLit(full))

            // Swapped inputs after a sneak-click with the screwdriver.
            clickGate(s, c, screwdriver, sneak = true)
            s.ticks(6)
            val before = value
            pulse(s, up); settle()
            expect(s, value == before-1, s"after sneak-clicking the counter its sides should swap: a pulse on the old increment side took $before to $value")
        },

        scenario("gates: RS, toggle and transparent latches hold what they were told") { s =>
            // RS latch: sides set/reset, front and back are the two complementary outputs.
            val rs = s.at(-7, 0, 0)
            put(s, G.SRLatch, rs)
            val rsFront = pinPos(s, rs, 0); val rsBack = pinPos(s, rs, 2); val set1 = pinPos(s, rs, 1); val set3 = pinPos(s, rs, 3)
            s.sync { s.vanillaLamp(rsFront); s.vanillaLamp(rsBack); s.lever(set1); s.lever(set3) }
            def rsLamps = s.sync((s.vanillaLampLit(rsFront), s.vanillaLampLit(rsBack)))
            s.ticks(12)
            s.note(s"freshly placed RS latch: (front, back) lamps are $rsLamps")
            expect(s, rsLamps._1 != rsLamps._2, s"a fresh RS latch should light exactly one of its two outputs; (front, back) = $rsLamps")
            pulse(s, set3); s.ticks(6)
            expect(s, rsLamps == (true, false), s"after a pulse on side 3 the RS latch shows (front, back) = $rsLamps, expected (true,false)")
            pulse(s, set1); s.ticks(6)
            expect(s, rsLamps == (false, true), s"after a pulse on side 1 the RS latch shows (front, back) = $rsLamps, expected (false,true)")
            pulse(s, set1); s.ticks(6)
            expect(s, rsLamps == (false, true), s"repeating the same input changed the RS latch to $rsLamps")
            pulse(s, set3); s.ticks(6)
            expect(s, rsLamps == (true, false), s"the RS latch did not switch back on side 3: $rsLamps")
            // Both inputs at once: outputs off until one is released.
            lever(s, set1, true); s.ticks(8); lever(s, set3, true); s.ticks(12)
            expect(s, rsLamps == (false, false), s"with both inputs held the RS latch should drive neither output; lamps $rsLamps")
            lever(s, set1, false); s.ticks(12)
            expect(s, rsLamps == (true, false), s"releasing side 1 while side 3 is held should leave the latch on side 3's state; lamps $rsLamps")
            lever(s, set3, false); s.ticks(10)
            expect(s, rsLamps == (true, false), s"releasing the last input changed the RS latch to $rsLamps")

            // Toggle latch: every rising edge on a side, or a hand click, swaps front and back.
            val tg = s.at(0, 0, 0)
            put(s, G.ToggleLatch, tg)
            val tgFront = pinPos(s, tg, 0); val tgBack = pinPos(s, tg, 2); val tgIn = pinPos(s, tg, 1)
            s.sync { s.vanillaLamp(tgFront); s.vanillaLamp(tgBack); s.lever(tgIn) }
            def tgLamps = s.sync((s.vanillaLampLit(tgFront), s.vanillaLampLit(tgBack)))
            s.ticks(12)
            expect(s, tgLamps == (true, false), s"a fresh toggle latch shows (front, back) = $tgLamps, expected (true,false)")
            lever(s, tgIn, true); s.ticks(12)
            expect(s, tgLamps == (false, true), s"a rising edge should flip the toggle latch; lamps $tgLamps")
            lever(s, tgIn, false); s.ticks(12)
            expect(s, tgLamps == (false, true), s"releasing the lever flipped the toggle latch again; lamps $tgLamps")
            lever(s, tgIn, true); s.ticks(12)
            expect(s, tgLamps == (true, false), s"the second rising edge should flip back; lamps $tgLamps")
            val hand = clickGate(s, tg, ItemStack.EMPTY)
            s.ticks(12)
            expect(s, tgLamps == (false, true), s"an empty-hand click ($hand) should flip the toggle latch to (false,true); lamps $tgLamps")

            // Transparent latch: back is 'enable', side 3 is data, front and side 1 are outputs.
            val tl = s.at(7, 0, 0)
            put(s, G.TransparentLatch, tl)
            val out0 = pinPos(s, tl, 0); val out1 = pinPos(s, tl, 1); val enable = pinPos(s, tl, 2); val data = pinPos(s, tl, 3)
            s.sync { s.vanillaLamp(out0); s.vanillaLamp(out1); s.lever(enable); s.lever(data) }
            def tlLamps = s.sync((s.vanillaLampLit(out0), s.vanillaLampLit(out1)))
            lever(s, data, true); s.ticks(12)
            expect(s, tlLamps == (false, false), s"data without enable reached the transparent latch's outputs: $tlLamps")
            lever(s, enable, true); s.ticks(12)
            expect(s, tlLamps == (true, true), s"enable + data should light both outputs: $tlLamps")
            lever(s, data, false); s.ticks(12)
            expect(s, tlLamps == (false, false), s"while enabled the outputs should follow data down: $tlLamps")
            lever(s, data, true); s.ticks(12); lever(s, enable, false); s.ticks(6); lever(s, data, false); s.ticks(12)
            expect(s, tlLamps == (true, true), s"the latch should hold 'on' after enable dropped: $tlLamps")
            lever(s, enable, true); s.ticks(12)
            expect(s, tlLamps == (false, false), s"re-enabling with data off should clear the outputs: $tlLamps")
        },

        scenario("gates: state cell times out after its input and synchronizer fires once both sides have pulsed") { s =>
            val sc = s.at(-5, 0, 0)
            put(s, G.StateCell, sc)
            val trigger = pinPos(s, sc, 2); val running = pinPos(s, sc, 3)
            s.sync { s.lever(trigger); s.vanillaLamp(running); s.vanillaLamp(pinPos(s, sc, 0)) }
            s.ticks(6)
            def cell = bit(emits(s, sc, 0) > 0, 1)|bit(emits(s, sc, 3) > 0, 8)
            expect(s, s.sync(cell) == 0, s"an idle state cell drives ${pinNames(s.sync(cell))}")
            val heldOn = trace(s)(cell) { lever(s, trigger, true); s.ticks(60) }.skip(5)
            expect(s, heldOn.values.nonEmpty && heldOn.values.forall(_ == 8), s"while its back input is held a state cell should only drive side 3; per tick: ${heldOn.runs}")
            expect(s, s.vanillaLampLit(running), "the lamp at the state cell's side output is dark while it is triggered")
            var released = 0L
            val timeout = trace(s)(cell) { released = s.sync { s.setLever(trigger, false); s.world.getTotalWorldTime }; s.ticks(70) }
            val done = timeout.rising(1).find(_ > released).map(_-released)
            val dropped = timeout.falling(8).find(_ > released).map(_-released)
            expect(s, done.exists(d => d >= 36 && d <= 41), s"the state cell's front should pulse ~38 ticks after its input is released; it pulsed after ${done.getOrElse("never")} (${timeout.runs})")
            expect(s, dropped == done, s"side 3 should drop when the front pulses; it dropped after ${dropped.getOrElse("never")}, front pulsed after ${done.getOrElse("never")}")
            expect(s, timeout.rising(1).size == 1 && timeout.values.last == 0, s"the state cell should give one closing pulse and go idle: ${timeout.runs}")

            val sy = s.at(5, 0, 0)
            put(s, G.Synchronizer, sy)
            val left = pinPos(s, sy, 3); val right = pinPos(s, sy, 1); val reset = pinPos(s, sy, 2); val out = pinPos(s, sy, 0)
            s.sync { s.lever(left); s.lever(right); s.lever(reset); s.vanillaLamp(out) }
            s.ticks(6)
            def sync = bit(emits(s, sy, 0) > 0, 1)|bit(s.vanillaLampLit(out), 2)
            val one = trace(s)(sync) { pulse(s, right); s.ticks(12) }
            expect(s, one.high(1) == 0, s"the synchronizer fired after only one side pulsed: ${one.runs}")
            val both = trace(s)(sync) { pulse(s, left); s.ticks(16) }
            expect(s, both.rising(1).size == 1 && both.high(1) <= 3, s"once both sides have pulsed the synchronizer should give one short pulse: ${both.runs}")
            expect(s, both.high(2) > 0, s"the lamp at the synchronizer's output never flashed: ${both.runs}")
            val again = trace(s)(sync) { pulse(s, left); s.ticks(12) }
            expect(s, again.high(1) == 0, s"after firing, one side alone made the synchronizer fire again: ${again.runs}")
            // Reset forgets the stored side.
            val afterReset = trace(s)(sync) { pulse(s, reset); pulse(s, right); s.ticks(12) }
            expect(s, afterReset.high(1) == 0, s"a back (reset) pulse should forget the stored side; the synchronizer fired: ${afterReset.runs}")
            val complete = trace(s)(sync) { pulse(s, left); s.ticks(16) }
            expect(s, complete.rising(1).size == 1, s"after the reset, right then left should fire once: ${complete.runs}")
        },

        scenario("gates: sequencer walks its four outputs in order and reverses when reconfigured") { s =>
            val c = s.at(0, 0, 0)
            val rules = s.sync(s.world.getGameRules)
            // The sequencer follows the time of day, which the runner freezes.
            s.sync { rules.setOrCreateGameRule("doDaylightCycle", "true") }
            try {
                put(s, G.Sequencer, c)
                val lamps = (0 until 4).map(r => pinPos(s, c, r))
                s.sync { lamps.foreach(s.vanillaLamp) }
                def sample = emitMask(s, c, 0 until 4)
                def order(t:Trace):Vector[Int] = t.values.foldLeft(Vector.empty[Int])((acc, v) => if acc.lastOption.contains(v) then acc else acc :+ v)
                def lengths(t:Trace):Vector[Int] = {
                    val runs = ArrayBuffer.empty[Int]
                    var i = 0
                    while i < t.values.size do { var j = i; while j < t.values.size && t.values(j) == t.values(i) do j += 1; runs += j-i; i = j }
                    runs.toVector
                }
                val forward = trace(s)(sample) { s.ticks(175) }.skip(2)
                expect(s, forward.values.forall(v => Integer.bitCount(v) == 1), s"exactly one sequencer output should be high at any time; masks per tick: ${forward.runs}")
                val seen = order(forward).map(v => Integer.numberOfTrailingZeros(v))
                expect(s, seen.size >= 4 && seen.zip(seen.drop(1)).forall((a, b) => b == (a+1)%4), s"sequencer outputs should step front, side1, back, side3; saw pins $seen")
                val inner = lengths(forward).drop(1).dropRight(1)
                expect(s, inner.nonEmpty && inner.forall(n => n >= 39 && n <= 41), s"each sequencer step should last 40 ticks; complete steps lasted $inner")
                val current = Integer.numberOfTrailingZeros(s.sync(sample))
                s.eventually(60, "the lamp at the sequencer's active output to be lit")(lamps.indices.exists(r => s.vanillaLampLit(lamps(r)) && emits(s, c, r) > 0))
                s.note(s"sequencer active pin at world time ${s.sync(s.world.getWorldTime)}: $current")

                clickGate(s, c, screwdriver, sneak = true)
                val backward = trace(s)(sample) { s.ticks(130) }.skip(2)
                val reversed = order(backward).map(v => Integer.numberOfTrailingZeros(v))
                expect(s, reversed.size >= 3 && reversed.zip(reversed.drop(1)).forall((a, b) => b == (a+3)%4), s"a reconfigured sequencer should step the other way round; saw pins $reversed")

                // Players stop the sun with /gamerule; note what the sequencer does then.
                s.sync { rules.setOrCreateGameRule("doDaylightCycle", "false") }
                val frozen = trace(s)(sample) { s.ticks(90) }
                if order(frozen).size <= 1 then s.note("sequencer stops stepping while doDaylightCycle is false (it follows the time of day, as in the 1.21.1 reference)")
            } finally s.sync { rules.setOrCreateGameRule("doDaylightCycle", "false"); s.world.setWorldTime(6000) }
        },

        scenario("gates: randomizers keep changing while powered and hold their outputs when the signal stops") { s =>
            val r = s.at(-5, 0, 0)
            put(s, G.Randomizer, r)
            val rIn = pinPos(s, r, 2)
            Seq(0, 1, 3).foreach(p => s.vanillaLamp(pinPos(s, r, p)))
            s.ticks(6)
            expect(s, emitMask(s, r, Seq(0, 1, 3)) == 0, s"an unpowered fresh randomizer drives ${pinNames(emitMask(s, r, Seq(0, 1, 3)))}")
            s.redstoneBlock(rIn)
            val live = trace(s)(emitMask(s, r, Seq(0, 1, 3))) { s.ticks(160) }.skip(4)
            expect(s, live.values.distinct.size >= 4, s"a powered randomizer should wander through output combinations; saw only ${live.values.distinct.map(pinNames)} in 160 ticks")
            for p <- Seq(0, 1, 3) do
                expect(s, live.high(1<<p) > 0 && live.high(1<<p) < live.values.size, s"randomizer output ${pinNames(1<<p)} was high ${live.high(1<<p)} of ${live.values.size} ticks; it should be both on and off at times")
            s.redstoneBlock(rIn, on = false)
            s.ticks(6)
            val held = trace(s)(emitMask(s, r, Seq(0, 1, 3))) { s.ticks(40) }
            expect(s, held.values.distinct.size == 1, s"an unpowered randomizer should hold its last outputs; they changed: ${held.runs}")

            val d = s.at(5, 0, 0)
            put(s, G.DecRandomizer, d)
            val dIn = pinPos(s, d, 2)
            Seq(0, 1, 3).foreach(p => s.vanillaLamp(pinPos(s, d, p)))
            s.ticks(8)
            expect(s, Integer.bitCount(emitMask(s, d, Seq(0, 1, 3))) == 1, s"an idle decoding randomizer should drive exactly one output, it drives ${pinNames(emitMask(s, d, Seq(0, 1, 3)))}")
            s.redstoneBlock(dIn)
            val decoded = trace(s)(emitMask(s, d, Seq(0, 1, 3))) { s.ticks(160) }.skip(4)
            expect(s, decoded.values.forall(v => Integer.bitCount(v) == 1), s"a decoding randomizer must always drive exactly one output: ${decoded.runs}")
            expect(s, decoded.values.distinct.size == 3, s"a powered decoding randomizer should visit all three outputs; saw ${decoded.values.distinct.map(pinNames)}")
            s.redstoneBlock(dIn, on = false)
            s.ticks(6)
            val steady = trace(s)(emitMask(s, d, Seq(0, 1, 3))) { s.ticks(40) }
            expect(s, steady.values.distinct.size == 1 && Integer.bitCount(steady.values.head) == 1, s"an unpowered decoding randomizer should hold one output: ${steady.runs}")
        },

        scenario("gates: light sensor reports daylight and block light as an analog level and reads zero in a sealed box") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.LightSensor, c)
            val back = pinPos(s, c, 2)
            def level = emits(s, c, 2)
            def lights = s.sync((s.world.getLightFor(net.minecraft.world.EnumSkyBlock.SKY, c), s.world.getSkylightSubtracted, s.world.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, c)))
            if !s.eventually(100, "a light sensor under the open midday sky to output level 15 at its back")(level == 15) then
                s.note(s"light sensor level $level with (sky, subtracted, block) = $lights")
            expect(s, Seq(0, 1, 3).forall(emits(s, c, _) == 0), "the light sensor drives a pin other than its back")
            s.vanillaLamp(back)
            s.eventually(20, "the lamp behind the light sensor to light in daylight")(s.vanillaLampLit(back))
            s.air(back)

            try {
                // Sneak-clicks cycle: both -> sky only -> block light only -> both.
                clickGate(s, c, screwdriver, sneak = true)
                expect(s, s.sync(gateAt(s, c).shape) == 1, s"first sneak-click gave light sensor shape ${s.sync(gateAt(s, c).shape)}, expected 1 (sky)")
                clickGate(s, c, screwdriver, sneak = true)
                expect(s, s.sync(gateAt(s, c).shape) == 2, s"second sneak-click gave light sensor shape ${s.sync(gateAt(s, c).shape)}, expected 2 (block light)")
                if !s.eventually(100, "a block-light sensor in daylight with no light source nearby to read 0")(level == 0) then
                    s.note(s"block-light sensor level $level with (sky, subtracted, block) = $lights")
                val glow = pinPos(s, c, 1)
                s.set(glow, Blocks.GLOWSTONE)
                if !s.eventually(100, "a block-light sensor next to glowstone to read 14")(level == 14) then
                    s.note(s"block-light sensor beside glowstone: level $level with (sky, subtracted, block) = $lights")
                s.air(glow)
                s.eventually(100, "the block-light sensor to fall back to 0 after the glowstone was removed")(level == 0)
                clickGate(s, c, screwdriver, sneak = true)
                expect(s, s.sync(gateAt(s, c).shape) == 0, s"third sneak-click gave light sensor shape ${s.sync(gateAt(s, c).shape)}, expected 0 again")
                clickGate(s, c, screwdriver, sneak = true)

                // Sky mode, sealed in stone: no light of any kind, by day and by night.
                s.sync { for f <- EnumFacing.VALUES if f != EnumFacing.DOWN do s.world.setBlockState(c.offset(f), Blocks.STONE.getDefaultState, 3) }
                if !s.eventually(200, "a sky-light sensor sealed in stone to read 0 by day")(level == 0) then
                    s.note(s"sealed sky sensor by day: level $level with (sky, subtracted, block) = $lights")
                s.sync(s.world.setWorldTime(18000))
                s.ticks(40)
                val night = level
                expect(s, night == 0, s"a sky-light sensor sealed in stone outputs level $night at midnight with (sky, subtracted, block) = $lights; darkness should read 0 (sky light minus the night dimming goes negative)")
                val busy = trace(s)(level) { s.ticks(20) }
                expect(s, busy.values.distinct.size == 1, s"the sealed sensor's output keeps changing at night: ${busy.runs}")
            } finally s.sync(s.world.setWorldTime(6000))
        },

        scenario("gates: rain sensor switches on in the rain under open sky and off under a roof") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.RainSensor, c)
            val lamp = pinPos(s, c, 2)
            s.vanillaLamp(lamp)
            s.ticks(10)
            expect(s, emits(s, c, 2) == 0 && !s.vanillaLampLit(lamp), s"rain sensor outputs ${emits(s, c, 2)} in clear weather")
            val info = s.sync(s.world.getWorldInfo)
            try {
                s.sync { info.setCleanWeatherTime(0); info.setRainTime(20000); info.setRaining(true) }
                if s.eventually(300, "the world to start raining")(s.world.isRaining) then {
                    expect(s, s.sync(s.world.canBlockSeeSky(c)), "the arena gate cannot see the sky; rain expectations below do not apply")
                    s.eventually(40, "the rain sensor to output at its back while it rains")(emits(s, c, 2) == 15)
                    s.eventually(40, "the lamp behind the rain sensor to light in the rain")(s.vanillaLampLit(lamp))
                    expect(s, Seq(0, 1, 3).forall(emits(s, c, _) == 0), "the rain sensor drives a pin other than its back")
                    s.set(c.up(3), Blocks.STONE)
                    s.eventually(40, "the rain sensor to switch off under a roof")(emits(s, c, 2) == 0)
                    s.air(c.up(3))
                    s.eventually(40, "the rain sensor to switch on again when the roof is removed")(emits(s, c, 2) == 15)
                }
            } finally s.sync { info.setRaining(false); info.setRainTime(0) }
            s.eventually(300, "the rain to stop")(!s.world.isRaining)
            s.eventually(40, "the rain sensor to switch off when the rain stops")(emits(s, c, 2) == 0)
            s.eventually(40, "the lamp behind the rain sensor to go dark")(!s.vanillaLampLit(lamp))
        },

        scenario("gates: comparator reads a chest behind it, compares with its sides and subtracts when reconfigured") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.Comparator, c)
            val chestPos = pinPos(s, c, 2); val lamp = pinPos(s, c, 0)
            s.set(chestPos, Blocks.CHEST)
            s.vanillaLamp(lamp)
            val sideLever = pinPos(s, c, 3)
            s.lever(sideLever)
            // Side 1 gets a weaker signal: lever -> dust (15) -> dust (14) -> gate.
            val dustNear = pinPos(s, c, 1); val dustFar = pinPos(s, c, 1, 2); val dustLever = pinPos(s, c, 1, 3)
            s.sync { s.lever(dustLever); s.world.setBlockState(dustFar, Blocks.REDSTONE_WIRE.getDefaultState, 3); s.world.setBlockState(dustNear, Blocks.REDSTONE_WIRE.getDefaultState, 3) }
            def out = emits(s, c, 0)
            def fill(slots:Int):Int = s.sync {
                val chest = s.tile[TileEntityChest](chestPos)
                for i <- 0 until chest.getSizeInventory do {
                    val stone = new ItemStack(Blocks.STONE)
                    stone.setCount(stone.getMaxStackSize)
                    chest.setInventorySlotContents(i, if i < slots then stone else ItemStack.EMPTY)
                }
                chest.markDirty()
                Container.calcRedstone(chest)
            }
            s.ticks(8)
            expect(s, out == 0 && !s.vanillaLampLit(lamp), s"comparator behind an empty chest outputs $out")
            val one = fill(1)
            s.eventually(20, s"the comparator to output $one for one full slot")(out == one)
            val half = fill(14)
            s.eventually(20, s"the comparator to output $half for 14 full slots")(out == half)
            val full = fill(27)
            expect(s, full == 15, s"vanilla reports level $full for a full chest")
            s.eventually(20, "the comparator to output 15 for a full chest")(out == 15)
            s.eventually(20, "the lamp in front of the comparator to light")(s.vanillaLampLit(lamp))

            // Compare mode: equal side signal blocks the output (reference behaviour), weaker one does not.
            lever(s, sideLever, true); s.ticks(10)
            expect(s, out == 0, s"compare mode with back 15 and side 15 outputs $out; the reference clears the output on equal inputs")
            lever(s, sideLever, false); s.ticks(10)
            expect(s, out == 15, s"compare mode with the side released outputs $out, expected 15")
            lever(s, dustLever, true); s.ticks(10)
            val dustPower = s.sync(s.world.getBlockState(dustNear).getValue(BlockRedstoneWire.POWER).intValue)
            expect(s, dustPower == 14, s"fixture: the dust beside the comparator has power $dustPower, expected 14")
            expect(s, out == 15, s"compare mode with back 15 and side $dustPower outputs $out, expected 15")

            // Subtract mode.
            val result = clickGate(s, c, screwdriver, sneak = true)
            s.ticks(10)
            expect(s, result == EnumActionResult.SUCCESS && s.sync(gateAt(s, c).shape) == 1, s"sneak-click on the comparator ($result) gave shape ${s.sync(gateAt(s, c).shape)}, expected 1")
            expect(s, out == 15-dustPower, s"subtract mode with back 15 and side $dustPower outputs $out, expected ${15-dustPower}")
            lever(s, dustLever, false); s.ticks(10)
            expect(s, out == 15, s"subtract mode with no side signal outputs $out, expected 15")
            val low = fill(1)
            s.eventually(20, s"subtract mode to follow the chest down to $low")(out == low)

            // Taking the chest away.
            s.sync { s.tile[TileEntityChest](chestPos).clear() }
            s.air(chestPos)
            s.eventually(20, "the comparator to output 0 once the chest is gone")(out == 0)
            s.eventually(20, "the comparator's lamp to go dark")(!s.vanillaLampLit(lamp))
        },

        scenario("gates: bus transceiver passes bundled colours only in the enabled direction") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.BusTransceiver, c)
            val back = pin(s, c, 2); val front = pin(s, c, 0)
            val source = c.offset(back, 3)
            s.lever(source)
            lay(s, insulated(0), Seq(c.offset(back, 2)))
            lay(s, bundledCable, Seq(c.offset(back, 1), c.offset(front, 1)))
            lay(s, insulated(0), Seq(c.offset(front, 2)))
            val lamp = repeaterLamp(s, c.offset(front, 3), front)
            val forward = pinPos(s, c, 1); val reverse = pinPos(s, c, 3)
            s.sync { s.lever(forward); s.lever(reverse) }
            s.flip(source)
            s.eventually(20, "white to reach the cable behind the transceiver")(bundle(s, c.offset(back, 1)) == 1)
            s.ticks(12)
            expect(s, bundle(s, c.offset(front, 1)) == 0 && !s.vanillaLampLit(lamp), s"a transceiver with no enable input passed colours ${bundle(s, c.offset(front, 1)).toBinaryString} to its front")
            lever(s, reverse, true); s.ticks(12)
            expect(s, bundle(s, c.offset(front, 1)) == 0 && !s.vanillaLampLit(lamp), s"enabling front-to-back passed the back signal forward: front cable ${bundle(s, c.offset(front, 1)).toBinaryString}")
            lever(s, reverse, false)
            lever(s, forward, true)
            s.eventually(20, "the enabled transceiver to pass white to the front cable")(bundle(s, c.offset(front, 1)) == 1)
            s.eventually(30, "the lamp on the white tap in front of the transceiver to light")(s.vanillaLampLit(lamp))
            lever(s, forward, false)
            s.eventually(20, "the front cable to clear when the transceiver is disabled")(bundle(s, c.offset(front, 1)) == 0)
            s.eventually(30, "the lamp to go dark when the transceiver is disabled")(!s.vanillaLampLit(lamp))
            expect(s, bundle(s, c.offset(back, 1)) == 1, s"the back cable lost its own signal: ${bundle(s, c.offset(back, 1)).toBinaryString}")

            // Sneak-click swaps which side enables which direction.
            clickGate(s, c, screwdriver, sneak = true)
            lever(s, reverse, true)
            s.eventually(20, "the reconfigured transceiver to pass back-to-front on the other enable side")(bundle(s, c.offset(front, 1)) == 1)
        },

        scenario("gates: bus converter turns an analog level into a colour and back; bus randomizer picks colours") { s =>
            val c = s.at(-5, 0, 0)
            put(s, G.BusConverter, c)
            val back = pinPos(s, c, 2); val front = pin(s, c, 0); val sideLamp = pinPos(s, c, 1)
            val cable = c.offset(front, 1)
            lay(s, bundledCable, Seq(cable))
            s.vanillaLamp(sideLamp)
            s.redstoneBlock(back)
            s.eventually(20, "a full-strength signal behind the bus converter to select colour 15 (black) only")(bundle(s, cable) == 1<<15)
            s.eventually(20, "the bus converter's side output to light its lamp while it has an input")(s.vanillaLampLit(sideLamp))
            s.redstoneBlock(back, on = false)
            s.eventually(20, "black to drop from the cable when the converter's input is removed")((bundle(s, cable)&1<<15) == 0)
            s.eventually(20, "the converter's side lamp to go dark")(!s.vanillaLampLit(sideLamp))
            s.ticks(6)
            s.note(s"bus converter with no analog input holds colours ${bundle(s, cable).toBinaryString} on its cable")

            // Reconfigured: bundled in at the front, analog level of the highest colour out at the back.
            val result = clickGate(s, c, screwdriver, sneak = true)
            expect(s, result == EnumActionResult.SUCCESS && s.sync(gateAt(s, c).shape) == 1, s"sneak-click on the bus converter ($result) gave shape ${s.sync(gateAt(s, c).shape)}")
            s.eventually(20, "the converter to stop driving the cable in bundled-to-analog mode")(bundle(s, cable) == 0)
            lay(s, insulated(11), Seq(c.offset(front, 2)))
            val blue = c.offset(front, 3)
            s.lever(blue)
            s.flip(blue)
            s.eventually(20, "blue to reach the cable in front of the converter")(bundle(s, cable) == 1<<11)
            s.eventually(20, "the converter to output analog level 11 at its back for colour 11 (blue)")(emits(s, c, 2) == 11)
            s.flip(blue)
            s.eventually(20, "the converter's analog output to return to 0")(emits(s, c, 2) == 0)

            val r = s.at(5, 0, 0)
            put(s, G.BusRandomizer, r)
            val rCable = pinPos(s, r, 0); val rIn = pinPos(s, r, 1)
            lay(s, bundledCable, Seq(rCable))
            s.ticks(6)
            expect(s, bundle(s, rCable) == 0, s"an untriggered bus randomizer drives colours ${bundle(s, rCable).toBinaryString}")
            s.redstoneBlock(rIn)
            val picks = trace(s)(bundle(s, rCable)) { s.ticks(120) }.skip(6)
            expect(s, picks.values.forall(v => Integer.bitCount(v) == 1), s"a bus randomizer should hold exactly one colour high at a time; masks per tick: ${picks.runs}")
            expect(s, picks.values.distinct.size >= 4, s"a triggered bus randomizer should keep picking colours; saw ${picks.values.distinct.map(v => Integer.numberOfTrailingZeros(v))} in 120 ticks")
            s.redstoneBlock(rIn, on = false)
            s.ticks(6)
            val kept = trace(s)(bundle(s, rCable)) { s.ticks(30) }
            expect(s, kept.values.distinct.size == 1 && Integer.bitCount(kept.values.head) == 1, s"an untriggered bus randomizer should keep its last colour: ${kept.runs}")
        },

        scenario("gates: bus input panel buttons drive their colours and segment display shows its bundled input") { s =>
            val c = s.at(-5, 0, 0)
            put(s, G.BusInputPanel, c)
            val back = pin(s, c, 2)
            val cable = c.offset(back, 1)
            lay(s, bundledCable, Seq(cable))
            def pressed = s.sync(gateAt(s, c).getLogic[gi.BusInputPanel].pressMask)
            s.hold(ItemStack.EMPTY)
            // Button centres sit at 0.266, 0.422, 0.578 and 0.734 across the panel.
            val (hit1, result1) = s.useFromAbove(c, offset = new Vec3d(.4219, 0, .4219))
            val first = pressed
            expect(s, Integer.bitCount(first) == 1, s"clicking one panel button ($result1, hit $hit1) pressed ${first.toBinaryString}")
            s.eventually(20, "the pressed button's colour to appear on the cable behind the panel")(bundle(s, cable) == first && first != 0)
            awaitClient(s, 40, "the client to show the pressed button")(mc => clientGate(mc, c).getLogic[gi.BusInputPanel].pressMask == first)
            if Integer.bitCount(first) == 1 then {
                val colour = Integer.numberOfTrailingZeros(first)
                lay(s, insulated(colour), Seq(c.offset(back, 2)))
                val lamp = repeaterLamp(s, c.offset(back, 3), back)
                s.eventually(30, s"the lamp on the colour-$colour tap behind the panel to light")(s.vanillaLampLit(lamp))
                s.useFromAbove(c, offset = new Vec3d(.5781, 0, .5781))
                val two = pressed
                expect(s, Integer.bitCount(two) == 2 && (two&first) != 0, s"a second button should add a colour; pressed mask ${two.toBinaryString}")
                s.eventually(20, "both colours to be on the cable")(bundle(s, cable) == two)
                s.useFromAbove(c, offset = new Vec3d(.4219, 0, .4219))
                expect(s, pressed == (two& ~first), s"clicking a pressed button should release it; pressed mask ${pressed.toBinaryString}")
                s.eventually(30, "the first colour's lamp to go dark after its button was released")(!s.vanillaLampLit(lamp))
                // A redstone signal at the front clears the panel.
                s.redstoneBlock(pinPos(s, c, 0))
                s.eventually(20, "a redstone signal at the panel's front to release all buttons")(pressed == 0 && bundle(s, cable) == 0)
                awaitClient(s, 40, "the client to show all buttons released")(mc => clientGate(mc, c).getLogic[gi.BusInputPanel].pressMask == 0)
            }
            // The screwdriver must still turn the panel instead of pressing a button.
            s.redstoneBlock(pinPos(s, c, 0), on = false)
            val rotation = s.sync(gateAt(s, c).rotation)
            s.hold(screwdriver)
            s.useFromAbove(c, offset = new Vec3d(.4219, 0, .4219))
            expect(s, pressed == 0 && s.sync(gateAt(s, c).rotation) != rotation, s"a screwdriver click on a panel button pressed ${pressed.toBinaryString} / left rotation at ${s.sync(gateAt(s, c).rotation)}")

            val d = s.at(5, 0, 0)
            put(s, G.SegmentDisplay, d)
            val front = pin(s, d, 0)
            lay(s, bundledCable, Seq(d.offset(front, 1)))
            lay(s, insulated(0), Seq(d.offset(front, 2)))
            lay(s, insulated(9), Seq(d.offset(front, 1).offset(front.rotateY())))
            val white = d.offset(front, 3); val cyan = d.offset(front, 1).offset(front.rotateY(), 2)
            s.sync { s.lever(white); s.lever(cyan) }
            def shown(g:GatePart):Int = ((g.getLogic[gi.SegmentDisplay].bInH&0xFF)<<8)|g.asInstanceOf[gi.RedstoneGatePart].state
            s.ticks(6)
            expect(s, s.sync(shown(gateAt(s, d))) == 0, s"a segment display with no input stores ${s.sync(shown(gateAt(s, d))).toBinaryString}")
            s.flip(white)
            s.eventually(20, "the segment display to register white (bit 0)")(shown(gateAt(s, d)) == 1)
            s.flip(cyan)
            s.eventually(20, "the segment display to register white and cyan (bits 0 and 9)")(shown(gateAt(s, d)) == (1|1<<9))
            awaitClient(s, 40, "the client's segment display to show bits 0 and 9")(mc => shown(clientGate(mc, d)) == (1|1<<9))
            s.flip(white)
            s.eventually(20, "the segment display to drop white")(shown(gateAt(s, d)) == 1<<9)
            // Dye recolours the segments.
            def colour(g:GatePart):Int = g.getLogic[gi.SegmentDisplay].colour&0xFF
            expect(s, s.sync(colour(gateAt(s, d))) == EnumColour.RED.ordinal, s"a fresh segment display has colour ${s.sync(colour(gateAt(s, d)))}, expected red")
            val dyed = clickGate(s, d, new ItemStack(Items.DYE, 1, EnumDyeColor.LIME.getDyeDamage))
            expect(s, dyed == EnumActionResult.SUCCESS && s.sync(colour(gateAt(s, d))) == EnumColour.LIME.ordinal, s"lime dye on the display ($dyed) left colour ${s.sync(colour(gateAt(s, d)))}")
            awaitClient(s, 40, "the client's segment display to turn lime")(mc => colour(clientGate(mc, d)) == EnumColour.LIME.ordinal)
            s.screenshot()
        },

        scenario("gates: logic gates glow at light 7 unless gate lights are off; bus input panel and segment display stay dark") { s =>
            def blockLight(pos:BlockPos):Int = s.sync(s.world.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, pos))
            // Far enough apart (>= 8 blocks) that one gate's glow cannot reach another's space.
            val or = s.at(-8, 0, -8); val panel = s.at(8, 0, -8); val display = s.at(8, 0, 8)
            put(s, G.OR, or)
            s.eventually(40, s"an OR gate to light its own space to 7 (is ${blockLight(or)})")(s.world.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, or) == 7)
            put(s, G.BusInputPanel, panel)
            put(s, G.SegmentDisplay, display)
            s.ticks(5)
            expect(s, s.sync(gateAt(s, panel).getLightValue) == 0, s"a bus input panel emits light ${s.sync(gateAt(s, panel).getLightValue)}, expected 0 like every bundled gate")
            expect(s, s.sync(gateAt(s, display).getLightValue) == 0, s"a segment display emits light ${s.sync(gateAt(s, display).getLightValue)}, expected 0 like every bundled gate")
            expect(s, blockLight(panel) == 0, s"block light in the bus input panel's space is ${blockLight(panel)}, expected 0")
            expect(s, blockLight(display) == 0, s"block light in the segment display's space is ${blockLight(display)}, expected 0")

            val before = Configurator.logicGateLights
            try {
                s.sync { Configurator.logicGateLights = false; s.world.checkLight(or) }
                expect(s, s.sync(gateAt(s, or).getLightValue) == 0, s"with gate lights off the OR gate still emits ${s.sync(gateAt(s, or).getLightValue)}")
                s.eventually(40, s"the OR gate's space to go dark with gate lights off (is ${blockLight(or)})")(s.world.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, or) == 0)
            } finally s.sync { Configurator.logicGateLights = before; s.world.checkLight(or) }
            s.eventually(40, s"the OR gate to glow again once gate lights are back on (is ${blockLight(or)})")(s.world.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, or) == 7)
        },

        scenario("gates: the timer GUI closes when its gate is broken while it is open") { s =>
            val c = s.at(0, 0, 0)
            put(s, G.Timer, c)
            clickGate(s, c, ItemStack.EMPTY)
            if awaitScreen(s, "GuiTimer") then {
                expect(s, breakGate(s, c), "breaking the timer gate failed")
                s.eventually(20, "the timer gate to be gone from the server")(!hasGate(s, c))
                awaitClient(s, 40, s"the timer GUI to close after its gate was broken (screen: '${s.clientScreen}')")(mc => mc.currentScreen == null)
            }
            closeScreen(s)
        },

        scenario("gates: null, invert and buffer cells cross two wires without mixing them") { s =>
            // Null cell: two independent lines through one block.
            val n = s.at(-6, 0, -6)
            put(s, G.NullCell, n)
            val axes = Seq(EnumFacing.EAST, EnumFacing.SOUTH)
            for a <- axes do {
                lay(s, redAlloy, Seq(-2, -1, 1, 2).map(n.offset(a, _)))
                s.lever(n.offset(a, -3)); s.vanillaLamp(n.offset(a, 3))
            }
            def nullLamps = s.sync(axes.map(a => s.vanillaLampLit(n.offset(a, 3))))
            s.ticks(8)
            expect(s, nullLamps == Seq(false, false), s"null cell lines lit with both levers off: $nullLamps")
            lever(s, n.offset(axes(0), -3), true); s.ticks(12)
            expect(s, nullLamps == Seq(true, false), s"only the east-west line is powered; (east-west, north-south) lamps are $nullLamps")
            lever(s, n.offset(axes(1), -3), true); s.ticks(12)
            expect(s, nullLamps == Seq(true, true), s"both null cell lines powered; lamps $nullLamps")
            lever(s, n.offset(axes(0), -3), false); s.ticks(12)
            expect(s, nullLamps == Seq(false, true), s"only the north-south line is powered; lamps $nullLamps")
            lever(s, n.offset(axes(1), -3), false); s.ticks(12)
            expect(s, nullLamps == Seq(false, false), s"null cell lines stayed lit after both levers were released: $nullLamps")

            // Invert / buffer cell: the lower wire (front-back) controls the upper wire (side-side).
            def cell(name:String, d:GateDef, pos:BlockPos, topWhenLow:Boolean):Unit = {
                put(s, d, pos)
                val back = pin(s, pos, 2); val front = pin(s, pos, 0); val side = pin(s, pos, 1)
                lay(s, redAlloy, Seq(pos.offset(back, 2), pos.offset(back, 1), pos.offset(front, 1), pos.offset(front, 2)))
                lay(s, redAlloy, Seq(-2, -1, 1, 2).map(pos.offset(side, _)))
                val control = pos.offset(back, 3); val through = pos.offset(front, 3)
                val tops = Seq(pos.offset(side, 3), pos.offset(side, -3))
                s.sync { s.lever(control); s.vanillaLamp(through); tops.foreach(s.vanillaLamp) }
                def state = s.sync((s.vanillaLampLit(through), tops.map(s.vanillaLampLit)))
                s.ticks(14)
                expect(s, state == (false, Seq(topWhenLow, topWhenLow)), s"$name with its lower wire off: (lower lamp, upper lamps) = $state, expected (false, $topWhenLow on both)")
                lever(s, control, true); s.ticks(14)
                expect(s, state == (true, Seq(!topWhenLow, !topWhenLow)), s"$name with its lower wire on: (lower lamp, upper lamps) = $state, expected (true, ${!topWhenLow} on both)")
                lever(s, control, false); s.ticks(14)
                expect(s, state == (false, Seq(topWhenLow, topWhenLow)), s"$name after its lower wire went off again: (lower lamp, upper lamps) = $state")
            }
            cell("invert cell", G.InvertCell, s.at(6, 0, -6), topWhenLow = true)
            cell("buffer cell", G.BufferCell, s.at(-6, 0, 6), topWhenLow = false)
            s.screenshot()
        },

        scenario("gates: AND cell gates its back input with the wire across it; stacking latch stores on the wire's signal") { s =>
            def rig(d:GateDef, pos:BlockPos):(BlockPos, BlockPos, BlockPos, BlockPos) = {
                put(s, d, pos)
                val side = pin(s, pos, 1)
                lay(s, redAlloy, Seq(-2, -1, 1, 2).map(pos.offset(side, _)))
                val wireLever = pos.offset(side, -3); val wireLamp = pos.offset(side, 3)
                val in = pinPos(s, pos, 2); val out = pinPos(s, pos, 0)
                s.sync { s.lever(wireLever); s.vanillaLamp(wireLamp); s.lever(in); s.vanillaLamp(out) }
                s.ticks(8)
                (wireLever, wireLamp, in, out)
            }
            val a = s.at(-5, 0, 0)
            val (aWire, aThrough, aIn, aOut) = rig(G.ANDCell, a)
            for (wire, in) <- Seq((false, false), (true, false), (false, true), (true, true), (false, true), (true, true), (true, false)) do {
                s.sync { s.setLever(aWire, wire); s.setLever(aIn, in) }
                s.ticks(12)
                val (through, out) = s.sync((s.vanillaLampLit(aThrough), s.vanillaLampLit(aOut)))
                expect(s, through == wire, s"AND cell: the wire across it should pass straight through; wire lever $wire, lamp at its far end $through")
                expect(s, out == (wire && in), s"AND cell with wire $wire and back input $in: output lamp $out, expected ${wire && in}")
            }

            val l = s.at(5, 0, 0)
            val (clock, lThrough, data, lOut) = rig(G.StackingLatch, l)
            def out = s.vanillaLampLit(lOut)
            lever(s, data, true); s.ticks(12)
            expect(s, !out, "stacking latch passed its data input without a signal on the wire")
            lever(s, clock, true); s.ticks(12)
            expect(s, out, "stacking latch did not take the data input while the wire was powered")
            expect(s, s.vanillaLampLit(lThrough), "the wire across the stacking latch did not pass through")
            lever(s, clock, false); s.ticks(8); lever(s, data, false); s.ticks(12)
            expect(s, out, "stacking latch lost its stored 'on' after the wire and then the data went off")
            lever(s, clock, true); s.ticks(12)
            expect(s, !out, "stacking latch did not store 'off' when the wire was powered with the data input off")
            lever(s, clock, false); s.ticks(8); lever(s, data, true); s.ticks(12)
            expect(s, !out, "stacking latch followed its data input although the wire was off")
        },

        scenario("gates: saved and reloaded circuits keep counter value, latch states, repeater delay and timer phase") { s =>
            // Counter: maximum 7 (via the GUI packets), value 3.
            val counter = s.at(-8, 0, 0)
            put(s, G.Counter, counter)
            val cUp = pinPos(s, counter, 1); val cFull = pinPos(s, counter, 0); val cZero = pinPos(s, counter, 2)
            s.sync { s.lever(cUp); s.vanillaLamp(cFull); s.vanillaLamp(cZero) }
            // Toggle latch flipped once by hand.
            val toggle = s.at(-4, 0, 0)
            put(s, G.ToggleLatch, toggle)
            val tFront = pinPos(s, toggle, 0); val tBack = pinPos(s, toggle, 2); val tIn = pinPos(s, toggle, 1)
            s.sync { s.vanillaLamp(tFront); s.vanillaLamp(tBack); s.lever(tIn) }
            // RS latch set from side 3.
            val rs = s.at(0, 0, 0)
            put(s, G.SRLatch, rs)
            val rsFront = pinPos(s, rs, 0); val rsBack = pinPos(s, rs, 2); val rsSet = pinPos(s, rs, 3)
            s.sync { s.vanillaLamp(rsFront); s.vanillaLamp(rsBack); s.lever(rsSet) }
            // Repeater on its third delay step (6 ticks).
            val repeater = s.at(4, 0, 0)
            put(s, G.Repeater, repeater)
            val rIn = pinPos(s, repeater, 2)
            s.lever(rIn); s.vanillaLamp(pinPos(s, repeater, 0))
            // Timer at 60 ticks.
            val timer = s.at(8, 0, 0)
            put(s, G.Timer, timer)
            s.vanillaLamp(pinPos(s, timer, 0))

            s.ticks(10)
            for _ <- 1 to 3 do counterButton(s, counter, 0, -1)
            timerButton(s, timer, 20)
            clickGate(s, toggle, ItemStack.EMPTY)
            clickGate(s, repeater, ItemStack.EMPTY); clickGate(s, repeater, ItemStack.EMPTY)
            pulse(s, rsSet)
            for _ <- 1 to 3 do pulse(s, cUp)
            s.ticks(10)
            def counterState = s.sync { val l = gateAt(s, counter).getLogic[gi.ICounterGuiLogic]; (l.getCounterValue, l.getCounterMax) }
            def lampsOf(a:BlockPos, b:BlockPos) = s.sync((s.vanillaLampLit(a), s.vanillaLampLit(b)))
            s.must(counterState == (3, 7), s"setup: counter (value, max) is $counterState, expected (3,7)")
            s.must(lampsOf(tFront, tBack) == (false, true), s"setup: toggle latch lamps ${lampsOf(tFront, tBack)}, expected (false,true)")
            s.must(lampsOf(rsFront, rsBack) == (true, false), s"setup: RS latch lamps ${lampsOf(rsFront, rsBack)}, expected (true,false)")
            s.must(s.sync(gateAt(s, repeater).shape) == 2, s"setup: repeater shape ${s.sync(gateAt(s, repeater).shape)}, expected 2")
            s.must(s.sync(gateAt(s, timer).getLogic[gi.ITimerGuiLogic].getTimerMax) == 60, "setup: timer interval is not 60")

            def timerOut = bit(emits(s, timer, 0) > 0, 1)
            val before = trace(s)(timerOut) { s.ticks(130) }
            val lastPulse = before.rising(1).lastOption
            s.must(lastPulse.isDefined, s"setup: the 60-tick timer never pulsed in 130 ticks (${before.runs})")
            s.clearDrops()

            val all = Seq(counter, toggle, rs, repeater, timer)
            val after = trace(s)(timerOut) {
                s.sync { all.foreach(reload(s, _)) }
                s.ticks(140)
            }
            expect(s, all.forall(hasGate(s, _)), s"gates missing after reload at ${all.filterNot(hasGate(s, _)).map(s.rel)}")
            expect(s, s.drops.isEmpty, s"reloading dropped items: ${s.drops}")

            expect(s, counterState == (3, 7), s"reloaded counter (value, max) is $counterState, expected (3,7)")
            expect(s, lampsOf(cFull, cZero) == (false, false), s"reloaded counter at 3 of 7 lights (max, zero) lamps ${lampsOf(cFull, cZero)}")
            for _ <- 1 to 4 do pulse(s, cUp)
            s.ticks(10)
            expect(s, counterState == (7, 7) && lampsOf(cFull, cZero) == (true, false), s"reloaded counter after four more pulses: $counterState, lamps ${lampsOf(cFull, cZero)}; expected (7,7) and (true,false)")

            expect(s, lampsOf(tFront, tBack) == (false, true), s"reloaded toggle latch lamps ${lampsOf(tFront, tBack)}, expected (false,true)")
            lever(s, tIn, true); s.ticks(12)
            expect(s, lampsOf(tFront, tBack) == (true, false), s"reloaded toggle latch did not flip on a rising edge: ${lampsOf(tFront, tBack)}")

            expect(s, lampsOf(rsFront, rsBack) == (true, false), s"reloaded RS latch lamps ${lampsOf(rsFront, rsBack)}, expected (true,false)")

            expect(s, s.sync(gateAt(s, repeater).shape) == 2, s"reloaded repeater shape ${s.sync(gateAt(s, repeater).shape)}, expected 2")
            var t0 = 0L
            val delayed = trace(s)(bit(emits(s, repeater, 0) > 0, 1)) { s.ticks(2); t0 = s.sync { s.setLever(rIn, true); s.world.getTotalWorldTime }; s.ticks(14) }
            val delay = delayed.rising(1).find(_ > t0).map(_-t0)
            expect(s, delay.exists(d => d >= 5 && d <= 7), s"reloaded repeater answered after ${delay.getOrElse("never")} ticks, expected 6 (${delayed.runs})")

            expect(s, s.sync(gateAt(s, timer).getLogic[gi.ITimerGuiLogic].getTimerMax) == 60, s"reloaded timer interval ${s.sync(gateAt(s, timer).getLogic[gi.ITimerGuiLogic].getTimerMax)}, expected 60")
            val pulses = after.rising(1)
            expect(s, pulses.size >= 2 && after.gaps(1).forall(g => g >= 59 && g <= 61), s"reloaded timer pulses ${after.gaps(1)} ticks apart (${pulses.size} pulses), expected 60 (${after.runs})")
            for last <- lastPulse; next <- pulses.headOption do {
                val phase = (next-last)%60
                expect(s, phase <= 1 || phase >= 59, s"the timer lost its place over the reload: last pulse before at tick $last, first after at $next (${next-last} ticks later, expected a multiple of 60)")
            }
        },

        scenario("gates: gates pop off as items when the block they are mounted on is removed") { s =>
            val support = s.at(0, 1, 0)
            s.set(support, Blocks.PLANKS)
            val top = s.place(G.Timer.makeStack, support, EnumFacing.UP)
            val side = s.place(G.OR.makeStack, support, EnumFacing.EAST)
            val under = s.place(G.NullCell.makeStack, support, EnumFacing.DOWN)
            val spots = Seq(support.up() -> G.Timer, support.east() -> G.OR, support.down() -> G.NullCell)
            s.must(spots.forall((p, _) => hasGate(s, p)), s"could not mount gates on top ($top), side ($side) and underside ($under) of a plank block")
            // A wire leading to the side gate must survive and the neighbours must not be disturbed.
            s.ticks(10)
            s.clearDrops()
            s.air(support)
            s.ticks(5)
            for (pos, d) <- spots do
                expect(s, !hasGate(s, pos) && s.isAir(pos), s"gate #${d.meta} at ${s.rel(pos)} kept floating after its support was removed")
            val drops = s.drops
            for (_, d) <- spots do {
                val n = drops.filter(isStack(_, d)).map(_.getCount).sum
                expect(s, n == 1, s"removing the support dropped $n of gate #${d.meta} (all drops: $drops)")
            }
            expect(s, drops.map(_.getCount).sum == 3, s"three gates lost their support; drops were $drops")

            // Replacing the support with something a gate cannot sit on has the same effect.
            s.clearDrops()
            val floor = s.at(5, -1, 0)
            put(s, G.Counter, floor.up())
            s.set(floor, Blocks.LEAVES)
            s.ticks(5)
            expect(s, !hasGate(s, floor.up()), "a counter stayed in place on leaves after its floor block was replaced")
            expect(s, s.drops.count(isStack(_, G.Counter)) == 1, s"the counter on a replaced floor dropped ${s.drops}")
            s.set(floor, Blocks.STONE)
        }
    )
}
