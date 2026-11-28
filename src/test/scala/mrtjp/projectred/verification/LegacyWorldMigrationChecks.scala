package mrtjp.projectred.verification

import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.fabrication.ICGatePart
import mrtjp.projectred.relocation.{FramePart, MovementManager, TileMovingRow}
import mrtjp.projectred.transportation.pneumatics.part.PneumaticTubePart
import net.minecraft.init.Items
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.tileentity.TileEntityChest
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer

object LegacyWorldMigrationChecks {
    def run(world:WorldServer, reloaded:Boolean):String = {
        def pos(x:Int) = new BlockPos(x,80,8)
        def hasFrame(x:Int):Boolean = Option(TileMultipart.getTile(world,pos(x)))
            .exists(_.partList.exists(_.isInstanceOf[FramePart]))
        def stacks(x:Int):Seq[ItemStack] = {
            val chest = world.getTileEntity(pos(x)).asInstanceOf[TileEntityChest]
            (0 until chest.getSizeInventory).map(chest.getStackInSlot).filterNot(_.isEmpty)
        }
        def assertStack(cargo:Seq[ItemStack], item:Item, count:Int, label:String):Unit = {
            assert(cargo.size == 1, s"Unexpected $label stack list: $cargo")
            val stack = cargo.head
            assert(stack.getItem == item && stack.getCount == count &&
                stack.hasTagCompound && stack.getTagCompound.getString("legacy_fixture") == label,
                s"Unexpected $label stack or tag: ${stack.serializeNBT()}")
        }

        val part = BlockMultipart.getPart(world,pos(4),EnumFacing.DOWN.getIndex).asInstanceOf[ICGatePart]
        assert(part != null,"Installed legacy IC was not loaded")
        val logic = part.getLogicIC
        val sim = logic.modernSim
        assert(sim != null && logic.legacyRuntimeBackup != null,s"Legacy IC was not converted: ${logic.legacyMigrationStatus}")
        def input(side:Int, value:Short):Unit = {
            sim.setInput(side,value)
            sim.pushInputs(1 << side)
            sim.simulate()
            sim.pullOutputs()
        }
        if reloaded then {
            assert(sim.getOutput(0) == 1,"Counter did not retain its final state after reopening")
        } else {
            assert(sim.getOutput(0) == 1,"Counter lost its initial maximum output")
            assert(logic.migrationOutputUntil == logic.legacyRuntimeBackup.getLong("schedTime"),
                "The installed IC lost its pending output tick")
            input(3,1)
            assert(sim.getOutput(0) == 0 && sim.getOutput(2) == 0,"Counter did not decrement from ten")
            input(1,1)
            input(1,0)
            input(3,0)
            input(1,1)
            assert(sim.getOutput(0) == 0,"Counter did not advance to nine")
            input(1,0)
            input(1,1)
            assert(sim.getOutput(0) == 1,"Counter did not reach ten on the next edge")
            part.tile.markDirty()
        }
        println("PROJECTRED_LEGACY_WORLD_IC_PASS")

        val tubes = (8 to 10).map(x => BlockMultipart.getPart(world,pos(x),6).asInstanceOf[PneumaticTubePart])
        assert(tubes.forall(_ != null),"The saved tube network did not load")
        def payloads = tubes.flatMap(_.getPneumaticTransport.getPayloads)
        if !reloaded then {
            assertStack(payloads.map(_.getItemStack),Items.GOLD_INGOT,13,"cargo")
            val middle = tubes(1).getPneumaticTransport.getPayloads
            assert(middle.size == 1 && middle.head.getProgress == 65 * 255 / 100,
                "Cargo lost its position within the tube network")
            for _ <- 0 until 160 do tubes.foreach(_.update())
        }
        assert(payloads.isEmpty && stacks(7).isEmpty,"Migrated cargo remained in transit or returned to the sender")
        assertStack(stacks(11),Items.GOLD_INGOT,13,"cargo")
        println("PROJECTRED_LEGACY_WORLD_CARGO_PASS")

        if !reloaded then {
            assert(hasFrame(13),"The original frame disappeared during conversion")
            assertStack(stacks(14),Items.DIAMOND,7,"frame")
            val marker = world.getTileEntity(pos(15)).asInstanceOf[TileMovingRow]
            assert(marker != null && !MovementManager.isMoving(world,pos(13)),"Expected an orphan moving-row marker from the legacy save")
            marker.updateServer()
            assert(world.isAirBlock(pos(15)) && hasFrame(13),"Clearing the orphan marker changed the source frame")
            assertStack(stacks(14),Items.DIAMOND,7,"frame")
            assert(MovementManager.tryStartMove(world,Set(pos(13),pos(14)),EnumFacing.EAST.getIndex,0.25,null),
                "Restored frame could not restart its interrupted move")
            for _ <- 0 until 5 do MovementManager.onWorldTick(world)
        }
        assert(world.isAirBlock(pos(13)) && hasFrame(14),"The frame did not move to the expected position")
        assertStack(stacks(15),Items.DIAMOND,7,"frame")
        println("PROJECTRED_LEGACY_WORLD_FRAME_PASS")
        s"PROJECTRED_LEGACY_WORLD_PASS reloaded=$reloaded\n"
    }
}
