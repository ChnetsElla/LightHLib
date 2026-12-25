package com.lighthlib.client.compat.hdr;

import com.lighthlib.client.compat.CompatModule;
import com.lighthlib.client.compat.sodium.SodiumModule;

/**
 * HDR over-bright lightmap: patched core shaders plus an RGBA16F lightmap
 * texture, so 16-bit light renders past the vanilla 15-level maximum.
 *
 * <p>Mutually exclusive with {@link SodiumModule}: Sodium replaces the
 * lightmap render pipeline the HDR shaders patch, so both cannot be active.
 * The module is shipped only by the vanilla build flavor (its classes and
 * shaders are not packaged in the sodium&iris flavor), and activates when no
 * Sodium is installed - a Sodium install therefore always wins.</p>
 */
public final class HdrModule implements CompatModule {

	public static final String ID = "hdr";

	/** Class marker shipped only by the vanilla flavor (compile-time presence). */
	private static final boolean SHIPPED = HdrModule.class.getResource("/hdr.marker") != null;

	@Override
	public String id() {
		return ID;
	}

	@Override
	public String mixinConfig() {
		return "lighthlib.hdr.mixins.json";
	}

	/** True when this build flavor ships the HDR shaders and texture. */
	public static boolean isShipped() {
		return SHIPPED;
	}

	@Override
	public boolean shouldActivate() {
		return SHIPPED && !CompatModule.isModLoaded("sodium");
	}
}
