package mrtjp.projectred.verification

import java.util.concurrent.atomic.AtomicReference
import codechicken.multipart.BlockMultipart
import mrtjp.projectred.ProjectRedFabrication.*
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.fabrication.*
import mrtjp.projectred.transmission.WireDef
import mrtjp.core.gui.NodeGui
import net.minecraft.client.Minecraft
import net.minecraft.entity.player.EntityPlayerMP
import net.minecraft.init.Blocks
import net.minecraft.item.ItemStack
import net.minecraft.network.play.client.CPacketEntityAction
import net.minecraft.util.{EnumActionResult, EnumFacing, EnumHand, ScreenShotHelper}
import net.minecraft.util.math.{BlockPos, Vec3d}
import scala.jdk.CollectionConverters.*

object FabricationClientChecks {
    private val origin = new AtomicReference[BlockPos]()
    private var action:java.util.concurrent.Future[?] = null
    private var phase = 0
    private var ticks = 0
    private var index = 0
    private var clicked = false
    private var previousHeld = ItemStack.EMPTY

    private def onServer(body:EntityPlayerMP => Unit):Unit = {
        val mc = Minecraft.getMinecraft
        val server = mc.getIntegratedServer
        val id = mc.player.getUniqueID
        action = server.addScheduledTask(new Runnable {
            def run():Unit = body(server.getPlayerList.getPlayerByUUID(id))
        })
        ticks = 0
    }

    private def equip(player:EntityPlayerMP, stack:ItemStack):Unit = {
        player.setHeldItem(EnumHand.MAIN_HAND, stack)
        player.inventoryContainer.detectAndSendChanges()
    }

    private def placeAgainst(mc:Minecraft, pos:BlockPos, face:EnumFacing):Unit = {
        val player = mc.player
        val sneaking = player.isSneaking
        if !sneaking then {
            player.setSneaking(true)
            player.connection.sendPacket(new CPacketEntityAction(player, CPacketEntityAction.Action.START_SNEAKING))
        }
        try {
            val hit = new Vec3d(pos).add(.5,.5,.5).add(new Vec3d(face.getDirectionVec).scale(.5))
            val result = mc.playerController.processRightClickBlock(player, mc.world, pos, face, hit, EnumHand.MAIN_HAND)
            assert(result == EnumActionResult.SUCCESS, s"Client could not attach its held item to the $face face of table $index")
        } finally {
            if !sneaking then {
                player.setSneaking(false)
                player.connection.sendPacket(new CPacketEntityAction(player, CPacketEntityAction.Action.STOP_SNEAKING))
            }
        }
    }

    private def checkModel(mc:Minecraft, pos:BlockPos):Unit = {
        val state = mc.world.getBlockState(pos)
        val model = mc.getBlockRendererDispatcher.getModelForState(state)
        val extended = state.getBlock.getExtendedState(state, mc.world, pos)
        val tops = model.getQuads(extended, null, 0L).asScala.filter(_.getFace == EnumFacing.UP)
            .map(quad => java.lang.Float.intBitsToFloat(quad.getVertexData()(1))).toSet
        assert(tops == Set(10/16F), s"Fabrication table model did not stay at 10/16 blocks: $tops")
    }

