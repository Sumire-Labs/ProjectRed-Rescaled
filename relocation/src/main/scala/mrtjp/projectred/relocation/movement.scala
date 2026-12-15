/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.relocation

import java.util.{ArrayList as JAList}

import codechicken.lib.data.{MCDataInput, MCDataOutput}
import codechicken.lib.packet.PacketCustom
import mrtjp.core.math.MathLib
import mrtjp.core.world.WorldLib
import mrtjp.projectred.RelocationConfig
import mrtjp.projectred.api.{IConditionallyMovable, IMovementCallback, IMovementDescriptor, IRelocationAPI}
import net.minecraft.client.Minecraft
import net.minecraft.init.Blocks
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.{AxisAlignedBB,BlockPos, ChunkPos}
import net.minecraft.world.{NextTickListEntry, World, WorldServer}
import net.minecraftforge.common.DimensionManager
import net.minecraftforge.fml.relauncher.{Side, SideOnly}

import scala.jdk.CollectionConverters.*
import scala.collection.immutable.HashSet
import scala.collection.mutable.{HashMap as MHashMap, Set as MSet}
import scala.ref.WeakReference

object MovementManager
{
    val serverRelocations:MHashMap[Int, WorldStructs] = MHashMap()
    val clientRelocations:MHashMap[Int, WorldStructs] = MHashMap()

    def relocationMap(isClient:Boolean):MHashMap[Int, WorldStructs] =
        if isClient then clientRelocations else serverRelocations

    def isValidWorld(w:World) = w != null && w.provider != null

    def getWorldStructs(w:World):WorldStructs =
        relocationMap(w.isRemote).getOrElseUpdate(w.provider.getDimension, new WorldStructs)

    def getEnclosedStructure(w:World, pos:BlockPos):BlockStruct =
        getWorldStructs(w).structs.find(_.contains(pos)).orNull

    def getWorld(dim:Int, isClient:Boolean):World =
        if !isClient then DimensionManager.getWorld(dim)
        else getClientWorld(dim)

    @SideOnly(Side.CLIENT)
    private def getClientWorld(dim:Int):World =
    {
        val w = Minecraft.getMinecraft.world
        if w != null && w.provider.getDimension == dim then w else null
    }

    def isMoving(w:World, pos:BlockPos):Boolean = getWorldStructs(w).contains(pos)

    def isAdjacentToMoving(w:World, pos:BlockPos):Boolean = getWorldStructs(w).isAdjacentTo(pos)

    def writeDesc(w:World, chunks:Set[ChunkPos], out:MCDataOutput):Boolean =
    {
        var send = false
        for s <- getWorldStructs(w).structs if s.getChunks.exists(chunks.contains) do {
            send = true
            out.writeShort(s.id)
            s.writeDesc(out)
        }
        if send then out.writeShort(Short.MaxValue)
        send
    }

    def readDesc(w:World, in:MCDataInput):Unit =
    {
        var id = in.readUShort()
        while id != Short.MaxValue do {
            val struct = new BlockStruct
            struct.id = id
            struct.readDesc(in)
            addStructToWorld(w, struct)
            id = in.readUShort()
        }
    }

    def read(w:World, in:MCDataInput, key:Int):Unit = key match {
        case 1 =>
            val struct = new BlockStruct
            struct.id = in.readUShort()
            struct.readDesc(in)
            addStructToWorld(w, struct)
            for b <- struct.allBlocks do //rerender all moving blocks
                w.markBlockRangeForRenderUpdate(b, b)
        case 2 =>
            val id = in.readUShort()
            getWorldStructs(w).structs.find(_.id == id) match {
                case Some(struct) => clientCycleMove(w, struct)
                case None => // The reference tolerates execution for an unknown/stale structure.
            }
        case 3 =>
            val id = in.readUShort()
            getWorldStructs(w).structs.find(_.id == id).foreach { struct =>
                getWorldStructs(w).removeStruct(struct)
                struct.cancel(w)
                for b <- struct.allBlocks do w.markBlockRangeForRenderUpdate(b,b)
            }
        case _ => throw new RuntimeException(s"DC: Packet with ID $key was not handled. " +
                s"Skipped ${in.asInstanceOf[PacketCustom].array().length} bytes.")
    }

