package com.lighthlib.api;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * An immutable snapshot of the moment a logic light event fires, handed to
 * the registered callbacks of the source's {@link HLight}.
 *
 * <p>Generated once per trigger on the server's main thread (logic events
 * are server-side only): {@code currentIntensity} is the full 16-bit light
 * value at the entity's position, {@code mixedColor} the blended 0xRRGGBB
 * color there (the same value rendering uses).</p>
 */
@org.jetbrains.annotations.ApiStatus.Experimental
public record LightEventContext(
		Level level,
		BlockPos sourcePos,
		Entity entity,
		HLight light,
		int currentIntensity,
		int mixedColor) {
}
