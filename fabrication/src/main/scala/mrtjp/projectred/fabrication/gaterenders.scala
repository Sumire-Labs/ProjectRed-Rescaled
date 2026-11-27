/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.fabrication

import codechicken.lib.math.MathHelper
import codechicken.lib.render.CCRenderState
import codechicken.lib.vec.{Rotation,Transformation,Vector3}
import mrtjp.projectred.core.TFaceOrient.*
import mrtjp.projectred.fabrication.ICComponentStore.*
import mrtjp.projectred.integration.{BaseComponentModel as SolidBase, ComponentModel, PointerModel as SolidPointerModel}
import mrtjp.projectred.fabrication.WorkbenchComponentModels.{Chip as SolidChip, Lever as SolidLeverModel, Torch as SolidTorch}
import net.minecraft.client.renderer.texture.TextureMap

object RenderGateTile
{
    lazy val renderers = buildRenders()

    private[fabrication] lazy val basePlate = new SolidBase
    private[fabrication] lazy val bundledConnector = new mrtjp.projectred.integration.IOBundledConnectorModel

    def buildRenders() = Seq[ICGateRenderer[?]](
        new RenderSimpleIO,
        new RenderAnalogIO,
        new RenderBundledIO,
        new RenderOR,
        new RenderNOR,
        new RenderNOT,
        new RenderAND,
        new RenderNAND,
        new RenderXOR,
        new RenderXNOR,
        new RenderBuffer,
        new RenderMultiplexer,
        new RenderPulse,
        new RenderRepeater,
        new RenderRandomizer,
        new RenderSRLatch,
        new RenderToggleLatch,
        new RenderTransparentLatch,
        new RenderTimer,
        new RenderSequencer,
        new RenderCounter,
        new RenderStateCell,
        new RenderSynchronizer,
        new RenderDecRandomizer,
        new RenderNullCell,
        new RenderInvertCell,
        new RenderBufferCell,
        new RenderBusIO
    )

    def registerIcons(reg:TextureMap):Unit = {
        val _ = renderers // Construct the legacy components before their sprites are registered.
        WorkbenchComponentModels.registerIcons(reg)
    }

    def renderDynamic(ccrs:CCRenderState, gate:GateICTile, t:Transformation, ortho:Boolean, frame:Float):Unit = {
        val renderer = renderers(gate.subID).asInstanceOf[ICGateRenderer[GateICTile]]
        renderer.prepareDynamic(gate, frame)
        renderer.draw(ccrs, t, gate.rotation, ortho)
    }

    def renderInv(ccrs:CCRenderState, t:Transformation, id:Int, rotation:Int, ortho:Boolean = true):Unit = {
        val renderer = renderers(id)
        renderer.prepareInv()
        renderer.draw(ccrs, t, rotation, ortho)
    }
}

abstract class ICGateRenderer[T <: GateICTile] {
    def prepareInv():Unit = ()
    def prepareDynamic(gate:T, frame:Float):Unit = ()
    def draw(ccrs:CCRenderState, t:Transformation, rotation:Int, ortho:Boolean):Unit
}

abstract class FlatICGateRenderer[T <: GateICTile] extends ICGateRenderer[T] {
    var reflect = false

    def coreModels:Seq[ICComponentModel]
    def switchModels:Seq[ICComponentModel] = Seq.empty

    override def draw(ccrs:CCRenderState, t:Transformation, rotation:Int, ortho:Boolean):Unit = {
        renderFlat(ccrs, Rotation.quarterRotations(rotation).at(Vector3.center).`with`(t), ortho) { transform =>
            for model <- coreModels ++ switchModels do model.renderModel(ccrs, transform, if reflect then 1 else 0, ortho)
        }
    }
}

/** 1.21.1 uses the Integration components in the Workbench as well as in the world. */
abstract class SolidICGateRenderer[T <: GateICTile] extends ICGateRenderer[T] {
    var reflect = false
    protected def basePlate = RenderGateTile.basePlate

    protected def solidWires(name:String, count:Int) =
        WorkbenchComponentModels.wires(name, count)

