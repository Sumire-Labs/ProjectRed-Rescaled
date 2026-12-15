/*
 * Copyright (c) 2015.
 * Created by MrTJP.
 * All rights reserved.
 */
package mrtjp.projectred.fabrication

import mrtjp.core.vec.Size
import net.minecraft.item.ItemStack

/**
  * Electrical interface presented by one side of a fabricated IC. Decides
  * which core plate the packaging table consumes on that side.
  */
enum ICInterfaceType:
    case NC
    case REDSTONE
    case ANALOG
    case BUNDLED

/**
  * Shared on-stack data for an IC design as it travels the production chain:
  * blueprint -> photomask set -> die -> fabricated gate.
  *
  * The high version carries this in an `ICDataComponent`. 1.12 has no data
  * components, so it stays in item NBT -- but using exactly the keys the
  * existing IC workbench and IC gate already read and write, so a design
  * produced by one is usable by the others. Serialization itself remains in
  * [[ItemICBlueprint]]; this object only adds the queries the new machines
  * need. See MIGRATION.md.
  */
object ICData:

    //region Queries

    /** True if the stack carries a design at all. */
    def hasDesign(stack:ItemStack):Boolean =
        ItemICBlueprint.hasICInside(stack)

    /** Errors reported by the last compile of this design. */
    def getErrorCount(stack:ItemStack):Int =
        val tag = stack.getTagCompound
        if tag == null then 0 else tag.getByte("log_err") & 0xFF

    /** Warnings reported by the last compile of this design. */
    def getWarningCount(stack:ItemStack):Int =
        val tag = stack.getTagCompound
        if tag == null then 0 else tag.getByte("log_warn") & 0xFF

    /** Compile snapshots with the native linker; legacy error flags may be stale or absent. */
    private case class Validation(design:net.minecraft.nbt.NBTTagCompound,payload:net.minecraft.nbt.NBTTagCompound,valid:Boolean)
    private val validations = new java.util.WeakHashMap[ItemStack,Validation]

    def canFabricate(stack:ItemStack):Boolean = validations.synchronized {
        if !hasDesign(stack) then return false
        val design = stack.getTagCompound.getCompoundTag("tilemap")
        val cached = validations.get(stack)
        val payload=stack.getTagCompound.getCompoundTag(ModernBlueprint.Key)
        if cached != null && cached.design == design && cached.payload == payload then return cached.valid
        val snapshot = design.copy()
        val valid = try {
            val width = snapshot.getByte("sw")&255
            val height = snapshot.getByte("sh")&255
            val tiles = snapshot.getTagList("tiles",10)
            if !Set(16,32,48,64).contains(width) || !Set(16,32,48,64).contains(height) ||
                tiles.tagCount > width*height then false
            else {
                val map = new ICTileMapContainer
                map.loadTiles(snapshot)
                if map.allTiles.isEmpty || map.allLayers.exists{(_,layer) =>
                    layer.tiles.size>width*height || layer.tiles.keys.exists((x,y) => x<0 || y<0 || x>=width || y>=height)
                } || map.tiles.size != tiles.tagCount then false
                else {
                    if stack.getTagCompound.hasKey(ModernBlueprint.Key) then
                        ModernBlueprint.isBuilt(stack) && ModernBlueprint.flatMap(stack) != null
                    else ModernBlueprint.compileLegacy(stack)
                }
            }
        } catch { case scala.util.control.NonFatal(_) => false }
        validations.put(stack,Validation(snapshot,stack.getTagCompound.getCompoundTag(ModernBlueprint.Key).copy(),valid))
        valid
    }

    /**
      * Design size in tiles.
      *
      * Read from the tilemap tag itself rather than the blueprint's top-level
      * `icw`/`ich`. Both hold the same value, but `ICTileMapContainer.saveTiles`
      * writes `sw`/`sh` inside the tilemap and `loadTiles` restores from them,
      * so that copy is the one that actually defines the design -- and it
      * travels with the tilemap when the design is copied between items.
      */
    def getDesignSize(stack:ItemStack):Size =
        val tag = stack.getTagCompound
        if tag == null || !tag.hasKey("tilemap") then Size.zeroSize
        else
            val tm = tag.getCompoundTag("tilemap")
            Size(tm.getByte("sw") & 0xFF, tm.getByte("sh") & 0xFF)

    /**
      * Interface type for one side, derived from the packed IO masks and
      * connection modes, the same pair [[ICGateLogic]] uses to build a gate.
      */
    def getInterfaceType(stack:ItemStack, side:Int):ICInterfaceType =
        import IIOGateTile.*

        val tag = stack.getTagCompound
        if tag == null || !tag.hasKey("masks") then ICInterfaceType.NC
        else
            val (ri, ro, bi, bo) = ICGateLogic.unpackIO(tag.getShort("masks") & 0xFFFF)
            val hasIO = ((ri | ro | bi | bo) >> side & 1) != 0
            if !hasIO then ICInterfaceType.NC
            else ICGateLogic.unpackConnModes(tag.getShort("cmode") & 0xFFFF)(side) match
                case Bundled => ICInterfaceType.BUNDLED
                case Analog  => ICInterfaceType.ANALOG
                case Simple  => ICInterfaceType.REDSTONE
                case _       => ICInterfaceType.NC

    /** All four sides, in the IC's own rotation order. */
    def getInterfaceTypes(stack:ItemStack):Seq[ICInterfaceType] =
        (0 until 4).map(getInterfaceType(stack, _))

    /** Tiles of every layer of the design, counted from the saved drawing. */
    def getTileCount(stack:ItemStack):Int =
        val tag = stack.getTagCompound
        if tag == null || !tag.hasKey("tilemap") then 0
        else
            def count(map:net.minecraft.nbt.NBTTagCompound):Int =
                val layers = map.getTagList("layers", 10)
                map.getTagList("tiles", 10).tagCount + (0 until layers.tagCount).map(i => count(layers.getCompoundTagAt(i))).sum
            count(tag.getCompoundTag("tilemap"))

    /** Per-side interface type plus input/output side masks, from the compiled target if there is one. */
    def getInterfaceSummary(stack:ItemStack):(Seq[String], Int, Int) =
        val tag = stack.getTagCompound
        val modern = if tag != null && tag.hasKey(ModernBlueprint.Key, 10) then tag.getCompoundTag(ModernBlueprint.Key) else null
        if modern != null && modern.hasKey("io_spec", 10) then
            val spec = engine.InterfaceSpec.loadFrom(modern, "io_spec")
            ((0 until 4).map(spec.getInterfaceType(_).getUnlocalName), spec.getInputMask, spec.getOutputMask)
        else if tag != null && tag.hasKey("masks") then
            val (ri, ro, bi, bo) = ICGateLogic.unpackIO(tag.getShort("masks") & 0xFFFF)
            ((0 until 4).map(r => "projectred_fabrication.interface." + getInterfaceType(stack, r).toString.toLowerCase(java.util.Locale.ROOT)),
                ri | bi, ro | bo)
        else (Seq.fill(4)(engine.ICInterfaceType.NC.getUnlocalName), 0, 0)

    /**
      * Design summary shown on every item carrying an IC, as the 1.21.1 `ICDataComponent` tooltip: name, tile count,
      * per-side IO types, IO masks, problem counts and why the design cannot be fabricated.
      */
    def addTooltip(stack:ItemStack, tooltip:java.util.List[String]):Unit =
        import net.minecraft.client.resources.I18n
        import net.minecraft.util.text.TextFormatting.*
        if !hasDesign(stack) then return
        def tr(key:String, args:AnyRef*) = I18n.format(key, args*)
        val size = getDesignSize(stack)
        tooltip.add(s"$GRAY${tr("projectred_fabrication.tooltip.name")}: ${ItemICBlueprint.getICName(stack)}")
        tooltip.add(s"$GRAY${tr("projectred_fabrication.tooltip.tile_count")}: ${getTileCount(stack)}")
        tooltip.add(s"$GRAY${tr("projectred_fabrication.tooltip.size")}: ${size.width} x ${size.height}")
        tooltip.add(s"$GRAY${tr("projectred_fabrication.tooltip.io_types")}: ")
        val (sides, inputs, outputs) = getInterfaceSummary(stack)
        for (side, key) <- Seq("top", "right", "bottom", "left").zip(sides) do
            tooltip.add(s"$GRAY  ${tr("projectred_fabrication.tooltip." + side)}: ${tr(key)}")
        tooltip.add(s"$GRAY${tr("projectred_fabrication.tooltip.input_mask")}: 0x${Integer.toHexString(inputs).toUpperCase}")
        tooltip.add(s"$GRAY${tr("projectred_fabrication.tooltip.output_mask")}: 0x${Integer.toHexString(outputs).toUpperCase}")
        val warnings = getWarningCount(stack)
        val errors = getErrorCount(stack)
        if warnings > 0 then tooltip.add(s"$YELLOW<!> $GRAY${tr("projectred_fabrication.f.unit.warnings", Int.box(warnings))}")
        if errors > 0 then tooltip.add(s"$RED<!> $GRAY${tr("projectred_fabrication.f.unit.errors", Int.box(errors))}")
        val tag = stack.getTagCompound
        if tag.hasKey(ModernBlueprint.Key, 10) then
            val modern = tag.getCompoundTag(ModernBlueprint.Key)
            val built = modern.getBoolean("is_built")
            if !built then tooltip.add(s"$RED - ${tr("projectred_fabrication.tooltip.fab_err.not_compiled")}")
            else if modern.getInteger("compile_format") != engine.PRFabricationEngine.COMPILE_FORMAT then
                tooltip.add(s"$RED - ${tr("projectred_fabrication.tooltip.fab_err.compile_format")}")
            else if errors > 0 then tooltip.add(s"$RED - ${tr("projectred_fabrication.tooltip.fab_err.generic")}")

    //endregion

    //region Mutations

    /**
      * Copies the entire design onto another stack: tilemap, name, size,
      * compile flags and the derived IO interface. After this the target is
      * self-describing and can be used by any later stage of the chain.
      */
    def copyDesign(from:ItemStack, to:ItemStack):Unit =
        ItemICBlueprint.copyIC(from, to)
        deriveInterface(to)

    /**
      * Recomputes and stores the packed IO masks and connection modes from the
      * design's own IO tiles. A no-op design (no IO tiles) yields all-zero
      * masks, which [[getInterfaceType]] reports as [[ICInterfaceType.NC]].
      */
    def deriveInterface(stack:ItemStack):Unit =
        ItemICBlueprint.saveICToGate(ItemICBlueprint.loadTileMap(stack), stack)

    /** Strips the design, leaving a blank item. */
    def clear(stack:ItemStack):Unit =
        ItemICBlueprint.removeIC(stack)

    //endregion
