package com.lighthlib.client.compat;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin config plugin shared by every compat mixin config. Each compat
 * config's {@code "plugin"} points here; the plugin decides per mixin class
 * whether the module that owns it is active. Mixins of inactive modules are
 * removed from the config, so their target classes (Sodium, Indigo internals,
 * HDR pipelines) are never touched when the module is off.
 *
 * <p>Ownership is by package: a mixin class under
 * {@code com.lighthlib.client.compat.<moduleId>} belongs to the module with
 * that id. Classes outside any module package are always kept.</p>
 */
public class CompatMixinPlugin implements IMixinConfigPlugin {

	private static final String PREFIX = "com.lighthlib.client.compat.";

	@Override
	public void onLoad(String mixinPackage) {
		// the registry scans mod presence only (no game classes), so it is
		// safe this early; it must run before the first shouldApplyMixin
		CompatRegistry.init();
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (!mixinClassName.startsWith(PREFIX)) {
			return true;
		}
		int start = PREFIX.length();
		int dot = mixinClassName.indexOf('.', start);
		if (dot < 0) {
			return true; // not under a module package (shared helpers)
		}
		String moduleId = mixinClassName.substring(start, dot);
		CompatModule module = CompatRegistry.get(moduleId);
		return module == null || module.shouldActivate();
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
