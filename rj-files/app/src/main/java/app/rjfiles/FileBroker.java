package app.rjfiles;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A DocumentsProvider over all mounted storage roots (primary external storage,
 * portable USB drives under /storage/&lt;UUID&gt;, and an always-available internal
 * fallback root at filesDir/Storage with rootId "local"), so the picker and SAF
 * callers can browse, create, read, write, rename, and delete files and folders
 * even when an adopted SD/USB drive is unplugged.
 *
 * Document ids are "&lt;rootId&gt;:&lt;path relative to that root&gt;", keeping
 * full backwards compatibility with "primary:&lt;rel&gt;".
 */
public class FileBroker extends DocumentsProvider {

    static final String AUTHORITY = "app.rjfiles";
    static final String EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents";

    private static final File STORAGE_PARENT = new File("/storage");
    private static final String LOCAL_STORAGE_SUBDIR = "Storage";
    private static final long ROOTS_CACHE_TTL_MS = 1500L;

    private static final Object MUTATION_LOCK = new Object();
    private static final Object LOCAL_DIR_LOCK = new Object();
    private static final Object ROOTS_CACHE_LOCK = new Object();
    private static final Object IO_HANDLER_LOCK = new Object();

    private static volatile File sLocalStorageDir;
    private static List<StoragePaths.StorageRoot> sCachedRoots;
    private static long sCachedRootsAtMs;
    private static volatile Handler sIoHandler;

    private static final StoragePaths.SymlinkCheck OS_SYMLINK_CHECK = new StoragePaths.SymlinkCheck() {
        @Override
        public boolean isSymlink(File f) {
            return FileBroker.isSymlink(f);
        }

        @Override
        public boolean existsNoFollow(File f) {
            return FileBroker.existsNoFollow(f);
        }
    };

    private static final StoragePaths.SameFileCheck OS_SAME_FILE_CHECK = FileBroker::isSameFile;

    private static final String[] DEFAULT_ROOT_PROJECTION = {
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES};
    private static final String[] DEFAULT_DOC_PROJECTION = {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};

    static File primaryDir() {
        File r = Environment.getExternalStorageDirectory();
        return r != null ? r : new File("/storage/emulated/0");
    }

    static File localStorageDir(Context context) {
        File cached = sLocalStorageDir;
        if (cached != null && cached.isDirectory()) {
            return cached;
        }
        synchronized (LOCAL_DIR_LOCK) {
            cached = sLocalStorageDir;
            if (cached != null && cached.isDirectory()) {
                return cached;
            }
            if (context == null) {
                return null;
            }
            Context appCtx = context.getApplicationContext() != null
                    ? context.getApplicationContext()
                    : context;
            File filesDir = appCtx.getFilesDir();
            if (filesDir == null) {
                return null;
            }
            File dir = new File(filesDir, LOCAL_STORAGE_SUBDIR);
            boolean freshlyCreated = !dir.exists();
            if (freshlyCreated && !dir.mkdirs() && !dir.isDirectory()) {
                return null;
            }
            if (!dir.isDirectory()) {
                return null;
            }
            if (freshlyCreated) {
                // Seed convenient ready-to-pick subfolders on first initialization.
                new File(dir, "Tiviate").mkdir();
                new File(dir, "Downloads").mkdir();
            }
            sLocalStorageDir = dir;
            return dir;
        }
    }