    private def sendStruct(w:World, struct:BlockStruct):Unit =
    {
        val out = RelocationSPH.getStream(w, struct.getChunks, 1)
        out.writeShort(struct.id)
        struct.writeDesc(out)
        RelocationSPH.forceSendData()
    }

    private def sendCycle(w:World, struct:BlockStruct):Unit =
    {
        RelocationSPH.getStream(w, struct.getChunks, 2).writeShort(struct.id)
        RelocationSPH.forceSendData()
    }

    private def addStructToWorld(w:World, b:BlockStruct):Unit =
    {
        getWorldStructs(w).addStruct(b)
        b.onAdded(w)
    }

    def tryStartMove(w:World, blocks:Set[BlockPos], moveDir:Int, speed:Double, c:IMovementCallback):Boolean =
    {
        if w.isRemote || moveDir<0 || moveDir>5 || !java.lang.Double.isFinite(speed) || speed<=0 || speed>=1 || blocks.isEmpty then return false
        if blocks.size > RelocationConfig.moveLimit then return false
        val direction=EnumFacing.VALUES(moveDir)
        if blocks.exists(b=> isMoving(w,b) || isMoving(w,b.offset(direction))) then return false

        val map = MHashMap[(Int, Int), MSet[Int]]()
        for b <- blocks do
            map.getOrElseUpdate(MathLib.normal(b, moveDir), MSet.empty) += MathLib.basis(b, moveDir)

        val shift = if (moveDir & 1) == 1 then 1 else -1
        val rowB = Set.newBuilder[BlockRow]
        for normal <- map.keys do {
            val line = map(normal).toIndexedSeq
            val sline = if shift == 1 then line.sorted else line.sorted(using Ordering[Int].reverse)
            for (basis, size) <- MathLib.splitLine(sline, shift) do {
                val c = MathLib.rhrAxis(moveDir, normal, basis + shift)
                rowB += new BlockRow(c, EnumFacing.byIndex(moveDir), size)
            }
        }

        val rows = rowB.result()
        if rows.size>65535 || rows.exists(_.size>65535) then return false
        if rows.exists(!_.canMove(w)) then return false

        val struct = new BlockStruct
        struct.id = BlockStruct.claimID()
        struct.speed = speed
        struct.rows = rows
        struct.callback = WeakReference(c)
        addStructToWorld(w, struct)
        sendStruct(w, struct)

        true
    }

    def onTick(isClient:Boolean): Unit =
    {
        for dim<-relocationMap(isClient).keys.toVector do {
            val world=getWorld(dim,isClient)
            if world!=null then onWorldTick(world)
        }
    }

    def onWorldTick(w:World):Unit = {
        relocationMap(w.isRemote).get(w.provider.getDimension).foreach { ws=>
            ws.pushAll()
            for bs<-ws.structs do bs.pushEntities(w,bs.progress,bs.progressDelta)
            if !w.isRemote then for s<-ws.removeFinished() do {
                if s.rows.forall(_.canFinish(w)) then {
                    cycleMove(w,s)
                    sendCycle(w,s)
                } else {
                    s.cancel(w)
                    RelocationSPH.getStream(w,s.getChunks,3).writeShort(s.id)
                    RelocationSPH.forceSendData()
                }
            }
        }
    }

    def onWorldUnload(w:World): Unit =
    {
        relocationMap(w.isRemote).remove(w.provider.getDimension).foreach(_.structs.foreach(_.cancel(w)))
    }

    def onChunkUnload(w:World,chunk:ChunkPos):Unit = {
        if w.isRemote then return
        relocationMap(false).get(w.provider.getDimension).foreach { ws =>
            for s<-ws.structs if s.getChunks.contains(chunk) do {
                ws.removeStruct(s)
                s.cancel(w)
                RelocationSPH.getStream(w,s.getChunks,3).writeShort(s.id)
                RelocationSPH.forceSendData()
            }
        }
    }

