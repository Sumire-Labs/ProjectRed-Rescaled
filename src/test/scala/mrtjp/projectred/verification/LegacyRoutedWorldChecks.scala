package mrtjp.projectred.verification

import codechicken.multipart.BlockMultipart
import mrtjp.projectred.{ProjectRedFabrication, ProjectRedIntegration, ProjectRedTransportation}
import mrtjp.projectred.core.{LegacySaveMigration, PartDefs}
import mrtjp.projectred.fabrication.{ICData, ItemICBlueprint, TileICPrinter, TilePackagingTable}
import mrtjp.projectred.integration.GateDefinition
import mrtjp.projectred.transportation.pneumatics.part.PneumaticTubePart
import net.minecraft.init.Items
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntityChest
import net.minecraft.util.EnumHand
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer
import net.minecraftforge.common.util.FakePlayerFactory

object LegacyRoutedWorldChecks {
    private def pos(x:Int) = new BlockPos(x,80,8)

    private def records(tag:NBTTagCompound, key:String):Seq[NBTTagCompound] = {
        val list = tag.getTagList(key,10)
        (0 until list.tagCount).map(list.getCompoundTagAt)
    }

    private def assertCargo(stack:ItemStack):Unit =
        assert(stack.getItem == Items.GOLD_INGOT && stack.getCount == 17 && stack.hasTagCompound &&
            stack.getTagCompound.getString("legacy_fixture") == "routed-cargo", s"Unexpected routed cargo: ${stack.serializeNBT()}")

    private def routedChecks(world:WorldServer, reloaded:Boolean):Unit = {
        val tubes = (6 to 9).map(x => BlockMultipart.getPart(world,pos(x),6).asInstanceOf[PneumaticTubePart])
        assert(tubes.forall(_ != null),"An old routed pipe did not become a Pneumatic Tube")
        def archive(tube:PneumaticTubePart) = tube.getItem.getTagCompound.getCompoundTag(LegacySaveMigration.Key)
        val junction = LegacySaveMigration.original(archive(tubes(1)))
        val oldFlow = records(junction,"itemFlow")
        assert(junction.getString("id") == "projectred-transporation:routed_pipe" && junction.getString("rid").nonEmpty && oldFlow.size == 1,
            "The old router identity or in-flight record was lost")
        val payloads = tubes(1).getPneumaticTransport.getPayloads
        if !reloaded then {
            assert(payloads.size == 1 && payloads.head.getProgress == 71 * 255 / 100,"The routed payload lost its position")
            assertCargo(payloads.head.getItemStack)
            for _ <- 0 until 180 do tubes.foreach(_.update())
        }
        assert(tubes.forall(_.getPneumaticTransport.getPayloads.isEmpty),"The recovered routed payload was queued again")
        val destination = world.getTileEntity(pos(10)).asInstanceOf[TileEntityChest]
        val cargo = (0 until destination.getSizeInventory).map(destination.getStackInSlot).filterNot(_.isEmpty)
        assert(cargo.size == 1,s"Unexpected delivery contents: $cargo")
        assertCargo(cargo.head)

        val chest = world.getTileEntity(pos(5)).asInstanceOf[TileEntityChest]
        for (tube,slot,chipMeta) <- Seq((tubes.head,0,4),(tubes.last,1,0)) do {
            val context = archive(tube)
            val saved = records(LegacySaveMigration.original(context),"chipsitems")
            assert(saved.size == 1 && saved.head.getInteger("Damage") == chipMeta,"Original chip slot data was lost")
            val rom = saved.head.getCompoundTag("tag").getCompoundTag("chipROM")
            assert(!rom.isEmpty,"Legacy router did not retain the chip ROM")
            if chipMeta == 0 then {
                val filter = records(rom,"filteritems")
                assert(filter.size == 1 && filter.head.getCompoundTag("tag").getString("legacy_fixture") == "filter",
                    "Configured response filter was lost")
            }
            val player = FakePlayerFactory.getMinecraft(world)
            player.inventory.clear()
            try {
                if !reloaded then {
                    assert(records(context,"recovered_items").size == 1,"Installed chip was not available for recovery")
                    tube.activate(player,null,ItemStack.EMPTY,EnumHand.MAIN_HAND)
                    val issued = (0 until player.inventory.getSizeInventory).map(player.inventory.getStackInSlot).filterNot(_.isEmpty)
                    assert(issued.size == 1,"Router did not issue exactly one chip")
                    chest.setInventorySlotContents(slot,issued.head.copy())
                }
                val chip = chest.getStackInSlot(slot)
                assert(chip.getItem == ProjectRedTransportation.itemRoutingChip && chip.getCount == 1 &&
                    chip.getItemDamage == chipMeta && chip.getTagCompound.getCompoundTag("chipROM") == rom,
                    "The recovered chip lost its type, count or ROM")
                player.inventory.clear()
                tube.activate(player,null,ItemStack.EMPTY,EnumHand.MAIN_HAND)
                assert(player.inventory.isEmpty && records(archive(tube),"recovered_items").isEmpty,
                    "Routed pipe reissued a recovered chip")
            } finally player.inventory.clear()
        }
        println("PROJECTRED_LEGACY_ROUTED_WORLD_PASS")
    }

