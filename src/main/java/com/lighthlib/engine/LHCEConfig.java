package com.lighthlib.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import com.lighthlib.api.HLightMath;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Runtime configuration for LightHLib / LHCE, stored at
 * {@code config/lighthlib.json}.
 *
 * <p>All fields are public and mutable; the file is only read once at startup
 * and written back when it does not exist yet.</p>
 */
public final class LHCEConfig {
	/** Max propagation work-units per tick, per level. Larger = faster light
	 *  settling, more main-thread cost. 65536 keeps a worst-case world-entry
	 *  flood at ~2-3 ms/tick on a mid-range CPU while still settling a full
	 *  view-distance field within a couple of seconds; the old 1M default
	 *  saturated the main thread every tick during the settle storm (the
	 *  'slideshow on world entry' symptom - each budget unit is a getBlockState
	 *  + map write, and the resulting per-tick dirty-section flush re-meshed
	 *  hundreds of sections per tick). */
	public int nodeBudgetPerTick = 65536;

	/** 16-bit levels subtracted per block of travel through air - the exact
	 *  vanilla falloff logic scaled to 65535 levels: with the default of 1 a
	 *  source covers `level` blocks (level 50 -> 50 blocks, level 65535 can
	 *  span the loaded world, settled gradually by the tick budget). Raise
	 *  this to trade coverage for performance (e.g. 16 gives vanilla-like
	 *  15-block ranges). */
	public int falloffPerBlock = 1;

	/** Exponent of the fringe byte mapping (see HLightMath#smoothBlockByte):
	 *  1.0 is byte-for-byte vanilla-linear ({@code byte = level * 16}) -
	 *  brightest reach, but the field ends in a hard one-block staircase;
	 *  higher values compress only the outermost rings so the edge dissolves
	 *  into the ambient, at the cost of a slightly faster visible falloff.
	 *  Default 1.2: vanilla-like falloff (within ~one level through the
	 *  fringe) with a softened edge. Clamped to [1.0, 2.0]. */
	public double fringeCurve = 1.2;

	/** Whether LHCE's colored-light layer is active. When on, surfaces lit by
	 *  colored HLib light have their vertex colors multiplied by the source's
	 *  RGB (100% of the configured color, per position, without affecting
	 *  vanilla light elsewhere). */
	public boolean enableColoredLight = true;

	/** Print a startup banner with engine statistics. */
	public boolean logStartupInfo = true;

	/** Radius (blocks) searched for the nearest registered HLib source when
	 *  resolving a cell's color and the flood's provenance map has no entry
	 *  (white / stale). Larger = more robust color at field edges, more
	 *  lookup cost. Clamped to [16, 1024]. */
	public int nearestSourceRadius = 128;

	/** The dim illumination floor the fringe merges into (night ambient):
	 *  the tint's saturation is {@code brightness / (ambientFloor +
	 *  brightness)}, so higher values make colored light dominate its color
	 *  over the ambient further out (more saturated, wider), lower values
	 *  fade the color earlier. Clamped to [0.05, 2.0]. */
	public double ambientFloor = 0.20;

	/** Global multiplier on the tint saturation (1.0 = designed value).
	 *  0 disables surface tinting of colored light while keeping brightness;
	 *  > 1 pushes colors toward full source saturation. Clamped to
	 *  [0.0, 2.0]. */
	public double tintStrength = 1.0;

	/** Exponent of the HDR extension curve (bytes 241..255):
	 *  {@code extension = 15 * t^curve}. Lower = small level changes become
	 *  visible sooner (reaches full 7.4x earlier); higher = the
	 *  over-bright range stretches out. Only used by the HDR build.
	 *  Clamped to [0.3, 2.0]. */
	public double hdrExtensionCurve = 0.7;

	/** Whether overlapping differently-colored HLib lights blend smoothly at
	 *  render time: each cell mixes its two strongest differently-colored
	 *  contributors, weighted by brightness (squared levels), instead of the
	 *  dominant color painting the whole cell (hard provenance boundary).
	 *  The flood keeps its provenance model either way - blending happens
	 *  only when the field is sampled for rendering. Toggleable at runtime
	 *  via the ModMenu screen or {@code /hl reload}. */
	public boolean enableColorBlending = true;

