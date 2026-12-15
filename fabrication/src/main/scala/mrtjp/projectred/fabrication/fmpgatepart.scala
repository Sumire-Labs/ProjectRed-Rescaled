/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.fabrication

import codechicken.lib.data.{MCDataInput, MCDataOutput}
import codechicken.lib.gui.GuiDraw
import codechicken.lib.render.CCRenderState
import codechicken.lib.texture.TextureUtils
import codechicken.lib.vec.*
import mrtjp.core.math.MathLib
import mrtjp.projectred.fabrication.IIOGateTile.*
import mrtjp.projectred.integration
import mrtjp.projectred.core.CompressedNBT
import mrtjp.projectred.integration.*
import mrtjp.projectred.transmission.BundledCommons.*
import net.minecraft.client.renderer.vertex.DefaultVertexFormats
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.item.ItemStack
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.math.BlockPos
import org.lwjgl.opengl.GL11

class ICGatePart extends RedstoneGatePart with TBundledGatePart with TComplexGatePart
{
    private var logic:ICGateLogic = null

    override def getLogic[T] = logic.asInstanceOf[T]
    def getLogicIC = getLogic[ICGateLogic]

    private var itemTag:NBTTagCompound = null

    override def save(tag:NBTTagCompound): Unit =
    {
        super.save(tag)
        // A gate placed from an item without a design has no item data to keep.
        if itemTag != null then tag.setTag("itemTag", itemTag)
    }

    override def load(tag:NBTTagCompound): Unit =
    {
        super.load(tag)
        itemTag = if tag.hasKey("itemTag", 10) then tag.getCompoundTag("itemTag") else null
    }

    override def writeDesc(packet:MCDataOutput): Unit =
    {
        super.writeDesc(packet)
        packet.writeNBTTagCompound(CompressedNBT.encode(itemTag))
    }

    override def readDesc(packet:MCDataInput): Unit =
    {
        super.readDesc(packet)
        itemTag = CompressedNBT.decode(packet.readNBTTagCompound())
    }

    override def preparePlacement(player:EntityPlayer, pos:BlockPos, side:Int, meta:Int): Unit =
    {
        super.preparePlacement(player, pos, side, meta)
        val stack = player.getHeldItemMainhand
        itemTag = stack.getTagCompound
        ICGateLogic.constructICLogic(logic, stack)
    }

    override def getItem =
    {
        val stack = getGateDef.makeStack
        stack.setTagCompound(itemTag)
        if logic!=null && logic.legacyMigrationStatus.nonEmpty then {
            stack.setTagCompound(if itemTag==null then new NBTTagCompound else itemTag.copy())
            stack.getTagCompound.setString("legacy_migration_status",logic.legacyMigrationStatus)
        }
        stack
    }

    override def assertLogic(): Unit =
    {
        if logic == null then
            logic = new ICGateLogic(this)
    }

    override def getType = GateDefinition.typeICGate
}

class ICGateLogic(gate:ICGatePart) extends RedstoneGateLogic[ICGatePart] with TBundledGateLogic[ICGatePart] with TComplexGateLogic[ICGatePart] with IICSimEngineContainerDelegate
{
    val tmap = new ICTileMapContainer
    val sim = new ICSimEngineContainer
    var modernSim:engine.ICSimulationContainer = null
    var modernDisabled = false
    var legacyMigrationStatus=""
    var legacyRuntimeBackup:NBTTagCompound=null
    var legacyDrawingUnreadable=false
    var migrationOutputUntil = -1L
    var migrationTimeHold=0L
    sim.delegate = this

    var systime_last = -1L

    var (ri, ro, bi, bo) = (0, 0, 0, 0)

    var out = new Array[Int](4)
    var outUnpacked = Array.ofDim[Byte](4, 16)

    var connmodes = Array(NoConn, NoConn, NoConn, NoConn)
    var name = "untitled"

