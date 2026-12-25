package com.lighthlib.client.compat.indigo;

import com.lighthlib.client.compat.CompatModule;

/**
 * Indigo (Fabric Renderer API's default terrain renderer) compatibility:
 * redirects the colored-light multiply onto Indigo's per-quad transform.
 * Active whenever Fabric API is present, since Indigo is its built-in
 * renderer - which is every supported installation.
 */
public final class IndigoModule implements CompatModule {

	public static final String ID = "indigo";

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String targetModId() {
		return "fabric-renderer-api-v1";
	}

	@Override
	public String mixinConfig() {
		return "lighthlib.compat.mixins.json";
	}

	@Override
	public boolean shouldActivate() {
		return CompatModule.isModLoaded("fabric-renderer-api-v1");
	}
}
