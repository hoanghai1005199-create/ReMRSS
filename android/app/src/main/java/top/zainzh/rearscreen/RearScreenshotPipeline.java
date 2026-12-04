package top.zainzh.rearscreen;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Log;
import java.io.*;
import java.util.Collections;
import java.util.EnumSet;
import java.util.UUID;

/** Capture first, then compose and publish; a failed shell must never lose a valid raw capture. */
final class RearScreenshotPipeline {
    static final String SAVE_LOCATION = "Pictures/RearDisplay";
    enum Result {
        ORIGINAL, SHELL, SHELL_AND_ORIGINAL, ORIGINAL_FALLBACK,
        ORIGINAL_FALLBACK_SAVE_FAILED, SHELL_ORIGINAL_FAILED
    }
    interface Progress { void preparingShell(); }
    interface ShellLoader { RearShellRepository.Asset load(String style, String color) throws Exception; }
    interface MediaSaver { Uri save(Context context, Bitmap bitmap, boolean shell) throws Exception; }
    private RearScreenshotPipeline() {}
    static Result capture(Context context, ITaskService service, Progress progress) throws Exception {
        RearScreenshotPreferences.Options options = RearScreenshotPreferences.read(context);
        return capture(context, service, options, progress, (style, color) -> RearShellRepository.load(context, style, color));
    }
    static Result capture(Context context, ITaskService service, FailureDiagnostics.Entry entry,
            Progress progress) throws Exception {
        RearScreenshotPreferences.Options options = RearScreenshotPreferences.read(context);
        return capture(context, service, options, entry, progress,
                (style, color) -> RearShellRepository.load(context, style, color));
    }
    static Result capture(Context context, ITaskService service, RearScreenshotPreferences.Options options,
            Progress progress, ShellLoader loader) throws Exception {
        return capture(context, service, options, null, progress, loader, RearScreenshotPipeline::save);
    }
    static Result capture(Context context, ITaskService service, RearScreenshotPreferences.Options options,
            FailureDiagnostics.Entry entry, Progress progress, ShellLoader loader) throws Exception {
        return capture(context, service, options, entry, progress, loader, RearScreenshotPipeline::save);
    }
    static Result capture(Context context, ITaskService service, RearScreenshotPreferences.Options options,
            FailureDiagnostics.Entry entry, Progress progress, ShellLoader loader, MediaSaver saver) throws Exception {
        PrivilegeOperations.begin();
        try { return captureLocked(context, service, options, entry, progress, loader, saver); }
        finally { PrivilegeOperations.end(); }
    }
    private static Result captureLocked(Context context, ITaskService service, RearScreenshotPreferences.Options options,
            FailureDiagnostics.Entry entry, Progress progress, ShellLoader loader, MediaSaver saver) throws Exception {
        String operationId = entry == null ? null : UUID.randomUUID().toString();
        int[] metadata = new int[3];
        ParcelFileDescriptor descriptor;
        try {
            descriptor = service.captureRearScreenshot(metadata);
            if (descriptor == null) throw new CaptureFailure();
        } catch (CaptureFailure failure) {
            record(context, entry, operationId, FailureDiagnostics.Stage.CAPTURE,
                    FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.CAPTURE_FAILED,
                    Collections.emptySet());
            throw new IOException("Capture service returned no image");
        } catch (Exception | OutOfMemoryError failure) {
            FailureDiagnostics.Reason reason = failure instanceof android.os.RemoteException
                    ? FailureDiagnostics.Reason.SERVICE_DISCONNECTED
                    : FailureDiagnostics.Reason.CAPTURE_FAILED;
            record(context, entry, operationId, FailureDiagnostics.Stage.CAPTURE,
                    FailureDiagnostics.Outcome.FAILED, reason, Collections.emptySet());
            throw failure;
        }
        Bitmap decoded = null;
        try (ParcelFileDescriptor captured = descriptor;
             InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(captured)) {
            decoded = BitmapFactory.decodeStream(input);
            if (decoded == null) throw new IOException("Invalid rear screenshot");
        } catch (Exception | OutOfMemoryError failure) {
            if (decoded != null) decoded.recycle();
            record(context, entry, operationId, FailureDiagnostics.Stage.DECODE,
                    FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.DECODE_FAILED,
                    Collections.emptySet());
            throw failure;
        }
        Bitmap raw = decoded;
        Bitmap framed = null;
        try {
            EnumSet<FailureDiagnostics.Evidence> captured = EnumSet.of(
                    FailureDiagnostics.Evidence.CAPTURE_CONFIRMED, FailureDiagnostics.Evidence.DECODE_CONFIRMED);
            if (!options.shell) {
                try {
                    saver.save(context, raw, false);
                } catch (Exception | OutOfMemoryError failure) {
                    record(context, entry, operationId, FailureDiagnostics.Stage.SAVE,
                            FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.STORAGE_FAILED, captured);
                    throw failure;
                }
                record(context, entry, operationId, FailureDiagnostics.Stage.SAVE,
                        FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN,
                        plus(captured, FailureDiagnostics.Evidence.ORIGINAL_SAVED));
                return Result.ORIGINAL;
            }

            RearShellRepository.Asset asset;
            try {
                if (!RearShellRepository.cached(context, options.style, options.color)) progress.preparingShell();
                asset = loader.load(options.style, options.color);
            } catch (Exception | OutOfMemoryError failure) {
                Log.w("RearScreenshot", "Shell unavailable; saving the original", failure);
                return saveOriginalFallback(context, raw, entry, operationId, captured,
                        FailureDiagnostics.Stage.SHELL_PREPARE, FailureDiagnostics.Reason.SHELL_FAILED, saver);
            }
            try (RearShellRepository.Asset closeableAsset = asset) {
                framed = compose(raw, metadata[0], closeableAsset);
            } catch (Exception | OutOfMemoryError failure) {
                Log.w("RearScreenshot", "Shell composition failed; saving the original", failure);
                return saveOriginalFallback(context, raw, entry, operationId, captured,
                        FailureDiagnostics.Stage.SHELL_COMPOSE, FailureDiagnostics.Reason.SHELL_FAILED, saver);
            }

            // If publishing the larger composite fails, also try to retain the smaller original.
            try { saver.save(context, framed, true); }
            catch (Exception | OutOfMemoryError e) {
                Log.w("RearScreenshot", "Shell export failed; saving the original", e);
                return saveOriginalFallback(context, raw, entry, operationId, captured,
                        FailureDiagnostics.Stage.SAVE, FailureDiagnostics.Reason.STORAGE_FAILED,
                        Result.ORIGINAL_FALLBACK_SAVE_FAILED, saver);
            }
            EnumSet<FailureDiagnostics.Evidence> compositeSaved = plus(captured,
                    FailureDiagnostics.Evidence.COMPOSITE_SAVED);
            if (!options.keepOriginal) {
                record(context, entry, operationId, FailureDiagnostics.Stage.SAVE,
                        FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN, compositeSaved);
                return Result.SHELL;
            }
            try {
                saver.save(context, raw, false);
                record(context, entry, operationId, FailureDiagnostics.Stage.SAVE,
                        FailureDiagnostics.Outcome.COMPLETED, FailureDiagnostics.Reason.UNKNOWN,
                        plus(compositeSaved, FailureDiagnostics.Evidence.ORIGINAL_SAVED));
                return Result.SHELL_AND_ORIGINAL;
            }
            catch (Exception | OutOfMemoryError e) {
                Log.w("RearScreenshot", "Composite saved but original export failed", e);
                record(context, entry, operationId, FailureDiagnostics.Stage.SAVE,
                        FailureDiagnostics.Outcome.PARTIAL, FailureDiagnostics.Reason.STORAGE_FAILED, compositeSaved);
                return Result.SHELL_ORIGINAL_FAILED;
            }
        } finally { raw.recycle(); if (framed != null) framed.recycle(); }
    }

