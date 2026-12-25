package app.rjfiles;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * RJ-themed Android TV file & folder picker: handles ACTION_OPEN_DOCUMENT,
 * ACTION_GET_CONTENT, ACTION_CREATE_DOCUMENT, and ACTION_OPEN_DOCUMENT_TREE
 * (Mi Box 4 firmware has no real DocumentsUI, only a stub).
 *
 * Built specifically for TV D-pad remote control: high-contrast focus rings,
 * a top action bar above the list, automatic focus on SELECT THIS FOLDER /
 * SAVE HERE when a directory is empty or has no subfolders, and RIGHT / LEFT
 * shortcuts from anywhere in the list. All filesystem I/O runs off the main thread.
 */
public class PickActivity extends Activity {

    private static final int REQ_STORAGE = 1;
    private static final long LOADING_DELAY_MS = 150L;
    private static final int MAX_NAME_LENGTH = 200;

    private static final String STATE_ROOT_ID = "currentRootId";
    private static final String STATE_DIR_PATH = "currentDirPath";
    private static final String STATE_SHOWING_ROOTS = "showingRoots";
    private static final String STATE_PERMISSION_DENIED = "permissionDenied";
    private static final String STATE_PERMISSION_PERMANENT = "permissionPermanentlyDenied";
    private static final String STATE_REQUESTING_PERMS = "requestingPermissions";
    private static final String STATE_PENDING_FILENAME = "pendingFilename";
    private static final String STATE_SELECTED_ITEM_NAME = "selectedItemName";
    private static final String STATE_SHOW_ALL_FILES = "showAllFiles";

    private static final int BG = 0xFF080F21;
    private static final int CARD_BG = 0xFF0E172E;
    private static final int BTN_BG = 0xFF152341;
    private static final int BTN_BORDER = 0xFF2B3F6B;
    private static final int BTN_PRIMARY_BORDER = 0xFF4263A6;
    private static final int BTN_DISABLED_BG = 0xFF0E172E;
    private static final int BTN_DISABLED_BORDER = 0xFF1B2846;
    private static final int BTN_DISABLED_TEXT = 0xFF4E5A73;
    private static final int BTN_TEXT = 0xFFCFE3FF;
    private static final int INK = 0xFFF5F7FA;
    private static final int MUTED = 0xFF8B93A1;
    private static final int FILE_MUTED = 0xFF7B88A1;
    private static final int BLUE = 0xFF7AA2F7;
    private static final int BLUE_PRESSED = 0xFF5D89E8;
    private static final int SKY = 0xFF7DCFFF;
    private static final int ROW_FOCUS_BG = 0xFF1C3260;
    private static final int ROW_PRESSED_BG = 0xFF24407A;

    private enum Mode {
        OPEN_FILE,
        OPEN_TREE,
        CREATE_FILE
    }

    private static final class ListItem {
        enum Kind { ROOT, UP, DIR, FILE }

        final Kind kind;
        final File file;
        final StoragePaths.StorageRoot root;
        final String name;
        final String label;
        final String subtitle;
        final boolean dimmed;

        ListItem(
                Kind kind,
                File file,
                StoragePaths.StorageRoot root,
                String name,
                String label,
                String subtitle,
                boolean dimmed) {
            this.kind = kind;
            this.file = file;
            this.root = root;
            this.name = name;
            this.label = label;
            this.subtitle = subtitle;
            this.dimmed = dimmed;
        }
    }

    private static final class LoadedEntry {
        final StoragePaths.DirEntry entry;
        final boolean mimeMatch;

        LoadedEntry(StoragePaths.DirEntry entry, boolean mimeMatch) {
            this.entry = entry;
            this.mimeMatch = mimeMatch;
        }
    }

    private static final class ResolvedLocation {
        final StoragePaths.StorageRoot root;
        final File dir;
        final String selectName;

        ResolvedLocation(StoragePaths.StorageRoot root, File dir, String selectName) {
            this.root = root;
            this.dir = dir;
            this.selectName = selectName;
        }
    }

    private static final class DirSnapshot {
        final StoragePaths.StorageRoot root;
        final File dir;
        final String dirCanon;
        final boolean writable;
        final boolean readable;
        final List<LoadedEntry> entries;

        DirSnapshot(
                StoragePaths.StorageRoot root,
                File dir,
                String dirCanon,
                boolean writable,
                boolean readable,
                List<LoadedEntry> entries) {
            this.root = root;
            this.dir = dir;
            this.dirCanon = dirCanon;
            this.writable = writable;
            this.readable = readable;
            this.entries = entries;
        }
    }

    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicLong loadGeneration = new AtomicLong(0);

    private Mode mode;
    private final List<String> mimeFilters = new ArrayList<>();
    private boolean showAllFiles = true;

    private List<StoragePaths.StorageRoot> roots = new ArrayList<>();
    private StoragePaths.StorageRoot currentRoot;
    private File dir;
    private String currentDirCanon;
    private boolean currentDirWritable;
    private boolean currentDirReadable = true;
    private List<LoadedEntry> lastLoadedEntries;

    private boolean showingRoots;
    private boolean permissionDenied;
    private boolean permissionPermanentlyDenied;
    private boolean requestingPermissions;
    private boolean delivering;
    private boolean skipNextResumeCheck;

    private String pendingRootId;
    private String pendingDirPath;
    private String pendingSelectedItemName;

    private AlertDialog activeDialog;
    private boolean mediaReceiverRegistered;

    private final List<ListItem> items = new ArrayList<>();
    private ArrayAdapter<ListItem> adapter;

    private TextView pathView;
    private LinearLayout nameRow;
    private EditText filenameEdit;
    private LinearLayout actionBar;
    private TextView primaryBtn;
    private TextView upBtn;
    private TextView newFolderBtn;
    private TextView storageBtn;
    private TextView filterBtn;
    private TextView refreshBtn;
    private TextView cancelBtn;
    private ListView list;
    private TextView emptyCaption;
    private TextView loadingCaption;
    private LinearLayout statusCard;
    private TextView statusTitle;
    private TextView statusDetail;
    private TextView statusPrimaryBtn;
    private TextView statusCancelBtn;
    private TextView hintView;

