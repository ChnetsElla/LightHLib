package com.lighthlib.engine;

import java.util.UUID;

import com.lighthlib.api.HLight;
import com.lighthlib.api.HLightMath;
import com.lighthlib.api.HLightRegistry;
import com.lighthlib.api.LightEventContext;
import com.lighthlib.api.LightEvents;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;

/**
 * The logic light event scanner: once per server level tick (after the
 * engine tick), it drives the enter/stay/exit lifecycle of every light that
 * carries {@link LightEvents}.
 *
 * <p>Design notes (the load-bearing safety rails):</p>
 * <ul>
 *   <li><b>AABB culling</b> - entities are never iterated globally: each
 *       event source queries the level for entities inside its scan box
 *       only ({@code getEntitiesOfClass});</li>
 *   <li><b>Inside test</b> - an AABB hit is verified against the real 16-bit
 *       field (intensity &gt; 0 and the position's dominant source is this
 *       light), so the scan radius is a cheap pre-filter, not the
 *       truth;</li>
 *   <li><b>Stay throttling</b> - {@code onStay} fires at most every
 *       {@code stayTickInterval} ticks (default 20) per entity per source;</li>
 *   <li><b>State cache</b> - {@code engine.eventStates} records what each
 *       entity was inside last tick: presence transitions drive enter/exit
 *       (fire once), absence of transition drives the throttled stay;</li>
 *   <li><b>Threading</b> - the whole scan runs on the level's tick thread
 *       (the server main thread for its level), so callbacks may safely
 *       mutate entities, effects and blocks - no execute() hops;</li>
 *   <li><b>Vanishing sources/entities</b> - a source destroyed mid-frame is
 *       simply absent from the next scan, so its cached inside-records fire
 *       exit and clear; entities gone from the level are swept out of the
 *       cache without callbacks (their references are dead).</li>
 * </ul>
 */
public final class LightEventScanner {
	private LightEventScanner() {
	}

	/** Runs once per server level tick. Cheap no-op unless a bound light
	 *  carries events ({@code HLightRegistry.hasEventLights()}). */
	public static void scan(LHCEngine engine) {
		if (!HLightRegistry.hasEventLights() || engine.sourcesByChunk.isEmpty()) {
			return;
		}
		if (!(engine.level() instanceof ServerLevel level)) {
			return; // logic events are server-side only
		}
		long now = level.getGameTime();
		LongOpenHashSet seenSources = new LongOpenHashSet();

		// 1. drive the lifecycle of every live event source
		for (LongOpenHashSet sources : engine.sourcesByChunk.values()) {
			for (LongIterator it = sources.iterator(); it.hasNext(); ) {
				long srcPacked = it.nextLong();
				BlockPos srcPos = BlockPos.of(srcPacked);
				HLight light = HLightRegistry.hLightOf(
						level.getBlockState(srcPos).getBlock());
				if (light == null) {
					continue;
				}
				LightEvents events = light.events();
				if (events == null) {
					continue;
				}
				seenSources.add(srcPacked);
				scanSource(engine, level, now, srcPacked, srcPos, light, events);
			}
		}

		// 2. records pointing at sources this pass did not see = the source
		//    was destroyed: fire exit once, then forget
		for (it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap.Entry<UUID, Long2LongOpenHashMap>
				entry : engine.eventStates.object2ObjectEntrySet()) {
			Long2LongOpenHashMap inside = entry.getValue();
			if (inside.isEmpty()) {
				continue;
			}
			for (LongIterator it = inside.keySet().iterator(); it.hasNext(); ) {
				long srcPacked = it.nextLong();
				if (!seenSources.contains(srcPacked)) {
					it.remove();
					Entity entity = level.getEntity(entry.getKey());
					if (entity != null) {
						HLight light = HLightRegistry.hLightOf(
								level.getBlockState(BlockPos.of(srcPacked)).getBlock());
						dispatchExit(eventsOf(light), entity,
								new LightEventContext(level, BlockPos.of(srcPacked), entity,
										light, 0, HLightMath.WHITE_RGB));
					}
				}
			}
		}

		// 3. entities gone from the level (dead/unloaded): clear their cache
		//    without callbacks (their references are dead)
		if ((now & 63L) == 0L) {
			for (it.unimi.dsi.fastutil.objects.ObjectIterator<UUID> it =
					engine.eventStates.keySet().iterator(); it.hasNext(); ) {
				if (level.getEntity(it.next()) == null) {
					it.remove();
				}
			}
		}
	}