    def coreModels:Seq[ComponentModel]
    def switchModels:Seq[ComponentModel] = Seq.empty

    override def draw(ccrs:CCRenderState, t:Transformation, rotation:Int, ortho:Boolean):Unit = {
        val orientation = if reflect then rotation + 24 else rotation
        val dynamicTransform = Rotation.quarterRotations(rotation).at(Vector3.center).`with`(t)
        prepairRender(ccrs)
        for model <- coreModels ++ switchModels do model match {
            case pointer:SolidPointerModel => pointer.renderModel(dynamicTransform, if reflect then 1 else 0, ccrs)
            case component => component.renderModel(t, orientation, ccrs)
        }
        finishRender(ccrs)
    }
}

abstract class RenderSingleChannelIO(mask:String) extends SolidICGateRenderer[IOGateICTile] {
    protected val wire = solidWires(mask, 1).head

    override def prepareInv():Unit = wire.on = false

    override def prepareDynamic(gate:IOGateICTile, frame:Float):Unit =
        wire.on = (gate.state & 0x44) != 0
}

class RenderSimpleIO extends RenderSingleChannelIO("io_redstone") {
    private val connectorWire = new WorkbenchComponentModels.ConnectorWire
    private val buffer = new WorkbenchComponentModels.Buffer
    override val coreModels = Seq(basePlate, wire, WorkbenchComponentModels.connector, connectorWire, buffer)

    override def prepareInv():Unit = {
        super.prepareInv()
        connectorWire.signal = 0
        buffer.input = true
    }

    override def prepareDynamic(gate:IOGateICTile, frame:Float):Unit = {
        super.prepareDynamic(gate, frame)
        connectorWire.signal = if wire.on then 255 else 0
        buffer.input = gate.shape == 0
    }
}

class RenderAnalogIO extends RenderSingleChannelIO("io_analog") {
    private val connectorWire = new WorkbenchComponentModels.ConnectorWire
    private val buffer = new WorkbenchComponentModels.Buffer
    private val potentiometer = new WorkbenchComponentModels.Potentiometer
    override val coreModels = Seq(basePlate, wire, WorkbenchComponentModels.connector, connectorWire, buffer, potentiometer)

    override def prepareInv():Unit = {
        super.prepareInv()
        connectorWire.signal = 0
        potentiometer.signal = 0
        buffer.input = true
    }

    override def prepareDynamic(gate:IOGateICTile, frame:Float):Unit = {
        super.prepareDynamic(gate, frame)
        val io = if gate.editor == null then 0 else gate.editor.simEngineContainer.iostate(gate.rotation)
        val signalMask = if gate.shape == 0 then io & 65535 else io >>> 16
        connectorWire.signal = math.max(0, 31 - Integer.numberOfLeadingZeros(signalMask)) * 17
        potentiometer.signal = gate.getLogic[AnalogIOGateTileLogic].freq & 15
        buffer.input = gate.shape == 0
    }
}

class RenderBundledIO extends RenderSingleChannelIO("io_redstone") {
    private val buffer = new WorkbenchComponentModels.BundledBuffer
    override val coreModels = Seq(basePlate, wire, RenderGateTile.bundledConnector, buffer)

    override def prepareInv():Unit = {
        super.prepareInv()
        buffer.colour = 0
        buffer.input = true
    }

    override def prepareDynamic(gate:IOGateICTile, frame:Float):Unit = {
        super.prepareDynamic(gate, frame)
        buffer.colour = gate.getLogic[TFreqIOGateTileLogic].freq & 15
        buffer.input = gate.shape == 0
    }
}

class RenderBusIO extends SolidICGateRenderer[IOGateICTile] {
    private val cable = new mrtjp.projectred.integration.IOBundledBusCableModel
    private val inputPanel = new mrtjp.projectred.integration.SigLightPanelModel(8, 10, false)
    private val outputPanel = new mrtjp.projectred.integration.SigLightPanelModel(8, 10, true)
    override val coreModels = Seq(basePlate, RenderGateTile.bundledConnector, cable)
    private val inputModels = Seq(inputPanel)
    private val outputModels = Seq(outputPanel)
    private var input = true

