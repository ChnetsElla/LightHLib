package com.lighthlib.client.compat;

import net.fabricmc.loader.api.FabricLoader;

/**
 * One compatibility module: an adapter that makes LightHLib work with a
 * specific external mod (or, for the HDR module, with a specific renderer
 * configuration). Modules are discovered through {@link CompatRegistry},
 * activated once at client init by {@link #shouldActivate()}, and then
 * drive two things:
 *
 * <ul>
 *   <li>the mixin config plugin {@link CompatMixinPlugin}, which lets only
 *       the mixins of activated modules apply (so an inactive module's
 *       classes never touch a class that is not there); and</li>
 *   <li>an optional {@link #onActivate()} hook for runtime wiring.</li>
 * </ul>
 *
 * <p>To add support for a new mod: implement this interface, add the class
 * to {@code CompatRegistry.MODULES}, put its mixins in their own config
 * (package {@code com.lighthlib.client.compat.<id>}) and list that config
 * in {@code fabric.mod.json}. Nothing else needs to change.</p>
 */
public interface CompatModule {

	/** Stable identifier, also the mixin sub-package name and log tag. */
	String id();

	/** True when this module's mixins and runtime wiring should be active. */
	boolean shouldActivate();

	/** The mixin config this module owns, or null when it has none. */
	default String mixinConfig() {
		return null;
	}

	/** Runtime wiring after activation (client init, render thread). */
	default void onActivate() {
	}

	/** The Fabric mod id this module adapts to, for logging/diagnostics. */
	default String targetModId() {
		return null;
	}

	/** True when {@code modId} is loaded in the current game instance. */
	static boolean isModLoaded(String modId) {
		return modId != null && FabricLoader.getInstance().isModLoaded(modId);
	}
}