    private def clientCycleMove(w:World, struct:BlockStruct): Unit =
    {
        getWorldStructs(w).removeStruct(struct)
        struct.pushEntities(w,1.0,math.max(0D,1D-struct.progress))
        cycleMove(w, struct)
    }

    private def cycleMove(w:World, struct:BlockStruct): Unit =
    {
        struct.doMove(w)
        // Silent storage writes bypass Chunk#setBlockState's height-map maintenance.
        // Refresh columns before post-move hooks query the relocated tiles' surroundings.
        for (((x,z),column) <- struct.allBlocks.groupBy(b=>(b.getX,b.getZ))) do
            w.getChunk(column.head).relightBlock(x&15,column.map(_.getY).max+1,z&15)
        struct.postMove(w)
        struct.endMove(w)

        rescheduleTicks(w, struct.preMoveBlocks, struct.allBlocks, struct.moveDir)

        val changes = MSet[BlockPos]()
        for r <- struct.rows do r.cacheChanges(w, changes)
        for bc <- changes do w.neighborChanged(bc, Blocks.AIR, bc) // FIXME: Update source block?
        for pos<-struct.allBlocks do w.checkLight(pos)
        for chunk<-struct.getChunks do w.getChunk(chunk.x,chunk.z).setModified(true)

        if w.isRemote then for b <- struct.allBlocks do {
            Minecraft.getMinecraft.renderGlobal.markBlockRangeForRenderUpdate(
                b.getX, b.getY, b.getZ,
                b.getX, b.getY, b.getZ
            )
        }
    }

    private def rescheduleTicks(world:World, blocks:Set[BlockPos], allBlocks:Set[BlockPos], dir:EnumFacing): Unit =
    {
        world match {
            case world:WorldServer =>
                val hash = world.pendingTickListEntriesHashSet
                val tree = world.pendingTickListEntriesTreeSet
                val list = world.pendingTickListEntriesThisTick

                val isOptifine = world.getClass.getName == "WorldServerOF"
                val chunks = allBlocks.map(b => world.getChunk(b)).filter(_ != null)

                val scheduledTicks = chunks.flatMap(ch => world.getPendingBlockUpdates(ch, !isOptifine)
                        .asInstanceOf[JAList[NextTickListEntry]] match {
                    case null => HashSet[NextTickListEntry]()
                    case tList => tList.asScala.toSet
                })

                if isOptifine then for tick <- scheduledTicks do {
                    tree.remove(tick)
                    hash.remove(tick)
                    list.remove(tick)
                }

                for tick <- scheduledTicks do {
                    val bc = tick.position
                    if blocks(bc) then {
                        tick.position = bc.offset(dir)
                    }
                }

                for tick <- scheduledTicks do if !hash.contains(tick) then {
                    hash.add(tick)
                    tree.add(tick)
                }
            case _ =>
        }
    }

    def getConditionallyMovable(w:World, pos:BlockPos):IConditionallyMovable = {
        val b = w.getBlockState(pos).getBlock
        if b.isInstanceOf[IConditionallyMovable] then return b.asInstanceOf[IConditionallyMovable]

        val te = w.getTileEntity(pos)
        if te != null && te.isInstanceOf[IConditionallyMovable] then
            return te.asInstanceOf[IConditionallyMovable]

        if te != null && te.hasCapability(IRelocationAPI.CONDITIONALLY_MOVABLE_CAPABILITY, null) then
            return te.getCapability(IRelocationAPI.CONDITIONALLY_MOVABLE_CAPABILITY, null)

        null
    }
}

class WorldStructs
{
    var structs:Set[BlockStruct] = Set.empty

    def isEmpty:Boolean = structs.isEmpty

    def nonEmpty:Boolean = !isEmpty

    def contains(pos:BlockPos):Boolean = structs.exists(_.contains(pos))

    def isAdjacentTo(pos:BlockPos):Boolean = structs.exists(_.isAdjacentTo(pos))

    def structContaining(pos:BlockPos) = structs.find(_.contains(pos))

    def addStruct(b:BlockStruct):Unit =
    {
        structs = structs.filterNot(_.id==b.id)+b
    }

    def pushAll():Unit =
    {
        structs.foreach(_.push())
    }

