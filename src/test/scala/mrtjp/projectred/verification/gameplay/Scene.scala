package mrtjp.projectred.verification.gameplay

import java.util.concurrent.Callable
import net.minecraft.block.Block
import net.minecraft.block.state.IBlockState
import net.minecraft.entity.Entity
import net.minecraft.entity.item.EntityItem
import net.minecraft.entity.player.EntityPlayerMP
import net.minecraft.init.Blocks
import net.minecraft.inventory.{ClickType, Container}
import net.minecraft.item.{Item, ItemStack}
import net.minecraft.server.MinecraftServer
import net.minecraft.tileentity.TileEntity
import net.minecraft.util.{EnumActionResult, EnumFacing, EnumHand}
import net.minecraft.util.math.{AxisAlignedBB, BlockPos, RayTraceResult, Vec3d}
import net.minecraft.world.{GameType, WorldServer}
import net.minecraftforge.common.ForgeHooks
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*
import scala.reflect.ClassTag

/** Thrown by hard failures; soft failures are collected with [[Scene.check]]. */
final class ScenarioFailure(message:String) extends RuntimeException(message)

/**
  * One gameplay scenario running against the live integrated server.
  *
  * Scenario bodies run on their own thread and read like a play session: every helper hops to the
  * server thread for the duration of that single action, and [[ticks]] lets the real server advance.
  * Actions go through the same entry points the network handlers use (`processRightClickBlock`,
  * `tryHarvestBlock`, `slotClick`), so item, block, multipart and container code all run as in play.
  *
  * Coordinates are relative to [[origin]], the first free block above the centre of the arena floor.
  * The arena spans [[Arena.Radius]] blocks in x/z and [[Arena.Height]] blocks upward and is wiped
  * between scenarios.
  */
final class Scene(val name:String, val server:MinecraftServer, val origin:BlockPos) {
    val failures = ArrayBuffer.empty[String]
    private val startTick = Runner.tick

    def world:WorldServer = server.getWorld(0)
    def player:EntityPlayerMP = server.getPlayerList.getPlayers.get(0)
    def at(dx:Int, dy:Int, dz:Int):BlockPos = origin.add(dx, dy, dz)
    def elapsed:Long = Runner.tick-startTick

    // ---- threading -------------------------------------------------------------------------

    /** Runs `body` on the server thread and returns its value; inline when already there. */
    def sync[T](body: => T):T =
        if server.isCallingFromMinecraftThread then body
        else try server.callFromMainThread(new Callable[T] { def call():T = body }).get()
        catch { case e:java.util.concurrent.ExecutionException => throw e.getCause }

    /** Lets the server run `n` complete ticks. */
    def ticks(n:Int):Unit = {
        if server.isCallingFromMinecraftThread then throw new IllegalStateException("ticks() must not be called inside sync")
        val target = Runner.tick+n
        while Runner.tick < target do Thread.sleep(2)
    }

    /** Waits until `condition` holds on the server thread; fails hard after `max` ticks. */
    def await(max:Int, what: => String)(condition: => Boolean):Unit = {
        if server.isCallingFromMinecraftThread then throw new IllegalStateException("await() must not be called inside sync")
        val deadline = Runner.tick+max
        while !sync(condition) do {
            if Runner.tick >= deadline then fail(s"timed out after $max ticks waiting for $what")
            Thread.sleep(5)
        }
    }

    /** Like [[await]] but records a soft failure and returns false on timeout. */
    def eventually(max:Int, what: => String)(condition: => Boolean):Boolean = {
        if server.isCallingFromMinecraftThread then throw new IllegalStateException("eventually() must not be called inside sync")
        val deadline = Runner.tick+max
        while !sync(condition) do {
            if Runner.tick >= deadline then { failures += s"timed out after $max ticks waiting for $what"; return false }
            Thread.sleep(5)
        }
        true
    }

    // ---- assertions ------------------------------------------------------------------------

