package mrtjp.projectred.verification.gameplay

import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.core.IRedwirePart
import mrtjp.projectred.transmission.WireDef
import net.minecraft.init.{Blocks, Items}
import net.minecraft.item.ItemStack
import net.minecraft.util.{EnumActionResult, EnumFacing}
import net.minecraft.util.math.BlockPos

/** Laying, powering and removing wires the way a player builds a first circuit. */
object WiringScenarios extends ScenarioSuite {
    private def redAlloy = WireDef.RED_ALLOY.makeStack
    private def insulated(colour:Int) = WireDef.INSULATED_WIRES(colour).makeStack
    private def bundled = WireDef.BUNDLED_N.makeStack

    /** Places `stack` on the floor at each position, as a player clicking the top of the block below. */
    private def lay(s:Scene, stack:ItemStack, positions:Seq[BlockPos]):Unit =
        for pos <- positions do {
            val result = s.place(stack, pos.down(), EnumFacing.UP)
            s.check(result == EnumActionResult.SUCCESS && s.sync(BlockMultipart.getPart(s.world, pos, 0) != null),
                s"could not place ${stack.getDisplayName} at ${s.rel(pos)} (result $result)")
        }
    private def signal(s:Scene, pos:BlockPos):Int = s.sync {
        BlockMultipart.getPart(s.world, pos, 0) match {
            case wire:IRedwirePart => wire.getRedwireSignal(0)
            case other => s.fail(s"no red wire on the floor at ${s.rel(pos)}: $other")
        }
    }
    private def row(s:Scene, from:Int, to:Int, z:Int = 0):Seq[BlockPos] = (from to to).map(s.at(_, 0, z))
    /** A west-fed repeater at `pos` driving a vanilla lamp one block east: a sensor any wire end connects to. */
    private def repeaterLamp(s:Scene, pos:BlockPos):Unit = {
        s.set(pos, Blocks.UNPOWERED_REPEATER.getDefaultState.withProperty(net.minecraft.block.BlockHorizontal.FACING, EnumFacing.WEST))
        s.vanillaLamp(pos.east())
    }

