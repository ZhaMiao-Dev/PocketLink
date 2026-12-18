package app.pocketlink;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.util.Size;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Portrait QR scanner using Camera2 + ZXing core 3.5.3.
 * Handles runtime CAMERA permission, YUV stride normalization, torch toggle, and live validation.
 */
public final class ScanActivity extends Activity {

    public static final String EXTRA_PAIRING_CODE = "pairing_code";
    public static final String EXTRA_SWITCH_MANUAL = "switch_manual";
    private static final int REQ_CAMERA_PERMISSION = 1001;

    private TextureView textureView;
    private ScannerOverlayView overlayView;
    private TextView hintView;
    private View permissionCard;
    private TextView permissionText;
    private Button torchBtn;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object cameraLock = new Object();

    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private CaptureRequest.Builder previewRequestBuilder;
    private ImageReader imageReader;
    private Size previewSize;
    private int sensorOrientation = 90;
    private boolean hasFlash = false;
    private boolean torchOn = false;
    private boolean active = false;

    private final AtomicBoolean decoded = new AtomicBoolean(false);
    private long lastDecodeTimeMs = 0L;
    private long lastInvalidHintMs = 0L;
    private byte[] yBufferCache;

    private QRCodeReader qrReader;
    private Map<DecodeHintType, Object> decodeHints;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiKit.setupEdgeToEdge(this, false);

        qrReader = new QRCodeReader();
        decodeHints = new EnumMap<>(DecodeHintType.class);
        decodeHints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        decodeHints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        decodeHints.put(DecodeHintType.CHARACTER_SET, "UTF-8");

        buildUi();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        textureView = new TextureView(this);
        root.addView(textureView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlayView = new ScannerOverlayView(this);
        root.addView(overlayView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top bar with safe-area top padding
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        UiKit.applySafeAreaPadding(topBar, true, false, 16, 12, 16, 12);

        ImageView backBtn = new ImageView(this);
        backBtn.setImageDrawable(UiKit.makeIcon(this, UiKit.ICON_BACK, Color.WHITE, 22));
        backBtn.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 10), UiKit.dp(this, 10), UiKit.dp(this, 10));
        backBtn.setBackground(UiKit.rippleRect(this, 0x55000000, 0x44FFFFFF, Color.TRANSPARENT, 22));
        backBtn.setContentDescription("返回");
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        topBar.addView(backBtn, new LinearLayout.LayoutParams(UiKit.dp(this, 44), UiKit.dp(this, 44)));

        TextView title = new TextView(this);
        title.setText("扫码配对");
        title.setTextColor(Color.WHITE);
        title.setTextSize(19);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.leftMargin = UiKit.dp(this, 14);
        topBar.addView(title, titleLp);

