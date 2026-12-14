package mrtjp.projectred.exploration

import java.util
import java.util.Random

import codechicken.lib.block.property.PropertyString
import codechicken.lib.data.{MCDataInput, MCDataOutput}
import codechicken.lib.model.bakery.{IBakeryProvider, ModelBakery}
import codechicken.lib.vec.{Cuboid6, Vector3}
import mrtjp.core.block.*
import mrtjp.core.math.MathLib
import mrtjp.core.world.WorldLib
import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.exploration.BlockProperties.*
import net.minecraft.block.material.Material
import net.minecraft.block.state.{BlockStateContainer, IBlockState}
import net.minecraft.block.{Block, BlockFenceGate, BlockPane, BlockWall, SoundType}
import net.minecraft.client.particle.ParticleManager
import net.minecraft.creativetab.CreativeTabs
import net.minecraft.entity.Entity
import net.minecraft.init.Blocks
import net.minecraft.item.{Item, ItemBlock, ItemStack}
import net.minecraft.nbt.NBTTagCompound
import net.minecraft.util.{EnumFacing, NonNullList}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, RayTraceResult, Vec3d}
import net.minecraft.world.{Explosion, IBlockAccess, World}
import net.minecraftforge.common.EnumPlantType
import net.minecraftforge.common.property.{ExtendedBlockState, IExtendedBlockState, IUnlistedProperty}
import net.minecraftforge.fml.common.registry.GameRegistry
import net.minecraftforge.fml.relauncher.{Side, SideOnly}

import scala.collection.mutable.ListBuffer

class BlockOre extends BlockCore(Material.ROCK) with TSimplePropertyString
{
    setHardness(3.0F)
    setResistance(5.0F)
    setCreativeTab(ProjectRedExploration.tabExploration)

    // Forge callers and other mods use either getDrops variant; both must agree.
    override def getDrops(drops:net.minecraft.util.NonNullList[ItemStack], world:IBlockAccess, pos:BlockPos, state:IBlockState, fortune:Int):Unit =
        drops.addAll(getDrops(world, pos, state, fortune))

    override def getDrops(world:IBlockAccess, pos:BlockPos, state:IBlockState, fortune:Int):util.List[ItemStack] =
    {
        val meta = state.getBlock.getMetaFromState(state)
        if OreDefs.isDefinedAt(meta) then
        {
            val rand = world match {
                case w:World => w.rand
                case _ => Block.RANDOM
            }
            val odef = OreDefs(meta)
            import odef.*
            var count = if min==max then min else min+rand.nextInt(max-min+1)
            if hasDrop && fortune>0 then count *= math.max(0,rand.nextInt(fortune+2)-1)+1

            val array = new util.ArrayList[ItemStack]()
            if hasDrop then array.add(makeDropStack(count))
            else array.add(makeStack(count))
            array
        }
        else new util.ArrayList[ItemStack]()
    }

    override def getExpDrop(state:IBlockState, world:IBlockAccess, pos:BlockPos, fortune:Int) =
    {
        val meta = state.getBlock.getMetaFromState(state)
        if OreDefs.isDefinedAt(meta) then
        {
            val odef = OreDefs(meta)
            MathLib.randomFromIntRange(odef.minXP to odef.maxXP)
        }
        else 0
    }

    override def damageDropped(state:IBlockState) = state.getBlock.getMetaFromState(state)

    override def getSubBlocks(tab:CreativeTabs, list:NonNullList[ItemStack]): Unit =
    {
        for o <- OreDefs.values do
            list.add(o.makeStack)
    }


    override def createBlockState(): BlockStateContainer = {
        new BlockStateContainer(this, getTypeProperty)
    }

    override def getTypeProperty: PropertyString = ORE_TYPES
}

object OreDefs extends BlockDefinition
{
    override type EnumVal = OreVal
    override def getBlock = ProjectRedExploration.blockOres

