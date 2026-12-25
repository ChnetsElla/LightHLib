package com.lighthlib.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.fabricmc.fabric.api.networking.v1.PacketSender;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.Level;

/**
 * Server-authoritative network sync of mobile (entity/item) light sources.
 *
 * <p>The server's mobile sync pass resolves every bound entity through
 * {@code MobileLightRegistry} (its entity view is complete - never frustum-
 * culled) and broadcasts the authoritative {@code {uuid, pos, emission,
 * color}} set to the players of each level. Clients apply the values instead
 * of deriving their own, which closes the two multiplayer gaps of the local
 * per-side resolution: emission functions reading server-private state used
 * to evaluate to defaults on the client, and frustum-culled entities used to
 * flicker (that one is also mitigated by the engine's grace window for the
 * local fallback mode).</p>
 *
 * <p>Per-source overrides (falloff, curves, tint - code objects, not
 * serializable) are re-resolved client-side from the shared mod code when the
 * entity is render-visible there; untracked entities fall back to the global
 * config. The per-source override VALUES are static config, identical on both
 * sides, so this reconstruction is exact.</p>
 *
 * <p>Protocol: one clientbound payload per level per tick carrying only the
 * diff against the last broadcast (new/changed entries plus removals); a full
 * snapshot is re-broadcast every {@link #FULL_SYNC_INTERVAL} ticks so a player
 * who switched levels converges without a dedicated join packet (joins also
 * trigger a full send). The packet carries the dimension key; clients apply
 * it only to the matching level.</p>
 *
 * <p>Fallback: a client on a server WITHOUT LightHLib receives no payloads
 * and keeps resolving locally ({@code MobileLightSyncClient}); a vanilla
 * client without LightHLib is skipped via {@code canSend}.</p>
 */
public final class MobileLightSync {
	private MobileLightSync() {
	}

	/** One authoritative mobile source entry as broadcast to clients. */
	public record Entry(UUID uuid, long packedPos, int emission, int color) {
	}

	/** Clientbound payload: dimension + the tick's diff (or full snapshot). */
	public record MobileSyncPayload(ResourceKey<Level> dimension, List<Entry> updates,
			List<UUID> removals) implements CustomPacketPayload {
		public static final Type<MobileSyncPayload> TYPE =
				// 26.3's createType(String) takes the PATH only and pins the
				// minecraft default namespace ("ns:path" input puts the colon
				// into the path -> IdentifierException at clinit); a mod-owned
				// channel id must be constructed directly from an Identifier
				new CustomPacketPayload.Type<>(
						Identifier.fromNamespaceAndPath("lighthlib", "mobile_sync"));

		public static final StreamCodec<RegistryFriendlyByteBuf, MobileSyncPayload> CODEC =
				StreamCodec.of(MobileSyncPayload::encode, MobileSyncPayload::decode);

		@Override
		public Type<? extends CustomPacketPayload> type() {
			return TYPE;
		}

		private static void encode(RegistryFriendlyByteBuf buf, MobileSyncPayload payload) {
			buf.writeResourceKey(payload.dimension);
			buf.writeVarInt(payload.updates.size());
			for (Entry e : payload.updates) {
				buf.writeUUID(e.uuid());
				buf.writeLong(e.packedPos());
				buf.writeVarInt(e.emission());
				buf.writeVarInt(e.color());
			}
			buf.writeVarInt(payload.removals.size());
			for (UUID uuid : payload.removals) {
				buf.writeUUID(uuid);
			}
		}

		private static MobileSyncPayload decode(RegistryFriendlyByteBuf buf) {
			ResourceKey<Level> dimension = buf.readResourceKey(Registries.DIMENSION);
			int updateCount = buf.readVarInt();
			List<Entry> updates = new ArrayList<>(updateCount);
			for (int i = 0; i < updateCount; i++) {
				updates.add(new Entry(buf.readUUID(), buf.readLong(),
						buf.readVarInt(), buf.readVarInt()));
			}
			int removalCount = buf.readVarInt();
			List<UUID> removals = new ArrayList<>(removalCount);
			for (int i = 0; i < removalCount; i++) {
				removals.add(buf.readUUID());
			}
			return new MobileSyncPayload(dimension, updates, removals);
		}
	}

