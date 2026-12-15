package mrtjp.projectred.fabrication

import codechicken.lib.colour.EnumColour
import codechicken.lib.data.MCDataInput
import codechicken.lib.gui.GuiDraw
import codechicken.lib.texture.TextureUtils
import mrtjp.core.gui.*
import mrtjp.core.vec.{Point,Rect,Size}
import mrtjp.projectred.ProjectRedFabrication
import mrtjp.projectred.fabrication.engine.log.{CompileProblem,CompileProblemSeverity,ICCompilerLog}
import mrtjp.projectred.fabrication.engine.log.ICCompilerLog.CompileTreeNode
import mrtjp.projectred.fabrication.lithography.{LithographyPipeline,ProcessNode,WaferType,YieldCalculator}
import mrtjp.projectred.integration.GateDefinition
import net.minecraft.client.Minecraft
import net.minecraft.client.audio.PositionedSoundRecord
import net.minecraft.client.gui.Gui
import net.minecraft.client.renderer.{GlStateManager,RenderHelper}
import net.minecraft.client.resources.I18n
import net.minecraft.client.util.ITooltipFlag
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.SoundEvents
import net.minecraft.item.ItemStack
import net.minecraft.util.ResourceLocation
import net.minecraft.util.text.TextFormatting
import net.minecraftforge.fml.relauncher.{Side,SideOnly}
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*

/**
  * IC Workbench screen. Info, Edit and Compile tabs follow 1.21.1 `ICWorkbenchScreen`, `ICWorkbenchInfoTab` and
  * `ICWorkbenchCompileTab`; the Edit tab keeps this port's palette layout.
  */
class GuiICWorkbench(val tile:TileICWorkbench) extends NodeGui(408,222) {
    var pref:TileMapEditorNode = null
    /** Read-only 3D view of the Compile tab, with its own camera (1.21.1 compile tab `ICRenderNode`). */
    var compileView:TileMapEditorNode = null
    var toolSets = Seq.empty[ICToolsetNode]
    var activeTab = 1
    private val clip = new ClipNode
    private val compileClip = new ClipNode
    private val infoClip = new ClipNode
    private val palette = new TNode {}
    private val tabs = ArrayBuffer.empty[SideTab]
    private val nameBox = new SimpleTextboxNode
    private val interact = new MCButtonNode
    private val hints = new CheckBoxNode
    private val minus = new MCButtonNode
    private val plus = new MCButtonNode
    /** Compile tab sub-panel: 0 stack, 1 tree, 2 problems. */
    var compileSubTab = 0
    def showCompileTree:Boolean = compileSubTab == 1
    private var boardSize = Size.zeroSize
    private var compileBoardSize = Size.zeroSize
    private var pendingTip = Seq.empty[String]

    // Yield calculator selections (1.21.1 ICWorkbenchInfoTab)
    var pipeline = LithographyPipeline.BASIC
    var processNode = ProcessNode.PROCESS_64NM
    var waferType = WaferType.ROUGH_WAFER

    // Compile tree navigation (1.21.1 CompileTreeTab)
    private var treeNode:CompileTreeNode = null
    private val treeBackStack = scala.collection.mutable.Stack.empty[CompileTreeNode]
    private var treeSelected:CompileTreeNode = null
    private var stackSelected:CompileTreeNode = null

    private def bodyX = 19
    private def bodyWidth = size.width-bodyX-85
    private def sideX = bodyX+bodyWidth+1
    /** Left edge of the Compile tab's 91-pixel side column (208 in the 304-wide reference panel). */
    def compileX = bodyX+bodyWidth-96
    private def renderWidth = math.max(1,bodyWidth-107)
    private def listWidth = bodyWidth-24
    private def tr(key:String,args:AnyRef*):String = I18n.format("gui.projectred.workbench."+key,args*)
    private def ul(key:String,args:AnyRef*):String = I18n.format("projectred_fabrication."+key,args*)
    private def font = Minecraft.getMinecraft.fontRenderer
    private def text(value:String,x:Int,y:Int,width:Int,colour:Int,shadow:Boolean=false):Unit =
        GuiDraw.drawString(font.trimStringToWidth(value,math.max(1,width)),x,y,colour,shadow)
    private def log:ICCompilerLog = tile.controller.compilerLog
    private def showTip(lines:Seq[String]):Unit = if lines.nonEmpty then pendingTip = lines
    private def click():Unit = Minecraft.getMinecraft.getSoundHandler.playSound(PositionedSoundRecord.getMasterRecord(SoundEvents.UI_BUTTON_CLICK,1))

    def selectTab(index:Int):Unit = {
        activeTab = math.max(0,math.min(2,index))
        toolSets.foreach(_.closePopup())
    }
    def centerOn(point:Point,layer:Int=0):Unit = {
        selectTab(1)
        pref.focusAt(point,layer)
    }