    override def save(tag:NBTTagCompound): Unit =
    {
        if legacyDrawingUnreadable && legacyRuntimeBackup!=null then {
            import scala.jdk.CollectionConverters.*
            for key<-legacyRuntimeBackup.getKeySet.asScala if !tag.hasKey(key) do tag.setTag(key,legacyRuntimeBackup.getTag(key).copy())
            tag.setBoolean("modern_disabled",true);tag.setBoolean("legacy_drawing_unreadable",true)
            tag.setString("legacy_migration_status",legacyMigrationStatus)
            tag.setTag("legacy_runtime_backup",legacyRuntimeBackup.copy())
            return
        }
        tmap.saveTiles(tag)
        sim.saveSimState(tag)
        if modernSim != null then {
            val runtime=new NBTTagCompound
            modernSim.save(runtime)
            tag.setTag("engine_runtime",runtime)
            tag.setInteger("engine_format",engine.PRFabricationEngine.COMPILE_FORMAT)
        }
        tag.setBoolean("modern_disabled",modernDisabled)
        tag.setString("legacy_migration_status",legacyMigrationStatus)
        tag.setLong("migration_output_until",migrationOutputUntil)
        tag.setLong("migration_time_hold",migrationTimeHold)
        if legacyRuntimeBackup!=null then tag.setTag("legacy_runtime_backup",legacyRuntimeBackup.copy())
        tag.setShort("masks", ICGateLogic.packIO(ri, ro, bi, bo).toShort)
        tag.setShort("cmode", ICGateLogic.packConnModes(connmodes).toShort)
        tag.setIntArray("bout", out)
    }

    override def load(tag:NBTTagCompound): Unit =
    {
        try tmap.loadTiles(tag)
        catch {case scala.util.control.NonFatal(error)=>
            legacyDrawingUnreadable=true;modernDisabled=true;modernSim=null
            legacyRuntimeBackup=tag.copy();legacyRuntimeBackup.removeTag("legacy_runtime_backup")
            legacyMigrationStatus="Unrecognized legacy drawing: "+Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
            tmap.name=tag.getString("name")
            val (in,out,bIn,bOut)=ICGateLogic.unpackIO(tag.getShort("masks"))
            ri=in;ro=out;bi=bIn;bo=bOut;connmodes=ICGateLogic.unpackConnModes(tag.getShort("cmode"))
            return
        }

        modernDisabled=tag.getBoolean("modern_disabled")
        legacyMigrationStatus=tag.getString("legacy_migration_status")
        migrationOutputUntil=if tag.hasKey("migration_output_until") then tag.getLong("migration_output_until") else -1L
        migrationTimeHold=math.max(0L,math.min(2L,tag.getLong("migration_time_hold")))
        legacyRuntimeBackup=if tag.hasKey("legacy_runtime_backup") then tag.getCompoundTag("legacy_runtime_backup").copy() else null
        if tag.hasKey("engine_runtime") then {
            modernDisabled=true
            if tag.getInteger("engine_format") == engine.PRFabricationEngine.COMPILE_FORMAT then {
                try {
                    modernSim=new engine.ICSimulationContainer
                    modernSim.load(tag.getCompoundTag("engine_runtime"))
                    modernDisabled=false
                    publishModernOutputs(false)
                } catch { case scala.util.control.NonFatal(error) =>
                    modernSim=null
                    engine.EngineContext.LOGGER.warn("Saved IC needs recompilation; its drawing was retained",error)
                }
            }
        } else if !modernDisabled then {
            sim.restoreSimulation(tmap,tag)
        }

        val (ri0, ro0, bi0, bo0) = ICGateLogic.unpackIO(tag.getShort("masks"))
        ri = ri0; ro = ro0; bi = bi0; bo = bo0

        connmodes = ICGateLogic.unpackConnModes(tag.getShort("cmode"))

        val b = tag.getIntArray("bout")
        for r <- 0 until math.min(4,b.length) do setOut(r, b(r))
        if !tag.hasKey("engine_runtime") && !modernDisabled && legacyMigrationStatus.isEmpty then {
            val backup=tag.copy();backup.removeTag("legacy_runtime_backup")
            legacyRuntimeBackup=backup
            LegacyRuntimeMigration.convert(tmap,sim) match {
                case Right(converted) =>
                    modernSim=converted.runtime
                    publishModernOutputs(false)
                    sim.simEngine=null
                    migrationOutputUntil=if tag.hasKey("schedTime") then tag.getLong("schedTime") else -1L
                    migrationTimeHold=2L // Move the old output pipeline's two ticks to the new simulation clock origin.
                case Left(reason) => legacyMigrationStatus=reason
            }
        }
    }

    override def writeDesc(packet:MCDataOutput): Unit =
    {
        packet.writeShort(ICGateLogic.packIO(ri, ro, bi, bo))
        packet.writeShort(ICGateLogic.packConnModes(connmodes))
        packet.writeString(tmap.name)
        packet.writeBoolean(modernDisabled)
        packet.writeString(legacyMigrationStatus)
    }

