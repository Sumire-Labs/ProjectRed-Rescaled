package mrtjp.projectred.verification

import codechicken.lib.packet.PacketCustom
import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.core.inventory.TInventory
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.core.ChunkConnectionUpdates
import mrtjp.projectred.expansion.TileItemImporter
import mrtjp.projectred.transportation.{PipeDefs, PressureTube, ResistanceTube}
import mrtjp.projectred.transportation.pneumatics.*
import mrtjp.projectred.transportation.pneumatics.part.*
import net.minecraft.init.{Blocks,Items}
import net.minecraft.inventory.ISidedInventory
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.{TileEntity, TileEntityChest}
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.{AxisAlignedBB, BlockPos}
import net.minecraft.world.WorldServer
import net.minecraft.world.storage.ThreadedFileIOBase
import net.minecraftforge.common.capabilities.Capability
import net.minecraftforge.items.CapabilityItemHandler.ITEM_HANDLER_CAPABILITY
import net.minecraftforge.items.ItemStackHandler
import scala.collection.mutable
import scala.jdk.CollectionConverters.*

object PneumaticChecks {
    class Probe extends PneumaticTransportContainer {
        val transport = new PneumaticTransport(this)
        var onExit:PneumaticTubePayload => Boolean = _ => false
        def getPneumaticTransport = transport
        def setOutputDirection(payload:PneumaticTubePayload):Unit = payload.setOutputSide(5)
        def onPayloadAdded(id:Int,payload:PneumaticTubePayload):Unit = ()
        def onPayloadChanged(id:Int,payload:PneumaticTubePayload):Unit = ()
        def onPayloadRemoved(id:Int,payload:PneumaticTubePayload):Unit = ()
        def onPayloadReachedOutput(id:Int,payload:PneumaticTubePayload):Boolean = onExit(payload)
        def canItemEnterTube(payload:PneumaticTubePayload,side:Int):Boolean = true
        def canItemExitTube(payload:PneumaticTubePayload,side:Int,mode:PneumaticTransportMode):Boolean = true
        def insertPayload(side:Int,payload:PneumaticTubePayload):Boolean = { transport.addPayload(payload); true }
    }
    def run(world:WorldServer):Unit = {
        transportChecks()
        val touched = mutable.Set.empty[BlockPos]
        def chest(pos:BlockPos):TileEntityChest = {
            touched += pos
            world.setBlockState(pos,Blocks.CHEST.getDefaultState,3)
            world.getTileEntity(pos).asInstanceOf[TileEntityChest]
        }
        def tube(pos:BlockPos):PneumaticTubePart = {
            touched += pos
            val part = new PneumaticTubePart
            part.preparePlacement(5,PipeDefs.PNEUMATICTUBE.meta)
            TileMultipart.addPart(world,pos,part)
            part
        }
        def count(inv:TileEntityChest,item:net.minecraft.item.Item):Int =
            (0 until inv.getSizeInventory).map(inv.getStackInSlot).filter(_.getItem == item).map(_.getCount).sum
        def fill(inv:TileEntityChest):Unit =
            for i <- 0 until inv.getSizeInventory do inv.setInventorySlotContents(i,new ItemStack(Blocks.STONE,64))
        def tick(tubes:Seq[PneumaticTubePart],n:Int = 120):Unit =
            for _ <- 0 until n do tubes.foreach(_.update())
        def line(start:BlockPos):(TileEntityChest,Vector[PneumaticTubePart],TileEntityChest) = {
            val source = chest(start)
            val destination = chest(start.add(4,0,0))
            val pipes = (1 to 3).map(x => tube(start.add(x,0,0))).toVector
            pipes.foreach(_.onNeighborChanged())
            (source,pipes,destination)
        }
        def placeImporter(pos:BlockPos):TileItemImporter = {
            touched += pos
            world.setBlockState(pos, ProjectRedExpansion.machine2.getStateFromMeta(1), 3)
            val tile = world.getTileEntity(pos).asInstanceOf[TileItemImporter]
            tile.setSide(EnumFacing.EAST.getIndex)
            tile
        }
        def branded(item:net.minecraft.item.Item, amount:Int, label:String):ItemStack = {
            val stack = new ItemStack(item, amount)
            stack.getOrCreateSubCompound("PneumaticChecks").setString("cargo", label)
            stack
        }
        def largeNetwork():Unit = {
            val base = new BlockPos(-1210, 94, 1660)
            val source = placeImporter(base)
            val primary = chest(base.add(49,0,0))
            val secondary = chest(base.add(49,0,7))
            val coordinates = (1 to 48).map(_ -> 0) ++ (3 to 48).map(_ -> 7) ++
                (3 to 45 by 6).flatMap(x => (1 to 6).map(x -> _))
            val pipes = coordinates.map { (x,z) => (x,z) -> tube(base.add(x,0,z)) }.toMap
            val entry = pipes(1 -> 0)
            val mainEnd = pipes(48 -> 0)
            val branchEnd = pipes(48 -> 7)
            val routes = entry.getGraphNode.getRouteTable
            assert(routes.getPathsTo(mainEnd.getGraphNode).head.weight == 47)
            assert(routes.getPathsTo(branchEnd.getGraphNode).head.weight == 54)
            assert(routes.routes.size >= 16 && pipes.size > 130)
            pipes.values.foreach(_.onNeighborChanged())
            assert(entry.getGraphNode.getRouteTable eq routes, "Non-topological updates rebuilt the large route table")

            def send(stack:ItemStack):Unit = {
                source.itemStorage.add(stack.copy())
                source.exportBuffer()
                assert(source.itemStorage.isEmpty, "Large network did not accept a reachable delivery")
            }
            val first = branded(Items.GOLD_INGOT, 7, "main")
            send(first)
            tick(pipes.values.toVector, 1450)
            assert(primary.getStackInSlot(0).getTagCompound == first.getTagCompound &&
                count(primary, Items.GOLD_INGOT) == 7 && count(secondary, Items.GOLD_INGOT) == 0)
            val cursor = new NBTTagCompound
            entry.save(cursor)
            assert(cursor.getByte("last_dir") == -1, "A deterministic passage advanced the round-robin cursor")

            world.setBlockToAir(base.add(12,0,0))
            val remaining = coordinates.filterNot(_ == (12 -> 0)).map(pipes).toVector
            val detour = entry.getGraphNode.getRouteTable
            assert((detour ne routes) && detour.getPathsTo(mainEnd.getGraphNode).head.weight == 61,
                "Severing the main branch did not yield the longer route to the same endpoint")
            val next = branded(Items.IRON_INGOT, 11, "shortest-after-cut")
            send(next)
            tick(remaining, 1500)
            assert(count(secondary, Items.IRON_INGOT) == 11 && count(primary, Items.IRON_INGOT) == 0)

            fill(secondary)
            val around = branded(Items.DIAMOND, 9, "detour")
            send(around)
            tick(remaining, 1650)
            assert(count(primary, Items.DIAMOND) == 9 && primary.getStackInSlot(1).getTagCompound == around.getTagCompound,
                "Full secondary endpoint prevented delivery around the broken branch")

            val returned = branded(Items.EMERALD, 5, "backstuff")
            send(returned)
            fill(primary)
            tick(remaining, 3200)
            val buffer = source.itemStorage.peek
            assert(buffer != null && source.itemStorage.backlogged && buffer.getItemStack.getCount == 5 &&
                buffer.getItemStack.getTagCompound == returned.getTagCompound,
                "Blocked cargo did not return intact through the branched network")
            assert(remaining.forall(_.getPneumaticTransport.getPayloads.isEmpty))
            println(s"PROJECTRED_PNEUMATIC_LARGE_PASS: ${pipes.size} tubes, weighted exits, open detour and intact backstuff return")
        }
        def chunkChecks():Unit = {
            val border = new BlockPos(-1408, 98, 1700)
            val chunkX = border.getX >> 4
            val chunkZ = border.getZ >> 4
            val provider = world.getChunkProvider
            val source = placeImporter(border.west(3))
            val edgeSource = placeImporter(border.west().south(6))
            val destination = chest(border.east(3))
            chest(border.east(3).south(6))
            val near = Vector(tube(border.west(2)), tube(border.west()))
            val far = (0 to 2).map(x => tube(border.east(x))).toVector
            (0 to 2).foreach(x => tube(border.east(x).south(6)))
            val entry = near.head
            val edge = near.last
            val sky = new AxisAlignedBB(border.west(4), border.east(4).south(8)).grow(1)
            def itemEntities = world.getEntitiesWithinAABB(classOf[net.minecraft.entity.item.EntityItem], sky).asScala
                .filterNot(_.isDead).toVector
            val existingItems = itemEntities.toSet
            def getTube(pos:BlockPos):PneumaticTubePart = BlockMultipart.getPart(world, pos, 6).asInstanceOf[PneumaticTubePart]
            def cargo(tube:PneumaticTubePart):Option[PneumaticTubePayload] = tube.getPneumaticTransport.getPayloads.headOption
            def until(predicate: => Boolean):Unit = {
                var budget = 100
                while !predicate && budget > 0 do {
                    tick(near ++ far, 1)
                    budget -= 1
                }
                assert(predicate, "Cargo did not reach the selected side of the chunk border")
            }
            val gold = branded(Items.GOLD_INGOT, 13, "near-boundary")
            assert(entry.insertPayload(5, new PneumaticTubePayload(gold.copy())))
            until(cargo(edge).exists(p => p.getProgress > 127 && p.getOutputSide == 5))
            val diamond = branded(Items.DIAMOND, 3, "on-disk")
            val onDisk = new PneumaticTubePayload(diamond.copy())
            onDisk.setSpeed(12)
            onDisk.setInputSide(5)
            onDisk.setOutputSide(5)
            onDisk.setProgress(180)
            far.head.getPneumaticTransport.addPayload(onDisk)
            assert(entry.getGraphNode.getRouteTable.getPathsTo(far.last.getGraphNode).nonEmpty)
            ChunkConnectionUpdates.flush(world)

            provider.queueUnload(provider.getLoadedChunk(chunkX, chunkZ))
            provider.tick()
            ChunkConnectionUpdates.flush(world)
            assert(provider.getLoadedChunk(chunkX, chunkZ) == null)
            assert(!edge.maskConnectsOut(5) && entry.getGraphNode.getRouteTable.getPathsTo(far.last.getGraphNode).isEmpty)
            assert(!entry.insertPayload(5, new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT))),
                "A stale route admitted new cargo into an unloaded chunk")
            val queued = branded(Items.EMERALD, 2, "queued-across-unload")
            edgeSource.itemStorage.add(queued.copy())
            edgeSource.exportBuffer()
            assert(edgeSource.itemStorage.peek.getItemStack.getTagCompound == queued.getTagCompound)
            tick(near, 650)
            assert(provider.getLoadedChunk(chunkX, chunkZ) == null, "Transport or export loaded a missing chunk")
            assert(cargo(edge).exists(p => p.getProgress == 255 && p.getItemStack.getCount == 13 &&
                p.getItemStack.getTagCompound == gold.getTagCompound))
            assert(source.itemStorage.isEmpty, "Waiting cargo returned to the source queue")
            assert(itemEntities.forall(existingItems.contains), "Waiting cargo was dropped as an entity")

