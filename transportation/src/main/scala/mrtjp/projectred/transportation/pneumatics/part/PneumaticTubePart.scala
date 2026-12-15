package mrtjp.projectred.transportation.pneumatics.part

import codechicken.lib.data.{MCDataInput, MCDataOutput}
import codechicken.lib.raytracer.CuboidRayTraceResult
import codechicken.lib.render.CCRenderState
import codechicken.lib.vec.Vector3
import mrtjp.core.inventory.{CapWrapper, InvWrapper}
import mrtjp.core.item.ItemKey
import mrtjp.projectred.api.IConnectable
import mrtjp.projectred.core.{TCenterConnectable, TSwitchPacket}
import mrtjp.projectred.ProjectRedCore
import mrtjp.projectred.transportation.{PneumaticSounds, PneumaticTubeRenderer, RenderPipe, SubcorePipePart}
import mrtjp.projectred.transportation.pneumatics.{ClientLink, ClientLinkCache, GraphContainer, GraphNode, PneumaticExitPathfinder, PneumaticGraph, PneumaticTransport, PneumaticTransportContainer, PneumaticTransportDevice, PneumaticTransportMode}
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.{TileEntity, TileEntityChest}
import net.minecraft.util.{EnumFacing, EnumHand, ITickable}
import net.minecraft.util.text.TextComponentTranslation
import mrtjp.projectred.core.LegacySaveMigration
import net.minecraft.inventory.{IInventory, ISidedInventory}
import codechicken.multipart.TMultiPart
import net.minecraftforge.items.{CapabilityItemHandler, VanillaDoubleChestItemHandler}
import net.minecraftforge.items.wrapper.SidedInvWrapper
import net.minecraftforge.fml.relauncher.{Side, SideOnly}
import net.minecraft.client.Minecraft
import mrtjp.core.fx.ParticleAction.*

