package com.lighthlib.client.compat.sodium.mixin;

import com.lighthlib.api.HLightMath;
import com.lighthlib.engine.LHCEngine;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import net.caffeinemc.mods.sodium.client.model.light.data.QuadLightData;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadViewMutable;
import net.caffeinemc.mods.sodium.client.render.model.MutableQuadViewImpl;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sodium (Scalium terrain renderer) compatibility.
 *
 * <p>Two things happen after the pipeline computes per-quad light:</p>
 * <ul>
 *   <li>LHCE's 16-bit field value is folded into the corner lightmap values as
 *       a sub-texel block-light byte (the over-bright extension), so brightness
 *       responds continuously to the 16-bit level.</li>
 *   <li>Per-position colored light: the corner vertex colors are multiplied by
 *       the LHCE provenance color at the quad's position - each lit area
 *       carries exactly its own source's RGB, vanilla light elsewhere is
 *       untouched, and nothing flickers or fades as the camera moves.</li>
 * </ul>
 *
 * <p>Targets Sodium by class name strings in a config with
 * {@code "required": false}: applied only when Sodium is present, silently
 * skipped otherwise.</p>
 */
@Mixin(targets = {
		"net.caffeinemc.mods.sodium.client.model.light.flat.FlatLightPipeline",
		"net.caffeinemc.mods.sodium.client.model.light.flat.FlatFluidLightPipeline",
		"net.caffeinemc.mods.sodium.client.model.light.smooth.SmoothLightPipeline"
}, remap = false)
public abstract class SodiumLightPipelineMixin {

	/**
	 * Sodium renamed the quad color getter between 0.9.2 ({@code getColor(int)})
	 * and 0.9.4 ({@code sodium$getColor(int)}); {@code setColor(int, int)} is
	 * stable across both. Resolve the getter reflectively at class init so the
	 * mixin works on either series instead of crashing with NoSuchMethodError;
	 * a failed resolution (unknown future rename) just disables the color tint.
	 */
	private static final MethodHandle LH_GET_COLOR = resolveQuadGetColor();

	private static MethodHandle resolveQuadGetColor() {
		for (String name : new String[]{"sodium$getColor", "getColor"}) {
			try {
				Method m = MutableQuadViewImpl.class.getMethod(name, int.class);
				return MethodHandles.lookup().unreflect(m);
			} catch (ReflectiveOperationException ignored) {
				// try the next known name
			}
		}
		return null;
	}

