package com.nero.browser;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

/** Camera QR scanner. Returns the decoded text in the "result" extra. */
public class QrActivity extends Activity implements SurfaceHolder.Callback {

    private static final int REQUEST_CAMERA = 41;

    private SurfaceView preview;
    private Camera camera;
    private boolean decoding = false;
    private boolean finished = false;
    private final MultiFormatReader reader = new MultiFormatReader();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        reader.setHints(hints);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        preview = new SurfaceView(this);
        root.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        TextView hint = new TextView(this);
        hint.setText("Point the camera at a QR code");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(15);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(24, 24, 24, 24);
        FrameLayout.LayoutParams hintParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        hintParams.gravity = Gravity.BOTTOM;
        root.addView(hint, hintParams);
        setContentView(root);

        preview.getHolder().addCallback(this);

        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CAMERA) {
            if (grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            } else {
                Toast.makeText(this, "Camera permission denied", Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        stopCamera();
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopCamera();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (preview.getHolder().getSurface() != null
                && preview.getHolder().getSurface().isValid()
                && checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        }
    }

    private void startCamera() {
        if (camera != null || finished) return;
        try {
            camera = Camera.open();
            if (camera == null) {
                Toast.makeText(this, "No camera available", Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            camera.setDisplayOrientation(90);
            Camera.Parameters params = camera.getParameters();
            if (params.getSupportedFocusModes().contains(
                    Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(params);
            camera.setPreviewDisplay(preview.getHolder());
            camera.setPreviewCallback((data, cam) -> decodeFrame(data, cam));
            camera.startPreview();
        } catch (IOException | RuntimeException e) {
            Toast.makeText(this, "Could not open camera", Toast.LENGTH_SHORT).show();
            stopCamera();
            finish();
        }
    }

    private void stopCamera() {
        if (camera != null) {
            try {
                camera.setPreviewCallback(null);
                camera.stopPreview();
            } catch (RuntimeException ignored) {
            }
            camera.release();
            camera = null;
        }
    }

    private void decodeFrame(byte[] data, Camera cam) {
        if (decoding || finished || data == null) return;
        decoding = true;
        final Camera.Size size = cam.getParameters().getPreviewSize();
        new Thread(() -> {
            String text = null;
            try {
                // Camera frames arrive landscape; rotate to portrait.
                byte[] rotated = rotateYuv(data, size.width, size.height);
                PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                        rotated, size.height, size.width, 0, 0,
                        size.height, size.width, false);
                BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(source));
                Result result = reader.decodeWithState(bitmap);
                if (result != null) text = result.getText();
            } catch (Exception ignored) {
                // No code in this frame; keep scanning.
            } finally {
                reader.reset();
            }
            final String found = text;
            runOnUiThread(() -> {
                decoding = false;
                if (found != null && !finished) {
                    finished = true;
                    Intent out = new Intent();
                    out.putExtra("result", found);
                    setResult(RESULT_OK, out);
                    finish();
                }
            });
        }).start();
    }

    private static byte[] rotateYuv(byte[] data, int width, int height) {
        byte[] rotated = new byte[data.length];
        int index = 0;
        for (int x = 0; x < width; x++) {
            for (int y = height - 1; y >= 0; y--) {
                rotated[index++] = data[y * width + x];
            }
        }
        return rotated;
    }
}
