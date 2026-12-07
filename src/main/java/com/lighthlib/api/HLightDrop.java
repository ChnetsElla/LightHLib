package com.lighthlib.api;

import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Chainable property builder ("drop") for {@link HLight} - the complete
 * definition of one light source:
 *
 * <pre>{@code
 * new HLightDrop()
 *         .HlightLevel(state -> 200)      // the 16-bit level (state-based)
 *         .HLightColor(255, 64, 0)        // the color
 *         // .HlightDynamic(...)          // OR a block-entity driven level
 *         // .HItemLevel(stack -> ...)    // AND/OR a mobile item level
 *         // .HEntityLevel(entity -> ...) // AND/OR a mobile entity level
 * }</pre>
 */
public final class HLightDrop {
	private ToIntFunction<BlockState> level;
	private ToIntFunction<ItemStack> itemLevel;
	private ToIntFunction<Entity> entityLevel;
	private HLightRegistry.DynamicEmission dynamic;
	private int color = HLightComponent.NO_COLOR;
	private Integer falloff;
	private Double fringeCurve;
	private Double tintStrength;
	private Double ambientFloor;
	private Integer nearestSourceRadius;
	private MathCurveFunction intensityCurve;
	private MathCurveFunction colorCurve;

	// --- logic light events (server-side enter/stay/exit lifecycle) ---

	private Consumer<Entity> evEnter;
	private BiConsumer<Entity, LightEventContext> evStay;
	private Consumer<Entity> evExit;
	private LightEventHandler evHandler;
	private Holder<MobEffect> evEnterEffect;
	private int evEnterEffectDuration = 200;
	private int evEnterEffectAmplifier;
	private int evStayInterval = 20;
	private int evScanRadius;

	public HLightDrop() {
	}

	/**
	 * The 16-bit emission per block state (values above 65535 are clamped).
	 * Replaces any previously staged level or dynamic source.
	 */
	public HLightDrop HlightLevel(ToIntFunction<BlockState> level) {
		this.level = level;
		this.dynamic = null;
		return this;
	}

	/**
	 * A positional (block-entity driven) 16-bit emission; replaces any
	 * previously staged level function.
	 */
	public HLightDrop HlightDynamic(HLightRegistry.DynamicEmission dynamic) {
		this.dynamic = dynamic;
		this.level = null;
		return this;
	}

	/**
	 * The 16-bit emission per item stack - the mobile-source channel of this
	 * light: dropped item entities emit it, and a living entity holding the
	 * item in either hand carries it. Values above 65535 are clamped.
	 *
	 * <p>Independent of the block-state level ({@link #HlightLevel}): one
	 * HLight may define both, so the same light object can sit on a block,
	 * an item and an entity at once.</p>
	 */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop HItemLevel(ToIntFunction<ItemStack> itemLevel) {
		this.itemLevel = itemLevel;
		return this;
	}

	/**
	 * The 16-bit emission per entity instance - the mobile-source channel of
	 * this light for entity-type bindings (the function may read the entity,
	 * e.g. charge-based brightness). Values above 65535 are clamped.
	 *
	 * <p>Independent of the block-state level ({@link #HlightLevel}).</p>
	 */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop HEntityLevel(ToIntFunction<Entity> entityLevel) {
		this.entityLevel = entityLevel;
		return this;
	}

	/** The light color, packed {@code 0xRRGGBB}. */
	public HLightDrop HLightColor(int rgb) {
		this.color = rgb & 0xFFFFFF;
		return this;
	}

	/** The light color from components (0..255 each). */
	public HLightDrop HLightColor(int r, int g, int b) {
		return HLightColor(HLightMath.rgb(r, g, b));
	}

	/** The light color, hexadecimal form ({@code "#RRGGBB"} or {@code "RRGGBB"}). */
	public HLightDrop HLightColor(String rgbCode) {
		return HLightColor(HLightMath.parseHexColor(rgbCode));
	}