    override def switchModels = if input then inputModels else outputModels

    override def prepareInv():Unit = {
        input = true
        inputPanel.signal = 0
        outputPanel.signal = 0
    }

    override def prepareDynamic(gate:IOGateICTile, frame:Float):Unit = {
        input = gate.shape == 0
        val signal = gate.getLogic[BundledBusIOGateTileLogic].busMask
        if input then inputPanel.signal = signal else outputPanel.signal = signal
    }
}

class RenderOR extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("or", 4)
    val torches = Seq(new SolidTorch(8, 9, 6), new SolidTorch(8, 2.5, 8))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(1).disabled = false
        wires(2).disabled = false
        wires(3).disabled = false
        torches(0).on = true
        torches(1).on = false
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x10) == 0
        wires(1).on = (gate.state&2) != 0
        wires(2).on = (gate.state&4) != 0
        wires(3).on = (gate.state&8) != 0
        wires(1).disabled = (gate.shape&1) != 0
        wires(2).disabled = (gate.shape&2) != 0
        wires(3).disabled = (gate.shape&4) != 0
        torches(0).on = (gate.state&0xE) == 0
        torches(1).on = !wires(0).on
    }
}

class RenderNOR extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("nor", 4)
    val torch = new SolidTorch(8, 9, 6)

    override val coreModels = Seq(basePlate)++wires:+torch

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(1).disabled = false
        wires(2).disabled = false
        wires(3).disabled = false
        torch.on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x11) != 0
        wires(1).on = (gate.state&2) != 0
        wires(2).on = (gate.state&4) != 0
        wires(3).on = (gate.state&8) != 0
        wires(1).disabled = (gate.shape&1) != 0
        wires(2).disabled = (gate.shape&2) != 0
        wires(3).disabled = (gate.shape&4) != 0
        torch.on = (gate.state&0xE) == 0
    }
}

class RenderNOT extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("not", 4)
    val torch = new SolidTorch(8, 8, 6)

    override val coreModels = Seq(basePlate)++wires:+torch

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = true
        wires(2).on = false
        wires(3).on = true
        wires(0).disabled = false
        wires(1).disabled = false
        wires(3).disabled = false
        torch.on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x11) != 0
        wires(1).on = (gate.state&0x22) != 0
        wires(2).on = (gate.state&4) != 0
        wires(3).on = (gate.state&0x88) != 0
        wires(0).disabled = (gate.shape&2) != 0
        wires(1).disabled = (gate.shape&1) != 0
        wires(3).disabled = (gate.shape&4) != 0
        torch.on = (gate.state&0xF0) != 0
    }
}

class RenderAND extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("and", 4)
    val torches = Seq(new SolidTorch(4, 8, 6), new SolidTorch(12, 8, 6),
        new SolidTorch(8, 8, 6), new SolidTorch(8, 2, 8))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(1).disabled = false
        wires(2).disabled = false
        wires(3).disabled = false
        torches(0).on = true
        torches(1).on = true
        torches(2).on = true
        torches(3).on = false
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x11) == 0
        wires(3).on = (gate.state&2) != 0
        wires(1).on = (gate.state&4) != 0
        wires(2).on = (gate.state&8) != 0
        wires(3).disabled = (gate.shape&1) != 0
        wires(1).disabled = (gate.shape&2) != 0
        wires(2).disabled = (gate.shape&4) != 0
        torches(2).on = !wires(1).on && !wires(1).disabled
        torches(0).on = !wires(2).on && !wires(2).disabled
        torches(1).on = !wires(3).on && !wires(3).disabled
        torches(3).on = !wires(0).on
    }
}

class RenderNAND extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("nand", 4)
    val torches = Seq(new SolidTorch(4, 8, 6), new SolidTorch(12, 8, 6),
        new SolidTorch(8, 8, 6))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(1).disabled = false
        wires(2).disabled = false
        wires(3).disabled = false
        torches(0).on = true
        torches(1).on = true
        torches(2).on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x11) != 0
        wires(3).on = (gate.state&2) != 0
        wires(1).on = (gate.state&4) != 0
        wires(2).on = (gate.state&8) != 0
        wires(3).disabled = (gate.shape&1) != 0
        wires(1).disabled = (gate.shape&2) != 0
        wires(2).disabled = (gate.shape&4) != 0
        torches(0).on = !wires(2).on && !wires(2).disabled
        torches(1).on = !wires(3).on && !wires(3).disabled
        torches(2).on = !wires(1).on && !wires(1).disabled
    }
}