    val ORERUBY = new OreVal("ruby_ore", 2, (() => PartDefs.RUBY.makeStack), 1, 2, 2, 7)
    val ORESAPPHIRE = new OreVal("sapphire_ore", 2, (() => PartDefs.SAPPHIRE.makeStack), 1, 2, 2, 7)
    val OREPERIDOT = new OreVal("peridot_ore", 2, (() => PartDefs.PERIDOT.makeStack), 1, 2, 2, 7)

    val ORECOPPER = new OreVal("copper_ore", 1, null, 1, 1, 0, 0)
    val ORETIN = new OreVal("tin_ore", 1, (() => new ItemStack(ProjectRedExploration.itemRawTin)), 1, 1, 0, 0)
    val ORESILVER = new OreVal("silver_ore", 2, (() => new ItemStack(ProjectRedExploration.itemRawSilver)), 1, 1, 0, 0)
    val OREELECTROTINE = new OreVal("electrotine_ore", 2, (() => PartDefs.ELECTROTINE.makeStack), 1, 8, 1, 5)

    class OreVal(variantName:String, val harvest:Int, val dropFactory:()=>ItemStack, val min:Int, val max:Int, val minXP:Int, val maxXP:Int) extends BlockDef(variantName)
    {
        def hasDrop = dropFactory != null

        def makeDropStack:ItemStack = makeDropStack(1)
        def makeDropStack(i:Int) =
        {
            val d = dropFactory()
            d.setCount(i)
            d
        }
    }
}

class BlockRawMetal(harvestTier:Int) extends BlockCore(Material.IRON)
{
    setCreativeTab(ProjectRedExploration.tabExploration)
    setSoundType(SoundType.METAL)
    setHardness(2.0F)
    setResistance(10.0F) // Block's 1.12 setter/getter scale this to 6.0 blast resistance.
    setHarvestLevel("pickaxe", harvestTier)
}

class BlockDecorativeStone extends BlockCore(Material.ROCK) with TSimplePropertyString
{
    setHardness(3.0F)
    setResistance(10.0F)
    setCreativeTab(ProjectRedExploration.tabExploration)

    override def getSoundType(state:IBlockState,world:World,pos:BlockPos,entity:Entity):SoundType =
        if getMetaFromState(state)>=DecorativeStoneDefs.RUBYBLOCK.meta then SoundType.METAL else SoundType.STONE

    override def getBlockHardness(state:IBlockState, w:World, pos:BlockPos) =
    {
        val meta = state.getBlock.getMetaFromState(state)
        if DecorativeStoneDefs.isDefinedAt(meta) then DecorativeStoneDefs(meta).hardness
        else super.getBlockHardness(state, w, pos)
    }

    override def getExplosionResistance(w:World, pos:BlockPos, exploder:Entity, explosion:Explosion) =
    {
        val state = w.getBlockState(pos)
        val meta = state.getBlock.getMetaFromState(state)
        if DecorativeStoneDefs.isDefinedAt(meta) then DecorativeStoneDefs(meta).explosion
        else super.getExplosionResistance(w, pos, exploder, explosion)
    }

    // Forge callers and other mods use either getDrops variant; both must agree.
    override def getDrops(drops:net.minecraft.util.NonNullList[ItemStack], world:IBlockAccess, pos:BlockPos, state:IBlockState, fortune:Int):Unit =
        drops.addAll(getDrops(world, pos, state, fortune))

    override def getDrops(world:IBlockAccess, pos:BlockPos, state:IBlockState, fortune:Int):util.List[ItemStack] =
    {
        val meta = state.getBlock.getMetaFromState(state)
        if DecorativeStoneDefs.isDefinedAt(meta) then
        {
            val ddef = DecorativeStoneDefs(meta)
            val array = new util.ArrayList[ItemStack]()
            if ddef.hasDrop then array.add(ddef.makeDropStack)
            else array.add(ddef.makeStack)
            array
        }
        else new util.ArrayList[ItemStack]()
    }

    override def damageDropped(state:IBlockState) = state.getBlock.getMetaFromState(state)

