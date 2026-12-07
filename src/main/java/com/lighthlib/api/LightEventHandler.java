package com.lighthlib.api;

/**
 * The full lifecycle interface of the logic light event system, for mods
 * that prefer one object over individual lambdas:
 *
 * <ul>
 *   <li>{@link #onEnter} - the entity's cell entered this light's field (fires once);</li>
 *   <li>{@link #onStay} - the entity stays inside, throttled to the source's
 *       stay interval (default 20 ticks);</li>
 *   <li>{@link #onExit} - the entity's cell left the field (fires once).</li>
 * </ul>
 *
 * <p>Attach via {@code HLightDrop.eventHandler(...)}; all callbacks run on
 * the server's main thread.</p>
 */
@org.jetbrains.annotations.ApiStatus.Experimental
public interface LightEventHandler {
	default void onEnter(LightEventContext ctx) {
	}

	default void onStay(LightEventContext ctx) {
	}

	default void onExit(LightEventContext ctx) {
	}
}
