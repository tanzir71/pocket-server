package dev.tanzir.pocketserver.pass;

import android.graphics.Bitmap;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;

/**
 * Generates QR codes with ZXing QRCodeWriter (error correction M, margin 1).
 * Always encodes only the share URL — never embeds passwords.
 */
public final class QrBitmap {
    private static final int COLOR_DARK = 0xFF1B211F;
    private static final int COLOR_LIGHT = 0xFFFFFFFF;

    private QrBitmap() {}

    public static BitMatrix encodeMatrix(String url, int sizePx) throws WriterException {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("URL cannot be blank");
        }
        int size = Math.max(64, sizePx);
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        hints.put(EncodeHintType.MARGIN, 1);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        return new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size, hints);
    }

    public static Bitmap encode(String url, int sizePx) {
        try {
            BitMatrix matrix = encodeMatrix(url, sizePx);
            int width = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                int rowOffset = y * width;
                for (int x = 0; x < width; x++) {
                    pixels[rowOffset + x] = matrix.get(x, y) ? COLOR_DARK : COLOR_LIGHT;
                }
            }
            Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
            return bitmap;
        } catch (Exception e) {
            return null;
        }
    }
}
