package dev.tanzir.pocketserver.pass;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.view.View;

import androidx.core.content.FileProvider;
import androidx.print.PrintHelper;

import dev.tanzir.pocketserver.ui.widget.PassView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * Renders PassView to a 1080px-wide PNG for sharing via FileProvider or printing via PrintHelper.
 */
public final class PassRenderer {
    public static final int EXPORT_WIDTH_PX = 1080;

    private PassRenderer() {}

    public static Bitmap renderBitmap(Context context, String name, String summary,
                                      String address, String password, boolean hasPassword,
                                      boolean paused, String caption) {
        PassView view = new PassView(context);
        view.bind(name, summary, address, password, hasPassword, paused, caption);
        int widthSpec = View.MeasureSpec.makeMeasureSpec(EXPORT_WIDTH_PX, View.MeasureSpec.EXACTLY);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        view.measure(widthSpec, heightSpec);
        int w = view.getMeasuredWidth();
        int h = Math.max(1, view.getMeasuredHeight());
        view.layout(0, 0, w, h);

        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        view.draw(canvas);
        return bmp;
    }

    public static File savePng(Context context, String shareId, Bitmap bitmap) throws IOException {
        File dir = new File(context.getCacheDir(), "pass");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, shareId + ".png");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos);
        }
        return out;
    }

    public static void sharePng(Context context, String shareId, String shareName, Bitmap bitmap) throws IOException {
        File png = savePng(context, shareId, bitmap);
        Uri uri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + ".fileprovider",
                png
        );
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("image/png");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.putExtra(Intent.EXTRA_SUBJECT, shareName + " pass");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        context.startActivity(Intent.createChooser(intent, "Send pass"));
    }

    public static void printPass(Context context, String jobName, Bitmap bitmap) {
        PrintHelper helper = new PrintHelper(context);
        helper.setScaleMode(PrintHelper.SCALE_MODE_FIT);
        helper.setOrientation(PrintHelper.ORIENTATION_PORTRAIT);
        helper.printBitmap(jobName, bitmap);
    }
}
