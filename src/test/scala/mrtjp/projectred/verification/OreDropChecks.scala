package mrtjp.projectred.verification

import com.mojang.authlib.GameProfile
import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.ProjectRedExploration.*
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.exploration.OreDefs
import net.minecraft.block.SoundType
import net.minecraft.block.state.IBlockState
import net.minecraft.entity.item.{EntityItem, EntityXPOrb}
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.{Blocks, Enchantments, Items}
import net.minecraft.inventory.{Container, InventoryCrafting}
import net.minecraft.item.ItemStack
import net.minecraft.item.crafting.{CraftingManager, FurnaceRecipes}
import net.minecraft.network.{EnumPacketDirection, NetHandlerPlayServer, NetworkManager, Packet}
import net.minecraft.tileentity.TileEntityFurnace
import net.minecraft.util.EnumHand
import net.minecraft.util.math.{AxisAlignedBB, BlockPos}
import net.minecraft.world.{GameType, WorldServer}
import net.minecraftforge.common.util.FakePlayerFactory
import net.minecraftforge.oredict.OreDictionary

import scala.jdk.CollectionConverters.*

object OreDropChecks {
    def run(world:WorldServer):Unit = {
        import net.minecraft.entity.SharedMonsterAttributes
        import net.minecraft.inventory.EntityEquipmentSlot
        for (item,damage)<-Seq(ProjectRedExploration.itemRubySickle->4D,
            ProjectRedExploration.itemSapphireSickle->4D,ProjectRedExploration.itemPeridotSickle->3.75D) do {
            val attributes=item.getAttributeModifiers(EntityEquipmentSlot.MAINHAND,new net.minecraft.item.ItemStack(item))
            assert(attributes.get(SharedMonsterAttributes.ATTACK_DAMAGE.getName).asScala.map(_.getAmount).sum==damage)
            assert(math.abs(attributes.get(SharedMonsterAttributes.ATTACK_SPEED.getName).asScala.map(_.getAmount).sum+2.8D)<1e-6)
        }
        val block=ProjectRedExploration.blockOres
        val pos=new BlockPos(40,80,28)
        // Pinned generated loot: uniform 1..2 gems or 1..8 dust, then ore_drops bonus.
        val gem=Seq(Seq(2,1,2,1,1,2,1,2,2,1,2,1),Seq(6,8,1,3,6,4,2,2,1,8,6,3))
        val dust=Seq(Seq(6,1,6,1,3,8,3,6,6,1,8,4),Seq(18,24,3,9,18,16,6,6,4,28,24,12))
        for ore<-Seq(OreDefs.ORERUBY,OreDefs.ORESAPPHIRE,OreDefs.OREPERIDOT,OreDefs.OREELECTROTINE);
            (fortune,index)<-Seq(0,3).zipWithIndex do {
            world.rand.setSeed(42)
            val state=block.getStateFromMeta(ore.meta)
            val actual=(0 until 12).map { _ =>
                val drops=block.getDrops(world,pos,state,fortune)
                assert(drops.size==1 && drops.get(0).getItem==ore.makeDropStack.getItem)
                drops.get(0).getCount
            }
            assert(actual==(if ore==OreDefs.OREELECTROTINE then dust else gem)(index),s"Ore drop mismatch: ${ore.getVariantName}, fortune $fortune: $actual")
            for _<-0 until 24 do {
                val xp=block.getExpDrop(state,world,pos,fortune)
                assert(xp>=ore.minXP && xp<=ore.maxXP)
                assert(block.damageDropped(state)==ore.meta,"Silk-touch metadata changed")
            }
        }
        val copper = block.getDrops(world,pos,block.getStateFromMeta(OreDefs.ORECOPPER.meta),3)
        assert(copper.size == 1 && ItemStack.areItemStacksEqual(copper.get(0), OreDefs.ORECOPPER.makeStack),
            "Copper should drop its existing ore")
        checkRawMetals(world, pos.east(3))
    }