	private static void scanSource(LHCEngine engine, ServerLevel level, long now,
			long srcPacked, BlockPos srcPos, HLight light, LightEvents events) {
		int radius = events.scanRadius() > 0 ? events.scanRadius() : autoRadius(engine, srcPos, light);
		AABB box = new AABB(srcPos).inflate(radius);
		for (Entity entity : level.getEntitiesOfClass(Entity.class, box)) {
			BlockPos entityPos = entity.blockPosition();
			UUID id = entity.getUUID();
			Long2LongOpenHashMap inside = engine.eventStates.get(id);
			boolean wasInside = inside != null && inside.containsKey(srcPacked);
			boolean isInside = engine.getHLight(entityPos) > 0
					&& isDominantSource(engine, entityPos, srcPacked, radius);
			if (isInside && !wasInside) {
				// enter (once): record and stamp the stay throttle so enter
				// and stay never double-fire on the same tick
				if (inside == null) {
					inside = new Long2LongOpenHashMap();
					engine.eventStates.put(id, inside);
				}
				inside.put(srcPacked, now);
				dispatchEnter(events, entity, contextOf(engine, level, srcPos, entity, light));
			} else if (isInside) {
				// stay: throttled per entity per source
				long last = inside.get(srcPacked);
				if (now - last >= Math.max(1, events.stayTickInterval())) {
					inside.put(srcPacked, now);
					dispatchStay(events, entity, contextOf(engine, level, srcPos, entity, light));
				}
			} else if (wasInside) {
				// exit (once)
				inside.remove(srcPacked);
				dispatchExit(events, entity, contextOf(engine, level, srcPos, entity, light));
			}
		}
	}

	private static boolean isDominantSource(LHCEngine engine, BlockPos entityPos,
			long srcPacked, int radius) {
		BlockPos nearest = engine.nearestSource(entityPos, radius);
		if (nearest == null || nearest.asLong() != srcPacked) {
			return false;
		}
		// provenance check: the geometrically nearest source must also be the
		// one whose flood actually paints the entity's cell - with differently
		// colored sources sharing the area, the geometric winner may never
		// reach the entity while a sibling's field does, and a mismatched
		// color means this light is NOT what the entity stands in. Same-color
		// sources fall back to pure geometry: visually identical light, so
		// the nearest is as good a dominant as any.
		return engine.effectiveColor(entityPos) == engine.effectiveColor(
				BlockPos.of(srcPacked));
	}

	private static LightEventContext contextOf(LHCEngine engine, ServerLevel level,
			BlockPos srcPos, Entity entity, HLight light) {
		BlockPos entityPos = entity.blockPosition();
		return new LightEventContext(level, srcPos, entity, light,
				engine.getHLight(entityPos), engine.renderColor(entityPos));
	}

	/** Automatic scan radius: the source's coverage estimate (emission /
	 *  falloff), clamped to 4..48 - the AABB is only a pre-filter, the field
	 *  decides. */
	private static int autoRadius(LHCEngine engine, BlockPos srcPos, HLight light) {
		int emission = light.emissionAt(engine.level(), srcPos,
				engine.level().getBlockState(srcPos));
		int falloff = Math.max(1, light.overrides() != null && light.overrides().falloff() != null
				? light.overrides().falloff() : LHCEConfig.get().falloffPerBlock);
		return Math.clamp(emission / falloff, 4, 48);
	}

	private static LightEvents eventsOf(HLight light) {
		return light != null ? light.events() : null;
	}

	private static void dispatchEnter(LightEvents events, Entity entity, LightEventContext ctx) {
		if (events == null) {
			return;
		}
		if (events.onEnter() != null) {
			events.onEnter().accept(entity);
		}
		if (events.enterEffect() != null && entity instanceof LivingEntity living) {
			living.addEffect(new net.minecraft.world.effect.MobEffectInstance(
					events.enterEffect(), events.enterEffectDuration(),
					events.enterEffectAmplifier()));
		}
		if (events.handler() != null) {
			events.handler().onEnter(ctx);
		}
	}

	private static void dispatchStay(LightEvents events, Entity entity, LightEventContext ctx) {
		if (events == null) {
			return;
		}
		if (events.onStay() != null) {
			events.onStay().accept(entity, ctx);
		}
		if (events.handler() != null) {
			events.handler().onStay(ctx);
		}
	}

	private static void dispatchExit(LightEvents events, Entity entity, LightEventContext ctx) {
		if (events == null) {
			return;
		}
		if (events.onExit() != null) {
			events.onExit().accept(entity);
		}
		if (events.handler() != null) {
			events.handler().onExit(ctx);
		}
	}
}
