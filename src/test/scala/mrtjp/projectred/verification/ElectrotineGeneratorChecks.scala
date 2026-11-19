package mrtjp.projectred.verification

import codechicken.lib.packet.PacketCustom
import codechicken.lib.vec.Rotation
import com.mojang.authlib.GameProfile
import mrtjp.projectred.{ProjectRedCore,ProjectRedExpansion}
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.expansion.TileElectrotineGenerator
import net.minecraft.init.{Blocks,Items}
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.{EnumFacing,EnumHand}
import net.minecraft.util.math.BlockPos
import net.minecraft.world.{World,WorldServer}
import net.minecraftforge.common.util.FakePlayerFactory

object ElectrotineGeneratorChecks {
    def run(world:WorldServer):Unit = {
        val clock:World=world
        val time=clock.getTotalWorldTime
        val pos=new BlockPos(72,80,40)
        val player=FakePlayerFactory.get(world,new GameProfile(java.util.UUID.fromString("4a22d919-e8b3-4dde-8500-b70150680003"),"PRGenerator"))
        def install():TileElectrotineGenerator = {
            world.setBlockToAir(pos)
            world.setBlockState(pos,ProjectRedExpansion.machine1.getStateFromMeta(1),3)
            world.getTileEntity(pos).asInstanceOf[TileElectrotineGenerator]
        }
        def tick(tile:TileElectrotineGenerator,voltage:Double=100):Unit = {
            tile.cond.Vloc=voltage
            clock.getWorldInfo.setWorldTotalTime(clock.getTotalWorldTime+1)
            tile.updateServer()
        }
        try {
            val tile=install()
            assert(tile.getMaxStorage==800 && tile.getMaxBurnTime==2750 && tile.getDrawFloor==1200)
            tile.setInventorySlotContents(0,PartDefs.ELECTROTINE.makeStack(2))
            tick(tile)
            assert(tile.burnTimeRemaining==2740 && tile.powerStorage==0 && tile.getStackInSlot(0).getCount==1)
            assert(math.abs(tile.cond.Vflow-20*math.sqrt(1000*.1/160)*160)<1e-8)
            for _<-1 until 275 do tick(tile)
            assert(tile.burnTimeRemaining==0 && tile.getStackInSlot(0).getCount==1,
                "Generator preloaded the next dust at the end of the same tick")
            tick(tile)
            assert(tile.burnTimeRemaining==2740 && tile.getStackInSlot(0).isEmpty)

            val target=install()
            target.powerStorage=20
            tick(target,110)
            assert(target.powerStorage==10 && math.abs(target.cond.Vflow-8000)<1e-8,
                "Generator retained the old 100 V target instead of 120 V")
            target.cond.Vflow=0;target.powerStorage=20
            tick(target,120)
            assert(target.powerStorage==20 && target.cond.Vflow==0)
            target.powerStorage=800;target.burnTimeRemaining=2
            val chunk=world.getChunk(pos);chunk.setModified(false)
            tick(target,120)
            assert(target.burnTimeRemaining==1 && chunk.needsSaving(false),"Idle fuel progress was not persisted")
            tick(target,120);tick(target,120)
            assert(target.burnTimeRemaining==0)
            val fastIdle=new TileElectrotineGenerator {override def getBurnUseOnIdle=5}
            fastIdle.powerStorage=800;fastIdle.burnTimeRemaining=2;fastIdle.tryChargeStorage()
            assert(fastIdle.burnTimeRemaining==0,"Idle consumption underflowed")

            target.powerStorage=800;target.burnTimeRemaining=0
            target.setInventorySlotContents(0,PartDefs.ELECTROTINE.makeStack(3))
            tick(target,120)
            assert(target.getStackInSlot(0).getCount==3 && target.burnTimeRemaining==0,"Full storage consumed fresh fuel")
            target.powerStorage=0;target.setInventorySlotContents(0,new ItemStack(Items.DIAMOND,3))
            tick(target,120)
            assert(target.burnTimeRemaining==0 && target.getStackInSlot(0).getCount==3,"Invalid saved fuel was burned")
            target.clear();target.powerStorage=10
            chunk.setModified(false);target.cond.Vflow=0
            tick(target,110)
            assert(target.powerStorage==0 && chunk.needsSaving(false),"Energy-only generation was not persisted")

            val saved=new NBTTagCompound
            target.setInventorySlotContents(0,PartDefs.ELECTROTINE.makeStack(2))
            target.save(saved)
            saved.removeTag("stored");saved.removeTag("burnTime")
            saved.setInteger("storage",92);saved.setShort("btime",53.toShort);saved.setByte("rot",3.toByte)
            target.load(saved)
            assert(target.powerStorage==92 && target.burnTimeRemaining==53 && target.orientation==3)
            val converted=new NBTTagCompound;target.save(converted)
            assert(converted.getInteger("stored")==92 && converted.getInteger("burnTime")==53)
            converted.setInteger("stored",12);converted.setInteger("burnTime",40000)
            target.load(converted);target.load(converted)
            assert(target.powerStorage==12 && target.burnTimeRemaining==40000 && target.getStackInSlot(0).getCount==2)
            val wide=new NBTTagCompound;target.save(wide);target.load(wide)
            assert(target.burnTimeRemaining==40000,"Burn-time save truncated to a signed short")
            target.setInventorySlotContents(0,PartDefs.ELECTROTINE.makeStack)
            val empty=new NBTTagCompound;target.save(empty);empty.removeTag(target.getName+"items")
            target.load(empty)
            assert(target.getStackInSlot(0).isEmpty,"Repeated load retained an old inventory slot")
            for cx<-((pos.getX-17)>>4) to ((pos.getX+17)>>4);cz<-((pos.getZ-17)>>4) to ((pos.getZ+17)>>4) do
                clock.getChunk(cx,cz)
            clock.setLightFor(net.minecraft.world.EnumSkyBlock.BLOCK,pos,13)
            target.load(empty)
            tick(target,120)
            assert(clock.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK,pos)==0,"Legacy burning light remained cached after generator upgrade")

            for side<-0 until 6;yaw<-Seq(0F,90F,180F,270F) do {
                player.rotationYaw=yaw
                target.onBlockPlaced(side,player,new ItemStack(ProjectRedExpansion.machine1,1,1))
                assert(target.side==0 && Rotation.rotateSide(0,target.rotation)==player.getHorizontalFacing.getOpposite.getIndex,
                    "Generator placement depends on the clicked face rather than horizontal facing")
            }
            val state=world.getBlockState(pos)
            assert(state.getBlockHardness(world,pos)==3.5F)
            assert(state.getBlock.getExplosionResistance(world,pos,null,null)==3.5F)
            assert(state.getBlock.getHarvestTool(state)=="pickaxe" && state.getBlock.getHarvestLevel(state)==0)
            player.setHeldItem(EnumHand.MAIN_HAND,ItemStack.EMPTY)
            val bare=state.getPlayerRelativeBlockHardness(player,world,pos)
            player.setHeldItem(EnumHand.MAIN_HAND,new ItemStack(Items.WOODEN_PICKAXE))
            assert(state.getPlayerRelativeBlockHardness(player,world,pos)>bare)
            assert(target.getLightValue==0)
            target.burnTimeRemaining=1;target.updateRenderIfNeeded()
            assert(target.isBurning && target.getLightValue==0)
            val packet=new PacketCustom("PRGenerator",1);target.writeDesc(packet)
            val incoming=new PacketCustom(packet.copy());val remote=new TileElectrotineGenerator
            remote.setWorld(world);remote.setPos(pos);remote.readDesc(incoming)
            assert(remote.isBurning && remote.isCharged==target.isCharged && remote.orientation==target.orientation)
            incoming.release();packet.release()

            target.clear();player.inventory.clear();player.setPosition(pos.getX+.5,pos.getY,pos.getZ+.5)
            val menu=target.createContainer(player)
            player.inventory.setInventorySlotContents(9,PartDefs.ELECTROTINE.makeStack(7))
            assert(!menu.transferStackInSlot(player,10).isEmpty && target.getStackInSlot(0).getCount==7)
            assert(player.inventory.getStackInSlot(9).isEmpty)
            target.clear();player.inventory.clear()
            player.inventory.setInventorySlotContents(9,new ItemStack(Items.STICK,4))
            menu.transferStackInSlot(player,10)
            assert(player.inventory.getStackInSlot(0).getCount==4 && target.getStackInSlot(0).isEmpty)
            player.inventory.clear()
            for slot<-9 until 36 do player.inventory.setInventorySlotContents(slot,new ItemStack(Blocks.STONE,64))
            player.inventory.setInventorySlotContents(9,PartDefs.ELECTROTINE.makeStack(63))
            target.setInventorySlotContents(0,PartDefs.ELECTROTINE.makeStack(4))
            menu.transferStackInSlot(player,0)
            assert(target.getStackInSlot(0).isEmpty && player.inventory.getStackInSlot(9).getCount==64 && player.inventory.getStackInSlot(0).getCount==3)
        } finally {
            world.setBlockToAir(pos)
            clock.getWorldInfo.setWorldTotalTime(time)
        }
        println("PROJECTRED_GENERATOR_PASS: native fuel order/limits, 120 V output, persistence, legacy NBT, placement/material and shift-click")
    }
}