    override def onAddedToParent_Impl():Unit = {
        clip.position = Point(bodyX+7,18)
        addChild(clip)
        pref = new TileMapEditorNode(tile.editor)
        pref.zPosition = -0.01
        pref.opPickDelegate = { op =>
            toolSets.foreach(_.pickOp(op))
            if op == null then pref.currentOp = null
        }
        clip.addChild(pref)
        addChild(compileClip)
        compileView = new TileMapEditorNode(tile.editor)
        compileView.zPosition = -0.01
        compileView.compileView = true
        compileView.overlay = () => renderCompileOverlays()
        compileView.tooltipSink = lines => showTip(lines)
        compileClip.addChild(compileView)
        addChild(infoClip)
        infoClip.addChild(new InfoList)
        palette.zPosition = 2
        addChild(palette)
        import TileEditorOpDefs.*
        def tools(title:String,operations:Seq[TileEditorOpDefs.OpDef]):Unit = {
            val group = new ICToolsetNode
            group.title = title
            group.position = Point(toolSets.size%3*23,toolSets.size/3*22)
            group.opSet = operations.map(_.getOp)
            group.opSelectDelegate = { op => pref.currentOp = op }
            group.setup()
            palette.addChild(group)
            toolSets :+= group
        }
        def range(title:String,first:TileEditorOpDefs.OpDef,last:TileEditorOpDefs.OpDef):Unit =
            tools(title,(first.getID to last.getID).map(TileEditorOpDefs(_)))
        tools(tr("erase"),Seq(Erase))
        tools(tr("inputs"),Seq(SimpleIO))
        tools(tr("wire"),Seq(AlloyWire))
        range(tr("insulated"),WhiteInsulatedWire,BlackInsulatedWire)
        range(tr("bundled"),NeutralBundledCable,BlackBundledCable)
        tools(tr("io"),Seq(BundledIO,AnalogIO))
        tools(tr("logic"),Seq(ORGate,NORGate,NOTGate,ANDGate,NANDGate,XORGate,XNORGate,BufferGate,MultiplexerGate))
        tools(tr("timing"),Seq(PulseFormerGate,RepeaterGate,TimerGate,SequencerGate,StateCellGate))
        tools(tr("latches"),Seq(SRLatchGate,ToggleLatchGate,TransparentLatchGate))
        tools(tr("bus"),Seq(BundledBusIO))
        tools(tr("other"),Seq(RandomizerGate,CounterGate,SynchronizerGate))

        for (iconV,index) <- Seq(1,16,31).zipWithIndex do {
            val tab = new SideTab(index,iconV)
            tab.zPosition = 0.1
            tabs += tab
            addChild(tab)
        }
        nameBox.size = Size(80,18)
        nameBox.text = tile.editor.name
        nameBox.textReturnDelegate = {() =>
            tile.editor.tileMapContainer.name = nameBox.text.take(64)
            tile.sendICNameToServer()
        }
        infoClip.addChild(nameBox)
        interact.size = Size(68,16)
        interact.text = tr("interact")
        interact.clickDelegate = {() => pref.currentOp = null; toolSets.foreach(_.setUnfocused())}
        addChild(interact)
        hints.state = true
        hints.clickDelegate = {() => pref.showTooltips = hints.state}
        addChild(hints)
        minus.size = Size(14,14); minus.text = "-"; minus.clickDelegate = {() => pref.decScale()}
        plus.size = Size(14,14); plus.text = "+"; plus.clickDelegate = {() => pref.incScale()}
        addChild(minus); addChild(plus)
        addChild(new CompileSide)
        for (iconU,index) <- Seq(350,365,380).zipWithIndex do {
            val tab = new SubTab(index,iconU)
            tab.zPosition = 0.1
            addChild(tab)
        }
        addChild(new NodeList(0))
        addChild(new NodeList(1))
        addChild(new ProblemList)
        val tips = new TNode {
            override def drawFront_Impl(mouse:Point,partial:Float):Unit = if pendingTip.nonEmpty then {
                val lines = pendingTip
                pendingTip = Seq.empty
                translateToScreen()
                try {
                    val p = parent.convertPointToScreen(mouse)
                    GuiDraw.drawMultiLineTip(p.x+12,p.y-12,lines.asJava)
                } finally translateFromScreen()
            }
        }
        tips.zPosition = 50
        addChild(tips)
        relayout()
    }

    private def relayout():Unit = {
        val desiredWidth = math.min(408,math.max(260,width-8))
        size = Size(desiredWidth,222)
        xSize = size.width; ySize = size.height
        guiLeft = (width-size.width)/2; guiTop = (height-size.height)/2
        position = Point(guiLeft,guiTop)
        clip.position = Point(bodyX+7,18)
        clip.size = Size(bodyWidth-14,197)
        pref.viewportSize=clip.size
        pref.position=Point.zeroPoint
        compileClip.position = Point(bodyX+7,18)
        compileClip.size = Size(renderWidth,197)
        compileView.viewportSize = compileClip.size
        compileView.position = Point.zeroPoint
        infoClip.position = Point(bodyX+6,17)
        infoClip.size = Size(listWidth,198)
        palette.position = Point(sideX+8,80)
        for group <- toolSets do group.placePopup(Point(bodyX+bodyWidth-82-palette.position.x-group.position.x,
            48-palette.position.y-group.position.y))
        interact.position = Point(sideX+8,28)
        hints.position = Point(sideX+8,164)
        minus.position = Point(sideX+8,196); plus.position = Point(sideX+62,196)
        for (tab,index) <- tabs.zipWithIndex do tab.position = Point(bodyX-19,4+index*21)
    }

    override def frameUpdate_Impl(mouse:Point,frame:Float):Unit = {
        if size.width != math.min(408,math.max(260,width-8)) then relayout()
        val active = tile.hasBP && tile.editor.nonEmpty
        clip.hidden = !active || activeTab != 1
        pref.navigationEnabled = !clip.hidden
        palette.hidden = clip.hidden
        interact.hidden = clip.hidden
        hints.hidden = clip.hidden; minus.hidden = clip.hidden; plus.hidden = clip.hidden
        compileClip.hidden = !active || activeTab != 2
        compileView.navigationEnabled = !compileClip.hidden
        infoClip.hidden = !active || activeTab != 0
        for tab <- tabs do tab.hidden = !active
        if !nameBox.focused && nameBox.text != tile.editor.name then nameBox.text = tile.editor.name
        if boardSize != tile.editor.size then {
            boardSize = tile.editor.size
            pref.resetView()
        }
        if !compileClip.hidden && compileBoardSize != tile.editor.size then {
            compileBoardSize = tile.editor.size
            compileView.resetView()
        }
        refreshTree()
    }

