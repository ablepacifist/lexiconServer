package lexicon.service;

import lexicon.object.LightColor;

/** Picks the colors for the lights from a tiny picture (3 bytes per pixel: red, green, blue). */
public final class PictureColors {

    public static final int WIDTH = 32;
    public static final int HEIGHT = 18;
    public static final int BYTES = WIDTH * HEIGHT * 3;

    private static final int HUE_GROUPS = 24;
    /** With less color than this in the picture the lights turn towards white. */
    private static final double COLORFUL_PICTURE = 0.06;

    private PictureColors() {
    }

    /** The color of the left half and of the right half of the picture that starts at {@code offset}. */
    public static LightColor[] leftAndRight(byte[] pixels, int offset) {
        return new LightColor[] {
                strongestColor(pixels, offset, 0, WIDTH / 2), strongestColor(pixels, offset, WIDTH / 2, WIDTH)};
    }

    /** The most present strong color. An average would turn nearly every picture brown. */
    private static LightColor strongestColor(byte[] pixels, int offset, int fromColumn, int toColumn) {
        double[] amounts = new double[HUE_GROUPS];
        double[] saturations = new double[HUE_GROUPS];
        double[] hueShifts = new double[HUE_GROUPS];
        double totalAmount = 0;
        double totalLight = 0;
        for (int row = 0; row < HEIGHT; row++) {
            for (int column = fromColumn; column < toColumn; column++) {
                int pixel = offset + (row * WIDTH + column) * 3;
                int red = pixels[pixel] & 0xff;
                int green = pixels[pixel + 1] & 0xff;
                int blue = pixels[pixel + 2] & 0xff;
                float[] color = java.awt.Color.RGBtoHSB(red, green, blue, null);
                double amount = color[1] * color[2];
                double hue = color[0] * HUE_GROUPS;
                int group = (int) hue % HUE_GROUPS;
                amounts[group] += amount;
                saturations[group] += amount * color[1];
                hueShifts[group] += amount * (hue - group);
                totalAmount += amount;
                totalLight += color[2];
            }
        }
        int strongest = 0;
        for (int group = 1; group < HUE_GROUPS; group++) {
            strongest = amounts[group] > amounts[strongest] ? group : strongest;
        }
        int pixelCount = HEIGHT * (toColumn - fromColumn);
        int brightness = (int) Math.max(1, Math.round(100 * Math.pow(totalLight / pixelCount, 0.7)));
        if (amounts[strongest] == 0) {
            return new LightColor(0, 0, brightness);
        }
        double hue = (strongest + hueShifts[strongest] / amounts[strongest]) * 360 / HUE_GROUPS;
        double colorfulness = Math.min(1, totalAmount / pixelCount / COLORFUL_PICTURE);
        // Bulbs look paler than screens do
        double saturation = 125 * colorfulness * saturations[strongest] / amounts[strongest];
        return new LightColor((int) Math.round(hue) % 360, (int) Math.min(100, Math.round(saturation)), brightness);
    }
}
