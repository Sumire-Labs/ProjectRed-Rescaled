package mrtjp.projectred.fabrication

import codechicken.lib.render.{CCModel, CCRenderState}
import codechicken.lib.render.pipeline.ColourMultiplier
import codechicken.lib.vec.{Rotation, Transformation, Translation, Vector3}
import codechicken.lib.vec.uv.{IconTransformation, UVTransformation, UVTranslation}
import mrtjp.projectred.integration.{ComponentModel, ComponentStore, MultiComponentModel, OnOffModel, RedstoneTorchModel, SingleComponentModel, WireModel3D}
import net.minecraft.client.renderer.texture.{TextureAtlasSprite, TextureMap}
import net.minecraft.util.ResourceLocation

/** Reference components that use different assets from the 1.12 world gates. */
private[fabrication] object WorkbenchComponentModels {
    private val redstoneConnector = ComponentStore.loadCorrectedModels("io_redstone_connector")
    private val redstoneBuffer = ComponentStore.loadCorrectedModels("io_buffer")
    private val bundledBuffer = ComponentStore.loadCorrectedModels("io_bundled_buffer")
    private val potentiometer = ComponentStore.loadCorrectedModels("io_potentiometer")
    private val chip = ComponentStore.loadCorrectedModel("workbench/chip")
    private val lever = Seq("leveron", "leveroff").map(n => ComponentStore.loadCorrectedModel("workbench/" + n))

    private val torchSprites = new Array[TextureAtlasSprite](2)
    private val wireSprites = new Array[TextureAtlasSprite](3)

    private var connectorIcon:IconTransformation = scala.compiletime.uninitialized
    private var redstoneBufferIcon:IconTransformation = scala.compiletime.uninitialized
    private var bundledBufferIcon:IconTransformation = scala.compiletime.uninitialized
    private var potentiometerIcon:IconTransformation = scala.compiletime.uninitialized

    def registerIcons(atlas:TextureMap):Unit = {
        def sprite(name:String) = atlas.registerSprite(new ResourceLocation("projectred", "blocks/integration/" + name))
        def icon(name:String) = new IconTransformation(sprite(name))
        connectorIcon = icon("io_redstone_connector")
        redstoneBufferIcon = icon("io_buffer")
        bundledBufferIcon = icon("io_bundled_buffer")
        potentiometerIcon = icon("io_potentiometer")
        torchSprites(0) = sprite("workbench/redstone_torch_off")
        torchSprites(1) = sprite("workbench/redstone_torch")
        wireSprites(0) = sprite("workbench/wire_material_border")
        wireSprites(1) = sprite("surface/wirematte-OFF")
        wireSprites(2) = sprite("surface/wirematte-ON")
    }

    class Torch(x:Double, z:Double, height:Int) extends RedstoneTorchModel(x, z, height) {
        override def getIcons = torchSprites
    }

    class Lever(x:Double, z:Double) extends MultiComponentModel(lever, new Vector3(x, 2, z)) {
        override def getUVT = new IconTransformation(ComponentStore.leverIcon)
    }

    class Chip(x:Double, z:Double, yellow:Boolean = false) extends OnOffModel(chip, new Vector3(x, 0, z)) {
        override def getIcons = if yellow then ComponentStore.yellowChipIcons else ComponentStore.redChipIcons
    }

    def wires(name:String, count:Int):Seq[WireModel3D] = Seq.tabulate(count) { index =>
        new WireModel3D(ComponentStore.loadWireMask(s"$name-$index")) {
            override protected def sprites = wireSprites
        }
    }

    private def orient(model:CCModel):Array[CCModel] =
        Array.tabulate(48)(i => ComponentStore.bakeCopy(model, i))

    private val connectorOffset = new Translation(.5, 2/16D, .5)
    private val connectorWire = orient(redstoneConnector("redalloy").copy.apply(connectorOffset))

    val connector:ComponentModel =
        new SingleComponentModel(redstoneConnector("connector").copy.apply(connectorOffset)) {
            override def getUVT:UVTransformation = connectorIcon
        }

    class ConnectorWire extends ComponentModel {
        var signal = 0

        override def renderModel(t:Transformation, orientation:Int, ccrs:CCRenderState):Unit =
            connectorWire(orientation).render(ccrs, t, connectorIcon,
                ColourMultiplier.instance(ICComponentStore.signalColour(signal.toByte)))
    }

    private def colourUV(colour:Int, icon:IconTransformation):UVTransformation =
        new UVTranslation((colour % 2) * 4/32D, (colour / 2) * 4/32D).`with`(icon)

    class Buffer extends ComponentModel {
        var input = true
        private val location = new Translation(8/16D, 2/16D, 10/16D)
        private val box = orient(redstoneBuffer("box").copy.apply(location))
        private val inputArrow = orient(redstoneBuffer("arrow").copy.apply(location))
        private val outputArrow = orient(redstoneBuffer("arrow").copy.apply(Rotation.quarterRotations(2)).apply(location))

        override def renderModel(t:Transformation, orientation:Int, ccrs:CCRenderState):Unit = {
            box(orientation).render(ccrs, t, redstoneBufferIcon)
            (if input then inputArrow else outputArrow)(orientation).render(ccrs, t, redstoneBufferIcon)
        }
    }

    class BundledBuffer extends ComponentModel {
        var input = true
        var colour = 0
        private val location = new Translation(8/16D, 2/16D, 8/16D)
        private val box = orient(bundledBuffer("box").copy.apply(location))
        private val wire = orient(bundledBuffer("insulated_wire").copy.apply(location))
        private val inputArrow = orient(bundledBuffer("arrow").copy.apply(location))
        private val outputArrow = orient(bundledBuffer("arrow").copy.apply(Rotation.quarterRotations(2)).apply(location))
        private val selectors = Array.tabulate(16) { i =>
            orient(bundledBuffer("selector").copy.apply(new Translation((-3.75 + i * .5)/16D, 0, 0)).apply(location))
        }

        override def renderModel(t:Transformation, orientation:Int, ccrs:CCRenderState):Unit = {
            val uv = colourUV(colour, bundledBufferIcon)
            box(orientation).render(ccrs, t, bundledBufferIcon)
            selectors(colour)(orientation).render(ccrs, t, bundledBufferIcon)
            (if input then inputArrow else outputArrow)(orientation).render(ccrs, t, uv)
            wire(orientation).render(ccrs, t, uv)
        }
    }

    class Potentiometer extends ComponentModel {
        var signal = 0
        private val location = new Translation(4/16D, 2/16D, 10/16D)
        private val box = orient(potentiometer("box").copy.apply(location))
        private val arrows = Array.tabulate(16) { i =>
            val angle = math.toRadians(120 - i * 16)
            orient(potentiometer("pot").copy.apply(new Rotation(angle, 0, 1, 0)).apply(location))
        }

        override def renderModel(t:Transformation, orientation:Int, ccrs:CCRenderState):Unit = {
            box(orientation).render(ccrs, t, potentiometerIcon)
            arrows(signal)(orientation).render(ccrs, t, potentiometerIcon)
        }
    }
}