    private def blit(x:Int,y:Int,u:Int,v:Int,uw:Int,vh:Int,w:Int,h:Int):Unit =
        Gui.drawScaledCustomSizeModalRect(x,y,u,v,uw,vh,w,h,512,512)
    private def sprite(texture:ResourceLocation,x:Int,y:Int,u:Int,v:Int,w:Int,h:Int):Unit = {
        TextureUtils.changeTexture(texture)
        GlStateManager.color(1,1,1,1)
        Gui.drawModalRectWithCustomSizedTexture(x,y,u,v,w,h,512,512)
    }
    /** Vanilla button background in one of its three states (0 disabled, 1 normal, 2 hovered/selected). */
    private def mcButton(x:Int,y:Int,w:Int,h:Int,state:Int):Unit = {
        TextureUtils.changeTexture(GuiLib.guiTex)
        GlStateManager.color(1,1,1,1)
        val v = 46+state*20
        Gui.drawModalRectWithCustomSizedTexture(x,y,0,v,w/2,h/2,256,256)
        Gui.drawModalRectWithCustomSizedTexture(x+w/2,y,200-w+w/2,v,w-w/2,h/2,256,256)
        Gui.drawModalRectWithCustomSizedTexture(x,y+h/2,0,v+20-(h-h/2),w/2,h-h/2,256,256)
        Gui.drawModalRectWithCustomSizedTexture(x+w/2,y+h/2,200-w+w/2,v+20-(h-h/2),w-w/2,h-h/2,256,256)
    }
    private def panel(texture:ResourceLocation):Unit = {
        TextureUtils.changeTexture(texture)
        blit(bodyX,0,0,0,7,222,7,222)
        blit(bodyX+7,0,7,0,290,222,bodyWidth-14,222)
        blit(bodyX+bodyWidth-7,0,297,0,7,222,7,222)
        TextureUtils.changeTexture(GuiICWorkbench.background)
        blit(sideX,0,305,0,84,222,84,222)
    }
    /** The compile panel keeps its 97-pixel side column unscaled; only the render well stretches. */
    private def compilePanel():Unit = {
        TextureUtils.changeTexture(GuiICWorkbench.compilation)
        blit(bodyX,0,0,0,7,222,7,222)
        blit(bodyX+7,0,7,0,197,222,renderWidth,222)
        blit(bodyX+7+renderWidth,0,204,0,100,222,100,222)
        TextureUtils.changeTexture(GuiICWorkbench.background)
        blit(sideX,0,305,0,84,222,84,222)
    }
    override def drawBack_Impl(mouse:Point,frame:Float):Unit = {
        GlStateManager.color(1,1,1,1)
        val active = tile.hasBP && tile.editor.nonEmpty
        if active && activeTab == 2 then compilePanel()
        else panel(if active && activeTab == 0 then GuiICWorkbench.information else GuiICWorkbench.background)
        text(if tile.hasBP then tile.editor.name else tr("title"),bodyX+8,6,bodyWidth-16,EnumColour.GRAY.argb)
        text(tr("tools"),sideX+8,6,68,EnumColour.GRAY.argb)
        if !active then {
            TextureUtils.changeTexture(GuiICWorkbench.background)
            val x = bodyX+(bodyWidth-132)/2
            val y = 65
            blit(x,y,0,222,132,92,132,92)
            val placeText = tr("place_blueprint")
            text(placeText,x+66-math.min(120,font.getStringWidth(placeText))/2,y+6,120,EnumColour.GRAY.argb)
            RenderHelper.enableGUIStandardItemLighting()
            try {
                Minecraft.getMinecraft.getRenderItem.renderItemAndEffectIntoGUI(new ItemStack(ProjectRedFabrication.itemICBlueprint),x+58,y+24)
                Minecraft.getMinecraft.getRenderItem.renderItemAndEffectIntoGUI(new ItemStack(ProjectRedFabrication.icBlock),x+58,y+64)
            } finally RenderHelper.disableStandardItemLighting()
        }
        if !clip.hidden then {
            text(tr("layer",Int.box(pref.camera.layer)),sideX+8,53,68,EnumColour.WHITE.argb)
            text(tr("tooltips"),sideX+25,168,54,EnumColour.WHITE.argb)
            text(tr("scale"),sideX+8,182,68,EnumColour.WHITE.argb)
            text(f"${pref.scale}%.1f",sideX+28,199,31,EnumColour.WHITE.argb)
        } else if tile.hasBP then {
            text(tr("state_"+tile.controller.state),sideX+8,28,68,EnumColour.WHITE.argb)
            if !compileClip.hidden then text(tr("layer",Int.box(compileView.camera.layer)),sideX+8,53,68,EnumColour.WHITE.argb)
        }
    }

    //region Status (1.21.1 ICWorkbenchScreen EditTab/CompileTab, ICWorkbenchCompileTab.appendProblemsInfo)
    private def problemsInfo(gray:TextFormatting):Seq[String] = {
        val errors = if log.getErrorCount == 0 then s"$gray<!> ${ul("problems.no_errors")}"
            else s"${TextFormatting.RED}<!> $gray${ul("f.unit.errors",Int.box(log.getErrorCount))}"
        val warnings = if log.getWarningCount == 0 then s"$gray<!> ${ul("problems.no_warnings")}"
            else s"${TextFormatting.YELLOW}<!> $gray${ul("f.unit.warnings",Int.box(log.getWarningCount))}"
        Seq(errors,warnings)
    }
    private def isSimulating = tile.controller.state == 3
    private def isCompiling = tile.controller.state == 2
    private def compileFailed = tile.controller.state == 4
    /** Status dot texture U on the workbench sheet (435 green, 450 yellow, 465 red), or 0 for none. */
    private def tabDot(index:Int):Int = index match {
        case 1 if isSimulating => 435
        case 2 if isCompiling => 435
        case 2 if compileFailed => 465
        case 2 if tile.controller.canTriggerCompile => 450
        case _ => 0
    }
    private def tabTooltip(index:Int):Seq[String] = {
        val gray = TextFormatting.GRAY
        index match {
            case 0 => Seq(tr("info"))
            case 1 => Seq(tr("edit")) ++ (if isSimulating then Seq(s"$gray${ul("ui.sim_running")}") else Nil)
            case _ =>
                val lines = ArrayBuffer(tr("diagnostics"))
                if tile.controller.canTriggerCompile then lines += s"$gray${ul("ui.compile_ready")}"
                if isCompiling then lines += s"$gray${ul("ui.compile_progress",Int.box(log.getCompletedSteps),Int.box(log.getTotalSteps))}"
                if compileFailed then lines += s"${TextFormatting.RED}${ul("ui.compile_failed")}"
                lines ++= problemsInfo(gray)
                lines.toSeq
        }
    }
    private def drawDot(x:Int,y:Int,u:Int):Unit = if u != 0 then {
        TextureUtils.changeTexture(GuiICWorkbench.background)
        GlStateManager.color(1,1,1,1)
        Gui.drawScaledCustomSizeModalRect(x,y,u,1,14,14,7,7,512,512)
    }

