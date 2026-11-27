/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.fabrication

import codechicken.lib.colour.EnumColour
import codechicken.lib.data.{MCDataInput, MCDataOutput}
import mrtjp.projectred.transmission.WireDef
import net.minecraft.nbt.NBTTagCompound
import net.minecraftforge.fml.relauncher.{Side, SideOnly}

trait IICBundledEmitter

trait IBundledCableICPart extends IICBundledEmitter
{
    def getBundledColour:Int
}

class BundledCableICTile extends WireICTile with IBundledCableICPart
{
    var colour:Byte = -1

    override def save(tag:NBTTagCompound): Unit =
    {
        super.save(tag)
        tag.setByte("colour", colour)
    }

    override def load(tag:NBTTagCompound): Unit =
    {
        super.load(tag)
        colour = tag.getByte("colour")
    }

    override def writeDesc(out:MCDataOutput): Unit =
    {
        super.writeDesc(out)
        out.writeByte(colour)
    }

    override def readDesc(in:MCDataInput): Unit =
    {
        super.readDesc(in)
        colour = in.readByte()
    }

    override def getPartType = ICTileDefs.BundledCable

    override def canConnectTile(part:ICTile, r:Int) = part match
    {
        case b:IBundledCableICPart => b.getBundledColour == -1 || colour == -1 || b.getBundledColour == colour
        case ins:IInsulatedRedwireICPart => true
        case be:IICBundledEmitter => true
        case _ => false
    }

    override def getBundledColour = colour

    override def isNetOutput(r:Int) = false
    override def isNetInput(r:Int) = false

    /**
      * Returns the type of connection on side r:
      * SingleWire = 0, PortWire = 1, BusWire = 2
      */
    override def getConnType(r:Int) = 2

    override def getInputColourMask(r:Int) = 0xFFFF
    override def getOutputColourMask(r:Int) = 0

    override def cacheStateRegisters(linker:ISELinker): Unit ={}
    override def onRegistersChanged(regIDs:Set[Int]): Unit ={}

    override private[fabrication] def wireType = WireDef.BUNDLED_WIRES(if colour == -1 then 0 else (colour & 15) + 1)

    @SideOnly(Side.CLIENT)
    override def getPartName = (if colour != -1 then EnumColour.values()(colour&0xFF).name+" " else "")+"Bundled cable"

    @SideOnly(Side.CLIENT)
    override def getPickOp = TileEditorOpDefs.values(TileEditorOpDefs.NeutralBundledCable.ordinal+colour+1).getOp
}
