package mrtjp.projectred.exploration

import mrtjp.core.item.ItemCore
import mrtjp.projectred.ProjectRedExploration
import net.minecraft.item.{Item,ItemStack}
import net.minecraftforge.oredict.OreDictionary

/** Exploration's container tools break on their final use, unlike the Core draw plate. */
abstract class ItemExplorationCraftingDamage extends ItemCore {
    setMaxStackSize(1)
    override def hasContainerItem(stack:ItemStack)=true
    override def getContainerItem(stack:ItemStack):ItemStack = {
        if !stack.isItemStackDamageable then return stack
        val damage=stack.getItemDamage+1
        if damage>=stack.getMaxDamage then ItemStack.EMPTY
        else {
            val remainder=stack.copy()
            remainder.setItemDamage(damage)
            remainder
        }
    }
}

object RepairIngredients {
    def matches(ore:String,stack:ItemStack):Boolean =
        !stack.isEmpty && OreDictionary.getOreIDs(stack).contains(OreDictionary.getOreID(ore))

    def tool(definition:ToolDefs.ToolDef,stack:ItemStack):Boolean = {
        import ProjectRedExploration.*
        val material=definition.mat
        val tag=if material==toolMaterialRuby then "gemRuby"
            else if material==toolMaterialSapphire then "gemSapphire"
            else if material==toolMaterialPeridot then "gemPeridot"
            else material match {
                case Item.ToolMaterial.WOOD => "plankWood"
                case Item.ToolMaterial.STONE => "cobblestone"
                case Item.ToolMaterial.IRON => "ingotIron"
                case Item.ToolMaterial.GOLD => "ingotGold"
                case Item.ToolMaterial.DIAMOND => "gemDiamond"
                case _ => ""
            }
        if tag.isEmpty then definition.repair.isItemEqual(stack) else matches(tag,stack)
    }

    def armor(reference:ItemStack,stack:ItemStack):Boolean = {
        val tag=reference.getMetadata match {
            case 200 => "gemRuby"
            case 201 => "gemSapphire"
            case 202 => "gemPeridot"
            case _ => ""
        }
        if tag.isEmpty then reference.isItemEqual(stack) else matches(tag,stack)
    }
}
