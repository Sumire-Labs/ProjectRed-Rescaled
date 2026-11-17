package mrtjp.projectred.verification

import java.util.concurrent.atomic.AtomicReference
import mrtjp.projectred.ProjectRedRelocation
import mrtjp.projectred.relocation.MovementManager
import net.minecraft.client.Minecraft
import net.minecraft.init.{Blocks,Items}
import net.minecraft.item.ItemStack
import net.minecraft.tileentity.TileEntityChest
import net.minecraft.util.ScreenShotHelper
import net.minecraft.util.math.{BlockPos,ChunkPos}

object FrameMovementClientChecks {
    private var phase=0
    private var ticks=0
    private var action:java.util.concurrent.Future[?]=null
    private var pausedProgress=Double.NaN
    private var pauseTicks=0
    private var movingScreenshot=false
    private var finishedScreenshot=false
    private var captureMoving=false
    private var captureFinished=false
    private val origin=new AtomicReference[BlockPos]()
    private def schedule(work:net.minecraft.world.WorldServer=>Unit):Unit = {
        val mc=Minecraft.getMinecraft;val server=mc.getIntegratedServer;val id=mc.player.getUniqueID
        action=server.addScheduledTask(new Runnable {
            def run():Unit = work(server.getPlayerList.getPlayerByUUID(id).getServerWorld)
        })
    }
    def start():Unit = {
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(this)
        val mc=Minecraft.getMinecraft
        mc.displayGuiScreen(null)
        val stale=new codechicken.lib.packet.PacketCustom("PRFrameChecks",1)
        stale.writeShort(32763)
        val input=new codechicken.lib.packet.PacketCustom(stale.copy())
        MovementManager.read(mc.world,input,2)
        input.release();stale.release()
        val at=mc.player.getPosition.add(0,0,5)
        origin.set(at)
        mc.player.rotationYaw=0;mc.player.rotationPitch=8
        schedule { world =>
            for x<-0 to 2 do {world.setBlockToAir(at.add(x,1,0));world.setBlockToAir(at.add(x,0,0))}
            world.setBlockState(at,ProjectRedRelocation.blockFrame.getDefaultState,3)
            world.setBlockState(at.east(),Blocks.CHEST.getDefaultState,3)
            world.setBlockState(at.east(2),Blocks.REDSTONE_BLOCK.getDefaultState,3)
            val item=new ItemStack(Items.DIAMOND,23);item.setStackDisplayName("Frame packet inventory")
            world.getTileEntity(at.east()).asInstanceOf[TileEntityChest].setInventorySlotContents(2,item)
        }
    }
    def tick():Boolean = {
        ticks+=1
        assert(ticks<240,s"Frame client check timed out at phase $phase")
        if !action.isDone then return false
        action.get()
        val mc=Minecraft.getMinecraft;val at=origin.get()
        phase match {
            case 0 =>
                if mc.world.getBlockState(at).getBlock!=ProjectRedRelocation.blockFrame || !mc.world.getTileEntity(at.east()).isInstanceOf[TileEntityChest] then return false
                schedule { world=> assert(MovementManager.tryStartMove(world,Set(at,at.east(),at.east(2)),1,1/16D,null)) }
                ticks=0;phase=1
            case 1 =>
                val structure=MovementManager.getWorldStructs(mc.world).structs.find(_.contains(at))
                if !structure.exists(s=>s.progress>=.375 && s.progress<1) then return false
                mc.displayGuiScreen(new net.minecraft.client.gui.GuiScreen {
                    override def drawScreen(mouseX:Int,mouseY:Int,partial:Float):Unit = {}
                })
                ticks=0;phase=20
            case 20 =>
                if !mc.isGamePaused then return false
                val progress=MovementManager.getWorldStructs(mc.world).structs.find(_.contains(at)).get.progress
                if java.lang.Double.isNaN(pausedProgress) then pausedProgress=progress
                assert(progress==pausedProgress,"Client frame animation advanced while the integrated game was paused")
                pauseTicks+=1
                if pauseTicks>=3 && !movingScreenshot then captureMoving=true
                if pauseTicks>=10 && movingScreenshot then {mc.displayGuiScreen(null);ticks=0;phase=2}
            case 2 =>
                if MovementManager.isMoving(mc.world,at) || !mc.world.isAirBlock(at) || mc.world.getBlockState(at.up()).getBlock!=ProjectRedRelocation.blockFrame then return false
                assert(mc.world.getTileEntity(at.east().up()).isInstanceOf[TileEntityChest],"Moved chest did not reach the client")
                captureFinished=true
                schedule { world=>
                    val stack=world.getTileEntity(at.east().up()).asInstanceOf[TileEntityChest].getStackInSlot(2)
                    assert(stack.getCount==23 && stack.getDisplayName=="Frame packet inventory")
                    world.setBlockState(at.east(4),Blocks.STONE.getDefaultState,3)
                    world.setBlockState(at.east(5).down(),Blocks.STONE.getDefaultState,3)
                    world.setBlockState(at.east(5),Blocks.TALLGRASS.getStateFromMeta(2),3)
                }
                ticks=0;phase=3
            case 3 =>
                if !finishedScreenshot then return false
                if mc.world.getBlockState(at.east(4)).getBlock!=Blocks.STONE || mc.world.getBlockState(at.east(5)).getBlock!=Blocks.TALLGRASS then return false
                schedule { world=> assert(MovementManager.tryStartMove(world,Set(at.east(4)),5,1/64D,null)) }
                ticks=0;phase=4
            case 4 =>
                if !MovementManager.isMoving(mc.world,at.east(4)) then return false
                schedule { world=> MovementManager.onChunkUnload(world,new ChunkPos(at.east(4))) }
                ticks=0;phase=5
            case 5 =>
                if MovementManager.isMoving(mc.world,at.east(4)) || mc.world.getBlockState(at.east(5)).getBlock!=Blocks.TALLGRASS then return false
                assert(mc.world.getBlockState(at.east(4)).getBlock==Blocks.STONE,"Cancelled move changed its client source")
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.unregister(this)
                println("PROJECTRED_FRAME_CLIENT_PASS: moving/finished rendering, inventory preservation and cancellation packets")
                return true
            case _ =>
        }
        false
    }

    @net.minecraftforge.fml.common.eventhandler.SubscribeEvent
    def rendered(event:net.minecraftforge.fml.common.gameevent.TickEvent.RenderTickEvent):Unit = {
        if event.phase!=net.minecraftforge.fml.common.gameevent.TickEvent.Phase.END then return
        val mc=Minecraft.getMinecraft
        if captureMoving then {
            ScreenShotHelper.saveScreenshot(mc.gameDir,"projectred-frame-moving.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
            captureMoving=false;movingScreenshot=true
        }
        if captureFinished then {
            ScreenShotHelper.saveScreenshot(mc.gameDir,"projectred-frame-finished.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
            captureFinished=false;finishedScreenshot=true
        }
    }
}
