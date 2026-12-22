package io.github.sravannotshravan.gamestatmonitor;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Reads the pairing code with the camera. Pictures are looked at in memory and never kept. */
public final class ScanActivity extends Activity implements TextureView.SurfaceTextureListener {
    static final String TEXT = "text";
    private static final int W = 1280, H = 720; // every camera has it, and it is plenty for a code

    private TextureView view;
    private TextView message;
    private HandlerThread thread;
    private Handler worker;
    private CameraDevice camera;
    private ImageReader reader;
    private boolean asked;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        asked = saved != null;
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        // The camera's picture is 16:9; keep that shape instead of stretching it to the screen.
        FrameLayout frame = new FrameLayout(this) {
            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                int w = r - l, h = w * W / H, top = (b - t - h) / 2;
                view.layout(0, top, w, top + h);
            }
        };
        frame.addView(view);
        message = new TextView(this);
        message.setText(R.string.scan_help);
        message.setTextSize(17);
        message.setTextColor(0xFFE8ECF1);
        message.setBackgroundColor(0xCC080A0D);
        message.setGravity(Gravity.CENTER);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        message.setPadding(pad, pad, pad, pad * 2);
        frame.addView(message, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        setContentView(frame);
    }

    @Override
    protected void onResume() {
        super.onResume();
        thread = new HandlerThread("scan");
        thread.start();
        worker = new Handler(thread.getLooper());
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            message.setText(R.string.scan_help);
            if (view.isAvailable()) open();
        } else if (!asked) {
            asked = true;
            requestPermissions(new String[] {Manifest.permission.CAMERA}, 1);
        } else {
            message.setText(R.string.no_camera_permission);
        }
    }

    @Override
    protected void onPause() {
        close();
        thread.quitSafely();
        super.onPause();
    }

    private void close() {
        if (camera != null) camera.close();
        if (reader != null) reader.close();
        camera = null;
        reader = null;
    }

    private void open() {
        if (camera != null || reader != null) return;
        CameraManager m = getSystemService(CameraManager.class);
        try {
            String id = null;
            for (String c : m.getCameraIdList()) {
                Integer facing = m.getCameraCharacteristics(c).get(CameraCharacteristics.LENS_FACING);
                if (id == null || (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK)) {
                    id = c;
                    if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) break;
                }
            }
            if (id == null) {
                message.setText(R.string.no_camera);
                return;
            }
            reader = ImageReader.newInstance(W, H, ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(this::look, worker);
            m.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice c) {
                    if (reader == null) { // left in the meantime
                        c.close();
                        return;
                    }
                    camera = c;
                    start();
                }

                @Override
                public void onDisconnected(CameraDevice c) {
                    failed();
                }

                @Override
                public void onError(CameraDevice c, int error) {
                    failed();
                }
            }, null);
        } catch (CameraAccessException | SecurityException e) {
            failed();
        }
    }

    @SuppressWarnings("deprecation") // the replacement needs Android 9
    private void start() {
        SurfaceTexture t = view.getSurfaceTexture();
        if (t == null) return;
        t.setDefaultBufferSize(W, H);
        Surface screen = new Surface(t);
        try {
            CaptureRequest.Builder b = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(screen);
            b.addTarget(reader.getSurface());
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            camera.createCaptureSession(Arrays.asList(screen, reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (camera == null) return;
                    try {
                        s.setRepeatingRequest(b.build(), null, null);
                    } catch (CameraAccessException | IllegalStateException e) {
                        failed();
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    failed();
                }
            }, null);
        } catch (CameraAccessException | IllegalStateException e) {
            failed();
        }
    }

    private void failed() {
        close();
        message.setText(R.string.camera_failed);
    }

    /** Runs on the worker thread for the newest picture. */
    private void look(ImageReader from) {
        String text;
        try (Image i = from.acquireLatestImage()) {
            if (i == null) return;
            Image.Plane p = i.getPlanes()[0]; // brightness only
            ByteBuffer b = p.getBuffer();
            byte[] gray = new byte[p.getRowStride() * i.getHeight()];
            b.get(gray, 0, Math.min(gray.length, b.remaining()));
            PlanarYUVLuminanceSource src = new PlanarYUVLuminanceSource(gray, p.getRowStride(), i.getHeight(), 0, 0, i.getWidth(), i.getHeight(), false);
            text = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src))).getText();
        } catch (ReaderException | IllegalStateException e) {
            return; // no code in this one, or the camera is closing
        }
        runOnUiThread(() -> {
            if (isFinishing()) return;
            if (Link.fromQr(text) == null) {
                message.setText(R.string.other_qr);
                return;
            }
            setResult(RESULT_OK, new Intent().putExtra(TEXT, text));
            finish();
        });
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture t) {
    }
}