class RenderXOR extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("xor", 4)
    val torches = Seq(new SolidTorch(4.5, 8, 6), new SolidTorch(11.5, 8, 6),
        new SolidTorch(8, 12, 6))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(3).on = false
        wires(2).on = false
        wires(1).on = true
        torches(0).on = false
        torches(1).on = false
        torches(2).on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x11) != 0
        wires(3).on = (gate.state&2) != 0
        wires(2).on = (gate.state&8) != 0
        wires(1).on = !wires(3).on && !wires(2).on
        torches(0).on = !wires(2).on && !wires(1).on
        torches(1).on = !wires(3).on && !wires(1).on
        torches(2).on = wires(1).on
    }
}

class RenderXNOR extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("xnor", 5)
    val torches = Seq(new SolidTorch(8, 2, 8), new SolidTorch(4.5, 8, 6),
        new SolidTorch(11.5, 8, 6), new SolidTorch(8, 12, 6))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(3).on = false
        wires(2).on = false
        wires(1).on = false
        torches(0).on = true
        torches(1).on = false
        torches(2).on = false
        torches(3).on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&2) != 0 && (gate.state&8) == 0
        wires(1).on = (gate.state&8) != 0 && (gate.state&2) == 0
        wires(2).on = (gate.state&8) != 0
        wires(3).on = (gate.state&2) != 0
        wires(4).on = !wires(3).on && !wires(2).on
        torches(0).on = (gate.state&0x11) != 0
        torches(1).on = !wires(4).on && (gate.state&8) == 0
        torches(2).on = !wires(4).on && (gate.state&2) == 0
        torches(3).on = (gate.state&2) == 0 && (gate.state&8) == 0
    }
}

class RenderBuffer extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("buffer", 4)
    val torches = Seq(new SolidTorch(8, 3.5, 8), new SolidTorch(8, 9, 6))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(1).disabled = false
        wires(3).disabled = false
        torches(0).on = false
        torches(1).on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&4) == 0
        wires(1).on = (gate.state&0x22) != 0
        wires(2).on = (gate.state&0x44) != 0
        wires(3).on = (gate.state&0x88) != 0
        wires(1).disabled = (gate.shape&1) != 0
        wires(3).disabled = (gate.shape&2) != 0
        torches(0).on = (gate.state&4) != 0
        torches(1).on = (gate.state&4) == 0
    }
}

class RenderMultiplexer extends SolidICGateRenderer[ComboGateICTile]
{
    val wires = solidWires("multiplexer", 6)
    val torches = Seq(new SolidTorch(8, 2, 8), new SolidTorch(9, 10.5, 6),
        new SolidTorch(4.5, 8, 6), new SolidTorch(11.5, 8, 6))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(1).on = true
        wires(2).on = true
        wires(3).on = false
        wires(4).on = false
        wires(5).on = false
        torches(0).on = false
        torches(1).on = true
        torches(2).on = false
        torches(3).on = true
    }

    override def prepareDynamic(gate:ComboGateICTile, frame:Float): Unit =
    {
        wires(2).on = (gate.state&4) == 0
        wires(3).on = (gate.state&4) != 0
        wires(4).on = (gate.state&8) != 0
        wires(5).on = (gate.state&2) != 0
        torches(0).on = (gate.state&0x10) != 0
        torches(1).on = !wires(3).on
        torches(2).on = (gate.state&8) == 0 && wires(3).on
        torches(3).on = (gate.state&4) == 0 && !wires(5).on
        wires(0).on = torches(2).on
        wires(1).on = torches(3).on
    }
}