	@Inject(method = "calculate", at = @At("TAIL"), remap = false)
	private void lighthlib$boostQuadLight(ModelQuadView quad, BlockPos pos, QuadLightData out,
										   Direction cullFace, Direction lightFace,
										   Direction shadeDirection, boolean enhanced,
										   CallbackInfo ci) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft == null || minecraft.level == null) {
			return;
		}
		CALC[quad instanceof MutableQuadViewImpl ? 0 : quad instanceof ModelQuadViewMutable ? 1 : 2].incrementAndGet();
		logCalc();
		LHCEngine engine = LHCEngine.forLevel(minecraft.level);
		// The tessellated block is usually opaque and carries no light itself:
		// the face is lit by the cell in front of it (the ground under a lamp,
		// the wall beside it). Resolve the light cell from the quad's light
		// face, like the vanilla/Indigo path does with quad.lightFace().
		BlockPos lightPos = pos;
		int h = engine.getHLight(pos);
		if (h <= 0) {
			if (lightFace == null) {
				return;
			}
			lightPos = pos.relative(lightFace);
			h = engine.getHLight(lightPos);
			if (h <= 0) {
				DIAG[0].incrementAndGet();
				return;
			}
		}
		// 1) sub-texel brightness boost (per-source attenuation curves reshape
		//    the cell's byte; curve-less sources get the plain mapping).
		int hByte = engine.blockByteAt(lightPos.asLong(), h);
		int[] lm = out.lm;
		int corners = Math.min(4, lm.length);
		for (int i = 0; i < corners; i++) {
			int vanillaByte = lm[i] & 0xFF;
			if (hByte > vanillaByte) {
				lm[i] = (lm[i] & ~0xFF) | hByte;
			}
		}
		// 2) per-corner colored-light tint - the same share math as the
		//    vanilla/Indigo path (tintStrength, ambientFloor, the color curve's
		//    distance falloff and the vanilla-dominance gate), so the global
		//    config entries affect every renderer equally. The colored-light
		//    master switch gates the whole section.
		if (com.lighthlib.engine.LHCEConfig.get().enableColoredLight
				&& (quad instanceof MutableQuadViewImpl || quad instanceof ModelQuadViewMutable)) {
			int color = engine.renderColor(lightPos);
			if (color == HLightMath.WHITE_RGB && lightPos == pos && lightFace != null) {
				// opaque surfaces of low-level fields carry no light in their own
				// cell (full dampening): sample the face's direction offset
				color = engine.renderColor(pos.relative(lightFace));
			}
			if (color != HLightMath.WHITE_RGB) {
				// vanilla-dominance gate as on the Indigo path: the vanilla
				// block light of the LIGHT CELL (not the corner's mixed byte,
				// which already carries the bound source's own 0-15 fallback
				// and would reject the cells right next to a bound lamp).
				// On a bound source's own cell every corner tints.
				int vanillaByte = minecraft.level.getBrightness(LightLayer.BLOCK, lightPos) << 4;
				boolean boundSourceCell = com.lighthlib.api.HLightRegistry
						.entry(minecraft.level.getBlockState(lightPos).getBlock()) != null;
				// Saturation input: the LHCE 16-bit level normalized to 0..1.
				// The vanilla-byte brightness curve compresses the share to
				// near zero over most of the field (byte 60 reads as 0.065),
				// so surfaces stayed visually their own color.
				float level = com.lighthlib.client.render.RenderTintContext.levelShare(h);
				for (int i = 0; i < corners; i++) {
					int b = lm[i] & 0xFF;
					if (b > vanillaByte || boundSourceCell) {
						int tint = com.lighthlib.client.render.RenderTintContext
								.ambientMergeTintShare(color, level, lightPos, engine);
						if (tint == -1) {
							DIAG[2].incrementAndGet();
							continue;
						}
						if (quad instanceof MutableQuadViewImpl mutable && LH_GET_COLOR != null) {
							try {
								// invoke (not invokeExact): the handle's receiver type
								// is the ModelQuadView interface, which does not
								// match this call site's MutableQuadViewImpl
								// descriptor exactly - invokeExact would throw
								// WrongMethodTypeException on every quad.
								int cornerColor = (int) LH_GET_COLOR.invoke(mutable, i);
								mutable.setColor(i, ARGB.multiply(cornerColor, tint));
							} catch (Throwable linkageFailure) {
								// the getter vanished on an untested Sodium build:
								// skip the tint instead of crashing terrain meshing
								DIAG[2].incrementAndGet();
								return;
							}
						} else if (quad instanceof ModelQuadViewMutable mutable) {
							// Sodium's fluid quad (ModelQuad) has no readable
							// corner color: store the tint itself, the fluid
							// renderer mixin folds it into the fluid colors.
							mutable.setColor(i, tint);
						} else {
							continue;
						}
						logTint(lightPos, color, tint, b, vanillaByte);
					} else {
						DIAG[1].incrementAndGet();
					}
				}
			} else {
				DIAG[3].incrementAndGet();
			}
		}
	}

	/** Diagnostic counters plus a summary line at most every 5 seconds while
	 *  meshing tints: tinted / lit-but-no-light-cell / vanilla-dominance
	 *  rejects / tint refused / color white. The first 8 tints log their
	 *  position, colors and light bytes so a "no visible color" report can be
	 *  traced to a specific gate. {@code CALC} counts {@code calculate} calls
	 *  per quad type (0 = block MutableQuadViewImpl, 1 = fluid ModelQuad, 2 =
	 *  other) so a fluid that never reaches the tint section is visible.
	 *  Every line is gated by the shared startup-log switch
	 *  ({@code config/lighthlib.json}, ModMenu, {@code LightInit.setStartupLog}). */
	private static final java.util.concurrent.atomic.AtomicLong[] DIAG = newDiag();
	private static final java.util.concurrent.atomic.AtomicLong[] CALC = newDiag();
	private static volatile long LAST_LOG;
	private static volatile long LAST_LOGGED_TINTS;

	private static java.util.concurrent.atomic.AtomicLong[] newDiag() {
		java.util.concurrent.atomic.AtomicLong[] a = new java.util.concurrent.atomic.AtomicLong[5];
		for (int i = 0; i < a.length; i++) {
			a[i] = new java.util.concurrent.atomic.AtomicLong();
		}
		return a;
	}

	/** Logs the per-type {@code calculate} counts once a second while meshing;
	 *  separate from the tint summary because a fluid that never reaches the
	 *  tint section would otherwise leave no trace at all. */
	private static volatile long LAST_CALC_LOG;

	private static void logCalc() {
		if (!com.lighthlib.engine.LHCEConfig.get().logStartupInfo) {
			return;
		}
		long now = System.currentTimeMillis();
		if (now - LAST_CALC_LOG > 1000) {
			LAST_CALC_LOG = now;
			com.lighthlib.engine.LightHLibEngineLog.LOGGER.info(
					"[LHLib/Sodium] calculate: block={} fluid={} other={} (pipeline={})",
					CALC[0].get(), CALC[1].get(), CALC[2].get(), pipelineName());
		}
	}

	private static String pipelineName() {
		StackTraceElement[] st = Thread.currentThread().getStackTrace();
		for (int i = 2; i < Math.min(st.length, 12); i++) {
			String c = st[i].getClassName();
			if (c.endsWith("LightPipeline")) {
				return c.substring(c.lastIndexOf('.') + 1);
			}
		}
		return "?";
	}

	private static void logTint(BlockPos lightPos, int color, int tint, int b, int vanillaByte) {
		if (!com.lighthlib.engine.LHCEConfig.get().logStartupInfo) {
			return;
		}
		long n = DIAG[4].incrementAndGet();
		if (n <= 8) {
			com.lighthlib.engine.LightHLibEngineLog.LOGGER.info(
					"[LHLib/Sodium] tint #{} at {} color={} tint={} b={} vanilla={}",
					n, lightPos, Integer.toHexString(color), Integer.toHexString(tint), b, vanillaByte);
		}
		long now = System.currentTimeMillis();
		if (now - LAST_LOG > 5000 && n > LAST_LOGGED_TINTS) {
			LAST_LOG = now;
			LAST_LOGGED_TINTS = n;
			com.lighthlib.engine.LightHLibEngineLog.LOGGER.info(
					"[LHLib/Sodium] summary: tinted={} noLightCell={} vanillaGate={} tintRefused={} whiteColor={}",
					n, DIAG[0].get(), DIAG[1].get(), DIAG[2].get(), DIAG[3].get());
		}
	}
}
