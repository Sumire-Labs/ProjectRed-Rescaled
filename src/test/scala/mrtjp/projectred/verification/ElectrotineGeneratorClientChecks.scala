package mrtjp.projectred.verification

import java.util.concurrent.atomic.AtomicReference
import mrtjp.projectred.ProjectRedExpansion
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.expansion.{GuiElectrotineGenerator,TileElectrotineGenerator}
import net.minecraft.client.Minecraft
import net.minecraft.inventory.ClickType
import net.minecraft.item.ItemStack
import net.minecraft.util.ScreenShotHelper
import net.minecraft.util.math.BlockPos

object ElectrotineGeneratorClientChecks {
    private val origin=new AtomicReference[BlockPos]()
    private var action:java.util.concurrent.Future[?]=null
    private var phase=0
    private var ticks=0
    private var previousInventory=Array.empty[ItemStack]
    private def schedule(work:net.minecraft.entity.player.EntityPlayerMP=>Unit):Unit = {
        val mc=Minecraft.getMinecraft;val server=mc.getIntegratedServer;val id=mc.player.getUniqueID
        action=server.addScheduledTask(new Runnable {def run():Unit=work(server.getPlayerList.getPlayerByUUID(id))})
    }
    def start():Unit = {
        val mc=Minecraft.getMinecraft
        mc.displayGuiScreen(null)
        schedule { player=>
            previousInventory=Array.tabulate(player.inventory.getSizeInventory)(i=>player.inventory.getStackInSlot(i).copy())
            player.inventory.clear()
            val pos=player.getPosition.add(0,0,2)
            val world=player.getServerWorld
            world.setBlockToAir(pos)
            world.setBlockState(pos,ProjectRedExpansion.machine1.getStateFromMeta(1),3)
            val tile=world.getTileEntity(pos).asInstanceOf[TileElectrotineGenerator]
            tile.onBlockPlaced(1,player,new ItemStack(ProjectRedExpansion.machine1,1,1))
            tile.cond.Vloc=120;tile.cond.update()
            tile.powerStorage=800;tile.burnTimeRemaining=1000
            tile.updateRenderIfNeeded();tile.markDescUpdate()
            player.inventory.setInventorySlotContents(0,PartDefs.ELECTROTINE.makeStack(8))
            origin.set(pos)
        }
    }
    def tick():Boolean = {
        ticks+=1
        assert(ticks<240,s"Generator client timed out at phase $phase")
        if !action.isDone then return false
        action.get()
        val mc=Minecraft.getMinecraft
        val pos=origin.get()
        phase match {
            case 0 =>
                mc.world.getTileEntity(pos) match {
                    case tile:TileElectrotineGenerator if tile.isBurning && tile.isCharged =>
                        assert(tile.getLightValue==0)
                        schedule { player=>
                            val tile=player.getServerWorld.getTileEntity(pos).asInstanceOf[TileElectrotineGenerator]
                            assert(tile.onBlockActivated(player,1))
                        }
                        ticks=0;phase=1
                    case _ =>
                }
            case 1 if ticks>10 && mc.currentScreen.isInstanceOf[GuiElectrotineGenerator] =>
                val gui=mc.currentScreen.asInstanceOf[GuiElectrotineGenerator]
                assert(gui.inventorySlots.inventorySlots.size()==37)
                ScreenShotHelper.saveScreenshot(mc.gameDir,"projectred-electrotine-generator.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
                mc.playerController.windowClick(mc.player.openContainer.windowId,1,0,ClickType.QUICK_MOVE,mc.player)
                ticks=0;phase=2
            case 2 =>
                if !mc.currentScreen.isInstanceOf[GuiElectrotineGenerator] then return false
                val fuel=mc.player.openContainer.getSlot(0).getStack
                if fuel.getCount!=8 then return false
                assert(mc.player.inventory.getStackInSlot(0).isEmpty,"Generator shift-click duplicated player fuel")
                mc.playerController.windowClick(mc.player.openContainer.windowId,0,0,ClickType.QUICK_MOVE,mc.player)
                ticks=0;phase=3
            case 3 =>
                if !mc.player.openContainer.getSlot(0).getStack.isEmpty || mc.player.inventory.getStackInSlot(9).getCount!=8 then return false
                schedule { player=>
                    val tile=player.getServerWorld.getTileEntity(pos).asInstanceOf[TileElectrotineGenerator]
                    assert(tile.getStackInSlot(0).isEmpty && player.inventory.getStackInSlot(9).getCount==8)
                    for (stack,i)<-previousInventory.zipWithIndex do player.inventory.setInventorySlotContents(i,stack)
                }
                ticks=0;phase=4
            case 4 =>
                mc.player.closeScreen()
                println("PROJECTRED_GENERATOR_CLIENT_PASS: charged/burning model and GUI, no intrinsic light and real shift-click fuel transfers")
                return true
            case _ =>
        }
        false
    }
}
