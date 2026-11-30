package mrtjp.projectred.verification

import mrtjp.core.handler.MrTJPConfig
import mrtjp.core.world.SimpleGenHandler
import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.core.Configurator
import mrtjp.projectred.exploration.{OreDefs, TileBarrel}
import net.minecraft.init.Items
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer
import net.minecraft.world.chunk.Chunk
import net.minecraftforge.event.world.ChunkDataEvent
import net.minecraftforge.fml.common.gameevent.TickEvent.{Phase, WorldTickEvent}
import net.minecraftforge.fml.relauncher.Side

object LegacyBarrelRetrogenWorldChecks {
    private val oldStructures = Set("pr_ruby","pr_sapphire","pr_peridot","pr_marblecave","pr_volcano",
        "pr_copper","pr_silver","pr_electrotine")
    private val allStructures = oldStructures + "pr_tin"

    def enableRetrogen():Unit = {
        MrTJPConfig.retro_gen = true
        MrTJPConfig.retro_gen_id = "mrtjp_gen"
        Configurator.gen_Copper = true
        Configurator.gen_Copper_retro = true
        Configurator.gen_Tin = true
        Configurator.gen_Tin_retro = true
    }

    private def assertGenerationRecord(chunk:Chunk, expected:Set[String]):Unit = {
        val data = new NBTTagCompound
        SimpleGenHandler.chunkSaveEvent(new ChunkDataEvent.Save(chunk,data))
        val ledger = data.getCompoundTag("RetrogenData_mrtjp_gen")
        val entries = ledger.getTagList("StructList",8)
        val ids = (0 until entries.tagCount).map(entries.getStringTagAt)
        assert(ids.size == expected.size && ids.toSet == expected,s"Unexpected retrogen flags: $ids")
        assert(ledger.getLong("StructHash") == expected.iterator.map(_.hashCode.toLong).sum,
            "Retrogen flags and their checksum disagree")
    }

    private def orePositions(chunk:Chunk, meta:Int):Set[BlockPos] = {
        val ore = ProjectRedExploration.blockOres
        (for {
            x <- 0 until 16
            z <- 0 until 16
            y <- 0 until 64
            pos = new BlockPos(x,y,z)
            state = chunk.getBlockState(pos)
            if state.getBlock == ore && ore.getMetaFromState(state) == meta
        } yield pos).toSet
    }

    private def retrogen(world:WorldServer,reloaded:Boolean):Unit = {
        // Load the old halo too so the target does not get fresh terrain decoration.
        for x <- -1 to 1; z <- -1 to 1 do world.getChunk(x,z)
        val chunk = world.getChunk(0,0)
        assert(chunk.isTerrainPopulated,"The test chunk was not populated by the old server")
        assert(MrTJPConfig.retro_gen,"Retrogen must be enabled for this fixture")
        assertGenerationRecord(chunk,if reloaded then allStructures else oldStructures)
        val copperBefore = orePositions(chunk,OreDefs.ORECOPPER.meta)
        val tinBefore = orePositions(chunk,OreDefs.ORETIN.meta)
        assert(copperBefore.nonEmpty && tinBefore.nonEmpty == reloaded,"Unexpected ore state on opening the fixture")
        val time = world.getWorldTime
        try {
            world.getWorldInfo.setWorldTime(time - Math.floorMod(time,10L))
            val tick = new WorldTickEvent(Side.SERVER,Phase.END,world)
            for _ <- 0 until 1024 do SimpleGenHandler.tickEnd(tick)
        } finally world.getWorldInfo.setWorldTime(time)
        assertGenerationRecord(chunk,allStructures)
        assert(orePositions(chunk,OreDefs.ORECOPPER.meta) == copperBefore,
            "Completed copper generation changed while processing the old retrogen flags")
        val tinAfter = orePositions(chunk,OreDefs.ORETIN.meta)
        assert(tinAfter.nonEmpty && (!reloaded || tinAfter == tinBefore),"Missing tin did not run once and stay complete")
        println(s"PROJECTRED_LEGACY_RETROGEN_WORLD_PASS copper=${copperBefore.size} tin=${tinAfter.size} reloaded=$reloaded")
    }

    private def barrel(world:WorldServer,reloaded:Boolean):Unit = {
        def tile(x:Int) = world.getTileEntity(new BlockPos(x,80,8)).asInstanceOf[TileBarrel]
        def assertItem(stack:ItemStack,item:Item,meta:Int,count:Int,label:String):Unit =
            assert(stack.getItem == item && stack.getItemDamage == meta && stack.getCount == count &&
                stack.hasTagCompound && stack.getTagCompound.getString("legacy_fixture") == label,
                s"Unexpected $label barrel contents: ${stack.serializeNBT()}")

        val bulk = tile(4)
        val empty = tile(8)
        val pearls = tile(12)
        assert(bulk != null && empty != null && pearls != null,"A legacy Barrel did not load")
        assert(empty.isEmpty && empty.getStoredAmount == 0,"An empty legacy Barrel gained contents")
        assert(bulk.amountStored == 8064 && bulk.getStoredAmount == (if reloaded then 8192 else 8191))
        assertItem(bulk.getStackInSlot(0),Items.DYE,4,if reloaded then 64 else 63,"bulk")
        assertItem(bulk.getStackInSlot(1),Items.DYE,4,64,"bulk")
        assert(pearls.getStackInSlot(0).isEmpty && pearls.amountStored == (if reloaded then 19 else 35) &&
            pearls.getStoredAmount == (if reloaded then 35 else 51))
        assertItem(pearls.getStackInSlot(1),Items.ENDER_PEARL,0,16,"pearls")
        if !reloaded then {
            val extra = bulk.getStackInSlot(1).copy()
            extra.setCount(2)
            assert(bulk.importStack(extra) == 1 && extra.getCount == 1 && bulk.getStoredAmount == 8192,
                "The migrated Barrel did not accept exactly its remaining space")
            assertItem(pearls.decrStackSize(1,16),Items.ENDER_PEARL,0,16,"pearls")
            assert(pearls.getStoredAmount == 35,"Extraction from the migrated reserve lost or duplicated items")
        }
        println(s"PROJECTRED_LEGACY_BARREL_WORLD_PASS lapis=${bulk.getStoredAmount} pearls=${pearls.getStoredAmount} reloaded=$reloaded")
    }

    def run(world:WorldServer,reloaded:Boolean):Unit = {
        retrogen(world,reloaded)
        barrel(world,reloaded)
    }
}
