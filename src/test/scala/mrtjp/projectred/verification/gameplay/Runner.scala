package mrtjp.projectred.verification.gameplay

import java.nio.file.{Files, Path, StandardOpenOption}
import net.minecraft.entity.Entity
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.Blocks
import net.minecraft.server.MinecraftServer
import net.minecraft.util.math.BlockPos
import net.minecraft.world.{EnumDifficulty, GameType}
import net.minecraftforge.common.MinecraftForge
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent
import net.minecraftforge.fml.common.gameevent.TickEvent
import scala.jdk.CollectionConverters.*

/**
  * Runs the gameplay scenarios once a player has joined, then writes one PASS/FAIL line per
  * scenario to `-Dprojectred.scenario.result`.
  *
  * `-Dprojectred.scenario.only=a,b` and `-Dprojectred.scenario.skip=a,b` filter by name substring.
  * `<result>.progress` is appended as each scenario starts, so a crash names its scenario.
  */
object Runner {
    /** Every suite; add new scenario files here. */
    def suites:Seq[ScenarioSuite] = Seq(
        WiringScenarios, GateScenarios, LightingScenarios, TubeScenarios, FrameScenarios, ExplorationScenarios,
        DeviceScenarios, PowerScenarios, FabricationScenarios, PackScenarios, CompatScenarios, PlayScenarios
    )

    @volatile var tick = 0L
    @volatile private var server:MinecraftServer = null
    @volatile private var started = false
    private var joinedAt = -1L
    private val notes = new java.util.concurrent.ConcurrentLinkedQueue[String]()

