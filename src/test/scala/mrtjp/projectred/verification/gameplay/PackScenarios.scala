package mrtjp.projectred.verification.gameplay

import codechicken.multipart.{TItemMultiPart, TileMultipart}
import mrtjp.projectred.core.PartDefs
import mrtjp.projectred.exploration.{DecorativeStoneDefs, OreDefs}
import mrtjp.projectred.transmission.WireDef
import net.minecraft.block.{Block, BlockDirectional, BlockHopper, BlockHorizontal}
import net.minecraft.block.state.IBlockState
import net.minecraft.client.util.ITooltipFlag
import net.minecraft.creativetab.CreativeTabs
import net.minecraft.entity.Entity
import net.minecraft.entity.item.{EntityItem, EntityTNTPrimed}
import net.minecraft.entity.player.EntityPlayer
import net.minecraft.init.{Blocks, Items}
import net.minecraft.inventory.{ClickType, Container, EntityEquipmentSlot, IInventory, ISidedInventory, InventoryCrafting}
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.item.crafting.{CraftingManager, FurnaceRecipes, IRecipe, Ingredient}
import net.minecraft.nbt.{NBTBase, NBTTagCompound, NBTTagList}
import net.minecraft.tileentity.{TileEntity, TileEntityHopper}
import net.minecraft.util.{EnumActionResult, EnumFacing, EnumHand, NonNullList, ResourceLocation}
import net.minecraft.util.math.{BlockPos, RayTraceResult, Vec3d}
import net.minecraftforge.common.ForgeHooks
import net.minecraftforge.common.crafting.IShapedRecipe
import net.minecraftforge.fml.common.registry.ForgeRegistries
import net.minecraftforge.items.{CapabilityItemHandler, IItemHandler}
import net.minecraftforge.oredict.OreDictionary
import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*

/**
  * Whole-mod behaviour inside a large pack: generic sweeps over every ProjectRed item, block, recipe
  * and tile through the hooks that vanilla and other mods call. Other mods are only ever looked up
  * by registry name or ore dictionary at runtime.
  */
object PackScenarios extends ScenarioSuite {

    // ---- reporting ------------------------------------------------------------------------------

    private def frames(e:Throwable):String = {
        val own = e.getStackTrace.filter(f => (f.getClassName.startsWith("mrtjp.") || f.getClassName.startsWith("codechicken.")) &&
            !f.getClassName.contains(".verification.")).take(3)
        (if own.nonEmpty then own else e.getStackTrace.take(2)).mkString(" <- ")
    }
    private def describe(e:Throwable):String =
        s"${e.getClass.getSimpleName}(${Option(e.getMessage).map(_.take(90)).getOrElse("")}) @ ${frames(e)}"

    /** Collects offenders per kind of problem, so a sweep reports "problem: a, b, c" once instead of hundreds of lines. */
    private final class Offenders(s:Scene) {
        private val failures = mutable.LinkedHashMap.empty[String, ArrayBuffer[String]]
        private val remarks = mutable.LinkedHashMap.empty[String, ArrayBuffer[String]]
        private val uncapped = mutable.Set.empty[String]
        def add(kind:String, who:String):Unit = synchronized { failures.getOrElseUpdate(kind, ArrayBuffer.empty) += who }
        /** Like `add`, but the report lists every offender instead of stopping after a dozen. */
        def addAll(kind:String, who:String):Unit = synchronized { uncapped += kind; add(kind, who) }
        def remark(kind:String, who:String):Unit = synchronized { remarks.getOrElseUpdate(kind, ArrayBuffer.empty) += who }
        def attempt[T](who:String, action:String)(body: => T):Option[T] =
            try Some(body) catch {
                case e:InterruptedException => throw e
                case e:ScenarioFailure => throw e
                case e:VirtualMachineError => throw e
                case e:Throwable => add(s"$action threw ${describe(e)}", who); None
            }
        private def line(kind:String, who:ArrayBuffer[String], cap:Int) = {
            val d = who.distinct
            s"$kind: ${d.take(cap).mkString(", ")}${if d.size > cap then s" (+${d.size-cap} more)" else ""}"
        }
        def flush():Unit = synchronized {
            for (kind, who) <- failures do s.failures += line(kind, who, if uncapped(kind) then Int.MaxValue else 12)
            for (kind, who) <- remarks do s.note(line(kind, who, 40))
            failures.clear(); remarks.clear()
        }
    }

    private final class Clock(limitMs:Long = 110000L) {
        private val start = System.currentTimeMillis
        def expired:Boolean = System.currentTimeMillis-start > limitMs
    }

    /** Runs `body` for every element on the server thread, `size` elements per server tick. */
    private def batched[A](s:Scene, what:String, items:Seq[A], size:Int, clock:Clock)(body:A => Unit):Unit = {
        var done = 0
        val groups = items.grouped(size)
        while groups.hasNext && !clock.expired do { val g = groups.next(); s.sync(g.foreach(body)); done += g.size }
        if done < items.size then s.note(s"$what: time budget reached, ${items.size-done} of ${items.size} not covered")
    }

    // ---- enumeration ----------------------------------------------------------------------------

    private def isPR(loc:ResourceLocation):Boolean = loc != null && loc.getNamespace.startsWith("projectred")
    private def isPR(stack:ItemStack):Boolean = !stack.isEmpty && isPR(stack.getItem.getRegistryName)
    private def sid(stack:ItemStack):String =
        if stack == null then "null" else if stack.isEmpty then "empty" else s"${stack.getItem.getRegistryName}@${stack.getItemDamage}"
    private def sameKind(a:ItemStack, b:ItemStack):Boolean =
        a != null && b != null && !a.isEmpty && !b.isEmpty && a.getItem == b.getItem && a.getItemDamage == b.getItemDamage
    private def one(stack:ItemStack, n:Int = 1):ItemStack = { val c = stack.copy(); c.setCount(n); c }

    private def prItems:Seq[Item] =
        ForgeRegistries.ITEMS.getValuesCollection.asScala.filter(i => isPR(i.getRegistryName)).toVector.sortBy(_.getRegistryName.toString)
    private def prBlocks:Seq[Block] =
        ForgeRegistries.BLOCKS.getValuesCollection.asScala.filter(b => isPR(b.getRegistryName)).toVector.sortBy(_.getRegistryName.toString)
    private def variants(item:Item):Seq[ItemStack] = {
        val list = NonNullList.create[ItemStack]()
        try item.getSubItems(CreativeTabs.SEARCH, list) catch { case _:Throwable => }
        val found = list.asScala.filter(st => st != null && !st.isEmpty).map(_.copy()).toVector
        if found.isEmpty then Vector(new ItemStack(item)) else found
    }
    private def allStacks(s:Scene):Seq[ItemStack] = s.sync(prItems.flatMap(variants))
    private def isBlockItem(stack:ItemStack):Boolean = Block.getBlockFromItem(stack.getItem) != Blocks.AIR
    private def isPartItem(stack:ItemStack):Boolean = !isBlockItem(stack) && stack.getItem.isInstanceOf[TItemMultiPart]
    private def bucket(stack:ItemStack, of:Int):Int = Math.floorMod(sid(stack).hashCode, of)

    private def named(id:String, meta:Int = 0):Option[ItemStack] =
        Option(ForgeRegistries.ITEMS.getValue(new ResourceLocation(id))).filter(_ != Items.AIR).map(new ItemStack(_, 1, meta))
    private def firstVariant(id:String):Option[ItemStack] =
        Option(ForgeRegistries.ITEMS.getValue(new ResourceLocation(id))).filter(_ != Items.AIR).map(i => variants(i).head)

    // ---- world helpers --------------------------------------------------------------------------

    private def grid(s:Scene, step:Int, y:Int):Seq[BlockPos] = for x <- -11 to 11 by step; z <- -11 to 11 by step yield s.at(x, y, z)
    private def wipe(s:Scene):Unit = s.sync(Runner.resetArena(s.origin))
    private def killLoose(s:Scene):Unit = s.sync {
        for e <- s.world.getEntitiesWithinAABB(classOf[Entity], Arena.bounds(s.origin).grow(8, 40, 8)).asScala.toVector if !e.isInstanceOf[EntityPlayer] do e.setDead()
    }
    private def looseItems(s:Scene):Seq[ItemStack] = s.sync {
        s.world.getEntitiesWithinAABB(classOf[EntityItem], Arena.bounds(s.origin).grow(8, 40, 8)).asScala.toVector.filterNot(_.isDead).map(_.getItem.copy())
    }
    private def countOf(stacks:Seq[ItemStack], item:Item):Int = stacks.filter(_.getItem == item).map(_.getCount).sum
    private def inventoryCount(s:Scene, item:Item):Int = {
        val inv = s.player.inventory
        (0 until inv.getSizeInventory).map(inv.getStackInSlot).filter(st => !st.isEmpty && st.getItem == item).map(_.getCount).sum +
            (if !inv.getItemStack.isEmpty && inv.getItemStack.getItem == item then inv.getItemStack.getCount else 0)
    }

    /** Places each stack on its own cell by clicking the block below; returns the ones that produced a block. Server thread hop inside. */
    private def placeAll(s:Scene, off:Offenders, stacks:Seq[ItemStack], cells:Seq[BlockPos], raised:Boolean = false):Seq[(ItemStack, BlockPos)] = s.sync {
        s.player.inventory.clear()
        val placed = ArrayBuffer.empty[(ItemStack, BlockPos)]
        for (stack, pos) <- stacks.zip(cells) do {
            if raised then s.world.setBlockState(pos.down(), Blocks.STONE.getDefaultState, 3)
            val result = off.attempt(sid(stack), "placing on a stone floor")(s.place(one(stack), pos.down(), EnumFacing.UP))
            if result.isDefined then {
                if !s.world.isAirBlock(pos) then placed += ((stack, pos))
                else off.remark(s"could not be placed on top of stone (results ${result.get})", sid(stack))
            }
        }
        s.player.inventory.clear()
        placed.toVector
    }

    /** Server thread only: poses the player's view for code that re-traces it (multipart pick/harvest). */
    private def gaze[T](s:Scene, eye:Vec3d, target:Vec3d)(body: => T):T = {
        val player = s.player
        val (x, y, z, yaw, pitch) = (player.posX, player.posY, player.posZ, player.rotationYaw, player.rotationPitch)
        val d = target.subtract(eye)
        val flat = Math.sqrt(d.x*d.x+d.z*d.z)
        val newYaw = Math.toDegrees(Math.atan2(-d.x, d.z)).toFloat
        val newPitch = (-Math.toDegrees(Math.atan2(d.y, flat))).toFloat
        player.setPositionAndRotation(eye.x, eye.y-player.getEyeHeight, eye.z, newYaw, newPitch)
        player.prevRotationYaw = newYaw; player.prevRotationPitch = newPitch; player.rotationYawHead = newYaw
        try body finally {
            player.setPositionAndRotation(x, y, z, yaw, pitch)
            player.prevRotationYaw = yaw; player.prevRotationPitch = pitch; player.rotationYawHead = yaw
        }
    }
    private def above(pos:BlockPos) = new Vec3d(pos.getX+.5, pos.getY+2.5, pos.getZ+.5)
    private def into(pos:BlockPos) = new Vec3d(pos.getX+.5, pos.getY+.02, pos.getZ+.5)

    private def withSneak[T](s:Scene, sneak:Boolean)(body: => T):T = {
        val before = s.player.isSneaking
        s.player.setSneaking(sneak)
        try body finally s.player.setSneaking(before)
    }