    /** Left tab button (1.21.1 TabButtonNode LEFT with SimpleUVTab icon and status dot). */
    private class SideTab(index:Int,iconV:Int) extends TNode {
        override def frame = Rect(position,Size(20,20))
        override def drawBack_Impl(mouse:Point,partial:Float):Unit = {
            val inactive = if activeTab == index then 0 else 21
            sprite(GuiICWorkbench.background,position.x,position.y,482,179+inactive,20,20)
            sprite(GuiICWorkbench.background,position.x+16,position.y,503,179+inactive,6,20)
            sprite(GuiICWorkbench.background,position.x+3,position.y+3,420,iconV,14,14)
            drawDot(position.x+10,position.y+3,tabDot(index))
        }
        override def drawFront_Impl(mouse:Point,partial:Float):Unit =
            if frame.contains(mouse) && rayTest(mouse) then showTip(tabTooltip(index))
        override def mouseClicked_Impl(p:Point,button:Int,consumed:Boolean):Boolean =
            if consumed || !frame.contains(p) || !rayTest(p) then false
            else { click(); selectTab(index); true }
    }
    //endregion

    //region Info tab (1.21.1 ICWorkbenchInfoTab, PipelineDiagramNode)
    private def calculator = {
        val root = tile.editor.rootTileMapContainer
        new YieldCalculator(tile.editor.size,processNode,waferType,root.maxLayer-root.minLayer+1)
    }
    private def selectPipeline(value:LithographyPipeline):Unit = {
        pipeline = value
        if !value.isProcessNodeValid(processNode) then processNode = ProcessNode.PROCESS_64NM
        if !value.isWaferTypeValid(waferType) then waferType = WaferType.ROUGH_WAFER
    }
    private case class Selector(labels:Seq[String],enabled:Int=>Boolean,selected:Int=>Boolean,select:Int=>Unit)
    private enum InfoRow(val height:Int) {
        case Title(key:String) extends InfoRow(16)
        case Value(key:String,value:()=>String) extends InfoRow(12)
        case Name extends InfoRow(22)
        case Buttons(key:String,selector:Selector) extends InfoRow(22)
        case Diagram extends InfoRow(60)
    }
    private def diagramItems:Seq[(ItemStack,Int,Int)] = Seq(
        (new ItemStack(ProjectRedFabrication.itemICBlueprint),30,5),
        (new ItemStack(ProjectRedFabrication.fabricationMachineBlock,1,0),64,5),
        (new ItemStack(ProjectRedFabrication.itemBlankPhotomask),64,39),
        (new ItemStack(ProjectRedFabrication.itemPhotomaskSet),98,5),
        (new ItemStack(ProjectRedFabrication.fabricationMachineBlock,1,1),132,5),
        (if waferType == WaferType.ROUGH_WAFER then new ItemStack(ProjectRedFabrication.itemRoughSiliconWafer) else ItemStack.EMPTY,132,39),
        (new ItemStack(ProjectRedFabrication.itemValidDie),166,5),
        (new ItemStack(ProjectRedFabrication.fabricationMachineBlock,1,2),200,5),
        (GateDefinition.ICGate.makeStack,234,5))