    def fail(message:String):Nothing = throw new ScenarioFailure(message)
    /** Records a failure and keeps going, so one run reports several defects. */
    def check(condition: => Boolean, message: => String):Boolean = {
        val ok = try sync(condition) catch { case e:Throwable => failures += s"$message (threw $e)"; return false }
        if !ok then failures += message
        ok
    }
    /** Hard check: aborts the scenario when it does not hold. */
    def must(condition: => Boolean, message: => String):Unit = if !sync(condition) then fail(message)
    def note(message:String):Unit = Runner.note(name, message)

    // ---- world -----------------------------------------------------------------------------

    def state(pos:BlockPos):IBlockState = sync(world.getBlockState(pos))
    def block(pos:BlockPos):Block = state(pos).getBlock
    def set(pos:BlockPos, state:IBlockState):Unit = sync { world.setBlockState(pos, state, 3) }
    def set(pos:BlockPos, block:Block):Unit = set(pos, block.getDefaultState)
    def air(pos:BlockPos):Unit = sync { world.setBlockToAir(pos) }
    def isAir(pos:BlockPos):Boolean = sync(world.isAirBlock(pos))
    def tile[T <: TileEntity : ClassTag](pos:BlockPos):T = sync {
        world.getTileEntity(pos) match {
            case t:T => t
            case other => fail(s"expected ${summon[ClassTag[T]].runtimeClass.getSimpleName} at ${rel(pos)}, found $other")
        }
    }
    def tileOpt(pos:BlockPos):Option[TileEntity] = sync(Option(world.getTileEntity(pos)))
    /** Position printed relative to the arena origin, for readable reports. */
    def rel(pos:BlockPos):String = s"(${pos.getX-origin.getX},${pos.getY-origin.getY},${pos.getZ-origin.getZ})"

    // Vanilla redstone fixtures: neutral inputs and sensors that do not depend on the code under test.
    def redstoneBlock(pos:BlockPos, on:Boolean = true):Unit =
        if on then set(pos, Blocks.REDSTONE_BLOCK) else air(pos)
    /** A floor lever; toggling goes through the block's own activation, like a player's click. */
    def lever(pos:BlockPos):Unit = sync {
        world.setBlockState(pos, Blocks.LEVER.getDefaultState
            .withProperty(net.minecraft.block.BlockLever.FACING, net.minecraft.block.BlockLever.EnumOrientation.UP_X), 3)
    }
    def leverOn(pos:BlockPos):Boolean = sync(world.getBlockState(pos).getValue(net.minecraft.block.BlockLever.POWERED).booleanValue)
    def flip(pos:BlockPos):Unit = { hold(ItemStack.EMPTY); use(pos, EnumFacing.UP) }
    def setLever(pos:BlockPos, on:Boolean):Unit = if leverOn(pos) != on then flip(pos)
    def vanillaLamp(pos:BlockPos):Unit = set(pos, Blocks.REDSTONE_LAMP)
    def vanillaLampLit(pos:BlockPos):Boolean = sync(world.getBlockState(pos).getBlock == Blocks.LIT_REDSTONE_LAMP)
    /** Strongest redstone level any neighbour presents to `pos`. */
    def powerInto(pos:BlockPos):Int = sync(world.getRedstonePowerFromNeighbors(pos))
    def powered(pos:BlockPos):Boolean = sync(world.isBlockPowered(pos))
    def light(pos:BlockPos):Int = sync(world.getLightFor(net.minecraft.world.EnumSkyBlock.BLOCK, pos))

    def entities[T <: Entity : ClassTag]:Seq[T] = sync {
        world.getEntitiesWithinAABB(summon[ClassTag[T]].runtimeClass.asInstanceOf[Class[T]], Arena.bounds(origin).grow(2)).asScala.toVector.filterNot(_.isDead)
    }
    /** Item stacks lying in the arena. */
    def drops:Seq[ItemStack] = sync(entities[EntityItem].map(_.getItem.copy()))
    def dropCount(item:Item):Int = drops.filter(_.getItem == item).map(_.getCount).sum
    def clearDrops():Unit = sync(entities[EntityItem].foreach(_.setDead()))