    private static Result saveOriginalFallback(Context context, Bitmap raw, FailureDiagnostics.Entry entry,
            String operationId, EnumSet<FailureDiagnostics.Evidence> captured,
            FailureDiagnostics.Stage stage, FailureDiagnostics.Reason reason, MediaSaver saver) throws Exception {
        return saveOriginalFallback(context, raw, entry, operationId, captured, stage, reason,
                Result.ORIGINAL_FALLBACK, saver);
    }

    private static Result saveOriginalFallback(Context context, Bitmap raw, FailureDiagnostics.Entry entry,
            String operationId, EnumSet<FailureDiagnostics.Evidence> captured,
            FailureDiagnostics.Stage stage, FailureDiagnostics.Reason reason, Result result,
            MediaSaver saver) throws Exception {
        try {
            saver.save(context, raw, false);
        } catch (Exception | OutOfMemoryError failure) {
            record(context, entry, operationId, FailureDiagnostics.Stage.SAVE,
                    FailureDiagnostics.Outcome.FAILED, FailureDiagnostics.Reason.STORAGE_FAILED, captured);
            throw failure;
        }
        record(context, entry, operationId, stage, FailureDiagnostics.Outcome.PARTIAL, reason,
                plus(captured, FailureDiagnostics.Evidence.ORIGINAL_SAVED));
        return result;
    }

