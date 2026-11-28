package mrtjp.projectred.exploration

import java.util.ArrayList
import codechicken.lib.block.property.unlisted.UnlistedIntegerProperty
import net.minecraft.block.{Block, BlockBanner, BlockBasePressurePlate, BlockFenceGate, BlockHorizontal, BlockLeaves, BlockPane, BlockShulkerBox, BlockSign, BlockTripWire, BlockWall}
import net.minecraft.block.state.{BlockFaceShape, IBlockState}
import net.minecraft.init.Blocks
import net.minecraft.util.EnumFacing
import net.minecraft.util.EnumFacing.{EAST, NORTH, SOUTH, WEST}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, Vec3d}
import net.minecraft.world.{ChunkCache, IBlockAccess, World}
import net.minecraftforge.fml.common.ObfuscationReflectionHelper

import scala.jdk.CollectionConverters.*

private[projectred] enum WallSide {
    case None, Low, Tall
}

/** Derived from neighbors. The saved block metadata still stores only the stone variant. */
private[projectred] final class DecorativeWallShape private (
    val key:Int, val post:Boolean, private val arms:Vector[WallSide]
) {
    import DecorativeWallShape.*
    import WallSide.*

    def side(direction:EnumFacing):WallSide = arms(directions.indexOf(direction))

    private def boxes(postHeight:Int, lowHeight:Int, tallHeight:Int):Vector[AxisAlignedBB] =
        (if post then Vector(box(4, 4, 12, 12, postHeight)) else Vector.empty) ++
            directions.zip(arms).collect {
                case (direction, Low) => armBox(direction, 5, 11, lowHeight)
                case (direction, Tall) => armBox(direction, 5, 11, tallHeight)
            }

    val outlineBoxes:Vector[AxisAlignedBB] = boxes(16, 14, 16)
    val collisionBoxes:Vector[AxisAlignedBB] = boxes(24, 24, 24)
    val outlineBounds:AxisAlignedBB = outlineBoxes.reduceOption(_.union(_)).orNull
    val collisionBounds:AxisAlignedBB = collisionBoxes.reduceOption(_.union(_)).orNull

    // Find the exposed edges of the union so overlapping arms leave no seams.
    lazy val outlineEdges:Vector[(Vec3d, Vec3d)] = {
        val cuts = Vector(
            outlineBoxes.flatMap(b => Vector(b.minX, b.maxX)).distinct.sorted,
            outlineBoxes.flatMap(b => Vector(b.minY, b.maxY)).distinct.sorted,
            outlineBoxes.flatMap(b => Vector(b.minZ, b.maxZ)).distinct.sorted)
        val segments = cuts.map(c => c.sliding(2).map(pair => (pair.head + pair.last) / 2D).toVector)
        def occupied(cell:Array[Int]):Boolean =
            cell.indices.forall(axis => cell(axis) >= 0 && cell(axis) < segments(axis).size) &&
                outlineBoxes.exists(_.contains(new Vec3d(segments(0)(cell(0)), segments(1)(cell(1)), segments(2)(cell(2)))))
        val edges = Vector.newBuilder[(Vec3d, Vec3d)]
        for axis <- 0 until 3 do {
            val u = (axis + 1) % 3
            val v = (axis + 2) % 3
            for along <- segments(axis).indices; crossU <- cuts(u).indices; crossV <- cuts(v).indices do {
                val cell = new Array[Int](3)
                cell(axis) = along
                def touches(du:Int, dv:Int):Boolean = {
                    cell(u) = crossU + du
                    cell(v) = crossV + dv
                    occupied(cell)
                }
                val a = touches(-1, -1)
                val b = touches(-1, 0)
                val c = touches(0, -1)
                val d = touches(0, 0)
                // Odd coverage is a corner. Two diagonal cells also share an exposed edge.
                if (a ^ b ^ c ^ d) || (a && d && !b && !c) || (b && c && !a && !d) then {
                    val vertex = new Array[Double](3)
                    vertex(u) = cuts(u)(crossU)
                    vertex(v) = cuts(v)(crossV)
                    vertex(axis) = cuts(axis)(along)
                    val from = new Vec3d(vertex(0), vertex(1), vertex(2))
                    vertex(axis) = cuts(axis)(along + 1)
                    edges += ((from, new Vec3d(vertex(0), vertex(1), vertex(2))))
                }
            }
        }
        edges.result()
    }
}