            // Anvil removes the pending entry before it finishes writing the region file.
            ThreadedFileIOBase.getThreadedIOInstance().waitForFinish()
            assert(provider.loadChunk(chunkX, chunkZ) != null)
            ChunkConnectionUpdates.flush(world)
            val reloaded = (0 to 2).map(x => getTube(border.east(x))).toVector
            assert(reloaded.forall(_ != null), "The region file did not restore the tubes across the border")
            assert((reloaded.head ne far.head) && cargo(reloaded.head).exists(_.getProgress == 180))
            assert(edge.maskConnectsOut(5) && entry.getGraphNode.getRouteTable.getPathsTo(reloaded.last.getGraphNode).nonEmpty)
            edgeSource.exportBuffer()
            assert(edgeSource.itemStorage.isEmpty)
            tick(near ++ reloaded ++ (0 to 2).map(x => getTube(border.east(x).south(6))), 150)
            val inv = world.getTileEntity(border.east(3)).asInstanceOf[TileEntityChest]
            assert(count(inv, Items.GOLD_INGOT) == 13 && count(inv, Items.DIAMOND) == 3 && destination.ne(inv))
            assert((0 until inv.getSizeInventory).map(inv.getStackInSlot).filterNot(_.isEmpty).map(_.getTagCompound).toSet ==
                Set(gold.getTagCompound, diamond.getTagCompound))

