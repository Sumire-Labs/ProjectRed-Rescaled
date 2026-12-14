package mrtjp.projectred.verification

import net.minecraftforge.fml.common.{FMLCommonHandler, Loader, Mod}
import net.minecraftforge.fml.common.event.FMLServerStartedEvent
import java.nio.file.{Files, Path}

@Mod(modid="projectred_smoke", name="ProjectRed regression checks", version="1", dependencies="required-after:projectred-core;required-after:projectred-expansion;required-after:projectred-fabrication")
class ServerSmokeMod {
    private def legacyFixture = System.getProperty("projectred.legacy.world.fixture","world")

    @Mod.EventHandler def prepare(event:net.minecraftforge.fml.common.event.FMLPreInitializationEvent):Unit = {
        if legacyFixture == "barrel-retro-world" then LegacyBarrelRetrogenWorldChecks.enableRetrogen()
        net.minecraftforge.fml.common.registry.GameRegistry.registerTileEntity(classOf[FrameMovementChecks.Controller],
            new net.minecraft.util.ResourceLocation("projectred_smoke:movement_controller"))
        net.minecraftforge.fml.common.registry.GameRegistry.registerTileEntity(classOf[DelayedLegacyPrinter],
            new net.minecraft.util.ResourceLocation("projectred_smoke:delayed_printer"))
        net.minecraftforge.fml.common.registry.GameRegistry.registerTileEntity(classOf[DelayedLegacyFiltered],
            new net.minecraft.util.ResourceLocation("projectred_smoke:delayed_filtered"))
    }
    @Mod.EventHandler def loaded(event:net.minecraftforge.fml.common.event.FMLLoadCompleteEvent):Unit =
        if System.getProperty("projectred.scenario.result") != null then
            Class.forName("mrtjp.projectred.verification.gameplay.ClientDriver").getMethod("start").invoke(null)
        else if System.getProperty("projectred.client.result") != null then
            Class.forName("mrtjp.projectred.verification.ClientSmokeChecks").getMethod("start").invoke(null)
    @Mod.EventHandler def started(event:FMLServerStartedEvent):Unit = {
        if System.getProperty("projectred.scenario.result") != null then {
            gameplay.Runner.install(FMLCommonHandler.instance().getMinecraftServerInstance)
            return
        }
        val recipeResult = System.getProperty("projectred.external.recipe.result")
        if recipeResult != null then {
            val server = FMLCommonHandler.instance().getMinecraftServerInstance
            try {
                ExternalRecipeChecks.run(server.getWorld(0))
                Files.writeString(Path.of(recipeResult),"PASS\n")
            } finally server.initiateShutdown()
            return
        }
        val externalResult = System.getProperty("projectred.external.inventory.result")
        if externalResult != null then {
            val server = FMLCommonHandler.instance().getMinecraftServerInstance
            try {
                ExternalInventoryChecks.run(server.getWorld(0))
                Files.writeString(Path.of(externalResult),"PASS\n")
            } finally server.initiateShutdown()
            return
        }
        val legacyResult = System.getProperty("projectred.legacy.world.result")
        if legacyResult != null then {
            val server = FMLCommonHandler.instance().getMinecraftServerInstance
            try {
                val world = server.getWorld(0)
                val reloaded = java.lang.Boolean.getBoolean("projectred.legacy.world.reload")
                legacyFixture match {
                    case "world" => LegacyWorldMigrationChecks.run(world,reloaded)
                    case "routed-world" => LegacyRoutedWorldChecks.run(world,reloaded)
                    case "barrel-retro-world" => LegacyBarrelRetrogenWorldChecks.run(world,reloaded)
                    case name => throw new IllegalArgumentException(s"Unknown legacy world fixture: $name")
                }
                val report = s"PROJECTRED_LEGACY_WORLD_PASS reloaded=$reloaded\n"
                Files.writeString(Path.of(legacyResult), report)
                println(report)
            } finally server.initiateShutdown()
            return
        }
        val result = System.getProperty("projectred.smoke.result")
        if result == null then return
        val server = FMLCommonHandler.instance().getMinecraftServerInstance
        try {
            val world = server.getWorld(0)
            val checks = Seq[(String,() => Unit)](
                "RegressionChecks" -> (() => RegressionChecks.run(world)),
                "KappaAuditChecks" -> (() => KappaAuditChecks.run(world)),
                "LegacyContentMigrationChecks" -> (() => LegacyContentMigrationChecks.run(world)),
                "ICScheduleChecks" -> (() => ICScheduleChecks.run(world)),
                "ICWireNetChecks" -> (() => ICWireNetChecks.run()),
                "LargeICPacketChecks" -> (() => LargeICPacketChecks.run(world)),
                "CraftingRemainderChecks" -> (() => CraftingRemainderChecks.run(world)),
                "BundledSignalChecks" -> (() => BundledSignalChecks.run()),
                "BundledMaskChecks" -> (() => BundledMaskChecks.run(world)),
                "GateSettingChecks" -> (() => GateSettingChecks.run(world)),
                "AnalogGateTimingChecks" -> (() => AnalogGateTimingChecks.run(world)),
                "SynchronizerChecks" -> (() => SynchronizerChecks.run(world)),
                "ArrayCellPulseChecks" -> (() => ArrayCellPulseChecks.run(world)),
                "ChunkSignalChecks" -> (() => ChunkSignalChecks.run(world)),
                "SmartLampChecks" -> (() => SmartLampChecks.run(world)),
                "PowerParityChecks" -> (() => PowerParityChecks.run(world)),
                "ElectrotineGeneratorChecks" -> (() => ElectrotineGeneratorChecks.run(world)),
                "FrameMovementChecks" -> (() => FrameMovementChecks.run(world)),
                "ExpansionDeviceParityChecks" -> (() => ExpansionDeviceParityChecks.run(world)),
                "FabricationProductionChecks" -> (() => FabricationProductionChecks.run(world)),
                "PneumaticChecks" -> (() => PneumaticChecks.run(world)),
                "BackportRecipeChecks" -> (() => BackportRecipeChecks.run(world)),
                "RecipeParityChecks" -> (() => RecipeParityChecks.run(world)),
                "DecorativeWallChecks" -> (() => DecorativeWallChecks.run(world)),
                "OreDropChecks" -> (() => OreDropChecks.run(world)),
                "AutoCrafterVisualChecks" -> (() => AutoCrafterVisualChecks.run(world)),
                "WorkbenchChecks" -> (() => WorkbenchChecks.run(world)),
                "ModernEngineChecks" -> (() => ModernEngineChecks.run()),
                "ModernGateTimingChecks" -> (() => ModernGateTimingChecks.run(world)),
                "LegacyRuntimeMigrationChecks" -> (() => LegacyRuntimeMigrationChecks.run(world)),
                "WorkbenchLayerChecks" -> (() => WorkbenchLayerChecks.run(world))
            )
            // Pack runs record every failing group instead of stopping at the first one.
            if java.lang.Boolean.getBoolean("projectred.smoke.continue") then {
                val report = new StringBuilder
                for (name,check) <- checks do
                    try { check(); report.append(s"PASS $name\n") }
                    catch { case error:Throwable =>
                        val frames = error.getStackTrace.filter(_.getClassName.startsWith("mrtjp.")).take(4).mkString(" <- ")
                        report.append(s"FAIL $name: $error @ $frames\n")
                    }
                Files.writeString(Path.of(result), report.toString)
                println("PROJECTRED_SMOKE_REPORT:\n"+report)
            } else {
                checks.foreach(_._2())
                Files.writeString(Path.of(result), "PASS\n")
                println("PROJECTRED_SMOKE_PASS: all modules, persistence, authorization, ICs, gates, Smart Lamps, production and pneumatic transport")
            }
        } finally server.initiateShutdown()
    }
}
