package mrtjp.projectred.verification

import mrtjp.projectred.ProjectRedExploration
import mrtjp.projectred.exploration.OreDefs
import net.minecraft.util.math.BlockPos
import net.minecraft.world.WorldServer

object OreDropChecks {
    def run(world:WorldServer):Unit = {
        import scala.jdk.CollectionConverters.*
        import net.minecraft.entity.SharedMonsterAttributes
        import net.minecraft.inventory.EntityEquipmentSlot
        for (item,damage)<-Seq(ProjectRedExploration.itemRubySickle->4D,
            ProjectRedExploration.itemSapphireSickle->4D,ProjectRedExploration.itemPeridotSickle->3.75D) do {
            val attributes=item.getAttributeModifiers(EntityEquipmentSlot.MAINHAND,new net.minecraft.item.ItemStack(item))
            assert(attributes.get(SharedMonsterAttributes.ATTACK_DAMAGE.getName).asScala.map(_.getAmount).sum==damage)
            assert(math.abs(attributes.get(SharedMonsterAttributes.ATTACK_SPEED.getName).asScala.map(_.getAmount).sum+2.8D)<1e-6)
        }
        val block=ProjectRedExploration.blockOres
        val pos=new BlockPos(40,80,28)
        // Pinned generated loot: uniform 1..2 gems or 1..8 dust, then ore_drops bonus.
        val gem=Seq(Seq(2,1,2,1,1,2,1,2,2,1,2,1),Seq(6,8,1,3,6,4,2,2,1,8,6,3))
        val dust=Seq(Seq(6,1,6,1,3,8,3,6,6,1,8,4),Seq(18,24,3,9,18,16,6,6,4,28,24,12))
        for ore<-Seq(OreDefs.ORERUBY,OreDefs.ORESAPPHIRE,OreDefs.OREPERIDOT,OreDefs.OREELECTROTINE);
            (fortune,index)<-Seq(0,3).zipWithIndex do {
            world.rand.setSeed(42)
            val state=block.getStateFromMeta(ore.meta)
            val actual=(0 until 12).map { _ =>
                val drops=block.getDrops(world,pos,state,fortune)
                assert(drops.size==1 && drops.get(0).getItem==ore.makeDropStack.getItem)
                drops.get(0).getCount
            }
            assert(actual==(if ore==OreDefs.OREELECTROTINE then dust else gem)(index),s"Ore drop mismatch: ${ore.getVariantName}, fortune $fortune: $actual")
            for _<-0 until 24 do {
                val xp=block.getExpDrop(state,world,pos,fortune)
                assert(xp>=ore.minXP && xp<=ore.maxXP)
                assert(block.damageDropped(state)==ore.meta,"Silk-touch metadata changed")
            }
        }
        for ore<-Seq(OreDefs.ORECOPPER,OreDefs.ORETIN,OreDefs.ORESILVER) do {
            val drops=block.getDrops(world,pos,block.getStateFromMeta(ore.meta),3)
            assert(drops.size==1 && drops.get(0).getCount==1 && drops.get(0).getMetadata==ore.meta,
                "Metal ore without a raw-item backport stopped dropping its existing block")
        }
    }
}