    private def checkRawMetals(world:WorldServer, pos:BlockPos):Unit = {
        val player = FakePlayerFactory.get(world, new GameProfile(java.util.UUID.randomUUID(), "PRRawMetalChecks"))
        // Forge sends a block update during survival mining, even for a fake player.
        player.connection = new NetHandlerPlayServer(world.getMinecraftServer, new NetworkManager(EnumPacketDirection.SERVERBOUND), player) {
            override def sendPacket(packet:Packet[?]):Unit = ()
        }
        player.interactionManager.setGameType(GameType.SURVIVAL)
        val area = new AxisAlignedBB(pos).grow(.25)
        val furnaces = FurnaceRecipes.instance()
        def grid(width:Int, height:Int):InventoryCrafting = new InventoryCrafting(new Container {
            override def canInteractWith(player:EntityPlayer):Boolean = true
        }, width, height)

        def pick(item:net.minecraft.item.Item, fortune:Int = 0, silk:Boolean = false):ItemStack = {
            val tool = new ItemStack(item)
            if fortune > 0 then tool.addEnchantment(Enchantments.FORTUNE, fortune)
            if silk then tool.addEnchantment(Enchantments.SILK_TOUCH, 1)
            tool
        }

        def mine(state:IBlockState, tool:ItemStack):Vector[ItemStack] = {
            world.setBlockState(pos, state, 3)
            player.setHeldItem(EnumHand.MAIN_HAND, tool)
            assert(player.interactionManager.tryHarvestBlock(pos), s"Could not break $state in survival")
            assert(world.getEntitiesWithinAABB(classOf[EntityXPOrb], area).isEmpty, s"$state granted mining experience")
            val entities = world.getEntitiesWithinAABB(classOf[EntityItem], area).asScala.filterNot(_.isDead)
            val result = entities.map(_.getItem.copy()).toVector
            entities.foreach(_.setDead())
            result
        }

        try {
            for (ore, raw, storage, ingot, suffix, pickaxe, weakerPick) <- Seq(
                (OreDefs.ORETIN, itemRawTin, blockRawTin, PartDefs.TININGOT, "Tin", Items.STONE_PICKAXE, Items.WOODEN_PICKAXE),
                (OreDefs.ORESILVER, itemRawSilver, blockRawSilver, PartDefs.SILVERINGOT, "Silver", Items.IRON_PICKAXE, Items.STONE_PICKAXE)
            ) do {
                val oreStack = ore.makeStack
                val rawStack = new ItemStack(raw)
                val blockStack = new ItemStack(storage)
                val state = blockOres.getStateFromMeta(ore.meta)
                val storageState = storage.getDefaultState
                assert(ore.meta == (if suffix == "Tin" then 4 else 5), "An existing ore ID changed")
                assert(storageState.getBlockHardness(world, pos) == 2.0F && storage.getExplosionResistance(null) == 6.0F)
                assert(storage.getSoundType(storageState, world, pos, player) == SoundType.METAL)

                val normal = mine(state, pick(pickaxe))
                assert(normal.size == 1 && ItemStack.areItemStacksEqual(normal.head, rawStack))
                val silk = mine(state, pick(pickaxe, 3, silk = true))
                assert(silk.size == 1 && ItemStack.areItemStacksEqual(silk.head, oreStack),
                    s"Silk Touch expected $oreStack, got $silk")
                val fortune = mine(state, pick(pickaxe, 3))
                assert(fortune.size == 1 && fortune.head.getItem == raw && (1 to 4).contains(fortune.head.getCount),
                    s"Incorrect survival Fortune drops for $suffix: $fortune")
                assert(mine(state, pick(weakerPick)).isEmpty, "Ore dropped with an insufficient pickaxe")
                assert(mine(storageState, pick(weakerPick)).isEmpty, "Raw storage block dropped with an insufficient pickaxe")
                val storageDrops = mine(storageState, pick(pickaxe, 3))
                assert(storageDrops.size == 1 && ItemStack.areItemStacksEqual(storageDrops.head, blockStack),
                    "Fortune modified the raw storage block drop")
                assert((1 to 3).forall(level => (0 until 3).forall { roll =>
                    val rng = new java.util.Random(42L + roll)
                    world.rand.setSeed(42L + roll)
                    val expected = math.max(1, rng.nextInt(level + 2))
                    val drops = blockOres.getDrops(world, pos, state, level)
                    drops.size == 1 && drops.get(0).getItem == raw && drops.get(0).getCount == expected
                }), s"$suffix did not use the pinned ore_drops Fortune formula")

                assert(OreDictionary.getOres("raw" + suffix).asScala.exists(_.isItemEqual(rawStack)))
                assert(OreDictionary.getOres("blockRaw" + suffix).asScala.exists(_.isItemEqual(blockStack)))
                val packing = grid(3, 3)
                for slot <- 0 until 9 do packing.setInventorySlotContents(slot, rawStack.copy())
                assert(ItemStack.areItemStacksEqual(CraftingManager.findMatchingResult(packing, world), blockStack))
                packing.setInventorySlotContents(0, ingot.makeStack)
                assert(CraftingManager.findMatchingResult(packing, world).isEmpty, "Packing accepted an ingot")
                val unpacking = grid(2, 2)
                unpacking.setInventorySlotContents(0, blockStack)
                val unpacked = CraftingManager.findMatchingResult(unpacking, world)
                assert(unpacked.getItem == raw && unpacked.getCount == 9)
                assert(furnaces.getSmeltingResult(blockStack).isEmpty, "Raw storage block can be smelted directly")

                for input <- Seq(oreStack, rawStack) do {
                    assert(ItemStack.areItemStacksEqual(furnaces.getSmeltingResult(input), ingot.makeStack))
                    assert(math.abs(furnaces.getSmeltingExperience(ingot.makeStack) - .7F) < 1e-6)
                    world.setBlockState(pos, Blocks.FURNACE.getDefaultState, 3)
                    val furnace = world.getTileEntity(pos).asInstanceOf[TileEntityFurnace]
                    furnace.setInventorySlotContents(0, input.copy())
                    furnace.setInventorySlotContents(1, new ItemStack(Items.COAL))
                    for _ <- 0 until 199 do furnace.update()
                    assert(furnace.getStackInSlot(2).isEmpty && furnace.getField(2) == 199,
                        "Raw metal chain did not use the 200-tick furnace recipe")
                    furnace.update()
                    assert(furnace.getStackInSlot(0).isEmpty &&
                        ItemStack.areItemStacksEqual(furnace.getStackInSlot(2), ingot.makeStack))
                    furnace.clear()
                    world.setBlockToAir(pos)
                }
            }
            println("PROJECTRED_RAW_METALS_PASS: survival and Silk Touch drops, Fortune, tiers, storage and 200-tick smelting")
        } finally {
            player.inventory.clear()
            world.setBlockToAir(pos)
        }
    }
}
