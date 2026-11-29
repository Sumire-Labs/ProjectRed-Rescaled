package mrtjp.projectred.verification

import codechicken.lib.vec.Rotation
import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.api.ProjectRedAPI
import mrtjp.projectred.core.ChunkConnectionUpdates
import mrtjp.projectred.integration.{BundledGatePart, BusInputPanel, ComboGatePart, GateDefinition, GatePart, SequentialGatePart, Timer}
import mrtjp.projectred.transmission.{BundledCablePart, FramedRedAlloyWirePart, RedAlloyWirePart, WireDef}
import net.minecraft.init.Blocks
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.{World, WorldServer}

object ChunkSignalChecks {
    def run(world: WorldServer): Unit = {
        val clock: World = world
        val start = clock.getTotalWorldTime
        val provider = world.getChunkProvider
        val api = ProjectRedAPI.transmissionAPI
        val boundary = new BlockPos(-1600, 80, 1604)
        val chunkX = boundary.getX >> 4
        val chunkZ = boundary.getZ >> 4
        val left = boundary.west()
        val framed = boundary.south(2)
        val bundled = boundary.south(4)
        val panelPos = bundled.west(2)
        val timerPos = boundary.east(9).south(6)
        val repeaterPos = boundary.east(5).south(6)
        val cornerNearPos = left.south(9)
        val cornerFarPos = cornerNearPos.east().down()
        val supportedPartPos = left.up(4).south(9)
        val wallSupport = supportedPartPos.east()
        val fixture = Seq(left.west(), left, boundary, boundary.east(), framed.west(2), framed.west(), framed,
            panelPos, bundled.west(), bundled, timerPos, repeaterPos, repeaterPos.west(), cornerNearPos, cornerNearPos.west(),
            cornerFarPos, cornerFarPos.up(), supportedPartPos, wallSupport)

        def at(tick: Long): Unit = clock.getWorldInfo.setWorldTotalTime(tick)
        def flush(): Unit = ChunkConnectionUpdates.flush(world)
        def support(pos: BlockPos): Unit = world.setBlockState(pos.down(), Blocks.STONE.getDefaultState, 2)
        def power(pos: BlockPos): Unit = world.setBlockState(pos, Blocks.REDSTONE_BLOCK.getDefaultState, 3)
        def remove(pos: BlockPos): Unit = world.setBlockState(pos, Blocks.AIR.getDefaultState, 2)
        def gate(part: GatePart, id: Int, pos: BlockPos, port: Int, direction: EnumFacing): Unit = {
            val tag = new NBTTagCompound
            tag.setByte("subID", id.toByte)
            tag.setLong("schedTime", -1L)
            if id == GateDefinition.Timer.ordinal then {
                tag.setLong("pelapsed", -1L)
                tag.setInteger("pmax", 38)
            }
            part.load(tag)
            part.setRotation((Rotation.rotationTo(0, direction.getIndex) - port + 2) & 3)
            assert(part.absoluteDir(part.toAbsolute(port)) == direction.getIndex)
            support(pos)
            TileMultipart.addPart(world, pos, part)
        }
        def wire(pos: BlockPos): RedAlloyWirePart = {
            support(pos)
            val part = new RedAlloyWirePart
            part.preparePlacement(1, 0)
            TileMultipart.addPart(world, pos, part)
            part
        }
        def cable(pos: BlockPos): BundledCablePart = {
            support(pos)
            val part = new BundledCablePart
            part.preparePlacement(1, WireDef.BUNDLED_N.meta)
            TileMultipart.addPart(world, pos, part)
            part
        }
        def unload(): Unit = {
            val chunk = provider.getLoadedChunk(chunkX, chunkZ)
            assert(chunk != null)
            provider.queueUnload(chunk)
            provider.tick()
            assert(provider.getLoadedChunk(chunkX, chunkZ) == null, "Fixture chunk was not unloaded by the server provider")
            flush()
            assert(provider.getLoadedChunk(chunkX, chunkZ) == null, "Signal refresh loaded an absent chunk")
        }
        def reload(): Unit = {
            assert(provider.loadChunk(chunkX, chunkZ) != null, "Fixture chunk failed to reload from disk")
            flush()
        }
        def part(pos: BlockPos) = BlockMultipart.getPart(world, pos, 0)

        try {
            fixture.foreach(remove)
            val near = wire(left)
            val far = wire(boundary)
            power(left.west())
            assert(near.getSignal == 255 && far.getSignal == 254)

            val centerNear = new FramedRedAlloyWirePart
            val centerFar = new FramedRedAlloyWirePart
            TileMultipart.addPart(world, framed.west(), centerNear)
            TileMultipart.addPart(world, framed, centerFar)
            power(framed.west(2))
            assert(centerNear.getSignal == 255 && centerFar.getSignal == 254)

            val cornerNear = wire(cornerNearPos)
            val cornerFar = new RedAlloyWirePart
            cornerFar.preparePlacement(EnumFacing.EAST.getIndex, 0)
            TileMultipart.addPart(world, cornerFarPos, cornerFar)
            power(cornerNearPos.west())
            assert(cornerNear.maskConnectsCorner(cornerNear.absoluteRot(EnumFacing.EAST.getIndex)))
            assert(cornerFar.getSignal == 254, "Exterior corner did not carry the neighboring input")

            world.setBlockState(wallSupport, Blocks.STONE.getDefaultState, 2)
            val supportedPart = new RedAlloyWirePart
            supportedPart.preparePlacement(EnumFacing.WEST.getIndex, 0)
            TileMultipart.addPart(world, supportedPartPos, supportedPart)

            val panel = new BundledGatePart
            gate(panel, GateDefinition.BusInputPanel.ordinal, panelPos, 2, EnumFacing.EAST)
            val bus = panel.getLogic[BusInputPanel]
            val nearCable = cable(bundled.west())
            val farCable = cable(bundled)
            bus.pressMask = 0x8001
            panel.onChange()
            at(start + 1)
            panel.update()
            assert(farCable.signal.forall(_ == 0), "Bus Input Panel output changed before its two-tick delay")
            at(start + 2)
            panel.update()
            assert((farCable.signal(15) & 255) > 0 && (farCable.signal(0) & 255) > 0)
            assert(farCable.signal.slice(1, 15).forall(_ == 0), "Bundled channels cross-fed")
            assert(api.containsBundledCable(world,bundled,EnumFacing.DOWN) && api.containsFramedWire(world,framed))
            assert((api.getFramedWireConnectionMask(world,framed) & (1 << EnumFacing.WEST.getIndex)) != 0)
            assert((api.getBundledInput(world,bundled.west(),EnumFacing.EAST)(15) & 255) > 0)

            val timer = new SequentialGatePart
            gate(timer, GateDefinition.Timer.ordinal, timerPos, 0, EnumFacing.EAST)
            val repeater = new ComboGatePart
            gate(repeater, GateDefinition.Repeater.ordinal, repeaterPos, 2, EnumFacing.WEST)
            repeater.setShape(2) // six ticks
            at(start + 12)
            power(repeaterPos.west())
            assert(repeater.schedTime == start + 18)
            assert(timer.getLogic[Timer].pointerValue == 10, s"Timer setup phase: ${timer.getLogic[Timer].pointerValue}")

            // The disk copy still contains three energized wire endpoints and a running timer.
            unload()
            assert(!api.containsBundledCable(world,bundled,EnumFacing.DOWN))
            assert(!api.containsFramedWire(world,framed) && api.getFramedWireConnectionMask(world,framed) == -1)
            assert(api.getBundledInput(world,bundled.west(),EnumFacing.EAST) == null)
            assert(provider.getLoadedChunk(chunkX,chunkZ) == null,"Public wire queries reopened an unloaded chunk")
            println("PROJECTRED_WIRE_QUERY_PASS: loaded parts and signals, no forced chunk load")
            assert(!near.maskConnectsStraight(near.absoluteRot(EnumFacing.EAST.getIndex)))
            assert(!centerNear.maskConnectsOut(EnumFacing.EAST.getIndex))
            assert(!nearCable.maskConnectsStraight(nearCable.absoluteRot(EnumFacing.EAST.getIndex)))
            assert(!cornerNear.maskConnectsCorner(cornerNear.absoluteRot(EnumFacing.EAST.getIndex)))
            supportedPart.onNeighborChanged()
            assert(supportedPart.tile != null, "A wire lost its support solely because the adjacent chunk was unloaded")
            remove(left.west())
            remove(framed.west(2))
            near.onNeighborChanged()
            centerNear.onNeighborChanged()
            bus.pressMask = 0
            panel.onChange()
            at(start + 14)
            panel.update()
            assert(near.getSignal == 0 && centerNear.getSignal == 0 && nearCable.signal.forall(_ == 0))
            assert(provider.getLoadedChunk(chunkX, chunkZ) == null, "Live propagation reopened the neighboring chunk")

            val reloadTime = start + 100
            at(reloadTime)
            reload()
            val resumedTimer = part(timerPos).asInstanceOf[SequentialGatePart]
            val resumedRepeater = part(repeaterPos).asInstanceOf[ComboGatePart]
            assert(resumedTimer ne timer)
            assert(resumedTimer.getLogic[Timer].pointerValue == 10, "Timer counted unloaded time or restored its elapsed time twice")
            assert((resumedTimer.state >> 4) == 0)
            assert((resumedRepeater.state >> 4) == 1, "The overdue scheduled Repeater tick did not run on reload")
            val resumed = part(boundary).asInstanceOf[RedAlloyWirePart]
            val resumedCenter = BlockMultipart.getPart(world, framed, 6).asInstanceOf[FramedRedAlloyWirePart]
            val resumedCable = part(bundled).asInstanceOf[BundledCablePart]
            assert(resumed ne far)
            assert(resumed.getSignal == 0 && resumedCenter.getSignal == 0 && resumedCable.signal.forall(_ == 0),
                "Saved boundary signals survived after their sources changed")
            assert(near.maskConnectsStraight(near.absoluteRot(EnumFacing.EAST.getIndex)))
            assert(centerNear.maskConnectsOut(EnumFacing.EAST.getIndex))
            assert(cornerNear.maskConnectsCorner(cornerNear.absoluteRot(EnumFacing.EAST.getIndex)))
            val resumedCorner = BlockMultipart.getPart(world, cornerFarPos, EnumFacing.WEST.getIndex).asInstanceOf[RedAlloyWirePart]
            assert(resumedCorner.getSignal == 254, "Exterior corner did not reconnect after reload")

            at(reloadTime + 27)
            resumedTimer.update()
            assert((resumedTimer.state >> 4) == 0)
            at(reloadTime + 28)
            resumedTimer.update()
            assert((resumedTimer.state >> 4) == 0xB)
            at(reloadTime + 29)
            resumedTimer.update()
            assert((resumedTimer.state >> 4) == 0xB)
            at(reloadTime + 30)
            resumedTimer.update()
            assert((resumedTimer.state >> 4) == 0)

            // A border source disappears from the loaded neighbor and returns on the next load.
            power(boundary.east())
            assert(near.getSignal == 254)
            remove(wallSupport)
            unload()
            assert(near.getSignal == 0, "The loaded half of the wire kept power from the unloaded half")
            reload()
            assert(near.getSignal == 254, "The reloaded wire did not drive the already-loaded neighbor")
            assert(supportedPart.tile == null, "Reload failed to detect that a previously unloaded support block was removed")
        } finally {
            fixture.foreach { pos =>
                remove(pos)
                remove(pos.down())
            }
            at(start)
            flush()
        }
        println("PROJECTRED_CHUNK_SIGNALS_PASS: disk reload, face/framed/bundled edges, no chunk load from propagation, Timer phase and overdue Repeater")
    }
}