private[projectred] object DecorativeWallShape {
    import WallSide.*

    val directions:Vector[EnumFacing] = Vector(NORTH, EAST, SOUTH, WEST)
    val ShapeProperty = new UnlistedIntegerProperty("wall_shape")
    private val powersOfThree = Vector(1, 3, 9, 27)

    // There are only 3^4 combinations of arms and two states for the post.
    private val shapes = Array.tabulate(162) { key =>
        new DecorativeWallShape(key, (key & 1) != 0, powersOfThree.map(p => WallSide.fromOrdinal((key / 2 / p) % 3)))
    }

    def fromKey(key:Int):DecorativeWallShape = shapes(key)

    def box(minX:Int, minZ:Int, maxX:Int, maxZ:Int, height:Int):AxisAlignedBB =
        new AxisAlignedBB(minX/16D, 0, minZ/16D, maxX/16D, height/16D, maxZ/16D)

    def armBox(direction:EnumFacing, edge:Int, end:Int, height:Int):AxisAlignedBB = direction match {
        case NORTH => box(edge, 0, 16 - edge, end, height)
        case EAST  => box(16 - end, edge, 16, 16 - edge, height)
        case SOUTH => box(edge, 16 - end, 16 - edge, 16, height)
        case WEST  => box(0, edge, end, 16 - edge, height)
        case _ => throw new IllegalArgumentException("Wall arms must be horizontal")
    }

    def at(access:IBlockAccess, pos:BlockPos):DecorativeWallShape = {
        val connections = directions.map(direction => connects(access, pos.offset(direction), direction.getOpposite))
        val north = connections(0)
        val east = connections(1)
        val south = connections(2)
        val west = connections(3)
        if !(north || east || south || west) then return shapes(1)

        val abovePos = pos.up()
        val above = access.getBlockState(abovePos)
        val aboveWall = if above.getBlock.isInstanceOf[BlockWall] then Some(at(access, abovePos)) else scala.None
        val bottomFace = aboveWall.fold(bottomCollisionFace(access, abovePos, above))(_.collisionBoxes)
        val arms = directions.zip(connections).map { (direction, connected) =>
            if !connected then None
            else if covers(bottomFace, armBox(direction, 7, 9, 16)) then Tall
            else Low
        }
        val unbalanced = north != south || east != west
        val opposingTall = arms(0) == Tall && arms(2) == Tall || arms(1) == Tall && arms(3) == Tall
        val post = aboveWall.exists(_.post) || unbalanced ||
            !opposingTall && (overridesPost(above.getBlock) || covers(bottomFace, box(7, 7, 9, 9, 16)))
        fromKey(2 * arms.zip(powersOfThree).map((side, p) => side.ordinal * p).sum + (if post then 1 else 0))
    }

    private def connects(access:IBlockAccess, neighborPos:BlockPos, side:EnumFacing):Boolean = {
        val neighbor = access.getBlockState(neighborPos)
        val block = neighbor.getBlock
        block match {
            case _:BlockWall | _:BlockPane => true
            case _:BlockFenceGate => neighbor.getValue(BlockHorizontal.FACING).getAxis != side.getAxis
            case _:BlockLeaves | _:BlockShulkerBox => false
            case _ =>
                if block == Blocks.BARRIER || block == Blocks.PUMPKIN || block == Blocks.LIT_PUMPKIN || block == Blocks.MELON_BLOCK then false
                else {
                    val face = neighbor.getBlockFaceShape(access, neighborPos, side)
                    face == BlockFaceShape.SOLID || face == BlockFaceShape.MIDDLE_POLE_THICK ||
                        block.canBeConnectedTo(access, neighborPos, side)
                }
        }
    }

    private def overridesPost(block:Block):Boolean =
        block == Blocks.TORCH || block == Blocks.REDSTONE_TORCH || block == Blocks.UNLIT_REDSTONE_TORCH ||
            block.isInstanceOf[BlockTripWire] || block.isInstanceOf[BlockSign] ||
            block.isInstanceOf[BlockBanner] || block.isInstanceOf[BlockBasePressurePlate]

    // Forge 1.12's multi-box collision API takes a World even when the state came
    // from the client chunk render cache. Pass the cache's own world and actual state.
    private lazy val chunkCacheWorld =
        ObfuscationReflectionHelper.findField(classOf[ChunkCache], "field_72815_e")

    private def bottomCollisionFace(access:IBlockAccess, pos:BlockPos, state:IBlockState):Vector[AxisAlignedBB] = {
        if state.getBlock.isAir(state, access, pos) then return Vector.empty
        val actual = state.getActualState(access, pos)
        val boxes = access match {
            case world:World => collisionBoxes(world, pos, actual)
            case cache:ChunkCache => collisionBoxes(chunkCacheWorld.get(cache).asInstanceOf[World], pos, actual)
            case _ => Option(actual.getCollisionBoundingBox(access, pos)).toVector
        }
        boxes.filter(b => b.minY <= 0 && b.maxY > 0)
    }

    private def collisionBoxes(world:World, pos:BlockPos, state:IBlockState):Vector[AxisAlignedBB] = {
        val boxes = new ArrayList[AxisAlignedBB]()
        state.addCollisionBoxToList(world, pos, new AxisAlignedBB(pos), boxes, null, true)
        boxes.asScala.iterator.map(_.offset(-pos.getX, -pos.getY, -pos.getZ)).toVector
    }

    private case class Face(minX:Double, minZ:Double, maxX:Double, maxZ:Double) {
        def subtract(b:AxisAlignedBB):Vector[Face] = {
            val x1 = math.max(minX, b.minX)
            val x2 = math.min(maxX, b.maxX)
            val z1 = math.max(minZ, b.minZ)
            val z2 = math.min(maxZ, b.maxZ)
            if x1 >= x2 || z1 >= z2 then Vector(this)
            else Vector(Face(minX, minZ, maxX, z1), Face(minX, z2, maxX, maxZ),
                Face(minX, z1, x1, z2), Face(x2, z1, maxX, z2)).filter(r => r.minX < r.maxX && r.minZ < r.maxZ)
        }
    }

    private def covers(boxes:Vector[AxisAlignedBB], test:AxisAlignedBB):Boolean =
        boxes.foldLeft(Vector(Face(test.minX, test.minZ, test.maxX, test.maxZ))) { (remaining, b) =>
            remaining.flatMap(_.subtract(b))
        }.isEmpty
}