    def removeFinished():Set[BlockStruct] =
    {
        val finished = structs.filter(_.isFinished)
        structs = structs.filterNot(_.isFinished)
        finished
    }

    def removeStruct(s:BlockStruct):Unit =
    {
        structs -= s
    }

    def clear(): Unit =
    {
        structs = Set.empty
    }

    def getChunks:Set[ChunkPos] =
    {
        structs.flatMap(_.getChunks)
    }
}

object BlockStruct
{
    private var maxID = 0

    def claimID():Int =
    {
        if maxID < 32765 then maxID += 1 //little less than Short.MaxValue (reserved for terminator)
        else maxID = 0
        maxID
    }
}

/**
  * Status shared between a structure and its descriptors. It holds no reference back to the
  * structure, so a descriptor can report the final status after the structure is collected.
  */
final class MoveStatusRef
{
    @volatile var status:IMovementDescriptor.MovementStatus = IMovementDescriptor.MovementStatus.PENDING_START
}

class MoveDesc(b:WeakReference[BlockStruct], statusRef:MoveStatusRef) extends IMovementDescriptor
{
    def this(b:WeakReference[BlockStruct]) = this(b, b match {
        case WeakReference(s:BlockStruct) => s.statusRef
        case _ => null
    })
    def this(b:BlockStruct) = this(new WeakReference(b), b.statusRef)

    override def getStatus:IMovementDescriptor.MovementStatus =
        if statusRef != null then statusRef.status else IMovementDescriptor.MovementStatus.UNKNOWN

    override def isMoving:Boolean = b match {
        case WeakReference(b:BlockStruct) => !b.isFinished
        case _ => false
    }

    override def getProgress:Double = b match {
        case WeakReference(b:BlockStruct) => b.progress
        case _ => -1
    }

    override def getSize:Int = b match {
        case WeakReference(b:BlockStruct) => b.allBlocks.size
        case _ => 0
    }
}

class BlockStruct
{
    var id:Int = -1
    var speed:Double = 1 / 16D
    var rows:Set[BlockRow] = Set.empty
    var callback:WeakReference[IMovementCallback] = WeakReference(null)

    var progress = 0.0D
    var progressDelta = 0.0D
    private var cancelled = false
    val statusRef = new MoveStatusRef

    def status:IMovementDescriptor.MovementStatus = statusRef.status
    private def setStatus(s:IMovementDescriptor.MovementStatus):Unit = statusRef.status = s

    lazy val allBlocks:Set[BlockPos] = rows.flatMap(_.allBlocks)
    lazy val preMoveBlocks:Set[BlockPos] = rows.flatMap(_.preMoveBlocks)
    lazy val postMoveBlocks:Set[BlockPos] = rows.flatMap(_.postMoveBlocks)

    /** Cells of the blocks that actually move, in their source position. Null for an empty structure. */
    lazy val movingBounds:AxisAlignedBB =
        if preMoveBlocks.isEmpty then null
        else preMoveBlocks.iterator.map(new AxisAlignedBB(_)).reduce(_.union(_))

    /** Current displacement of the moving blocks from their source cells, in blocks along [[moveDir]]. */
    def movedDistance:Double = math.max(0D, math.min(1D, progress))

    lazy val allAdjacentBlocks:Set[BlockPos] = allBlocks.flatMap(b => (0 until 6).map(s => b.offset(EnumFacing.byIndex(s))))

    def moveDir:EnumFacing = rows.head.moveDir

    def contains(pos:BlockPos):Boolean = rows.exists(_.contains(pos))

    def isAdjacentTo(pos:BlockPos):Boolean = allAdjacentBlocks.contains(pos)

    def push(): Unit =
    {
        val next=math.min(1.0,progress+speed)
        progressDelta=next-progress
        progress=next
        if progress>=1.0D && status==IMovementDescriptor.MovementStatus.MOVING then
            setStatus(IMovementDescriptor.MovementStatus.PENDING_FINALIZATION)
    }

    def isFinished:Boolean = cancelled || progress >= 1.0D

