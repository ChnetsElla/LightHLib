package com.lighthlib.impl;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;

import com.lighthlib.api.HLight;
import com.lighthlib.api.HLightBlockProperties;
import com.lighthlib.api.HLightRegistry;
import com.lighthlib.engine.LHCEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * Internal wiring between the mod's entrypoints, the mixins and the engine.
 * Not part of the public API.
 */
public final class LightHLibImpl {
	private static final Map<Level, LHCEngine> ENGINES =
			Collections.synchronizedMap(new WeakHashMap<>());
	/** SERVER-SIDE ONLY by design: gameplay light consumers (the spawn gate,
	 *  snow/ice melting, crop growth - everything that reads block light for
	 *  logic) run on the server level, which ServerLevelEvents.LOAD keeps
	 *  registered here. The client level's light engine is deliberately NOT
	 *  bound: client render brightness flows through the LightCoordsUtil
	 *  hooks, and the render tint gates compare against PURE vanilla
	 *  readings - a client binding would only corrupt those gates. The two
	 *  gameplay mixins enforce this with an isClientSide guard. Never infer
	 *  a BY_LIGHT_ENGINE entry from an ENGINES (level-keyed) one. */
	private static final Map<LevelLightEngine, LHCEngine> BY_LIGHT_ENGINE = new ConcurrentHashMap<>();

	private LightHLibImpl() {
	}

	/** Duck-accessor implemented on {@code BlockBehaviour.Properties} via mixin. */
	public interface HLightPropertiesAccess {
		ToIntFunction<BlockState> lighthlib$getLightEmission();
	}

	public static LHCEngine engine(Level level) {
		return LHCEngine.forLevel(level);
	}

	public static LHCEngine engineForLightEngine(LevelLightEngine lightEngine) {
		return BY_LIGHT_ENGINE.get(lightEngine);
	}

	/** The level's engine if already created - never creates, so it is safe
	 *  to call from foreign threads (e.g. the server command thread reading
	 *  client engine diagnostics in {@code /hl query} / {@code /hl status}). */
	public static LHCEngine existingEngine(Level level) {
		return level == null ? null : ENGINES.get(level);
	}

	/** {@code /hl status} diagnostics: whether the level's light engine is
	 *  registered in the (server-only by design) gameplay binding map. */
	public static boolean isLightEngineBound(Level level) {
		return level != null && BY_LIGHT_ENGINE.containsKey(level.getLightEngine());
	}

	/** Called from the LevelChunk mixin on every block change. */
	public static void onBlockChanged(Level level, BlockPos pos) {
		if (!HLightRegistry.hasAnyBindings()) {
			return;
		}
		engine(level).onBlockChanged(pos);
	}

	/** Called from the Block constructor mixin. */
	public static void onBlockConstructed(Block block, BlockBehaviour.Properties properties) {
		// a complete HLight source object bound via setHLightEntity wins over
		// every other staged component: emission, color and ID signature all
		// come from the HLight
		HLight bound = ((HLightBlockProperties) properties).lighthlib$getHLight();
		if (bound != null) {
			HLightRegistry.bindHLight(block, bound);
			// staged per-source overrides (HFalloffPerBlock / HIntensityCurve /
			// ...) apply on top of the HLight's own set as well
			HLightRegistry.Pending staged = HLightRegistry.pending();
			if (staged != null && staged.overrides() != null) {
				HLightRegistry.bindOverrides(block, staged.overrides());
			}
			HLightRegistry.clearPending();
			return;
		}
		HLightRegistry.Pending pending = HLightRegistry.pending();
		if (pending == null) {
			return;
		}
		ToIntFunction<BlockState> propsEmission =
				((HLightPropertiesAccess) properties).lighthlib$getLightEmission();

		if (pending.wrapper() != null && propsEmission == pending.wrapper()) {
			// Recommended usage: .lightLevel(LightHLib.HLIGHT(fn)) - state init has
			// already bound the emission; consume the staged color AND the
			// staged per-source overrides (falloff, curves, tint, ...).
			if (pending.color() != null) {
				HLightRegistry.bindColor(block, pending.color());
			}
			if (pending.overrides() != null) {
				HLightRegistry.bindOverrides(block, pending.overrides());
			}
			HLightRegistry.clearPending();
		} else if (pending.fn() != null) {
			// Emission staged but not installed through .lightLevel(...)
			// (pure component staging): bind the full-range emission directly,
			// plus any staged color and overrides.
			HLightRegistry.bindEmission(block, pending.fn(), pending.color());
			if (pending.overrides() != null) {
				HLightRegistry.bindOverrides(block, pending.overrides());
			}
			HLightRegistry.clearPending();
		} else if (pending.color() != null && HLightRegistry.isHLibBlock(block)) {
			// Color-only staging onto an HLib block (bound during state init).
			HLightRegistry.bindColor(block, pending.color());
			if (pending.overrides() != null) {
				HLightRegistry.bindOverrides(block, pending.overrides());
			}
			HLightRegistry.clearPending();
		} else if (pending.overrides() != null && HLightRegistry.isHLibBlock(block)) {
			// Override-only staging onto an HLib block (bound during state init).
			HLightRegistry.bindOverrides(block, pending.overrides());
			HLightRegistry.clearPending();
		} else {
			// Unmatched staging (color/override-only onto a non-HLib block):
			// consume it here instead of letting the ThreadLocal leak into the
			// NEXT block constructed on this thread (the classic
			// "previous line pollutes the next one" trap)
			HLightRegistry.clearPending();
		}
	}

