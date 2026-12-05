package dev.tanzir.pocketserver.pass;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.LuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class QrBitmapTest {
    @Test
    public void encodesAndDecodesUrlRoundTripWithZxing() throws Exception {
        String url = "https://photos.tanziro.com/";
        BitMatrix matrix = QrBitmap.encodeMatrix(url, 320);

        int w = matrix.getWidth();
        int h = matrix.getHeight();
        byte[] luminances = new byte[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                luminances[y * w + x] = matrix.get(x, y) ? (byte) 0x00 : (byte) 0xFF;
            }
        }

        LuminanceSource source = new LuminanceSource(w, h) {
            @Override
            public byte[] getRow(int y, byte[] row) {
                if (row == null || row.length < w) row = new byte[w];
                System.arraycopy(luminances, y * w, row, 0, w);
                return row;
            }

            @Override
            public byte[] getMatrix() {
                return luminances;
            }
        };

        BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));
        Result decoded = new QRCodeReader().decode(binaryBitmap);
        assertEquals(url, decoded.getText());
    }
}