    /**
      * Pushes every entity touching the structure once per tick. Rows only report their requests:
      * an entity standing across several rows would otherwise be moved once per row.
      */
    def pushEntities(w:World,progress:Double,delta:Double):Unit = {
        if rows.isEmpty then return
        val pushes=new java.util.LinkedHashMap[net.minecraft.entity.Entity,java.lang.Double]()
        for r<-rows do r.collectPushes(w,progress,delta,pushes)
        BlockRow.applyPushes(moveDir,pushes)
    }

    def cancel(w:World):Unit = {
        cancelled = true
        if status != IMovementDescriptor.MovementStatus.FINISHED then
            setStatus(IMovementDescriptor.MovementStatus.CANCELLED)
        if !w.isRemote then {
            callback match {
                case WeakReference(c) => c.onMovementFinished()
                case _ =>
            }
        }
    }

    def getChunks:Set[ChunkPos] =
    {
        val c = Set.newBuilder[ChunkPos]
        for b <- allBlocks do
            c += new ChunkPos(b.getX >> 4, b.getZ >> 4)
        c.result()
    }

    def onAdded(w:World): Unit =
    {
        setStatus(if progress>=1.0D then IMovementDescriptor.MovementStatus.PENDING_FINALIZATION
            else IMovementDescriptor.MovementStatus.MOVING)
        if !w.isRemote then {
            callback match {
                case WeakReference(c) =>
                    c.setDescriptor(new MoveDesc(this))
                    c.onMovementStarted()
                case _ =>
            }
            for pos<-preMoveBlocks do {
                val controller=MovementManager.getConditionallyMovable(w,pos)
                if controller!=null then controller.onMovementStarted(w,pos,moveDir)
            }
        }
    }

    def doMove(w:World): Unit =
    {
        for r <- rows do r.doMove(w)
    }

    def postMove(w:World): Unit =
    {
        for r <- rows do r.postMove(w)
    }

    def endMove(w:World): Unit =
    {
        for r <- rows do r.endMove(w)
        setStatus(IMovementDescriptor.MovementStatus.FINISHED)
        if !w.isRemote then {
            for pos<-postMoveBlocks do {
                val controller=MovementManager.getConditionallyMovable(w,pos)
                if controller!=null then controller.onMovementFinished(w,pos)
            }
            callback match {
                case WeakReference(c) => c.onMovementFinished()
                case _ =>
            }
        }
    }

    override def equals(obj:Any):Boolean = obj match {
        case that:BlockStruct => id == that.id
        case _ => false
    }
    override def hashCode():Int = id

    def writeDesc(out:MCDataOutput): Unit =
    {
        out.writeFloat(progress.toFloat)
        out.writeFloat(speed.toFloat)
        out.writeShort(rows.size)
        for r <- rows do {
            out.writePos(r.pos)
            out.writeByte(r.moveDir.getIndex)
            out.writeShort(r.size)
        }
    }

    def readDesc(in:MCDataInput): Unit =
    {
        progress = in.readFloat()
        speed = in.readFloat()
        val rb = Set.newBuilder[BlockRow]
        for _ <- 0 until in.readUShort() do
            rb += new BlockRow(in.readPos(), EnumFacing.byIndex(in.readUByte()), in.readUShort())
        rows = rb.result()
    }
}

object BlockRow
{
    def applyPushes(moveDir:EnumFacing,pushes:java.util.Map[net.minecraft.entity.Entity,java.lang.Double]):Unit = {
        val norm=moveDir.getDirectionVec
        for (entity,distance)<-pushes.asScala do
            entity.move(net.minecraft.entity.MoverType.PISTON,norm.getX*distance,norm.getY*distance,norm.getZ*distance)
    }
}

class BlockRow(val pos:BlockPos, val moveDir:EnumFacing, val size:Int)
{
    private var previousProgress=0D
    lazy val allBlocks:IndexedSeq[BlockPos] = 0 to size map { i => pos.offset(moveDir.getOpposite, i) }
    lazy val preMoveBlocks:IndexedSeq[BlockPos] = allBlocks drop 1
    lazy val postMoveBlocks:IndexedSeq[BlockPos] = allBlocks dropRight 1