    def start():Unit = {
        onServer { player =>
            val world = player.getServerWorld
            val start = player.getPosition.add(2,0,0)
            origin.set(start)
            for i <- 0 until 3 do {
                val pos = start.add(0,0,i*2)
                world.setBlockToAir(pos.up())
                world.setBlockToAir(pos.west())
                world.setBlockState(pos,fabricationMachineBlock.getStateFromMeta(i),3)
                val tile = world.getTileEntity(pos).asInstanceOf[TFabricationPowered]
                val design = FabricationProductionChecks.blueprint()
                tile match {
                    case table:TilePlottingTable =>
                        table.setInventorySlotContents(0,design)
                        table.setInventorySlotContents(1,new ItemStack(itemBlankPhotomask))
                    case table:TileLithographyTable =>
                        val mask = new ItemStack(itemPhotomaskSet)
                        ICData.copyDesign(design,mask)
                        table.setInventorySlotContents(0,mask)
                        table.setInventorySlotContents(1,new ItemStack(itemRoughSiliconWafer))
                    case table:TilePackagingTable =>
                        val die = new ItemStack(itemValidDie)
                        ICData.copyDesign(design,die)
                        table.setInventorySlotContents(4,die)
                        table.cornerSlots.foreach(slot => table.setInventorySlotContents(slot,PartDefs.PLATE.makeStack))
                        for r <- 0 until 4 do table.setInventorySlotContents(table.sideSlots(r),table.getPlateFor(ICData.getInterfaceType(die,r)).makeStack)
                }
                tile.cond.Vloc = 200
                tile.updateServer()
                tile.workRemaining = 20 // Exercise GUI output handling after server processing.
                tile.markDescUpdate()
            }
        }
    }
    def tick():Boolean = {
        val mc = Minecraft.getMinecraft
        val server = mc.getIntegratedServer
        val id = mc.player.getUniqueID
        ticks += 1
        assert(ticks < 200,s"Fabrication GUI verification timed out: table $index, phase $phase")
        if !action.isDone then return false
        action.get()
        val pos = origin.get().add(0,0,index*2)
        phase match {
            case 0 =>
                if mc.world.getTileEntity(pos).isInstanceOf[TileFabricationMachine] then {
                    FabricationProductionChecks.checkGeometry(mc.world, pos)
                    checkModel(mc, pos)
                    onServer { player =>
                        previousHeld = player.getHeldItemMainhand.copy()
                        equip(player, new ItemStack(Blocks.RAIL))
                    }
                    phase = 3
                }
            case 3 if mc.player.getHeldItemMainhand.getItem == new ItemStack(Blocks.RAIL).getItem =>
                placeAgainst(mc, pos, EnumFacing.UP)
                ticks = 0; phase = 4
            case 4 if ticks >= 3 && mc.world.getBlockState(pos.up()).getBlock == Blocks.RAIL =>
                onServer { player =>
                    assert(player.getServerWorld.getBlockState(pos.up()).getBlock == Blocks.RAIL)
                    equip(player, WireDef.RED_ALLOY.makeStack)
                }
                phase = 5
            case 5 if mc.player.getHeldItemMainhand.isItemEqual(WireDef.RED_ALLOY.makeStack) =>
                placeAgainst(mc, pos, EnumFacing.WEST)
                ticks = 0; phase = 6
            case 6 if ticks >= 3 && BlockMultipart.getPart(mc.world, pos.west(), EnumFacing.EAST.getIndex) != null =>
                onServer { player =>
                    val world = player.getServerWorld
                    assert(BlockMultipart.getPart(world, pos.west(), EnumFacing.EAST.getIndex) != null)
                    assert(world.getBlockState(pos.up()).getBlock == Blocks.RAIL)
                    equip(player, previousHeld)
                    val tile = world.getTileEntity(pos).asInstanceOf[TileFabricationMachine]
                    player.inventory.setItemStack(ItemStack.EMPTY)
                    player.setSneaking(true)
                    try assert(tile.onBlockActivated(player,1))
                    finally player.setSneaking(false)
                }
                phase = 1
            case 1 =>
                val expected = index match {
                    case 0 => classOf[GuiPlottingTable]
                    case 1 => classOf[GuiLithographyTable]
                    case 2 => classOf[GuiPackagingTable]
                }
                if expected.isInstance(mc.currentScreen) && ticks >= 15 then {
                    if index == 0 && !clicked then {
                        val slot = mc.player.openContainer.getSlot(38)
                        if slot.getStack.getItem != itemPhotomaskSet then return false
                        val gui = mc.currentScreen.asInstanceOf[NodeGui]
                        val x = gui.position.x+slot.xPos+8
                        val y = gui.position.y+slot.yPos+8
                        gui.mouseClicked(x,y,0); gui.mouseReleased(x,y,0)
                        clicked = true
                        ticks = 0
                        return false
                    }
                    ScreenShotHelper.saveScreenshot(mc.gameDir,s"projectred-production-$index.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
                    action = server.addScheduledTask(new Runnable {
                        def run():Unit = {
                            val player = server.getPlayerList.getPlayerByUUID(id)
                            if index == 0 then assert(player.inventory.getItemStack.getItem == itemPhotomaskSet,
                                "Plotting GUI mouse click did not transfer the produced mask")
                            player.inventory.setItemStack(ItemStack.EMPTY)
                        }
                    })
                    phase = 2
                }
            case 2 =>
                mc.player.closeScreen()
                index += 1
                if index == 3 then {
                    println("PROJECTRED_FABRICATION_CLIENT_PASS: three production GUIs, full boxes, low models, rails above and wire on the side")
                    return true
                }
                ticks = 0; phase = 0
            case _ =>
        }
        false
    }
}
