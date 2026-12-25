package com.lighthlib.api;

/**
 * The static form of the runtime property control: importable entry points
 * equivalent to the {@link HLight} object methods ({@code turnOffHLight} /
 * {@code turnOnHLight} / {@code setHLightIntensity} / {@code setHLightColor}).
 *
 * <p>The object methods remain the primary definition-level API; this class
 * exists for the call sites that resolve the {@link HLight} lazily - it
 * tolerates a null light (the lookup may miss: a block with no HLib binding,
 * an unregistered key, a position lit by nothing), so the common resolve-
 * and-control chains collapse to one line each:</p>
 *
 * <pre>{@code
 * HLightControl.TurnOffHLight(HLightRegistry.hLightOf(block));
 * HLightControl.SetHLightColor(HLight.get(key), "#FF6600");
 * HLightControl.TurnOnHLight(LightHLib.LHCE(level).sourceHLight(pos));
 * }</pre>
 *
 * <p>Semantics are exactly the object methods': {@code TurnOnHLight} is the
 * on+reset (clears both overrides - always {@code TurnOn -> Set*} order),
 * {@code TurnOffHLight} keeps the overrides, effects apply from the next
 * propagation pass, nothing is persisted. See the {@link HLight} methods for
 * the full contract.</p>
 */
public final class HLightControl {
	private HLightControl() {
	}

	/**
	 * Turns the light off everywhere it is bound (block, item and entity
	 * ends together): the effective emission becomes 0 on the next
	 * propagation pass. Keeps the intensity/color overrides; the next
	 * {@link #TurnOnHLight(HLight)} clears them. No-op when {@code light}
	 * is null.
	 */
	public static void TurnOffHLight(HLight light) {
		if (light != null) {
			light.turnOffHLight();
		}
	}

	/**
	 * Turns the light back on <b>and resets it</b>: clears the intensity
	 * and color overrides, returning every bound source to its declared
	 * function and color. Always call before
	 * {@link #SetHLightIntensity}/{@link #SetHLightColor} in a sequence (a
	 * set-then-turnOn chain silently discards the sets). No-op when
	 * {@code light} is null.
	 */
	public static void TurnOnHLight(HLight light) {
		if (light != null) {
			light.turnOnHLight();
		}
	}

	/**
	 * Sets the runtime intensity override (16-bit level 0..65535, clamped):
	 * every bound source emits exactly this level while set, and the declared
	 * emission functions are not evaluated. Effective from the next
	 * propagation pass. No-op when {@code light} is null.
	 */
	public static void SetHLightIntensity(HLight light, int level) {
		if (light != null) {
			light.setHLightIntensity(level);
		}
	}

	/**
	 * Sets the runtime color override (packed {@code 0xRRGGBB}): every bound
	 * source's field repaints with this color from the next propagation pass.
	 * No-op when {@code light} is null.
	 */
	public static void SetHLightColor(HLight light, int rgb) {
		if (light != null) {
			light.setHLightColor(rgb);
		}
	}

	/**
	 * Sets the runtime color override from a {@code "#RRGGBB"} or
	 * {@code "RRGGBB"} hexadecimal string. No-op when {@code light} is null.
	 */
	public static void SetHLightColor(HLight light, String hex) {
		if (light != null) {
			light.setHLightColor(hex);
		}
	}
}