    private static EnumSet<FailureDiagnostics.Evidence> plus(EnumSet<FailureDiagnostics.Evidence> existing,
            FailureDiagnostics.Evidence evidence) {
        EnumSet<FailureDiagnostics.Evidence> result = EnumSet.copyOf(existing);
        result.add(evidence);
        return result;
    }

    private static void record(Context context, FailureDiagnostics.Entry entry, String operationId,
            FailureDiagnostics.Stage stage, FailureDiagnostics.Outcome outcome,
            FailureDiagnostics.Reason reason, java.util.Set<FailureDiagnostics.Evidence> evidence) {
        if (entry == null) return;
        FailureDiagnostics.INSTANCE.record(context, new FailureDiagnostics.Record(operationId,
                System.currentTimeMillis(), FailureDiagnostics.Feature.SCREENSHOT, entry,
                stage, outcome, reason, evidence, BuildConfig.VERSION_NAME));
    }

    private static final class CaptureFailure extends Exception { }
    static Bitmap compose(Bitmap raw, int rotation, RearShellRepository.Asset asset) throws IOException {
        if (rotation < 0 || rotation > 3) throw new IOException("Invalid capture orientation");
        Bitmap source = raw;
        if (rotation != 0) {
            Matrix matrix = new Matrix(); matrix.postRotate(-90f * rotation);
            source = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), matrix, true);
        }
        Bitmap result = null;
        try {
            RearShellGeometry g = asset.geometry;
            if (!g.fits(source.getWidth(), source.getHeight())) throw new IOException("Shell does not match rear display");
            result = Bitmap.createBitmap(g.outputWidth, g.outputHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result); Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(source, null, new RectF(g.left, g.top, g.left + g.width, g.top + g.height), paint);
            canvas.drawBitmap(asset.bitmap, null, new RectF(0, 0, g.outputWidth, g.outputHeight), paint);
            return result;
        } catch (Exception | OutOfMemoryError e) { if (result != null) result.recycle(); throw e; }
        finally { if (source != raw) source.recycle(); }
    }
    static Uri save(Context context, Bitmap bitmap, boolean shell) throws Exception {
        String name = "RD_" + System.currentTimeMillis() + "_"
                + UUID.randomUUID().toString().substring(0, 8) + (shell ? "_shell" : "") + ".png";
        Uri uri = publishPng(context, bitmap, name, SAVE_LOCATION);
        Log.i("RearScreenshot", "Saved " + (shell ? "shell" : "original") + " " + bitmap.getWidth() + "x" + bitmap.getHeight() + " " + uri);
        return uri;
    }

    static Uri publishPng(Context context, Bitmap bitmap, String name, String folder) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, folder);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Cannot create screenshot in media library");
        try {
            try (OutputStream output = context.getContentResolver().openOutputStream(uri)) {
                if (output == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("Screenshot write failed");
            }
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (context.getContentResolver().update(uri, values, null, null) != 1) throw new IOException("Cannot publish screenshot");
            return uri;
        } catch (Exception | OutOfMemoryError e) {
            try { context.getContentResolver().delete(uri, null, null); }
            catch (Exception cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }
}