class RenderPulse extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("pulse", 3)
    val torches = Seq(new SolidTorch(4, 9.5, 6), new SolidTorch(11, 9.5, 6),
        new SolidTorch(8, 3.5, 8))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        wires(2).on = false
        torches(0).on = true
        torches(1).on = false
        torches(2).on = false
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&4) == 0
        wires(1).on = (gate.state&4) != 0
        wires(2).on = (gate.state&0x14) == 4
        torches(0).on = wires(0).on
        torches(1).on = wires(1).on
        torches(2).on = (gate.state&0x10) != 0
    }
}

class RenderRepeater extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("repeater", 2)
    val endTorch = new SolidTorch(8, 2, 6)
    val varTorches = Seq(new SolidTorch(12.5, 12, 6), new SolidTorch(12.5, 11, 6),
        new SolidTorch(12.5, 10, 6), new SolidTorch(12.5, 9, 6), new SolidTorch(12.5, 8, 6),
        new SolidTorch(12.5, 7, 6), new SolidTorch(12.5, 6, 6), new SolidTorch(12.5, 5, 6),
        new SolidTorch(12.5, 4, 6))

    var shape = 0

    override val coreModels = Seq(basePlate)++wires:+endTorch

    override def switchModels = Seq(varTorches(shape))

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = false
        endTorch.on = false
        shape = 0
        varTorches(0).on = true
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&0x10) == 0
        wires(1).on = (gate.state&4) != 0
        endTorch.on = (gate.state&0x10) != 0
        shape = gate.shape
        varTorches(shape).on = (gate.state&4) == 0
    }
}

class RenderRandomizer extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("rand", 7)
    val chips = Seq(new SolidChip(8, 5.5, yellow = true), new SolidChip(11.5, 11.5, yellow = true), new SolidChip(4.5, 11.5, yellow = true))

    override val coreModels = Seq(basePlate)++wires++chips

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(4).on = false
        wires(5).on = false
        wires(6).on = false
        wires(0).disabled = false
        wires(1).disabled = false
        wires(3).disabled = false
        wires(4).disabled = false
        wires(5).disabled = false
        wires(6).disabled = false
        chips(0).on = false
        chips(1).on = false
        chips(2).on = false
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        wires(2).on = (gate.state&4) != 0
        wires(0).on = (gate.state&0x11) != 0
        wires(1).on = (gate.state&0x22) != 0
        wires(3).on = (gate.state&0x88) != 0
        wires(4).on = wires(2).on
        wires(5).on = wires(2).on
        wires(6).on = wires(2).on
        wires(1).disabled = (gate.shape&1) != 0
        wires(0).disabled = (gate.shape&2) != 0
        wires(3).disabled = (gate.shape&4) != 0
        wires(5).disabled = wires(1).disabled
        wires(4).disabled = wires(0).disabled
        wires(6).disabled = wires(3).disabled
        chips(0).on = (gate.state&0x10) != 0
        chips(1).on = (gate.state&0x20) != 0
        chips(2).on = (gate.state&0x80) != 0
    }
}

class RenderSRLatch extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires1 = solidWires("rslatch", 2)
    val wires2 = solidWires("rslatch2", 4)
    val torches1 = Seq(new SolidTorch(8, 3, 6), new SolidTorch(8, 13, 6))
    val torches2 = Seq(new SolidTorch(9.5, 3, 6), new SolidTorch(6.5, 13, 6))
    val m1 = Seq(basePlate)++wires1++torches1
    val m2 = Seq(basePlate)++wires2++torches2

    var shape = 0

    override val coreModels = Seq()
    override def switchModels = if shape == 0 then m1 else m2

    override def prepareInv(): Unit =
    {
        reflect = false
        shape = 0
        wires1(0).on = false
        wires1(1).on = true
        torches1(0).on = false
        torches1(1).on = true
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        reflect = (gate.shape&1) != 0
        shape = gate.shape>>1
        var state = gate.state
        if reflect then state = flipMaskZ(state>>4)<<4|flipMaskZ(state)
        if shape == 0 then
        {
            wires1(0).on = (state&0x88) != 0
            wires1(1).on = (state&0x22) != 0
            torches1(0).on = (state&0x10) != 0
            torches1(1).on = (state&0x40) != 0
        }
        else
        {
            wires2(1).on = (state&2) != 0
            wires2(3).on = (state&8) != 0
            torches2(0).on = (state&0x10) != 0
            torches2(1).on = (state&0x40) != 0
            wires2(0).on = torches2(1).on
            wires2(2).on = torches2(0).on
        }
    }
}

