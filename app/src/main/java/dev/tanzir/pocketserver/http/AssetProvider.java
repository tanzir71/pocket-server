package dev.tanzir.pocketserver.http;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public interface AssetProvider {
    byte[] read(String relativePath) throws IOException;

    default String readString(String relativePath) throws IOException {
        byte[] data = read(relativePath);
        return data == null ? null : new String(data, StandardCharsets.UTF_8);
    }

    static AssetProvider forAndroid(Context context) {
        Context appContext = context.getApplicationContext();
        return relativePath -> {
            try (InputStream is = appContext.getAssets().open(relativePath)) {
                return readAll(is);
            } catch (IOException e) {
                return null;
            }
        };
    }

    static AssetProvider forDirectory(File assetsRoot) {
        return relativePath -> {
            File file = new File(assetsRoot, relativePath);
            if (!file.exists() || !file.isFile()) return null;
            try (InputStream is = new FileInputStream(file)) {
                return readAll(is);
            }
        };
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
