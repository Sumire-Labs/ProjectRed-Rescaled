package mrtjp.projectred.verification.gameplay

import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.core.IRedwirePart
import mrtjp.projectred.expansion.TActiveDevice
import mrtjp.projectred.integration.{GateDefinition as G, GatePart}
import mrtjp.projectred.transmission.WireDef
import mrtjp.projectred.transportation.PipeDefs
import mrtjp.projectred.transportation.pneumatics.part.PneumaticTubePart
import net.minecraft.block.{BlockDirectional, BlockDoor, BlockPistonBase}
import net.minecraft.entity.item.EntityTNTPrimed
import net.minecraft.entity.projectile.EntityArrow
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.IInventory
import net.minecraft.item.{Item, ItemDoor, ItemStack}
import net.minecraft.tileentity.TileEntityFurnace
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.BlockPos

/**
  * Everyday builds a player puts together once the basics work: wire over edges and into corners,
  * a gate clock, gates driving vanilla mechanisms and a small automated smelting line.
  */
object PlayScenarios extends ScenarioSuite {
    private def redAlloy = WireDef.RED_ALLOY.makeStack

    private def gateAt(s:Scene, pos:BlockPos):GatePart = s.sync {
        val tile = BlockMultipart.getTile(s.world, pos)
        Option(tile).flatMap(_.partList.collectFirst { case g:GatePart => g }).getOrElse(s.fail(s"no gate at ${s.rel(pos)}"))
    }
    private def put(s:Scene, stack:ItemStack, pos:BlockPos):GatePart = {
        val result = s.place(stack, pos.down(), EnumFacing.UP)
        if result != EnumActionResult.SUCCESS then s.fail(s"could not place ${stack.getDisplayName} at ${s.rel(pos)} ($result)")
        gateAt(s, pos)
    }
    private def pin(s:Scene, pos:BlockPos, r:Int):EnumFacing = s.sync {
        val g = gateAt(s, pos)
        EnumFacing.byIndex(g.absoluteDir(g.toAbsolute(r)))
    }
    private def lay(s:Scene, stack:ItemStack, positions:BlockPos*):Unit =
        for pos <- positions do {
            val result = s.place(stack, pos.down(), EnumFacing.UP)
            s.check(result == EnumActionResult.SUCCESS, s"could not place ${stack.getDisplayName} at ${s.rel(pos)} ($result)")
        }
    /** Highest red wire signal of any wire part in the block. */
    private def signal(s:Scene, pos:BlockPos):Int = s.sync(BlockMultipart.getTile(s.world, pos) match {
        case null => -1
        case t => t.partList.collect { case w:IRedwirePart => w.getRedwireSignal(0) }.maxOption.getOrElse(-1)
    })

