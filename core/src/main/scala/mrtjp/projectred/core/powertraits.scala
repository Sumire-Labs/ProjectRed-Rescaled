package mrtjp.projectred.core

import mrtjp.projectred.api.IConnectable
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.world.World

import scala.collection.mutable.{Set as MSet}

/**
 * Interface for things that wish to conduct/use electricity.
 */
trait IPowerConnectable extends IConnectable
{
    /**
     * Getter for the local conductor
     * @param dir Side of the required conductor, this
     *             is only used if the tile has multiple
     *             linked conductors (such as voltage transformers).
     *             Rotation for face parts, absDir else.
     * @return The local conductor managed by this object.
     */
    def conductor(dir:Int):PowerConductor

    /**
     * This should reach out and grab a conductor from another
     * TPowerConnectable through the method above.
     * @param id Each conductor this can possibly grab should have
     *           a designated ID. This is used internally. Calling
     *           this method with the same ID should yield the
     *           same neighbor conductor.
     * @return The neighbor conductor that corresponds with the id.
     *         Can be NULL if that ID is not connected, etc.
     */
    def conductorOut(id:Int):PowerConductor

    /**
     * Reference to the world. This is used for checking world time
     * to accurately calculate/distribute current.
     * @return The world this TPowerConnectable is in. Should be not null.
     */
    def connWorld:World
}

/**
 * Object held by conducting power tiles, self managed through
 * TPowerConnectable. This model of electrical flow loosely emulates
 * phisics of real world electrical flow in a series circuit.
 * @param parent The "actual" conductor (as in, the tile).
 * @param ids The possible connections to other conductors
 *            this can make.
 */
class PowerConductor(val parent:IPowerConnectable, ids:Seq[Int])
{
    val flows = new Array[Double](ids.max+1)

    var Vloc = 0.0D //local electric potential
    var Iloc = 0.0D //local electric current

    var Vflow = 0.0D //aquired uncalculated voltage
    var Iflow = 0.0D //aquired uncalculated current

    var time = Long.MinValue
    private var legacyState:NBTTagCompound = null

    def isValid:Boolean = {
        val world = parent.connWorld
        if world == null then return false
        parent match {
            case part:codechicken.multipart.TMultiPart =>
                part.tile != null && !part.tile.isInvalid && world.isBlockLoaded(part.pos) &&
                    (world.getTileEntity(part.pos) eq part.tile) && part.tile.partList.contains(part)
            case tile:net.minecraft.tileentity.TileEntity =>
                !tile.isInvalid && world.isBlockLoaded(tile.getPos) && (world.getTileEntity(tile.getPos) eq tile)
            case _ => true
        }
    }

    def capacitance = 160.0D
    protected def legacyInverseCapacitance = 0.25D
    def resistance = 0.01D
    def scaleOfInductance = 0.07D
    def scaleOfParallelFlow = 0.5D

    /**
     * Re-calculates V and I if needed.
     * @return The electric potential, in Volts (V)
     */
    def voltage() =
    {
        val tick = parent.connWorld.getTotalWorldTime
        if tick != time then {
            time = tick
            //calculate voltage
            Iloc = Vflow * 0.05D
            Iflow = 0.0D
            Vloc += 0.05D * Vflow * (1D/capacitance)
            Vflow = 0.0D
        }
        Vloc
    }

    /**
     * @return The current(I), in Amps (A)
     */
    def current =
    {
        Vflow * 0.05D
    }

    /**
     * @return The power(P), in Watts (W)
     */
    def power = voltage()*Iloc

    def applyCurrent(I:Double): Unit =
    {
        voltage()
        Vflow += I
        Iflow += math.abs(I)
    }

    def applyPower(P:Double): Unit =
    {
        val dVSquared = math.abs(P)*0.1D*(1D/capacitance)
        if P < 0 && dVSquared >= Vloc*Vloc then return
        val current = 20.0D*math.sqrt(dVSquared)*capacitance
        applyCurrent(if P < 0 then -current else current)
    }

    def drawPower(P:Double): Unit =
    {
        applyPower(-P)
    }

    def powerTotal = 0.5D*capacitance*Vloc*Vloc

    def update(): Unit =
    {
        voltage()
        for id <- ids do surge(parent.conductorOut(id),id)

        surgeIn.clear()
    }

    def surge(cond:PowerConductor, id:Int) =
    {
        if cond == null then false
        else if cond.parent == parent then false
        else
        {
            if cond.voltage() <= voltage() then {
                val current = (voltage()-cond.voltage())/(resistance+cond.resistance)
                applyCurrent(-current)
                cond.applyCurrent(current)
            }
            true
        }
    }

    var surgeIn = MSet[PowerConductor]()
    def applySurge(from:PowerConductor, Iin:Double): Unit =
    {
        surgeIn += from
        applyCurrent(Iin)
    }

    def save(tag:NBTTagCompound): Unit =
    {
        for i <- 0 until flows.length do
            tag.setDouble("flow"+i, flows(i))

        tag.setDouble("vl", Vloc)
        tag.setDouble("il", Iloc)
        tag.setDouble("vf", Vflow)
        tag.setDouble("if", Iflow)
        tag.setInteger("tm",(time&0xFFFF).toInt)
        tag.setInteger("power_format",1)
        tag.setDouble("vCap",Vloc)
        tag.setDouble("iCap",Vflow)
        if legacyState != null then tag.setTag("legacy_power",legacyState.copy())
    }

    def load(tag:NBTTagCompound): Unit =
    {
        for i <- 0 until flows.length do
            flows(i) = tag.getDouble("flow"+i)

        if !tag.hasKey("power_format") && !tag.hasKey("vCap") then {
            legacyState = new NBTTagCompound
            for key <- Seq("vl","il","vf","if","tm") ++ flows.indices.map("flow"+_) if tag.hasKey(key) do
                legacyState.setTag(key,tag.getTag(key).copy())
        } else legacyState = if tag.hasKey("legacy_power",10) then tag.getCompoundTag("legacy_power").copy() else null
        Vloc = if tag.hasKey("vCap") then tag.getDouble("vCap") else tag.getDouble("vl")
        Iloc = tag.getDouble("il")
        // Old saves stored the reciprocal capacitance. Preserve the pending voltage
        // change as well as the settled voltage when entering the new network.
        Vflow = if tag.hasKey("iCap") then tag.getDouble("iCap")
            else tag.getDouble("vf")*legacyInverseCapacitance*capacitance
        Iflow = tag.getDouble("if")
        time = Long.MinValue
    }
}

trait TPowerDrawPoint extends PowerConductor
{
    var charge = 0
    var flow = 0

    override def capacitance = 160.0D

    def getChargeScaled(scale:Int) = math.min(scale, scale*charge/1000)
    def getFlowScaled(scale:Int) = Integer.bitCount(flow)*scale/32

    def canWork = charge > 600

    abstract override def update(): Unit =
    {
        super.update()
        charge = (voltage()*10.0D).asInstanceOf[Int]
        flow <<= 1
        if canWork then flow |= 1
    }

    abstract override def save(tag:NBTTagCompound): Unit =
    {
        super.save(tag)
        tag.setInteger("chg", charge)
        tag.setInteger("flow", flow)
    }

    abstract override def load(tag:NBTTagCompound): Unit =
    {
        super.load(tag)
        charge = tag.getInteger("chg")
        flow = tag.getInteger("flow")
    }
}

/**
 * Interfaces used by low-load power wires and machines
 */
trait ILowLoadPowerLine
trait ILowLoadMachine
