package mrtjp.projectred.verification.gameplay

import codechicken.multipart.BlockMultipart
import mrtjp.core.vec.Point
import mrtjp.projectred.{ProjectRedCore, ProjectRedExpansion, ProjectRedIntegration}
import mrtjp.projectred.ProjectRedFabrication.*
import mrtjp.projectred.core.{LegacySaveMigration, PartDefs}
import mrtjp.projectred.expansion.TileElectrotineGenerator
import mrtjp.projectred.fabrication.*
import mrtjp.projectred.integration.GateDefinition
import mrtjp.projectred.transmission.WireDef
import net.minecraft.entity.item.EntityItem
import net.minecraft.init.Items
import net.minecraft.inventory.ClickType
import net.minecraft.item.ItemStack
import net.minecraft.nbt.{NBTTagCompound, NBTTagList}
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.BlockPos
import scala.jdk.CollectionConverters.*
import scala.reflect.ClassTag

/**
  * Designing an integrated circuit on the IC Workbench and manufacturing it: blueprint, photomask set,
  * dies, packaged gate, and the gate at work in the world.
  *
  * The three tables are powered the way a player would do it first: an Electrotine Generator placed
  * directly against the table and fed electrotine dust. Nothing writes voltages into the conductors.
  *
  * The pipeline scenarios run in order and hand their product to the next one. When a scenario runs on
  * its own (or its predecessor failed) the missing product is built without the machines and a note says so.
  */
object FabricationScenarios extends ScenarioSuite {
    private val WorkbenchScreen = "mrtjp.projectred.fabrication.GuiICWorkbench"
    private val PlottingScreen = "mrtjp.projectred.fabrication.GuiPlottingTable"
    private val LithographyScreen = "mrtjp.projectred.fabrication.GuiLithographyTable"
    private val PackagingScreen = "mrtjp.projectred.fabrication.GuiPackagingTable"

    // Container layout shared by the three tables: 0..26 main inventory, 27..35 hotbar, machine slots from 36.
    private val M = 36

    // Products handed from one pipeline scenario to the next.
    private var madeBlueprint = ItemStack.EMPTY
    private var madeMask = ItemStack.EMPTY
    private var madeDie = ItemStack.EMPTY
    private var madeGate = ItemStack.EMPTY
    private var madeGate2 = ItemStack.EMPTY
    private var spareBlueprint = ItemStack.EMPTY

    private def redAlloy = WireDef.RED_ALLOY.makeStack
    private def blankBlueprint = new ItemStack(itemICBlueprint)
    private def blankMask(n:Int = 1) = new ItemStack(itemBlankPhotomask, n)
    private def wafer(n:Int = 1) = new ItemStack(itemRoughSiliconWafer, n)
    private def workbenchItem = new ItemStack(icBlock, 1, 0)
    private def tableItem(meta:Int) = new ItemStack(fabricationMachineBlock, 1, meta)
    private def generatorItem = new ItemStack(ProjectRedExpansion.machine1, 1, 1)
    private def isPart(part:PartDefs.PartVal)(stack:ItemStack):Boolean =
        stack.getItem == ProjectRedCore.itemPart && stack.getItemDamage == part.meta
    private def same(a:ItemStack)(b:ItemStack):Boolean = a.getItem == b.getItem && a.getItemDamage == b.getItemDamage
    private def isICGate(stack:ItemStack):Boolean =
        stack.getItem == ProjectRedIntegration.itemPartGate && stack.getItemDamage == GateDefinition.ICGate.meta
    private def designName(stack:ItemStack):String = if ICData.hasDesign(stack) then ItemICBlueprint.getICName(stack) else "<no design>"

    // ---- candidates for Scene ------------------------------------------------------------------

    /** Places a block item on the floor at `pos` like a player clicking the block below. */
    private def placeBlock(s:Scene, stack:ItemStack, pos:BlockPos):Unit = {
        val result = s.place(stack, pos.down(), EnumFacing.UP)
        s.must(!s.world.isAirBlock(pos), s"could not place ${stack.getDisplayName} at ${s.rel(pos)} (result $result)")
    }
    /** Places red alloy wire on the floor at each position. */
    private def lay(s:Scene, positions:Seq[BlockPos]):Unit =
        for pos <- positions do {
            val result = s.place(redAlloy, pos.down(), EnumFacing.UP)
            s.check(result == EnumActionResult.SUCCESS && BlockMultipart.getPart(s.world, pos, 0) != null,
                s"could not place red alloy wire at ${s.rel(pos)} (result $result)")
        }
    /** An Electrotine Generator with fuel at `pos`; the simplest power source a player has. */
    private def placeGenerator(s:Scene, pos:BlockPos, fuelled:Boolean = true):Unit = {
        placeBlock(s, generatorItem, pos)
        if fuelled then fuelGenerator(s, pos)
    }
    private def fuelGenerator(s:Scene, pos:BlockPos):Unit = {
        val generator = s.tile[TileElectrotineGenerator](pos)
        s.sync { generator.setInventorySlotContents(0, PartDefs.ELECTROTINE.makeStack(32)) }
    }
    private def awaitCharged(s:Scene, table:TFabricationPowered, max:Int = 700):Unit =
        s.await(max, s"the table at ${s.rel(table.getPos)} to charge from the adjacent Electrotine Generator (charge ${table.cond.charge}, needs more than 600)")(table.isCharged)
    /**
      * A fabrication table at `pos` with a fuelled generator east of it, charged and ready.
      *
      * The generator goes down first, so the table discovers it while being placed. The other order (a
      * generator set beside a waiting table) is what the "until it gets power" scenario is about.
      */
    private def poweredTable[T <: TileEntity : ClassTag](s:Scene, meta:Int, pos:BlockPos):T = {
        placeGenerator(s, pos.east())
        placeBlock(s, tableItem(meta), pos)
        val tile = s.tile[T](pos)
        awaitCharged(s, tile.asInstanceOf[TFabricationPowered])
        tile
    }
    private def unpoweredTable[T <: TileEntity : ClassTag](s:Scene, meta:Int, pos:BlockPos):T = {
        placeBlock(s, tableItem(meta), pos)
        s.tile[T](pos)
    }
    /** Tooltip lines the client shows under the item name, without colour codes. */
    private def tooltip(s:Scene, stack:ItemStack):Seq[String] = s.client { mc =>
        val lines = new java.util.ArrayList[String]
        stack.getItem.addInformation(stack, mc.world, lines, net.minecraft.client.util.ITooltipFlag.TooltipFlags.NORMAL)
        lines.asScala.toList.map(l => net.minecraft.util.text.TextFormatting.getTextWithoutFormattingCodes(l))
    }
    private def displayName(s:Scene, stack:ItemStack):String = s.client(_ => stack.getDisplayName)
    /** A lang key as the running client shows it, whatever its language; tooltip checks compare against this. */
    private def translated(s:Scene, key:String, args:AnyRef*):String = s.client { _ =>
        net.minecraft.util.text.TextFormatting.getTextWithoutFormattingCodes(net.minecraft.client.resources.I18n.format(key, args*))
    }
    private def notCompiledLine(s:Scene):String = " - " + translated(s, "projectred_fabrication.tooltip.fab_err.not_compiled")
    /** The design summary line naming the design, as every IC-carrying item shows it. */
    private def nameLine(s:Scene, name:String):String = translated(s, "projectred_fabrication.tooltip.name") + ": " + name
    /** Polls a client-side condition between server ticks; never call `s.client` from inside `s.check`. */
    private def clientEventually(s:Scene, max:Int)(condition: => Boolean):Boolean = {
        var left = max
        while !condition do {
            if left <= 0 then return false
            s.ticks(2); left -= 2
        }
        true
    }
    /** (charged, working) as the client's copy of a fabrication table reports them. */
    private def clientFlags(s:Scene, pos:BlockPos):(Boolean, Boolean) = s.client { mc =>
        mc.world.getTileEntity(pos) match {
            case t:TFabricationPowered => (t.isCharged, t.isWorking)
            case _ => (false, false)
        }
    }
    /** Saves the tile at `pos` to NBT and replaces it with a tile loaded from that NBT, as a chunk reload does. */
    private def reloadTile(s:Scene, pos:BlockPos):Unit = s.sync {
        val tag = s.world.getTileEntity(pos).writeToNBT(new NBTTagCompound)
        s.world.setTileEntity(pos, TileEntity.create(s.world, tag))
        s.world.notifyNeighborsOfStateChange(pos, s.world.getBlockState(pos).getBlock, true)
    }
    /** Shift-clicks the first matching stack of the player's inventory in the open container. */
    private def quickMove(s:Scene, matches:ItemStack => Boolean):Unit = s.shiftClick(s.playerSlot(matches))
    /** Picks up a matching player stack, right-clicks `perSlot` items into each target slot and puts the rest back. */
    private def deal(s:Scene, matches:ItemStack => Boolean, targets:Seq[Int], perSlot:Int):Unit = {
        val source = s.playerSlot(matches)
        s.click(source)
        for target <- targets; _ <- 0 until perSlot do s.click(target, 1)
        s.click(source)
    }

    // ---- workbench -----------------------------------------------------------------------------