            val cuts = branded(Items.IRON_INGOT, 4, "severed")
            assert(entry.insertPayload(5, new PneumaticTubePayload(cuts.copy())))
            for _ <- 0 until 35 do if !cargo(edge).exists(_.getProgress > 127) then tick(near, 1)
            assert(cargo(edge).exists(_.getProgress > 127))
            world.setBlockToAir(border)
            val drops = itemEntities.filter(e => !existingItems.contains(e) && e.getItem.getTagCompound == cuts.getTagCompound)
            assert(drops.map(_.getItem.getCount).sum == 4 && cargo(edge).isEmpty,
                "Closing a loaded arm did not release its in-flight cargo exactly once")
            drops.foreach(_.setDead())
            println("PROJECTRED_PNEUMATIC_CHUNKS_PASS: disk reload, bounded waits, queued export, live reconnection and loaded-arm drops")
        }
        try {
            val start = new BlockPos(40,80,8)
            val (source,pipes,destination) = line(start)
            val gold = new ItemStack(Items.GOLD_INGOT,7)
            val marker = new NBTTagCompound
            marker.setString("marker","pneumatic")
            gold.setTagCompound(marker)
            val chunk = world.getChunk(start.add(1,0,0))
            chunk.setModified(false)
            assert(pipes.head.insertPayload(5,new PneumaticTubePayload(gold.copy())),"New tube refused a reachable inventory")
            assert(chunk.needsSaving(false),"New payload did not mark its chunk dirty")
            val inFlight = new NBTTagCompound
            pipes.head.save(inFlight)
            pipes.head.onWorldSeparate()
            pipes.head.load(inFlight)
            pipes.head.onWorldJoin()
            assert(pipes.head.getPneumaticTransport.getPayloads.map(_.getItemStack.getCount).sum == 7,
                "World re-entry changed the in-flight payload")
            tick(pipes)
            assert(count(destination,Items.GOLD_INGOT) == 7 && count(source,Items.GOLD_INGOT) == 0)
            assert(destination.getStackInSlot(0).getTagCompound == marker,"Pneumatic transport lost item NBT")
            assert(pipes.forall(_.getPneumaticTransport.getPayloads.isEmpty))

            val doubleStart = new BlockPos(-1428,82,1887)
            val (doubleSource,doublePipes,nearHalf) = line(doubleStart)
            val farHalf = chest(doubleStart.east(4).north())
            fill(nearHalf)
            val unloadedNeighbor = doubleStart.east(4).south()
            val provider = world.getChunkProvider
            val adjacentX = unloadedNeighbor.getX >> 4
            val adjacentZ = unloadedNeighbor.getZ >> 4
            Option(provider.getLoadedChunk(adjacentX,adjacentZ)).foreach(provider.queueUnload)
            provider.tick()
            assert(!world.isBlockLoaded(unloadedNeighbor),"Chest neighbor fixture is still loaded")
            val doubleCargo = branded(Items.GOLD_INGOT,11,"double-chest")
            assert(doublePipes.head.insertPayload(5,new PneumaticTubePayload(doubleCargo.copy())),
                "Tube did not find room in the far half of a double chest")
            assert(!world.isBlockLoaded(unloadedNeighbor),"Chest lookup reopened an unloaded neighbor")
            tick(doublePipes)
            assert(!world.isBlockLoaded(unloadedNeighbor),"Double-chest delivery reopened an unloaded neighbor")
            assert(count(farHalf,Items.GOLD_INGOT) == 11 && ItemStack.areItemStacksEqual(farHalf.getStackInSlot(0),doubleCargo))
            assert(count(doubleSource,Items.GOLD_INGOT) == 0 && count(nearHalf,Items.GOLD_INGOT) == 0 &&
                doublePipes.forall(_.getPneumaticTransport.getPayloads.isEmpty))
            println("PROJECTRED_PNEUMATIC_DOUBLE_CHEST_PASS: routed tagged cargo to the far half without loading the adjacent chunk")

            val near = chest(start.add(2,0,1))
            pipes.foreach(_.onNeighborChanged())
            assert(pipes.head.insertPayload(5,new PneumaticTubePayload(new ItemStack(Items.GOLD_INGOT,3))))
            tick(pipes)
            assert(count(near,Items.GOLD_INGOT) == 3 && count(destination,Items.GOLD_INGOT) == 7,"Graph routing ignored the nearer exit")
            val north = chest(start.add(2,0,-1))
            pipes.foreach(_.onNeighborChanged())
            for _ <- 0 until 2 do assert(pipes.head.insertPayload(5,new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT))))
            tick(pipes)
            assert(count(near,Items.IRON_INGOT) == 1 && count(north,Items.IRON_INGOT) == 1,"Equal exits did not receive round-robin payloads")
            val saved = new NBTTagCompound
            pipes(1).save(saved)
            val restored = new PneumaticTubePart
            restored.load(saved)
            val savedAgain = new NBTTagCompound
            restored.save(savedAgain)
            assert(saved.hasKey("last_dir") && saved.getByte("last_dir") == savedAgain.getByte("last_dir"),"Tube reload lost round-robin state")

            fill(near); fill(north); fill(destination)
            near.setInventorySlotContents(0,new ItemStack(Items.IRON_INGOT,63))
            north.setInventorySlotContents(0,new ItemStack(Items.IRON_INGOT,63))
            assert(pipes.head.insertPayload(5,new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT,5))))
            tick(pipes,240)
            assert(count(near,Items.IRON_INGOT) == 64 && count(north,Items.IRON_INGOT) == 64 && count(source,Items.IRON_INGOT) == 3,
                "Partial insertion/bounce lost items or retried the same full exit")
            near.setInventorySlotContents(0,ItemStack.EMPTY)
            assert(pipes.head.insertPayload(5,new PneumaticTubePayload(new ItemStack(Items.DIAMOND,5))))
            fill(near); fill(source)
            tick(pipes)
            assert(pipes.flatMap(_.getPneumaticTransport.getPayloads).map(_.getItemStack.getCount).sum == 5,
                "Items vanished when every destination became full")
            source.setInventorySlotContents(0,ItemStack.EMPTY)
            tick(pipes,240)
            assert(count(source,Items.DIAMOND) == 5 && pipes.forall(_.getPneumaticTransport.getPayloads.isEmpty))

            val deviceStart = new BlockPos(56,80,8)
            val (_,devicePipes,deviceOut) = line(deviceStart)
            world.setBlockState(deviceStart,mrtjp.projectred.ProjectRedExpansion.machine2.getStateFromMeta(1),3)
            val importer = world.getTileEntity(deviceStart).asInstanceOf[mrtjp.projectred.expansion.TileItemImporter]
            importer.setSide(5)
            devicePipes.foreach(_.onNeighborChanged())
            importer.itemStorage.add(gold.copy())
            importer.exportBuffer()
            tick(devicePipes)
            assert(importer.itemStorage.isEmpty && count(deviceOut,Items.GOLD_INGOT) == 7,"Existing importer could not export into the new tubes")
            importer.powered = true
            val back = new PneumaticTubePayload(new ItemStack(Items.EMERALD,9))
            assert(importer.canAcceptPayload(5,back,PneumaticTransportMode.PASSIVE_BACKSTUFF))
            assert(importer.insertPayload(5,back))
            val oldQueueSave = new NBTTagCompound
            importer.save(oldQueueSave)
            val reloadedImporter = new mrtjp.projectred.expansion.TileItemImporter
            reloadedImporter.load(oldQueueSave)
            assert(reloadedImporter.itemStorage.poll().getItemStack.getCount == 9 && reloadedImporter.itemStorage.isEmpty,
                "Pneumatic device adapter changed the existing queue format")

            val returnStart = new BlockPos(80,80,8)
            val (_,returnPipes,returnDestination) = line(returnStart)
            world.setBlockState(returnStart,mrtjp.projectred.ProjectRedExpansion.machine2.getStateFromMeta(1),3)
            val returnImporter = world.getTileEntity(returnStart).asInstanceOf[mrtjp.projectred.expansion.TileItemImporter]
            returnImporter.setSide(5)
            val alternate = chest(returnStart.add(1,0,1))
            returnPipes.foreach(_.onNeighborChanged())
            val returning = new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT))
            returning.setInputSide(4)
            returnPipes.head.setOutputDirection(returning)
            assert(returning.getOutputSide == 3,"Backstuff was preferred over an available ordinary destination")
            fill(alternate)
            returnPipes.head.setOutputDirection(returning)
            assert(returning.getOutputSide == 4,"Returning payload was not routed into an available backstuff buffer")
            returnImporter.itemStorage.add(new ItemStack(Items.IRON_INGOT,5))
            returnImporter.exportBuffer()
            assert(returnImporter.itemStorage.isEmpty)
            fill(returnDestination)
            tick(returnPipes,240)
            assert(!returnImporter.itemStorage.isEmpty && returnImporter.itemStorage.peek.getItemStack.getCount == 5 &&
                returnImporter.itemStorage.backlogged && returnPipes.forall(_.getPneumaticTransport.getPayloads.isEmpty),
                "Blocked delivery did not return intact to its importer")
            assert(!returnPipes.head.insertPayload(5,new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT))),
                "New input was accepted with only backstuff destinations available")

            val sidedStart = new BlockPos(64,80,8)
            val (sidedSource,sidedPipes,_) = line(sidedStart)
            fill(sidedSource)
            class RejectWest extends TileEntityChest with ISidedInventory {
                def getSlotsForFace(side:EnumFacing):Array[Int] = Array(0)
                def canInsertItem(slot:Int,stack:ItemStack,side:EnumFacing):Boolean = side != EnumFacing.WEST
                def canExtractItem(slot:Int,stack:ItemStack,side:EnumFacing):Boolean = true
            }
            world.setTileEntity(sidedStart.add(4,0,0),new RejectWest)
            sidedPipes.foreach(_.onNeighborChanged())
            assert(!sidedPipes.head.insertPayload(5,new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT))),
                "Pneumatic routing bypassed sided insertion restrictions")
            class CapabilityEndpoint extends TileEntity {
                val items = new ItemStackHandler(1)
                private val closed = new ItemStackHandler(0)
                var face = EnumFacing.NORTH
                var faceClosed = false
                override def hasCapability(cap:Capability[?],side:EnumFacing):Boolean =
                    if cap == ITEM_HANDLER_CAPABILITY then side == null || side == face
                    else super.hasCapability(cap,side)
                override def getCapability[T](cap:Capability[T],side:EnumFacing):T =
                    if cap == ITEM_HANDLER_CAPABILITY then
                        ITEM_HANDLER_CAPABILITY.cast[T](if side == null then items else if side != face then null else if faceClosed then closed else items)
                    else super.getCapability(cap,side)
            }
            class HybridEndpoint extends CapabilityEndpoint with TInventory {
                override protected val storage = Array.fill(1)(ItemStack.EMPTY)
                override def getInventoryStackLimit = 64
                override def getName = "hybrid_test_inventory"
                override def getDisplayName = super[TInventory].getDisplayName
            }
            val capStart = new BlockPos(96,85,8)
            val (capSource,capPipes,_) = line(capStart)
            val hybrid = new HybridEndpoint
            world.setTileEntity(capStart.east(4),hybrid)
            capPipes.foreach(_.onNeighborChanged())
            val hybridCargo = branded(Items.IRON_INGOT,6,"capability-face")
            assert(!capPipes.head.insertPayload(5,new PneumaticTubePayload(hybridCargo.copy())),
                "Tube bypassed the disabled face of an IInventory with a sided capability")
            hybrid.face = EnumFacing.WEST
            capPipes.foreach(_.onNeighborChanged())
            assert(capPipes.head.insertPayload(5,new PneumaticTubePayload(hybridCargo.copy())))
            tick(capPipes)
            assert(hybrid.isEmpty && ItemStack.areItemStacksEqual(hybrid.items.getStackInSlot(0),hybridCargo),
                "Tube delivered to a raw inventory instead of its face capability")

            val capOnly = new CapabilityEndpoint
            capOnly.face = EnumFacing.WEST
            world.setTileEntity(capStart.east(4),capOnly)
            capPipes.foreach(_.onNeighborChanged())
            val blockedCargo = branded(Items.GOLD_INGOT,5,"face-closed-in-flight")
            assert(capPipes.head.insertPayload(5,new PneumaticTubePayload(blockedCargo.copy())))
            capOnly.faceClosed = true
            tick(capPipes,240)
            assert(capOnly.items.getStackInSlot(0).isEmpty && ItemStack.areItemStacksEqual(capSource.getStackInSlot(0),blockedCargo) &&
                capPipes.forall(_.getPneumaticTransport.getPayloads.isEmpty),
                "Closing a face redirected a payload into its unrestricted capability instead of returning it")

            val importPos = capStart.east(8)
            val capImporter = placeImporter(importPos)
            chest(importPos.east())
            chest(importPos.west())
            val capSupply = new CapabilityEndpoint
            val supplied = branded(Items.DIAMOND,7,"capability-source")
            capSupply.items.setStackInSlot(0,supplied.copy())
            world.setTileEntity(importPos.west(),capSupply)
            assert(!capImporter.importInv() && ItemStack.areItemStacksEqual(capSupply.items.getStackInSlot(0),supplied))
            capSupply.face = EnumFacing.EAST
            assert(capImporter.importInv())
            val extracted = capImporter.itemStorage.poll().getItemStack
            assert(extracted.getCount == 1 && extracted.getTagCompound == supplied.getTagCompound &&
                capSupply.items.getStackInSlot(0).getCount == 6,"Importer did not use the requested face's item handler")
            println("PROJECTRED_INVENTORY_CAPABILITY_PASS: hybrid and capability-only faces, returns and Importer extraction")

            val oldPressure = mrtjp.projectred.transportation.TransportationProxy.createPart(PipeDefs.PRESSURETUBE.partname,false)
            val oldResistance = mrtjp.projectred.transportation.TransportationProxy.createPart(PipeDefs.RESISTANCETUBE.partname,false)
            assert(oldPressure.isInstanceOf[PneumaticTubePart] && oldResistance.isInstanceOf[PneumaticTubePart],"Legacy tube aliases did not create modern tubes")
            largeNetwork()
            chunkChecks()
        } finally touched.toSeq.reverse.foreach(world.setBlockToAir)
    }

    private def transportChecks():Unit = {
        val source = new Probe
        val oversized = new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT,1000))
        val oversizedTag = new NBTTagCompound
        oversized.save(oversizedTag)
        val oversizedCopy = new PneumaticTubePayload
        oversizedCopy.load(oversizedTag)
        assert(oversizedCopy.getItemStack.getCount == 1000,"Tube NBT truncated an oversized stack count")
        for i <- 0 until 300 do {
            val payload = new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT,if i == 0 then 1000 else i%64+1))
            payload.setInputSide(5); payload.setOutputSide(3); payload.setSpeed(12); payload.setProgress(17)
            source.transport.addPayload(payload)
        }
        val packet = new PacketCustom("PRVerification",1)
        source.transport.writeDesc(packet)
        val incoming = new PacketCustom(packet.copy())
        val client = new Probe
        client.transport.readDesc(incoming)
        assert(client.transport.getPayloads.size == 300,"Description truncated a tube with more than 255 payloads")
        assert(client.transport.getPayloads.map(_.getItemStack.getCount).sum == source.transport.getPayloads.map(_.getItemStack.getCount).sum)
        val saved = new NBTTagCompound
        source.transport.save(saved)
        client.transport.load(saved); client.transport.load(saved)
        assert(client.transport.getPayloads.size == 300 && client.transport.getPayloads.forall(_.getProgress == 17))
        incoming.release(); packet.release()
        val reentrant = new Probe
        val first = new PneumaticTubePayload(new ItemStack(Items.IRON_INGOT))
        first.setProgress(254); first.setSpeed(12)
        reentrant.transport.addPayload(first)
        reentrant.onExit = _ => {
            val added = new PneumaticTubePayload(new ItemStack(Items.GOLD_INGOT))
            added.setProgress(254); added.setSpeed(12)
            reentrant.transport.addPayload(added)
            true
        }
        reentrant.transport.tick()
        assert(reentrant.transport.getPayloads.size == 1 && reentrant.transport.getPayloads.head.getItemStack.getItem == Items.GOLD_INGOT)
        assert(reentrant.transport.getPayloads.head.getProgress == 254,"Payload callback insertion was ticked immediately")
    }
}