    /** Client copy of the server's "cannot run" state; the housing shows the name in red, as 1.21.1 `hasRuntimeError`. */
    var runtimeError = false

    override def readDesc(packet:MCDataInput): Unit =
    {
        val (ri0, ro0, bi0, bo0) = ICGateLogic.unpackIO(packet.readShort())
        ri = ri0; ro = ro0; bi = bi0; bo = bo0
        connmodes = ICGateLogic.unpackConnModes(packet.readShort())
        val designName = packet.readString()
        runtimeError = packet.readBoolean()
        val status = packet.readString()
        import net.minecraft.client.resources.I18n
        name = if runtimeError then I18n.format("tooltip.projectred.fabrication.recompile_name",designName)
            else if status.nonEmpty then I18n.format("tooltip.projectred.fabrication.legacy_name",designName,status)
            else designName
    }

    def setOut(r:Int, output:Int): Unit =
    {
        out(r) = output
        if ((bi|bo)&1<<r) != 0 then //only unpack if needed
            outUnpacked(r) = unpackDigital(outUnpacked(r), out(r))
    }

    override def inputMask(shape:Int) = if modernDisabled then 0 else ri
    override def outputMask(shape:Int) = if modernDisabled then 0 else ro
    override def bundledInputMask(shape:Int) = if modernDisabled then 0 else bi
    override def bundledOutputMask(shape:Int) = if modernDisabled then 0 else bo

    override def registersDidChange(registers:Set[Int]): Unit ={}

    override def ioRegistersDidChange(): Unit =
    {
        if !gate.world.isRemote then gate.scheduleTick(2)
    }

    override def logDidChange(): Unit ={}

    override def onTick(gate:ICGatePart): Unit =
    {
        if !gate.world.isRemote && !modernDisabled then {
            val t = gate.world.getTotalWorldTime
            val dt = if systime_last < 0 then 1 else t-systime_last
            if modernSim != null then {
                val held=math.min(math.max(0L,dt),migrationTimeHold)
                migrationTimeHold-=held
                modernSim.progressTime(dt-held);modernSim.pushTime();modernSim.simulate()
                publishModernOutputs(false)
                if migrationOutputUntil<0 || t>=migrationOutputUntil then {migrationOutputUntil = -1L;updateOutputState()}
            } else {
                sim.advanceTime(dt)
                sim.repropagate()
            }
            systime_last = t
        }
    }

    override def setup(gate:ICGatePart): Unit =
    {
        if migrationOutputUntil>=0 then return
        var cmask = 0
        for r <- 0 until 4 do
            if checkAndSetOutputChange(r) then
                cmask |= 1<<r

        if cmask != 0 then {
            gate.setState(gate.state&0xF|getRSRenderOutputs<<4)
            gate.onOutputChange(cmask)
        }
    }

    override def onChange(gate:ICGatePart): Unit =
    {
        var cmask = 0
        for r <- 0 until 4 do
            if checkAndSetInputChange(r) then
                cmask |= 1<<r

        if cmask != 0 then {
            gate.setState(gate.state&0xF0|getRSRenderInputs)
            gate.onInputChange()
            if modernSim != null then {
                for r <- 0 until 4 if (cmask&(1<<r)) != 0 do modernSim.setInput(r,sim.iostate(r).toShort)
                gate.scheduleTick(2)
            } else if !modernDisabled then {
                sim.onInputChanged(cmask)
                sim.repropagate()
            }
        }
    }

    override def scheduledTick(gate:ICGatePart): Unit =
    {
        migrationOutputUntil = -1L
        if modernSim != null then {
            modernSim.pushInputs(15); modernSim.simulate()
            publishModernOutputs(false)
        }
        updateOutputState()
        onChange(gate)
    }

    private def updateOutputState():Unit = {
        var cmask = 0
        for r <- 0 until 4 do
            if checkAndSetOutputChange(r) then
                cmask |= 1<<r

        if cmask != 0 then {
            gate.setState(gate.state&0xF|getRSRenderOutputs<<4)
            gate.onOutputChange(cmask)
        }
    }

