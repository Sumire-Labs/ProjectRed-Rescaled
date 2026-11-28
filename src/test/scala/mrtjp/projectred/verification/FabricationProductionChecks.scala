package mrtjp.projectred.verification

import com.mojang.authlib.GameProfile
import mrtjp.core.vec.{Point, Size}
import mrtjp.projectred.ProjectRedFabrication.*
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.core.PRLib
import mrtjp.projectred.fabrication.*
import mrtjp.projectred.fabrication.lithography.{ProcessNode, WaferType, YieldCalculator}
import net.minecraft.block.Block
import net.minecraft.block.state.BlockFaceShape
import net.minecraft.init.{Blocks, Items}
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntityHopper
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, Vec3d}
import net.minecraft.world.{World, WorldServer}
import net.minecraftforge.common.util.FakePlayerFactory
import net.minecraftforge.items.CapabilityItemHandler.ITEM_HANDLER_CAPABILITY

object FabricationProductionChecks {
    def checkGeometry(world:World, pos:BlockPos):Unit = {
        val state = world.getBlockState(pos)
        assert(state.getBlock == fabricationMachineBlock)
        val box = Block.FULL_BLOCK_AABB
        assert(state.getBoundingBox(world,pos) == box && state.getCollisionBoundingBox(world,pos) == box)
        assert(state.isTopSolid && !state.isOpaqueCube, "The support and visual occlusion must differ")
        val upper = new AxisAlignedBB(.25,.75,.25,.75,.95,.75).offset(pos)
        assert(world.getCollisionBoxes(null, upper).contains(box.offset(pos)), "The upper 6/16 must block movement")
        val center = new Vec3d(pos).add(.5,.875,.5)
        val sideHit = state.collisionRayTrace(world, pos, center.add(1,0,0), center)
        val topHit = state.collisionRayTrace(world, pos, center.add(0,1,0), center)
        assert(sideHit != null && sideHit.sideHit == EnumFacing.EAST && sideHit.hitVec.x == pos.getX + 1D)
        assert(topHit != null && topHit.sideHit == EnumFacing.UP && topHit.hitVec.y == pos.getY + 1D)

        for face <- EnumFacing.VALUES do {
            assert(state.getBlockFaceShape(world, pos, face) == BlockFaceShape.SOLID)
            assert(state.isSideSolid(world,pos,face))
            assert(PRLib.canPlaceWireOnSide(world,pos,face.getIndex))
            assert(PRLib.canPlaceGateOnSide(world,pos,face.getIndex))
            assert(PRLib.canPlaceLight(world,pos,face.getIndex))
        }
        assert(Blocks.RAIL.canPlaceBlockAt(world,pos.up()) &&
            state.getBlock.canPlaceTorchOnTop(state,world,pos))
    }

    def blueprint():ItemStack = {
        val map = new ICTileMapContainer
        map.name = "Production regression"
        map.size = Size(16,16)
        def io(pos:Point,rotation:Int,kind:Int,shape:Int):Unit = {
            val gate = new IOGateICTile
            gate.preparePlacement(rotation,kind)
            gate.setShape(shape)
            gate.bindTileMap(map); gate.bindPos(pos)
            map.tiles += ((pos.x,pos.y) -> gate)
        }
        io(Point(8,0),0,ICGateDefinition.IOSimple.ordinal,0)
        io(Point(8,15),2,ICGateDefinition.IOBundled.ordinal,1)
        io(Point(0,8),3,ICGateDefinition.IOAnalog.ordinal,0)
        val stack = new ItemStack(itemICBlueprint)
        ItemICBlueprint.saveTileMap(map,stack)
        stack
    }