	// --- per-source config overrides (unset fields fall back to LHCEConfig) ---

	/** Per-source {@code falloffPerBlock}: 16-bit levels subtracted per block
	 *  of travel for this light's flood. */
	public HLightDrop HFalloffPerBlock(int falloff) {
		this.falloff = falloff;
		return this;
	}

	/** Per-source {@code fringeCurve}: exponent of the fringe byte mapping. */
	public HLightDrop HFringeCurve(double fringeCurve) {
		this.fringeCurve = fringeCurve;
		return this;
	}

	/** Per-source {@code tintStrength}: multiplier on this light's tint saturation. */
	public HLightDrop HTintStrength(double tintStrength) {
		this.tintStrength = tintStrength;
		return this;
	}

	/** Per-source {@code ambientFloor}: ambient floor this light's fringe merges into. */
	public HLightDrop HAmbientFloor(double ambientFloor) {
		this.ambientFloor = ambientFloor;
		return this;
	}

	/** Per-source {@code nearestSourceRadius}: source-search radius for color resolution. */
	public HLightDrop HNearestSourceRadius(int nearestSourceRadius) {
		this.nearestSourceRadius = nearestSourceRadius;
		return this;
	}

	// --- attenuation curves (first tier: presets) ---

	/**
	 * The brightness attenuation shape of this light: how fast the 16-bit
	 * field fades from the source center (curve input 0.0) to the outermost
	 * lit cell (curve input 1.0). Pick a ready-made {@link LightCurve}
	 * preset; {@code null} clears the override (engine-default linear
	 * falloff). The source center keeps its full brightness - the curve only
	 * reshapes the falloff between center and reach.
	 */
	public HLightDrop intensityCurve(MathCurveFunction curve) {
		this.intensityCurve = curve;
		return this;
	}

	/**
	 * The color fade of this light: scales the tint saturation along the
	 * field (1.0 = full saturation where the curve says, 0.0 = color already
	 * dissolved into the ambient). {@code null} clears the override.
	 */
	public HLightDrop colorCurve(MathCurveFunction curve) {
		this.colorCurve = curve;
		return this;
	}

	// --- attenuation curves (second tier: control points) ---

	/**
	 * Draws the brightness curve through control points: each
	 * {@link CurvePoint} is a (distanceRatio, intensity) pair, interpolated
	 * by a cached Catmull-Rom spline that passes exactly through every point.
	 */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop customIntensityCurve(CurvePoint... points) {
		return intensityCurve(CurvePoint.spline(points));
	}

	/** Draws the color-fade curve through control points (see
	 *  {@link #customIntensityCurve(CurvePoint...)}). */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop customColorCurve(CurvePoint... points) {
		return colorCurve(CurvePoint.spline(points));
	}

	// --- attenuation curves (third tier: math function injection) ---

	/**
	 * A hand-written brightness curve. The lambda is wrapped in a lookup
	 * table automatically (see {@link MathCurveFunction#cached}), so plain
	 * lambdas are safe on the render hot path; return values are clamped to
	 * 0..1, out-of-range distances clamp to the nearest sample.
	 */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop mathIntensityCurve(MathCurveFunction curve) {
		return intensityCurve(curve == null ? null : MathCurveFunction.cached(curve));
	}

	/** A hand-written color-fade curve (see
	 *  {@link #mathIntensityCurve(MathCurveFunction)}). */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop mathColorCurve(MathCurveFunction curve) {
		return colorCurve(curve == null ? null : MathCurveFunction.cached(curve));
	}

	// --- logic light events: the three-tier API ---

	/** Sets both the intensity and the color attenuation curve to one preset
	 *  (convenience tier: {@code .presetCurve(LightCurve.SMOOTH_STEP)}). */
	public HLightDrop presetCurve(LightCurve curve) {
		this.intensityCurve = curve;
		this.colorCurve = curve;
		return this;
	}