        torchBtn = new Button(this);
        torchBtn.setAllCaps(false);
        torchBtn.setText("照明");
        torchBtn.setTextColor(Color.WHITE);
        torchBtn.setTextSize(13);
        torchBtn.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 6), UiKit.dp(this, 14), UiKit.dp(this, 6));
        torchBtn.setMinimumWidth(0);
        torchBtn.setMinimumHeight(0);
        torchBtn.setBackground(UiKit.rippleRect(this, 0x55000000, 0x44FFFFFF, 0x66FFFFFF, 18));
        torchBtn.setVisibility(View.GONE);
        torchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleTorch();
            }
        });
        topBar.addView(torchBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, 36)));

        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(topBar, topLp);

        // Bottom hint & manual paste button with safe-area bottom padding
        LinearLayout bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setGravity(Gravity.CENTER_HORIZONTAL);
        UiKit.applySafeAreaPadding(bottomBar, false, true, 24, 16, 24, 24);

        hintView = new TextView(this);
        hintView.setText("将电脑端《随传》配对二维码置于取景框内");
        hintView.setTextColor(0xF0FFFFFF);
        hintView.setTextSize(14);
        hintView.setGravity(Gravity.CENTER);
        hintView.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 8), UiKit.dp(this, 14), UiKit.dp(this, 8));
        hintView.setBackground(UiKit.roundedRect(this, 0x66000000, Color.TRANSPARENT, 16));
        bottomBar.addView(hintView);

        Button manualBtn = new Button(this);
        manualBtn.setAllCaps(false);
        manualBtn.setText("改为手动导入配对长码");
        manualBtn.setTextColor(Color.WHITE);
        manualBtn.setTextSize(14);
        manualBtn.setBackground(UiKit.rippleRect(this, 0xCC0F4C5C, 0x44FFFFFF, 0x66FFFFFF, 22));
        manualBtn.setPadding(UiKit.dp(this, 22), UiKit.dp(this, 10), UiKit.dp(this, 22), UiKit.dp(this, 10));
        manualBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent data = new Intent();
                data.putExtra(EXTRA_SWITCH_MANUAL, true);
                setResult(RESULT_CANCELED, data);
                finish();
            }
        });
        LinearLayout.LayoutParams manualLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        manualLp.topMargin = UiKit.dp(this, 14);
        bottomBar.addView(manualBtn, manualLp);

        FrameLayout.LayoutParams bottomLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(bottomBar, bottomLp);

        // Permission fallback card
        LinearLayout permCard = new LinearLayout(this);
        permCard.setOrientation(LinearLayout.VERTICAL);
        permCard.setGravity(Gravity.CENTER_HORIZONTAL);
        permCard.setBackground(UiKit.roundedRect(this, UiKit.COLOR_SURFACE, UiKit.COLOR_BORDER, 20));
        permCard.setPadding(UiKit.dp(this, 24), UiKit.dp(this, 24), UiKit.dp(this, 24), UiKit.dp(this, 24));
        permCard.setVisibility(View.GONE);

        TextView permTitle = new TextView(this);
        permTitle.setText("需要相机权限");
        permTitle.setTextColor(UiKit.COLOR_TEXT_PRIMARY);
        permTitle.setTextSize(18);
        permTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        permCard.addView(permTitle);

        permissionText = new TextView(this);
        permissionText.setText("扫码配对仅在本地实时识别电脑端二维码，不会拍照或上传任何图像。");
        permissionText.setTextColor(UiKit.COLOR_TEXT_SECONDARY);
        permissionText.setTextSize(14);
        permissionText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pTextLp.topMargin = UiKit.dp(this, 10);
        permCard.addView(permissionText, pTextLp);

        LinearLayout permBtns = new LinearLayout(this);
        permBtns.setOrientation(LinearLayout.HORIZONTAL);
        permBtns.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pBtnsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pBtnsLp.topMargin = UiKit.dp(this, 18);

        Button retryBtn = new Button(this);
        retryBtn.setAllCaps(false);
        retryBtn.setText("授权相机");
        retryBtn.setTextColor(Color.WHITE);
        retryBtn.setBackground(UiKit.rippleRect(this, UiKit.COLOR_PRIMARY, 0x44FFFFFF, Color.TRANSPARENT, 14));
        retryBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERMISSION);
                } else {
                    Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null));
                    startActivity(intent);
                }
            }
        });
        permBtns.addView(retryBtn, new LinearLayout.LayoutParams(0, UiKit.dp(this, 44), 1f));

        Button backCardBtn = new Button(this);
        backCardBtn.setAllCaps(false);
        backCardBtn.setText("改用长码");
        backCardBtn.setTextColor(UiKit.COLOR_PRIMARY);
        backCardBtn.setBackground(UiKit.rippleRect(this, UiKit.COLOR_PRIMARY_SOFT, 0x220F4C5C, Color.TRANSPARENT, 14));
        backCardBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent data = new Intent();
                data.putExtra(EXTRA_SWITCH_MANUAL, true);
                setResult(RESULT_CANCELED, data);
                finish();
            }
        });
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(0, UiKit.dp(this, 44), 1f);
        b2Lp.leftMargin = UiKit.dp(this, 10);
        permBtns.addView(backCardBtn, b2Lp);

        permCard.addView(permBtns, pBtnsLp);
        permissionCard = permCard;

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        cardLp.leftMargin = UiKit.dp(this, 28);
        cardLp.rightMargin = UiKit.dp(this, 28);
        root.addView(permCard, cardLp);

        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        decoded.set(false);
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            permissionCard.setVisibility(View.GONE);
            startCameraThread();
            if (textureView.isAvailable()) {
                openCamera(textureView.getWidth(), textureView.getHeight());
            } else {
                textureView.setSurfaceTextureListener(surfaceListener);
            }
        } else {
            permissionCard.setVisibility(View.VISIBLE);
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_PERMISSION);
        }
    }

    @Override
    protected void onPause() {
        active = false;
        closeCamera();
        stopCameraThread();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                permissionCard.setVisibility(View.GONE);
                if (active) {
                    startCameraThread();
                    if (textureView.isAvailable()) {
                        openCamera(textureView.getWidth(), textureView.getHeight());
                    } else {
                        textureView.setSurfaceTextureListener(surfaceListener);
                    }
                }
            } else {
                permissionCard.setVisibility(View.VISIBLE);
                permissionText.setText("未获得相机权限，您可以在系统设置中允许相机权限，或直接返回粘贴配对长码。");
            }
        }
    }

    private final TextureView.SurfaceTextureListener surfaceListener = new TextureView.SurfaceTextureListener() {
        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
            if (active && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                openCamera(width, height);
            }
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            configureTransform(width, height);
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture surface) {
        }
    };

    private void startCameraThread() {
        synchronized (cameraLock) {
            if (cameraThread == null) {
                cameraThread = new HandlerThread("PocketLinkCamera");
                cameraThread.start();
                cameraHandler = new Handler(cameraThread.getLooper());
            }
        }
    }

    private void stopCameraThread() {
        HandlerThread toStop;
        synchronized (cameraLock) {
            toStop = cameraThread;
            cameraThread = null;
            cameraHandler = null;
        }
        if (toStop != null) {
            toStop.quitSafely();
            try {
                toStop.join(500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void openCamera(int viewWidth, int viewHeight) {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        CameraManager manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            showCameraError("无法访问系统相机服务");
            return;
        }
        try {
            String selectedId = null;
            CameraCharacteristics selectedChars = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics chars = manager.getCameraCharacteristics(id);
                Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    selectedId = id;
                    selectedChars = chars;
                    break;
                }
            }
            if (selectedId == null) {
                String[] ids = manager.getCameraIdList();
                if (ids.length == 0) {
                    showCameraError("未检测到可用摄像头");
                    return;
                }
                selectedId = ids[0];
                selectedChars = manager.getCameraCharacteristics(selectedId);
            }

            Integer orient = selectedChars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = (orient != null) ? orient : 90;
            Boolean flashAvail = selectedChars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            hasFlash = (flashAvail != null && flashAvail);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    torchBtn.setVisibility(hasFlash ? View.VISIBLE : View.GONE);
                }
            });

            StreamConfigurationMap map = selectedChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map == null) {
                showCameraError("相机流配置不可用");
                return;
            }
            Size[] previewSizes = map.getOutputSizes(SurfaceTexture.class);
            Size[] yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888);
            previewSize = chooseOptimalSize(previewSizes, 1280, 720);
            Size analysisSize = chooseOptimalSize(yuvSizes, 1280, 720);

            configureTransform(viewWidth, viewHeight);

            synchronized (cameraLock) {
                if (!active || cameraHandler == null) {
                    return;
                }
                if (imageReader != null) {
                    imageReader.close();
                }
                imageReader = ImageReader.newInstance(
                        analysisSize.getWidth(), analysisSize.getHeight(), ImageFormat.YUV_420_888, 2);
                imageReader.setOnImageAvailableListener(imageAvailableListener, cameraHandler);
                manager.openCamera(selectedId, cameraStateCallback, cameraHandler);
            }
        } catch (CameraAccessException | SecurityException e) {
            showCameraError("打开相机失败，请检查相机是否被占用");
        }
    }

    private final CameraDevice.StateCallback cameraStateCallback = new CameraDevice.StateCallback() {
        @Override
        public void onOpened(CameraDevice camera) {
            synchronized (cameraLock) {
                if (!active) {
                    camera.close();
                    return;
                }
                cameraDevice = camera;
                createPreviewSessionLocked();
            }
        }

        @Override
        public void onDisconnected(CameraDevice camera) {
            synchronized (cameraLock) {
                camera.close();
                if (cameraDevice == camera) {
                    cameraDevice = null;
                }
            }
        }

        @Override
        public void onError(CameraDevice camera, int error) {
            synchronized (cameraLock) {
                camera.close();
                if (cameraDevice == camera) {
                    cameraDevice = null;
                }
            }
            showCameraError("相机初始化异常，请稍后重试");
        }
    };

    @SuppressWarnings("deprecation")
    private void createPreviewSessionLocked() {
        if (cameraDevice == null || imageReader == null || !textureView.isAvailable()) {
            return;
        }
        try {
            SurfaceTexture st = textureView.getSurfaceTexture();
            if (st == null) {
                return;
            }
            st.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            Surface previewSurface = new Surface(st);
            Surface analysisSurface = imageReader.getSurface();

            previewRequestBuilder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            previewRequestBuilder.addTarget(previewSurface);
            previewRequestBuilder.addTarget(analysisSurface);
            previewRequestBuilder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            previewRequestBuilder.set(CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            if (hasFlash) {
                previewRequestBuilder.set(CaptureRequest.FLASH_MODE,
                        torchOn ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
            }

            cameraDevice.createCaptureSession(
                    Arrays.asList(previewSurface, analysisSurface),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession session) {
                            synchronized (cameraLock) {
                                if (!active || cameraDevice == null) {
                                    session.close();
                                    return;
                                }
                                captureSession = session;
                                try {
                                    captureSession.setRepeatingRequest(
                                            previewRequestBuilder.build(), null, cameraHandler);
                                } catch (CameraAccessException ignored) {
                                }
                            }
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession session) {
                            showCameraError("无法启动相机预览");
                        }
                    },
                    cameraHandler
            );
        } catch (CameraAccessException e) {
            showCameraError("启动相机预览失败");
        }
    }

    private void toggleTorch() {
        synchronized (cameraLock) {
            if (!hasFlash || captureSession == null || previewRequestBuilder == null) {
                return;
            }
            torchOn = !torchOn;
            try {
                previewRequestBuilder.set(CaptureRequest.FLASH_MODE,
                        torchOn ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
                captureSession.setRepeatingRequest(previewRequestBuilder.build(), null, cameraHandler);
            } catch (CameraAccessException ignored) {
                torchOn = !torchOn;
            }
            final boolean isOn = torchOn;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    torchBtn.setText(isOn ? "关闭照明" : "照明");
                }
            });
        }
    }

    private void closeCamera() {
        synchronized (cameraLock) {
            torchOn = false;
            if (captureSession != null) {
                try {
                    captureSession.close();
                } catch (Exception ignored) {
                }
                captureSession = null;
            }
            if (cameraDevice != null) {
                try {
                    cameraDevice.close();
                } catch (Exception ignored) {
                }
                cameraDevice = null;
            }
            if (imageReader != null) {
                try {
                    imageReader.close();
                } catch (Exception ignored) {
                }
                imageReader = null;
            }
            previewRequestBuilder = null;
        }
    }

    private final ImageReader.OnImageAvailableListener imageAvailableListener =
            new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader reader) {
                    Image image = null;
                    try {
                        image = reader.acquireLatestImage();
                        if (image == null || decoded.get()) {
                            return;
                        }
                        long now = System.currentTimeMillis();
                        if (now - lastDecodeTimeMs < 180L) {
                            return;
                        }
                        lastDecodeTimeMs = now;
                        decodeYuvImage(image);
                    } catch (Exception ignored) {
                    } finally {
                        if (image != null) {
                            image.close();
                        }
                    }
                }
            };

    private void decodeYuvImage(Image image) {
        int width = image.getWidth();
        int height = image.getHeight();
        Image.Plane yPlane = image.getPlanes()[0];
        ByteBuffer buffer = yPlane.getBuffer();
        int rowStride = yPlane.getRowStride();
        int pixelStride = yPlane.getPixelStride();

        int needed = width * height;
        if (yBufferCache == null || yBufferCache.length != needed) {
            yBufferCache = new byte[needed];
        }

        if (pixelStride == 1 && rowStride == width) {
            buffer.rewind();
            buffer.get(yBufferCache, 0, Math.min(needed, buffer.remaining()));
        } else {
            int limit = buffer.limit();
            int offset = 0;
            for (int r = 0; r < height; r++) {
                int rowStart = r * rowStride;
                if (rowStart >= limit) {
                    break;
                }
                if (pixelStride == 1) {
                    int toRead = Math.min(width, limit - rowStart);
                    buffer.position(rowStart);
                    buffer.get(yBufferCache, offset, toRead);
                    offset += width;
                } else {
                    for (int c = 0; c < width; c++) {
                        int idx = rowStart + c * pixelStride;
                        yBufferCache[offset++] = (idx < limit) ? buffer.get(idx) : 0;
                    }
                }
            }
        }

        PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                yBufferCache, width, height, 0, 0, width, height, false);
        String text = tryDecodeSource(source);
        if (text == null) {
            return;
        }

        try {
            // Strictly validate PocketLink v1 pairing long code before accepting.
            PairingConfig.parse(text);
            if (decoded.compareAndSet(false, true)) {
                final String validCode = text.trim();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Intent res = new Intent();
                        res.putExtra(EXTRA_PAIRING_CODE, validCode);
                        setResult(RESULT_OK, res);
                        finish();
                    }
                });
            }
        } catch (IllegalArgumentException e) {
            long now = System.currentTimeMillis();
            if (now - lastInvalidHintMs > 1800L) {
                lastInvalidHintMs = now;
                final String reason = e.getMessage();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        hintView.setText("识别到非随传配对码：" + (reason != null ? reason : "格式不符"));
                    }
                });
            }
        }
    }

    private String tryDecodeSource(PlanarYUVLuminanceSource source) {
        try {
            Result res = qrReader.decode(new BinaryBitmap(new HybridBinarizer(source)), decodeHints);
            if (res != null && res.getText() != null) {
                return res.getText();
            }
        } catch (ReaderException ignored) {
        } finally {
            qrReader.reset();
        }
        try {
            Result res = qrReader.decode(new BinaryBitmap(new GlobalHistogramBinarizer(source)), decodeHints);
            if (res != null && res.getText() != null) {
                return res.getText();
            }
        } catch (ReaderException ignored) {
        } finally {
            qrReader.reset();
        }
        return null;
    }

    private static Size chooseOptimalSize(Size[] choices, int targetW, int targetH) {
        if (choices == null || choices.length == 0) {
            return new Size(targetW, targetH);
        }
        Size best = choices[0];
        long bestScore = Long.MAX_VALUE;
        for (Size s : choices) {
            int w = s.getWidth();
            int h = s.getHeight();
            if (w > 1920 || h > 1920) {
                continue;
            }
            if (w < 640 || h < 480) {
                continue;
            }
            long diff = Math.abs((long) w * h - (long) targetW * targetH);
            if (diff < bestScore) {
                bestScore = diff;
                best = s;
            }
        }
        return best;
    }

    private void configureTransform(final int viewWidth, final int viewHeight) {
        if (previewSize == null || viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (textureView == null || previewSize == null) {
                    return;
                }
                Matrix matrix = new Matrix();
                float previewW = previewSize.getWidth();
                float previewH = previewSize.getHeight();
                // Portrait activity: sensor is usually 90 or 270 degrees rotated relative to screen.
                boolean swapped = (sensorOrientation == 90 || sensorOrientation == 270);
                float displayW = swapped ? previewH : previewW;
                float displayH = swapped ? previewW : previewH;

                float scaleX = viewWidth / displayW;
                float scaleY = viewHeight / displayH;
                float scale = Math.max(scaleX, scaleY); // Center-crop fill

                float sx = (displayW * scale) / viewWidth;
                float sy = (displayH * scale) / viewHeight;
                matrix.setScale(sx, sy, viewWidth / 2f, viewHeight / 2f);
                textureView.setTransform(matrix);
            }
        });
    }

    private void showCameraError(final String msg) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                hintView.setText(msg);
            }
        });
    }

    /**
     * Custom translucent viewfinder overlay with teal-blue corner brackets and subtle scan line.
     */
    private static final class ScannerOverlayView extends View {
        private final Paint maskPaint = new Paint();
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float scanFraction = 0f;

        ScannerOverlayView(Context context) {
            super(context);
            maskPaint.setColor(0x99081216);

            borderPaint.setColor(0x55FFFFFF);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(UiKit.dpf(context, 1));

            cornerPaint.setColor(0xFF4CC3D9);
            cornerPaint.setStyle(Paint.Style.STROKE);
            cornerPaint.setStrokeWidth(UiKit.dpf(context, 4));
            cornerPaint.setStrokeCap(Paint.Cap.ROUND);

            linePaint.setColor(0xCC4CC3D9);
            linePaint.setStrokeWidth(UiKit.dpf(context, 2));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            float boxSize = Math.min(w * 0.68f, h * 0.42f);
            float left = (w - boxSize) / 2f;
            float top = (h - boxSize) / 2f - UiKit.dpf(getContext(), 20);
            float right = left + boxSize;
            float bottom = top + boxSize;

            // Dimmed exterior
            canvas.drawRect(0, 0, w, top, maskPaint);
            canvas.drawRect(0, bottom, w, h, maskPaint);
            canvas.drawRect(0, top, left, bottom, maskPaint);
            canvas.drawRect(right, top, w, bottom, maskPaint);

            // Subtle inner frame
            canvas.drawRect(left, top, right, bottom, borderPaint);

            // Four corner accents
            float corner = UiKit.dpf(getContext(), 22);
            canvas.drawLine(left, top, left + corner, top, cornerPaint);
            canvas.drawLine(left, top, left, top + corner, cornerPaint);

            canvas.drawLine(right, top, right - corner, top, cornerPaint);
            canvas.drawLine(right, top, right, top + corner, cornerPaint);

            canvas.drawLine(left, bottom, left + corner, bottom, cornerPaint);
            canvas.drawLine(left, bottom, left, bottom - corner, cornerPaint);

            canvas.drawLine(right, bottom, right - corner, bottom, cornerPaint);
            canvas.drawLine(right, bottom, right, bottom - corner, cornerPaint);

            // Animated horizontal scan line
            float lineY = top + UiKit.dpf(getContext(), 12)
                    + (boxSize - UiKit.dpf(getContext(), 24)) * scanFraction;
            canvas.drawLine(left + UiKit.dpf(getContext(), 14), lineY,
                    right - UiKit.dpf(getContext(), 14), lineY, linePaint);

            scanFraction += 0.012f;
            if (scanFraction > 1f) {
                scanFraction = 0f;
            }
            postInvalidateDelayed(24);
        }
    }
}