    private class InfoList extends TNode {
        private var scroll = 0D
        private val bar = new ScrollBar(GuiICWorkbench.information,() => maxScroll > 0,v => scroll = v,() => scroll)
        private def listFrame = Rect(Point.zeroPoint,infoClip.size)
        override def frame = listFrame
        private def rows:Seq[InfoRow] = {
            import InfoRow.*
            val calc = calculator
            Seq(
                Title("ui.blueprint_info"),
                Name,
                Value("ui.blueprint_dim",() => ul("f.dimensions.tiles",Int.box(tile.editor.size.width),Int.box(tile.editor.size.height))),
                Value("ui.blueprint_layers",() => (tile.editor.rootTileMapContainer.maxLayer-tile.editor.rootTileMapContainer.minLayer+1).toString),
                Title("ui.yield_calculator"),
                Buttons("ui.lithography_pipeline",Selector(LithographyPipeline.values.toSeq.map(p => ul("pipeline."+p.getUnlocalizedName)),
                    _ => true,i => pipeline.ordinal == i,i => selectPipeline(LithographyPipeline.fromOrdinal(i)))),
                Buttons("ui.process_node",Selector(ProcessNode.values.toSeq.map(_.getDisplayName),
                    i => pipeline.isProcessNodeValid(ProcessNode.fromOrdinal(i)),i => processNode.ordinal == i,i => processNode = ProcessNode.fromOrdinal(i))),
                Buttons("ui.wafer_type",Selector(WaferType.values.toSeq.map(w => ul("wafer."+w.getUnlocalizedName)),
                    i => pipeline.isWaferTypeValid(WaferType.fromOrdinal(i)),i => waferType.ordinal == i,i => waferType = WaferType.fromOrdinal(i))),
                Diagram,
                Value("ui.die_size",() => ul("f.dimensions.nm",Int.box(calc.getDieSize.width),Int.box(calc.getDieSize.height))),
                Value("ui.wafer_size",() => ul("f.dimensions.nm",Int.box(waferType.getWaferWidth),Int.box(waferType.getWaferHeight))),
                Value("ui.dies_per_wafer",() => {
                    val c = calc.getDieCount
                    ul("f.dimensions.dies_total",Int.box(c.width),Int.box(c.height),Int.box(c.width*c.height))
                }),
                Value("ui.single_layer_yield",() => f"${calc.getSingleLayerYield*100}%.2f%%"),
                Value("ui.yield",() => f"${calc.getMultiLayerYield*100}%.2f%%"))
        }
        private def contentHeight = rows.map(_.height).sum
        private def maxScroll = math.max(0,contentHeight-listFrame.height)
        private def offset = (scroll*maxScroll).toInt
        /** Each row with its top in list coordinates (already scrolled). */
        private def laidOut:Seq[(InfoRow,Int)] = rows.scanLeft((null:InfoRow,-offset)){ case ((prev,y),row) =>
            (row,if prev == null then y else y+prev.height) }.tail
        private def gridCells(selector:Selector,y:Int):Seq[Rect] = {
            val n = selector.labels.size
            val w = math.min(128,listFrame.width/2-2)
            val bw = (w+2)/n-2
            (0 until n).map(i => Rect(Point(listFrame.width/2+i*(bw+2),y+2),Size(bw,18)))
        }
        override def frameUpdate_Impl(mouse:Point,partial:Float):Unit = {
            if bar.parent == null then { GuiICWorkbench.this.addChild(bar); bar.zPosition = 0.2 }
            bar.position = Point(bodyX+bodyWidth-14,17)
            bar.size = Size(8,198)
            bar.hidden = infoClip.hidden
            val nameRow = laidOut.collectFirst{ case (InfoRow.Name,y) => y }.getOrElse(0)
            nameBox.position = Point(listFrame.width/2,nameRow+2)
            nameBox.size = Size(math.min(80,listFrame.width/2-4),18)
            nameBox.hidden = nameRow < 0 || nameRow+20 > listFrame.height
        }
        override def drawBack_Impl(mouse:Point,partial:Float):Unit = {
            Gui.drawRect(0,0,listFrame.width,listFrame.height,0x7F000000)
            val half = listFrame.width/2
            for (row,y) <- laidOut if y+row.height > 0 && y < listFrame.height do row match {
                case InfoRow.Title(key) =>
                    Gui.drawRect(0,y,listFrame.width,y+1,0xFF000000)
                    val title = ul(key)
                    font.drawStringWithShadow(title,(listFrame.width-font.getStringWidth(title))/2F,y+4F,0xFFFFFFFF)
                    Gui.drawRect(0,y+15,listFrame.width,y+16,0xFF000000)
                case InfoRow.Value(key,value) =>
                    text(ul(key),5,y+2,half-10,0xFFFFFFFF,shadow = true)
                    text(value(),half+5,y+2,half-10,0xFFFFFFFF,shadow = true)
                case InfoRow.Name =>
                    text(ul("ui.blueprint_name"),5,y+7,half-10,0xFFFFFFFF,shadow = true)
                case InfoRow.Buttons(key,selector) =>
                    text(ul(key),5,y+7,half-10,0xFFFFFFFF,shadow = true)
                    for (cell,i) <- gridCells(selector,y).zipWithIndex do {
                        val enabled = selector.enabled(i)
                        val hover = enabled && cell.contains(mouse) && rayTest(mouse)
                        mcButton(cell.x,cell.y,cell.width,cell.height,if !enabled then 0 else if hover || selector.selected(i) then 2 else 1)
                        val label = font.trimStringToWidth(selector.labels(i),cell.width-2)
                        val colour = if !enabled then 0xFFA0A0A0 else if selector.selected(i) || hover then 0xFFFFFFA0 else 0xFFE0E0E0
                        font.drawStringWithShadow(label,cell.x+(cell.width-font.getStringWidth(label))/2F,cell.y+5F,colour)
                    }
                case InfoRow.Diagram =>
                    if pipeline == LithographyPipeline.BASIC then {
                        sprite(GuiICWorkbench.information,0,y+2,1,223,280,56)
                        RenderHelper.enableGUIStandardItemLighting()
                        try for (stack,x,sy) <- diagramItems if !stack.isEmpty do
                            Minecraft.getMinecraft.getRenderItem.renderItemAndEffectIntoGUI(stack,x,y+2+sy)
                        finally RenderHelper.disableStandardItemLighting()
                    }
            }
            GlStateManager.color(1,1,1,1)
        }
        override def drawFront_Impl(mouse:Point,partial:Float):Unit = if listFrame.contains(mouse) && rayTest(mouse) then {
            for case (InfoRow.Diagram,y) <- laidOut if pipeline == LithographyPipeline.BASIC do
                for (stack,x,sy) <- diagramItems if !stack.isEmpty && Rect(Point(x,y+2+sy),Size(16,16)).contains(mouse) do
                    showTip(stack.getTooltip(Minecraft.getMinecraft.player,ITooltipFlag.TooltipFlags.NORMAL).asScala.toSeq)
        }
        override def mouseClicked_Impl(p:Point,button:Int,consumed:Boolean):Boolean = {
            if consumed || button != 0 || !listFrame.contains(p) || !rayTest(p) then return false
            for (row,y) <- laidOut do row match {
                case InfoRow.Buttons(_,selector) =>
                    for (cell,i) <- gridCells(selector,y).zipWithIndex if cell.contains(p) && selector.enabled(i) do {
                        click(); selector.select(i); return true
                    }
                case _ =>
            }
            false
        }
        override def mouseScrolled_Impl(p:Point,direction:Int,consumed:Boolean):Boolean =
            if consumed || !listFrame.contains(p) || maxScroll == 0 then false
            else { scroll = math.max(0D,math.min(1D,scroll-direction*12D/maxScroll)); true }
    }
    //endregion

