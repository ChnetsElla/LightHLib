package com.lighthlib.client;

import com.lighthlib.api.HLightMath;
import com.lighthlib.client.compat.CompatRegistry;
import com.lighthlib.client.compat.SectionRefresher;
import com.lighthlib.client.compat.hdr.HdrModule;
import com.lighthlib.engine.LHCEngine;
import com.lighthlib.engine.LHCEConfig;
import com.lighthlib.impl.LightHLibImpl;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;

/**
 * Client side of LightHLib:
 *
 * <ul>
 *   <li>ticks the LHCE engine of the current client level;</li>
 *   <li>feeds chunk load/unload events into the engine;</li>
 *   <li>marks sections dirty when the 16-bit field changes so meshes (and the
 *       boosted sub-texel light coordinates) are rebuilt.</li>
 * </ul>
 */
public class LightHLibClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		LHCEConfig.get();
		Minecraft minecraft = Minecraft.getInstance();

		// compat layer: decide once which external-mod adapters are active
		// (the mixin plugin already consulted the same registry on the mixin
		// phase), run their runtime wiring, and let the HDR flag follow the
		// activated module set instead of the build flavor alone
		CompatRegistry.activateAll();
		HLightMath.setHdrActiveResolver(() -> CompatRegistry.isActive(HdrModule.ID));

		// render hooks may receive non-Level light getters (e.g. chunk meshing's
		// RenderSectionRegion); give them a way to resolve the current level
		LHCEngine.setClientLevelSupplier(() -> Minecraft.getInstance().level);

		ClientChunkEvents.CHUNK_LOAD.register((level, chunk) ->
				LightHLibImpl.onChunkLoad(level, chunk.getPos()));
		ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) ->
				LightHLibImpl.onChunkUnload(level, chunk.getPos()));

		ClientTickEvents.END_LEVEL_TICK.register(level -> {
			LHCEngine engine = LightHLibImpl.engine(level);
			engine.setUpdateListener(LightHLibClient::markSectionsDirty);
			// mobile (entity/item) lights: while the server's authoritative
			// network sync is flowing, the client applies network values only
			// (MobileLightSyncClient) - one authority, the server's complete
			// entity view. Otherwise resolve locally before the engine tick so
			// their waves drain in the very same tick; the local player is
			// passed explicitly in case the render list omits it
			if (!com.lighthlib.client.network.MobileLightSyncClient.isNetworkSyncActive()) {
				LightHLibImpl.syncMobileSources(level, level.entitiesForRendering(),
						minecraft.player);
			}
			// runtime property control (turnOff/turnOn/setHLight*): re-check
			// this level's sources bound to lights changed since the last tick
			com.lighthlib.engine.RuntimeLightState.flushClient(engine);
			engine.tick();
			reMarkPendingSections();
		});

		// mobile-light network sync: apply the server's authoritative set
		com.lighthlib.client.network.MobileLightSyncClient.initialize();

		// engine-side and render-side config changes (/hl reload, ModMenu) get
		// an immediate remesh instead of "press F3+A yourself"
		LightHLibImpl.remeshRequester = () -> {
			if (minecraft.isSameThread()) {
				SectionRefresher.refresh();
			} else {
				minecraft.execute(() -> SectionRefresher.refresh());
			}
		};
	}

	public static void markSectionsDirty(LongOpenHashSet sections) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null) {
			return;
		}
		for (LongIterator it = sections.iterator(); it.hasNext(); ) {
			long packed = it.nextLong();
			level.setSectionDirtyWithNeighbors(
					SectionPos.x(packed),
					SectionPos.y(packed),
					SectionPos.z(packed));
		}
		// Sodium only schedules a rebuild for sections that are already built
		// (RenderSectionManager.scheduleRebuild checks `section.isBuilt()`), so
		// a dirty mark that lands while a section is still waiting for its
		// first build at world entry is silently dropped and that first mesh is
		// built from a half-propagated field. Echo the marks on the next ticks
		// so sections built after the settle still get one rebuild.
		if (echoLevel == null) {
			REMARK_SECTIONS.addAll(sections);
			REMARK_TICKS = REMARK_ECHO_TICKS;
		}
	}

	private static final int REMARK_ECHO_TICKS = 40;
	private static final LongOpenHashSet REMARK_SECTIONS = new LongOpenHashSet();
	private static int REMARK_TICKS;
	private static LongOpenHashSet echoLevel;

	/** Client level tick: re-issues the remembered section marks (render thread). */
	private static void reMarkPendingSections() {
		if (REMARK_TICKS <= 0 || REMARK_SECTIONS.isEmpty()) {
			return;
		}
		REMARK_TICKS--;
		if (REMARK_TICKS == 0) {
			REMARK_SECTIONS.clear();
			return;
		}
		echoLevel = REMARK_SECTIONS;
		try {
			markSectionsDirty(REMARK_SECTIONS);
		} finally {
			echoLevel = null;
		}
	}
}
