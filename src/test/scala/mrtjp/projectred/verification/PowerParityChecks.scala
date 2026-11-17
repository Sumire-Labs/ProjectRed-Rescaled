package mrtjp.projectred.verification

import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.api.IConnectable
import mrtjp.projectred.core.{PowerConductor,TCachedPowerConductor}
import mrtjp.projectred.expansion.{TileBatteryBox,TileChargingBench}
import net.minecraft.init.Blocks
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.{World,WorldServer}

object PowerParityChecks {
    class Node extends TileEntity with TCachedPowerConductor {
        var neighbor:PowerConductor = null
        var lookups = 0
        val cond = new PowerConductor(this,0 until 1)
        def idRange = 0 until 1
        def getExternalCond(id:Int) = {lookups+=1;neighbor}
        def conductor(dir:Int) = cond
        def connWorld = getWorld
        def connectStraight(other:IConnectable,r:Int,edge:Int) = true
        def connectInternal(other:IConnectable,r:Int) = true
        def connectCorner(other:IConnectable,r:Int,edge:Int) = false
        def canConnectCorner(r:Int) = false
    }
    private def close(actual:Double,expected:Double):Unit =
        assert(math.abs(actual-expected)<1e-8,s"Power model: $actual != $expected")

    def run(world:WorldServer):Unit = {
        val clock:World=world
        val time = clock.getTotalWorldTime
        val day = clock.getWorldTime
        val pos = new BlockPos(40,80,24)
        def tick():Unit = clock.getWorldInfo.setWorldTotalTime(clock.getTotalWorldTime+1)
        def tool(damage:Int):ItemStack = new ItemStack(ProjectRedExpansion.itemScrewdriver,1,damage)
        try {
            def node(at:BlockPos):Node = {
                world.setBlockState(at,Blocks.CHEST.getDefaultState,3)
                val n=new Node;world.setTileEntity(at,n);n
            }
            val high=node(pos);val low=node(pos.east())
            high.conductorOut(0);high.conductorOut(0)
            assert(high.lookups==1,"Empty conductor slots rebuild the entire connection cache every tick")
            high.neighbor=low.cond;low.neighbor=high.cond
            high.needsCache=true
            high.cond.Vloc=80
            // Native C=160, R=0.01: each pair exchanges 4000 A once, on either tick order.
            high.cond.update();low.cond.update()
            close(high.cond.Vflow,-4000);close(low.cond.Vflow,4000)
            close(high.cond.voltage(),80)
            tick();close(high.cond.voltage(),78.75);close(low.cond.voltage(),1.25)
            high.neighbor=null;high.needsCache=true
            high.cond.Vloc=100;high.cond.Vflow=0
            high.cond.applyPower(1600);close(high.cond.current,160)
            tick();close(high.cond.voltage(),101)
            high.cond.drawPower(1600)
            tick();close(high.cond.voltage(),100);close(high.cond.powerTotal,800000)
            high.cond.Vloc=1;high.cond.drawPower(1600)
            close(high.cond.Vflow,0) // Native refuses a draw equal to all stored voltage squared.
            high.cond.applyCurrent(3200)
            clock.getWorldInfo.setWorldTotalTime(clock.getTotalWorldTime+65536)
            close(high.cond.voltage(),2) // The old truncated clock lost this tick.

            val legacy=new NBTTagCompound
            legacy.setDouble("vl",80);legacy.setDouble("vf",4);legacy.setDouble("flow0",12)
            legacy.setInteger("tm",(clock.getTotalWorldTime&65535).toInt)
            high.cond.load(legacy)
            val pending=new NBTTagCompound;high.cond.save(pending)
            close(pending.getDouble("iCap"),160)
            high.cond.load(pending);close(high.cond.voltage(),80.05)
            val converted=new NBTTagCompound;high.cond.save(converted)
            assert(converted.getCompoundTag("legacy_power").getDouble("vf")==4)
            assert(converted.getCompoundTag("legacy_power").getDouble("flow0")==12)
            high.cond.load(converted);close(high.cond.voltage(),80.05)

            high.neighbor=low.cond;high.needsCache=true
            assert(high.conductorOut(0) eq low.cond)
            val replacement=node(pos.east())
            high.neighbor=replacement.cond
            assert(!low.cond.isValid && (high.conductorOut(0) eq replacement.cond),
                "Cached conductor retained a replaced tile with the same connection mask")

            world.setBlockToAir(pos)
            world.setBlockState(pos,ProjectRedExpansion.machine2.getStateFromMeta(6),3)
            val bench=world.getTileEntity(pos).asInstanceOf[TileChargingBench]
            bench.powerStorage=1000
            bench.setInventorySlotContents(0,tool(100));bench.setInventorySlotContents(1,tool(100))
            bench.updateServer()
            assert(bench.getStackInSlot(0).getItemDamage==85 && bench.getStackInSlot(1).getItemDamage==100)
            bench.updateServer()
            assert(bench.getStackInSlot(1).getItemDamage==85 && bench.powerStorage==970)
            for i<-2 until 8 do bench.updateServer()
            bench.updateServer()
            assert(bench.getStackInSlot(0).getItemDamage==70,"Charging bench did not rotate through eight input slots")
            val tag=new NBTTagCompound;tag.setInteger("storage",7999);tag.setByte("srr",255.toByte)
            bench.load(tag)
            assert(bench.getMaxStorage==8000 && bench.powerStorage==7999)
            bench.setInventorySlotContents(7,tool(15));bench.updateServer()
            assert(bench.getStackInSlot(7).isEmpty && bench.getStackInSlot(8).getItemDamage==0)
            bench.load(new NBTTagCompound)
            bench.setInventorySlotContents(0,tool(0));bench.updateServer()
            assert(bench.powerStorage==0 && bench.getStackInSlot(0).isEmpty && !bench.getStackInSlot(8).isEmpty,
                "Unpowered bench did not move a fully charged tool to output")
            assert(bench.getSlotsForFace(EnumFacing.UP).sameElements(0 until 8))
            for side<-EnumFacing.VALUES if side!=EnumFacing.UP do
                assert(bench.getSlotsForFace(side).sameElements(8 until 16))
            assert(bench.isItemValidForSlot(8,tool(10)) && bench.canInsertItem(8,tool(10),EnumFacing.DOWN))
            for i<-8 until 15 do bench.setInventorySlotContents(i,tool(0))
            val overflow=tool(0);overflow.setCount(3)
            assert(!bench.dropStackDown(overflow) && overflow.getCount==2,"Partial output insertion lost charged items")
            bench.clear();bench.cond.Vloc=70;bench.cond.Vflow=0;bench.powerStorage=0
            val chunk=world.getChunk(pos);chunk.setModified(false)
            bench.updateServer()
            assert(bench.powerStorage==10 && chunk.needsSaving(false))
            close(bench.cond.Vflow,-800) // Native skim uses n*10, not the battery box's n*1000.

            world.setBlockToAir(pos)
            world.setBlockState(pos,ProjectRedExpansion.machine2.getStateFromMeta(5),3)
            val box=world.getTileEntity(pos).asInstanceOf[TileBatteryBox]
            box.cond.Vloc=100;chunk.setModified(false);box.updateServer()
            assert(box.powerStored==10 && chunk.needsSaving(false),"Conductor-to-battery transfer was not persisted")
            box.setInventorySlotContents(0,tool(100));box.powerStored=50
            box.tryChargeBattery()
            assert(box.powerStored==25 && box.getStackInSlot(0).getItemDamage==75)
            box.setInventorySlotContents(1,tool(0));box.tryDischargeBattery()
            assert(box.powerStored==50 && box.getStackInSlot(1).getItemDamage==25)
            val negative=new NBTTagCompound;negative.setInteger("storage",-1);box.load(negative)
            assert(box.powerStored==0)
            box.powerStored = -100;box.updateServer()
            assert(box.powerStored==0,"Battery Box retained a negative runtime storage value")

            world.setBlockToAir(pos.east())
            world.setBlockState(pos.east().down(),Blocks.STONE.getDefaultState,3)
            val wire=new mrtjp.projectred.transmission.LowLoadPowerLine
            wire.preparePlacement(1,0)
            codechicken.multipart.TileMultipart.addPart(world,pos.east(),wire)
            box.onNeighborBlockChange()
            assert(box.idRange.exists(i=>box.conductorOut(i) eq wire.cond),"Machine did not discover its face power line")
            assert(wire.idRange.exists(i=>wire.conductorOut(i) eq box.cond),"Face power line did not discover its machine")
            box.cond.Vloc=80;box.cond.Vflow=0;wire.cond.Vloc=0;wire.cond.Vflow=0
            box.cond.update();wire.cond.update();tick()
            close(box.cond.voltage(),78.75);close(wire.cond.voltage(),12.5)
            assert(wire.cond.capacitance==16 && wire.cond.isValid)
            val oldWire=new NBTTagCompound;oldWire.setDouble("vl",80);oldWire.setDouble("vf",4)
            wire.cond.load(oldWire);close(wire.cond.voltage(),81.6)
            wire.tile.remPart(wire)
            assert(!wire.cond.isValid,"Removed multipart conductor remained valid")

            val solar=new mrtjp.projectred.expansion.SolarPanelPart
            solar.setSide(0)
            codechicken.multipart.TileMultipart.addPart(world,pos.east(),solar)
            box.onNeighborBlockChange()
            assert(box.idRange.exists(i=>box.conductorOut(i) eq solar.cond))
            clock.getWorldInfo.setWorldTime(6000)
            solar.update()
            assert(solar.cond.Vflow>0,"Retained solar panel stopped generating on the new power network")
            var supplied = 0
            for _<-0 until 1000 do {
                tick();solar.update();box.cond.update()
                val voltage=box.cond.voltage()
                assert(java.lang.Double.isFinite(voltage) && voltage>=0 && voltage<110,
                    s"Retained solar connection became unstable: $voltage")
                if voltage>60 then {box.cond.drawPower(100);supplied+=1}
            }
            assert(supplied>300,s"Solar panel could not sustain a reference manufacturing load: $supplied ticks")
            clock.getWorldInfo.setWorldTime(18000)
            solar.cond.Vloc=70;solar.cond.Vflow=0;box.cond.Vloc=70;box.cond.Vflow=0
            tick();solar.update();close(solar.cond.Vflow,0)
            val oldSolar=new NBTTagCompound;oldSolar.setDouble("vl",80);oldSolar.setDouble("vf",4)
            solar.cond.load(oldSolar);close(solar.cond.voltage(),80.8)
        } finally {
            world.setBlockToAir(pos);world.setBlockToAir(pos.east())
            world.setBlockToAir(pos.east().down())
            clock.getWorldInfo.setWorldTotalTime(time)
            clock.getWorldInfo.setWorldTime(day)
        }
    }
}