	/** Whether HLib takes over the rendering of vanilla light content
	 *  (HDR build only). When false (default), lightmap bytes 0..240 -
	 *  the entire vanilla range - render exactly vanilla (stepped 16-level
	 *  curve, warm BlockLightTint, 1.0 output clamp); installing the mod
	 *  with no HLib source placed changes nothing vanilla. When true, HLib's
	 *  enhanced lightmap applies to vanilla content too: continuous curve,
	 *  lifted fringe, neutral-white tint and HDR output headroom (brighter,
	 *  whiter torch light). Toggleable at runtime via the ModMenu screen,
	 *  {@code /hl reload} or {@code LightHLib.HLibAccessToOriginalContent}. */
	public boolean takeOverVanillaLighting = false;

	/** Whether HLib light MIMICS vanilla light logic (true, the default):
	 *  the 16-bit field participates in every vanilla gameplay system that
	 *  reads block light - bright enough HLib light blocks monster spawning,
	 *  melts snow/ice and grows crops at the vanilla thresholds, at any
	 *  level (0..65535, mapped onto the vanilla nibble scale). When false,
	 *  HLib light applies NO vanilla light logic: gameplay reads stay pure
	 *  vanilla and mods define their own light logic via the LightEvent
	 *  system. Rendering is never affected by this switch (the 16-bit
	 *  channel always renders). Toggleable at runtime via the ModMenu
	 *  screen, {@code LightHLib.vanillaLightLogic} or {@code /hl reload}. */
	public boolean useVanillaLightLogic = true;

	/** A field-by-field copy of this config, ready for single-entry mutation
	 *  and {@link #applyAndSave} - the safe base for the setter-style public
	 *  APIs (they must never drop fields they do not touch). */
	public LHCEConfig copy() {
		LHCEConfig c = new LHCEConfig();
		c.nodeBudgetPerTick = this.nodeBudgetPerTick;
		c.falloffPerBlock = this.falloffPerBlock;
		c.fringeCurve = this.fringeCurve;
		c.enableColoredLight = this.enableColoredLight;
		c.logStartupInfo = this.logStartupInfo;
		c.nearestSourceRadius = this.nearestSourceRadius;
		c.ambientFloor = this.ambientFloor;
		c.tintStrength = this.tintStrength;
		c.hdrExtensionCurve = this.hdrExtensionCurve;
		c.takeOverVanillaLighting = this.takeOverVanillaLighting;
		c.enableColorBlending = this.enableColorBlending;
		c.useVanillaLightLogic = this.useVanillaLightLogic;
		return c;
	}

	private static volatile LHCEConfig instance;

	/** Count of config loads/applies since process start - the {@code /hl status}
	 *  config version (bumped by applyAndSave and reload). */
	private static final java.util.concurrent.atomic.AtomicLong APPLIED =
			new java.util.concurrent.atomic.AtomicLong();

	/** The config version for {@code /hl status}: how many times a config has
	 *  been loaded or applied in this process. */
	public static long appliedCount() {
		return APPLIED.get();
	}

	public static LHCEConfig get() {
		LHCEConfig local = instance;
		if (local == null) {
			synchronized (LHCEConfig.class) {
				local = instance;
				if (local == null) {
					local = load();
					instance = local;
				}
			}
		}
		return instance;
	}

	private static LHCEConfig load() {
		Gson gson = new GsonBuilder().setPrettyPrinting().create();
		Path path = FabricLoader.getInstance().getConfigDir().resolve("lighthlib.json");
		LHCEConfig config = new LHCEConfig();
		if (Files.exists(path)) {
			try {
				String json = Files.readString(path, StandardCharsets.UTF_8);
				json = migrateLegacyKeys(path, json, gson);
				LHCEConfig read = gson.fromJson(json, LHCEConfig.class);
				if (read != null) {
					config = read;
				}
			} catch (Exception e) {
				LightHLibEngineLog.LOGGER.warn("Could not read lighthlib.json, using defaults", e);
			}
		} else {
			try {
				Files.createDirectories(path.getParent());
				Files.writeString(path, gson.toJson(config), StandardCharsets.UTF_8);
			} catch (IOException e) {
				LightHLibEngineLog.LOGGER.warn("Could not write default lighthlib.json", e);
			}
		}
		config.sanitize();
		return config;
	}