    // ---- player ----------------------------------------------------------------------------

    def gameMode(mode:GameType):Unit = sync {
        player.setGameType(mode)
        player.capabilities.allowFlying = true
        player.capabilities.isFlying = true
        player.capabilities.disableDamage = true
        player.sendPlayerAbilities()
    }
    def survival():Unit = gameMode(GameType.SURVIVAL)
    def creative():Unit = gameMode(GameType.CREATIVE)

    def hold(stack:ItemStack):Unit = sync {
        player.inventory.currentItem = 0
        player.setHeldItem(EnumHand.MAIN_HAND, stack.copy())
        player.inventoryContainer.detectAndSendChanges()
    }
    def held:ItemStack = sync(player.getHeldItemMainhand.copy())
    def clearInventory():Unit = sync { player.inventory.clear(); player.inventory.setItemStack(ItemStack.EMPTY); player.inventoryContainer.detectAndSendChanges() }
    def give(stack:ItemStack):Unit = sync {
        val copy = stack.copy()
        if !player.inventory.addItemStackToInventory(copy) then fail(s"player inventory has no room for $stack")
        player.inventoryContainer.detectAndSendChanges()
    }
    def count(matches:ItemStack => Boolean):Int = sync {
        (0 until player.inventory.getSizeInventory).map(player.inventory.getStackInSlot).filter(s => !s.isEmpty && matches(s)).map(_.getCount).sum
    }
    def count(item:Item):Int = count(_.getItem == item)

    /** Really moves the player (client included) and waits for the move to settle. */
    def teleport(x:Double, y:Double, z:Double, yaw:Float = 0, pitch:Float = 0):Unit = {
        sync { player.connection.setPlayerLocation(x, y, z, yaw, pitch) }
        ticks(4)
    }
    /** Stands the player on the arena floor beside `pos`, close enough for containers to stay open. */
    def standNear(pos:BlockPos):Unit = {
        val spot = sync {
            EnumFacing.HORIZONTALS.toSeq.flatMap(f => Seq(pos.offset(f, 2), pos.offset(f, 1)))
                .map(p => new BlockPos(p.getX, pos.getY, p.getZ))
                .find(p => world.isAirBlock(p) && world.isAirBlock(p.up()))
                .getOrElse(fail(s"no free standing room next to ${rel(pos)}"))
        }
        val dx = pos.getX-spot.getX; val dz = pos.getZ-spot.getZ
        val yaw = (Math.toDegrees(Math.atan2(-dx.toDouble, dz.toDouble))).toFloat
        teleport(spot.getX+.5, spot.getY, spot.getZ+.5, yaw, 30)
    }
    def home():Unit = teleport(origin.getX+.5, origin.getY+4, origin.getZ-Arena.Radius-3.5, 0, 25)

    /**
      * Right-clicks `face` of `pos` with the held item at the given point of that face.
      * `hit` is in block-local coordinates; the default is the centre of the face.
      */
    def use(pos:BlockPos, face:EnumFacing, hit:Vec3d = null, sneak:Boolean = false):EnumActionResult = sync {
        val h = if hit != null then hit else new Vec3d(.5, .5, .5).add(new Vec3d(face.getDirectionVec).scale(.5))
        withSneak(sneak) {
            player.interactionManager.processRightClickBlock(player, world, player.getHeldItemMainhand, EnumHand.MAIN_HAND,
                pos, face, h.x.toFloat, h.y.toFloat, h.z.toFloat)
        }
    }
    /** Holds `stack` and right-clicks; the common "place this here" action. */
    def place(stack:ItemStack, pos:BlockPos, face:EnumFacing, hit:Vec3d = null, sneak:Boolean = false):EnumActionResult = {
        hold(stack); use(pos, face, hit, sneak)
    }
    /** Right-clicks the air with the held item (`onItemRightClick`). */
    def useInAir(sneak:Boolean = false):EnumActionResult = sync {
        withSneak(sneak) {
            player.interactionManager.processRightClick(player, world, player.getHeldItemMainhand, EnumHand.MAIN_HAND)
        }
    }

