package pro.sketchware.deviceagent;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import java.io.ByteArrayOutputStream;

/** Screenshots for the AI: scaled down and sent as JPEG (a fraction of the tokens of a full-size PNG). */
public final class DeviceImages {

    private DeviceImages() {
    }

    public static String jpegBase64(byte[] image, int maxSide) {
        Bitmap bitmap = scaled(image, maxSide);
        if (bitmap == null) return Base64.encodeToString(image, Base64.NO_WRAP);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out);
        bitmap.recycle();
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    /** The image, at most {@code maxSide} pixels wide or high (null if it can't be decoded). */
    public static Bitmap scaled(byte[] image, int maxSide) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = Math.max(1, Math.max(bounds.outWidth, bounds.outHeight) / maxSide);
        Bitmap bitmap = BitmapFactory.decodeByteArray(image, 0, image.length, options);
        if (bitmap == null) return null;
        int side = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (side <= maxSide) return bitmap;
        float f = maxSide / (float) side;
        Bitmap s = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * f)),
                Math.max(1, Math.round(bitmap.getHeight() * f)), true);
        if (s != bitmap) bitmap.recycle();
        return s;
    }
}
