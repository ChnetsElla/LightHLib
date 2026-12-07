package com.lighthlib.api;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;

/**
 * The event configuration one {@link HLight} carries, built from the
 * {@link HLightDrop} chain. All pieces are optional and combinable - the
 * simple lambdas, the full {@link LightEventHandler} and the
 * status-effect-on-enter all fire for the same enter/stay/exit lifecycle.
 *
 * @param onEnter                  simple enter callback (entity only)
 * @param onStay                   stay callback with the full context (throttled)
 * @param onExit                   simple exit callback (entity only)
 * @param handler                  the full lifecycle interface (fires alongside the lambdas)
 * @param enterEffect              a vanilla status effect applied on enter (null = none)
 * @param enterEffectDuration      effect duration in ticks
 * @param enterEffectAmplifier     effect amplifier (0 = level I)
 * @param stayTickInterval         stay throttle in ticks (1 = every tick; default 20)
 * @param scanRadius               the AABB scan radius around the source; 0 = auto
 *                                  (derived from the emission, clamped to 4..48)
 */
@org.jetbrains.annotations.ApiStatus.Experimental
public record LightEvents(
		Consumer<Entity> onEnter,
		BiConsumer<Entity, LightEventContext> onStay,
		Consumer<Entity> onExit,
		LightEventHandler handler,
		Holder<MobEffect> enterEffect,
		int enterEffectDuration,
		int enterEffectAmplifier,
		int stayTickInterval,
		int scanRadius) {

	/** True when nothing is configured - such a light never enters the
	 *  event scanner at all. */
	public boolean isEmpty() {
		return this.onEnter == null && this.onStay == null && this.onExit == null
				&& this.handler == null && this.enterEffect == null;
	}
}