    override def getSubBlocks(tab:CreativeTabs, list:NonNullList[ItemStack]): Unit =
    {
        for s <- DecorativeStoneDefs.values do
            list.add(s.makeStack)
    }

    override def createBlockState(): BlockStateContainer = new BlockStateContainer(this, getTypeProperty)

    override def getTypeProperty = STONE_TYPES
}

object DecorativeStoneDefs extends BlockDefinition
{
    override type EnumVal = StoneVal
    override def getBlock = ProjectRedExploration.blockDecorativeStone

    val MARBLE = new StoneVal("marble", 1, 1.0F, 14.0F, null)
    val MARBLEBRICK = new StoneVal("marble_brick", 1, 1.0F, 14.0F, null)
    val BASALTCOBBLE = new StoneVal("basalt_cobble", 1, 2.5F, 14.0F, null)
    val BASALT = new StoneVal("basalt", 1, 2.5F, 16, (() => BASALTCOBBLE.makeStack))
    val BASALTBRICK = new StoneVal("basalt_brick", 1, 2.5F, 20, null)
    val RUBYBLOCK = new StoneVal("ruby_block", 2, 5.0F, 10.0F, null)
    val SAPPHIREBLOCK = new StoneVal("sapphire_block", 2, 5.0F, 10.0F, null)
    val PERIDOTBLOCK = new StoneVal("peridot_block", 2, 5.0F, 10.0F, null)
    val COPPERBLOCK = new StoneVal("copper_block", 1, 5.0F, 10.0F, null)
    val TINBLOCK = new StoneVal("tin_block", 1, 3.0F, 6.0F, null)
    val SILVERBLOCK = new StoneVal("silver_block", 2, 3.0F, 6.0F, null)
    val ELECTROTINEBLOCK = new StoneVal("electrotine_block", 1, 5.0F, 10.0F, null)

    class StoneVal(iconName:String, val harvest:Int, val hardness:Float, val explosion:Float, val dropFactory:()=>ItemStack) extends BlockDef(iconName)
    {
        def hasDrop = dropFactory != null

        def makeDropStack:ItemStack = makeDropStack(1)
        def makeDropStack(i:Int) =
        {
            val d = dropFactory()
            d.setCount(i)
            d
        }
    }
}

class BlockDecorativeWall extends BlockWall(Blocks.COBBLESTONE) with TSimplePropertyString with IBakeryProvider
{
    import net.minecraft.block.BlockWall.*
    import java.lang.{Boolean  as JBool}

    setCreativeTab(ProjectRedExploration.tabExploration)
    override def getBlockHardness(state:IBlockState,world:World,pos:BlockPos):Float =
        DecorativeStoneDefs(getMetaFromState(state)).hardness

    override def getExplosionResistance(world:World,pos:BlockPos,entity:Entity,explosion:Explosion):Float =
        DecorativeStoneDefs(getMetaFromState(world.getBlockState(pos))).explosion

    override def getSoundType(state:IBlockState,world:World,pos:BlockPos,entity:Entity):SoundType =
        if getMetaFromState(state)>=DecorativeStoneDefs.RUBYBLOCK.meta then SoundType.METAL else SoundType.STONE
    setDefaultState(getDefaultState.withProperty(UP, JBool.FALSE).withProperty(NORTH, JBool.FALSE).withProperty(SOUTH, JBool.FALSE).withProperty(EAST, JBool.FALSE).withProperty(WEST, JBool.FALSE).withProperty(getTypeProperty, "marble"))

    def getItemBlockClass:Class[? <: ItemBlock] = classOf[ItemBlockCore]

    override def getSubBlocks(tab:CreativeTabs, list:NonNullList[ItemStack]): Unit =
    {
        for s <- DecorativeStoneDefs.values do
            list.add(new ItemStack(ProjectRedExploration.blockDecorativeWall, 1, s.meta))
    }

