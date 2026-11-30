package mrtjp.projectred.verification

import codechicken.multipart.TileMultipart
import java.lang.invoke.{MethodHandles, MethodType}
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.expansion.TileItemImporter
import mrtjp.projectred.transportation.PipeDefs
import mrtjp.projectred.transportation.pneumatics.part.{PneumaticTubePart, PneumaticTubePayload}
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.ISidedInventory
import net.minecraft.item.ItemStack
import net.minecraft.tileentity.TileEntityChest
import net.minecraft.util.{EnumFacing, ResourceLocation}
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer
import net.minecraftforge.fml.common.Loader
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.items.CapabilityItemHandler.ITEM_HANDLER_CAPABILITY

object ExternalInventoryChecks {
    private def tagged(stack:ItemStack,label:String):ItemStack = {
        stack.getOrCreateSubCompound("projectred_test").setString("cargo",label)
        stack
    }

    private def withCount(stack:ItemStack, count:Int):ItemStack = {
        val copy = stack.copy()
        copy.setCount(count)
        copy
    }

    def run(world:WorldServer):Unit = {
        assert(Loader.isModLoaded("thermalexpansion") && Loader.isModLoaded("mekanism"),
            "Load Thermal Expansion and Mekanism CEu before running the external inventory check")
        val touched = scala.collection.mutable.ArrayBuffer.empty[BlockPos]
        def tube(pos:BlockPos):PneumaticTubePart = {
            touched += pos
            val part = new PneumaticTubePart
            part.preparePlacement(5,PipeDefs.PNEUMATICTUBE.meta)
            TileMultipart.addPart(world,pos,part)
            part
        }
        def importer(pos:BlockPos,side:EnumFacing):TileItemImporter = {
            touched += pos
            world.setBlockState(pos,ProjectRedExpansion.machine2.getStateFromMeta(1),3)
            val tile = world.getTileEntity(pos).asInstanceOf[TileItemImporter]
            tile.setSide(side.getIndex)
            tile
        }
        def inventory(pos:BlockPos,id:String,meta:Int = 0):ISidedInventory = {
            val block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id))
            assert(block != null && block != Blocks.AIR,s"Unknown external block $id")
            touched += pos
            world.setBlockState(pos,block.getStateFromMeta(meta),3)
            world.getTileEntity(pos).asInstanceOf[ISidedInventory]
        }
        def chest(pos:BlockPos):TileEntityChest = {
            touched += pos
            world.setBlockState(pos,Blocks.CHEST.getDefaultState,3)
            world.getTileEntity(pos).asInstanceOf[TileEntityChest]
        }
        def tick(pipes:Seq[PneumaticTubePart]):Unit =
            for _ <- 0 until 180 do pipes.foreach(_.update())

        try {
            val binPos = new BlockPos(16,88,20)
            val bin = inventory(binPos,"mekanism:basicblock",6)
            assert(bin.getClass.getName == "mekanism.common.tile.TileEntityBin")
            val top = tube(binPos.up())
            val above = chest(binPos.up(2))
            val binCargo = tagged(new ItemStack(Items.IRON_INGOT,11),"bin")
            top.onNeighborChanged()
            assert(top.insertPayload(EnumFacing.DOWN.getIndex,new PneumaticTubePayload(binCargo.copy())),
                "Tube could not enter a Mekanism Bin from the top")
            tick(Seq(top))
            val contents = world.getTileEntity(binPos).getCapability(ITEM_HANDLER_CAPABILITY,EnumFacing.UP)
            assert(ItemStack.areItemStacksEqual(contents.getStackInSlot(0),binCargo) && above.isEmpty)
            // This is normally refreshed by the Bin's server tick.
            bin.getClass.getMethod("sortStacks").invoke(bin)
            assert(ItemStack.areItemStacksEqual(bin.getStackInSlot(0),binCargo),"The Bin did not expose the delivered stack at its bottom port")
            val lateral = tube(binPos.west())
            assert(!lateral.discoverStraightOverride(EnumFacing.EAST.getIndex),"Tube connected to the side of the Bin")
            val barred = importer(binPos.north(),EnumFacing.NORTH)
            assert(!barred.importInv() && ItemStack.areItemStacksEqual(contents.getStackInSlot(0),binCargo),
                "Item Importer bypassed Mekanism Bin's horizontal restrictions")
            val permitted = importer(binPos.down(),EnumFacing.DOWN)
            val below = chest(binPos.down(3))
            val outlet = tube(binPos.down(2))
            outlet.onNeighborChanged()
            assert(permitted.importInv(),"The Bin's bottom port refused extraction")
            tick(Seq(outlet))
            assert(contents.getStackInSlot(0).isEmpty && ItemStack.areItemStacksEqual(below.getStackInSlot(0),binCargo))
            val capacity = contents.getSlotLimit(0)
            assert(capacity > 64 && contents.insertItem(0,withCount(binCargo,capacity-3),false).isEmpty)
            bin.getClass.getMethod("sortStacks").invoke(bin)
            assert(top.insertPayload(EnumFacing.DOWN.getIndex,new PneumaticTubePayload(withCount(binCargo,5))))
            tick(Seq(top))
            assert(contents.getStackInSlot(0).getCount == capacity &&
                ItemStack.areItemStacksEqual(above.getStackInSlot(0),withCount(binCargo,2)) &&
                top.getPneumaticTransport.getPayloads.isEmpty,"Nearly full Bin lost cargo or returned the wrong remainder")
            println("PROJECTRED_MEKANISM_INVENTORY_PASS: top insertion, bottom extraction, blocked sides and partial return")

            val start = new BlockPos(24,85,20)
            val input = inventory(start,"thermalexpansion:machine")
            val device = importer(start.east(),EnumFacing.EAST)
            val output = inventory(start.east(5),"thermalexpansion:machine")
            val pipes = (2 to 4).map(x => tube(start.east(x)))
            def setFace(inv:ISidedInventory,face:EnumFacing,mode:Int):Unit = {
                assert(inv.getClass.getName == "cofh.thermalexpansion.block.machine.TileFurnace")
                val int = java.lang.Integer.TYPE
                val bool = java.lang.Boolean.TYPE
                val lookup = MethodHandles.publicLookup()
                lookup.findVirtual(inv.getClass,"setFacing",MethodType.methodType(bool,int,bool))
                    .invokeWithArguments(inv,Int.box(2),Boolean.box(false))
                lookup.findVirtual(inv.getClass,"setSide",MethodType.methodType(bool,int,int))
                    .invokeWithArguments(inv,Int.box(face.getIndex),Int.box(mode))
                assert(inv.getSlotsForFace(face).sameElements(Array(mode-1)),"Thermal furnace face setup failed")
                pipes.foreach(_.onNeighborChanged())
            }
            val ore = tagged(new ItemStack(Blocks.IRON_ORE,9),"furnace")
            val kept = tagged(new ItemStack(Blocks.IRON_ORE,7),"input-slot")
            input.setInventorySlotContents(0,kept.copy())
            input.setInventorySlotContents(1,ore.copy())
            setFace(input,EnumFacing.EAST,1)
            setFace(output,EnumFacing.WEST,2)
            assert(!device.importInv(),"Item Importer extracted from a Thermal input face")
            assert(!pipes.head.insertPayload(5,new PneumaticTubePayload(ore.copy())),"Tube accepted an output-only destination")

            setFace(input,EnumFacing.EAST,2)
            setFace(output,EnumFacing.WEST,1)
            output.setInventorySlotContents(0,withCount(ore,61))
            assert(device.importInv() && input.getStackInSlot(1).isEmpty && ItemStack.areItemStacksEqual(input.getStackInSlot(0),kept))
            tick(pipes)
            assert(ItemStack.areItemStacksEqual(output.getStackInSlot(0),withCount(ore,64)) && output.getStackInSlot(1).isEmpty)
            def verifyReturned(count:Int):Unit =
                assert(!device.itemStorage.isEmpty && device.itemStorage.backlogged &&
                    ItemStack.areItemStacksEqual(device.itemStorage.peek.getItemStack,withCount(ore,count)) &&
                    pipes.forall(_.getPneumaticTransport.getPayloads.isEmpty),"Thermal furnace cargo did not return intact to the Importer")
            verifyReturned(6)
            device.exportBuffer()
            verifyReturned(6)
            output.setInventorySlotContents(0,ItemStack.EMPTY)
            device.exportBuffer()
            tick(pipes)
            assert(device.itemStorage.isEmpty && ItemStack.areItemStacksEqual(output.getStackInSlot(0),withCount(ore,6)))

            input.setInventorySlotContents(1,withCount(ore,5))
            assert(device.importInv() && device.itemStorage.isEmpty)
            output.setInventorySlotContents(0,withCount(ore,64))
            tick(pipes)
            verifyReturned(5)
            assert(ItemStack.areItemStacksEqual(output.getStackInSlot(0),withCount(ore,64)))
            println("PROJECTRED_THERMAL_INVENTORY_PASS: directional machine access, partial/full returns and retries")
        } finally {
            touched.reverseIterator.foreach(world.setBlockToAir)
        }
    }
}
