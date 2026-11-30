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
        if System.getProperty("projectred.client.result") != null then
            Class.forName("mrtjp.projectred.verification.ClientSmokeChecks").getMethod("start").invoke(null)
    @Mod.EventHandler def started(event:FMLServerStartedEvent):Unit = {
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
            RegressionChecks.run(server.getWorld(0))
            KappaAuditChecks.run(server.getWorld(0))
            LegacyContentMigrationChecks.run(server.getWorld(0))
            ICScheduleChecks.run(server.getWorld(0))
            ICWireNetChecks.run()
            LargeICPacketChecks.run(server.getWorld(0))
            CraftingRemainderChecks.run(server.getWorld(0))
            BundledSignalChecks.run()
            BundledMaskChecks.run(server.getWorld(0))
            GateSettingChecks.run(server.getWorld(0))
            AnalogGateTimingChecks.run(server.getWorld(0))
            SynchronizerChecks.run(server.getWorld(0))
            ArrayCellPulseChecks.run(server.getWorld(0))
            ChunkSignalChecks.run(server.getWorld(0))
            SmartLampChecks.run(server.getWorld(0))
            PowerParityChecks.run(server.getWorld(0))
            ElectrotineGeneratorChecks.run(server.getWorld(0))
            FrameMovementChecks.run(server.getWorld(0))
            ExpansionDeviceParityChecks.run(server.getWorld(0))
            FabricationProductionChecks.run(server.getWorld(0))
            PneumaticChecks.run(server.getWorld(0))
            BackportRecipeChecks.run(server.getWorld(0))
            RecipeParityChecks.run(server.getWorld(0))
            DecorativeWallChecks.run(server.getWorld(0))
            OreDropChecks.run(server.getWorld(0))
            AutoCrafterVisualChecks.run(server.getWorld(0))
            WorkbenchChecks.run(server.getWorld(0))
            ModernEngineChecks.run()
            ModernGateTimingChecks.run(server.getWorld(0))
            LegacyRuntimeMigrationChecks.run(server.getWorld(0))
            WorkbenchLayerChecks.run(server.getWorld(0))
            Files.writeString(Path.of(result), "PASS\n")
            println("PROJECTRED_SMOKE_PASS: all modules, persistence, authorization, ICs, gates, Smart Lamps, production and pneumatic transport")
        } finally server.initiateShutdown()
    }
}
