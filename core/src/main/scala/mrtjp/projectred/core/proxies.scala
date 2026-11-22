package mrtjp.projectred.core

import codechicken.lib.packet.PacketCustom
import mrtjp.projectred.ProjectRedCore.*
import mrtjp.projectred.core.PartDefs.*
import net.minecraft.client.renderer.block.model.ModelResourceLocation
import net.minecraft.init.Blocks
import net.minecraftforge.client.model.ModelLoader
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.fml.common.registry.{ForgeRegistries, GameRegistry}
import net.minecraftforge.fml.relauncher.{Side, SideOnly}
import net.minecraftforge.oredict.OreDictionary

class CoreProxy_server extends IProxy
{
    def preinit(): Unit =
    {
        MinecraftForge.EVENT_BUS.register(Configurator)
        MinecraftForge.EVENT_BUS.register(ChunkConnectionUpdates)
        LegacySaveMigration.init()

        /* Item Registration */
        itemPart = new ItemPart
        itemPart.setTranslationKey("projectred.core.itemResource")
        ForgeRegistries.ITEMS.register(itemPart.setRegistryName("resource_item"))

        itemDrawPlate = new ItemDrawPlate
        itemDrawPlate.setTranslationKey("projectred.core.drawplate")
        ForgeRegistries.ITEMS.register(itemDrawPlate.setRegistryName("drawplate"))

        itemScrewdriver = new ItemScrewdriver
        itemScrewdriver.setTranslationKey("projectred.core.screwdriver")
        ForgeRegistries.ITEMS.register(itemScrewdriver.setRegistryName("screwdriver"))

        itemMultimeter = new ItemMultimeter
        itemMultimeter.setTranslationKey("projectred.core.multimeter")
        ForgeRegistries.ITEMS.register(itemMultimeter.setRegistryName("multimeter"))

        /* OreDictionary */
        val woolColors=Array("White","Orange","Magenta","LightBlue","Yellow","Lime","Pink","Gray","LightGray","Cyan","Purple","Blue","Brown","Green","Red","Black")
        for i<-0 until 16 do {
            val wool=new net.minecraft.item.ItemStack(Blocks.WOOL,1,i)
            OreDictionary.registerOre("wool"+woolColors(i),wool)
            OreDictionary.registerOre("blockWool",wool)
        }
        for i <- 0 until 16 do
            OreDictionary.registerOre(PartDefs.oreDictDefinitionIllumar, PartDefs.ILLUMARS(i).makeStack)

        OreDictionary.registerOre("gemRuby", PartDefs.RUBY.makeStack)
        OreDictionary.registerOre("gemSapphire", PartDefs.SAPPHIRE.makeStack)
        OreDictionary.registerOre("gemPeridot", PartDefs.PERIDOT.makeStack)
        OreDictionary.registerOre("ingotRedAlloy", PartDefs.REDINGOT.makeStack)
        OreDictionary.registerOre("ingotCopper", PartDefs.COPPERINGOT.makeStack)
        OreDictionary.registerOre("ingotTin", PartDefs.TININGOT.makeStack)
        OreDictionary.registerOre("ingotSilver", PartDefs.SILVERINGOT.makeStack)
        OreDictionary.registerOre("ingotElectrotineAlloy", PartDefs.ELECTROTINEINGOT.makeStack)
        OreDictionary.registerOre("dustElectrotine", PartDefs.ELECTROTINE.makeStack)
    }

    def init(): Unit =
    {
        PacketCustom.assignHandler(CoreSPH.channel, CoreSPH)

        /* Smelting */

        // Circut Plate
        GameRegistry.addSmelting(Blocks.STONE, PLATE.makeStack(2), 0f)
        // Silicon Boule
        GameRegistry.addSmelting(SANDYCOALCOMPOUND.makeStack, SILICONBOULE.makeStack, 0)
        // Infused Silicon
        GameRegistry.addSmelting(REDSILICONCOMPOUND.makeStack, INFUSEDSILICON.makeStack, 0)
        // Energized Silicon
        GameRegistry.addSmelting(GLOWINGSILICONCOMPOUND.makeStack, ENERGIZEDSILICON.makeStack, 0)
        // Red Alloy Ingot
        GameRegistry.addSmelting(REDIRONCOMPOUND.makeStack, REDINGOT.makeStack, 0)
        // Electrotine Ingot
        GameRegistry.addSmelting(ELECTROTINEIRONCOMPOUND.makeStack, ELECTROTINEINGOT.makeStack, 0)
        // Electrosilicon
        GameRegistry.addSmelting(ELECTROTINESILICONCOMPOUND.makeStack, ELECTROSILICON.makeStack, 0)
    }

    def postinit(): Unit ={}
}

class CoreProxy_client extends CoreProxy_server
{
    @SideOnly(Side.CLIENT)
    override def preinit(): Unit =
    {
        super.preinit()
        //RecipeDumper.load()

        for i <- PartDefs.values do i.setCustomModelResourceLocations()
        ModelLoader.setCustomModelResourceLocation(itemDrawPlate, 0, new ModelResourceLocation("projectred:base/tools", "type=draw_plate"))
        ModelLoader.setCustomModelResourceLocation(itemScrewdriver, 0, new ModelResourceLocation("projectred:base/tools", "type=screwdriver"))
        ModelLoader.setCustomModelResourceLocation(itemMultimeter, 0, new ModelResourceLocation("projectred:base/tools", "type=multimeter"))
    }

    @SideOnly(Side.CLIENT)
    override def init(): Unit =
    {
        super.init()
        PacketCustom.assignHandler(CoreCPH.channel, CoreCPH)
    }

    @SideOnly(Side.CLIENT)
    override def postinit(): Unit =
    {
        super.postinit()
        MinecraftForge.EVENT_BUS.register(RenderHalo)
    }
}

object CoreProxy extends CoreProxy_client