    // ---- generic probes -------------------------------------------------------------------------

    private val allFaces:Seq[EnumFacing] = EnumFacing.VALUES.toSeq
    private val facesAndNull:Seq[EnumFacing] = (null:EnumFacing) +: allFaces
    private def kinds(stacks:Iterable[ItemStack]):Set[String] = stacks.filter(st => st != null && !st.isEmpty).map(sid).toSet

    /** The hooks probes, maps, wrenches and quarries of other mods call on a placed block. Server thread. */
    private def probeServer(s:Scene, off:Offenders, who:String, placed:ItemStack, pos:BlockPos, needAim:Boolean):Unit = {
        val w = s.world; val p = s.player
        val state = w.getBlockState(pos); val block = state.getBlock
        def t[T](action:String)(body: => T):Option[T] = off.attempt(who, action)(body)
        def pick(label:String):Unit = {
            val got = t(label) {
                gaze(s, above(pos), into(pos)) {
                    val seen = ForgeHooks.rayTraceEyes(p, 6)
                    val aimed = seen != null && seen.typeOfHit == RayTraceResult.Type.BLOCK && seen.getBlockPos == pos
                    val hit = if aimed then seen else new RayTraceResult(new Vec3d(pos.getX+.5, pos.getY+1.0, pos.getZ+.5), EnumFacing.UP, pos)
                    (aimed, block.getPickBlock(w.getBlockState(pos), hit, w, pos, p))
                }
            }
            for (aimed, stack) <- got do
                if needAim && !aimed then off.remark("could not aim at the part from above, pick-block not compared", who)
                else if !sameKind(stack, placed) then off.add(s"$label does not return the item that was placed", s"$who -> ${sid(stack)}")
        }
        pick("getPickBlock")
        t("getItem")(block.getItem(w, pos, state))
        val actual = t("getActualState")(state.getActualState(w, pos)).getOrElse(state)
        t("getExtendedState (server thread)")(block.getExtendedState(actual, w, pos))
        t("getBoundingBox")(state.getBoundingBox(w, pos)).foreach(b => if b == null then off.add("getBoundingBox returned null", who))
        t("getCollisionBoundingBox")(state.getCollisionBoundingBox(w, pos))
        t("collisionRayTrace")(state.collisionRayTrace(w, pos, above(pos), into(pos)))
        t("addCollisionBoxToList")(state.addCollisionBoxToList(w, pos, new net.minecraft.util.math.AxisAlignedBB(pos).grow(1), new java.util.ArrayList(), p, false))
        if t("hasComparatorInputOverride")(state.hasComparatorInputOverride).contains(true) then
            t("getComparatorInputOverride")(state.getComparatorInputOverride(w, pos)).foreach(v =>
                if v < 0 || v > 15 then off.add(s"comparator override out of range ($v)", who))
        for side <- allFaces do {
            t(s"getWeakPower($side)")(state.getWeakPower(w, pos, side)).foreach(v => if v < 0 || v > 15 then off.add(s"weak power out of range ($v)", who))
            t(s"getStrongPower($side)")(state.getStrongPower(w, pos, side)).foreach(v => if v < 0 || v > 15 then off.add(s"strong power out of range ($v)", who))
            t(s"getBlockFaceShape($side)")(state.getBlockFaceShape(w, pos, side))
            t(s"isSideSolid($side)")(state.isSideSolid(w, pos, side))
            t(s"canConnectRedstone($side)")(block.canConnectRedstone(state, w, pos, side))
        }
        t("getLightValue")(state.getLightValue(w, pos)).foreach(v => if v < 0 || v > 15 then off.add(s"light value out of range ($v)", who))
        t("getLightOpacity")(state.getLightOpacity(w, pos))
        t("getMapColor")(state.getMapColor(w, pos))
        t("getBlockHardness")(state.getBlockHardness(w, pos))
        t("getPlayerRelativeBlockHardness")(state.getPlayerRelativeBlockHardness(p, w, pos))
        t("getExplosionResistance")(block.getExplosionResistance(w, pos, p, null))
        t("getHarvestTool/Level") { block.getHarvestTool(state); block.getHarvestLevel(state) }
        t("getMetaFromState")(block.getMetaFromState(state)).foreach(m => if m < 0 || m > 15 then off.add(s"metadata out of range ($m)", who))
        t("canEntityDestroy/isFlammable/getPushReaction") { block.canEntityDestroy(state, w, pos, p); block.isFlammable(w, pos, EnumFacing.UP); state.getPushReaction }
        val legacy = t("getDrops(world,pos,state,fortune)")(block.getDrops(w, pos, state, 0).asScala.toVector)
        val modern = t("getDrops(NonNullList,...)") { val l = NonNullList.create[ItemStack](); block.getDrops(l, w, pos, state, 0); l.asScala.toVector }
        // Multipart tiles are left out: CBMultipart only implements the list-returning variant for every mod's parts, and
        // its drops depend on which part the breaking player looks at, so the comparison says nothing about ProjectRed.
        for a <- legacy; b <- modern do if !needAim && kinds(a) != kinds(b) then
            off.add("the two Forge getDrops variants disagree, so other mods' block breakers get different loot than players",
                s"$who list=[${kinds(a).mkString(",")}] NonNullList=[${kinds(b).mkString(",")}]")
        for axis <- allFaces do t(s"rotateBlock($axis)")(block.rotateBlock(w, pos, axis))
        if w.getBlockState(pos).getBlock != block then off.add("rotateBlock replaced the block", s"$who -> ${w.getBlockState(pos).getBlock.getRegistryName}")
        else pick("getPickBlock after rotateBlock")
    }

    /** What a map or LOD renderer does with a block it sees in the client world. Client thread. */
    private def probeClient(mc:net.minecraft.client.Minecraft, off:Offenders, who:String, block:Block, pos:BlockPos):Unit = {
        val w = mc.world
        if w == null then { off.remark("client has no world", who); return }
        def t[T](action:String)(body: => T):Option[T] = off.attempt(who, "client "+action)(body)
        val state = w.getBlockState(pos)
        if state.getBlock != block then { off.add("client world does not show the placed block", s"$who sees ${state.getBlock.getRegistryName}"); return }
        val actual = t("getActualState")(state.getActualState(w, pos)).getOrElse(state)
        val extended = t("getExtendedState")(block.getExtendedState(actual, w, pos)).getOrElse(actual)
        val dispatcher = mc.getBlockRendererDispatcher
        for model <- t("getModelForState")(dispatcher.getModelForState(actual)) do {
            if state.getRenderType == net.minecraft.util.EnumBlockRenderType.MODEL &&
                (model eq dispatcher.getBlockModelShapes.getModelManager.getMissingModel) then off.add("block renders with the missing model", who)
            for (label, st) <- Seq("registry state" -> block.getStateFromMeta(block.getMetaFromState(state)), "world state" -> state,
                "actual state" -> actual, "extended state" -> extended); face <- facesAndNull do
                t(s"getQuads($label, $face)")(model.getQuads(st, face, 0L))
            t("getParticleTexture")(model.getParticleTexture).foreach(sp => if sp == null then off.add("model has no particle texture", who))
        }
        t("BlockModelShapes.getTexture")(dispatcher.getBlockModelShapes.getTexture(state))
        for tint <- 0 to 2 do t(s"IBlockColor tint $tint")(mc.getBlockColors.colorMultiplier(state, w, pos, tint))
        t("getMapColor")(state.getMapColor(w, pos))
        t("getSelectedBoundingBox")(state.getSelectedBoundingBox(w, pos))
        t("getLightValue")(state.getLightValue(w, pos))
        t("getPackedLightmapCoords")(state.getPackedLightmapCoords(w, pos))
    }

    // ---- item sweeps ----------------------------------------------------------------------------

    private def rawName(name:String):Boolean =
        name == null || name.trim.isEmpty || name.endsWith(".name") || name.startsWith("item.projectred") || name.startsWith("tile.projectred")

    private def itemBasics(off:Offenders)(stack:ItemStack):Unit = {
        val who = sid(stack); val item = stack.getItem
        def t[T](action:String)(body: => T):Option[T] = off.attempt(who, action)(body)
        t("getDisplayName")(stack.getDisplayName).foreach(n => if rawName(n) then off.add("display name does not resolve", s"$who='$n'"))
        t("getItemStackLimit")(item.getItemStackLimit(stack)).foreach(n => if n < 1 then off.add(s"stack limit $n", who))
        t("getMaxDamage")(item.getMaxDamage(stack)).foreach(n => if n < 0 then off.add(s"max damage $n", who))
        t("getCreatorModId")(item.getCreatorModId(stack)).foreach(m => if m == null || !m.startsWith("projectred") then off.add(s"creator mod id is '$m'", who))
        t("ore dictionary lookup")(OreDictionary.getOreIDs(stack).map(OreDictionary.getOreName).toVector)
        t("NBT round trip") {
            val back = new ItemStack(stack.writeToNBT(new NBTTagCompound))
            if !ItemStack.areItemStacksEqual(stack, back) then off.add("stack changes when saved and loaded", s"$who -> ${sid(back)} tag ${back.getTagCompound}")
            if !ItemStack.areItemStacksEqual(stack, stack.copy()) then off.add("stack copy is not equal to the original", who)
        }
        t("getNBTShareTag")(item.getNBTShareTag(stack))
        t("durability bar") {
            if item.showDurabilityBar(stack) then {
                val d = item.getDurabilityForDisplay(stack)
                if d.isNaN || d < 0 || d > 1 then off.add(s"durability bar value $d outside 0..1", who)
                item.getRGBDurabilityForDisplay(stack)
            }
        }
        t("getContainerItem")(if item.hasContainerItem(stack) then item.getContainerItem(stack) else ItemStack.EMPTY)
            .foreach(c => if c == null then off.add("getContainerItem returned null", who))
        t("getItemBurnTime")(item.getItemBurnTime(stack))
        t("getRarity/getTranslationKey") { item.getRarity(stack); stack.getTranslationKey }
        for slot <- EntityEquipmentSlot.values do t(s"getAttributeModifiers($slot)")(item.getAttributeModifiers(slot, stack))
        t("getEquipmentSlot/getItemEnchantability") { item.getEquipmentSlot(stack); item.getItemEnchantability(stack); item.getSmeltingExperience(stack) }
    }

    private def itemClient(mc:net.minecraft.client.Minecraft, off:Offenders)(stack:ItemStack):Unit = {
        val who = sid(stack)
        def t[T](action:String)(body: => T):Option[T] = off.attempt(who, "client "+action)(body)
        t("getDisplayName")(stack.getDisplayName).foreach(n => if rawName(n) then off.add("client display name does not resolve", s"$who='$n'"))
        for (label, player) <- Seq("player" -> mc.player, "null player (vanilla search tree)" -> null);
            (flagName, flag) <- Seq("normal" -> ITooltipFlag.TooltipFlags.NORMAL, "advanced" -> ITooltipFlag.TooltipFlags.ADVANCED) do
            t(s"getTooltip($label, $flagName)")(stack.getTooltip(player, flag)).foreach { lines =>
                if lines == null || lines.isEmpty then off.add(s"empty tooltip ($label, $flagName)", who)
                else if lines.asScala.exists(_ == null) then off.add(s"tooltip contains a null line ($label, $flagName)", who)
            }
        val renderItem = mc.getRenderItem
        for model <- t("getItemModelWithOverrides")(renderItem.getItemModelWithOverrides(stack, mc.world, mc.player)) do {
            if model eq renderItem.getItemModelMesher.getModelManager.getMissingModel then off.add("item renders with the missing model", who)
            for face <- facesAndNull do t(s"item model getQuads($face)")(model.getQuads(null, face, 0L))
            t("item model getParticleTexture/getOverrides") { model.getParticleTexture; model.getOverrides; model.getItemCameraTransforms }
        }
        for tint <- 0 to 1 do t(s"IItemColor tint $tint")(mc.getItemColors.colorMultiplier(stack, tint))
        t("hasEffect/getFontRenderer") { stack.hasEffect; stack.getItem.getFontRenderer(stack) }
    }

