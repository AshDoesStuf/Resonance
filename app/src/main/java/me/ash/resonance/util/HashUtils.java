package me.ash.resonance.util;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.function.BooleanSupplier;

public class HashUtils {
    private static final String TAG = "HashUtils";

    /**
     * Large reads matter here: MediaStore files are served through a FUSE layer on modern
     * Android, so every read() is expensive and 64 KB chunks leave most of the time in overhead.
     */
    private static final int BUFFER_SIZE = 1024 * 1024;

    /** One direct buffer per worker thread, so hashing thousands of files doesn't allocate thousands. */
    private static final ThreadLocal<ByteBuffer> DIRECT_BUFFER =
            ThreadLocal.withInitial(() -> ByteBuffer.allocateDirect(BUFFER_SIZE));

    public static String calculateSHA256(Context context, Uri uri) {
        return calculateSHA256(context, uri, () -> false);
    }

    /**
     * Returns the hex SHA-256 of the file, or null if it couldn't be read or {@code cancelled}
     * became true part-way through (so a stopped worker doesn't keep reading a large file).
     */
    public static String calculateSHA256(Context context, Uri uri, BooleanSupplier cancelled) {
        try {
            String hash = hashViaFileDescriptor(context, uri, cancelled);
            if (hash != null || cancelled.getAsBoolean()) return hash;
        } catch (Exception e) {
            Log.w(TAG, "File-descriptor hashing failed, falling back to stream: " + uri, e);
        }
        try {
            return hashViaStream(context, uri, cancelled);
        } catch (Exception e) {
            Log.e(TAG, "Hashing failed: " + uri, e);
            return null;
        }
    }

    private static String hashViaFileDescriptor(Context context, Uri uri, BooleanSupplier cancelled)
            throws Exception {
        try (ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (pfd == null) return null;
            try (FileInputStream fis = new FileInputStream(pfd.getFileDescriptor());
                 FileChannel channel = fis.getChannel()) {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                ByteBuffer buffer = DIRECT_BUFFER.get();
                buffer.clear();
                while (channel.read(buffer) != -1) {
                    if (cancelled.getAsBoolean()) return null;
                    buffer.flip();
                    digest.update(buffer);
                    buffer.clear();
                }
                return toHex(digest.digest());
            }
        }
    }

    private static String hashViaStream(Context context, Uri uri, BooleanSupplier cancelled)
            throws Exception {
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (cancelled.getAsBoolean()) return null;
                digest.update(buffer, 0, read);
            }
            return toHex(digest.digest());
        }
    }

    private static String toHex(byte[] hashBytes) {
        StringBuilder hexString = new StringBuilder(hashBytes.length * 2);
        for (byte b : hashBytes) {
            String hex = Integer.toHexString(0xff & b);
            if (hex.length() == 1) hexString.append('0');
            hexString.append(hex);
        }
        return hexString.toString();
    }
}
