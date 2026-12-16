package mrtjp.projectred.verification.gameplay

import codechicken.microblock.{BlockMicroMaterial, FaceMicroFactory, HollowMicroFactory, MicroMaterialRegistry}
import codechicken.multipart.{BlockMultipart, TMultiPart, TileMultipart}
import mrtjp.projectred.{ProjectRedExpansion, ProjectRedExploration, ProjectRedFabrication, ProjectRedIllumination}
import mrtjp.projectred.core.IRedwirePart
import mrtjp.projectred.exploration.{DecorativeStoneDefs, OreDefs}
import mrtjp.projectred.integration.GateDefinition as G
import mrtjp.projectred.transmission.{IBundledCablePart, WireDef}
import mrtjp.projectred.transportation.PipeDefs
import net.minecraft.block.Block
import net.minecraft.block.state.IBlockState
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.IInventory
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.{EnumActionResult, EnumFacing, ResourceLocation}
import net.minecraft.util.math.{BlockPos, Vec3d}
import net.minecraftforge.common.ForgeHooks
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.items.CapabilityItemHandler.ITEM_HANDLER_CAPABILITY
import scala.jdk.CollectionConverters.*

/**
  * ProjectRed next to the other mods of a large pack, used the way players mix them: OpenComputers
  * driving bundled cables, other mods' wrenches, The One Probe, Carry On, Forge Microblocks covers,
  * pipes inserting through item handlers, and vanilla pistons and explosions.
  *
  * Scenarios whose mod is missing note that and pass.
  */
object CompatScenarios extends ScenarioSuite {
    private def X = ProjectRedExploration
    private def E = ProjectRedExpansion
    private def F = ProjectRedFabrication

