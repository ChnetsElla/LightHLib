package com.lighthlib.client.render;

import com.lighthlib.api.HLightMath;
import com.lighthlib.api.HLightRegistry;
import com.lighthlib.engine.LHCEngine;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Thread-local render context + the LHCE colored-light multiplies.
 *
 * <p>Two contexts are tracked: the block being tesselated (opened around
 * {@code ModelBlockRenderer.tesselateBlock} / Indigo's replacement of it) and
 * the entity being submitted (opened around
 * {@code EntityRenderDispatcher.submit}). Both the vanilla terrain path and
 * the Fabric Renderer API path multiply final vertex colors by the LHCE color
 * resolved at those positions; the render-state entity pipeline bakes the
 * tint into {@code SubmitNodeCollector.submitModel}'s color argument.</p>
 */
public final class RenderTintContext {
	/** [BlockAndTintGetter, BlockPos] of the block being tesselated. */
	private static final ThreadLocal<Object[]> CONTEXT = new ThreadLocal<>();
	/** Block position of the entity currently being submitted. */
	private static final ThreadLocal<BlockPos> ENTITY_POS = new ThreadLocal<>();

	private RenderTintContext() {
	}

	/** Opens the render context for the current thread (one block at a time). */
	public static void begin(BlockAndTintGetter level, BlockPos pos) {
		CONTEXT.set(new Object[]{level, pos});
	}

	/** Closes the render context for the current thread. */
	public static void end() {
		CONTEXT.remove();
	}

	/**
	 * True when the tessellated block itself emits vanilla light WITHOUT an
	 * HLib binding: the surface of a pure vanilla (or third-party) light
	 * source keeps its own color inside an LHCE field instead of being
	 * cross-tinted. Only the source's own model is exempt - surfaces merely
	 * adjacent to it (the ground under a torch) tint normally.
	 *
	 * <p>A block WITH an HLib binding does not keep this exemption: its
	 * vanilla emission is only the 0-15 fallback of its own HLib light, and
	 * the bound source's own surface tints with the field color like any lit
	 * surface (see {@link #isBoundSourceCell}).</p>
	 */
	private static boolean isVanillaLightSource(Level level, BlockPos pos) {
		return level.getBlockState(pos).getLightEmission() > 0
				&& !isBoundSourceCell(level, pos);
	}

	/**
	 * True when the block at {@code pos} carries an HLib light binding
	 * (emission/color/dynamic of any style - component, lightLevel-wired,
	 * runtime or HLight-object): the cell is a bound source's own cell. There
	 * the vanilla block-light byte is just the source's own 0-15 fallback (or
	 * nothing at all), not an independent vanilla light, so the vanilla-
	 * dominance gates below do not apply: the bound source's own surface, its
	 * ambience particles and anything rendered in the cell tint with the LHCE
	 * field color at full effect.
	 */
	private static boolean isBoundSourceCell(Level level, BlockPos pos) {
		return HLightRegistry.entry(level.getBlockState(pos).getBlock()) != null;
	}

	/**
	 * Vanilla-path multiply: multiplies the final quad colors by the LHCE
	 * color at the context's block position; no-op when no context is open
	 * or nothing applies.
	 */
	public static void tint(QuadInstance instance, BakedQuad quad) {
		if (!com.lighthlib.engine.LHCEConfig.get().enableColoredLight) {
			return; // colored-light master switch off: brightness only
		}
		Object[] context = CONTEXT.get();
		if (context == null) {
			return;
		}
		BlockPos pos = (BlockPos) context[1];
		Level realLevel = ((BlockAndTintGetter) context[0]) instanceof Level direct ? direct : LHCEngine.clientLevel();
		if (realLevel == null) {
			return;
		}
		if (isVanillaLightSource(realLevel, pos)) {
			return;
		}
		LHCEngine engine = LHCEngine.forLevel(realLevel);
		int color = engine.renderColor(pos);
		if (color == HLightMath.WHITE_RGB && quad != null) {
			// opaque surfaces of low-level fields carry no light in their own
			// cell (full dampening); the face is actually lit by the adjacent
			// cell, so sample the face's direction offset once more
			color = engine.renderColor(pos.relative(quad.direction()));
		}
		if (color == HLightMath.WHITE_RGB) {
			return;
		}
		instance.multiplyColor(0xFF000000 | color);
	}

	/**
	 * The LHCE color multiply on the Fabric Renderer API (Indigo) terrain path:
	 * called at transform's RETURN, after shade/tint/AO contributions are
	 * final and the quad is about to be emitted.
	 *
	 * <p>The tint's saturation follows each vertex's (boosted) block-light byte,
	 * and a vanilla-dominance gate applies it per vertex: only vertices whose
	 * byte exceeds what vanilla block light at this position can explain are
	 * tinted, so vanilla sources (torches, glowstone) keep their own color even
	 * inside a field.</p>
	 */
	public static void tintFapiQuad(MutableQuadView quad) {
		if (!com.lighthlib.engine.LHCEConfig.get().enableColoredLight) {
			return; // colored-light master switch off: brightness only
		}
		Object[] context = CONTEXT.get();
		if (context == null) {
			return;
		}
		BlockPos pos = (BlockPos) context[1];
		Level realLevel = ((BlockAndTintGetter) context[0]) instanceof Level direct ? direct : LHCEngine.clientLevel();
		if (realLevel == null) {
			return;
		}
		if (isVanillaLightSource(realLevel, pos)) {
			return;
		}
		LHCEngine engine = LHCEngine.forLevel(realLevel);
		int color = engine.renderColor(pos);
		// the cell the tint's saturation is read from: the quad's own cell,
		// or the adjacent cell when the surface is lit through its face
		BlockPos colorPos = pos;
		if (color == HLightMath.WHITE_RGB) {
			// opaque surfaces of low-level fields carry no light in their own
			// cell (full dampening); the face is actually lit by the adjacent
			// cell, so sample the quad's light face offset once more
			colorPos = pos.relative(quad.lightFace());
			color = engine.renderColor(colorPos);
		}
		if (color == HLightMath.WHITE_RGB) {
			return;
		}
		int vanillaByte = realLevel.getBrightness(LightLayer.BLOCK, pos) << 4;
		// on a bound source's own cell the vanilla byte is the source's own
		// fallback, not an independent vanilla light: every vertex tints (the
		// bound block's own surface is part of its light's reach)
		boolean boundSourceCell = isBoundSourceCell(realLevel, pos);
		// saturation input: the LHCE level on the lightmap's scale (the
		// vanilla-byte brightness curve would compress the share)
		float level = levelShare(engine.getHLight(colorPos));
		for (int i = 0; i < 4; i++) {
			int b = quad.lightmap(i) & 0xFF;
			if (b > vanillaByte || boundSourceCell) {
				int tint = ambientMergeTintShare(color, level, colorPos, engine);
				if (tint != -1) {
					quad.color(i, ARGB.multiply(quad.color(i), tint));
				}
			}
		}
	}

	/**
	 * Ambient-merge falloff: the tint's saturation equals the LHCE light's
	 * SHARE of the total illumination - near full saturation wherever the
	 * colored light dominates (its brightness far exceeds the ambient floor),
	 * easing off only in the faint fringe where colored light and ambient are
	 * comparable, so the color dissolves into the ambient exactly where the
	 * light itself does. No early fade, no hard saturated boundary.
	 */
	/**
	 * Saturation input from an LHCE 16-bit level, on the same scale the
	 * lightmap uses (see {@code HLightMath#smoothBlockByte}): level 15 is
	 * the vanilla maximum = full share (1.0); the HDR extension above 15
	 * adds a little more share through the same log1p compression the
	 * lightmap applies, saturating at {@code ~1.3}. Levels below 15 scale
	 * linearly, so the field's fringe keeps a proportional tint.
	 */
	public static float levelShare(int hLight) {
		if (hLight <= 0) {
			return 0.0F;
		}
		if (hLight <= 15) {
			return hLight / 15.0F;
		}
		if (!HLightMath.HDR()) {
			return 1.0F;
		}
		double t = Math.log1p(hLight / 15.0) / Math.log1p(HLightMath.MAX_HLIGHT / 15.0);
		return (float) Math.min(1.3, 1.0 + 0.3 * t);
	}

	/**
	 * The ambient-merge tint from a direct brightness value (0..1.3 range,
	 * see {@link #levelShare}): the saturation is
	 * {@code brightness / (ambientFloor + brightness)}, scaled by the
	 * per-source tint strength and color curve. Every renderer feeds the
	 * normalized LHCE level into this - the 8-bit light byte through the
	 * vanilla lightmap curve would compress the share over most of the field.
	 */
	public static int ambientMergeTintShare(int color, float brightness, BlockPos pos, LHCEngine engine) {
		if (brightness <= 0.0F) {
			return -1;
		}
		float ambientFloor = (float) engine.effectiveAmbientFloor(pos);
		float tintStrength = (float) engine.effectiveTintStrength(pos);
		float share = brightness / (ambientFloor + brightness);
		// a per-source color curve fades the tint saturation along the field
		// (curve input: the cell's distance ratio; 1.0 = full share)
		LHCEngine.CellCurve curve = engine.cellCurve(pos.asLong());
		if (curve != null && curve.colorCurve() != null) {
			share *= (float) curve.colorCurve().evaluate(curve.distanceRatio());
		}
		share = (float) Math.min(1.0, share * tintStrength);
		int r = 255 - (int) ((255 - ARGB.red(color)) * share);
		int g = 255 - (int) ((255 - ARGB.green(color)) * share);
		int b = 255 - (int) ((255 - ARGB.blue(color)) * share);
		return 0xFF000000 | (r << 16) | (g << 8) | b;
	}

	/**
	 * Fluid-vertex tint: the ambient-merge color multiply for one fluid
	 * vertex's tint argument, resolved at the tesselated fluid cell (the
	 * FluidRenderer tesselate window provides the context). Identity when
	 * outside colored light or the vanilla-dominance gate rejects the sample.
	 */
	public static int fluidTint(int color) {
		Object[] context = CONTEXT.get();
		if (context == null) {
			return color;
		}
		if (!com.lighthlib.engine.LHCEConfig.get().enableColoredLight) {
			return color;
		}
		BlockPos pos = (BlockPos) context[1];
		Level realLevel = ((BlockAndTintGetter) context[0]) instanceof Level direct
				? direct : LHCEngine.clientLevel();
		if (realLevel == null || pos == null) {
			return color;
		}
		LHCEngine engine = LHCEngine.forLevel(realLevel);
		int h = engine.getHLight(pos);
		if (h <= 0) {
			return color;
		}
		int field = engine.renderColor(pos);
		if (field == HLightMath.WHITE_RGB) {
			return color;
		}
		int vanillaByte = realLevel.getBrightness(LightLayer.BLOCK, pos) << 4;
		int byte01 = engine.blockByteAt(pos.asLong(), h);
		if (byte01 <= vanillaByte) {
			return color;
		}
		// Saturation input: the LHCE 16-bit level normalized to 0..1. The
		// vanilla-byte brightness curve would compress the field's share to
		// near zero over most of its range (a byte of 60 reads as 0.065), so
		// water and other fluid surfaces stayed visually their own color -
		// only the brightness changed. The level itself is what the player
		// sees as "how much colored light is here".
		int tint = ambientMergeTintShare(field, levelShare(h), pos, engine);
		return tint == -1 ? color : ARGB.multiply(color, tint);
	}

	/**
	 * The LHCE tint (with distance falloff) for a vanilla quad particle being
	 * extracted at a world position, or -1 (identity) when it is outside
	 * colored light or vanilla block light dominates there. Same gates as
	 * the entity path ({@link #tintAt}); the caller (the SingleQuadParticle
	 * mixin, which can access the particle's protected fields) multiplies the
	 * quad's rCol/gCol/bCol with it.
	 */
	public static int particleTint(double x, double y, double z) {
		return tintAt(BlockPos.containing(x, y, z));
	}

	/** Opens/closes the entity tint context around an entity submit. */
	public static void beginEntity(BlockPos pos) {
		ENTITY_POS.set(pos);
	}

	public static void endEntity() {
		ENTITY_POS.remove();
	}

	/** Camera world position of the most recent entity submit window
	 *  (render thread; refreshed per frame while any entity submits). */
	private static volatile Vec3 lastCameraPos;

	/** Called from the entity dispatcher window to record the camera position
	 *  that the (camera-relative) submit coordinates are relative to. */
	public static void updateCameraPos(Vec3 pos) {
		if (pos != null) {
			lastCameraPos = new Vec3(pos.x, pos.y, pos.z);
		}
	}

	/**
	 * The LHCE tint (with distance falloff) for the entity currently being
	 * submitted, or -1 (multiply-identity) when it is outside colored light
	 * or in a region where vanilla block light dominates. Same gates as the
	 * terrain path.
	 */
	public static int entityTint() {
		BlockPos pos = ENTITY_POS.get();
		if (pos == null) {
			return -1;
		}
		return tintAt(pos);
	}

	/**
	 * The LHCE tint for a deferred item node, resolved at flush time: the
	 * node's pose is camera-relative, so the item's world position is the
	 * stashed camera position plus the pose translation. GUI items (and
	 * anything without a world context) keep vanilla colors.
	 */
	public static int itemNodeTint(ItemDisplayContext displayContext, PoseStack.Pose pose) {
		if (displayContext == ItemDisplayContext.GUI || displayContext == ItemDisplayContext.NONE) {
			return -1;
		}
		Vec3 camera = lastCameraPos;
		if (camera == null) {
			return -1;
		}
		Matrix4f matrix = pose.pose();
		return tintAt(BlockPos.containing(
				camera.x + matrix.m30(),
				camera.y + matrix.m31(),
				camera.z + matrix.m32()));
	}

	/** Shared LHCE tint resolution at a world position; -1 (identity) when the
	 *  position is outside colored light or vanilla light dominates there.
	 *  A bound source's own cell is exempt from the vanilla-dominance gate:
	 *  its vanilla byte is only the source's own fallback, so the source's
	 *  ambience particles and the things rendered in the cell tint fully. */
	private static int tintAt(BlockPos pos) {
		if (!com.lighthlib.engine.LHCEConfig.get().enableColoredLight) {
			return -1; // colored-light master switch off: brightness only
		}
		Level realLevel = LHCEngine.clientLevel();
		if (realLevel == null) {
			return -1;
		}
		LHCEngine engine = LHCEngine.forLevel(realLevel);
		int h = engine.getHLight(pos);
		if (h <= 0) {
			return -1;
		}
		int color = engine.renderColor(pos);
		if (color == HLightMath.WHITE_RGB) {
			return -1;
		}
		int vanillaByte = realLevel.getBrightness(LightLayer.BLOCK, pos) << 4;
		int byte01 = engine.blockByteAt(pos.asLong(), h);
		if (byte01 <= vanillaByte && !isBoundSourceCell(realLevel, pos)) {
			return -1;
		}
		// saturation input: the normalized LHCE 16-bit level, as on the
		// terrain and fluid paths (one share math for every renderer)
		return ambientMergeTintShare(color, levelShare(h), pos, engine);
	}
}