    private def bench(s:Scene, pos:BlockPos):TileICWorkbench = s.tile[TileICWorkbench](pos)
    private def placeBench(s:Scene, pos:BlockPos):Unit = {
        placeBlock(s, workbenchItem, pos)
        bench(s, pos)
    }
    private def insertBlueprint(s:Scene, pos:BlockPos, stack:ItemStack):Unit = {
        s.place(stack, pos, EnumFacing.UP)
        s.must(bench(s, pos).hasBP, s"right-clicking the workbench at ${s.rel(pos)} with ${stack.getDisplayName} did not put the blueprint on it")
    }
    private def openBench(s:Scene, pos:BlockPos):Unit = {
        s.standNear(pos)
        s.hold(ItemStack.EMPTY)
        s.use(pos, EnumFacing.UP)
        s.ticks(4)
        val t = bench(s, pos)
        s.must(t.watchers.contains(s.player), "empty-handed right click did not register the player as a viewer of the workbench; the editor would ignore every edit")
    }
    /** Runs `body` against the client's copy of the workbench; its `send*` methods are what the editor GUI calls. */
    private def onClientBench[T](s:Scene, pos:BlockPos)(body:TileICWorkbench => T):T = s.client { mc =>
        mc.world.getTileEntity(pos) match {
            case t:TileICWorkbench => body(t)
            case other => throw new IllegalStateException(s"the client has no workbench at $pos: $other")
        }
    }
    /** Sneak-right-clicks the workbench and returns the blueprint item it throws out. */
    private def takeBlueprint(s:Scene, pos:BlockPos):ItemStack = {
        if s.containerOpen then s.close()
        s.clearDrops()
        s.hold(ItemStack.EMPTY)
        s.use(pos, EnumFacing.UP, sneak = true)
        s.ticks(1)
        val found = s.sync {
            s.entities[EntityItem].filter(_.getItem.getItem == itemICBlueprint).map { e => val stack = e.getItem.copy(); e.setDead(); stack }
        }
        s.check(found.size == 1, s"sneak-right-clicking the workbench at ${s.rel(pos)} threw out ${found.size} blueprints, expected exactly 1")
        found.headOption.getOrElse(ItemStack.EMPTY)
    }
    /** Presses Compile if the workbench is waiting for it, then waits for the result: 3 compiled, 4 failed. */
    private def compileBench(s:Scene, pos:BlockPos):Int = {
        val t = bench(s, pos)
        s.ticks(3)
        s.sync { if t.controller.state == 1 then t.controller.requestCompile() }
        s.eventually(400, s"the workbench to finish compiling (state ${t.controller.state}, expected 3 or 4)")(t.controller.state == 3 || t.controller.state == 4)
        s.sync(t.controller.state)
    }
    private def problems(t:TileICWorkbench):String =
        t.controller.compilerLog.getProblems.asScala.map(_.getClass.getSimpleName).mkString(", ")
    private def simOut(t:TileICWorkbench, side:Int):Int =
        if t.controller.modern == null then -1 else t.controller.modern.context.getStateMachine.getSimulation.getOutput(side) & 0xFFFF
    private def simIn(t:TileICWorkbench, side:Int):Int =
        if t.controller.modern == null then -1 else t.controller.modern.context.getStateMachine.getSimulation.getInput(side) & 0xFFFF
    /** Output bit 0 of `outSide` for every combination of bit 0 on `inSides`, driven straight into the simulation. */
    private def benchTruth(s:Scene, pos:BlockPos, inSides:Seq[Int], outSide:Int):Seq[Int] = {
        val t = bench(s, pos)
        for combo <- 0 until (1 << inSides.size) yield {
            s.sync {
                if t.controller.modern != null then {
                    val machine = t.controller.modern.context.getStateMachine
                    for (side, i) <- inSides.zipWithIndex do {
                        val value = ((combo >> i) & 1).toShort
                        machine.onInputRegistersChanged(side, (_:java.lang.Short) => java.lang.Short.valueOf(value))
                    }
                }
            }
            s.ticks(4)
            s.sync(simOut(t, outSide) & 1)
        }
    }

    // ---- drawing -------------------------------------------------------------------------------

    private val North = Point(8, 0)
    private val East = Point(15, 8)
    private val South = Point(8, 15)
    private val West = Point(0, 8)
    private val Centre = Point(8, 8)
    private def rowX(from:Int, to:Int):Seq[Point] = (from to to).map(Point(_, 8))
    private def colY(from:Int, to:Int):Seq[Point] = (from to to).map(Point(8, _))
    private def andWires:Seq[Point] = rowX(1, 7) ++ rowX(9, 14) ++ colY(1, 7) ++ colY(9, 14)
    private val AndTiles = 4+1+26

    // Server-side equivalents of the editor's place packets, for designs that are not the subject of a scenario.
    private def putGate(t:TileICWorkbench, p:Point, kind:ICGateDefinition.ICGateDef, rotation:Int, shape:Int = 0, layer:Int = 0):Unit = {
        val part = ICTile.createTile(kind.gateType).asInstanceOf[GateICTile]
        part.preparePlacement(rotation, kind.ordinal)
        if shape != 0 then part.setShape(shape)
        t.editor.withLayer(layer) { t.editor.setTile(p, part) }
    }
    private def putWires(t:TileICWorkbench, op:TileEditorOpDefs.OpDef, points:Seq[Point], layer:Int = 0):Unit =
        op.getOp match {
            case wire:OpWire => t.editor.withLayer(layer) { for p <- points do t.editor.setTile(p, wire.createPart) }
            case other => throw new IllegalArgumentException(s"$other is not a wire tool")
        }
    /** Inputs west, east and south, AND gate in the middle, output north. */
    private def drawAnd(t:TileICWorkbench):Unit = {
        putGate(t, West, ICGateDefinition.IOSimple, 3)
        putGate(t, East, ICGateDefinition.IOSimple, 1)
        putGate(t, South, ICGateDefinition.IOSimple, 2)
        putGate(t, North, ICGateDefinition.IOSimple, 0, shape = 1)
        putGate(t, Centre, ICGateDefinition.AND, 0)
        putWires(t, TileEditorOpDefs.AlloyWire, andWires)
    }
    /** Input west, NOT gate facing east, output east. Small enough to compile automatically. */
    private def drawInverter(t:TileICWorkbench):Unit = {
        putGate(t, West, ICGateDefinition.IOSimple, 3)
        putGate(t, East, ICGateDefinition.IOSimple, 1, shape = 1)
        putGate(t, Centre, ICGateDefinition.NOT, 1)
        putWires(t, TileEditorOpDefs.AlloyWire, rowX(1, 7) ++ rowX(9, 14))
    }
    /** One input and nothing else: the compiler reports that the IC has no outputs. */
    private def drawNoOutputs(t:TileICWorkbench):Unit = {
        putGate(t, West, ICGateDefinition.IOSimple, 3)
        putWires(t, TileEditorOpDefs.AlloyWire, rowX(1, 3))
    }
    /** Builds a design on a temporary workbench at `pos` and returns the blueprint taken off it. */
    private def buildDesign(s:Scene, pos:BlockPos, name:String, compile:Boolean = true)(draw:TileICWorkbench => Unit):ItemStack = {
        placeBench(s, pos)
        insertBlueprint(s, pos, blankBlueprint)
        val t = bench(s, pos)
        s.sync {
            if !compile && t.controller.autoCompileEnabled then t.controller.toggleAutomatic()
            t.editor.tileMapContainer.name = name
            draw(t)
        }
        if compile then compileBench(s, pos) else s.ticks(5)
        val blueprint = takeBlueprint(s, pos)
        s.air(pos)
        s.ticks(1)
        s.clearDrops()
        blueprint
    }
    private def spot(s:Scene):BlockPos = s.at(-10, 0, -10)
    /** The compiled AND blueprint from the editor scenario, or one drawn server-side when that is missing. */
    private def andBlueprint(s:Scene):ItemStack =
        if !madeBlueprint.isEmpty then madeBlueprint.copy()
        else {
            if spareBlueprint.isEmpty then {
                s.note("no blueprint from the editor scenario; drew the AND design server-side on a temporary workbench")
                val built = buildDesign(s, spot(s), "AND3")(drawAnd)
                s.must(ICData.canFabricate(built), s"the stand-in AND design did not compile into a fabricable blueprint (tooltip ${tooltip(s, built)})")
                spareBlueprint = built
            }
            spareBlueprint.copy()
        }
    private def andMask(s:Scene):ItemStack =
        if !madeMask.isEmpty then madeMask.copy()
        else {
            s.note("no photomask set from the plotting scenario; copied the design onto one without the table")
            val mask = new ItemStack(itemPhotomaskSet)
            ICData.copyDesign(andBlueprint(s), mask)
            mask
        }
    private def andDies(s:Scene, count:Int):ItemStack =
        if madeDie.getCount >= count then { val dies = madeDie.copy(); dies.setCount(count); dies }
        else {
            s.note(s"fewer than $count dies from the lithography scenario; copied the design onto dies without the table")
            val dies = new ItemStack(itemValidDie, count)
            ICData.copyDesign(andBlueprint(s), dies)
            dies
        }
    private def gateFrom(blueprint:ItemStack):ItemStack = {
        val gate = GateDefinition.ICGate.makeStack
        ItemICBlueprint.copyToGate(blueprint.copy(), gate)
        gate
    }
    private def andGate(s:Scene):ItemStack =
        if !madeGate.isEmpty then madeGate.copy()
        else {
            s.note("no IC gate from the packaging scenario; built one from the blueprint without the table")
            gateFrom(andBlueprint(s))
        }

    /** What a design consists of, independent of simulation state and of the order tiles are stored in. */
    private def describe(map:ICTileMapContainer):Map[(Int, Int, Int), String] =
        map.allLayers.flatMap { (layer, m) => m.tiles.toSeq.map { case ((x, y), tile) => (layer, x, y) -> tileText(tile) } }.toMap
    private def tileText(tile:ICTile):String = tile match {
        case gate:GateICTile =>
            val settings = gate match {
                case seq:SequentialGateICTile => seq.getLogic[AnyRef] match {
                    case c:Counter => s" max ${c.max} inc ${c.incr} dec ${c.decr}"
                    case q:Sequencer => s" period ${q.pointer_max}"
                    case t:TTimerICGateLogic => s" period ${t.pointer_max}"
                    case _ => ""
                }
                case _ => ""
            }
            s"${ICGateDefinition(gate.subID).name} rot ${gate.rotation} shape ${gate.shape}$settings"
        case wire:InsulatedWireICTile => s"insulated wire colour ${wire.colour}"
        case cable:BundledCableICTile => s"bundled cable colour ${cable.colour}"
        case other => other.getClass.getSimpleName
    }
    private def difference(a:Map[(Int, Int, Int), String], b:Map[(Int, Int, Int), String]):String = {
        val keys = (a.keySet ++ b.keySet).filter(k => a.get(k) != b.get(k)).toSeq.sorted
        if keys.isEmpty then "" else s"${keys.size} tiles differ, e.g. " +
            keys.take(5).map(k => s"$k: ${a.getOrElse(k, "nothing")} -> ${b.getOrElse(k, "nothing")}").mkString("; ")
    }

    // ---- gates in the world --------------------------------------------------------------------

    private def gatePart(s:Scene, pos:BlockPos):ICGatePart = s.sync {
        BlockMultipart.getPart(s.world, pos, 0) match {
            case gate:ICGatePart => gate
            case other => s.fail(s"no IC gate on the floor at ${s.rel(pos)}: $other")
        }
    }
    private def placeGate(s:Scene, stack:ItemStack, pos:BlockPos):Unit = {
        val result = s.place(stack, pos.down(), EnumFacing.UP)
        s.must(BlockMultipart.getPart(s.world, pos, 0).isInstanceOf[ICGatePart], s"could not place the IC gate '${designName(stack)}' at ${s.rel(pos)} (result $result)")
    }
    /** World direction the pin on the design's side `r` (0 top, 1 right, 2 bottom, 3 left) points at. */
    private def pinDir(s:Scene, pos:BlockPos, r:Int):EnumFacing = {
        val gate = gatePart(s, pos)
        s.sync(EnumFacing.VALUES(gate.absoluteDir(gate.toAbsolute(r))))
    }
    /** Two wires from the gate in direction `d`; returns the position just past them, for a lever or lamp. */
    private def arm(s:Scene, pos:BlockPos, d:EnumFacing):BlockPos = {
        lay(s, Seq(pos.offset(d), pos.offset(d, 2)))
        pos.offset(d, 3)
    }
    /** Places the AND gate with a lever on each input pin and a lamp on the output; returns its 8-row truth table. */
    private def andTruthInWorld(s:Scene, gate:ItemStack, pos:BlockPos):Seq[Boolean] = {
        placeGate(s, gate, pos)
        val levers = Seq(3, 1, 2).map { r => val end = arm(s, pos, pinDir(s, pos, r)); s.lever(end); end }
        val lamp = arm(s, pos, pinDir(s, pos, 0))
        s.vanillaLamp(lamp)
        for combo <- 0 until 8 yield {
            for (lever, i) <- levers.zipWithIndex do s.setLever(lever, ((combo >> i) & 1) == 1)
            s.ticks(14)
            s.vanillaLampLit(lamp)
        }
    }
    private val AndTable = (0 until 8).map(_ == 7)
    private def table(rows:Seq[Boolean]):String = rows.map(if _ then "1" else "0").mkString