    lazy val allAdjacent:IndexedSeq[BlockPos] = allBlocks.flatMap(b => (0 until 6).map(s =>
        b.offset(EnumFacing.byIndex(s)))).filterNot(allBlocks.contains)

    def contains(pos:BlockPos):Boolean =
    {
        import MathLib.{basis, normal, shift}

        import math.{max, min}

        if normal(this.pos, moveDir.getIndex) == normal(pos, moveDir.getIndex) then {
            val b1 = basis(this.pos, moveDir.getIndex)
            val b2 = b1 + size * shift(moveDir.getOpposite.getIndex)
            min(b1, b2) to max(b1, b2) contains basis(pos, moveDir.getOpposite.getIndex)
        }
        else false
    }

    def pushEntities(w:World, progress:Double): Unit =
    {
        pushEntities(w,progress,math.max(0D,progress-previousProgress))
    }

    def pushEntities(w:World,progress:Double,delta:Double):Unit = {
        val pushes=new java.util.LinkedHashMap[net.minecraft.entity.Entity,java.lang.Double]()
        collectPushes(w,progress,delta,pushes)
        BlockRow.applyPushes(moveDir,pushes)
    }

    /** Records how far this row wants to push each touching entity; an entity keeps the largest request. */
    def collectPushes(w:World,progress:Double,delta:Double,pushes:java.util.Map[net.minecraft.entity.Entity,java.lang.Double]):Unit = {
        val norm=moveDir.getDirectionVec
        // The reference search includes one trailing cell beyond the source row.
        val bounds=new AxisAlignedBB(preMoveBlocks.head).union(new AxisAlignedBB(pos.offset(moveDir.getOpposite,size+1)))
            .offset(norm.getX*progress,norm.getY*progress,norm.getZ*progress)
        val search=bounds.grow(norm.getX/16D,1/16D,norm.getZ/16D)
        for entity<-w.getEntitiesWithinAABBExcludingEntity(null,search).asScala do {
            val box=entity.getEntityBoundingBox
            val collision=moveDir match {
                case EnumFacing.DOWN => box.maxY-bounds.minY
                case EnumFacing.UP => bounds.maxY-box.minY
                case EnumFacing.NORTH => box.maxZ-bounds.minZ
                case EnumFacing.SOUTH => bounds.maxZ-box.minZ
                case EnumFacing.WEST => box.maxX-bounds.minX
                case EnumFacing.EAST => bounds.maxX-box.minX
            }
            val distance=if bounds.intersects(box) then math.max(collision,delta) else delta
            val known=pushes.get(entity)
            if known==null || known.doubleValue<distance then pushes.put(entity,distance)
        }
        previousProgress=progress
    }

    def canFinish(w:World):Boolean = {
        allBlocks.forall(b=> b.getY>=0 && b.getY<math.min(256,w.getHeight) && w.isBlockLoaded(b)) &&
            MovingTileRegistry.canRunOverBlock(w,pos)
    }

    def canMove(w:World):Boolean =
    {
        if !canFinish(w) then return false

        if !preMoveBlocks.forall { b =>
            val movable = MovementManager.getConditionallyMovable(w, b)
            MovingTileRegistry.canMove(w,b) && (movable == null || movable.isMovable(w,b,moveDir))
        } then return false

        true
    }

    def doMove(w:World): Unit =
    {
        if pos.getY < 0 || pos.getY >= 256 then return

        w.removeTileEntity(pos)
        WorldLib.uncheckedSetBlock(w, pos, Blocks.AIR.getDefaultState) //Remove movement block

        for b <- preMoveBlocks do
            MovingTileRegistry.move(w, b, moveDir)
    }

    def postMove(w:World):Unit =
        for b <- postMoveBlocks do
            MovingTileRegistry.postMove(w, b)

    def endMove(w:World): Unit = {}

    def cacheChanges(w:World, changes:MSet[BlockPos]): Unit =
    {
        for i <- 0 to size do {
            val c = pos.offset(moveDir.getOpposite, i)
            changes += c
            for s <- EnumFacing.VALUES; s1 <- EnumFacing.VALUES if s1 != s.getOpposite do
                changes += c.offset(s).offset(s1)
        }
    }
}