    private final Runnable showLoadingRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isFinishing() && !isDestroyed() && loadingCaption != null
                    && (statusCard == null || statusCard.getVisibility() != View.VISIBLE)) {
                loadingCaption.setVisibility(View.VISIBLE);
            }
        }
    };

    private final BroadcastReceiver mediaReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (isFinishing() || isDestroyed() || requestingPermissions) {
                return;
            }
            checkStorageChangesAsync();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mode = resolveMode(getIntent());
        parseMimeFilters(getIntent());

        String restoredFilename = null;
        if (savedInstanceState != null) {
            pendingRootId = savedInstanceState.getString(STATE_ROOT_ID);
            pendingDirPath = savedInstanceState.getString(STATE_DIR_PATH);
            showingRoots = savedInstanceState.getBoolean(STATE_SHOWING_ROOTS, false);
            permissionDenied = savedInstanceState.getBoolean(STATE_PERMISSION_DENIED, false);
            permissionPermanentlyDenied = savedInstanceState.getBoolean(STATE_PERMISSION_PERMANENT, false);
            requestingPermissions = savedInstanceState.getBoolean(STATE_REQUESTING_PERMS, false);
            pendingSelectedItemName = savedInstanceState.getString(STATE_SELECTED_ITEM_NAME);
            showAllFiles = savedInstanceState.getBoolean(STATE_SHOW_ALL_FILES, true);
            restoredFilename = savedInstanceState.getString(STATE_PENDING_FILENAME);
        }

        buildUi(savedInstanceState != null, restoredFilename);
        skipNextResumeCheck = true;

        if (savedInstanceState != null) {
            if (requestingPermissions) {
                return;
            }
            if (permissionDenied) {
                if (hasRequiredStoragePermissions()) {
                    permissionDenied = false;
                    permissionPermanentlyDenied = false;
                    initStorageAsync(false, pendingRootId, pendingDirPath, pendingSelectedItemName);
                } else {
                    showPermissionDeniedStatusCard();
                }
            } else {
                initStorageAsync(false, pendingRootId, pendingDirPath, pendingSelectedItemName);
            }
        } else {
            if (!hasRequiredStoragePermissions()) {
                requestStoragePermissions();
            } else {
                initStorageAsync(true, null, null, null);
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!mediaReceiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
            filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
            filter.addAction(Intent.ACTION_MEDIA_EJECT);
            filter.addAction(Intent.ACTION_MEDIA_REMOVED);
            filter.addAction(Intent.ACTION_MEDIA_BAD_REMOVAL);
            filter.addDataScheme("file");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(mediaReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(mediaReceiver, filter);
            }
            mediaReceiverRegistered = true;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (skipNextResumeCheck) {
            skipNextResumeCheck = false;
            return;
        }
        if (requestingPermissions) {
            return;
        }
        if (permissionDenied) {
            if (hasRequiredStoragePermissions()) {
                permissionDenied = false;
                permissionPermanentlyDenied = false;
                initStorageAsync(true, null, null, null);
            }
            return;
        }
        checkStorageChangesAsync();
    }

    @Override
    protected void onStop() {
        if (mediaReceiverRegistered) {
            try {
                unregisterReceiver(mediaReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            mediaReceiverRegistered = false;
        }
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        String saveRootId = currentRoot != null ? currentRoot.id : pendingRootId;
        String saveDirPath = dir != null ? dir.getAbsolutePath() : pendingDirPath;
        if (saveRootId != null) {
            out.putString(STATE_ROOT_ID, saveRootId);
        }
        if (saveDirPath != null) {
            out.putString(STATE_DIR_PATH, saveDirPath);
        }
        out.putBoolean(STATE_SHOWING_ROOTS, showingRoots);
        out.putBoolean(STATE_PERMISSION_DENIED, permissionDenied);
        out.putBoolean(STATE_PERMISSION_PERMANENT, permissionPermanentlyDenied);
        out.putBoolean(STATE_REQUESTING_PERMS, requestingPermissions);
        out.putBoolean(STATE_SHOW_ALL_FILES, showAllFiles);

        if (filenameEdit != null) {
            out.putString(STATE_PENDING_FILENAME, filenameEdit.getText().toString());
        }

        String selectedName = currentSelectedItemName();
        if (selectedName != null) {
            out.putString(STATE_SELECTED_ITEM_NAME, selectedName);
        }
    }

    @Override
    protected void onDestroy() {
        loadGeneration.incrementAndGet();
        mainHandler.removeCallbacksAndMessages(null);
        dismissActiveDialog();
        ioExecutor.shutdownNow();
        super.onDestroy();
    }

    private String currentSelectedItemName() {
        if (list != null && !items.isEmpty()) {
            int pos = list.getSelectedItemPosition();
            if (pos >= 0 && pos < items.size()) {
                ListItem sel = items.get(pos);
                if (sel.kind == ListItem.Kind.ROOT && sel.root != null) {
                    return sel.root.id;
                }
                if ((sel.kind == ListItem.Kind.DIR || sel.kind == ListItem.Kind.FILE) && sel.name != null) {
                    return sel.name;
                }
            }
        }
        return pendingSelectedItemName;
    }

    private Mode resolveMode(Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (Intent.ACTION_OPEN_DOCUMENT_TREE.equals(action)) {
            return Mode.OPEN_TREE;
        }
        if (Intent.ACTION_CREATE_DOCUMENT.equals(action)) {
            return Mode.CREATE_FILE;
        }
        return Mode.OPEN_FILE;
    }

    private void parseMimeFilters(Intent intent) {
        mimeFilters.clear();
        if (mode != Mode.OPEN_FILE || intent == null) {
            return;
        }
        String[] extraMimes = null;
        try {
            extraMimes = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES);
        } catch (RuntimeException ignored) {
        }
        if (extraMimes != null && extraMimes.length > 0) {
            for (String m : extraMimes) {
                if (m == null) continue;
                String trimmed = m.trim().toLowerCase(Locale.US);
                if (trimmed.isEmpty()) continue;
                if ("*/*".equals(trimmed) || "*".equals(trimmed)) {
                    mimeFilters.clear();
                    return;
                }
                mimeFilters.add(trimmed);
            }
        } else {
            String type = intent.getType();
            if (!TextUtils.isEmpty(type)) {
                String trimmed = type.trim().toLowerCase(Locale.US);
                if (!"*/*".equals(trimmed) && !"*".equals(trimmed)) {
                    mimeFilters.add(trimmed);
                }
            }
        }
    }

    private boolean hasMimeFilter() {
        return mode == Mode.OPEN_FILE && !mimeFilters.isEmpty();
    }

    private boolean matchesMime(String fileMime) {
        if (!hasMimeFilter()) return true;
        if (fileMime == null) return false;
        String lower = fileMime.toLowerCase(Locale.US);
        for (String filter : mimeFilters) {
            if ("*/*".equals(filter)) return true;
            if (filter.equals(lower)) return true;
            if (filter.endsWith("/*")) {
                String prefix = filter.substring(0, filter.length() - 1);
                if (lower.startsWith(prefix)) return true;
            }
        }
        return false;
    }

    private boolean hasReadPermission() {
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasWritePermission() {
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasRequiredStoragePermissions() {
        if (mode == Mode.OPEN_FILE) {
            return hasReadPermission();
        }
        return hasReadPermission() && hasWritePermission();
    }

    private void requestStoragePermissions() {
        requestingPermissions = true;
        String[] perms = mode == Mode.OPEN_FILE
                ? new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}
                : new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                };
        requestPermissions(perms, REQ_STORAGE);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_STORAGE) {
            return;
        }
        requestingPermissions = false;

        // Interrupted dialog (empty results): do not treat as denial.
        if (results == null || results.length == 0) {
            permissionDenied = false;
            initStorageAsync(true, null, null, null);
            return;
        }

        if (hasRequiredStoragePermissions()) {
            permissionDenied = false;
            permissionPermanentlyDenied = false;
            initStorageAsync(true, null, null, null);
            return;
        }

        // READ granted without WRITE (in tree/create mode): allow browsing external drives read-only.
        if (hasReadPermission()) {
            permissionDenied = false;
            permissionPermanentlyDenied = false;
            initStorageAsync(true, null, null, null);
            return;
        }

        // READ denied: check off main thread if any local/usable root is still available.
        final boolean canAskAgain = shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)
                || (mode != Mode.OPEN_FILE
                        && shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE));
        final long gen = beginLoad();
        final Context appCtx = getApplicationContext();
        runIo(() -> {
            FileBroker.localStorageDir(appCtx);
            final List<StoragePaths.StorageRoot> available = FileBroker.discoverRoots(appCtx);
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                endLoad();
                if (!available.isEmpty()) {
                    permissionDenied = false;
                    permissionPermanentlyDenied = false;
                    boolean allLocal = true;
                    for (StoragePaths.StorageRoot r : available) {
                        if (!r.local) {
                            allLocal = false;
                            break;
                        }
                    }
                    if (allLocal) {
                        Toast.makeText(this, R.string.perm_denied_local_fallback, Toast.LENGTH_LONG).show();
                    }
                    initStorageAsync(true, null, null, null);
                } else {
                    permissionDenied = true;
                    permissionPermanentlyDenied = !canAskAgain;
                    showPermissionDeniedStatusCard();
                }
            });
        });
    }

    private void showPermissionDeniedStatusCard() {
        if (permissionPermanentlyDenied) {
            showStatusCard(
                    getString(R.string.perm_title),
                    getString(R.string.perm_detail_settings),
                    getString(R.string.action_open_settings),
                    v -> openAppSettings());
        } else {
            showStatusCard(
                    getString(R.string.perm_title),
                    getString(R.string.perm_detail),
                    getString(R.string.action_grant),
                    v -> requestStoragePermissions());
        }
    }

    private void openAppSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.fromParts("package", getPackageName(), null));
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.perm_detail_settings, Toast.LENGTH_LONG).show();
        }
    }

    // -------------------------------------------------------------------------
    // Async I/O helpers & generation guards
    // -------------------------------------------------------------------------

    private void runIo(Runnable task) {
        if (isFinishing() || isDestroyed() || ioExecutor.isShutdown()) {
            return;
        }
        try {
            ioExecutor.execute(task);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private long beginLoad() {
        long gen = loadGeneration.incrementAndGet();
        mainHandler.removeCallbacks(showLoadingRunnable);
        mainHandler.postDelayed(showLoadingRunnable, LOADING_DELAY_MS);
        return gen;
    }

    private void endLoad() {
        mainHandler.removeCallbacks(showLoadingRunnable);
        if (loadingCaption != null) {
            loadingCaption.setVisibility(View.GONE);
        }
    }

    private void initStorageAsync(
            boolean useInitialUri,
            String restoreRootId,
            String restoreDirPath,
            String selectItemName) {
        permissionDenied = false;
        final long gen = beginLoad();
        final Context appCtx = getApplicationContext();
        final boolean restoreShowingRoots = !useInitialUri && showingRoots;
        final Intent launchIntent = getIntent();

        runIo(() -> {
            FileBroker.localStorageDir(appCtx);
            final List<StoragePaths.StorageRoot> discovered = FileBroker.discoverRoots(appCtx);
            if (discovered.isEmpty()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                    endLoad();
                    roots = new ArrayList<>();
                    currentRoot = null;
                    dir = null;
                    currentDirCanon = null;
                    currentDirWritable = false;
                    currentDirReadable = false;
                    lastLoadedEntries = null;
                    showingRoots = false;
                    pendingRootId = null;
                    pendingDirPath = null;
                    pendingSelectedItemName = null;
                    renderUnmounted();
                });
                return;
            }

            if (restoreShowingRoots && discovered.size() > 1) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                    endLoad();
                    roots = discovered;
                    currentRoot = null;
                    dir = null;
                    currentDirCanon = null;
                    currentDirWritable = false;
                    currentDirReadable = true;
                    lastLoadedEntries = null;
                    showingRoots = true;
                    pendingRootId = null;
                    pendingDirPath = null;
                    renderRoots(selectItemName, gen);
                });
                return;
            }

            StoragePaths.StorageRoot chosenRoot = null;
            File chosenDir = null;
            String chosenSelect = selectItemName;

            if (useInitialUri) {
                ResolvedLocation initial = tryApplyInitialUri(appCtx, launchIntent, discovered);
                if (initial != null) {
                    chosenRoot = initial.root;
                    chosenDir = initial.dir;
                    if (initial.selectName != null) {
                        chosenSelect = initial.selectName;
                    }
                }
            } else if (restoreRootId != null) {
                StoragePaths.StorageRoot matchedRoot = findRootById(discovered, restoreRootId);
                if (matchedRoot != null) {
                    chosenRoot = matchedRoot;
                    chosenDir = matchedRoot.dir;
                    if (restoreDirPath != null) {
                        File candidate = new File(restoreDirPath);
                        if (candidate.isDirectory()) {
                            String candCanon = StoragePaths.canonicalOrAbsolute(candidate);
                            if (StoragePaths.isSameOrDescendant(matchedRoot.canonicalPath, candCanon)) {
                                chosenDir = candidate;
                            }
                        }
                    }
                }
            }

            if (chosenRoot == null) {
                if (discovered.size() == 1) {
                    chosenRoot = discovered.get(0);
                    chosenDir = chosenRoot.dir;
                } else {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                        endLoad();
                        roots = discovered;
                        currentRoot = null;
                        dir = null;
                        currentDirCanon = null;
                        currentDirWritable = false;
                        currentDirReadable = true;
                        lastLoadedEntries = null;
                        showingRoots = true;
                        pendingRootId = null;
                        pendingDirPath = null;
                        renderRoots(selectItemName, gen);
                    });
                    return;
                }
            }

            final DirSnapshot snapshot = buildDirSnapshot(chosenRoot, chosenDir);
            final String finalSelect = chosenSelect;
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                endLoad();
                roots = discovered;
                showingRoots = false;
                pendingRootId = null;
                pendingDirPath = null;
                applyDirSnapshot(snapshot, finalSelect, gen);
            });
        });
    }

    private void loadDirectoryAsync(StoragePaths.StorageRoot targetRoot, File targetDir, String selectName) {
        if (targetRoot == null || targetDir == null) {
            initStorageAsync(false, null, null, null);
            return;
        }
        final long gen = beginLoad();
        final Context appCtx = getApplicationContext();
        final StoragePaths.StorageRoot rootRef = targetRoot;
        final File dirRef = targetDir;

        runIo(() -> {
            if (!rootRef.local && !FileBroker.isUsableStorageDir(rootRef.dir)) {
                final List<StoragePaths.StorageRoot> latest = FileBroker.discoverRoots(appCtx);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                    endLoad();
                    handleStorageDisconnected(latest, gen);
                });
                return;
            }
            final DirSnapshot snapshot = buildDirSnapshot(rootRef, dirRef);
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                endLoad();
                showingRoots = false;
                applyDirSnapshot(snapshot, selectName, gen);
            });
        });
    }

    private void openRootChooserAsync(String selectRootId) {
        final long gen = beginLoad();
        final Context appCtx = getApplicationContext();
        runIo(() -> {
            final List<StoragePaths.StorageRoot> discovered = FileBroker.discoverRoots(appCtx);
            if (discovered.isEmpty()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                    endLoad();
                    roots = new ArrayList<>();
                    currentRoot = null;
                    dir = null;
                    currentDirCanon = null;
                    currentDirWritable = false;
                    currentDirReadable = false;
                    lastLoadedEntries = null;
                    showingRoots = false;
                    renderUnmounted();
                });
                return;
            }
            if (discovered.size() == 1) {
                StoragePaths.StorageRoot only = discovered.get(0);
                final DirSnapshot snapshot = buildDirSnapshot(only, only.dir);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                    endLoad();
                    roots = discovered;
                    showingRoots = false;
                    applyDirSnapshot(snapshot, null, gen);
                });
                return;
            }
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                endLoad();
                roots = discovered;
                currentRoot = null;
                dir = null;
                currentDirCanon = null;
                currentDirWritable = false;
                currentDirReadable = true;
                lastLoadedEntries = null;
                showingRoots = true;
                renderRoots(selectRootId, gen);
            });
        });
    }

    private void checkStorageChangesAsync() {
        final List<StoragePaths.StorageRoot> curRoots = new ArrayList<>(roots);
        final StoragePaths.StorageRoot curRoot = currentRoot;
        final File curDir = dir;
        final boolean curShowingRoots = showingRoots;
        final String curSelected = currentSelectedItemName();
        final long startGen = loadGeneration.get();
        final Context appCtx = getApplicationContext();

        runIo(() -> {
            final List<StoragePaths.StorageRoot> latest = FileBroker.discoverRoots(appCtx);
            final boolean rootsChanged = !StoragePaths.rootsEqual(curRoots, latest);

            if (!curShowingRoots && curRoot != null) {
                StoragePaths.StorageRoot matched = findRootById(latest, curRoot.id);
                boolean currentRootLost = (matched == null)
                        || (!curRoot.local && !FileBroker.isUsableStorageDir(curRoot.dir));
                if (currentRootLost) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || startGen != loadGeneration.get()) return;
                        long gen = loadGeneration.incrementAndGet();
                        endLoad();
                        handleStorageDisconnected(latest, gen);
                    });
                    return;
                }
                boolean dirMissing = curDir == null || !curDir.isDirectory();
                if (dirMissing) {
                    final DirSnapshot snapshot = buildDirSnapshot(matched, matched.dir);
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || startGen != loadGeneration.get()) return;
                        long gen = loadGeneration.incrementAndGet();
                        endLoad();
                        roots = latest;
                        showingRoots = false;
                        applyDirSnapshot(snapshot, null, gen);
                    });
                    return;
                }
                if (rootsChanged) {
                    final DirSnapshot snapshot = buildDirSnapshot(matched, curDir);
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || startGen != loadGeneration.get()) return;
                        long gen = loadGeneration.incrementAndGet();
                        endLoad();
                        roots = latest;
                        showingRoots = false;
                        boolean keepEditFocus = filenameEdit != null && filenameEdit.hasFocus();
                        currentRoot = snapshot.root;
                        dir = snapshot.dir;
                        currentDirCanon = snapshot.dirCanon;
                        currentDirWritable = snapshot.writable;
                        currentDirReadable = snapshot.readable;
                        lastLoadedEntries = snapshot.entries;
                        renderDirectoryFromCache(curSelected, gen, !keepEditFocus);
                    });
                }
                return;
            }

            if (curShowingRoots) {
                if (rootsChanged || latest.isEmpty()) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || startGen != loadGeneration.get()) return;
                        if (latest.isEmpty()) {
                            loadGeneration.incrementAndGet();
                            endLoad();
                            roots = new ArrayList<>();
                            currentRoot = null;
                            dir = null;
                            currentDirCanon = null;
                            showingRoots = false;
                            renderUnmounted();
                        } else if (latest.size() == 1) {
                            roots = latest;
                            loadDirectoryAsync(latest.get(0), latest.get(0).dir, null);
                        } else {
                            long gen = loadGeneration.incrementAndGet();
                            endLoad();
                            roots = latest;
                            renderRoots(curSelected, gen);
                        }
                    });
                }
                return;
            }

            if (curRoots.isEmpty() && !latest.isEmpty()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || startGen != loadGeneration.get()) return;
                    initStorageAsync(false, null, null, null);
                });
            }
        });
    }

    private void handleStorageDisconnected(List<StoragePaths.StorageRoot> latest, long gen) {
        dismissActiveDialog();
        delivering = false;
        Toast.makeText(this, R.string.storage_disconnected, Toast.LENGTH_LONG).show();
        roots = latest != null ? latest : new ArrayList<>();
        currentRoot = null;
        dir = null;
        currentDirCanon = null;
        currentDirWritable = false;
        currentDirReadable = false;
        lastLoadedEntries = null;

        if (roots.isEmpty()) {
            showingRoots = false;
            renderUnmounted();
        } else if (roots.size() == 1) {
            showingRoots = false;
            loadDirectoryAsync(roots.get(0), roots.get(0).dir, null);
        } else {
            showingRoots = true;
            renderRoots(null, gen);
        }
    }

    private DirSnapshot buildDirSnapshot(StoragePaths.StorageRoot root, File targetDir) {
        String canon = StoragePaths.canonicalOrAbsolute(targetDir);
        boolean writable = targetDir.canWrite();
        List<StoragePaths.DirEntry> raw = StoragePaths.snapshotAndSort(targetDir);
        if (raw == null) {
            return new DirSnapshot(root, targetDir, canon, writable, false, null);
        }
        List<LoadedEntry> loaded = new ArrayList<>(raw.size());
        boolean filterActive = hasMimeFilter();
        for (StoragePaths.DirEntry entry : raw) {
            boolean match = true;
            if (!entry.directory && filterActive) {
                match = matchesMime(FileBroker.mimeOf(entry.file));
            }
            loaded.add(new LoadedEntry(entry, match));
        }
        return new DirSnapshot(root, targetDir, canon, writable, true, loaded);
    }

    private static StoragePaths.StorageRoot findRootById(List<StoragePaths.StorageRoot> list, String id) {
        if (list == null || id == null) return null;
        for (StoragePaths.StorageRoot r : list) {
            if (id.equals(r.id)) return r;
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private ResolvedLocation tryApplyInitialUri(
            Context appCtx,
            Intent intent,
            List<StoragePaths.StorageRoot> availableRoots) {
        if (intent == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return null;
        }
        Uri initialUri;
        try {
            initialUri = intent.getParcelableExtra(DocumentsContract.EXTRA_INITIAL_URI);
        } catch (RuntimeException ignored) {
            return null;
        }
        if (initialUri == null) {
            return null;
        }
        String authority = initialUri.getAuthority();
        if (!FileBroker.AUTHORITY.equals(authority)
                && !FileBroker.EXTERNAL_STORAGE_AUTHORITY.equals(authority)) {
            return null;
        }

        try {
            List<String> segments = initialUri.getPathSegments();
            if (segments != null && segments.size() >= 2 && "root".equals(segments.get(0))) {
                String rootId = segments.get(1);
                StoragePaths.StorageRoot root = findRootById(availableRoots, rootId);
                if (root != null) {
                    return new ResolvedLocation(root, root.dir, null);
                }
                return null;
            }

            String docId = null;
            if (DocumentsContract.isDocumentUri(appCtx, initialUri)) {
                docId = DocumentsContract.getDocumentId(initialUri);
            } else if (segments != null && segments.size() >= 2 && "tree".equals(segments.get(0))) {
                docId = DocumentsContract.getTreeDocumentId(initialUri);
            }
            if (docId == null) {
                return null;
            }
            File candidate = FileBroker.fileForDocIdStatic(appCtx, docId, availableRoots);
            if (!candidate.exists()) {
                return null;
            }
            boolean isFile = candidate.isFile();
            File targetDir = candidate.isDirectory() ? candidate : candidate.getParentFile();
            if (targetDir == null || !targetDir.isDirectory()) {
                return null;
            }
            String targetCanon = StoragePaths.canonicalOrAbsolute(targetDir);
            for (StoragePaths.StorageRoot r : availableRoots) {
                if (StoragePaths.isSameOrDescendant(r.canonicalPath, targetCanon)) {
                    return new ResolvedLocation(r, targetDir, isFile ? candidate.getName() : null);
                }
            }
        } catch (Throwable ignored) {
            // Fall back to default root selection.
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // UI construction
    // -------------------------------------------------------------------------

    private void buildUi(boolean restored, String restoredFilename) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);

        // Header: logo + mode badge + current path (with TV overscan top padding)
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(56), dp(28), dp(56), dp(8));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView heart = new ImageView(this);
        heart.setImageResource(R.drawable.heart);
        titleRow.addView(heart, new LinearLayout.LayoutParams(dp(24), dp(24)));

        TextView title = new TextView(this);
        title.setText(R.string.title);
        title.setTextColor(INK);
        title.setTextSize(22);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(10);
        titleRow.addView(title, tlp);

        TextView modeBadge = new TextView(this);
        modeBadge.setText(mode == Mode.OPEN_TREE
                ? R.string.mode_tree
                : (mode == Mode.CREATE_FILE ? R.string.mode_create : R.string.mode_file));
        modeBadge.setTextColor(SKY);
        modeBadge.setTextSize(12);
        modeBadge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        modeBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xFF13213D);
        badgeBg.setCornerRadius(dp(6));
        badgeBg.setStroke(dp(1), BTN_BORDER);
        modeBadge.setBackground(badgeBg);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(14);
        titleRow.addView(modeBadge, blp);

        header.addView(titleRow);

        pathView = new TextView(this);
        pathView.setTextColor(MUTED);
        pathView.setTextSize(14);
        pathView.setTypeface(Typeface.MONOSPACE);
        pathView.setSingleLine(true);
        pathView.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(4);
        header.addView(pathView, plp);

        page.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Optional filename row for ACTION_CREATE_DOCUMENT
        if (mode == Mode.CREATE_FILE) {
            nameRow = new LinearLayout(this);
            nameRow.setOrientation(LinearLayout.HORIZONTAL);
            nameRow.setGravity(Gravity.CENTER_VERTICAL);
            nameRow.setPadding(dp(56), dp(4), dp(56), dp(6));

            TextView nameLabel = new TextView(this);
            nameLabel.setText(R.string.filename_label);
            nameLabel.setTextColor(BTN_TEXT);
            nameLabel.setTextSize(15);
            nameLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            nameRow.addView(nameLabel, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            filenameEdit = createStyledEditText(getString(R.string.filename_hint));
            filenameEdit.setId(View.generateViewId());
            if (restored) {
                if (restoredFilename != null) {
                    filenameEdit.setText(restoredFilename);
                    filenameEdit.setSelection(restoredFilename.length());
                }
            } else {
                String initialTitle = null;
                try {
                    initialTitle = getIntent() != null ? getIntent().getStringExtra(Intent.EXTRA_TITLE) : null;
                } catch (RuntimeException ignored) {
                }
                String cleanTitle = StoragePaths.sanitizeDisplayName(
                        initialTitle, getString(R.string.default_filename));
                filenameEdit.setText(cleanTitle);
                filenameEdit.setSelection(cleanTitle.length());
            }
            filenameEdit.setOnEditorActionListener((v, actionId, event) -> {
                if (isImeSubmitAction(actionId, event)) {
                    hideKeyboard(v);
                    focusAfterFilenameEdit();
                    return true;
                }
                return false;
            });
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            elp.leftMargin = dp(12);
            nameRow.addView(filenameEdit, elp);

            page.addView(nameRow, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // Top Action Bar (directly below path header, ABOVE ListView)
        actionBar = new LinearLayout(this);
        actionBar.setOrientation(LinearLayout.HORIZONTAL);
        actionBar.setGravity(Gravity.CENTER_VERTICAL);
        actionBar.setPadding(dp(56), dp(6), dp(56), dp(10));

        if (mode == Mode.OPEN_TREE || mode == Mode.CREATE_FILE) {
            primaryBtn = createActionButton(
                    getString(mode == Mode.OPEN_TREE ? R.string.select_folder : R.string.save_here),
                    true);
            primaryBtn.setId(View.generateViewId());
            primaryBtn.setOnClickListener(v -> {
                if (delivering) return;
                if (mode == Mode.OPEN_TREE) {
                    deliverTree(dir);
                } else {
                    deliverCreate();
                }
            });
            actionBar.addView(primaryBtn, actionButtonLayoutParams(true));
        }

        upBtn = createActionButton(getString(R.string.action_up), false);
        upBtn.setId(View.generateViewId());
        upBtn.setOnClickListener(v -> goUp());
        actionBar.addView(upBtn, actionButtonLayoutParams(true));

        if (mode == Mode.OPEN_TREE || mode == Mode.CREATE_FILE) {
            newFolderBtn = createActionButton(getString(R.string.action_new_folder), false);
            newFolderBtn.setId(View.generateViewId());
            newFolderBtn.setOnClickListener(v -> showNewFolderDialog());
            actionBar.addView(newFolderBtn, actionButtonLayoutParams(true));
        }

        storageBtn = createActionButton(getString(R.string.action_storage), false);
        storageBtn.setId(View.generateViewId());
        storageBtn.setOnClickListener(v -> openRootChooserAsync(currentRoot != null ? currentRoot.id : null));
        storageBtn.setVisibility(View.GONE);
        actionBar.addView(storageBtn, actionButtonLayoutParams(true));

        if (mode == Mode.OPEN_FILE) {
            filterBtn = createActionButton(getString(R.string.action_show_matching), false);
            filterBtn.setId(View.generateViewId());
            filterBtn.setVisibility(View.GONE);
            filterBtn.setOnClickListener(v -> {
                showAllFiles = !showAllFiles;
                long gen = loadGeneration.get();
                renderDirectoryFromCache(currentSelectedItemName(), gen, false);
            });
            actionBar.addView(filterBtn, actionButtonLayoutParams(true));
        }

        refreshBtn = createActionButton(getString(R.string.action_refresh), false);
        refreshBtn.setId(View.generateViewId());
        refreshBtn.setVisibility(View.GONE);
        refreshBtn.setOnClickListener(v -> {
            if (showingRoots) {
                openRootChooserAsync(currentSelectedItemName());
            } else if (currentRoot != null && dir != null) {
                loadDirectoryAsync(currentRoot, dir, currentSelectedItemName());
            } else {
                initStorageAsync(false, null, null, null);
            }
        });
        actionBar.addView(refreshBtn, actionButtonLayoutParams(true));

        cancelBtn = createActionButton(getString(R.string.action_cancel), false);
        cancelBtn.setId(View.generateViewId());
        cancelBtn.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        actionBar.addView(cancelBtn, actionButtonLayoutParams(false));

        page.addView(actionBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Center content area: ListView + overlaid empty/loading captions + status card
        FrameLayout content = new FrameLayout(this);

        list = new ListView(this);
        list.setId(View.generateViewId());
        list.setDivider(null);
        list.setDividerHeight(dp(4));
        list.setSelector(createListSelector());
        list.setDrawSelectorOnTop(false);
        list.setItemsCanFocus(false);
        list.setPadding(dp(56), dp(4), dp(56), dp(12));
        list.setClipToPadding(false);

        adapter = new ArrayAdapter<ListItem>(this, 0, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                TextView nameView;
                TextView subView;
                if (convertView instanceof LinearLayout) {
                    row = (LinearLayout) convertView;
                    nameView = (TextView) row.getChildAt(0);
                    subView = (TextView) row.getChildAt(1);
                } else {
                    row = new LinearLayout(PickActivity.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(18), dp(11), dp(18), dp(11));

                    nameView = new TextView(PickActivity.this);
                    nameView.setTextSize(17);
                    nameView.setTypeface(Typeface.MONOSPACE);
                    nameView.setSingleLine(true);
                    nameView.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(nameView, new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                    subView = new TextView(PickActivity.this);
                    subView.setTextSize(13);
                    subView.setTypeface(Typeface.MONOSPACE);
                    subView.setSingleLine(true);
                    subView.setTextColor(MUTED);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    slp.leftMargin = dp(16);
                    row.addView(subView, slp);
                }

                ListItem item = getItem(position);
                if (item != null) {
                    nameView.setText(item.label);
                    if (item.kind == ListItem.Kind.ROOT) {
                        nameView.setTextColor(SKY);
                        nameView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    } else if (item.kind == ListItem.Kind.UP) {
                        nameView.setTextColor(BLUE);
                        nameView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    } else if (item.kind == ListItem.Kind.DIR) {
                        nameView.setTextColor(SKY);
                        nameView.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
                    } else {
                        nameView.setTextColor((mode == Mode.OPEN_TREE || item.dimmed) ? FILE_MUTED : INK);
                        nameView.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
                    }
                    if (TextUtils.isEmpty(item.subtitle)) {
                        subView.setVisibility(View.GONE);
                    } else {
                        subView.setText(item.subtitle);
                        subView.setVisibility(View.VISIBLE);
                    }
                }
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(this::onEntry);
        list.setOnKeyListener(this::onListKey);

        content.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyCaption = new TextView(this);
        emptyCaption.setTextColor(MUTED);
        emptyCaption.setTextSize(15);
        emptyCaption.setTypeface(Typeface.MONOSPACE);
        emptyCaption.setFocusable(false);
        emptyCaption.setClickable(false);
        emptyCaption.setVisibility(View.GONE);
        FrameLayout.LayoutParams emptyLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        emptyLp.setMargins(dp(74), dp(24), dp(74), dp(16));
        content.addView(emptyCaption, emptyLp);

        loadingCaption = new TextView(this);
        loadingCaption.setText(R.string.loading);
        loadingCaption.setTextColor(SKY);
        loadingCaption.setTextSize(15);
        loadingCaption.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        loadingCaption.setPadding(dp(20), dp(10), dp(20), dp(10));
        loadingCaption.setFocusable(false);
        loadingCaption.setClickable(false);
        GradientDrawable loadBg = new GradientDrawable();
        loadBg.setColor(CARD_BG);
        loadBg.setCornerRadius(dp(8));
        loadBg.setStroke(dp(1), BTN_BORDER);
        loadingCaption.setBackground(loadBg);
        loadingCaption.setVisibility(View.GONE);
        content.addView(loadingCaption, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Inline status card (for unmounted storage or missing permissions)
        statusCard = buildStatusCard();
        statusCard.setVisibility(View.GONE);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        cardLp.setMargins(dp(72), dp(16), dp(72), dp(16));
        content.addView(statusCard, cardLp);

        page.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Subtle bottom remote-control hint bar (with TV overscan bottom padding)
        hintView = new TextView(this);
        hintView.setTextColor(MUTED);
        hintView.setTextSize(13);
        hintView.setTypeface(Typeface.MONOSPACE);
        hintView.setGravity(Gravity.CENTER_VERTICAL);
        hintView.setBackgroundColor(0xFF0B142B);
        hintView.setPadding(dp(56), dp(10), dp(56), dp(22));
        page.addView(hintView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(page);
    }

    private LinearLayout.LayoutParams actionButtonLayoutParams(boolean addRightMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (addRightMargin) {
            lp.rightMargin = dp(10);
        }
        return lp;
    }

    private LinearLayout buildStatusCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(28), dp(24), dp(28), dp(24));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), BTN_BORDER);
        card.setBackground(bg);

        statusTitle = new TextView(this);
        statusTitle.setTextColor(SKY);
        statusTitle.setTextSize(20);
        statusTitle.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        card.addView(statusTitle);

        statusDetail = new TextView(this);
        statusDetail.setTextColor(BTN_TEXT);
        statusDetail.setTextSize(15);
        statusDetail.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(10);
        card.addView(statusDetail, dlp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(20);

        statusPrimaryBtn = createActionButton(getString(R.string.action_retry), true);
        statusPrimaryBtn.setId(View.generateViewId());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.rightMargin = dp(14);
        btnRow.addView(statusPrimaryBtn, plp);

        statusCancelBtn = createActionButton(getString(R.string.action_cancel), false);
        statusCancelBtn.setId(View.generateViewId());
        statusCancelBtn.setOnClickListener(v -> {
            setResult(RESULT_CANCELED);
            finish();
        });
        btnRow.addView(statusCancelBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Clamp all 4 directional focus links on both buttons.
        statusPrimaryBtn.setNextFocusUpId(statusPrimaryBtn.getId());
        statusPrimaryBtn.setNextFocusDownId(statusPrimaryBtn.getId());
        statusPrimaryBtn.setNextFocusLeftId(statusPrimaryBtn.getId());
        statusPrimaryBtn.setNextFocusRightId(statusCancelBtn.getId());

        statusCancelBtn.setNextFocusUpId(statusCancelBtn.getId());
        statusCancelBtn.setNextFocusDownId(statusCancelBtn.getId());
        statusCancelBtn.setNextFocusLeftId(statusPrimaryBtn.getId());
        statusCancelBtn.setNextFocusRightId(statusCancelBtn.getId());

        card.addView(btnRow, rlp);
        return card;
    }

    private TextView createActionButton(String label, boolean primary) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextSize(14);
        btn.setSingleLine(true);
        btn.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(primary ? 16 : 13), dp(10), dp(primary ? 16 : 13), dp(10));
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(false);
        btn.setClickable(true);
        btn.setBackground(createButtonBackground(primary));
        btn.setTextColor(createButtonTextColors());
        return btn;
    }

    private EditText createStyledEditText(String hint) {
        EditText edit = new EditText(this);
        edit.setHint(hint);
        edit.setHintTextColor(MUTED);
        edit.setTextColor(INK);
        edit.setTextSize(16);
        edit.setTypeface(Typeface.MONOSPACE);
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setImeOptions(EditorInfo.IME_ACTION_DONE
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_NAME_LENGTH)});
        edit.setPadding(dp(14), dp(10), dp(14), dp(10));

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(BTN_BG);
        focused.setCornerRadius(dp(8));
        focused.setStroke(dp(2), SKY);

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(CARD_BG);
        normal.setCornerRadius(dp(8));
        normal.setStroke(dp(1), BTN_BORDER);

        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, focused);
        bg.addState(new int[]{}, normal);
        edit.setBackground(bg);
        return edit;
    }

    private static boolean isImeSubmitAction(int actionId, KeyEvent event) {
        if (actionId == EditorInfo.IME_ACTION_DONE
                || actionId == EditorInfo.IME_ACTION_GO
                || actionId == EditorInfo.IME_ACTION_NEXT) {
            return true;
        }
        return actionId == EditorInfo.IME_NULL
                && event != null
                && event.getAction() == KeyEvent.ACTION_DOWN
                && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                        || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER);
    }

    private void hideKeyboard(View v) {
        if (v == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private void focusAfterFilenameEdit() {
        if (primaryBtn != null && primaryBtn.getVisibility() == View.VISIBLE && primaryBtn.isEnabled()) {
            primaryBtn.requestFocus();
            return;
        }
        View fallback = firstFocusableTopButton();
        if (fallback != null) {
            fallback.requestFocus();
        } else if (!items.isEmpty()) {
            focusListAt(0, loadGeneration.get());
        }
    }

    private Drawable createButtonBackground(boolean primary) {
        int radius = dp(8);

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(BLUE);
        focused.setCornerRadius(radius);
        focused.setStroke(dp(3), SKY);

        GradientDrawable pressed = new GradientDrawable();
        pressed.setColor(BLUE_PRESSED);
        pressed.setCornerRadius(radius);
        pressed.setStroke(dp(3), SKY);

        GradientDrawable disabled = new GradientDrawable();
        disabled.setColor(BTN_DISABLED_BG);
        disabled.setCornerRadius(radius);
        disabled.setStroke(dp(1), BTN_DISABLED_BORDER);

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(BTN_BG);
        normal.setCornerRadius(radius);
        normal.setStroke(dp(primary ? 2 : 1), primary ? BTN_PRIMARY_BORDER : BTN_BORDER);

        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, pressed);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{-android.R.attr.state_enabled}, disabled);
        states.addState(new int[]{}, normal);
        return states;
    }

    private ColorStateList createButtonTextColors() {
        int[][] states = new int[][]{
                new int[]{android.R.attr.state_pressed},
                new int[]{android.R.attr.state_focused},
                new int[]{-android.R.attr.state_enabled},
                new int[]{}
        };
        int[] colors = new int[]{
                BG,
                BG,
                BTN_DISABLED_TEXT,
                BTN_TEXT
        };
        return new ColorStateList(states, colors);
    }

    private Drawable createListSelector() {
        int radius = dp(8);

        GradientDrawable focusedBase = new GradientDrawable();
        focusedBase.setColor(ROW_FOCUS_BG);
        focusedBase.setCornerRadius(radius);
        focusedBase.setStroke(dp(2), BLUE);

        GradientDrawable focusedBar = new GradientDrawable();
        focusedBar.setColor(SKY);
        focusedBar.setCornerRadius(dp(2));

        LayerDrawable focusedLayer = new LayerDrawable(new Drawable[]{focusedBase, focusedBar});
        focusedLayer.setLayerGravity(1, Gravity.START | Gravity.FILL_VERTICAL);
        focusedLayer.setLayerWidth(1, dp(5));
        focusedLayer.setLayerInset(1, dp(3), dp(6), 0, dp(6));

        GradientDrawable pressedBase = new GradientDrawable();
        pressedBase.setColor(ROW_PRESSED_BG);
        pressedBase.setCornerRadius(radius);
        pressedBase.setStroke(dp(2), SKY);

        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_pressed}, pressedBase);
        selector.addState(new int[]{android.R.attr.state_focused}, focusedLayer);
        selector.addState(new int[]{android.R.attr.state_selected}, focusedLayer);
        selector.addState(new int[]{}, new ColorDrawable(0x00000000));
        return selector;
    }

    private void setButtonEnabled(TextView btn, boolean enabled) {
        if (btn == null) return;
        btn.setEnabled(enabled);
        btn.setFocusable(enabled);
        btn.setClickable(enabled);
    }

    // -------------------------------------------------------------------------
    // Rendering (pure UI thread, zero filesystem I/O)
    // -------------------------------------------------------------------------

    private void showStatusCard(String title, String detail, String primaryLabel, View.OnClickListener primaryAction) {
        endLoad();
        actionBar.setVisibility(View.GONE);
        if (nameRow != null) {
            nameRow.setVisibility(View.GONE);
        }
        list.setVisibility(View.GONE);
        emptyCaption.setVisibility(View.GONE);
        pathView.setText(title);
        hintView.setText(R.string.hint_status);

        statusTitle.setText(title);
        statusDetail.setText(detail);
        statusPrimaryBtn.setText(primaryLabel);
        statusPrimaryBtn.setOnClickListener(primaryAction);
        statusCard.setVisibility(View.VISIBLE);
        focusView(statusPrimaryBtn, loadGeneration.get());
    }

    private void hideStatusCard() {
        statusCard.setVisibility(View.GONE);
        actionBar.setVisibility(View.VISIBLE);
        list.setVisibility(View.VISIBLE);
    }

    private void renderUnmounted() {
        items.clear();
        adapter.notifyDataSetChanged();
        showStatusCard(
                getString(R.string.unmounted_title),
                getString(R.string.unmounted_detail),
                getString(R.string.action_retry),
                v -> initStorageAsync(false, null, null, null));
    }

    private void renderRoots(String selectRootId, long gen) {
        if (permissionDenied) return;
        hideStatusCard();

        if (nameRow != null) {
            nameRow.setVisibility(View.GONE);
        }
        pathView.setText(R.string.storage_header);
        hintView.setText(R.string.hint_roots);
        emptyCaption.setVisibility(View.GONE);

        items.clear();
        int focusIdx = 0;
        for (int i = 0; i < roots.size(); i++) {
            StoragePaths.StorageRoot r = roots.get(i);
            items.add(new ListItem(
                    ListItem.Kind.ROOT,
                    r.dir,
                    r,
                    r.id,
                    "\u25B8 " + r.title,
                    r.local ? getString(R.string.local_root_subtitle) : r.dir.getAbsolutePath(),
                    false));
            if (selectRootId != null && selectRootId.equals(r.id)) {
                focusIdx = i;
            }
        }
        pendingSelectedItemName = null;

        if (primaryBtn != null) {
            primaryBtn.setVisibility(View.GONE);
            setButtonEnabled(primaryBtn, false);
        }
        upBtn.setVisibility(View.GONE);
        setButtonEnabled(upBtn, false);
        if (newFolderBtn != null) {
            newFolderBtn.setVisibility(View.GONE);
            setButtonEnabled(newFolderBtn, false);
        }
        storageBtn.setVisibility(View.GONE);
        setButtonEnabled(storageBtn, false);
        if (filterBtn != null) {
            filterBtn.setVisibility(View.GONE);
            setButtonEnabled(filterBtn, false);
        }
        refreshBtn.setVisibility(View.VISIBLE);
        setButtonEnabled(refreshBtn, true);
        cancelBtn.setVisibility(View.VISIBLE);
        setButtonEnabled(cancelBtn, true);

        adapter.notifyDataSetChanged();
        updateFocusLinks();
        focusListAt(focusIdx, gen);
    }

    private void applyDirSnapshot(DirSnapshot snapshot, String selectName, long gen) {
        currentRoot = snapshot.root;
        dir = snapshot.dir;
        currentDirCanon = snapshot.dirCanon;
        currentDirWritable = snapshot.writable;
        currentDirReadable = snapshot.readable;
        lastLoadedEntries = snapshot.entries;
        renderDirectoryFromCache(selectName, gen, true);
    }

    private void renderDirectoryFromCache(String selectName, long gen, boolean applyInitialFocus) {
        if (permissionDenied) return;
        hideStatusCard();

        if (nameRow != null) {
            nameRow.setVisibility(View.VISIBLE);
        }

        pathView.setText(displayPathForCurrentDir());
        hintView.setText(mode == Mode.OPEN_TREE
                ? R.string.hint_tree
                : (mode == Mode.CREATE_FILE ? R.string.hint_create : R.string.hint_file));

        items.clear();
        boolean upAvailable = canGoUp();
        if (upAvailable) {
            items.add(new ListItem(
                    ListItem.Kind.UP,
                    null,
                    null,
                    null,
                    "\u21B0 " + getString(isAtCurrentRoot() ? R.string.switch_storage : R.string.up_one_folder),
                    "",
                    false));
        }

        int dirCount = 0;
        int shownEntryCount = 0;
        int totalEntryCount = 0;
        int matchedIndex = -1;

        if (currentDirReadable && lastLoadedEntries != null) {
            totalEntryCount = lastLoadedEntries.size();
            List<LoadedEntry> dirs = new ArrayList<>();
            List<LoadedEntry> matchedFiles = new ArrayList<>();
            List<LoadedEntry> otherFiles = new ArrayList<>();

            boolean filterActive = hasMimeFilter();
            for (LoadedEntry le : lastLoadedEntries) {
                if (le.entry.directory) {
                    dirs.add(le);
                } else if (!filterActive || le.mimeMatch) {
                    matchedFiles.add(le);
                } else {
                    otherFiles.add(le);
                }
            }

            for (LoadedEntry le : dirs) {
                dirCount++;
                shownEntryCount++;
                if (selectName != null && selectName.equals(le.entry.name)) {
                    matchedIndex = items.size();
                }
                items.add(new ListItem(
                        ListItem.Kind.DIR,
                        le.entry.file,
                        currentRoot,
                        le.entry.name,
                        "\u25B8 " + le.entry.name + "/",
                        "",
                        false));
            }
            for (LoadedEntry le : matchedFiles) {
                shownEntryCount++;
                if (selectName != null && selectName.equals(le.entry.name)) {
                    matchedIndex = items.size();
                }
                items.add(new ListItem(
                        ListItem.Kind.FILE,
                        le.entry.file,
                        currentRoot,
                        le.entry.name,
                        le.entry.name,
                        formatSize(le.entry.length),
                        false));
            }
            if (showAllFiles) {
                for (LoadedEntry le : otherFiles) {
                    shownEntryCount++;
                    if (selectName != null && selectName.equals(le.entry.name)) {
                        matchedIndex = items.size();
                    }
                    items.add(new ListItem(
                            ListItem.Kind.FILE,
                            le.entry.file,
                            currentRoot,
                            le.entry.name,
                            le.entry.name,
                            formatSize(le.entry.length),
                            true));
                }
            }
        }
        pendingSelectedItemName = null;

        // Configure empty / unreadable caption positioned directly below UP row (or near top)
        if (!currentDirReadable) {
            emptyCaption.setText(R.string.unreadable_dir);
            positionEmptyCaption(upAvailable);
            emptyCaption.setVisibility(View.VISIBLE);
        } else if (shownEntryCount == 0) {
            if (totalEntryCount > 0 && hasMimeFilter() && !showAllFiles) {
                emptyCaption.setText(R.string.empty_filtered);
            } else if (mode == Mode.CREATE_FILE && !currentDirWritable) {
                emptyCaption.setText(R.string.empty_read_only);
            } else {
                emptyCaption.setText(mode == Mode.OPEN_TREE
                        ? R.string.empty_tree
                        : (mode == Mode.CREATE_FILE ? R.string.empty_create : R.string.empty));
            }
            positionEmptyCaption(upAvailable);
            emptyCaption.setVisibility(View.VISIBLE);
        } else {
            emptyCaption.setVisibility(View.GONE);
        }

        // Configure actionBar buttons
        if (primaryBtn != null) {
            primaryBtn.setVisibility(View.VISIBLE);
            boolean primaryEnabled = currentDirReadable
                    && (mode != Mode.CREATE_FILE || currentDirWritable);
            setButtonEnabled(primaryBtn, primaryEnabled);
        }
        upBtn.setVisibility(View.VISIBLE);
        setButtonEnabled(upBtn, upAvailable);

        if (newFolderBtn != null) {
            newFolderBtn.setVisibility(View.VISIBLE);
            setButtonEnabled(newFolderBtn, currentDirReadable && currentDirWritable);
        }

        if (roots.size() > 1) {
            storageBtn.setVisibility(View.VISIBLE);
            setButtonEnabled(storageBtn, true);
        } else {
            storageBtn.setVisibility(View.GONE);
            setButtonEnabled(storageBtn, false);
        }

        if (filterBtn != null) {
            if (hasMimeFilter()) {
                filterBtn.setVisibility(View.VISIBLE);
                filterBtn.setText(showAllFiles ? R.string.action_show_matching : R.string.action_show_all);
                setButtonEnabled(filterBtn, true);
            } else {
                filterBtn.setVisibility(View.GONE);
                setButtonEnabled(filterBtn, false);
            }
        }

        if (mode == Mode.OPEN_FILE) {
            refreshBtn.setVisibility(View.VISIBLE);
            setButtonEnabled(refreshBtn, true);
        } else {
            refreshBtn.setVisibility(View.GONE);
            setButtonEnabled(refreshBtn, false);
        }

        cancelBtn.setVisibility(View.VISIBLE);
        setButtonEnabled(cancelBtn, true);

        adapter.notifyDataSetChanged();
        updateFocusLinks();

        if (!applyInitialFocus) {
            return;
        }

        if (!currentDirReadable) {
            if (upBtn.isEnabled()) {
                focusView(upBtn, gen);
            } else if (!items.isEmpty()) {
                focusListAt(0, gen);
            } else {
                focusView(cancelBtn, gen);
            }
            return;
        }

        if (matchedIndex >= 0) {
            focusListAt(matchedIndex, gen);
            return;
        }

        // Smart initial focus for TV D-pad ergonomics:
        // In tree/create mode, if the folder is empty or has no subfolders to open,
        // land directly on SELECT THIS FOLDER / SAVE HERE!
        if ((mode == Mode.OPEN_TREE || mode == Mode.CREATE_FILE)
                && (shownEntryCount == 0 || dirCount == 0)
                && primaryBtn != null && primaryBtn.isEnabled()) {
            focusView(primaryBtn, gen);
        } else if (!items.isEmpty()) {
            int startPos = (upAvailable && shownEntryCount > 0) ? 1 : 0;
            focusListAt(startPos, gen);
        } else if (totalEntryCount > 0 && hasMimeFilter() && !showAllFiles
                && filterBtn != null && filterBtn.getVisibility() == View.VISIBLE) {
            focusView(filterBtn, gen);
        } else {
            View fallback = firstFocusableTopButton();
            if (fallback != null) {
                focusView(fallback, gen);
            }
        }
    }

    private void positionEmptyCaption(boolean hasUpRow) {
        ViewGroup.LayoutParams rawLp = emptyCaption.getLayoutParams();
        if (rawLp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rawLp;
            lp.topMargin = hasUpRow ? dp(70) : dp(24);
            emptyCaption.setLayoutParams(lp);
        }
    }

    private String displayPathForCurrentDir() {
        String base;
        if (currentRoot != null && currentRoot.local && currentDirCanon != null) {
            String rel = StoragePaths.relativePath(currentRoot.canonicalPath, currentDirCanon);
            String virtualPath = rel.isEmpty() ? "/" : "/" + rel;
            if (roots.size() == 1) {
                base = getString(R.string.path_format, virtualPath, getString(R.string.local_only_note));
            } else {
                base = getString(R.string.path_format, currentRoot.title, virtualPath);
            }
        } else {
            String rootTitle = currentRoot != null ? currentRoot.title : getString(R.string.storage_fallback);
            base = getString(R.string.path_format, rootTitle, dir != null ? dir.getAbsolutePath() : "");
        }
        if (mode == Mode.CREATE_FILE && currentDirReadable && !currentDirWritable) {
            return getString(R.string.path_read_only_format, base);
        }
        return base;
    }

    // -------------------------------------------------------------------------
    // Navigation & Focus management
    // -------------------------------------------------------------------------

    private boolean isAtCurrentRoot() {
        if (currentDirCanon == null || currentRoot == null) return true;
        return currentDirCanon.equals(currentRoot.canonicalPath);
    }

    private boolean canGoUp() {
        if (showingRoots || dir == null || currentRoot == null) return false;
        if (!isAtCurrentRoot()) return true;
        return roots.size() > 1;
    }

    private void goUp() {
        if (delivering || !canGoUp()) return;
        if (isAtCurrentRoot()) {
            openRootChooserAsync(currentRoot != null ? currentRoot.id : null);
            return;
        }
        final String childName = dir.getName();
        final File parent = dir.getParentFile();
        if (parent != null) {
            pendingSelectedItemName = childName;
            final StoragePaths.StorageRoot rootRef = currentRoot;
            final long gen = beginLoad();
            runIo(() -> {
                String parentCanon = StoragePaths.canonicalOrAbsolute(parent);
                boolean withinRoot = StoragePaths.isSameOrDescendant(rootRef.canonicalPath, parentCanon);
                if (!withinRoot) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                        endLoad();
                        if (roots.size() > 1) {
                            openRootChooserAsync(rootRef.id);
                        }
                    });
                    return;
                }
                final DirSnapshot snapshot = buildDirSnapshot(rootRef, parent);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
                    endLoad();
                    showingRoots = false;
                    applyDirSnapshot(snapshot, childName, gen);
                });
            });
        } else if (roots.size() > 1) {
            openRootChooserAsync(currentRoot != null ? currentRoot.id : null);
        }
    }

    private View firstFocusableTopButton() {
        TextView[] candidates = new TextView[]{
                primaryBtn, upBtn, newFolderBtn, storageBtn, filterBtn, refreshBtn, cancelBtn
        };
        for (TextView btn : candidates) {
            if (btn != null && btn.getVisibility() == View.VISIBLE && btn.isEnabled() && btn.isFocusable()) {
                return btn;
            }
        }
        return null;
    }

    private void updateFocusLinks() {
        boolean hasListItems = !items.isEmpty();
        list.setFocusable(hasListItems);

        View topTarget = firstFocusableTopButton();
        list.setNextFocusUpId(topTarget != null ? topTarget.getId() : View.NO_ID);

        List<TextView> enabledButtons = new ArrayList<>();
        TextView[] all = new TextView[]{
                primaryBtn, upBtn, newFolderBtn, storageBtn, filterBtn, refreshBtn, cancelBtn
        };
        for (TextView btn : all) {
            if (btn != null && btn.getVisibility() == View.VISIBLE && btn.isEnabled() && btn.isFocusable()) {
                enabledButtons.add(btn);
            }
        }

        boolean editVisible = nameRow != null && nameRow.getVisibility() == View.VISIBLE && filenameEdit != null;
        int listDownId = hasListItems ? list.getId() : View.NO_ID;
        int editUpId = editVisible ? filenameEdit.getId() : View.NO_ID;

        for (int i = 0; i < enabledButtons.size(); i++) {
            TextView btn = enabledButtons.get(i);
            btn.setNextFocusDownId(listDownId != View.NO_ID ? listDownId : btn.getId());
            btn.setNextFocusUpId(editUpId != View.NO_ID ? editUpId : btn.getId());
            btn.setNextFocusLeftId(i > 0 ? enabledButtons.get(i - 1).getId() : btn.getId());
            btn.setNextFocusRightId(i + 1 < enabledButtons.size() ? enabledButtons.get(i + 1).getId() : btn.getId());
        }

        if (editVisible) {
            int belowEditId = !enabledButtons.isEmpty()
                    ? enabledButtons.get(0).getId()
                    : (hasListItems ? list.getId() : filenameEdit.getId());
            filenameEdit.setNextFocusUpId(filenameEdit.getId());
            filenameEdit.setNextFocusDownId(belowEditId);
        }
    }

    private void focusView(View target, long gen) {
        if (target == null) return;
        target.post(() -> {
            if (isFinishing() || isDestroyed() || gen != loadGeneration.get()) return;
            target.requestFocus();
        });
    }

    private void focusListAt(int position, long gen) {
        if (items.isEmpty()) return;
        final int clamped = Math.max(0, Math.min(position, items.size() - 1));
        list.post(() -> {
            if (isFinishing() || isDestroyed() || gen != loadGeneration.get() || items.isEmpty()) {
                return;
            }
            int pos = Math.min(clamped, items.size() - 1);
            list.setSelection(pos);
            list.requestFocus();
        });
    }

    private boolean onListKey(View v, int keyCode, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;

        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getRepeatCount() > 0) return true;
            if (!showingRoots && primaryBtn != null && primaryBtn.getVisibility() == View.VISIBLE && primaryBtn.isEnabled()) {
                primaryBtn.requestFocus();
                return true;
            }
            View top = firstFocusableTopButton();
            if (top != null) {
                top.requestFocus();
            }
            return true;
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.getRepeatCount() > 0) return true;
            if (!showingRoots && canGoUp()) {
                goUp();
            }
            return true;
        }

        return false;
    }

    private void onEntry(AdapterView<?> parent, View v, int position, long id) {
        if (delivering || position < 0 || position >= items.size()) return;
        ListItem item = items.get(position);
        switch (item.kind) {
            case ROOT:
                loadDirectoryAsync(item.root, item.root.dir, null);
                break;
            case UP:
                goUp();
                break;
            case DIR:
                loadDirectoryAsync(currentRoot, item.file, null);
                break;
            case FILE:
                if (mode == Mode.OPEN_TREE) {
                    Toast.makeText(this, R.string.pick_folder, Toast.LENGTH_SHORT).show();
                    if (primaryBtn != null && primaryBtn.isEnabled()) {
                        primaryBtn.requestFocus();
                    }
                } else if (mode == Mode.CREATE_FILE) {
                    if (filenameEdit != null && item.name != null) {
                        filenameEdit.setText(item.name);
                        filenameEdit.setSelection(item.name.length());
                    }
                    focusAfterFilenameEdit();
                } else {
                    deliver(item.file);
                }
                break;
        }
    }

    // -------------------------------------------------------------------------
    // Dialogs (New Folder & Overwrite Confirmation)
    // -------------------------------------------------------------------------

    private void dismissActiveDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) {
                    activeDialog.dismiss();
                }
            } catch (IllegalArgumentException ignored) {
            }
            activeDialog = null;
        }
    }

    private void showNewFolderDialog() {
        if (isFinishing() || isDestroyed() || delivering
                || (activeDialog != null && activeDialog.isShowing())) {
            return;
        }
        final StoragePaths.StorageRoot dialogRoot = currentRoot;
        final File parentDir = dir;
        if (dialogRoot == null || parentDir == null) return;
        final List<StoragePaths.StorageRoot> rootsSnapshot = new ArrayList<>(roots);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(22), dp(24), dp(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), BTN_BORDER);
        box.setBackground(bg);

        TextView heading = new TextView(this);
        heading.setText(R.string.new_folder_title);
        heading.setTextColor(SKY);
        heading.setTextSize(19);
        heading.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(heading);

        EditText input = createStyledEditText(getString(R.string.new_folder_hint));
        input.setId(View.generateViewId());
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(14);
        box.addView(input, ilp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(18);

        TextView dialogCancelBtn = createActionButton(getString(R.string.action_cancel), false);
        dialogCancelBtn.setId(View.generateViewId());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(12);
        btnRow.addView(dialogCancelBtn, clp);

        TextView createBtn = createActionButton(getString(R.string.action_create), true);
        createBtn.setId(View.generateViewId());
        btnRow.addView(createBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Clamp all 4 focus directions on dialog buttons & input up/down.
        input.setNextFocusUpId(input.getId());
        input.setNextFocusDownId(createBtn.getId());

        dialogCancelBtn.setNextFocusUpId(input.getId());
        dialogCancelBtn.setNextFocusDownId(dialogCancelBtn.getId());
        dialogCancelBtn.setNextFocusLeftId(dialogCancelBtn.getId());
        dialogCancelBtn.setNextFocusRightId(createBtn.getId());

        createBtn.setNextFocusUpId(input.getId());
        createBtn.setNextFocusDownId(createBtn.getId());
        createBtn.setNextFocusLeftId(dialogCancelBtn.getId());
        createBtn.setNextFocusRightId(createBtn.getId());

        box.addView(btnRow, rlp);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(box)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(0x00000000));
        }
        dialog.setOnDismissListener(d -> {
            if (activeDialog == d) {
                activeDialog = null;
            }
        });

        final boolean[] busy = {false};
        final Context appCtx = getApplicationContext();

        Runnable doCreate = () -> {
            if (busy[0]) return;
            hideKeyboard(input);
            String raw = input.getText().toString();
            if (!StoragePaths.isValidDisplayName(raw)) {
                Toast.makeText(this, R.string.invalid_name, Toast.LENGTH_SHORT).show();
                input.requestFocus();
                return;
            }
            String cleanName = raw.trim();
            busy[0] = true;
            setButtonEnabled(createBtn, false);

            runIo(() -> {
                if (!parentDir.isDirectory()) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        busy[0] = false;
                        setButtonEnabled(createBtn, true);
                        Toast.makeText(this, R.string.no_storage, Toast.LENGTH_LONG).show();
                    });
                    return;
                }
                File target = new File(parentDir, cleanName);
                try {
                    if (!StoragePaths.isSameOrDescendant(parentDir.getCanonicalPath(), target.getCanonicalPath())) {
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            busy[0] = false;
                            setButtonEnabled(createBtn, true);
                            Toast.makeText(this, R.string.invalid_name, Toast.LENGTH_SHORT).show();
                        });
                        return;
                    }
                } catch (IOException e) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        busy[0] = false;
                        setButtonEnabled(createBtn, true);
                        Toast.makeText(this, R.string.create_folder_failed, Toast.LENGTH_SHORT).show();
                    });
                    return;
                }

                if (target.exists()) {
                    if (target.isDirectory()) {
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            dismissActiveDialog();
                            Toast.makeText(this, R.string.folder_exists_opened, Toast.LENGTH_SHORT).show();
                            loadDirectoryAsync(dialogRoot, target, null);
                        });
                    } else {
                        mainHandler.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            busy[0] = false;
                            setButtonEnabled(createBtn, true);
                            Toast.makeText(this, R.string.file_exists_conflict, Toast.LENGTH_SHORT).show();
                        });
                    }
                    return;
                }

                if (!parentDir.canWrite()) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        busy[0] = false;
                        setButtonEnabled(createBtn, true);
                        Toast.makeText(this, R.string.dir_read_only, Toast.LENGTH_LONG).show();
                    });
                    return;
                }

                if (target.mkdir()) {
                    FileBroker.notifyParentChangedStatic(appCtx, parentDir, rootsSnapshot);
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        dismissActiveDialog();
                        loadDirectoryAsync(dialogRoot, target, null);
                    });
                } else {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        busy[0] = false;
                        setButtonEnabled(createBtn, true);
                        Toast.makeText(this, R.string.create_folder_failed, Toast.LENGTH_LONG).show();
                    });
                }
            });
        };

        dialogCancelBtn.setOnClickListener(v -> {
            hideKeyboard(input);
            dismissActiveDialog();
        });
        createBtn.setOnClickListener(v -> doCreate.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (isImeSubmitAction(actionId, event)) {
                hideKeyboard(v);
                createBtn.requestFocus();
                return true;
            }
            return false;
        });

        activeDialog = dialog;
        dialog.show();
        input.requestFocus();
    }

    private void showOverwriteDialog(
            File parentDir,
            File target,
            String displayName,
            List<StoragePaths.StorageRoot> rootsSnapshot) {
        if (isFinishing() || isDestroyed() || (activeDialog != null && activeDialog.isShowing())) {
            return;
        }

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(22), dp(24), dp(20));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD_BG);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), BTN_BORDER);
        box.setBackground(bg);

        TextView heading = new TextView(this);
        heading.setText(R.string.overwrite_title);
        heading.setTextColor(SKY);
        heading.setTextSize(19);
        heading.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(heading);

        TextView message = new TextView(this);
        message.setText(getString(R.string.overwrite_detail, displayName));
        message.setTextColor(BTN_TEXT);
        message.setTextSize(15);
        message.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(12);
        box.addView(message, mlp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(20);

        TextView dialogCancelBtn = createActionButton(getString(R.string.action_cancel), false);
        dialogCancelBtn.setId(View.generateViewId());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = dp(12);
        btnRow.addView(dialogCancelBtn, clp);

        TextView overwriteBtn = createActionButton(getString(R.string.action_overwrite), true);
        overwriteBtn.setId(View.generateViewId());
        btnRow.addView(overwriteBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Clamp all 4 directional focus links on both buttons.
        dialogCancelBtn.setNextFocusUpId(dialogCancelBtn.getId());
        dialogCancelBtn.setNextFocusDownId(dialogCancelBtn.getId());
        dialogCancelBtn.setNextFocusLeftId(dialogCancelBtn.getId());
        dialogCancelBtn.setNextFocusRightId(overwriteBtn.getId());

        overwriteBtn.setNextFocusUpId(overwriteBtn.getId());
        overwriteBtn.setNextFocusDownId(overwriteBtn.getId());
        overwriteBtn.setNextFocusLeftId(dialogCancelBtn.getId());
        overwriteBtn.setNextFocusRightId(overwriteBtn.getId());

        box.addView(btnRow, rlp);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setView(box)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(0x00000000));
        }
        dialog.setOnDismissListener(d -> {
            if (activeDialog == d) {
                activeDialog = null;
            }
        });

        dialogCancelBtn.setOnClickListener(v -> dismissActiveDialog());
        overwriteBtn.setOnClickListener(v -> {
            dismissActiveDialog();
            finishOverwriteCreate(parentDir, target, rootsSnapshot);
        });

        activeDialog = dialog;
        dialog.show();
        dialogCancelBtn.post(dialogCancelBtn::requestFocus);
    }

    // -------------------------------------------------------------------------
    // Result delivery (validated on ioExecutor, guarded against double submit)
    // -------------------------------------------------------------------------

    private void deliver(File f) {
        if (delivering || f == null) return;
        delivering = true;
        final String action = getIntent() != null ? getIntent().getAction() : null;
        final List<StoragePaths.StorageRoot> rootsSnapshot = new ArrayList<>(roots);
        final Context appCtx = getApplicationContext();

        runIo(() -> {
            if (!f.isFile() || !f.canRead()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.file_unreadable, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            final String docId;
            try {
                docId = FileBroker.docIdFor(appCtx, f, rootsSnapshot);
            } catch (IllegalArgumentException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.file_unreadable, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            final String mime = FileBroker.mimeOf(f);
            final boolean grantWrite = !Intent.ACTION_GET_CONTENT.equals(action) && f.canWrite();

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Uri uri = DocumentsContract.buildDocumentUri(FileBroker.AUTHORITY, docId);
                Intent result = new Intent();
                result.setDataAndType(uri, mime);
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION;
                if (grantWrite) {
                    flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                }
                result.addFlags(flags);
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private void deliverCreate() {
        if (delivering) return;
        final File parentDir = dir;
        if (parentDir == null) {
            Toast.makeText(this, R.string.no_storage, Toast.LENGTH_LONG).show();
            return;
        }
        final String raw = filenameEdit != null ? filenameEdit.getText().toString() : "";
        if (!StoragePaths.isValidDisplayName(raw)) {
            Toast.makeText(this, R.string.invalid_name, Toast.LENGTH_SHORT).show();
            if (filenameEdit != null) filenameEdit.requestFocus();
            return;
        }
        hideKeyboard(filenameEdit);
        delivering = true;
        final String cleanName = raw.trim();
        final List<StoragePaths.StorageRoot> rootsSnapshot = new ArrayList<>(roots);
        final Context appCtx = getApplicationContext();

        runIo(() -> {
            if (!parentDir.isDirectory()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.no_storage, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            File target = new File(parentDir, cleanName);
            try {
                if (!StoragePaths.isSameOrDescendant(parentDir.getCanonicalPath(), target.getCanonicalPath())) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        delivering = false;
                        Toast.makeText(this, R.string.invalid_name, Toast.LENGTH_SHORT).show();
                    });
                    return;
                }
            } catch (IOException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.create_file_failed, Toast.LENGTH_LONG).show();
                });
                return;
            }

            if (target.exists()) {
                if (target.isDirectory()) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        delivering = false;
                        Toast.makeText(this, R.string.folder_exists_conflict, Toast.LENGTH_SHORT).show();
                    });
                    return;
                }
                if (!target.canWrite()) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        delivering = false;
                        Toast.makeText(this, R.string.file_read_only, Toast.LENGTH_LONG).show();
                    });
                    return;
                }
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    showOverwriteDialog(parentDir, target, cleanName, rootsSnapshot);
                });
                return;
            }

            if (!parentDir.canWrite()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.dir_read_only, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }

            try {
                if (!target.createNewFile() && !target.exists()) {
                    mainHandler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        delivering = false;
                        Toast.makeText(this, R.string.create_file_failed, Toast.LENGTH_LONG).show();
                    });
                    return;
                }
            } catch (IOException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.create_file_failed, Toast.LENGTH_LONG).show();
                });
                return;
            }

            final String docId;
            try {
                docId = FileBroker.docIdFor(appCtx, target, rootsSnapshot);
            } catch (IllegalArgumentException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.create_file_failed, Toast.LENGTH_LONG).show();
                });
                return;
            }
            FileBroker.notifyParentChangedStatic(appCtx, parentDir, rootsSnapshot);

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Uri uri = DocumentsContract.buildDocumentUri(FileBroker.AUTHORITY, docId);
                Intent result = new Intent();
                result.setData(uri);
                result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private void finishOverwriteCreate(
            File parentDir,
            File target,
            List<StoragePaths.StorageRoot> rootsSnapshot) {
        if (delivering) return;
        delivering = true;
        final Context appCtx = getApplicationContext();

        runIo(() -> {
            if (!target.isFile() || !target.canWrite()) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.file_read_only, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            final String docId;
            try {
                docId = FileBroker.docIdFor(appCtx, target, rootsSnapshot);
            } catch (IllegalArgumentException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.create_file_failed, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            FileBroker.notifyParentChangedStatic(appCtx, parentDir, rootsSnapshot);

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Uri uri = DocumentsContract.buildDocumentUri(FileBroker.AUTHORITY, docId);
                Intent result = new Intent();
                result.setData(uri);
                result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private void deliverTree(File targetDir) {
        if (delivering) return;
        if (targetDir == null) {
            Toast.makeText(this, R.string.no_storage, Toast.LENGTH_LONG).show();
            return;
        }
        delivering = true;
        final List<StoragePaths.StorageRoot> rootsSnapshot = new ArrayList<>(roots);
        final Context appCtx = getApplicationContext();

        runIo(() -> {
            if (!targetDir.isDirectory() || !targetDir.canRead() || targetDir.list() == null) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.unreadable_dir, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            final String docId;
            try {
                docId = FileBroker.docIdFor(appCtx, targetDir, rootsSnapshot);
            } catch (IllegalArgumentException e) {
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    delivering = false;
                    Toast.makeText(this, R.string.no_storage, Toast.LENGTH_LONG).show();
                    reloadCurrentDir();
                });
                return;
            }
            final boolean grantWrite = targetDir.canWrite();

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                Uri uri = DocumentsContract.buildTreeDocumentUri(FileBroker.AUTHORITY, docId);
                Intent result = new Intent();
                result.setData(uri);
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
                if (grantWrite) {
                    flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                }
                result.addFlags(flags);
                setResult(RESULT_OK, result);
                finish();
            });
        });
    }

    private void reloadCurrentDir() {
        if (currentRoot != null && dir != null) {
            loadDirectoryAsync(currentRoot, dir, currentSelectedItemName());
        } else {
            initStorageAsync(false, null, null, null);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (filenameEdit != null && filenameEdit.hasFocus()) {
            hideKeyboard(filenameEdit);
            focusAfterFilenameEdit();
            return;
        }
        if (!permissionDenied && !showingRoots && canGoUp()) {
            goUp();
        } else {
            setResult(RESULT_CANCELED);
            finish();
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