    //region Compile tab (1.21.1 ICWorkbenchCompileTab, CompileStackTab, CompileTreeTab, CompileProblemsTab)
    private def renderCompileOverlays():Unit = {
        // Stack: every node on the current execution path
        for node <- log.getCurrentStack.asScala; c <- node.tileCoords.asScala do
            compileView.drawCoordSelection(c,EnumColour.LIGHT_BLUE.rgba(200))
        // Tree: the selected node (or the one stepped into), its subtree fainter
        val node = if treeSelected != null then treeSelected else treeNode
        if node != null then {
            val sub = new java.util.LinkedList[mrtjp.fengine.TileCoord]
            node.children.asScala.foreach(_.getPositionsInTree(sub))
            for c <- sub.asScala do compileView.drawCoordSelection(c,EnumColour.WHITE.rgba(127))
            for c <- node.tileCoords.asScala do compileView.drawCoordSelection(c,EnumColour.WHITE.rgba())
        }
        // Problems
        for problem <- log.getProblems.asScala; c <- problem.positions().asScala do
            compileView.drawCoordSelection(c,if problem.severity == CompileProblemSeverity.ERROR then EnumColour.RED.rgba(200) else EnumColour.YELLOW.rgba(200))
    }
    private def treeList:Seq[CompileTreeNode] =
        (if treeNode == null then log.getRootNodes else treeNode.children).asScala.toSeq
    private def refreshTree():Unit = {
        if log.getCurrentStack.isEmpty then { treeNode = null; treeBackStack.clear() }
        if treeSelected != null && !treeList.exists(_ eq treeSelected) then treeSelected = null
        if stackSelected != null && !log.getCurrentStack.asScala.exists(_ eq stackSelected) then stackSelected = null
    }
    private def stepIn():Unit = if treeSelected != null && !treeSelected.children.isEmpty then {
        if treeNode != null then treeBackStack.push(treeNode)
        treeNode = treeSelected
        treeSelected = null
    }
    private def stepOut():Unit = {
        treeNode = if treeBackStack.isEmpty then null else treeBackStack.pop()
        treeSelected = null
    }
    private def compileHidden = compileClip.hidden

    /** Compile button, auto-compile box, progress bar, counts and the sub-panel background. */
    private class CompileSide extends TNode {
        private def button = Rect(Point(compileX,16),Size(18,18))
        private def checkbox = Rect(Point(compileX+24,18),Size(14,14))
        private def stepOutButton = Rect(Point(compileX+5,82),Size(16,16))
        private def stepInButton = Rect(Point(compileX+23,82),Size(16,16))
        private def stepInEnabled = treeSelected != null && !treeSelected.children.isEmpty
        /** Covers the buttons above the sub-panel's list, so they can be hit-tested. */
        override def frame = Rect(Point(compileX,16),Size(91,84))
        override def frameUpdate_Impl(mouse:Point,partial:Float):Unit = hidden = compileHidden
        override def drawBack_Impl(mouse:Point,partial:Float):Unit = {
            val x = compileX
            val c = GuiICWorkbench.compilation
            // Compile button: hammer, or a spinner while compiling
            val canCompile = tile.controller.canTriggerCompile
            mcButton(button.x,button.y,18,18,if !canCompile then 0 else if button.contains(mouse) then 2 else 1)
            if isCompiling then {
                val time = Minecraft.getMinecraft.world.getTotalWorldTime
                sprite(c,button.x+2,button.y+2,305+15*((time/2)%8).toInt,26,14,14)
            } else sprite(c,button.x+2,button.y+2,305,11,14,14)
            // Auto-compile check box
            val autoAvailable = tile.controller.autoCompileAvailable
            mcButton(checkbox.x,checkbox.y,14,14,if !autoAvailable then 0 else if checkbox.contains(mouse) then 2 else 1)
            TextureUtils.changeTexture(GuiLib.guiExtras)
            GlStateManager.color(1,1,1,1)
            Gui.drawModalRectWithCustomSizedTexture(checkbox.x,checkbox.y,if tile.controller.autoCompileEnabled then 17 else 1,134,14,14,256,256)
            // Progress
            sprite(c,x,36,304,0,91,5)
            sprite(c,x,36,304,5,log.getProgressScaled(91),5)
            val dark = TextFormatting.DARK_GRAY
            text(s"$dark${ul(if isCompiling then "ui.compile_progress" else "ui.compile_done",Int.box(log.getCompletedSteps),Int.box(log.getTotalSteps))}",x,42,91,EnumColour.GRAY.argb)
            val info = problemsInfo(dark)
            text(info(0),x,52,91,EnumColour.GRAY.argb)
            text(info(1),x,60,91,EnumColour.GRAY.argb)
            // Sub-panel
            sprite(c,x,77,compileSubTab*92,223,91,134)
            if compileSubTab == 1 then {
                mcButton(stepOutButton.x,stepOutButton.y,16,16,if treeNode == null then 0 else if stepOutButton.contains(mouse) then 2 else 1)
                sprite(c,stepOutButton.x+1,stepOutButton.y+1,335,41,14,14)
                mcButton(stepInButton.x,stepInButton.y,16,16,if !stepInEnabled then 0 else if stepInButton.contains(mouse) then 2 else 1)
                sprite(c,stepInButton.x+1,stepInButton.y+1,320,41,14,14)
                if treeNode != null then text(s"$dark${CompileTreeText.title(treeNode)}",x+6,98,79,0xFFFFFFFF)
            }
        }
        override def drawFront_Impl(mouse:Point,partial:Float):Unit = if rayTest(mouse) then {
            val gray = TextFormatting.GRAY
            if button.contains(mouse) then
                showTip(Seq(tr("compile")) ++ (if tile.controller.canTriggerCompile then Seq(s"$gray${ul("ui.compile_ready")}") else Nil))
            else if checkbox.contains(mouse) then
                showTip(Seq(ul("ui.auto_compile"),s"$gray${ul("ui.auto_compile_description")}") ++
                    (if !tile.controller.autoCompileAvailable then Seq(s"${TextFormatting.RED}<!> $gray${ul("ui.auto_compile_disabled")}") else Nil))
        }
        override def mouseClicked_Impl(p:Point,b:Int,consumed:Boolean):Boolean = {
            if consumed || b != 0 || !rayTest(p) then return false
            if button.contains(p) then {
                if tile.controller.canTriggerCompile then { click(); tile.sendCompileToServer() }
                true
            } else if checkbox.contains(p) then {
                if tile.controller.autoCompileAvailable then { click(); tile.sendAutoCompileToggle() }
                true
            } else if compileSubTab == 1 && stepOutButton.contains(p) then {
                if treeNode != null then { click(); stepOut() }
                true
            } else if compileSubTab == 1 && stepInButton.contains(p) then {
                if stepInEnabled then { click(); stepIn() }
                true
            } else false
        }
    }