    // ---- recipes --------------------------------------------------------------------------------

    private def normal(stack:ItemStack):ItemStack = {
        val c = stack.copy(); c.setCount(1)
        if c.getItemDamage == OreDictionary.WILDCARD_VALUE then c.setItemDamage(0)
        c
    }
    private def prRecipes:Seq[IRecipe] = ForgeRegistries.RECIPES.getValuesCollection.asScala.filter { r =>
        try { val o = r.getRecipeOutput; o != null && isPR(o) } catch { case _:Throwable => false }
    }.toVector.sortBy(r => String.valueOf(r.getRegistryName))

    private def craftGrid(recipe:IRecipe, pick:Array[ItemStack] => ItemStack):Option[InventoryCrafting] = {
        val ingredients = recipe.getIngredients
        if ingredients == null || ingredients.isEmpty || ingredients.size > 9 then return None
        val container = new Container {
            override def canInteractWith(player:EntityPlayer):Boolean = true
            override def onCraftMatrixChanged(inventory:IInventory):Unit = ()
        }
        val inv = new InventoryCrafting(container, 3, 3)
        val (width, shaped) = recipe match {
            case sh:IShapedRecipe if sh.getRecipeWidth >= 1 && sh.getRecipeWidth <= 3 => (sh.getRecipeWidth, true)
            case _ => (3, false)
        }
        for i <- 0 until ingredients.size do {
            val options = ingredients.get(i).getMatchingStacks
            if options != null && options.nonEmpty then {
                val slot = if shaped then (i/width)*3+(i%width) else i
                if slot < 9 then inv.setInventorySlotContents(slot, normal(pick(options)))
            }
        }
        Some(inv)
    }
    private val pickers:Seq[(String, Array[ItemStack] => ItemStack)] = Seq(
        "ProjectRed's own item where possible" -> (o => o.find(isPR).getOrElse(o.head)),
        "first listed item" -> (o => o.head),
        "last listed item" -> (o => o.last))

    private def recipeWinsOwnGrid(s:Scene, off:Offenders)(recipe:IRecipe):Unit = {
        val who = String.valueOf(recipe.getRegistryName)
        var won = false; var selfMismatch = 0
        val conflicts = ArrayBuffer.empty[String]
        val equivalents = ArrayBuffer.empty[String]
        for (label, picker) <- pickers if !won do
            off.attempt(who, "matching its own ingredients") {
                craftGrid(recipe, picker) match {
                    case None => selfMismatch += 1
                    case Some(inv) =>
                        if !recipe.matches(inv, s.world) then selfMismatch += 1
                        else {
                            val expected = recipe.getCraftingResult(inv)
                            val winner = CraftingManager.findMatchingRecipe(inv, s.world)
                            val got = if winner == null then ItemStack.EMPTY else winner.getCraftingResult(inv)
                            if winner != null && (winner eq recipe) || sameKind(expected, got) then won = true
                            else if !got.isEmpty && oreNamesOf(got).intersect(oreNamesOf(expected)).nonEmpty then
                                equivalents += s"with $label the grid crafts ${sid(got)} via ${winner.getRegistryName} instead of ${sid(expected)}, both ${oreNamesOf(got).intersect(oreNamesOf(expected)).mkString("/")}"
                            else conflicts += s"with $label the grid crafts ${sid(got)} via ${if winner == null then "nothing" else winner.getRegistryName} instead of ${sid(expected)}"
                        }
                }
            }
        if !won then {
            if conflicts.nonEmpty then off.add("recipe is shadowed by another recipe, its output cannot be crafted in this pack", s"$who (${conflicts.head})")
            else if equivalents.nonEmpty then
                off.remark("pack-level overlap: another mod's recipe wins the grid and gives its own ore-dictionary equivalent", s"$who (${equivalents.head})")
            else if selfMismatch > 0 then off.remark("recipes not checked (dynamic, NBT-dependent or no listed ingredients)", who)
        }
        else if conflicts.nonEmpty then off.remark("recipe is shadowed for some ingredient choices", s"$who (${conflicts.head})")
    }

    // ---- inventories ----------------------------------------------------------------------------

    private def candidates:Seq[ItemStack] = (Seq(new ItemStack(Blocks.COBBLESTONE), new ItemStack(Items.REDSTONE), new ItemStack(Items.COAL),
        new ItemStack(Items.IRON_INGOT), new ItemStack(Items.ENDER_PEARL)) ++
        Seq("projectred-expansion:charged_battery", "projectred-expansion:empty_battery", "projectred-expansion:plan",
            "projectred-fabrication:ic_blueprint", "projectred-fabrication:photomask_set", "projectred-fabrication:rough_silicon_wafer",
            "projectred-fabrication:blank_photomask", "projectred-fabrication:valid_die", "projectred-transportation:routing_chip",
            "projectred-core:screwdriver").flatMap(firstVariant) ++ Seq(PartDefs.ELECTROTINE.makeStack, PartDefs.SILICON.makeStack))