class PneumaticTubePart(val legacySource:String = "") extends SubcorePipePart with TCenterConnectable with TSwitchPacket with ITickable with PneumaticTransportContainer with GraphContainer
:
    private val transport = new PneumaticTransport(this)
    private val graphNode = new GraphNode(this)
    private val linkCache = new ClientLinkCache
    private var lastRoundRobinDir = -1
    private var linkCallbacksSetup = false
    private var recovery:NBTTagCompound = null
    private var hasRecovery = false
    private var rerouteAfterLoad = false
    private var refreshAfterJoin = false
    private var previousConnections = 0
    private var previousEndpoints = 0
    private val previousTubes = new Array[PneumaticTubePart](6)

    def loadRecovery(tag:NBTTagCompound):Unit =
        recovery = if tag.hasKey(LegacySaveMigration.Key,10) then tag.getCompoundTag(LegacySaveMigration.Key).copy() else null
        hasRecovery = recovery != null

    override def getItem:ItemStack =
        val stack = super.getItem
        if recovery != null then
            val tag = new NBTTagCompound
            tag.setTag(LegacySaveMigration.Key,recovery.copy())
            stack.setTagCompound(tag)
        stack

    override def activate(player:EntityPlayer, hit:CuboidRayTraceResult, held:ItemStack, hand:EnumHand):Boolean =
        if !hasRecovery || !held.isEmpty then false
        else
            if !world.isRemote && recovery != null then
                val items = recovery.getTagList("recovered_items",10)
                val remaining = LegacySaveMigration.withdraw(items,player)
                recovery.setTag("recovered_items",remaining)
                tile.markDirty()
                player.sendMessage(new TextComponentTranslation("message.projectred.migration.transport",Int.box(remaining.tagCount)))
            true

    override def getPneumaticTransport = transport
    override def getGraphNode = graphNode
    override def topology = PneumaticGraph.forWorld(world)
    private def neighborLoaded(side:Int):Boolean = world != null && world.isBlockLoaded(posOfStraight(side))

    private def connections:Int = connMap & 0x3F

    private def refreshTopology():Unit =
        val current = connections
        var endpoints = 0
        var changed = previousConnections != current
        for side <- 0 until 6 do
            val tube = connectedTube(side)
            if tube ne previousTubes(side) then
                previousTubes(side) = tube
                changed = true
            if tube == null && hasEndpointOnSide(side) then endpoints |= 1 << side
        if changed || endpoints != previousEndpoints then graphNode.markLinksChanged()

        val closed = previousConnections & ~current
        previousConnections = current
        previousEndpoints = endpoints
        if closed != 0 then
            val removed = transport.removePayloadsWhere { payload =>
                // The 1.12 input field stores travel direction, opposite the inlet.
                val arm = if payload.isPassedHalfWay then payload.getOutputSide else payload.getInputSide ^ 1
                if arm < 0 || arm >= 6 || (closed & (1 << arm)) == 0 || !neighborLoaded(arm) then false
                else
                    LegacySaveMigration.dropStacks(world, pos, payload.getItemStack)
                    true
            }
            removed.foreach(sendPayloadRemoved)

    override def getStraight(side:Int):TMultiPart =
        if neighborLoaded(side) then super.getStraight(side) else null
    override def requiresActiveNode:Boolean =
        var connectedTubes = 0
        for side <- 0 until 6 if maskConnects(side) do
            getStraight(side) match
                case _:PneumaticTubePart =>
                    connectedTubes += 1
                case _ if hasEndpointOnSide(side) =>
                    return true
                case _ =>

        // Junctions are graph nodes; straight two-way tube segments are
        // redundant and are traversed by GraphLinkPathfinder.
        connectedTubes > 2

    private def hasEndpointOnSide(side:Int):Boolean =
        canPropagate(side) && !getStraight(side).isInstanceOf[PneumaticTubePart] && discoverStraightOverride(side)

    override def onNodeChanged(linksChanged:Boolean, stateChanged:Boolean):Unit =
        ProjectRedCore.log.debug("Pneumatic node changed pos={} server={} linksChanged={} stateChanged={} active={}",
            pos, !world.isRemote, linksChanged, stateChanged, graphNode.isActive)
        if !world.isRemote then
            if linksChanged then sendCurrentLinkUpdate()
            else if stateChanged then
                linkCache.setActive(graphNode.isActive)
                val out = getWriteStreamOf(13)
                linkCache.writeStateUpdate(out)
    override def getLinkWeight = 1

    override def canPropagate(dir:Int):Boolean = maskConnects(dir) && neighborLoaded(dir)

    override def getNodeTowards(dir:Int):GraphContainer = connectedTube(dir)

    private def connectedTube(dir:Int):PneumaticTubePart =
        if !maskConnectsOut(dir) then null
        else getStraight(dir) match
            case tube:PneumaticTubePart if tube.maskConnectsOut(dir ^ 1) => tube
            case _ => null

    override def getPipeType = mrtjp.projectred.transportation.PipeDefs.PNEUMATICTUBE

    override def save(tag:NBTTagCompound): Unit =
        super.save(tag)
        tag.setByte("last_dir",lastRoundRobinDir.toByte)
        transport.save(tag)
        if recovery != null then tag.setTag(LegacySaveMigration.Key,recovery.copy())
        tag.setBoolean("migration_reroute",rerouteAfterLoad)

    override def load(tag:NBTTagCompound): Unit =
        mrtjp.projectred.transportation.LegacyTransportMigration.convertPart(tag,legacySource)
        super.load(tag)
        meta = 66.toByte
        loadRecovery(tag)
        rerouteAfterLoad = tag.getBoolean("migration_reroute")
        lastRoundRobinDir = if tag.hasKey("last_dir") then tag.getByte("last_dir") else -1
        transport.load(tag)

    override def writeDesc(packet:MCDataOutput): Unit =
        super.writeDesc(packet)
        transport.writeDesc(packet)
        linkCache.writeDesc(packet)
        packet.writeBoolean(hasRecovery)

    override def readDesc(packet:MCDataInput): Unit =
        super.readDesc(packet)
        transport.readDesc(packet)
        linkCache.readDesc(packet)
        hasRecovery = packet.readBoolean()

    override def read(packet:MCDataInput, key:Int) = key match
        case 10 => transport.readPayloadUpdate(packet)
        case 11 => transport.readPayloadRemove(packet)
        case 12 =>
            ProjectRedCore.log.debug("Pneumatic client received link packet pos={}", pos)
            if world.isRemote then linkCache.readLinkUpdate(packet)
        case 13 =>
            ProjectRedCore.log.debug("Pneumatic client received state packet pos={}", pos)
            if world.isRemote then linkCache.readStateUpdate(packet)
        case _ => super.read(packet, key)

    override def update(): Unit =
        if !world.isRemote && refreshAfterJoin then
            refreshAfterJoin = false
            if updateInward() then onMaskChanged() else refreshTopology()
        if !world.isRemote && rerouteAfterLoad then
            updateInward()
            updateOutward()
            onMaskChanged()
            transport.getPayloads.filter(_.getProgress >= 115).foreach(setOutputDirection)
            rerouteAfterLoad = false
            tile.markDirty()
        if transport.tick() && !world.isRemote then tile.markDirty()
        if !world.isRemote then graphNode.onTick()

    @SideOnly(Side.CLIENT)
    override def doStaticTessellation(pos:Vector3, ccrs:CCRenderState): Unit =
        PneumaticTubeRenderer.render(clientConnMap,getIcon(0),pos.translation(),ccrs)

    @SideOnly(Side.CLIENT)
    override def doDynamicTessellation(pos:Vector3, frame:Float, ccrs:CCRenderState): Unit =
        RenderPipe.renderPneumaticItemFlow(this, pos, frame, ccrs)

    // 1.21.1 BaseTubePart.getStrength: tubes break at 1.25/30, a little slower than legacy pipes.
    override def getStrength(player:EntityPlayer, hit:CuboidRayTraceResult) = 1.25f/30f

    override def getDrops = super.getDrops

    override def onRemoved(): Unit =
        if !world.isRemote then
            graphNode.onRemoved()
            for payload <- transport.getPayloads.toSeq do
                val stack = payload.getItemStack
                if !stack.isEmpty then
                    LegacySaveMigration.dropStacks(world,pos,stack)
        super.onRemoved()

    override def canConnectPart(part:IConnectable, side:Int) = part match
        case _:PneumaticTubePart => true
        case device:PneumaticTransportDevice => device.canConnectTube(side ^ 1)
        case _ => false

    override def discoverStraightOverride(side:Int):Boolean =
        if !neighborLoaded(side) then return false
        world.getTileEntity(posOfStraight(side)) match
            case device:PneumaticTransportDevice => device.canConnectTube(side ^ 1)
            case inventory:ISidedInventory => inventory.getSlotsForFace(EnumFacing.VALUES(side ^ 1)).nonEmpty
            case _:TileEntityChest => true
            case target => wrapInventoryFace(target,EnumFacing.VALUES(side ^ 1)) != null

    override def setOutputDirection(payload:PneumaticTubePayload): Unit =
        if world.isRemote then return
        val input = payload.getInputSide ^ 1
        val connected = (0 until 6).foldLeft(0) { (mask, side) =>
            if (connections & (1 << side)) != 0 && neighborLoaded(side) then mask | (1 << side) else mask
        }
        if connected == 0 then
            payload.resetOutput()
            return

        val inbound = if input >= 0 && input < 6 then connected & (1 << input) else 0
        val exits = connected & ~inbound
        if Integer.bitCount(connected) == 1 || Integer.bitCount(exits) == 1 then
            payload.setOutputSide(Integer.numberOfTrailingZeros(if exits != 0 then exits else connected))
            return

        val table = graphNode.getRouteTable
        val route = new PneumaticExitPathfinder(this, table, payload, exits).result().exitDirMask
        // If nothing ahead can take the payload, prefer a reachable return over
        // an arbitrary branch that can keep it circulating around a loop.
        val returnRoute = if route == 0 && inbound != 0 then
            new PneumaticExitPathfinder(this, table, payload, inbound).result().exitDirMask else 0
        val choices = if route != 0 then route else if returnRoute != 0 then returnRoute else exits
        payload.setOutputSide(if Integer.bitCount(choices) == 1 then Integer.numberOfTrailingZeros(choices)
            else chooseRoundRobin(choices))

    private def chooseRoundRobin(mask:Int):Int =
        var side = lastRoundRobinDir
        side = (side + 1) % 6
        while (mask & (1 << side)) == 0 do
            side = (side + 1) % 6
        lastRoundRobinDir = side
        side

    override def onPayloadAdded(id:Int, payload:PneumaticTubePayload):Unit =
        if !world.isRemote then
            tile.markDirty()
            val out = getWriteStreamOf(10)
            transport.writePayloadUpdate(out, id, payload)

    override def onPayloadChanged(id:Int, payload:PneumaticTubePayload): Unit =
        if !world.isRemote then
            tile.markDirty()
            val out = getWriteStreamOf(10)
            transport.writePayloadUpdate(out, id, payload)

    override def onPayloadReachedOutput(id:Int, payload:PneumaticTubePayload):Boolean =
        if world.isRemote then return false
        val previousSide = payload.getOutputSide
        if previousSide < 0 || previousSide >= 6 then setOutputDirection(payload)
        val side = payload.getOutputSide
        if side < 0 || side >= 6 || !neighborLoaded(side) then
            if previousSide != side then onPayloadChanged(id, payload)
            return false
        if !maskConnectsOut(side) then
            LegacySaveMigration.dropStacks(world, pos, payload.getItemStack)
            return true
        getStraight(side) match
            case next:PneumaticTubePart if next.maskConnectsOut(side ^ 1) =>
                next.insertTransitPayload(side, payload)
                true
            case _ =>
                val target = world.getTileEntity(posOfStraight(side))
                target match
                    case device:PneumaticTransportDevice if device.insertPayload(side ^ 1, payload) => true
                    case _ =>
                        insertIntoInventory(side, payload) match
                            case true => true
                            case false =>
                                bouncePayload(id, payload)
                                false

    override def onPayloadRemoved(id:Int, payload:PneumaticTubePayload):Unit =
        if !world.isRemote then sendPayloadRemoved(id)

    private def sendPayloadRemoved(id:Int):Unit =
        tile.markDirty()
        getWriteStreamOf(11).writeInt(id)

    override def canItemEnterTube(payload:PneumaticTubePayload, side:Int):Boolean =
        if payload.isCorrupted || side < 0 || side >= 6 || !canPropagate(side ^ 1) then false
        else
            val exits = (connMap & 0x3F) & ~(1 << (side ^ 1))
            if exits == 0 then false
            else
                val routes = new PneumaticExitPathfinder(this, graphNode.getRouteTable, payload, exits, Seq(PneumaticTransportMode.PASSIVE_NORMAL)).result()
                routes.exitDirMask != 0

    override def canItemExitTube(payload:PneumaticTubePayload, side:Int, mode:PneumaticTransportMode):Boolean =
        canItemExitEndpoint(payload, side, mode) || getStraight(side).isInstanceOf[PneumaticTubePart]

    def canItemExitEndpoint(payload:PneumaticTubePayload, side:Int, mode:PneumaticTransportMode):Boolean =
        if !neighborLoaded(side) || !maskConnects(side) then false
        else getStraight(side) match
            case _:PneumaticTubePart => false
            case _ =>
                world.getTileEntity(posOfStraight(side)) match
                    case device:PneumaticTransportDevice => device.canAcceptPayload(side ^ 1, payload, mode)
                    case _ =>
                        val inventory = getInventoryTarget(side)
                        inventory != null && inventory.hasSpaceForItem(ItemKey.get(payload.getItemStack))

    private def getInventoryTarget(side:Int):InvWrapper =
        if !neighborLoaded(side) then return null
        val face = EnumFacing.VALUES(side ^ 1)
        world.getTileEntity(posOfStraight(side)) match
            case inventory:ISidedInventory =>
                new CapWrapper(new SidedInvWrapper(inventory,face))
            case chest:TileEntityChest =>
                wrapLoadedChest(chest)
            case target =>
                wrapInventoryFace(target,face)

    private def wrapInventoryFace(target:TileEntity, face:EnumFacing):InvWrapper =
        if target == null then return null
        val capability = CapabilityItemHandler.ITEM_HANDLER_CAPABILITY
        val handler = target.getCapability(capability,face)
        if handler != null then
            return if handler.getSlots > 0 then new CapWrapper(handler) else null

        target match
            // A legacy IInventory without any item capability has no per-face
            // configuration. An inventory exposing one may disable individual sides.
            case inventory:IInventory if !target.hasCapability(capability,null) &&
                !EnumFacing.VALUES.exists(side => target.hasCapability(capability,side)) =>
                InvWrapper.wrap(inventory)
            case _ => null

    private def wrapLoadedChest(chest:TileEntityChest):InvWrapper =
        // Forge's automatic search can load neighboring chunks. Resolve only a loaded partner.
        EnumFacing.HORIZONTALS.reverseIterator.flatMap { facing =>
            val adjacent = chest.getPos.offset(facing)
            if world.isBlockLoaded(adjacent) && world.getBlockState(adjacent).getBlock == chest.getBlockType then
                world.getTileEntity(adjacent) match
                    case other:TileEntityChest =>
                        val mainIsUpper = facing.getAxisDirection == EnumFacing.AxisDirection.POSITIVE
                        val handler = new VanillaDoubleChestItemHandler(chest,other,mainIsUpper)
                        Some(new CapWrapper(handler))
                    case _ => None
            else None
        }.nextOption().getOrElse(InvWrapper.wrap(chest))

    private def bouncePayload(id:Int, payload:PneumaticTubePayload):Unit =
        val oldInput = payload.getInputSide
        val oldOutput = payload.getOutputSide
        // Direction fields are stored relative to the tube connection. Reverse both
        // sides so the failed endpoint is excluded on the next midpoint search.
        payload.setInputSide(oldOutput ^ 1)
        payload.setOutputSide(oldInput ^ 1)
        payload.resetProgress()
        onPayloadChanged(id, payload)

    private def insertIntoInventory(side:Int, payload:PneumaticTubePayload):Boolean =
        val inventory = getInventoryTarget(side)
        if inventory == null then return false

        val stack = payload.getItemStack
        val inserted = inventory.injectItem(ItemKey.get(stack), stack.getCount)
        if inserted <= 0 then return false

        stack.shrink(inserted)
        if stack.isEmpty then true
        else
            payload.setItemStack(stack)
            false

    override def onWorldJoin():Unit =
        super.onWorldJoin()
        if world.isRemote then
            if !linkCallbacksSetup then
                linkCache.removedLinksCallback = Some(onLinksRemoved)
                linkCache.addedLinksCallback = Some(onLinksAdded)
                linkCallbacksSetup = true
        else
            refreshAfterJoin = true
            graphNode.markLinksChanged()

    override def onWorldSeparate():Unit =
        if world != null && !world.isRemote then graphNode.markLinksChanged()
        super.onWorldSeparate()

    private def sendCurrentLinkUpdate():Unit =
        linkCache.setLinks(graphNode.getLinks)
        linkCache.setActive(graphNode.isActive)
        val out = getWriteStreamOf(12)
        linkCache.writeLinkUpdate(out)

    override def onAdded():Unit =
        super.onAdded()
        if !world.isRemote then
            graphNode.onAdded()

    override def onPartChanged(part:TMultiPart):Unit =
        super.onPartChanged(part)
        if !world.isRemote then refreshTopology()

    override def onNeighborChanged():Unit =
        super.onNeighborChanged()
        if !world.isRemote then refreshTopology()

    override def onMaskChanged():Unit =
        super.onMaskChanged()
        if !world.isRemote then refreshTopology()

    override def onChunkConnectionsRefreshed():Unit = refreshTopology()

    private def insertTransitPayload(side:Int, payload:PneumaticTubePayload):Boolean =
        payload.resetProgress()
        payload.resetOutput()
        payload.setInputSide(side)
        payload.setSpeed(12)
        transport.addPayload(payload)
        true

    override def insertPayload(side:Int, payload:PneumaticTubePayload):Boolean =
        if !canItemEnterTube(payload, side) then false
        else
            insertTransitPayload(side, payload)

    @SideOnly(Side.CLIENT)
    private def onLinksAdded(added:Seq[ClientLink]):Unit =
        if added.nonEmpty then
            world.playSound(pos.getX + 0.5D, pos.getY + 0.5D, pos.getZ + 0.5D,
                PneumaticSounds.pressurize, net.minecraft.util.SoundCategory.BLOCKS,
                0.7F + world.rand.nextFloat * 0.3F, 1.0F, false)
        for lnk <- added do spawnLinkParticle(lnk, 10)

    @SideOnly(Side.CLIENT)
    private def onLinksRemoved(removed:Seq[ClientLink]):Unit =
        if removed.nonEmpty then
            world.playSound(pos.getX + 0.5D, pos.getY + 0.5D, pos.getZ + 0.5D,
                PneumaticSounds.depressurize, net.minecraft.util.SoundCategory.BLOCKS,
                0.7F + world.rand.nextFloat * 0.3F, 1.0F, false)
        for lnk <- removed do spawnLinkParticle(lnk, 5)

    @SideOnly(Side.CLIENT)
    private def spawnLinkParticle(link:ClientLink, duration:Int):Unit =
        ProjectRedCore.log.debug("Pneumatic client spawning smoke pos={} segments={} duration={}",
            pos, link.segments.size, duration)
        val points = link.getPointListFor(pos)
        val particle = new PneumaticSmokeParticle(world, points)
        particle.setRBGColorF(0.7f, 0.7f, 0.7f)
        particle.setAlphaF(0.0f)
        particle.setMaxAge((duration + 6) * 20)
        particle.runAction(sequence(
            changeAlphaTo(0.7, 1),
            changeAlphaTo(0.0, duration),
            kill()
        ))
        Minecraft.getMinecraft.effectRenderer.addEffect(particle)
