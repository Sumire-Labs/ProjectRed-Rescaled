package mrtjp.projectred.verification

import codechicken.lib.packet.PacketCustom
import mrtjp.projectred.ProjectRedIllumination
import mrtjp.projectred.api.IBundledTile
import mrtjp.projectred.core.BundledLightColour
import mrtjp.projectred.illumination.TileSmartLamp
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.EnumFacing
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer

object SmartLampChecks {
    class Emitter extends TileEntity with IBundledTile {
        val signal = new Array[Byte](16)
        def canConnectBundled(side:Int):Boolean = true
        def getBundledSignal(side:Int):Array[Byte] = signal
    }
    def run(world:WorldServer):Unit = {
        val pos = new BlockPos(24,80,8)
        val player = net.minecraftforge.common.util.FakePlayerFactory.getMinecraft(world)
        val stack = new net.minecraft.item.ItemStack(ProjectRedIllumination.itemBlockSmartLamp)
        val signal = new Array[Byte](16)
        assert(BundledLightColour.blend(signal) == 0)
        // Golden values from the unchanged e631f983 HaloRenderer methods, run on the JVM.
        val level = Array(0xE6E6E6A0,0xCC6900A0,0xCC1DCCA0,0x6A7EE6A0,
            0xCCCC00A0,0x66E600A0,0xE6436FA0,0x808080A0,0x999999A0,0x00CCCCA0,
            0x6400CCA0,0x1414CCA0,0x803F00A0,0x0BB300A0,0xCC1308A0,0x666666A0)
        for i <- 0 until 16 do {
            java.util.Arrays.fill(signal,0.toByte)
            signal(i) = 255.toByte
            assert(BundledLightColour.blend(signal) == level(i),s"Single-channel halo mismatch: $i")
            assert(BundledLightColour.blend(signal,true) == (if i==0 then 0xCCCCCCA0 else level(i)))
        }
        java.util.Arrays.fill(signal,0.toByte)
        signal(14)=128.toByte;signal(11)=255.toByte
        assert(BundledLightColour.blend(signal)==0x4D0F5DA0)
        signal(14)=255.toByte
        assert(BundledLightColour.blend(signal)==0x6B0E37A0)
        java.util.Arrays.fill(signal,255.toByte)
        assert(BundledLightColour.blend(signal)==0x4E4542A0)
        java.util.Arrays.fill(signal,0.toByte)
        for (strength,worldColour,itemColour) <- Seq((1,0x000000A0,0x000000A0),(16,0x0E0E0EA0,0x0C0C0CA0),(17,0x0F0F0FA0,0x0D0D0DA0)) do {
            signal(0)=strength.toByte
            assert(BundledLightColour.blend(signal)==worldColour && BundledLightColour.blend(signal,true)==itemColour)
        }
        try {
            for bottom <- 0 until 6 do {
                world.setBlockState(pos,ProjectRedIllumination.blockSmartLamp.getDefaultState,3)
                val lamp = world.getTileEntity(pos).asInstanceOf[TileSmartLamp]
                val sourcePos = pos.offset(EnumFacing.VALUES(bottom))
                val forbiddenPos = pos.offset(EnumFacing.VALUES(bottom^1))
                world.setBlockState(sourcePos,net.minecraft.init.Blocks.CHEST.getDefaultState,3)
                world.setBlockState(forbiddenPos,net.minecraft.init.Blocks.CHEST.getDefaultState,3)
                val source = new Emitter
                val forbidden = new Emitter
                source.signal(14) = 255.toByte
                forbidden.signal(11) = 255.toByte
                world.setTileEntity(sourcePos,source)
                world.setTileEntity(forbiddenPos,forbidden)
                lamp.onBlockPlaced(bottom^1,player,stack)
                assert(lamp.side == bottom && lamp.signal(14) == 255.toByte && lamp.signal(11) == 0,
                    s"Smart Lamp input: bottom=$bottom side=${lamp.side} red=${lamp.signal(14)&255} blue=${lamp.signal(11)&255} map=${lamp.connMap} source=${world.getTileEntity(sourcePos)}")
                assert(lamp.getLightValue == 15 && lamp.isOn)
                source.signal(14)=16;lamp.onNeighborBlockChange()
                assert(lamp.getLightValue==0 && !lamp.isOn && BundledLightColour.maximum(lamp.signal)==16,
                    "A sub-level signal should render a halo without lighting the block face")
                assert(lamp.getMaxRenderDistanceSquared==65536D && lamp.getRenderBoundingBox.maxX>pos.getX+1)
                source.signal(14)=255.toByte;lamp.onNeighborBlockChange()
                assert(lamp.getConnectionMask(bottom) == 31 && !lamp.canConnectBundled(bottom^1))
                assert(!lamp.maskConnectsStraightCenter(bottom^1),"Smart Lamp connected through its top face")
                val firstColour = lamp.getRgbColour
                val chunk = world.getChunk(pos)
                chunk.setModified(false)
                source.signal(14) = 0
                source.signal(11) = 255.toByte
                lamp.onNeighborBlockChange()
                assert(lamp.getLightValue == 15 && lamp.getRgbColour != firstColour,
                    "Equal-brightness colour change was lost")
                assert(chunk.needsSaving(false),"Colour-only update did not persist")
                source.signal(14) = 128.toByte
                lamp.onNeighborBlockChange()
                val tag = new NBTTagCompound
                lamp.save(tag)
                val restored = new TileSmartLamp
                restored.load(tag)
                assert(restored.side == bottom && restored.signal.sameElements(lamp.signal) && restored.getRgbColour == lamp.getRgbColour)
                val outgoing = new PacketCustom("PRVerification",1)
                lamp.writeDesc(outgoing)
                val incoming = new PacketCustom(outgoing.copy())
                val remote = new TileSmartLamp
                remote.setWorld(world); remote.setPos(pos)
                remote.readDesc(incoming)
                assert(remote.signal.sameElements(lamp.signal) && remote.side == bottom)
                incoming.release(); outgoing.release()
                java.util.Arrays.fill(source.signal,0.toByte)
                lamp.onNeighborBlockChange()
                assert(!lamp.isOn && lamp.getLightValue == 0 && lamp.getRgbColour == 0)
                world.setBlockToAir(pos)
                world.setBlockToAir(sourcePos)
                world.setBlockToAir(forbiddenPos)
            }
        } finally {
            world.setBlockToAir(pos)
            EnumFacing.VALUES.foreach(side => world.setBlockToAir(pos.offset(side)))
        }
    }
}
