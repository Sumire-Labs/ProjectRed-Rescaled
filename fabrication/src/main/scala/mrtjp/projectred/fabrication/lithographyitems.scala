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

    /** Names the design the item carries, as the blueprint and the finished gate do. */
    abstract override def addInformation(stack:ItemStack, world:net.minecraft.world.World, tooltip:java.util.List[String],
                                         flag:net.minecraft.client.util.ITooltipFlag):Unit =
        super.addInformation(stack, world, tooltip, flag)
        ItemICChip.addInfo(stack, tooltip)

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
