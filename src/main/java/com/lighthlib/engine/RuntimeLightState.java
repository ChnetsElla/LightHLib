package com.lighthlib.engine;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.lighthlib.api.HLight;
import com.lighthlib.api.HLightRegistry;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;

/**
 * Deferred propagation bookkeeping of the runtime property control
 * ({@code HLight.turnOffHLight/turnOnHLight/setHLightIntensity/setHLightColor}).
 *
 * <p>HLight setters are callable from any thread; they flip the light's
 * volatile runtime state immediately (every emission/color consumer reads it
 * live) and mark the light here. The engine-side effect - block sources keep
 * their pre-change emission in the field until re-checked - is driven from
 * the tick endpoints: each engine's tick calls {@link #flushServer} or
 * {@link #flushClient}, which re-checks every source cell of that engine
 * bound to a changed light ({@code requestReflood}: collapse + rescan, so
 * intensity/switch changes drain and re-flood, color changes repaint the
 * provenance). Mobile sources need no flush - the per-tick sync resolves
 * through the HLight's runtime-gated emission functions anyway.</p>
 *
 * <p>Chained calls on one light within a tick merge into one entry (one
 * reflood per light per engine per tick). Entries are consumed per side:
 * server-done and client-done flags cover the single-process case (integrated
 * server: both sides flush before removal); a stale-time safety net drops
 * entries neither side consumed (e.g. a dedicated client after a remote-only
 * change).</p>
 */
public final class RuntimeLightState {
	private RuntimeLightState() {
	}

	/** Pending change: merged relight/reflood flags plus per-side consumption. */
	private static final class Change {
		volatile boolean relight;
		volatile boolean reflood;
		volatile boolean serverDone;
		volatile boolean clientDone;
		final long created = System.currentTimeMillis();
	}

	/** Changed lights and their pending propagation kinds. */
	private static final Map<HLight, Change> PENDING = new ConcurrentHashMap<>();

	/** Stale window (ms): entries unconsumed by both sides after this are
	 *  dropped (remote-topology safety net; normal consumption is 1 tick). */
	private static final long STALE_MS = 600;

	/**
	 * Marks a light changed: {@code relight} = intensity/switch changed
	 * (emission consumers must re-check), {@code reflood} = color changed
	 * (provenance must repaint). Flags merge per light, so a setter chain
	 * produces a single flush. Called by the HLight setters; not part of the
	 * public API surface.
	 */
	public static void markChanged(HLight light, boolean relight, boolean reflood) {
		PENDING.compute(light, (k, c) -> {
			if (c == null) {
				c = new Change();
			}
			c.relight |= relight;
			c.reflood |= reflood;
			return c;
		});
	}

	/** Server tick endpoint: re-checks this engine's sources bound to
	 *  changed lights (call once per server level tick, on the level thread). */
	public static void flushServer(LHCEngine engine) {
		flush(engine, true);
	}

	/** Client tick endpoint: same, for the client's engine (call once per
	 *  client level tick, on the render/client thread). */
	public static void flushClient(LHCEngine engine) {
		flush(engine, false);
	}

	private static void flush(LHCEngine engine, boolean server) {
		if (PENDING.isEmpty() || engine.sourcesByChunk.isEmpty()) {
			// still age out stale entries even when this engine has no sources
			if (!PENDING.isEmpty()) {
				expireStale();
			}
			return;
		}
		long now = System.currentTimeMillis();
		for (Map.Entry<HLight, Change> e : PENDING.entrySet()) {
			Change c = e.getValue();
			if (now - c.created > STALE_MS) {
				PENDING.remove(e.getKey(), c);
				continue;
			}
			if (server ? c.serverDone : c.clientDone) {
				continue;
			}
			apply(engine, e.getKey(), c);
			if (server) {
				c.serverDone = true;
			} else {
				c.clientDone = true;
			}
			if (c.serverDone && c.clientDone) {
				PENDING.remove(e.getKey(), c);
			}
		}
	}

	/** Drops entries no side consumed within the stale window. */
	private static void expireStale() {
		long now = System.currentTimeMillis();
		for (Map.Entry<HLight, Change> e : PENDING.entrySet()) {
			Change c = e.getValue();
			if (now - c.created > STALE_MS) {
				PENDING.remove(e.getKey(), c);
			}
		}
	}

	/** Re-checks every source cell of the engine bound to the changed light. */
	private static void apply(LHCEngine engine, HLight light, Change c) {
		for (LongOpenHashSet sources : engine.sourcesByChunk.values()) {
			for (LongIterator it = sources.iterator(); it.hasNext(); ) {
				long srcPacked = it.nextLong();
				BlockPos srcPos = BlockPos.of(srcPacked);
				HLightRegistry.Entry entry = HLightRegistry.entry(
						engine.level().getBlockState(srcPos).getBlock());
				if (entry == null || entry.hLight() != light) {
					continue;
				}
				// requestReflood = cross-thread-safe collapse + rescan: the
				// intensity/switch change drains and re-floods, the color
				// change repaints the provenance (both flags collapse to the
				// same primitive here - a re-check recomputes everything)
				engine.requestReflood(srcPos);
			}
		}
	}
}
