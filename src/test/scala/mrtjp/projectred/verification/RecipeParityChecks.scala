package mrtjp.projectred.verification

import com.google.gson.JsonParser
import java.io.InputStreamReader
import mrtjp.projectred.{ProjectRedCore,ProjectRedExploration}
import mrtjp.projectred.core.ShapelessOreNBTCopyRecipe
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.{Blocks,Items}
import net.minecraft.inventory.{Container,InventoryCrafting}
import net.minecraft.item.ItemStack
import net.minecraft.item.crafting.Ingredient
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.{NonNullList,ResourceLocation}
import net.minecraft.world.WorldServer
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.oredict.OreDictionary
import scala.jdk.CollectionConverters.*

object RecipeParityChecks {
    private def grid(width:Int=3,height:Int=3):InventoryCrafting = new InventoryCrafting(new Container {
        def canInteractWith(player:EntityPlayer)=true
    },width,height)
    private def recipe(id:String) = {
        val exact=ForgeRegistries.RECIPES.getValue(new ResourceLocation(id))
        val found=if exact!=null then exact else ForgeRegistries.RECIPES.getValue(new ResourceLocation(id.toLowerCase(java.util.Locale.ROOT)))
        assert(found!=null,s"Missing compared recipe $id")
        found
    }
    private def stack(spec:String):ItemStack = {
        if spec.isEmpty then return ItemStack.EMPTY
        if spec.startsWith("micro|") then {
            val fields=spec.split("\\|")
            val factory=codechicken.microblock.MicroIngredientFactory.material_factories(fields(1))
            return codechicken.microblock.ItemMicroPart.create(factory,fields(2).toInt,fields(3))
        }
        if spec.startsWith("#") then {
            val choices=OreDictionary.getOres(spec.substring(1))
            assert(!choices.isEmpty,s"Compared ingredient alias is empty: $spec")
            val result=choices.get(0).copy();result.setCount(1)
            if result.getMetadata==32767 then result.setItemDamage(0)
            result
        } else {
            val split=spec.lastIndexOf('@')
            val item=ForgeRegistries.ITEMS.getValue(new ResourceLocation(spec.substring(0,split)))
            assert(item!=null,s"Compared ingredient item is missing: $spec")
            val damage=spec.substring(split+1).toInt
            new ItemStack(item,1,if damage==32767 then 7 else damage)
        }
    }
    def run(world:WorldServer):Unit = {
        val stream=getClass.getResourceAsStream("/recipe-parity.json")
        val reader=new InputStreamReader(stream,java.nio.charset.StandardCharsets.UTF_8)
        val fixtures=try new JsonParser().parse(reader).getAsJsonObject finally reader.close()
        assert(fixtures.get("reference").getAsString=="e631f983c9b31c79f04deffa92ae5e68468326a0")
        val entries=fixtures.getAsJsonArray("recipes").asScala
        val retained=fixtures.getAsJsonArray("retainedRecipes").asScala
        val enabledRetained=retained.filter { entry=>
            val data=entry.getAsJsonObject
            if data.has("enabledBy") then assert(data.get("enabledBy").getAsString=="enableDiamondBlockBreaker")
            if data.has("enabledBy") && !mrtjp.projectred.core.Configurator.enableDiamondBlockBreaker then {
                assert(ForgeRegistries.RECIPES.getValue(new ResourceLocation(data.get("id").getAsString))==null,
                    "Disabled legacy recipe ignored its existing configuration")
                false
            } else true
        }
        for entry<-entries++enabledRetained do {
            val data=entry.getAsJsonObject
            val id=data.get("id").getAsString
            val r=recipe(id)
            val input=grid()
            val width=data.get("width").getAsInt
            val ingredients=data.getAsJsonArray("inputs").asScala.map(_.getAsString)
            for (value,i)<-ingredients.zipWithIndex do
                input.setInventorySlotContents(if width==0 then i else i%width+i/width*3,stack(value))
            assert(r.matches(input,world),s"Pinned ingredient fixture does not craft: $id")
            val expected=stack(data.get("output").getAsString)
            val output=r.getCraftingResult(input)
            assert(output.isItemEqual(expected) && output.getCount==data.get("count").getAsInt,s"Compared recipe output mismatch: $id")
            val occupied=(0 until 9).find(i=> !input.getStackInSlot(i).isEmpty).get
            if id=="projectred-core:tools/draw_plate" then {
                val piece=input.getStackInSlot(occupied)
                val renamed=piece.copy();renamed.setStackDisplayName("Non-default component")
                input.setInventorySlotContents(occupied,renamed)
                assert(!r.matches(input,world),"Strict microblock material ingredient accepted extra components")
                input.setInventorySlotContents(occupied,piece)
            }
            input.setInventorySlotContents(occupied,ItemStack.EMPTY)
            assert(!r.matches(input,world),s"Compared recipe accepts missing ingredients: $id")
        }

        val colors=Seq("white","orange","magenta","light_blue","yellow","lime","pink","gray","light_gray","cyan","purple","blue","brown","green","red","black")
        for from<-0 until 16;to<-0 until 16 do {
            val inv=grid(2,2)
            val bag=new ItemStack(ProjectRedExploration.itemBackpack,1,from)
            val tag=new NBTTagCompound;val cargo=new NBTTagCompound
            cargo.setInteger("count",41);tag.setTag("cargo",cargo);tag.setString("owner","bag")
            bag.setTagCompound(tag)
            val dye=stack("#dye"+colors(to).split('_').map(_.capitalize).mkString)
            val bait=new NBTTagCompound;bait.setString("owner","dye");dye.setTagCompound(bait)
            inv.setInventorySlotContents(0,dye);inv.setInventorySlotContents(3,bag)
            val r=recipe("projectred-exploration:items/backpack/"+colors(to)+"_re_colour")
            assert(r.matches(inv,world)==(from!=to),"Backpack recoloring accepts its existing color")
            val output=r.getCraftingResult(inv)
            if from==to then assert(output.isEmpty)
            else {
                assert(output.getMetadata==to && output.getTagCompound.getString("owner")=="bag","Tagged dye replaced backpack data")
                output.getTagCompound.getCompoundTag("cargo").setInteger("count",0)
                assert(bag.getTagCompound.getCompoundTag("cargo").getInteger("count")==41,"Recolored backpack shared its contents tag")
                inv.setInventorySlotContents(1,new ItemStack(Items.STICK))
                assert(!r.matches(inv,world) && r.getCraftingResult(inv).isEmpty,"Backpack dye recipe accepts extra items")
            }
        }
        val gin=recipe("projectred-exploration:misc/wool_2_string")
        for color<-0 until 16 do {
            val inv=grid(2,2)
            inv.setInventorySlotContents(0,new ItemStack(Blocks.WOOL,1,color))
            inv.setInventorySlotContents(1,new ItemStack(ProjectRedExploration.itemWoolGin,1,7))
            assert(gin.matches(inv,world) && gin.getCraftingResult(inv).getCount==4,"Wool Gin only accepted white wool")
            assert(gin.getRemainingItems(inv).get(1).getItemDamage==8,"Wool Gin remainder lost tool damage")
        }

        val tools=Seq(ProjectRedExploration.itemWoolGin,ProjectRedExploration.itemGoldSaw,
            ProjectRedExploration.itemRubySaw,ProjectRedExploration.itemSapphireSaw,ProjectRedExploration.itemPeridotSaw)
        for tool<-tools do {
            val used=new ItemStack(tool,1,7);used.setStackDisplayName("Named crafting tool")
            val remainder=tool.getContainerItem(used)
            assert(remainder.getItemDamage==8 && remainder.getDisplayName=="Named crafting tool","Crafting wear lost tool data")
            remainder.setStackDisplayName("Independent remainder")
            assert(used.getDisplayName=="Named crafting tool")
            assert(tool.getContainerItem(new ItemStack(tool,1,tool.getMaxDamage-1)).isEmpty,"Exploration crafting tool survived its final use")
            assert(tool.isRepairable,"Exploration tool incorrectly disables normal repair")
        }
        val plate=new ItemStack(ProjectRedCore.itemDrawPlate,1,7);plate.setStackDisplayName("Named plate")
        assert(ProjectRedCore.itemDrawPlate.getContainerItem(plate).getDisplayName=="Named plate")
        assert(ProjectRedExploration.itemRubySaw.getItemEnchantability==10 && ProjectRedExploration.itemPeridotSaw.getItemEnchantability==14)
        val alternateRuby=new ItemStack(Items.PRISMARINE_SHARD)
        val alternateSapphire=new ItemStack(Items.PRISMARINE_CRYSTALS)
        OreDictionary.registerOre("gemRuby",alternateRuby);OreDictionary.registerOre("gemSapphire",alternateSapphire)
        assert(ProjectRedExploration.itemRubySaw.getIsRepairable(new ItemStack(ProjectRedExploration.itemRubySaw),alternateRuby))
        assert(ProjectRedExploration.itemRubyAxe.getIsRepairable(new ItemStack(ProjectRedExploration.itemRubyAxe),alternateRuby))
        assert(ProjectRedExploration.itemRubyHelmet.getIsRepairable(new ItemStack(ProjectRedExploration.itemRubyHelmet),alternateRuby))
        assert(!ProjectRedExploration.itemRubySaw.getIsRepairable(new ItemStack(ProjectRedExploration.itemRubySaw),alternateSapphire),"Tool accepted a different repair material")

        val inputs=NonNullList.create[Ingredient]();inputs.add(Ingredient.fromItem(Items.PAPER))
        val copying=new ShapelessOreNBTCopyRecipe(null,inputs,new ItemStack(Items.DIAMOND))
        val inv=grid(2,2);val paper=new ItemStack(Items.PAPER);val tag=new NBTTagCompound
        tag.setString("source","paper");paper.setTagCompound(tag);inv.setInventorySlotContents(3,paper)
        val result=copying.getCraftingResult(inv);result.getTagCompound.setString("source","changed")
        assert(paper.getTagCompound.getString("source")=="paper","NBT-copy crafting aliases its input tag")
        println(s"PROJECTRED_RECIPE_PARITY_PASS: ${entries.size} pinned recipes, ${enabledRetained.size}/${retained.size} enabled retained recipes, all backpack color pairs, wool colors and independent NBT copies")
    }
}