    val scenarios:Seq[Scenario] = Seq(
        scenario("fabrication: survival placement consumes the IC Workbench and a pickaxe gets it back") { s =>
            val pos = s.at(0, 0, 0)
            s.survival()
            val result = s.place(workbenchItem, pos.down(), EnumFacing.UP)
            s.check(s.block(pos) == icBlock && s.tileOpt(pos).exists(_.isInstanceOf[TileICWorkbench]),
                s"placing the IC Workbench left ${s.block(pos).getRegistryName} at ${s.rel(pos)} (result $result)")
            s.check(s.held.isEmpty, s"placing the only IC Workbench in survival left ${s.held} in hand")
            s.hold(new ItemStack(Items.DIAMOND_PICKAXE))
            s.check(s.break(pos), "breaking the IC Workbench with a pickaxe reported failure")
            s.ticks(2)
            s.check(s.isAir(pos), "the IC Workbench block was not removed")
            s.check(s.dropCount(workbenchItem.getItem) == 1, s"breaking an empty IC Workbench dropped ${s.drops}, expected exactly one workbench")
            s.check(s.dropCount(itemICBlueprint) == 0, s"an IC Workbench without a blueprint dropped one: ${s.drops}")
        },

        scenario("fabrication: a blueprint goes onto the workbench and comes back off with a sneak click") { s =>
            val pos = s.at(0, 0, 0)
            val fresh = tooltip(s, blankBlueprint)
            val emptyText = translated(s, "gui.projectred.fabrication.blueprint.empty")
            s.check(fresh == Seq(emptyText), s"a new IC Blueprint's tooltip is $fresh, expected only the 'empty blueprint' line '$emptyText'")
            s.survival()
            placeBlock(s, workbenchItem, pos)
            val t = bench(s, pos)
            s.check(!t.hasBP, "a freshly placed workbench already has a blueprint")
            s.place(blankBlueprint, pos, EnumFacing.UP)
            s.check(t.hasBP, "right-clicking the workbench with an IC Blueprint did not put it on")
            s.check(s.held.isEmpty, s"putting the blueprint on the workbench left ${s.held} in hand")
            s.check(t.editor.size.width == 16 && t.editor.size.height == 16, s"a blank blueprint opened as ${t.editor.size.width} x ${t.editor.size.height}, expected 16 x 16")
            s.check(t.editor.name == "untitled", s"a blank blueprint is named '${t.editor.name}', expected 'untitled'")
            s.ticks(4)
            val clientHas = s.client(mc => mc.world.getTileEntity(pos) match { case c:TileICWorkbench => c.hasBP; case _ => false })
            s.check(clientHas, "the client's workbench does not show the blueprint lying on it")
            // A second blueprint must not be swallowed: the click opens the editor instead.
            s.standNear(pos)
            s.place(blankBlueprint, pos, EnumFacing.UP)
            s.ticks(4)
            s.check(s.held.getItem == itemICBlueprint, s"right-clicking an occupied workbench with a second blueprint left ${s.held} in hand")
            val screen = s.clientScreen
            s.check(screen == WorkbenchScreen, s"right-clicking an occupied workbench shows '$screen', expected the editor $WorkbenchScreen")
            s.close()
            val taken = takeBlueprint(s, pos)
            s.check(!t.hasBP, "the workbench still has a blueprint after the sneak click")
            s.check(taken.getItem == itemICBlueprint, s"the workbench threw out $taken, expected an IC Blueprint")
            s.check(!ICData.canFabricate(taken), "a blueprint with nothing drawn on it counts as a fabricable design")
            s.ticks(4)
            val clientCleared = s.client(mc => mc.world.getTileEntity(pos) match { case c:TileICWorkbench => !c.hasBP; case _ => false })
            s.check(clientCleared, "the client's workbench still shows a blueprint after it was taken off")
        },

        scenario("fabrication: an AND circuit drawn in the editor compiles and is saved on the blueprint") { s =>
            val pos = s.at(0, 0, 0)
            placeBench(s, pos)
            insertBlueprint(s, pos, blankBlueprint)
            openBench(s, pos)
            val t = bench(s, pos)
            val screen = s.clientScreen
            s.check(screen == WorkbenchScreen, s"the client shows '$screen' after opening the workbench, expected $WorkbenchScreen")
            s.check(s.containerOpen, "opening the workbench editor left the player without an open container")

            onClientBench(s, pos) { c =>
                for (p, r) <- Seq(North -> 0, East -> 1, South -> 2, West -> 3) do c.sendGatePlacement(0, TileEditorOpDefs.SimpleIO.getID, p, r)
                c.sendGatePlacement(0, TileEditorOpDefs.ANDGate.getID, Centre, 0)
                c.sendWirePath(0, TileEditorOpDefs.AlloyWire.getID, andWires)
            }
            def count = t.editor.rootTileMapContainer.tileCount
            s.eventually(60, s"the server to hold the $AndTiles tiles the editor placed (has $count)")(count == AndTiles)
            s.check(t.editor.getTile(Centre).isInstanceOf[GateICTile] && t.editor.getTile(Centre).asInstanceOf[GateICTile].subID == ICGateDefinition.AND.ordinal,
                s"the tile at the centre is ${t.editor.getTile(Centre)}, expected an AND gate")
            s.ticks(4)
            val clientCount = onClientBench(s, pos)(_.editor.rootTileMapContainer.tileCount)
            s.check(clientCount == AndTiles, s"the client's editor shows $clientCount tiles, expected $AndTiles")

            // The top pin becomes the output through the pin's direction zone, as a click on it does.
            def topShape = t.editor.getTile(North) match { case g:GateICTile => g.shape; case _ => -1 }
            onClientBench(s, pos)(_.sendZoneClick(0, North, 1, true))
            s.eventually(60, s"the top IO pin to become an output after clicking its direction zone (shape $topShape, expected 1)")(topShape == 1)

            onClientBench(s, pos) { c => c.editor.tileMapContainer.name = "AND3"; c.sendICNameToServer() }
            s.eventually(40, s"the design to be renamed to 'AND3' (is '${t.editor.name}')")(t.editor.name == "AND3")

            s.ticks(4)
            if s.sync(t.controller.state == 1) then onClientBench(s, pos)(_.sendCompileToServer())
            val compiled = s.eventually(400, s"the AND design to compile (state ${t.controller.state}, expected 3; problems: ${problems(t)})")(t.controller.state == 3)
            s.ticks(6)
            val clientState = onClientBench(s, pos)(_.controller.state)
            s.check(clientState == s.sync(t.controller.state), s"the client's editor shows compile state $clientState while the server is in ${s.sync(t.controller.state)}")

            if compiled then {
                // Drive the simulation through the input pins' toggle zones, as clicks on them do.
                val inputs = Seq(West -> 3, East -> 1, South -> 2)
                val current = Array(0, 0, 0)
                val seen = scala.collection.mutable.ArrayBuffer.empty[Boolean]
                var ok = true
                for combo <- 0 until 8 if ok do {
                    for ((p, _), i) <- inputs.zipWithIndex do {
                        val want = (combo >> i) & 1
                        if current(i) != want then { onClientBench(s, pos)(_.sendZoneClick(0, p, 0, true)); current(i) = want }
                    }
                    ok = s.eventually(40, s"the simulation inputs to follow clicks on the input pins (wanted ${current.mkString}, simulation has ${inputs.map((_, side) => simIn(t, side) & 1).mkString})") {
                        inputs.zipWithIndex.forall { case ((_, side), i) => (simIn(t, side) & 1) == current(i) }
                    }
                    s.ticks(4)
                    seen += s.sync((simOut(t, 0) & 1) == 1)
                }
                if ok then s.check(seen.toSeq == AndTable, s"the workbench simulation of AND gives ${table(seen.toSeq)} for inputs 000..111, expected ${table(AndTable)}")
            }
            s.screenshot("editor")
            s.close()
            s.ticks(2)
            val closedScreen = s.clientScreen
            s.check(closedScreen == "", s"the editor screen stayed open after closing: '$closedScreen'")

            val blueprint = takeBlueprint(s, pos)
            s.must(blueprint.getItem == itemICBlueprint && ICData.hasDesign(blueprint), s"the workbench returned $blueprint without a design")
            s.check(ItemICBlueprint.getICName(blueprint) == "AND3", s"the blueprint is named '${ItemICBlueprint.getICName(blueprint)}', expected 'AND3'")
            val size = ICData.getDesignSize(blueprint)
            s.check(size.width == 16 && size.height == 16, s"the blueprint's design is ${size.width} x ${size.height}, expected 16 x 16")
            s.check(ItemICBlueprint.loadTileMap(blueprint).tileCount == AndTiles, s"the blueprint holds ${ItemICBlueprint.loadTileMap(blueprint).tileCount} tiles, expected $AndTiles")
            s.check(ModernBlueprint.isBuilt(blueprint), "the blueprint taken from a compiled design is not marked as compiled")
            s.check(ICData.canFabricate(blueprint), "the blueprint taken from a compiled design cannot be fabricated")
            val lines = tooltip(s, blueprint)
            s.check(lines.contains(nameLine(s, "AND3")) && lines.contains(translated(s, "projectred_fabrication.tooltip.size") + ": 16 x 16"), s"the blueprint tooltip is $lines, expected the name 'AND3' and the size '16 x 16'")
            s.check(lines.contains(translated(s, "projectred_fabrication.tooltip.tile_count") + s": $AndTiles"), s"the blueprint tooltip is $lines, expected the tile count $AndTiles")
            s.check(lines.exists(_.startsWith(translated(s, "projectred_fabrication.tooltip.output_mask") + ": 0x")) && !lines.contains(translated(s, "projectred_fabrication.tooltip.output_mask") + ": 0x0"), s"the blueprint tooltip is $lines; it reports no output side for a design with an output")
            s.check(ICData.getErrorCount(blueprint) == 0 && !lines.contains(notCompiledLine(s)), s"the tooltip of a cleanly compiled blueprint reports a problem: $lines (${ICData.getErrorCount(blueprint)} errors)")
            if s.sync(ICData.canFabricate(blueprint)) then madeBlueprint = blueprint.copy()
        },

        scenario("fabrication: a compiled blueprint is still compiled after a visit to the workbench") { s =>
            val pos = s.at(0, 0, 0)
            val blueprint = andBlueprint(s)
            val before = describe(ItemICBlueprint.loadTileMap(blueprint))
            placeBench(s, pos)
            insertBlueprint(s, pos, blueprint)
            val t = bench(s, pos)
            s.check(t.editor.name == "AND3", s"the workbench loaded the design as '${t.editor.name}', expected 'AND3'")
            s.check(difference(before, describe(t.editor.rootTileMapContainer)) == "",
                s"loading the blueprint changed the design: ${difference(before, describe(t.editor.rootTileMapContainer))}")
            s.ticks(40)
            val state = s.sync(t.controller.state)
            val back = takeBlueprint(s, pos)
            s.check(difference(before, describe(ItemICBlueprint.loadTileMap(back))) == "",
                s"the design changed on its way back to the blueprint: ${difference(before, describe(ItemICBlueprint.loadTileMap(back)))}")
            // 1.21.1 stores the compile result with the editor data, so looking at a design does not un-compile it.
            s.check(ICData.canFabricate(back),
                s"a compiled blueprint put on the workbench and taken off untouched is no longer fabricable (workbench state was $state, 3 = compiled; " +
                s"compiled flag ${ModernBlueprint.isBuilt(back)})")
        },

        scenario("fabrication: plotting table prints a photomask set and keeps the blueprint") { s =>
            val blueprint = andBlueprint(s)
            val pos = s.at(0, 0, 0)
            val t = poweredTable[TilePlottingTable](s, 0, pos)
            s.open(pos)
            s.ticks(3)
            val screen = s.clientScreen
            s.check(screen == PlottingScreen, s"the client shows '$screen' for the Plotting Table, expected $PlottingScreen")
            s.give(blueprint); s.give(blankMask(2))
            quickMove(s, _.getItem == itemICBlueprint)
            quickMove(s, _.getItem == itemBlankPhotomask)
            s.check(s.slot(M).getItem == itemICBlueprint && s.slot(M+1).getCount == 2,
                s"shift-clicking left ${s.slot(M)} in the blueprint slot and ${s.slot(M+1)} in the mask slot, expected the blueprint and 2 blank masks")
            s.eventually(40, "the Plotting Table to start working")(t.isWorking)
            s.check(t.workMax == 200, s"plotting takes ${t.workMax} ticks, expected 200 (10 s)")
            val seenWorking = clientEventually(s, 40)(clientFlags(s, pos) == (true, true))
            s.check(seenWorking, s"the client's Plotting Table reports (charged, working) = ${clientFlags(s, pos)} while it prints, expected (true, true)")
            s.screenshot("plotting")
            s.eventually(600, s"a photomask set in the output slot (work remaining ${t.workRemaining} of ${t.workMax}, charge ${t.cond.charge})")(!t.getStackInSlot(2).isEmpty)
            val out = s.slot(M+2)
            s.check(out.getItem == itemPhotomaskSet && out.getCount == 1, s"the Plotting Table produced $out, expected one Photomask Set")
            s.check(designName(out) == "AND3", s"the photomask set carries the design '${designName(out)}', expected 'AND3'")
            s.check(ICData.canFabricate(out), "the photomask set from a compiled blueprint cannot be fabricated")
            s.check(s.slot(M).getItem == itemICBlueprint && s.slot(M).getCount == 1, s"the blueprint slot holds ${s.slot(M)} after printing; the blueprint must be kept")
            s.check(s.slot(M+1).getCount == 1, s"printing one mask set left ${s.slot(M+1)} of the 2 blank masks, expected 1")
            s.shiftClick(M+2)
            s.check(s.count(itemPhotomaskSet) == 1 && s.slot(M+2).isEmpty, s"shift-clicking the output left ${s.count(itemPhotomaskSet)} mask sets with the player and ${s.slot(M+2)} in the slot")
            val lines = tooltip(s, out)
            s.check(lines.contains(nameLine(s, "AND3")), s"the Photomask Set tooltip is $lines; it does not say which design it holds (expected 'AND3')")
            s.close()
            if out.getItem == itemPhotomaskSet && ICData.hasDesign(out) then madeMask = out.copy()
        },

        scenario("fabrication: lithography table exposes a wafer into sixteen dies") { s =>
            val mask = andMask(s)
            val pos = s.at(0, 0, 0)
            val t = poweredTable[TileLithographyTable](s, 1, pos)
            s.open(pos)
            s.ticks(3)
            val screen = s.clientScreen
            s.check(screen == LithographyScreen, s"the client shows '$screen' for the Lithography Table, expected $LithographyScreen")
            s.give(mask); s.give(wafer())
            quickMove(s, _.getItem == itemPhotomaskSet)
            quickMove(s, _.getItem == itemRoughSiliconWafer)
            s.check(s.slot(M).getItem == itemPhotomaskSet && s.slot(M+1).getItem == itemRoughSiliconWafer,
                s"shift-clicking left ${s.slot(M)} in the mask slot and ${s.slot(M+1)} in the wafer slot")
            s.eventually(40, "the Lithography Table to start working")(t.isWorking)
            s.check(t.workMax == 1200, s"lithography takes ${t.workMax} ticks, expected 1200 (60 s)")
            s.eventually(2400, s"dies in the output slots (work remaining ${t.workRemaining} of ${t.workMax}, charge ${t.cond.charge})") {
                !t.getStackInSlot(2).isEmpty || !t.getStackInSlot(3).isEmpty
            }
            val valid = s.slot(M+2); val invalid = s.slot(M+3)
            s.check(valid.getCount+invalid.getCount == 16, s"one rough wafer gave ${valid.getCount} valid and ${invalid.getCount} invalid dies, expected 16 in total for a 16 x 16 design")
            s.check(valid.isEmpty || valid.getItem == itemValidDie, s"the valid die slot holds $valid")
            s.check(invalid.isEmpty || invalid.getItem == itemInvalidDie, s"the invalid die slot holds $invalid")
            s.check(s.slot(M+1).isEmpty, s"the wafer slot still holds ${s.slot(M+1)}; the wafer must be consumed")
            s.check(s.slot(M).getItem == itemPhotomaskSet && s.slot(M).getCount == 1, s"the mask slot holds ${s.slot(M)}; the photomask set must be kept")
            s.screenshot("lithography")
            if valid.isEmpty then s.note("lithography produced no valid die at all (a 1 in 65536 event at the 50 % defect rate)")
            else {
                s.check(designName(valid) == "AND3", s"the valid dies carry the design '${designName(valid)}', expected 'AND3'")
                s.check(ICData.canFabricate(valid), "the valid dies cannot be fabricated into gates")
                val lines = tooltip(s, valid)
                s.check(lines.contains(nameLine(s, "AND3")), s"the Valid Die tooltip is $lines; it does not say which design it holds (expected 'AND3')")
                s.shiftClick(M+2)
                s.check(s.count(itemValidDie) == valid.getCount && s.slot(M+2).isEmpty, s"shift-clicking ${valid.getCount} valid dies left ${s.count(itemValidDie)} with the player")
                if ICData.hasDesign(valid) then madeDie = valid.copy()
            }
            s.close()
        },

        scenario("fabrication: packaging table wants the right plates and builds the IC gate") { s =>
            val dies = andDies(s, 2)
            val pos = s.at(0, 0, 0)
            val t = poweredTable[TilePackagingTable](s, 2, pos)
            s.open(pos)
            s.ticks(3)
            val screen = s.clientScreen
            s.check(screen == PackagingScreen, s"the client shows '$screen' for the Packaging Table, expected $PackagingScreen")
            s.give(dies); s.give(PartDefs.PLATE.makeStack(16)); s.give(PartDefs.CONDUCTIVEPLATE.makeStack(8))
            quickMove(s, _.getItem == itemValidDie)
            s.check(s.slot(M+4).getItem == itemValidDie && s.slot(M+4).getCount == 2, s"shift-clicking the dies left ${s.slot(M+4)} in the centre slot, expected 2 valid dies")
            val corners = t.cornerSlots.toSeq; val sides = t.sideSlots.toSeq
            // First attempt: plain plates everywhere. All four sides of the AND design carry redstone pins.
            deal(s, isPart(PartDefs.PLATE), (corners ++ sides).map(M+_), 2)
            s.ticks(10)
            val mask = s.sync(t.getProblematicSlotMask)
            s.check(!t.isWorking, "the Packaging Table started with plain plates on sides that need conductive plates")
            s.check(sides.forall(i => (mask & (1 << i)) != 0) && corners.forall(i => (mask & (1 << i)) == 0),
                f"the table flags slots 0x$mask%X as wrong; expected exactly the four side slots ${sides.mkString(",")} of a design with pins on every side")
            for side <- sides do s.shiftClick(M+side)
            s.check(s.count(isPart(PartDefs.PLATE)) == 8, s"taking the wrong plates back left ${s.count(isPart(PartDefs.PLATE))} plain plates with the player, expected 8")
            deal(s, isPart(PartDefs.CONDUCTIVEPLATE), sides.map(M+_), 2)
            s.eventually(40, f"the Packaging Table to start with conductive plates on the sides (problem slots 0x${t.getProblematicSlotMask}%X)")(t.isWorking)
            s.check(t.workMax == 400, s"packaging takes ${t.workMax} ticks, expected 400 (20 s)")
            s.eventually(1000, s"an IC gate in the output slot (work remaining ${t.workRemaining} of ${t.workMax}, charge ${t.cond.charge})")(!t.getStackInSlot(t.outputSlot).isEmpty)
            val first = s.slot(M+9)
            s.check(isICGate(first) && first.getCount == 1, s"the Packaging Table produced $first, expected one IC gate")
            s.check(designName(first) == "AND3", s"the IC gate carries the design '${designName(first)}', expected 'AND3'")
            val gateLines = tooltip(s, first)
            s.check(gateLines.contains(nameLine(s, "AND3")), s"the IC gate tooltip is $gateLines, expected the design name 'AND3'")
            s.check(s.slot(M+4).getCount == 1 && (corners ++ sides).forall(i => s.slot(M+i).getCount == 1),
                s"one gate should use one die and one plate per slot; the grid now holds ${(0 until 9).map(i => s.slot(M+i).getCount).mkString(",")}")
            s.screenshot("packaging")
            // The finished gate blocks the next one until it is taken out.
            s.ticks(20)
            s.check(!t.isWorking, "the Packaging Table started the next gate while the output slot was still full")
            s.shiftClick(M+9)
            s.check(s.count(isICGate) == 1, s"shift-clicking the output left ${s.count(isICGate)} IC gates with the player, expected 1")
            s.eventually(1000, s"a second IC gate from the remaining die and plates (working ${t.isWorking}, remaining ${t.workRemaining})")(!t.getStackInSlot(t.outputSlot).isEmpty)
            val second = s.slot(M+9)
            s.check((0 until 9).forall(i => s.slot(M+i).isEmpty), s"two gates should use up everything; the grid still holds ${(0 until 9).map(i => s.slot(M+i).getCount).mkString(",")}")
            s.check(isICGate(second) && ItemStack.areItemStackTagsEqual(first, second), "the second gate from the same die batch does not carry the same data as the first")
            s.close()
            if isICGate(first) && ICData.hasDesign(first) then madeGate = first.copy()
            if isICGate(second) && ICData.hasDesign(second) then madeGate2 = second.copy()
        },

        scenario("fabrication: the manufactured gate computes AND between three levers and a lamp") { s =>
            val first = andGate(s)
            val second = if !madeGate2.isEmpty then madeGate2.copy() else {
                s.note("no second gate from the packaging scenario; built it from the same die design without the table")
                gateFrom(andDies(s, 1))
            }
            val a = andTruthInWorld(s, first, s.at(-6, 0, 0))
            s.check(a == AndTable, s"the placed IC gate lights its lamp for lever combinations ${table(a)} (000..111), expected ${table(AndTable)}")
            s.screenshot("and-gate")
            val b = andTruthInWorld(s, second, s.at(6, 0, 0))
            s.check(b == AndTable, s"the second IC gate gives ${table(b)}, expected ${table(AndTable)}")
            s.check(a == b, s"two gates from the same die batch behave differently: ${table(a)} and ${table(b)}")
            s.ticks(6)
            val clientName = s.client { mc =>
                BlockMultipart.getPart(mc.world, s.at(-6, 0, 0), 0) match { case g:ICGatePart => g.getLogicIC.name; case other => s"no IC gate: $other" }
            }
            s.check(clientName == "AND3", s"the client's copy of the placed gate shows the design name '$clientName', expected 'AND3'")
        },

        scenario("fabrication: a screwdriver turns the gate and its output follows") { s =>
            val blueprint = buildDesign(s, spot(s), "INV")(drawInverter)
            s.must(ICData.canFabricate(blueprint), s"the inverter test design did not compile (tooltip ${tooltip(s, blueprint)}); this scenario needs it")
            val pos = s.at(0, 0, 0)
            placeGate(s, gateFrom(blueprint), pos)
            val lamps = EnumFacing.HORIZONTALS.toSeq.map { d => val end = arm(s, pos, d); s.vanillaLamp(end); d -> end }.toMap
            def lit = EnumFacing.HORIZONTALS.toSeq.filter(d => s.vanillaLampLit(lamps(d)))
            // With nothing on its input the inverter drives its single output pin, the design's right side.
            val start = pinDir(s, pos, 1)
            s.eventually(60, s"only the lamp on the output side $start to light (lit: ${lit.mkString(",")})")(lit == Seq(start))
            val rotation0 = s.sync(gatePart(s, pos).rotation)
            s.hold(new ItemStack(ProjectRedCore.itemScrewdriver))
            for turn <- 1 to 4 do {
                s.useFromAbove(pos)
                val rotation = s.sync(gatePart(s, pos).rotation)
                s.check(rotation == (rotation0+turn)%4, s"after $turn screwdriver clicks the gate's rotation is $rotation, expected ${(rotation0+turn)%4}")
                val out = pinDir(s, pos, 1)
                s.eventually(60, s"only the lamp on side $out to be lit after $turn screwdriver clicks (lit: ${lit.mkString(",")})")(lit == Seq(out))
            }
            s.check(pinDir(s, pos, 1) == start, s"four screwdriver clicks left the output facing ${pinDir(s, pos, 1)}, expected it back at $start")
            s.check(designName(gatePart(s, pos).getItem) == "INV", s"turning the gate changed its design to '${designName(gatePart(s, pos).getItem)}'")
        },

        scenario("fabrication: breaking a placed gate in survival returns the same gate") { s =>
            val gate = andGate(s)
            val pos = s.at(0, 0, 0)
            s.survival()
            placeGate(s, gate, pos)
            s.check(s.held.isEmpty, s"placing the only IC gate in survival left ${s.held} in hand")
            s.ticks(4)
            s.hold(ItemStack.EMPTY)
            s.check(s.breakFromAbove(pos), "breaking the IC gate reported failure")
            s.ticks(2)
            s.check(s.isAir(pos), "the IC gate's block space was not cleared")
            val dropped = s.drops.filter(isICGate)
            s.check(dropped.map(_.getCount).sum == 1, s"breaking one IC gate dropped ${s.drops}, expected exactly one IC gate")
            for drop <- dropped.headOption do {
                s.check(designName(drop) == "AND3", s"the dropped gate carries the design '${designName(drop)}', expected 'AND3'")
                s.check(ItemStack.areItemStackTagsEqual(drop, gate), "the dropped gate's data differs from the gate that was placed")
                s.check(ICData.hasDesign(drop) && difference(describe(ItemICBlueprint.loadTileMap(gate)), describe(ItemICBlueprint.loadTileMap(drop))) == "",
                    "the dropped gate's drawing differs from the gate that was placed")
                s.clearDrops()
                val rows = andTruthInWorld(s, drop, pos)
                s.check(rows == AndTable, s"the gate placed again after breaking gives ${table(rows)} for 000..111, expected ${table(AndTable)}")
            }
        },

        scenario("fabrication: an unpowered table makes no progress until it gets power") { s =>
            val blueprint = andBlueprint(s)
            val pos = s.at(0, 0, 0)
            val t = unpoweredTable[TilePlottingTable](s, 0, pos)
            s.open(pos)
            s.give(blueprint); s.give(blankMask())
            quickMove(s, _.getItem == itemICBlueprint)
            quickMove(s, _.getItem == itemBlankPhotomask)
            s.ticks(80)
            s.check(!t.isCharged, s"a table with no power source reports itself charged (charge ${t.cond.charge})")
            s.check(t.getStackInSlot(2).isEmpty, s"an unpowered Plotting Table produced ${t.getStackInSlot(2)}")
            s.check(!t.isWorking || t.workRemaining == t.workMax, s"an unpowered Plotting Table advanced to ${t.workRemaining} of ${t.workMax} ticks")
            s.check(t.getStackInSlot(1).getCount == 1, s"an unpowered Plotting Table used up its blank mask (${t.getStackInSlot(1)})")
            val flags = clientFlags(s, pos)
            s.check(!flags._1, "the client's unpowered Plotting Table shows itself as charged")
            s.close()
            // The natural move: set a generator down beside the waiting table.
            placeGenerator(s, pos.east())
            if !s.eventually(300, s"the table to charge once a fuelled Electrotine Generator is placed beside it (table charge ${t.cond.charge}, generator charge ${s.tile[TileElectrotineGenerator](pos.east()).cond.charge})")(t.isCharged) then {
                // Any block update next to the generator makes it look for neighbours; continue the scenario from there.
                s.set(pos.east().up(), net.minecraft.init.Blocks.STONE)
                s.eventually(700, s"the table to charge after a block update beside the generator (charge ${t.cond.charge})")(t.isCharged)
            }
            s.eventually(700, s"the print to finish once power arrived (remaining ${t.workRemaining} of ${t.workMax})")(t.getStackInSlot(2).getItem == itemPhotomaskSet)
        },

        scenario("fabrication: taking the blueprint out mid-print cancels it and a full output blocks the next") { s =>
            val blueprint = andBlueprint(s)
            val pos = s.at(0, 0, 0)
            val t = poweredTable[TilePlottingTable](s, 0, pos)
            s.open(pos)
            s.give(blueprint); s.give(blankMask())
            quickMove(s, _.getItem == itemICBlueprint)
            quickMove(s, _.getItem == itemBlankPhotomask)
            if !s.eventually(300, s"the print to be well under way (remaining ${t.workRemaining} of ${t.workMax})")(t.isWorking && t.workRemaining < 150) then
                s.fail("the Plotting Table never got going")
            s.shiftClick(M)
            s.check(s.count(itemICBlueprint) == 1, "shift-clicking the blueprint slot did not return the blueprint")
            s.check(!t.isWorking && t.workRemaining == 0, s"removing the blueprint mid-print left the table working (${t.isWorking}) with ${t.workRemaining} ticks remaining")
            s.check(s.slot(M+1).getCount == 1 && s.slot(M+2).isEmpty, s"a cancelled print left ${s.slot(M+1)} blank masks and ${s.slot(M+2)} in the output; expected the mask untouched and no output")
            s.ticks(10)
            val cancelledSeen = clientFlags(s, pos)
            s.check(!cancelledSeen._2, "the client's Plotting Table still shows itself working after the print was cancelled")
            quickMove(s, _.getItem == itemICBlueprint)
            val restart = s.sync { if t.isWorking then t.workRemaining else -1 }
            val restarted = if restart >= 0 then restart else { s.ticks(2); s.sync(t.workRemaining) }
            s.check(restarted >= 190, s"putting the blueprint back resumed at $restarted of 200 ticks remaining; a cancelled print must start over")
            s.eventually(600, "the restarted print to finish")(!t.getStackInSlot(2).isEmpty)
            // Output still occupied: a fresh blank mask must wait.
            s.give(blankMask())
            quickMove(s, _.getItem == itemBlankPhotomask)
            s.ticks(30)
            s.check(!t.isWorking, "the Plotting Table started another print while the output slot was full")
            s.check(s.slot(M+1).getCount == 1 && s.slot(M+2).getCount == 1, s"with a full output the table holds ${s.slot(M+1)} masks and ${s.slot(M+2)} output; expected 1 and 1")
            s.shiftClick(M+2)
            s.eventually(40, "the next print to start once the output was emptied")(t.isWorking)
            s.close()
        },

        scenario("fabrication: uncompiled, failed and blank blueprints are rejected by the plotting table") { s =>
            val good = andBlueprint(s)
            val uncompiled = buildDesign(s, spot(s), "AND3", compile = false)(drawAnd)
            val failed = buildDesign(s, spot(s), "NOOUT")(drawNoOutputs)
            s.check(ICData.hasDesign(uncompiled) && !ModernBlueprint.isBuilt(uncompiled), "a blueprint taken off before compiling is marked as compiled")
            s.check(ICData.hasDesign(failed) && ICData.getErrorCount(failed) > 0, s"a design without outputs compiled with ${ICData.getErrorCount(failed)} errors on its blueprint, expected at least 1")
            val failedLines = tooltip(s, failed)
            val errors = ICData.getErrorCount(failed)
            val errorText = "<!> " + translated(s, "projectred_fabrication.f.unit.errors", Int.box(errors))
            s.check(failedLines.exists(_.contains(errorText)), s"the tooltip of a blueprint whose compile failed is $failedLines; expected a line saying '$errorText'")
            val goodLines = tooltip(s, good); val uncompiledLines = tooltip(s, uncompiled)
            s.check(goodLines != uncompiledLines,
                s"a compiled and an uncompiled blueprint of the same design show the same tooltip $uncompiledLines; nothing tells the player it still needs compiling")
            val warning = notCompiledLine(s)
            s.check(uncompiledLines.contains(warning) && failedLines.contains(warning) && !goodLines.contains(warning),
                s"only blueprints without a successful compile should carry the line '$warning': uncompiled $uncompiledLines, failed $failedLines, compiled $goodLines")

            val pos = s.at(0, 0, 0)
            val t = unpoweredTable[TilePlottingTable](s, 0, pos)
            s.open(pos)
            s.give(blankMask())
            quickMove(s, _.getItem == itemBlankPhotomask)
            for (label, stack) <- Seq("an uncompiled blueprint" -> uncompiled, "a blueprint whose compile failed" -> failed, "a blank blueprint" -> blankBlueprint) do {
                s.give(stack)
                quickMove(s, _.getItem == itemICBlueprint)
                s.check(s.slot(M).getItem == itemICBlueprint, s"$label could not be put into the blueprint slot")
                s.ticks(12)
                s.check(!t.isWorking, s"the Plotting Table started printing from $label")
                s.check(!ICData.canFabricate(stack), s"$label counts as fabricable")
                s.shiftClick(M)
                s.clearInventory()
            }
            s.give(good)
            quickMove(s, _.getItem == itemICBlueprint)
            s.eventually(20, "the Plotting Table to accept the compiled blueprint after refusing the others")(t.isWorking)
            s.check(s.slot(M+1).getCount == 1, s"the refused blueprints cost blank masks: ${s.slot(M+1)} left of 1")
            s.close()
        },

        scenario("fabrication: a table with a missing ingredient never starts") { s =>
            val blueprint = andBlueprint(s); val mask = andMask(s); val dies = andDies(s, 1)
            val plotting = unpoweredTable[TilePlottingTable](s, 0, s.at(-4, 0, 0))
            val lithography = unpoweredTable[TileLithographyTable](s, 1, s.at(0, 0, 0))
            val packaging = unpoweredTable[TilePackagingTable](s, 2, s.at(4, 0, 0))
            def attempt(table:TFabricationPowered, what:String, items:ItemStack*):Unit = {
                s.open(table.getPos)
                for item <- items do { s.give(item); quickMove(s, same(item)) }
                s.ticks(12)
                s.check(!table.isWorking, s"$what started working")
                for i <- s.machineSlots do if !s.slot(i).isEmpty then s.shiftClick(i)
                s.close()
                s.clearInventory()
            }
            attempt(plotting, "a Plotting Table with a blueprint but no blank mask", blueprint)
            attempt(plotting, "a Plotting Table with a blank mask but no blueprint", blankMask())
            attempt(lithography, "a Lithography Table with a photomask set but no wafer", mask)
            attempt(lithography, "a Lithography Table with a wafer but no photomask set", wafer())
            attempt(packaging, "a Packaging Table with a die but no plates", dies)
            s.open(packaging.getPos)
            s.give(PartDefs.PLATE.makeStack(4)); s.give(PartDefs.CONDUCTIVEPLATE.makeStack(4))
            deal(s, isPart(PartDefs.PLATE), packaging.cornerSlots.toSeq.map(M+_), 1)
            deal(s, isPart(PartDefs.CONDUCTIVEPLATE), packaging.sideSlots.toSeq.map(M+_), 1)
            s.ticks(12)
            s.check(!packaging.isWorking, "a Packaging Table with every plate but no die started working")
            s.check((packaging.getProblematicSlotMask & (1 << packaging.dieSlot)) != 0, f"the table flags slots 0x${packaging.getProblematicSlotMask}%X; expected the empty die slot to be flagged")
            s.close()
        },

        scenario("fabrication: shift-click sends each item only to its own slot") { s =>
            val blueprint = andBlueprint(s); val mask = andMask(s); val dies = andDies(s, 1)
            val invalidDie = new ItemStack(itemInvalidDie)
            val plate = PartDefs.PLATE.makeStack; val conductive = PartDefs.CONDUCTIVEPLATE.makeStack
            def route(what:String, stack:ItemStack, expected:Option[Int]):Unit = {
                s.give(stack)
                quickMove(s, same(stack))
                val landed = s.machineSlots.filter(i => same(stack)(s.slot(i)))
                expected match {
                    case Some(slot) => s.check(landed == Seq(slot), s"shift-clicking ${stack.getDisplayName} into $what put it in machine slots ${landed.map(_-M).mkString("[", ",", "]")}, expected slot ${slot-M}")
                    case None => s.check(landed.isEmpty && s.count(same(stack)) == stack.getCount,
                        s"shift-clicking ${stack.getDisplayName} into $what put it in machine slots ${landed.map(_-M).mkString("[", ",", "]")}; it must stay with the player")
                }
                for i <- landed do s.shiftClick(i)
                s.check(s.count(same(stack)) == stack.getCount, s"${stack.getDisplayName} did not come back out of $what by shift-click")
                s.clearInventory()
            }
            def refusesOutput(what:String, slot:Int, stack:ItemStack):Unit = {
                s.give(stack)
                val source = s.playerSlot(same(stack))
                s.click(source); s.click(slot)
                s.check(s.slot(slot).isEmpty && same(stack)(s.cursor), s"$what accepted ${stack.getDisplayName} placed by hand into its output slot")
                if s.slot(slot).isEmpty then s.click(source) else s.click(slot)
                s.clearInventory()
            }
            unpoweredTable[TilePlottingTable](s, 0, s.at(-4, 0, 0))
            unpoweredTable[TileLithographyTable](s, 1, s.at(0, 0, 0))
            unpoweredTable[TilePackagingTable](s, 2, s.at(4, 0, 0))

            s.open(s.at(-4, 0, 0))
            route("the Plotting Table", blueprint, Some(M))
            route("the Plotting Table", blankMask(), Some(M+1))
            for other <- Seq(mask, wafer(), dies, invalidDie, plate) do route("the Plotting Table", other, None)
            refusesOutput("the Plotting Table", M+2, mask)
            s.close()

            s.open(s.at(0, 0, 0))
            route("the Lithography Table", mask, Some(M))
            route("the Lithography Table", wafer(), Some(M+1))
            for other <- Seq(blueprint, blankMask(), dies, invalidDie, plate) do route("the Lithography Table", other, None)
            refusesOutput("the Lithography Table", M+2, dies)
            refusesOutput("the Lithography Table", M+3, invalidDie)
            s.close()

            s.open(s.at(4, 0, 0))
            route("the Packaging Table", dies, Some(M+4))
            // As in 1.21.1, plates are laid out by hand; a shift-click only moves them around the player's inventory.
            for other <- Seq(plate, conductive, blueprint, mask, invalidDie, wafer()) do route("the Packaging Table", other, None)
            refusesOutput("the Packaging Table", M+9, andGate(s))
            s.close()
        },

        scenario("fabrication: a print in progress survives the table being saved and reloaded") { s =>
            val blueprint = andBlueprint(s)
            val pos = s.at(0, 0, 0)
            val t = poweredTable[TilePlottingTable](s, 0, pos)
            s.open(pos)
            s.give(blueprint); s.give(blankMask())
            quickMove(s, _.getItem == itemICBlueprint)
            quickMove(s, _.getItem == itemBlankPhotomask)
            s.close()
            if !s.eventually(300, s"the print to be well under way (remaining ${t.workRemaining} of ${t.workMax})")(t.isWorking && t.workRemaining < 150) then
                s.fail("the Plotting Table never got going")
            val before = s.sync { val remaining = t.workRemaining; reloadTile(s, pos); remaining }
            val loaded = s.tile[TilePlottingTable](pos)
            s.check(loaded ne t, "the table was not replaced by a reloaded one; the test did not exercise save and load")
            val after = s.sync(loaded.workRemaining)
            s.check(loaded.isWorking && after <= before && after >= before-5, s"the reloaded table has $after ticks remaining (working ${loaded.isWorking}); it was at $before before saving")
            s.check(loaded.getStackInSlot(0).getItem == itemICBlueprint && loaded.getStackInSlot(1).getCount == 1,
                s"the reloaded table holds ${loaded.getStackInSlot(0)} and ${loaded.getStackInSlot(1)}, expected the blueprint and 1 blank mask")
            s.check(designName(loaded.getStackInSlot(0)) == "AND3", s"the blueprint in the reloaded table carries '${designName(loaded.getStackInSlot(0))}', expected 'AND3'")
            s.eventually(700, s"the reloaded table to finish its print (remaining ${loaded.workRemaining}, charge ${loaded.cond.charge})")(loaded.getStackInSlot(2).getItem == itemPhotomaskSet)
        },

        scenario("fabrication: the client sees each table charged and working, and each has its screen") { s =>
            val blueprint = andBlueprint(s); val mask = andMask(s); val dies = andDies(s, 1)
            val hub = s.at(0, 0, 0)
            val tables = Seq(
                ("Plotting Table", 0, hub.west(), PlottingScreen),
                ("Lithography Table", 1, hub.east(), LithographyScreen),
                ("Packaging Table", 2, hub.north(), PackagingScreen))
            placeGenerator(s, hub, fuelled = false)
            for (_, meta, pos, _) <- tables do placeBlock(s, tableItem(meta), pos)
            for (label, _, pos, _) <- tables do {
                val before = clientFlags(s, pos)
                s.check(before == (false, false), s"the client's $label reports (charged, working) = $before before there is any power, expected (false, false)")
            }
            fuelGenerator(s, hub)
            for (_, _, pos, _) <- tables do awaitCharged(s, s.tile[TileEntity](pos).asInstanceOf[TFabricationPowered], 1200)
            for (label, _, pos, _) <- tables do {
                val charged = clientEventually(s, 40)(clientFlags(s, pos)._1)
                s.check(charged, s"the client's $label does not show itself charged although the server's is")
                val idle = clientFlags(s, pos)
                s.check(!idle._2, s"the client's idle $label shows itself working")
            }
            // Ingredients are put straight into the slots here; the container route has its own scenarios.
            s.sync {
                val plotting = s.tile[TilePlottingTable](hub.west())
                plotting.setInventorySlotContents(0, blueprint); plotting.setInventorySlotContents(1, blankMask())
                val lithography = s.tile[TileLithographyTable](hub.east())
                lithography.setInventorySlotContents(0, mask); lithography.setInventorySlotContents(1, wafer())
                val packaging = s.tile[TilePackagingTable](hub.north())
                packaging.setInventorySlotContents(packaging.dieSlot, dies)
                for slot <- packaging.cornerSlots do packaging.setInventorySlotContents(slot, PartDefs.PLATE.makeStack)
                for slot <- packaging.sideSlots do packaging.setInventorySlotContents(slot, PartDefs.CONDUCTIVEPLATE.makeStack)
            }
            for (label, _, pos, _) <- tables do {
                val table = s.tile[TileEntity](pos).asInstanceOf[TFabricationPowered]
                s.eventually(40, s"the $label to start working with all ingredients present")(table.isWorking)
                val working = clientEventually(s, 40)(clientFlags(s, pos)._2)
                s.check(working, s"the client's $label does not show itself working although the server's is")
            }
            s.screenshot("tables-working")
            for (label, _, pos, expected) <- tables do {
                s.open(pos)
                s.ticks(3)
                val screen = s.clientScreen
                s.check(screen == expected, s"opening the $label shows '$screen' on the client, expected $expected")
                s.close()
                s.ticks(2)
                val closedScreen = s.clientScreen
                s.check(closedScreen == "", s"the $label screen stayed open after closing: '$closedScreen'")
            }
        },

        scenario("fabrication: a design using every component survives blueprint, workbench and save round trips") { s =>
            val pos = s.at(0, 0, 0)
            placeBench(s, pos)
            insertBlueprint(s, pos, blankBlueprint)
            openBench(s, pos)
            val t = bench(s, pos)
            // Working core: OR gate fed from the east (redstone) and south (analog), output north; bundled pin west.
            val gates = Seq(TileEditorOpDefs.ORGate, TileEditorOpDefs.NORGate, TileEditorOpDefs.NOTGate, TileEditorOpDefs.ANDGate, TileEditorOpDefs.NANDGate,
                TileEditorOpDefs.XORGate, TileEditorOpDefs.XNORGate, TileEditorOpDefs.BufferGate, TileEditorOpDefs.MultiplexerGate, TileEditorOpDefs.PulseFormerGate,
                TileEditorOpDefs.RepeaterGate, TileEditorOpDefs.RandomizerGate, TileEditorOpDefs.SRLatchGate, TileEditorOpDefs.ToggleLatchGate,
                TileEditorOpDefs.TransparentLatchGate, TileEditorOpDefs.TimerGate, TileEditorOpDefs.SequencerGate, TileEditorOpDefs.CounterGate,
                TileEditorOpDefs.StateCellGate, TileEditorOpDefs.SynchronizerGate)
            val looseWires = Seq(TileEditorOpDefs.WhiteInsulatedWire, TileEditorOpDefs.RedInsulatedWire, TileEditorOpDefs.BlackInsulatedWire,
                TileEditorOpDefs.NeutralBundledCable, TileEditorOpDefs.WhiteBundledCable)
            // Free-standing spots two tiles apart, clear of the core's wires, so nothing connects by accident.
            val spots = for y <- Seq(2, 4, 6, 10, 12, 14); x <- Seq(2, 4, 6, 10, 12, 14) yield Point(x, y)
            val expectedTiles = 4+1+(6+6+7)+3+gates.size+looseWires.size
            onClientBench(s, pos) { c =>
                c.sendGatePlacement(0, TileEditorOpDefs.SimpleIO.getID, North, 0)
                c.sendGatePlacement(0, TileEditorOpDefs.SimpleIO.getID, East, 1)
                c.sendGatePlacement(0, TileEditorOpDefs.AnalogIO.getID, South, 2)
                c.sendGatePlacement(0, TileEditorOpDefs.BundledIO.getID, West, 3)
                c.sendGatePlacement(0, TileEditorOpDefs.ORGate.getID, Centre, 0)
                c.sendWirePath(0, TileEditorOpDefs.AlloyWire.getID, rowX(9, 14) ++ colY(9, 14) ++ colY(1, 7))
                c.sendWirePath(0, TileEditorOpDefs.NeutralBundledCable.getID, rowX(1, 3))
                for (gate, i) <- gates.zipWithIndex do c.sendGatePlacement(0, gate.getID, spots(i), i%4)
                for (wire, i) <- looseWires.zipWithIndex do c.sendWirePath(0, wire.getID, Seq(spots(gates.size+i)))
            }
            def count = t.editor.rootTileMapContainer.tileCount
            s.eventually(80, s"the server to hold all $expectedTiles tiles the editor placed (has $count)")(count == expectedTiles)
            val placedKinds = s.sync(t.editor.rootTileMapContainer.tiles.values.collect { case g:GateICTile => g.subID }.toSet)
            val missing = gates.map(_.getOp).collect { case g:OpGateCommons if !placedKinds(g.meta) => ICGateDefinition(g.meta).name }
            s.check(missing.isEmpty, s"the editor's place action was ignored for: ${missing.mkString(", ")}")
            onClientBench(s, pos)(_.sendZoneClick(0, North, 1, true))
            def topShape = t.editor.getTile(North) match { case g:GateICTile => g.shape; case _ => -1 }
            s.eventually(60, s"the top IO pin to become an output (shape $topShape, expected 1)")(topShape == 1)
            onClientBench(s, pos) { c => c.editor.tileMapContainer.name = "Everything"; c.sendICNameToServer() }
            s.eventually(40, "the design to be renamed")(t.editor.name == "Everything")
            s.screenshot("everything")
            s.close()

            // Gate settings as their dialogs would leave them.
            val configured = s.sync {
                var n = 0
                t.editor.rootTileMapContainer.tiles.values.foreach {
                    case seq:SequentialGateICTile => seq.getLogic[AnyRef] match {
                        case c:Counter => c.max = 7; c.incr = 2; c.decr = 3; n += 1
                        case timer:Timer => timer.pointer_max = 64; n += 1
                        case _ =>
                    }
                    case _ =>
                }
                t.editor.markSchematicChanged()
                n
            }
            s.check(configured == 2, s"found $configured of the timer and counter to configure, expected 2")
            val state1 = compileBench(s, pos)
            s.check(state1 == 3, s"the design with every component did not compile: state $state1 (3 = compiled), problems: ${s.sync(problems(t))}")
            val truth1 = if state1 == 3 then benchTruth(s, pos, Seq(1), 0) else Seq.empty
            if state1 == 3 then s.check(truth1 == Seq(0, 1), s"the OR core gives output ${truth1.mkString} for east input 0 and 1, expected 01")

            // A second layer. The editor has no control to add one, so the drawing is extended directly.
            s.note("the editor offers no way to add a layer; the second layer of the round-trip design was added server-side")
            s.sync {
                t.editor.rootTileMapContainer.maxLayer = 1
                putWires(t, TileEditorOpDefs.AlloyWire, Seq(Point(4, 4), Point(5, 4)), layer = 1)
            }
            val state2 = compileBench(s, pos)
            if state1 == 3 && state2 != 3 then s.note(s"adding a second layer made the design fail to compile (state $state2, problems: ${s.sync(problems(t))})")
            val truth2 = if state2 == 3 then benchTruth(s, pos, Seq(1), 0) else Seq.empty

            val drawn = s.sync(describe(t.editor.rootTileMapContainer))
            s.check(drawn.size == expectedTiles+2 && drawn.keys.exists(_._1 == 1), s"the drawing has ${drawn.size} tiles on layers ${drawn.keys.map(_._1).toSeq.distinct.sorted.mkString(",")}, expected ${expectedTiles+2} on layers 0,1")
            s.check(drawn.values.exists(_.contains("max 7 inc 2 dec 3")) && drawn.values.exists(v => v.startsWith("Timer") && v.contains("period 64")),
                "the counter and timer settings are not in the drawing before the round trip")

            // Workbench -> blueprint item.
            val blueprint = takeBlueprint(s, pos)
            s.must(ICData.hasDesign(blueprint), s"the workbench returned $blueprint without a design")
            s.check(ItemICBlueprint.getICName(blueprint) == "Everything", s"the blueprint is named '${ItemICBlueprint.getICName(blueprint)}', expected 'Everything'")
            val onItem = s.sync(describe(ItemICBlueprint.loadTileMap(blueprint)))
            s.check(difference(drawn, onItem) == "", s"saving to the blueprint changed the design: ${difference(drawn, onItem)}")
            if state2 == 3 then s.check(ICData.canFabricate(blueprint), "the blueprint of the compiled design cannot be fabricated")
            // The item as it is written to a save file and read back.
            val reread = new ItemStack(blueprint.writeToNBT(new NBTTagCompound))
            s.check(difference(drawn, s.sync(describe(ItemICBlueprint.loadTileMap(reread)))) == "",
                s"writing the blueprint item to NBT and back changed the design: ${difference(drawn, s.sync(describe(ItemICBlueprint.loadTileMap(reread))))}")

            // Blueprint item -> workbench.
            insertBlueprint(s, pos, reread)
            val reloaded = s.sync(describe(t.editor.rootTileMapContainer))
            s.check(difference(drawn, reloaded) == "", s"loading the blueprint into the workbench changed the design: ${difference(drawn, reloaded)}")
            s.check(t.editor.name == "Everything", s"the reloaded design is named '${t.editor.name}', expected 'Everything'")
            val state3 = compileBench(s, pos)
            s.check(state3 == state2, s"the reloaded design ends in compile state $state3, the original ended in $state2 (problems: ${s.sync(problems(t))})")
            if state2 == 3 && state3 == 3 then {
                val truth3 = benchTruth(s, pos, Seq(1), 0)
                s.check(truth3 == truth2, s"the reloaded design simulates ${truth3.mkString} for east input 0 and 1, the original gave ${truth2.mkString}")
            }

            // Workbench tile -> NBT -> workbench tile.
            reloadTile(s, pos)
            val fresh = bench(s, pos)
            s.check(fresh ne t, "the workbench was not replaced by a reloaded one; the test did not exercise save and load")
            s.check(fresh.hasBP, "the reloaded workbench lost its blueprint")
            val afterSave = s.sync(describe(fresh.editor.rootTileMapContainer))
            s.check(difference(drawn, afterSave) == "", s"saving and loading the workbench changed the design: ${difference(drawn, afterSave)}")
            s.check(fresh.editor.name == "Everything", s"the design is named '${fresh.editor.name}' after save and load, expected 'Everything'")
            s.ticks(5)
            if state3 == 3 then {
                s.check(fresh.controller.state == 3, s"the workbench is in compile state ${fresh.controller.state} after save and load; it was compiled (3) before")
                if s.sync(fresh.controller.state == 3) then {
                    val truth4 = benchTruth(s, pos, Seq(1), 0)
                    s.check(truth4 == truth2, s"after save and load the design simulates ${truth4.mkString} for east input 0 and 1, before it gave ${truth2.mkString}")
                }
            }
        },

        scenario("fabrication: breaking a workbench in survival drops it and its blueprint with the design") { s =>
            val blueprint = andBlueprint(s)
            val drawn = describe(ItemICBlueprint.loadTileMap(blueprint))
            val pos = s.at(0, 0, 0)
            s.survival()
            placeBlock(s, workbenchItem, pos)
            insertBlueprint(s, pos, blueprint)
            s.ticks(10)
            s.hold(new ItemStack(Items.DIAMOND_PICKAXE))
            s.check(s.break(pos), "breaking the IC Workbench with a pickaxe reported failure")
            s.ticks(2)
            s.check(s.isAir(pos), "the IC Workbench block was not removed")
            s.check(s.dropCount(workbenchItem.getItem) == 1, s"breaking the workbench dropped ${s.drops}, expected one workbench")
            val blueprints = s.drops.filter(_.getItem == itemICBlueprint)
            s.check(blueprints.size == 1, s"breaking a workbench holding a blueprint dropped ${blueprints.size} blueprints (${s.drops}), expected 1")
            for drop <- blueprints.headOption do {
                s.check(designName(drop) == "AND3", s"the dropped blueprint carries '${designName(drop)}', expected 'AND3'")
                s.check(ICData.hasDesign(drop) && difference(drawn, describe(ItemICBlueprint.loadTileMap(drop))) == "",
                    s"the dropped blueprint's design differs from the one put on the workbench: ${if ICData.hasDesign(drop) then difference(drawn, describe(ItemICBlueprint.loadTileMap(drop))) else "no design"}")
            }
        },

        scenario("fabrication: item names resolve and legacy chips and recovery archives work") { s =>
            val blueprint = andBlueprint(s)
            val named = Seq(workbenchItem, tableItem(0), tableItem(1), tableItem(2), blankBlueprint, blankMask(), new ItemStack(itemPhotomaskSet), wafer(),
                new ItemStack(itemValidDie), new ItemStack(itemInvalidDie), new ItemStack(itemICChip, 1, 0), new ItemStack(itemICChip, 1, 1),
                new ItemStack(itemICChip, 1, 2), GateDefinition.ICGate.makeStack)
            for stack <- named do {
                val name = displayName(s, stack)
                s.check(name.nonEmpty && !name.contains("projectred") && !name.endsWith(".name"),
                    s"${stack.getItem.getRegistryName} meta ${stack.getItemDamage} shows the untranslated name '$name'")
            }
            val blankGateLines = tooltip(s, GateDefinition.ICGate.makeStack)
            s.check(blankGateLines.nonEmpty, "an IC gate without a design has an empty tooltip; nothing tells the player it is unusable")

            // A creative-mode chip holding a design turns into a blueprint in the player's hands; it grants nothing else.
            val creativeChip = new ItemStack(itemICChip, 1, 1)
            ICData.copyDesign(blueprint, creativeChip)
            s.give(creativeChip)
            s.give(new ItemStack(itemICChip, 1, 0))
            s.eventually(120, s"the legacy chips in the inventory to be converted (chips left: ${s.count(itemICChip)})")(s.count(itemICChip) == 0)
            s.check(s.count(itemICBlueprint) == 1, s"a creative chip with a design became ${s.count(itemICBlueprint)} blueprints, expected 1")
            s.check(s.count(itemValidDie) == 0 && s.count(isICGate) == 0, s"converting a creative chip handed out ${s.count(itemValidDie)} dies and ${s.count(isICGate)} gates; it must not grant free products")
            s.check(s.count(itemRoughSiliconWafer) == 1, s"a blank legacy chip became ${s.count(itemRoughSiliconWafer)} rough wafers, expected 1")
            val converted = s.sync((0 until s.player.inventory.getSizeInventory).map(s.player.inventory.getStackInSlot).find(_.getItem == itemICBlueprint).map(_.copy()))
            for stack <- converted do s.check(designName(stack) == "AND3", s"the blueprint converted from the chip carries '${designName(stack)}', expected 'AND3'")
            s.clearInventory()

            // Recovery archive: right-click hands back the stored stacks once.
            val stored = new NBTTagList
            for (stack, slot) <- Seq(new ItemStack(Items.REDSTONE, 5), blankMask(3)).zipWithIndex do {
                val entry = stack.writeToNBT(new NBTTagCompound)
                entry.setByte("Slot", slot.toByte)
                stored.appendTag(entry)
            }
            val archive = LegacySaveMigration.recoveryItem(new NBTTagCompound, stored)
            s.must(archive.getItem == itemICChip && archive.getItemDamage == 2, s"the recovery archive item is $archive, expected the IC chip item with meta 2")
            val archiveLines = tooltip(s, archive)
            s.check(archiveLines.exists(_.contains("2")), s"the recovery archive tooltip is $archiveLines, expected it to mention its 2 stored stacks")
            s.hold(archive)
            s.useInAir()
            s.check(s.count(Items.REDSTONE) == 5 && s.count(itemBlankPhotomask) == 3,
                s"using the recovery archive gave ${s.count(Items.REDSTONE)} redstone and ${s.count(itemBlankPhotomask)} blank masks, expected 5 and 3")
            s.check(s.held.getItem == itemICChip && s.held.getItemDamage == 2, s"the archive turned into ${s.held} after use; it should stay as a record")
            s.useInAir()
            s.check(s.count(Items.REDSTONE) == 5 && s.count(itemBlankPhotomask) == 3,
                s"using the emptied archive again gave ${s.count(Items.REDSTONE)} redstone and ${s.count(itemBlankPhotomask)} blank masks in total; contents were duplicated")
        },

        scenario("fabrication: a blank IC gate from the creative tab can be placed without breaking the save") { s =>
            val blank = GateDefinition.ICGate.makeStack
            val listed = s.client { _ =>
                val list = net.minecraft.util.NonNullList.create[ItemStack]()
                ProjectRedIntegration.itemPartGate.getSubItems(net.minecraft.creativetab.CreativeTabs.SEARCH, list)
                list.asScala.exists(isICGate)
            }
            if !listed then s.note("the blank IC gate is not listed in the creative inventory; it was handed to the player directly")
            val pos = s.at(0, 0, 0)
            val result = s.place(blank, pos.down(), EnumFacing.UP)
            val placed = s.sync(BlockMultipart.getPart(s.world, pos, 0).isInstanceOf[ICGatePart])
            if !placed then s.note(s"a blank IC gate cannot be placed (result $result); nothing to save")
            else {
                s.ticks(4)
                // What the chunk save does with the block the gate sits in.
                s.check({ s.world.getTileEntity(pos).writeToNBT(new NBTTagCompound); true },
                    s"saving the block holding a blank IC gate${if listed then " (taken from the creative inventory)" else ""} fails; the gate and every part sharing its block are lost on the next world save")
                s.check({ gatePart(s, pos).getItem; true }, "picking or breaking a blank IC gate fails")
                s.air(pos)
            }
        },

        scenario("fabrication: wafers and compile problems describe themselves") { s =>
            val waferLines = tooltip(s, wafer())
            val sizeLine = translated(s, "projectred_fabrication.tooltip.size") + ": 4096nm x 4096nm"
            val defectPrefix = translated(s, "projectred_fabrication.tooltip.defect_chance") + ": "
            s.check(waferLines.contains(sizeLine) && waferLines.exists(l => l.startsWith(defectPrefix) && l.endsWith("% / nm^2")),
                s"the Rough Silicon Wafer tooltip is $waferLines, expected '$sizeLine' and a defect chance per nm^2")

            val pos = s.at(0, 0, 0)
            placeBench(s, pos)
            insertBlueprint(s, pos, blankBlueprint)
            openBench(s, pos)
            s.sync(drawNoOutputs(bench(s, pos)))
            val failedState = compileBench(s, pos)
            s.check(failedState == 4, s"a design without outputs compiled (problems ${problems(bench(s, pos))})")
            s.ticks(10)
            val (titles, lines) = onClientBench(s, pos) { c =>
                val list = c.controller.compilerLog.getProblems.asScala.toSeq
                val tip = new java.util.ArrayList[String]
                list.foreach(_.buildToolTip(tip))
                (list.map(p => net.minecraft.util.text.TextFormatting.getTextWithoutFormattingCodes(p.getName)), tip.asScala.toSeq.map(net.minecraft.util.text.TextFormatting.getTextWithoutFormattingCodes))
            }
            val title = translated(s, "projectred_fabrication.problems.no_outputs.title")
            val desc = translated(s, "projectred_fabrication.problems.no_outputs.desc")
            s.check(titles.contains(title), s"the client's compile problems are $titles, expected '$title'")
            s.check(lines.contains(desc), s"the compile problem descriptions are $lines, expected '$desc'")
            s.close()
        },

        scenario("fabrication: the compile tab shows the circuit with its compile stack and tree") { s =>
            val pos = s.at(0, 0, 0)
            placeBench(s, pos)
            insertBlueprint(s, pos, blankBlueprint)
            s.sync(drawAnd(bench(s, pos)))
            val builtState = compileBench(s, pos)
            s.check(builtState == 3, s"the AND design did not compile (problems ${problems(bench(s, pos))})")
            openBench(s, pos)
            val opened = s.client { mc => mc.currentScreen match {
                case g:GuiICWorkbench => g.selectTab(2); g.compileSubTab = 1; true
                case _ => false
            }}
            s.must(opened, s"the workbench editor did not open (screen ${s.clientScreen})")
            s.ticks(5)
            val (compileShown, editShown, stack, roots, rootTip) = s.client { mc =>
                val g = mc.currentScreen.asInstanceOf[GuiICWorkbench]
                val log = g.tile.controller.compilerLog
                val firstRoot = log.getRootNodes.asScala.headOption
                (g.compileView.navigationEnabled, g.pref.navigationEnabled, log.getCurrentStack.size, log.getRootNodes.size,
                    firstRoot.map(CompileTreeText.tooltip).getOrElse(Seq.empty).map(net.minecraft.util.text.TextFormatting.getTextWithoutFormattingCodes))
            }
            s.check(compileShown && !editShown, s"after choosing the Compile tab the compile view is ${if compileShown then "shown" else "hidden"} and the editor ${if editShown then "still active" else "hidden"}")
            s.check(stack > 0 && roots > 0, s"the client's compile log has a stack of $stack nodes and $roots root steps after compiling; the Stack and Tree tabs would be empty")
            s.check(rootTip.size >= 2 && !rootTip(1).startsWith("projectred_fabrication."), s"the first compile step's tooltip is $rootTip, expected its title and a translated description")
            s.close()
        }
    )
}
