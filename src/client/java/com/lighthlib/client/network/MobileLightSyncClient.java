package com.lighthlib.client.network;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lighthlib.api.MobileLightRegistry;
import com.lighthlib.impl.LightHLibImpl;
import com.lighthlib.network.MobileLightSync;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;

/**
 * Client side of the mobile-light network sync: applies the server's
 * authoritative mobile source set to the matching client level's engine
 * instead of deriving emission locally.
 *
 * <p>While payload traffic is flowing ({@link #isNetworkSyncActive()}), the
 * client tick skips its local mobile resolution entirely - one authority
 * (the server's complete, never frustum-culled view) drives the client
 * field. The flag resets on disconnect, restoring the local fallback
 * (single-player without an integrated sync, or a server without LightHLib:
 * no payloads arrive, local resolution continues).</p>
 *
 * <p>Per-source overrides are code objects (not serializable), so the client
 * re-resolves them from its own view of the entity when the entity is
 * render-visible; untracked entities use the global config. Override values
 * are static mod config - identical on both sides - so this reconstruction
 * is exact.</p>
 */
public final class MobileLightSyncClient {
	private MobileLightSyncClient() {
	}

	/** Set while the server's payloads are flowing; gates the local sync off. */
	private static volatile boolean networkSyncActive;

	/** True while authoritative network sync is active (payload received). */
	public static boolean isNetworkSyncActive() {
		return networkSyncActive;
	}

	/** Registers the receiver (client init) and the disconnect reset. */
	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(
				MobileLightSync.MobileSyncPayload.TYPE,
				(payload, ctx) -> {
					Minecraft client = ctx.client();
					if (client.isSameThread()) {
						apply(client, payload);
					} else {
						client.execute(() -> apply(client, payload));
					}
				});

		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
				networkSyncActive = false);
	}

	private static void apply(Minecraft client, MobileLightSync.MobileSyncPayload payload) {
		ClientLevel level = client.level;
		if (level == null || !level.dimension().equals(payload.dimension())) {
			return; // stale packet from a level we just left: drops on the floor
		}
		List<MobileLightSync.Entry> updates = payload.updates();
		networkSyncActive = true;

		// per-source overrides are re-resolved locally (same mod code, static
		// values): one pass over the render-visible entities plus the local
		// player (the render list may omit it)
		Map<java.util.UUID, MobileLightRegistry.Resolved> local = Map.of();
		if (!updates.isEmpty()) {
			local = resolveLocal(level, updates);
			Entity player = client.player;
			if (player != null && !local.containsKey(player.getUUID())) {
				MobileLightRegistry.Resolved resolved = MobileLightRegistry.resolve(player);
				if (resolved != null) {
					local.put(player.getUUID(), resolved);
				}
			}
		}

		var engine = LightHLibImpl.engine(level);
		for (MobileLightSync.Entry e : updates) {
			MobileLightRegistry.Resolved resolved = local.get(e.uuid());
			engine.setMobileSource(e.uuid(), BlockPos.of(e.packedPos()), e.emission(),
					e.color(), resolved != null ? resolved.overrides() : null);
		}
		for (java.util.UUID uuid : payload.removals()) {
			// authoritative removal: emission 0 collapses the old cell
			engine.setMobileSource(uuid, null, 0, 0, null);
		}
	}

	/** Resolves overrides for the packet's uuids from the render-visible set. */
	private static Map<java.util.UUID, MobileLightRegistry.Resolved> resolveLocal(
			ClientLevel level, List<MobileLightSync.Entry> updates) {
		Set<java.util.UUID> wanted = new HashSet<>();
		for (MobileLightSync.Entry e : updates) {
			wanted.add(e.uuid());
		}
		Map<java.util.UUID, MobileLightRegistry.Resolved> local = new HashMap<>();
		for (Entity entity : level.entitiesForRendering()) {
			if (local.size() == wanted.size()) {
				break;
			}
			if (wanted.contains(entity.getUUID())) {
				MobileLightRegistry.Resolved resolved = MobileLightRegistry.resolve(entity);
				if (resolved != null) {
					local.put(entity.getUUID(), resolved);
				}
			}
		}
		return local;
	}
}