    private def printerChecks(world:WorldServer, reloaded:Boolean):Unit = {
        for (x,progress,inputState) <- Seq((12,0.21F,1),(14,0.315F,2)) do {
            val at = pos(x)
            val loaded = if reloaded then None else {
                val legacy = world.getTileEntity(at).asInstanceOf[TileICPrinter]
                assert(legacy != null && !legacy.isWorking && math.abs(legacy.progress - progress) < 0.0001,
                    "The old Printer either lost its recorded progress or was allowed to keep working")
                val tag = legacy.writeToNBT(new NBTTagCompound)
                legacy.updateServer()
                Some(if tag.hasKey(LegacySaveMigration.Key,10) then LegacySaveMigration.original(tag.getCompoundTag(LegacySaveMigration.Key))
                    else tag)
            }
            val table = world.getTileEntity(at).asInstanceOf[TilePackagingTable]
            assert(table != null && !table.isWorking && table.workRemaining == 0,"A Printer resumed old progress as new Packaging work")
            val recovery = table.getStackInSlot(9)
            assert(recovery.getItem == ProjectRedFabrication.itemICChip && recovery.getItemDamage == 2,"Printer recovery archive is missing")
            val contents = recovery.getTagCompound
            val original = LegacySaveMigration.original(contents.getCompoundTag(LegacySaveMigration.Key))
            assert(loaded.forall(_ == original) && original.getBoolean("w") && original.getByte("in") == inputState &&
                math.abs(original.getFloat("prog") - progress) < 0.0001 && original.getFloat("sp") == 0.0005F,
                "Printer archive lost its original progress, speed or input state")
            val archivedInputs = records(original,"icprinteritems")
            val design = archivedInputs.find(_.getInteger("index") == 18).get
            val oldChip = archivedInputs.find(_.getInteger("index") == 19).get
            assert(archivedInputs.size == 9 && design.getCompoundTag("tag").hasKey("tilemap",10) &&
                oldChip.getCompoundTag("tag").hasKey("tilemap",10) == (inputState == 2),
                "The original Printer inventory or design is incomplete")
            val expectedItems = archivedInputs.filterNot(t => inputState == 2 && t.getInteger("index") == 19)
                .map(LegacySaveMigration.readRecoveryItem)
            val recoveredItems = records(contents.getCompoundTag("BlockEntityTag"),"Items").map(LegacySaveMigration.readRecoveryItem)
            assert(expectedItems.size == recoveredItems.size && expectedItems.zip(recoveredItems).forall {
                (expected, recovered) => !expected.isEmpty && ItemStack.areItemStacksEqual(expected,recovered)
            },"Printer recovery changed an ingredient, blueprint or blank wafer")
            val blueprint = recoveredItems.find(_.getItem == ProjectRedFabrication.itemICBlueprint).get
            assert(blueprint.getTagCompound.getCompoundTag("tilemap") == design.getCompoundTag("tag").getCompoundTag("tilemap"),
                "The recovered blueprint lost its circuit")
            val die = table.getStackInSlot(4)
            if inputState == 1 then assert(die.isEmpty && recoveredItems.exists(_.getItem == ProjectRedFabrication.itemRoughSiliconWafer),
                "An unfinished blank chip was not recovered as a wafer")
            else assert(die.getItem == ProjectRedFabrication.itemValidDie && die.getCount == 1 &&
                ICData.canFabricate(die.copy()) && ItemICBlueprint.getICName(die) == "Legacy written print",
                "The written chip was not recovered as a usable die")
            if reloaded then {
                val player = FakePlayerFactory.getMinecraft(world)
                player.inventory.clear()
                player.setHeldItem(EnumHand.MAIN_HAND,recovery)
                table.setInventorySlotContents(table.outputSlot,ItemStack.EMPTY)
                try {
                    def withdrawn = (0 until player.inventory.getSizeInventory).map(player.inventory.getStackInSlot)
                        .filter(stack => !stack.isEmpty && (stack ne recovery))
                    recovery.getItem.onItemRightClick(world,player,EnumHand.MAIN_HAND)
                    assert(withdrawn.size == expectedItems.size &&
                        expectedItems.forall(expected => withdrawn.exists(ItemStack.areItemStacksEqual(expected,_))),
                        "Could not withdraw each of the saved Printer inputs")
                    player.inventory.clear()
                    player.setHeldItem(EnumHand.MAIN_HAND,recovery)
                    recovery.getItem.onItemRightClick(world,player,EnumHand.MAIN_HAND)
                    assert(withdrawn.isEmpty,"Printer archive reissued inputs")
                } finally player.inventory.clear()
                if inputState == 2 then {
                    for slot <- table.cornerSlots do table.setInventorySlotContents(slot,PartDefs.PLATE.makeStack)
                    for side <- 0 until 4 do
                        table.setInventorySlotContents(table.sideSlots(side),table.getPlateFor(ICData.getInterfaceType(die,side)).makeStack)
                    for _ <- 0 until 400 do {
                        table.cond.Vloc = 200
                        table.updateServer()
                    }
                    assert(table.getStackInSlot(table.outputSlot).isEmpty,"Legacy progress shortened the Packaging Table job")
                    table.cond.Vloc = 200
                    table.updateServer()
                    val gate = table.getStackInSlot(table.outputSlot)
                    assert(gate.getItem == ProjectRedIntegration.itemPartGate && gate.getItemDamage == GateDefinition.ICGate.ordinal &&
                        gate.getCount == 1 && ItemICBlueprint.getICName(gate) == "Legacy written print",
                        "The recovered die did not make its original circuit")
                }
            }
        }
        println("PROJECTRED_LEGACY_PRINTER_WORLD_PASS")
    }

    def run(world:WorldServer, reloaded:Boolean):Unit = {
        routedChecks(world,reloaded)
        printerChecks(world,reloaded)
    }
}
