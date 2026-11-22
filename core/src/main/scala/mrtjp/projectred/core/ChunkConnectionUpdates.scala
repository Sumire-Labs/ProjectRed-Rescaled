package mrtjp.projectred.core

import codechicken.multipart.TileMultipart
import net.minecraft.util.math.{BlockPos, ChunkPos}
import net.minecraft.world.WorldServer
import net.minecraftforge.event.world.{ChunkEvent, WorldEvent}
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import net.minecraftforge.fml.common.gameevent.TickEvent

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

/** Refresh connections after the server has finished loading or removing a chunk. */
object ChunkConnectionUpdates {
    private val pending = mutable.Map.empty[WorldServer, mutable.Set[ChunkPos]]

    private def queue(event: ChunkEvent): Unit = event.getWorld match {
        case world: WorldServer =>
            pending.getOrElseUpdate(world, mutable.LinkedHashSet.empty) += event.getChunk.getPos
        case _ =>
    }

    @SubscribeEvent def chunkLoaded(event: ChunkEvent.Load): Unit = queue(event)
    @SubscribeEvent def chunkUnloaded(event: ChunkEvent.Unload): Unit = queue(event)

    @SubscribeEvent def worldUnloaded(event: WorldEvent.Unload): Unit = event.getWorld match {
        case world: WorldServer => pending.remove(world)
        case _ =>
    }

    @SubscribeEvent def worldTick(event: TickEvent.WorldTickEvent): Unit = event.world match {
        case world: WorldServer if event.phase == TickEvent.Phase.END => flush(world)
        case _ =>
    }

    private[projectred] def flush(world: WorldServer): Unit = pending.remove(world).foreach { changed =>
        val affected = mutable.LinkedHashSet.empty[TConnectableCommons]
        val provider = world.getChunkProvider
        for (origin <- changed; dx <- -1 to 1; dz <- -1 to 1) {
            val chunk = provider.getLoadedChunk(origin.x + dx, origin.z + dz)
            if chunk != null then {
                for ((pos, tile) <- chunk.getTileEntityMap.asScala if touchesChunk(pos, origin)) tile match {
                    case multipart: TileMultipart if !multipart.isInvalid =>
                        affected ++= multipart.partList.collect { case part: TConnectableCommons => part }
                    case _ =>
                }
            }
        }

        def attached(part: TConnectableCommons): Boolean =
            part.tile != null && !part.tile.isInvalid && world.isBlockLoaded(part.pos)

        // Discover both ends before evaluating inputs. This also handles saved zero maps.
        val parts = affected.iterator.filter(attached).toVector
        for (part <- parts if attached(part)) {
            if part.updateInward() then part.onMaskChanged()
        }
        for (part <- parts if attached(part)) part.onChunkConnectionsRefreshed()
    }

    // A gate may inspect through a solid block, and a face wire can cross a diagonal corner.
    private def touchesChunk(pos: BlockPos, chunk: ChunkPos): Boolean = {
        val x = pos.getX - (chunk.x << 4)
        val z = pos.getZ - (chunk.z << 4)
        x >= -2 && x <= 17 && z >= -2 && z <= 17
    }
}
