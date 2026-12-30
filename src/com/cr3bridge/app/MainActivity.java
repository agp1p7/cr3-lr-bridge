package com.cr3bridge.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Main tablet UI for ultra-fast Canon .CR3 culling over USB-C card readers (SAF),
 * offline AI Smart Culling (face/eye/sharpness/burst), and direct batch export into Adobe Lightroom Mobile.
 */
public class MainActivity extends Activity {

    private static final int REQ_OPEN_TREE = 1001;

    private enum FilterMode {
        ALL, SELECTED, STAR_1, STAR_3, STAR_5, UNSENT, SMART_PICK, SMART_FLAG, REJECTED
    }

    private RatingStore store;
    private DiskThumbCache diskThumbCache;
    private LruCache<String, Bitmap> thumbCache;
    private LruCache<String, Bitmap> loupeCache;
    private ExecutorService thumbExecutor;
    private ExecutorService fullResExecutor;
    private ExecutorService preloadExecutor;
    private ExecutorService metaExecutor;
    private ExecutorService diskWriteExecutor;
    private int lastLoupeStepDir = 1;
    private final Set<String> thumbInFlight = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private final List<Cr3Item> rawScannedItems = new ArrayList<>();
    private final Map<Cr3Item, String> itemParentKeys = new HashMap<>();
    private final List<Cr3Item> allItems = new ArrayList<>();
    private final List<Cr3Item> filteredItems = new ArrayList<>();
    private final Map<Integer, List<Cr3Item>> burstGroupsById = new HashMap<>();
    private final Set<Integer> expandedBurstGroups = new HashSet<>();
    private FilterMode filterMode = FilterMode.ALL;
    private RatingStore.SortField sortField = RatingStore.SortField.NAME;
    private boolean sortAscending = true;
    private boolean autoAdvance = false;
    private boolean showHistogram = false;
    private boolean zebraEnabled = false;
    private int peakingLevel = 0; // 0=off, 1=standard, 2=high sensitivity
    private boolean fullRes1to1Enabled = false;
    private boolean bwPreviewEnabled = false;
    private boolean showFaceBoxes = false;
    private boolean showFilmstrip = true;
    private boolean hideRejected = false;
    private boolean burstStacking = false;
    private boolean pairRawJpg = true;
    private boolean isShiftDown = false;
    private int lastSelectedGridIndex = -1;
    private int loupeFaceCycleIndex = -1;
    private int facetFormat = 0; // 0=all, 1=RAW only, 2=JPG/HIF only
    private int facetSent = 0;   // 0=all, 1=unsent only, 2=sent only
    private String facetCamera = "";
    private String facetLens = "";
    private ColorMatrixColorFilter bwColorFilter;
    private RatingStore.MouseSideAction mouseSideAction = RatingStore.MouseSideAction.PREV_NEXT;

    // Active send queue
    private final List<Cr3Item> activeQueue = new ArrayList<>();
    private int queueSentCount = 0;
    private int queueBatchSize = 10;
    private RatingStore.TransferMode queueTransferMode = RatingStore.TransferMode.ZERO_COPY;
    private RatingStore.DispatchMode queueDispatchMode = RatingStore.DispatchMode.LR_DIRECT;

    // Views - Main Workspace
    private View rootContainer;
    private View mainWorkspace;
    private TextView tvFolderInfo;
    private TextView btnSmartCull;
    private TextView btnShortcutsHelp;
    private TextView btnSortOrder;
    private TextView btnSelectFiltered;
    private TextView btnClearSelection;
    private TextView btnOpenFolder;
    private TextView btnSendLr;
    private TextView chipAll, chipSelected, chipStar1, chipStar3, chipStar5, chipUnsent, chipSmartPick, chipSmartFlag, chipRejected;
    private TextView chipHideRejected, chipFacetFilter, chipBurstStack, chipPairRawJpg;
    private TextView tvStatsSummary;
    private GridView gridPhotos;
    private View emptyState;
    private View scanningOverlay;
    private TextView tvScanningStatus;
    private View queueBar;
    private TextView tvQueueStatus;
    private TextView btnQueueNext;
    private TextView btnQueueCancel;

    // Views - Loupe Overlay
    private View loupeOverlay;
    private View loupeTopHud;
    private View loupeBottomHud;
    private LinearLayout loupeBottomControls;
    private View loupeActionRow;
    private ZoomableImageView loupeImage;
    private TextView btnLoupeBack;
    private TextView tvLoupeTitle;
    private TextView tvLoupeSubtitle;
    private TextView tvLoupeResBadge;
    private TextView btnLoupeZoomReset;
    private TextView btnLoupeReject;
    private TextView btnLoupeSelect;
    private TextView btnLoupePrev;
    private TextView btnLoupeNext;
    private TextView tvLoupeExif;
    private TextView tvLoupeSmartInfo;
    private TextView[] ratingButtons;
    private TextView btnLoupeExportJpg;
    private TextView btnLoupeSendLr;
    private TextView btnLoupeCompare;
    private TextView btnLoupeHistogram;
    private TextView btnLoupeZebra;
    private TextView btnLoupePeaking;
    private TextView btnLoupeFullRes;
    private TextView btnLoupeFaces;
    private TextView btnLoupeRotate;
    private TextView btnLoupeBw;
    private TextView btnLoupeFilmstrip;
    private TextView btnLoupeAutoAdv;
    private HistogramView loupeHistogram;
    private HorizontalScrollView loupeFilmstripScroll;
    private LinearLayout loupeFilmstripContainer;

    // Views - A/B Compare Overlay
    private View compareOverlay;
    private LinearLayout compareSplitContainer;
    private View comparePaneA;
    private View comparePaneB;
    private View compareDivider;
    private TextView btnCompareClose;
    private TextView btnCompareSyncToggle;
    private TextView btnCompareZoom;
    private TextView btnCompareResetZoom;
    private ZoomableImageView compareImageA;
    private ZoomableImageView compareImageB;
    private TextView tvCompareTitleA;
    private TextView tvCompareTitleB;
    private TextView btnComparePrevA;
    private TextView btnCompareNextA;
    private TextView btnCompareSelectA;
    private TextView btnComparePrevB;
    private TextView btnCompareNextB;
    private TextView btnCompareSelectB;
    private TextView tvCompareInfoA;
    private TextView tvCompareInfoB;
    private TextView btnCompareStarA;
    private TextView btnCompareStarB;

    private GridAdapter gridAdapter;
    private int gridCols = 4;
    private int gridColWidthPx = 280;
    private int gridCardInnerPadPx = 24;
    private int focusedGridIndex = -1;
    private int currentLoupeIndex = -1;
    private int compareIndexA = -1;
    private int compareIndexB = -1;
    private boolean compareActiveIsA = true;
    private boolean compareSyncZoom = true;
    private boolean hudVisible = true;
    private Bitmap currentLoupeBitmap = null;
    private Bitmap current1to1Bitmap = null;
    private Bitmap currentRotatedBitmap = null;
    private Bitmap currentOverlayBitmap = null;
    private final AtomicInteger loupeLoadSeq = new AtomicInteger(0);
    private final AtomicInteger scanSeq = new AtomicInteger(0);
    private final AtomicInteger compareSeqA = new AtomicInteger(0);
    private final AtomicInteger compareSeqB = new AtomicInteger(0);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        applyImmersiveFullscreen();

        store = new RatingStore(this);
        diskThumbCache = new DiskThumbCache(this);
        sortAscending = store.isSortAscending();
        sortField = store.getSortField();
        autoAdvance = store.isAutoAdvance();
        showHistogram = store.isShowHistogram();
        showFaceBoxes = store.isShowFaceBoxes();
        showFilmstrip = store.isShowFilmstrip();
        hideRejected = store.isHideRejected();
        burstStacking = store.isBurstStacking();
        pairRawJpg = store.isPairRawJpg();
        mouseSideAction = store.getMouseSideAction();

        ColorMatrix bwMatrix = new ColorMatrix();
        bwMatrix.setSaturation(0f);
        bwColorFilter = new ColorMatrixColorFilter(bwMatrix);