class RenderToggleLatch extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("toglatch", 2)
    val torches = Seq(new SolidTorch(4, 4, 6), new SolidTorch(4, 12, 6))
    val lever = new SolidLeverModel(11, 8)

    override val coreModels = Seq(basePlate)++wires++torches:+lever

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(1).on = false
        torches(0).on = true
        torches(1).on = false
        lever.state = 0
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        wires(0).on = (gate.state&8) != 0
        wires(1).on = (gate.state&2) != 0
        torches(0).on = (gate.state&0x10) != 0
        torches(1).on = (gate.state&0x40) != 0
        lever.state = if (gate.state&0x10) != 0 then 0 else 1
    }
}

class RenderTransparentLatch extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("translatch", 5)
    val torches = Seq(new SolidTorch(4, 12.5, 6), new SolidTorch(4, 8, 6),
        new SolidTorch(8, 8, 6), new SolidTorch(8, 2, 8), new SolidTorch(14, 8, 8))

    override val coreModels = Seq(basePlate)++wires++torches

    override def prepareInv(): Unit =
    {
        reflect = false
        wires(0).on = true
        wires(1).on = false
        wires(2).on = true
        wires(3).on = false
        wires(4).on = false
        torches(0).on = true
        torches(1).on = false
        torches(2).on = true
        torches(3).on = false
        torches(4).on = false
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        reflect = gate.shape == 1
        val on = (gate.state&0x10) != 0
        wires(0).on = !on
        wires(1).on = (gate.state&4) != 0
        wires(2).on = (gate.state&4) == 0
        wires(3).on = on
        wires(4).on = (gate.state&0xA) != 0
        torches(0).on = wires(2).on
        torches(1).on = !wires(2).on && !wires(4).on
        torches(2).on = !wires(1).on && !wires(3).on
        torches(3).on = on
        torches(4).on = on
    }
}

class RenderTimer extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("time", 3)
    val torches = Seq(new SolidTorch(8, 3, 6), new SolidTorch(8, 8, 12))
    val pointer = new SolidPointerModel(8, 8, 8)

    override val coreModels = Seq(basePlate)++wires++Seq(pointer)++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(1).on = false
        wires(2).on = false
        torches(0).on = false
        pointer.angle = 0
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        torches(0).on = (gate.state&0x10) != 0
        wires(0).on = (gate.state&0x88) != 0
        wires(1).on = (gate.state&0x22) != 0
        wires(2).on = (gate.state&4) != 0
        pointer.angle = gate.getLogic[TTimerICGateLogic].renderPointerProgress(frame)*MathHelper.pi*2
    }
}

class RenderSequencer extends SolidICGateRenderer[SequentialGateICTile]
{
    val torches = Seq(new SolidTorch(8, 8, 12), new SolidTorch(8, 3, 6),
        new SolidTorch(13, 8, 6), new SolidTorch(8, 13, 6), new SolidTorch(3, 8, 6))
    val pointer = new SolidPointerModel(8, 8, 8)

    torches(0).on = true

    override val coreModels = Seq(basePlate, pointer)++torches

    override def prepareInv(): Unit =
    {
        torches(1).on = true
        torches(2).on = false
        torches(3).on = false
        torches(4).on = false

        pointer.angle = 0
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        torches(1).on = (gate.state&0x10) != 0
        torches(2).on = (gate.state&0x20) != 0
        torches(3).on = (gate.state&0x40) != 0
        torches(4).on = (gate.state&0x80) != 0

        val max = math.max(1, gate.getLogic[Sequencer].pointer_max)*4L
        pointer.angle = if gate.editor != null && gate.editor.canInteractSimulation then
            (gate.editor.getTotalSimTimeClient%max+frame.toDouble)/max*2*MathHelper.pi else 0
        if gate.shape == 1 then pointer.angle *= -1
    }
}

