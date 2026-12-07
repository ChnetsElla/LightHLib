package com.lighthlib.api;

/**
 * Spectral (color-range) utilities for logic light events: decide whether
 * the color at a position falls inside a color band, smoothly.
 *
 * <p>The hue-based {@link #isSpectralRange(int, String, String)} is the
 * recommended predicate: it converts both band ends and the tested color to
 * HSV hue angles and accepts wrap-around bands (e.g. {@code "#FF0000"} ..
 * {@code "#0000FF"} spans red through magenta). Near-achromatic colors
 * (unsaturated or very dark) match no band - a white or black light field is
 * never mistaken for a colored one.</p>
 */
@org.jetbrains.annotations.ApiStatus.Experimental
public final class SpectralUtils {
	private SpectralUtils() {
	}

	/**
	 * Whether {@code currentColor}'s hue lies inside the band from
	 * {@code hexMin} to {@code hexMax} ("#RRGGBB" or "RRGGBB"), by HSV hue
	 * angle. Wrap-around bands (min angle &gt; max angle, e.g. red..blue
	 * through magenta) are supported. Achromatic colors (saturation &lt; 0.15
	 * or value &lt; 0.15) match nothing.
	 */
	public static boolean isSpectralRange(int currentColor, String hexMin, String hexMax) {
		return isHueInRange(currentColor, hue(parse(hexMin)), hue(parse(hexMax)));
	}

	/** Fast RGB box test: every channel of {@code color} within
	 *  [channel(minColor), channel(maxColor)]. */
	public static boolean isColorInBox(int color, int minColor, int maxColor) {
		int r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, b = color & 0xFF;
		return r >= ((minColor >> 16) & 0xFF) && r <= ((maxColor >> 16) & 0xFF)
				&& g >= ((minColor >> 8) & 0xFF) && g <= ((maxColor >> 8) & 0xFF)
				&& b >= (minColor & 0xFF) && b <= (maxColor & 0xFF);
	}

	/**
	 * Whether the hue of {@code color} lies inside the angle band
	 * [{@code minHueDeg}, {@code maxHueDeg}] in degrees (0 = red,
	 * 120 = green, 240 = blue). A wrap-around band (min &gt; max, e.g. 350..10)
	 * matches across 0. Achromatic colors match nothing.
	 */
	public static boolean isHueInRange(int color, double minHueDeg, double maxHueDeg) {
		return isHueInRangeRaw((color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF,
				minHueDeg, maxHueDeg);
	}

	private static boolean isHueInRangeRaw(int r8, int g8, int b8, double minHueDeg, double maxHueDeg) {
		double r = r8 / 255.0, g = g8 / 255.0, b = b8 / 255.0;
		double max = Math.max(r, Math.max(g, b));
		double min = Math.min(r, Math.min(g, b));
		double value = max;
		if (value < 0.15) {
			return false; // near-black: hue meaningless
		}
		double saturation = max <= 0.0 ? 0.0 : (max - min) / max;
		if (saturation < 0.15) {
			return false; // near-gray/white: no spectral identity
		}
		double hueDeg = hueDegrees(r, g, b, max, min);
		if (minHueDeg <= maxHueDeg) {
			return hueDeg >= minHueDeg && hueDeg <= maxHueDeg;
		}
		// wrap-around band (e.g. 350..10): matches across the 0 axis
		return hueDeg >= minHueDeg || hueDeg <= maxHueDeg;
	}

	private static double hueDegrees(double r, double g, double b, double max, double min) {
		double d = max - min;
		if (d <= 0.0) {
			return 0.0;
		}
		double h;
		if (max == r) {
			h = 60.0 * (((g - b) / d) % 6.0);
		} else if (max == g) {
			h = 60.0 * (((b - r) / d) + 2.0);
		} else {
			h = 60.0 * (((r - g) / d) + 4.0);
		}
		return h < 0.0 ? h + 360.0 : h;
	}

	/** The hue angle of a packed 0xRRGGBB color in degrees (0..360). */
	public static double hue(int color) {
		return hueDegrees(((color >> 16) & 0xFF) / 255.0, ((color >> 8) & 0xFF) / 255.0,
				(color & 0xFF) / 255.0,
				Math.max(((color >> 16) & 0xFF), Math.max(((color >> 8) & 0xFF), color & 0xFF)) / 255.0,
				Math.min(((color >> 16) & 0xFF), Math.min(((color >> 8) & 0xFF), color & 0xFF)) / 255.0);
	}

	/** The euclidean distance of two packed 0xRRGGBB colors in RGB space
	 *  (0 for identical colors, up to ~441 for black vs white). */
	public static double getColorDistance(int a, int b) {
		int dr = ((a >> 16) & 0xFF) - ((b >> 16) & 0xFF);
		int dg = ((a >> 8) & 0xFF) - ((b >> 8) & 0xFF);
		int db = (a & 0xFF) - (b & 0xFF);
		return Math.sqrt((double) dr * dr + (double) dg * dg + (double) db * db);
	}

	/**
	 * Mixes two packed 0xRRGGBB colors: {@code ratioA} is the weight of
	 * {@code a} (0..1; the remainder is {@code b}'s weight). Channels are
	 * rounded, alpha is dropped.
	 */
	public static int mixColors(int a, int b, double ratioA) {
		double t = Math.clamp(ratioA, 0.0, 1.0);
		int r = (int) Math.round(((a >> 16) & 0xFF) * t + ((b >> 16) & 0xFF) * (1.0 - t));
		int g = (int) Math.round(((a >> 8) & 0xFF) * t + ((b >> 8) & 0xFF) * (1.0 - t));
		int bl = (int) Math.round((a & 0xFF) * t + (b & 0xFF) * (1.0 - t));
		return (r << 16) | (g << 8) | bl;
	}

	private static int parse(String hex) {
		return HLightMath.parseHexColor(hex);
	}
}