        long maxMemKb = Runtime.getRuntime().maxMemory() / 1024L;
        int thumbCacheKb = (int) Math.min(192 * 1024L, maxMemKb / 5L);
        thumbCache = new LruCache<String, Bitmap>(thumbCacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
        int loupeCacheKb = (int) Math.min(256 * 1024L, maxMemKb / 4L);
        loupeCache = new LruCache<String, Bitmap>(loupeCacheKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };

        int thumbWorkers = Math.max(4, Math.min(8, Runtime.getRuntime().availableProcessors()));
        thumbExecutor = Executors.newFixedThreadPool(thumbWorkers);
        fullResExecutor = Executors.newSingleThreadExecutor();
        preloadExecutor = Executors.newFixedThreadPool(2);
        metaExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ExifPrefetch");
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        diskWriteExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "DiskThumbWriter");
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });

        bindViews();
        applyDisplayCutoutInsets();
        configureGridColumns();
        setupListeners();
        updateSortButtonText();
        updateLoupeToolButtons();
        updateFilterAndCounters();

        // Try restoring last SAF folder automatically
        String lastUri = store.getLastTreeUri();
        if (lastUri != null && !lastUri.isEmpty()) {
            try {
                Uri treeUri = Uri.parse(lastUri);
                String label = store.getLastTreeLabel();
                scanSafFolder(treeUri, label != null ? label : "上次開啟的資料夾", true);
            } catch (Exception ignored) {
                showEmptyState(true);
            }
        } else {
            showEmptyState(true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveFullscreen();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveFullscreen();
        } else {
            isShiftDown = false;
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        isShiftDown = false;
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveFullscreen() {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getWindow().setDecorFitsSystemWindows(false);
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        configureGridColumns();
        if (gridAdapter != null) {
            gridAdapter.notifyDataSetChanged();
        }
        applyImmersiveFullscreen();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releaseOverlayBitmap();
        releaseRotatedBitmap();
        release1to1Bitmap();
        if (thumbExecutor != null) thumbExecutor.shutdownNow();
        if (fullResExecutor != null) fullResExecutor.shutdownNow();
        if (preloadExecutor != null) preloadExecutor.shutdownNow();
        if (metaExecutor != null) metaExecutor.shutdownNow();
        if (diskWriteExecutor != null) diskWriteExecutor.shutdownNow();
    }

    private void bindViews() {
        rootContainer = findViewById(R.id.rootContainer);
        mainWorkspace = findViewById(R.id.mainWorkspace);
        tvFolderInfo = findViewById(R.id.tvFolderInfo);
        btnSmartCull = findViewById(R.id.btnSmartCull);
        btnShortcutsHelp = findViewById(R.id.btnShortcutsHelp);
        btnSortOrder = findViewById(R.id.btnSortOrder);
        btnSelectFiltered = findViewById(R.id.btnSelectFiltered);
        btnClearSelection = findViewById(R.id.btnClearSelection);
        btnOpenFolder = findViewById(R.id.btnOpenFolder);
        btnSendLr = findViewById(R.id.btnSendLr);

        chipAll = findViewById(R.id.chipAll);
        chipSelected = findViewById(R.id.chipSelected);
        chipStar1 = findViewById(R.id.chipStar1);
        chipStar3 = findViewById(R.id.chipStar3);
        chipStar5 = findViewById(R.id.chipStar5);
        chipUnsent = findViewById(R.id.chipUnsent);
        chipSmartPick = findViewById(R.id.chipSmartPick);
        chipSmartFlag = findViewById(R.id.chipSmartFlag);
        chipRejected = findViewById(R.id.chipRejected);
        chipHideRejected = findViewById(R.id.chipHideRejected);
        chipFacetFilter = findViewById(R.id.chipFacetFilter);
        chipBurstStack = findViewById(R.id.chipBurstStack);
        chipPairRawJpg = findViewById(R.id.chipPairRawJpg);
        tvStatsSummary = findViewById(R.id.tvStatsSummary);

        gridPhotos = findViewById(R.id.gridPhotos);
        emptyState = findViewById(R.id.emptyState);
        scanningOverlay = findViewById(R.id.scanningOverlay);
        tvScanningStatus = findViewById(R.id.tvScanningStatus);

        queueBar = findViewById(R.id.queueBar);
        tvQueueStatus = findViewById(R.id.tvQueueStatus);
        btnQueueNext = findViewById(R.id.btnQueueNext);
        btnQueueCancel = findViewById(R.id.btnQueueCancel);

        loupeOverlay = findViewById(R.id.loupeOverlay);
        loupeTopHud = findViewById(R.id.loupeTopHud);
        loupeBottomHud = findViewById(R.id.loupeBottomHud);
        loupeBottomControls = findViewById(R.id.loupeBottomControls);
        loupeActionRow = findViewById(R.id.loupeActionRow);
        loupeImage = findViewById(R.id.loupeImage);
        btnLoupeBack = findViewById(R.id.btnLoupeBack);
        tvLoupeTitle = findViewById(R.id.tvLoupeTitle);
        tvLoupeSubtitle = findViewById(R.id.tvLoupeSubtitle);
        tvLoupeResBadge = findViewById(R.id.tvLoupeResBadge);
        btnLoupeZoomReset = findViewById(R.id.btnLoupeZoomReset);
        btnLoupeReject = findViewById(R.id.btnLoupeReject);
        btnLoupeSelect = findViewById(R.id.btnLoupeSelect);
        btnLoupePrev = findViewById(R.id.btnLoupePrev);
        btnLoupeNext = findViewById(R.id.btnLoupeNext);
        tvLoupeExif = findViewById(R.id.tvLoupeExif);
        tvLoupeSmartInfo = findViewById(R.id.tvLoupeSmartInfo);
        btnLoupeExportJpg = findViewById(R.id.btnLoupeExportJpg);
        btnLoupeSendLr = findViewById(R.id.btnLoupeSendLr);
        btnLoupeCompare = findViewById(R.id.btnLoupeCompare);
        btnLoupeHistogram = findViewById(R.id.btnLoupeHistogram);
        btnLoupeZebra = findViewById(R.id.btnLoupeZebra);
        btnLoupePeaking = findViewById(R.id.btnLoupePeaking);
        btnLoupeFullRes = findViewById(R.id.btnLoupeFullRes);
        btnLoupeFaces = findViewById(R.id.btnLoupeFaces);
        btnLoupeRotate = findViewById(R.id.btnLoupeRotate);
        btnLoupeBw = findViewById(R.id.btnLoupeBw);
        btnLoupeFilmstrip = findViewById(R.id.btnLoupeFilmstrip);
        btnLoupeAutoAdv = findViewById(R.id.btnLoupeAutoAdv);
        loupeHistogram = findViewById(R.id.loupeHistogram);
        loupeFilmstripScroll = findViewById(R.id.loupeFilmstripScroll);
        loupeFilmstripContainer = findViewById(R.id.loupeFilmstripContainer);

        compareOverlay = findViewById(R.id.compareOverlay);
        compareSplitContainer = findViewById(R.id.compareSplitContainer);
        comparePaneA = findViewById(R.id.comparePaneA);
        comparePaneB = findViewById(R.id.comparePaneB);
        compareDivider = findViewById(R.id.compareDivider);
        btnCompareClose = findViewById(R.id.btnCompareClose);
        btnCompareSyncToggle = findViewById(R.id.btnCompareSyncToggle);
        btnCompareZoom = findViewById(R.id.btnCompareZoom);
        btnCompareResetZoom = findViewById(R.id.btnCompareResetZoom);
        compareImageA = findViewById(R.id.compareImageA);
        compareImageB = findViewById(R.id.compareImageB);
        tvCompareTitleA = findViewById(R.id.tvCompareTitleA);
        tvCompareTitleB = findViewById(R.id.tvCompareTitleB);
        btnComparePrevA = findViewById(R.id.btnComparePrevA);
        btnCompareNextA = findViewById(R.id.btnCompareNextA);
        btnCompareSelectA = findViewById(R.id.btnCompareSelectA);
        btnComparePrevB = findViewById(R.id.btnComparePrevB);
        btnCompareNextB = findViewById(R.id.btnCompareNextB);
        btnCompareSelectB = findViewById(R.id.btnCompareSelectB);
        tvCompareInfoA = findViewById(R.id.tvCompareInfoA);
        tvCompareInfoB = findViewById(R.id.tvCompareInfoB);
        btnCompareStarA = findViewById(R.id.btnCompareStarA);
        btnCompareStarB = findViewById(R.id.btnCompareStarB);

        ratingButtons = new TextView[]{
                findViewById(R.id.btnRate0),
                findViewById(R.id.btnRate1),
                findViewById(R.id.btnRate2),
                findViewById(R.id.btnRate3),
                findViewById(R.id.btnRate4),
                findViewById(R.id.btnRate5)
        };

        gridAdapter = new GridAdapter();
        gridPhotos.setAdapter(gridAdapter);
    }

    private void applyDisplayCutoutInsets() {
        if (rootContainer == null) return;
        final float d = getResources().getDisplayMetrics().density;
        rootContainer.setOnApplyWindowInsetsListener((v, insets) -> {
            int safeTop = 0, safeBottom = 0, safeLeft = 0, safeRight = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
                safeTop = cut.top;
                safeBottom = cut.bottom;
                safeLeft = cut.left;
                safeRight = cut.right;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    safeTop = cutout.getSafeInsetTop();
                    safeBottom = cutout.getSafeInsetBottom();
                    safeLeft = cutout.getSafeInsetLeft();
                    safeRight = cutout.getSafeInsetRight();
                }
            }
            if (mainWorkspace != null) {
                mainWorkspace.setPadding(safeLeft, safeTop, safeRight, safeBottom);
            }
            if (loupeTopHud != null) {
                loupeTopHud.setPadding(
                        Math.round(12 * d) + safeLeft,
                        Math.round(10 * d) + safeTop,
                        Math.round(12 * d) + safeRight,
                        Math.round(8 * d));
            }
            if (loupeBottomHud != null) {
                loupeBottomHud.setPadding(
                        Math.round(12 * d) + safeLeft,
                        Math.round(8 * d),
                        Math.round(12 * d) + safeRight,
                        Math.round(10 * d) + safeBottom);
            }
            if (compareOverlay != null) {
                compareOverlay.setPadding(safeLeft, safeTop, safeRight, safeBottom);
            }
            return insets;
        });
        rootContainer.requestApplyInsets();
    }

    private void configureGridColumns() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float d = dm.density;
        float dpWidth = dm.widthPixels / d;
        boolean compactPhone = dpWidth < 600f;

        int padDp;
        int spaceDp;
        if (dpWidth < 520f) {
            gridCols = 2;
            padDp = 10;
            spaceDp = 8;
        } else if (dpWidth < 720f) {
            gridCols = 3;
            padDp = 12;
            spaceDp = 10;
        } else {
            gridCols = Math.max(4, Math.min(6, Math.round(dpWidth / 195f)));
            padDp = 16;
            spaceDp = 12;
        }

        int padPx = Math.round(padDp * d);
        int spacePx = Math.round(spaceDp * d);
        gridPhotos.setNumColumns(gridCols);
        gridPhotos.setPadding(padPx, padPx, padPx, padPx);
        gridPhotos.setHorizontalSpacing(spacePx);
        gridPhotos.setVerticalSpacing(spacePx);
        gridColWidthPx = Math.max(140, (dm.widthPixels - 2 * padPx - (gridCols - 1) * spacePx) / gridCols);
        gridCardInnerPadPx = Math.round(12f * d);

        if (loupeBottomControls != null && loupeActionRow != null) {
            loupeBottomControls.setOrientation(compactPhone ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams actLp = (LinearLayout.LayoutParams) loupeActionRow.getLayoutParams();
            if (actLp != null) {
                if (compactPhone) {
                    actLp.setMarginStart(0);
                    actLp.topMargin = Math.round(8 * d);
                } else {
                    actLp.setMarginStart(Math.round(14 * d));
                    actLp.topMargin = 0;
                }
                loupeActionRow.setLayoutParams(actLp);
            }
        }

        if (compareSplitContainer != null && comparePaneA != null && comparePaneB != null && compareDivider != null) {
            compareSplitContainer.setOrientation(compactPhone ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lpA = (LinearLayout.LayoutParams) comparePaneA.getLayoutParams();
            LinearLayout.LayoutParams lpB = (LinearLayout.LayoutParams) comparePaneB.getLayoutParams();
            LinearLayout.LayoutParams lpDiv = (LinearLayout.LayoutParams) compareDivider.getLayoutParams();
            if (compactPhone) {
                lpA.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpA.height = 0;
                lpA.weight = 1f;
                lpB.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpB.height = 0;
                lpB.weight = 1f;
                lpDiv.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpDiv.height = Math.round(2 * d);
            } else {
                lpA.width = 0;
                lpA.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lpA.weight = 1f;
                lpB.width = 0;
                lpB.height = ViewGroup.LayoutParams.MATCH_PARENT;
                lpB.weight = 1f;
                lpDiv.width = Math.round(2 * d);
                lpDiv.height = ViewGroup.LayoutParams.MATCH_PARENT;
            }
            comparePaneA.setLayoutParams(lpA);
            comparePaneB.setLayoutParams(lpB);
            compareDivider.setLayoutParams(lpDiv);
        }

        if (loupeHistogram != null) {
            FrameLayout.LayoutParams hlp = (FrameLayout.LayoutParams) loupeHistogram.getLayoutParams();
            if (hlp != null) {
                hlp.width = Math.round((compactPhone ? 176 : 220) * d);
                hlp.height = Math.round((compactPhone ? 78 : 96) * d);
                hlp.topMargin = Math.round((compactPhone ? 96 : 100) * d);
                loupeHistogram.setLayoutParams(hlp);
            }
        }
    }

    private void setupListeners() {
        View.OnClickListener openFolderClick = v -> launchSafFolderPicker();
        btnOpenFolder.setOnClickListener(openFolderClick);
        findViewById(R.id.btnEmptyOpen).setOnClickListener(openFolderClick);

        btnSmartCull.setOnClickListener(v -> openSmartCullDialog());
        btnShortcutsHelp.setOnClickListener(v -> showShortcutsDialog());

        btnSortOrder.setOnClickListener(v -> showSortPickerDialog());

        btnSelectFiltered.setOnClickListener(v -> selectAllFiltered());
        btnClearSelection.setOnClickListener(v -> clearAllSelection());

        btnSendLr.setOnClickListener(v -> openSendDialog());
        btnLoupeSendLr.setOnClickListener(v -> openSendDialog());
        btnLoupeExportJpg.setOnClickListener(v -> {
            Cr3Item item = getCurrentLoupeItem();
            if (item != null) {
                List<Cr3Item> one = new ArrayList<>(1);
                one.add(item);
                runJpgExport(one);
            }
        });

        btnLoupeCompare.setOnClickListener(v -> openCompareMode());
        btnLoupeHistogram.setOnClickListener(v -> {
            showHistogram = !showHistogram;
            store.setShowHistogram(showHistogram);
            updateLoupeToolButtons();
            if (showHistogram && currentLoupeBitmap != null) {
                loupeHistogram.setBitmap(currentLoupeBitmap);
            }
        });
        btnLoupeZebra.setOnClickListener(v -> {
            zebraEnabled = !zebraEnabled;
            if (zebraEnabled) peakingLevel = 0;
            updateLoupeToolButtons();
            applyLoupeDisplayBitmap(loupeLoadSeq.get());
        });
        btnLoupePeaking.setOnClickListener(v -> cycleFocusPeaking());
        btnLoupeFullRes.setOnClickListener(v -> toggleFullRes1to1());
        btnLoupeFaces.setOnClickListener(v -> {
            showFaceBoxes = !showFaceBoxes;
            store.setShowFaceBoxes(showFaceBoxes);
            updateLoupeToolButtons();
            updateLoupeFaceOverlay();
            if (showFaceBoxes && isLoupeOpen()) {
                Cr3Item cur = getCurrentLoupeItem();
                if (cur != null && (cur.smartAnalysis == null
                        || cur.smartAnalysis.primaryFaces == null
                        || cur.smartAnalysis.primaryFaces.isEmpty())) {
                    detectFacesForCurrentLoupeAsync(false);
                }
            }
        });
        btnLoupeRotate.setOnClickListener(v -> rotateCurrentLoupeItem(90));
        btnLoupeBw.setOnClickListener(v -> {
            bwPreviewEnabled = !bwPreviewEnabled;
            loupeImage.setColorFilter(bwPreviewEnabled ? bwColorFilter : null);
            updateLoupeToolButtons();
        });
        btnLoupeFilmstrip.setOnClickListener(v -> {
            showFilmstrip = !showFilmstrip;
            store.setShowFilmstrip(showFilmstrip);
            updateLoupeToolButtons();
            if (showFilmstrip && isLoupeOpen()) {
                refreshLoupeFilmstrip();
            }
        });
        btnLoupeAutoAdv.setOnClickListener(v -> {
            autoAdvance = !autoAdvance;
            store.setAutoAdvance(autoAdvance);
            updateLoupeToolButtons();
            Toast.makeText(this, autoAdvance ? "已開啟：評分/選取後自動跳下一張" : "已關閉自動跳下一張", Toast.LENGTH_SHORT).show();
        });

        chipAll.setOnClickListener(v -> setFilterMode(FilterMode.ALL));
        chipSelected.setOnClickListener(v -> setFilterMode(FilterMode.SELECTED));
        chipStar1.setOnClickListener(v -> setFilterMode(FilterMode.STAR_1));
        chipStar3.setOnClickListener(v -> setFilterMode(FilterMode.STAR_3));
        chipStar5.setOnClickListener(v -> setFilterMode(FilterMode.STAR_5));
        chipUnsent.setOnClickListener(v -> setFilterMode(FilterMode.UNSENT));
        chipSmartPick.setOnClickListener(v -> setFilterMode(FilterMode.SMART_PICK));
        chipSmartFlag.setOnClickListener(v -> setFilterMode(FilterMode.SMART_FLAG));
        chipRejected.setOnClickListener(v -> setFilterMode(FilterMode.REJECTED));
        chipHideRejected.setOnClickListener(v -> {
            hideRejected = !hideRejected;
            store.setHideRejected(hideRejected);
            applyFilter();
        });
        chipFacetFilter.setOnClickListener(v -> showFacetFilterDialog());
        chipBurstStack.setOnClickListener(v -> toggleBurstStacking());
        chipPairRawJpg.setOnClickListener(v -> togglePairRawJpg());

        gridPhotos.setOnItemClickListener((parent, view, position, id) -> {
            focusedGridIndex = position;
            if (isShiftDown && lastSelectedGridIndex >= 0) {
                selectGridRange(lastSelectedGridIndex, position);
                return;
            }
            openLoupe(position);
        });

        // Loupe Listeners
        btnLoupeBack.setOnClickListener(v -> closeLoupe());
        btnLoupePrev.setOnClickListener(v -> stepLoupe(-1));
        btnLoupeNext.setOnClickListener(v -> stepLoupe(1));
        btnLoupeZoomReset.setOnClickListener(v -> {
            loupeFaceCycleIndex = -1;
            loupeImage.resetZoom();
            updateLoupeFaceOverlay();
        });

        btnLoupeReject.setOnClickListener(v -> toggleCurrentLoupeReject(false));
        btnLoupeSelect.setOnClickListener(v -> toggleCurrentLoupeSelection(false));

        for (int i = 0; i <= 5; i++) {
            final int starValue = i;
            ratingButtons[i].setOnClickListener(v -> setLoupeItemRating(starValue));
        }

        loupeImage.setOnInteractionListener(new ZoomableImageView.OnInteractionListener() {
            @Override
            public void onSwipeNext() {
                stepLoupe(1);
            }

            @Override
            public void onSwipePrev() {
                stepLoupe(-1);
            }

            @Override
            public void onSingleTap() {
                toggleLoupeHud();
            }

            @Override
            public void onZoomChanged(float scale) {
                btnLoupeZoomReset.setText(String.format(Locale.US, "%.1fx", scale));
            }

            @Override
            public void onRightClick() {
                toggleCurrentLoupeSelection(true);
            }

            @Override
            public void onMiddleClick() {
                toggleLoupeSmartZoom();
            }

            @Override
            public void onSideBack() {
                handleMouseSideButton(false);
            }

            @Override
            public void onSideForward() {
                handleMouseSideButton(true);
            }
        });

        // Compare Overlay Listeners
        btnCompareClose.setOnClickListener(v -> closeCompareMode());
        btnCompareSyncToggle.setOnClickListener(v -> {
            compareSyncZoom = !compareSyncZoom;
            updateCompareSyncUi();
        });
        btnCompareZoom.setOnClickListener(v -> {
            float cx = compareImageA.getWidth() * 0.5f;
            float cy = compareImageA.getHeight() * 0.5f;
            if (compareImageA.getRelativeZoom() < 1.8f) {
                toggleCompareSmartZoom(true);
                if (!compareSyncZoom) toggleCompareSmartZoom(false);
            } else {
                compareImageA.zoomBy(1.4f, cx, cy);
                if (!compareSyncZoom) {
                    compareImageB.zoomBy(1.4f, compareImageB.getWidth() * 0.5f, compareImageB.getHeight() * 0.5f);
                }
            }
        });
        btnCompareResetZoom.setOnClickListener(v -> {
            compareImageA.resetZoom();
            if (!compareSyncZoom) compareImageB.resetZoom();
        });
        btnComparePrevA.setOnClickListener(v -> { compareActiveIsA = true; stepComparePane(true, -1); });
        btnCompareNextA.setOnClickListener(v -> { compareActiveIsA = true; stepComparePane(true, 1); });
        btnCompareSelectA.setOnClickListener(v -> { compareActiveIsA = true; toggleCompareSelection(true); });
        btnComparePrevB.setOnClickListener(v -> { compareActiveIsA = false; stepComparePane(false, -1); });
        btnCompareNextB.setOnClickListener(v -> { compareActiveIsA = false; stepComparePane(false, 1); });
        btnCompareSelectB.setOnClickListener(v -> { compareActiveIsA = false; toggleCompareSelection(false); });
        btnCompareStarA.setOnClickListener(v -> { compareActiveIsA = true; cycleCompareRating(true); });
        btnCompareStarB.setOnClickListener(v -> { compareActiveIsA = false; cycleCompareRating(false); });

        compareImageA.setOnTransformSyncListener((rel, nx, ny) -> {
            if (compareSyncZoom && isCompareOpen()) {
                compareImageB.applyExternalTransform(rel, nx, ny);
            }
        });
        compareImageB.setOnTransformSyncListener((rel, nx, ny) -> {
            if (compareSyncZoom && isCompareOpen()) {
                compareImageA.applyExternalTransform(rel, nx, ny);
            }
        });

        compareImageA.setOnInteractionListener(new SimpleCompareInteraction(true));
        compareImageB.setOnInteractionListener(new SimpleCompareInteraction(false));

        btnQueueNext.setOnClickListener(v -> dispatchNextQueueBatch());
        btnQueueCancel.setOnClickListener(v -> clearQueue());
    }

    private void selectAllFiltered() {
        if (filteredItems.isEmpty()) return;
        List<Cr3Item> changed = new ArrayList<>();
        for (Cr3Item item : filteredItems) {
            if (!item.selected) {
                item.selected = true;
                item.rejected = false;
                changed.add(item);
            }
        }
        store.saveSelectedBatch(changed);
        updateFilterAndCounters();
        gridAdapter.notifyDataSetChanged();
    }

    private void clearAllSelection() {
        List<Cr3Item> changed = new ArrayList<>();
        for (Cr3Item item : allItems) {
            if (item.selected) {
                item.selected = false;
                changed.add(item);
            }
        }
        store.saveSelectedBatch(changed);
        updateFilterAndCounters();
        gridAdapter.notifyDataSetChanged();
        if (isLoupeOpen()) refreshLoupeHud();
        if (isCompareOpen()) refreshCompareHeaders();
    }

    private void toggleCurrentLoupeSelection(boolean showToast) {
        Cr3Item item = getCurrentLoupeItem();
        if (item == null) return;
        item.selected = !item.selected;
        if (item.selected) item.rejected = false;
        store.saveSelected(item);
        refreshLoupeHud();
        updateFilterAndCounters();
        gridAdapter.notifyDataSetChanged();
        if (showFilmstrip && isLoupeOpen()) refreshLoupeFilmstrip();
        if (showToast) {
            Toast.makeText(this,
                    item.selected ? "已選入 LR：" + item.displayName : "已取消選取",
                    Toast.LENGTH_SHORT).show();
        }
        if (autoAdvance && item.selected && currentLoupeIndex + 1 < filteredItems.size()) {
            stepLoupe(1);
        }
    }

    private void toggleCurrentLoupeReject(boolean showToast) {
        Cr3Item item = getCurrentLoupeItem();
        if (item == null) return;
        item.rejected = !item.rejected;
        if (item.rejected) item.selected = false;
        store.saveRejected(item);
        refreshLoupeHud();
        updateFilterAndCounters();
        if (!updateVisibleGridItem(currentLoupeIndex)) gridAdapter.notifyDataSetChanged();
        if (showFilmstrip && isLoupeOpen()) refreshLoupeFilmstrip();
        if (showToast) {
            Toast.makeText(this,
                    item.rejected ? "已標記淘汰：" + item.displayName : "已取消淘汰標記",
                    Toast.LENGTH_SHORT).show();
        }
        if (autoAdvance && item.rejected && currentLoupeIndex + 1 < filteredItems.size()) {
            stepLoupe(1);
        }
    }

    private void toggleItemRejected(Cr3Item item, int idx) {
        if (item == null) return;
        item.rejected = !item.rejected;
        if (item.rejected) item.selected = false;
        store.saveRejected(item);
        updateFilterAndCounters();
        if (idx >= 0 && !updateVisibleGridItem(idx)) {
            gridAdapter.notifyDataSetChanged();
        }
        if (isLoupeOpen()) refreshLoupeHud();
        if (isCompareOpen()) refreshCompareHeaders();
    }

    private void rotateCurrentLoupeItem(int deltaDeg) {
        Cr3Item item = getCurrentLoupeItem();
        if (item == null) return;
        item.userRotationDeg = ((item.userRotationDeg + deltaDeg) % 360 + 360) % 360;
        store.saveUserRotation(item);
        loupeFaceCycleIndex = -1;
        if (item.smartAnalysis != null && item.smartAnalysis.primaryFaces != null) {
            item.smartAnalysis.primaryFaces.clear();
            item.smartAnalysis.primaryFaceCenterX = -1f;
            item.smartAnalysis.primaryFaceCenterY = -1f;
        }
        applyLoupeDisplayBitmap(loupeLoadSeq.get());
        if (!updateVisibleGridItem(currentLoupeIndex)) gridAdapter.notifyDataSetChanged();
        if (showFilmstrip && isLoupeOpen()) refreshLoupeFilmstrip();
        Toast.makeText(this,
                item.userRotationDeg == 0 ? "已恢復原始方向" : ("已旋轉至 " + item.userRotationDeg + "°"),
                Toast.LENGTH_SHORT).show();
    }

    private Bitmap getRotatedThumb(Bitmap src, String uriKey, int rotDeg) {
        if (src == null || src.isRecycled() || rotDeg % 360 == 0) return src;
        int normDeg = ((rotDeg % 360) + 360) % 360;
        String rotKey = uriKey + "|r" + normDeg;
        Bitmap cached = thumbCache.get(rotKey);
        if (cached != null && !cached.isRecycled()) return cached;
        Matrix m = new Matrix();
        m.postRotate(normDeg);
        Bitmap rotated = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
        if (rotated != null && rotated != src) {
            thumbCache.put(rotKey, rotated);
            return rotated;
        }
        return src;
    }

    private void handleMouseSideButton(boolean isForward) {
        if (!isLoupeOpen()) return;
        switch (mouseSideAction) {
            case SELECT_AND_NEXT:
                if (isForward) {
                    Cr3Item item = getCurrentLoupeItem();
                    if (item != null) {
                        item.selected = !item.selected;
                        if (item.selected) item.rejected = false;
                        store.saveSelected(item);
                        refreshLoupeHud();
                        updateFilterAndCounters();
                        gridAdapter.notifyDataSetChanged();
                        Toast.makeText(this,
                                item.selected ? "已選入 LR" : "已取消選取",
                                Toast.LENGTH_SHORT).show();
                    }
                    if (currentLoupeIndex + 1 < filteredItems.size()) stepLoupe(1);
                } else {
                    stepLoupe(-1);
                }
                break;
            case RATE5_AND_NEXT:
                if (isForward) {
                    Cr3Item item = getCurrentLoupeItem();
                    if (item != null) {
                        item.rating = 5;
                        item.selected = true;
                        item.rejected = false;
                        store.saveRating(item);
                        store.saveSelected(item);
                        refreshLoupeHud();
                        updateFilterAndCounters();
                        gridAdapter.notifyDataSetChanged();
                        Toast.makeText(this, "已評 5★ 並選入", Toast.LENGTH_SHORT).show();
                    }
                    if (currentLoupeIndex + 1 < filteredItems.size()) stepLoupe(1);
                } else {
                    stepLoupe(-1);
                }
                break;
            case ZOOM_TOGGLE:
                if (isForward) {
                    toggleLoupeSmartZoom();
                } else {
                    loupeImage.resetZoom();
                }
                break;
            case PREV_NEXT:
            default:
                stepLoupe(isForward ? 1 : -1);
                break;
        }
    }

    private void updateSortButtonText() {
        btnSortOrder.setText(sortField.displayName + (sortAscending ? " ↑" : " ↓"));
    }

    private void showSortPickerDialog() {
        String[] options = new String[]{
                "檔名（升冪 A→Z）",
                "檔名（降冪 Z→A）",
                "拍攝時間（舊→新）",
                "拍攝時間（新→舊）",
                "AI 分數（高→低）",
                "星等（高→低）"
        };
        int checked = 0;
        if (sortField == RatingStore.SortField.NAME && sortAscending) checked = 0;
        else if (sortField == RatingStore.SortField.NAME && !sortAscending) checked = 1;
        else if (sortField == RatingStore.SortField.TIME && sortAscending) checked = 2;
        else if (sortField == RatingStore.SortField.TIME && !sortAscending) checked = 3;
        else if (sortField == RatingStore.SortField.AI_SCORE) checked = 4;
        else if (sortField == RatingStore.SortField.RATING) checked = 5;

        new AlertDialog.Builder(this)
                .setTitle("選擇排序方式")
                .setSingleChoiceItems(options, checked, (dialog, which) -> {
                    dialog.dismiss();
                    switch (which) {
                        case 0:
                            sortField = RatingStore.SortField.NAME;
                            sortAscending = true;
                            break;
                        case 1:
                            sortField = RatingStore.SortField.NAME;
                            sortAscending = false;
                            break;
                        case 2:
                            sortField = RatingStore.SortField.TIME;
                            sortAscending = true;
                            break;
                        case 3:
                            sortField = RatingStore.SortField.TIME;
                            sortAscending = false;
                            break;
                        case 4:
                            sortField = RatingStore.SortField.AI_SCORE;
                            sortAscending = false;
                            break;
                        case 5:
                            sortField = RatingStore.SortField.RATING;
                            sortAscending = false;
                            break;
                        default:
                            break;
                    }
                    store.setSortField(sortField);
                    store.setSortAscending(sortAscending);
                    updateSortButtonText();
                    sortAllItems();
                    applyFilter();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showMouseSideActionDialog() {
        RatingStore.MouseSideAction[] all = RatingStore.MouseSideAction.values();
        String[] labels = new String[all.length];
        int checked = 0;
        for (int i = 0; i < all.length; i++) {
            labels[i] = all[i].displayName;
            if (all[i] == mouseSideAction) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("自訂滑鼠側鍵（大圖模式）")
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    mouseSideAction = all[which];
                    store.setMouseSideAction(mouseSideAction);
                    Toast.makeText(this, "已套用：" + mouseSideAction.displayName, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void cycleFocusPeaking() {
        peakingLevel = (peakingLevel + 1) % 3;
        if (peakingLevel > 0) zebraEnabled = false;
        updateLoupeToolButtons();
        applyLoupeDisplayBitmap(loupeLoadSeq.get());
        String msg = peakingLevel == 0
                ? "對焦峰值：關閉"
                : (peakingLevel == FocusPeakingHelper.LEVEL_HIGH ? "對焦峰值：高靈敏" : "對焦峰值：標準");
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private void toggleFullRes1to1() {
        fullRes1to1Enabled = !fullRes1to1Enabled;
        updateLoupeToolButtons();
        if (isLoupeOpen() && currentLoupeIndex >= 0) {
            Toast.makeText(this,
                    fullRes1to1Enabled ? "已切換 1:1 原尺寸驗焦（最高 8192px）" : "已切回高速檢視（3200px）",
                    Toast.LENGTH_SHORT).show();
            loadLoupePhoto(currentLoupeIndex);
        }
    }

    private void detectFacesForCurrentLoupeAsync(boolean zoomAfterDetect) {
        final Cr3Item item = getCurrentLoupeItem();
        final Bitmap src = currentRotatedBitmap != null ? currentRotatedBitmap : currentLoupeBitmap;
        if (item == null || src == null || src.isRecycled()) {
            if (zoomAfterDetect) loupeImage.toggleQuickZoom();
            return;
        }
        final int expectedSeq = loupeLoadSeq.get();
        final int rotDeg = item.userRotationDeg;
        if (zoomAfterDetect) {
            Toast.makeText(this, "偵測人眼中…", Toast.LENGTH_SHORT).show();
        }
        preloadExecutor.execute(() -> {
            List<SmartCullMetrics.FaceBox> faces = SmartCuller.detectFacesOnBitmap(src);
            runOnUiThread(() -> {
                if (loupeLoadSeq.get() != expectedSeq || isFinishing() || isDestroyed()) return;
                if (faces != null && !faces.isEmpty()) {
                    if (item.smartAnalysis == null) {
                        item.smartAnalysis = new SmartCullMetrics.PhotoAnalysis();
                    }
                    item.smartAnalysis.primaryFaces = faces;
                    item.smartAnalysis.primaryFaceCount = faces.size();
                    item.smartAnalysis.primaryFaceCenterX = faces.get(0).eyeX;
                    item.smartAnalysis.primaryFaceCenterY = faces.get(0).eyeY;
                    if (rotDeg == 0) {
                        store.saveSmartAnalysisBatch(Collections.singletonList(item));
                    }
                    updateLoupeFaceOverlay();
                    if (zoomAfterDetect) {
                        loupeFaceCycleIndex = 0;
                        SmartCullMetrics.FaceBox fb = faces.get(0);
                        loupeImage.zoomToNormalizedPoint(2.5f, fb.eyeX, fb.eyeY);
                        updateLoupeFaceOverlay();
                        if (faces.size() > 1) {
                            Toast.makeText(this, "已偵測 " + faces.size() + " 張人臉（再按 Z 切換）", Toast.LENGTH_SHORT).show();
                        }
                    }
                } else {
                    if (zoomAfterDetect) {
                        loupeImage.toggleQuickZoom(0.5f, 0.5f);
                        Toast.makeText(this, "未偵測到人臉，已放大中央", Toast.LENGTH_SHORT).show();
                    }
                }
            });
        });
    }

    private void toggleLoupeSmartZoom() {
        Cr3Item item = getCurrentLoupeItem();
        if (item != null && item.smartAnalysis != null
                && item.smartAnalysis.primaryFaces != null
                && !item.smartAnalysis.primaryFaces.isEmpty()) {
            List<SmartCullMetrics.FaceBox> faces = item.smartAnalysis.primaryFaces;
            int nextIdx = loupeFaceCycleIndex + 1;
            if (nextIdx >= faces.size()) {
                loupeFaceCycleIndex = -1;
                loupeImage.resetZoom();
                updateLoupeFaceOverlay();
                return;
            }
            loupeFaceCycleIndex = nextIdx;
            SmartCullMetrics.FaceBox fb = faces.get(nextIdx);
            loupeImage.zoomToNormalizedPoint(2.5f, fb.eyeX, fb.eyeY);
            updateLoupeFaceOverlay();
            if (faces.size() > 1) {
                Toast.makeText(this, "人臉 " + (nextIdx + 1) + "/" + faces.size(), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (item != null && item.smartAnalysis != null
                && item.smartAnalysis.primaryFaceCenterX >= 0f
                && item.smartAnalysis.primaryFaceCenterY >= 0f) {
            loupeImage.toggleQuickZoom(
                    item.smartAnalysis.primaryFaceCenterX,
                    item.smartAnalysis.primaryFaceCenterY);
            return;
        }
        if (loupeImage.getRelativeZoom() < 1.8f && currentLoupeBitmap != null && !currentLoupeBitmap.isRecycled()) {
            detectFacesForCurrentLoupeAsync(true);
        } else {
            loupeImage.toggleQuickZoom();
        }
    }

    private void updateLoupeFaceOverlay() {
        Cr3Item item = getCurrentLoupeItem();
        List<SmartCullMetrics.FaceBox> faces = (item != null && item.smartAnalysis != null)
                ? item.smartAnalysis.primaryFaces
                : null;
        boolean visible = showFaceBoxes && item != null && !zebraEnabled && peakingLevel == 0;
        loupeImage.setFaceOverlay(faces, visible, loupeFaceCycleIndex);
    }

    private boolean hasActiveFacetFilter() {
        return facetFormat != 0 || facetSent != 0
                || !facetCamera.isEmpty() || !facetLens.isEmpty();
    }

    private void showFacetFilterDialog() {
        TreeSet<String> cameras = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        TreeSet<String> lenses = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Cr3Item it : allItems) {
            if (it.metadata != null) {
                if (it.metadata.cameraModel != null && !it.metadata.cameraModel.trim().isEmpty()) {
                    cameras.add(it.metadata.cameraModel.trim());
                }
                if (it.metadata.lensModel != null && !it.metadata.lensModel.trim().isEmpty()) {
                    lenses.add(it.metadata.lensModel.trim());
                }
            }
        }

        float d = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(getColor(R.color.vinyl_charcoal));
        int pad = Math.round(18 * d);
        root.setPadding(pad, pad, pad, Math.round(8 * d));

        TextView lblFmt = new TextView(this);
        lblFmt.setText("檔案格式");
        lblFmt.setTextColor(getColor(R.color.warm_sand));
        lblFmt.setTextSize(12f);
        root.addView(lblFmt);

        RadioGroup rgFmt = new RadioGroup(this);
        rgFmt.setOrientation(LinearLayout.HORIZONTAL);
        String[] fmtLabels = new String[]{"全部", "僅 RAW", "僅 JPG/HIF"};
        for (int i = 0; i < fmtLabels.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(i);
            rb.setText(fmtLabels[i]);
            rb.setTextColor(getColor(R.color.ivory_text));
            rgFmt.addView(rb);
            if (i == facetFormat) rb.setChecked(true);
        }
        root.addView(rgFmt);

        TextView lblSent = new TextView(this);
        lblSent.setText("Lightroom 送出狀態");
        lblSent.setTextColor(getColor(R.color.warm_sand));
        lblSent.setTextSize(12f);
        LinearLayout.LayoutParams lpTop = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpTop.topMargin = Math.round(12 * d);
        root.addView(lblSent, lpTop);

        RadioGroup rgSent = new RadioGroup(this);
        rgSent.setOrientation(LinearLayout.HORIZONTAL);
        String[] sentLabels = new String[]{"全部", "僅未送出", "僅已送出"};
        for (int i = 0; i < sentLabels.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(i);
            rb.setText(sentLabels[i]);
            rb.setTextColor(getColor(R.color.ivory_text));
            rgSent.addView(rb);
            if (i == facetSent) rb.setChecked(true);
        }
        root.addView(rgSent);

        final List<String> camOpts = new ArrayList<>();
        camOpts.add("全部機身");
        camOpts.addAll(cameras);
        final int[] chosenCam = new int[]{Math.max(0, camOpts.indexOf(facetCamera))};
        final TextView btnCam = new TextView(this);
        btnCam.setBackgroundResource(R.drawable.bg_btn_secondary);
        btnCam.setTextColor(getColor(R.color.ivory_text));
        btnCam.setGravity(Gravity.CENTER_VERTICAL);
        btnCam.setPadding(Math.round(12 * d), Math.round(10 * d), Math.round(12 * d), Math.round(10 * d));
        btnCam.setText("機身：" + (chosenCam[0] == 0 ? "全部機身" : camOpts.get(chosenCam[0])));
        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpBtn.topMargin = Math.round(12 * d);
        btnCam.setOnClickListener(v -> {
            String[] arr = camOpts.toArray(new String[0]);
            new AlertDialog.Builder(this)
                    .setTitle("選擇機身")
                    .setSingleChoiceItems(arr, chosenCam[0], (dlg, w) -> {
                        chosenCam[0] = w;
                        btnCam.setText("機身：" + arr[w]);
                        dlg.dismiss();
                    }).show();
        });
        root.addView(btnCam, lpBtn);

        final List<String> lensOpts = new ArrayList<>();
        lensOpts.add("全部鏡頭");
        lensOpts.addAll(lenses);
        final int[] chosenLens = new int[]{Math.max(0, lensOpts.indexOf(facetLens))};
        final TextView btnLens = new TextView(this);
        btnLens.setBackgroundResource(R.drawable.bg_btn_secondary);
        btnLens.setTextColor(getColor(R.color.ivory_text));
        btnLens.setGravity(Gravity.CENTER_VERTICAL);
        btnLens.setPadding(Math.round(12 * d), Math.round(10 * d), Math.round(12 * d), Math.round(10 * d));
        btnLens.setText("鏡頭：" + (chosenLens[0] == 0 ? "全部鏡頭" : lensOpts.get(chosenLens[0])));
        LinearLayout.LayoutParams lpBtn2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpBtn2.topMargin = Math.round(8 * d);
        btnLens.setOnClickListener(v -> {
            String[] arr = lensOpts.toArray(new String[0]);
            new AlertDialog.Builder(this)
                    .setTitle("選擇鏡頭")
                    .setSingleChoiceItems(arr, chosenLens[0], (dlg, w) -> {
                        chosenLens[0] = w;
                        btnLens.setText("鏡頭：" + arr[w]);
                        dlg.dismiss();
                    }).show();
        });
        root.addView(btnLens, lpBtn2);

        new AlertDialog.Builder(this)
                .setTitle("進階複選篩選")
                .setView(root)
                .setNeutralButton("重設", (d1, w) -> {
                    facetFormat = 0;
                    facetSent = 0;
                    facetCamera = "";
                    facetLens = "";
                    applyFilter();
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("套用", (d1, w) -> {
                    View fChecked = rgFmt.findViewById(rgFmt.getCheckedRadioButtonId());
                    facetFormat = (fChecked != null && fChecked.getTag() instanceof Integer) ? (Integer) fChecked.getTag() : 0;
                    View sChecked = rgSent.findViewById(rgSent.getCheckedRadioButtonId());
                    facetSent = (sChecked != null && sChecked.getTag() instanceof Integer) ? (Integer) sChecked.getTag() : 0;
                    facetCamera = chosenCam[0] > 0 ? camOpts.get(chosenCam[0]) : "";
                    facetLens = chosenLens[0] > 0 ? lensOpts.get(chosenLens[0]) : "";
                    applyFilter();
                })
                .show();
    }

    private void toggleCompareSmartZoom(boolean isA) {
        int idx = isA ? compareIndexA : compareIndexB;
        ZoomableImageView view = isA ? compareImageA : compareImageB;
        if (idx >= 0 && idx < filteredItems.size()) {
            Cr3Item item = filteredItems.get(idx);
            if (item.smartAnalysis != null
                    && item.smartAnalysis.primaryFaceCenterX >= 0f
                    && item.smartAnalysis.primaryFaceCenterY >= 0f) {
                view.toggleQuickZoom(
                        item.smartAnalysis.primaryFaceCenterX,
                        item.smartAnalysis.primaryFaceCenterY);
                return;
            }
        }
        view.toggleQuickZoom();
    }

    private void toggleBurstStacking() {
        if (!burstStacking) {
            boolean hasBurst = false;
            for (Cr3Item item : allItems) {
                if (item.smartAnalysis != null && item.smartAnalysis.burstSize >= 2) {
                    hasBurst = true;
                    break;
                }
            }
            if (!hasBurst) {
                Toast.makeText(this, "請先執行「智慧挑片」完成連拍分組", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        burstStacking = !burstStacking;
        store.setBurstStacking(burstStacking);
        expandedBurstGroups.clear();
        applyFilter();
        Toast.makeText(this,
                burstStacking ? "已開啟連拍折疊（長按堆疊標籤可 A/B 對比）" : "已展開全部連拍照片",
                Toast.LENGTH_SHORT).show();
    }

    private void togglePairRawJpg() {
        pairRawJpg = !pairRawJpg;
        store.setPairRawJpg(pairRawJpg);
        expandedBurstGroups.clear();
        rebuildPairedItems();
        sortAllItems();
        applyFilter();
        updateFolderInfoText(store.getLastTreeLabel());
        Toast.makeText(this,
                pairRawJpg ? "已開啟 RAW+JPG 同名自動合併" : "已取消合併，分別顯示 RAW 與 JPG",
                Toast.LENGTH_SHORT).show();
    }

    private void rebuildPairedItems() {
        allItems.clear();
        for (Cr3Item item : rawScannedItems) {
            item.pairedJpgUri = null;
            item.pairedJpgName = null;
            item.pairedJpgSize = 0L;
        }
        if (!pairRawJpg) {
            allItems.addAll(rawScannedItems);
            return;
        }

        Map<String, Cr3Item> rawByKey = new HashMap<>();
        Map<String, Cr3Item> jpgByKey = new HashMap<>();
        for (Cr3Item item : rawScannedItems) {
            String parent = itemParentKeys.get(item);
            if (parent == null) parent = "";
            String pairKey = parent + "|" + item.getBaseNameLower();
            if (item.isRawKind()) {
                rawByKey.put(pairKey, item);
            } else if (item.mediaKind == Cr3Item.MediaKind.JPG) {
                jpgByKey.put(pairKey, item);
            }
        }

        Set<Cr3Item> pairedJpgs = new HashSet<>();
        for (Map.Entry<String, Cr3Item> e : rawByKey.entrySet()) {
            Cr3Item jpg = jpgByKey.get(e.getKey());
            if (jpg != null) {
                Cr3Item raw = e.getValue();
                raw.pairedJpgUri = jpg.safUri;
                raw.pairedJpgName = jpg.displayName;
                raw.pairedJpgSize = jpg.fileSize;
                pairedJpgs.add(jpg);
            }
        }

        for (Cr3Item item : rawScannedItems) {
            if (!pairedJpgs.contains(item)) {
                allItems.add(item);
            }
        }
    }

    private void updateFolderInfoText(String label) {
        String name = (label != null && !label.isEmpty()) ? label : "記憶卡資料夾";
        int pairedCount = 0;
        for (Cr3Item item : allItems) {
            if (item.hasPairedJpg()) pairedCount++;
        }
        String suffix = pairedCount > 0 ? "（已合併 " + pairedCount + " 組 RAW+JPG）" : "";
        tvFolderInfo.setText(name + " · 共 " + allItems.size() + " 張照片" + suffix);
    }

    private void selectGridRange(int fromIdx, int toIdx) {
        if (filteredItems.isEmpty()) return;
        int lo = Math.max(0, Math.min(fromIdx, toIdx));
        int hi = Math.min(filteredItems.size() - 1, Math.max(fromIdx, toIdx));
        List<Cr3Item> changed = new ArrayList<>();
        for (int i = lo; i <= hi; i++) {
            Cr3Item it = filteredItems.get(i);
            if (!it.selected) {
                it.selected = true;
                it.rejected = false;
                changed.add(it);
            }
        }
        lastSelectedGridIndex = toIdx;
        focusedGridIndex = toIdx;
        store.saveSelectedBatch(changed);
        updateFilterAndCounters();
        gridAdapter.notifyDataSetChanged();
        Toast.makeText(this, "已連選 " + (hi - lo + 1) + " 張（新增 " + changed.size() + " 張）", Toast.LENGTH_SHORT).show();
    }

    private void openBurstCompare(int burstGroupId) {
        List<Cr3Item> group = burstGroupsById.get(burstGroupId);
        if (group == null || group.size() < 2) return;
        List<Cr3Item> sorted = new ArrayList<>(group);
        Collections.sort(sorted, (a, b) -> {
            int ra = (a.smartAnalysis != null && a.smartAnalysis.burstRank > 0) ? a.smartAnalysis.burstRank : 999;
            int rb = (b.smartAnalysis != null && b.smartAnalysis.burstRank > 0) ? b.smartAnalysis.burstRank : 999;
            return Integer.compare(ra, rb);
        });
        int idxA = filteredItems.indexOf(sorted.get(0));
        int idxB = filteredItems.indexOf(sorted.get(1));
        if (idxA < 0 || idxB < 0) {
            expandedBurstGroups.add(burstGroupId);
            applyFilter();
            idxA = filteredItems.indexOf(sorted.get(0));
            idxB = filteredItems.indexOf(sorted.get(1));
        }
        if (idxA >= 0 && idxB >= 0) {
            compareIndexA = idxA;
            compareIndexB = idxB;
            compareActiveIsA = true;
            compareOverlay.setVisibility(View.VISIBLE);
            updateCompareSyncUi();
            loadComparePane(true, compareIndexA);
            loadComparePane(false, compareIndexB);
        }
    }

    private void updateLoupeToolButtons() {
        setChipStyle(btnLoupeHistogram, showHistogram);
        setChipStyle(btnLoupeZebra, zebraEnabled);
        setChipStyle(btnLoupePeaking, peakingLevel > 0);
        btnLoupePeaking.setText(peakingLevel == 0
                ? "對焦峰值"
                : (peakingLevel == FocusPeakingHelper.LEVEL_HIGH ? "峰值：高" : "峰值：標準"));
        setChipStyle(btnLoupeFullRes, fullRes1to1Enabled);
        btnLoupeFullRes.setText(fullRes1to1Enabled ? "1:1 原圖：開" : "1:1 原圖");
        setChipStyle(btnLoupeFaces, showFaceBoxes);
        setChipStyle(btnLoupeBw, bwPreviewEnabled);
        setChipStyle(btnLoupeFilmstrip, showFilmstrip);
        setChipStyle(btnLoupeAutoAdv, autoAdvance);
        btnLoupeAutoAdv.setText(autoAdvance ? "自動跳下張：開" : "自動跳下張");
        loupeHistogram.setVisibility(showHistogram && hudVisible && isLoupeOpen() ? View.VISIBLE : View.GONE);
        if (loupeFilmstripScroll != null) {
            loupeFilmstripScroll.setVisibility(showFilmstrip && hudVisible && isLoupeOpen() ? View.VISIBLE : View.GONE);
        }
    }

    private void setFilterMode(FilterMode mode) {
        this.filterMode = mode;
        applyFilter();
    }

    private void launchSafFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQ_OPEN_TREE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_TREE && resultCode == RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri != null) {
                try {
                    getContentResolver().takePersistableUriPermission(
                            treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException ignored) {
                    // Some OTG storage providers grant temporary tree access without persistable support
                }
                String label = extractTreeLabel(treeUri);
                store.saveLastTree(treeUri.toString(), label);
                scanSafFolder(treeUri, label, false);
            }
        }
    }

    private String extractTreeLabel(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId != null && !docId.isEmpty()) {
                return docId;
            }
        } catch (Exception ignored) {
        }
        return "記憶卡資料夾";
    }

    private void scanSafFolder(Uri treeUri, String label, boolean silentOnFailure) {
        final int currentScan = scanSeq.incrementAndGet();
        scanningOverlay.setVisibility(View.VISIBLE);
        tvScanningStatus.setText("正在掃描 " + label + " 中的照片（全品牌 RAW / JPG / HIF）...");

        new Thread(() -> {
            List<Cr3Item> found = new ArrayList<>();
            Map<Cr3Item, String> parentMap = new HashMap<>();
            boolean ok = true;
            try {
                String rootDocId = DocumentsContract.getTreeDocumentId(treeUri);
                scanTreeRecursive(getContentResolver(), treeUri, rootDocId, 0, 5, found, parentMap, currentScan);
            } catch (Exception e) {
                ok = false;
            }

            if (scanSeq.get() != currentScan) return;

            store.loadItemsStateBatch(found);

            final boolean scanOk = ok;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                scanningOverlay.setVisibility(View.GONE);
                if (!scanOk) {
                    if (!silentOnFailure) {
                        Toast.makeText(MainActivity.this,
                                "無法讀取該資料夾，請重新點擊「開啟記憶卡」授權",
                                Toast.LENGTH_LONG).show();
                    }
                    if (allItems.isEmpty()) showEmptyState(true);
                    return;
                }

                rawScannedItems.clear();
                rawScannedItems.addAll(found);
                itemParentKeys.clear();
                itemParentKeys.putAll(parentMap);
                expandedBurstGroups.clear();
                lastSelectedGridIndex = -1;
                rebuildPairedItems();
                sortAllItems();
                focusedGridIndex = allItems.isEmpty() ? -1 : 0;
                updateFolderInfoText(label);

                if (allItems.isEmpty()) {
                    showEmptyState(true);
                    if (!silentOnFailure) {
                        Toast.makeText(MainActivity.this,
                                "資料夾中找不到支援的照片（CR3/CR2/ARW/NEF/RAF/DNG/ORF/RW2/JPG/HIF）",
                                Toast.LENGTH_LONG).show();
                    }
                } else {
                    showEmptyState(false);
                }
                applyFilter();
                prefetchMetadataInBackground(currentScan);
            });
        }, "SafScanner").start();
    }

    private void scanTreeRecursive(
            ContentResolver resolver,
            Uri treeUri,
            String parentDocId,
            int depth,
            int maxDepth,
            List<Cr3Item> out,
            Map<Cr3Item, String> parentMap,
            int expectedScanSeq) {

        if (scanSeq.get() != expectedScanSeq) return;

        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId);
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
        };

        List<String> subDirs = new ArrayList<>();
        try (Cursor c = resolver.query(childrenUri, projection, null, null, null)) {
            if (c == null) return;
            int idxId = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int idxName = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int idxMime = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            int idxSize = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
            int idxMod = c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);

            while (c.moveToNext()) {
                if (scanSeq.get() != expectedScanSeq) return;
                String docId = idxId >= 0 ? c.getString(idxId) : null;
                String name = idxName >= 0 ? c.getString(idxName) : null;
                String mime = idxMime >= 0 ? c.getString(idxMime) : null;
                long size = idxSize >= 0 && !c.isNull(idxSize) ? c.getLong(idxSize) : 0L;
                long mod = idxMod >= 0 && !c.isNull(idxMod) ? c.getLong(idxMod) : 0L;

                if (docId == null || name == null) continue;
                if (name.startsWith("._") || name.startsWith(".")) continue;

                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (depth < maxDepth) {
                        subDirs.add(docId);
                    }
                } else if (Cr3Item.detectMediaKind(name) != null) {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    Cr3Item item = new Cr3Item(docUri, name, size, mod);
                    out.add(item);
                    parentMap.put(item, parentDocId != null ? parentDocId : "");
                }
            }
        } catch (Exception ignored) {
        }

        for (String subId : subDirs) {
            scanTreeRecursive(resolver, treeUri, subId, depth + 1, maxDepth, out, parentMap, expectedScanSeq);
        }
    }

    private void prefetchMetadataInBackground(int expectedScanSeq) {
        final List<Cr3Item> snapshot = new ArrayList<>(allItems);
        metaExecutor.execute(() -> {
            List<Cr3Item> toPersist = new ArrayList<>(48);
            int loadedSinceRefresh = 0;
            for (Cr3Item item : snapshot) {
                if (scanSeq.get() != expectedScanSeq) return;
                if (!item.metaLoaded) {
                    item.metadata = Cr3BitmapDecoder.readMetadataForKind(
                            getContentResolver(), item.safUri, item.fileSize, item.mediaKind);
                    item.metaLoaded = true;
                    toPersist.add(item);
                    loadedSinceRefresh++;
                    if (toPersist.size() >= 40) {
                        store.saveMetadataBatch(new ArrayList<>(toPersist));
                        toPersist.clear();
                    }
                    if (loadedSinceRefresh >= 30) {
                        loadedSinceRefresh = 0;
                        runOnUiThread(() -> {
                            if (scanSeq.get() == expectedScanSeq && !isFinishing() && !isDestroyed()) {
                                gridAdapter.notifyDataSetChanged();
                                if (isLoupeOpen()) refreshLoupeHud();
                            }
                        });
                    }
                }
            }
            if (!toPersist.isEmpty()) {
                store.saveMetadataBatch(toPersist);
            }
            runOnUiThread(() -> {
                if (scanSeq.get() == expectedScanSeq && !isFinishing() && !isDestroyed()) {
                    if (sortField == RatingStore.SortField.TIME) {
                        sortAllItems();
                        applyFilter();
                    } else {
                        gridAdapter.notifyDataSetChanged();
                    }
                    if (isLoupeOpen()) refreshLoupeHud();
                }
            });
        });
    }

    private void sortAllItems() {
        Comparator<Cr3Item> cmp = (a, b) -> {
            int r;
            switch (sortField) {
                case TIME: {
                    long ta = getItemTimestampSec(a);
                    long tb = getItemTimestampSec(b);
                    r = Long.compare(ta, tb);
                    if (r == 0) r = a.displayName.compareToIgnoreCase(b.displayName);
                    return sortAscending ? r : -r;
                }
                case AI_SCORE: {
                    int sa = a.smartAnalysis != null ? a.smartAnalysis.finalScore : -1;
                    int sb = b.smartAnalysis != null ? b.smartAnalysis.finalScore : -1;
                    r = Integer.compare(sb, sa);
                    if (r == 0) r = a.displayName.compareToIgnoreCase(b.displayName);
                    return r;
                }
                case RATING: {
                    r = Integer.compare(b.rating, a.rating);
                    if (r == 0) r = a.displayName.compareToIgnoreCase(b.displayName);
                    return r;
                }
                case NAME:
                default:
                    r = a.displayName.compareToIgnoreCase(b.displayName);
                    return sortAscending ? r : -r;
            }
        };
        Collections.sort(allItems, cmp);
    }

    private long getItemTimestampSec(Cr3Item item) {
        if (item.smartAnalysis != null && item.smartAnalysis.timestampSec > 0) {
            return item.smartAnalysis.timestampSec;
        }
        if (item.metadata != null && item.metadata.dateTimeOriginal != null
                && !item.metadata.dateTimeOriginal.isEmpty()) {
            return SmartCullMetrics.parseExifTimestampSec(item.metadata.dateTimeOriginal, item.lastModified);
        }
        return item.lastModified / 1000L;
    }

    private void applyFilter() {
        filteredItems.clear();
        burstGroupsById.clear();

        List<Cr3Item> matched = new ArrayList<>();
        for (Cr3Item item : allItems) {
            if (matchesFilter(item, filterMode)) {
                matched.add(item);
                if (item.smartAnalysis != null && item.smartAnalysis.burstGroupId > 0
                        && item.smartAnalysis.burstSize >= 2) {
                    int gId = item.smartAnalysis.burstGroupId;
                    List<Cr3Item> g = burstGroupsById.get(gId);
                    if (g == null) {
                        g = new ArrayList<>();
                        burstGroupsById.put(gId, g);
                    }
                    g.add(item);
                }
            }
        }

        boolean collapseEligible = burstStacking
                && (filterMode == FilterMode.ALL || filterMode == FilterMode.SMART_PICK || filterMode == FilterMode.UNSENT);

        if (!collapseEligible) {
            filteredItems.addAll(matched);
        } else {
            Map<Integer, Cr3Item> bestByGroup = new HashMap<>();
            for (Map.Entry<Integer, List<Cr3Item>> e : burstGroupsById.entrySet()) {
                List<Cr3Item> group = e.getValue();
                if (group.size() < 2) continue;
                Cr3Item best = group.get(0);
                int bestRank = (best.smartAnalysis != null && best.smartAnalysis.burstRank > 0)
                        ? best.smartAnalysis.burstRank : 999;
                for (int i = 1; i < group.size(); i++) {
                    Cr3Item cand = group.get(i);
                    int r = (cand.smartAnalysis != null && cand.smartAnalysis.burstRank > 0)
                            ? cand.smartAnalysis.burstRank : 999;
                    if (r < bestRank) {
                        best = cand;
                        bestRank = r;
                    }
                }
                bestByGroup.put(e.getKey(), best);
            }

            Set<Integer> emittedGroups = new HashSet<>();
            for (Cr3Item item : matched) {
                if (item.smartAnalysis != null && item.smartAnalysis.burstGroupId > 0
                        && item.smartAnalysis.burstSize >= 2) {
                    int gId = item.smartAnalysis.burstGroupId;
                    List<Cr3Item> g = burstGroupsById.get(gId);
                    if (g != null && g.size() >= 2 && !expandedBurstGroups.contains(gId)) {
                        if (emittedGroups.add(gId)) {
                            Cr3Item rep = bestByGroup.get(gId);
                            filteredItems.add(rep != null ? rep : item);
                        }
                        continue;
                    }
                }
                filteredItems.add(item);
            }
        }

        if (filteredItems.isEmpty()) {
            focusedGridIndex = -1;
        } else if (focusedGridIndex < 0) {
            focusedGridIndex = 0;
        } else if (focusedGridIndex >= filteredItems.size()) {
            focusedGridIndex = filteredItems.size() - 1;
        }
        updateFilterAndCounters();
        gridAdapter.notifyDataSetChanged();
    }

    private boolean matchesFilter(Cr3Item item, FilterMode mode) {
        if (hideRejected && mode != FilterMode.REJECTED && item.rejected) {
            return false;
        }
        if (facetFormat == 1 && !item.isRawKind()) return false;
        if (facetFormat == 2 && item.isRawKind()) return false;
        if (facetSent == 1 && item.sentToLr) return false;
        if (facetSent == 2 && !item.sentToLr) return false;
        if (!facetCamera.isEmpty()) {
            String cm = item.metadata != null && item.metadata.cameraModel != null ? item.metadata.cameraModel.trim() : "";
            if (!facetCamera.equalsIgnoreCase(cm)) return false;
        }
        if (!facetLens.isEmpty()) {
            String lm = item.metadata != null && item.metadata.lensModel != null ? item.metadata.lensModel.trim() : "";
            if (!facetLens.equalsIgnoreCase(lm)) return false;
        }
        switch (mode) {
            case SELECTED:
                return item.selected;
            case REJECTED:
                return item.rejected;
            case STAR_1:
                return item.rating >= 1;
            case STAR_3:
                return item.rating >= 3;
            case STAR_5:
                return item.rating == 5;
            case UNSENT:
                return !item.sentToLr;
            case SMART_PICK:
                return item.isSmartRecommended();
            case SMART_FLAG:
                return item.isSmartFlagged();
            case ALL:
            default:
                return true;
        }
    }

    private void updateFilterAndCounters() {
        int total = allItems.size();
        int sel = 0, rej = 0, s1 = 0, s3 = 0, s5 = 0, unsent = 0, smartPick = 0, smartFlag = 0;
        long selBytes = 0L;

        for (Cr3Item item : allItems) {
            if (item.selected) {
                sel++;
                selBytes += item.fileSize;
            }
            if (item.rejected) rej++;
            if (item.rating >= 1) s1++;
            if (item.rating >= 3) s3++;
            if (item.rating == 5) s5++;
            if (!item.sentToLr) unsent++;
            if (item.isSmartRecommended()) smartPick++;
            if (item.isSmartFlagged()) smartFlag++;
        }

        chipAll.setText("全部 (" + total + ")");
        chipSelected.setText("已勾選 (" + sel + ")");
        chipStar1.setText("★1+ (" + s1 + ")");
        chipStar3.setText("★3+ (" + s3 + ")");
        chipStar5.setText("★5 (" + s5 + ")");
        chipUnsent.setText("未送出 (" + unsent + ")");
        chipSmartPick.setText("優選 (" + smartPick + ")");
        chipSmartFlag.setText("異常 (" + smartFlag + ")");
        chipRejected.setText("淘汰 (" + rej + ")");

        setChipStyle(chipAll, filterMode == FilterMode.ALL);
        setChipStyle(chipSelected, filterMode == FilterMode.SELECTED);
        setChipStyle(chipStar1, filterMode == FilterMode.STAR_1);
        setChipStyle(chipStar3, filterMode == FilterMode.STAR_3);
        setChipStyle(chipStar5, filterMode == FilterMode.STAR_5);
        setChipStyle(chipUnsent, filterMode == FilterMode.UNSENT);
        setChipStyle(chipSmartPick, filterMode == FilterMode.SMART_PICK);
        setChipStyle(chipSmartFlag, filterMode == FilterMode.SMART_FLAG);
        setChipStyle(chipRejected, filterMode == FilterMode.REJECTED);
        setChipStyle(chipHideRejected, hideRejected);
        chipHideRejected.setText(hideRejected ? "隱藏淘汰：開" : "隱藏淘汰");
        boolean facetActive = hasActiveFacetFilter();
        setChipStyle(chipFacetFilter, facetActive);
        chipFacetFilter.setText(facetActive ? "進階篩選：開" : "進階篩選");
        setChipStyle(chipBurstStack, burstStacking);
        setChipStyle(chipPairRawJpg, pairRawJpg);
        chipBurstStack.setText(burstStacking ? "連拍折疊：開" : "連拍折疊");
        chipPairRawJpg.setText(pairRawJpg ? "RAW+JPG" : "分開顯示");

        String sendLabel = "送入 LR (" + sel + ")";
        btnSendLr.setText(sendLabel);
        btnLoupeSendLr.setText(sendLabel);

        double selMb = selBytes / (1024.0 * 1024.0);
        if (sel > 0) {
            tvStatsSummary.setText(String.format(Locale.US, "已選 %d / %.1f MB", sel, selMb));
        } else {
            tvStatsSummary.setText(total > 0 ? "右鍵選取 · Shift 連選 · H 快捷鍵" : "");
        }
    }

    private void setChipStyle(TextView chip, boolean active) {
        chip.setBackgroundResource(active ? R.drawable.bg_chip_active : R.drawable.bg_chip);
        chip.setTextColor(getColor(active ? R.color.warm_amber : R.color.warm_sand));
        chip.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void showEmptyState(boolean showEmpty) {
        emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        gridPhotos.setVisibility(showEmpty ? View.GONE : View.VISIBLE);
    }

    // =========================================================================
    // Offline Smart Culling (ML Kit Face + Sharpness + Exposure + Burst)
    // =========================================================================

    private void openSmartCullDialog() {
        if (allItems.isEmpty()) {
            Toast.makeText(this, "請先開啟記憶卡資料夾", Toast.LENGTH_SHORT).show();
            return;
        }

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_smart_cull, null);
        RadioGroup rgPreset = dialogView.findViewById(R.id.rgCullPreset);
        RadioGroup rgKeep = dialogView.findViewById(R.id.rgKeepPerBurst);
        CheckBox cbAutoSelect = dialogView.findViewById(R.id.cbAutoSelectRecommended);
        CheckBox cbAutoRate = dialogView.findViewById(R.id.cbAutoRateRecommended);

        new AlertDialog.Builder(this)
                .setTitle("智慧挑片（離線分析）")
                .setView(dialogView)
                .setNegativeButton("取消", null)
                .setPositiveButton("開始分析 (" + allItems.size() + " 張)", (d, w) -> {
                    SmartCullMetrics.CullPreset preset = SmartCullMetrics.CullPreset.EVENT_PORTRAIT;
                    int pId = rgPreset.getCheckedRadioButtonId();
                    if (pId == R.id.rbPresetStreet) {
                        preset = SmartCullMetrics.CullPreset.STREET_DOC;
                    } else if (pId == R.id.rbPresetStrictEyes) {
                        preset = SmartCullMetrics.CullPreset.STRICT_EYES;
                    }

                    int keep = 1;
                    int kId = rgKeep.getCheckedRadioButtonId();
                    if (kId == R.id.rbKeep2) keep = 2;
                    else if (kId == R.id.rbKeepAll) keep = 0;

                    runSmartCull(preset, keep, cbAutoSelect.isChecked(), cbAutoRate.isChecked());
                })
                .show();
    }

    private void runSmartCull(
            SmartCullMetrics.CullPreset preset,
            int keepPerBurst,
            boolean autoSelect,
            boolean autoRate) {

        final List<Cr3Item> itemsSnapshot = new ArrayList<>(allItems);
        // Analyze in chronological / filename ascending order so burst grouping matches shoot order
        Collections.sort(itemsSnapshot, (a, b) -> a.displayName.compareToIgnoreCase(b.displayName));

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        DarkProgressHandle progress = showDarkProgressDialog(
                "正在分析照片",
                "初始化人臉與銳利度引擎 (0 / " + itemsSnapshot.size() + ")",
                () -> cancelled.set(true));

        new Thread(() -> {
            try {
                SmartCullMetrics.CullSummary summary = SmartCuller.analyzeFolder(
                        getContentResolver(),
                        itemsSnapshot,
                        preset,
                        keepPerBurst,
                        cancelled,
                        (completed, total, fileName) -> runOnUiThread(() -> {
                            progress.update(completed, total, "分析中 " + completed + " / " + total + " · " + fileName);
                        }));

                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    if (cancelled.get() || summary == null) {
                        Toast.makeText(MainActivity.this, "已取消智慧分析", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    List<Cr3Item> selChanged = new ArrayList<>();
                    List<Cr3Item> rateChanged = new ArrayList<>();
                    for (Cr3Item item : itemsSnapshot) {
                        if (item.isSmartRecommended()) {
                            if (autoSelect && !item.selected) {
                                item.selected = true;
                                item.rejected = false;
                                selChanged.add(item);
                            }
                            if (autoRate && item.rating == 0 && item.smartAnalysis != null) {
                                item.rating = item.smartAnalysis.verdict == SmartCullMetrics.CullVerdict.BURST_BEST
                                        ? 4 : 3;
                                rateChanged.add(item);
                            }
                        }
                    }
                    store.saveSmartAnalysisBatch(itemsSnapshot);
                    store.saveSelectedBatch(selChanged);
                    store.saveRatingBatch(rateChanged);

                    if (summary.recommendedCount > 0) {
                        filterMode = FilterMode.SMART_PICK;
                    } else {
                        filterMode = FilterMode.ALL;
                    }
                    sortAllItems();
                    applyFilter();
                    if (isLoupeOpen()) refreshLoupeHud();

                    Toast.makeText(MainActivity.this,
                            "分析完成（結果已保存）：共 " + summary.burstGroupCount + " 組，推薦 "
                                    + summary.recommendedCount + " 張、標記異常 "
                                    + summary.flaggedCount + " 張",
                            Toast.LENGTH_LONG).show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.dismiss();
                    Toast.makeText(MainActivity.this,
                            "智慧分析失敗：" + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        }, "SmartCullRunner").start();
    }

    // =========================================================================
    // Fullscreen Loupe / Focus-Check Mode
    // =========================================================================

    private boolean isLoupeOpen() {
        return loupeOverlay.getVisibility() == View.VISIBLE;
    }

    private Cr3Item getCurrentLoupeItem() {
        if (currentLoupeIndex < 0 || currentLoupeIndex >= filteredItems.size()) return null;
        return filteredItems.get(currentLoupeIndex);
    }

    private void openLoupe(int index) {
        if (index < 0 || index >= filteredItems.size()) return;
        currentLoupeIndex = index;
        focusedGridIndex = index;
        loupeFaceCycleIndex = -1;
        hudVisible = true;
        loupeTopHud.setVisibility(View.VISIBLE);
        loupeBottomHud.setVisibility(View.VISIBLE);
        btnLoupePrev.setVisibility(View.VISIBLE);
        btnLoupeNext.setVisibility(View.VISIBLE);
        loupeHistogram.setVisibility(showHistogram ? View.VISIBLE : View.GONE);
        loupeFilmstripScroll.setVisibility(showFilmstrip ? View.VISIBLE : View.GONE);
        loupeImage.setColorFilter(bwPreviewEnabled ? bwColorFilter : null);
        loupeOverlay.setVisibility(View.VISIBLE);
        loadLoupePhoto(index);
    }

    private void closeLoupe() {
        int syncIdx = currentLoupeIndex;
        loupeLoadSeq.incrementAndGet();
        loupeOverlay.setVisibility(View.GONE);
        loupeHistogram.setVisibility(View.GONE);
        loupeFilmstripScroll.setVisibility(View.GONE);
        loupeImage.setFaceOverlay(null, false, -1);
        loupeImage.setImageBitmap(null);
        currentLoupeBitmap = null;
        releaseOverlayBitmap();
        releaseRotatedBitmap();
        release1to1Bitmap();
        loupeFaceCycleIndex = -1;
        currentLoupeIndex = -1;
        if (syncIdx >= 0 && syncIdx < filteredItems.size()) {
            focusedGridIndex = syncIdx;
            gridPhotos.smoothScrollToPosition(focusedGridIndex);
        }
        gridAdapter.notifyDataSetChanged();
    }

    private void releaseOverlayBitmap() {
        if (currentOverlayBitmap != null && !currentOverlayBitmap.isRecycled()) {
            currentOverlayBitmap.recycle();
        }
        currentOverlayBitmap = null;
    }

    private void releaseRotatedBitmap() {
        if (currentRotatedBitmap != null && !currentRotatedBitmap.isRecycled()) {
            currentRotatedBitmap.recycle();
        }
        currentRotatedBitmap = null;
    }

    private void release1to1Bitmap() {
        if (current1to1Bitmap != null && !current1to1Bitmap.isRecycled()) {
            current1to1Bitmap.recycle();
        }
        current1to1Bitmap = null;
    }

    private void stepLoupe(int delta) {
        if (filteredItems.isEmpty()) return;
        int next = currentLoupeIndex + delta;
        if (next < 0) {
            Toast.makeText(this, "已經是第一張", Toast.LENGTH_SHORT).show();
            return;
        }
        if (next >= filteredItems.size()) {
            Toast.makeText(this, "已經是最後一張", Toast.LENGTH_SHORT).show();
            return;
        }
        if (delta != 0) lastLoupeStepDir = delta > 0 ? 1 : -1;
        currentLoupeIndex = next;
        focusedGridIndex = next;
        loadLoupePhoto(currentLoupeIndex);
    }

    private void toggleLoupeHud() {
        hudVisible = !hudVisible;
        int vis = hudVisible ? View.VISIBLE : View.GONE;
        loupeTopHud.setVisibility(vis);
        loupeBottomHud.setVisibility(vis);
        btnLoupePrev.setVisibility(vis);
        btnLoupeNext.setVisibility(vis);
        loupeHistogram.setVisibility(hudVisible && showHistogram ? View.VISIBLE : View.GONE);
        if (loupeFilmstripScroll != null) {
            loupeFilmstripScroll.setVisibility(hudVisible && showFilmstrip ? View.VISIBLE : View.GONE);
        }
    }

    private void refreshLoupeFilmstrip() {
        if (!showFilmstrip || loupeFilmstripContainer == null || currentLoupeIndex < 0 || filteredItems.isEmpty()) {
            return;
        }
        loupeFilmstripContainer.removeAllViews();
        float d = getResources().getDisplayMetrics().density;
        int itemW = Math.round(68 * d);
        int itemH = Math.round(46 * d);
        int gap = Math.round(6 * d);
        int pad = Math.round(2 * d);
        int start = Math.max(0, currentLoupeIndex - 12);
        int end = Math.min(filteredItems.size() - 1, currentLoupeIndex + 12);
        View activeView = null;

        for (int i = start; i <= end; i++) {
            final int idx = i;
            Cr3Item it = filteredItems.get(i);
            boolean isCur = (i == currentLoupeIndex);

            FrameLayout cell = new FrameLayout(this);
            cell.setBackgroundResource(isCur ? R.drawable.bg_card_focused : R.drawable.bg_card);
            cell.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(itemW, itemH);
            lp.setMarginEnd(gap);

            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setAlpha(it.rejected ? 0.35f : 1.0f);
            String key = it.safUri.toString();
            Bitmap cached = thumbCache.get(key);
            if (cached != null && !cached.isRecycled()) {
                iv.setImageBitmap(getRotatedThumb(cached, key, it.userRotationDeg));
            } else {
                iv.setBackgroundColor(getColor(R.color.vinyl_elevated));
                final String pKey = it.getPersistKey();
                final int rotDeg = it.userRotationDeg;
                thumbExecutor.execute(() -> {
                    Bitmap diskBmp = diskThumbCache.get(pKey);
                    if (diskBmp != null) {
                        thumbCache.put(key, diskBmp);
                        Bitmap displayBmp = getRotatedThumb(diskBmp, key, rotDeg);
                        runOnUiThread(() -> {
                            if (isLoupeOpen() && !isFinishing() && !isDestroyed()) {
                                iv.setImageBitmap(displayBmp);
                            }
                        });
                    }
                });
            }
            cell.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            if (it.selected || it.rejected) {
                View dot = new View(this);
                int ds = Math.round(7 * d);
                dot.setBackgroundResource(it.rejected ? R.drawable.bg_badge_smart_warn : R.drawable.bg_badge_check);
                FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(ds, ds);
                dlp.gravity = Gravity.TOP | Gravity.END;
                dlp.topMargin = Math.round(3 * d);
                dlp.rightMargin = Math.round(3 * d);
                cell.addView(dot, dlp);
            }

            cell.setOnClickListener(v -> {
                if (idx != currentLoupeIndex) {
                    lastLoupeStepDir = idx > currentLoupeIndex ? 1 : -1;
                    currentLoupeIndex = idx;
                    focusedGridIndex = idx;
                    loadLoupePhoto(idx);
                }
            });

            loupeFilmstripContainer.addView(cell, lp);
            if (isCur) activeView = cell;
        }

        if (activeView != null) {
            final View target = activeView;
            loupeFilmstripScroll.post(() -> {
                int scrollX = target.getLeft() - (loupeFilmstripScroll.getWidth() - target.getWidth()) / 2;
                loupeFilmstripScroll.smoothScrollTo(Math.max(0, scrollX), 0);
            });
        }
    }

    private void setLoupeItemRating(int starValue) {
        Cr3Item item = getCurrentLoupeItem();
        if (item == null) return;
        applyRatingToItem(item, starValue);
        refreshLoupeHud();
        if (autoAdvance && starValue > 0 && item.rating > 0 && currentLoupeIndex + 1 < filteredItems.size()) {
            stepLoupe(1);
        }
    }

    private void applyRatingToItem(Cr3Item item, int starValue) {
        if (starValue > 0 && item.rating == starValue) {
            item.rating = 0; // Tap active star to clear
        } else {
            item.rating = starValue;
        }
        store.saveRating(item);
        updateFilterAndCounters();
        int idx = filteredItems.indexOf(item);
        if (idx >= 0 && !updateVisibleGridItem(idx)) {
            gridAdapter.notifyDataSetChanged();
        }
    }

    private void refreshLoupeHud() {
        Cr3Item item = getCurrentLoupeItem();
        if (item == null) return;

        tvLoupeTitle.setText(item.displayName);
        tvLoupeSubtitle.setText((currentLoupeIndex + 1) + " / " + filteredItems.size()
                + " · " + item.getFormattedSizeMb()
                + (item.hasPairedJpg() ? " · +JPG" : "")
                + (item.exportedJpg ? " · 已存 JPG" : "")
                + (item.sentToLr ? " · 已送過 LR" : ""));

        if (item.rejected) {
            btnLoupeReject.setBackgroundResource(R.drawable.bg_badge_smart_warn);
            btnLoupeReject.setTextColor(getColor(R.color.terracotta_red));
            btnLoupeReject.setText("已淘汰");
        } else {
            btnLoupeReject.setBackgroundResource(R.drawable.bg_btn_secondary);
            btnLoupeReject.setTextColor(getColor(R.color.terracotta_red));
            btnLoupeReject.setText("淘汰");
        }

        if (item.selected) {
            btnLoupeSelect.setBackgroundResource(R.drawable.bg_btn_primary);
            btnLoupeSelect.setTextColor(getColor(R.color.vinyl_black));
            btnLoupeSelect.setText("已選入 LR");
        } else {
            btnLoupeSelect.setBackgroundResource(R.drawable.bg_btn_secondary);
            btnLoupeSelect.setTextColor(getColor(R.color.ivory_text));
            btnLoupeSelect.setText("選入 LR");
        }

        if (item.metadata != null) {
            tvLoupeExif.setText(item.metadata.fullExifSummary());
        } else {
            tvLoupeExif.setText("讀取 EXIF 中...");
        }

        if (item.smartAnalysis != null && item.smartAnalysis.detailSummary != null
                && !item.smartAnalysis.detailSummary.isEmpty()) {
            tvLoupeSmartInfo.setVisibility(View.VISIBLE);
            tvLoupeSmartInfo.setText(item.smartAnalysis.detailSummary);
            if (item.isSmartRecommended()) {
                tvLoupeSmartInfo.setTextColor(getColor(R.color.warm_amber));
            } else if (item.isSmartFlagged()) {
                tvLoupeSmartInfo.setTextColor(getColor(R.color.terracotta_red));
            } else {
                tvLoupeSmartInfo.setTextColor(getColor(R.color.warm_sand));
            }
        } else {
            tvLoupeSmartInfo.setVisibility(View.GONE);
        }

        for (int i = 0; i <= 5; i++) {
            boolean active = (item.rating == i);
            ratingButtons[i].setBackgroundResource(active ? R.drawable.bg_chip_active : R.drawable.bg_chip);
        }
    }

    private void loadLoupePhoto(int index) {
        Cr3Item item = getCurrentLoupeItem();
        if (item == null) return;

        loupeFaceCycleIndex = -1;
        final int seq = loupeLoadSeq.incrementAndGet();
        final String uriKey = item.safUri.toString();
        refreshLoupeHud();
        updateLoupeFaceOverlay();
        if (showFilmstrip) refreshLoupeFilmstrip();
        btnLoupeZoomReset.setText("1.0x");

        final int targetMaxEdge = fullRes1to1Enabled ? 8192 : 3200;

        // Release any previous 1:1 bitmap before switching photos so huge 129MB buffers never linger
        if (currentLoupeBitmap == current1to1Bitmap) {
            currentLoupeBitmap = null;
        }
        release1to1Bitmap();

        if (!fullRes1to1Enabled) {
            Bitmap cachedFull = loupeCache.get(uriKey);
            if (cachedFull != null && !cachedFull.isRecycled()) {
                currentLoupeBitmap = cachedFull;
                tvLoupeResBadge.setText(cachedFull.getWidth() + "×" + cachedFull.getHeight());
                tvLoupeResBadge.setTextColor(getColor(R.color.sage_played));
                applyLoupeDisplayBitmap(seq);
                if (showHistogram) loupeHistogram.setBitmap(cachedFull);
                if (showFaceBoxes && (item.smartAnalysis == null
                        || item.smartAnalysis.primaryFaces == null
                        || item.smartAnalysis.primaryFaces.isEmpty())) {
                    detectFacesForCurrentLoupeAsync(false);
                }
                preloadLoupeNeighbors(index);
                return;
            }
        }

        tvLoupeResBadge.setText("載入預覽…");
        tvLoupeResBadge.setTextColor(getColor(R.color.warm_sand));

        Bitmap cachedThumb = thumbCache.get(uriKey);
        currentLoupeBitmap = cachedThumb;
        releaseOverlayBitmap();
        releaseRotatedBitmap();
        loupeImage.setBitmapResetZoom(cachedThumb);
        if (showHistogram) loupeHistogram.setBitmap(cachedThumb);

        // Phase 1: fast PRVW (or THMB) load, Phase 2: upgrade to Full-Res Track-1 JPEG (3200px or 8192px 1:1)
        fullResExecutor.execute(() -> {
            if (loupeLoadSeq.get() != seq) return;

            Cr3BitmapDecoder.DecodedPreview preview = Cr3BitmapDecoder.decodePreviewForKind(
                    getContentResolver(), item.safUri, item.fileSize, item.mediaKind, item.metadata, false, 1600);
            if (preview != null) {
                item.metadata = preview.metadata;
                item.metaLoaded = true;
                if (preview.bitmap != null && loupeLoadSeq.get() == seq) {
                    if (preview.isFullRes && !fullRes1to1Enabled) {
                        loupeCache.put(uriKey, preview.bitmap);
                    }
                    runOnUiThread(() -> {
                        if (loupeLoadSeq.get() == seq && !isFinishing() && !isDestroyed()) {
                            currentLoupeBitmap = preview.bitmap;
                            if (!zebraEnabled && peakingLevel == 0 && item.userRotationDeg == 0) {
                                releaseOverlayBitmap();
                                releaseRotatedBitmap();
                                loupeImage.setBitmapResetZoom(preview.bitmap);
                            } else {
                                applyLoupeDisplayBitmap(seq);
                            }
                            if (showHistogram) loupeHistogram.setBitmap(preview.bitmap);
                            tvLoupeResBadge.setText(preview.bitmap.getWidth() + "×" + preview.bitmap.getHeight()
                                    + (preview.isFullRes && !fullRes1to1Enabled ? "" : "…"));
                            tvLoupeResBadge.setTextColor(getColor(
                                    preview.isFullRes && !fullRes1to1Enabled ? R.color.sage_played : R.color.warm_amber));
                            refreshLoupeHud();
                            updateLoupeFaceOverlay();
                        }
                    });
                }
            }

            if (loupeLoadSeq.get() != seq) return;

            if (item.metadata != null && item.metadata.fullJpegOffset >= 0 && item.metadata.fullJpegLength > 0
                    && (fullRes1to1Enabled || preview == null || !preview.isFullRes)) {
                Cr3BitmapDecoder.DecodedPreview full = Cr3BitmapDecoder.decodePreviewForKind(
                        getContentResolver(), item.safUri, item.fileSize, item.mediaKind, item.metadata, true, targetMaxEdge);
                if (full != null && full.bitmap != null && loupeLoadSeq.get() == seq) {
                    if (!fullRes1to1Enabled) {
                        loupeCache.put(uriKey, full.bitmap);
                    }
                    runOnUiThread(() -> {
                        if (loupeLoadSeq.get() != seq && !isFinishing() && !isDestroyed()) {
                            if (fullRes1to1Enabled && !full.bitmap.isRecycled()) {
                                full.bitmap.recycle();
                            }
                            return;
                        }
                        if (fullRes1to1Enabled) {
                            release1to1Bitmap();
                            current1to1Bitmap = full.bitmap;
                        }
                        currentLoupeBitmap = full.bitmap;
                        if (!zebraEnabled && peakingLevel == 0 && item.userRotationDeg == 0) {
                            releaseOverlayBitmap();
                            releaseRotatedBitmap();
                            loupeImage.setBitmapPreserveZoom(full.bitmap);
                        } else {
                            applyLoupeDisplayBitmap(seq);
                        }
                        if (showHistogram) loupeHistogram.setBitmap(full.bitmap);
                        tvLoupeResBadge.setText(full.bitmap.getWidth() + "×" + full.bitmap.getHeight()
                                + (fullRes1to1Enabled ? " · 1:1" : ""));
                        tvLoupeResBadge.setTextColor(getColor(R.color.sage_played));
                        refreshLoupeHud();
                        updateLoupeFaceOverlay();
                        if (showFaceBoxes && (item.smartAnalysis == null
                                || item.smartAnalysis.primaryFaces == null
                                || item.smartAnalysis.primaryFaces.isEmpty())) {
                            detectFacesForCurrentLoupeAsync(false);
                        }
                    });
                    preloadLoupeNeighbors(index);
                } else if (full != null && full.bitmap != null && fullRes1to1Enabled && !full.bitmap.isRecycled()) {
                    full.bitmap.recycle();
                }
            } else if (loupeLoadSeq.get() == seq) {
                if (preview != null && preview.bitmap != null) {
                    loupeCache.put(uriKey, preview.bitmap);
                }
                runOnUiThread(() -> {
                    if (loupeLoadSeq.get() == seq && !isFinishing() && !isDestroyed()) {
                        String dim = (preview != null && preview.bitmap != null)
                                ? (preview.bitmap.getWidth() + "×" + preview.bitmap.getHeight())
                                : "標準預覽";
                        tvLoupeResBadge.setText(dim);
                        tvLoupeResBadge.setTextColor(getColor(
                                preview != null && preview.isFullRes ? R.color.sage_played : R.color.warm_sand));
                        if (showFaceBoxes && (item.smartAnalysis == null
                                || item.smartAnalysis.primaryFaces == null
                                || item.smartAnalysis.primaryFaces.isEmpty())) {
                            detectFacesForCurrentLoupeAsync(false);
                        }
                    }
                });
                preloadLoupeNeighbors(index);
            }
        });
    }

    private void applyLoupeDisplayBitmap(final int expectedSeq) {
        final Bitmap base = currentLoupeBitmap;
        final Cr3Item item = getCurrentLoupeItem();
        final int rotDeg = item != null ? item.userRotationDeg : 0;
        if (base == null || base.isRecycled()) {
            loupeImage.setBitmapResetZoom(null);
            return;
        }
        if (!zebraEnabled && peakingLevel == 0 && rotDeg == 0) {
            releaseOverlayBitmap();
            releaseRotatedBitmap();
            loupeImage.setBitmapPreserveZoom(base);
            updateLoupeFaceOverlay();
            return;
        }
        final int reqPeakingLevel = peakingLevel;
        final boolean useZebra = zebraEnabled;
        fullResExecutor.execute(() -> {
            if (loupeLoadSeq.get() != expectedSeq) return;
            Bitmap source = base;
            Bitmap rotatedTemp = null;
            if (rotDeg != 0) {
                Matrix m = new Matrix();
                m.postRotate(rotDeg);
                rotatedTemp = Bitmap.createBitmap(base, 0, 0, base.getWidth(), base.getHeight(), m, true);
                if (rotatedTemp != base) {
                    source = rotatedTemp;
                } else {
                    rotatedTemp = null;
                }
            }

            if (reqPeakingLevel > 0 || useZebra) {
                Bitmap overlay = reqPeakingLevel > 0
                        ? FocusPeakingHelper.createFocusPeakingPreview(source, reqPeakingLevel)
                        : HistogramView.createClippingPreview(source);
                if (rotatedTemp != null && !rotatedTemp.isRecycled()) {
                    rotatedTemp.recycle();
                }
                if (overlay == null) return;
                runOnUiThread(() -> {
                    boolean stillActive = reqPeakingLevel > 0
                            ? (peakingLevel == reqPeakingLevel)
                            : zebraEnabled;
                    if (loupeLoadSeq.get() != expectedSeq || !stillActive || isFinishing() || isDestroyed()) {
                        overlay.recycle();
                        return;
                    }
                    loupeImage.setBitmapPreserveZoom(overlay);
                    releaseOverlayBitmap();
                    releaseRotatedBitmap();
                    currentOverlayBitmap = overlay;
                    updateLoupeFaceOverlay();
                });
            } else {
                final Bitmap finalRot = rotatedTemp != null ? rotatedTemp : base;
                final boolean ownsRot = (rotatedTemp != null);
                runOnUiThread(() -> {
                    if (loupeLoadSeq.get() != expectedSeq || isFinishing() || isDestroyed()) {
                        if (ownsRot && !finalRot.isRecycled()) finalRot.recycle();
                        return;
                    }
                    loupeImage.setBitmapPreserveZoom(finalRot);
                    releaseOverlayBitmap();
                    releaseRotatedBitmap();
                    if (ownsRot) currentRotatedBitmap = finalRot;
                    updateLoupeFaceOverlay();
                    if (showFaceBoxes && rotDeg != 0 && item != null
                            && (item.smartAnalysis == null
                                || item.smartAnalysis.primaryFaces == null
                                || item.smartAnalysis.primaryFaces.isEmpty())) {
                        detectFacesForCurrentLoupeAsync(false);
                    }
                });
            }
        });
    }

    private void preloadLoupeNeighbors(int centerIndex) {
        final int[] offsets = lastLoupeStepDir >= 0
                ? new int[]{1, 2, 3, -1}
                : new int[]{-1, -2, -3, 1};
        final List<Cr3Item> toPreload = new ArrayList<>(offsets.length);
        for (int off : offsets) {
            int idx = centerIndex + off;
            if (idx >= 0 && idx < filteredItems.size()) {
                Cr3Item neighbor = filteredItems.get(idx);
                if (loupeCache.get(neighbor.safUri.toString()) == null) {
                    toPreload.add(neighbor);
                }
            }
        }
        if (toPreload.isEmpty()) return;
        for (final Cr3Item neighbor : toPreload) {
            preloadExecutor.execute(() -> {
                if (!isLoupeOpen() && !isCompareOpen()) return;
                String key = neighbor.safUri.toString();
                if (loupeCache.get(key) != null) return;
                Cr3BitmapDecoder.DecodedPreview res = Cr3BitmapDecoder.decodePreviewForKind(
                        getContentResolver(), neighbor.safUri, neighbor.fileSize, neighbor.mediaKind, neighbor.metadata, true, 3200);
                if (res != null) {
                    neighbor.metadata = res.metadata;
                    neighbor.metaLoaded = true;
                    if (res.bitmap != null) {
                        loupeCache.put(key, res.bitmap);
                    }
                }
            });
        }
    }

    // =========================================================================
    // A/B Side-by-Side Synced Compare Mode
    // =========================================================================

    private boolean isCompareOpen() {
        return compareOverlay != null && compareOverlay.getVisibility() == View.VISIBLE;
    }

    private void openCompareMode() {
        if (filteredItems.size() < 2) {
            Toast.makeText(this, "至少需要 2 張照片才能使用 A/B 並排對比", Toast.LENGTH_SHORT).show();
            return;
        }
        compareIndexA = currentLoupeIndex >= 0 ? currentLoupeIndex : 0;
        compareIndexB = (compareIndexA + 1 < filteredItems.size()) ? compareIndexA + 1 : compareIndexA - 1;
        compareOverlay.setVisibility(View.VISIBLE);
        updateCompareSyncUi();
        loadComparePane(true, compareIndexA);
        loadComparePane(false, compareIndexB);
    }

    private void closeCompareMode() {
        compareSeqA.incrementAndGet();
        compareSeqB.incrementAndGet();
        compareOverlay.setVisibility(View.GONE);
        compareImageA.setImageBitmap(null);
        compareImageB.setImageBitmap(null);
        if (isLoupeOpen()) refreshLoupeHud();
        gridAdapter.notifyDataSetChanged();
    }

    private void updateCompareSyncUi() {
        setChipStyle(btnCompareSyncToggle, compareSyncZoom);
        btnCompareSyncToggle.setText(compareSyncZoom ? "同步縮放：開" : "同步縮放：關");
    }

    private void stepComparePane(boolean isA, int delta) {
        int cur = isA ? compareIndexA : compareIndexB;
        int next = cur + delta;
        if (next < 0 || next >= filteredItems.size()) return;
        if (isA) {
            compareIndexA = next;
        } else {
            compareIndexB = next;
        }
        loadComparePane(isA, next);
    }

    private void toggleCompareSelection(boolean isA) {
        int idx = isA ? compareIndexA : compareIndexB;
        if (idx < 0 || idx >= filteredItems.size()) return;
        Cr3Item item = filteredItems.get(idx);
        item.selected = !item.selected;
        if (item.selected) item.rejected = false;
        store.saveSelected(item);
        refreshCompareHeaders();
        updateFilterAndCounters();
        if (!updateVisibleGridItem(idx)) gridAdapter.notifyDataSetChanged();
        if (isLoupeOpen()) refreshLoupeHud();
    }

    private void cycleCompareRating(boolean isA) {
        int idx = isA ? compareIndexA : compareIndexB;
        if (idx < 0 || idx >= filteredItems.size()) return;
        Cr3Item item = filteredItems.get(idx);
        item.rating = (item.rating + 1) % 6;
        store.saveRating(item);
        refreshCompareHeaders();
        updateFilterAndCounters();
        if (!updateVisibleGridItem(idx)) gridAdapter.notifyDataSetChanged();
    }

    private void setCompareRating(boolean isA, int rating) {
        int idx = isA ? compareIndexA : compareIndexB;
        if (idx < 0 || idx >= filteredItems.size()) return;
        Cr3Item item = filteredItems.get(idx);
        item.rating = (rating > 0 && item.rating == rating) ? 0 : rating;
        store.saveRating(item);
        refreshCompareHeaders();
        updateFilterAndCounters();
        if (!updateVisibleGridItem(idx)) gridAdapter.notifyDataSetChanged();
    }

    private void refreshCompareHeaders() {
        if (compareIndexA >= 0 && compareIndexA < filteredItems.size()) {
            Cr3Item a = filteredItems.get(compareIndexA);
            tvCompareTitleA.setText((compareActiveIsA ? "▶ A · " : "A · ") + a.displayName
                    + (a.rating > 0 ? " " + a.getStarString() : ""));
            tvCompareTitleA.setTextColor(getColor(compareActiveIsA ? R.color.warm_amber : R.color.ivory_text));
            btnCompareSelectA.setBackgroundResource(a.selected ? R.drawable.bg_btn_primary : R.drawable.bg_btn_secondary);
            btnCompareSelectA.setTextColor(getColor(a.selected ? R.color.vinyl_black : R.color.ivory_text));
            btnCompareSelectA.setText(a.selected ? "已選 A" : "選 A");
            tvCompareInfoA.setText(buildCompareInfoText(a));
            btnCompareStarA.setText(a.rating + "★");
        }
        if (compareIndexB >= 0 && compareIndexB < filteredItems.size()) {
            Cr3Item b = filteredItems.get(compareIndexB);
            tvCompareTitleB.setText((!compareActiveIsA ? "▶ B · " : "B · ") + b.displayName
                    + (b.rating > 0 ? " " + b.getStarString() : ""));
            tvCompareTitleB.setTextColor(getColor(!compareActiveIsA ? R.color.warm_amber : R.color.ivory_text));
            btnCompareSelectB.setBackgroundResource(b.selected ? R.drawable.bg_btn_primary : R.drawable.bg_btn_secondary);
            btnCompareSelectB.setTextColor(getColor(b.selected ? R.color.vinyl_black : R.color.ivory_text));
            btnCompareSelectB.setText(b.selected ? "已選 B" : "選 B");
            tvCompareInfoB.setText(buildCompareInfoText(b));
            btnCompareStarB.setText(b.rating + "★");
        }
    }

    private String buildCompareInfoText(Cr3Item item) {
        String exif = item.metadata != null ? item.metadata.shortExifSummary() : item.getFormattedSizeMb();
        if (item.smartAnalysis != null && item.smartAnalysis.detailSummary != null
                && !item.smartAnalysis.detailSummary.isEmpty()) {
            return exif + "\n" + item.smartAnalysis.detailSummary;
        }
        if (item.smartAnalysis != null && item.smartAnalysis.finalScore > 0) {
            return exif + "  ·  AI " + item.smartAnalysis.finalScore + " 分";
        }
        return exif;
    }

    private void loadComparePane(boolean isA, int index) {
        if (index < 0 || index >= filteredItems.size()) return;
        Cr3Item item = filteredItems.get(index);
        String key = item.safUri.toString();
        ZoomableImageView view = isA ? compareImageA : compareImageB;
        int seq = isA ? compareSeqA.incrementAndGet() : compareSeqB.incrementAndGet();
        refreshCompareHeaders();

        Bitmap cached = loupeCache.get(key);
        if (cached != null && !cached.isRecycled()) {
            view.setBitmapPreserveZoom(cached);
            return;
        }
        Bitmap thumb = thumbCache.get(key);
        if (thumb != null) view.setBitmapPreserveZoom(thumb);

        ExecutorService exec = isA ? fullResExecutor : preloadExecutor;
        exec.execute(() -> {
            Cr3BitmapDecoder.DecodedPreview res = Cr3BitmapDecoder.decodePreviewForKind(
                    getContentResolver(), item.safUri, item.fileSize, item.mediaKind, item.metadata, true, 2400);
            if (res != null && res.bitmap != null) {
                item.metadata = res.metadata;
                item.metaLoaded = true;
                loupeCache.put(key, res.bitmap);
                runOnUiThread(() -> {
                    int current = isA ? compareSeqA.get() : compareSeqB.get();
                    if (current == seq && isCompareOpen() && !isFinishing() && !isDestroyed()) {
                        view.setBitmapPreserveZoom(res.bitmap);
                        refreshCompareHeaders();
                    }
                });
            }
        });
    }

    private final class SimpleCompareInteraction implements ZoomableImageView.OnInteractionListener {
        private final boolean isA;

        SimpleCompareInteraction(boolean isA) {
            this.isA = isA;
        }

        @Override public void onSwipeNext() { compareActiveIsA = isA; stepComparePane(isA, 1); }
        @Override public void onSwipePrev() { compareActiveIsA = isA; stepComparePane(isA, -1); }
        @Override public void onSingleTap() { compareActiveIsA = isA; refreshCompareHeaders(); }
        @Override public void onZoomChanged(float scale) {}
        @Override public void onRightClick() { compareActiveIsA = isA; toggleCompareSelection(isA); }
        @Override public void onMiddleClick() {
            compareActiveIsA = isA;
            refreshCompareHeaders();
            toggleCompareSmartZoom(isA);
        }
        @Override public void onSideBack() { compareActiveIsA = isA; stepComparePane(isA, -1); }
        @Override public void onSideForward() { compareActiveIsA = isA; stepComparePane(isA, 1); }
    }

    // =========================================================================
    // Dark-Themed Progress Dialog (replaces deprecated ProgressDialog)
    // =========================================================================

    private static final class DarkProgressHandle {
        final AlertDialog dialog;
        final TextView tvMessage;
        final ProgressBar progressBar;

        DarkProgressHandle(AlertDialog dialog, TextView tvMessage, ProgressBar progressBar) {
            this.dialog = dialog;
            this.tvMessage = tvMessage;
            this.progressBar = progressBar;
        }

        void update(int done, int total, String message) {
            if (!dialog.isShowing()) return;
            tvMessage.setText(message);
            if (total > 0) {
                progressBar.setIndeterminate(false);
                progressBar.setMax(total);
                progressBar.setProgress(Math.min(done, total));
            }
        }

        void dismiss() {
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Exception ignored) {
            }
        }
    }

    private DarkProgressHandle showDarkProgressDialog(String title, String message, Runnable onCancel) {
        float d = getResources().getDisplayMetrics().density;
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackgroundColor(getColor(R.color.vinyl_charcoal));
        int pad = Math.round(20 * d);
        container.setPadding(pad, Math.round(16 * d), pad, Math.round(14 * d));

        TextView tvMsg = new TextView(this);
        tvMsg.setText(message);
        tvMsg.setTextColor(getColor(R.color.ivory_text));
        tvMsg.setTextSize(13f);
        container.addView(tvMsg);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setIndeterminate(true);
        pb.setProgressTintList(ColorStateList.valueOf(getColor(R.color.warm_amber)));
        pb.setIndeterminateTintList(ColorStateList.valueOf(getColor(R.color.warm_amber)));
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = Math.round(14 * d);
        container.addView(pb, pbLp);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(container)
                .setCancelable(onCancel != null);

        if (onCancel != null) {
            builder.setNegativeButton("取消", (dlg, w) -> onCancel.run());
            builder.setOnCancelListener(dlg -> onCancel.run());
        }

        AlertDialog dialog = builder.create();
        dialog.show();
        return new DarkProgressHandle(dialog, tvMsg, pb);
    }

    // =========================================================================
    // Lossless JPG Export to Android Gallery (Pictures/CR3Bridge)
    // =========================================================================

    private void runJpgExport(List<Cr3Item> items) {
        if (items == null || items.isEmpty()) {
            Toast.makeText(this, "請至少勾選 1 張照片", Toast.LENGTH_SHORT).show();
            return;
        }

        float d = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(getColor(R.color.vinyl_charcoal));
        int pad = Math.round(18 * d);
        box.setPadding(pad, pad, pad, Math.round(8 * d));

        TextView desc = new TextView(this);
        desc.setText("將匯出 " + items.size() + " 張全尺寸 JPG（3 執行緒平行，自動保留手動旋轉）");
        desc.setTextColor(getColor(R.color.warm_sand));
        desc.setTextSize(12f);
        box.addView(desc);

        EditText etFolder = new EditText(this);
        etFolder.setHint("選填場次資料夾名（留空存入 Pictures/RawBridge）");
        etFolder.setHintTextColor(getColor(R.color.muted_ash));
        etFolder.setTextColor(getColor(R.color.ivory_text));
        etFolder.setText(store.getLastExportFolder());
        etFolder.setSingleLine(true);
        LinearLayout.LayoutParams lpEt = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpEt.topMargin = Math.round(10 * d);
        box.addView(etFolder, lpEt);

        new AlertDialog.Builder(this)
                .setTitle("匯出 JPG 到相簿")
                .setView(box)
                .setNegativeButton("取消", null)
                .setPositiveButton("開始匯出", (dlg, w) -> {
                    String sessionName = etFolder.getText() != null ? etFolder.getText().toString().trim() : "";
                    store.setLastExportFolder(sessionName);
                    startJpgExportWorker(items, sessionName);
                })
                .show();
    }

    private void startJpgExportWorker(List<Cr3Item> items, String sessionName) {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        DarkProgressHandle progress = showDarkProgressDialog(
                "匯出全尺寸 JPG 到相簿",
                "準備中 0 / " + items.size(),
                () -> cancelled.set(true));

        new Thread(() -> {
            JpgExporter.ExportResult res = JpgExporter.exportItemsToGallery(
                    getApplicationContext(),
                    items,
                    sessionName,
                    cancelled,
                    (done, total, fileName) -> runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            progress.update(done, total, "匯出中 " + done + " / " + total + " · " + fileName);
                        }
                    }));

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                progress.dismiss();
                if (!res.touchedItems.isEmpty()) {
                    store.saveExportedJpgBatch(res.touchedItems);
                }
                if (isLoupeOpen()) refreshLoupeHud();
                if (res.cancelled) {
                    Toast.makeText(MainActivity.this,
                            "已取消（已匯出 " + res.exportedCount + " 張，略過 " + res.skippedCount + " 張）",
                            Toast.LENGTH_LONG).show();
                } else if (res.failedCount == 0) {
                    Toast.makeText(MainActivity.this,
                            "已匯出 " + res.exportedCount + " 張 JPG 至 " + res.targetFolderLabel
                                    + (res.skippedCount > 0 ? "（略過 " + res.skippedCount + " 張已存在）" : ""),
                            Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this,
                            "完成：成功 " + res.exportedCount + "、略過 " + res.skippedCount
                                    + "、失敗 " + res.failedCount + "（" + res.lastError + "）",
                            Toast.LENGTH_LONG).show();
                }
            });
        }, "JpgExporter").start();
    }

    @Override
    public void onBackPressed() {
        if (isCompareOpen()) {
            closeCompareMode();
            return;
        }
        if (isLoupeOpen()) {
            closeLoupe();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (!hasWindowFocus()) {
            return super.dispatchKeyEvent(event);
        }

        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                isShiftDown = true;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                isShiftDown = false;
            }
            return super.dispatchKeyEvent(event);
        }

        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event);
        }

        boolean ctrl = event.isCtrlPressed();
        boolean shift = event.isShiftPressed();
        isShiftDown = shift;

        // Global shortcuts
        if (ctrl && keyCode == KeyEvent.KEYCODE_O) {
            launchSafFolderPicker();
            return true;
        }
        if (ctrl && keyCode == KeyEvent.KEYCODE_I) {
            openSmartCullDialog();
            return true;
        }
        if (ctrl && (keyCode == KeyEvent.KEYCODE_E || keyCode == KeyEvent.KEYCODE_ENTER)) {
            openSendDialog();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_H || (shift && keyCode == KeyEvent.KEYCODE_SLASH)) {
            showShortcutsDialog();
            return true;
        }

        if (isCompareOpen()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_ESCAPE:
                case KeyEvent.KEYCODE_C:
                    closeCompareMode();
                    return true;
                case KeyEvent.KEYCODE_TAB:
                    compareActiveIsA = !compareActiveIsA;
                    refreshCompareHeaders();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    stepComparePane(compareActiveIsA, -1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    stepComparePane(compareActiveIsA, 1);
                    return true;
                case KeyEvent.KEYCODE_Q:
                    compareActiveIsA = true;
                    stepComparePane(true, -1);
                    return true;
                case KeyEvent.KEYCODE_W:
                    compareActiveIsA = true;
                    stepComparePane(true, 1);
                    return true;
                case KeyEvent.KEYCODE_E:
                    compareActiveIsA = false;
                    stepComparePane(false, -1);
                    return true;
                case KeyEvent.KEYCODE_R:
                    compareActiveIsA = false;
                    stepComparePane(false, 1);
                    return true;
                case KeyEvent.KEYCODE_SPACE:
                case KeyEvent.KEYCODE_P:
                    toggleCompareSelection(compareActiveIsA);
                    return true;
                case KeyEvent.KEYCODE_X: {
                    int idx = compareActiveIsA ? compareIndexA : compareIndexB;
                    if (idx >= 0 && idx < filteredItems.size()) {
                        toggleItemRejected(filteredItems.get(idx), idx);
                    }
                    return true;
                }
                case KeyEvent.KEYCODE_Z:
                    toggleCompareSmartZoom(compareActiveIsA);
                    return true;
                case KeyEvent.KEYCODE_S:
                    compareSyncZoom = !compareSyncZoom;
                    updateCompareSyncUi();
                    return true;
                default: {
                    int rating = keyToRating(keyCode);
                    if (rating >= 0) {
                        setCompareRating(compareActiveIsA, rating);
                        return true;
                    }
                    break;
                }
            }
            return super.dispatchKeyEvent(event);
        }

        if (isLoupeOpen()) {
            float cx = loupeImage.getWidth() * 0.5f;
            float cy = loupeImage.getHeight() * 0.5f;
            boolean zoomed = loupeImage.getRelativeZoom() > 1.05f;

            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (zoomed && shift) {
                        loupeImage.panBy(180f, 0f);
                    } else {
                        stepLoupe(-1);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (zoomed && shift) {
                        loupeImage.panBy(-180f, 0f);
                    } else {
                        stepLoupe(1);
                    }
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    if (zoomed) {
                        loupeImage.panBy(0f, 160f);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (zoomed) {
                        loupeImage.panBy(0f, -160f);
                        return true;
                    }
                    break;
                case KeyEvent.KEYCODE_W:
                    if (zoomed) {
                        loupeImage.panBy(0f, 180f);
                    }
                    return true;
                case KeyEvent.KEYCODE_S:
                    if (zoomed) {
                        loupeImage.panBy(0f, -180f);
                    }
                    return true;
                case KeyEvent.KEYCODE_A:
                    if (zoomed) {
                        loupeImage.panBy(180f, 0f);
                    } else {
                        stepLoupe(-1);
                    }
                    return true;
                case KeyEvent.KEYCODE_D:
                    if (zoomed) {
                        loupeImage.panBy(-180f, 0f);
                    } else {
                        stepLoupe(1);
                    }
                    return true;
                case KeyEvent.KEYCODE_Z:
                    toggleLoupeSmartZoom();
                    return true;
                case KeyEvent.KEYCODE_F:
                    cycleFocusPeaking();
                    return true;
                case KeyEvent.KEYCODE_V:
                    toggleFullRes1to1();
                    return true;
                case KeyEvent.KEYCODE_O:
                    zebraEnabled = !zebraEnabled;
                    if (zebraEnabled) peakingLevel = 0;
                    updateLoupeToolButtons();
                    applyLoupeDisplayBitmap(loupeLoadSeq.get());
                    return true;
                case KeyEvent.KEYCODE_B:
                    bwPreviewEnabled = !bwPreviewEnabled;
                    loupeImage.setColorFilter(bwPreviewEnabled ? bwColorFilter : null);
                    updateLoupeToolButtons();
                    return true;
                case KeyEvent.KEYCODE_RIGHT_BRACKET:
                    rotateCurrentLoupeItem(90);
                    return true;
                case KeyEvent.KEYCODE_LEFT_BRACKET:
                    rotateCurrentLoupeItem(-90);
                    return true;
                case KeyEvent.KEYCODE_EQUALS:
                case KeyEvent.KEYCODE_PLUS:
                case KeyEvent.KEYCODE_NUMPAD_ADD:
                    loupeImage.zoomBy(1.3f, cx, cy);
                    return true;
                case KeyEvent.KEYCODE_MINUS:
                case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                    loupeImage.zoomBy(1f / 1.3f, cx, cy);
                    return true;
                case KeyEvent.KEYCODE_R:
                    loupeFaceCycleIndex = -1;
                    loupeImage.resetZoom();
                    updateLoupeFaceOverlay();
                    return true;
                case KeyEvent.KEYCODE_SPACE:
                case KeyEvent.KEYCODE_P:
                    toggleCurrentLoupeSelection(false);
                    return true;
                case KeyEvent.KEYCODE_X:
                    toggleCurrentLoupeReject(false);
                    return true;
                case KeyEvent.KEYCODE_U: {
                    Cr3Item item = getCurrentLoupeItem();
                    if (item != null && (item.selected || item.rejected)) {
                        item.selected = false;
                        item.rejected = false;
                        store.saveSelected(item);
                        refreshLoupeHud();
                        updateFilterAndCounters();
                        gridAdapter.notifyDataSetChanged();
                        if (showFilmstrip) refreshLoupeFilmstrip();
                    }
                    return true;
                }
                case KeyEvent.KEYCODE_I:
                case KeyEvent.KEYCODE_TAB:
                    toggleLoupeHud();
                    return true;
                case KeyEvent.KEYCODE_C:
                    openCompareMode();
                    return true;
                case KeyEvent.KEYCODE_N:
                    autoAdvance = !autoAdvance;
                    store.setAutoAdvance(autoAdvance);
                    updateLoupeToolButtons();
                    Toast.makeText(this, autoAdvance ? "已開啟自動跳下一張" : "已關閉自動跳下一張", Toast.LENGTH_SHORT).show();
                    return true;
                case KeyEvent.KEYCODE_ESCAPE:
                case KeyEvent.KEYCODE_DEL:
                case KeyEvent.KEYCODE_G:
                    closeLoupe();
                    return true;
                default: {
                    int rating = keyToRating(keyCode);
                    if (rating >= 0) {
                        setLoupeItemRating(rating);
                        return true;
                    }
                    break;
                }
            }
            return super.dispatchKeyEvent(event);
        }

        // Grid View keyboard shortcuts
        if (ctrl && keyCode == KeyEvent.KEYCODE_A) {
            selectAllFiltered();
            return true;
        }
        if (ctrl && keyCode == KeyEvent.KEYCODE_D) {
            clearAllSelection();
            return true;
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_F1:
                setFilterMode(FilterMode.ALL);
                return true;
            case KeyEvent.KEYCODE_F2:
                setFilterMode(FilterMode.SELECTED);
                return true;
            case KeyEvent.KEYCODE_F3:
                setFilterMode(FilterMode.STAR_1);
                return true;
            case KeyEvent.KEYCODE_F4:
                setFilterMode(FilterMode.STAR_3);
                return true;
            case KeyEvent.KEYCODE_F5:
                setFilterMode(FilterMode.STAR_5);
                return true;
            case KeyEvent.KEYCODE_F6:
                setFilterMode(FilterMode.UNSENT);
                return true;
            case KeyEvent.KEYCODE_F7:
                setFilterMode(FilterMode.SMART_PICK);
                return true;
            case KeyEvent.KEYCODE_F8:
                setFilterMode(FilterMode.SMART_FLAG);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                moveGridFocus(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                moveGridFocus(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                moveGridFocus(-gridCols);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                moveGridFocus(gridCols);
                return true;
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (focusedGridIndex >= 0 && focusedGridIndex < filteredItems.size()) {
                    openLoupe(focusedGridIndex);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_X:
                if (focusedGridIndex >= 0 && focusedGridIndex < filteredItems.size()) {
                    toggleItemRejected(filteredItems.get(focusedGridIndex), focusedGridIndex);
                    return true;
                }
                break;
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_P:
                if (focusedGridIndex >= 0 && focusedGridIndex < filteredItems.size()) {
                    if (shift && lastSelectedGridIndex >= 0) {
                        selectGridRange(lastSelectedGridIndex, focusedGridIndex);
                    } else {
                        Cr3Item item = filteredItems.get(focusedGridIndex);
                        item.selected = !item.selected;
                        if (item.selected) item.rejected = false;
                        lastSelectedGridIndex = focusedGridIndex;
                        store.saveSelected(item);
                        updateFilterAndCounters();
                        if (!updateVisibleGridItem(focusedGridIndex)) {
                            gridAdapter.notifyDataSetChanged();
                        }
                    }
                    return true;
                }
                break;
            default: {
                int rating = keyToRating(keyCode);
                if (rating >= 0 && focusedGridIndex >= 0 && focusedGridIndex < filteredItems.size()) {
                    applyRatingToItem(filteredItems.get(focusedGridIndex), rating);
                    return true;
                }
                break;
            }
        }

        return super.dispatchKeyEvent(event);
    }

    private int keyToRating(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_0:
            case KeyEvent.KEYCODE_NUMPAD_0:
                return 0;
            case KeyEvent.KEYCODE_1:
            case KeyEvent.KEYCODE_NUMPAD_1:
                return 1;
            case KeyEvent.KEYCODE_2:
            case KeyEvent.KEYCODE_NUMPAD_2:
                return 2;
            case KeyEvent.KEYCODE_3:
            case KeyEvent.KEYCODE_NUMPAD_3:
                return 3;
            case KeyEvent.KEYCODE_4:
            case KeyEvent.KEYCODE_NUMPAD_4:
                return 4;
            case KeyEvent.KEYCODE_5:
            case KeyEvent.KEYCODE_NUMPAD_5:
                return 5;
            default:
                return -1;
        }
    }

    private void moveGridFocus(int delta) {
        if (filteredItems.isEmpty()) return;
        int prev = focusedGridIndex;
        if (focusedGridIndex < 0) {
            focusedGridIndex = 0;
        } else {
            int next = focusedGridIndex + delta;
            if (next < 0) next = 0;
            if (next >= filteredItems.size()) next = filteredItems.size() - 1;
            focusedGridIndex = next;
        }
        gridPhotos.smoothScrollToPosition(focusedGridIndex);
        boolean u1 = (prev < 0) || updateVisibleGridItem(prev);
        boolean u2 = updateVisibleGridItem(focusedGridIndex);
        if (!u1 || !u2) {
            gridAdapter.notifyDataSetChanged();
        }
    }

    private void showShortcutsDialog() {
        String msg =
                "【滑鼠 / 觸控板】\n"
                + "• 縮圖頁右鍵點擊：直接勾選 / 取消選取該張\n"
                + "• 縮圖頁 Shift + 點擊 / Space：區間連選\n"
                + "• 縮圖頁左鍵點擊：進入大圖對焦模式\n"
                + "• 大圖滾輪：以游標為中心縮放 (Shift+滾輪=上下張)\n"
                + "• 大圖中鍵點擊：快速切換 1.0x ↔ 2.5x（有人臉自動對準眼睛）\n"
                + "• 大圖右鍵點擊：勾選 / 取消選入 LR\n"
                + "• 滑鼠側鍵 (前進/後退)：切換上下張\n"
                + "• 放大狀態左鍵拖曳：平移畫面看準焦\n\n"
                + "【鍵盤快捷鍵 — 縮圖頁】\n"
                + "• 方向鍵 ↑↓←→：移動選框\n"
                + "• Enter：開啟大圖檢查對焦\n"
                + "• Space / P：勾選 / 取消選入 LR（Shift+Space 區間連選）\n"
                + "• 0 ～ 5：設定星等評分\n"
                + "• Ctrl + A / Ctrl + D：全選目前篩選 / 清除勾選\n"
                + "• F1 ～ F8：切換篩選（全部/已選/★1+/★3+/★5/未送/優選/異常）\n\n"
                + "【鍵盤快捷鍵 — 大圖對焦】\n"
                + "• ← / →（或 A / D）：上下張（放大時 A/D 平移）\n"
                + "• Z：切換 1.0x ↔ 2.5x（多人合照輪流跳看每個人眼），+ / - 細調，R 重設\n"
                + "• F：對焦峰值（關 → 標準 → 高靈敏）   • O：過曝斑馬紋\n"
                + "• V：切換 1:1 原尺寸驗焦（最高 8192px）\n"
                + "• B：黑白構圖預覽   • [ / ]：向左 / 向右旋轉 90°\n"
                + "• W A S D / 方向鍵（含 Shift+左右）：放大後平移\n"
                + "• Space / P：勾選入 LR   • X：標記淘汰   • U：取消標記\n"
                + "• 0 ～ 5：評分，I / Tab：隱藏顯示資訊列\n"
                + "• Esc / Backspace / G：返回縮圖頁\n"
                + "• C：A/B 並排同步對比   • N：開關自動跳下一張\n\n"
                + "【A/B 並排對比】\n"
                + "• Tab：切換目前控制欄 A / B\n"
                + "• ← / →：切換目前欄上下張   • Q/W：換 A  E/R：換 B\n"
                + "• Space / P：勾選目前欄   • 0–5：評分目前欄\n"
                + "• Z：切換 2.5x（自動對準人眼）   • S：開關同步縮放\n\n"
                + "【全域】\n"
                + "• Ctrl + O：開啟記憶卡   • Ctrl + I：智慧挑片\n"
                + "• Ctrl + E：送到 LR     • H / ?：本說明\n\n"
                + "目前滑鼠側鍵：" + mouseSideAction.displayName;

        new AlertDialog.Builder(this)
                .setTitle("滑鼠與鍵盤操作說明")
                .setMessage(msg)
                .setNeutralButton("自訂滑鼠側鍵", (d, w) -> showMouseSideActionDialog())
                .setPositiveButton("知道了", null)
                .show();
    }

    // =========================================================================
    // Batch Send Dialog & Active Queue
    // =========================================================================

    private List<Cr3Item> getSelectedItems() {
        List<Cr3Item> list = new ArrayList<>();
        for (Cr3Item item : allItems) {
            if (item.selected) list.add(item);
        }
        return list;
    }

    private void openSendDialog() {
        if (allItems.isEmpty()) {
            Toast.makeText(this, "請先開啟記憶卡資料夾", Toast.LENGTH_SHORT).show();
            return;
        }

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_send_lr, null);
        TextView tvSummary = dialogView.findViewById(R.id.tvDialogSummary);
        TextView tvLrStatus = dialogView.findViewById(R.id.tvLrStatus);
        TextView btnQuickPick3Star = dialogView.findViewById(R.id.btnQuickPick3Star);
        TextView btnQuickPickUnsent = dialogView.findViewById(R.id.btnQuickPickUnsent);

        RadioGroup rgTransfer = dialogView.findViewById(R.id.rgTransferMode);
        RadioButton rbZeroCopy = dialogView.findViewById(R.id.rbZeroCopy);
        RadioButton rbCacheCopy = dialogView.findViewById(R.id.rbCacheCopy);

        RadioGroup rgDispatch = dialogView.findViewById(R.id.rgDispatchMode);
        RadioButton rbLrDirect = dialogView.findViewById(R.id.rbLrDirect);
        RadioButton rbSingleQueue = dialogView.findViewById(R.id.rbSingleQueue);
        RadioButton rbChooser = dialogView.findViewById(R.id.rbChooser);

        RadioGroup rgBatch = dialogView.findViewById(R.id.rgBatchSize);
        RadioButton rbBatch5 = dialogView.findViewById(R.id.rbBatch5);
        RadioButton rbBatch10 = dialogView.findViewById(R.id.rbBatch10);
        RadioButton rbBatch20 = dialogView.findViewById(R.id.rbBatch20);
        RadioButton rbBatchAll = dialogView.findViewById(R.id.rbBatchAll);

        TextView tvCacheInfo = dialogView.findViewById(R.id.tvCacheInfo);
        TextView btnClearCache = dialogView.findViewById(R.id.btnClearCache);
        TextView btnExportJpgSelected = dialogView.findViewById(R.id.btnExportJpgSelected);

        Runnable refreshDialogSummary = () -> {
            List<Cr3Item> sel = getSelectedItems();
            long bytes = 0L;
            for (Cr3Item item : sel) bytes += item.fileSize;
            tvSummary.setText(String.format(Locale.US, "已勾選 %d 張照片（約 %.1f MB）",
                    sel.size(), bytes / (1024.0 * 1024.0)));
        };
        refreshDialogSummary.run();

        boolean lrInstalled = LightroomSender.isLightroomInstalled(this);
        tvLrStatus.setText(lrInstalled
                ? "已偵測到 Adobe Lightroom Mobile (com.adobe.lrmobile)"
                : "未偵測到 Lightroom，將自動改用系統分享選單");
        tvLrStatus.setTextColor(getColor(lrInstalled ? R.color.sage_played : R.color.warm_amber));

        if (store.getTransferMode() == RatingStore.TransferMode.CACHE_COPY) {
            rbCacheCopy.setChecked(true);
        } else {
            rbZeroCopy.setChecked(true);
        }

        RatingStore.DispatchMode savedDispatch = store.getDispatchMode();
        if (savedDispatch == RatingStore.DispatchMode.SINGLE_QUEUE) {
            rbSingleQueue.setChecked(true);
        } else if (savedDispatch == RatingStore.DispatchMode.CHOOSER) {
            rbChooser.setChecked(true);
        } else {
            rbLrDirect.setChecked(true);
        }

        int savedBatch = store.getBatchSize();
        if (savedBatch == 5) rbBatch5.setChecked(true);
        else if (savedBatch == 20) rbBatch20.setChecked(true);
        else if (savedBatch == 0) rbBatchAll.setChecked(true);
        else rbBatch10.setChecked(true);

        Runnable refreshCacheInfo = () -> {
            double lrMb = LightroomSender.getCacheSizeBytes(this) / (1024.0 * 1024.0);
            double thumbMb = diskThumbCache.getCacheSizeBytes() / (1024.0 * 1024.0);
            tvCacheInfo.setText(String.format(Locale.US, "暫存：LR %.1f MB · 縮圖 %.1f MB", lrMb, thumbMb));
        };
        refreshCacheInfo.run();

        btnClearCache.setOnClickListener(v -> {
            LightroomSender.clearCache(this);
            diskThumbCache.clear();
            refreshCacheInfo.run();
            Toast.makeText(this, "已清空 LR 與磁碟縮圖快取", Toast.LENGTH_SHORT).show();
        });

        TextView btnClearHistory = dialogView.findViewById(R.id.btnClearHistory);
        btnClearHistory.setText("清除歷史評分 / AI 快取紀錄（" + store.getHistoryKeyCount() + " 筆）");
        btnClearHistory.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("清除歷史紀錄")
                .setMessage("確定要清除所有已儲存的星等、勾選、已送 LR、已存 JPG 與 AI 分析結果嗎？（排序與操作偏好會保留）")
                .setNegativeButton("取消", null)
                .setPositiveButton("確定清除", (d, w) -> {
                    int removed = store.clearAllPhotoHistory();
                    for (Cr3Item item : allItems) {
                        item.rating = 0;
                        item.selected = false;
                        item.sentToLr = false;
                        item.exportedJpg = false;
                        item.smartAnalysis = null;
                    }
                    btnClearHistory.setText("清除歷史評分 / AI 快取紀錄（0 筆）");
                    refreshDialogSummary.run();
                    updateFilterAndCounters();
                    gridAdapter.notifyDataSetChanged();
                    if (isLoupeOpen()) refreshLoupeHud();
                    Toast.makeText(this, "已清除 " + removed + " 筆歷史紀錄", Toast.LENGTH_SHORT).show();
                })
                .show());

        btnQuickPick3Star.setOnClickListener(v -> {
            int count = 0;
            List<Cr3Item> changed = new ArrayList<>();
            for (Cr3Item item : allItems) {
                boolean pick = item.rating >= 3;
                if (item.selected != pick) {
                    item.selected = pick;
                    if (pick) item.rejected = false;
                    changed.add(item);
                }
                if (pick) count++;
            }
            store.saveSelectedBatch(changed);
            refreshDialogSummary.run();
            updateFilterAndCounters();
            gridAdapter.notifyDataSetChanged();
            if (isLoupeOpen()) refreshLoupeHud();
            Toast.makeText(this, "已改選全部 ≥3★ 共 " + count + " 張", Toast.LENGTH_SHORT).show();
        });

        btnQuickPickUnsent.setOnClickListener(v -> {
            List<Cr3Item> changed = new ArrayList<>();
            for (Cr3Item item : allItems) {
                if (item.selected && item.sentToLr) {
                    item.selected = false;
                    changed.add(item);
                }
            }
            store.saveSelectedBatch(changed);
            refreshDialogSummary.run();
            updateFilterAndCounters();
            gridAdapter.notifyDataSetChanged();
            if (isLoupeOpen()) refreshLoupeHud();
            Toast.makeText(this, "已剔除 " + changed.size() + " 張已送出照片", Toast.LENGTH_SHORT).show();
        });

        AlertDialog sendDialog = new AlertDialog.Builder(this)
                .setTitle("匯入 Adobe Lightroom")
                .setView(dialogView)
                .setNegativeButton("取消", null)
                .setPositiveButton("開始送到 LR", (dialog, which) -> {
                    List<Cr3Item> selected = getSelectedItems();
                    if (selected.isEmpty()) {
                        Toast.makeText(this, "請至少勾選 1 張照片", Toast.LENGTH_SHORT).show();
                        return;
                    }

                    RatingStore.TransferMode tMode = rgTransfer.getCheckedRadioButtonId() == R.id.rbCacheCopy
                            ? RatingStore.TransferMode.CACHE_COPY
                            : RatingStore.TransferMode.ZERO_COPY;

                    RatingStore.DispatchMode dMode;
                    int dChecked = rgDispatch.getCheckedRadioButtonId();
                    if (dChecked == R.id.rbSingleQueue) dMode = RatingStore.DispatchMode.SINGLE_QUEUE;
                    else if (dChecked == R.id.rbChooser) dMode = RatingStore.DispatchMode.CHOOSER;
                    else dMode = RatingStore.DispatchMode.LR_DIRECT;

                    int bSize = 10;
                    int bChecked = rgBatch.getCheckedRadioButtonId();
                    if (bChecked == R.id.rbBatch5) bSize = 5;
                    else if (bChecked == R.id.rbBatch20) bSize = 20;
                    else if (bChecked == R.id.rbBatchAll) bSize = 0;

                    store.setTransferMode(tMode);
                    store.setDispatchMode(dMode);
                    store.setBatchSize(bSize);

                    startSendQueue(selected, tMode, dMode, bSize);
                })
                .create();

        btnExportJpgSelected.setOnClickListener(v -> {
            List<Cr3Item> selected = getSelectedItems();
            if (selected.isEmpty()) {
                Toast.makeText(this, "請至少勾選 1 張照片", Toast.LENGTH_SHORT).show();
                return;
            }
            sendDialog.dismiss();
            runJpgExport(selected);
        });

        sendDialog.show();
    }

    private void startSendQueue(
            List<Cr3Item> items,
            RatingStore.TransferMode transferMode,
            RatingStore.DispatchMode dispatchMode,
            int batchSize) {

        activeQueue.clear();
        activeQueue.addAll(items);
        queueSentCount = 0;
        queueTransferMode = transferMode;
        queueDispatchMode = dispatchMode;
        queueBatchSize = (dispatchMode == RatingStore.DispatchMode.SINGLE_QUEUE)
                ? 1
                : (batchSize <= 0 ? items.size() : batchSize);

        dispatchNextQueueBatch();
    }

    private void dispatchNextQueueBatch() {
        if (queueSentCount >= activeQueue.size()) {
            clearQueue();
            return;
        }
        int end = Math.min(activeQueue.size(), queueSentCount + queueBatchSize);
        List<Cr3Item> batch = new ArrayList<>(activeQueue.subList(queueSentCount, end));

        final DarkProgressHandle progressHandle;
        if (queueTransferMode == RatingStore.TransferMode.CACHE_COPY) {
            progressHandle = showDarkProgressDialog(
                    "正在準備本批檔案",
                    "複製中 0 / " + batch.size(),
                    null);
        } else {
            progressHandle = null;
        }

        new Thread(() -> {
            try {
                ArrayList<Uri> uris = LightroomSender.prepareBatchUris(
                        MainActivity.this,
                        batch,
                        queueTransferMode,
                        (done, total, fileName) -> {
                            if (progressHandle != null) {
                                runOnUiThread(() -> {
                                    if (!isFinishing() && !isDestroyed()) {
                                        progressHandle.update(done, total,
                                                "暫存複製 " + done + " / " + total + "：" + fileName);
                                    }
                                });
                            }
                        });

                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (progressHandle != null) progressHandle.dismiss();
                    try {
                        LightroomSender.sendUris(MainActivity.this, uris, queueDispatchMode);
                        for (Cr3Item item : batch) {
                            item.sentToLr = true;
                        }
                        store.saveSentBatch(batch);
                        queueSentCount = end;
                        updateQueueBar();
                        updateFilterAndCounters();
                        gridAdapter.notifyDataSetChanged();
                        if (isLoupeOpen()) refreshLoupeHud();
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this,
                                "開啟 Lightroom 失敗：" + e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (progressHandle != null) progressHandle.dismiss();
                    Toast.makeText(MainActivity.this,
                            "準備檔案失敗：" + e.getMessage(),
                            Toast.LENGTH_LONG).show();
                });
            }
        }, "LrSender").start();
    }

    private void updateQueueBar() {
        if (activeQueue.isEmpty() || queueSentCount >= activeQueue.size()) {
            if (!activeQueue.isEmpty() && queueSentCount >= activeQueue.size()) {
                Toast.makeText(this,
                        "已完成送出全部 " + activeQueue.size() + " 張照片至 Lightroom！",
                        Toast.LENGTH_LONG).show();
                activeQueue.clear();
                queueSentCount = 0;
            }
            queueBar.setVisibility(View.GONE);
            return;
        }

        int nextEnd = Math.min(activeQueue.size(), queueSentCount + queueBatchSize);
        tvQueueStatus.setText("佇列進度：已送 " + queueSentCount + " / " + activeQueue.size()
                + " 張（待送第 " + (queueSentCount + 1) + "–" + nextEnd + " 張）");
        btnQueueNext.setText("送出下一批 (" + (nextEnd - queueSentCount) + " 張)");
        queueBar.setVisibility(View.VISIBLE);
    }

    private void clearQueue() {
        activeQueue.clear();
        queueSentCount = 0;
        queueBar.setVisibility(View.GONE);
    }

    // =========================================================================
    // Grid Adapter (Midnight Vinyl Sleeve Cards)
    // =========================================================================

    private boolean updateVisibleGridItem(int position) {
        if (gridPhotos == null || position < 0 || position >= filteredItems.size()) return false;
        int first = gridPhotos.getFirstVisiblePosition();
        int last = gridPhotos.getLastVisiblePosition();
        if (position < first || position > last) return false;
        View child = gridPhotos.getChildAt(position - first);
        if (child == null || !(child.getTag() instanceof ViewHolder)) return false;
        bindGridHolder((ViewHolder) child.getTag(), position);
        return true;
    }

    private void bindGridHolder(ViewHolder holder, int position) {
        holder.boundPosition = position;
        ViewGroup.LayoutParams tlp = holder.thumbContainer.getLayoutParams();
        int targetH = Math.round(Math.max(120, gridColWidthPx - gridCardInnerPadPx) * 2f / 3f);
        if (tlp.height != targetH) {
            tlp.height = targetH;
            holder.thumbContainer.setLayoutParams(tlp);
        }

        Cr3Item item = filteredItems.get(position);
        String uriKey = item.safUri.toString();
        boolean isFocused = (position == focusedGridIndex);

        if (isFocused && item.selected) {
            holder.cardContainer.setBackgroundResource(R.drawable.bg_card_selected_focused);
        } else if (isFocused) {
            holder.cardContainer.setBackgroundResource(R.drawable.bg_card_focused);
        } else if (item.selected) {
            holder.cardContainer.setBackgroundResource(R.drawable.bg_card_selected);
        } else {
            holder.cardContainer.setBackgroundResource(R.drawable.bg_card);
        }

        holder.tvSelectBadge.setBackgroundResource(
                item.selected ? R.drawable.bg_badge_check : R.drawable.bg_badge_uncheck);
        holder.tvSelectBadge.setTextColor(getColor(
                item.selected ? R.color.vinyl_black : R.color.ivory_text));
        holder.tvSelectBadge.setText(item.selected ? "✓" : "");
        holder.ivThumb.setAlpha(item.rejected ? 0.35f : 1.0f);
        holder.tvRejectBadge.setVisibility(item.rejected ? View.VISIBLE : View.GONE);
        holder.tvSentBadge.setVisibility(!item.rejected && item.sentToLr ? View.VISIBLE : View.GONE);

        if (item.smartAnalysis != null && item.smartAnalysis.shortTag != null
                && !item.smartAnalysis.shortTag.isEmpty()) {
            holder.tvSmartBadge.setVisibility(View.VISIBLE);
            holder.tvSmartBadge.setText(item.smartAnalysis.shortTag);
            if (item.isSmartRecommended()) {
                holder.tvSmartBadge.setBackgroundResource(R.drawable.bg_badge_smart_pick);
                holder.tvSmartBadge.setTextColor(getColor(R.color.warm_amber));
            } else {
                holder.tvSmartBadge.setBackgroundResource(R.drawable.bg_badge_smart_warn);
                holder.tvSmartBadge.setTextColor(getColor(R.color.terracotta_red));
            }
        } else {
            holder.tvSmartBadge.setVisibility(View.GONE);
        }

        if (item.smartAnalysis != null && item.smartAnalysis.burstSize >= 2
                && item.smartAnalysis.burstGroupId > 0) {
            final int gId = item.smartAnalysis.burstGroupId;
            List<Cr3Item> group = burstGroupsById.get(gId);
            int gCount = group != null ? group.size() : item.smartAnalysis.burstSize;
            if (burstStacking && gCount >= 2) {
                boolean expanded = expandedBurstGroups.contains(gId);
                holder.tvBurstBadge.setVisibility(View.VISIBLE);
                holder.tvBurstBadge.setText(expanded ? ("收合 " + gCount) : ("1/" + gCount));
                holder.tvBurstBadge.setOnClickListener(v -> {
                    if (expandedBurstGroups.contains(gId)) {
                        expandedBurstGroups.remove(gId);
                    } else {
                        expandedBurstGroups.add(gId);
                    }
                    applyFilter();
                });
                holder.tvBurstBadge.setOnLongClickListener(v -> {
                    openBurstCompare(gId);
                    return true;
                });
            } else {
                holder.tvBurstBadge.setVisibility(View.GONE);
                holder.tvBurstBadge.setOnClickListener(null);
                holder.tvBurstBadge.setOnLongClickListener(null);
            }
        } else {
            holder.tvBurstBadge.setVisibility(View.GONE);
            holder.tvBurstBadge.setOnClickListener(null);
            holder.tvBurstBadge.setOnLongClickListener(null);
        }

        holder.tvFileName.setText(item.displayName);
        holder.tvPairBadge.setVisibility(item.hasPairedJpg() ? View.VISIBLE : View.GONE);
        holder.tvCardStars.setText(item.getStarString());
        holder.tvCardExif.setText(item.metadata != null
                ? item.metadata.shortExifSummary()
                : item.getFormattedSizeMb());

        holder.btnToggleSelect.setOnClickListener(v -> {
            if (isShiftDown && lastSelectedGridIndex >= 0) {
                selectGridRange(lastSelectedGridIndex, position);
                return;
            }
            item.selected = !item.selected;
            if (item.selected) item.rejected = false;
            int prevFocus = focusedGridIndex;
            focusedGridIndex = position;
            lastSelectedGridIndex = position;
            store.saveSelected(item);
            updateFilterAndCounters();
            if (prevFocus >= 0 && prevFocus != position) updateVisibleGridItem(prevFocus);
            if (!updateVisibleGridItem(position)) gridAdapter.notifyDataSetChanged();
        });

        holder.ivThumb.setTag(uriKey);
        Bitmap cached = thumbCache.get(uriKey);
        if (cached != null) {
            holder.ivThumb.setImageBitmap(getRotatedThumb(cached, uriKey, item.userRotationDeg));
        } else {
            holder.ivThumb.setImageBitmap(null);
            if (thumbInFlight.add(uriKey)) {
                final String persistKey = item.getPersistKey();
                thumbExecutor.execute(() -> {
                    try {
                        Bitmap diskBmp = diskThumbCache.get(persistKey);
                        if (diskBmp != null) {
                            thumbCache.put(uriKey, diskBmp);
                            Bitmap displayBmp = getRotatedThumb(diskBmp, uriKey, item.userRotationDeg);
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                int count = gridPhotos.getChildCount();
                                for (int i = 0; i < count; i++) {
                                    View child = gridPhotos.getChildAt(i);
                                    if (child != null && child.getTag() instanceof ViewHolder) {
                                        ViewHolder vh = (ViewHolder) child.getTag();
                                        if (uriKey.equals(vh.ivThumb.getTag())) {
                                            vh.ivThumb.setImageBitmap(displayBmp);
                                            if (item.metadata != null) {
                                                vh.tvCardExif.setText(item.metadata.shortExifSummary());
                                            }
                                            break;
                                        }
                                    }
                                }
                            });
                            return;
                        }

                        Cr3BitmapDecoder.DecodedPreview res = Cr3BitmapDecoder.decodePreviewForKind(
                                getContentResolver(), item.safUri, item.fileSize, item.mediaKind, item.metadata, false, 440);
                        if (res != null) {
                            item.metadata = res.metadata;
                            item.metaLoaded = true;
                            if (res.bitmap != null) {
                                thumbCache.put(uriKey, res.bitmap);
                                final Bitmap toCache = res.bitmap;
                                diskWriteExecutor.execute(() -> diskThumbCache.put(persistKey, toCache));
                            }
                            Bitmap displayBmp = res.bitmap != null
                                    ? getRotatedThumb(res.bitmap, uriKey, item.userRotationDeg)
                                    : null;
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                int count = gridPhotos.getChildCount();
                                for (int i = 0; i < count; i++) {
                                    View child = gridPhotos.getChildAt(i);
                                    if (child != null && child.getTag() instanceof ViewHolder) {
                                        ViewHolder vh = (ViewHolder) child.getTag();
                                        if (uriKey.equals(vh.ivThumb.getTag())) {
                                            if (displayBmp != null) {
                                                vh.ivThumb.setImageBitmap(displayBmp);
                                            }
                                            vh.tvCardExif.setText(item.metadata.shortExifSummary());
                                            break;
                                        }
                                    }
                                }
                            });
                        }
                    } finally {
                        thumbInFlight.remove(uriKey);
                    }
                });
            }
        }
    }

    private final class GridAdapter extends BaseAdapter {
        private final LayoutInflater inflater = LayoutInflater.from(MainActivity.this);

        @Override
        public int getCount() {
            return filteredItems.size();
        }

        @Override
        public Cr3Item getItem(int position) {
            return filteredItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_cr3_grid, parent, false);
                holder = new ViewHolder(convertView);
                convertView.setTag(holder);

                convertView.setOnGenericMotionListener((v, event) -> {
                    int act = event.getActionMasked();
                    int btn = event.getActionButton();
                    if ((act == MotionEvent.ACTION_BUTTON_PRESS || act == MotionEvent.ACTION_BUTTON_RELEASE)
                            && (btn & (MotionEvent.BUTTON_SECONDARY
                                    | MotionEvent.BUTTON_BACK
                                    | MotionEvent.BUTTON_FORWARD)) != 0) {
                        return true;
                    }
                    return false;
                });

                convertView.setOnTouchListener((v, event) -> {
                    int act = event.getActionMasked();
                    int mask = MotionEvent.BUTTON_SECONDARY
                            | MotionEvent.BUTTON_BACK
                            | MotionEvent.BUTTON_FORWARD;
                    if (act == MotionEvent.ACTION_DOWN && (event.getButtonState() & mask) != 0) {
                        holder.specialButtonPending = event.getButtonState() & mask;
                        return true;
                    }
                    if (act == MotionEvent.ACTION_MOVE && holder.specialButtonPending != 0) {
                        return true;
                    }
                    if (act == MotionEvent.ACTION_UP && holder.specialButtonPending != 0) {
                        int btn = holder.specialButtonPending;
                        holder.specialButtonPending = 0;
                        int idx = holder.boundPosition;
                        if ((btn & MotionEvent.BUTTON_SECONDARY) != 0) {
                            if (idx >= 0 && idx < filteredItems.size()) {
                                boolean shiftHeld = isShiftDown
                                        || (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;
                                if (shiftHeld && lastSelectedGridIndex >= 0) {
                                    selectGridRange(lastSelectedGridIndex, idx);
                                } else {
                                    Cr3Item target = filteredItems.get(idx);
                                    target.selected = !target.selected;
                                    if (target.selected) target.rejected = false;
                                    int prevFocus = focusedGridIndex;
                                    focusedGridIndex = idx;
                                    lastSelectedGridIndex = idx;
                                    store.saveSelected(target);
                                    updateFilterAndCounters();
                                    if (prevFocus >= 0 && prevFocus != idx) updateVisibleGridItem(prevFocus);
                                    if (!updateVisibleGridItem(idx)) notifyDataSetChanged();
                                }
                            }
                        } else if ((btn & MotionEvent.BUTTON_BACK) != 0) {
                            moveGridFocus(-1);
                        } else if ((btn & MotionEvent.BUTTON_FORWARD) != 0) {
                            moveGridFocus(1);
                        }
                        return true;
                    }
                    if (act == MotionEvent.ACTION_CANCEL) {
                        holder.specialButtonPending = 0;
                    }
                    return false;
                });
            } else {
                holder = (ViewHolder) convertView.getTag();
            }

            bindGridHolder(holder, position);
            return convertView;
        }
    }

    private static final class ViewHolder {
        final View cardContainer;
        final View thumbContainer;
        final ImageView ivThumb;
        final View btnToggleSelect;
        final TextView tvSelectBadge;
        final TextView tvSentBadge;
        final TextView tvRejectBadge;
        final TextView tvSmartBadge;
        final TextView tvBurstBadge;
        final TextView tvFileName;
        final TextView tvPairBadge;
        final TextView tvCardStars;
        final TextView tvCardExif;
        int boundPosition = -1;
        int specialButtonPending = 0;

        ViewHolder(View root) {
            cardContainer = root.findViewById(R.id.cardContainer);
            thumbContainer = root.findViewById(R.id.thumbContainer);
            ivThumb = root.findViewById(R.id.ivThumb);
            ivThumb.setClipToOutline(true);
            btnToggleSelect = root.findViewById(R.id.btnToggleSelect);
            tvSelectBadge = root.findViewById(R.id.tvSelectBadge);
            tvSentBadge = root.findViewById(R.id.tvSentBadge);
            tvRejectBadge = root.findViewById(R.id.tvRejectBadge);
            tvSmartBadge = root.findViewById(R.id.tvSmartBadge);
            tvBurstBadge = root.findViewById(R.id.tvBurstBadge);
            tvFileName = root.findViewById(R.id.tvFileName);
            tvPairBadge = root.findViewById(R.id.tvPairBadge);
            tvCardStars = root.findViewById(R.id.tvCardStars);
            tvCardExif = root.findViewById(R.id.tvCardExif);
        }
    }
}