    private[projectred] def shapeAt(world:IBlockAccess, pos:BlockPos):DecorativeWallShape =
        DecorativeWallShape.at(world, pos)

    override def getBoundingBox(state:IBlockState, world:IBlockAccess, pos:BlockPos):AxisAlignedBB =
        shapeAt(world, pos).outlineBounds

    override def getCollisionBoundingBox(state:IBlockState, world:IBlockAccess, pos:BlockPos):AxisAlignedBB =
        shapeAt(world, pos).collisionBounds

    override def addCollisionBoxToList(state:IBlockState, world:World, pos:BlockPos, query:AxisAlignedBB,
                                       boxes:util.List[AxisAlignedBB], entity:Entity, actual:Boolean):Unit =
        for box <- shapeAt(world, pos).collisionBoxes do {
            val bounds = box.offset(pos)
            if bounds.intersects(query) then boxes.add(bounds)
        }

    override def collisionRayTrace(state:IBlockState, world:World, pos:BlockPos, start:Vec3d, end:Vec3d):RayTraceResult = {
        val shape = shapeAt(world, pos)
        val delta = end.subtract(start)
        if delta.lengthSquared() < 1E-7 then return null
        val inside = start.add(delta.scale(.001))
        val local = inside.subtract(pos.getX, pos.getY, pos.getZ)
        if shape.outlineBoxes.exists(_.contains(local)) then
            return new RayTraceResult(inside, EnumFacing.getFacingFromVector(delta.x.toFloat, delta.y.toFloat, delta.z.toFloat).getOpposite, pos)
        shape.outlineBoxes.iterator.map(box => rayTrace(pos, start, end, box)).filter(_ != null)
            .minByOption(_.hitVec.squareDistanceTo(start)).orNull
    }

    // Retained for callers of the legacy helper; actual connections use vanilla's sided rules.
    def canConnectTo(w:IBlockAccess, pos:BlockPos) =
    {
        val state = w.getBlockState(pos)
        val b = state.getBlock
        if !b.isInstanceOf[BlockWall] && !b.isInstanceOf[BlockFenceGate] then b != null && state.getMaterial.isOpaque && state.isFullCube && state.getMaterial != Material.GROUND
        else true
    }

    override def canBeConnectedTo(world:IBlockAccess, pos:BlockPos, side:EnumFacing):Boolean =
        (side.getAxis.isHorizontal && world.getBlockState(pos.offset(side)).getBlock.isInstanceOf[BlockPane]) ||
            super.canBeConnectedTo(world, pos, side)

    override def getActualState(state:IBlockState, world:IBlockAccess, pos:BlockPos):IBlockState = {
        val shape = shapeAt(world, pos)
        def connected(direction:EnumFacing) = JBool.valueOf(shape.side(direction) != WallSide.None)
        state.withProperty(UP, JBool.valueOf(shape.post))
            .withProperty(NORTH, connected(EnumFacing.NORTH)).withProperty(EAST, connected(EnumFacing.EAST))
            .withProperty(SOUTH, connected(EnumFacing.SOUTH)).withProperty(WEST, connected(EnumFacing.WEST))
    }

    @SideOnly(Side.CLIENT)
    override def getBakery = RenderDecorativeWall

    @SideOnly(Side.CLIENT)
    override def getExtendedState(state:IBlockState, world:IBlockAccess, pos:BlockPos):IBlockState =
        ModelBakery.handleExtendedState(state.asInstanceOf[IExtendedBlockState], world, pos)

    @SideOnly(Side.CLIENT)
    override def addHitEffects(state:IBlockState, world:World, target:RayTraceResult, manager:ParticleManager):Boolean =
        mrtjp.projectred.core.BakeryParticles.hit(state, world, target, manager)

    @SideOnly(Side.CLIENT)
    override def addDestroyEffects(world:World, pos:BlockPos, manager:ParticleManager):Boolean =
        mrtjp.projectred.core.BakeryParticles.destroy(world, pos, manager)