    private def byId(id:String):Option[Item] =
        Option(ForgeRegistries.ITEMS.getValue(new ResourceLocation(id))).filter(_ != Items.AIR)
    private def blockById(id:String):Option[Block] =
        Option(ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id))).filter(_ != Blocks.AIR)
    private def describe(stacks:Seq[ItemStack]):String =
        if stacks.isEmpty then "nothing" else stacks.map(st => s"${st.getCount}x${st.getItem.getRegistryName}@${st.getItemDamage}").mkString("[", ", ", "]")
    private def cause(t:Throwable):Throwable = t match {
        case e:java.lang.reflect.InvocationTargetException if e.getCause != null => cause(e.getCause)
        case e => e
    }
    private def trace(t:Throwable):String = {
        val c = cause(t)
        val frames = c.getStackTrace.take(6).map(f => s"${f.getClassName.split('.').last}.${f.getMethodName}:${f.getLineNumber}").mkString(" < ")
        s"$c at $frames"
    }
    private def invoke(target:AnyRef, name:String, args:AnyRef*):AnyRef = {
        val method = target.getClass.getMethods.find(m => m.getName == name && m.getParameterCount == args.size)
            .getOrElse(throw new NoSuchMethodException(s"${target.getClass.getName}.$name/${args.size}"))
        method.invoke(target, args*)
    }

    private def floorPart(s:Scene, pos:BlockPos):TMultiPart = s.sync(BlockMultipart.getPart(s.world, pos, 0))
    private def redSignal(s:Scene, pos:BlockPos):Int = s.sync {
        floorPart(s, pos) match {
            case w:IRedwirePart => w.getRedwireSignal(0)
            case other => s.fail(s"no wire on the floor at ${s.rel(pos)}: $other")
        }
    }
    private def bundledSignal(s:Scene, pos:BlockPos, colour:Int):Int = s.sync {
        floorPart(s, pos) match {
            case c:IBundledCablePart => c.getBundledSignal.apply(colour)&0xFF
            case other => s.fail(s"no bundled cable on the floor at ${s.rel(pos)}: $other")
        }
    }
    private def lay(s:Scene, stack:ItemStack, positions:BlockPos*):Unit =
        for pos <- positions do {
            val result = s.place(stack, pos.down(), EnumFacing.UP)
            s.check(result == EnumActionResult.SUCCESS, s"could not place ${stack.getDisplayName} at ${s.rel(pos)} ($result)")
        }

    /** Every item stack a tile holds, read through its unsided item handler or its inventory. */
    private def contents(s:Scene, pos:BlockPos):Seq[ItemStack] = s.sync {
        s.world.getTileEntity(pos) match {
            case null => Nil
            case inv:IInventory => (0 until inv.getSizeInventory).map(inv.getStackInSlot).filterNot(_.isEmpty).map(_.copy())
            case tile =>
                Option(tile.getCapability(ITEM_HANDLER_CAPABILITY, null)).toSeq
                    .flatMap(h => (0 until h.getSlots).map(h.getStackInSlot)).filterNot(_.isEmpty).map(_.copy())
        }
    }
    private def total(stacks:Seq[ItemStack], item:Item):Int = stacks.filter(_.getItem == item).map(_.getCount).sum

    // ---- what a player puts in the world ---------------------------------------------------

    /** A ProjectRed thing to place, recognise by its item, and find again. */
    private final case class Target(label:String, item:ItemStack, place:(Scene, BlockPos) => Unit, present:(Scene, BlockPos) => Boolean) {
        def matches(stack:ItemStack):Boolean = !stack.isEmpty && stack.getItem == item.getItem && stack.getItemDamage == item.getItemDamage
    }
    private def blockTarget(label:String, block: => Block, meta:Int):Target = Target(label, new ItemStack(block, 1, meta),
        (s, pos) => s.set(pos, block.getStateFromMeta(meta)),
        (s, pos) => s.sync { val st = s.world.getBlockState(pos); st.getBlock == block && st.getBlock.getMetaFromState(st) == meta })
    private def partTarget(label:String, stack: => ItemStack):Target = Target(label, stack,
        (s, pos) => { s.set(pos.down(), Blocks.STONE); s.place(stack, pos.down(), EnumFacing.UP) },
        (s, pos) => s.sync(s.world.getTileEntity(pos) match {
            case t:TileMultipart => t.partList.nonEmpty
            case _ => false
        }))
    private def framedTarget(label:String, stack: => ItemStack):Target = Target(label, stack,
        (s, pos) => { s.set(pos.down(), Blocks.STONE); s.place(stack, pos.down(), EnumFacing.UP) },
        (s, pos) => s.sync(s.world.getTileEntity(pos) match {
            case t:TileMultipart => t.partList.nonEmpty
            case _ => false
        }))

    private def machines:Seq[Target] =
        Seq(0 -> "Inductive Furnace", 1 -> "Electrotine Generator").map((m, l) => blockTarget(l, E.machine1, m)) ++
        Seq(0 -> "Block Breaker", 1 -> "Transposer", 2 -> "Deployer", 4 -> "Fire Starter", 5 -> "Battery Box",
            6 -> "Charging Bench", 7 -> "Teleposer", 8 -> "Frame Motor", 9 -> "Frame Actuator", 10 -> "Project Bench",
            11 -> "Auto Crafting Bench", 12 -> "Diamond Block Breaker").map((m, l) => blockTarget(l, E.machine2, m))
    private def fabricationBlocks:Seq[Target] =
        Seq(blockTarget("IC Workbench", F.icBlock, 0)) ++
        Seq(0 -> "Plotting Table", 1 -> "Lithography Table", 2 -> "Packaging Table").map((m, l) => blockTarget(l, F.fabricationMachineBlock, m))
    private def barrel = blockTarget("Barrel", X.blockBarrel, 0)
    private def lamp = blockTarget("Illumar Lamp", ProjectRedIllumination.blockLamp, 14)
    private def ore = blockTarget("Ruby Ore", X.blockOres, OreDefs.ORERUBY.meta)
    private def marble = blockTarget("Marble", X.blockDecorativeStone, DecorativeStoneDefs.MARBLE.meta)
    private def parts:Seq[Target] = Seq(
        partTarget("Red Alloy Wire", WireDef.RED_ALLOY.makeStack),
        partTarget("Insulated Wire", WireDef.INSULATED_WIRES(3).makeStack),
        partTarget("Bundled Cable", WireDef.BUNDLED_N.makeStack),
        framedTarget("Framed Red Alloy Wire", WireDef.RED_ALLOY.makeFramedStack),
        framedTarget("Framed Bundled Cable", WireDef.BUNDLED_N.makeFramedStack),
        partTarget("AND Gate", G.AND.makeStack),
        partTarget("Timer Gate", G.Timer.makeStack),
        partTarget("Pneumatic Tube", PipeDefs.PNEUMATICTUBE.makeStack)
    )

    // ---- scenarios -------------------------------------------------------------------------

    private def openComputersBundled:Scenario =
        scenario("compat: an OpenComputers Redstone I/O drives a bundled cable and reads it back") { s =>
            blockById("opencomputers:redstone") match {
                case None => s.note("skipped: OpenComputers is not installed")
                case Some(io) =>
                    val ioPos = s.at(0, 0, 0)
                    s.set(ioPos, io)
                    s.ticks(2)
                    val tile = s.tileOpt(ioPos).getOrElse(s.fail("the Redstone I/O block has no tile entity"))
                    s.check(tile.isInstanceOf[mrtjp.projectred.api.IBundledTile], s"the Redstone I/O tile ${tile.getClass.getName} does not implement ProjectRed's IBundledTile")
                    // the I/O block east of it: bundled cable trunk, then an orange insulated wire fed by a lever
                    val cable = Seq(s.at(1, 0, 0), s.at(2, 0, 0))
                    lay(s, WireDef.BUNDLED_N.makeStack, cable*)
                    lay(s, WireDef.INSULATED_WIRES(1).makeStack, s.at(2, 0, 1))
                    s.lever(s.at(2, 0, 2))
                    s.ticks(4)

                    // OpenComputers -> ProjectRed: white channel
                    s.sync { invoke(tile, "setOutputEnabled", java.lang.Boolean.TRUE); invoke(tile, "setBundledOutput", EnumFacing.EAST, Integer.valueOf(0), Integer.valueOf(15)) }
                    s.eventually(20, "the bundled cable's white channel to carry the computer's output")(bundledSignal(s, cable.last, 0) > 0)
                    s.check(bundledSignal(s, cable.last, 1) == 0, "the cable's orange channel lit from the computer's white output")
                    s.sync { invoke(tile, "setBundledOutput", EnumFacing.EAST, Integer.valueOf(0), Integer.valueOf(0)) }
                    s.eventually(20, "the white channel to clear when the computer stops")(bundledSignal(s, cable.last, 0) == 0)

                    // ProjectRed -> OpenComputers: orange channel from the lever
                    s.flip(s.at(2, 0, 2))
                    s.eventually(20, "the bundled cable's orange channel to carry the lever")(bundledSignal(s, cable.head, 1) > 0)
                    def input(colour:Int):Int = s.sync(invoke(tile, "getBundledInput", EnumFacing.EAST, Integer.valueOf(colour)).asInstanceOf[Integer].intValue)
                    s.eventually(40, s"the computer to read the orange channel (reads ${input(1)})")(input(1) > 0)
                    s.check(input(0) == 0, s"the computer reads white ${input(0)} with only orange powered")
                    s.flip(s.at(2, 0, 2))
                    s.eventually(40, s"the computer to see orange go low (reads ${input(1)})")(input(1) == 0)

                    // saved and reloaded output keeps driving the cable
                    s.sync { invoke(tile, "setBundledOutput", EnumFacing.EAST, Integer.valueOf(5), Integer.valueOf(15)) }
                    s.eventually(20, "lime channel to light")(bundledSignal(s, cable.last, 5) > 0)
                    s.check(s.drops.isEmpty, s"something dropped: ${describe(s.drops)}")
            }
        }

    private val Wrenches = Seq(
        "thermalfoundation:wrench", "mekanism:configurator", "buildcraftcore:wrench", "ic2:wrench", "ic2:electric_wrench",
        "appliedenergistics2:certus_quartz_wrench", "appliedenergistics2:nether_quartz_wrench", "extrautils2:wrench",
        "opencomputers:wrench", "industrialforegoing:infinity_drill", "actuallyadditions:item_laser_wrench", "mekanism:atomicdisassembler"
    ).filterNot(_.contains("drill")).filterNot(_.contains("disassembler"))

    private def wrenchesOn(label:String, targets: => Seq[Target]):Scenario =
        scenario(s"compat: other mods' wrenches on $label never lose or duplicate them") { s =>
            val wrenches = Wrenches.flatMap(id => byId(id).map(id -> _))
            if wrenches.isEmpty then s.note("skipped: no wrench mods installed")
            s.note(s"wrenches: ${wrenches.map(_._1).mkString(", ")}")
            s.survival()
            val pos = s.at(0, 1, 0)
            for (id, wrench) <- wrenches; target <- targets; sneak <- Seq(false, true) do {
                s.air(pos); s.air(pos.down()); s.clearDrops(); s.clearInventory()
                target.place(s, pos)
                s.ticks(1)
                if !target.present(s, pos) then s.check(false, s"harness: ${target.label} could not be placed")
                else {
                    s.hold(new ItemStack(wrench))
                    val what = s"${if sneak then "sneak-" else ""}using $id on the ${target.label}"
                    val result = try Some(s.use(pos, EnumFacing.UP, sneak = sneak)) catch {
                        case t:Throwable => s.check(false, s"$what threw ${trace(t)}"); None
                    }
                    s.ticks(3)
                    val inWorld = if target.present(s, pos) then 1 else 0
                    val dropped = s.drops.filter(target.matches).map(_.getCount).sum
                    val carried = s.count(target.matches)
                    val n = inWorld+dropped+carried
                    s.check(n == 1, s"$what (result ${result.orNull}) left $n of it: $inWorld in the world, $dropped dropped, $carried in the inventory; drops ${describe(s.drops)}")
                    val other = s.drops.filterNot(target.matches).filterNot(d => d.getItem == Item.getItemFromBlock(Blocks.STONE))
                    if other.nonEmpty then s.note(s"$what also dropped ${describe(other)}")
                }
            }
            s.air(pos); s.air(pos.down())
        }

    private def probeEverything:Scenario =
        scenario("compat: The One Probe describes every ProjectRed block and part without errors") { s =>
            val probe = try Some(Class.forName("mcjty.theoneprobe.network.PacketGetInfo")) catch { case _:ClassNotFoundException => None }
            probe match {
                case None => s.note("skipped: The One Probe is not installed")
                case Some(cls) =>
                    val getInfo = cls.getDeclaredMethods.find(_.getName == "getProbeInfo").get
                    getInfo.setAccessible(true)
                    val modes = Class.forName("mcjty.theoneprobe.api.ProbeMode")
                    val probeModes = Seq("NORMAL", "EXTENDED", "DEBUG").map(n => modes.getField(n).get(null))
                    val all = machines ++ fabricationBlocks ++ Seq(barrel, lamp, ore, marble) ++ parts
                    val pos = s.at(0, 1, 0)
                    for target <- all do {
                        s.air(pos); s.air(pos.down())
                        target.place(s, pos)
                        s.ticks(2)
                        if !target.present(s, pos) then s.check(false, s"harness: ${target.label} could not be placed")
                        else {
                            val eye = new Vec3d(pos.getX+.5, pos.getY+2.5, pos.getZ+.5)
                            val (hit, pick) = s.sync(s.looking(eye, new Vec3d(pos.getX+.5, pos.getY.toDouble, pos.getZ+.5)) {
                                val hit = ForgeHooks.rayTraceEyes(s.player, 6)
                                val pick = try {
                                    if hit == null || hit.getBlockPos != pos then ItemStack.EMPTY
                                    else s.world.getBlockState(pos).getBlock.getPickBlock(s.world.getBlockState(pos), hit, s.world, pos, s.player)
                                } catch { case t:Throwable => s.check(false, s"getPickBlock on the ${target.label} threw ${trace(t)}"); ItemStack.EMPTY }
                                (hit, pick)
                            })
                            if hit == null || hit.getBlockPos != pos then s.check(false, s"looking down at the ${target.label} hit ${Option(hit).map(_.getBlockPos).map(s.rel).orNull}")
                            else {
                                s.check(target.matches(pick), s"picking the ${target.label} gives ${describe(Seq(pick).filterNot(_.isEmpty))}, expected its own item")
                                for mode <- probeModes do s.sync {
                                    try {
                                        val info = getInfo.invoke(null, s.player, mode, s.world, pos, hit.sideHit, hit.hitVec, pick)
                                        val elements = invoke(info, "getElements").asInstanceOf[java.util.List[?]]
                                        if elements.isEmpty then s.check(false, s"The One Probe shows nothing for the ${target.label} in $mode mode")
                                        val buf = io.netty.buffer.Unpooled.buffer()
                                        invoke(info, "toBytes", buf)
                                        val back = Class.forName("mcjty.theoneprobe.apiimpl.ProbeInfo").getConstructor().newInstance().asInstanceOf[AnyRef]
                                        invoke(back, "fromBytes", buf)
                                        val n = invoke(back, "getElements").asInstanceOf[java.util.List[?]].size
                                        s.check(n == elements.size, s"The One Probe info for the ${target.label} in $mode mode decodes to $n of ${elements.size} elements")
                                    } catch { case t:Throwable => s.check(false, s"The One Probe on the ${target.label} in $mode mode threw ${trace(t)}") }
                                }
                            }
                        }
                    }
                    s.air(pos); s.air(pos.down())
            }
        }

    private def jeiRecipes:Scenario =
        scenario("compat: JEI shows and draws every recipe that makes or uses a ProjectRed item") { s =>
            val internal = try Some(Class.forName("mezz.jei.Internal")) catch { case _:ClassNotFoundException => None }
            internal match {
                case None => s.note("skipped: JEI is not installed")
                case Some(cls) =>
                    val report = s.client { mc =>
                        val runtime = cls.getMethod("getRuntime").invoke(null)
                        if runtime == null then Left("JEI has no runtime on the client")
                        else {
                            val registry = invoke(runtime, "getRecipeRegistry")
                            val modes = Class.forName("mezz.jei.api.recipe.IFocus$Mode")
                            val focusMethod = registry.getClass.getMethods.find(m => m.getName == "createFocus").get
                            val categoriesFor = registry.getClass.getMethods.find(m => m.getName == "getRecipeCategories" && m.getParameterCount == 1 && m.getParameterTypes()(0).getName.endsWith("IFocus")).get
                            val wrappersFor = registry.getClass.getMethods.find(m => m.getName == "getRecipeWrappers" && m.getParameterCount == 2).get
                            val create = Class.forName("mezz.jei.gui.recipes.RecipeLayout").getMethods.find(_.getName == "create").get
                            val items = ForgeRegistries.ITEMS.getValuesCollection.asScala.toSeq
                                .filter(i => Option(i.getRegistryName).exists(_.getNamespace.startsWith("projectred")))
                                .flatMap { i =>
                                    val list = net.minecraft.util.NonNullList.create[ItemStack]()
                                    try i.getSubItems(net.minecraft.creativetab.CreativeTabs.SEARCH, list) catch { case _:Throwable => }
                                    (0 until list.size).map(list.get)
                                }
                            val errors = scala.collection.mutable.LinkedHashMap.empty[String, String]
                            var drawn = 0
                            for stack <- items.groupBy(_.getItem).values.map(_.head).toSeq; modeName <- Seq("OUTPUT", "INPUT") do {
                                val focus = focusMethod.invoke(registry, modes.getField(modeName).get(null), stack)
                                val categories = try categoriesFor.invoke(registry, focus).asInstanceOf[java.util.List[AnyRef]].asScala.toSeq.filter(c => modeName == "OUTPUT" || !String.valueOf(invoke(c, "getUid")).startsWith("minecraft.")) catch {
                                    case t:Throwable => errors.getOrElseUpdate(s"categories:${trace(t).take(80)}", s"listing categories for ${stack.getDisplayName} as $modeName threw ${trace(t)}"); Nil
                                }
                                for category <- categories do {
                                    val uid = try invoke(category, "getUid").toString catch { case _:Throwable => category.getClass.getSimpleName }
                                    val wrappers = try wrappersFor.invoke(registry, category, focus).asInstanceOf[java.util.List[AnyRef]].asScala.toSeq.take(if modeName == "OUTPUT" then 2 else 1) catch {
                                        case t:Throwable => errors.getOrElseUpdate(s"$uid:list:${cause(t).getClass}", s"listing $uid recipes for ${stack.getDisplayName} as $modeName threw ${trace(t)}"); Nil
                                    }
                                    for wrapper <- wrappers do
                                        try {
                                            val layout = create.invoke(null, Integer.valueOf(0), category, wrapper, focus, Integer.valueOf(0), Integer.valueOf(0))
                                            if layout != null then { invoke(layout, "drawRecipe", mc, Integer.valueOf(0), Integer.valueOf(0)); drawn += 1 }
                                        } catch {
                                            case t:Throwable => errors.getOrElseUpdate(s"$uid:${wrapper.getClass.getName}:${cause(t).getClass}", s"showing a $uid recipe (${wrapper.getClass.getName}) for ${stack.getDisplayName} as $modeName threw ${trace(t)}")
                                        }
                                }
                            }
                            Right((items.size, drawn, errors.values.toSeq))
                        }
                    }
                    report match {
                        case Left(problem) => s.check(false, problem)
                        case Right((n, drawn, errors)) =>
                            s.note(s"$n ProjectRed item variants, $drawn recipe layouts drawn")
                            s.check(drawn > 50, s"only $drawn recipe layouts were drawn for $n ProjectRed items")
                            for e <- errors do s.check(false, e)
                    }
            }
        }

    /** What the Carry On client sends while its key is held; the pickup checks it on the server. */
    private def carryKey(s:Scene, down:Boolean):Unit = s.sync {
        try Class.forName("tschipp.carryon.client.keybinds.CarryOnKeybinds").getMethod("setKeyPressed", classOf[net.minecraft.entity.player.EntityPlayer], classOf[Boolean]).invoke(null, s.player, java.lang.Boolean.valueOf(down))
        catch { case t:Throwable => s.note(s"could not set the Carry On key: ${trace(t)}") }
    }

    private def carryOn:Scenario =
        scenario("compat: Carry On moves a filled ProjectRed machine without losing or copying its items, and leaves multiparts alone") { s =>
            byId("carryon:tile_item") match {
                case None => s.note("skipped: Carry On is not installed")
                case Some(carried) =>
                    s.survival()
                    val iron = Items.IRON_INGOT
                    val from = s.at(0, 0, 0); val to = s.at(4, 0, 0)
                    val held:Seq[(String, IBlockState, Int)] = Seq(
                        ("Project Bench", E.machine2.getStateFromMeta(10), 9),
                        ("Electrotine Generator", E.machine1.getStateFromMeta(1), 0),
                        ("Barrel", X.blockBarrel.getStateFromMeta(0), 0)
                    )
                    for (label, state, slot) <- held do {
                        s.air(from); s.air(to); s.clearDrops(); s.clearInventory()
                        s.set(from, state)
                        s.ticks(1)
                        val filled = s.sync(s.world.getTileEntity(from) match {
                            case inv:IInventory => inv.setInventorySlotContents(slot, new ItemStack(if label == "Electrotine Generator" then Items.COAL else iron, 5)); inv.markDirty(); true
                            case other => false
                        })
                        if !filled then s.note(s"$label has no inventory to fill")
                        val item = if label == "Electrotine Generator" then Items.COAL else iron
                        val before = total(contents(s, from), item)
                        s.hold(ItemStack.EMPTY)
                        s.standNear(from)
                        carryKey(s, true)
                        val r = try s.use(from, EnumFacing.UP, sneak = true) catch { case t:Throwable => s.check(false, s"picking up the $label with Carry On threw ${trace(t)}"); null }
                        s.ticks(2)
                        if s.held.getItem != carried then {
                            s.note(s"Carry On did not pick up the $label (result $r, hand ${describe(Seq(s.held).filterNot(_.isEmpty))})")
                            s.check(s.block(from) == state.getBlock && total(contents(s, from), item) == before, s"a refused Carry On pickup changed the $label")
                        } else {
                            s.check(s.isAir(from), s"the $label stayed in the world while being carried")
                            s.set(to.down(), Blocks.STONE)
                            s.standNear(to)
                            val placed = try s.use(to.down(), EnumFacing.UP) catch { case t:Throwable => s.check(false, s"placing the carried $label threw ${trace(t)}"); null }
                            s.ticks(3)
                            s.check(s.block(to) == state.getBlock, s"placing the carried $label (result $placed) left ${s.block(to).getRegistryName} there")
                            val after = total(contents(s, to), item)
                            s.check(after == before, s"the $label held $before ${item.getRegistryName} before carrying and $after after")
                            s.check(total(s.drops, item)+s.count(item) == 0, s"carrying the $label also left ${total(s.drops, item)} dropped and ${s.count(item)} in the inventory")
                            s.check(s.held.getItem != carried, "the Carry On item stayed in hand after placing")
                            s.check(s.tileOpt(to).exists(_.getPos == to), s"the placed $label's tile does not know its new position")
                        }
                    }
                    // a wire: blacklisted in the pack's config (forgemultipartcbe:*), so nothing happens
                    s.air(from); s.air(to); s.clearInventory()
                    lay(s, WireDef.RED_ALLOY.makeStack, from)
                    carryKey(s, true)
                    s.hold(ItemStack.EMPTY)
                    try s.use(from, EnumFacing.UP, sneak = true) catch { case t:Throwable => s.check(false, s"sneak-using a wire with an empty hand threw ${trace(t)}") }
                    s.ticks(2)
                    s.check(s.held.getItem != carried && floorPart(s, from) != null, s"Carry On picked up a wire (hand ${describe(Seq(s.held).filterNot(_.isEmpty))})")
            }
        }

    private def microblockCovers:Scenario =
        scenario("compat: Forge Microblocks covers cut wires, hollow covers let framed wires through, and both survive a reload") { s =>
            val stoneKey = BlockMicroMaterial.materialKey(Blocks.STONE.getDefaultState)
            val material = s.sync(MicroMaterialRegistry.materialID(stoneKey))
            def cover(pos:BlockPos, side:EnumFacing, hollow:Boolean):Boolean = s.sync {
                val part = (if hollow then HollowMicroFactory else FaceMicroFactory).create(false, material)
                part.setShape(1, side.getIndex)
                if !TileMultipart.canPlacePart(s.world, pos, part) then false
                else { TileMultipart.addPart(s.world, pos, part); true }
            }
            def micros(pos:BlockPos):Int = s.sync(s.world.getTileEntity(pos) match {
                case t:TileMultipart => t.partList.count(_.isInstanceOf[codechicken.microblock.Microblock])
                case _ => 0
            })

            // face wires: redstone block - wire - wire - wire; a solid cover on the east side of the middle one cuts it
            s.redstoneBlock(s.at(-2, 0, 0))
            lay(s, WireDef.RED_ALLOY.makeStack, s.at(-1, 0, 0), s.at(0, 0, 0), s.at(1, 0, 0))
            s.ticks(4)
            s.check(redSignal(s, s.at(1, 0, 0)) > 0, "the last wire is unpowered before any cover")
            s.check(cover(s.at(0, 0, 0), EnumFacing.EAST, hollow = false), "a stone cover could not be added on the east side of a floor wire")
            s.ticks(4)
            s.check(micros(s.at(0, 0, 0)) == 1, "the cover is missing from the wire's block")
            s.check(redSignal(s, s.at(1, 0, 0)) == 0, s"a solid cover between two wires still passes a signal of ${redSignal(s, s.at(1, 0, 0))}")
            s.check(redSignal(s, s.at(0, 0, 0)) > 0, "the covered wire lost its own feed from the west")

            // framed wires: hollow cover keeps the run, solid cover cuts it
            val framed = Seq(s.at(-1, 0, 3), s.at(0, 0, 3), s.at(1, 0, 3))
            s.redstoneBlock(s.at(-2, 0, 3))
            lay(s, WireDef.RED_ALLOY.makeFramedStack, framed*)
            s.ticks(4)
            def framedSignal(pos:BlockPos):Int = s.sync(s.world.getTileEntity(pos) match {
                case t:TileMultipart => t.partList.collectFirst { case w:IRedwirePart => w.getRedwireSignal(0) }.getOrElse(-1)
                case _ => -1
            })
            s.check(framedSignal(framed.last) > 0, "the framed run is unpowered before any cover")
            s.check(cover(framed(1), EnumFacing.EAST, hollow = true), "a hollow cover could not be added around a framed wire")
            s.ticks(4)
            s.check(framedSignal(framed.last) > 0, s"a hollow cover cut the framed wire (signal ${framedSignal(framed.last)})")
            s.check(cover(framed(1), EnumFacing.WEST, hollow = false), "a solid cover could not be added on the framed wire's fed side")
            s.eventually(10, s"a solid cover on the framed wire's fed side to cut the run (signal ${framedSignal(framed.last)})")(framedSignal(framed.last) == 0)

            // save, unload-free reload of the chunk data: the tiles round-trip through NBT
            for pos <- Seq(s.at(0, 0, 0), framed(1)) do s.sync {
                val tile = s.world.getTileEntity(pos)
                val tag = tile.writeToNBT(new net.minecraft.nbt.NBTTagCompound)
                val copy = TileMultipart.createFromNBT(tag)
                s.check(copy != null && copy.partList.size == tile.asInstanceOf[TileMultipart].partList.size,
                    s"the multipart at ${s.rel(pos)} reloads with ${Option(copy).map(_.partList.size).getOrElse(0)} of ${tile.asInstanceOf[TileMultipart].partList.size} parts")
            }

            // breaking the cover returns it and reconnects the face wires
            s.survival()
            s.hold(ItemStack.EMPTY)
            val removed = s.sync(s.world.getTileEntity(s.at(0, 0, 0)) match {
                case t:TileMultipart => t.partList.collectFirst { case m:codechicken.microblock.Microblock => m }.map { m =>
                    val drops = m.getDrops.asScala.toSeq
                    t.remPart(m)
                    drops
                }.getOrElse(Nil)
                case _ => Nil
            })
            s.check(removed.exists(_.getItem == codechicken.microblock.handler.MicroblockProxy.itemMicro), s"removing the cover would drop ${describe(removed)}")
            s.eventually(10, "the wires to reconnect after the cover is removed")(redSignal(s, s.at(1, 0, 0)) > 0)
        }

    private def itemHandlers:Scenario =
        scenario("compat: pipes inserting into and pulling from ProjectRed tiles see the same result when simulating as when acting") { s =>
            val stacks:Seq[ItemStack] = Seq(new ItemStack(Blocks.COBBLESTONE, 64), new ItemStack(Items.IRON_INGOT, 64), new ItemStack(Items.REDSTONE, 64),
                new ItemStack(Items.COAL, 64), new ItemStack(Items.PAPER, 64), new ItemStack(Items.DIAMOND, 64)) ++
                ForgeRegistries.ITEMS.getValuesCollection.asScala.toSeq
                    .filter(i => Option(i.getRegistryName).exists(n => n.getNamespace == "projectred-expansion" || n.getNamespace == "projectred-core"))
                    .take(12).map(i => new ItemStack(i, 1))
            val pos = s.at(0, 1, 0)
            for target <- machines ++ fabricationBlocks ++ Seq(barrel) do {
                s.air(pos)
                target.place(s, pos)
                s.ticks(1)
                s.sync {
                    val tile = s.world.getTileEntity(pos)
                    if tile == null then s.check(false, s"the ${target.label} has no tile")
                    else for face <- (null +: EnumFacing.VALUES.toSeq) do {
                        val handler = try tile.getCapability(ITEM_HANDLER_CAPABILITY, face) catch { case t:Throwable => s.check(false, s"the ${target.label}'s item handler on $face threw ${trace(t)}"); null }
                        if handler != null then for slot <- 0 until handler.getSlots; proto <- stacks do {
                            val where = s"the ${target.label}'s item handler on side $face, slot $slot, with ${describe(Seq(proto))}"
                            try {
                                def held = contents(s, pos).map(_.getCount).sum
                                val start = held
                                val offer = proto.copy()
                                val simulated = handler.insertItem(slot, offer, true)
                                s.check(ItemStack.areItemStacksEqual(offer, proto), s"$where: simulating an insert changed the offered stack to ${describe(Seq(offer))}")
                                val actual = handler.insertItem(slot, proto.copy(), false)
                                s.check(simulated.getCount == actual.getCount, s"$where: simulated insert leaves ${simulated.getCount}, the real one ${actual.getCount}")
                                val inserted = proto.getCount-actual.getCount
                                s.check(held == start+inserted, s"$where: inserting $inserted changed the tile's item count from $start to $held")
                                val simOut = handler.extractItem(slot, 64, true)
                                val realOut = handler.extractItem(slot, 64, false)
                                s.check(simOut.getCount == realOut.getCount && (simOut.isEmpty || simOut.getItem == realOut.getItem),
                                    s"$where: simulated extract gives ${describe(Seq(simOut).filterNot(_.isEmpty))}, the real one ${describe(Seq(realOut).filterNot(_.isEmpty))}")
                                s.check(held == start+inserted-realOut.getCount, s"$where: extracting ${realOut.getCount} left the tile with $held items, expected ${start+inserted-realOut.getCount}")
                                // put back whatever we took out of a pre-filled slot is unnecessary: every tile starts empty
                            } catch { case t:Throwable => s.check(false, s"$where threw ${trace(t)}") }
                        }
                    }
                }
                s.air(pos)
                s.clearDrops()
            }
        }

    private def tagDiff(a:Option[net.minecraft.nbt.NBTTagCompound], b:Option[net.minecraft.nbt.NBTTagCompound]):String = (a, b) match {
        case (Some(x), Some(y)) =>
            val keys = (x.getKeySet.asScala ++ y.getKeySet.asScala).toSeq.sorted
            keys.filter(k => x.getTag(k) != y.getTag(k)).map(k => s"$k: ${x.getTag(k)} -> ${y.getTag(k)}").mkString("; ")
        case _ => s"$a -> $b"
    }
    private def strip(tag:net.minecraft.nbt.NBTTagCompound):net.minecraft.nbt.NBTTagCompound = { for k <- Seq("x", "y", "z", "tm") do tag.removeTag(k); tag }

    private def pistons:Scenario =
        scenario("compat: pistons push ProjectRed stone and refuse machines and multiparts without breaking them") { s =>
            val targets = machines.take(4) ++ Seq(barrel, lamp, ore, marble) ++ parts.take(3) ++ parts.drop(5).take(1)
            val started = System.currentTimeMillis
            for target <- targets do {
                s.note(s"${(System.currentTimeMillis-started)/1000} s: ${target.label}")
                val pos = s.at(0, 1, 0); val pistonAt = s.at(-1, 1, 0); val power = s.at(-2, 1, 0); val beyond = s.at(1, 1, 0)
                for p <- Seq(pos, pistonAt, power, beyond, pos.down(), beyond.down()) do s.air(p)
                s.clearDrops()
                s.set(pos.down(), Blocks.STONE); s.set(beyond.down(), Blocks.STONE)
                target.place(s, pos)
                s.ticks(1)
                val before = s.sync(Option(s.world.getTileEntity(pos)).map(t => strip(t.writeToNBT(new net.minecraft.nbt.NBTTagCompound))))
                s.set(pistonAt, Blocks.STICKY_PISTON.getDefaultState.withProperty(net.minecraft.block.BlockDirectional.FACING, EnumFacing.EAST))
                try { s.redstoneBlock(power); s.ticks(6) } catch { case t:Throwable => s.check(false, s"pushing the ${target.label} threw ${trace(t)}") }
                val stayed = target.present(s, pos); val moved = target.present(s, beyond)
                val dropped = s.drops.filter(target.matches).map(_.getCount).sum
                s.check((if stayed then 1 else 0)+(if moved then 1 else 0)+dropped == 1,
                    s"a piston against the ${target.label}: stayed $stayed, moved $moved, dropped $dropped")
                val tagNow = s.sync((if stayed then Some(pos) else if moved then Some(beyond) else None).flatMap(p => Option(s.world.getTileEntity(p))).map(t => strip(t.writeToNBT(new net.minecraft.nbt.NBTTagCompound))))
                val where = if moved then Some(beyond) else if stayed then Some(pos) else None
                where.foreach { p =>
                    s.ticks(4)
                    val clientTile = s.client(mc => Option(mc.world.getTileEntity(p)).map(_.getClass.getName).getOrElse("none"))
                    s.check(!clientTile.contains("TileNBTContainer"), s"the client still holds a saved-multipart placeholder for the ${target.label} after the piston")
                }
                if before.isDefined then s.check(tagNow == before, s"pushing the ${target.label} changed its saved data: ${tagDiff(before, tagNow)}")
                if moved then {
                    s.redstoneBlock(power, false); s.ticks(6)
                    s.check(target.present(s, pos) && !target.present(s, beyond), s"the sticky piston did not pull the ${target.label} back")
                } else s.redstoneBlock(power, false)
                s.ticks(2)
            }
        }

    private def explosion:Scenario =
        scenario("compat: a TNT-sized explosion among wires, gates and machines drops nothing twice and leaves no empty multipart") { s =>
            val placed = scala.collection.mutable.LinkedHashMap.empty[String, (Target, BlockPos)]
            val spots = for x <- -3 to 3 by 2; z <- -3 to 3 by 2 yield s.at(x, 1, z)
            val all = machines.take(6) ++ Seq(barrel, lamp, ore, marble) ++ parts
            for (target, pos) <- all.zip(spots) do {
                target.place(s, pos)
                placed(target.label) = (target, pos)
            }
            s.ticks(2)
            val present = placed.values.count((t, p) => t.present(s, p))
            s.check(present == placed.size, s"only $present of ${placed.size} things were placed")
            try s.sync { s.world.createExplosion(null, s.origin.getX+.5, s.origin.getY+1.5, s.origin.getZ+.5, 4f, true) }
            catch { case t:Throwable => s.check(false, s"the explosion threw ${trace(t)}") }
            s.ticks(5)
            for (label, (target, pos)) <- placed do {
                val there = if target.present(s, pos) then 1 else 0
                val dropped = s.drops.filter(target.matches).map(_.getCount).sum
                s.check(there+dropped <= 1, s"after the explosion the $label exists $there time(s) in place and dropped $dropped")
            }
            val ghosts = s.sync(spots.filter(p => s.world.getTileEntity(p) match {
                case t:TileMultipart => t.partList.isEmpty
                case _ => false
            }))
            s.check(ghosts.isEmpty, s"empty multipart tiles were left at ${ghosts.map(s.rel).mkString(", ")}")
        }

    val scenarios:Seq[Scenario] = Seq(
        openComputersBundled,
        wrenchesOn("machines", machines.take(2) ++ machines.drop(2).take(4) ++ Seq(barrel)),
        wrenchesOn("wires, gates and tubes", parts),
        wrenchesOn("fabrication blocks and lamps", fabricationBlocks ++ Seq(lamp)),
        probeEverything,
        jeiRecipes,
        carryOn,
        microblockCovers,
        itemHandlers,
        pistons,
        explosion
    )
}