    /**
      * Looks from `eye` towards `target` and right-clicks whatever the ray hits, as a client would.
      * Needed wherever the code under test re-traces the player's view: multipart sub-hits, gate
      * faces, tube ends. Returns the ray trace so callers can assert what was hit.
      */
    def useLooking(eye:Vec3d, target:Vec3d, sneak:Boolean = false):(RayTraceResult, EnumActionResult) = sync {
        looking(eye, target) {
            val hit = ForgeHooks.rayTraceEyes(player, 6)
            if hit == null || hit.typeOfHit != RayTraceResult.Type.BLOCK then (hit, EnumActionResult.PASS)
            else {
                val p = hit.getBlockPos
                val result = withSneak(sneak) {
                    player.interactionManager.processRightClickBlock(player, world, player.getHeldItemMainhand, EnumHand.MAIN_HAND, p, hit.sideHit,
                        (hit.hitVec.x-p.getX).toFloat, (hit.hitVec.y-p.getY).toFloat, (hit.hitVec.z-p.getZ).toFloat)
                }
                (hit, result)
            }
        }
    }
    /** Convenience: look straight down at the centre of `pos` from 1.5 blocks above its top. */
    def useFromAbove(pos:BlockPos, sneak:Boolean = false, offset:Vec3d = new Vec3d(.5, 0, .5)):(RayTraceResult, EnumActionResult) =
        useLooking(new Vec3d(pos.getX+offset.x, pos.getY+2.5, pos.getZ+offset.z), new Vec3d(pos.getX+offset.x, pos.getY.toDouble, pos.getZ+offset.z), sneak)

    /** Breaks the block at `pos` the way a finished dig does. For multiparts, the part under the view ray. */
    def break(pos:BlockPos):Boolean = sync { player.interactionManager.tryHarvestBlock(pos) }
    def breakLooking(eye:Vec3d, target:Vec3d):Boolean = sync {
        looking(eye, target) {
            val hit = ForgeHooks.rayTraceEyes(player, 6)
            hit != null && hit.typeOfHit == RayTraceResult.Type.BLOCK && player.interactionManager.tryHarvestBlock(hit.getBlockPos)
        }
    }
    def breakFromAbove(pos:BlockPos):Boolean =
        breakLooking(new Vec3d(pos.getX+.5, pos.getY+2.5, pos.getZ+.5), new Vec3d(pos.getX+.5, pos.getY.toDouble, pos.getZ+.5))
    /** The start of a dig (`onBlockClicked`): what a left click does before the block breaks. */
    def punch(pos:BlockPos, face:EnumFacing):Unit = sync { player.interactionManager.onBlockClicked(pos, face) }

    private def withSneak[T](sneak:Boolean)(body: => T):T = {
        val before = player.isSneaking
        player.setSneaking(sneak)
        try body finally player.setSneaking(before)
    }
    /** Temporarily poses the server-side player; restored before the tick ends, so the client never sees it. */
    private def looking[T](eye:Vec3d, target:Vec3d)(body: => T):T = {
        val (x, y, z, yaw, pitch) = (player.posX, player.posY, player.posZ, player.rotationYaw, player.rotationPitch)
        val d = target.subtract(eye)
        val flat = Math.sqrt(d.x*d.x+d.z*d.z)
        val newYaw = (Math.toDegrees(Math.atan2(-d.x, d.z))).toFloat
        val newPitch = (-Math.toDegrees(Math.atan2(d.y, flat))).toFloat
        player.setPositionAndRotation(eye.x, eye.y-player.getEyeHeight, eye.z, newYaw, newPitch)
        player.prevRotationYaw = newYaw; player.prevRotationPitch = newPitch; player.rotationYawHead = newYaw
        try body finally {
            player.setPositionAndRotation(x, y, z, yaw, pitch)
            player.prevRotationYaw = yaw; player.prevRotationPitch = pitch; player.rotationYawHead = yaw
        }
    }