    override def isFullCube(state: IBlockState) = false
    override def isPassable(worldIn: IBlockAccess, pos: BlockPos) = false
    override def isOpaqueCube(state: IBlockState) = false
    override def damageDropped(state:IBlockState) = state.getBlock.getMetaFromState(state)

    override def canPlaceTorchOnTop(state:IBlockState, w:IBlockAccess, pos:BlockPos) =
        super.canPlaceTorchOnTop(state, w, pos) || state.getBlock == this

    // BlockWall's constructor needs VARIANT; persistent metadata still uses only STONE_TYPES.
    override def createBlockState():BlockStateContainer =
        new ExtendedBlockState(this, Array(getTypeProperty, VARIANT, UP, NORTH, SOUTH, EAST, WEST),
            Array[IUnlistedProperty[?]](DecorativeWallShape.ShapeProperty))

    override def getTypeProperty = STONE_TYPES
}

/*class BlockLily extends MultiTileBlock("projectred.exploration.lily", "lily", Material.PLANTS) with TPlantBlock
{
    val soil = Seq(Blocks.grass, Blocks.dirt)

    override def initialCanStay(w:World, x:Int, y:Int, z:Int) = soil.contains(w.getBlock(x, y-1, z))

    override def canBlockStay(w:World, x:Int, y:Int, z:Int) = initialCanStay(w, x, y, z)

    override def getPlantType(w:IBlockAccess, x:Int, y:Int, z:Int) = EnumPlantType.Plains
}

class TileLily extends InstancedBlockTile with TPlantTile
{
    // mmmm gggg
    var phase:Byte = 0
    var pollinated = false

    def meta = phase>>4&0xF
    def setMeta(m:Int){ phase = (phase&0xF|m<<4).toByte }
    def growth = phase&0xF
    def setGrowth(g:Int){ phase = (phase&0xF0|g).toByte }

    override def getBlock = ProjectRedExploration.blockLily

    override def save(tag:NBTTagCompound)
    {
        super.save(tag)
        tag.setByte("phase", phase)
    }

    private var isNewWorldgen = true
    override def load(tag:NBTTagCompound)
    {
        super.load(tag)
        phase = tag.getByte("phase")
        isNewWorldgen = false
    }

    override def writeDesc(out:MCDataOutput)
    {
        super.writeDesc(out)
        out.writeByte(phase)
    }

    override def readDesc(in:MCDataInput)
    {
        super.readDesc(in)
        phase = in.readByte()
    }

    override def read(in:MCDataInput, key:Int) = key match
    {
        case 1 =>
            phase = in.readByte()
            markRender()
        case _ => super.read(in, key)
    }

    def sendPhaseUpdate()
    {
        writeStream(1).writeByte(phase).sendToChunk()
    }

    def setupPlanted(m:Int)
    {
        setMeta(m)
        setGrowth(0)
    }

    override def validate()
    {
        super.validate()
        if (!world.isRemote && isNewWorldgen)
        {
            setGrowth(7)
            setMeta(MathLib.weightedRandom(TileLily.rarity))
        }
    }

    override def onNeighborChange(b:Block)
    {
        super.onNeighborChange(b)
        dropIfCantStay
    }

    override def getBlockBounds = TileLily.bounds(growth)

    override def addHarvestContents(ist:ListBuffer[ItemStack])
    {
        if (growth == 7)
        {
            val count = MathLib.weightedRandom(Seq(
                (0, 10),
                (1, 55),
                (2, 30),
                (3, 5)
            ))
            if (count > 0) ist += new ItemStack(ProjectRedExploration.itemLilySeed, count, meta)
        }
        else
        {
            if (world.rand.nextDouble() < growth/7.0D)
                ist += new ItemStack(ProjectRedExploration.itemLilySeed, 1, meta)
        }
    }

    override def randomTick(rand:Random)
    {
        if (!world.isRemote)
        {
            var updated = tickGrowth(rand)
            updated |= tickPollination(rand)
            if (updated)
            {
                markDirty()
                sendPhaseUpdate()
            }
        }
    }

    def tickPollination(rand:Random):Boolean =
    {
        if (growth == 7 || pollinated) return false

        val delta = (WorldLib.getWindSpeed(world, x, y, z)*10).toInt
        val dx = MathLib.randomFromIntRange(-delta to delta, rand)
        val dy = MathLib.randomFromIntRange(-delta to delta, rand)
        val dz = MathLib.randomFromIntRange(-delta to delta, rand)

        world.getTileEntity(x+dx, y+dy, z+dz) match
        {
            case p:TileLily if p.growth == 7 =>
                val mix = Colors(meta).mcMix(Colors(p.meta))
                if (mix != null)
                {
                    setMeta(mix.ordinal)
                    pollinated = true
                    return true
                }
            case _ =>
        }
        false
    }

    override def applyBonemeal() =
    {
        if (growth < 7)
        {
            if (!world.isRemote)
            {
                setGrowth(growth+1)
                sendPhaseUpdate()
            }
            true
        }
        else false
    }

    def tickGrowth(rand:Random):Boolean =
    {
        if (growth == 7) return false

        //TODO refine temporary growth algorithm
        if (rand.nextInt(2) != 0) return false

        var growthChance = 1.0D
        growthChance *= getPlantLight
        growthChance *= getSoilSaturation

        if (rand.nextDouble() < growthChance)
        {
            setGrowth(growth+1)
            true
        }
        else false
    }

    def getPlantLight =
        math.max(WorldLib.getSkyLightValue(world, x, y, z)/15.0D*0.99D,
            WorldLib.getBlockLightValue(world, x, y, z)/15.0D*0.66D)

    def getSoilSaturation:Double =
    {
        var sat = 0.0D
        for (dx <- -4 to 4) for (dy <- -1 to 1) for (dz <- -4 to 4)
            if (world.getBlock(x+dx, y+dy, z+dz) == Blocks.water)
                sat += (1.0D-new Vector3(dx, 0, dz).mag/5.66D)*0.25D

        import net.minecraftforge.common.BiomeDictionary.Type._
        import net.minecraftforge.common.BiomeDictionary._
        val tags = getTypesForBiome(world.getBiomeGenForCoords(x, z)).toSeq
        val satMap = Map(
            SPARSE ->   -0.02D,
            HOT ->      -0.05D,
            DRY ->      -0.15D,
            DEAD ->     -0.04D,
            SANDY ->    -0.06D,
            WASTELAND -> -0.09D,
            NETHER ->   -0.11D,
            END ->      -0.03D,

            DENSE ->    0.02D,
            WET ->      0.15D,
            LUSH ->     0.04D,
            OCEAN ->    0.13D,
            RIVER ->    0.09D,
            WATER ->    0.16D,
            SWAMP ->    0.01D,
            BEACH ->    0.08D
        ).withDefaultValue(0.0D)

        tags.foreach(t => sat += satMap(t))

        if (world.isRaining) sat += 0.50D*world.rainingStrength
        else if (world.prevRainingStrength > 0) sat += 0.20D*world.prevRainingStrength

        math.min(1.0D, math.max(sat, 0.0D))
    }
}

object TileLily
{
    val bounds =
    {
        val b = Seq.newBuilder[Cuboid6]
        val gains = Seq(2/16D, 2/16D, 2/16D, 2/16D, 2/16D, 0.0D, 2/16D, 2/16D)
        for (i <- 0 until 8) b += new Cuboid6(0.5f-0.2f, 0.0f, 0.5f-0.2f, 0.5f+0.2f, gains.take(i+1).sum, 0.5f+0.2f)
        b.result()
    }

    import mrtjp.core.color.Colors._
    val rarity = Seq(
        WHITE.ordinal   -> 17,
        YELLOW.ordinal  -> 25,
        BLUE.ordinal    -> 13,
        RED.ordinal     -> 35,
        BLACK.ordinal   -> 10
    )
}*/
