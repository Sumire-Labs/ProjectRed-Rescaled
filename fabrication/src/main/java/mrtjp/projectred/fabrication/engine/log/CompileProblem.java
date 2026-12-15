// Ported from ProjectRed 1.21.1 e631f983. Client rendering is adapted separately.
package mrtjp.projectred.fabrication.engine.log;
import mrtjp.projectred.fabrication.engine.*;
import static mrtjp.projectred.fabrication.engine.EngineData.*;

import codechicken.lib.data.MCDataInput;
import codechicken.lib.data.MCDataOutput;
import codechicken.lib.render.CCRenderState;
import codechicken.lib.vec.Vector3;
import mrtjp.fengine.TileCoord;
import mrtjp.projectred.fabrication.engine.zones.ZoneText;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.text.TextFormatting;

import java.util.List;

public abstract class CompileProblem {
    public java.util.List<mrtjp.fengine.TileCoord> positions() {
        if(this instanceof SimpleLocatableProblem problem)return java.util.List.of(problem.coord);
        if(this instanceof MultiPositionProblem problem)return java.util.List.copyOf(problem.coordList);
        if(this instanceof MultipleDriversError problem)return java.util.List.of(problem.coord);
        return java.util.List.of();
    }

    /** Lang key prefix of this problem, as {@code ZoneLabels.UL_*_TITLE / UL_*_DESC}. */
    protected String unlocalPrefix() {
        return "projectred_fabrication.problems." + type.name().toLowerCase(java.util.Locale.ROOT);
    }

    /** Translated title; matches the reference {@code getName()}. */
    public String getName() {
        return ZoneText.translatable(unlocalPrefix() + ".title").getString();
    }

    public String displayTitle() {
        return getName();
    }

    /** Problem description lines, as the reference {@code buildToolTip(List)}. Lines carry formatting codes. */
    public void buildToolTip(List<String> tooltip) {
        tooltip.add(TextFormatting.GRAY + ZoneText.translatable(unlocalPrefix() + ".desc").getString());
    }

    /** Adds the description when the hovered tile is one of this problem's positions. */
    public void buildToolTip(List<String> tooltip, TileCoord hoverPosition) {
        if (positions().contains(hoverPosition)) {
            buildToolTip(tooltip);
        }
    }

    public final CompileProblemType type;
    public final CompileProblemSeverity severity;

    public CompileProblem(CompileProblemType type, CompileProblemSeverity severity) {
        this.type = type;
        this.severity = severity;
    }

    public abstract void save(NBTTagCompound tag);

    public abstract void load(NBTTagCompound tag);

    public abstract void writeDesc(MCDataOutput out);

    public abstract void readDesc(MCDataInput in);

}