    /** Bottom tab of the compile sub-panel (1.21.1 TabButtonNode BOTTOM). */
    private class SubTab(index:Int,iconU:Int) extends TNode {
        override def frame = Rect(position,Size(20,20))
        override def frameUpdate_Impl(mouse:Point,partial:Float):Unit = {
            hidden = compileHidden
            position = Point(compileX+4+index*21,210)
        }
        private def dot = if index != 2 then 0 else if log.getErrorCount > 0 then 465 else if log.getWarningCount > 0 then 450 else 0
        override def drawBack_Impl(mouse:Point,partial:Float):Unit = {
            val inactive = if compileSubTab == index then 0 else 21
            sprite(GuiICWorkbench.background,position.x,position.y,466+inactive,234,20,20)
            sprite(GuiICWorkbench.background,position.x,position.y-2,466+inactive,227,20,6)
            sprite(GuiICWorkbench.compilation,position.x+3,position.y+3,iconU,11,14,14)
            drawDot(position.x+10,position.y+3,dot)
        }
        override def drawFront_Impl(mouse:Point,partial:Float):Unit = if frame.contains(mouse) && rayTest(mouse) then {
            val name = ul(Seq("tab.stack","tab.tree","tab.problems")(index))
            showTip(if index == 2 then name +: problemsInfo(TextFormatting.GRAY) else Seq(name))
        }
        override def mouseClicked_Impl(p:Point,button:Int,consumed:Boolean):Boolean =
            if consumed || !frame.contains(p) || !rayTest(p) then false
            else { click(); compileSubTab = index; true }
    }

