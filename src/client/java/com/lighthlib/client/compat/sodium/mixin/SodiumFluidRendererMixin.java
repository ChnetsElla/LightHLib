package com.lighthlib.client.compat.sodium.mixin;

import net.caffeinemc.mods.sodium.api.util.ColorARGB;
import net.caffeinemc.mods.sodium.api.util.ColorMixer;
import net.caffeinemc.mods.sodium.client.model.light.LightPipeline;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadViewMutable;
import net.caffeinemc.mods.sodium.client.model.quad.properties.ModelQuadFacing;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.buffers.ChunkModelBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.material.Material;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.TranslucentGeometryCollector;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Carries the colored-light tint produced by {@link SodiumLightPipelineMixin}
 * into the fluid vertex colors: Sodium's {@code DefaultFluidRenderer} takes
 * the colors of a fluid quad from its color provider (water/biome tint) and
 * never reads the quad's own color, so a tint written to the quad by the
 * light pipeline would be dropped here. {@code quadColors} is already ABGR
 * at this point; the quad color is ARGB.
 *
 * <p>The renderer reuses one {@code ModelQuad} for every fluid face and
 * never clears it, and emits each face through up to three
 * {@code writeQuad} passes. The quad colors are therefore reset before each
 * {@code updateQuad}, and the tint is folded into {@code quadColors} exactly
 * once per face (first pass only) so neither stale tints nor compounding
 * brightness can leak between faces or passes.</p>
 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer", remap = false)
public abstract class SodiumFluidRendererMixin {

	@Shadow
	private int[] quadColors;

	/**
	 * The renderer keeps a single {@code ModelQuad} for every fluid face and
	 * never clears it; a tint stored there by the light pipeline would
	 * survive into the next (possibly unlit) face. Reset the colors before
	 * {@code updateQuad} runs the light pipeline, which writes them fresh.
	 */
	@Inject(method = "writeQuad", at = @At("HEAD"), remap = false)
	private void lighthlib$tintFluidQuad(ChunkModelBuilder builder, TranslucentGeometryCollector collector,
										 Material material, BlockPos offset, ModelQuadView quad,
										 ModelQuadFacing facing, boolean flip, CallbackInfo ci) {
		int[] colors = this.quadColors;
		// The quad is emitted up to three times (both faces / the flipped
		// copy). Multiply the provider color only once - folding into
		// quadColors itself would compound the tint on every pass and make
		// the brightness depend on which passes a face happens to get.
		for (int i = 0; i < 4 && i < colors.length; i++) {
			int tint = quad.sodium$getColor(i);
			if ((tint >>> 24) != 0 && !FOLDED.get()) {
				colors[i] = ColorMixer.mulComponentWise(colors[i], ColorARGB.toABGR(tint));
			}
		}
		FOLDED.set(true);
	}

	/** Reset per fluid cell: {@code updateQuad} runs before the write passes.
	 *  The last two parameters must be the exact erased types ({@code ColorProvider},
	 *  {@code FluidState}) - Mixin matches handler parameters against the target
	 *  descriptor, and an {@code Object} placeholder silently fails the
	 *  injection, which leaves {@code FOLDED} stuck at true after the first
	 *  face and stops every later fluid from being tinted. */
	@Inject(method = "updateQuad", at = @At("HEAD"), remap = false)
	private void lighthlib$resetFluidQuadColor(ModelQuadViewMutable quad, LevelSlice level, BlockPos pos, LightPipeline lighter,
											   Direction dir, ModelQuadFacing facing, float brightness,
											   net.caffeinemc.mods.sodium.client.model.color.ColorProvider<net.minecraft.world.level.material.FluidState> colorProvider,
											   net.minecraft.world.level.material.FluidState fluidState, CallbackInfo ci) {
		FOLDED.set(false);
		for (int i = 0; i < 4; i++) {
			quad.setColor(i, 0);
		}
	}

	private static final ThreadLocal<Boolean> FOLDED = ThreadLocal.withInitial(() -> false);
}