    static boolean isUsableStorageDir(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory() || !dir.canRead()) {
            return false;
        }
        try {
            String state = Environment.getExternalStorageState(dir);
            if (!Environment.MEDIA_MOUNTED.equals(state)
                    && !Environment.MEDIA_MOUNTED_READ_ONLY.equals(state)
                    && !Environment.MEDIA_UNKNOWN.equals(state)) {
                return false;
            }
        } catch (RuntimeException ignored) {
            // Fall back to direct filesystem check below.
        }
        return dir.list() != null;
    }

    static void invalidateRootsCache() {
        synchronized (ROOTS_CACHE_LOCK) {
            sCachedRoots = null;
            sCachedRootsAtMs = 0L;
        }
    }

    static List<StoragePaths.StorageRoot> discoverRoots(Context context) {
        invalidateRootsCache();
        List<StoragePaths.StorageRoot> roots = Collections.unmodifiableList(
                StoragePaths.discoverRoots(
                        primaryDir(),
                        STORAGE_PARENT,
                        localStorageDir(context),
                        FileBroker::isUsableStorageDir));
        synchronized (ROOTS_CACHE_LOCK) {
            sCachedRoots = roots;
            sCachedRootsAtMs = SystemClock.elapsedRealtime();
        }
        return roots;
    }

    static List<StoragePaths.StorageRoot> discoverRootsCached(Context context) {
        synchronized (ROOTS_CACHE_LOCK) {
            if (sCachedRoots != null
                    && (SystemClock.elapsedRealtime() - sCachedRootsAtMs) < ROOTS_CACHE_TTL_MS) {
                return sCachedRoots;
            }
        }
        return discoverRoots(context);
    }

    static String docIdFor(Context context, File f, List<StoragePaths.StorageRoot> roots) {
        List<StoragePaths.StorageRoot> effectiveRoots =
                roots != null ? roots : discoverRootsCached(context);
        return StoragePaths.docIdFor(
                f, effectiveRoots, primaryDir(), STORAGE_PARENT, localStorageDir(context));
    }

    static File fileForDocIdStatic(
            Context context, String docId, List<StoragePaths.StorageRoot> roots)
            throws FileNotFoundException {
        List<StoragePaths.StorageRoot> effectiveRoots =
                roots != null ? roots : discoverRootsCached(context);
        return StoragePaths.resolveFile(
                docId,
                effectiveRoots,
                primaryDir(),
                STORAGE_PARENT,
                localStorageDir(context),
                FileBroker::isUsableStorageDir);
    }

    static void notifyParentChangedStatic(
            Context context, File parent, List<StoragePaths.StorageRoot> roots) {
        if (context == null || parent == null) return;
        try {
            ContentResolver cr = context.getContentResolver();
            if (cr == null) return;
            String parentDocId = docIdFor(context, parent, roots);
            cr.notifyChange(DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocId), null);
        } catch (RuntimeException ignored) {
        }
    }

    static boolean isSymlink(File f) {
        if (f == null) return false;
        try {
            StructStat st = Os.lstat(f.getPath());
            return OsConstants.S_ISLNK(st.st_mode);
        } catch (ErrnoException | RuntimeException e) {
            return false;
        }
    }

    static boolean existsNoFollow(File f) {
        if (f == null) return false;
        try {
            Os.lstat(f.getPath());
            return true;
        } catch (ErrnoException e) {
            return false;
        } catch (RuntimeException e) {
            return f.exists();
        }
    }

    static boolean isSameFile(File a, File b) {
        if (a == null || b == null) return false;
        try {
            StructStat sa = Os.lstat(a.getPath());
            StructStat sb = Os.lstat(b.getPath());
            return sa.st_dev == sb.st_dev && sa.st_ino == sb.st_ino;
        } catch (ErrnoException | RuntimeException e) {
            return false;
        }
    }

    static String mimeOf(File f) {
        if (f == null) return "application/octet-stream";
        if (f.isDirectory()) return Document.MIME_TYPE_DIR;
        return mimeOfFileName(f.getName());
    }

    private static String mimeOfFileName(String name) {
        if (name == null) return "application/octet-stream";
        int dot = name.lastIndexOf('.');
        String mime = (dot > 0 && dot < name.length() - 1)
                ? MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        name.substring(dot + 1).toLowerCase(Locale.US))
                : null;
        return mime != null ? mime : "application/octet-stream";
    }

    private static Handler getIoHandler() {
        Handler h = sIoHandler;
        if (h != null) return h;
        synchronized (IO_HANDLER_LOCK) {
            if (sIoHandler == null) {
                HandlerThread thread = new HandlerThread("FileBrokerIo");
                thread.setDaemon(true);
                thread.start();
                sIoHandler = new Handler(thread.getLooper());
            }
            return sIoHandler;
        }
    }

    private static void put(
            MatrixCursor.RowBuilder row, String[] projection, String column, Object value) {
        for (String p : projection) {
            if (column.equals(p)) {
                row.add(column, value);
                return;
            }
        }
    }

    private void includeFile(
            MatrixCursor cursor,
            File f,
            List<StoragePaths.StorageRoot> roots,
            File localDir) {
        boolean isDir = f.isDirectory();
        long size = isDir ? 0L : f.length();
        long lastMod = f.lastModified();
        includeEntry(cursor, f, f.getName(), isDir, size, lastMod, roots, localDir);
    }

    private void includeEntry(
            MatrixCursor cursor,
            File f,
            String name,
            boolean isDir,
            long size,
            long lastMod,
            List<StoragePaths.StorageRoot> roots,
            File localDir) {
        String docId;
        try {
            docId = StoragePaths.docIdFor(f, roots, primaryDir(), STORAGE_PARENT, localDir);
        } catch (IllegalArgumentException e) {
            return;
        }

        String[] projection = cursor.getColumnNames();
        MatrixCursor.RowBuilder row = cursor.newRow();
        StoragePaths.StorageRoot matchingRoot = StoragePaths.findRootForDir(f, roots);
        String displayName;
        if (matchingRoot != null) {
            displayName = matchingRoot.title;
        } else {
            displayName = (name == null || name.isEmpty()) ? "Storage" : name;
        }

        put(row, projection, Document.COLUMN_DOCUMENT_ID, docId);
        put(row, projection, Document.COLUMN_DISPLAY_NAME, displayName);
        put(row, projection, Document.COLUMN_MIME_TYPE,
                isDir ? Document.MIME_TYPE_DIR : mimeOfFileName(name));
        put(row, projection, Document.COLUMN_SIZE, isDir ? null : size);
        put(row, projection, Document.COLUMN_LAST_MODIFIED, lastMod > 0L ? lastMod : null);

        int flags = 0;
        File parent = f.getParentFile();
        boolean parentWritable = (matchingRoot == null && parent != null && parent.canWrite());
        boolean selfWritable = f.canWrite();
        if (isDir) {
            if (selfWritable) {
                flags |= Document.FLAG_DIR_SUPPORTS_CREATE;
            }
            if (parentWritable) {
                flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
            }
        } else {
            if (selfWritable) {
                flags |= Document.FLAG_SUPPORTS_WRITE;
            }
            if (parentWritable) {
                flags |= Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
            }
        }
        put(row, projection, Document.COLUMN_FLAGS, flags);
    }

    private void notifyDocumentChanged(String docId) {
        Context ctx = getContext();
        if (ctx == null || docId == null) return;
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr == null) return;
            cr.notifyChange(DocumentsContract.buildDocumentUri(AUTHORITY, docId), null);
        } catch (RuntimeException ignored) {
        }
    }

    private void notifyDocumentAndParentChanged(File f) {
        Context ctx = getContext();
        if (ctx == null || f == null) return;
        List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
        try {
            notifyDocumentChanged(docIdFor(ctx, f, roots));
        } catch (RuntimeException ignored) {
        }
        File parent = f.getParentFile();
        if (parent != null) {
            notifyParentChangedStatic(ctx, parent, roots);
        }
    }

    @Override
    public boolean onCreate() {
        localStorageDir(getContext());
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : DEFAULT_ROOT_PROJECTION);
        String[] cols = cursor.getColumnNames();
        Context ctx = getContext();
        List<StoragePaths.StorageRoot> roots = discoverRoots(ctx);
        for (StoragePaths.StorageRoot r : roots) {
            MatrixCursor.RowBuilder row = cursor.newRow();
            int flags = Root.FLAG_LOCAL_ONLY | Root.FLAG_SUPPORTS_IS_CHILD;
            if (r.writable) {
                flags |= Root.FLAG_SUPPORTS_CREATE;
            }
            put(row, cols, Root.COLUMN_ROOT_ID, r.id);
            put(row, cols, Root.COLUMN_DOCUMENT_ID, r.id + ":");
            put(row, cols, Root.COLUMN_TITLE, r.title);
            put(row, cols, Root.COLUMN_FLAGS, flags);
            put(row, cols, Root.COLUMN_ICON, R.drawable.ic_launcher);
            put(row, cols, Root.COLUMN_AVAILABLE_BYTES, r.dir.getUsableSpace());
        }
        if (ctx != null && ctx.getContentResolver() != null) {
            cursor.setNotificationUri(ctx.getContentResolver(), DocumentsContract.buildRootsUri(AUTHORITY));
        }
        return cursor;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        Context ctx = getContext();
        List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
        File localDir = localStorageDir(ctx);
        File f = StoragePaths.resolveFile(
                documentId, roots, primaryDir(), STORAGE_PARENT, localDir, FileBroker::isUsableStorageDir);
        if (!f.exists()) {
            throw new FileNotFoundException(documentId);
        }
        String resolvedDocId;
        try {
            resolvedDocId = StoragePaths.docIdFor(f, roots, primaryDir(), STORAGE_PARENT, localDir);
        } catch (IllegalArgumentException e) {
            throw new FileNotFoundException(documentId);
        }
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : DEFAULT_DOC_PROJECTION);
        includeFile(cursor, f, roots, localDir);
        if (ctx != null && ctx.getContentResolver() != null) {
            cursor.setNotificationUri(
                    ctx.getContentResolver(),
                    DocumentsContract.buildDocumentUri(AUTHORITY, resolvedDocId));
        }
        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder)
            throws FileNotFoundException {
        Context ctx = getContext();
        List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
        File localDir = localStorageDir(ctx);
        File parent = StoragePaths.resolveFile(
                parentDocumentId, roots, primaryDir(), STORAGE_PARENT, localDir, FileBroker::isUsableStorageDir);
        if (!parent.exists() || !parent.isDirectory()) {
            throw new FileNotFoundException(parentDocumentId);
        }
        List<StoragePaths.DirEntry> children = StoragePaths.snapshotAndSort(parent);
        if (children == null) {
            throw new FileNotFoundException("Cannot list directory: " + parentDocumentId);
        }
        String resolvedDocId;
        try {
            resolvedDocId = StoragePaths.docIdFor(parent, roots, primaryDir(), STORAGE_PARENT, localDir);
        } catch (IllegalArgumentException e) {
            throw new FileNotFoundException(parentDocumentId);
        }
        MatrixCursor cursor = new MatrixCursor(projection != null ? projection : DEFAULT_DOC_PROJECTION);
        for (StoragePaths.DirEntry entry : children) {
            includeEntry(
                    cursor,
                    entry.file,
                    entry.name,
                    entry.directory,
                    entry.length,
                    entry.lastModified,
                    roots,
                    localDir);
        }
        if (ctx != null && ctx.getContentResolver() != null) {
            cursor.setNotificationUri(
                    ctx.getContentResolver(),
                    DocumentsContract.buildChildDocumentsUri(AUTHORITY, resolvedDocId));
        }
        return cursor;
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        Context ctx = getContext();
        File f = fileForDocIdStatic(ctx, documentId, discoverRootsCached(ctx));
        if (!f.exists()) {
            throw new FileNotFoundException(documentId);
        }
        return mimeOf(f);
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) {
            signal.throwIfCanceled();
        }
        if (mode == null) {
            throw new IllegalArgumentException("Mode must not be null");
        }
        int accessMode = ParcelFileDescriptor.parseMode(mode) & ~ParcelFileDescriptor.MODE_CREATE;
        Context ctx = getContext();
        File f = fileForDocIdStatic(ctx, documentId, discoverRootsCached(ctx));
        if (signal != null) {
            signal.throwIfCanceled();
        }
        if (!f.exists() || f.isDirectory()) {
            throw new FileNotFoundException(documentId);
        }
        boolean isWrite = (accessMode
                & (ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_READ_WRITE)) != 0;
        if (isWrite) {
            try {
                return ParcelFileDescriptor.open(
                        f, accessMode, getIoHandler(), e -> notifyDocumentAndParentChanged(f));
            } catch (FileNotFoundException e) {
                throw e;
            } catch (IOException e) {
                throw new FileNotFoundException("Could not open " + documentId + ": " + e.getMessage());
            }
        }
        return ParcelFileDescriptor.open(f, accessMode);
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName)
            throws FileNotFoundException {
        if (!StoragePaths.isValidDisplayName(displayName)) {
            throw new FileNotFoundException("Invalid displayName: " + displayName);
        }
        synchronized (MUTATION_LOCK) {
            Context ctx = getContext();
            List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
            File parent = fileForDocIdStatic(ctx, parentDocumentId, roots);
            if (!parent.exists() || !parent.isDirectory()) {
                throw new FileNotFoundException(parentDocumentId);
            }
            boolean wantDir = Document.MIME_TYPE_DIR.equals(mimeType);
            File created;
            try {
                created = StoragePaths.createUniqueEntry(parent, displayName.trim(), wantDir);
            } catch (FileNotFoundException e) {
                throw e;
            } catch (IOException e) {
                throw new FileNotFoundException(e.getMessage());
            }
            invalidateRootsCache();
            notifyParentChangedStatic(ctx, parent, roots);
            try {
                return docIdFor(ctx, created, roots);
            } catch (IllegalArgumentException e) {
                throw new FileNotFoundException(e.getMessage());
            }
        }
    }

    @Override
    public void deleteDocument(String documentId) throws FileNotFoundException {
        synchronized (MUTATION_LOCK) {
            Context ctx = getContext();
            List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
            File f = fileForDocIdStatic(ctx, documentId, roots);
            if (!existsNoFollow(f)) {
                throw new FileNotFoundException(documentId);
            }
            if (StoragePaths.findRootForDir(f, roots) != null) {
                throw new FileNotFoundException("Cannot delete storage root: " + documentId);
            }
            File parent = f.getParentFile();
            boolean deleted = StoragePaths.deleteRecursive(f, OS_SYMLINK_CHECK);
            invalidateRootsCache();
            if (!deleted || existsNoFollow(f)) {
                notifyParentChangedStatic(ctx, parent, roots);
                throw new FileNotFoundException("Could not delete " + documentId);
            }
            try {
                revokeDocumentPermission(documentId);
            } catch (RuntimeException ignored) {
            }
            notifyDocumentChanged(documentId);
            notifyParentChangedStatic(ctx, parent, roots);
        }
    }

    @Override
    public String renameDocument(String documentId, String displayName) throws FileNotFoundException {
        if (!StoragePaths.isValidDisplayName(displayName)) {
            throw new FileNotFoundException("Invalid displayName: " + displayName);
        }
        synchronized (MUTATION_LOCK) {
            Context ctx = getContext();
            List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
            File src = fileForDocIdStatic(ctx, documentId, roots);
            if (!existsNoFollow(src)) {
                throw new FileNotFoundException(documentId);
            }
            if (StoragePaths.findRootForDir(src, roots) != null) {
                throw new FileNotFoundException("Cannot rename storage root: " + documentId);
            }
            File parent = src.getParentFile();
            File dst;
            try {
                dst = StoragePaths.safeRename(src, displayName.trim(), OS_SAME_FILE_CHECK);
            } catch (FileNotFoundException e) {
                throw e;
            } catch (IOException e) {
                throw new FileNotFoundException(e.getMessage());
            }
            if (dst == null) {
                return null;
            }
            invalidateRootsCache();
            notifyDocumentChanged(documentId);
            notifyParentChangedStatic(ctx, parent, roots);
            try {
                return docIdFor(ctx, dst, roots);
            } catch (IllegalArgumentException e) {
                throw new FileNotFoundException(e.getMessage());
            }
        }
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            Context ctx = getContext();
            List<StoragePaths.StorageRoot> roots = discoverRootsCached(ctx);
            File parent = fileForDocIdStatic(ctx, parentDocumentId, roots);
            File child = fileForDocIdStatic(ctx, documentId, roots);
            return StoragePaths.isChildDocument(parent, child);
        } catch (FileNotFoundException e) {
            return false;
        }
    }
}
