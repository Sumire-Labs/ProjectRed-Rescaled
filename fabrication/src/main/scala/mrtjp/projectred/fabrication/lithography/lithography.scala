/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.fabrication.lithography

import mrtjp.core.vec.Size

/** Basic-process constants from the pinned 1.21.1 implementation. */
object Lithography:
    val TILE_LENGTH_NM = 64
    val STANDARD_DIE_TILES = 16
    val MAX_DIE_OUTPUT = 64

/**
  * Smallest feature size a lithography process can resolve. As in 1.21.1, production only uses
  * [[PROCESS_64NM]]; the finer nodes exist for the Workbench yield calculator.
  */
enum ProcessNode(val tileLen:Int):
    case PROCESS_64NM extends ProcessNode(64)
    case PROCESS_32NM extends ProcessNode(32)
    case PROCESS_16NM extends ProcessNode(16)
    case PROCESS_8NM extends ProcessNode(8)
    def getTileWidth:Int = tileLen
    def getTileHeight:Int = tileLen
    def getTileArea:Int = tileLen * tileLen
    def getDisplayName:String = s"${tileLen}nm"
/**
  * Silicon wafer grade. A rougher wafer is cheaper but carries a higher
  * defect rate. Only [[ROUGH_WAFER]] exists as an item, as in 1.21.1; the others
  * are selectable in the yield calculator.
  *
  * @param waferLen               wafer edge length in nanometers
  * @param standardDieDefectRate  defect rate of one standard die (see
  *                               [[Lithography.STANDARD_DIE_TILES]]) at the
  *                               64nm node
  */
enum WaferType(val waferLen:Int, val standardDieDefectRate:Double, val unlocalizedName:String):

    case ROUGH_WAFER extends WaferType(4096, 0.5, "roughWafer")
    case PURIFIED_WAFER extends WaferType(4096, 0.1, "purifiedWafer")
    case POLISHED_WAFER extends WaferType(4096, 0.01, "polishedWafer")

    def getWaferWidth:Int = waferLen
    def getWaferHeight:Int = waferLen
    def getWaferArea:Int = waferLen * waferLen
    def getUnlocalizedName:String = unlocalizedName

    /**
      * Defect rate per square nanometer. Back-calculated from
      * [[standardDieDefectRate]] so that a standard die comes out with exactly
      * that rate.
      */
    def getDefectRatePerUnitArea:Double =
        standardDieDefectRate / math.pow(Lithography.STANDARD_DIE_TILES * Lithography.TILE_LENGTH_NM, 2)

/** Process nodes and wafer grades a lithography pipeline accepts, as 1.21.1 `LithographyPipeline`. */
enum LithographyPipeline(processes:Seq[ProcessNode], wafers:Seq[WaferType], val unlocalizedName:String):
    case BASIC extends LithographyPipeline(Seq(ProcessNode.PROCESS_64NM), Seq(WaferType.ROUGH_WAFER), "basic")
    case ADVANCED extends LithographyPipeline(ProcessNode.values.toSeq, WaferType.values.toSeq, "advanced")
    def isProcessNodeValid(process:ProcessNode):Boolean = processes.contains(process)
    def isWaferTypeValid(wafer:WaferType):Boolean = wafers.contains(wafer)
    def getUnlocalizedName:String = unlocalizedName

/**
  * Die size, die count and yield for one design cut from one wafer.
  *
  * Immutable: the high version keeps these as mutable setters to drive its
  * GUI; the Workbench calculator builds a new one per selection instead.
  */
class YieldCalculator(val designSize:Size, val processNode:ProcessNode, val waferType:WaferType, val layers:Int = 1):

    /** Physical footprint of one die, in nanometers. */
    def getDieSize:Size =
        Size(designSize.width * processNode.getTileWidth, designSize.height * processNode.getTileHeight)

    def getWaferSize:Size =
        Size(waferType.getWaferWidth, waferType.getWaferHeight)

    /** How many dies the wafer is cut into, before any defect roll. */
    def getDieCount:Size =
        val die = getDieSize
        if die.width <= 0 || die.height <= 0 then Size.zeroSize
        else getWaferSize.divide(die.width, die.height)

    /**
      * Probability that any single die comes out defective. Grows with die
      * area, so a denser design yields fewer usable parts.
      */
    def getDefectChancePerDie:Double =
        val die = getDieSize
        die.width.toDouble * die.height * waferType.getDefectRatePerUnitArea

    /** Upstream yield estimate; large designs can produce a negative estimate. */
    def getSingleLayerYield:Double =
        1.0 - getDefectChancePerDie

    /** Yield of a design with [[layers]] layers, each exposed separately. */
    def getMultiLayerYield:Double =
        math.pow(getSingleLayerYield, layers)

    /** Total dies a run may actually output, see [[Lithography.MAX_DIE_OUTPUT]]. */
    def getCappedDieCount:Int =
        val count = getDieCount
        math.min(count.width * count.height, Lithography.MAX_DIE_OUTPUT)
