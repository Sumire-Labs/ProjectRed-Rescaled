package mrtjp.projectred.core

import java.awt.Color

/** Shared by the halo renderer and optional positional-light integrations. */
object BundledLightColour {
    private val base = Array(0xFFFFFFA0,0xC06300A0,0xB51AB5A0,0x6F84F1A0,
        0xBFBF00A0,0x6BF100A0,0xF14675A0,0x535353A0,0x939393A0,0x008787A0,
        0x5E00C0A0,0x1313C0A0,0x4F2700A0,0x088700A0,0xA20F06A0,0x1F1F1FA0)
    private val levelBrightness = Array(.9F,.8F,.8F,.9F,.8F,.9F,.9F,.5F,.6F,.8F,.8F,.8F,.5F,.7F,.8F,.4F)
    private val itemBrightness = levelBrightness.updated(0,.8F)
    private def palette(brightness:Array[Float]):Array[Int] = base.indices.map { i =>
        val rgba = base(i)
        val hsb = Color.RGBtoHSB((rgba>>>24)&255,(rgba>>>16)&255,(rgba>>>8)&255,null)
        Color.HSBtoRGB(hsb(0),hsb(1),brightness(i))<<8 | (rgba&255)
    }.toArray
    private val level = palette(levelBrightness)
    private val item = palette(itemBrightness)

    def baseColour(index:Int, inventory:Boolean = false):Int = (if inventory then item else level)(index)

    /** The pinned halo renderer composites channels in palette order at fixed alpha 0xA0. */
    def blend(signal:Array[Byte]):Int = blend(signal,false)
    def blend(signal:Array[Byte], inventory:Boolean):Int = {
        val total = signal.iterator.map(_&255).sum
        if total == 0 then return 0
        val max = maximum(signal)
        var red,green,blue = 0.0F
        for i <- 0 until 16 if signal(i) != 0 do {
            val alpha = (signal(i)&255).toFloat/total*max/255.0F
            val rgba = baseColour(i,inventory)
            red = ((rgba>>>24)&255)/255.0F*alpha + red*(1-alpha)
            green = ((rgba>>>16)&255)/255.0F*alpha + green*(1-alpha)
            blue = ((rgba>>>8)&255)/255.0F*alpha + blue*(1-alpha)
        }
        (red*255).toInt<<24 | (green*255).toInt<<16 | (blue*255).toInt<<8 | 0xA0
    }

    def maximum(signal:Array[Byte]):Int = signal.iterator.map(_&0xFF).max
}
