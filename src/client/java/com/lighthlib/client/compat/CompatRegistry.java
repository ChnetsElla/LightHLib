package com.lighthlib.client.compat;

import com.lighthlib.engine.LightHLibEngineLog;
import net.fabricmc.loader.api.FabricLoader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The compatibility registry: the single place every {@link CompatModule} is
 * declared. Activation runs once, before any compat mixin config is
 * processed, and freezes the result - the {@link CompatMixinPlugin} reads it
 * on the mixin phase (very early), the client initializer reads it later for
 * runtime wiring.
 *
 * <p>Mixin configs are static in {@code fabric.mod.json}, so "don't import the
 * module when its mod is absent" is implemented by registering every config
 * and letting the plugin strip the mixins of inactive modules. A config whose
 * module is inactive ends up with an empty mixin list and applies nothing.</p>
 *
 * <p>Modules are listed by CLASS NAME and loaded reflectively, because the
 * build flavors package different module sets: the default jar ships the HDR
 * module but not the Sodium adapter, the sodium&iris jar the reverse. A
 * module class that is not packaged is skipped silently instead of failing
 * class initialization.</p>
 *
 * <p>Mutual exclusion is expressed in the module itself: the HDR module
 * checks that Sodium is NOT installed, so a Sodium install always wins (its
 * lightmap pipeline replaces the one the HDR shaders patch).</p>
 *
 * <p>To add support for a new mod: implement {@link CompatModule}, add its
 * class name to {@link #MODULE_CLASSES}, put its mixins in
 * {@code com.lighthlib.client.compat.<id>} and list that config in
 * {@code fabric.mod.json}. Nothing else needs to change.</p>
 */
public final class CompatRegistry {

	/** Every compat module class, in evaluation order. New modules go here. */
	private static final String[] MODULE_CLASSES = {
			"com.lighthlib.client.compat.sodium.SodiumModule",
			"com.lighthlib.client.compat.indigo.IndigoModule",
			"com.lighthlib.client.compat.hdr.HdrModule",
	};

	private static final List<CompatModule> MODULES = new ArrayList<>();
	private static volatile boolean initialized;

	private CompatRegistry() {
	}

	/** Resolves the active set once; idempotent and safe from any thread. */
	public static synchronized void init() {
		if (initialized) {
			return;
		}
		for (String name : MODULE_CLASSES) {
			try {
				MODULES.add((CompatModule) Class.forName(name).getDeclaredConstructor().newInstance());
			} catch (ClassNotFoundException notPackaged) {
				// this build flavor does not ship the module (see class comment)
			} catch (ReflectiveOperationException | LinkageError e) {
				LightHLibEngineLog.LOGGER.warn("[LHLib/Compat] module {} failed to load", name, e);
			}
		}
		initialized = true;
		List<String> active = new ArrayList<>();
		for (CompatModule module : MODULES) {
			if (module.shouldActivate()) {
				active.add(module.id());
			}
		}
		LightHLibEngineLog.LOGGER.info("[LHLib/Compat] packaged: {} | active: {}",
				MODULES.stream().map(CompatModule::id).toList(),
				active.isEmpty() ? "<none>" : active);
	}

	/** The module registered under {@code id}, or null (not packaged). */
	public static CompatModule get(String id) {
		init();
		for (CompatModule module : MODULES) {
			if (module.id().equals(id)) {
				return module;
			}
		}
		return null;
	}

	/** True when {@code id} is a packaged AND activated module. */
	public static boolean isActive(String id) {
		CompatModule module = get(id);
		return module != null && module.shouldActivate();
	}

	/** Every activated module, in declaration order (for runtime wiring). */
	public static List<CompatModule> activeModules() {
		init();
		List<CompatModule> active = new ArrayList<>();
		for (CompatModule module : MODULES) {
			if (module.shouldActivate()) {
				active.add(module);
			}
		}
		return Collections.unmodifiableList(active);
	}

	/** Runs {@link CompatModule#onActivate()} for every activated module. */
	public static void activateAll() {
		for (CompatModule module : activeModules()) {
			module.onActivate();
			LightHLibEngineLog.LOGGER.info("[LHLib/Compat] module '{}' active (target: {})",
					module.id(), module.targetModId() == null ? "<built-in>" : module.targetModId());
		}
	}

	/** Number of mods the loader reports (diagnostics only). */
	static int loadedModCount() {
		return FabricLoader.getInstance().getAllMods().size();
	}
}
