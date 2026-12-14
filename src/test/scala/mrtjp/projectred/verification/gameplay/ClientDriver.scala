package mrtjp.projectred.verification.gameplay

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiMainMenu
import net.minecraft.util.ScreenShotHelper
import net.minecraft.world.{GameType, WorldSettings, WorldType}
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import net.minecraftforge.fml.common.gameevent.TickEvent.{ClientTickEvent, Phase}

/** Opens the scenario world from the main menu and serves screenshots. Client only. */
object ClientDriver {
    private var launched = false

    def start():Unit = MinecraftForge.EVENT_BUS.register(this)

    @SubscribeEvent def tick(event:ClientTickEvent):Unit = {
        if event.phase != Phase.END || launched then return
        val mc = Minecraft.getMinecraft
        if mc.currentScreen.isInstanceOf[GuiMainMenu] then {
            launched = true
            mc.gameSettings.pauseOnLostFocus = false
            val flat = java.lang.Boolean.getBoolean("projectred.scenario.flat")
            val settings = new WorldSettings(20261214L, GameType.CREATIVE, true, false, if flat then WorldType.FLAT else WorldType.DEFAULT)
            settings.enableCommands()
            mc.launchIntegratedServer("pr-gameplay", "ProjectRed Gameplay Scenarios", settings)
        }
    }

    def screenshot(name:String):Unit = {
        val mc = Minecraft.getMinecraft
        val file = "scenario-"+name.replaceAll("[^A-Za-z0-9._-]+", "_")+".png"
        mc.addScheduledTask(new Runnable {
            def run():Unit = ScreenShotHelper.saveScreenshot(mc.gameDir, file, mc.displayWidth, mc.displayHeight, mc.getFramebuffer)
        })
    }

    /** Runs `body` on the client thread and returns its value. */
    def call[T](body:Minecraft => T):T = {
        val mc = Minecraft.getMinecraft
        try mc.addScheduledTask(new java.util.concurrent.Callable[T] { def call():T = body(mc) }).get()
        catch { case e:java.util.concurrent.ExecutionException => throw e.getCause }
    }

    def shutdown():Unit = {
        val mc = Minecraft.getMinecraft
        mc.addScheduledTask(new Runnable { def run():Unit = mc.shutdown() })
    }
}