    private def handler(tile:TileEntity, side:EnumFacing):IItemHandler =
        try { if tile.hasCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, side) then tile.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, side) else null }
        catch { case _:Throwable => null }
    private def hasInventory(tile:TileEntity):Boolean =
        tile != null && (tile.isInstanceOf[IInventory] || facesAndNull.exists(f => handler(tile, f) != null))
    private def emptyOut(tile:TileEntity):Unit = tile match {
        case inv:IInventory => try { for i <- 0 until inv.getSizeInventory do inv.removeStackFromSlot(i); inv.clear() } catch { case _:Throwable => }
        case _ => for f <- facesAndNull; h <- Option(handler(tile, f)); i <- 0 until h.getSlots do try h.extractItem(i, 64, false) catch { case _:Throwable => }
    }
    /** Whether something pushing `stack` into `face` of the tile, as a vanilla hopper does, would get rid of any of it. */
    private def accepts(tile:TileEntity, face:EnumFacing, stack:ItemStack):Boolean = {
        val h = handler(tile, face)
        if h != null then (0 until h.getSlots).exists(i => h.insertItem(i, stack.copy(), true).getCount < stack.getCount)
        else tile match {
            case sided:ISidedInventory => sided.getSlotsForFace(face).exists(i => sided.isItemValidForSlot(i, stack) && sided.canInsertItem(i, stack, face) &&
                (sided.getStackInSlot(i).isEmpty || (ItemStack.areItemsEqual(sided.getStackInSlot(i), stack) && sided.getStackInSlot(i).getCount < sided.getInventoryStackLimit)))
            case inv:IInventory => (0 until inv.getSizeInventory).exists(i => inv.isItemValidForSlot(i, stack) && inv.getStackInSlot(i).isEmpty)
            case _ => false
        }
    }
    private def extractable(tile:TileEntity, face:EnumFacing):Boolean = {
        val h = handler(tile, face)
        if h != null then (0 until h.getSlots).exists(i => !h.extractItem(i, 1, true).isEmpty)
        else tile match {
            case sided:ISidedInventory => sided.getSlotsForFace(face).exists(i => !sided.getStackInSlot(i).isEmpty && sided.canExtractItem(i, sided.getStackInSlot(i), face))
            case inv:IInventory => (0 until inv.getSizeInventory).exists(i => !inv.getStackInSlot(i).isEmpty)
            case _ => false
        }
    }
    /** Fills the tile with a few plausible items so save/load and hopper checks have something to carry. */
    private def seed(tile:TileEntity, pool:Seq[ItemStack]):Int = {
        var put = 0
        tile match {
            case inv:IInventory =>
                for i <- 0 until Math.min(inv.getSizeInventory, 54) do
                    try pool.find(c => inv.isItemValidForSlot(i, c)).foreach { c =>
                        if inv.getStackInSlot(i).isEmpty then { inv.setInventorySlotContents(i, one(c, Math.min(3, c.getMaxStackSize))); put += 1 }
                    } catch { case _:Throwable => }
            case _ =>
                for h <- facesAndNull.iterator.map(handler(tile, _)).find(_ != null); i <- 0 until h.getSlots do
                    try pool.find(c => h.insertItem(i, one(c, 3), true).getCount < 3).foreach { c => h.insertItem(i, one(c, 3), false); put += 1 }
                    catch { case _:Throwable => }
        }
        put
    }

    private def inventoryContracts(s:Scene, off:Offenders, placed:ItemStack, pos:BlockPos, pool:Seq[ItemStack]):Unit = {
        val who = sid(placed)
        val tile = s.world.getTileEntity(pos)
        def t[T](action:String)(body: => T):Option[T] = off.attempt(who, action)(body)
        var anyHandler = false
        for side <- facesAndNull do {
            val has = t(s"hasCapability(ITEM_HANDLER, $side)")(tile.hasCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, side)).getOrElse(false)
            val h = t(s"getCapability(ITEM_HANDLER, $side)")(tile.getCapability(CapabilityItemHandler.ITEM_HANDLER_CAPABILITY, side)).orNull
            if has && h == null then off.add(s"hasCapability is true but getCapability returns null on side $side", who)
            if h != null then {
                anyHandler = true
                t(s"item handler contract on side $side") {
                    for i <- 0 until h.getSlots do {
                        if h.getStackInSlot(i) == null then off.add(s"handler slot $i on side $side holds null", who)
                        if h.getSlotLimit(i) < 1 then off.add(s"handler slot $i on side $side has limit ${h.getSlotLimit(i)}", who)
                        if !h.insertItem(i, ItemStack.EMPTY, true).isEmpty then off.add("inserting an empty stack returns something", who)
                        if !h.extractItem(i, 0, true).isEmpty then off.add("extracting zero items returns something", who)
                        val before = h.getStackInSlot(i).copy()
                        pool.find(c => h.insertItem(i, one(c, 8), true).getCount < 8).foreach { c =>
                            val promised = h.insertItem(i, one(c, 8), true).getCount
                            val real = h.insertItem(i, one(c, 8), false).getCount
                            if promised != real then
                                off.add("simulated and real insertion disagree", s"$who side $side slot $i ${sid(c)}: simulate left $promised of 8, real left $real")
                            val simOut = h.extractItem(i, 64, true)
                            val realOut = h.extractItem(i, 64, false)
                            if simOut.getCount != realOut.getCount || (!simOut.isEmpty && !ItemStack.areItemsEqual(simOut, realOut)) then
                                off.add("simulated and real extraction disagree", s"$who side $side slot $i: simulate ${simOut.getCount}x${sid(simOut)}, real ${realOut.getCount}x${sid(realOut)}")
                            if realOut.getCount > before.getCount+(8-real) then
                                off.add("handler gave out more than was put in", s"$who side $side slot $i: inserted ${8-real}, extracted ${realOut.getCount}")
                        }
                        emptyOut(tile)
                    }
                }
            }
        }
        tile match {
            case inv:IInventory =>
                val size = t("getSizeInventory")(inv.getSizeInventory).getOrElse(0)
                // Menu-only inventories (no slot on any face, as the fabrication tables are by design) are closed to automation on purpose.
                val closed = inv match {
                    case sided:ISidedInventory => allFaces.forall(f => t(s"getSlotsForFace($f)")(sided.getSlotsForFace(f)).forall(a => a == null || a.isEmpty))
                    case _ => false
                }
                if size > 0 && !anyHandler && closed then off.remark("inventory is closed to automation on every face (menu only)", who)
                if size > 0 && !anyHandler && !closed then
                    off.add("inventory exposes no item handler capability on any side, so capability-only pipes and buses of other mods cannot see it", who)
                t("IInventory basics") {
                    if inv.getName == null || inv.getDisplayName == null then off.add("inventory has no name", who)
                    if inv.getInventoryStackLimit < 1 then off.add(s"inventory stack limit ${inv.getInventoryStackLimit}", who)
                    inv.isUsableByPlayer(s.player)
                    for f <- 0 until inv.getFieldCount do inv.getField(f)
                }
                for i <- 0 until Math.min(size, 54) do t(s"IInventory slot $i") {
                    emptyOut(tile)
                    if inv.getStackInSlot(i) == null then off.add(s"slot $i holds null", who)
                    if inv.decrStackSize(i, 1) == null || inv.removeStackFromSlot(i) == null then off.add(s"taking from empty slot $i returns null", who)
                    pool.find(c => inv.isItemValidForSlot(i, c)).foreach { c =>
                        inv.setInventorySlotContents(i, one(c, 1))
                        val held = (0 until size).map(inv.getStackInSlot).filter(st => !st.isEmpty && st.getItem == c.getItem).map(_.getCount).sum
                        if held < 1 then off.add("isItemValidForSlot accepts an item that the slot then does not keep", s"$who slot $i ${sid(c)}")
                        if held > 1 then off.add("setting one item into a slot multiplied it", s"$who slot $i ${sid(c)} -> $held")
                    }
                }
                inv match {
                    case sided:ISidedInventory => for face <- allFaces do t(s"ISidedInventory face $face") {
                        val slots = sided.getSlotsForFace(face)
                        if slots == null then off.add(s"getSlotsForFace($face) is null", who)
                        else for i <- slots do {
                            if i < 0 || i >= size then off.add(s"getSlotsForFace($face) lists slot $i outside 0..${size-1}", who)
                            else { sided.canInsertItem(i, new ItemStack(Blocks.COBBLESTONE), face); sided.canExtractItem(i, new ItemStack(Blocks.COBBLESTONE), face) }
                        }
                    }
                    case _ =>
                }
                emptyOut(tile)
            case _ =>
        }
    }

    // ---- scenario bodies ------------------------------------------------------------------------

    private def blockProbeScenario(s:Scene):Unit = {
        val off = new Offenders(s); val clock = new Clock
        val stacks = allStacks(s).filter(isBlockItem)
        s.must(stacks.nonEmpty, "no ProjectRed block items found in the item registry")
        for group <- stacks.grouped(144) if !clock.expired do {
            wipe(s)
            val placed = placeAll(s, off, group, grid(s, 2, 0))
            s.ticks(10)
            batched(s, "server block hooks", placed, 12, clock) { case (stack, pos) => probeServer(s, off, sid(stack), stack, pos, needAim = false) }
            s.ticks(6)
            for chunk <- placed.grouped(36) do
                s.client(mc => for (stack, pos) <- chunk do probeClient(mc, off, sid(stack), Block.getBlockFromItem(stack.getItem), pos))
        }
        s.note(s"probed ${stacks.size} block item variants")
        off.flush()
    }

    private def partProbeScenario(part:Int, of:Int)(s:Scene):Unit = {
        val off = new Offenders(s); val clock = new Clock
        val stacks = allStacks(s).filter(isPartItem).filter(bucket(_, of) == part)
        if stacks.isEmpty then { s.note("skipped: no multipart items in this bucket"); return }
        for group <- stacks.grouped(144) if !clock.expired do {
            wipe(s); s.creative()
            val placed = placeAll(s, off, group, grid(s, 2, 0))
            s.ticks(10)
            s.sync { for (stack, pos) <- placed do if !s.world.getTileEntity(pos).isInstanceOf[TileMultipart] then
                off.add("multipart item did not create a multipart tile", s"${sid(stack)} -> ${s.world.getBlockState(pos).getBlock.getRegistryName}") }
            batched(s, "server part hooks", placed, 12, clock) { case (stack, pos) => probeServer(s, off, sid(stack), stack, pos, needAim = true) }
            s.ticks(6)
            for chunk <- placed.grouped(36) do s.client { mc =>
                for (stack, pos) <- chunk do {
                    val block = mc.world.getBlockState(pos).getBlock
                    mc.world.getTileEntity(pos) match {
                        case tile:TileMultipart => if tile.jPartList.isEmpty then off.add("client multipart tile has no parts", sid(stack))
                        case other => off.add("client world has no multipart tile for the placed part", s"${sid(stack)} -> $other")
                    }
                    probeClient(mc, off, sid(stack), block, pos)
                }
            }
            // Harvest each part as a survival player looking at it: exactly the placed item must come back.
            s.survival(); s.hold(ItemStack.EMPTY); killLoose(s)
            batched(s, "part harvest", placed, 12, clock) { case (stack, pos) =>
                val who = sid(stack)
                for e <- s.world.getEntitiesWithinAABB(classOf[EntityItem], new net.minecraft.util.math.AxisAlignedBB(pos).grow(1.4)).asScala do e.setDead()
                if s.world.getTileEntity(pos).isInstanceOf[TileMultipart] then {
                    off.attempt(who, "harvesting in survival")(gaze(s, above(pos), into(pos))(s.player.interactionManager.tryHarvestBlock(pos)))
                    val drops = s.world.getEntitiesWithinAABB(classOf[EntityItem], new net.minecraft.util.math.AxisAlignedBB(pos).grow(1.4)).asScala.toVector.filterNot(_.isDead)
                    val same = drops.map(_.getItem).filter(sameKind(_, stack)).map(_.getCount).sum
                    if !s.world.isAirBlock(pos) then off.add("part still present after a survival harvest from above", who)
                    else if same != 1 then off.add("survival harvest of one part did not drop exactly one of its item", s"$who dropped ${drops.map(d => s"${d.getItem.getCount}x${sid(d.getItem)}").mkString("[", ",", "]")}")
                    drops.foreach(_.setDead())
                }
            }
            s.creative()
        }
        s.note(s"probed ${stacks.size} multipart item variants")
        off.flush()
    }

    /** Keys that are written but deliberately not read back: `tm` is the power conductor's time stamp. */
    private val transientKeys = Set("tm")
    /** Every leaf that differs between two saves, with its path, descending into compounds and lists (multipart `parts`). */
    private def nbtDiff(path:String, a:NBTBase, b:NBTBase):Seq[String] = (a, b) match {
        case (x, y) if x == y => Nil
        case (x:NBTTagCompound, y:NBTTagCompound) =>
            (x.getKeySet.asScala ++ y.getKeySet.asScala).toVector.distinct.sorted.filterNot(transientKeys)
                .flatMap(k => nbtDiff(if path.isEmpty then k else s"$path.$k", x.getTag(k), y.getTag(k)))
        case (x:NBTTagList, y:NBTTagList) if x.tagCount == y.tagCount =>
            (0 until x.tagCount).flatMap(i => nbtDiff(s"$path[$i]", x.get(i), y.get(i)))
        case (x, y) => Seq(s"$path: ${String.valueOf(x).take(70)} -> ${String.valueOf(y).take(70)}")
    }

    /**
     * Whether right-clicking in the air with a vanilla iron chestplate leaves two of them (one worn, one in hand). Vanilla
     * armour equips a copy and creative mode then restores the hand, so armour that does the same is not duplicating.
     */
    private def vanillaArmourDoubles(s:Scene, hand:EnumHand, sneak:Boolean):Boolean = {
        val p = s.player
        p.inventory.clear()
        p.setHeldItem(hand, new ItemStack(Items.IRON_CHESTPLATE))
        withSneak(s, sneak)(p.interactionManager.processRightClick(p, s.world, p.getHeldItem(hand), hand))
        val after = inventoryCount(s, Items.IRON_CHESTPLATE)
        p.inventory.clear()
        after > 1
    }

    private def itemUseScenario(survival:Boolean)(s:Scene):Unit = {
        val off = new Offenders(s); val clock = new Clock
        val stacks = allStacks(s)
        val firsts = s.sync(prItems.map(i => sid(variants(i).head)).toSet)
        if survival then s.survival() else s.creative()
        val target = s.at(0, 0, 0)
        def reset():Unit = {
            val w = s.world; val p = s.player
            if p.openContainer ne p.inventoryContainer then p.closeScreen()
            p.resetActiveHand(); p.inventory.clear(); p.inventory.setItemStack(ItemStack.EMPTY)
            for dx <- -1 to 1; dz <- -1 to 1; dy <- 3 to 0 by -1 do {
                val pos = target.add(dx, dy, dz)
                // Parts go through the multipart API so the client is told about each removal: a raw block swap followed by
                // a new part in the same tick leaves the client stacking parts and misreading the unframed part update stream.
                var guard = 0
                while guard < 32 && (w.getTileEntity(pos) match {
                    case mp:TileMultipart if mp.partList.nonEmpty => (try { mp.remPart(mp.partList.head); true } catch { case _:Throwable => false })
                    case _ => false
                }) do guard += 1
                if !w.isAirBlock(pos) then { w.removeTileEntity(pos); w.setBlockState(pos, Blocks.AIR.getDefaultState, 2) }
            }
            w.setBlockState(target, Blocks.STONE.getDefaultState, 2)
            for e <- w.getEntitiesWithinAABB(classOf[Entity], Arena.bounds(s.origin).grow(8, 40, 8)).asScala.toVector if !e.isInstanceOf[EntityPlayer] do e.setDead()
        }
        val mode = if survival then "survival" else "creative"
        batched(s, s"item use in $mode", stacks, 6, clock) { stack =>
            val who = sid(stack)
            val full = firsts.contains(who)
            val stances = for hand <- (if full then Seq(EnumHand.MAIN_HAND, EnumHand.OFF_HAND) else Seq(EnumHand.MAIN_HAND));
                sneak <- (if full then Seq(false, true) else Seq(false)); onBlock <- Seq(true, false) yield (hand, sneak, onBlock)
            for (hand, sneak, onBlock) <- stances do {
                val stance = s"$mode, ${if hand == EnumHand.MAIN_HAND then "main hand" else "off hand"}${if sneak then ", sneaking" else ""}, ${if onBlock then "on stone" else "in the air"}"
                off.attempt(who, s"preparing ($stance)")(reset())
                val n = Math.max(1, Math.min(2, stack.getMaxStackSize))
                s.player.setHeldItem(hand, one(stack, n))
                off.attempt(who, s"right-click ($stance)") {
                    withSneak(s, sneak) {
                        val im = s.player.interactionManager
                        if onBlock then im.processRightClickBlock(s.player, s.world, s.player.getHeldItem(hand), hand, target, EnumFacing.UP, .5f, 1f, .5f)
                        else im.processRightClick(s.player, s.world, s.player.getHeldItem(hand), hand)
                    }
                }
                val after = off.attempt(who, s"counting items ($stance)") {
                    inventoryCount(s, stack.getItem)+s.world.getEntitiesWithinAABB(classOf[EntityItem], Arena.bounds(s.origin).grow(8, 40, 8)).asScala
                        .filterNot(_.isDead).map(_.getItem).filter(_.getItem == stack.getItem).map(_.getCount).sum
                }.getOrElse(0)
                if after > n then {
                    val likeVanilla = !onBlock && stack.getItem.isInstanceOf[net.minecraft.item.ItemArmor] && after == n+1 &&
                        off.attempt(who, s"vanilla armour control ($stance)") { reset(); vanillaArmourDoubles(s, hand, sneak) }.contains(true)
                    if likeVanilla then off.remark(s"armour equips a copy while the hand keeps its item, exactly as a vanilla iron chestplate does ($stance)", who)
                    else off.add(s"right-click duplicated the item ($stance)", s"$who $n -> $after")
                }
            }
            off.attempt(who, "cleaning up")(reset())
        }
        s.sync { s.player.inventory.clear(); if s.player.openContainer ne s.player.inventoryContainer then s.player.closeScreen() }
        s.creative(); s.home()
        off.flush()
    }

    private def recipeScenario(part:Int, of:Int)(s:Scene):Unit = {
        val off = new Offenders(s); val clock = new Clock
        val recipes = s.sync(prRecipes).filter(r => Math.floorMod(String.valueOf(r.getRegistryName).hashCode, of) == part)
        s.note(s"${recipes.size} crafting recipes with a ProjectRed output in this part")
        batched(s, "recipe conflicts", recipes, 4, clock)(recipeWinsOwnGrid(s, off))
        off.flush()
    }

    private val oreNames:Seq[(String, () => ItemStack)] = Seq(
        "ingotCopper" -> (() => PartDefs.COPPERINGOT.makeStack), "ingotTin" -> (() => PartDefs.TININGOT.makeStack),
        "ingotSilver" -> (() => PartDefs.SILVERINGOT.makeStack), "ingotRedAlloy" -> (() => PartDefs.REDINGOT.makeStack),
        "ingotElectrotineAlloy" -> (() => PartDefs.ELECTROTINEINGOT.makeStack), "dustElectrotine" -> (() => PartDefs.ELECTROTINE.makeStack),
        "gemRuby" -> (() => PartDefs.RUBY.makeStack), "gemSapphire" -> (() => PartDefs.SAPPHIRE.makeStack), "gemPeridot" -> (() => PartDefs.PERIDOT.makeStack),
        "oreRuby" -> (() => OreDefs.ORERUBY.makeStack), "oreSapphire" -> (() => OreDefs.ORESAPPHIRE.makeStack), "orePeridot" -> (() => OreDefs.OREPERIDOT.makeStack),
        "oreCopper" -> (() => OreDefs.ORECOPPER.makeStack), "oreTin" -> (() => OreDefs.ORETIN.makeStack), "oreSilver" -> (() => OreDefs.ORESILVER.makeStack),
        "oreElectrotine" -> (() => OreDefs.OREELECTROTINE.makeStack),
        "blockRuby" -> (() => DecorativeStoneDefs.RUBYBLOCK.makeStack), "blockSapphire" -> (() => DecorativeStoneDefs.SAPPHIREBLOCK.makeStack),
        "blockPeridot" -> (() => DecorativeStoneDefs.PERIDOTBLOCK.makeStack), "blockCopper" -> (() => DecorativeStoneDefs.COPPERBLOCK.makeStack),
        "blockTin" -> (() => DecorativeStoneDefs.TINBLOCK.makeStack), "blockSilver" -> (() => DecorativeStoneDefs.SILVERBLOCK.makeStack),
        "blockElectrotine" -> (() => DecorativeStoneDefs.ELECTROTINEBLOCK.makeStack),
        "stoneMarble" -> (() => DecorativeStoneDefs.MARBLE.makeStack), "stoneBasalt" -> (() => DecorativeStoneDefs.BASALT.makeStack))
    private def oreNamesOf(stack:ItemStack):Seq[String] = OreDictionary.getOreIDs(stack).map(OreDictionary.getOreName).toVector

    private def representatives:Seq[(String, ItemStack)] = Seq(
        "red alloy wire" -> Some(WireDef.RED_ALLOY.makeStack), "gate" -> firstVariant("projectred-integration:gate"),
        "lantern" -> firstVariant("projectred-illumination:lantern"), "tube" -> firstVariant("projectred-transportation:pipe"),
        "framed wire" -> firstVariant("projectred-transmission:framed_wire"),
        "frame" -> named("projectred-relocation:frame"), "project bench" -> named("projectred-expansion:machine2", 10),
        "block breaker" -> named("projectred-expansion:machine2", 0), "inductive furnace" -> named("projectred-expansion:machine1", 0),
        "lamp" -> named("projectred-illumination:lamp", 3), "barrel" -> named("projectred-exploration:barrel"),
        "marble wall" -> named("projectred-exploration:stone_wall", 0)).collect { case (n, Some(st)) => (n, st) }

    // ---- scenarios ------------------------------------------------------------------------------

    val scenarios:Seq[Scenario] = Seq(
        scenario("pack: every ProjectRed item variant has a name, sane limits, ore lookups and an NBT round trip") { s =>
            val off = new Offenders(s); val clock = new Clock
            val stacks = allStacks(s)
            s.must(stacks.size > 50, s"only ${stacks.size} ProjectRed item variants found; registry enumeration is broken")
            batched(s, "item basics", stacks, 60, clock)(itemBasics(off))
            s.sync { for item <- prItems; tab <- CreativeTabs.CREATIVE_TAB_ARRAY if tab != null do
                off.attempt(String.valueOf(item.getRegistryName), s"getSubItems(${tab.getTabLabel})")(item.getSubItems(tab, NonNullList.create[ItemStack]())) }
            s.note(s"${stacks.size} item variants of ${s.sync(prItems.size)} ProjectRed items checked")
            off.flush()
        },

        scenario("pack: every ProjectRed item variant shows tooltips and a real item model on the client") { s =>
            val off = new Offenders(s); val clock = new Clock
            val stacks = allStacks(s)
            val groups = stacks.grouped(40)
            var done = 0
            while groups.hasNext && !clock.expired do { val g = groups.next(); s.client(mc => g.foreach(itemClient(mc, off))); done += g.size }
            if done < stacks.size then s.note(s"time budget reached, ${stacks.size-done} variants not covered")
            s.note(s"client language ${s.client(mc => mc.getLanguageManager.getCurrentLanguage.getLanguageCode)}")
            off.flush()
        },

        scenario("pack: every ProjectRed item variant shift-clicks into a vanilla chest and back unchanged") { s =>
            val off = new Offenders(s); val clock = new Clock
            val stacks = allStacks(s)
            val chestPos = s.at(0, 0, 0)
            s.set(chestPos, Blocks.CHEST)
            s.ticks(2)
            val cont = s.open(chestPos)
            var closed = false
            batched(s, "chest transfer", stacks, 20, clock) { stack =>
                val who = sid(stack); val p = s.player
                if p.openContainer ne cont then closed = true
                else off.attempt(who, "moving through a chest container") {
                    val chest = s.world.getTileEntity(chestPos).asInstanceOf[IInventory]
                    p.inventory.clear(); chest.clear()
                    val probe = one(stack, Math.max(1, Math.min(3, stack.getMaxStackSize)))
                    p.inventory.setInventorySlotContents(0, probe.copy())
                    cont.detectAndSendChanges()
                    val slots = cont.inventorySlots.asScala
                    val from = slots.indexWhere(sl => (sl.inventory eq p.inventory) && sl.getSlotIndex == 0)
                    cont.slotClick(from, 0, ClickType.QUICK_MOVE, p)
                    val inChest = (0 until chest.getSizeInventory).map(chest.getStackInSlot).filterNot(_.isEmpty)
                    if inChest.size != 1 || !ItemStack.areItemStacksEqual(inChest.head, probe) then
                        off.add("shift-click into a chest did not move the stack intact", s"$who chest holds ${inChest.map(st => s"${st.getCount}x${sid(st)}").mkString("[", ",", "]")}")
                    else {
                        val back = slots.indexWhere(sl => !(sl.inventory eq p.inventory) && sl.getHasStack)
                        cont.slotClick(back, 0, ClickType.QUICK_MOVE, p)
                        val mine = (0 until p.inventory.getSizeInventory).map(p.inventory.getStackInSlot).filterNot(_.isEmpty)
                        if mine.size != 1 || !ItemStack.areItemStacksEqual(mine.head, probe) then
                            off.add("shift-click out of a chest did not return the stack intact", s"$who player holds ${mine.map(st => s"${st.getCount}x${sid(st)}").mkString("[", ",", "]")}")
                    }
                    p.inventory.clear(); chest.clear(); cont.detectAndSendChanges()
                }
            }
            s.check(!closed, "the chest container closed during the sweep; later variants were not moved")
            s.close()
            off.flush()
        },

        scenario("pack: every ProjectRed item variant keeps its data when dropped and picked up") { s =>
            val off = new Offenders(s); val clock = new Clock
            val stacks = allStacks(s)
            batched(s, "drop and pick up", stacks, 30, clock) { stack =>
                val who = sid(stack); val p = s.player
                off.attempt(who, "dropping and picking up") {
                    p.inventory.clear()
                    // Retired items are converted by the legacy migration the moment they enter the world; compare against that.
                    val probe = mrtjp.projectred.core.LegacySaveMigration.item(one(stack))
                    if !ItemStack.areItemStacksEqual(probe, one(stack)) then
                        off.remark("retired item, converted by the legacy migration before the drop", s"$who -> ${sid(probe)}")
                    val entity = p.dropItem(probe.copy(), false)
                    if entity == null then off.remark("dropItem produced no entity (toss cancelled by another mod?)", who)
                    else {
                        if !ItemStack.areItemStacksEqual(entity.getItem, probe) then off.add("the dropped item entity holds a different stack", s"$who -> ${sid(entity.getItem)} ${entity.getItem.getTagCompound}")
                        entity.setNoPickupDelay()
                        entity.onCollideWithPlayer(p)
                        val mine = (0 until p.inventory.getSizeInventory).map(p.inventory.getStackInSlot).filterNot(_.isEmpty)
                        if mine.isEmpty then off.remark("not picked up on contact (pickup intercepted?)", who)
                        else if !mine.exists(ItemStack.areItemStacksEqual(_, probe)) then
                            off.add("the stack picked up differs from the one dropped", s"$who -> ${mine.map(st => s"${st.getCount}x${sid(st)} ${st.getTagCompound}").mkString("[", ",", "]")}")
                        entity.setDead()
                    }
                    p.inventory.clear()
                }
            }
            killLoose(s)
            off.flush()
        },

        scenario("pack: every ProjectRed block item places in survival and harvests with a diamond pickaxe without duplicating") { s =>
            val off = new Offenders(s); val clock = new Clock
            val stacks = allStacks(s).filter(isBlockItem)
            val pos = s.at(0, 0, 0)
            s.survival()
            // Calibrate: some packs neuter vanilla tools. Only demand a drop if stone gives cobble here.
            s.set(pos, Blocks.STONE); s.hold(new ItemStack(Items.DIAMOND_PICKAXE)); s.break(pos); s.ticks(1)
            val pickaxeWorks = looseItems(s).nonEmpty
            if !pickaxeWorks then s.note("a diamond pickaxe harvests nothing from vanilla stone in this pack; presence of drops is not asserted")
            killLoose(s)
            batched(s, "place and harvest", stacks, 4, clock) { stack =>
                val who = sid(stack); val w = s.world
                for dx <- -1 to 1; dz <- -1 to 1; dy <- 2 to 0 by -1 do { val q = pos.add(dx, dy, dz); if !w.isAirBlock(q) then { w.removeTileEntity(q); w.setBlockToAir(q) } }
                for e <- w.getEntitiesWithinAABB(classOf[Entity], Arena.bounds(s.origin).grow(8, 40, 8)).asScala.toVector if !e.isInstanceOf[EntityPlayer] do e.setDead()
                s.player.inventory.clear()
                val result = off.attempt(who, "placing in survival")(s.place(one(stack), pos.down(), EnumFacing.UP))
                if result.isDefined then {
                    if w.isAirBlock(pos) then off.add(s"block item could not be placed on a stone floor in survival", s"$who (${result.get})")
                    else {
                        if !s.player.getHeldItemMainhand.isEmpty then off.add("survival placement did not consume the item", who)
                        s.hold(new ItemStack(Items.DIAMOND_PICKAXE))
                        off.attempt(who, "harvesting with a diamond pickaxe")(s.player.interactionManager.tryHarvestBlock(pos))
                        if !w.isAirBlock(pos) then off.add("block still present after harvesting with a diamond pickaxe", who)
                        val drops = w.getEntitiesWithinAABB(classOf[EntityItem], Arena.bounds(s.origin).grow(8, 40, 8)).asScala.toVector.filterNot(_.isDead).map(_.getItem.copy())
                        val text = drops.map(d => s"${d.getCount}x${sid(d)}").mkString("[", ",", "]")
                        val same = countOf(drops, stack.getItem)+inventoryCount(s, stack.getItem)
                        if same > 1 then off.add("one placed block came back as more than one", s"$who dropped $text")
                        if pickaxeWorks && drops.isEmpty && inventoryCount(s, stack.getItem) == 0 then off.add("harvest with a diamond pickaxe dropped nothing", who)
                    }
                }
                if !w.isAirBlock(pos) then { w.removeTileEntity(pos); w.setBlockToAir(pos) }
            }
            killLoose(s); s.creative()
            off.flush()
        },

        scenario("pack: probe, pick-block, drop and model hooks work on every placed ProjectRed block variant")(blockProbeScenario),
        scenario("pack: probe, pick-block, model and harvest hooks work on every placed ProjectRed multipart (part 1 of 2)")(partProbeScenario(0, 2)),
        scenario("pack: probe, pick-block, model and harvest hooks work on every placed ProjectRed multipart (part 2 of 2)")(partProbeScenario(1, 2)),

        scenario("pack: ProjectRed block states tolerate any metadata and render without their tile") { s =>
            val off = new Offenders(s)
            val blocks = s.sync(prBlocks)
            val nowhere = s.at(0, 6, 0) // air: what an async mapper sees when the tile is gone or not yet loaded
            s.sync {
                for block <- blocks do {
                    val who = String.valueOf(block.getRegistryName)
                    def t[T](action:String)(body: => T):Option[T] = off.attempt(who, action)(body)
                    for meta <- 0 to 15 do t(s"getStateFromMeta($meta)")(block.getStateFromMeta(meta))
                    t("getLocalizedName")(block.getLocalizedName).foreach(n => if rawName(n) then off.remark("block has no localized name of its own (fallback name in maps/probes)", s"$who='$n'"))
                    for state <- block.getBlockState.getValidStates.asScala do {
                        val st = s"$who[${block.getMetaFromState(state)}]"
                        def u[T](action:String)(body: => T):Option[T] = off.attempt(st, action)(body)
                        u("getMetaFromState round trip")(block.getStateFromMeta(block.getMetaFromState(state)))
                        u("state-only queries") { state.getMaterial; state.isOpaqueCube; state.isFullCube; state.getLightValue; state.getLightOpacity
                            state.getRenderType; state.canProvidePower; state.getPushReaction; block.damageDropped(state); block.getHarvestTool(state) }
                        u("getActualState without its tile")(state.getActualState(s.world, nowhere))
                        u("getExtendedState without its tile")(block.getExtendedState(state, s.world, nowhere))
                        u("getBoundingBox without its tile")(state.getBoundingBox(s.world, nowhere))
                        u("getCollisionBoundingBox without its tile")(state.getCollisionBoundingBox(s.world, nowhere))
                        u("getLightValue without its tile")(state.getLightValue(s.world, nowhere))
                        u("getMapColor without its tile")(state.getMapColor(s.world, nowhere))
                    }
                }
            }
            s.client { mc =>
                val dispatcher = mc.getBlockRendererDispatcher
                val there = nowhere
                for block <- blocks; state <- block.getBlockState.getValidStates.asScala do {
                    val who = s"${block.getRegistryName}[${block.getMetaFromState(state)}]"
                    def t[T](action:String)(body: => T):Option[T] = off.attempt(who, "client "+action)(body)
                    for model <- t("getModelForState")(dispatcher.getModelForState(state)) do {
                        for face <- facesAndNull do t(s"getQuads(plain state, $face)")(model.getQuads(state, face, 0L))
                        t("getParticleTexture")(model.getParticleTexture).foreach(sp => if sp == null then off.add("model has no particle texture", who))
                        for ext <- t("getExtendedState without its tile")(block.getExtendedState(state, mc.world, there)); face <- facesAndNull do
                            t(s"getQuads(extended state without tile, $face)")(model.getQuads(ext, face, 0L))
                    }
                    t("getActualState without its tile")(state.getActualState(mc.world, there))
                    t("getMapColor without its tile")(state.getMapColor(mc.world, there))
                    t("IBlockColor with null world")(mc.getBlockColors.colorMultiplier(state, null, null, 0))
                    t("IBlockColor without its tile")(mc.getBlockColors.colorMultiplier(state, mc.world, there, 0))
                }
            }
            s.note(s"${blocks.size} ProjectRed blocks: ${blocks.map(_.getRegistryName).mkString(", ")}")
            off.flush()
        },

        scenario("pack: ProjectRed crafting recipes win their own crafting grid (part 1 of 3)")(recipeScenario(0, 3)),
        scenario("pack: ProjectRed crafting recipes win their own crafting grid (part 2 of 3)")(recipeScenario(1, 3)),
        scenario("pack: ProjectRed crafting recipes win their own crafting grid (part 3 of 3)")(recipeScenario(2, 3)),

        scenario("pack: smelting with ProjectRed inputs or outputs resolves, and items without any recipe are listed") { s =>
            val off = new Offenders(s)
            val stacks = allStacks(s)
            s.sync {
                val furnace = FurnaceRecipes.instance
                val smelting = furnace.getSmeltingList.asScala.toVector
                for (in, out) <- smelting if isPR(in) || isPR(out) do off.attempt(s"${sid(in)} -> ${sid(out)}", "resolving a smelting recipe") {
                    val got = furnace.getSmeltingResult(normal(in))
                    if got.isEmpty then off.add("registered smelting input gives nothing in a furnace", s"${sid(in)} -> ${sid(out)}")
                    else if !(got.getItem == out.getItem && got.getItemDamage == out.getItemDamage) && oreNamesOf(got).intersect(oreNamesOf(normal(out))).isEmpty then
                        off.add("smelting is shadowed by a different result", s"${sid(in)} registered -> ${sid(out)}, furnace gives ${sid(got)}")
                }
                for (name, make) <- Seq("ruby ore" -> (() => OreDefs.ORERUBY.makeStack), "sapphire ore" -> (() => OreDefs.ORESAPPHIRE.makeStack),
                    "peridot ore" -> (() => OreDefs.OREPERIDOT.makeStack), "copper ore" -> (() => OreDefs.ORECOPPER.makeStack),
                    "tin ore" -> (() => OreDefs.ORETIN.makeStack), "silver ore" -> (() => OreDefs.ORESILVER.makeStack),
                    "electrotine ore" -> (() => OreDefs.OREELECTROTINE.makeStack)) do
                    off.attempt(name, "smelting")(if furnace.getSmeltingResult(make()).isEmpty then off.add("ProjectRed ore does not smelt in a furnace", name))
                // Items a survival player can never obtain by crafting or smelting, for review.
                val outputs = mutable.Set.empty[String]; val wild = mutable.Set.empty[Item]
                def record(o:ItemStack):Unit = if o != null && !o.isEmpty then { if o.getItemDamage == OreDictionary.WILDCARD_VALUE then wild += o.getItem else outputs += sid(o) }
                for r <- ForgeRegistries.RECIPES.getValuesCollection.asScala do try record(r.getRecipeOutput) catch { case _:Throwable => }
                smelting.foreach { case (_, out) => record(out) }
                val orphans = stacks.filterNot(st => outputs.contains(sid(st)) || wild.contains(st.getItem)).map(sid)
                for chunk <- orphans.grouped(45) do s.note(s"no crafting or smelting recipe produces: ${chunk.mkString(", ")}")
                s.note(s"${orphans.size} of ${stacks.size} variants have no crafting/smelting recipe (ores, loot, dynamic and machine-made items are expected here)")
                for r <- prRecipes; i <- r.getIngredients.asScala if (i ne Ingredient.EMPTY) && i.getMatchingStacks.isEmpty do
                    off.remark("recipe has an ingredient nothing in this pack satisfies", String.valueOf(r.getRegistryName))
            }
            off.flush()
        },

        scenario("pack: ProjectRed metals, gems, ores and storage blocks carry the conventional ore dictionary names") { s =>
            s.sync {
                for (name, make) <- oreNames do {
                    val stack = make()
                    val names = oreNamesOf(stack)
                    if !names.contains(name) then s.failures += s"${sid(stack)} is not registered as $name (it has ${names.mkString("[", ",", "]")})"
                    val others = OreDictionary.getOres(name).asScala.filterNot(isPR).map(sid)
                    s.note(s"$name: ${if others.isEmpty then "no other mod provides it" else "also " + others.take(6).mkString(", ")}")
                }
                s.note(s"silicon ${sid(PartDefs.SILICON.makeStack)} ore names: ${oreNamesOf(PartDefs.SILICON.makeStack).mkString("[", ",", "]")} (other mods use itemSilicon)")
                for id <- Seq("projectred-exploration:raw_tin", "projectred-exploration:raw_silver", "projectred-exploration:raw_tin_block", "projectred-exploration:raw_silver_block");
                    st <- named(id) do s.note(s"$id ore names: ${oreNamesOf(st).mkString("[", ",", "]")}")
            }
        },

        scenario("pack: ProjectRed recipes accept another mod's ingot, gem, dust or block under the same ore name") { s =>
            val off = new Offenders(s)
            s.sync {
                val recipes = prRecipes
                for (name, make) <- oreNames do {
                    val own = make()
                    OreDictionary.getOres(name).asScala.filterNot(isPR).headOption.map(normal) match {
                        case None => s.note(s"skipped: no other mod registers $name")
                        case Some(foreign) =>
                            var users = 0
                            for r <- recipes do off.attempt(String.valueOf(r.getRegistryName), "testing ingredients") {
                                for i <- r.getIngredients.asScala if (i ne Ingredient.EMPTY) && i.apply(own) do {
                                    users += 1
                                    if !i.apply(foreign) then off.remark(s"recipe takes ProjectRed's own $name item only (concrete ingredient, as in the 1.21 recipes), not ${sid(foreign)} under the same ore name", String.valueOf(r.getRegistryName))
                                }
                            }
                            s.note(s"$name: $users ProjectRed recipe ingredients checked against ${sid(foreign)}")
                    }
                }
            }
            off.flush()
        },

        scenario("pack: ProjectRed inventories honour the item handler and IInventory contracts on every side") { s =>
            val off = new Offenders(s); val clock = new Clock
            val placed = placeAll(s, off, allStacks(s).filter(isBlockItem), grid(s, 2, 0))
            s.ticks(5)
            val withInventory = s.sync(placed.filter { case (_, pos) => hasInventory(s.world.getTileEntity(pos)) })
            s.must(withInventory.nonEmpty, "no ProjectRed block with an inventory was found")
            val pool = s.sync(candidates)
            batched(s, "inventory contracts", withInventory, 1, clock) { case (stack, pos) =>
                off.attempt(sid(stack), "inventory contract sweep")(inventoryContracts(s, off, stack, pos, pool))
            }
            s.note(s"inventories checked: ${withInventory.map(p => sid(p._1)).mkString(", ")}")
            s.sync(withInventory.foreach { case (_, pos) => emptyOut(s.world.getTileEntity(pos)) })
            off.flush()
        },

        scenario("pack: vanilla hoppers and comparators work against every ProjectRed inventory") { s =>
            val off = new Offenders(s)
            val cells = for x <- -10 to 10 by 3; z <- -9 to 9 by 3 yield s.at(x, 1, z)
            val candidatesAll = allStacks(s).filter(isBlockItem)
            // Find the inventory blocks first on a throwaway grid, then rebuild them raised with room below.
            val trial = placeAll(s, off, candidatesAll, grid(s, 2, 0))
            val inventoryStacks = s.sync(trial.filter { case (_, pos) => hasInventory(s.world.getTileEntity(pos)) }.map(_._1))
            wipe(s)
            val placed = placeAll(s, off, inventoryStacks.take(cells.size), cells, raised = true)
            s.must(placed.nonEmpty, "no ProjectRed block with an inventory could be placed")
            val pool = s.sync(candidates)
            val cobble = new ItemStack(Blocks.COBBLESTONE)
            // A comparator reading each machine, and a hopper on top holding eight of something.
            val plan = s.sync {
                for (stack, pos) <- placed yield {
                    val w = s.world
                    w.setBlockState(pos.north().down(), Blocks.STONE.getDefaultState, 3)
                    off.attempt(sid(stack), "placing a comparator next to it")(w.setBlockState(pos.north(),
                        Blocks.UNPOWERED_COMPARATOR.getDefaultState.withProperty(BlockHorizontal.FACING, EnumFacing.SOUTH), 3))
                    val tile = w.getTileEntity(pos)
                    val chosen = off.attempt(sid(stack), "simulating insertion from above")(pool.find(c => accepts(tile, EnumFacing.UP, one(c, 1)))).flatten
                    val item = chosen.getOrElse(cobble)
                    w.setBlockState(pos.up(), Blocks.HOPPER.getDefaultState.withProperty(BlockHopper.FACING, EnumFacing.DOWN), 3)
                    w.getTileEntity(pos.up()) match { case h:TileEntityHopper => h.setInventorySlotContents(0, one(item, 8)); case _ => }
                    (stack, pos, item, chosen.isDefined)
                }
            }
            s.ticks(70)
            s.sync {
                for (stack, pos, item, expected) <- plan do off.attempt(sid(stack), "reading the hopper above") {
                    val left = s.world.getTileEntity(pos.up()) match {
                        case h:TileEntityHopper => (0 until h.getSizeInventory).map(h.getStackInSlot).filter(_.getItem == item.getItem).map(_.getCount).sum
                        case _ => -1
                    }
                    if left >= 0 then {
                        if expected && left == 8 then off.add("accepts the item from above in simulation, but a hopper on top moved nothing in 70 ticks", s"${sid(stack)} <- ${sid(item)}")
                        if !expected && left < 8 then off.add("refuses every test item from above in simulation, yet a hopper on top pushed items in", s"${sid(stack)} <- ${8-left}x${sid(item)}")
                    }
                    if s.world.getBlockState(pos.north()).getBlock != Blocks.UNPOWERED_COMPARATOR && s.world.getBlockState(pos.north()).getBlock != Blocks.POWERED_COMPARATOR then
                        off.add("the comparator beside it did not stay in place", sid(stack))
                    s.world.removeTileEntity(pos.up()); s.world.setBlockToAir(pos.up())
                }
            }
            killLoose(s)
            // Now pull: seed the machine, swap its support for a hopper and see whether items come out as simulated.
            val pulls = s.sync {
                for (stack, pos, _, _) <- plan yield {
                    val tile = s.world.getTileEntity(pos)
                    off.attempt(sid(stack), "seeding its inventory") { emptyOut(tile); seed(tile, pool) }
                    val could = off.attempt(sid(stack), "simulating extraction from below")(extractable(tile, EnumFacing.DOWN)).getOrElse(false)
                    s.world.setBlockState(pos.down(), Blocks.HOPPER.getDefaultState.withProperty(BlockHopper.FACING, EnumFacing.DOWN), 3)
                    (stack, pos, could)
                }
            }
            s.ticks(70)
            s.sync {
                for (stack, pos, could) <- pulls do off.attempt(sid(stack), "reading the hopper below") {
                    val tile = s.world.getTileEntity(pos)
                    val got = s.world.getTileEntity(pos.down()) match {
                        case h:TileEntityHopper => (0 until h.getSizeInventory).map(h.getStackInSlot).filterNot(_.isEmpty)
                        case _ => Seq.empty
                    }
                    if tile == null then off.add("the machine's tile vanished while a hopper pulled from it", sid(stack))
                    else {
                        val canNow = extractable(tile, EnumFacing.DOWN)
                        if could && canNow && got.isEmpty then off.add("offers items on its bottom face in simulation, but a hopper below pulled nothing in 70 ticks", sid(stack))
                        if !could && got.nonEmpty then off.add("offers nothing on its bottom face in simulation, yet a hopper below pulled items out", s"${sid(stack)} -> ${got.map(sid).mkString(",")}")
                    }
                    off.remark("hopper below pulled", s"${sid(stack)}=${got.map(g => s"${g.getCount}x${sid(g)}").mkString("[", ",", "]")}")
                    s.world.getTileEntity(pos.down()) match { case h:TileEntityHopper => h.clear(); case _ => }
                    if tile != null then emptyOut(tile)
                }
            }
            off.flush()
        },

        scenario("pack: other mods' wrenches, screwdrivers and hammers neither crash nor eat ProjectRed blocks and parts") { s =>
            val off = new Offenders(s); val clock = new Clock
            val tools = s.sync {
                val found = ForgeRegistries.ITEMS.getValuesCollection.asScala.filter { i =>
                    val n = i.getRegistryName
                    n != null && !isPR(n) && Seq("wrench", "screwdriver", "hammer").exists(n.getPath.contains)
                }.toVector.sortBy(_.getRegistryName.toString)
                // one per mod first, so eight slots cover eight different behaviours
                val perMod = found.groupBy(_.getRegistryName.getNamespace).toVector.sortBy(_._1).map(_._2.head)
                (perMod ++ found.filterNot(perMod.contains)).take(8).map(i => variants(i).head)
            }
            if tools.isEmpty then { s.note("skipped: no item named wrench/screwdriver/hammer from another mod is installed"); () }
            else {
                s.note(s"tools used: ${tools.map(sid).mkString(", ")}")
                val fixtures = s.sync(representatives)
                val spots = fixtures.zipWithIndex.map { case ((name, stack), i) => (name, stack, s.at(-10+2*i, 0, 0)) }
                def ensure(stack:ItemStack, pos:BlockPos):Boolean = {
                    if s.world.isAirBlock(pos) then { s.player.inventory.clear(); s.place(one(stack), pos.down(), EnumFacing.UP) }
                    !s.world.isAirBlock(pos)
                }
                val work = for tool <- tools; spot <- spots yield (tool, spot)
                batched(s, "wrench sweep", work, 2, clock) { case (tool, (name, stack, pos)) =>
                    val who = s"${sid(tool)} on $name"
                    for sneak <- Seq(false, true); fromSide <- Seq(false, true) do off.attempt(who, s"right-click${if sneak then " (sneaking)" else ""}") {
                        for e <- s.world.getEntitiesWithinAABB(classOf[EntityItem], Arena.bounds(s.origin).grow(8, 40, 8)).asScala do e.setDead()
                        if !ensure(stack, pos) then off.remark("fixture could not be placed", name)
                        else {
                            val before = s.world.getBlockState(pos).getBlock
                            s.player.inventory.clear()
                            s.hold(tool)
                            val eye = if fromSide then new Vec3d(pos.getX+.5, pos.getY+.6, pos.getZ-1.5) else above(pos)
                            val tgt = if fromSide then new Vec3d(pos.getX+.5, pos.getY+.4, pos.getZ+.5) else into(pos)
                            s.useLooking(eye, tgt, sneak)
                            if s.player.openContainer ne s.player.inventoryContainer then s.player.closeScreen()
                            val now = s.world.getBlockState(pos).getBlock
                            val dropped = s.world.getEntitiesWithinAABB(classOf[EntityItem], Arena.bounds(s.origin).grow(8, 40, 8)).asScala.toVector.filterNot(_.isDead).map(_.getItem.copy())
                            val recovered = countOf(dropped, stack.getItem)+inventoryCount(s, stack.getItem)
                            if now != before then {
                                if s.world.isAirBlock(pos) && recovered == 0 then off.add("tool removed the block or part without giving its item back", who)
                                else if !s.world.isAirBlock(pos) then off.remark("tool turned the block into another block", s"$who -> ${now.getRegistryName}")
                                else off.remark("tool dismantled it and returned the item", who)
                            }
                            else if recovered > 0 then off.add("tool produced the item while the block or part is still standing (duplication)", s"$who +$recovered")
                            if recovered > 1 then off.add("tool returned more than one item for one block or part", s"$who x$recovered")
                            s.player.inventory.clear()
                        }
                    }
                }
                killLoose(s)
            }
            off.flush()
        },

        scenario("pack: TNT beside wires, gates, lamps and loaded machines blows them up without duplicating anything") { s =>
            val off = new Offenders(s)
            for x <- -4 to 4; z <- -4 to 4 do s.set(s.at(x, 0, z), Blocks.OBSIDIAN)
            val fixtures = s.sync(representatives)
            val ring = Seq((-1, -1), (0, -1), (1, -1), (-1, 0), (1, 0), (-1, 1), (0, 1), (1, 1), (-2, 0), (2, 0), (0, -2), (0, 2))
            val placed = placeAll(s, off, fixtures.map(_._2), ring.map { case (x, z) => s.at(x, 1, z) })
            s.ticks(3)
            val loaded = s.sync {
                var cobble = 0
                for (stack, pos) <- placed do s.world.getTileEntity(pos) match {
                    case inv:IInventory if !stack.getItem.getRegistryName.getPath.contains("barrel") =>
                        (0 until inv.getSizeInventory).find(i => inv.isItemValidForSlot(i, new ItemStack(Blocks.COBBLESTONE))).foreach { i =>
                            off.attempt(sid(stack), "loading cobblestone") { inv.setInventorySlotContents(i, new ItemStack(Blocks.COBBLESTONE, 5)); cobble += 5 }
                        }
                    case _ =>
                }
                cobble
            }
            killLoose(s)
            s.set(s.at(0, 1, 0), Blocks.TNT)
            s.set(s.at(0, 2, 0), Blocks.REDSTONE_BLOCK)
            s.ticks(10)
            s.eventually(200, "the TNT to go off")(s.entities[EntityTNTPrimed].isEmpty && s.block(s.at(0, 1, 0)) != Blocks.TNT)
            s.ticks(6)
            val drops = looseItems(s)
            s.sync {
                for (stack, _) <- placed.distinctBy(p => p._1.getItem) do {
                    val put = placed.count(_._1.getItem == stack.getItem)
                    val standing = placed.count { case (st, pos) => st.getItem == stack.getItem && !s.world.isAirBlock(pos) }
                    val dropped = countOf(drops, stack.getItem)
                    if standing+dropped > put then off.add("explosion left more of an item than was placed", s"${sid(stack)} placed $put, standing $standing, dropped $dropped")
                    off.remark("after the explosion", s"${sid(stack)}: standing $standing, dropped $dropped of $put")
                }
                val cobbleOut = countOf(drops, Item.getItemFromBlock(Blocks.COBBLESTONE))
                if cobbleOut > loaded then off.add("explosion duplicated machine contents", s"loaded $loaded cobblestone, found $cobbleOut")
            }
            off.flush()
        },

        scenario("pack: sticky pistons push and pull every ProjectRed block without duplicating, deleting or resetting it") { s =>
            val off = new Offenders(s); val clock = new Clock
            val stacks = allStacks(s).filter(isBlockItem)
            val lanes = for x0 <- Seq(-12, -7, -2, 3, 8); z <- -12 to 12 by 2 yield s.at(x0, 0, z)
            for group <- stacks.grouped(lanes.size) if !clock.expired do {
                wipe(s)
                val placed = placeAll(s, off, group, lanes.map(_.east(2)))
                s.sync { for (_, pos) <- placed do s.world.setBlockState(pos.west(), Blocks.STICKY_PISTON.getDefaultState.withProperty(BlockDirectional.FACING, EnumFacing.EAST), 3) }
                s.ticks(3); killLoose(s)
                def survey(phase:String):Unit = s.sync {
                    for (stack, pos) <- placed do off.attempt(sid(stack), s"inspecting after the piston $phase") {
                        val block = Block.getBlockFromItem(stack.getItem)
                        val spots = Seq(pos, pos.east()).filter(q => s.world.getBlockState(q).getBlock == block)
                        val near = s.world.getEntitiesWithinAABB(classOf[EntityItem], new net.minecraft.util.math.AxisAlignedBB(pos).grow(1.6, 1.0, 0.45)).asScala.toVector.filterNot(_.isDead).map(_.getItem)
                        val dropped = countOf(near, stack.getItem)
                        if spots.size+dropped > 1 then off.add(s"piston $phase duplicated the block", s"${sid(stack)} in world ${spots.size}, dropped $dropped")
                        if spots.isEmpty && near.isEmpty then off.add(s"piston $phase made the block vanish without a drop", sid(stack))
                        for q <- spots.headOption do {
                            val state = s.world.getBlockState(q)
                            val picked = state.getBlock.getPickBlock(state, new RayTraceResult(new Vec3d(q.getX+.5, q.getY+1.0, q.getZ+.5), EnumFacing.UP, q), s.world, q, s.player)
                            if !sameKind(picked, stack) then off.add(s"block lost its identity when the piston $phase", s"${sid(stack)} -> ${sid(picked)}")
                            off.remark(s"piston $phase: ${if q == pos then "stayed at its original position" else "moved one block"}", sid(stack))
                        }
                        if spots.isEmpty && near.nonEmpty then off.remark(s"piston $phase broke the block into drops", sid(stack))
                    }
                }
                s.sync { for (_, pos) <- placed do s.world.setBlockState(pos.west(2), Blocks.REDSTONE_BLOCK.getDefaultState, 3) }
                s.ticks(14)
                survey("extended")
                s.sync { for (_, pos) <- placed do s.world.setBlockToAir(pos.west(2)) }
                s.ticks(14)
                survey("retracted")
            }
            off.flush()
        },

        scenario("pack: water over wires and gates, lava and fire beside machines cause no loss or duplication") { s =>
            val off = new Offenders(s)
            val fixtures = s.sync(representatives)
            val wet = fixtures.take(5); val hot = fixtures.drop(5)
            val wetPlaced = placeAll(s, off, wet.map(_._2), wet.indices.map(i => s.at(-8+3*i, 0, 4)))
            val hotPlaced = placeAll(s, off, hot.map(_._2), hot.indices.map(i => s.at(-9+3*i, 0, -6)))
            s.ticks(3); killLoose(s)
            s.sync {
                for (_, pos) <- wetPlaced do s.world.setBlockState(pos.south(), Blocks.FLOWING_WATER.getDefaultState, 3)
                for (_, pos) <- hotPlaced do {
                    s.world.setBlockState(pos.north(), Blocks.FLOWING_LAVA.getDefaultState, 3)
                    if s.world.isAirBlock(pos.up()) then s.world.setBlockState(pos.up(), Blocks.FIRE.getDefaultState, 3)
                }
            }
            s.ticks(120)
            s.sync {
                for ((stack, pos), what) <- wetPlaced.map(_ -> "water") ++ hotPlaced.map(_ -> "lava and fire") do off.attempt(sid(stack), s"inspecting after $what") {
                    val standing = !s.world.isAirBlock(pos) && s.world.getBlockState(pos).getMaterial != net.minecraft.block.material.Material.WATER &&
                        s.world.getBlockState(pos).getMaterial != net.minecraft.block.material.Material.LAVA && s.world.getBlockState(pos).getBlock != Blocks.FIRE
                    val near = s.world.getEntitiesWithinAABB(classOf[EntityItem], new net.minecraft.util.math.AxisAlignedBB(pos).grow(6)).asScala.toVector.filterNot(_.isDead).map(_.getItem)
                    val dropped = countOf(near, stack.getItem)
                    val total = wetPlaced.count(_._1.getItem == stack.getItem)+hotPlaced.count(_._1.getItem == stack.getItem)
                    if standing && dropped > total-1 then off.add(s"$what duplicated the item", s"${sid(stack)} still standing and $dropped dropped")
                    if !standing && dropped == 0 && what == "water" then off.add("water removed it without dropping its item", sid(stack))
                    off.remark(s"$what: ${if standing then "stays in place" else if dropped > 0 then "pops off as an item" else "destroyed without a drop"}", sid(stack))
                }
            }
            off.flush()
        },

        scenario("pack: right-clicking with every ProjectRed item in creative, in every stance, never throws or duplicates")(itemUseScenario(survival = false)),
        scenario("pack: right-clicking with every ProjectRed item in survival, in every stance, never throws or duplicates")(itemUseScenario(survival = true)),

        scenario("pack: every ProjectRed tile and multipart saves and reloads to identical data") { s =>
            val off = new Offenders(s); val clock = new Clock
            val all = allStacks(s)
            val pool = s.sync(candidates)
            var tiles = 0
            for group <- (all.filter(isBlockItem) ++ all.filter(isPartItem)).grouped(144) if !clock.expired do {
                wipe(s)
                val placed = placeAll(s, off, group, grid(s, 2, 0))
                s.sync { for (stack, pos) <- placed do s.world.getTileEntity(pos) match {
                    case null =>
                    case tile if hasInventory(tile) => off.attempt(sid(stack), "filling its inventory")(seed(tile, pool))
                    case _ =>
                } }
                s.ticks(8)
                batched(s, "save and reload", placed, 12, clock) { case (stack, pos) =>
                    val who = sid(stack)
                    val tile = s.world.getTileEntity(pos)
                    if tile != null then {
                        tiles += 1
                        for saved <- off.attempt(who, "writeToNBT")(tile.writeToNBT(new NBTTagCompound)) do {
                            val created = off.attempt(who, "recreating the tile from its NBT") {
                                tile match {
                                    case _:TileMultipart => TileMultipart.createFromNBT(saved.copy()):TileEntity
                                    case _ => TileEntity.create(s.world, saved.copy())
                                }
                            }
                            created match {
                                case Some(null) => off.add("tile could not be recreated from its own save data (it would vanish on chunk reload)", who)
                                case Some(copy) =>
                                    val again = try Some(copy.writeToNBT(new NBTTagCompound)) catch { case _:Throwable =>
                                        off.attempt(who, "writeToNBT on the reloaded tile") { copy.setWorld(s.world); copy.setPos(pos); copy.writeToNBT(new NBTTagCompound) } }
                                    for reloaded <- again do {
                                        val diff = nbtDiff("", saved, reloaded)
                                        if diff.nonEmpty then off.addAll("save data changes across a reload", s"$who {${diff.mkString("; ")}}")
                                    }
                                case None =>
                            }
                        }
                        off.attempt(who, "getUpdateTag/getUpdatePacket") { tile.getUpdateTag; tile.getUpdatePacket }
                    }
                }
                s.sync(placed.foreach { case (_, pos) => Option(s.world.getTileEntity(pos)).filter(hasInventory).foreach(emptyOut) })
            }
            s.note(s"$tiles tiles round-tripped")
            off.flush()
        },

        scenario("pack: language files cover the names ProjectRed items use") { s =>
            val loader = PartDefs.getClass.getClassLoader
            def keys(language:String):Option[Set[String]] =
                Seq(language, language.toLowerCase(java.util.Locale.ROOT)).iterator
                    .map(l => loader.getResourceAsStream(s"assets/projectred/lang/$l.lang")).find(_ != null).map { in =>
                        try scala.io.Source.fromInputStream(in, "UTF-8").getLines().map(_.trim).filter(l => l.nonEmpty && !l.startsWith("#") && l.contains("="))
                            .map(l => l.substring(0, l.indexOf('=')).trim).toSet
                        finally in.close()
                    }
            keys("en_US") match {
                case None => s.note("skipped: assets/projectred/lang/en_US.lang is not on the classpath")
                case Some(english) =>
                    for language <- Seq("ja_JP", "de_DE", "fr_FR", "it_IT", "nl_NL", "pt_BR", "ru_RU", "uk_UA", "zh_CN", "zh_TW") do keys(language) match {
                        case None => s.note(s"$language: file not present")
                        case Some(other) =>
                            val missing = (english -- other).toVector.sorted
                            s.note(s"$language: ${missing.size} of ${english.size} en_US keys missing${if missing.isEmpty then "" else ": " + missing.take(30).mkString(", ") + (if missing.size > 30 then " ..." else "")}")
                    }
                    val current = s.client(mc => mc.getLanguageManager.getCurrentLanguage.getLanguageCode)
                    val currentKeys = keys(Seq("ja_JP", "de_DE", "fr_FR", "it_IT", "nl_NL", "pt_BR", "ru_RU", "uk_UA", "zh_CN", "zh_TW", "en_US")
                        .find(_.equalsIgnoreCase(current)).getOrElse("en_US")).getOrElse(english)
                    val stacks = allStacks(s)
                    val (noEnglish, untranslated) = s.sync {
                        val named = stacks.map(st => (st, try st.getTranslationKey+".name" catch { case _:Throwable => "" }, try st.getDisplayName catch { case _:Throwable => "" }))
                        (named.filter { case (_, key, shown) => !english.contains(key) && rawName(shown) }.map { case (st, key, _) => s"${sid(st)} ($key)" },
                            named.filter { case (_, key, _) => english.contains(key) && !currentKeys.contains(key) }.map { case (st, key, _) => s"${sid(st)} ($key)" })
                    }
                    s.check(noEnglish.isEmpty, s"${noEnglish.size} item variants have no en_US name and show a raw key: ${noEnglish.take(15).mkString(", ")}")
                    if untranslated.nonEmpty then s.note(s"$current: ${untranslated.size} item variants fall back to English: ${untranslated.take(40).mkString(", ")}")
            }
        }
    )
}
