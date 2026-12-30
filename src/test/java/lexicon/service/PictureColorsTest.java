package lexicon.service;

import lexicon.object.LightColor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PictureColorsTest {

    private static void paint(byte[] picture, int fromColumn, int toColumn, int fromRow, int rgb) {
        for (int row = fromRow; row < PictureColors.HEIGHT; row++) {
            for (int column = fromColumn; column < toColumn; column++) {
                int pixel = (row * PictureColors.WIDTH + column) * 3;
                picture[pixel] = (byte) (rgb >> 16);
                picture[pixel + 1] = (byte) (rgb >> 8);
                picture[pixel + 2] = (byte) rgb;
            }
        }
    }

    @Test
    void eachHalfOfThePictureGetsItsOwnColor() {
        byte[] picture = new byte[PictureColors.BYTES];
        paint(picture, 0, 16, 0, 0xff0000);
        paint(picture, 16, 32, 0, 0x0000ff);
        assertArrayEquals(new LightColor[] {new LightColor(0, 100, 100), new LightColor(240, 100, 100)},
                PictureColors.leftAndRight(picture, 0));
    }

    @Test
    void theStrongestColorWinsInsteadOfAMix() {
        byte[] picture = new byte[PictureColors.BYTES];
        paint(picture, 0, 32, 0, 0x00aa00);
        paint(picture, 0, 32, 12, 0xaa0000);
        assertEquals(120, PictureColors.leftAndRight(picture, 0)[0].hue(), 5);
    }

    @Test
    void grayIsWhiteAndADarkSceneIsDim() {
        byte[] picture = new byte[PictureColors.BYTES];
        assertEquals(new LightColor(0, 0, 1), PictureColors.leftAndRight(picture, 0)[0]);
        paint(picture, 0, 32, 0, 0x404040);
        LightColor gray = PictureColors.leftAndRight(picture, 0)[1];
        assertEquals(0, gray.saturation());
        assertTrue(gray.brightness() > 20 && gray.brightness() < 50, gray.toString());
    }
}