	public static void onChunkLoad(Level level, ChunkPos chunkPos) {
		if (!HLightRegistry.hasAnyBindings()) {
			return;
		}
		engine(level).onChunkLoad(chunkPos);
	}

	public static void onChunkUnload(Level level, ChunkPos chunkPos) {
		if (!HLightRegistry.hasAnyBindings()) {
			return;
		}
		engine(level).onChunkUnload(chunkPos);
	}

	public static void tickLevel(Level level) {
		engine(level).tick();
	}

	public static void onServerLevelLoad(MinecraftServer server, ServerLevel level) {
		BY_LIGHT_ENGINE.put(level.getLightEngine(), engine(level));
	}

	public static void onServerLevelUnload(MinecraftServer server, ServerLevel level) {
		BY_LIGHT_ENGINE.remove(level.getLightEngine());
	}

	public static void requestRelight(Level level, BlockPos pos) {
		engine(level).onBlockChanged(pos);
	}

	public static void requestRescanAll(Level level) {
		engine(level).requestRescanAll();
	}

	/** Registered by the client entrypoint: schedules a remesh of all nearby
	 *  sections on the render thread. Null on a dedicated server. */
	public static volatile Runnable remeshRequester;

	/** Requests a client remesh (engine-side + render-side config changes),
	 *  no-op on a dedicated server or before the client entrypoint ran. */
	public static void requestRemesh() {
		Runnable requester = remeshRequester;
		if (requester != null) {
			requester.run();
		}
	}

	/**
	 * One pass of the mobile (entity/item) light sync: resolves every
	 * loaded entity's mobile bindings and applies them to this level's
	 * engine, then prunes sources the pass did not see (despawned or
	 * unloaded). Call once per tick on the engine's own thread (the server
	 * level tick passes {@code ServerLevel#getAllEntities()}, the client
	 * level tick passes {@code ClientLevel#entitiesForRendering()} plus the
	 * local player).
	 *
	 * @param resolvedOut optional collector for the authoritative mobile set
	 *                    (the server passes one to feed the network sync)
	 */
	public static void syncMobileSources(Level level, Iterable<net.minecraft.world.entity.Entity> entities,
			net.minecraft.world.entity.Entity extraPlayer,
			java.util.List<com.lighthlib.network.MobileLightSync.Entry> resolvedOut) {
		if (!com.lighthlib.api.MobileLightRegistry.hasAnyBindings()) {
			return; // nothing bound: the whole pass is a static emptiness check
		}
		LHCEngine engine = engine(level);
		java.util.List<Object> alive = new java.util.ArrayList<>(16);
		for (net.minecraft.world.entity.Entity entity : entities) {
			applyMobileSource(engine, entity, alive, resolvedOut);
		}
		if (extraPlayer != null) {
			applyMobileSource(engine, extraPlayer, alive, resolvedOut);
		}
		engine.pruneMobileSources(alive, level.getGameTime());
	}

	/** Local-resolution variant (no network collector). */
	public static void syncMobileSources(Level level, Iterable<net.minecraft.world.entity.Entity> entities,
			net.minecraft.world.entity.Entity extraPlayer) {
		syncMobileSources(level, entities, extraPlayer, null);
	}

	private static void applyMobileSource(LHCEngine engine, net.minecraft.world.entity.Entity entity,
			java.util.List<Object> alive,
			java.util.List<com.lighthlib.network.MobileLightSync.Entry> resolvedOut) {
		com.lighthlib.api.MobileLightRegistry.Resolved resolved =
				com.lighthlib.api.MobileLightRegistry.resolve(entity);
		if (resolved == null) {
			return; // not a mobile light: pruned if a stale entry remains
		}
		java.util.UUID key = entity.getUUID();
		alive.add(key);
		engine.setMobileSource(key, entity.blockPosition(), resolved.emission(), resolved.colorRgb(),
				resolved.overrides());
		if (resolvedOut != null) {
			resolvedOut.add(new com.lighthlib.network.MobileLightSync.Entry(key,
					entity.blockPosition().asLong(), resolved.emission(), resolved.colorRgb()));
		}
	}
}
