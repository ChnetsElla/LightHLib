package com.lighthlib.client.compat.sodium;

import com.lighthlib.engine.LHCEConfig;
import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.structure.BooleanOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.IntegerOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.ModOptionsBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionGroupBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionPageBuilder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Sodium {@code sodium:config_api_user} entry point (the same hook Iris uses
 * to put its page in Sodium's video settings). Registers one native Sodium
 * option page named "LightHLib" with the mod's full-color icon (rendered
 * untinted via {@code setNonTintedIcon} - the logo is an opaque square, so
 * Sodium's monochrome tinting would turn it into a solid color block) and a
 * deep-blue theme (#1c162e for the selected sidebar entry and the page
 * header; a lighter shade of the same hue for hover and in-page accents,
 * because Sodium refuses base themes darker than V = 0.55); every entry
 * binds directly to the live {@link LHCEConfig} and writes through to
 * {@code config/lighthlib.json}, so the Sodium page is a full peer of the
 * ModMenu screen - no cross-screen jump.
 *
 * <p>Double-valued config entries are exposed as integer sliders scaled
 * by {@code 100} (two decimal places), which is the resolution the ModMenu
 * screen offers as well.</p>
 *
 * <p>Packaged only in the sodium&amp;iris flavor: the class references the
 * Sodium API directly, and the default flavor's {@code fabric.mod.json}
 * does not declare the entry point.</p>
 */
public final class SodiumConfigIntegration implements ConfigEntryPoint {

	// Sodium clamps the base theme to S >= 0.2 and V >= 0.55
	// (ColorThemeBuilderImpl), so the brand deep blue #1c162e (V = 0.18)
	// would be rewritten to a light purple. Instead the base sits just above
	// the clamp at the same hue (H = 255, S = 0.50, V = 0.58) and the brand
	// color itself is used for the highlight / disabled slots, which are not
	// brightness-constrained: the sidebar's selected entry and page header
	// render in #1c162e exactly.
	private static final int THEME = 0x5C4A94;
	private static final int THEME_HIGHLIGHT = 0x1C162E;
	private static final int THEME_DISABLED = 0x2A2440;

	@Override
	public void registerConfigLate(ConfigBuilder builder) {
		ModOptionsBuilder options = builder.registerOwnModOptions()
				.setName("LightHLib")
				.setColorTheme(builder.createColorTheme()
						.setFullThemeRGB(THEME, THEME_HIGHLIGHT, THEME_DISABLED))
				.setNonTintedIcon(Identifier.fromNamespaceAndPath("lighthlib", "textures/gui/lighthlib_icon.png"));
		options.addPage(buildPage(builder));
	}

	private static OptionPageBuilder buildPage(ConfigBuilder builder) {
		OptionPageBuilder page = builder.createOptionPage();
		page.setName(Component.literal("LightHLib 设置"));
		page.addOptionGroup(buildEngineGroup(builder));
		page.addOptionGroup(buildColorGroup(builder));
		page.addOptionGroup(buildLightLogicGroup(builder));
		return page;
	}

	/** Writes the live config through the engine's normal apply path (sanitize,
	 *  save, section refresh) - the same thing the ModMenu screen does. The
	 *  bindings mutate the live instance in place; copying it first keeps
	 *  {@code applyAndSave} from installing the same object it sanitized. */
	private static StorageEventHandler persist() {
		return new StorageEventHandler() {
			@Override
			public void afterSave() {
				LHCEConfig live = LHCEConfig.get();
				LHCEConfig fresh = new LHCEConfig();
				fresh.nodeBudgetPerTick = live.nodeBudgetPerTick;
				fresh.falloffPerBlock = live.falloffPerBlock;
				fresh.fringeCurve = live.fringeCurve;
				fresh.enableColoredLight = live.enableColoredLight;
				fresh.logStartupInfo = live.logStartupInfo;
				fresh.nearestSourceRadius = live.nearestSourceRadius;
				fresh.ambientFloor = live.ambientFloor;
				fresh.tintStrength = live.tintStrength;
				fresh.hdrExtensionCurve = live.hdrExtensionCurve;
				fresh.takeOverVanillaLighting = live.takeOverVanillaLighting;
				fresh.enableColorBlending = live.enableColorBlending;
				fresh.useVanillaLightLogic = live.useVanillaLightLogic;
				LHCEConfig.applyAndSave(fresh);
				com.lighthlib.client.compat.SectionRefresher.refresh();
			}
		};
	}

	private static OptionGroupBuilder buildEngineGroup(ConfigBuilder builder) {
		OptionGroupBuilder group = builder.createOptionGroup();
		group.addOption(builder.createIntegerOption(id("node_budget"))
				.setName(Component.literal("节点预算/刻"))
				.setTooltip(Component.literal("每 tick 传播工作量上限。越大光场扩散越快，主线程开销越高。"))
				.setRange(1024, 1 << 22, 1024)
				.setDefaultValue(65536)
				.setValueFormatter(v -> Component.literal(String.format("%,d", v)))
				.setStorageHandler(persist())
				.setBinding(v -> LHCEConfig.get().nodeBudgetPerTick = v, () -> LHCEConfig.get().nodeBudgetPerTick));
		group.addOption(builder.createIntegerOption(id("falloff"))
				.setName(Component.literal("每方块衰减"))
				.setTooltip(Component.literal("每格衰减的 16 位等级数。1 = 接近原版衰减，等级 N 的光源约照亮 N 格。"))
				.setRange(1, 7, 1)
				.setDefaultValue(1)
				.setValueFormatter(v -> Component.literal(String.valueOf(v)))
				.setStorageHandler(persist())
				.setBinding(v -> LHCEConfig.get().falloffPerBlock = v, () -> LHCEConfig.get().falloffPerBlock));
		group.addOption(scaled(builder, "fringe_curve", "边缘曲线", 100, 100, 200,
				"边缘亮度曲线指数。>1 让最外圈更快融入环境光。", 1.0,
				v -> LHCEConfig.get().fringeCurve = v, () -> LHCEConfig.get().fringeCurve));
		group.addOption(builder.createIntegerOption(id("nearest_source_radius"))
				.setName(Component.literal("光源搜索半径"))
				.setTooltip(Component.literal("解析格子颜色回退时搜索最近光源的半径。"))
				.setRange(16, 1024, 16)
				.setDefaultValue(128)
				.setValueFormatter(v -> Component.literal(v + " 格"))
				.setStorageHandler(persist())
				.setBinding(v -> LHCEConfig.get().nearestSourceRadius = v, () -> LHCEConfig.get().nearestSourceRadius));
		return group;
	}

	private static OptionGroupBuilder buildColorGroup(ConfigBuilder builder) {
		OptionGroupBuilder group = builder.createOptionGroup();
		group.addOption(bool(builder, "colored_light", "彩色光照",
				"彩色光渲染层总开关。关闭后只渲染 HLib 光的亮度。", true,
				v -> LHCEConfig.get().enableColoredLight = v, () -> LHCEConfig.get().enableColoredLight));
		group.addOption(bool(builder, "color_blending", "重叠混色",
				"多个不同色光源重叠时在渲染时平滑混色，而非主色覆盖整格。", true,
				v -> LHCEConfig.get().enableColorBlending = v, () -> LHCEConfig.get().enableColorBlending));
		group.addOption(scaled(builder, "tint_strength", "染色强度", 100, 0, 200,
				"饱和度整体倍率。0 = 只亮度不染色。", 1.0,
				v -> LHCEConfig.get().tintStrength = v, () -> LHCEConfig.get().tintStrength));
		group.addOption(scaled(builder, "ambient_floor", "环境光下限", 100, 5, 200,
				"饱和度溶解到的环境光底线。越低颜色延伸越远。", 0.2,
				v -> LHCEConfig.get().ambientFloor = v, () -> LHCEConfig.get().ambientFloor));
		group.addOption(scaled(builder, "hdr_curve", "HDR 扩展曲线", 100, 30, 200,
				"HDR 扩展段（>15 级）的亮度曲线指数。仅默认版有效。", 0.7,
				v -> LHCEConfig.get().hdrExtensionCurve = v, () -> LHCEConfig.get().hdrExtensionCurve));
		group.addOption(bool(builder, "take_over_vanilla", "接管原版光照",
				"让 HLib 接管原版光照内容的渲染。仅无 Sodium 的默认版有效。", false,
				v -> LHCEConfig.get().takeOverVanillaLighting = v, () -> LHCEConfig.get().takeOverVanillaLighting));
		return group;
	}

	private static OptionGroupBuilder buildLightLogicGroup(ConfigBuilder builder) {
		OptionGroupBuilder group = builder.createOptionGroup();
		group.addOption(bool(builder, "vanilla_light_logic", "原版光逻辑",
				"让原版光照逻辑（作物生长、冰雪融化）读取 HLib 等级。不影响渲染。", true,
				v -> LHCEConfig.get().useVanillaLightLogic = v, () -> LHCEConfig.get().useVanillaLightLogic));
		group.addOption(bool(builder, "startup_log", "启动日志",
				"打印启动横幅、settle 统计和 Sodium 着色诊断。", true,
				v -> LHCEConfig.get().logStartupInfo = v, () -> LHCEConfig.get().logStartupInfo));
		return group;
	}

	private static BooleanOptionBuilder bool(ConfigBuilder builder, String path, String name, String tooltip,
											 boolean fallback,
											 java.util.function.Consumer<Boolean> save,
											 java.util.function.Supplier<Boolean> load) {
		return builder.createBooleanOption(id(path))
				.setName(Component.literal(name))
				.setTooltip(Component.literal(tooltip))
				.setDefaultValue(fallback)
				.setStorageHandler(persist())
				.setBinding(save, load);
	}

	/** A double config entry as an integer slider: value = slider / scale. */
	private static IntegerOptionBuilder scaled(ConfigBuilder builder, String path, String name, int scale,
											  int min, int max, String tooltip, double fallback,
											  java.util.function.Consumer<Double> save,
											  java.util.function.Supplier<Double> load) {
		return builder.createIntegerOption(id(path))
				.setName(Component.literal(name))
				.setTooltip(Component.literal(tooltip))
				.setRange(min, max, 1)
				.setDefaultValue((int) Math.round(fallback * scale))
				.setValueFormatter(v -> Component.literal(String.format("%.2f", v / (double) scale)))
				.setStorageHandler(persist())
				.setBinding(v -> save.accept(v / (double) scale), () -> (int) Math.round(load.get() * scale));
	}

	private static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath("lighthlib", path);
	}
}