class RenderCounter extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("count", 2)
    val torches = Seq(new SolidTorch(11, 8, 12), new SolidTorch(8, 3, 6),
        new SolidTorch(8, 13, 6))
    val pointer = new SolidPointerModel(11, 8, 8, 1.2D)

    override val coreModels = Seq(basePlate)++wires++Seq(pointer)++torches

    override def prepareInv(): Unit =
    {
        reflect = false
        wires(0).on = false
        wires(1).on = false
        torches(1).on = false
        torches(2).on = true
        pointer.angle = 220*MathHelper.torad
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        reflect = gate.shape == 1
        wires(0).on = (gate.state&8) != 0
        wires(1).on = (gate.state&2) != 0
        torches(1).on = (gate.state&0x10) != 0
        torches(2).on = (gate.state&0x40) != 0

        val max = gate.getLogic[Counter].max
        val value = gate.getLogic[Counter].currentValue
        pointer.angle = (value/math.max(1, max).toDouble*(340-220)+210)*MathHelper.torad
    }
}

class RenderStateCell extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("statecell", 5)
    val torches = Seq(new SolidTorch(10, 3.5, 6), new SolidTorch(13, 8, 12))
    val chip = new SolidChip(6.5, 10)
    val pointer = new SolidPointerModel(13, 8, 8)

    override val coreModels = Seq(basePlate)++wires++Seq(chip, pointer)++torches

    override def prepareInv(): Unit =
    {
        reflect = false
        wires(0).on = false
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(4).on = false
        torches(0).on = false
        torches(1).on = true
        chip.on = false
        pointer.angle = -MathHelper.pi/2
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        reflect = gate.shape == 1
        val logic = gate.getLogic[StateCell]
        var state = gate.state
        if reflect then state = flipMaskZ(state>>4)<<4|flipMaskZ(state)

        wires(0).on = (state&0x10) != 0
        wires(1).on = (state&4) != 0
        wires(2).on = !logic.isRunning || (state&4) != 0
        wires(3).on = (state&0x88) != 0
        wires(4).on = (state&2) != 0
        torches(0).on = (state&0x10) != 0
        torches(1).on = logic.pointer_start >= 0
        chip.on = logic.isRunning

        pointer.angle = logic.renderPointerProgress(frame)-MathHelper.pi/2
    }
}

class RenderSynchronizer extends SolidICGateRenderer[SequentialGateICTile]
{
    val wires = solidWires("sync", 6)
    val torch = new SolidTorch(8, 3, 6)
    val chips = Seq(new SolidChip(4.5, 9), new SolidChip(11.5, 9))

    override val coreModels = Seq(basePlate)++wires++chips++Seq(torch)

    override def prepareInv(): Unit =
    {
        wires(0).on = true
        wires(1).on = true
        wires(2).on = false
        wires(3).on = false
        wires(4).on = false
        wires(5).on = false
        chips(0).on = false
        chips(1).on = false
        torch.on = false
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        val logic = gate.getLogic[Synchronizer]
        val left = (logic.bitState&2) != 0
        val right = (logic.bitState&1) != 0
        wires(0).on = !left
        wires(1).on = !right
        wires(2).on = (gate.state&4) != 0
        wires(3).on = left && right
        wires(4).on = (gate.state&8) != 0
        wires(5).on = (gate.state&2) != 0
        chips(0).on = left
        chips(1).on = right
        torch.on = (gate.state&0x10) != 0
    }
}

class RenderDecRandomizer extends FlatICGateRenderer[SequentialGateICTile]
{
    val wires = generateWireModels("DECRAND", 6)
    val chips = Seq(new YellowChipModel(5, 13), new YellowChipModel(11, 13), new RedChipModel(5.5, 8))
    val torches = Seq(new RedstoneTorchModel(8, 2.5), new RedstoneTorchModel(14, 8), new RedstoneTorchModel(2, 8),
        new RedstoneTorchModel(9, 8))

    override val coreModels = Seq(new BaseComponentModel("DECRAND"))++wires++chips++torches

