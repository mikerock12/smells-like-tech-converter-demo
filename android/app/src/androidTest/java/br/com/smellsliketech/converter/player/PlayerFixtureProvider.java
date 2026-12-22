package br.com.smellsliketech.converter.player;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Test APK only. The provider process does not load the application's Kotlin runtime. */
public final class PlayerFixtureProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "audio/wav"; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        boolean waiting = "/waiting".equals(uri.getPath());
        if (!"r".equals(mode) || (!waiting && !"/wave".equals(uri.getPath()))) throw new FileNotFoundException();
        ParcelFileDescriptor[] pipe;
        try { pipe = ParcelFileDescriptor.createReliablePipe(); }
        catch (IOException error) { throw new FileNotFoundException("Fixture pipe unavailable"); }
        new Thread(() -> {
            try (var output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                if (waiting) SystemClock.sleep(6000);
                output.write(wave(6));
            } catch (IOException ignored) {
                // The Player closes the pipe when the user changes sources.
            }
        }, "player-test-pipe").start();
        return pipe[0];
    }

    static byte[] wave(int seconds) {
        int rate = 16000;
        int samples = rate * seconds;
        ByteBuffer data = ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        data.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + samples * 2);
        data.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1);
        data.putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        data.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(samples * 2);
        for (int index = 0; index < samples; index++) {
            data.putShort((short) (Math.sin(index * 2 * Math.PI * 440 / rate) * 6000));
        }
        return data.array();
    }
}