    /** Scrollable 12-pixel rows inside the compile sub-panel, with the 1.21.1 list item sprites. */
    private abstract class RowList(tab:Int) extends TNode {
        protected var scroll = 0D
        private val bar = new ScrollBar(GuiICWorkbench.compilation,() => maxScroll > 0,v => scroll = v,() => scroll)
        protected def count:Int
        protected def rowWidth = 68
        protected def drawRow(index:Int,x:Int,y:Int,hover:Boolean):Unit
        protected def rowTooltip(index:Int):Seq[String]
        protected def rowClicked(index:Int):Unit
        private def area = Rect(Point(compileX+6,108),Size(79,95))
        override def frame = area
        private def maxScroll = math.max(0,count*12-area.height)
        private def offset = (scroll*maxScroll).toInt
        private def rowAt(p:Point):Int = {
            if !Rect(area.origin,Size(rowWidth,area.height)).contains(p) then -1
            else { val i = (p.y-area.y+offset)/12; if i < count then i else -1 }
        }
        override def frameUpdate_Impl(mouse:Point,partial:Float):Unit = {
            hidden = compileHidden || compileSubTab != tab
            if bar.parent == null then { GuiICWorkbench.this.addChild(bar); bar.zPosition = 0.2 }
            bar.position = Point(compileX+77,108)
            bar.size = Size(8,95)
            bar.hidden = hidden
            if maxScroll == 0 then scroll = 0
        }
        override def drawBack_Impl(mouse:Point,partial:Float):Unit = {
            val root = getRoot
            val scale = new net.minecraft.client.gui.ScaledResolution(Minecraft.getMinecraft).getScaleFactor
            val abs = parent.convertPointToScreen(area.origin)
            org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_SCISSOR_BIT)
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST)
            org.lwjgl.opengl.GL11.glScissor(abs.x*scale,Minecraft.getMinecraft.displayHeight-(abs.y+area.height)*scale,area.width*scale,area.height*scale)
            try {
                val hover = rowAt(mouse)
                val first = offset/12
                for i <- first until math.min(count,first+area.height/12+2) do drawRow(i,area.x,area.y+i*12-offset,i == hover && rayTest(mouse))
            } finally org.lwjgl.opengl.GL11.glPopAttrib()
            GlStateManager.color(1,1,1,1)
        }
        protected def rowBackground(x:Int,y:Int,selected:Boolean):Unit =
            sprite(GuiICWorkbench.compilation,x,y,if selected then 81 else 1,375,rowWidth,12)
        protected def rowText(value:String,x:Int,y:Int):Unit =
            font.drawStringWithShadow(font.trimStringToWidth(value,rowWidth-3),x+2F,y+2F,0xFFFFFFFF)
        override def drawFront_Impl(mouse:Point,partial:Float):Unit = if rayTest(mouse) then {
            val i = rowAt(mouse)
            if i >= 0 then showTip(rowTooltip(i))
        }
        override def mouseClicked_Impl(p:Point,button:Int,consumed:Boolean):Boolean = {
            if consumed || button != 0 || !rayTest(p) then return false
            val i = rowAt(p)
            if i < 0 then false else { rowClicked(i); true }
        }
        override def mouseScrolled_Impl(p:Point,direction:Int,consumed:Boolean):Boolean =
            if consumed || !area.contains(p) || maxScroll == 0 then false
            else { scroll = math.max(0D,math.min(1D,scroll-direction*12D/maxScroll)); true }
    }

    /** Stack (tab 0) and Tree (tab 1) lists of compile-tree nodes. */
    private class NodeList(tab:Int) extends RowList(tab) {
        private def nodes:Seq[CompileTreeNode] = if tab == 0 then log.getCurrentStack.asScala.toSeq else treeList
        private def selected = if tab == 0 then stackSelected else treeSelected
        protected def count = nodes.size
        protected def drawRow(index:Int,x:Int,y:Int,hover:Boolean):Unit = {
            val node = nodes(index)
            rowBackground(x,y,node eq selected)
            rowText(CompileTreeText.title(node),x,y)
        }
        protected def rowTooltip(index:Int) = CompileTreeText.tooltip(nodes(index))
        protected def rowClicked(index:Int):Unit = {
            val node = nodes(index)
            if tab == 0 then stackSelected = node else treeSelected = node
        }
    }

    private case class ProblemRow(label:String,colour:Int,tooltip:Seq[String],coords:Seq[mrtjp.fengine.TileCoord])
    /** Problems (tab 2). Rows focus the compile view on the problem's tiles. */
    private class ProblemList extends RowList(2) {
        private def rows:Seq[ProblemRow] = {
            val modern = log.getProblems
            if !modern.isEmpty then modern.asScala.toSeq.map { problem =>
                val tip = new java.util.ArrayList[String]
                tip.add(problem.getName)
                problem.buildToolTip(tip)
                ProblemRow(problem.getName,0xFFFFFFFF,tip.asScala.toSeq,problem.positions().asScala.toSeq)
            } else {
                // Diagnostics of the retained legacy simulator, if a drawing still reports through it.
                val logger = tile.editor.simEngineContainer.logger
                def legacy(entries:Seq[(Seq[Point],String)],colour:Int) = entries.map((points,message) =>
                    ProblemRow(message,colour,Seq(message),points.map(p => new mrtjp.fengine.TileCoord(p.x-tile.editor.size.width/2,0,p.y-tile.editor.size.height/2))))
                legacy(logger.getErrors.toSeq,EnumColour.RED.argb) ++ legacy(logger.getWarnings.toSeq,EnumColour.YELLOW.argb) ++
                    legacy(logger.getRuntimeFlags.toSeq,EnumColour.MAGENTA.argb)
            }
        }
        private var cached = Seq.empty[ProblemRow]
        override def frameUpdate_Impl(mouse:Point,partial:Float):Unit = {
            super.frameUpdate_Impl(mouse,partial)
            if !hidden then cached = rows
        }
        override protected def rowWidth = 68
        protected def count = cached.size
        protected def drawRow(index:Int,x:Int,y:Int,hover:Boolean):Unit = {
            val row = cached(index)
            rowBackground(x,y,hover)
            font.drawStringWithShadow(font.trimStringToWidth(row.label,rowWidth-3),x+2F,y+2F,row.colour)
        }
        protected def rowTooltip(index:Int) = cached(index).tooltip
        protected def rowClicked(index:Int):Unit = compileView.focusCoords(cached(index).coords)
    }

    /** Vertical scroll bar with the 8x16 slider sprite at (305,58) of the given sheet. */
    private class ScrollBar(texture:ResourceLocation,active:()=>Boolean,set:Double=>Unit,get:()=>Double) extends TNode {
        var size = Size(8,16)
        private var dragging = false
        override def frame = Rect(position,size)
        private def track = size.height-16
        override def drawBack_Impl(mouse:Point,partial:Float):Unit =
            sprite(texture,position.x,position.y+(get()*track).toInt,305,58,8,16)
        private def jump(p:Point):Unit = set(math.max(0D,math.min(1D,(p.y-position.y-8).toDouble/math.max(1,track))))
        override def mouseClicked_Impl(p:Point,button:Int,consumed:Boolean):Boolean =
            if consumed || button != 0 || !frame.contains(p) || !active() then false
            else { dragging = true; jump(p); true }
        override def mouseDragged_Impl(p:Point,button:Int,time:Long,consumed:Boolean):Boolean =
            if !dragging then false else { jump(p); true }
        override def mouseReleased_Impl(p:Point,button:Int,consumed:Boolean):Boolean = { val was = dragging; dragging = false; was }
    }
    //endregion
}

object GuiICWorkbench extends TGuiFactory {
    val background = new ResourceLocation("projectred:textures/gui/ic_workbench.png")
    val controls = new ResourceLocation("projectred:textures/gui/ic_workbench_controls.png")
    val information = new ResourceLocation("projectred:textures/gui/ic_workbench_info.png")
    val compilation = new ResourceLocation("projectred:textures/gui/ic_workbench_compile.png")
    override def getID = FabricationProxy.icWorkbenchGui
    @SideOnly(Side.CLIENT)
    override def buildGui(player:EntityPlayer,data:MCDataInput) = player.world.getTileEntity(data.readPos()) match {
        case tile:TileICWorkbench =>
            tile.editor.readDesc(data)
            tile.editor.worldTimeOffset = player.world.getTotalWorldTime-data.readLong()
            tile.controller.readDesc(data)
            new GuiICWorkbench(tile)
        case _ => null
    }
}