	/** Applies {@code fresh} as the live configuration: sanitizes it, writes it
	 *  back to {@code config/lighthlib.json} and replaces the singleton.
	 *  Returns a short summary of the new values. Used by the ModMenu config
	 *  screen. */
	public static String applyAndSave(LHCEConfig fresh) {
		fresh.sanitize();
		Gson gson = new GsonBuilder().setPrettyPrinting().create();
		Path path = FabricLoader.getInstance().getConfigDir().resolve("lighthlib.json");
		try {
			Files.createDirectories(path.getParent());
			Files.writeString(path, gson.toJson(fresh), StandardCharsets.UTF_8);
		} catch (IOException e) {
			LightHLibEngineLog.LOGGER.warn("Could not write lighthlib.json", e);
		}
		APPLIED.incrementAndGet();
		instance = fresh;
		return "nodeBudget=" + fresh.nodeBudgetPerTick + ", falloff=" + fresh.falloffPerBlock
				+ ", fringeCurve=" + fresh.fringeCurve + ", nearestSourceRadius=" + fresh.nearestSourceRadius
				+ ", ambientFloor=" + fresh.ambientFloor + ", tintStrength=" + fresh.tintStrength
								+ ", hdrExtensionCurve=" + fresh.hdrExtensionCurve
				+ ", enableColoredLight=" + fresh.enableColoredLight
				+ ", colorBlending=" + fresh.enableColorBlending
				+ ", takeOverVanillaLighting=" + fresh.takeOverVanillaLighting
				+ ", vanillaLightLogic=" + fresh.useVanillaLightLogic;
	}

	/** Renames the pre-2026-12-22 config key in place: when the legacy
	 *  {@code nirisExtensionCurve} entry is present, its value is copied to
	 *  {@code hdrExtensionCurve} (unless the new key already exists), the
	 *  legacy key is dropped and the file is rewritten so no stale "niris"
	 *  entry survives a single launch. Returns the cleaned JSON text. */
	private static String migrateLegacyKeys(Path path, String json, Gson gson) {
		try {
			com.google.gson.JsonObject tree = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
			if (tree.has("nirisExtensionCurve")) {
				if (!tree.has("hdrExtensionCurve")) {
					tree.add("hdrExtensionCurve", tree.get("nirisExtensionCurve"));
				}
				tree.remove("nirisExtensionCurve");
				String cleaned = gson.toJson(tree);
				try {
					Files.writeString(path, cleaned, StandardCharsets.UTF_8);
				} catch (IOException e) {
					LightHLibEngineLog.LOGGER.warn("Could not rewrite migrated lighthlib.json", e);
				}
				LightHLibEngineLog.LOGGER.info("Migrated legacy config key 'nirisExtensionCurve' -> 'hdrExtensionCurve'");
				return cleaned;
			}
		} catch (RuntimeException ignored) {
			// not a JSON object - let the typed read below handle or ignore it
		}
		return json;
	}

	private void sanitize() {
		this.nodeBudgetPerTick = Math.clamp(this.nodeBudgetPerTick, 1024, 1 << 22);
		// the queue-entry bitfield carries falloff in 3 bits: 1..7 is the real
		// engine ceiling (json hand-edits beyond it saturate here, matching
		// LightInit's documented clamp instead of silently saturating at 4096)
		this.falloffPerBlock = Math.clamp(this.falloffPerBlock, 1, 7);
		this.fringeCurve = Math.clamp(this.fringeCurve, 1.0, 2.0);
		this.nearestSourceRadius = Math.clamp(this.nearestSourceRadius, 16, 1024);
		this.ambientFloor = Math.clamp(this.ambientFloor, 0.05, 2.0);
		this.tintStrength = Math.clamp(this.tintStrength, 0.0, 2.0);
		this.hdrExtensionCurve = Math.clamp(this.hdrExtensionCurve, 0.3, 2.0);
	}

	/** Reloads {@code config/lighthlib.json} at runtime, applying sanitized
	 *  values to the live instance. Returns a short summary of the new values
	 *  for feedback. Used by {@code /hl reload}. */
	public static String reload() {
		LHCEConfig fresh = load();
		APPLIED.incrementAndGet();
		instance = fresh;
		return "nodeBudget=" + fresh.nodeBudgetPerTick + ", falloff=" + fresh.falloffPerBlock
				+ ", fringeCurve=" + fresh.fringeCurve + ", nearestSourceRadius=" + fresh.nearestSourceRadius
				+ ", ambientFloor=" + fresh.ambientFloor + ", tintStrength=" + fresh.tintStrength
								+ ", hdrExtensionCurve=" + fresh.hdrExtensionCurve
				+ ", enableColoredLight=" + fresh.enableColoredLight
				+ ", colorBlending=" + fresh.enableColorBlending
				+ ", takeOverVanillaLighting=" + fresh.takeOverVanillaLighting
				+ ", vanillaLightLogic=" + fresh.useVanillaLightLogic;
	}
}