	/** Alias of {@link #mathIntensityCurve(MathCurveFunction)} - a raw math
	 *  function as the intensity curve (wrapped in a lookup table). */
	public HLightDrop mathCurve(MathCurveFunction mathFunction) {
		return mathIntensityCurve(mathFunction);
	}

	/** Tier 1: a vanilla status effect applied to the entity the moment it
	 *  enters this light's field (duration in ticks, amplifier 0 = level I).
	 *  Combinable with the other event callbacks. */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop addStatusEffectOnEnter(Holder<MobEffect> effect, int duration, int amplifier) {
		this.evEnterEffect = effect;
		this.evEnterEffectDuration = duration;
		this.evEnterEffectAmplifier = amplifier;
		return this;
	}

	/** Tier 2: fires once when an entity's cell enters this light's field
	 *  (server main thread, entity only). */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop onEntityEnter(Consumer<Entity> action) {
		this.evEnter = action;
		return this;
	}

	/** Tier 2: fires while the entity stays inside the field, throttled to
	 *  {@link #stayTickInterval(int)} ticks (default 20). The context carries
	 *  the live 16-bit intensity and blended color at the entity's position -
	 *  pair it with {@link SpectralUtils} for spectral conditions. */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop onEntityStay(BiConsumer<Entity, LightEventContext> action) {
		this.evStay = action;
		return this;
	}

	/** Tier 2: fires once when the entity's cell leaves the field. */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop onEntityExit(Consumer<Entity> action) {
		this.evExit = action;
		return this;
	}

	/** The stay-event throttle in ticks: events fire at most every
	 *  {@code interval} ticks per entity per source (1 = every tick).
	 *  Default 20 (once per second); clamped to >= 1. */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop stayTickInterval(int interval) {
		this.evStayInterval = Math.max(1, interval);
		return this;
	}

	/** The AABB scan radius around the source used by the event scanner
	 *  (entities are only tested inside this box). 0 = automatic: derived
	 *  from the emission, clamped to 4..48. */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop eventRadius(int radius) {
		this.evScanRadius = radius;
		return this;
	}

	/** Tier 3: the full lifecycle interface - fires alongside (not instead
	 *  of) the simple lambdas and the enter effect. */
	@org.jetbrains.annotations.ApiStatus.Experimental
	public HLightDrop eventHandler(LightEventHandler handler) {
		this.evHandler = handler;
		return this;
	}

	ToIntFunction<BlockState> level() {
		return this.level;
	}

	ToIntFunction<ItemStack> itemLevel() {
		return this.itemLevel;
	}

	ToIntFunction<Entity> entityLevel() {
		return this.entityLevel;
	}

	HLightRegistry.DynamicEmission dynamic() {
		return this.dynamic;
	}

	int color() {
		return this.color;
	}

	/** The per-source config overrides of this drop (null when none set). */
	HLightRegistry.Overrides overrides() {
		if (this.falloff == null && this.fringeCurve == null && this.tintStrength == null
				&& this.ambientFloor == null && this.nearestSourceRadius == null
				&& this.intensityCurve == null && this.colorCurve == null) {
			return null;
		}
		return new HLightRegistry.Overrides(this.falloff, this.fringeCurve, this.tintStrength,
				this.ambientFloor, this.nearestSourceRadius, this.intensityCurve, this.colorCurve);
	}

	/** The logic light event configuration of this drop (null when none). */
	LightEvents events() {
		if (this.evEnter == null && this.evStay == null && this.evExit == null
				&& this.evHandler == null && this.evEnterEffect == null) {
			return null;
		}
		return new LightEvents(this.evEnter, this.evStay, this.evExit, this.evHandler,
				this.evEnterEffect, this.evEnterEffectDuration, this.evEnterEffectAmplifier,
				this.evStayInterval, this.evScanRadius);
	}
}