    private def tubeAt(s:Scene, pos:BlockPos):Option[PneumaticTubePart] = s.sync(s.world.getTileEntity(pos) match {
        case t:TileMultipart => t.partList.collectFirst { case p:PneumaticTubePart => p }
        case _ => None
    })
    private def tubes(s:Scene, positions:BlockPos*):Unit = {
        var previous = Option.empty[BlockPos]
        for pos <- positions do {
            val anchor = s.sync((previous.toSeq ++ Seq(pos.down()) ++ EnumFacing.VALUES.toSeq.map(pos.offset)).find(p => !s.world.isAirBlock(p)))
            anchor.foreach(a => s.place(PipeDefs.PNEUMATICTUBE.makeStack, a, EnumFacing.VALUES.find(f => a.offset(f) == pos).get, sneak = true))
            s.check(tubeAt(s, pos).isDefined, s"could not place a tube at ${s.rel(pos)} against ${anchor.map(s.rel)}")
            previous = Some(pos)
        }
        s.ticks(2)
    }
    private def inTubes(s:Scene, positions:Seq[BlockPos], item:Item):Int = s.sync(positions.flatMap(tubeAt(s, _)).flatMap(_.getPneumaticTransport.getPayloads.map(_.getItemStack))
        .filter(_.getItem == item).map(_.getCount).sum)
    /** A Transposer whose output faces `out`, so it pulls from the block on the opposite side. */
    private def transposer(s:Scene, pos:BlockPos, out:EnumFacing):Unit = {
        s.set(pos, ProjectRedExpansion.machine2.getStateFromMeta(1))
        s.sync(s.world.getTileEntity(pos) match {
            case d:TActiveDevice => d.setSide(out.getIndex); s.world.notifyNeighborsOfStateChange(pos, ProjectRedExpansion.machine2, false)
            case other => s.fail(s"harness: no transposer tile at ${s.rel(pos)}: $other")
        })
    }
    private def queued(s:Scene, pos:BlockPos, item:Item):Int = s.sync(s.world.getTileEntity(pos) match {
        case d:TActiveDevice =>
            val tag = new net.minecraft.nbt.NBTTagCompound
            d.itemStorage.save(tag)
            val list = tag.getTagList("itemFlow", 10)
            (0 until list.tagCount).map(list.getCompoundTagAt).map { e =>
                val st = new ItemStack(e.getCompoundTag("Item"))
                if e.hasKey("stack_count", 99) then st.setCount(e.getInteger("stack_count"))
                st
            }.filter(_.getItem == item).map(_.getCount).sum
        case _ => 0
    })
    private def countIn(s:Scene, pos:BlockPos, item:Item):Int = s.sync(s.world.getTileEntity(pos) match {
        case inv:IInventory => (0 until inv.getSizeInventory).map(inv.getStackInSlot).filter(_.getItem == item).map(_.getCount).sum
        case _ => 0
    })

    /** Every place within 40 blocks of the arena that holds one of `items`: inventories, tubes, devices, item entities. */
    private def scan(s:Scene, items:Item*):String = s.sync {
        val near = (p:BlockPos) => p.distanceSq(s.origin) < 40*40
        val found = scala.collection.mutable.ArrayBuffer.empty[String]
        for te <- s.world.loadedTileEntityList.toArray.toSeq.map(_.asInstanceOf[net.minecraft.tileentity.TileEntity]) if near(te.getPos) do {
            val stacks:Seq[ItemStack] = te match {
                case t:TileMultipart => t.partList.collect { case p:PneumaticTubePart => p.getPneumaticTransport.getPayloads.map(_.getItemStack).toSeq }.flatten.toSeq
                case inv:IInventory => (0 until inv.getSizeInventory).map(inv.getStackInSlot)
                case _ => Nil
            }
            val q = items.map(i => queued(s, te.getPos, i)).sum
            val n = stacks.filter(st => items.contains(st.getItem)).map(_.getCount).sum + q
            if n > 0 then found += s"${te.getClass.getSimpleName}@${s.rel(te.getPos)}=$n"
        }
        for e <- s.world.loadedEntityList.toArray.toSeq if e.isInstanceOf[net.minecraft.entity.item.EntityItem] do {
            val ei = e.asInstanceOf[net.minecraft.entity.item.EntityItem]
            if items.contains(ei.getItem.getItem) then found += s"item entity ${ei.getItem.getCount} at ${s.rel(ei.getPosition)} dead=${ei.isDead}"
        }
        if found.isEmpty then "nowhere nearby" else found.mkString(", ")
    }