    // ---- containers ------------------------------------------------------------------------

    /** Empty-handed right click that must open a container; the player is moved next to it first. */
    def open(pos:BlockPos, face:EnumFacing = EnumFacing.UP):Container = {
        standNear(pos)
        hold(ItemStack.EMPTY)
        val result = use(pos, face)
        ticks(2)
        sync {
            if player.openContainer eq player.inventoryContainer then fail(s"right-clicking ${rel(pos)} (${world.getBlockState(pos).getBlock.getRegistryName}) opened no container (result $result)")
            player.openContainer
        }
    }
    def container:Container = sync(player.openContainer)
    def containerOpen:Boolean = sync(player.openContainer ne player.inventoryContainer)
    def slot(index:Int):ItemStack = sync(player.openContainer.getSlot(index).getStack.copy())
    def cursor:ItemStack = sync(player.inventory.getItemStack.copy())
    def click(index:Int, button:Int = 0, mode:ClickType = ClickType.PICKUP):ItemStack = sync {
        val result = player.openContainer.slotClick(index, button, mode, player)
        player.openContainer.detectAndSendChanges()
        result
    }
    def shiftClick(index:Int):ItemStack = click(index, 0, ClickType.QUICK_MOVE)
    /** Index in the open container of the first player-inventory slot holding a matching stack. */
    def playerSlot(matches:ItemStack => Boolean):Int = sync {
        player.openContainer.inventorySlots.asScala.indexWhere(s => (s.inventory eq player.inventory) && s.getHasStack && matches(s.getStack)) match {
            case -1 => fail("no matching stack in the player's part of the open container")
            case i => i
        }
    }
    /** Indices of the open container's own (non-player) slots. */
    def machineSlots:Seq[Int] = sync {
        player.openContainer.inventorySlots.asScala.zipWithIndex.collect { case (s, i) if !(s.inventory eq player.inventory) => i }.toVector
    }
    def close():Unit = { sync { player.closeScreen() }; ticks(1) }

    // ---- client ----------------------------------------------------------------------------

    /**
      * Runs `body` on the client thread, for checking what the player actually sees: the client
      * world's copy of a tile or part, the open GUI screen, a baked model. Wait a few ticks after a
      * server change before reading, so the update packets have arrived.
      */
    def client[T](body:net.minecraft.client.Minecraft => T):T = ClientDriver.call(body)
    /** Class name of the screen the client currently shows, or "" for none. */
    def clientScreen:String = client(mc => Option(mc.currentScreen).map(_.getClass.getName).getOrElse(""))

    // ---- evidence --------------------------------------------------------------------------

    /** Saves a client screenshot named after the scenario; best effort, ignored on dedicated servers. */
    def screenshot(tag:String = ""):Unit = Runner.screenshot(name+(if tag.isEmpty then "" else "-"+tag))
}

object Arena {
    val Radius = 12
    val Height = 14
    def bounds(origin:BlockPos):AxisAlignedBB =
        new AxisAlignedBB(origin.add(-Radius, 0, -Radius)).union(new AxisAlignedBB(origin.add(Radius, Height, Radius)))
}

/** A named play session. `body` runs on a scenario thread; see [[Scene]]. */
final case class Scenario(name:String, body:Scene => Unit)

/** Implemented by each scenario file; listed in [[Runner.suites]]. */
trait ScenarioSuite {
    def scenarios:Seq[Scenario]
    protected def scenario(name:String)(body:Scene => Unit):Scenario = Scenario(name, body)
}
