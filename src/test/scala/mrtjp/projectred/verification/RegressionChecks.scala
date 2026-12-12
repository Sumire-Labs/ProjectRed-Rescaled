package mrtjp.projectred.verification

import mrtjp.projectred.core.{WirePropagator, PropagationRun}
import mrtjp.projectred.expansion.{ItemStorage, TileProjectBench}
import mrtjp.projectred.ProjectRedExpansion
import codechicken.lib.data.{MCDataInputWrapper, MCDataOutputWrapper}
import net.minecraft.init.Items
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.world.WorldServer
import net.minecraft.util.math.BlockPos
import net.minecraftforge.fml.common.Loader
import net.minecraftforge.common.util.FakePlayerFactory
import com.mojang.authlib.GameProfile
import java.util.UUID
import io.netty.buffer.Unpooled

object RegressionChecks {
    private def barrelSynchronization(world:WorldServer, pos:BlockPos):Unit = {
        def newBarrel():mrtjp.projectred.exploration.TileBarrel = {
            val tile = new mrtjp.projectred.exploration.TileBarrel
            tile.setWorld(world)
            tile.setPos(pos)
            tile
        }
        val barrel = newBarrel()
        val replica = newBarrel()
        val dye = new ItemStack(Items.DYE,64,4)
        dye.getOrCreateSubCompound("barrel_test").setString("label","lapis")
        def dyeStack(count:Int):ItemStack = {
            val stack = dye.copy()
            stack.setCount(count)
            stack
        }
        def description() = {
            val bytes = new java.io.ByteArrayOutputStream
            barrel.writeDesc(new MCDataOutputWrapper(bytes))
            new MCDataInputWrapper(new java.io.ByteArrayInputStream(bytes.toByteArray))
        }
        def checkReplica(count:Int):Unit = {
            assert(replica.getStoredAmount == count,"Barrel synchronization lost its total item count")
            val contents = replica.getStackInSlot(1)
            assert(contents.getItem == dye.getItem && contents.getItemDamage == dye.getItemDamage &&
                contents.getTagCompound == dye.getTagCompound,"Barrel synchronization lost item identity")
        }
        val extra = dyeStack(9)
        assert(barrel.importStack(dyeStack(64)) == 64 && barrel.importStack(extra) == 9 && extra.isEmpty)
        val untagged = new ItemStack(Items.DYE,3,4)
        assert(barrel.importStack(untagged) == 0 && untagged.getCount == 3,"Barrel accepted a different item key")
        replica.readDesc(description())
        checkReplica(73)

        assert(barrel.importStack(dyeStack(5)) == 5)
        val update = description()
        assert(update.readBoolean())
        replica.read(update,2)
        checkReplica(78)
        barrel.silentClear()
        replica.readDesc(description())
        assert(replica.isEmpty && replica.getStoredAmount == 0)

        // ItemStack queries on a zero-count template see air's limit rather than the item's.
        // Packs may change the pearl's limit, so derive the expected split from the installed item.
        val pearlLimit = new ItemStack(Items.ENDER_PEARL).getMaxStackSize
        val firstPearls = barrel.importStack(new ItemStack(Items.ENDER_PEARL,20))
        assert(firstPearls == math.min(20,pearlLimit), s"Barrel accepted $firstPearls of 20 pearls with a stack limit of $pearlLimit")
        if firstPearls < 20 then assert(barrel.importStack(new ItemStack(Items.ENDER_PEARL,20-firstPearls)) == 20-firstPearls)
        replica.readDesc(description())
        assert(replica.getStoredAmount == 20 && replica.getStackInSlot(1).getCount == math.min(20,pearlLimit),
            s"Barrel replica holds ${replica.getStoredAmount} pearls, output stack ${replica.getStackInSlot(1).getCount}, limit $pearlLimit")
        println("PROJECTRED_BARREL_API_PASS: matching inputs, exact tags and counts, and initial/update synchronization")
    }