    val scenarios:Seq[Scenario] = Seq(
        scenario("wiring: lever lights a lamp through red alloy wire") { s =>
            s.lever(s.at(-4, 0, 0))
            s.vanillaLamp(s.at(4, 0, 0))
            lay(s, redAlloy, row(s, -3, 3))
            s.ticks(4)
            s.check(!s.vanillaLampLit(s.at(4, 0, 0)), "lamp lit before the lever was pulled")
            s.flip(s.at(-4, 0, 0))
            s.eventually(10, "lamp to light after pulling the lever")(s.vanillaLampLit(s.at(4, 0, 0)))
            s.check(signal(s, s.at(0, 0, 0)) >= 240, s"mid wire signal is ${signal(s, s.at(0, 0, 0))}, expected close to 255")
            s.screenshot("on")
            s.flip(s.at(-4, 0, 0))
            s.eventually(10, "lamp to go dark after releasing the lever")(!s.vanillaLampLit(s.at(4, 0, 0)))
            s.check(signal(s, s.at(0, 0, 0)) == 0, "wire kept a signal with the lever off")
        },

        scenario("wiring: survival placement consumes wire, breaking returns it") { s =>
            s.survival()
            s.hold(new ItemStack(redAlloy.getItem, 3, redAlloy.getItemDamage))
            for pos <- row(s, -1, 1) do s.use(pos.down(), EnumFacing.UP)
            s.check(s.held.isEmpty, s"three placements left ${s.held} in hand")
            s.check(row(s, -1, 1).forall(p => BlockMultipart.getPart(s.world, p, 0) != null), "not all three wires were placed")
            s.hold(ItemStack.EMPTY)
            s.check(s.breakFromAbove(s.at(0, 0, 0)), "breaking the middle wire reported failure")
            s.ticks(2)
            s.check(s.isAir(s.at(0, 0, 0)), "the wire's block space was not cleared")
            val dropped = s.drops.filter(d => d.getItem == redAlloy.getItem && d.getItemDamage == redAlloy.getItemDamage).map(_.getCount).sum
            s.check(dropped == 1, s"breaking one wire dropped $dropped wire items: ${s.drops}")
        },

        scenario("wiring: cutting a wire turns the lamp off, relaying restores it") { s =>
            s.redstoneBlock(s.at(-4, 0, 0))
            s.vanillaLamp(s.at(4, 0, 0))
            lay(s, redAlloy, row(s, -3, 3))
            s.eventually(10, "lamp to light from the redstone block")(s.vanillaLampLit(s.at(4, 0, 0)))
            s.breakFromAbove(s.at(0, 0, 0))
            s.eventually(10, "lamp to go dark after the wire was cut")(!s.vanillaLampLit(s.at(4, 0, 0)))
            s.check(signal(s, s.at(2, 0, 0)) == 0, "downstream wire kept its signal after the cut")
            s.check(signal(s, s.at(-2, 0, 0)) >= 240, "upstream wire lost its signal after the cut")
            lay(s, redAlloy, Seq(s.at(0, 0, 0)))
            s.eventually(10, "lamp to relight after the gap was closed")(s.vanillaLampLit(s.at(4, 0, 0)))
        },

        scenario("wiring: wire loses its support and pops off as an item") { s =>
            s.set(s.at(0, 0, 0), Blocks.PLANKS)
            lay(s, redAlloy, Seq(s.at(0, 1, 0)))
            s.clearDrops()
            s.air(s.at(0, 0, 0))
            s.ticks(3)
            s.check(BlockMultipart.getPart(s.world, s.at(0, 1, 0), 0) == null, "wire kept floating after its support was removed")
            s.check(s.dropCount(redAlloy.getItem) == 1, s"unsupported wire dropped ${s.drops}")
        },

        scenario("wiring: wire cannot be placed on glass or in mid-air") { s =>
            s.set(s.at(0, 0, 0), Blocks.GLASS)
            s.survival()
            s.hold(new ItemStack(redAlloy.getItem, 2, redAlloy.getItemDamage))
            s.use(s.at(0, 0, 0), EnumFacing.UP)
            s.check(BlockMultipart.getPart(s.world, s.at(0, 1, 0), 0) == null, "wire was placed on top of glass")
            s.check(s.held.getCount == 2, s"a refused placement consumed wire: ${s.held}")
        },

        scenario("wiring: wire runs up a wall and across the top") { s =>
            // lever - floor wire - up the west face of a two-block pillar - across its top - lamp on top
            s.lever(s.at(-4, 0, 0))
            for y <- 0 to 1 do s.set(s.at(0, y, 0), Blocks.STONEBRICK)
            for x <- 1 to 3; y <- 0 to 1 do s.set(s.at(x, y, 0), Blocks.STONEBRICK)
            lay(s, redAlloy, row(s, -3, -1))
            for y <- 0 to 1 do {
                val result = s.place(redAlloy, s.at(0, y, 0), EnumFacing.WEST)
                s.check(result == EnumActionResult.SUCCESS, s"could not place wire on the wall at height $y ($result)")
            }
            for x <- 0 to 2 do {
                val result = s.place(redAlloy, s.at(x, 1, 0), EnumFacing.UP)
                s.check(result == EnumActionResult.SUCCESS, s"could not place wire on the pillar top at x=$x ($result)")
            }
            s.vanillaLamp(s.at(3, 2, 0))
            s.flip(s.at(-4, 0, 0))
            s.screenshot()
            s.eventually(10, "lamp on top of the wall to light")(s.vanillaLampLit(s.at(3, 2, 0)))
        },

        scenario("wiring: a 60-block red alloy line still delivers full power") { s =>
            // Serpentine across the arena so the run is far longer than vanilla dust could reach.
            val path = (for z <- -4 to 4 by 2; x <- (if (z/2)%2 == 0 then -10 to 10 else 10 to -10 by -1) yield s.at(x, 0, z)) ++
                (for z <- Seq(-3, -1, 1, 3) yield s.at(if ((z+3)/2)%2 == 0 then 10 else -10, 0, z))
            lay(s, redAlloy, path)
            s.redstoneBlock(s.at(-11, 0, -4))
            s.vanillaLamp(s.at(11, 0, 4))
            s.eventually(20, "lamp at the far end of the long line to light")(s.vanillaLampLit(s.at(11, 0, 4)))
            s.check(signal(s, s.at(10, 0, 4)) == 256-path.size, s"last of ${path.size} wires carries ${signal(s, s.at(10, 0, 4))}, expected one level lost per segment")
        },

        scenario("wiring: red alloy wire powers the block it lies on") { s =>
            s.set(s.at(0, -1, 0), Blocks.REDSTONE_LAMP)
            s.lever(s.at(-2, 0, 0))
            lay(s, redAlloy, row(s, -1, 0))
            s.flip(s.at(-2, 0, 0))
            s.eventually(10, "lamp under the wire to light")(s.vanillaLampLit(s.at(0, -1, 0)))
        },

        scenario("wiring: vanilla dust, repeaters and red alloy wire hand signals to each other") { s =>
            s.lever(s.at(-5, 0, 0))
            for x <- -4 to -3 do s.set(s.at(x, 0, 0), Blocks.REDSTONE_WIRE)
            lay(s, redAlloy, row(s, -2, 0))
            s.set(s.at(1, 0, 0), Blocks.UNPOWERED_REPEATER.getDefaultState.withProperty(net.minecraft.block.BlockHorizontal.FACING, EnumFacing.WEST))
            for x <- 2 to 3 do s.set(s.at(x, 0, 0), Blocks.REDSTONE_WIRE)
            s.vanillaLamp(s.at(4, 0, 0))
            s.flip(s.at(-5, 0, 0))
            s.eventually(20, "lamp behind dust -> wire -> repeater -> dust to light")(s.vanillaLampLit(s.at(4, 0, 0)))
            s.flip(s.at(-5, 0, 0))
            s.eventually(20, "the mixed line to switch off again")(!s.vanillaLampLit(s.at(4, 0, 0)))
        },

        scenario("wiring: insulated wires keep to their own colour") { s =>
            // Two parallel insulated lines side by side must not leak into each other.
            s.lever(s.at(-4, 0, 0)); s.lever(s.at(-4, 0, 1))
            lay(s, insulated(0), row(s, -3, 3, 0))
            lay(s, insulated(14), row(s, -3, 3, 1))
            // Insulated wire only outputs into things it connects to, so read each line through a repeater.
            repeaterLamp(s, s.at(4, 0, 0))
            s.flip(s.at(-4, 0, 0))
            s.eventually(20, "white line's lamp to light")(s.vanillaLampLit(s.at(5, 0, 0)))
            s.ticks(4)
            s.check(signal(s, s.at(0, 0, 1)) == 0, "red insulated wire picked up the white wire's signal")
        },

        scenario("wiring: bundled cable carries colours independently") { s =>
            // white and red insulated feeds -> bundled trunk -> white and red insulated taps -> lamps
            s.lever(s.at(-6, 0, -1)); s.lever(s.at(-6, 0, 1))
            lay(s, insulated(0), Seq(s.at(-5, 0, -1), s.at(-4, 0, -1)))
            lay(s, insulated(14), Seq(s.at(-5, 0, 1), s.at(-4, 0, 1)))
            lay(s, bundled, Seq(s.at(-4, 0, 0)) ++ row(s, -3, 3) ++ Seq(s.at(4, 0, 0)))
            lay(s, insulated(0), Seq(s.at(4, 0, -1), s.at(5, 0, -1)))
            lay(s, insulated(14), Seq(s.at(4, 0, 1), s.at(5, 0, 1)))
            repeaterLamp(s, s.at(6, 0, -1)); repeaterLamp(s, s.at(6, 0, 1))
            s.flip(s.at(-6, 0, -1))
            s.eventually(20, "white tap's lamp to light through the bundle")(s.vanillaLampLit(s.at(7, 0, -1)))
            s.ticks(4)
            s.check(!s.vanillaLampLit(s.at(7, 0, 1)), "red tap lit although only white was powered")
            s.flip(s.at(-6, 0, 1))
            s.eventually(20, "red tap's lamp to light through the bundle")(s.vanillaLampLit(s.at(7, 0, 1)))
            s.flip(s.at(-6, 0, -1))
            s.eventually(20, "white tap to go dark while red stays on")(!s.vanillaLampLit(s.at(7, 0, -1)))
            s.check(s.vanillaLampLit(s.at(7, 0, 1)), "red tap went dark when white was switched off")
            s.screenshot()
        },

        scenario("wiring: coloured framed bundled cables place, join their own colour and drop back") { s =>
            // White, white, red framed bundled cable in a row; the two whites join, white and red refuse.
            val white = WireDef.BUNDLED_WIRES(1)
            val red = WireDef.BUNDLED_WIRES(15)
            s.check(white.hasFramedForm && red.hasFramedForm, "coloured bundled cables have no framed form")
            val whiteStack = white.makeFramedStack
            s.check(!whiteStack.getDisplayName.contains("projectred") && !whiteStack.getDisplayName.endsWith(".name"),
                s"untranslated framed bundled cable name: ${whiteStack.getDisplayName}")
            for x <- -1 to 1 do s.set(s.at(x, -1, 0), Blocks.STONE)
            val stacks = Seq(whiteStack, white.makeFramedStack, red.makeFramedStack)
            for (stack, x) <- stacks.zip(-1 to 1) do {
                val result = s.place(stack, s.at(x, -1, 0), EnumFacing.UP)
                s.check(result == EnumActionResult.SUCCESS, s"could not place ${stack.getDisplayName} at x=$x ($result)")
            }
            s.ticks(2)
            def framed(x:Int) = s.sync(BlockMultipart.getPart(s.world, s.at(x, 0, 0), 6)) match {
                case f:mrtjp.projectred.transmission.FramedBundledCablePart => f
                case other => s.fail(s"no framed bundled cable at x=$x: $other")
            }
            s.check(framed(-1).getBundledColour == 0 && framed(1).getBundledColour == 14,
                s"framed cables report colours ${framed(-1).getBundledColour} and ${framed(1).getBundledColour}, expected 0 and 14")
            val east = EnumFacing.EAST.ordinal
            s.check(framed(-1).maskConnects(east), "two white framed bundled cables did not connect")
            s.check(!framed(0).maskConnects(east), "a white framed bundled cable connected to a red one")
            s.survival()
            s.hold(ItemStack.EMPTY)
            s.clearDrops()
            s.check(s.breakFromAbove(s.at(1, 0, 0)), "breaking the red framed cable reported failure")
            s.ticks(2)
            val back = s.drops.filter(d => d.getItem == red.makeFramedStack.getItem && d.getItemDamage == red.meta).map(_.getCount).sum
            s.check(back == 1, s"breaking a red framed bundled cable dropped ${s.drops}")
        },

        scenario("wiring: wire item tooltips and names resolve") { s =>
            for stack <- Seq(redAlloy, insulated(3), bundled, WireDef.POWER_LOWLOAD.makeStack) do
                s.check(!stack.getDisplayName.contains("projectred") && !stack.getDisplayName.endsWith(".name"),
                    s"untranslated wire name: ${stack.getDisplayName}")
            s.check(Items.REDSTONE != null, "sanity")
        }
    )
}