    def checkAndSetInputChange(r:Int):Boolean = {
        val (oldInput, newInput) = connmodes(r) match {
            case NoConn => (0, 0)
            case Simple => (sim.iostate(r)&1, if gate.getRedstoneInput(r) != 0 then 1 else 0)
            case Analog => (sim.iostate(r)&0xFFFF, 1<<(gate.getRedstoneInput(r)/17))
            case Bundled => (sim.iostate(r)&0xFFFF, packDigital(gate.getBundledInput(r)))
        }

        if oldInput != newInput then {
            sim.setInput(r, newInput)
            true
        } else false
    }

    def checkAndSetOutputChange(r:Int):Boolean = {
        val (oldOutput, newOutput) = connmodes(r) match {
            case NoConn => (0, 0)
            case Simple => (out(r)&1, (sim.iostate(r)>>>16)&1)
            case Analog => (out(r), sim.iostate(r)>>>16)
            case Bundled =>(out(r), sim.iostate(r)>>>16)
        }
        if oldOutput != newOutput then {
            setOut(r, newOutput)
            true
        } else
            false
    }

    def publishModernOutputs(notify:Boolean):Unit = {
        val changed=modernSim.pullOutputs()
        for r <- 0 until 4 do sim.iostate(r)=(modernSim.getInput(r)&65535)|((modernSim.getOutput(r)&65535)<<16)
        if notify && changed != 0 then ioRegistersDidChange()
    }

    def getRSRenderInputs =
    {
        var m = 0
        for r <- 0 until 4 do connmodes(r) match {
            case Simple => if (sim.iostate(r)&1) != 0 then m |= 1<<r
            case Analog => if (sim.iostate(r)&0xFFFE) != 0 then m |= 1<<r
            case _ =>
        }
        m
    }

    def getRSRenderOutputs =
    {
        var m = 0
        for r <- 0 until 4 do if getOutput(gate, r) != 0 then m |= 1<<r
        m
    }

    override def getOutput(gate:ICGatePart, r:Int):Int =
    {
        if (outputMask(gate.shape)&1<<r) == 0 then
            return 0

        connmodes(r) match {
            case Simple => if (out(r)&1) != 0 then 15 else 0
            case Analog => MathLib.mostSignificant(out(r))
            case _ => 0
        }
    }

    override def getBundledOutput(gate:ICGatePart, r:Int):Array[Byte] =
    {
        if (bundledOutputMask(gate.shape)&1<<r) == 0 then
            return null

        connmodes(r) match {
            case Bundled => outUnpacked(r)
            case _ => null
        }
    }

    override def lightLevel = 2
}

object ICGateLogic
{
    def constructICLogic(logic:ICGateLogic, stack:ItemStack): Unit =
    {
        import ItemICBlueprint.*
        logic.modernSim=null;logic.modernDisabled=false;logic.legacyMigrationStatus="";logic.legacyRuntimeBackup=null
        logic.legacyDrawingUnreadable=false
        logic.migrationOutputUntil = -1L;logic.migrationTimeHold=0
        if hasICInside(stack) then {
            try loadTileMap(logic.tmap, stack)
            catch {case scala.util.control.NonFatal(_) =>
                val original=stack.getTagCompound.getCompoundTag("tilemap").copy()
                original.setShort("masks",stack.getTagCompound.getShort("masks"))
                original.setShort("cmode",stack.getTagCompound.getShort("cmode"))
                logic.load(original)
                return
            }
            val (ri0, ro0, bi0, bo0) = getGateMasks(stack)
            logic.ri = ri0; logic.ro = ro0; logic.bi = bi0; logic.bo = bo0
            logic.connmodes = getConnModes(stack)
        } else {
            logic.tmap.name = "ERROR: invalid"
        }

        if stack.hasTagCompound && stack.getTagCompound.hasKey(ModernBlueprint.Key) then {
            logic.modernDisabled=true
            if ModernBlueprint.isBuilt(stack) then {
                try {
                    val flatMap=ModernBlueprint.flatMap(stack)
                    if flatMap != null then {
                        logic.modernSim=new engine.ICSimulationContainer
                        logic.modernSim.setFlatMap(flatMap)
                        logic.publishModernOutputs(false)
                        logic.modernDisabled=false
                    }
                } catch { case scala.util.control.NonFatal(error) =>
                    logic.modernSim=null
                    engine.EngineContext.LOGGER.warn("IC item needs recompilation; its drawing was retained",error)
                }
            }
        } else {
            logic.sim.recompileSimulation(logic.tmap)
            val backup=new NBTTagCompound;logic.save(backup);logic.legacyRuntimeBackup=backup
            LegacyRuntimeMigration.convert(logic.tmap,logic.sim) match {
                case Right(converted)=>logic.modernSim=converted.runtime;logic.publishModernOutputs(false);logic.sim.simEngine=null
                case Left(reason)=>logic.legacyMigrationStatus=reason
            }
        }
    }

