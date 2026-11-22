package mrtjp.projectred.core

import mrtjp.core.block.MTBlockTile
import mrtjp.core.gui.{GuiLib, NodeContainer, Slot3}
import net.minecraft.entity.player.EntityPlayer

/** Applies tile lifetime/range checks to vanilla window clicks as well as custom packets. */
class TileContainer(private val containerTile:MTBlockTile) extends NodeContainer {
    override def canInteractWith(player:EntityPlayer):Boolean = TileActions.canAccess(containerTile, player)

    protected def addMainInventoryFirst(player:EntityPlayer, x:Int, y:Int): Unit = {
        for ((sx, sy), index) <- GuiLib.createSlotGrid(x, y, 9, 3, 0, 0).zipWithIndex do
            addSlotToContainer(new Slot3(player.inventory, index + 9, sx, sy))
        for ((sx, sy), index) <- GuiLib.createSlotGrid(x, y + 58, 9, 1, 0, 0).zipWithIndex do
            addSlotToContainer(new Slot3(player.inventory, index, sx, sy))
    }
}
