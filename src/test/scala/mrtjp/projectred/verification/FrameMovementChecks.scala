package mrtjp.projectred.verification

import codechicken.lib.packet.PacketCustom
import mrtjp.projectred.{ProjectRedExpansion,ProjectRedRelocation}
import mrtjp.projectred.api.{IMovementCallback,IMovementDescriptor}
import mrtjp.projectred.expansion.{TMotorTile,TileFrameActuator,TileFrameMotor}
import mrtjp.projectred.relocation.*
import net.minecraft.init.{Blocks,Items}
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntityChest
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.{BlockPos,ChunkPos}
import net.minecraft.world.{World,WorldServer}

object FrameMovementChecks {
    class Controller extends TileEntityChest with mrtjp.projectred.api.IConditionallyMovable {
        var start:BlockPos=null
        var end:BlockPos=null
        def isMovable(world:World,pos:BlockPos)=true
        override def isMovable(world:World,pos:BlockPos,direction:EnumFacing)=direction==EnumFacing.EAST
        override def onMovementStarted(world:World,pos:BlockPos,direction:EnumFacing):Unit={start=pos}
        override def onMovementFinished(world:World,pos:BlockPos):Unit={end=pos}
    }
    class Callback extends IMovementCallback {
        var descriptor:IMovementDescriptor=null
        var started=0
        var finished=0
        def setDescriptor(d:IMovementDescriptor):Unit={descriptor=d}
        def onMovementStarted():Unit={started+=1}
        def onMovementFinished():Unit={finished+=1}
    }
    def run(world:WorldServer):Unit = {
        val clock:World=world
        val time=clock.getTotalWorldTime
        val origin=new BlockPos(64,90,64)
        val savedMovers=MovingTileRegistry.blockMetaMap
        def step():Unit = {
            clock.getWorldInfo.setWorldTotalTime(clock.getTotalWorldTime+1)
            MovementManager.onTick(false)
        }
        def clear():Unit = {
            MovementManager.onWorldUnload(world)
            for x<- -4 to 6;y<- -3 to 3;z<- -4 to 4 do world.setBlockToAir(origin.add(x,y,z))
        }
        try {
            // Real blocks and tile inventory survive movement in every direction.
            for direction<-EnumFacing.VALUES do {
                clear()
                world.setBlockState(origin,Blocks.CHEST.getDefaultState,3)
                val stack=new ItemStack(Items.DIAMOND,7)
                stack.setStackDisplayName("Moving inventory")
                world.getTileEntity(origin).asInstanceOf[TileEntityChest].setInventorySlotContents(3,stack)
                world.scheduleBlockUpdate(origin,Blocks.CHEST,200,2)
                val callback=new Callback
                assert(MovementManager.tryStartMove(world,Set(origin),direction.ordinal,1/16D,callback))
                // The reference descriptor includes each row's destination in its size/cost.
                assert(callback.started==1 && callback.descriptor.getSize==2,"Descriptor size differs from the reference row footprint")
                for _<-0 until 15 do step()
                assert(world.getBlockState(origin).getBlock==Blocks.CHEST,"Move finished before sixteen ticks")
                step()
                val destination=origin.offset(direction)
                assert(world.isAirBlock(origin) && world.getBlockState(destination).getBlock==Blocks.CHEST)
                val restored=world.getTileEntity(destination).asInstanceOf[TileEntityChest].getStackInSlot(3)
                assert(restored.getCount==7 && restored.getDisplayName=="Moving inventory","Moved tile lost inventory/NBT")
                assert(callback.finished==1 && !callback.descriptor.isMoving)
                import scala.jdk.CollectionConverters.*
                val ticks=world.pendingTickListEntriesHashSet.asScala.filter(_.getBlock==Blocks.CHEST).toSeq
                assert(ticks.exists(t=>t.position==destination && t.priority==2),s"Scheduled block update did not move $direction")
                assert(!ticks.exists(_.position==origin))
                ticks.foreach { t=> world.pendingTickListEntriesHashSet.remove(t);world.pendingTickListEntriesTreeSet.remove(t) }
            }

            clear();world.setBlockState(origin,Blocks.STONE.getDefaultState,3)
            MovingTileRegistry.blockMetaMap += Blocks.STONE.getDefaultState -> StaticTileMover
            assert(!MovementManager.tryStartMove(world,Set(origin),5,1/16D,new Callback),"Static mover veto was ignored")
            MovingTileRegistry.blockMetaMap=savedMovers
            for obstruction<-Seq(Blocks.LEAVES.getDefaultState,Blocks.CHEST.getDefaultState) do {
                world.setBlockState(origin.east(),obstruction,3)
                assert(!MovementManager.tryStartMove(world,Set(origin),5,1/16D,new Callback),"Mover replaced a non-replaceable destination")
                assert(world.getBlockState(origin.east())==obstruction)
            }
            world.setBlockState(origin.east(),Blocks.OBSIDIAN.getDefaultState,3)
            assert(!MovementManager.tryStartMove(world,Set(origin),5,1/16D,new Callback))
            for (pos,dir)<-Seq(new BlockPos(64,255,64)->1,new BlockPos(64,0,64)->0) do {
                world.setBlockState(pos,Blocks.STONE.getDefaultState,3)
                assert(!MovementManager.tryStartMove(world,Set(pos),dir,1/16D,new Callback),"World-height boundary accepted a lossy move")
                assert(world.getBlockState(pos).getBlock==Blocks.STONE)
                world.setBlockToAir(pos)
            }
            assert(!MovementManager.tryStartMove(world,Set.empty,5,1/16D,new Callback))
            assert(!MovementManager.tryStartMove(world,Set(origin),6,1/16D,new Callback))

            clear();world.setBlockState(origin,Blocks.CHEST.getDefaultState,3)
            val controller=new Controller
            world.setTileEntity(origin,controller)
            assert(!MovementManager.tryStartMove(world,Set(origin),3,1/16D,new Callback),"Direction-aware controller veto was ignored")
            assert(controller.start==null)
            assert(MovementManager.tryStartMove(world,Set(origin),5,1/16D,new Callback))
            assert(controller.start==origin && controller.end==null)
            for _<-0 until 16 do step()
            assert(controller.end==origin.east() && controller.getPos==origin.east(),"Movement controller finished before its tile reached the destination")

            // A cancelled cross-chunk move does not alter source or destination during animation.
            clear()
            val source=origin.west()
            world.setBlockState(source,Blocks.STONE.getDefaultState,3)
            world.setBlockState(origin.down(),Blocks.STONE.getDefaultState,3)
            world.setBlockState(origin,Blocks.TALLGRASS.getStateFromMeta(2),3)
            val grass=world.getBlockState(origin)
            val cancelled=new Callback
            assert(MovementManager.tryStartMove(world,Set(source),5,1/16D,cancelled))
            assert(world.getBlockState(origin)==grass,"Animation replaced its destination before finalization")
            assert(!MovementManager.tryStartMove(world,Set(source),5,1/16D,new Callback),"Overlapping move accepted")
            step()
            MovementManager.onChunkUnload(world,new ChunkPos(source))
            assert(!cancelled.descriptor.isMoving && cancelled.finished==1)
            assert(world.getBlockState(source).getBlock==Blocks.STONE && world.getBlockState(origin)==grass)
            assert(!MovementManager.isMoving(world,source))

            clear()
            val lightSource=origin.west()
            // Vanilla's light propagation refuses updates unless the 17-block neighborhood is loaded.
            for cx<-(origin.getX>>4)-2 to (origin.getX>>4)+1;cz<-(origin.getZ>>4)-2 to (origin.getZ>>4)+1 do
                clock.getChunk(cx,cz)
            world.getChunk(lightSource).relightBlock(lightSource.getX&15,256,lightSource.getZ&15)
            world.getChunk(origin).relightBlock(origin.getX&15,256,origin.getZ&15)
            val sourceHeight=clock.getHeight(lightSource).getY
            world.setBlockState(lightSource,Blocks.GLOWSTONE.getDefaultState,3)
            assert(clock.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK,lightSource)==15,"Lighting fixture did not initialize")
            assert(MovementManager.tryStartMove(world,Set(lightSource),5,1/16D,new Callback))
            val sourceChunk=world.getChunk(lightSource);val destinationChunk=world.getChunk(origin)
            sourceChunk.setModified(false);destinationChunk.setModified(false)
            for _<-0 until 16 do step()
            assert(sourceChunk.needsSaving(false) && destinationChunk.needsSaving(false),"Cross-chunk move did not persist both affected chunks")
            assert(clock.getHeight(lightSource).getY==sourceHeight && clock.getHeight(origin).getY==origin.getY+1,
                "Silent movement left stale column heights")
            val destinationLight=clock.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK,origin)
            val oldLight=clock.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK,lightSource)
            assert(destinationLight==15 && oldLight==14,s"Relocated light source did not update block light: destination=$destinationLight source=$oldLight")

            // Riders at the trailing end of a row move too; downward movement is not forced upward.
            clear()
            val row=Set(origin,origin.west(),origin.west(2))
            row.foreach(p=>world.setBlockState(p,Blocks.STONE.getDefaultState,3))
            val rider=new net.minecraft.entity.item.EntityItem(world,origin.getX-1.5,origin.getY+1.01,origin.getZ+.5,new ItemStack(Items.STICK))
            rider.setNoGravity(true);world.spawnEntity(rider)
            val startX=rider.posX
            assert(MovementManager.tryStartMove(world,row,5,1/16D,new Callback))
            for _<-0 until 8 do step()
            assert(world.isAirBlock(origin.east()),"New movement still creates legacy animation-marker blocks")
            for _<-0 until 8 do step()
            assert(rider.posX-startX>.9,"Entity on the trailing block was not carried by the whole row")
            rider.setDead()
            clear();world.setBlockState(origin,Blocks.STONE.getDefaultState,3)
            val below=new net.minecraft.entity.item.EntityItem(world,origin.getX+.5,origin.getY-.15,origin.getZ+.5,new ItemStack(Items.STICK))
            below.setNoGravity(true);world.spawnEntity(below)
            val startY=below.posY
            assert(MovementManager.tryStartMove(world,Set(origin),0,1/16D,new Callback))
            step();assert(below.posY<startY,"Downward frame movement pushed an entity upward or did not push it")
            below.setDead()
            MovementManager.onWorldUnload(world)

            clear();world.setBlockState(origin,Blocks.STONE.getDefaultState,3)
            val changedDestination=new Callback
            assert(MovementManager.tryStartMove(world,Set(origin),5,1/16D,changedDestination))
            world.setBlockState(origin.east(),Blocks.OBSIDIAN.getDefaultState,3)
            for _<-0 until 16 do step()
            assert(world.getBlockState(origin).getBlock==Blocks.STONE && world.getBlockState(origin.east()).getBlock==Blocks.OBSIDIAN,
                "Finalization overwrote a destination changed during animation")

            // Independent rows must not wrap at the old unsigned-byte count.
            val structure=new BlockStruct
            structure.id=57
            structure.rows=(0 until 300).map(i=>new BlockRow(new BlockPos(i*2,100,0),EnumFacing.UP,1)).toSet
            val output=new PacketCustom("PRFrameChecks",1)
            structure.writeDesc(output)
            val input=new PacketCustom(output.copy())
            val remote=new BlockStruct;remote.readDesc(input)
            assert(remote.rows.size==300 && remote.preMoveBlocks.size==300)
            input.release();output.release()
            val descriptions=new WorldStructs
            val newer=new BlockStruct;newer.id=57;newer.progress=.5
            descriptions.addStruct(structure);descriptions.addStruct(newer)
            assert(descriptions.structs.size==1 && (descriptions.structs.head eq newer),"Repeated movement description retained stale progress")

            // Both mover types use the same descriptor-size cost, with no draw below work voltage.
            clear()
            for meta<-Seq(8,9) do {
                world.setBlockState(origin,ProjectRedExpansion.machine2.getStateFromMeta(meta),3)
                val motor=world.getTileEntity(origin).asInstanceOf[TMotorTile]
                motor.cond.Vloc=100
                motor.setDescriptor(new IMovementDescriptor {
                    def isMoving=true
                    def getProgress=.5D
                    def getSize=3
                })
                motor.updateServer()
                val expected=20*math.sqrt(130*.1/160)*160
                assert(math.abs(motor.cond.Vflow+expected)<1e-8,"Mover power differs from 100 + 10 W per descriptor cell")
                val desc=new PacketCustom("PRFrameChecks",1);motor.writeDesc(desc)
                val incoming=new PacketCustom(desc.copy())
                val remote:TMotorTile=if meta==8 then new TileFrameMotor else new TileFrameActuator
                remote.setWorld(world);remote.setPos(origin);remote.readDesc(incoming)
                assert(remote.isMoving && remote.isCharged,"Full mover description omitted its working state")
                incoming.release();desc.release()
                motor.cond.Vloc=50;motor.cond.Vflow=0;step();motor.updateServer()
                assert(motor.cond.Vflow==0,"Uncharged moving machine still drew power")
                val peer=new TileFrameMotor
                assert(!motor.canConnectPart(peer,motor.side^1,0),"Mover allowed a power connection on its front")
                world.setBlockToAir(origin)
            }

            clear()
            world.setBlockState(origin,ProjectRedRelocation.blockFrame.getDefaultState,3)
            val state=world.getBlockState(origin)
            assert(state.getBlockHardness(world,origin)==2F && state.getBlock.getExplosionResistance(world,origin,null,null)==2F,
                "Frame material properties differ from the reference strength of two")
            val player=net.minecraftforge.common.util.FakePlayerFactory.getMinecraft(world)
            val part=new FramePart
            val held=player.getHeldItemMainhand
            player.setHeldItem(net.minecraft.util.EnumHand.MAIN_HAND,ItemStack.EMPTY)
            try {
                val expectedStrength=state.getPlayerRelativeBlockHardness(player,world,new BlockPos(0,-1,0))
                assert(part.getStrength(player,null)==expectedStrength && expectedStrength<1F,"Multipart frame mining bypasses normal block break progress")
            } finally player.setHeldItem(net.minecraft.util.EnumHand.MAIN_HAND,held)
            world.setBlockState(origin.east(),Blocks.CHEST.getDefaultState,3)
            val resolved=StickResolver_Impl.getStructure(world,origin,origin.down())
            assert(resolved.contains(origin.east()) && resolved.size()==2,"Frame structure failed to collect its attached block")

            // A charged mover responds before its first tick, and only to a rising redstone edge.
            clear()
            world.setBlockState(origin,ProjectRedExpansion.machine2.getStateFromMeta(8),3)
            val motor=world.getTileEntity(origin).asInstanceOf[TileFrameMotor]
            motor.cond.Vloc=100;motor.cond.charge=0
            val front=origin.offset(EnumFacing.VALUES(motor.side^1))
            world.setBlockState(front,Blocks.STONE.getDefaultState,3)
            world.setBlockState(origin.west(),Blocks.REDSTONE_BLOCK.getDefaultState,3)
            motor.onNeighborBlockChange()
            assert(motor.isMoving,"Charged mover lost the rising edge before its first conductor tick")
            assert(Relocator_Impl.mainStack.isEmpty,"Mover retained its relocator context")
            for _<-0 until 16 do {motor.updateServer();step()}
            motor.onNeighborBlockChange()
            assert(!motor.isMoving,"Continuously powered mover started a second move")
        } finally {
            MovingTileRegistry.blockMetaMap=savedMovers
            clear()
            clock.getWorldInfo.setWorldTotalTime(time)
        }
        println("PROJECTRED_FRAME_PASS: six directions, tile inventory, scheduled ticks, vetoes, bounds, cancellation, row codec and power")
    }
}
