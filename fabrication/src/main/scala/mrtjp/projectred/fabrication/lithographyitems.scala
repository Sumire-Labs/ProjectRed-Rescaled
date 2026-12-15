/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.fabrication

import mrtjp.core.item.ItemCore
import mrtjp.projectred.ProjectRedFabrication
import mrtjp.projectred.fabrication.lithography.WaferType
import mrtjp.projectred.core.CompressedNBT
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.nbt.NBTTagCompound

trait TICDesignItem extends Item:
    abstract override def getNBTShareTag(stack:ItemStack):NBTTagCompound =
        CompressedNBT.encode(super.getNBTShareTag(stack))
    abstract override def readNBTShareTag(stack:ItemStack,tag:NBTTagCompound):Unit =
        super.readNBTShareTag(stack,CompressedNBT.decode(tag))

    /** Describes the design the item carries, as the blueprint and the finished gate do. */
    abstract override def addInformation(stack:ItemStack, world:net.minecraft.world.World, tooltip:java.util.List[String],
                                         flag:net.minecraft.client.util.ITooltipFlag):Unit =
        super.addInformation(stack, world, tooltip, flag)
        ICData.addTooltip(stack, tooltip)

/**
  * The Fabrication production chain items: rough silicon wafer, blank photomask,
  * photomask set, and the valid/invalid die pair.
  *
  * These are produced and consumed by the three tables rather than by crafting
  * recipes. See MIGRATION.md for the chain.
  */
class ItemRoughSiliconWafer extends ItemCore
:
    setCreativeTab(ProjectRedFabrication.tabFabrication)

    /** Grade of silicon this item carries. Mirrors `BaseSiliconWaferItem`. */
    def getWaferType:WaferType = WaferType.ROUGH_WAFER

    /** Wafer size and defect rate, as `BaseSiliconWaferItem.appendHoverText`. */
    override def addInformation(stack:ItemStack, world:net.minecraft.world.World, tooltip:java.util.List[String],
                                flag:net.minecraft.client.util.ITooltipFlag):Unit =
        import net.minecraft.client.resources.I18n
        import net.minecraft.util.text.TextFormatting.GRAY
        super.addInformation(stack, world, tooltip, flag)
        val wafer = getWaferType
        tooltip.add(s"$GRAY${I18n.format("projectred_fabrication.tooltip.size")}: ${wafer.getWaferWidth}nm x ${wafer.getWaferHeight}nm")
        tooltip.add(s"$GRAY${I18n.format("projectred_fabrication.tooltip.defect_chance")}: " +
            String.format(java.util.Locale.ROOT, "%.2e%% / nm^2", Double.box(wafer.getDefectRatePerUnitArea * 100)))

class ItemBlankPhotomask extends ItemCore
:
    setCreativeTab(ProjectRedFabrication.tabFabrication)

class ItemPhotomaskSet extends ItemCore with TICDesignItem
:
    setCreativeTab(ProjectRedFabrication.tabFabrication)

class ItemValidDie extends ItemCore with TICDesignItem
:
    setCreativeTab(ProjectRedFabrication.tabFabrication)

class ItemInvalidDie extends ItemCore
:
    setCreativeTab(ProjectRedFabrication.tabFabrication)
