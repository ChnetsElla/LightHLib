package com.lighthlib.api;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;

import com.lighthlib.LightHLib;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * A named LightHLib light source object - the <b>ID signature</b> of a 16-bit
 * light. An HLight bundles everything that defines one light source:
 *
 * <ul>
 *   <li>a {@link ResourceKey} identity (the signature other systems can match
 *       against), created via {@code ResourceKey.create(HLight.REGISTRY_KEY, id)};</li>
 *   <li>the 16-bit emission - either a state function ({@link HLightDrop#HlightLevel})
 *       or a positional block-entity driven source ({@link HLightDrop#HlightDynamic});</li>
 *   <li>an optional light color.</li>
 * </ul>
 *
 * <pre>{@code
 * HLight mylight = new HLight(ResourceKey.create(HLight.REGISTRY_KEY,
 *                 Identifier.fromNamespaceAndPath("mymod", "mylight")),
 *         new HLightDrop()
 *                 .HlightLevel(state -> 200)
 *                 .HLightColor(255, 64, 0));
 *
 * // in the block's Properties chain:
 * BlockBehaviour.Properties props = BlockBehaviour.Properties.of().setId(key);
 * props = ((HLightBlockProperties) props).setHLightEntity(mylight);
 * new MyBlock(props);
 * }</pre>
 *
 * <p>HLight objects can also be registered directly - a pure, complete light
 * source definition independent of any block:</p>
 *
 * <pre>{@code
 * HLight.register(mylight);     // later: HLight.get(key)
 * }</pre>
 */
public final class HLight {
	/** The key space every {@link HLight} is registered in. */
	// NOTE: do NOT route this through LightHLib.id(...) - HLight's class init
	// can be triggered by third-party mods before LightHLib's own <clinit> runs,
	// and LightHLib's static initializer reads HLight.REGISTRY_KEY, so the
	// cross-class reference creates a circular class-initialization cycle that
	// explodes as an ExceptionInInitializerError on the second startup. The
	// namespace string is inlined to break the cycle.
	public static final ResourceKey<? extends Registry<HLight>> REGISTRY_KEY =
			ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath(
					LightHLib.MOD_ID, "hlight"));

	private static final Map<ResourceKey<HLight>, HLight> REGISTERED = new ConcurrentHashMap<>();

	private final ResourceKey<HLight> key;
	private final ToIntFunction<BlockState> emission;
	private final ToIntFunction<ItemStack> itemEmission;
	private final ToIntFunction<Entity> entityEmission;
	private final HLightRegistry.DynamicEmission dynamic;
	private final int colorRgb;
	private final HLightRegistry.Overrides overrides;
	private final LightEvents events;

	// --- runtime property control (volatile: any thread may set; every
	// emission/color consumer reads them with the priority
	// switch > intensity override > declared function) ---
	private volatile boolean enabled = true;
	private volatile int intensityOverride = -1;
	private volatile int colorOverride = -1;

	/**
	 * @param key  the ID signature of this light
	 * @param drop the configured builder (a block level or dynamic source, or
	 *             a mobile item/entity level - at least one is required)
	 */
	public HLight(ResourceKey<HLight> key, HLightDrop drop) {
		this.key = Objects.requireNonNull(key, "key");
		Objects.requireNonNull(drop, "drop");
		this.emission = drop.level();
		this.itemEmission = drop.itemLevel();
		this.entityEmission = drop.entityLevel();
		this.dynamic = drop.dynamic();
		this.colorRgb = drop.color();
		this.overrides = drop.overrides();
		this.events = drop.events();
		if (this.emission == null && this.dynamic == null
				&& this.itemEmission == null && this.entityEmission == null) {
			throw new IllegalArgumentException("HLight " + key.identifier()
					+ " needs a level: call HLightDrop.HlightLevel(...), HlightDynamic(...),"
					+ " HItemLevel(...) or HEntityLevel(...)");
		}
	}

	/** Registers (or replaces) a light source object under its key. */
	public static HLight register(HLight light) {
		Objects.requireNonNull(light, "light");
		REGISTERED.put(light.key(), light);
		return light;
	}

	/** The registered light source for a key, or null when unregistered. */
	public static HLight get(ResourceKey<HLight> key) {
		return REGISTERED.get(key);
	}

	/** The ID signature of this light. */
	public ResourceKey<HLight> key() {
		return this.key;
	}

	/** The light color, packed {@code 0xRRGGBB}, or -1 when unset. */
	public int color() {
		return this.colorRgb;
	}

	/** Whether a color was configured for this light. */
	public boolean hasColor() {
		return this.colorRgb != HLightComponent.NO_COLOR;
	}

	/** The per-source config overrides of this light (null when none set: every
	 *  value falls back to the global LHCEConfig). */
	public HLightRegistry.Overrides overrides() {
		return this.overrides;
	}

	/** The logic light event configuration of this light (null when none:
	 *  the light is skipped by the event scanner entirely). See
	 *  {@code HLightDrop.onEntityEnter/onEntityStay/onEntityExit},
	 *  {@code addStatusEffectOnEnter} and {@code eventHandler}. */
	public LightEvents events() {
		return this.events;
	}

	/** The full 16-bit emission at a position (0 when nothing applies).
	 *  Runtime property control applies: {@code turnOffHLight} forces 0 and
	 *  {@code setHLightIntensity} replaces the declared function while set. */
	public int emissionAt(Level level, BlockPos pos, BlockState state) {
		int override = runtimeEmission();
		if (override >= 0) {
			return override;
		}
		if (this.dynamic != null) {
			return HLightMath.clampHLight(this.dynamic.emission(level, pos, state));
		}
		return this.emission == null ? 0 : HLightMath.clampHLight(this.emission.applyAsInt(state));
	}

	/** The vanilla-compatible 0..15 emission of a state; used for the
	 *  automatic {@code Properties#lightLevel} fallback of
	 *  {@code setHLightEntity}. A pure dynamic source (no state function)
	 *  falls back to full vanilla brightness 15: it emits through its own
	 *  channel, and the vanilla layer should not read it as dark. */
	public int stateEmission(BlockState state) {
		if (this.emission != null) {
			return Math.min(15, HLightMath.clampHLight(this.emission.applyAsInt(state)));
		}
		return this.dynamic != null ? 15 : 0;
	}

	/** The full 16-bit mobile emission of an item stack (0 when this light
	 *  defines no item level). Runtime property control applies. */
	public int itemEmissionAt(ItemStack stack) {
		int override = runtimeEmission();
		if (override >= 0) {
			return override;
		}
		return this.itemEmission == null ? 0 : HLightMath.clampHLight(this.itemEmission.applyAsInt(stack));
	}

	/** The full 16-bit mobile emission of an entity instance (0 when this
	 *  light defines no entity level). Runtime property control applies. */
	public int entityEmissionAt(Entity entity) {
		int override = runtimeEmission();
		if (override >= 0) {
			return override;
		}
		return this.entityEmission == null ? 0 : HLightMath.clampHLight(this.entityEmission.applyAsInt(entity));
	}

	// --- runtime property control ----------------------------------------------

	/**
	 * Turns this light off everywhere it is bound: the effective emission of
	 * every bound source (block, item and entity) becomes 0 on the next
	 * propagation pass. The intensity/color overrides are <b>kept</b> (they
	 * are still observable via {@link #hLightIntensityOverride()} /
	 * {@link #hLightColorOverride()}); the next {@link #turnOnHLight()}
	 * clears them.
	 */
	public HLight turnOffHLight() {
		this.enabled = false;
		com.lighthlib.engine.RuntimeLightState.markChanged(this, true, false);
		return this;
	}

	/**
	 * Turns this light back on <b>and resets it</b>: clears the intensity and
	 * color overrides, returning every bound source to its declared function
	 * and color ("extinguished -> re-lit = back to initial"). Because of the
	 * reset, always call <i>before</i> {@link #setHLightIntensity} /
	 * {@link #setHLightColor} in a chain ({@code turnOn -> set}); a
	 * {@code set -> turnOn} chain silently discards the sets.
	 */
	public HLight turnOnHLight() {
		this.enabled = true;
		this.intensityOverride = -1;
		this.colorOverride = -1;
		com.lighthlib.engine.RuntimeLightState.markChanged(this, true, true);
		return this;
	}

	/** Whether this light is currently on ({@code turnOffHLight} sets false). */
	public boolean isHLightOn() {
		return this.enabled;
	}

	/**
	 * Sets the runtime intensity override (16-bit level 0..65535, values
	 * clamped): every bound source emits exactly this level while set, and
	 * the declared emission functions are not evaluated. Effective from the
	 * next propagation pass.
	 */
	public HLight setHLightIntensity(int level) {
		this.intensityOverride = Math.clamp(level, 0, HLightMath.MAX_HLIGHT);
		com.lighthlib.engine.RuntimeLightState.markChanged(this, true, false);
		return this;
	}

	/** Clears only the intensity override (back to the declared function);
	 *  does not touch {@code enabled} or the color override. */
	public HLight clearHLightIntensity() {
		this.intensityOverride = -1;
		com.lighthlib.engine.RuntimeLightState.markChanged(this, true, false);
		return this;
	}

	/** The runtime intensity override, or -1 when none is set. */
	public int hLightIntensityOverride() {
		return this.intensityOverride;
	}

	/** Sets the runtime color override (packed {@code 0xRRGGBB}): every bound
	 *  source's field repaints with this color from the next propagation
	 *  pass (a provenance reflood is triggered). */
	public HLight setHLightColor(int rgb) {
		this.colorOverride = rgb & 0xFFFFFF;
		com.lighthlib.engine.RuntimeLightState.markChanged(this, false, true);
		return this;
	}

	/** Sets the runtime color override, component form (0..255 each). */
	public HLight setHLightColor(int r, int g, int b) {
		return setHLightColor(HLightMath.rgb(r, g, b));
	}

	/** Sets the runtime color override, {@code "#RRGGBB"} or {@code "RRGGBB"}
	 *  hexadecimal form. */
	public HLight setHLightColor(String hex) {
		return setHLightColor(HLightMath.parseHexColor(hex));
	}

	/** Clears only the color override (back to the declared color); does not
	 *  touch {@code enabled} or the intensity override. */
	public HLight clearHLightColor() {
		this.colorOverride = -1;
		com.lighthlib.engine.RuntimeLightState.markChanged(this, false, true);
		return this;
	}

	/** The runtime color override, or -1 when none is set. */
	public int hLightColorOverride() {
		return this.colorOverride;
	}

	/** The runtime emission override, or -1 when the declared function
	 *  applies ({@code enabled=false} evaluates to 0). */
	int runtimeEmission() {
		if (!this.enabled) {
			return 0;
		}
		return this.intensityOverride;
	}

	/** The effective color with the runtime override applied: the override
	 *  when set, else the declared color. */
	int effectiveRuntimeColor() {
		return this.colorOverride >= 0 ? this.colorOverride : this.colorRgb;
	}

	// package-private accessors for the registry binding
	ToIntFunction<BlockState> stateFunction() {
		return this.emission;
	}

	ToIntFunction<ItemStack> itemFunction() {
		return this.itemEmission;
	}

	ToIntFunction<Entity> entityFunction() {
		return this.entityEmission;
	}

	HLightRegistry.DynamicEmission dynamicFunction() {
		return this.dynamic;
	}

	@Override
	public String toString() {
		return "HLight[" + this.key.identifier() + "]";
	}
}