    def run(world:WorldServer):Unit = {
        val clock:World = world
        val time = clock.getTotalWorldTime
        val pos = new BlockPos(28,80,8)
        val player = FakePlayerFactory.get(world, new GameProfile(java.util.UUID.randomUUID(), "PRFabChecks"))
        val design = blueprint()
        assert(ICData.canFabricate(design),"Valid production design was rejected")
        val invalid = design.copy()
        assert(ICData.canFabricate(invalid))
        invalid.getTagCompound.getCompoundTag("tilemap").setByte("sw",0.toByte)
        assert(!ICData.canFabricate(invalid),"Mutated design bypassed cached validation")
        val conflict = ItemICBlueprint.loadTileMap(design)
        val gate = new IOGateICTile
        gate.preparePlacement(0,ICGateDefinition.IOBundled.ordinal)
        gate.setShape(1)
        gate.bindTileMap(conflict); gate.bindPos(Point(7,0))
        conflict.tiles += ((7,0) -> gate)
        val bad = new ItemStack(itemICBlueprint)
        ItemICBlueprint.saveTileMap(conflict,bad)
        assert(!ICData.canFabricate(bad),"Unreported compile error passed production validation")

        def place(meta:Int):TGuiFabricationMachine = {
            world.setBlockToAir(pos)
            val state = fabricationMachineBlock.getStateFromMeta(meta)
            world.setBlockState(pos,state,3)
            checkGeometry(world, pos)
            val table = world.getTileEntity(pos).asInstanceOf[TGuiFabricationMachine]
            val stack = new ItemStack(fabricationMachineBlock, 1, meta)
            player.rotationYaw = 90F
            for face <- EnumFacing.VALUES do {
                table.onBlockPlaced(face.getIndex, player, stack)
                assert(table.rotation == codechicken.lib.vec.Rotation.rotationTo(0, player.getHorizontalFacing.getIndex))
                assert(!table.hasCapability(ITEM_HANDLER_CAPABILITY, face) && table.getSlotsForFace(face).isEmpty)
            }
            assert(!table.hasCapability(ITEM_HANDLER_CAPABILITY, null))
            assert(state.getBlockHardness(world, pos) == 3.5F && fabricationMachineBlock.getExplosionResistance(world, pos, null, null) == 3.5F)
            assert(fabricationMachineBlock.getHarvestTool(state) == "pickaxe" && fabricationMachineBlock.getHarvestLevel(state) == 1)
            table
        }
        def ticks(machine:TFabricationPowered,count:Int,supplied:Boolean=false):Unit =
            for _ <- 0 until count do {
                // A regulated source refills voltage while leaving the previous tick's draw pending.
                if supplied then machine.cond.Vloc=200
                clock.getWorldInfo.setWorldTotalTime(clock.getTotalWorldTime+1)
                machine.updateServer()
            }
        try {
            val plotting = place(0).asInstanceOf[TilePlottingTable]
            val plottingMenu = plotting.createContainer(player)
            player.inventory.setInventorySlotContents(9, design.copy())
            player.inventory.setInventorySlotContents(10, new ItemStack(itemBlankPhotomask))
            assert(!plottingMenu.transferStackInSlot(player, 0).isEmpty && !plottingMenu.transferStackInSlot(player, 1).isEmpty)
            val returned = TileEntityHopper.putStackInInventoryAllSlots(null, plotting, new ItemStack(itemBlankPhotomask), EnumFacing.UP)
            assert(returned.getCount == 1 && plotting.getStackInSlot(1).getCount == 1, "Hopper inserted a mask into the Plotting Table")
            ticks(plotting,11)
            assert(plotting.isWorking && plotting.workRemaining == 200,"Unpowered plotting advanced")
            plotting.cond.Vloc = 200
            ticks(plotting,80)
            assert(plotting.workRemaining == 120)
            assert(math.abs(plotting.cond.Vflow+800)<1e-8,"Plotting does not draw the reference 100 W")
            val save = new NBTTagCompound
            plotting.save(save)
            val resumed = new TilePlottingTable
            resumed.setWorld(world); resumed.setPos(pos)
            resumed.setInventorySlotContents(2,new ItemStack(Items.PAPER))
            resumed.load(save)
            world.setTileEntity(pos,resumed)
            assert(resumed.workRemaining == 120 && resumed.getStackInSlot(2).isEmpty,"Plotting progress/inventory reload failed")
            ticks(resumed,120)
            val mask = resumed.getStackInSlot(2).copy()
            assert(mask.getItem == itemPhotomaskSet && ItemICBlueprint.hasICInside(mask))
            assert(resumed.getStackInSlot(0).getCount == 1 && resumed.getStackInSlot(1).isEmpty,
                "Plotting consumed the design or failed to consume its blank mask")
            assert(resumed.cond.voltage() < 200,"Plotting did not consume conductor energy")
            resumed.setInventorySlotContents(2,ItemStack.EMPTY)
            resumed.setInventorySlotContents(1,new ItemStack(itemBlankPhotomask))
            ticks(resumed,6)
            assert(resumed.workRemaining < 200)
            resumed.setInventorySlotContents(2,new ItemStack(Items.PAPER))
            assert(!resumed.isWorking && resumed.getStackInSlot(1).getCount == 1,
                "Blocked output consumed ingredients or retained in-progress work")
            resumed.setInventorySlotContents(2,ItemStack.EMPTY)
            ticks(resumed,1)
            assert(resumed.workRemaining == 200,"Canceled plotting reused old progress")
            resumed.setInventorySlotContents(0,bad)
            assert(!resumed.isWorking && resumed.getStackInSlot(1).getCount == 1,
                "Invalid input replacement did not cancel plotting")
            val copy = new ItemStack(itemPhotomaskSet)
            ICData.copyDesign(mask,copy)
            copy.getTagCompound.getCompoundTag("tilemap").setString("name","independent")
            assert(ItemICBlueprint.getICName(mask) == "Production regression" &&
                mask.getTagCompound.getCompoundTag("tilemap").getString("name") == "Production regression",
                "Production stages shared mutable design NBT")

            val lithography = place(1).asInstanceOf[TileLithographyTable]
            val lithographyMenu = lithography.createContainer(player)
            player.inventory.setInventorySlotContents(0, mask)
            player.inventory.setInventorySlotContents(9, new ItemStack(itemRoughSiliconWafer))
            assert(!lithographyMenu.transferStackInSlot(player, 27).isEmpty && !lithographyMenu.transferStackInSlot(player, 0).isEmpty)
            assert(!lithographyMenu.transferStackInSlot(player, 36).isEmpty && player.inventory.getStackInSlot(8).getItem == itemPhotomaskSet,
                "Lithography input did not return to the end of the hotbar")
            assert(!lithographyMenu.transferStackInSlot(player, 35).isEmpty)
            lithography.cond.Vloc = 200
            world.rand.setSeed(0L)
            ticks(lithography,1201,true)
            val valid = lithography.getStackInSlot(2).copy()
            val rejected = lithography.getStackInSlot(3)
            val count = new YieldCalculator(Size(16,16),ProcessNode.PROCESS_64NM,WaferType.ROUGH_WAFER).getCappedDieCount
            assert(valid.getCount+rejected.getCount == count && valid.getCount <= 64 && rejected.getCount <= 64,
                "Lithography lost dies or exceeded slot capacity")
            assert(!valid.isEmpty && lithography.getStackInSlot(0).getCount == 1 && lithography.getStackInSlot(1).isEmpty)
            assert(count == 16 && WaferType.ROUGH_WAFER.getWaferWidth == 4096,"Basic production differs from 1.21.1")
            assert(new YieldCalculator(Size(16,16),ProcessNode.PROCESS_64NM,WaferType.ROUGH_WAFER).getDefectChancePerDie == 0.5)

            val packaging = place(2).asInstanceOf[TilePackagingTable]
            valid.setCount(1)
            val packagingMenu = packaging.createContainer(player)
            player.inventory.setInventorySlotContents(9, valid)
            player.inventory.setInventorySlotContents(10, PartDefs.PLATE.makeStack)
            assert(!packagingMenu.transferStackInSlot(player, 0).isEmpty && packaging.getStackInSlot(4).getItem == itemValidDie)
            assert(!packagingMenu.transferStackInSlot(player, 1).isEmpty && player.inventory.getStackInSlot(0).isItemEqual(PartDefs.PLATE.makeStack) &&
                packaging.getStackInSlot(0).isEmpty, "Packaging sent a shift-clicked plate to the grid")
            for slot <- packaging.cornerSlots do packaging.setInventorySlotContents(slot,PartDefs.PLATE.makeStack)
            for r <- 0 until 4 do packaging.setInventorySlotContents(packaging.sideSlots(r),packaging.getPlateFor(ICData.getInterfaceType(valid,r)).makeStack)
            assert(packaging.canStartWork)
            packaging.setInventorySlotContents(packaging.sideSlots(2),PartDefs.PLATE.makeStack)
            assert(!packaging.canStartWork && (packaging.getProblematicSlotMask & (1<<packaging.sideSlots(2))) != 0,
                "Packaging accepted the wrong bundled interface plate")
            packaging.setInventorySlotContents(packaging.sideSlots(2),PartDefs.BUNDLEDPLATE.makeStack)
            packaging.cond.Vloc = 200
            ticks(packaging,401,true)
            val output = packaging.getStackInSlot(9)
            assert(output.getItem == mrtjp.projectred.ProjectRedIntegration.itemPartGate && ItemICBlueprint.hasICInside(output))
            assert((0 until 9).forall(i => packaging.getStackInSlot(i).isEmpty),"Packaging ingredient accounting changed")
            assert(ItemICBlueprint.loadTileMap(output).tiles.size == 3 && ItemICBlueprint.getICName(output) == "Production regression")
            player.setPosition(pos.getX+0.5,pos.getY+0.5,pos.getZ+0.5)
            val container = packaging.createContainer(player)
            assert(container.canInteractWith(player))
            player.setPosition(pos.getX+20,pos.getY,pos.getZ)
            assert(!container.canInteractWith(player),"Production machine container allowed distant access")
        } finally {
            world.setBlockToAir(pos)
            clock.getWorldInfo.setWorldTotalTime(time)
        }
    }
}
