package mrtjp.projectred.verification

import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.exploration.{DecorativeStoneDefs, WallSide}
import net.minecraft.block.{Block, BlockFenceGate, BlockHorizontal, BlockPane, BlockSlab, BlockWall}
import net.minecraft.init.Blocks
import net.minecraft.util.EnumFacing
import net.minecraft.util.EnumFacing.{EAST, NORTH, WEST}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, Vec3d}
import net.minecraft.world.{ChunkCache, WorldServer}

object DecorativeWallChecks {
    def run(world:WorldServer):Unit = {
        val wall = ProjectRedExploration.blockDecorativeWall
        val pos = new BlockPos(32,80,16)
        try {
            for variant <- DecorativeStoneDefs.values do {
                if variant==DecorativeStoneDefs.TINBLOCK || variant==DecorativeStoneDefs.SILVERBLOCK then
                    assert(variant.hardness==3F && variant.explosion==6F,"Tin/silver parent properties differ from the native registered blocks")
                val state = wall.getStateFromMeta(variant.meta)
                world.setBlockState(pos,state,3)
                world.setBlockState(pos.east(),Blocks.COBBLESTONE_WALL.getDefaultState,3)
                assert(wall.getActualState(state,world,pos).getValue(BlockWall.EAST).booleanValue,
                    s"ProjectRed ${variant.getVariantName} wall does not join a vanilla wall")
                val neighbor = world.getBlockState(pos.east())
                assert(neighbor.getBlock.getActualState(neighbor,world,pos.east()).getValue(BlockWall.WEST).booleanValue,
                    "Vanilla wall does not join a ProjectRed wall")
                assert(wall.getMetaFromState(state) == variant.meta && wall.damageDropped(state) == variant.meta,
                    "Wall metadata/drop changed")
                val decoded = Block.getStateById(Block.getStateId(state))
                assert(decoded.getBlock == wall && wall.getMetaFromState(decoded) == variant.meta,
                    "Wall state ID lost its existing variant")
                assert(wall.getCollisionBoundingBox(state,world,pos).maxY == 1.5)
                assert(wall.getBlockHardness(state,world,pos) == variant.hardness,"Wall did not inherit its base hardness")
                assert(wall.getExplosionResistance(world,pos,null,null) == variant.explosion)
                assert(wall.getHarvestLevel(state) == variant.harvest)
                assert(wall.getSoundType(state,world,pos,null) ==
                    (if variant.meta>=DecorativeStoneDefs.RUBYBLOCK.meta then net.minecraft.block.SoundType.METAL else net.minecraft.block.SoundType.STONE))
            }
            val state = wall.getStateFromMeta(0)
            world.setBlockState(pos,state,3)
            world.setBlockState(pos.east(),Blocks.OAK_FENCE_GATE.getDefaultState
                .withProperty(BlockHorizontal.FACING,EnumFacing.NORTH),3)
            val gate = world.getBlockState(pos.east())
            assert(wall.getActualState(state,world,pos).getValue(BlockWall.EAST).booleanValue)
            assert(gate.getBlock.getActualState(gate,world,pos.east()).getValue(BlockFenceGate.IN_WALL).booleanValue,
                "Fence gate does not recognize a ProjectRed wall")
            world.setBlockState(pos.east(),gate.withProperty(BlockHorizontal.FACING,EnumFacing.EAST),3)
            assert(!wall.getActualState(state,world,pos).getValue(BlockWall.EAST).booleanValue,
                "Wall joined the broad side of a perpendicular fence gate")

            world.setBlockToAir(pos.east())
            assert(wall.shapeAt(world, pos).post && wall.shapeAt(world, pos).outlineBoxes.size == 1)
            world.setBlockState(pos.east(), Blocks.GLASS_PANE.getDefaultState, 3)
            assert(wall.shapeAt(world, pos).side(EAST) == WallSide.Low, "Wall did not join a pane")
            assert(world.getBlockState(pos.east()).getActualState(world, pos.east()).getValue(BlockPane.WEST).booleanValue,
                "Pane did not join back to the wall")
            world.setBlockState(pos.east(), Blocks.PUMPKIN.getDefaultState, 3)
            assert(wall.shapeAt(world, pos).side(EAST) == WallSide.None, "Wall attached to a pumpkin")

            world.setBlockState(pos.east(), state, 3)
            world.setBlockState(pos.west(), state, 3)
            val straight = wall.shapeAt(world, pos)
            assert(!straight.post && straight.side(EAST) == WallSide.Low && straight.side(WEST) == WallSide.Low)
            assert(straight.outlineBounds.maxY == 14/16D && straight.collisionBounds.maxY == 1.5D)
            assert(straight.collisionBounds.minZ == 5/16D && straight.collisionBounds.maxZ == 11/16D)
            assert(!straight.outlineEdges.exists { case (a,b) => a.x == b.x && a.x > 0 && a.x < 1 },
                "The selection outline drew a seam between the two low arms")
            world.setBlockState(pos.north(), state, 3)
            world.setBlockState(pos.south(), state, 3)
            assert(!wall.shapeAt(world, pos).post, "An uncapped four-way junction should have no post")
            world.setBlockToAir(pos.north())
            world.setBlockToAir(pos.south())

            val torch = Blocks.TORCH.getDefaultState
            world.setBlockState(pos.up(), torch, 3)
            assert(wall.shapeAt(world, pos).post && wall.shapeAt(world, pos).side(EAST) == WallSide.Low,
                "A torch must raise the post without raising the arms")
            val slab = Blocks.STONE_SLAB.getDefaultState
            world.setBlockState(pos.up(), slab.withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.TOP), 3)
            assert(wall.shapeAt(world, pos).key == straight.key, "A slab with a gap underneath raised the arms")

            def hitEastEnd() = state.collisionRayTrace(world, pos, new Vec3d(pos).add(.9, 2, .5), new Vec3d(pos).add(.9, .95, .5))
            assert(hitEastEnd() == null, "The low arm's collision height was used for selection")
            world.setBlockState(pos.up(), slab.withProperty(BlockSlab.HALF, BlockSlab.EnumBlockHalf.BOTTOM), 3)
            val capped = wall.shapeAt(world, pos)
            assert(!capped.post && capped.side(EAST) == WallSide.Tall && capped.side(WEST) == WallSide.Tall,
                "Opposing tall arms must suppress the post even under a full bottom face")
            assert(hitEastEnd().hitVec.y == pos.getY + 1D)
            val cache = new ChunkCache(world, pos.add(-2, -1, -2), pos.add(2, 2, 2), 1)
            assert(wall.shapeAt(cache, pos).key == capped.key, "The chunk render cache changed the wall shape")

            world.setBlockState(pos.up(), Blocks.COBBLESTONE_WALL.getDefaultState, 3)
            world.setBlockState(pos.east().up(), Blocks.STONE.getDefaultState, 3)
            val mixed = wall.shapeAt(world, pos)
            assert(mixed.post && mixed.side(EAST) == WallSide.Tall && mixed.side(WEST) == WallSide.Low,
                "Upper wall should raise the matching arm and the post independently")
            world.setBlockState(pos.west().up(), Blocks.STONE.getDefaultState, 3)
            assert(wall.shapeAt(world, pos).key == capped.key,
                "An unposted upper wall raised the lower post")
            world.setBlockState(pos.north().up(), Blocks.STONE.getDefaultState, 3)
            val stackedPost = wall.shapeAt(world, pos)
            assert(stackedPost.post && stackedPost.side(EAST) == WallSide.Tall && stackedPost.side(WEST) == WallSide.Tall,
                "The upper wall's post did not take priority over opposing tall arms")

            world.setBlockToAir(pos.up())
            world.setBlockToAir(pos.west())
            world.setBlockState(pos.north(), state, 3)
            val corner = wall.shapeAt(world, pos)
            assert(corner.post && corner.side(NORTH) == WallSide.Low && corner.side(EAST) == WallSide.Low)
            val cornerGap = new AxisAlignedBB(.82,.2,.06,.96,1.2,.2).offset(pos)
            assert(world.getCollisionBoxes(null, cornerGap).isEmpty, "The empty corner of an L-shaped wall blocked movement")
            val overArm = new AxisAlignedBB(.82,1.1,.44,.96,1.4,.56).offset(pos)
            assert(!world.getCollisionBoxes(null, overArm).isEmpty, "Low wall arm failed to block movement up to 1.5 blocks")
            val gapRay = new Vec3d(pos).add(.9, 1.2, .1)
            assert(state.collisionRayTrace(world, pos, gapRay, gapRay.subtract(0, .8, 0)) == null,
                "Raycast selected a wall through an empty corner")
            println("PROJECTRED_WALL_SHAPE_PASS: low/tall arms, torch and stacked posts, cache, collisions and raycast")
        } finally {
            for p <- Seq(pos, pos.east(), pos.west(), pos.north(), pos.south(), pos.up(),
                pos.east().up(), pos.west().up(), pos.north().up()) do
                world.setBlockToAir(p)
        }
    }
}
