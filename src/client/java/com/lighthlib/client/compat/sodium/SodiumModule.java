package com.lighthlib.client.compat.sodium;

import com.lighthlib.client.compat.CompatModule;

/**
 * Sodium (Scalium terrain renderer) compatibility: the light-pipeline tint
 * hook and the fluid-renderer fold. Active when the {@code sodium} mod is
 * loaded. Ships only in the sodium&iris build flavor (the vanilla flavor
 * does not compile the Sodium classes at all), so on the vanilla flavor the
 * module is present but never activates.
 */
public final class SodiumModule implements CompatModule {

	public static final String ID = "sodium";

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String targetModId() {
		return "sodium";
	}

	@Override
	public String mixinConfig() {
		return "lighthlib.sodium.mixins.json";
	}

	@Override
	public boolean shouldActivate() {
		return CompatModule.isModLoaded("sodium");
	}
}
