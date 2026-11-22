package mrtjp.projectred.verification

import codechicken.multipart.TileMultipart
import mrtjp.projectred.integration.{Comparator, GateDefinition, SequentialGatePart, SequentialGatePartT}
import net.minecraft.block.BlockCauldron
import net.minecraft.init.Blocks
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.{World, WorldServer}

object AnalogGateTimingChecks {
    def run(world: WorldServer): Unit = {
        val clock: World = world
        val start = clock.getTotalWorldTime
        val pos = new BlockPos(13, 81, 11)
        trait InputProbe extends SequentialGatePart {
            var inputs = Map.empty[Int, Int]
            override def getRedstoneInput(port: Int): Int = inputs.getOrElse(port, 0) * 17
        }
        def place(id: Int, shape: Int): SequentialGatePart & InputProbe = {
            world.setBlockToAir(pos)
            world.setBlockState(pos.down(), Blocks.STONE.getDefaultState, 2)
            val tag = new NBTTagCompound
            tag.setByte("subID", id.toByte)
            tag.setByte("shape", shape.toByte)
            tag.setLong("schedTime", -1L)
            tag.setInteger("pmax", 38)
            tag.setLong("pelapsed", -1L)
            val gate = if id == GateDefinition.Comparator.ordinal then new SequentialGatePartT with InputProbe
                else new SequentialGatePart with InputProbe
            gate.load(tag)
            TileMultipart.addPart(world, pos, gate)
            gate
        }
        def at(tick: Long): Unit = clock.getWorldInfo.setWorldTotalTime(tick)
        var neighbors = Vector.empty[BlockPos]
        try {
            val gate = place(GateDefinition.Comparator.ordinal, 0)
            val logic = gate.getLogic[Comparator]
            val back = EnumFacing.VALUES(gate.absoluteDir(gate.toAbsolute(2)))
            val rear = pos.offset(back)
            val behind = rear.offset(back)
            neighbors = Vector(rear, behind)
            val cauldron = Blocks.CAULDRON.getDefaultState.withProperty(BlockCauldron.LEVEL, Integer.valueOf(3))
            world.setBlockState(rear, Blocks.STONE.getDefaultState, 2)
            world.setBlockState(behind, cauldron, 2)
            gate.inputs = Map(1 -> 2)
            gate.onChange()
            assert(logic.inputA == 3 && logic.inputB == 2 && (gate.state & 0xF) == 6)
            at(start + 1)
            gate.update()
            assert(logic.getOutput(gate, 0) == 0)
            at(start + 2)
            gate.update()
            assert(logic.getOutput(gate, 0) == 3)

            gate.inputs = Map(1 -> 3)
            gate.onChange()
            at(start + 3)
            gate.update()
            assert(logic.getOutput(gate, 0) == 3, "Comparator did not keep its previous output during the delay")
            at(start + 4)
            gate.update()
            assert(logic.getOutput(gate, 0) == 0, "The pinned Comparator turns off for equal inputs")

            gate.setShape(1)
            gate.inputs = Map(1 -> 1)
            world.setBlockState(rear, cauldron, 2)
            gate.onChange()
            at(start + 6)
            gate.update()
            assert(logic.getOutput(gate, 0) == 2, "Comparator subtract mode lost analog strength")
            neighbors.foreach(world.setBlockToAir)

            for shape <- 0 to 1 do {
                val base = start + 100 + shape * 100
                at(base)
                val stateCell = place(GateDefinition.StateCell.ordinal, shape)
                stateCell.inputs = Map(2 -> 15)
                stateCell.onChange()
                at(base + 1)
                stateCell.update()
                assert((stateCell.state >> 4) == 0)
                at(base + 2)
                stateCell.update()
                assert((stateCell.state >> 4) == (if shape == 0 then 8 else 2))
                stateCell.inputs = Map.empty
                stateCell.onChange()
                at(base + 39)
                stateCell.update()
                assert((stateCell.state >> 4) == (if shape == 0 then 8 else 2))
                at(base + 40)
                stateCell.update()
                assert((stateCell.state >> 4) == 1)
                at(base + 41)
                stateCell.update()
                assert((stateCell.state >> 4) == 1)
                at(base + 42)
                stateCell.update()
                assert((stateCell.state >> 4) == 0)
            }
        } finally {
            world.setBlockToAir(pos)
            world.setBlockToAir(pos.down())
            neighbors.foreach(world.setBlockToAir)
            at(start)
        }
        println("PROJECTRED_ANALOG_GATE_TIMING_PASS: Comparator equal/through-block input and State Cell delays in both orientations")
    }

}
