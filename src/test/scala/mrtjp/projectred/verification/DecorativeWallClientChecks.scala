package mrtjp.projectred.verification

import java.util.concurrent.atomic.AtomicReference
import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.exploration.{DecorativeStoneDefs, WallSide}
import net.minecraft.block.{BlockFenceGate,BlockHorizontal,BlockWall}
import net.minecraft.client.Minecraft
import net.minecraft.init.Blocks
import net.minecraft.util.{EnumFacing,ScreenShotHelper}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, Vec3d}

import scala.jdk.CollectionConverters.*

object DecorativeWallClientChecks {
    private val origin = new AtomicReference[BlockPos]()
    private var action:java.util.concurrent.Future[?] = null
    private var ticks = 0
    private var phase = 0
    def start():Unit = {
        val mc = Minecraft.getMinecraft
        val server = mc.getIntegratedServer
        val id = mc.player.getUniqueID
        action = server.addScheduledTask(new Runnable {
            def run():Unit = {
                val player = server.getPlayerList.getPlayerByUUID(id)
                val world = player.getServerWorld
                val start = player.getPosition.add(-5,0,7)
                for (variant,i) <- DecorativeStoneDefs.values.zipWithIndex do {
                    val pos = start.add(i%3*4,0,i/3*3)
                    world.setBlockState(pos,Blocks.COBBLESTONE_WALL.getStateFromMeta(i%2),3)
                    world.setBlockState(pos.east(),ProjectRedExploration.blockDecorativeWall.getStateFromMeta(variant.meta),3)
                    world.setBlockState(pos.add(2,0,0),Blocks.OAK_FENCE_GATE.getDefaultState
                        .withProperty(BlockHorizontal.FACING,EnumFacing.NORTH),3)
                }
                player.connection.setPlayerLocation(start.getX+5.5,start.getY+2,start.getZ-8.5,0,15)
                origin.set(start)
            }
        })
    }
    def tick():Boolean = {
        ticks += 1
        assert(ticks < 200,s"Decorative walls did not synchronize to the client at phase $phase")
        if !action.isDone then return false
        action.get()
        val mc = Minecraft.getMinecraft
        val start = origin.get()
        val wall = ProjectRedExploration.blockDecorativeWall
        val sample = start.add(4,0,-3)
        def onServer(task:net.minecraft.entity.player.EntityPlayerMP=>Unit):Unit = {
            val server = mc.getIntegratedServer
            val id = mc.player.getUniqueID
            action = server.addScheduledTask(new Runnable {
                def run():Unit = task(server.getPlayerList.getPlayerByUUID(id))
            })
            ticks = 0
        }
        def topHeights(pos:BlockPos):Set[Float] = {
            val state = mc.world.getBlockState(pos)
            val actual = state.getActualState(mc.world, pos)
            val extended = actual.getBlock.getExtendedState(actual, mc.world, pos)
            // The world renderer looks up the actual state before requesting extended data.
            val models = mc.getBlockRendererDispatcher.getBlockModelShapes
            val model = models.getModelForState(actual)
            assert(model != models.getModelManager.getMissingModel, s"Missing decorative wall model for $actual")
            val quads = (Vector(null) ++ EnumFacing.VALUES).iterator.flatMap(face => model.getQuads(extended, face, 0L).asScala).toVector
            val texture = "projectred:blocks/world/" + DecorativeStoneDefs(wall.getMetaFromState(state)).getVariantName
            assert(quads.nonEmpty && quads.forall(_.getSprite.getIconName == texture), "A wall used the wrong atlas sprite")
            quads.iterator.filter(_.getFace == EnumFacing.UP)
                .map(quad => java.lang.Float.intBitsToFloat(quad.getVertexData()(1))).toSet
        }
        if phase == 1 then {
            if Seq(sample, sample.east(), sample.west()).exists(mc.world.getBlockState(_).getBlock != wall) || ticks < 12 then return false
            val straight = wall.shapeAt(mc.world, sample)
            assert(!straight.post && straight.side(EnumFacing.EAST) == WallSide.Low)
            assert(topHeights(sample) == Set(14/16F), s"Low wall top faces were baked at ${topHeights(sample)}")
            val gap = new Vec3d(sample).add(.9, 2, .1)
            val hit = mc.world.rayTraceBlocks(gap, gap.subtract(0, 1.7, 0))
            assert(hit == null || hit.getBlockPos != sample, "Client selected a low arm through its empty edge")
            ScreenShotHelper.saveScreenshot(mc.gameDir,"projectred-wall-low.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
            onServer { player =>
                val world = player.getServerWorld
                world.setBlockState(sample.up(), wall.getStateFromMeta(DecorativeStoneDefs.BASALT.meta), 3)
                world.setBlockState(sample.east().up(), Blocks.STONE.getDefaultState, 3)
            }
            phase = 2
            return false
        }
        if phase == 2 then {
            if mc.world.getBlockState(sample.up()).getBlock != wall ||
                mc.world.getBlockState(sample.east().up()).getBlock != Blocks.STONE || ticks < 12 then return false
            val mixed = wall.shapeAt(mc.world, sample)
            assert(mixed.post && mixed.side(EnumFacing.EAST) == WallSide.Tall && mixed.side(EnumFacing.WEST) == WallSide.Low)
            assert(topHeights(sample) == Set(14/16F, 1F), s"Mixed wall top faces were baked at ${topHeights(sample)}")
            val entityBox = new AxisAlignedBB(.8,1.1,.45,.95,1.4,.55).offset(sample)
            assert(!mc.world.getCollisionBoxes(mc.player, entityBox).isEmpty, "Wall arm collision stopped below 1.5 blocks")
            ScreenShotHelper.saveScreenshot(mc.gameDir,"projectred-wall-tall-and-post.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
            println(s"PROJECTRED_WALL_CLIENT_PASS: ${DecorativeStoneDefs.values.size} variants, mixed arm heights, post, mesh, collisions and vanilla joins")
            return true
        }
        val ready = DecorativeStoneDefs.values.zipWithIndex.forall { (variant,i) =>
            val pos = start.add(i%3*4,0,i/3*3)
            val state = mc.world.getBlockState(pos.east())
            val gate = mc.world.getBlockState(pos.add(2,0,0))
            mc.world.getBlockState(pos).getBlock == Blocks.COBBLESTONE_WALL &&
                state.getBlock == wall && wall.getMetaFromState(state) == variant.meta &&
                gate.getBlock == Blocks.OAK_FENCE_GATE && gate.getValue(BlockHorizontal.FACING) == EnumFacing.NORTH
        }
        if !ready then return false
        for (variant,i) <- DecorativeStoneDefs.values.zipWithIndex do {
            val pos = start.add(i%3*4,0,i/3*3)
            val state = mc.world.getBlockState(pos.east())
            val actual = state.getActualState(mc.world,pos.east())
            assert(actual.getValue(BlockWall.WEST).booleanValue && actual.getValue(BlockWall.EAST).booleanValue)
            assert(wall.getMetaFromState(state) == variant.meta)
            val gatePos = pos.add(2,0,0)
            val gate = mc.world.getBlockState(gatePos)
            assert(gate.getActualState(mc.world,gatePos).getValue(BlockFenceGate.IN_WALL).booleanValue)
        }
        if ticks < 30 then return false
        ScreenShotHelper.saveScreenshot(mc.gameDir,"projectred-wall-connections.png",mc.displayWidth,mc.displayHeight,mc.getFramebuffer)
        onServer { player =>
            val world = player.getServerWorld
            val marble = wall.getStateFromMeta(DecorativeStoneDefs.MARBLE.meta)
            world.setBlockToAir(sample.up())
            world.setBlockToAir(sample.east().up())
            for pos <- Seq(sample, sample.east(), sample.west()) do world.setBlockState(pos, marble, 3)
            player.connection.setPlayerLocation(sample.getX+1.9,sample.getY+1.3,sample.getZ-3.8,20,28)
        }
        phase = 1
        false
    }
}
