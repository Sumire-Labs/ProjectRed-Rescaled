package mrtjp.projectred.exploration

import com.google.gson.{JsonObject,JsonParseException}
import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.core.ShapelessOreNBTCopyRecipe
import net.minecraft.inventory.InventoryCrafting
import net.minecraft.item.{ItemStack,crafting}
import net.minecraft.util.{JsonUtils,NonNullList,ResourceLocation}
import net.minecraft.world.World
import net.minecraftforge.common.crafting.{CraftingHelper,IRecipeFactory,JsonContext}

class BackpackDyeRecipe(group:ResourceLocation,input:NonNullList[crafting.Ingredient],result:ItemStack)
    extends ShapelessOreNBTCopyRecipe(group,input,result) {
    private def backpack(inv:InventoryCrafting):ItemStack =
        (0 until inv.getSizeInventory).map(inv.getStackInSlot).find(_.getItem==ProjectRedExploration.itemBackpack).getOrElse(ItemStack.EMPTY)

    override def matches(inv:InventoryCrafting,world:World):Boolean = {
        val bag=backpack(inv)
        !bag.isEmpty && super.matches(inv,world) && bag.getMetadata!=getRecipeOutput.getMetadata
    }

    override def getCraftingResult(inv:InventoryCrafting):ItemStack = {
        if !matches(inv,null) then return ItemStack.EMPTY
        val bag=backpack(inv)
        if bag.isEmpty || bag.getMetadata==getRecipeOutput.getMetadata then return ItemStack.EMPTY
        val output=bag.copy()
        output.setCount(1)
        output.setItemDamage(getRecipeOutput.getMetadata)
        output
    }
}

object BackpackDyeRecipe {
    class Factory extends IRecipeFactory {
        override def parse(context:JsonContext,json:JsonObject):crafting.IRecipe = {
            val group=JsonUtils.getString(json,"group","")
            val inputs=NonNullList.create[crafting.Ingredient]()
            val entries=JsonUtils.getJsonArray(json,"ingredients").iterator()
            while entries.hasNext do inputs.add(CraftingHelper.getIngredient(entries.next(),context))
            if inputs.size()!=2 then throw new JsonParseException("Backpack dyeing requires one backpack and one dye")
            val output=CraftingHelper.getItemStack(JsonUtils.getJsonObject(json,"result"),context)
            new BackpackDyeRecipe(if group.isEmpty then null else new ResourceLocation(group),inputs,output)
        }
    }
}