    val scenarios:Seq[Scenario] = Seq(
        scenario("play: red alloy wire runs over a block's edge, down its side and into a floor corner to a lamp") { s =>
            // redstone block - wire on top of a stone block - outside corner - wire on the stone's east face -
            // inside corner - floor wire - lamp
            val stone = s.at(0, 0, 0)
            s.set(stone, Blocks.STONE)
            s.redstoneBlock(s.at(-1, 1, 0), on = false)
            s.check(s.place(redAlloy, stone, EnumFacing.UP) == EnumActionResult.SUCCESS, "wire on top of the stone was refused")
            s.check(s.place(redAlloy, stone, EnumFacing.EAST) == EnumActionResult.SUCCESS, "wire on the stone's east face was refused")
            s.check(s.place(redAlloy, s.at(1, -1, 0), EnumFacing.UP) == EnumActionResult.SUCCESS, "floor wire in the same space as the wall wire was refused")
            lay(s, redAlloy, s.at(2, 0, 0))
            s.vanillaLamp(s.at(3, 0, 0))
            s.ticks(4)
            s.check(!s.vanillaLampLit(s.at(3, 0, 0)), "the lamp is lit without any power")
            s.redstoneBlock(s.at(-1, 1, 0))
            s.eventually(10, s"the lamp to light through the edge and corner (top ${signal(s, s.at(0, 1, 0))}, corner ${signal(s, s.at(1, 0, 0))}, floor ${signal(s, s.at(2, 0, 0))})")(s.vanillaLampLit(s.at(3, 0, 0)))
            s.check(signal(s, s.at(1, 0, 0)) > 0 && signal(s, s.at(2, 0, 0)) > 0, "the corner wires carry no signal")
            s.redstoneBlock(s.at(-1, 1, 0), on = false)
            s.eventually(10, "the lamp to go dark when the source is removed")(!s.vanillaLampLit(s.at(3, 0, 0)))
            // blocking the corner space cuts the outside-corner connection
            s.set(s.at(1, 1, 0), Blocks.GLASS)
            s.redstoneBlock(s.at(-1, 1, 0))
            s.ticks(6)
            s.check(!s.vanillaLampLit(s.at(3, 0, 0)), "the outside corner still carries power with glass filling the corner space")
            s.air(s.at(1, 1, 0))
            s.eventually(10, "the lamp to relight once the corner space is clear again")(s.vanillaLampLit(s.at(3, 0, 0)))
        },

        scenario("play: a NOT gate fed back on itself through wire runs as a clock, keeps going and survives a save") { s =>
            val at = s.at(0, 0, 0)
            put(s, G.NOT.makeStack, at)
            val front = pin(s, at, 0); val left = pin(s, at, 1)
            val f = at.offset(front); val b = at.offset(front.getOpposite)
            val ring = Seq(f, f.offset(left), at.offset(left), b.offset(left), b)
            lay(s, redAlloy, ring*)
            s.ticks(4)
            def sample():Seq[Boolean] = (0 until 80).map { _ => s.ticks(1); signal(s, b) > 0 }
            val first = sample()
            val changes = first.sliding(2).count(w => w(0) != w(1))
            s.check(changes >= 8, s"the looped NOT gate changed state $changes times in 80 ticks: ${first.map(if _ then '#' else '.').mkString}")
            s.sync {
                val tile = s.world.getTileEntity(at)
                val tag = tile.writeToNBT(new net.minecraft.nbt.NBTTagCompound)
                s.check(TileMultipart.createFromNBT(tag) != null, "the clock's gate does not reload from its saved data")
            }
            val later = sample()
            s.check(later.sliding(2).count(w => w(0) != w(1)) >= 8, s"the clock stopped after running: ${later.map(if _ then '#' else '.').mkString}")
            // breaking one wire stops it in a steady state
            s.breakFromAbove(ring(2))
            s.ticks(6)
            val stopped = sample()
            s.check(stopped.sliding(2).count(w => w(0) != w(1)) == 0, s"the clock kept running with its loop cut: ${stopped.map(if _ then '#' else '.').mkString}")
        },

        scenario("play: an OR gate drives a vanilla piston, iron door, dispenser, TNT and a redstone lamp") { s =>
            val at = s.at(0, 0, 0)
            put(s, G.OR.makeStack, at)
            val front = pin(s, at, 0)
            val f = at.offset(front)
            val lever = at.offset(front.getOpposite)
            s.lever(lever)
            def on():Unit = { s.setLever(lever, true); s.ticks(6) }
            def off():Unit = { s.setLever(lever, false); s.ticks(8) }

            s.set(f, Blocks.PISTON.getDefaultState.withProperty(BlockDirectional.FACING, front))
            on()
            s.check(s.state(f).getBlock == Blocks.PISTON && s.state(f).getValue(BlockPistonBase.EXTENDED).booleanValue, "the gate's output did not extend the piston")
            off()
            s.check(!s.state(f).getValue(BlockPistonBase.EXTENDED).booleanValue, "the piston stayed extended after the gate went off")
            s.air(f.offset(front)); s.air(f)

            s.sync(ItemDoor.placeDoor(s.world, f, front.rotateY, Blocks.IRON_DOOR, false))
            def doorOpen = s.sync(s.world.getBlockState(f).getActualState(s.world, f).getValue(BlockDoor.OPEN).booleanValue)
            def doorTrace(n:Int) = (0 until n).map { _ =>
                val c = s.sync((if s.world.isBlockPowered(f) then "P" else "-") + (if s.world.getBlockState(f).getActualState(s.world, f).getValue(BlockDoor.OPEN).booleanValue then "O" else "c"))
                s.ticks(1); c
            }.mkString(" ")
            for cycle <- 1 to 5 do {
                s.setLever(lever, true)
                val onTrace = doorTrace(16)
                s.check(doorOpen, s"cycle $cycle: the gate's output did not open the iron door (per tick powered/open: $onTrace)")
                s.setLever(lever, false)
                val offTrace = doorTrace(16)
                s.check(!doorOpen, s"cycle $cycle: the iron door stayed open after the gate went off (per tick powered/open: $offTrace)")
            }
            s.air(f.up()); s.air(f)

            s.set(f, Blocks.DISPENSER.getDefaultState.withProperty(BlockDirectional.FACING, front))
            s.sync(s.world.getTileEntity(f).asInstanceOf[IInventory].setInventorySlotContents(0, new ItemStack(Items.ARROW, 4)))
            on()
            s.check(s.entities[EntityArrow].nonEmpty, "the gate's output did not fire the dispenser")
            s.check(countIn(s, f, Items.ARROW) == 3, s"the dispenser holds ${countIn(s, f, Items.ARROW)} arrows after one shot, expected 3")
            off()
            s.sync(s.entities[EntityArrow].foreach(_.setDead()))
            s.air(f)

            s.set(f, Blocks.TNT)
            on()
            val primed = s.entities[EntityTNTPrimed]
            s.check(primed.nonEmpty && s.isAir(f), "the gate's output did not light the TNT")
            s.sync(primed.foreach(_.setDead()))
            off()

            s.vanillaLamp(f)
            on()
            s.check(s.vanillaLampLit(f), "the gate's output did not light a redstone lamp")
            off()
            s.check(!s.vanillaLampLit(f), "the redstone lamp stayed lit after the gate went off")
        },

        scenario("play: a timer-driven smelting line moves ore through a furnace into a chest without losing any") { s =>
            // chest -> transposer (pulsed by a timer) -> tubes -> furnace top; transposer under the furnace -> tubes -> chest
            val ore = Item.getItemFromBlock(Blocks.IRON_ORE); val ingot = Items.IRON_INGOT
            val timerAt = s.at(-4, 0, 0)
            put(s, G.Timer.makeStack, timerAt)
            val front = pin(s, timerAt, 0)
            // the feeding transposer sits on the timer's output and pushes sideways, away from its source chest
            val feeder = timerAt.offset(front)
            val sideways = front.rotateY
            val source = feeder.offset(sideways.getOpposite)
            s.set(source, Blocks.CHEST)
            s.sync(s.world.getTileEntity(source).asInstanceOf[IInventory].setInventorySlotContents(0, new ItemStack(ore, 6)))
            transposer(s, feeder, sideways)
            // tubes from the feeder, up and over to the top of a furnace three blocks along
            val t1 = feeder.offset(sideways); val t2 = t1.offset(sideways)
            val riser = Seq(t2.up(), t2.up(2), t2.up(3), t2.up(3).offset(sideways)); val t4 = t2.up(3).offset(sideways, 2)
            val furnace = t4.down()
            s.set(furnace, Blocks.FURNACE)
            s.sync(s.world.getTileEntity(furnace).asInstanceOf[IInventory].setInventorySlotContents(1, new ItemStack(Items.COAL, 4)))
            tubes(s, (Seq(t1, t2) ++ riser :+ t4)*)
            // drain: transposer under the furnace facing down, tubes along the floor level below into a chest
            val drain = furnace.down()
            transposer(s, drain, EnumFacing.DOWN)
            val d1 = drain.down(); val d2 = d1.offset(sideways); val sink = d2.offset(sideways)
            s.air(d2); s.air(sink)
            tubes(s, d1, d2)
            s.set(sink, Blocks.CHEST)
            val allTubes = Seq(t1, t2) ++ riser ++ Seq(t4, d1, d2)
            def where:String = s"source ${countIn(s, source, ore)} ore, feeder ${queued(s, feeder, ore)}, tubes ${inTubes(s, allTubes, ore)} ore/${inTubes(s, allTubes, ingot)} ingots, " +
                s"furnace ${countIn(s, furnace, ore)} ore/${countIn(s, furnace, ingot)} ingots, drain ${queued(s, drain, ingot)}, sink ${countIn(s, sink, ingot)} ingots, dropped ${s.dropCount(ore)}/${s.dropCount(ingot)}"
            def total:Int = s.sync(countIn(s, source, ore)+countIn(s, sink, ore)+queued(s, feeder, ore)+inTubes(s, allTubes, ore)+countIn(s, furnace, ore)+countIn(s, furnace, ingot)+
                queued(s, drain, ingot)+queued(s, drain, ore)+inTubes(s, allTubes, ingot)+countIn(s, sink, ingot)+s.dropCount(ore)+s.dropCount(ingot))
            s.check(total == 6, s"the line starts with $total items instead of 6: $where")
            // run: the timer feeds; the drain is pulsed every 40 ticks
            for round <- 1 to 50 if countIn(s, sink, ingot) < 6 do {
                s.redstoneBlock(drain.offset(sideways)); s.ticks(3)
                s.redstoneBlock(drain.offset(sideways), on = false); s.ticks(37)
                if round % 5 == 0 then s.check(total == 6, s"after ${round*40} ticks the line holds $total items instead of 6: $where; scan: ${scan(s, ore, ingot)}")
            }
            s.check(countIn(s, sink, ingot) == 6, s"the sink chest holds ${countIn(s, sink, ingot)} of 6 ingots after 2000 ticks: $where")
            s.check(total == 6, s"the line ends with $total items instead of 6: $where; scan: ${scan(s, ore, ingot)}")
            s.check(s.drops.isEmpty, s"items were spilled: ${s.drops.map(d => s"${d.getCount}x${d.getItem.getRegistryName}")}")
        },

        scenario("play: a 17x17 sheet of red alloy and a 17x17 sheet of bundled cable switch without stalling the server") { s =>
            def sheet(stack:ItemStack, z0:Int, lever:BlockPos, lamp:BlockPos, probe:BlockPos => Int):Unit = {
                val cells = for x <- -8 to 8; z <- -8 to 8 yield s.at(x, 0, z)
                for pos <- cells do s.place(stack, pos.down(), EnumFacing.UP)
                s.lever(lever)
                s.ticks(4)
                val times = (1 to 6).map { i =>
                    val t0 = System.nanoTime
                    s.sync { s.setLever(lever, i % 2 == 1) }
                    (System.nanoTime-t0)/1000000
                }
                s.ticks(4)
                s.note(s"${stack.getDisplayName}: switching the sheet took ${times.mkString(", ")} ms")
                s.check(times.max < 500, s"switching a 17x17 ${stack.getDisplayName} sheet took up to ${times.max} ms in one tick")
                s.check(probe(s.at(8, 0, 8)) == 0, s"the far corner of the ${stack.getDisplayName} sheet kept a signal after the lever went off")
                s.setLever(lever, true); s.ticks(4)
                s.check(probe(s.at(8, 0, 8)) > 0, s"the far corner of the ${stack.getDisplayName} sheet is unpowered with the lever on")
                s.setLever(lever, false); s.ticks(4)
                for pos <- cells do s.air(pos)
                s.air(lever)
            }
            sheet(redAlloy, 0, s.at(-9, 0, -8), null, signal(s, _))
            // a bundled sheet fed through an insulated white wire
            val bundledProbe:BlockPos => Int = pos => s.sync(BlockMultipart.getPart(s.world, pos, 0) match {
                case c:mrtjp.projectred.transmission.IBundledCablePart => c.getBundledSignal.apply(0)&0xFF
                case _ => -1
            })
            lay(s, WireDef.INSULATED_WIRES(0).makeStack, s.at(-9, 0, -8))
            sheet(WireDef.BUNDLED_N.makeStack, 0, s.at(-10, 0, -8), null, bundledProbe)
        },

        scenario("play: forty-eight items pushed into a long tube run with branches all arrive and none is duplicated") { s =>
            val source = s.at(-10, 0, 0)
            s.set(source, Blocks.CHEST)
            val cobble = Item.getItemFromBlock(Blocks.COBBLESTONE)
            s.sync(s.world.getTileEntity(source).asInstanceOf[IInventory].setInventorySlotContents(0, new ItemStack(cobble, 48)))
            val feeder = s.at(-9, 0, 0)
            transposer(s, feeder, EnumFacing.EAST)
            val trunk = (-8 to 8).map(s.at(_, 0, 0))
            val branchN = (1 to 4).map(z => s.at(0, 0, -z)); val branchS = (1 to 4).map(z => s.at(4, 0, z))
            tubes(s, trunk*); tubes(s, branchN*); tubes(s, branchS*)
            val sinks = Seq(s.at(9, 0, 0), s.at(0, 0, -5), s.at(4, 0, 5))
            for c <- sinks do s.set(c, Blocks.CHEST)
            val all = trunk ++ branchN ++ branchS
            def total:Int = s.sync(countIn(s, source, cobble)+queued(s, feeder, cobble)+inTubes(s, all, cobble)+sinks.map(countIn(s, _, cobble)).sum+s.dropCount(cobble))
            var worst = 0L
            for i <- 1 to 48 do {
                s.redstoneBlock(feeder.up()); s.ticks(3)
                val t0 = System.nanoTime; s.ticks(1); worst = worst max (System.nanoTime-t0)/1000000
                s.redstoneBlock(feeder.up(), on = false); s.ticks(8)
                if i % 12 == 0 then s.check(total == 48, s"after $i pulses the network holds $total cobblestone instead of 48")
            }
            s.eventually(1200, s"every item to arrive (in tubes ${inTubes(s, all, cobble)}, sinks ${sinks.map(countIn(s, _, cobble))})")(inTubes(s, all, cobble) == 0 && queued(s, feeder, cobble) == 0)
            val delivered = sinks.map(countIn(s, _, cobble))
            s.check(delivered.sum == 48, s"the chests received ${delivered.mkString("+")} of 48 cobblestone, ${s.dropCount(cobble)} dropped")
            s.check(total == 48, s"the network ends with $total cobblestone")
            s.note(s"deliveries per chest ${delivered.mkString(", ")}; worst tick while feeding ~$worst ms")
        }
    )
}