    override def prepareInv(): Unit =
    {
        wires(0).on = false
        wires(1).on = false
        wires(2).on = false
        wires(3).on = false
        wires(4).on = true
        wires(5).on = true
        wires(0).disabled = false
        wires(3).disabled = false
        torches(0).on = true
        torches(1).on = false
        torches(2).on = false
        torches(3).on = false
        chips(0).on = false
        chips(1).on = true
        chips(2).on = true
    }

    override def prepareDynamic(gate:SequentialGateICTile, frame:Float): Unit =
    {
        val state = gate.state
        wires(0).on = (state>>4) == 2
        wires(1).on = (state>>4) == 8
        wires(2).on = (state&4) != 0
        wires(3).on = (state&4) != 0
        wires(4).on = (state>>4) == 1 || (state>>4) == 2
        wires(5).on = (state>>4) == 1
        wires(0).disabled = gate.shape != 0
        wires(3).disabled = gate.shape != 0
        torches(0).on = (state>>4) == 1
        torches(1).on = (state>>4) == 2
        torches(2).on = (state>>4) == 8
        torches(3).on = !wires(4).on
        chips(0).on = (state>>4) == 2
        chips(1).on = (state>>4) == 1 || (state>>4) == 2
        chips(2).on = true
    }
}

class RenderNullCell extends FlatICGateRenderer[ArrayGateICTile]
{
    val top = new CellTopWireModel
    val bottom = new NullCellBottomWireModel

    override val coreModels = Seq(new BaseComponentModel("nullcell"), bottom, new CellStandModel, top)

    override def prepareInv(): Unit =
    {
        bottom.signal = 0
        top.signal = 0
    }

    override def prepareDynamic(gate:ArrayGateICTile, frame:Float): Unit =
    {
        bottom.signal = (if (gate.state&0x55) != 0 then 255 else 0).toByte
        top.signal = (if (gate.state&0xAA) != 0 then 255 else 0).toByte
    }
}

class RenderInvertCell extends FlatICGateRenderer[ArrayGateICTile]
{
    val wires = generateWireModels("invcell", 1)
    val torch = new RedstoneTorchModel(8, 8)
    val top = new CellTopWireModel
    val bottom = new InvertCellBottomWireModel

    override val coreModels = Seq(new BaseComponentModel("invcell"))++wires++Seq(bottom, torch, new CellStandModel, top)

    override def prepareInv(): Unit =
    {
        bottom.signal = 0
        top.signal = 255.toByte
        wires(0).on = false
        torch.on = true
    }

    override def prepareDynamic(gate:ArrayGateICTile, frame:Float): Unit =
    {
        bottom.signal = (if (gate.state&0x55) != 0 then 255 else 0).toByte
        top.signal = (if (gate.state&0xAA) != 0 then 255 else 0).toByte
        wires(0).on = bottom.signal != 0
        torch.on = bottom.signal == 0
    }
}

class RenderBufferCell extends FlatICGateRenderer[ArrayGateICTile]
{
    val wires = generateWireModels("buffcell", 2)
    val torches = Seq(new RedstoneTorchModel(11, 13), new RedstoneTorchModel(8, 8))
    val top = new CellTopWireModel
    val bottom = new InvertCellBottomWireModel

    override val coreModels = Seq(new BaseComponentModel("buffcell"))++wires++Seq(bottom)++torches++Seq(new CellStandModel, top)

    override def prepareInv(): Unit =
    {
        bottom.signal = 0
        top.signal = 0
        wires(0).on = false
        wires(1).on = true
        torches(0).on = true
        torches(1).on = false
    }

    override def prepareDynamic(gate:ArrayGateICTile, frame:Float): Unit =
    {
        bottom.signal = (if (gate.state&0x55) != 0 then 255 else 0).toByte
        top.signal = (if (gate.state&0xAA) != 0 then 255 else 0).toByte
        torches(0).on = bottom.signal == 0
        torches(1).on = bottom.signal != 0
        wires(0).on = bottom.signal != 0
        wires(1).on = bottom.signal == 0
    }
}
