package mrtjp.projectred.core

import net.minecraftforge.common.property.{IExtendedBlockState, IUnlistedProperty}

/**
  * Reads unlisted render properties from states that did not pass through `getExtendedState`.
  *
  * Map and LOD mods ask models for quads with the plain registry state, so every unlisted value is
  * null there. Renderers then fall back to the unpowered, unrotated appearance instead of failing.
  */
object UnlistedState {
    private val zero = Integer.valueOf(0)

    def value[T](state:IExtendedBlockState, property:IUnlistedProperty[T]):T = {
        val stored = state.getValue(property)
        if stored != null then stored
        else if property.getType == classOf[Integer] then zero.asInstanceOf[T]
        else if property.getType == classOf[java.lang.Boolean] then java.lang.Boolean.FALSE.asInstanceOf[T]
        else stored
    }
}
