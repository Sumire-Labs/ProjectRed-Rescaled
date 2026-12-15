package mrtjp.projectred.fabrication

import mrtjp.fengine.api.ICStepThroughAssembler.AssemblerStepType
import mrtjp.fengine.api.ICStepThroughAssembler.AssemblerStepType.*
import mrtjp.projectred.fabrication.engine.log.ICCompilerLog.CompileTreeNode
import net.minecraft.client.resources.I18n
import net.minecraft.util.text.TextFormatting.GRAY
import scala.jdk.CollectionConverters.*

/** Compile-tree node titles and tooltips, as 1.21.1 `CompileTreeTab.getTitleForCTNNode/buildTooltipForCTNNode`. */
object CompileTreeText {
    private val prefix = "projectred_fabrication.compile.step."
    def stepKey(step:AssemblerStepType):String = prefix + (step match {
        case CHECK_OPEN_TILE_MAPS => "check_tile_maps"
        case CHECK_OPEN_FLAT_MAPS => "check_flat_maps"
        case MERGE_TILE_MAP => "merge_tile_map"
        case MERGE_FLAT_MAP => "merge_flat_map"
        case MERGE_TILE_MAP_PRE => "merge_tile_map_pre"
        case MERGE_TILE_MAP_PHASE1 => "merge_tile_map_phase1"
        case PHASE1_ALLOC => "merge_tile_map_alloc"
        case MERGE_TILE_MAP_PHASE2 => "merge_tile_map_phase2"
        case PHASE2_PATHFIND => "merge_tile_map_pathfind"
        case MERGE_TILE_MAP_PHASE3 => "merge_tile_map_phase3"
        case PHASE3_PF_MANIFEST_SEARCH => "merge_tile_map_manifest_search"
        case MERGE_TILE_MAP_PHASE4 => "merge_tile_map_phase4"
        case PHASE4_REGISTER_REMAPS => "merge_tile_map_add_remaps"
        case MERGE_TILE_MAP_PHASE5 => "merge_tile_map_phase5"
        case PHASE5_CONSUME_REMAPS => "merge_tile_map_consume_remaps"
        case MERGE_TILE_MAP_PHASE6 => "merge_tile_map_phase6"
        case PHASE6_COLLECT => "merge_tile_map_collect"
        case MERGE_TILE_MAP_POST => "merge_tile_map_post"
    })

    def title(node:CompileTreeNode):String = {
        val name = I18n.format(stepKey(node.step))
        node.step match {
            case PHASE1_ALLOC | PHASE2_PATHFIND | PHASE3_PF_MANIFEST_SEARCH | PHASE4_REGISTER_REMAPS |
                 PHASE5_CONSUME_REMAPS | PHASE6_COLLECT =>
                val pos = node.tileCoords.asScala.headOption.map(c => s"[${c.x}, ${c.y}, ${c.z}]").getOrElse("")
                name + " " + pos
            case _ => name
        }
    }

    private def unit(key:String) = I18n.format("projectred_fabrication.unit."+key)

    def tooltip(node:CompileTreeNode):Seq[String] = {
        val tip = Seq.newBuilder[String]
        tip += title(node)
        tip += s"$GRAY${I18n.format(stepKey(node.step)+".desc")}"
        def list(items:Seq[String]):Unit =
            if items.isEmpty then tip += s"$GRAY  ${unit("none")}"
            else items.grouped(4).zipWithIndex.foreach { (group, i) =>
                val last = (i+1)*4 >= items.size
                tip += s"$GRAY  " + group.mkString(", ") + (if last then "" else ",")
            }
        if !node.registerIds.isEmpty then {
            tip += s"$GRAY${unit("registers")}:"
            list(node.registerIds.asScala.toSeq.map("R"+_))
        }
        if !node.gateIds.isEmpty then {
            tip += s"$GRAY${unit("gates")}:"
            list(node.gateIds.asScala.toSeq.map("G"+_))
        }
        if !node.registerRemaps.isEmpty then {
            tip += s"$GRAY${unit("remaps")}:"
            list(node.registerRemaps.asScala.toSeq.map((k,v) => s"R$k -> R$v"))
        }
        if !node.children.isEmpty then {
            val r = node.countRegIdsInSubtree
            val g = node.countGateIdsInSubtree
            val m = node.countRemapsInSubtree
            if r > 0 then tip += s"$GRAY  $r ${unit("registers")}"
            if g > 0 then tip += s"$GRAY  $g ${unit("gates")}"
            if m > 0 then tip += s"$GRAY  $m ${unit("remaps")}"
        }
        tip.result()
    }
}