	/** Last broadcast state per level (the diff base). */
	private static final Map<ServerLevel, Map<UUID, Entry>> LAST_SENT =
			new ConcurrentHashMap<>();
	/** Ticks since each level's last full broadcast (join/switch convergence). */
	private static final Map<ServerLevel, Integer> FULL_SYNC_CLOCK =
			new ConcurrentHashMap<>();
	/** Full snapshots every N ticks: dimension switches converge within ~5s. */
	private static final int FULL_SYNC_INTERVAL = 100;

	/** Registers the payload type and the join/unload hooks. Common init. */
	public static void initialize() {
		PayloadTypeRegistry.clientboundPlay().register(MobileSyncPayload.TYPE,
				MobileSyncPayload.CODEC);

		// a player joining (connection ready) gets the full snapshot of the
		// level they are in, so their diff stream starts from a known base
		ServerPlayConnectionEvents.JOIN.register(MobileLightSync::onPlayerJoin);

		net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents.UNLOAD
				.register((server, level) -> {
					LAST_SENT.remove(level);
					FULL_SYNC_CLOCK.remove(level);
				});
	}

	private static void onPlayerJoin(ServerGamePacketListenerImpl handler,
			PacketSender sender, MinecraftServer server) {
		ServerPlayer player = handler.player;
		if (player != null && player.level() instanceof ServerLevel level) {
			broadcast(level, List.copyOf(LAST_SENT.getOrDefault(level, Map.of()).values()),
					List.of(), player);
		}
	}

	/**
	 * Broadcasts the level's authoritative mobile set: computes the diff
	 * against the last broadcast and sends one payload to every player of the
	 * level whose client supports the channel. {@code current} is the
	 * server's resolved mobile entries for this tick (may be empty).
	 */
	public static void syncToPlayers(ServerLevel level, List<Entry> current) {
		Map<UUID, Entry> currentMap = new java.util.HashMap<>(current.size() * 2);
		for (Entry e : current) {
			currentMap.put(e.uuid(), e);
		}
		Map<UUID, Entry> last = LAST_SENT.get(level);
		int clock = FULL_SYNC_CLOCK.merge(level, 1, Integer::sum);
		boolean full = last == null || clock >= FULL_SYNC_INTERVAL;

		List<Entry> updates;
		List<UUID> removals = new ArrayList<>();
		if (full) {
			updates = List.copyOf(currentMap.values());
			if (last != null) {
				for (UUID uuid : last.keySet()) {
					if (!currentMap.containsKey(uuid)) {
						removals.add(uuid);
					}
				}
			}
			FULL_SYNC_CLOCK.put(level, 0);
		} else {
			updates = new ArrayList<>();
			for (Entry e : currentMap.values()) {
				Entry prev = last.get(e.uuid());
				if (prev == null || prev.packedPos() != e.packedPos()
						|| prev.emission() != e.emission() || prev.color() != e.color()) {
					updates.add(e);
				}
			}
			for (UUID uuid : last.keySet()) {
				if (!currentMap.containsKey(uuid)) {
					removals.add(uuid);
				}
			}
			if (updates.isEmpty() && removals.isEmpty()) {
				return; // nothing changed since the last broadcast
			}
		}

		broadcast(level, updates, removals, null);
		Map<UUID, Entry> snapshot = currentMap.isEmpty()
				? Map.of() : java.util.Collections.unmodifiableMap(currentMap);
		LAST_SENT.put(level, snapshot);
	}

	/** Sends the payload to every (or one specific) receiver in the level. */
	private static void broadcast(ServerLevel level, List<Entry> updates, List<UUID> removals,
			ServerPlayer only) {
		if (updates.isEmpty() && removals.isEmpty()) {
			return;
		}
		MobileSyncPayload payload = new MobileSyncPayload(level.dimension(), updates, removals);
		if (only != null) {
			if (ServerPlayNetworking.canSend(only, MobileSyncPayload.TYPE)) {
				ServerPlayNetworking.send(only, payload);
			}
			return;
		}
		for (ServerPlayer player : PlayerLookup.level(level)) {
			if (ServerPlayNetworking.canSend(player, MobileSyncPayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/** Diagnostics ({@code /hl status}): mobile entries last broadcast for a level. */
	public static int lastBroadcastCount(ServerLevel level) {
		Map<UUID, Entry> last = LAST_SENT.get(level);
		return last == null ? 0 : last.size();
	}
}
