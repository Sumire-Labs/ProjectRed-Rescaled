package mrtjp.projectred.transmission

import codechicken.lib.vec.Rotation
import codechicken.multipart.{BlockMultipart, TileMultipart}
import mrtjp.projectred.api.{IBundledEmitter, IBundledTile, IBundledTileInteraction, ITransmissionAPI}
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.World

class APIImpl_Transmission extends ITransmissionAPI
{
    override def registerBundledTileInteraction(interaction:IBundledTileInteraction): Unit =
    {
        APIImpl_Transmission.interactions :+= interaction
    }

    override def getBundledInput(world:World, pos:BlockPos, facing:EnumFacing):Array[Byte] =
    {
        val target = pos.offset(facing)
        if !world.isBlockLoaded(target) then return null
        val side = facing.getIndex
        world.getTileEntity(target) match {
            case ibt:IBundledTile => ibt.getBundledSignal(side^1)

            case tmp:TileMultipart =>
                var signal:Array[Byte] = null
                def raise(ibe:IBundledEmitter, r:Int): Unit = {
                    signal = BundledCommons.raiseSignal(signal, ibe.getBundledSignal(r))
                }

                for r <- 0 until 4 do {
                    val pside = Rotation.rotateSide(side, r)
                    tmp.partMap(pside) match {
                        case ibe:IBundledEmitter => raise(ibe, Rotation.rotationTo(pside, side^1))
                        case _ =>
                    }
                }
                tmp.partMap(6) match {
                    case ibe:IBundledEmitter => raise(ibe, side^1)
                    case _ =>
                }
                signal

            case _ => null
        }
    }

    override def containsBundledCable(world:World, pos:BlockPos, side:EnumFacing) =
        getLoadedPart(world,pos,side.getIndex).isInstanceOf[IBundledCablePart]

    override def containsFramedWire(world:World, pos:BlockPos) =
        getLoadedPart(world,pos,6).isInstanceOf[FramedWirePart]

    override def getFramedWireConnectionMask(world:World, pos:BlockPos) =
        getLoadedPart(world,pos,6) match {
            case f:FramedWirePart => f.clientConnMap
            case _ => -1
        }

    private def getLoadedPart(world:World, pos:BlockPos, slot:Int) =
        if world.isBlockLoaded(pos) then BlockMultipart.getPart(world,pos,slot) else null
}

object APIImpl_Transmission
{
    var interactions = Vector[IBundledTileInteraction]()

    def isValidInteractionFor(world:World, pos:BlockPos, side:EnumFacing) =
        interactions.exists(_.isValidInteractionFor(world, pos, side))

    def canConnectBundled(world:World, pos:BlockPos, side:EnumFacing):Boolean =
        interactions.find(_.isValidInteractionFor(world, pos, side)) match {
            case Some(e) => e.canConnectBundled(world, pos, side)
            case None => false
        }

    def getBundledSignal(world:World, pos:BlockPos, side:EnumFacing):Array[Byte] =
        interactions.find(_.isValidInteractionFor(world, pos, side)) match {
            case Some(e) => e.getBundledSignal(world, pos, side)
            case None => null
        }
}