    def packIO(ri:Int, ro:Int, bi:Int, bo:Int) = ri|ro<<4|bi<<8|bo<<12
    def unpackIO(io:Int) = (io&0xF, io>>4&0xF, io>>8&0xF, io>>12&0xF)

    def packConnModes(connmodes:Array[Int]) = connmodes.foldRight(0){(i, pack) => pack<<4|i&0xF}
    def unpackConnModes(cm:Int) =
    {
        val connmodes = new Array[Int](4)
        for i <- 0 until 4 do connmodes(i) = cm>>4*i&0xF
        connmodes
    }
}

class RenderICGate extends GateRenderer[ICGatePart]
{
    import mrtjp.projectred.integration.ComponentStore.*

    var simp = new SidedWireModel(generateWireModels("ic1", 4))
    var analog = new SidedWireModel(generateWireModels("ic2", 4))
    var bundled = new SidedICBundledCableModel
    var housing = new ICChipHousingModel

    var name = "untitled"
    var runtimeError = false

    override val coreModels = Seq(new integration.BaseComponentModel, simp, analog, bundled, new ICChipModel, housing)

    override def prepareInv(stack:ItemStack): Unit =
    {
        import ItemICBlueprint.*
        if hasICInside(stack) then {
            name = getICName(stack)
            runtimeError = stack.getTagCompound.hasKey(ModernBlueprint.Key) && !ModernBlueprint.isBuilt(stack)
            val cm = getConnModes(stack)
            simp.sidemask = connTypeMask(Simple, cm)
            analog.sidemask = connTypeMask(Analog, cm)
            bundled.sidemask = connTypeMask(Bundled, cm)
        } else {
            name = "ERROR!"
            runtimeError = true
            simp.sidemask = 0
            analog.sidemask = 0
            bundled.sidemask = 0
        }

        simp.wires.foreach(_.on = false)
        analog.wires.foreach(_.on = false)
    }

    override def prepare(gate:ICGatePart): Unit =
    {
        simp.sidemask = connTypeMask(Simple, gate.getLogicIC.connmodes)
        analog.sidemask = connTypeMask(Analog, gate.getLogicIC.connmodes)
        bundled.sidemask = connTypeMask(Bundled, gate.getLogicIC.connmodes)

        simp.wires(0).on = (gate.state&0x11) != 0
        simp.wires(1).on = (gate.state&0x22) != 0
        simp.wires(2).on = (gate.state&0x44) != 0
        simp.wires(3).on = (gate.state&0x88) != 0
        analog.wires.zipWithIndex.foreach(w => w._1.on = simp.wires(w._2).on)
    }

    def connTypeMask(c:Int, conns:Array[Int]) =
    {
        var m = 0
        for r <- 0 until 4 do
            if conns(r) == c then m |= 1<<r
        m
    }

    override def hasSpecials = true
    override def prepareDynamic(gate:ICGatePart, frame:Float): Unit =
    {
        name = gate.getLogicIC.name
        runtimeError = gate.getLogicIC.runtimeError
    }

    override def renderDynamic(t:Transformation, ccrs:CCRenderState): Unit =
    {
        import GL11.*
        import net.minecraft.client.renderer.GlStateManager.*

        disableLighting()
        enableBlend()
        blendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        pushMatrix()

        val s = GuiDraw.getStringWidth(name) max 93
        val f = 9/16D*1.0/s
        (new Rotation(90.0.toRadians, 1, 0, 0) `with` new Translation(8/16D*1/f, 2.26/16D, 11.25/16D*1/f) `with`
                new Scale(f, 1, f) `with` t).glApply()
        GuiDraw.drawStringC(name, 0, 0, if runtimeError then codechicken.lib.colour.EnumColour.RED.argb else codechicken.lib.colour.EnumColour.WHITE.argb, false)

        popMatrix()
        enableLighting()
        disableBlend()

        //glass
        enableBlend()
        blendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
        TextureUtils.bindBlockTexture()
        ccrs.startDrawing(0x7, DefaultVertexFormats.ITEM)
        ccrs.pullLightmap()
        housing.renderDynamic(t, ccrs)
        ccrs.draw()
        disableBlend()
    }
}