    def run(world:WorldServer):Unit = {
        for module <- Seq("core","transmission","integration","fabrication","illumination","transportation","expansion","relocation","exploration","compat") do
            assert(Loader.isModLoaded("projectred-"+module), "Missing module: "+module)

        val original = new ItemStorage
        val iron = new ItemStack(Items.IRON_INGOT, 7)
        val tag = new NBTTagCompound
        tag.setString("marker", "preserve-me")
        iron.setTagCompound(tag)
        original.add(iron)
        original.add(new ItemStack(Items.GOLD_INGOT, 11))
        val saved = new NBTTagCompound
        original.save(saved)
        val restored = new ItemStorage
        restored.load(saved)
        val first = restored.poll().payload.makeStack
        val second = restored.poll().payload.makeStack
        assert(first.getItem == Items.IRON_INGOT && first.getCount == 7 && first.getTagCompound == tag, "Payload NBT/FIFO changed")
        assert(second.getItem == Items.GOLD_INGOT && second.getCount == 11 && restored.isEmpty, "Payload count changed")
        restored.load(saved)
        restored.load(saved)
        restored.poll(); restored.poll()
        assert(restored.isEmpty, "Repeated load duplicated payloads")

        val bench = new TileProjectBench
        bench.setWorld(world)
        bench.setPos(new BlockPos(0,80,0))
        bench.setInventorySlotContents(9, iron.copy())
        val benchTag = new NBTTagCompound
        bench.save(benchTag)
        val benchCopy = new TileProjectBench
        benchCopy.setWorld(world)
        benchCopy.setPos(new BlockPos(0,80,0))
        benchCopy.load(benchTag)
        assert(ItemStack.areItemStacksEqual(benchCopy.getStackInSlot(9), iron), "Project Bench inventory round trip failed")

        val sentinel = new RuntimeException("injected neighbor failure")
        WirePropagator.reset()
        try WirePropagator.withoutWirePower { throw sentinel }
        catch { case e:RuntimeException => assert(e eq sentinel) }
        assert(WirePropagator.redwiresProvidePower, "Wire power flag remained disabled")
        try WirePropagator.withRedwiresConnectable(false) { throw sentinel }
        catch { case e:RuntimeException => assert(e eq sentinel) }
        assert(WirePropagator.redwiresConnectable, "Wire connection flag remained disabled")
        WirePropagator.withoutWirePower {
            WirePropagator.withoutWirePower { () }
            assert(!WirePropagator.redwiresProvidePower, "Nested signal calculation restored the wrong state")
        }
        val run = new PropagationRun
        run.world = world
        run.parent = new PropagationRun
        run.clear()
        assert(run.world == null && run.parent == null, "Pooled propagation retains a world")
        WirePropagator.reset()
        assert(WirePropagator.reusableRuns.empty(), "Server reset retained propagation runs")

        val player = FakePlayerFactory.get(world, new GameProfile(UUID.randomUUID(), "PRSmokePlayer"))
        val barrel = new mrtjp.projectred.exploration.TileBarrel
        barrel.setWorld(world)
        barrel.setPos(new BlockPos(2,80,0))
        val barrelItems = new ItemStack(Items.IRON_INGOT, 5)
        assert(barrel.importStack(barrelItems) == 5)
        val wrapper = new mrtjp.projectred.exploration.BarrelInvWrapper(barrel)
        val ironKey = mrtjp.core.item.ItemKey.get(new ItemStack(Items.IRON_INGOT))
        wrapper.setHidePerType(true)
        assert(wrapper.getItemCount(ironKey) == 4)
        assert(wrapper.extractItem(ironKey, 100) == 4 && barrel.getStoredAmount == 1, "Barrel extracted its hidden item")
        assert(wrapper.getAllItemStacks.isEmpty, "Hidden barrel item was advertised")
        barrelSynchronization(world,barrel.getPos)
        val wirePos = new BlockPos(4,80,0)
        world.setBlockState(wirePos.down(), net.minecraft.init.Blocks.REDSTONE_BLOCK.getDefaultState)
        val wire = new mrtjp.projectred.transmission.RedAlloyWirePart
        wire.preparePlacement(1,0)
        codechicken.multipart.TileMultipart.addPart(world, wirePos, wire)
        assert((wire.signal & 0xFF) > 0, "Placed wire did not acquire vanilla power")
        val wireTag = new NBTTagCompound
        wire.save(wireTag)
        val wireCopy = new mrtjp.projectred.transmission.RedAlloyWirePart
        wireCopy.load(wireTag)
        assert(wireCopy.signal == wire.signal && wireCopy.side == wire.side, "Wire save format changed")
        world.setBlockToAir(wirePos)
        world.setBlockToAir(wirePos.down())
        val pos = new BlockPos(0, 80, 0)
        world.setBlockState(pos, ProjectRedExpansion.machine2.getDefaultState, 3)
        world.setTileEntity(pos, bench)
        player.setPosition(0.5,80.5,0.5)
        val benchContainer = new mrtjp.projectred.expansion.ContainerProjectBench(player, bench)
        player.openContainer = benchContainer
        assert(benchContainer.canInteractWith(player), "Nearby Project Bench container was rejected")
        assert(mrtjp.projectred.core.TileActions.hasOpenInventory(bench, player), "Open bench was not authorized")
        def playerIdInput(id:Int):MCDataInputWrapper =
            new MCDataInputWrapper(new java.io.ByteArrayInputStream(java.nio.ByteBuffer.allocate(4).putInt(id).array()))
        bench.setInventorySlotContents(0, new ItemStack(Items.IRON_INGOT, 3))
        bench.readFromClient(playerIdInput(player.getEntityId+1000), 2, player)
        assert(bench.getStackInSlot(0).getCount == 3, "Another player's grid action was accepted")
        bench.readFromClient(playerIdInput(player.getEntityId), 2, player)
        assert(bench.getStackInSlot(0).isEmpty, "Authorized Project Bench action was ignored")
        player.openContainer = player.inventoryContainer
        assert(!mrtjp.projectred.core.TileActions.hasOpenInventory(bench, player), "Closed bench was authorized")
        player.setPosition(100,80,100)
        assert(!mrtjp.projectred.core.TileActions.mayEdit(bench, player), "Distant tile action was authorized")
        assert(!benchContainer.canInteractWith(player), "Distant Project Bench inventory container remained usable")
        player.setPosition(0.5,80.5,0.5)
        assert(benchContainer.canInteractWith(player), "Returning to a valid tile did not restore access")
        world.setBlockToAir(pos)
        assert(!benchContainer.canInteractWith(player), "Removed Project Bench inventory container remained usable")
    }
}