    def resultPath:Path = Path.of(System.getProperty("projectred.scenario.result"))
    private def progressPath = Path.of(resultPath.toString+".progress")
    private def names(key:String) = Option(System.getProperty(key)).toSeq.flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty)

    def install(minecraftServer:MinecraftServer):Unit = {
        server = minecraftServer
        started = false; joinedAt = -1L
        MinecraftForge.EVENT_BUS.register(this)
    }

    @SubscribeEvent def serverTick(event:TickEvent.ServerTickEvent):Unit = {
        if event.phase != TickEvent.Phase.END || server == null then return
        tick += 1
        if started then return
        if server.getPlayerList.getPlayers.isEmpty then { joinedAt = -1L; return }
        if joinedAt < 0 then joinedAt = tick
        // Give the pack's own join handlers (starter kits, guide books, quests) time to finish.
        if tick-joinedAt >= 200 then {
            started = true
            val thread = new Thread(() => runAll(), "ProjectRed gameplay scenarios")
            thread.setDaemon(true)
            thread.start()
        }
    }

    def note(scenario:String, message:String):Unit = notes.add(s"NOTE $scenario: $message")

    private def onServer[T](body: => T):T =
        server.callFromMainThread(new java.util.concurrent.Callable[T] { def call():T = body }).get()

    private def runAll():Unit = {
        val report = new StringBuilder
        try {
            val origin = onServer(prepareWorld())
            val only = names("projectred.scenario.only"); val skip = names("projectred.scenario.skip")
            val selected = suites.flatMap(_.scenarios)
                .filter(s => only.isEmpty || only.exists(s.name.contains))
                .filterNot(s => skip.exists(s.name.contains))
            val duplicates = selected.groupBy(_.name).filter(_._2.size > 1).keys
            if duplicates.nonEmpty then report.append(s"FAIL <setup>: duplicate scenario names ${duplicates.mkString(", ")}\n")
            Files.writeString(progressPath, "")
            for scenario <- selected do if !server.isServerRunning || server.isServerStopped then report.append(s"SKIP ${scenario.name}: server stopped\n") else {
                Files.writeString(progressPath, s"START ${scenario.name}\n", StandardOpenOption.APPEND)
                report.append(runOne(scenario, origin)).append('\n')
                notes.asScala.foreach(n => report.append(n).append('\n')); notes.clear()
                Files.writeString(resultPath, report.toString+"RUNNING\n")
            }
            report.append(s"DONE ${selected.size} scenarios\n")
        } catch { case error:Throwable =>
            report.append(s"FAIL <runner>: $error @ ${error.getStackTrace.take(6).mkString(" <- ")}\n")
        }
        Files.writeString(resultPath, report.toString)
        println("PROJECTRED_SCENARIO_REPORT:\n"+report)
        if java.lang.Boolean.getBoolean("projectred.scenario.exit") then shutdownClient()
    }

    private def runOne(scenario:Scenario, origin:BlockPos):String = {
        val scene = new Scene(scenario.name, server, origin)
        @volatile var error:Throwable = null
        val worker = new Thread(() => {
            try {
                scene.sync(resetArena(origin))
                scene.creative()
                scene.clearInventory()
                scene.home()
                scenario.body(scene)
            } catch { case e:Throwable => error = e }
        }, "ProjectRed scenario "+scenario.name)
        worker.setDaemon(true)
        worker.start()
        worker.join(180000)
        val timedOut = worker.isAlive
        if timedOut then worker.interrupt()
        val problems = scene.failures.toVector ++ (error match {
            case null => Nil
            case _ if timedOut => Nil
            case e:ScenarioFailure => Seq(e.getMessage)
            case e => Seq(s"$e @ ${e.getStackTrace.filter(f => f.getClassName.startsWith("mrtjp.") || f.getClassName.startsWith("codechicken.")).take(6).mkString(" <- ")}")
        }) ++ (if timedOut then Seq("scenario did not finish within 180 s") else Nil)
        try { onServer { if server.getPlayerList.getPlayers.size > 0 then scene.player.closeScreen() } } catch { case _:Throwable => }
        if problems.isEmpty then s"PASS ${scenario.name}"
        else {
            screenshot("FAIL-"+scenario.name)
            Thread.sleep(400)
            s"FAIL ${scenario.name}: ${problems.mkString(" | ")}"
        }
    }

    /** Peaceful, static daylight and a floating stone arena well above the terrain. */
    private def prepareWorld():BlockPos = {
        val world = server.getWorld(0)
        server.setDifficultyForAllWorlds(EnumDifficulty.PEACEFUL)
        val rules = world.getGameRules
        for (rule, value) <- Seq("doMobSpawning" -> "false", "doDaylightCycle" -> "false", "doWeatherCycle" -> "false",
            "randomTickSpeed" -> "3", "keepInventory" -> "true", "doFireTick" -> "true") do rules.setOrCreateGameRule(rule, value)
        world.setWorldTime(6000)
        world.getWorldInfo.setRaining(false); world.getWorldInfo.setThundering(false)
        val spawn = world.getSpawnPoint
        val origin = new BlockPos(spawn.getX, 200, spawn.getZ)
        // A glass stand outside the wiped volume keeps the survival-mode player from falling.
        for dx <- -1 to 1; dz <- -1 to 1 do
            world.setBlockState(origin.add(dx, 3, -Arena.Radius-4+dz), Blocks.GLASS.getDefaultState, 2)
        resetArena(origin)
        val player = server.getPlayerList.getPlayers.get(0)
        player.setGameType(GameType.CREATIVE)
        player.connection.setPlayerLocation(origin.getX+.5, origin.getY+4, origin.getZ-Arena.Radius-3.5, 0, 25)
        origin
    }

    /** Wipes everything a scenario left behind and restores the floor. */
    def resetArena(origin:BlockPos):Unit = {
        val world = server.getWorld(0)
        val r = Arena.Radius
        for e <- world.getEntitiesWithinAABB(classOf[Entity], Arena.bounds(origin).grow(6, 40, 6)).asScala.toVector if !e.isInstanceOf[EntityPlayer] do e.setDead()
        // Top-down, so supported blocks go before their support and drop nothing new afterwards.
        for y <- Arena.Height to 0 by -1; x <- -r to r; z <- -r to r do {
            val pos = origin.add(x, y, z)
            if !world.isAirBlock(pos) then { world.removeTileEntity(pos); world.setBlockState(pos, Blocks.AIR.getDefaultState, 2) }
        }
        val floor = Blocks.STONE.getDefaultState
        for x <- -r to r; z <- -r to r do {
            val pos = origin.add(x, -1, z)
            if world.getBlockState(pos) != floor then { world.removeTileEntity(pos); world.setBlockState(pos, floor, 2) }
        }
        for e <- world.getEntitiesWithinAABB(classOf[Entity], Arena.bounds(origin).grow(6, 40, 6)).asScala.toVector if !e.isInstanceOf[EntityPlayer] do e.setDead()
    }

    // Client access stays reflective so this object also loads on a dedicated server.
    def screenshot(name:String):Unit =
        try Class.forName("mrtjp.projectred.verification.gameplay.ClientDriver").getMethod("screenshot", classOf[String]).invoke(null, name)
        catch { case _:Throwable => }
    private def shutdownClient():Unit =
        try Class.forName("mrtjp.projectred.verification.gameplay.ClientDriver").getMethod("shutdown").invoke(null)
        catch { case _:Throwable => server.initiateShutdown() }
}
